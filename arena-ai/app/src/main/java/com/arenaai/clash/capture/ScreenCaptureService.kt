package com.arenaai.clash.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.res.ColorStateList
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.os.Looper
import android.os.SystemClock
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import com.arenaai.clash.R
import com.arenaai.clash.engine.EnemyElixirTracker
import com.arenaai.clash.engine.BattleStateAssembler
import com.arenaai.clash.engine.TacticalEngine

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var frameCount = 0L
    private var isStopping = false
    private val frameAnalyzer = FrameAnalyzer()
    private val opponentActivityDetector = OpponentActivityDetector()
    private val matchClockOcr = MatchClockOcr()
    private val ownElixirOcr = ElixirOcr()
    private val tacticalEngine = TacticalEngine()
    private val enemyElixirTracker = EnemyElixirTracker()
    private val enemyUnitDeploymentTracker = EnemyUnitDeploymentTracker()
    private val matchClockSynchronizer = MatchClockSynchronizer()
    private var onnxOpponentUnitDetector: OnnxOpponentUnitDetector? = null
    private var detectorThread: HandlerThread? = null
    private var detectorHandler: Handler? = null
    private var handDetectorThread: HandlerThread? = null
    private var handDetectorHandler: Handler? = null
    private var handCardRecognizer: HandCardRecognizer? = null
    private var handModelInitAttempted = false
    @Volatile private var handDetectionRunning = false
    @Volatile private var unitDetectionRunning = false
    @Volatile private var ocrRunning = false
    @Volatile private var ownElixirOcrRunning = false
    private var lastAutoPlayAt = 0L
    private var pendingOwnElixirValue = -1
    private var pendingOwnElixirCount = 0
    private var lastUnitDetectionAt = 0L
    private var lastHandDetectionAt = 0L
    private var captureStartedRealtimeMs = 0L
    private var lastOcrAt = 0L
    private var lastOpponentAnalysisAt = 0L
    private var lastFrameAnalysisAt = 0L
    private var overlayView: LinearLayout? = null
    private var overlayProgress: ProgressBar? = null
    private var overlayAmount: TextView? = null
    private var overlayAutoButton: Button? = null
    private var windowManager: WindowManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTrustedMatchElapsedSeconds = 0
    private var lastTrustedClockRealtimeMs = 0L
    private var hasTrustedMatchClock = false
    private var elixirTickerRunning = false
    @Volatile private var hasStartedMatch = false

    // Keep the overlay responsive between OCR readings. Extrapolation is capped
    // so a failed/stale clock read cannot make the estimate drift indefinitely.
    private val elixirTicker = object : Runnable {
        override fun run() {
            if (!elixirTickerRunning || isStopping) return
            if (captureStartedRealtimeMs > 0L && hasStartedMatch) {
                // Use one monotonic clock for both regeneration and card events.
                // OCR is diagnostic only: a misread must never jump the elixir total.
                val elapsedMs = (SystemClock.elapsedRealtime() - captureStartedRealtimeMs).coerceAtLeast(0L)
                val now = System.currentTimeMillis()
                val estimate = enemyElixirTracker.currentAtElapsedMillis(elapsedMs, now)
                updateElixirOverlay(estimate.amount.toFloat(), estimate.observedPlays)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putFloat(KEY_ENEMY_ELIXIR_ESTIMATE, estimate.amount.toFloat())
                    .putFloat(KEY_ENEMY_ELIXIR_CONFIDENCE, estimate.confidence)
                    .putInt(KEY_ENEMY_PLAYS_OBSERVED, estimate.observedPlays)
                    .putLong(KEY_ENEMY_ELIXIR_AT, now)
                    .apply()
            }
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCapture()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultData == null || resultCode == 0) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            createNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            startCapture()
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_CAPTURE_ERROR).apply()
        } catch (error: Exception) {
            Log.e(TAG, "Screen capture could not start", error)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_CAPTURE_ERROR, error.javaClass.simpleName + ": " + (error.message ?: "sem detalhes"))
                .putBoolean(KEY_CAPTURE_ACTIVE, false)
                .apply()
            stopCapture()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val mediaProjection = projection ?: return
        isStopping = false
        ocrRunning = false
        ownElixirOcrRunning = false
        pendingOwnElixirValue = -1
        pendingOwnElixirCount = 0
        lastOcrAt = 0L
        lastOpponentAnalysisAt = 0L
        lastFrameAnalysisAt = 0L
        // Capture stays lightweight; the first confident match-clock reading anchors the estimate.
        showElixirOverlay()
        enemyElixirTracker.reset()
        hasStartedMatch = false
        enemyUnitDeploymentTracker.reset()
        lastUnitDetectionAt = 0L
        lastHandDetectionAt = 0L
        handDetectionRunning = false
        handModelInitAttempted = false
        captureStartedRealtimeMs = SystemClock.elapsedRealtime()
        enemyElixirTracker.reset()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .remove(KEY_HAND_CARDS)
            .remove(KEY_HAND_CARDS_AT)
            .remove(KEY_OWN_ELIXIR)
            .remove(KEY_OWN_ELIXIR_CONFIDENCE)
            .remove(KEY_OWN_ELIXIR_AT)
            .remove(KEY_MOVE_SUGGESTION)
            .remove(KEY_MOVE_SUGGESTION_AT)
            .putBoolean(KEY_HAND_MODEL_READY, false)
            .apply()
        try { onnxOpponentUnitDetector?.close() } catch (_: Exception) {}
        onnxOpponentUnitDetector = null
        matchClockSynchronizer.reset()
        hasTrustedMatchClock = false
        lastTrustedMatchElapsedSeconds = 0
        lastTrustedClockRealtimeMs = 0L
        startElixirTicker()
        val metrics = resources.displayMetrics
        val sourceWidth = metrics.widthPixels.coerceAtLeast(1)
        val sourceHeight = metrics.heightPixels.coerceAtLeast(1)
        val scale = minOf(1f, 960f / maxOf(sourceWidth, sourceHeight))
        val width = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).toInt().coerceAtLeast(1)
        val density = metrics.densityDpi

        workerThread = HandlerThread("ArenaScreenFrames").also { it.start() }
        val handler = Handler(workerThread!!.looper)
        detectorThread = HandlerThread("ArenaUnitDetector").also { it.start() }
        detectorHandler = Handler(detectorThread!!.looper)
        handDetectorThread = HandlerThread("ArenaHandCards").also { it.start() }
        handDetectorHandler = Handler(handDetectorThread!!.looper)
        unitDetectionRunning = false
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            var image: android.media.Image? = null
            try {
                image = reader.acquireLatestImage()
                if (image != null) {
                    val now = System.currentTimeMillis()
                    // Timestamp the source frame before asynchronous ONNX inference.
                    val frameCapturedElapsedMs = SystemClock.elapsedRealtime()
                    val diagnostics = if (now - lastFrameAnalysisAt >= 1000L) {
                        lastFrameAnalysisAt = now
                        frameAnalyzer.analyze(image)
                    } else null
                    val analyzeOpponentNow = now - lastOpponentAnalysisAt >= OPPONENT_ANALYSIS_INTERVAL_MS
                    // ML Kit is asynchronous. Never queue a second full-frame OCR while
                    // the previous frame is still being recognized: that backlog made
                    // the clock appear late and could recycle frames out of order.
                    val runClockOcrNow = !ocrRunning && now - lastOcrAt >= OCR_INTERVAL_MS
                    if (analyzeOpponentNow || runClockOcrNow) {
                        if (analyzeOpponentNow) lastOpponentAnalysisAt = now
                        if (runClockOcrNow) lastOcrAt = now
                        val bitmap = imageToBitmap(image)
                        if (bitmap != null) {
                            // Recognize the hand continuously; do not make it depend on match-clock OCR.
                            scheduleHandCardRecognition(bitmap, now)
                            if (runClockOcrNow && !ownElixirOcrRunning) {
                                val elixirFrame = try {
                                    bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                } catch (error: Exception) {
                                    Log.w(TAG, "Could not copy frame for own elixir OCR", error)
                                    null
                                }
                                if (elixirFrame != null) {
                                    ownElixirOcrRunning = true
                                    try {
                                        ownElixirOcr.recognize(elixirFrame) { candidate ->
                                            try {
                                                if (candidate != null &&
                                                    candidate.confidence >= MIN_OWN_ELIXIR_CONFIDENCE
                                                ) {
                                                    if (candidate.value == pendingOwnElixirValue) {
                                                        pendingOwnElixirCount += 1
                                                    } else {
                                                        pendingOwnElixirValue = candidate.value
                                                        pendingOwnElixirCount = 1
                                                    }
                                                    // Require two consecutive matching readings before trusting
                                                    // a digit; one OCR hallucination cannot trigger a card play.
                                                    if (pendingOwnElixirCount >= 2) {
                                                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                                            .putInt(KEY_OWN_ELIXIR, candidate.value)
                                                            .putFloat(KEY_OWN_ELIXIR_CONFIDENCE, candidate.confidence)
                                                            .putLong(KEY_OWN_ELIXIR_AT, System.currentTimeMillis())
                                                            .apply()
                                                    }
                                                } else {
                                                    pendingOwnElixirValue = -1
                                                    pendingOwnElixirCount = 0
                                                }
                                            } finally {
                                                try { elixirFrame.recycle() } catch (_: Exception) {}
                                                ownElixirOcrRunning = false
                                            }
                                        }
                                    } catch (error: Exception) {
                                        ownElixirOcrRunning = false
                                        try { elixirFrame.recycle() } catch (_: Exception) {}
                                        Log.w(TAG, "Own elixir OCR could not start", error)
                                    }
                                }
                            }
                            // Sample arena activity more often than OCR so short deployments
                            // are less likely to disappear between two clock readings.
                            // If the timer OCR misses the match, fresh hand + elixir readings can still unlock analysis.
                            val freshBattleInputs = hasFreshBattleInputs(now)
                            if (analyzeOpponentNow && (hasStartedMatch || freshBattleInputs)) {
                                val activity = opponentActivityDetector.analyze(bitmap, now)
                                if (activity != null) {
                                    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                                    val count = prefs.getInt(KEY_OPPONENT_VISUAL_EVENTS, 0) + 1
                                    prefs.edit()
                                        .putString(KEY_OPPONENT_ACTIVITY, "Mudança visual na metade rival: ${activity.changedCells} áreas (${activity.zones.joinToString(", ")})")
                                        .putLong(KEY_OPPONENT_ACTIVITY_AT, activity.timestamp)
                                        .putInt(KEY_OPPONENT_VISUAL_EVENTS, count)
                                        .apply()
                                }

                                // Run the battlefield model on-device; it reports enemy units,
                                // not merely pixel changes. A deployment tracker prevents the
                                // same moving troop from being charged again in later frames.
                                if (now - lastUnitDetectionAt >= UNIT_DETECTION_INTERVAL_MS &&
                                    !unitDetectionRunning
                                ) {
                                    val detectorFrame = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    if (detectorFrame != null) {
                                        lastUnitDetectionAt = now
                                        unitDetectionRunning = true
                                        val accepted = detectorHandler?.post {
                                            try {
                                                val detector = onnxOpponentUnitDetector
                                                    ?: OnnxOpponentUnitDetector(this).also { onnxOpponentUnitDetector = it }
                                                val detections = detector.detect(detectorFrame)
                                                val detectedAt = System.currentTimeMillis()
                                                // Fallback match anchor: when the timer OCR misses the HUD, a
                                                // fresh hand + own-elixir reading together with a confident
                                                // enemy-unit detection is strong evidence that the live arena
                                                // has started. Anchor at this frame so the first detected play
                                                // is charged instead of silently discarded forever.
                                                if (!hasStartedMatch &&
                                                    hasFreshBattleInputs(detectedAt) &&
                                                    detections.any { it.confidence >= 0.52f }
                                                ) {
                                                    captureStartedRealtimeMs = frameCapturedElapsedMs
                                                    enemyElixirTracker.reset()
                                                    enemyElixirTracker.startMatch(detectedAt)
                                                    hasStartedMatch = true
                                                    Log.i(TAG, "Match clock fallback anchored from fresh battle inputs and enemy troop detection")
                                                }
                                                val deployments = if (hasStartedMatch) {
                                                    enemyUnitDeploymentTracker.process(detections, detectedAt)
                                                } else emptyList()
                                                updateTacticalSuggestion(detections, detectedAt)
                                                if (deployments.isNotEmpty() && hasStartedMatch) {
                                                    val elapsedMs = (frameCapturedElapsedMs - captureStartedRealtimeMs).coerceAtLeast(0L)
                                                    var estimate = enemyElixirTracker.currentAtElapsedMillis(elapsedMs, detectedAt)
                                                    deployments.forEach { play ->
                                                        estimate = enemyElixirTracker.recordOpponentPlayAtElapsedMillis(
                                                            play.elixirCost, elapsedMs, detectedAt
                                                        )
                                                        Log.i(TAG, "Opponent unit deployment: ${play.cardLabel} (-${play.elixirCost})")
                                                    }
                                                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                                        .putFloat(KEY_ENEMY_ELIXIR_ESTIMATE, estimate.amount.toFloat())
                                                        .putFloat(KEY_ENEMY_ELIXIR_CONFIDENCE, estimate.confidence)
                                                        .putInt(KEY_ENEMY_PLAYS_OBSERVED, estimate.observedPlays)
                                                        .putLong(KEY_ENEMY_ELIXIR_AT, detectedAt)
                                                        .putString(KEY_OPPONENT_ACTIVITY, "Tropas rivais reconhecidas: " +
                                                            deployments.joinToString { "${it.cardLabel} (-${it.elixirCost})" })
                                                        .apply()
                                                }
                                                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                                    .putString(KEY_UNIT_DETECTOR_STATUS, "Detector: " + detections.size + " unidades; pico bruto=" +
                                                        String.format(java.util.Locale.US, "%.2f", detector.lastMaxEnemyConfidence) +
                                                        "; candidatas=" + detections.filter { it.confidence >= 0.48f }.take(4)
                                                            .joinToString { it.unit + "(" + String.format(java.util.Locale.US, "%.2f", it.confidence) + ")" }
                                                            .ifBlank { "nenhuma" })
                                                    .putLong(KEY_UNIT_DETECTOR_AT, detectedAt)
                                                    .apply()
                                            } catch (error: Exception) {
                                                Log.e(TAG, "Opponent ONNX detection failed", error)
                                                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                                    .putString(KEY_UNIT_DETECTOR_STATUS, "Falha no detector: ${error.javaClass.simpleName}: ${error.message ?: "sem detalhes"}".take(180))
                                                    .apply()
                                            } finally {
                                                detectorFrame.recycle()
                                                unitDetectionRunning = false
                                            }
                                        } ?: false
                                        if (!accepted) {
                                            detectorFrame.recycle()
                                            unitDetectionRunning = false
                                        }
                                    }
                                }
                            } else if (analyzeOpponentNow) {
                                updatePilotWaitingStatus(now)
                            }
                            if (runClockOcrNow) {
                                ocrRunning = true
                                try {
                                    matchClockOcr.recognize(bitmap) { clock, recognizedText ->
                                    try {
                                        val at = System.currentTimeMillis()
                                        val edit = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                            .putString(KEY_MATCH_OCR_TEXT, recognizedText)
                                        if (clock != null) {
                                            edit.putInt(KEY_MATCH_REMAINING_SECONDS, clock.remainingSeconds)
                                                .putInt(KEY_MATCH_ELAPSED_SECONDS, clock.elapsedSeconds)
                                                .putFloat(KEY_MATCH_CLOCK_CONFIDENCE, clock.confidence)
                                                .putLong(KEY_MATCH_CLOCK_AT, at)
                                            // Keep OCR readings for diagnostics only. OCR can briefly
                                            // misread the match clock; it must not drive elixir math.
                                            if (!hasStartedMatch && clock.confidence >= MIN_CLOCK_CONFIDENCE) {
                                                // Start on the first valid clock read instead of waiting
                                                // for a second OCR cycle (which added nearly two seconds).
                                                // The OCR parser already restricts candidates to the timer HUD.
                                                val realtimeNow = SystemClock.elapsedRealtime()
                                                val elapsedMs = clock.elapsedSeconds.coerceIn(0, 180) * 1_000L
                                                captureStartedRealtimeMs = realtimeNow - elapsedMs
                                                // Start the opponent-elixir timeline at the actual match clock,
                                                // not when screen capture was enabled in a menu or lobby.
                                                enemyElixirTracker.reset()
                                                enemyElixirTracker.startMatch(at)
                                                enemyElixirTracker.currentAtElapsedMillis(elapsedMs, at)
                                                hasStartedMatch = true
                                                matchClockSynchronizer.observe(
                                                    clock.elapsedSeconds, clock.confidence, realtimeNow
                                                )
                                                Log.i(TAG, "Match clock anchored on first confident OCR reading at " + clock.elapsedSeconds + "s")
                                            }
                                        }
                                        edit.apply()
                                    } finally {
                                        bitmap.recycle()
                                        ocrRunning = false
                                    }
                                    }
                                } catch (error: Exception) {
                                    ocrRunning = false
                                    try { bitmap.recycle() } catch (_: Exception) {}
                                    Log.e(TAG, "Could not schedule match-clock OCR", error)
                                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                        .putString(KEY_MATCH_OCR_TEXT, "Falha ao iniciar OCR: ${error.javaClass.simpleName}")
                                        .apply()
                                }
                            } else {
                                bitmap.recycle()
                            }
                        }
                    }
                    if (diagnostics != null) {
                        frameCount += 1
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putLong(KEY_FRAME_COUNT, frameCount)
                            .putLong(KEY_LAST_FRAME_AT, now)
                            .putInt(KEY_FRAME_WIDTH, diagnostics.width)
                            .putInt(KEY_FRAME_HEIGHT, diagnostics.height)
                            .putInt(KEY_AVG_RED, diagnostics.red)
                            .putInt(KEY_AVG_GREEN, diagnostics.green)
                            .putInt(KEY_AVG_BLUE, diagnostics.blue)
                            .putInt(KEY_TOP_BRIGHTNESS, diagnostics.topBrightness)
                            .putInt(KEY_MIDDLE_BRIGHTNESS, diagnostics.middleBrightness)
                            .putInt(KEY_BOTTOM_BRIGHTNESS, diagnostics.bottomBrightness)
                            .putInt(KEY_FRAME_SAMPLES, diagnostics.samples)
                            .apply()
                    }
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_CAPTURE_ACTIVE, true)
                        .apply()
                }
            } catch (error: Exception) {
                Log.e(TAG, "Minimal frame capture failed", error)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_CAPTURE_ERROR, error.javaClass.simpleName + ": " + (error.message ?: "sem detalhes"))
                    .putBoolean(KEY_CAPTURE_ACTIVE, false)
                    .apply()
            } finally {
                try { image?.close() } catch (_: Exception) {}
            }
        }, handler)
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "ArenaAI-Screen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
        // OCR and the opponent unit detector are active; tactical card selection remains separate.
        showElixirOverlay()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_CAPTURE_ACTIVE, true)
            .putLong(KEY_FRAME_COUNT, 0L)
            .apply()
    }

    private fun hasFreshBattleInputs(nowMs: Long): Boolean {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val hand = prefs.getString(KEY_HAND_CARDS, "").orEmpty()
        val handAt = prefs.getLong(KEY_HAND_CARDS_AT, 0L)
        val elixirAt = prefs.getLong(KEY_OWN_ELIXIR_AT, 0L)
        val confidence = prefs.getFloat(KEY_OWN_ELIXIR_CONFIDENCE, 0f)
        val recognizedSlots = hand.split('|').count { part ->
            part.contains("slot=") && Regex("""\(\d{2,3}%\)""").containsMatchIn(part)
        }
        return recognizedSlots >= 2 &&
            nowMs - handAt in 0L..HAND_DATA_MAX_AGE_MS &&
            nowMs - elixirAt in 0L..OWN_ELIXIR_MAX_AGE_MS &&
            confidence >= MIN_OWN_ELIXIR_CONFIDENCE
    }

    private fun updatePilotWaitingStatus(nowMs: Long) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_AUTO_PLAY_ENABLED, false)) return
        val handAt = prefs.getLong(KEY_HAND_CARDS_AT, 0L)
        val hand = prefs.getString(KEY_HAND_CARDS, "").orEmpty()
        val elixirAt = prefs.getLong(KEY_OWN_ELIXIR_AT, 0L)
        val elixirConfidence = prefs.getFloat(KEY_OWN_ELIXIR_CONFIDENCE, 0f)
        val status = when {
            hand.isBlank() || nowMs - handAt !in 0L..HAND_DATA_MAX_AGE_MS ->
                "Piloto ligado, bloqueado: aguardando reconhecer ao menos duas cartas da sua mão."
            elixirAt <= 0L || nowMs - elixirAt !in 0L..OWN_ELIXIR_MAX_AGE_MS ||
                elixirConfidence < MIN_OWN_ELIXIR_CONFIDENCE ->
                "Piloto ligado, bloqueado: aguardando leitura recente e confiável do seu elixir."
            else ->
                "Piloto ligado: aguardando confirmação de que a partida começou."
        }
        if (prefs.getString(KEY_AUTO_PLAY_STATUS, "") != status) {
            prefs.edit().putString(KEY_AUTO_PLAY_STATUS, status).apply()
        }
    }

    private fun updateTacticalSuggestion(detections: List<EnemyUnitDetection>, nowMs: Long) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val autoEnabled = prefs.getBoolean(KEY_AUTO_PLAY_ENABLED, false)
        val handAt = prefs.getLong(KEY_HAND_CARDS_AT, 0L)
        val handSummary = prefs.getString(KEY_HAND_CARDS, "").orEmpty()
        val elixirAt = prefs.getLong(KEY_OWN_ELIXIR_AT, 0L)
        val elixirConfidence = prefs.getFloat(KEY_OWN_ELIXIR_CONFIDENCE, 0f)
        if (handSummary.isBlank() || nowMs - handAt !in 0L..HAND_DATA_MAX_AGE_MS) {
            prefs.edit()
                .putString(KEY_MOVE_SUGGESTION, "Aguardando reconhecimento confiável das cartas da mão.")
                .putString(KEY_AUTO_PLAY_STATUS, if (autoEnabled) "Piloto ligado, bloqueado: cartas da mão não reconhecidas ou leitura antiga." else "Piloto automático desligado.")
                .apply()
            return
        }
        if (elixirAt <= 0L || nowMs - elixirAt !in 0L..OWN_ELIXIR_MAX_AGE_MS ||
            elixirConfidence < MIN_OWN_ELIXIR_CONFIDENCE) {
            prefs.edit()
                .putString(KEY_MOVE_SUGGESTION, "Cartas reconhecidas; aguardando leitura confiável do seu elixir.")
                .putString(KEY_AUTO_PLAY_STATUS, if (autoEnabled) "Piloto ligado, bloqueado: leitura do seu elixir ausente, antiga ou com baixa confiança." else "Piloto automático desligado.")
                .apply()
            return
        }
        val ownElixir = prefs.getInt(KEY_OWN_ELIXIR, 0)
        val remaining = prefs.getInt(KEY_MATCH_REMAINING_SECONDS, 180)
        val state = BattleStateAssembler.assemble(ownElixir, handSummary, detections, remaining)
        if (state.availableCards.isEmpty()) {
            prefs.edit()
                .putString(KEY_MOVE_SUGGESTION, "As cartas detectadas ainda não têm identificação/custo validado.")
                .putString(KEY_AUTO_PLAY_STATUS, if (autoEnabled) "Piloto ligado, bloqueado: nenhuma carta da mão tem identificação e custo válidos." else "Piloto automático desligado.")
                .apply()
            return
        }
        val move = tacticalEngine.chooseMove(state)
        val cardText = move.card?.let { "${it.name} (${it.elixirCost})" } ?: "aguardar"
        val message = "${move.kind.name} | $cardText | rota ${move.lane.name} | ${move.reason}"
        prefs.edit().putString(KEY_MOVE_SUGGESTION, message).putLong(KEY_MOVE_SUGGESTION_AT, nowMs).apply()

        // Automatic gestures are opt-in and require a confirmed live match as well
        // as fresh, high-confidence inputs. Never play from a lobby/menu screen.
        if (autoEnabled && !hasStartedMatch) {
            prefs.edit().putString(KEY_AUTO_PLAY_STATUS, "Piloto ligado: aguardando confirmação do início da partida.").apply()
            return
        }
        val freshElixir = nowMs - elixirAt in 0L..OWN_ELIXIR_MAX_AGE_MS
        val strongInputs = elixirConfidence >= AUTO_PLAY_MIN_ELIXIR_CONFIDENCE &&
            freshElixir && nowMs - handAt in 0L..HAND_DATA_MAX_AGE_MS
        val validMove = move.card != null && move.card.slot in 0..3 &&
            move.kind != com.arenaai.clash.engine.ActionKind.SAVE_ELIXIR &&
            move.score >= AUTO_PLAY_MIN_MOVE_SCORE
        if (autoEnabled && strongInputs && validMove && nowMs - lastAutoPlayAt >= AUTO_PLAY_COOLDOWN_MS) {
            val defense = move.kind == com.arenaai.clash.engine.ActionKind.DEFEND
            val sent = ArenaAccessibilityService.playCard(move.card!!.slot, move.lane.name, defense)
            if (sent) {
                lastAutoPlayAt = nowMs
                prefs.edit().putString(KEY_AUTO_PLAY_STATUS, "Toque enviado: ${move.card.name}, rota ${move.lane.name}.").apply()
            } else {
                prefs.edit().putString(KEY_AUTO_PLAY_STATUS, "Piloto ligado, aguardando Serviço de Acessibilidade ativo dentro do Clash Royale.").apply()
            }
        } else if (!autoEnabled) {
            prefs.edit().putString(KEY_AUTO_PLAY_STATUS, "Piloto automático desligado.").apply()
        } else if (!strongInputs) {
            prefs.edit().putString(KEY_AUTO_PLAY_STATUS, "Piloto ligado, bloqueado: dados de elixir/cartas não passaram na validação de confiança.").apply()
        } else if (!validMove) {
            prefs.edit().putString(KEY_AUTO_PLAY_STATUS, "Piloto ligado: sem jogada válida agora (carta, custo, reserva ou pontuação).").apply()
        }
    }

    /** Runs the existing local card classifier off the capture thread. */
    private fun scheduleHandCardRecognition(frame: Bitmap, nowMs: Long) {
        if (nowMs - lastHandDetectionAt < HAND_CARD_INTERVAL_MS || handDetectionRunning) return
        val worker = handDetectorHandler ?: return
        val copy = try {
            frame.copy(Bitmap.Config.ARGB_8888, false)
        } catch (error: Exception) {
            Log.w(TAG, "Could not copy frame for hand-card recognition", error)
            null
        } ?: return

        lastHandDetectionAt = nowMs
        handDetectionRunning = true
        val accepted = worker.post {
            try {
                val recognizer = handCardRecognizer ?: HandCardRecognizer().also {
                    handCardRecognizer = it
                }
                if (!handModelInitAttempted) {
                    handModelInitAttempted = true
                    val ready = recognizer.initialize(this)
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_HAND_MODEL_READY, ready)
                        .apply()
                }
                if (recognizer.isReady) {
                    val cards = recognizer.recognize(copy).sortedBy { it.slot }
                    val summary = cards.joinToString(" | ") {
                        "slot=${it.slot}:${it.name} (${(it.confidence * 100).toInt()}%)"
                    }
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_HAND_CARDS, summary)
                        .putLong(KEY_HAND_CARDS_AT, System.currentTimeMillis())
                        .apply()
                }
            } catch (error: Exception) {
                Log.e(TAG, "Hand-card recognition failed", error)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_HAND_MODEL_READY, false)
                    .putString(KEY_HAND_CARDS, "")
                    .apply()
            } finally {
                copy.recycle()
                handDetectionRunning = false
            }
        }
        if (!accepted) {
            copy.recycle()
            handDetectionRunning = false
        }
    }

    private fun startElixirTicker() {
        if (elixirTickerRunning) return
        elixirTickerRunning = true
        mainHandler.removeCallbacks(elixirTicker)
        mainHandler.post(elixirTicker)
    }

    private fun stopElixirTicker() {
        elixirTickerRunning = false
        mainHandler.removeCallbacks(elixirTicker)
    }

    private fun showElixirOverlay() {
        if (!Settings.canDrawOverlays(this) || overlayView != null) return
        mainHandler.post {
            if (overlayView != null || !Settings.canDrawOverlays(this)) return@post
            try {
                val density = resources.displayMetrics.density
                fun dp(value: Int) = (value * density).toInt()

                val title = TextView(this).apply {
                    text = "ELIXIR RIVAL"
                    textSize = 13f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                val progress = ProgressBar(
                    this,
                    null,
                    android.R.attr.progressBarStyleHorizontal
                ).apply {
                    max = 1000
                    progress = 0
                    progressTintList = ColorStateList.valueOf(Color.rgb(190, 65, 235))
                    progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(75, 55, 88))
                }
                val amount = TextView(this).apply {
                    text = "-- / 10"
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(9), 0, 0, 0)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                val barRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(progress, LinearLayout.LayoutParams(0, dp(13), 1f))
                    addView(amount, LinearLayout.LayoutParams(dp(88), dp(28)))
                }
                val panel = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    background = GradientDrawable().apply {
                        setColor(Color.argb(235, 18, 24, 42))
                        cornerRadius = dp(13).toFloat()
                        setStroke(dp(1), Color.rgb(190, 65, 235))
                    }
                    addView(title, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(22)
                    ))
                    addView(barRow, LinearLayout.LayoutParams(
                        dp(205), dp(32)
                    ))
                    val autoButton = Button(this@ScreenCaptureService).apply {
                        textSize = 12f
                        isAllCaps = true
                        setPadding(dp(8), 0, dp(8), 0)
                        setOnClickListener {
                            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                            val enabled = !prefs.getBoolean(KEY_AUTO_PLAY_ENABLED, false)
                            prefs.edit()
                                .putBoolean(KEY_AUTO_PLAY_ENABLED, enabled)
                                .putString(KEY_AUTO_PLAY_STATUS, if (enabled) "Piloto ligado; aguardando dados confiáveis da partida." else "Piloto automático desligado.")
                                .apply()
                            updateAutoPlayButton(enabled)
                        }
                    }
                    overlayAutoButton = autoButton
                    addView(autoButton, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(42)
                    ))
                    updateAutoPlayButton(getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getBoolean(KEY_AUTO_PLAY_ENABLED, false))
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    x = 18
                    y = 190
                }
                val manager = getSystemService(WINDOW_SERVICE) as WindowManager
                manager.addView(panel, params)
                windowManager = manager
                overlayView = panel
                overlayProgress = progress
                overlayAmount = amount
            } catch (error: Exception) {
                Log.e(TAG, "Could not show elixir overlay", error)
                overlayView = null
                overlayProgress = null
                overlayAmount = null
            }
        }
    }

    private fun updateElixirOverlay(amount: Float, observedPlays: Int) {
        mainHandler.post {
            // Show the live estimate from the start of the match. Waiting for
            // the first detected enemy card hid the initial elixir regeneration.
            val safeAmount = amount.coerceIn(0f, 10f)
            overlayProgress?.progress = (safeAmount * 100f).toInt()
            overlayAmount?.text = String.format(
                java.util.Locale.US, "%.1f / 10", safeAmount
            )
            updateAutoPlayButton(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(KEY_AUTO_PLAY_ENABLED, false))
        }
    }

    private fun updateAutoPlayButton(enabled: Boolean) {
        mainHandler.post {
            overlayAutoButton?.apply {
                text = if (enabled) "PARAR PILOTO AUTOMÁTICO" else "INICIAR PILOTO AUTOMÁTICO"
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(if (enabled) Color.rgb(190, 55, 65) else Color.rgb(35, 145, 100))
                    cornerRadius = 10f * resources.displayMetrics.density
                }
                isEnabled = true
            }
        }
    }

    private fun removeElixirOverlay() {
        mainHandler.post {
            try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
            overlayView = null
            overlayProgress = null
            overlayAmount = null
            overlayAutoButton = null
            windowManager = null
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val sourceWidth = image.width
        val sourceHeight = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (sourceWidth <= 0 || sourceHeight <= 0 || pixelStride < 4) return null

        // Downsample before allocating pixels to keep memory use low on phones.
        val scale = minOf(1f, 960f / maxOf(sourceWidth, sourceHeight))
        val width = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).toInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        val source = plane.buffer
        for (y in 0 until height) {
            val sourceY = (y / scale).toInt().coerceIn(0, sourceHeight - 1)
            val row = sourceY * rowStride
            for (x in 0 until width) {
                val sourceX = (x / scale).toInt().coerceIn(0, sourceWidth - 1)
                val index = row + sourceX * pixelStride
                if (index + 3 >= source.limit()) continue
                val r = source.get(index).toInt() and 0xFF
                val g = source.get(index + 1).toInt() and 0xFF
                val b = source.get(index + 2).toInt() and 0xFF
                val a = source.get(index + 3).toInt() and 0xFF
                pixels[y * width + x] = Color.argb(a, r, g, b)
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun stopCapture() {
        if (isStopping) return
        isStopping = true
        stopElixirTicker()
        hasTrustedMatchClock = false
        removeElixirOverlay()
        opponentActivityDetector.reset()
        enemyUnitDeploymentTracker.reset()
        val detectorWorker = detectorHandler
        val detectorLooperThread = detectorThread
        if (detectorWorker != null && detectorLooperThread != null) {
            detectorWorker.post {
                try { onnxOpponentUnitDetector?.close() } catch (_: Exception) {}
                onnxOpponentUnitDetector = null
            }
            detectorLooperThread.quitSafely()
        } else {
            try { onnxOpponentUnitDetector?.close() } catch (_: Exception) {}
            onnxOpponentUnitDetector = null
        }
        detectorHandler = null
        detectorThread = null
        val handWorker = handDetectorHandler
        val handThread = handDetectorThread
        if (handWorker != null && handThread != null) {
            handWorker.post {
                try { handCardRecognizer?.close() } catch (_: Exception) {}
                handCardRecognizer = null
            }
            handThread.quitSafely()
        } else {
            try { handCardRecognizer?.close() } catch (_: Exception) {}
            handCardRecognizer = null
        }
        handDetectorHandler = null
        handDetectorThread = null
        handDetectionRunning = false
        try { matchClockOcr.close() } catch (_: Exception) {}
        try { ownElixirOcr.close() } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        val activeProjection = projection
        projection = null
        try { activeProjection?.unregisterCallback(projectionCallback) } catch (_: Exception) {}
        try { activeProjection?.stop() } catch (_: Exception) {}
        workerThread?.quitSafely()
        workerThread = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_CAPTURE_ACTIVE, false)
            .putBoolean(KEY_AUTO_PLAY_ENABLED, false)
            .putString(KEY_AUTO_PLAY_STATUS, "Captura parada; piloto automático desligado.")
            .apply()
        updateAutoPlayButton(false)
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Captura Arena AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Arena AI")
                .setContentText("Captura de tela autorizada ativa")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Arena AI")
                .setContentText("Captura de tela autorizada ativa")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.arenaai.clash.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        const val PREFS = "arena_capture"
        const val KEY_CAPTURE_ACTIVE = "capture_active"
        const val KEY_CAPTURE_ERROR = "capture_error"
        private const val TAG = "ArenaCaptureService"
        const val KEY_FRAME_COUNT = "frame_count"
        const val KEY_LAST_FRAME_AT = "last_frame_at"
        const val KEY_FRAME_WIDTH = "frame_width"
        const val KEY_FRAME_HEIGHT = "frame_height"
        const val KEY_AVG_RED = "avg_red"
        const val KEY_AVG_GREEN = "avg_green"
        const val KEY_AVG_BLUE = "avg_blue"
        const val KEY_TOP_BRIGHTNESS = "top_brightness"
        const val KEY_MIDDLE_BRIGHTNESS = "middle_brightness"
        const val KEY_BOTTOM_BRIGHTNESS = "bottom_brightness"
        const val KEY_FRAME_SAMPLES = "frame_samples"
        const val KEY_REGION_BRIGHTNESS_PREFIX = "region_brightness_"
        const val KEY_ELIXIR_FOUND = "elixir_candidate_found"
        const val KEY_ELIXIR_CANDIDATE = "elixir_candidate"
        const val KEY_ELIXIR_CONFIDENCE = "elixir_confidence"
        const val KEY_OCR_AT = "elixir_ocr_at"
        const val KEY_MATCH_REMAINING_SECONDS = "match_remaining_seconds"
        const val KEY_MATCH_OCR_TEXT = "match_ocr_text"
        const val KEY_MATCH_ELAPSED_SECONDS = "match_elapsed_seconds"
        const val KEY_MATCH_CLOCK_CONFIDENCE = "match_clock_confidence"
        const val KEY_MATCH_CLOCK_AT = "match_clock_at"
        const val KEY_ENEMY_ELIXIR_ESTIMATE = "enemy_elixir_estimate"
        const val KEY_ENEMY_ELIXIR_CONFIDENCE = "enemy_elixir_confidence"
        const val KEY_ENEMY_PLAYS_OBSERVED = "enemy_plays_observed"
        const val KEY_ENEMY_ELIXIR_AT = "enemy_elixir_at"
        const val KEY_HAND_CARDS = "hand_cards"
        const val KEY_HAND_CARDS_AT = "hand_cards_at"
        const val KEY_HAND_MODEL_READY = "hand_model_ready"
        const val KEY_OWN_ELIXIR = "own_elixir"
        const val KEY_OWN_ELIXIR_CONFIDENCE = "own_elixir_confidence"
        const val KEY_OWN_ELIXIR_AT = "own_elixir_at"
        const val KEY_MOVE_SUGGESTION = "move_suggestion"
        const val KEY_MOVE_SUGGESTION_AT = "move_suggestion_at"
        const val KEY_AUTO_PLAY_ENABLED = "auto_play_enabled"
        const val KEY_AUTO_PLAY_STATUS = "auto_play_status"
        private const val AUTO_PLAY_MIN_ELIXIR_CONFIDENCE = 0.55f
        private const val AUTO_PLAY_MIN_MOVE_SCORE = 0.30
        private const val AUTO_PLAY_COOLDOWN_MS = 1_800L
        const val KEY_OPPONENT_ACTIVITY = "opponent_activity"
        const val KEY_OPPONENT_ACTIVITY_AT = "opponent_activity_at"
        const val KEY_OPPONENT_VISUAL_EVENTS = "opponent_visual_events"
        const val KEY_UNIT_DETECTOR_STATUS = "unit_detector_status"
        const val KEY_UNIT_DETECTOR_AT = "unit_detector_at"
        private const val MIN_CLOCK_CONFIDENCE = 0.40f
        private const val MIN_OWN_ELIXIR_CONFIDENCE = 0.55f
        private const val OWN_ELIXIR_MAX_AGE_MS = 2_500L
        private const val HAND_DATA_MAX_AGE_MS = 3_000L
        private const val OPPONENT_ANALYSIS_INTERVAL_MS = 160L
        private const val UNIT_DETECTION_INTERVAL_MS = 180L
        private const val HAND_CARD_INTERVAL_MS = 900L
        private const val OCR_INTERVAL_MS = 650L
        private const val CHANNEL_ID = "arena_capture"
        private const val NOTIFICATION_ID = 7401
    }
}
