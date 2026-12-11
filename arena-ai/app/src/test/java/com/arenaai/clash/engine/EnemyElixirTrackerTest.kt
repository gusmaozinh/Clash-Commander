package com.arenaai.clash.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnemyElixirTrackerTest {

    @Test
    fun regeneratesOneElixirPerSingleElixirInterval() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 1_000L)

        val estimate = tracker.current(matchElapsedSeconds = 4, now = 3_800L)

        assertEquals(6.0, estimate.amount, 0.001)
        assertEquals(0, estimate.observedPlays)
    }

    @Test
    fun subtractsCostOnlyWhenOpponentPlayIsRecorded() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 1_000L)

        val estimate = tracker.recordOpponentPlay(
            elixirCost = 4,
            matchElapsedSeconds = 7,
            now = 6_600L
        )

        // One elixir regenerated, then the four-elixir card is deducted.
        assertEquals(2.0, estimate.amount, 0.001)
        assertEquals(1, estimate.observedPlays)
    }

    @Test
    fun appliesDoubleElixirRateAfterTwoMinutes() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 110_000L)

        val estimate = tracker.current(matchElapsedSeconds = 121, now = 121_000L)

        val expected = 5.0 + (10_000.0 / 2_800.0) + (1_000.0 / 1_400.0)
        assertEquals(expected, estimate.amount, 0.001)
    }

    @Test
    fun neverExceedsTenElixir() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val estimate = tracker.current(matchElapsedSeconds = 40, now = 112_000L)

        assertEquals(10.0, estimate.amount, 0.001)
    }

    @Test
    fun resetReturnsTrackerToUninitializedState() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)
        tracker.recordOpponentPlay(elixirCost = 5, matchElapsedSeconds = 0, now = 0L)

        tracker.reset()
        val estimate = tracker.current(matchElapsedSeconds = 0, now = 1_000L)

        assertEquals(5.0, estimate.amount, 0.001)
        assertEquals(0, estimate.observedPlays)
        assertTrue(estimate.confidence < 0.2f)
    }
}
