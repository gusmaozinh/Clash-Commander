package com.arenaai.clash.engine

/**
 * Reconstructs opponent elixir from the match timeline and confirmed card-play events.
 * Late vision events are inserted at their frame timestamp and the estimate is replayed,
 * rather than incorrectly subtracting their cost from the already-regenerated current total.
 */
class EnemyElixirTracker(
    private val singleElixirMs: Long = 2_800L,
    private val doubleElixirMs: Long = 1_400L,
    private val tripleElixirMs: Long = 900L,
    private val startingElixir: Double = 5.0
) {
    data class Estimate(
        val amount: Double,
        val confidence: Float,
        val observedPlays: Int,
        val lastUpdatedAt: Long
    )

    private data class PlayEvent(val atMatchMs: Long, val cost: Int, val sequence: Long)

    private var amount = startingElixir
    private var lastMatchElapsedMs = 0L
    private var timelineOffsetMs = 0L
    private var observedPlays = 0
    private var initialized = false
    private var nextSequence = 0L
    private val playEvents = mutableListOf<PlayEvent>()

    init {
        require(singleElixirMs > 0L && doubleElixirMs > 0L && tripleElixirMs > 0L)
        require(startingElixir in 0.0..10.0)
    }

    @Synchronized
    fun startMatch(now: Long = System.currentTimeMillis()) {
        amount = startingElixir
        lastMatchElapsedMs = 0L
        timelineOffsetMs = 0L
        observedPlays = 0
        nextSequence = 0L
        playEvents.clear()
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
        if (!initialized) startMatch(now)
        val eventAt = (matchElapsedMillis - timelineOffsetMs).coerceAtLeast(0L)
        playEvents.add(PlayEvent(eventAt, elixirCost, nextSequence++))
        observedPlays = playEvents.size
        lastMatchElapsedMs = maxOf(lastMatchElapsedMs, eventAt)
        recalculate(lastMatchElapsedMs)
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
        advanceMillis(matchElapsedMillis)
        return snapshot(now)
    }

    /** Re-anchor without granting elixir for the gap between clock origins. */
    @Synchronized
    fun rebaseMatchClock(
        matchElapsedMillis: Long,
        now: Long = System.currentTimeMillis()
    ) {
        if (!initialized) startMatch(now)
        val safeTime = matchElapsedMillis.coerceAtLeast(0L)
        // Keep the current estimate while changing the clock origin.
        timelineOffsetMs = safeTime - lastMatchElapsedMs
    }

    @Synchronized
    fun reset() {
        amount = startingElixir
        lastMatchElapsedMs = 0L
        timelineOffsetMs = 0L
        observedPlays = 0
        nextSequence = 0L
        playEvents.clear()
        initialized = false
    }

    private fun advanceMillis(matchElapsedMillis: Long) {
        val safeTime = (matchElapsedMillis - timelineOffsetMs).coerceAtLeast(0L)
        if (!initialized) {
            startMatch()
        }
        if (safeTime > lastMatchElapsedMs) {
            lastMatchElapsedMs = safeTime
            recalculate(lastMatchElapsedMs)
        }
    }

    private fun recalculate(targetMs: Long) {
        var value = startingElixir
        var cursor = 0L

        fun regenerate(from: Long, to: Long): Double {
            if (to <= from) return 0.0
            fun overlap(start: Long, end: Long) =
                (minOf(to, end) - maxOf(from, start)).coerceAtLeast(0L)
            val single = overlap(0L, 120_000L).toDouble() / singleElixirMs
            val double = overlap(120_000L, 180_000L).toDouble() / doubleElixirMs
            val triple = if (to > 180_000L) {
                (to - maxOf(from, 180_000L)).coerceAtLeast(0L).toDouble() / tripleElixirMs
            } else 0.0
            return single + double + triple
        }

        for (event in playEvents.sortedWith(compareBy<PlayEvent> { it.atMatchMs }.thenBy { it.sequence })) {
            val eventAt = event.atMatchMs.coerceAtMost(targetMs).coerceAtLeast(cursor)
            value = (value + regenerate(cursor, eventAt)).coerceAtMost(10.0)
            value = (value - event.cost).coerceAtLeast(0.0)
            cursor = eventAt
        }
        value = (value + regenerate(cursor, targetMs)).coerceAtMost(10.0)
        amount = value.coerceIn(0.0, 10.0)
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
