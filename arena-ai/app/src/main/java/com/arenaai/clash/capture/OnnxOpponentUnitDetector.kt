package com.arenaai.clash.capture

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the PBatch Clash Royale battlefield model locally.
 * Model input: RGB uint8 NHWC [1,489,368,3].
 * Model output: paired ally/enemy class channels in tile_probs [1,220,64,36].
 */
data class EnemyUnitDetection(
    val unit: String,
    val confidence: Float,
    val gridX: Int,
    val gridY: Int
)

class OnnxOpponentUnitDetector(context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val modelBytes = context.assets.open(MODEL_FILE).use { it.readBytes() }
        session = environment.createSession(modelBytes)
    }

    @Synchronized
    fun detect(frame: Bitmap): List<EnemyUnitDetection> {
        val cropTop = (frame.height * 0.05f).toInt().coerceIn(0, frame.height - 1)
        val cropBottom = (frame.height * 0.80f).toInt().coerceIn(cropTop + 1, frame.height)
        val arena = Bitmap.createBitmap(frame, 0, cropTop, frame.width, cropBottom - cropTop)
        val resized = Bitmap.createScaledBitmap(arena, INPUT_WIDTH, INPUT_HEIGHT, true)
        if (arena !== frame) arena.recycle()
        if (resized !== arena) resized.let { /* owned until finally */ }

        try {
            val pixels = IntArray(INPUT_WIDTH * INPUT_HEIGHT)
            resized.getPixels(pixels, 0, INPUT_WIDTH, 0, 0, INPUT_WIDTH, INPUT_HEIGHT)
            val input = ByteBuffer.allocateDirect(INPUT_WIDTH * INPUT_HEIGHT * 3)
                .order(ByteOrder.nativeOrder())
            for (pixel in pixels) {
                input.put(((pixel shr 16) and 0xFF).toByte())
                input.put(((pixel shr 8) and 0xFF).toByte())
                input.put((pixel and 0xFF).toByte())
            }
            input.rewind()
            val tensor = OnnxTensor.createTensor(
                environment, input,
                longArrayOf(1, INPUT_HEIGHT.toLong(), INPUT_WIDTH.toLong(), 3),
                OnnxJavaType.UINT8
            )
            try {
                val inputName = session.inputNames.first()
                session.run(mapOf(inputName to tensor)).use { result ->
                    val output = result[0].value as OnnxTensor
                    val shape = output.info.shape
                    require(shape.size == 4 && shape[1] >= UNIT_NAMES.size * 2 && shape[2] == GRID_H.toLong() && shape[3] == GRID_W.toLong()) {
                        "Formato inesperado do detector: ${shape.contentToString()}"
                    }
                    val values = output.floatBuffer
                    val detections = ArrayList<EnemyUnitDetection>()
                    val planeSize = GRID_H * GRID_W
                    for (unitIndex in UNIT_NAMES.indices) {
                        val enemyChannel = unitIndex * 2 + 1
                        val channelOffset = enemyChannel * planeSize
                        for (gy in 0 until GRID_H) {
                            for (gx in 0 until GRID_W) {
                                val index = channelOffset + gy * GRID_W + gx
                                val confidence = values.get(index)
                                if (confidence < CONFIDENCE_THRESHOLD) continue
                                // Keep only local peaks to suppress adjacent activations for one troop.
                                var isPeak = true
                                for (dy in -1..1) for (dx in -1..1) {
                                    if (dx == 0 && dy == 0) continue
                                    val nx = gx + dx
                                    val ny = gy + dy
                                    if (nx in 0 until GRID_W && ny in 0 until GRID_H) {
                                        val neighbor = values.get(channelOffset + ny * GRID_W + nx)
                                        if (neighbor > confidence) isPeak = false
                                    }
                                }
                                if (isPeak) detections.add(
                                    EnemyUnitDetection(UNIT_NAMES[unitIndex], confidence, gx, gy)
                                )
                            }
                        }
                    }
                    return detections
                }
            } finally {
                tensor.close()
            }
        } finally {
            resized.recycle()
        }
    }

    override fun close() {
        session.close()
    }

    companion object {
        private const val MODEL_FILE = "units_tiles.onnx"
        private const val INPUT_WIDTH = 368
        private const val INPUT_HEIGHT = 489
        private const val GRID_W = 36
        private const val GRID_H = 64
        private const val CONFIDENCE_THRESHOLD = 0.40f

        // Class order is the upstream DETECTOR_UNITS order; channels are [ally, enemy].
        val UNIT_NAMES = listOf(
            "archer", "archer_queen", "balloon", "bandit", "barbarian", "barbarian_hut",
            "bat", "battle_healer", "battle_ram", "bomb_tower", "bomber", "bowler",
            "brawler", "cannon", "cannon_cart", "dark_prince", "dart_goblin", "electro_dragon",
            "electro_giant", "electro_spirit", "electro_wizard", "elite_barbarian",
            "elixir_collector", "elixir_golem_large", "elixir_golem_medium", "elixir_golem_small",
            "executioner", "fire_spirit", "firecracker", "fisherman", "flying_machine", "furnace",
            "giant", "giant_skeleton", "giant_snowball", "goblin", "goblin_cage", "goblin_drill",
            "goblin_hut", "golden_knight", "golem", "golemite", "guard", "heal_spirit", "hog",
            "hog_rider", "baby_dragon", "hunter", "ice_golem", "ice_spirit", "ice_wizard",
            "inferno_dragon", "inferno_tower", "knight", "lava_hound", "lava_pup", "little_prince",
            "lumberjack", "magic_archer", "mega_knight", "mega_minion", "mighty_miner", "miner",
            "minion", "mini_pekka", "monk", "mortar", "mother_witch", "musketeer", "night_witch",
            "pekka", "phoenix_egg", "phoenix_large", "phoenix_small", "prince", "princess",
            "ram_rider", "rascal_boy", "rascal_girl", "royal_ghost", "royal_giant",
            "royal_guardian", "royal_hog", "royal_recruit", "skeleton", "skeleton_dragon",
            "skeleton_king", "sparky", "spear_goblin", "tesla", "tombstone", "valkyrie",
            "wall_breaker", "witch", "wizard", "x_bow", "zappy", "berserker", "boss_bandit",
            "goblin_demolisher", "goblin_giant", "goblin_machine", "goblinstein",
            "goblinstein_doctor", "rune_giant", "skeleton_barrel", "spirit_empress",
            "spirit_empress_mounted", "suspicious_bush", "bomb"
        )
    }
}
