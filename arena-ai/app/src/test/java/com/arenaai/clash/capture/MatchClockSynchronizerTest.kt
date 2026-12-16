package com.arenaai.clash.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchClockSynchronizerTest {
    @Test
    fun waitsForTwoReadingsThatMatchRealElapsedTime() {
        val sync = MatchClockSynchronizer()
        assertNull(sync.observe(40, 0.80f, 1_000L))
        assertEquals(42, sync.observe(42, 0.80f, 2_800L))
    }

    @Test
    fun rejectsAnIncorrectFirstClockJumpAndReanchorsOnNextPair() {
        val sync = MatchClockSynchronizer()
        assertNull(sync.observe(10, 0.80f, 1_000L))
        assertNull(sync.observe(35, 0.80f, 2_800L))
        assertEquals(37, sync.observe(37, 0.80f, 4_600L))
    }

    @Test
    fun rejectsLowConfidenceAndInvalidClockReadings() {
        val sync = MatchClockSynchronizer()
        assertNull(sync.observe(20, 0.20f, 1_000L))
        assertNull(sync.observe(181, 0.90f, 2_000L))
        assertNull(sync.observe(20, 0.90f, 3_000L))
    }

    @Test
    fun resetRequiresFreshPairOfClockReadings() {
        val sync = MatchClockSynchronizer()
        assertNull(sync.observe(20, 0.90f, 1_000L))
        assertEquals(22, sync.observe(22, 0.90f, 2_800L))
        sync.reset()
        assertNull(sync.observe(80, 0.90f, 4_000L))
    }
}
