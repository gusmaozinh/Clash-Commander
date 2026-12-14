package com.arenaai.clash.engine

enum class Lane { LEFT, RIGHT, CENTER }
enum class CardRole { TANK, DAMAGE, SPLASH, BUILDING, SPELL, SUPPORT, WIN_CONDITION, UNKNOWN }

data class DeckCard(
    val id: String,
    val name: String,
    val elixirCost: Int,
    val role: CardRole,
    val slot: Int = -1
) {
    init {
        require(id.isNotBlank())
        require(name.isNotBlank())
        require(elixirCost in 1..10)
    }
}

data class EnemyThreat(
    val id: String,
    val lane: Lane,
    val pressure: Double,
    val isAir: Boolean = false,
    val isSwarm: Boolean = false
) {
    init {
        require(pressure in 0.0..1.0)
    }
}

data class BattleState(
    val ownElixir: Int,
    val ownTowerHealthLeft: Int,
    val ownTowerHealthRight: Int,
    val enemyTowerHealthLeft: Int,
    val enemyTowerHealthRight: Int,
    val threats: List<EnemyThreat>,
    val availableCards: List<DeckCard>,
    val secondsRemaining: Int
) {
    init {
        require(ownElixir in 0..10)
        require(ownTowerHealthLeft >= 0 && ownTowerHealthRight >= 0)
        require(enemyTowerHealthLeft >= 0 && enemyTowerHealthRight >= 0)
        require(secondsRemaining >= 0)
        require(availableCards.size <= 4)
    }
}
