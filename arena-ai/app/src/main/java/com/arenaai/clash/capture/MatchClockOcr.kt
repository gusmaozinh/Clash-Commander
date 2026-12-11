package com.arenaai.clash.capture

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Reads the visible match countdown for diagnostics.
 * It does not infer overtime or feed the enemy-elixir estimate yet.
 */
class MatchClockOcr {
    data class Candidate(
        val remainingSeconds: Int,
        val elapsedSeconds: Int,
        val confidence: Float
    )

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun recognize(bitmap: Bitmap, onResult: (Candidate?) -> Unit) {
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                val candidates = result.textBlocks
                    .flatMap { it.lines }
                    .flatMap { it.elements }
                    .mapNotNull { element ->
                        val bounds = element.boundingBox ?: return@mapNotNull null
                        val centerX = bounds.exactCenterX() / bitmap.width
                        val centerY = bounds.exactCenterY() / bitmap.height
                        if (centerX !in 0.34f..0.66f || centerY !in 0.01f..0.18f) return@mapNotNull null
                        val remaining = parseRemainingSeconds(element.text) ?: return@mapNotNull null
                        Candidate(
                            remainingSeconds = remaining,
                            elapsedSeconds = 180 - remaining,
                            confidence = element.confidence ?: 0f
                        )
                    }
                onResult(candidates.maxByOrNull { it.confidence })
            }
            .addOnFailureListener { onResult(null) }
    }

    fun close() = recognizer.close()

    companion object {
        /** Accepts only the regular 3-minute countdown format, e.g. 2:59 or 0:07. */
        fun parseRemainingSeconds(rawText: String): Int? {
            val match = Regex("^\\s*(\\d{1,2}):(\\d{2})\\s*$").matchEntire(rawText) ?: return null
            val minutes = match.groupValues[1].toIntOrNull() ?: return null
            val seconds = match.groupValues[2].toIntOrNull() ?: return null
            if (seconds !in 0..59) return null
            val total = minutes * 60 + seconds
            return total.takeIf { it in 0..180 }
        }
    }
}
