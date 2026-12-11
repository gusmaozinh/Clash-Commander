package com.arenaai.clash.engine

/**
 * Estimates the opponent's elixir from observed card-play events.
 * This class does not detect cards by itself: the vision layer must call
 * recordOpponentPlay only after it has identified an opponent card.
 */
class EnemyElixirTracker(
    private val singleElixirMs: Long = 2_800L,
    private val doubleElixirMs: Long = 1_400L,
    private val tripleElixirMs: Long = 900L
) {
    data class Estimate(
        val amount: Double,
        val confidence: Float,
        val observedPlays: Int,
        val lastUpdatedAt: Long
    )

    private var amount = 5.0
    private var lastUpdateAt = 0L
    private var observedPlays = 0
    private var initialized = false

    @Synchronized
    fun startMatch(now: Long = System.currentTimeMillis()) {
        amount = 5.0
        lastUpdateAt = now
        observedPlays = 0
        initialized = true
    }

    /**
     * Advance regeneration and subtract the cost of a card that vision
     * positively identified as played by the opponent.
     */
    @Synchronized
    fun recordOpponentPlay(
        elixirCost: Int,
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate {
        require(elixirCost in 1..10)
        if (!initialized) startMatch(now)
        regenerate(now, matchElapsedSeconds)
        amount = (amount - elixirCost).coerceAtLeast(0.0)
        observedPlays += 1
        return snapshot(now)
    }

    @Synchronized
    fun current(
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate {
        if (!initialized) startMatch(now)
        regenerate(now, matchElapsedSeconds)
        return snapshot(now)
    }

    @Synchronized
    fun reset() {
        amount = 5.0
        lastUpdateAt = 0L
        observedPlays = 0
        initialized = false
    }

    private fun regenerate(now: Long, matchElapsedSeconds: Int) {
        if (lastUpdateAt == 0L) {
            lastUpdateAt = now
            return
        }
        val elapsedMs = (now - lastUpdateAt).coerceAtLeast(0L)
        val period = when {
            matchElapsedSeconds >= 240 -> tripleElixirMs
            matchElapsedSeconds >= 120 -> doubleElixirMs
            else -> singleElixirMs
        }
        amount = (amount + elapsedMs.toDouble() / period.toDouble()).coerceAtMost(10.0)
        lastUpdateAt = now
    }

    private fun snapshot(now: Long) = Estimate(
        amount = amount.coerceIn(0.0, 10.0),
        confidence = if (observedPlays == 0) 0.15f else 0.45f,
        observedPlays = observedPlays,
        lastUpdatedAt = now
    )
}
