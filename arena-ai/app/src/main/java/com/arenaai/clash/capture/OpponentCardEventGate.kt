package com.arenaai.clash.capture

import com.arenaai.clash.engine.CardElixirCosts

/**
 * Converts enemy-side object-detector labels into known Clash Royale card costs.
 *
 * The detector may report the same troop in many consecutive frames. This gate
 * accepts a high-confidence enemy detection once per class/location window so
 * a future frame detector cannot subtract elixir on every frame.
 *
 * This class does not perform image recognition; it only validates and
 * debounces detections supplied by a vision model.
 */
class OpponentCardEventGate(
    private val minimumConfidence: Float = 0.70f,
    private val duplicateWindowMs: Long = 2_200L,
    private val locationCellPx: Int = 72
) {
    data class Detection(
        val classLabel: String,
        val confidence: Float,
        val centerX: Int,
        val centerY: Int
    )

    data class PlayEvent(
        val cardLabel: String,
        val elixirCost: Int,
        val detectedAtMs: Long
    )

    private val lastAcceptedAt = mutableMapOf<String, Long>()

    init {
        require(minimumConfidence in 0f..1f)
        require(duplicateWindowMs > 0L)
        require(locationCellPx > 0)
    }

    @Synchronized
    fun accept(detection: Detection, nowMs: Long): PlayEvent? {
        if (detection.confidence < minimumConfidence) return null

        val raw = detection.classLabel.trim().lowercase()
        if (!raw.startsWith("enemy_")) return null

        val card = canonicalCardLabel(raw.removePrefix("enemy_")) ?: return null
        val cost = CardElixirCosts.costFor(card) ?: return null

        val cellX = detection.centerX.coerceAtLeast(0) / locationCellPx
        val cellY = detection.centerY.coerceAtLeast(0) / locationCellPx
        val key = "$card:$cellX:$cellY"
        val previous = lastAcceptedAt[key]
        if (previous != null && nowMs >= previous && nowMs - previous < duplicateWindowMs) {
            return null
        }

        // A regressing timestamp must not unlock a duplicate event.
        if (previous != null && nowMs < previous) return null
        lastAcceptedAt[key] = nowMs
        lastAcceptedAt.entries.removeAll { nowMs - it.value > duplicateWindowMs * 3 }
        return PlayEvent(card, cost, nowMs)
    }

    @Synchronized
    fun reset() {
        lastAcceptedAt.clear()
    }

    private fun canonicalCardLabel(raw: String): String? {
        val normalized = raw.replace('_', '-').replace(Regex("-+"), "-")
        val aliases = mapOf(
            "archer" to "archers",
            "arrow" to "arrows",
            "barbarian" to "barbarians",
            "bat" to "bats",
            "bombtower" to "bomb-tower",
            "electrogiant" to "electro-giant",
            "elixirgolem" to "elixir-golem",
            "goblin" to "goblins",
            "guard" to "guards",
            "hog" to "hog-rider",
            "infernodragon" to "inferno-dragon",
            "minion" to "minions",
            "ramrider" to "ram-rider",
            "rascalboy" to "rascals",
            "rascalgirl" to "rascals",
            "royale-giant" to "royal-giant",
            "royalghost" to "royal-ghost",
            "skeleton" to "skeletons",
            "spear-goblin" to "spear-goblins",
            "wallbreaker" to "wall-breakers",
            "zappy" to "zappies"
        )
        return aliases[normalized] ?: normalized.takeIf {
            CardElixirCosts.costFor(it) != null
        }
    }
}
