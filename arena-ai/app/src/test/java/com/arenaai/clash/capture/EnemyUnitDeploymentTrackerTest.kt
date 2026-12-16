package com.arenaai.clash.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnemyUnitDeploymentTrackerTest {
    @Test
    fun elixirGolemSplitFormsAreNotChargedAsNewCards() {
        val tracker = EnemyUnitDeploymentTracker()
        val first = tracker.process(
            listOf(EnemyUnitDetection("elixir_golem_medium", 0.95f, 12f, 10f)),
            1_000L
        )
        val second = tracker.process(
            listOf(EnemyUnitDetection("elixir_golem_small", 0.96f, 14f, 12f)),
            2_000L
        )

        assertTrue(first.isEmpty())
        assertTrue(second.isEmpty())
    }

    @Test
    fun movingEnemyUnitIsChargedOnlyOnce() {
        val tracker = EnemyUnitDeploymentTracker()
        val first = tracker.process(
            listOf(EnemyUnitDetection("hog_rider", 0.91f, 12f, 10f)), 1_000L
        )
        val moved = tracker.process(
            listOf(EnemyUnitDetection("hog_rider", 0.88f, 16f, 11f)), 2_000L
        )

        assertEquals(1, first.size)
        assertTrue(moved.isEmpty())
        assertEquals("hog-rider", first.single().cardLabel)
        assertEquals(4, first.single().elixirCost)
    }

    @Test
    fun mediumConfidenceKnownTroopIsChargedImmediately() {
        val plays = EnemyUnitDeploymentTracker().process(
            listOf(EnemyUnitDetection("hog_rider", 0.52f, 12f, 10f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("hog-rider", plays.single().cardLabel)
        assertEquals(4, plays.single().elixirCost)
    }

    @Test
    fun knownTroopAtMediumHighConfidenceIsChargedImmediately() {
        val tracker = EnemyUnitDeploymentTracker()
        val plays = tracker.process(
            listOf(EnemyUnitDetection("hog_rider", 0.60f, 12f, 10f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("hog-rider", plays.single().cardLabel)
        assertEquals(4, plays.single().elixirCost)
    }

    @Test
    fun lowConfidenceDetectionIsNotCharged() {
        val tracker = EnemyUnitDeploymentTracker()
        val first = tracker.process(
            listOf(EnemyUnitDetection("hog_rider", 0.45f, 12f, 10f)), 1_000L
        )
        val second = tracker.process(
            listOf(EnemyUnitDetection("hog_rider", 0.45f, 12f, 10f)), 2_000L
        )

        assertTrue(first.isEmpty())
        assertTrue(second.isEmpty())
    }

    @Test
    fun enemyTroopFirstSeenOnOwnHalfIsStillChargedOnce() {
        val tracker = EnemyUnitDeploymentTracker()
        val plays = tracker.process(
            listOf(EnemyUnitDetection("hog_rider", 0.95f, 12f, 45f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("hog-rider", plays.single().cardLabel)
        assertEquals(4, plays.single().elixirCost)
    }

    @Test
    fun ambiguousUnitDoesNotGuessCardCost() {
        val tracker = EnemyUnitDeploymentTracker()
        val plays = tracker.process(
            listOf(EnemyUnitDetection("goblin", 0.96f, 12f, 10f)), 1_000L
        )
        assertTrue(plays.isEmpty())
    }

    @Test
    fun twoArchersFromOneDeploymentAreCountedAsOneCard() {
        val tracker = EnemyUnitDeploymentTracker()
        val detections = listOf(
            EnemyUnitDetection("archer", 0.93f, 8f, 12f),
            EnemyUnitDetection("archer", 0.90f, 15f, 12f)
        )
        val firstFrame = tracker.process(detections, 1_000L)
        val repeatedFrame = tracker.process(detections, 1_200L)
        assertEquals(1, firstFrame.size)
        assertTrue(repeatedFrame.isEmpty())
        assertEquals(3, firstFrame.single().elixirCost)
    }

    @Test
    fun goblinHutBuildingIsMappedToItsCardCost() {
        val plays = EnemyUnitDeploymentTracker().process(
            listOf(EnemyUnitDetection("goblin_hut", 0.90f, 12f, 10f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("goblin-hut", plays.single().cardLabel)
        assertEquals(4, plays.single().elixirCost)
    }

    @Test
    fun barbarianDeploymentIsMappedToBarbariansCost() {
        val plays = EnemyUnitDeploymentTracker().process(
            listOf(EnemyUnitDetection("barbarian", 0.90f, 12f, 10f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("barbarians", plays.single().cardLabel)
        assertEquals(5, plays.single().elixirCost)
    }

    @Test
    fun skeletonDragonDeploymentIsMappedToItsCardCost() {
        val plays = EnemyUnitDeploymentTracker().process(
            listOf(EnemyUnitDetection("skeleton_dragon", 0.90f, 12f, 10f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("skeleton-dragons", plays.single().cardLabel)
        assertEquals(4, plays.single().elixirCost)
    }

    @Test
    fun zappiesDetectionIsMappedToItsCardCost() {
        val plays = EnemyUnitDeploymentTracker().process(
            listOf(EnemyUnitDetection("zappy", 0.90f, 12f, 10f)), 1_000L
        )
        assertEquals(1, plays.size)
        assertEquals("zappies", plays.single().cardLabel)
        assertEquals(4, plays.single().elixirCost)
    }
}
