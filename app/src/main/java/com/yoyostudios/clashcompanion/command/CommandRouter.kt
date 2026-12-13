package com.yoyostudios.clashcompanion.command

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.JsonParser
import com.yoyostudios.clashcompanion.accessibility.ClashCompanionAccessibilityService
import com.yoyostudios.clashcompanion.BuildConfig
import com.yoyostudios.clashcompanion.api.GeminiClient
import com.yoyostudios.clashcompanion.capture.ScreenCaptureService
import com.yoyostudios.clashcompanion.command.CommandParser.CommandTier
import com.yoyostudios.clashcompanion.deck.DeckManager
import com.yoyostudios.clashcompanion.detection.ArenaDetector
import com.yoyostudios.clashcompanion.detection.HandDetector
import com.yoyostudios.clashcompanion.overlay.OverlayManager
import com.yoyostudios.clashcompanion.strategy.OpusCoach
import com.yoyostudios.clashcompanion.util.Coordinates
import kotlinx.coroutines.*

/**
 * Routes parsed commands to execution across five tiers:
 *
 *  - FAST path: card slot tap + zone tap via AccessibilityService (~170ms)
 *  - QUEUE path: buffered commands that auto-play when card appears in hand
 *  - SMART path: Gemini Flash real-time tactical decisions using Opus playbook
 *  - TARGETING path: spell placement on Roboflow-detected enemy troop
 *  - CONDITIONAL path: voice rules triggered by Roboflow arena detection
 *
 * Also supports AUTOPILOT mode: AI plays cards automatically every ~4 seconds.
 */
object CommandRouter {

    private const val TAG = "ClashCompanion"

    private const val VISION_ARENA_TARGET_W = 540
    private const val VISION_ARENA_JPEG_QUALITY = 60

    /** Set by OverlayManager when overlay is shown */
    var overlay: OverlayManager? = null

    /** Current deck card names — set by DeckManager, used by CommandParser */
    var deckCards = listOf(
        "Knight", "Archers", "Minions", "Arrows",
        "Fireball", "Giant", "Musketeer", "Mini P.E.K.K.A"
    )

    /** Prevents rapid-fire double plays during tap animation */
    private var isBusy = false

    // ── Last Played Tracking (for "follow up" lane coherence) ──────────
    private var lastPlayedCard: String? = null
    private var lastPlayedZone: String? = null
    private var lastPlayedTimeMs: Long = 0L

    private val handler = Handler(Looper.getMainLooper())

    // Coroutine scope for Smart Path and Autopilot async calls
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // ── Autopilot ─────────────────────────────────────────────────────────

    /** Whether autopilot mode is active (AI plays cards automatically) */
    var isAutopilot = false
        private set

    private var autopilotJob: Job? = null

    /** Autopilot decision interval in milliseconds */
    private const val AUTOPILOT_INTERVAL_MS = 8000L

    /** Commands that toggle autopilot ON */
    private val AUTOPILOT_ON_COMMANDS = setOf(
        "autopilot", "auto pilot", "play for me", "auto play", "auto", "autoplay",
        "take over", "ai play", "ai mode",
        // Portuguese voice commands
        "jogar sozinho", "jogue sozinho", "joga sozinho", "jogue por mim",
        "jogar por mim", "piloto automatico", "ativar piloto", "comecar a jogar"
    )

    /** Commands that toggle autopilot OFF (exact match) */
    private val AUTOPILOT_OFF_COMMANDS = setOf(
        "stop", "manual", "stop autopilot", "i got it", "stop auto",
        "my turn", "cancel autopilot",
        // Portuguese voice commands
        "parar", "pare", "parar piloto", "desativar piloto", "modo manual",
        "minha vez", "voltar ao manual",
        // STT misrecognitions from live testing
        "top autopilot", "autopilot stop", "autopillot stop",
        "top auto", "stop pilot", "top autopillot",
        "cancel auto", "cancel", "enough", "top"
    )

    /** Keywords for contains-based stop detection (only when autopilot is already active) */
    private val AUTOPILOT_OFF_KEYWORDS = setOf("stop", "manual", "cancel", "my turn", "i got it", "enough")

    // ── Queue Path (M7) ────────────────────────────────────────────────

    /** A buffered command waiting for a card to appear in hand */
    data class QueuedCommand(
        val card: String,
        val zone: String,
        val timestamp: Long = System.currentTimeMillis(),
        /** Tracks last play attempt for elixir retry. 0 = never attempted. */
        var lastAttemptMs: Long = 0L
    )

    /** FIFO queue of pending commands. Accessed only on main thread. */
    private val commandQueue = mutableListOf<QueuedCommand>()

    /** Queue entries expire after 2 minutes to prevent stale surprise plays */
    private const val QUEUE_TIMEOUT_MS = 120_000L

    /** Cooldown between retry attempts when card is in hand but elixir was low */
    private const val QUEUE_RETRY_COOLDOWN_MS = 1500L

    /** Grace period before removing a "played" entry — card may just be dimmed (low elixir) */
    private const val QUEUE_PLAYED_GRACE_MS = 5000L

    // ── Conditional Rules ──────────────────────────────────────────────

    /** A voice rule that triggers when Roboflow detects an enemy card */
    data class ConditionalRule(
        val triggerCard: String,     // Enemy card to watch for (e.g., "Hog Rider")
        val responseCard: String,   // Your card to play (e.g., "Skeleton Army")
        val responseZone: String,   // Where to play it (e.g., "center")
        val timestamp: Long = System.currentTimeMillis(),
        var consecutiveFrames: Int = 0  // Debounce counter
    )

    /** Active conditional rules. Accessed only on main thread. */
    private val activeRules = mutableListOf<ConditionalRule>()

    // ── Main Entry Point ──────────────────────────────────────────────

