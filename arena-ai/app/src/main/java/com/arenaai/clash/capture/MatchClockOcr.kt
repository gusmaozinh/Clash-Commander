package com.arenaai.clash.capture

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Reads the visible standard match countdown.
 * A parsed clock string is the primary validation; ML Kit confidence can be null.
 */
class MatchClockOcr {
    data class Candidate(
        val remainingSeconds: Int,
        val elapsedSeconds: Int,
        val confidence: Float
    )

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun recognize(bitmap: Bitmap, onResult: (Candidate?, String) -> Unit) {
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                val candidates = result.textBlocks.flatMap { block ->
                    block.lines.flatMap { line ->
                        val bounds = line.boundingBox ?: return@flatMap emptyList()
                        val centerX = bounds.exactCenterX() / bitmap.width
                        val centerY = bounds.exactCenterY() / bitmap.height
                        // Allow for device aspect ratios and small OCR bounding-box shifts.
                        if (centerX !in 0.25f..0.75f || centerY !in 0.0f..0.25f) {
                            return@flatMap emptyList()
                        }

                        val lineCandidate = parseRemainingSeconds(line.text)?.let { remaining ->
                            Candidate(
                                remainingSeconds = remaining,
                                elapsedSeconds = 180 - remaining,
                                confidence = line.confidence ?: 0.70f
                            )
                        }
                        val elementCandidates = line.elements.mapNotNull { element ->
                            val remaining = parseRemainingSeconds(element.text) ?: return@mapNotNull null
                            Candidate(
                                remainingSeconds = remaining,
                                elapsedSeconds = 180 - remaining,
                                confidence = element.confidence ?: line.confidence ?: 0.70f
                            )
                        }
                        listOfNotNull(lineCandidate) + elementCandidates
                    }
                }
                onResult(candidates.maxByOrNull { it.confidence }, result.text.take(240))
            }
            .addOnFailureListener { onResult(null, "OCR falhou: ${it.javaClass.simpleName}") }
    }

    fun close() = recognizer.close()

    companion object {
        /** Accepts only the regular 3-minute countdown format, e.g. 2:59 or 0:07. */
        fun parseRemainingSeconds(rawText: String): Int? {
            val normalized = rawText.trim().replace('：', ':').replace(" ", "")
            val match = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(normalized) ?: return null
            val minutes = match.groupValues[1].toIntOrNull() ?: return null
            val seconds = match.groupValues[2].toIntOrNull() ?: return null
            if (seconds !in 0..59) return null
            val total = minutes * 60 + seconds
            return total.takeIf { it in 0..180 }
        }
    }
}
