package com.arenaai.clash.capture

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Offline OCR probe for the elixir counter.
 *
 * This deliberately reports a candidate, not a trusted game state: card costs,
 * timers and other UI digits can resemble the elixir value. Coordinates are
 * restricted to the lower-left HUD area and must be validated on-device.
 */
class ElixirOcr {
    data class Candidate(val value: Int, val confidence: Float, val bounds: Rect)

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun recognize(bitmap: Bitmap, onResult: (Candidate?) -> Unit) {
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val candidates = result.textBlocks
                    .flatMap { it.lines }
                    .flatMap { it.elements }
                    .mapNotNull { element ->
                        val value = element.text.trim().toIntOrNull() ?: return@mapNotNull null
                        val bounds = element.boundingBox ?: return@mapNotNull null
                        if (value !in 0..10) return@mapNotNull null
                        val centerX = bounds.exactCenterX() / bitmap.width
                        val centerY = bounds.exactCenterY() / bitmap.height
                        if (centerX !in 0.02f..0.38f || centerY !in 0.62f..0.99f) return@mapNotNull null
                        Candidate(value, element.confidence ?: 0f, bounds)
                    }
                onResult(candidates.maxByOrNull { it.confidence })
            }
            .addOnFailureListener { onResult(null) }
    }

    fun close() = recognizer.close()
}