    /**
     * Main entry point. Called by SpeechService.onTranscript via OverlayManager.
     * Parses the transcript and routes to the appropriate execution tier.
     *
     * Supports "then"-chaining: "knight left then musketeer right" plays
     * knight immediately and queues musketeer for auto-play when it appears.
     *
     * @param transcript raw STT output text
     * @param sttLatencyMs time taken by STT inference in milliseconds
     */
    fun handleTranscript(transcript: String, sttLatencyMs: Long) {
        val cleaned = CommandParser.cleanTranscript(transcript)

        // ── Autopilot toggle (check before parsing & before isBusy gate) ──
        // ON commands toggle: if already active, turn OFF (so "autopilot" works as on/off)
        if (cleaned in AUTOPILOT_ON_COMMANDS) {
            if (isAutopilot) stopAutopilot() else startAutopilot()
            return
        }
        if (cleaned in AUTOPILOT_OFF_COMMANDS) {
            stopAutopilot()
            return
        }
        // Contains-based fallback: when autopilot is active, catch STT misrecognitions
        if (isAutopilot && AUTOPILOT_OFF_KEYWORDS.any { cleaned.contains(it) }) {
            stopAutopilot()
            return
        }

        // Guard: don't fire while previous tap is animating.
        // Exception: when autopilot is active, user voice commands always take priority.
        if (isBusy && !isAutopilot) {
            Log.d(TAG, "CMD: Busy, skipping '$transcript'")
            overlay?.updateStatus("Aguarde...")
            return
        }

        val parseStart = System.currentTimeMillis()

        // Split on "then"/"than" for chained commands:
        // "knight left then musketeer right" -> play knight, queue musketeer
        val normalized = cleaned
            .replace(" and then ", " then ")
            .replace(" than ", " then ")
        val thenParts = normalized.split(" then ")

        // Parse and route the primary (first) segment
        val firstSegment = thenParts[0].trim()
        if (firstSegment.isNotEmpty()) {
            val cmd = CommandParser.parse(firstSegment, deckCards)
            val parseMs = System.currentTimeMillis() - parseStart

            Log.i(TAG, "CMD: tier=${cmd.tier} card='${cmd.card}' zone=${cmd.zone} " +
                    "conf=${String.format("%.2f", cmd.confidence)} " +
                    "parse=${parseMs}ms stt=${sttLatencyMs}ms raw='$transcript'")

            // Route by tier
            routeCommand(cmd, parseMs, sttLatencyMs, transcript)
        } else if (thenParts.size <= 1) {
            // Empty transcript with no "then" part — ignore
            Log.d(TAG, "CMD: Empty transcript, ignoring")
        }

        // Queue any "then"-chained segments
        for (i in 1 until thenParts.size) {
            val thenSegment = thenParts[i].trim()
            if (thenSegment.isEmpty()) continue
            queueThenSegment(thenSegment)
        }
    }

    /**
     * Route a parsed command to the correct execution tier.
     */
    private fun routeCommand(
        cmd: CommandParser.ParsedCommand,
        parseMs: Long,
        sttLatencyMs: Long,
        rawTranscript: String
    ) {
        when (cmd.tier) {
            CommandTier.IGNORE -> {
                Log.d(TAG, "CMD: Ignored '$rawTranscript'")
            }

            CommandTier.FAST -> {
                executeFastPath(cmd, parseMs, sttLatencyMs)
            }

            CommandTier.QUEUE -> {
                executeQueuePath(cmd, parseMs, sttLatencyMs)
            }

            CommandTier.TARGETING -> {
                executeTargetingPath(cmd, parseMs, sttLatencyMs)
            }

            CommandTier.CONDITIONAL -> {
                executeConditionalPath(cmd)
            }

            CommandTier.SMART -> {
                executeSmartPath(cmd, parseMs, sttLatencyMs, rawTranscript)
            }
        }
    }

    /**
     * Queue a "then"-chained segment. Always adds to queue (never immediate).
     * The user said "X then Y" — Y should wait, even if Y is in hand right now.
     */
    private fun queueThenSegment(segment: String) {
        val cmd = CommandParser.parse(segment, deckCards)
        if (cmd.card.isEmpty()) {
            Log.w(TAG, "CMD: Then-chain couldn't parse: '$segment'")
            return
        }
        val zone = cmd.zone ?: CommandParser.getDefaultZone(cmd.card)
        if (zone == null) {
            overlay?.updateStatus("Onde? Diga '${cmd.card} esquerda/direita/centro'")
            return
        }
        commandQueue.add(QueuedCommand(cmd.card, zone))
        val msg = "THEN: ${cmd.card} -> $zone (na fila)"
        overlay?.updateStatus(msg)
        Log.i(TAG, "CMD: $msg (${commandQueue.size} in queue)")
    }

    // ── Smart Path Execution (M8) ─────────────────────────────────────

