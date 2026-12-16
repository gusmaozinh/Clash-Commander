package com.arenaai.clash.capture

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.json.JSONObject
import org.pytorch.IValue
import org.pytorch.LiteModuleLoader
import org.pytorch.Module
import org.pytorch.Tensor

/**
 * Offline card-hand recognition using the repository's bundled 103-class model.
 * Results are visual candidates only until checked against real match screenshots.
 */
class HandCardRecognizer {
    data class CardCandidate(val slot: Int, val name: String, val confidence: Float)

    @Volatile private var module: Module? = null
    private var classNames: Map<Int, String> = emptyMap()
    val isReady: Boolean get() = module != null && classNames.isNotEmpty()

    @Synchronized
    fun initialize(context: Context): Boolean {
        if (module != null && classNames.isNotEmpty()) return true
        return try {
            val loadedModule = LiteModuleLoader.loadModuleFromAsset(context.assets, MODEL_ASSET)
            val json = context.assets.open(CLASSES_ASSET).bufferedReader().use { it.readText() }
            val parsed = JSONObject(json)
            val names = buildMap {
                val keys = parsed.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key.toInt(), parsed.getString(key))
                }
            }
            if (names.isEmpty()) {
                loadedModule.destroy()
                false
            } else {
                classNames = names
                module = loadedModule
                Log.i(TAG, "Card model ready: ${names.size} classes")
                true
            }
        } catch (error: Exception) {
            Log.e(TAG, "Could not load card model", error)
            module = null
            classNames = emptyMap()
            false
        }
    }

    @Synchronized
    fun recognize(frame: Bitmap): List<CardCandidate> {
        val loaded = module ?: return emptyList()
        val slots = cardRegions(frame.width, frame.height)
        return slots.mapNotNull { (slot, region) ->
            val left = region[0].coerceIn(0, frame.width - 1)
            val top = region[1].coerceIn(0, frame.height - 1)
            val width = region[2].coerceAtMost(frame.width - left)
            val height = region[3].coerceAtMost(frame.height - top)
            if (width < 20 || height < 20) return@mapNotNull null

            var crop: Bitmap? = null
            try {
                crop = Bitmap.createBitmap(frame, left, top, width, height)
                val scaled = Bitmap.createScaledBitmap(crop, INPUT_SIZE, INPUT_SIZE, true)
                val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
                scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
                if (scaled !== crop) scaled.recycle()

                val planeSize = INPUT_SIZE * INPUT_SIZE
                val values = FloatArray(planeSize * 3)
                var brightnessSum = 0f
                for (i in pixels.indices) {
                    val pixel = pixels[i]
                    val red = ((pixel shr 16) and 0xFF) / 255f
                    val green = ((pixel shr 8) and 0xFF) / 255f
                    val blue = (pixel and 0xFF) / 255f
                    values[i] = red
                    values[planeSize + i] = green
                    values[planeSize * 2 + i] = blue
                    brightnessSum += (red + green + blue) / 3f
                }
                // Match the original classifier's brightness normalization.
                val meanBrightness = brightnessSum / planeSize
                if (meanBrightness > 0.01f) {
                    val brightnessScale = TARGET_BRIGHTNESS / meanBrightness
                    if (brightnessScale > 1.1f || brightnessScale < 0.9f) {
                        for (i in values.indices) {
                            values[i] = (values[i] * brightnessScale).coerceIn(0f, 1f)
                        }
                    }
                }
                val tensor = Tensor.fromBlob(
                    values,
                    longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
                )
                val scores = loaded.forward(IValue.from(tensor)).toTensor().dataAsFloatArray
                if (scores.isEmpty()) return@mapNotNull null
                var bestIndex = -1
                var bestScore = Float.NEGATIVE_INFINITY
                for (index in scores.indices) {
                    if (scores[index] > bestScore) {
                        bestScore = scores[index]
                        bestIndex = index
                    }
                }
                val name = classNames[bestIndex] ?: return@mapNotNull null
                if (bestScore < MIN_CONFIDENCE) return@mapNotNull null
                CardCandidate(slot, name, bestScore.coerceIn(0f, 1f))
            } catch (error: Exception) {
                Log.w(TAG, "Card slot $slot classification failed", error)
                null
            } finally {
                crop?.recycle()
            }
        }
    }

    @Synchronized
    fun close() {
        try { module?.destroy() } catch (_: Exception) {}
        module = null
        classNames = emptyMap()
    }

    private fun cardRegions(frameWidth: Int, frameHeight: Int): List<Pair<Int, IntArray>> {
        // Ratios are derived from the calibrated 1080 x 2340 full-screen layout.
        val reference = listOf(
            intArrayOf(248, 2025, 177, 215),
            intArrayOf(452, 2025, 176, 215),
            intArrayOf(654, 2025, 177, 215),
            intArrayOf(858, 2025, 177, 215)
        )
        return reference.mapIndexed { index, rect ->
            index to intArrayOf(
                (rect[0] * frameWidth / 1080f).toInt(),
                (rect[1] * frameHeight / 2340f).toInt(),
                (rect[2] * frameWidth / 1080f).toInt(),
                (rect[3] * frameHeight / 2340f).toInt()
            )
        }
    }

    companion object {
        private const val TAG = "ArenaHandCards"
        private const val MODEL_ASSET = "card_classifier.ptl"
        private const val CLASSES_ASSET = "card_classes.json"
        private const val INPUT_SIZE = 224
        private const val MIN_CONFIDENCE = 0.05f
        private const val TARGET_BRIGHTNESS = 0.45f
    }
}
