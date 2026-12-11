package com.arenaai.clash.engine

enum class ActionKind { DEFEND, COUNTERPUSH, PRESSURE, SAVE_ELIXIR }

data class SuggestedMove(
    val card: DeckCard?,
    val lane: Lane,
    val kind: ActionKind,
    val score: Double,
    val reason: String
)

/**
 * First deterministic tactical layer.
 * It only reasons over a supplied, already-recognized battle state.
 * It does not read the screen or tap the game.
 */
class TacticalEngine {
    fun chooseMove(state: BattleState): SuggestedMove {
        val affordable = state.availableCards.filter { it.elixirCost <= state.ownElixir }
        val strongestThreat = state.threats.maxByOrNull { it.pressure }

        if (strongestThreat != null && strongestThreat.pressure >= 0.55) {
            val defender = affordable
                .map { card -> card to defenseFit(card, strongestThreat) }
                .filter { it.second > 0.0 }
                .maxByOrNull { it.second }

            if (defender != null) {
                return SuggestedMove(
                    card = defender.first,
                    lane = strongestThreat.lane,
                    kind = ActionKind.DEFEND,
                    score = defender.second,
                    reason = "Ameaça detectada nessa rota; priorizar uma defesa compatível."
                )
            }
        }

        val counterThreat = state.threats.maxByOrNull { it.pressure }
        if (counterThreat != null && counterThreat.pressure >= 0.30) {
            val support = affordable
                .filter { it.role == CardRole.SUPPORT || it.role == CardRole.TANK || it.role == CardRole.DAMAGE }
                .maxByOrNull { valueForElixir(it) }
            if (support != null) {
                return SuggestedMove(
                    support, counterThreat.lane, ActionKind.COUNTERPUSH,
                    valueForElixir(support),
                    "Aproveitar a sobrevivência da defesa para formar um contra-ataque."
                )
            }
        }

        val pressureCard = affordable
            .filter { it.role == CardRole.WIN_CONDITION || it.role == CardRole.SUPPORT }
            .maxByOrNull { valueForElixir(it) }

        if (pressureCard != null && state.ownElixir >= 6) {
            val lane = if (state.enemyTowerHealthLeft <= state.enemyTowerHealthRight) Lane.LEFT else Lane.RIGHT
            return SuggestedMove(
                pressureCard, lane, ActionKind.PRESSURE,
                valueForElixir(pressureCard),
                "Sem ameaça urgente; pressionar a torre adversária mais danificada."
            )
        }

        return SuggestedMove(
            null, Lane.CENTER, ActionKind.SAVE_ELIXIR, 0.0,
            "Nenhuma jogada segura identificada; aguardar mais elixir e informação."
        )
    }

    private fun defenseFit(card: DeckCard, threat: EnemyThreat): Double {
        val roleBonus = when {
            threat.isSwarm && card.role == CardRole.SPLASH -> 0.55
            threat.isAir && card.role == CardRole.DAMAGE -> 0.35
            card.role == CardRole.BUILDING -> 0.30
            card.role == CardRole.SPLASH -> 0.25
            card.role == CardRole.DAMAGE -> 0.20
            card.role == CardRole.TANK -> 0.10
            else -> 0.0
        }
        val costPenalty = card.elixirCost * 0.035
        return (threat.pressure + roleBonus - costPenalty).coerceIn(0.0, 1.0)
    }

    private fun valueForElixir(card: DeckCard): Double {
        val roleValue = when (card.role) {
            CardRole.WIN_CONDITION -> 0.85
            CardRole.SUPPORT -> 0.70
            CardRole.DAMAGE -> 0.65
            CardRole.TANK -> 0.60
            CardRole.SPLASH -> 0.55
            CardRole.BUILDING -> 0.40
            CardRole.SPELL -> 0.45
            CardRole.UNKNOWN -> 0.20
        }
        return roleValue - card.elixirCost * 0.025
    }
}
