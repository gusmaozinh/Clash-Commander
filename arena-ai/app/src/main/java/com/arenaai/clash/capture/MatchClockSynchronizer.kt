package com.arenaai.clash.capture

import kotlin.math.abs

/**
 * Requires two time-consistent OCR readings before anchoring match time.
 * A single bad first OCR result must not shift the opponent elixir estimate.
 */
class MatchClockSynchronizer(
    private val minimumConfidence: Float = 0.40f,
    private val maximumDriftSeconds: Double = 2.5,
    private val maximumGapMs: Long = 5_000L
) {
    private var previousElapsedSeconds: Int? = null
    private var previousAtRealtimeMs: Long? = null

    init {
        require(minimumConfidence in 0f..1f)
        require(maximumDriftSeconds > 0.0)
        require(maximumGapMs > 0L)
    }

    @Synchronized
    fun observe(elapsedSeconds: Int, confidence: Float, nowRealtimeMs: Long): Int? {
        if (elapsedSeconds !in 0..180 || confidence < minimumConfidence) return null

        val previousElapsed = previousElapsedSeconds
        val previousAt = previousAtRealtimeMs
        previousElapsedSeconds = elapsedSeconds
        previousAtRealtimeMs = nowRealtimeMs

        if (previousElapsed == null || previousAt == null || nowRealtimeMs <= previousAt) {
            return null
        }

        val gapMs = nowRealtimeMs - previousAt
        if (gapMs > maximumGapMs) return null

        val clockAdvance = elapsedSeconds - previousElapsed
        val realAdvanceSeconds = gapMs / 1_000.0
        val consistent = clockAdvance >= 0 &&
            abs(clockAdvance.toDouble() - realAdvanceSeconds) <= maximumDriftSeconds

        return elapsedSeconds.takeIf { consistent }
    }

    @Synchronized
    fun reset() {
        previousElapsedSeconds = null
        previousAtRealtimeMs = null
    }
}