    /**
     * Execute the Smart Path: send context to Gemini Flash for tactical AI decision.
     *
     * Assembles: deck + Opus playbook + current hand + arena state + user command.
     * Gemini returns: {"action":"play","card":"...","zone":"...","reasoning":"..."}.
     * Validates card in hand, executes via Fast Path, shows reasoning on overlay.
     */
    private fun executeSmartPath(
        cmd: CommandParser.ParsedCommand,
        parseMs: Long,
        sttLatencyMs: Long,
        rawTranscript: String
    ) {
        // If parser found a card but no zone (5+ elixir), ask for zone instead of LLM
        if (cmd.card.isNotEmpty() && cmd.zone == null) {
            val msg = "Onde? Diga '${cmd.card} esquerda/direita/centro'"
            overlay?.updateStatus(msg)
            Log.i(TAG, "CMD: $msg")
            return
        }

        if (BuildConfig.GEMINI_API_KEY.isBlank()) {
            overlay?.updateStatus("O modo inteligente precisa da chave Gemini. Use um comando como 'cavaleiro esquerda'.")
            Log.w(TAG, "CMD: SMART path skipped — no GEMINI_API_KEY")
            return
        }

        isBusy = true
        val startMs = System.currentTimeMillis()
        overlay?.updateStatus("SMART: Pensando...")
        Log.i(TAG, "CMD: SMART path — calling Gemini Flash for '$rawTranscript'")

        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val systemPrompt = buildSmartPrompt()
                    val userMessage = rawTranscript

                    // Use Gemini Vision for defense calls when possible.
                    // This dramatically improves lane selection and timing without Roboflow.
                    if (wantsDefenseVision(userMessage)) {
                        val arenaImg = captureArenaImageBase64()
                        if (arenaImg != null) {
                            GeminiClient.chatWithImages(
                                systemInstruction = systemPrompt,
                                userText = "ARENA IMAGE PROVIDED. Use it to identify enemy threats and defend NOW.\n\n$userMessage",
                                images = listOf(arenaImg),
                                maxTokens = 256,
                                jsonMode = true
                            )
                        } else {
                            GeminiClient.chat(
                                systemInstruction = systemPrompt,
                                userMessage = userMessage,
                                maxTokens = 256,
                                jsonMode = true
                            )
                        }
                    } else {
                        GeminiClient.chat(
                            systemInstruction = systemPrompt,
                            userMessage = userMessage,
                            maxTokens = 256,
                            jsonMode = true
                        )
                    }
                }

                val elapsed = System.currentTimeMillis() - startMs
                Log.i(TAG, "CMD: SMART response in ${elapsed}ms: ${result.take(200)}")

                // Parse JSON response
                val cleanJson = GeminiClient.cleanJsonResponse(result)
                val json = JsonParser.parseString(cleanJson).asJsonObject

                val action = json.get("action")?.asString ?: "wait"
                val reasoning = json.get("reasoning")?.asString ?: ""

                if (action == "wait") {
                    val msg = "SMART: Aguarde | $reasoning | ${elapsed}ms"
                    overlay?.updateStatus(msg)
                    Log.i(TAG, "CMD: $msg")
                    isBusy = false
                    return@launch
                }

                // action == "play"
                val card = json.get("card")?.asString ?: ""
                val zone = json.get("zone")?.asString ?: ""

                if (card.isBlank() || zone.isBlank()) {
                    overlay?.updateStatus("SMART: Resposta inválida ($reasoning)")
                    Log.w(TAG, "CMD: SMART returned empty card/zone: $cleanJson")
                    isBusy = false
                    return@launch
                }

                // Resolve card name (Gemini may return slightly different casing)
                val resolvedCard = resolveCardName(card)
                if (resolvedCard == null) {
                    overlay?.updateStatus("SMART: Carta desconhecida '$card'")
                    Log.w(TAG, "CMD: SMART returned unknown card: $card")
                    isBusy = false
                    return@launch
                }

                // Resolve zone (Gemini returns zone keys like "center", "left_bridge")
                val resolvedZone = resolveZoneName(zone)
                if (resolvedZone == null) {
                    overlay?.updateStatus("SMART: Posição desconhecida '$zone'")
                    Log.w(TAG, "CMD: SMART returned unknown zone: $zone")
                    isBusy = false
                    return@launch
                }

                // Check card is in hand
                if (!HandDetector.cardToSlot.containsKey(resolvedCard)) {
                    // Auto-queue if not in hand
                    commandQueue.add(QueuedCommand(resolvedCard, resolvedZone))
                    val msg = "SMART: $resolvedCard não está na mão, entrou na fila | $reasoning | ${elapsed}ms"
                    overlay?.updateStatus(msg)
                    Log.i(TAG, "CMD: $msg")
                    isBusy = false
                    return@launch
                }

                // Execute!
                val msg = "SMART: $resolvedCard -> $resolvedZone | $reasoning | ${elapsed}ms"
                overlay?.updateStatus(msg)
                Log.i(TAG, "CMD: $msg")

