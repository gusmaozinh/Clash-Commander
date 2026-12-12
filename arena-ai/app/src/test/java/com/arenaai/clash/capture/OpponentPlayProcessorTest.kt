package com.arenaai.clash.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpponentPlayProcessorTest {

    @Test
    fun acceptedEnemyDetectionDeductsItsElixirCost() {
        val processor = OpponentPlayProcessor()
        processor.startMatch(nowMs = 0L)

        val result = processor.process(
            detections = listOf(
                OpponentCardEventGate.Detection(
                    classLabel = "enemy_hog_rider",
                    confidence = 0.94f,
                    centerX = 420,
                    centerY = 260
                )
            ),
            matchElapsedMs = 7_000L,
            nowMs = 7_000L
        )

        assertEquals(1, result.acceptedPlays.size)
        assertEquals("hog-rider", result.acceptedPlays.single().cardLabel)
        assertEquals(4, result.acceptedPlays.single().elixirCost)
        assertEquals(3.5, result.estimate.amount, 0.001)
        assertEquals(1, result.estimate.observedPlays)
    }

    @Test
    fun repeatedFramesDoNotDeductTheSameEnemyCardTwice() {
        val processor = OpponentPlayProcessor()
        processor.startMatch(nowMs = 0L)
        val detection = OpponentCardEventGate.Detection(
            classLabel = "enemy_hog_rider",
            confidence = 0.94f,
            centerX = 420,
            centerY = 260
        )

        val first = processor.process(listOf(detection), 7_000L, 7_000L)
        val repeated = processor.process(listOf(detection), 7_500L, 7_500L)

        assertEquals(1, first.estimate.observedPlays)
        assertTrue(repeated.acceptedPlays.isEmpty())
        assertEquals(1, repeated.estimate.observedPlays)
        assertTrue(repeated.estimate.amount > first.estimate.amount)
    }

    @Test
    fun allyAndLowConfidenceDetectionsDoNotChangeObservedPlayCount() {
        val processor = OpponentPlayProcessor()
        processor.startMatch(nowMs = 0L)

        val result = processor.process(
            detections = listOf(
                OpponentCardEventGate.Detection("ally_hog_rider", 0.99f, 420, 260),
                OpponentCardEventGate.Detection("enemy_hog_rider", 0.40f, 500, 300)
            ),
            matchElapsedMs = 7_000L,
            nowMs = 7_000L
        )

        assertTrue(result.acceptedPlays.isEmpty())
        assertEquals(0, result.estimate.observedPlays)
    }
}
