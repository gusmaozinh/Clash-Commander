package com.arenaai.clash.engine

import com.arenaai.clash.capture.EnemyUnitDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleStateAssemblerTest {
    @Test
    fun parsesOnlyKnownCardsFromRecognizedHand() {
        val cards = BattleStateAssembler.parseHand("knight (92%) | witch (81%) | mystery (99%) | fireball (78%)")
        assertEquals(listOf("knight", "witch", "fireball"), cards.map { it.id })
        assertEquals(3, cards.first().elixirCost)
        assertEquals(CardRole.SPLASH, cards[1].role)
        assertEquals(CardRole.SPELL, cards[2].role)
    }

    @Test
    fun mapsEnemyUnitsToThreatLaneAndPressure() {
        val threats = BattleStateAssembler.threatsFrom(
            listOf(
                EnemyUnitDetection("balloon", 0.9f, 7f, 28f),
                EnemyUnitDetection("witch", 0.8f, 25f, 8f),
                EnemyUnitDetection("knight", 0.2f, 10f, 30f)
            )
        )
        assertEquals(2, threats.size)
        assertEquals(Lane.LEFT, threats[0].lane)
        assertTrue(threats[0].isAir)
        assertTrue(threats[0].pressure > threats[1].pressure)
    }

    @Test
    fun enemyTroopCrossingIntoOurHalfRemainsAnUrgentThreat() {
        val threats = BattleStateAssembler.threatsFrom(
            listOf(EnemyUnitDetection("hog_rider", 0.80f, 12f, 50f))
        )
        assertEquals(1, threats.size)
        assertTrue(threats.single().pressure >= 0.48)
    }

    @Test
    fun tacticalEngineDefendsUrgentThreatBeforePressuring() {
        val state = BattleStateAssembler.assemble(
            ownElixir = 7,
            handSummary = "witch (90%) | knight (90%) | hog-rider (90%) | fireball (90%)",
            enemyDetections = listOf(EnemyUnitDetection("balloon", 0.9f, 8f, 30f)),
            secondsRemaining = 90
        )
        val move = TacticalEngine().chooseMove(state)
        assertEquals(ActionKind.DEFEND, move.kind)
        assertEquals(Lane.LEFT, move.lane)
        assertTrue(move.card != null)
    }

    @Test
    fun doesNotRecommendUnaffordableCards() {
        val state = BattleStateAssembler.assemble(
            ownElixir = 2,
            handSummary = "hog-rider (90%) | fireball (90%) | knight (90%) | witch (90%)",
            enemyDetections = emptyList(),
            secondsRemaining = 120
        )
        val move = TacticalEngine().chooseMove(state)
        assertTrue(move.card == null || move.card.elixirCost <= 2)
    }
}
