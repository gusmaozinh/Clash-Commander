package com.arenaai.clash.capture

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Experimental offline visual-change detector for the opponent half of the arena.
 * It reports activity zones only; it does NOT identify a troop or card.
 */
class OpponentActivityDetector(
    private val columns: Int = 8,
    private val rows: Int = 5,
    private val changeThreshold: Float = 24f,
    private val minChangedCells: Int = 3,
    private val cooldownMs: Long = 1_800L
) {
    data class Activity(
        val changedCells: Int,
        val zones: List<String>,
        val timestamp: Long
    )

    private var previous: FloatArray? = null
    private var lastEventAt = 0L

    @Synchronized
    fun analyze(frame: Bitmap, now: Long = System.currentTimeMillis()): Activity? {
        if (frame.width < 100 || frame.height < 100) return null
        val current = sampleOpponentHalf(frame)
        val old = previous
        previous = current
        if (old == null || old.size != current.size) return null

        val changed = mutableListOf<Int>()
        // Each sampled cell occupies exactly three entries (R, G, B).
        // Iterate over cells, not the raw FloatArray indices, otherwise offset
        // can run past the end of the array and crash capture with index 120.
        val cellCount = current.size / 3
        for (cellIndex in 0 until cellCount) {
            val offset = cellIndex * 3
            val delta = (abs(current[offset] - old[offset]) +
                abs(current[offset + 1] - old[offset + 1]) +
                abs(current[offset + 2] - old[offset + 2])) / 3f
            if (delta >= changeThreshold) changed += cellIndex
        }

        if (changed.size < minChangedCells || now - lastEventAt < cooldownMs) return null
        lastEventAt = now
        val zones = changed.take(4).map { index ->
            val row = index / columns
            val col = index % columns
            "setor ${row + 1},${col + 1}"
        }
        return Activity(changed.size, zones, now)
    }

    @Synchronized
    fun reset() {
        previous = null
        lastEventAt = 0L
    }

    private fun sampleOpponentHalf(bitmap: Bitmap): FloatArray {
        // Approximate battlefield opponent half; excludes top status bar and river/player half.
        val left = (bitmap.width * 0.06f).toInt()
        val right = (bitmap.width * 0.94f).toInt()
        val top = (bitmap.height * 0.14f).toInt()
        val bottom = (bitmap.height * 0.47f).toInt()
        val cellWidth = ((right - left) / columns).coerceAtLeast(1)
        val cellHeight = ((bottom - top) / rows).coerceAtLeast(1)
        val result = FloatArray(columns * rows * 3)

        for (row in 0 until rows) {
            for (col in 0 until columns) {
                var red = 0L
                var green = 0L
                var blue = 0L
                var count = 0
                val x0 = left + col * cellWidth
                val y0 = top + row * cellHeight
                // Sparse sampling keeps this inexpensive on mid-range phones.
                for (sy in 0..4) {
                    for (sx in 0..4) {
                        val x = (x0 + (cellWidth - 1) * sx / 4).coerceIn(0, bitmap.width - 1)
                        val y = (y0 + (cellHeight - 1) * sy / 4).coerceIn(0, bitmap.height - 1)
                        val pixel = bitmap.getPixel(x, y)
                        red += (pixel shr 16) and 0xFF
                        green += (pixel shr 8) and 0xFF
                        blue += pixel and 0xFF
                        count++
                    }
                }
                val index = (row * columns + col) * 3
                result[index] = red.toFloat() / count
                result[index + 1] = green.toFloat() / count
                result[index + 2] = blue.toFloat() / count
            }
        }
        return result
    }
}
