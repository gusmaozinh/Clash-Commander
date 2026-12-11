package com.arenaai.clash.engine

/**
 * Estimates opponent elixir from positively identified opponent card-play events.
 * This class does not detect cards by itself; the vision layer must call
 * recordOpponentPlay only after identifying an opponent card.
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
    private var lastMatchElapsedSeconds = 0
    private var observedPlays = 0
    private var initialized = false

    init {
        require(singleElixirMs > 0L && doubleElixirMs > 0L && tripleElixirMs > 0L)
    }

    @Synchronized
    fun startMatch(now: Long = System.currentTimeMillis()) {
        amount = 5.0
        lastUpdateAt = now
        lastMatchElapsedSeconds = 0
        observedPlays = 0
        initialized = true
    }

    /**
     * Call only when vision has positively identified a card played by the opponent.
     * The elapsed match time is measured from the start of the battle.
     */
    @Synchronized
    fun recordOpponentPlay(
        elixirCost: Int,
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate {
        require(elixirCost in 1..10)
        advance(matchElapsedSeconds, now)
        amount = (amount - elixirCost).coerceAtLeast(0.0)
        observedPlays += 1
        return snapshot(now)
    }

    @Synchronized
    fun current(
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate {
        advance(matchElapsedSeconds, now)
        return snapshot(now)
    }

    @Synchronized
    fun reset() {
        amount = 5.0
        lastUpdateAt = 0L
        lastMatchElapsedSeconds = 0
        observedPlays = 0
        initialized = false
    }

    private fun advance(matchElapsedSeconds: Int, now: Long) {
        val safeMatchTime = matchElapsedSeconds.coerceAtLeast(0)
        if (!initialized) {
            startMatch(now)
            lastMatchElapsedSeconds = safeMatchTime
            return
        }

        val elapsedMs = (now - lastUpdateAt).coerceAtLeast(0L)
        if (elapsedMs == 0L) {
            lastMatchElapsedSeconds = maxOf(lastMatchElapsedSeconds, safeMatchTime)
            return
        }

        // Split regeneration at the 2x and 3x boundaries so a delayed frame
        // cannot apply the new rate to the entire preceding interval.
        val previousMatchTime = lastMatchElapsedSeconds
        val matchDelta = (safeMatchTime - previousMatchTime).coerceAtLeast(0)
        val fromMs = (elapsedMs - matchDelta * 1_000L).coerceAtLeast(0L)
        val singlePart = (120 - previousMatchTime).coerceAtLeast(0).coerceAtMost(matchDelta)
        val doublePart = (240 - maxOf(previousMatchTime, 120)).coerceAtLeast(0)
            .coerceAtMost((matchDelta - singlePart).coerceAtLeast(0))
        val triplePart = (matchDelta - singlePart - doublePart).coerceAtLeast(0)

        val singleMs = fromMs + singlePart * 1_000L
        val doubleMs = doublePart * 1_000L
        val tripleMs = triplePart * 1_000L
        val regenerated = singleMs.toDouble() / singleElixirMs +
            doubleMs.toDouble() / doubleElixirMs +
            tripleMs.toDouble() / tripleElixirMs

        // If elapsed wall time and match clock differ, use the observed wall time
        // at the current phase as a conservative fallback for the unmatched tail.
        val accountedMs = singleMs + doubleMs + tripleMs
        val unmatchedMs = (elapsedMs - accountedMs).coerceAtLeast(0L)
        val fallbackPeriod = when {
            safeMatchTime >= 240 -> tripleElixirMs
            safeMatchTime >= 120 -> doubleElixirMs
            else -> singleElixirMs
        }
        amount = (amount + regenerated + unmatchedMs.toDouble() / fallbackPeriod).coerceAtMost(10.0)
        lastUpdateAt = now
        lastMatchElapsedSeconds = maxOf(previousMatchTime, safeMatchTime)
    }

    private fun snapshot(now: Long) = Estimate(
        amount = amount.coerceIn(0.0, 10.0),
        // This is a simple event-count indicator, not a statistically calibrated probability.
        confidence = when {
            observedPlays == 0 -> 0.15f
            observedPlays < 3 -> 0.30f
            else -> 0.45f
        },
        observedPlays = observedPlays,
        lastUpdatedAt = now
    )
}
