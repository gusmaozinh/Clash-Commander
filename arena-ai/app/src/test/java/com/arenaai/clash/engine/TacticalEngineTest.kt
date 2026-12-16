package com.arenaai.clash.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TacticalEngineTest {
    private val engine = TacticalEngine()

    @Test
    fun cyclesCheapSupportWhenThereIsNoRecognizedThreat() {
        val state = battle(
            elixir = 6,
            cards = listOf(card("knight", 3, CardRole.SUPPORT))
        )

        val move = engine.chooseMove(state)

        assertEquals(ActionKind.PRESSURE, move.kind)
        assertEquals("knight", move.card?.id)
        assertTrue(move.score >= 0.30)
    }

    @Test
    fun canCycleFiveElixirSplashTroopWithTwoElixirInReserve() {
        val state = battle(
            elixir = 8,
            cards = listOf(card("witch", 5, CardRole.SPLASH))
        )

        val move = engine.chooseMove(state)

        assertEquals(ActionKind.PRESSURE, move.kind)
        assertEquals("witch", move.card?.id)
        assertNotNull(move.card)
        assertTrue(move.score >= 0.30)
    }

    @Test
    fun doesNotCycleTroopWhenItWouldSpendTheReserve() {
        val state = battle(
            elixir = 6,
            cards = listOf(card("witch", 5, CardRole.SPLASH))
        )

        val move = engine.chooseMove(state)

        assertEquals(ActionKind.SAVE_ELIXIR, move.kind)
        assertEquals(null, move.card)
    }

    private fun battle(elixir: Int, cards: List<DeckCard>) = BattleState(
        ownElixir = elixir,
        ownTowerHealthLeft = 1_000,
        ownTowerHealthRight = 1_000,
        enemyTowerHealthLeft = 1_000,
        enemyTowerHealthRight = 1_000,
        threats = emptyList(),
        availableCards = cards,
        secondsRemaining = 180
    )

    private fun card(id: String, cost: Int, role: CardRole) = DeckCard(
        id = id,
        name = id.replaceFirstChar { it.uppercase() },
        elixirCost = cost,
        role = role,
        slot = 0
    )
}