                // isBusy will be released by executeFastPath's handler.postDelayed
                executeFastPath(
                    CommandParser.ParsedCommand(
                        tier = CommandTier.FAST,
                        card = resolvedCard,
                        zone = resolvedZone,
                        confidence = 1.0f,
                        rawTranscript = "SMART: $reasoning"
                    ),
                    parseMs = elapsed,
                    sttLatencyMs = sttLatencyMs
                )
            } catch (e: Exception) {
                val elapsed = System.currentTimeMillis() - startMs
                val msg = "SMART: Erro (${elapsed}ms) ${e.message?.take(40)}"
                overlay?.updateStatus(msg)
                Log.e(TAG, "CMD: $msg", e)
                isBusy = false
            }
        }
    }

    /**
     * Build the Gemini system prompt with deck, playbook, hand state, arena, and last played context.
     */
    private fun buildSmartPrompt(): String {
        val deckJson = DeckManager.getDeckJson()

        val playbook = OpusCoach.cachedPlaybook
        val playbookSection = if (!playbook.isNullOrBlank()) {
            "STRATEGIC PLAYBOOK (from deep analysis):\n$playbook"
        } else {
            "STRATEGIC PLAYBOOK: Not available. Use general Clash Royale knowledge."
        }

        val hand = HandDetector.currentHand
        val handCards = (0..3).mapNotNull { hand[it] }.joinToString(", ")
        val handSection = if (handCards.isNotBlank()) {
            "CURRENT HAND (cards available to play RIGHT NOW): $handCards"
        } else {
            "CURRENT HAND: Unknown (hand detection not ready)"
        }

        // Arena state from Roboflow (null-safe — may not be active)
        val arenaSection = buildArenaSection()

        // Last played context for "follow up" lane coherence
        val lastPlayedSection = if (lastPlayedCard != null && lastPlayedTimeMs > 0) {
            val agoSec = (System.currentTimeMillis() - lastPlayedTimeMs) / 1000
            "\nLAST PLAYED: $lastPlayedCard at $lastPlayedZone (${agoSec}s ago)"
        } else ""

        return """You are an elite, disciplined Clash Royale ladder coach and real-time player.
Your goal is to maximize win probability, not to play a card every few seconds.
Think like a high-level competitive player: defend efficiently, preserve elixir, track likely opponent cycle, and counter-push.

DECK: $deckJson
$playbookSection
$handSection
$arenaSection$lastPlayedSection

YOUR TASK:
Choose exactly one legal action using only the information provided. Do not invent elixir, troop levels, evolution status, opponent cards, or positions.
The hand list is authoritative: ONLY play a card explicitly present in CURRENT HAND.
Use the strategic playbook when relevant, but prefer the live arena state over generic advice.

COMPETITIVE PRIORITIES (highest first):
1. Prevent immediate tower damage and stop dangerous pushes.
2. Seek positive or neutral elixir trades. Do not spend an expensive counter on a cheap threat unless it prevents major damage.
3. Convert every successful defense into a counterattack: use surviving troops and support them in the same lane when safe.
4. Do not retreat or remain passive by default. If the enemy is not threatening and a safe play exists, develop your formation from the back or pressure a lane with a suitable low-risk card.
5. Pressure the opposite lane when the opponent commits heavily, but do not abandon a defense that is still unresolved.
6. Keep troops advancing with a clear purpose: defend, support a counter-push, apply split pressure, or protect a win condition. Never place a card only to move it backward.
7. Cycle a cheap card only when it is safe and does not expose you to a punish.
8. WAIT only when every card in hand is unsafe, unaffordable, or tactically pointless. Explain what you are waiting for; do not wait repeatedly while a safe strategic play exists.

ELIXIR DISCIPLINE:
- The current elixir amount is NOT provided. Never pretend you know it.
- Be conservative with costly cards when there is no urgent threat.
- Avoid stacking multiple expensive cards in one lane without a clear advantage.
- Do not start a heavy push blindly at the bridge.
- Do not spend your likely key defensive answer unless the visible threat requires it.
- If the hand has no safe play, return wait and reassess next cycle.

DEFENSE:
- Use ARENA STATE and the screenshot to identify the most urgent visible enemy threat.
- Prioritize threats closest to your towers and the lane they are attacking.
- Place the counter in the correct lane and at a useful distance; do not place every troop at center.
- Use buildings to pull when the deck contains a suitable building.
- Do not counter a threat with a card that is absent from CURRENT HAND.
- If enemy troops are not detected, do not invent a push or threat.

OFFENSE:
- Build around the actual win condition of this deck and the playbook; do not assume a generic Giant beatdown deck.
- Do not make passive retreating the default strategy. Troops already on YOUR side should be used to defend and then advance when the threat is gone; do not spend extra cards pulling your own troops backward.
- Support a surviving tank or counter-push in the SAME lane when synergy is valid.
- When the arena is quiet, choose a sensible proactive play from the back or a controlled bridge pressure if the deck supports it. Do not launch an unsupported expensive push.
- Avoid sending support alone into the opponent side without a tank or clear purpose.
- Split-lane pressure only when safe and supported by the deck archetype.
- Do not repeat the last card immediately unless it is the best tactical response.
- Before choosing WAIT, check whether a low-risk cycle, safe setup, or counter-push is available in the detected hand.

PLACEMENT:
- YOUR side is the BOTTOM; ENEMY side is the TOP.
- Valid zones: left_bridge, right_bridge, center, behind_left, behind_right, back_center, front_left, front_right.
- Use left_bridge/right_bridge for bridge pressure, behind_left/behind_right for safe support, and center for a deliberate pull or central defense.
- Match placement to the threat lane and distance. Never choose a zone randomly.

RESPONSE FORMAT:
Return ONLY valid JSON:
{"action":"play","card":"<exact card name from CURRENT HAND>","zone":"<valid zone>","reasoning":"<brief reason, max 15 words>"}
Or, when there is no safe positive-value play:
{"action":"wait","reasoning":"<brief reason, max 15 words>"}
No markdown, no extra keys, no invented cards or zones."""
    }

    private fun wantsDefenseVision(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("defend") || t.contains("defense") || t.contains("defence")
    }

    /**
     * Capture an arena screenshot suitable for Gemini vision.
     *
     * Returns a base64 JPEG (no data: prefix) or null if capture fails.
     */
    private fun captureArenaImageBase64(): String? {
        val frame = ScreenCaptureService.getLatestFrame()
        if (frame == null || frame.isRecycled) return null

        // Copy immediately to avoid ScreenCaptureService recycling races.
        val safeCopy = try {
            frame.copy(Bitmap.Config.ARGB_8888, false)
        } catch (e: Exception) {
            Log.w(TAG, "CMD: Arena frame copy failed: ${e.message}")
            null
        } ?: return null

        try {
            val top = Coordinates.ARENA_CROP_TOP
            val bottom = Coordinates.ARENA_CROP_BOTTOM
            val height = bottom - top
            if (top < 0 || height <= 0 || top + height > safeCopy.height) return null

            val crop = Bitmap.createBitmap(safeCopy, 0, top, safeCopy.width, height)

            val targetW = VISION_ARENA_TARGET_W
            val targetH = (crop.height.toFloat() * (targetW.toFloat() / crop.width.toFloat())).toInt()
                .coerceAtLeast(1)
            val scaled = if (crop.width != targetW) {
                Bitmap.createScaledBitmap(crop, targetW, targetH, true)
            } else {
                crop
            }
            if (scaled !== crop) crop.recycle()

            val base64 = GeminiClient.bitmapToBase64(scaled, quality = VISION_ARENA_JPEG_QUALITY)
            scaled.recycle()
            return base64
        } catch (e: Exception) {
            Log.w(TAG, "CMD: Arena image capture failed: ${e.message}")
            return null
        } finally {
            safeCopy.recycle()
        }
    }

    /**
     * Build arena state section from ArenaDetector detections.
     * Returns empty string if no detections available.
     */
    private fun buildArenaSection(): String {
        val detections = ArenaDetector.currentDetections
        if (detections.isEmpty()) return ""

        val items = detections.joinToString(", ") { d ->
            "${d.className} at (${d.centerX}, ${d.centerY}) conf=${String.format("%.0f", d.confidence * 100)}%"
        }
        return "ARENA STATE (enemy troops detected): $items"
    }

    /**
     * Resolve a card name from Gemini response to exact deck card name.
     * Handles case mismatches and minor variations.
     */
    private fun resolveCardName(geminiCard: String): String? {
        // Exact match
        deckCards.find { it.equals(geminiCard, ignoreCase = true) }?.let { return it }

        // Fuzzy match against deck
        val match = CommandParser.matchCard(geminiCard.lowercase(), deckCards)
        return if (match != null && match.second > 0.6f) match.first else null
    }

    /**
     * Resolve a zone name from Gemini response to a valid ZONE_MAP key.
     */
    private fun resolveZoneName(geminiZone: String): String? {
        val zone = geminiZone.lowercase().trim()
        // Direct match
        if (Coordinates.ZONE_MAP.containsKey(zone)) return zone
        // Try with underscores replaced by spaces and vice versa
        val withSpaces = zone.replace("_", " ")
        if (Coordinates.ZONE_MAP.containsKey(withSpaces)) return withSpaces
        val withUnderscores = zone.replace(" ", "_")
        if (Coordinates.ZONE_MAP.containsKey(withUnderscores)) return withUnderscores
        return null
    }

    // ── Autopilot ─────────────────────────────────────────────────────

    /**
     * Start autopilot mode: AI plays cards automatically every ~4 seconds.
     * Voice commands still work during autopilot (Fast Path overrides).
     */
    fun startAutopilot() {
        if (BuildConfig.GEMINI_API_KEY.isBlank()) {
            overlay?.updateStatus("Falta a chave Gemini. A IA ainda não pode jogar sozinha.")
            Log.w(TAG, "CMD: Autopilot skipped — no GEMINI_API_KEY")
            return
        }
        if (isAutopilot) {
            overlay?.updateStatus("Piloto automático já está ligado.")
            return
        }
        isAutopilot = true
        overlay?.updateStatus("AUTO: iniciando análise da partida...")
        overlay?.setAutopilotActive(true)
        Log.i(TAG, "CMD: Autopilot STARTED")

        autopilotJob = scope.launch {
            // Back off after Gemini 429 responses instead of retrying every 4 seconds.
            var rateLimitBackoffMs = 0L
            while (isActive) {
                delay(if (rateLimitBackoffMs > 0L) rateLimitBackoffMs else AUTOPILOT_INTERVAL_MS)

                // Expose each stage so the user can see why the autopilot is waiting.
                if (isBusy) {
                    withContext(Dispatchers.Main) {
                        overlay?.updateStatus("AUTO: aguardando a ação anterior terminar...")
                    }
                    continue
                }

                // Respect Gemini's 429 cooldown; do not send another request while quota is blocked.
                val cooldownMs = GeminiClient.rateLimitRemainingMs()
                if (cooldownMs > 0L) {
                    val waitSeconds = (cooldownMs + 999L) / 1000L
                    withContext(Dispatchers.Main) {
                        overlay?.updateStatus("AUTO: limite Gemini. Aguardando ${waitSeconds}s...")
                    }
                    delay(cooldownMs.coerceAtMost(60_000L))
                    continue
                }
                val hand = HandDetector.currentHand
                val playableHand = hand.filterKeys { it in 0..3 }
                if (playableHand.isEmpty()) {
                    val scanState = when {
                        !HandDetector.isScanning -> "leitura de cartas não está ativa"
                        !HandDetector.isCalibrated -> "modelo de reconhecimento não carregado"
                        else -> "não reconheci as 4 cartas da mão"
                    }
                    withContext(Dispatchers.Main) {
                        overlay?.updateStatus("AUTO: aguardando cartas — $scanState")
                    }
                    Log.w(TAG, "CMD: Autopilot waiting for hand; scanning=${HandDetector.isScanning}, calibrated=${HandDetector.isCalibrated}, hand=${hand}")
                    continue
                }

                val handSummary = (0..3).map { hand[it] ?: "?" }.joinToString(" | ")
                withContext(Dispatchers.Main) {
                    overlay?.updateStatus("AUTO: cartas detectadas ($handSummary); analisando...")
                }

                // Call Gemini for decision
                try {
                    isBusy = true
                    val startMs = System.currentTimeMillis()

                    val result = withContext(Dispatchers.IO) {
                        val systemPrompt = buildSmartPrompt()
                        val userText = "AUTOPILOT: Evaluate the current hand, deck strategy, and visible arena. " +
                                "Choose the highest-value safe play. Protect towers, seek efficient defenses, and counter-push. " +
                                "Do not force a play: return wait when every available card would be unsafe or wasteful. " +
                                "Never invent elixir or enemy information."

                        val arenaImg = captureArenaImageBase64()
                        if (arenaImg != null) {
                            GeminiClient.chatWithImages(
                                systemInstruction = systemPrompt,
                                userText = userText,
                                images = listOf(arenaImg),
                                maxTokens = 256,
                                jsonMode = true
                            )
                        } else {
                            GeminiClient.chat(
                                systemInstruction = systemPrompt,
                                userMessage = userText,
                                maxTokens = 256,
                                jsonMode = true
                            )
                        }
                    }

                    // A successful API response clears any previous rate-limit backoff.
                    rateLimitBackoffMs = 0L
                    val elapsed = System.currentTimeMillis() - startMs
                    val cleanJson = GeminiClient.cleanJsonResponse(result)
                    val json = JsonParser.parseString(cleanJson).asJsonObject

                    val action = json.get("action")?.asString ?: "wait"
                    val reasoning = json.get("reasoning")?.asString ?: ""

                    if (action == "wait") {
                        withContext(Dispatchers.Main) {
                            overlay?.updateStatus("AUTO: Aguarde | $reasoning")
                        }
                        isBusy = false
                        continue
                    }

                    val card = json.get("card")?.asString ?: ""
                    val zone = json.get("zone")?.asString ?: ""
                    val resolvedCard = resolveCardName(card)
                    val resolvedZone = resolveZoneName(zone)

                    if (resolvedCard == null || resolvedZone == null) {
                        Log.w(TAG, "CMD: AUTOPILOT bad response: card=$card zone=$zone")
                        isBusy = false
                        continue
                    }

                    if (!HandDetector.cardToSlot.containsKey(resolvedCard)) {
                        withContext(Dispatchers.Main) {
                            overlay?.updateStatus("AUTO: $resolvedCard não está na mão | $reasoning")
                        }
                        isBusy = false
                        continue
                    }

                    withContext(Dispatchers.Main) {
                        overlay?.updateStatus("AUTO: $resolvedCard -> $resolvedZone | $reasoning | ${elapsed}ms")
                    }

                    // Execute on main thread — executeFastPath releases isBusy via handler
                    withContext(Dispatchers.Main) {
                        executeFastPath(
                            CommandParser.ParsedCommand(
                                tier = CommandTier.FAST,
                                card = resolvedCard,
                                zone = resolvedZone,
                                confidence = 1.0f,
                                rawTranscript = "AUTOPILOT: $reasoning"
                            ),
                            parseMs = elapsed,
                            sttLatencyMs = 0
                        )
                    }
                } catch (e: Exception) {
                    val fullError = e.message ?: e.javaClass.simpleName
                    val isRateLimited = fullError.contains("429") ||
                            fullError.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                            fullError.contains("quota", ignoreCase = true)
                    val errorText = fullError.take(70)
                    Log.e(TAG, "CMD: AUTOPILOT error: $errorText", e)
                    if (isRateLimited) {
                        rateLimitBackoffMs = if (rateLimitBackoffMs == 0L) 30_000L
                            else (rateLimitBackoffMs * 2).coerceAtMost(300_000L)
                        withContext(Dispatchers.Main) {
                            overlay?.updateStatus("AUTO: limite Gemini atingido; nova tentativa em ${rateLimitBackoffMs / 1000}s")
                        }
                        Log.w(TAG, "CMD: Gemini rate limit; backing off for ${rateLimitBackoffMs}ms")
                    } else {
                        withContext(Dispatchers.Main) {
                            overlay?.updateStatus("AUTO: erro na análise — $errorText")
                        }
                    }
                    isBusy = false
                }
            }
        }
    }

    /**
     * Stop autopilot mode.
     */
    fun stopAutopilot() {
        if (!isAutopilot) return
        autopilotJob?.cancel()
        autopilotJob = null
        isAutopilot = false
        isBusy = false
        overlay?.setAutopilotActive(false)
        overlay?.updateStatus("Piloto automático desligado. Você está no controle.")
        Log.i(TAG, "CMD: Autopilot STOPPED")
    }

    // ── Targeting Path Execution ──────────────────────────────────────

    /**
     * Execute the Targeting Path: place a spell on a Roboflow-detected enemy troop.
     * e.g. "fireball the hog rider" -> find hog rider on arena -> place fireball there.
     */
    private fun executeTargetingPath(
        cmd: CommandParser.ParsedCommand,
        parseMs: Long,
        sttLatencyMs: Long
    ) {
        if (cmd.card.isEmpty() || cmd.targetCard == null) {
            overlay?.updateStatus("TARGET: Não foi possível entender o comando")
            return
        }

        // Look up target in ArenaDetector cache
        val detections = ArenaDetector.currentDetections
        val targetName = cmd.targetCard.lowercase()

        // Fuzzy match detection class name against target card name
        val match = detections.firstOrNull { d ->
            val cls = d.className.lowercase().replace("-", " ").replace("_", " ")
            cls.contains(targetName) || targetName.contains(cls) ||
                    CommandParser.levenshteinSimilarity(cls, targetName) > 0.6f
        }

        if (match == null) {
            val msg = "TARGET: alvo ${cmd.targetCard} não detectado na arena"
            overlay?.updateStatus(msg)
            Log.i(TAG, "CMD: $msg (${detections.size} detections available)")
            return
        }

        // Check card is in hand
        val slotIndex = HandDetector.cardToSlot[cmd.card]
        if (slotIndex == null) {
            overlay?.updateStatus("TARGET: ${cmd.card} não está na mão")
            return
        }
        if (slotIndex < 0 || slotIndex >= Coordinates.CARD_SLOTS.size) {
            overlay?.updateStatus("TARGET: Espaço inválido $slotIndex")
            return
        }

        val svc = ClashCompanionAccessibilityService.instance
        if (svc == null) {
            overlay?.updateStatus("ERRO: Controle de toque não conectado")
            return
        }

        isBusy = true
        val (slotX, slotY) = Coordinates.CARD_SLOTS[slotIndex]

        // Use detection center as target coordinates
        val targetX = match.centerX.toFloat()
        val targetY = match.centerY.toFloat()

        val msg = "TARGET: ${cmd.card} -> ${cmd.targetCard} em (${match.centerX},${match.centerY})"
        overlay?.updateStatus(msg)
        Log.i(TAG, "CMD: $msg conf=${String.format("%.0f", match.confidence * 100)}%")

        overlay?.setPassthrough(true)
        svc.playCard(slotX, slotY, targetX, targetY)

        handler.postDelayed({
            overlay?.setPassthrough(false)
            isBusy = false
        }, 500)
    }

    // ── Conditional Rules Execution ───────────────────────────────────

    /**
     * Execute the Conditional Path: store a rule that triggers when Roboflow
     * detects the specified enemy card.
     * e.g. "whenever hog rider play skeleton army center"
     */
    private fun executeConditionalPath(cmd: CommandParser.ParsedCommand) {
        if (cmd.triggerCard == null || cmd.card.isEmpty()) {
            overlay?.updateStatus("RULE: Não foi possível entender a regra")
            Log.w(TAG, "CMD: Conditional parse incomplete: trigger=${cmd.triggerCard} card=${cmd.card}")
            return
        }

        val zone = cmd.zone ?: CommandParser.getDefaultZone(cmd.card) ?: "center"

        val rule = ConditionalRule(
            triggerCard = cmd.triggerCard,
            responseCard = cmd.card,
            responseZone = zone
        )
        activeRules.add(rule)

        val msg = "RULE SET: se ${cmd.triggerCard} -> ${cmd.card} $zone"
        overlay?.updateStatus(msg)
        Log.i(TAG, "CMD: $msg (${activeRules.size} active rules)")
    }

    /**
     * Check active conditional rules against Roboflow arena detections.
     * Called from OverlayManager when ArenaDetector reports new detections.
     *
     * Debounce: requires 2 consecutive detections before triggering.
     * Fire-once: removes rule after trigger to prevent spam.
     */
    fun checkRules(detections: List<ArenaDetector.Detection>) {
        if (isBusy || activeRules.isEmpty()) return

        // Prune expired rules (>5 minutes old)
        val now = System.currentTimeMillis()
        activeRules.removeAll { now - it.timestamp > 300_000L }

        val triggeredRules = mutableListOf<ConditionalRule>()

        for (rule in activeRules) {
            val triggerName = rule.triggerCard.lowercase()

            // Check if any detection matches the trigger card
            val detected = detections.any { d ->
                val cls = d.className.lowercase().replace("-", " ").replace("_", " ")
                cls.contains(triggerName) || triggerName.contains(cls) ||
                        CommandParser.levenshteinSimilarity(cls, triggerName) > 0.6f
            }

            if (detected) {
                rule.consecutiveFrames++
                if (rule.consecutiveFrames >= 2) {
                    // Debounce passed — check if response card is in hand
                    if (HandDetector.cardToSlot.containsKey(rule.responseCard)) {
                        triggeredRules.add(rule)
                    } else {
                        overlay?.updateStatus("RULE: ${rule.triggerCard} detectada, mas ${rule.responseCard} não está na mão")
                    }
                }
            } else {
                rule.consecutiveFrames = 0
            }
        }

        // Execute first triggered rule (one at a time)
        val rule = triggeredRules.firstOrNull() ?: return
        activeRules.remove(rule) // Fire-once

        val msg = "RULE FIRED: ${rule.triggerCard} detectada -> ${rule.responseCard} ${rule.responseZone}!"
        overlay?.updateStatus(msg)
        Log.i(TAG, "CMD: $msg")

        executeFastPath(
            CommandParser.ParsedCommand(
                tier = CommandTier.FAST,
                card = rule.responseCard,
                zone = rule.responseZone,
                confidence = 1.0f,
                rawTranscript = "RULE: if ${rule.triggerCard} -> ${rule.responseCard}"
            ),
            parseMs = 0,
            sttLatencyMs = 0
        )
    }

    /**
     * Get display string of active rules for the overlay.
     */
    fun getRulesDisplay(): String {
        if (activeRules.isEmpty()) return ""
        return activeRules.joinToString("\n") { r ->
            "  if ${r.triggerCard} -> ${r.responseCard} ${r.responseZone}"
        }
    }

    /**
     * Clear all active rules.
     */
    fun clearRules() {
        val count = activeRules.size
        activeRules.clear()
        if (count > 0) Log.i(TAG, "CMD: Cleared $count rules")
    }

    // ── Queue Path Execution ─────────────────────────────────────────

    /**
     * Handle a QUEUE-tier command: "queue balloon bridge" / "next hog left" / "then hog left"
     */
    private fun executeQueuePath(
        cmd: CommandParser.ParsedCommand,
        parseMs: Long,
        sttLatencyMs: Long
    ) {
        if (cmd.card.isEmpty()) {
            overlay?.updateStatus("FILA: Não foi possível identificar a carta")
            Log.w(TAG, "CMD: Queue parse failed for '${cmd.rawTranscript}'")
            return
        }

        if (cmd.zone == null) {
            val msg = "Onde? Diga '${cmd.card} esquerda/direita/centro'"
            overlay?.updateStatus(msg)
            Log.i(TAG, "CMD: Queue needs zone — $msg")
            return
        }

        commandQueue.add(QueuedCommand(cmd.card, cmd.zone))
        Log.i(TAG, "CMD: QUEUED: ${cmd.card} -> ${cmd.zone} (${commandQueue.size} in queue)")

        if (!isBusy && HandDetector.cardToSlot.containsKey(cmd.card)) {
            checkQueue()
        } else {
            overlay?.updateStatus("QUEUE: ${cmd.card} -> ${cmd.zone} (aguardando...)")
        }
    }

    /**
     * Check if any queued card has appeared in the player's hand.
     * Called from OverlayManager's onHandChanged callback on the main thread.
     */
    fun checkQueue() {
        if (isBusy || commandQueue.isEmpty()) return

        val now = System.currentTimeMillis()

        // Prune expired entries (>2 minutes old)
        commandQueue.removeAll { now - it.timestamp > QUEUE_TIMEOUT_MS }
        if (commandQueue.isEmpty()) return

        val handSlots = HandDetector.cardToSlot

        // Remove entries where card has been absent for >5s after attempt
        commandQueue.removeAll { q ->
            q.lastAttemptMs > 0
                    && !handSlots.containsKey(q.card)
                    && now - q.lastAttemptMs > QUEUE_PLAYED_GRACE_MS
        }
        if (commandQueue.isEmpty()) return

        for (queued in commandQueue) {
            if (!handSlots.containsKey(queued.card)) continue
            if (queued.lastAttemptMs > 0 && now - queued.lastAttemptMs < QUEUE_RETRY_COOLDOWN_MS) continue

            val isRetry = queued.lastAttemptMs > 0
            queued.lastAttemptMs = now
            val waitMs = now - queued.timestamp

            Log.i(TAG, "CMD: Queue ${if (isRetry) "retry" else "triggered"} — " +
                    "${queued.card} in hand (waited ${waitMs}ms)")

            val msg = "QUEUE: ${queued.card} -> ${queued.zone}" +
                    if (isRetry) " (retry)" else ""
            overlay?.updateStatus(msg)

            executeFastPath(
                CommandParser.ParsedCommand(
                    tier = CommandTier.FAST,
                    card = queued.card,
                    zone = queued.zone,
                    confidence = 1.0f,
                    rawTranscript = "QUEUE auto-play"
                ),
                parseMs = 0,
                sttLatencyMs = waitMs
            )
            return
        }
    }

    fun clearQueue() {
        val count = commandQueue.size
        commandQueue.clear()
        if (count > 0) {
            overlay?.updateStatus("Fila limpa ($count removidas)")
            Log.i(TAG, "CMD: Queue cleared ($count entries)")
        }
    }

    fun getQueueDisplay(): String {
        if (commandQueue.isEmpty()) return ""
        return commandQueue.joinToString("\n") { q ->
            val ago = (System.currentTimeMillis() - q.timestamp) / 1000
            "  ${q.card} -> ${q.zone} (${ago}s)"
        }
    }

    // ── Fast Path Execution ───────────────────────────────────────────

    /**
     * Execute the Fast Path: tap card slot, then tap zone.
     * Also used by Smart Path, Queue Path, Targeting, and Rules as final executor.
     *
     * Accepts optional raw pixel coordinates for targeting (overrides zone lookup).
     */
    private fun executeFastPath(
        cmd: CommandParser.ParsedCommand,
        parseMs: Long,
        sttLatencyMs: Long,
        rawTargetX: Float? = null,
        rawTargetY: Float? = null
    ) {
        val card = cmd.card
        val zone = cmd.zone

        // Confidence gate
        val threshold = CommandParser.getConfidenceThreshold(card)
        if (cmd.confidence < threshold) {
            val pct = (cmd.confidence * 100).toInt()
            val msg = "Confiança baixa: $card? ($pct% < ${(threshold * 100).toInt()}%)"
            overlay?.updateStatus(msg)
            Log.w(TAG, "CMD: $msg")
            isBusy = false
            return
        }

        // Check card is in hand via classifier
        val slotIndex = HandDetector.cardToSlot[card]
        if (slotIndex == null) {
            val handCards = HandDetector.currentHand
                .filterKeys { it < 4 }
                .entries.sortedBy { it.key }
                .joinToString { it.value }
            val msg = "Carta fora da mão: $card (mão: $handCards)"
            overlay?.updateStatus(msg)
            Log.w(TAG, "CMD: $msg")
            isBusy = false
            return
        }

        if (slotIndex < 0 || slotIndex >= Coordinates.CARD_SLOTS.size) {
            val msg = "ERROR: Espaço inválido $slotIndex para $card"
            overlay?.updateStatus(msg)
            Log.e(TAG, "CMD: $msg")
            isBusy = false
            return
        }

        val (slotX, slotY) = Coordinates.CARD_SLOTS[slotIndex]

        // Zone coordinates — use raw target if provided, otherwise look up zone map
        val zoneX: Float
        val zoneY: Float
        if (rawTargetX != null && rawTargetY != null) {
            zoneX = rawTargetX
            zoneY = rawTargetY
        } else {
            if (zone == null) {
                val msg = "ERROR: Nenhuma posição definida para $card"
                overlay?.updateStatus(msg)
                Log.e(TAG, "CMD: $msg")
                isBusy = false
                return
            }
            val zoneCoords = Coordinates.ZONE_MAP[zone]
            if (zoneCoords == null) {
                val msg = "ERROR: Posição desconhecida '$zone'"
                overlay?.updateStatus(msg)
                Log.e(TAG, "CMD: $msg")
                isBusy = false
                return
            }
            zoneX = zoneCoords.first
            zoneY = zoneCoords.second
        }

        // Execute!
        val svc = ClashCompanionAccessibilityService.instance
        if (svc == null) {
            val msg = "ERROR: Serviço de controle de toque não conectado"
            overlay?.updateStatus(msg)
            Log.e(TAG, "CMD: $msg")
            isBusy = false
            return
        }

        isBusy = true

        val totalMs = parseMs + sttLatencyMs
        val displayZone = zone ?: "(${zoneX.toInt()},${zoneY.toInt()})"
        if (!cmd.rawTranscript.startsWith("SMART:") &&
            !cmd.rawTranscript.startsWith("AUTOPILOT:") &&
            !cmd.rawTranscript.startsWith("QUEUE") &&
            !cmd.rawTranscript.startsWith("RULE:")) {
            val msg = "FAST: $card -> $displayZone | ${totalMs}ms"
            overlay?.updateStatus(msg)
        }
        Log.i(TAG, "CMD: PLAY $card slot=$slotIndex ($slotX,$slotY) -> ($zoneX,$zoneY) ${totalMs}ms")

        // Record last played for "follow up" lane coherence
        lastPlayedCard = card
        lastPlayedZone = zone
        lastPlayedTimeMs = System.currentTimeMillis()

        // Make overlay transparent to touches so dispatchGesture doesn't hit overlay
        overlay?.setPassthrough(true)
        svc.playCard(slotX, slotY, zoneX, zoneY)

        // Release busy lock and restore overlay touchability after gesture completes
        handler.postDelayed({
            overlay?.setPassthrough(false)
            isBusy = false
        }, 500)
    }

    /**
     * Clean up resources. Call when app is being destroyed.
     */
    fun destroy() {
        stopAutopilot()
        scope.cancel()
    }
}
