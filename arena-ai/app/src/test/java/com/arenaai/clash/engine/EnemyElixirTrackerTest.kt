package com.arenaai.clash.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnemyElixirTrackerTest {

    @Test
    fun regeneratesFromElapsedMatchClock() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 1_000L)

        val estimate = tracker.current(matchElapsedSeconds = 4, now = 99_000L)

        assertEquals(5.0 + 4_000.0 / 2_800.0, estimate.amount, 0.001)
        assertEquals(0, estimate.observedPlays)
    }


    @Test
    fun reachesTenElixirAfterFourteenSecondsWithoutOpponentPlays() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val estimate = tracker.currentAtElapsedMillis(14_000L, now = 14_000L)

        assertEquals(10.0, estimate.amount, 0.001)
        assertEquals(0, estimate.observedPlays)
    }

    @Test
    fun regeneratesWithSubSecondPrecisionForOverlay() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val estimate = tracker.currentAtElapsedMillis(500L, now = 500L)

        assertEquals(5.0 + 500.0 / 2_800.0, estimate.amount, 0.0001)
    }

    @Test
    fun subtractsCostAfterRegenerationSincePreviousMatchClock() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 1_000L)

        val estimate = tracker.recordOpponentPlay(
            elixirCost = 4,
            matchElapsedSeconds = 7,
            now = 6_600L
        )

        assertEquals(3.5, estimate.amount, 0.001)
        assertEquals(1, estimate.observedPlays)
    }

    @Test
    fun appliesDoubleElixirRateAfterTwoMinutes() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)
        tracker.current(matchElapsedSeconds = 120, now = 120_000L)
        tracker.recordOpponentPlay(
            elixirCost = 10,
            matchElapsedSeconds = 120,
            now = 120_000L
        )

        val estimate = tracker.current(matchElapsedSeconds = 121, now = 121_000L)

        assertEquals(1_000.0 / 1_400.0, estimate.amount, 0.001)
    }


    @Test
    fun appliesTripleElixirRateDuringOvertime() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)
        tracker.current(matchElapsedSeconds = 180, now = 180_000L)
        tracker.recordOpponentPlay(
            elixirCost = 10,
            matchElapsedSeconds = 180,
            now = 180_000L
        )

        val estimate = tracker.current(matchElapsedSeconds = 181, now = 181_000L)

        assertEquals(1_000.0 / 900.0, estimate.amount, 0.001)
    }

    @Test
    fun repeatedMatchClockReadingDoesNotRegenerateAgain() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val first = tracker.current(matchElapsedSeconds = 10, now = 10_000L)
        val repeated = tracker.current(matchElapsedSeconds = 10, now = 80_000L)

        assertEquals(first.amount, repeated.amount, 0.001)
    }

    @Test
    fun regressingMatchClockDoesNotGrantOrRemoveElixir() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val first = tracker.current(matchElapsedSeconds = 20, now = 20_000L)
        val regressed = tracker.current(matchElapsedSeconds = 15, now = 90_000L)

        assertEquals(first.amount, regressed.amount, 0.001)
    }

    @Test
    fun neverExceedsTenElixir() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val estimate = tracker.current(matchElapsedSeconds = 40, now = 112_000L)

        assertEquals(10.0, estimate.amount, 0.001)
    }


    @Test
    fun firstTrustedOcrClockRebasesWithoutSuddenElixirJump() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val beforeOcr = tracker.currentAtElapsedMillis(10_000L, now = 10_000L)
        tracker.rebaseMatchClock(matchElapsedMillis = 60_000L, now = 10_000L)

        val immediatelyAfterRebase =
            tracker.currentAtElapsedMillis(60_000L, now = 10_000L)
        assertEquals(beforeOcr.amount, immediatelyAfterRebase.amount, 0.001)

        val oneSecondLater =
            tracker.currentAtElapsedMillis(61_000L, now = 11_000L)
        assertEquals(beforeOcr.amount + 1_000.0 / 2_800.0, oneSecondLater.amount, 0.001)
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

    @Test
    fun lateDetectedPlayIsAppliedAtItsOriginalFrameTime() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)
        tracker.currentAtElapsedMillis(20_000L, now = 20_000L)
        val estimate = tracker.recordOpponentPlayAtElapsedMillis(
            elixirCost = 4,
            matchElapsedMillis = 5_000L,
            now = 20_100L
        )
        assertEquals(8.1429, estimate.amount, 0.01)
    }

    @Test
    fun playAtZeroKeepsRegenerationAfterThePlay() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)
        tracker.recordOpponentPlayAtElapsedMillis(4, 0L, 0L)
        val estimate = tracker.currentAtElapsedMillis(10_000L, 10_000L)
        assertEquals(4.5714, estimate.amount, 0.01)
    }
}
