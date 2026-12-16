package com.arenaai.clash.capture

import com.arenaai.clash.engine.EnemyElixirTracker

/**
 * Joins positively classified enemy detections to the elixir ledger.
 *
 * The vision model must supply enemy-prefixed class labels and screen
 * coordinates. The gate rejects allies, unknown labels, weak detections and
 * repeated frame detections before any elixir is deducted.
 */
class OpponentPlayProcessor(
    private val eventGate: OpponentCardEventGate = OpponentCardEventGate(),
    private val elixirTracker: EnemyElixirTracker = EnemyElixirTracker()
) {
    data class Result(
        val acceptedPlays: List<OpponentCardEventGate.PlayEvent>,
        val estimate: EnemyElixirTracker.Estimate
    )

    fun startMatch(nowMs: Long = System.currentTimeMillis()) {
        eventGate.reset()
        elixirTracker.startMatch(nowMs)
    }

    @Synchronized
    fun process(
        detections: List<OpponentCardEventGate.Detection>,
        matchElapsedMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Result {
        val accepted = detections.mapNotNull { eventGate.accept(it, nowMs) }
        var estimate = elixirTracker.currentAtElapsedMillis(matchElapsedMs, nowMs)
        accepted.forEach { event ->
            estimate = elixirTracker.recordOpponentPlayAtElapsedMillis(
                event.elixirCost,
                matchElapsedMs,
                nowMs
            )
        }
        return Result(accepted, estimate)
    }

    @Synchronized
    fun reset() {
        eventGate.reset()
        elixirTracker.reset()
    }
}
