package com.arenaai.clash.capture

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the PBatch Clash Royale battlefield model locally.
 * Model input: RGB uint8 NHWC [1,480,352,3].
 * Model output: paired ally/enemy class channels in tile_probs [1,220,64,36].
 */
data class EnemyUnitDetection(
    val unit: String,
    val confidence: Float,
    val gridX: Float,
    val gridY: Float
)

class OnnxOpponentUnitDetector(context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val inputWidth: Int
    private val inputHeight: Int

    @Volatile
    var lastMaxEnemyConfidence: Float = 0f
        private set

    init {
        val modelBytes = context.assets.open(MODEL_FILE).use { it.readBytes() }
        session = environment.createSession(modelBytes)
        inputName = session.inputNames.first()
        val inputInfo = session.getInputInfo()[inputName]?.info as? TensorInfo
            ?: error("Entrada ONNX não é um tensor")
        val inputShape = inputInfo.shape
        require(inputShape.size == 4 && inputShape[0] == 1L && inputShape[3] == 3L) {
            "Formato de entrada ONNX inesperado: ${inputShape.contentToString()}"
        }
        inputHeight = inputShape[1].toInt()
        inputWidth = inputShape[2].toInt()
    }

    @Synchronized
    fun detect(frame: Bitmap): List<EnemyUnitDetection> {
        // Select the arena crop from the actual ONNX input shape. The model
        // repository has published both the legacy 352x480 crop and the newer
        // full-width 368x489 crop; assuming one shape silently distorts input.
        val arena = when {
            inputWidth == 352 && inputHeight == 480 -> {
                val left = (frame.width * (8f / 368f)).toInt().coerceIn(0, frame.width - 1)
                val top = (frame.height * (33f / 652f)).toInt().coerceIn(0, frame.height - 1)
                val right = (frame.width * (360f / 368f)).toInt().coerceIn(left + 1, frame.width)
                val bottom = (frame.height * (513f / 652f)).toInt().coerceIn(top + 1, frame.height)
                Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
            }
            inputWidth == 368 && inputHeight == 489 -> {
                val top = (frame.height * 0.05f).toInt().coerceIn(0, frame.height - 1)
                val bottom = (frame.height * 0.80f).toInt().coerceIn(top + 1, frame.height)
                Bitmap.createBitmap(frame, 0, top, frame.width, bottom - top)
            }
            else -> {
                // Unknown model dimensions: preserve its aspect ratio and center
                // the crop inside the documented 5%-80% battlefield strip.
                val roiTop = (frame.height * 0.05f).toInt().coerceIn(0, frame.height - 1)
                val roiBottom = (frame.height * 0.80f).toInt().coerceIn(roiTop + 1, frame.height)
                val roiHeight = roiBottom - roiTop
                val targetAspect = inputWidth.toFloat() / inputHeight.toFloat()
                val cropHeight = minOf(roiHeight, (frame.width / targetAspect).toInt().coerceAtLeast(1))
                val top = roiTop + (roiHeight - cropHeight) / 2
                Bitmap.createBitmap(frame, 0, top, frame.width, cropHeight)
            }
        }
        val resized = Bitmap.createScaledBitmap(arena, inputWidth, inputHeight, true)
        arena.recycle()

        try {
            val pixels = IntArray(inputWidth * inputHeight)
            resized.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
            val input = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3)
                .order(ByteOrder.nativeOrder())
            for (pixel in pixels) {
                input.put(((pixel shr 16) and 0xFF).toByte())
                input.put(((pixel shr 8) and 0xFF).toByte())
                input.put((pixel and 0xFF).toByte())
            }
            input.rewind()
            val tensor = OnnxTensor.createTensor(
                environment, input,
                longArrayOf(1, inputHeight.toLong(), inputWidth.toLong(), 3),
                OnnxJavaType.UINT8
            )
            try {
                session.run(mapOf(inputName to tensor)).use { result ->
                    val probabilityTensor = result.get("tile_probs").orElseThrow() as OnnxTensor
                    val offsetTensor = result.get("foot_offsets").orElseThrow() as OnnxTensor
                    val shape = probabilityTensor.info.shape
                    require(shape.size == 4 && shape[1] >= UNIT_NAMES.size * 2 && shape[2] == GRID_H.toLong() && shape[3] == GRID_W.toLong()) {
                        "Formato inesperado do detector: ${shape.contentToString()}"
                    }
                    require(offsetTensor.info.shape.contentEquals(longArrayOf(1, 2, GRID_H.toLong(), GRID_W.toLong()))) {
                        "Formato inesperado de foot_offsets: ${offsetTensor.info.shape.contentToString()}"
                    }
                    val values = probabilityTensor.floatBuffer
                    val offsets = offsetTensor.floatBuffer
                    val detections = ArrayList<EnemyUnitDetection>()
                    val planeSize = GRID_H * GRID_W
                    var maxEnemyProbability = 0f
                    for (unitIndex in UNIT_NAMES.indices) {
                        val channelOffset = (unitIndex * 2 + 1) * planeSize
                        val classCandidates = ArrayList<EnemyUnitDetection>()
                        for (gy in 0 until GRID_H) {
                            for (gx in 0 until GRID_W) {
                                val index = gy * GRID_W + gx
                                val confidence = values.get(channelOffset + index)
                                if (confidence.isFinite() && confidence > maxEnemyProbability) {
                                    maxEnemyProbability = confidence
                                }
                                if (!confidence.isFinite() || confidence < CONFIDENCE_THRESHOLD) continue
                                var isPeak = true
                                for (dy in -1..1) for (dx in -1..1) {
                                    if (dx == 0 && dy == 0) continue
                                    val nx = gx + dx
                                    val ny = gy + dy
                                    if (nx in 0 until GRID_W && ny in 0 until GRID_H &&
                                        values.get(channelOffset + ny * GRID_W + nx) > confidence
                                    ) isPeak = false
                                }
                                if (!isPeak) continue
                                // The model predicts the troop's feet as offsets in half-tile cells.
                                val footRow = gy + offsets.get(index)
                                val footCol = gx + offsets.get(planeSize + index)
                                classCandidates.add(
                                    EnemyUnitDetection(UNIT_NAMES[unitIndex], confidence, footCol, footRow)
                                )
                            }
                        }
                        // Merge neighbouring activations that point to the same troop foot.
                        val kept = ArrayList<EnemyUnitDetection>()
                        for (candidate in classCandidates.sortedByDescending { it.confidence }) {
                            if (kept.none {
                                val dx = it.gridX - candidate.gridX
                                val dy = it.gridY - candidate.gridY
                                dx * dx + dy * dy <= MERGE_RADIUS_CELLS * MERGE_RADIUS_CELLS
                            }) kept.add(candidate)
                        }
                        detections.addAll(kept)
                    }
                    lastMaxEnemyConfidence = maxEnemyProbability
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
        private const val GRID_W = 36
        private const val GRID_H = 64
        private const val CONFIDENCE_THRESHOLD = 0.40f
        private const val MERGE_RADIUS_CELLS = 1.2f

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
