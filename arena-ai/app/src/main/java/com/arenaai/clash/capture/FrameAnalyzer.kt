package com.arenaai.clash.capture

import android.media.Image
import kotlin.math.max

/**
 * Lightweight on-device frame sampler.
 * Produces visual diagnostics only; it does not identify Clash Royale objects.
 */
data class FrameDiagnostics(
    val width: Int,
    val height: Int,
    val samples: Int,
    val red: Int,
    val green: Int,
    val blue: Int,
    val topBrightness: Int,
    val middleBrightness: Int,
    val bottomBrightness: Int,
    val regionBrightness: List<Int>
)

class FrameAnalyzer {
    fun analyze(image: Image): FrameDiagnostics? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        if (width <= 0 || height <= 0) return null

        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride < 4 || rowStride <= 0) return null

        var red = 0L
        var green = 0L
        var blue = 0L
        var top = 0L
        var middle = 0L
        var bottom = 0L
        var count = 0L
        var topCount = 0L
        var middleCount = 0L
        var bottomCount = 0L
        val regionTotals = LongArray(9)
        val regionCounts = LongArray(9)

        val stepX = max(1, width / 80)
        val stepY = max(1, height / 120)

        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val index = (crop.top + y) * rowStride + (crop.left + x) * pixelStride
                if (index >= 0 && index + 2 < buffer.limit()) {
                    val r = buffer.get(index).toInt() and 0xFF
                    val g = buffer.get(index + 1).toInt() and 0xFF
                    val b = buffer.get(index + 2).toInt() and 0xFF
                    val brightness = (r * 299 + g * 587 + b * 114) / 1000
                    red += r
                    green += g
                    blue += b
                    count++
                    val regionColumn = (x * 3 / width).coerceIn(0, 2)
                    val regionRow = (y * 3 / height).coerceIn(0, 2)
                    val regionIndex = regionRow * 3 + regionColumn
                    regionTotals[regionIndex] += brightness.toLong()
                    regionCounts[regionIndex]++
                    when {
                        y < height / 3 -> { top += brightness; topCount++ }
                        y < height * 2 / 3 -> { middle += brightness; middleCount++ }
                        else -> { bottom += brightness; bottomCount++ }
                    }
                }
                x += stepX
            }
            y += stepY
        }

        if (count == 0L) return null
        return FrameDiagnostics(
            width = width,
            height = height,
            samples = count.toInt(),
            red = (red / count).toInt(),
            green = (green / count).toInt(),
            blue = (blue / count).toInt(),
            topBrightness = if (topCount > 0) (top / topCount).toInt() else 0,
            middleBrightness = if (middleCount > 0) (middle / middleCount).toInt() else 0,
            bottomBrightness = if (bottomCount > 0) (bottom / bottomCount).toInt() else 0,
            regionBrightness = (0 until 9).map { i ->
                if (regionCounts[i] > 0) (regionTotals[i] / regionCounts[i]).toInt() else 0
            }
        )
    }
}
