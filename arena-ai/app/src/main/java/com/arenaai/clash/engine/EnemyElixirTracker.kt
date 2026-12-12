package com.arenaai.clash.engine

/**
 * Estimates opponent elixir from positively identified opponent card-play events.
 * This class does not detect cards by itself; the vision layer must call
 * recordOpponentPlay only after identifying an opponent card.
 *
 * Match time is tracked in milliseconds so the overlay can update smoothly.
 */
class EnemyElixirTracker(
    private val singleElixirMs: Long = 2_800L,
    private val doubleElixirMs: Long = 1_400L,
    private val tripleElixirMs: Long = 900L,
    private val regenerationDelayMs: Long = 2_800L,
    private val startingElixir: Double = 7.0
) {
    data class Estimate(
        val amount: Double,
        val confidence: Float,
        val observedPlays: Int,
        val lastUpdatedAt: Long
    )

    private var amount = startingElixir
    private var lastUpdateAt = 0L
    private var lastMatchElapsedMs = 0L
    private var observedPlays = 0
    private var initialized = false

    init {
        require(singleElixirMs > 0L && doubleElixirMs > 0L && tripleElixirMs > 0L)
    }

    @Synchronized
    fun startMatch(now: Long = System.currentTimeMillis()) {
        amount = startingElixir
        lastUpdateAt = now
        lastMatchElapsedMs = 0L
        observedPlays = 0
        initialized = true
    }

    @Synchronized
    fun recordOpponentPlay(
        modelCardLabel: String,
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate? {
        val cost = CardElixirCosts.costFor(modelCardLabel) ?: return null
        return recordOpponentPlay(cost, matchElapsedSeconds, now)
    }

    /** Use only after vision positively identifies the opponent card and its cost. */
    @Synchronized
    fun recordOpponentPlay(
        elixirCost: Int,
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate = recordOpponentPlayAtElapsedMillis(
        elixirCost, matchElapsedSeconds.coerceAtLeast(0) * 1_000L, now
    )

    @Synchronized
    fun recordOpponentPlayAtElapsedMillis(
        elixirCost: Int,
        matchElapsedMillis: Long,
        now: Long = System.currentTimeMillis()
    ): Estimate {
        require(elixirCost in 1..10)
        advanceMillis(matchElapsedMillis, now)
        amount = (amount - elixirCost).coerceAtLeast(0.0)
        observedPlays += 1
        return snapshot(now)
    }

    @Synchronized
    fun current(
        matchElapsedSeconds: Int,
        now: Long = System.currentTimeMillis()
    ): Estimate = currentAtElapsedMillis(
        matchElapsedSeconds.coerceAtLeast(0) * 1_000L, now
    )

    @Synchronized
    fun currentAtElapsedMillis(
        matchElapsedMillis: Long,
        now: Long = System.currentTimeMillis()
    ): Estimate {
        advanceMillis(matchElapsedMillis, now)
        return snapshot(now)
    }

    /**
     * Re-anchor the match clock without awarding elixir for the gap between
     * the capture-relative clock and the first trusted OCR reading.
     *
     * The current estimate is preserved; only the time origin is changed.
     */
    @Synchronized
    fun rebaseMatchClock(
        matchElapsedMillis: Long,
        now: Long = System.currentTimeMillis()
    ) {
        val safeMatchTime = matchElapsedMillis.coerceAtLeast(0L)
        if (!initialized) {
            startMatch(now)
        }
        // Never move the logical clock backwards. Most importantly, do not
        // call advanceMillis here: a late OCR correction must not create a
        // sudden regeneration jump (for example, 0 -> 6 elixir).
        lastMatchElapsedMs = maxOf(lastMatchElapsedMs, safeMatchTime)
        lastUpdateAt = now
        initialized = true
    }

    @Synchronized
    fun reset() {
        amount = 5.0
        lastUpdateAt = 0L
        lastMatchElapsedMs = 0L
        observedPlays = 0
        initialized = false
    }

    private fun advanceMillis(matchElapsedMillis: Long, now: Long) {
        val safeMatchTime = matchElapsedMillis.coerceAtLeast(0L)
        if (!initialized) {
            startMatch(now)
            lastMatchElapsedMs = safeMatchTime
            return
        }
        // Repeated or regressing OCR readings cannot grant extra elixir.
        if (safeMatchTime <= lastMatchElapsedMs) {
            lastUpdateAt = now
            return
        }

        fun overlap(start: Long, end: Long): Long =
            (minOf(safeMatchTime, end) - maxOf(lastMatchElapsedMs, start)).coerceAtLeast(0L)

        val singleMs = overlap(regenerationDelayMs, 120_000L)
        val doubleMs = overlap(120_000L, 180_000L)
        val tripleMs = overlap(180_000L, Long.MAX_VALUE)
        val regenerated = singleMs.toDouble() / singleElixirMs +
            doubleMs.toDouble() / doubleElixirMs +
            tripleMs.toDouble() / tripleElixirMs

        amount = (amount + regenerated).coerceAtMost(10.0)
        lastMatchElapsedMs = safeMatchTime
        lastUpdateAt = now
    }

    private fun snapshot(now: Long) = Estimate(
        amount = amount.coerceIn(0.0, 10.0),
        confidence = when {
            observedPlays == 0 -> 0.15f
            observedPlays < 3 -> 0.30f
            else -> 0.45f
        },
        observedPlays = observedPlays,
        lastUpdatedAt = now
    )
}
