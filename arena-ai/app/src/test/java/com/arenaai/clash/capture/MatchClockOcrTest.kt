package com.arenaai.clash.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchClockOcrTest {
    @Test
    fun parsesStandardMatchCountdown() {
        assertEquals(180, MatchClockOcr.parseRemainingSeconds("3:00"))
        assertEquals(179, MatchClockOcr.parseRemainingSeconds("2:59"))
        assertEquals(60, MatchClockOcr.parseRemainingSeconds("1:00"))
        assertEquals(7, MatchClockOcr.parseRemainingSeconds("0:07"))
        assertEquals(0, MatchClockOcr.parseRemainingSeconds("0:00"))
    }

    @Test
    fun repairsClockCharactersMisreadByOcr() {
        // Observed in the user's diagnostic: the clock 2:30 was read as P-30.
        assertEquals(150, MatchClockOcr.parseRemainingSeconds("P-30"))
        assertEquals(150, MatchClockOcr.parseRemainingSeconds("P:30"))
        assertEquals(150, MatchClockOcr.parseRemainingSeconds("2-30"))
    }

    @Test
    fun rejectsTextOutsideStandardCountdownRange() {
        assertNull(MatchClockOcr.parseRemainingSeconds("3:01"))
        assertNull(MatchClockOcr.parseRemainingSeconds("2:75"))
        assertNull(MatchClockOcr.parseRemainingSeconds("elixir 5"))
        assertNull(MatchClockOcr.parseRemainingSeconds("1:2"))
    }
}
