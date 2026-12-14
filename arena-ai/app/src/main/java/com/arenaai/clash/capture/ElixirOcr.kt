package com.arenaai.clash.capture

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Offline OCR probe for the elixir counter.
 *
 * The original full-screen OCR made the tiny lower-left counter compete with
 * card costs and match UI. Crop the meter area and enlarge it before OCR so
 * the counter has enough pixels to be recognized on 432x960 devices.
 */
class ElixirOcr {
    data class Candidate(val value: Int, val confidence: Float, val bounds: Rect)

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun recognize(bitmap: Bitmap, onResult: (Candidate?) -> Unit) {
        val crop: Bitmap
        val enlarged: Bitmap
        try {
            val left = (bitmap.width * HUD_LEFT).toInt().coerceIn(0, bitmap.width - 1)
            val top = (bitmap.height * HUD_TOP).toInt().coerceIn(0, bitmap.height - 1)
            val right = (bitmap.width * HUD_RIGHT).toInt().coerceIn(left + 1, bitmap.width)
            val bottom = bitmap.height
            crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
            enlarged = Bitmap.createScaledBitmap(crop, crop.width * UPSCALE, crop.height * UPSCALE, true)
            if (enlarged !== crop) crop.recycle()
        } catch (error: Exception) {
            Log.w(TAG, "Could not prepare elixir HUD crop", error)
            onResult(null)
            return
        }

        val image = InputImage.fromBitmap(enlarged, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val candidates = result.textBlocks
                    .flatMap { it.lines }
                    .flatMap { it.elements }
                    .mapNotNull { element ->
                        val value = element.text.trim().toIntOrNull() ?: return@mapNotNull null
                        val bounds = element.boundingBox ?: return@mapNotNull null
                        if (value !in 0..10) return@mapNotNull null
                        val centerX = bounds.exactCenterX() / enlarged.width
                        val centerY = bounds.exactCenterY() / enlarged.height
                        // This crop is limited to the elixir counter, excluding the four card costs.
                        if (centerX !in 0.04f..0.96f || centerY !in 0.04f..0.96f) return@mapNotNull null
                        val confidence = (element.confidence ?: 0f).takeIf { it > 0f } ?: 0.76f
                        Candidate(value, confidence, bounds)
                    }
                onResult(candidates.maxByOrNull { it.confidence })
            }
            .addOnFailureListener {
                Log.w(TAG, "Elixir HUD OCR failed", it)
                onResult(null)
            }
            .addOnCompleteListener {
                if (!enlarged.isRecycled) enlarged.recycle()
            }
    }

    fun close() = recognizer.close()

    companion object {
        private const val TAG = "ArenaElixirOCR"
        private const val HUD_LEFT = 0.02f
        private const val HUD_TOP = 0.88f
        private const val HUD_RIGHT = 0.25f
        private const val UPSCALE = 3
    }
}
