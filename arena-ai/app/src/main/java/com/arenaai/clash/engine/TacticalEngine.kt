package com.arenaai.clash.engine

import kotlin.math.max

enum class ActionKind { DEFEND, COUNTERPUSH, PRESSURE, SAVE_ELIXIR }

data class SuggestedMove(
    val card: DeckCard?,
    val lane: Lane,
    val kind: ActionKind,
    val score: Double,
    val reason: String
)

/**
 * Conservative deterministic tactical layer. It never assumes tower HP or
 * troop survival that the screen pipeline has not actually recognized.
 */
class TacticalEngine {
    fun chooseMove(state: BattleState): SuggestedMove {
        val affordable = state.availableCards.filter { it.elixirCost <= state.ownElixir }
        if (affordable.isEmpty()) return save("Nenhuma carta reconhecida e acessível no elixir atual.")

        val strongestThreat = state.threats.maxByOrNull { it.pressure }
        if (strongestThreat != null && strongestThreat.pressure >= DEFENSE_THRESHOLD) {
            val defender = affordable
                .map { card -> card to defenseFit(card, strongestThreat) }
                .filter { it.second >= MIN_DEFENSE_SCORE }
                // Prefer the lowest-cost card that can answer the threat; keep
                // elixir available instead of spending the most expensive card.
                .maxWithOrNull(
                    compareBy<Pair<DeckCard, Double>> { it.second }
                        .thenByDescending { -it.first.elixirCost }
                )
            if (defender != null) {
                return SuggestedMove(
                    defender.first, strongestThreat.lane, ActionKind.DEFEND,
                    defender.second,
                    "Defender a ameaça detectada nessa rota usando uma resposta compatível."
                )
            }
            return save("Há ameaça na arena, mas nenhuma resposta reconhecida é segura com o elixir atual.")
        }

        val pressureCard = affordable
            .filter { it.role == CardRole.WIN_CONDITION }
            .filter { it.elixirCost <= state.ownElixir - MINIMUM_RESERVE || state.ownElixir >= 8 }
            .maxWithOrNull(
                compareBy<DeckCard> { pressureValue(it) }
                    .thenByDescending { -it.elixirCost }
            )

        if (pressureCard != null && state.ownElixir >= PRESSURE_MIN_ELIXIR) {
            val leftPressure = state.threats.filter { it.lane == Lane.LEFT }.sumOf { it.pressure }
            val rightPressure = state.threats.filter { it.lane == Lane.RIGHT }.sumOf { it.pressure }
            val lane = if (leftPressure <= rightPressure) Lane.LEFT else Lane.RIGHT
            return SuggestedMove(
                pressureCard, lane, ActionKind.PRESSURE,
                pressureValue(pressureCard),
                "Sem ameaça urgente; criar pressão pela rota com menor presença rival detectada."
            )
        }

        val support = affordable
            .filter { it.role == CardRole.SUPPORT || it.role == CardRole.DAMAGE || it.role == CardRole.SPLASH }
            .filter { it.elixirCost <= 3 && state.ownElixir >= 6 }
            .maxByOrNull { supportValue(it) }
        if (support != null && state.threats.isEmpty()) {
            return SuggestedMove(
                support, Lane.CENTER, ActionKind.PRESSURE,
                supportValue(support),
                "Ciclo econômico: usar carta barata sem comprometer uma defesa cara."
            )
        }

        // A deck without a recognized win condition must still be able to cycle.
        // Only deploy a troop when at least two elixir remain in reserve.
        val cycleCard = affordable
            .filter { it.elixirCost <= 5 && it.elixirCost <= state.ownElixir - MINIMUM_RESERVE }
            .filter { it.role in setOf(CardRole.SUPPORT, CardRole.DAMAGE, CardRole.SPLASH, CardRole.TANK) }
            .minByOrNull { it.elixirCost }
        if (cycleCard != null && state.threats.isEmpty()) {
            val score = (0.68 - cycleCard.elixirCost * 0.02).coerceIn(0.0, 1.0)
            return SuggestedMove(
                cycleCard, Lane.CENTER, ActionKind.PRESSURE, score,
                "Ciclo seguro: posicionar uma tropa na sua metade da arena e manter pelo menos dois de elixir."
            )
        }
        return save("Guardar elixir e aguardar uma informação melhor; não gastar carta sem vantagem clara.")
    }

    private fun defenseFit(card: DeckCard, threat: EnemyThreat): Double {
        val roleBonus = when {
            threat.isSwarm && card.role == CardRole.SPLASH -> 0.55
            threat.isAir && card.role == CardRole.DAMAGE -> 0.38
            threat.isAir && card.role == CardRole.SPLASH -> 0.22
            card.role == CardRole.BUILDING && !threat.isAir -> 0.30
            card.role == CardRole.SPLASH -> 0.25
            card.role == CardRole.DAMAGE -> 0.22
            card.role == CardRole.TANK -> 0.08
            card.role == CardRole.SPELL -> 0.05
            else -> 0.0
        }
        val costPenalty = card.elixirCost * 0.045
        return (threat.pressure + roleBonus - costPenalty).coerceIn(0.0, 1.0)
    }

    private fun pressureValue(card: DeckCard): Double =
        (0.9 - card.elixirCost * 0.035).coerceIn(0.0, 1.0)

    private fun supportValue(card: DeckCard): Double =
        (0.55 - card.elixirCost * 0.04).coerceIn(0.0, 1.0)

    private fun save(reason: String) = SuggestedMove(
        null, Lane.CENTER, ActionKind.SAVE_ELIXIR, 0.0, reason
    )

    companion object {
        private const val DEFENSE_THRESHOLD = 0.48
        private const val MIN_DEFENSE_SCORE = 0.18
        private const val MINIMUM_RESERVE = 2
        private const val PRESSURE_MIN_ELIXIR = 6
    }
}
