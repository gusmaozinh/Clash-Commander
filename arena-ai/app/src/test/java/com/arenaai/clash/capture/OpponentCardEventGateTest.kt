package com.arenaai.clash.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpponentCardEventGateTest {
    @Test
    fun mapsEnemyDetectorLabelsToKnownCardCosts() {
        val gate = OpponentCardEventGate()
        val event = gate.accept(
            OpponentCardEventGate.Detection("enemy_hog_rider", 0.91f, 400, 500),
            10_000L
        )
        assertEquals("hog-rider", event?.cardLabel)
        assertEquals(4, event?.elixirCost)
    }

    @Test
    fun ignoresAllyAndLowConfidenceDetections() {
        val gate = OpponentCardEventGate()
        assertNull(gate.accept(
            OpponentCardEventGate.Detection("ally_mega_knight", 0.99f, 300, 300),
            1_000L
        ))
        assertNull(gate.accept(
            OpponentCardEventGate.Detection("enemy_mega_knight", 0.50f, 300, 300),
            1_000L
        ))
    }

    @Test
    fun sameTroopInConsecutiveFramesIsChargedOnlyOnce() {
        val gate = OpponentCardEventGate()
        val detection = OpponentCardEventGate.Detection("enemy_mega_knight", 0.95f, 300, 300)
        assertEquals(7, gate.accept(detection, 1_000L)?.elixirCost)
        assertNull(gate.accept(detection, 1_350L))
        assertEquals(7, gate.accept(detection, 3_300L)?.elixirCost)
    }

    @Test
    fun unknownClassesNeverGuessACost() {
        val gate = OpponentCardEventGate()
        assertNull(gate.accept(
            OpponentCardEventGate.Detection("enemy_unknown_unit", 0.99f, 100, 100),
            1_000L
        ))
    }
}
