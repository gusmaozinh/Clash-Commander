package com.arenaai.clash.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardElixirCostsTest {
    @Test
    fun containsAllConfiguredCardLabels() {
        assertEquals(121, CardElixirCosts.supportedLabels().size)
    }

    @Test
    fun returnsKnownCardCosts() {
        assertEquals(3, CardElixirCosts.costFor("knight"))
        assertEquals(7, CardElixirCosts.costFor("mega-knight"))
        assertEquals(4, CardElixirCosts.costFor("fireball"))
        assertEquals(1, CardElixirCosts.costFor("skeletons"))
    }

    @Test
    fun ignoresUnknownLabels() {
        assertNull(CardElixirCosts.costFor("not-a-real-card"))
    }

    @Test
    fun trackerCanSubtractByRecognizedModelLabel() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val estimate = tracker.recordOpponentPlay(
            modelCardLabel = "mega-knight",
            matchElapsedSeconds = 0,
            now = 1_000L
        )

        assertEquals(0.0, estimate!!.amount, 0.001)
        assertEquals(1, estimate.observedPlays)
    }

    @Test
    fun unknownCardDoesNotChangeEstimate() {
        val tracker = EnemyElixirTracker()
        tracker.startMatch(now = 0L)

        val estimate = tracker.recordOpponentPlay(
            modelCardLabel = "unknown-card",
            matchElapsedSeconds = 0,
            now = 1_000L
        )

        assertNull(estimate)
        assertEquals(5.0, tracker.current(0, 1_000L).amount, 0.001)
        assertTrue(tracker.current(0, 1_000L).observedPlays == 0)
    }
}
