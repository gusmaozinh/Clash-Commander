package com.arenaai.clash.capture

/**
 * Turns persistent enemy-unit detections into one deployment event.
 * Moving units are matched by class and nearby battlefield position, so a
 * troop seen in successive screenshots is not charged repeatedly.
 */
class EnemyUnitDeploymentTracker(
    private val matchRadiusCells: Float = 18f,
    private val persistenceMs: Long = 5_000L,
    private val sameCardBurstMs: Long = 1_400L
) {
    data class Play(val cardLabel: String, val elixirCost: Int, val atMs: Long)

    private data class Track(
        val unit: String,
        var x: Float,
        var y: Float,
        var lastSeenMs: Long,
        var consecutiveHits: Int,
        var eventEmitted: Boolean = false
    )

    private val tracks = mutableListOf<Track>()
    private val lastCardEvent = mutableMapOf<String, Long>()

    // Only units whose troop sprite identifies one card and cost are charged.
    // Ambiguous units (goblins, skeletons, minions, bats, etc.) are ignored.
    private val cardByUnit = mapOf(
        "archer" to ("archers" to 3),
        "barbarian" to ("barbarians" to 5),
        "baby_dragon" to ("baby-dragon" to 4),
        "barbarian_hut" to ("barbarian-hut" to 6),
        "berserker" to ("berserker" to 2),
        "boss_bandit" to ("boss-bandit" to 6),
        "elixir_collector" to ("elixir-collector" to 6),
        "furnace" to ("furnace" to 4),
        "goblin_demolisher" to ("goblin-demolisher" to 4),
        "goblin_drill" to ("goblin-drill" to 4),
        "goblin_hut" to ("goblin-hut" to 4),
        "goblin_giant" to ("goblin-giant" to 6),
        "golem" to ("golem" to 8),
        "heal_spirit" to ("heal-spirit" to 1),
        "skeleton_king" to ("skeleton-king" to 4),
        "tombstone" to ("tombstone" to 3),
        "rune_giant" to ("rune-giant" to 4),
        "goblinstein" to ("goblinstein" to 5),
        "goblin_machine" to ("goblin-machine" to 5),

        "archer_queen" to ("archer-queen" to 5),
        "balloon" to ("balloon" to 5),
        "bandit" to ("bandit" to 3),
        "battle_healer" to ("battle-healer" to 4),
        "battle_ram" to ("battle-ram" to 4),
        "bomb_tower" to ("bomb-tower" to 4),
        "bomber" to ("bomber" to 2),
        "bowler" to ("bowler" to 5),
        "cannon" to ("cannon" to 3),
        "cannon_cart" to ("cannon-cart" to 5),
        "dark_prince" to ("dark-prince" to 4),
        "dart_goblin" to ("dart-goblin" to 3),
        "electro_dragon" to ("electro-dragon" to 5),
        "electro_giant" to ("electro-giant" to 7),
        "electro_spirit" to ("electro-spirit" to 1),
        "electro_wizard" to ("electro-wizard" to 4),
        "elite_barbarian" to ("elite-barbarians" to 6),
        "executioner" to ("executioner" to 5),
        "fire_spirit" to ("fire-spirit" to 1),
        "firecracker" to ("firecracker" to 3),
        "fisherman" to ("fisherman" to 3),
        "flying_machine" to ("flying-machine" to 4),
        "giant" to ("giant" to 5),
        "giant_skeleton" to ("giant-skeleton" to 6),
        "goblin_cage" to ("goblin-cage" to 4),
        "golden_knight" to ("golden-knight" to 4),
        "hog_rider" to ("hog-rider" to 4),
        "hog" to ("hog-rider" to 4),
        "hunter" to ("hunter" to 4),
        "ice_golem" to ("ice-golem" to 2),
        "ice_spirit" to ("ice-spirit" to 1),
        "ice_wizard" to ("ice-wizard" to 3),
        "inferno_dragon" to ("inferno-dragon" to 4),
        "inferno_tower" to ("inferno-tower" to 5),
        "knight" to ("knight" to 3),
        "lava_hound" to ("lava-hound" to 7),
        "lumberjack" to ("lumberjack" to 4),
        "little_prince" to ("little-prince" to 3),
        "magic_archer" to ("magic-archer" to 4),
        "mega_knight" to ("mega-knight" to 7),
        "mega_minion" to ("mega-minion" to 3),
        "mighty_miner" to ("mighty-miner" to 4),
        "miner" to ("miner" to 3),
        "mini_pekka" to ("mini-pekka" to 4),
        "monk" to ("monk" to 5),
        "mortar" to ("mortar" to 4),
        "mother_witch" to ("mother-witch" to 4),
        "musketeer" to ("musketeer" to 4),
        "night_witch" to ("night-witch" to 4),
        "pekka" to ("pekka" to 7),
        "prince" to ("prince" to 5),
        "princess" to ("princess" to 3),
        "ram_rider" to ("ram-rider" to 5),
        "rascal_boy" to ("rascals" to 5),
        "rascal_girl" to ("rascals" to 5),
        "royal_ghost" to ("royal-ghost" to 3),
        "royal_giant" to ("royal-giant" to 6),
        "royal_hog" to ("royal-hogs" to 5),
        "skeleton_dragon" to ("skeleton-dragons" to 4),
        "zappy" to ("zappies" to 4),
        "suspicious_bush" to ("suspicious-bush" to 2),
        "spirit_empress" to ("spirit-empress" to 6),
        "spirit_empress_mounted" to ("spirit-empress" to 6),
        "royal_recruit" to ("royal-recruits" to 7),
        "sparky" to ("sparky" to 6),
        "tesla" to ("tesla" to 4),
        "valkyrie" to ("valkyrie" to 4),
        "wall_breaker" to ("wall-breakers" to 2),
        "witch" to ("witch" to 5),
        "wizard" to ("wizard" to 5),
        "x_bow" to ("x-bow" to 6),
        "elixir_golem_large" to ("elixir-golem" to 3),
        "phoenix_large" to ("phoenix" to 4),
        "skeleton_barrel" to ("skeleton-barrel" to 3)
    )

    @Synchronized
    fun process(detections: List<EnemyUnitDetection>, nowMs: Long): List<Play> {
        tracks.removeAll { nowMs - it.lastSeenMs > persistenceMs || nowMs < it.lastSeenMs }
        val plays = mutableListOf<Play>()
        val seenThisFrame = mutableSetOf<Track>()

        // Track the entire arena. If a troop is first recognized only after crossing
        // the bridge, it is still an opponent deployment and must be charged once.
        for (detection in detections.sortedByDescending { it.confidence }) {
            if (detection.confidence < MIN_DEPLOYMENT_CONFIDENCE) continue
            val card = cardByUnit[detection.unit] ?: continue
            val existing = tracks.asSequence()
                .filter { it.unit == detection.unit && it !in seenThisFrame }
                .map { track ->
                    val dx = track.x - detection.gridX
                    val dy = track.y - detection.gridY
                    track to (dx * dx + dy * dy)
                }
                .filter { it.second <= matchRadiusCells * matchRadiusCells }
                .minByOrNull { it.second }
                ?.first

            if (existing != null) {
                existing.x = detection.gridX
                existing.y = detection.gridY
                existing.lastSeenMs = nowMs
                existing.consecutiveHits += 1
                if (!existing.eventEmitted && existing.consecutiveHits >= REQUIRED_CONFIRMATION_FRAMES) {
                    val (cardLabel, cost) = card
                    val last = lastCardEvent[cardLabel]
                    if (last == null || (nowMs >= last && nowMs - last >= sameCardBurstMs)) {
                        plays.add(Play(cardLabel, cost, nowMs))
                        lastCardEvent[cardLabel] = nowMs
                        existing.eventEmitted = true
                    }
                }
                seenThisFrame.add(existing)
                continue
            }

            // High-confidence first sightings are charged immediately to avoid
            // adding a full detector interval of latency. Medium-confidence
            // sightings still require a second frame to reduce false positives.
            val newTrack = Track(detection.unit, detection.gridX, detection.gridY, nowMs, 1)
            if (detection.confidence >= IMMEDIATE_DEPLOYMENT_CONFIDENCE) {
                val (cardLabel, cost) = card
                val last = lastCardEvent[cardLabel]
                if (last == null || (nowMs >= last && nowMs - last >= sameCardBurstMs)) {
                    plays.add(Play(cardLabel, cost, nowMs))
                    lastCardEvent[cardLabel] = nowMs
                    newTrack.eventEmitted = true
                }
            }
            tracks.add(newTrack)
            seenThisFrame.add(newTrack)
        }
        lastCardEvent.entries.removeAll { nowMs - it.value > 8_000L }
        return plays
    }

    companion object {
        private const val MIN_DEPLOYMENT_CONFIDENCE = 0.48f
        private const val IMMEDIATE_DEPLOYMENT_CONFIDENCE = 0.52f
        private const val REQUIRED_CONFIRMATION_FRAMES = 2
    }

    @Synchronized
    fun reset() {
        tracks.clear()
        lastCardEvent.clear()
    }
}
