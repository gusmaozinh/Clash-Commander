package com.yoyostudios.clashcompanion.strategy

/** Immutable, timestamped state shared by vision, elixir, and strategy components. */
data class ArenaPoint(val x: Float, val y: Float) {
    init { require(x in 0f..1f && y in 0f..1f) { "Arena coordinates must be normalized" } }
}
enum class UnitRole { WIN_CONDITION, TANK, SUPPORT, SWARM, BUILDING, SPELL, UNKNOWN }
data class TrackedUnit(
    val trackId: String, val cardKey: String?, val role: UnitRole = UnitRole.UNKNOWN,
    val position: ArenaPoint, val confidence: Float, val firstSeenAtMs: Long, val lastSeenAtMs: Long
) {
    init { require(trackId.isNotBlank()); require(confidence in 0f..1f); require(firstSeenAtMs <= lastSeenAtMs) }
}
data class CardPlayEvent(
    val eventId: String, val trackId: String, val cardKey: String?, val elixirCost: Int?,
    val position: ArenaPoint?, val timestampMs: Long, val confidence: Float, val confirmed: Boolean
) {
    init { require(eventId.isNotBlank() && trackId.isNotBlank()); require(elixirCost == null || elixirCost >= 0); require(confidence in 0f..1f) }
}
data class ElixirEstimate(
    val minimum: Float, val maximum: Float, val observedAtMs: Long,
    val confidence: Float, val isStale: Boolean = false
) {
    init { require(minimum >= 0f && maximum <= 10f && minimum <= maximum); require(confidence in 0f..1f) }
}
data class Recommendation(
    val cardKey: String?, val alternativeCardKey: String?, val placement: ArenaPoint?,
    val reason: String, val confidence: Float, val enemyCardKey: String?, val generatedAtMs: Long
) {
    init { require(confidence in 0f..1f) }
}
data class BattleState(
    val capturedAtMs: Long, val playerHand: List<String>, val nextCard: String?,
    val playerElixir: ElixirEstimate?, val opponentElixir: ElixirEstimate?,
    val enemyUnits: List<TrackedUnit>, val opponentEvents: List<CardPlayEvent>,
    val matchTimeMs: Long?, val isDoubleElixir: Boolean = false, val isTripleElixir: Boolean = false
)

/** Deduplicates repeated frame detections into one event per tracked unit. */
class OpponentEventTracker(
    private val deduplicationWindowMs: Long = 2_500L,
    private val minimumConfirmationConfidence: Float = 0.75f
) {
    private val lastEmittedAtByTrack = mutableMapOf<String, Long>()
    init { require(deduplicationWindowMs > 0L); require(minimumConfirmationConfidence in 0f..1f) }

    @Synchronized
    fun observe(unit: TrackedUnit, estimatedElixirCost: Int?): CardPlayEvent? {
        if (unit.confidence < minimumConfirmationConfidence || unit.cardKey.isNullOrBlank()) return null
        val previous = lastEmittedAtByTrack[unit.trackId]
        if (previous != null && unit.firstSeenAtMs - previous < deduplicationWindowMs) return null
        lastEmittedAtByTrack[unit.trackId] = unit.firstSeenAtMs
        return CardPlayEvent(
            eventId = unit.trackId + ":" + unit.firstSeenAtMs,
            trackId = unit.trackId, cardKey = unit.cardKey, elixirCost = estimatedElixirCost,
            position = unit.position, timestampMs = unit.firstSeenAtMs,
            confidence = unit.confidence, confirmed = true
        )
    }
    @Synchronized fun clear() = lastEmittedAtByTrack.clear()
}

/**
 * Event-based elixir ledger. Instantiate one ledger per player.
 * Supply the active regeneration interval on every estimate to support phase changes.
 */
class ElixirLedger(
    private val initialElixir: Float, private val startedAtMs: Long, private val maxElixir: Float = 10f
) {
    private val events = linkedMapOf<String, CardPlayEvent>()
    init { require(maxElixir > 0f && initialElixir in 0f..maxElixir) }

    @Synchronized
    fun record(event: CardPlayEvent) {
        if (event.elixirCost == null || event.elixirCost <= 0) return
        events.putIfAbsent(event.eventId, event)
    }

    @Synchronized
    fun estimateAt(nowMs: Long, regenerationMsPerElixir: Long, staleAfterMs: Long = 1_500L): ElixirEstimate {
        require(regenerationMsPerElixir > 0L)
        require(nowMs >= startedAtMs)
        val regenerated = (nowMs - startedAtMs).toFloat() / regenerationMsPerElixir.toFloat()
        var minimum = (initialElixir + regenerated).coerceAtMost(maxElixir)
        var maximum = minimum
        for (event in events.values) {
            if (event.timestampMs > nowMs) continue
            val cost = event.elixirCost?.toFloat() ?: continue
            if (event.confirmed) { minimum -= cost; maximum -= cost } else { minimum -= cost }
        }
        minimum = minimum.coerceIn(0f, maxElixir)
        maximum = maximum.coerceIn(minimum, maxElixir)
        val confidence = if (minimum == maximum) 0.95f else 0.55f
        val latestEventAt = events.values.maxOfOrNull { it.timestampMs } ?: startedAtMs
        return ElixirEstimate(
            minimum = minimum, maximum = maximum, observedAtMs = nowMs, confidence = confidence,
            isStale = nowMs - latestEventAt > staleAfterMs
        )
    }
    @Synchronized fun clear() = events.clear()
}
