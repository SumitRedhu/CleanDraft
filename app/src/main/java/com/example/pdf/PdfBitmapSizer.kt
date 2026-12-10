package com.example.pdf

import kotlin.math.roundToInt
import kotlin.math.sqrt

data class PdfBitmapSize(
    val width: Int,
    val height: Int
)

object PdfBitmapSizer {

    private const val DEFAULT_MAX_DIMENSION_PX = 4096
    private const val DEFAULT_MAX_PIXELS = 10_000_000L
    private const val DEFAULT_MIN_SIDE_PX = 64

    fun calculatePageRenderSize(
        pageWidth: Int,
        pageHeight: Int,
        targetWidthPx: Int,
        maxDimensionPx: Int = DEFAULT_MAX_DIMENSION_PX,
        maxPixels: Long = DEFAULT_MAX_PIXELS,
        minSidePx: Int = DEFAULT_MIN_SIDE_PX
    ): PdfBitmapSize {
        val safePageW = pageWidth.coerceAtLeast(1).toDouble()
        val safePageH = pageHeight.coerceAtLeast(1).toDouble()
        val safeMin = minSidePx.coerceIn(16, maxDimensionPx)

        var width = targetWidthPx.coerceIn(safeMin, maxDimensionPx).toDouble()
        var height = width * (safePageH / safePageW)

        if (height > maxDimensionPx) {
            val scale = maxDimensionPx.toDouble() / height
            width *= scale
            height = maxDimensionPx.toDouble()
        }

        if (width > maxDimensionPx) {
            val scale = maxDimensionPx.toDouble() / width
            height *= scale
            width = maxDimensionPx.toDouble()
        }

        val pixelCount = width * height
        if (pixelCount > maxPixels.toDouble() && pixelCount > 0.0) {
            val scale = sqrt(maxPixels.toDouble() / pixelCount)
            width *= scale
            height *= scale
        }

        val outW = width.roundToInt().coerceIn(safeMin, maxDimensionPx)
        val outH = height.roundToInt().coerceIn(safeMin, maxDimensionPx)
        return PdfBitmapSize(width = outW, height = outH)
    }
}
