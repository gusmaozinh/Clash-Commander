package com.arenaai.clash.engine

import com.arenaai.clash.capture.EnemyUnitDetection

/**
 * Converts the currently observed hand and enemy troop detections into the
 * compact state consumed by the tactical layer. Missing/unknown cards are
 * omitted instead of being assigned a guessed elixir cost.
 */
object BattleStateAssembler {
    private val airUnits = setOf(
        "balloon", "baby_dragon", "electro_dragon", "flying_machine",
        "inferno_dragon", "lava_hound", "lava_pup", "mega_minion",
        "minion", "phoenix_large", "phoenix_small", "skeleton_dragon"
    )
    private val swarmUnits = setOf(
        "bat", "goblin", "guard", "skeleton", "spear_goblin",
        "minion", "lava_pup"
    )

    fun parseHand(summary: String): List<DeckCard> =
        summary.split('|')
            .mapNotNull { part ->
                val match = Regex("^\\s*(?:slot=(\\d):)?(.+?)\\s*\\((\\d{1,3})%\\)\\s*$").matchEntire(part)
                    ?: return@mapNotNull null
                val slot = match.groupValues[1].toIntOrNull() ?: -1
                val label = match.groupValues[2].trim().lowercase()
                val confidence = match.groupValues[3].toIntOrNull() ?: return@mapNotNull null
                if (confidence < MIN_HAND_CONFIDENCE_PERCENT) return@mapNotNull null
                val cost = CardElixirCosts.costFor(label) ?: return@mapNotNull null
                DeckCard(
                    id = label,
                    name = displayName(label),
                    elixirCost = cost,
                    role = roleFor(label),
                    slot = slot
                )
            }
            .distinctBy { it.id }
            .take(4)

    fun threatsFrom(detections: List<EnemyUnitDetection>): List<EnemyThreat> =
        detections.asSequence()
            // The battlefield detector uses a 64-row grid. Enemy troops become
            // more urgent as they cross the river and approach our towers; do not
            // discard detections from rows 33-63 (our half of the arena).
            .filter { it.gridY in 0f..64f && it.confidence >= MIN_THREAT_CONFIDENCE }
            .map { detection ->
                val progress = (detection.gridY / 64f).coerceIn(0f, 1f)
                val pressure = (detection.confidence * (0.25f + progress * 0.75f))
                    .coerceIn(0f, 1f).toDouble()
                EnemyThreat(
                    id = "${detection.unit}:${detection.gridX.toInt()}:${detection.gridY.toInt()}",
                    lane = if (detection.gridX < 18f) Lane.LEFT else Lane.RIGHT,
                    pressure = pressure,
                    isAir = detection.unit in airUnits,
                    isSwarm = detection.unit in swarmUnits
                )
            }
            .toList()

    fun assemble(
        ownElixir: Int,
        handSummary: String,
        enemyDetections: List<EnemyUnitDetection>,
        secondsRemaining: Int
    ): BattleState {
        val hand = parseHand(handSummary)
        return BattleState(
            ownElixir = ownElixir.coerceIn(0, 10),
            ownTowerHealthLeft = UNKNOWN_TOWER_HEALTH,
            ownTowerHealthRight = UNKNOWN_TOWER_HEALTH,
            enemyTowerHealthLeft = UNKNOWN_TOWER_HEALTH,
            enemyTowerHealthRight = UNKNOWN_TOWER_HEALTH,
            threats = threatsFrom(enemyDetections),
            availableCards = hand,
            secondsRemaining = secondsRemaining.coerceAtLeast(0)
        )
    }

    private fun roleFor(label: String): CardRole = when (label) {
        // Win conditions are checked before their secondary type (spell/building/tank).
        "hog-rider", "balloon", "goblin-barrel", "graveyard", "mortar",
        "royal-hogs", "wall-breakers", "ram-rider", "battle-ram", "x-bow",
        "miner", "giant", "goblin-giant", "royal-giant", "lava-hound" -> CardRole.WIN_CONDITION
        "arrows", "barbarian-barrel", "clone", "earthquake", "fireball",
        "freeze", "giant-snowball", "lightning", "poison", "rage", "rocket",
        "royal-delivery", "the-log", "tornado", "zap", "goblin-curse", "vines", "void" -> CardRole.SPELL
        "cannon", "bomb-tower", "goblin-cage", "goblin-hut", "inferno-tower",
        "tesla", "tombstone", "barbarian-hut", "elixir-collector", "furnace" -> CardRole.BUILDING
        "golem", "electro-giant", "elixir-golem", "ice-golem", "mega-knight", "pekka" -> CardRole.TANK
        "witch", "wizard", "valkyrie", "baby-dragon", "bowler", "bomber",
        "executioner", "firecracker", "dark-prince", "skeleton-dragons",
        "mother-witch" -> CardRole.SPLASH
        "musketeer", "mini-pekka", "hunter", "inferno-dragon", "sparky",
        "archer-queen", "little-prince", "magic-archer", "princess",
        "dart-goblin", "electro-wizard", "phoenix" -> CardRole.DAMAGE
        else -> CardRole.SUPPORT
    }

    private fun displayName(label: String): String =
        label.split('-').joinToString(" ") { word ->
            word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }

    const val UNKNOWN_TOWER_HEALTH = 1_000
    private const val MIN_THREAT_CONFIDENCE = 0.48f
    private const val MIN_HAND_CONFIDENCE_PERCENT = 35
}
