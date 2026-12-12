package com.arenaai.clash.engine

/**
 * Estimates opponent elixir from positively identified opponent card-play events.
 * This class does not detect cards by itself; the vision layer must call
 * recordOpponentPlay only after identifying an opponent card.
 *
 * Regeneration is driven by the in-game elapsed clock, never by wall-clock time.
 * This prevents paused screens, delayed frames, and app backgrounding from
 * incorrectly granting elixir to the opponent.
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
     * Records a positively identified opponent card using the classifier's label.
     * Unknown labels are ignored instead of subtracting a guessed cost.
     */
    @Synchronized
    fun recordOpponentPlay(
        modelCardLabel: String,
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate? {
        val cost = CardElixirCosts.costFor(modelCardLabel) ?: return null
        return recordOpponentPlay(cost, matchElapsedSeconds, now)
    }

    /** Call only after vision positively identifies an opponent card and its cost. */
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

        // The match clock is authoritative. Repeated or regressing OCR readings
        // must never create extra regeneration or move the baseline backwards.
        if (safeMatchTime <= lastMatchElapsedSeconds) {
            lastUpdateAt = now
            return
        }

        val intervalStart = lastMatchElapsedSeconds * 1_000L
        val intervalEnd = safeMatchTime * 1_000L

        fun overlap(start: Long, end: Long): Long =
            (minOf(intervalEnd, end) - maxOf(intervalStart, start)).coerceAtLeast(0L)

        val singleMs = overlap(0L, 120_000L)
        // Standard match: 1x for the first 2 minutes, 2x for the final
        // regulation minute, then 3x during overtime (elapsed >= 180s).
        val doubleMs = overlap(120_000L, 180_000L)
        val tripleMs = overlap(180_000L, Long.MAX_VALUE)

        val regenerated = singleMs.toDouble() / singleElixirMs +
            doubleMs.toDouble() / doubleElixirMs +
            tripleMs.toDouble() / tripleElixirMs

        amount = (amount + regenerated).coerceAtMost(10.0)
        lastMatchElapsedSeconds = safeMatchTime
        lastUpdateAt = now
    }

    private fun snapshot(now: Long) = Estimate(
        amount = amount.coerceIn(0.0, 10.0),
        // Event-count indicator only; not a statistically calibrated probability.
        confidence = when {
            observedPlays == 0 -> 0.15f
            observedPlays < 3 -> 0.30f
            else -> 0.45f
        },
        observedPlays = observedPlays,
        lastUpdatedAt = now
    )
}
