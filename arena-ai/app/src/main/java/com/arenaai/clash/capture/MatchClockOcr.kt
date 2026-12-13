package com.arenaai.clash.capture

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Reads the visible standard match countdown.
 * OCR on the Clash Royale clock can confuse the digit 2 with P and the
 * separator ':' with '-'; parsing is deliberately limited to clock-shaped text.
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
                val allLines = result.textBlocks.flatMap { it.lines }
                // Record clock-shaped text even when the position filter rejects it.
                val clockTrace = allLines.mapNotNull { line ->
                    val raw = line.text
                    if (parseRemainingSeconds(raw) == null) return@mapNotNull null
                    val bounds = line.boundingBox
                    val x = bounds?.exactCenterX()?.div(bitmap.width) ?: -1f
                    val y = bounds?.exactCenterY()?.div(bitmap.height) ?: -1f
                    val confidence = line.confidence ?: -1f
                    val accepted = x in 0.25f..0.85f && y in 0.04f..0.45f
                    "[$raw x=$x y=$y conf=$confidence região=$accepted]"
                }
                val candidates = result.textBlocks.flatMap { block ->
                    block.lines.flatMap { line ->
                        val bounds = line.boundingBox ?: return@flatMap emptyList()
                        val centerX = bounds.exactCenterX() / bitmap.width
                        val centerY = bounds.exactCenterY() / bitmap.height

                        // The clock is near the top, but its bounding box varies with
                        // device aspect ratio, scaling and OCR segmentation.
                        if (centerX !in 0.25f..0.85f || centerY !in 0.04f..0.45f) {
                            return@flatMap emptyList()
                        }

                        // Some Android resolutions split the timer into separate OCR
                        // elements (for example "2", ":" and "58"). Parse both the
                        // complete line and the concatenated elements.
                        val combinedText = line.elements.joinToString("") { it.text }
                        val lineCandidate = listOf(line.text, combinedText)
                            .mapNotNull { raw -> parseRemainingSeconds(raw)?.let { remaining ->
                                Candidate(
                                    remainingSeconds = remaining,
                                    elapsedSeconds = 180 - remaining,
                                    confidence = line.confidence ?: 0.70f
                                )
                            } }
                            .maxByOrNull { it.confidence }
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
                val trace = if (clockTrace.isEmpty()) " | Relógio candidato: nenhum texto mm:ss nas linhas OCR"
                    else " | Diagnóstico relógio: " + clockTrace.joinToString(" ")
                onResult(candidates.maxByOrNull { it.confidence }, (result.text.take(180) + trace).take(240))
            }
            .addOnFailureListener { onResult(null, "OCR falhou: ${it.javaClass.simpleName}") }
    }

    fun close() = recognizer.close()

    companion object {
        /** Accepts the regular 3-minute countdown, including common OCR confusions. */
        fun parseRemainingSeconds(rawText: String): Int? {
            var normalized = rawText.trim()
                .replace('：', ':')
                .replace(" ", "")
                .replace("\\n", "")

            // ML Kit has read the Clash Royale clock "2:30" as "P-30" in
            // the user's actual capture. Repair only this clock-shaped pattern.
            normalized = normalized.replace(Regex("^[Pp][:-]"), "2:")
            normalized = normalized.replace(Regex("^([0-3])-(\\d{2})$"), "$1:$2")

            // OCR may include neighboring labels or punctuation. Accept only
            // a clock-shaped mm:ss token, not arbitrary digits.
            val match = Regex("(?<!\\d)([0-3]?):([0-5]\\d)(?!\\d)").find(normalized)
                ?: Regex("(?<!\\d)([0-3]?)-([0-5]\\d)(?!\\d)").find(normalized)
                ?: return null
            val minutes = match.groupValues[1].toIntOrNull() ?: return null
            val seconds = match.groupValues[2].toIntOrNull() ?: return null
            if (seconds !in 0..59) return null
            val total = minutes * 60 + seconds
            return total.takeIf { it in 0..180 }
        }
    }
}
