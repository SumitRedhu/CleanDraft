package com.example.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle

internal object BitmapExifHelper {

    fun applyExifOrientation(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }

        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
            }
            rotated
        }.getOrDefault(bitmap)
    }
}

internal data class VisualPdfTransform(
    val box: PDRectangle,
    val visualWidth: Float,
    val visualHeight: Float,
    val rotationDegrees: Int
) {
    /**
     * Converts visual upright page coordinates (origin at bottom-left of visual upright page,
     * vx in [0, visualWidth], vy in [0, visualHeight]) into a PDFBox Matrix in unrotated
     * page user space so drawings/text appear upright regardless of page.rotation.
     */
    fun toPdfContentMatrix(vx: Float, vy: Float, localAngleDeg: Double = 0.0): com.tom_roush.pdfbox.util.Matrix {
        val w = box.width
        val h = box.height
        val x0 = box.lowerLeftX
        val y0 = box.lowerLeftY
        val (tx, ty, baseDeg) = when (rotationDegrees) {
            90 -> Triple(x0 + (w - vy), y0 + vx, 90.0)
            180 -> Triple(x0 + (w - vx), y0 + (h - vy), 180.0)
            270 -> Triple(x0 + vy, y0 + (h - vx), -90.0)
            else -> Triple(x0 + vx, y0 + vy, 0.0)
        }
        return com.tom_roush.pdfbox.util.Matrix.getRotateInstance(
            Math.toRadians(baseDeg + localAngleDeg),
            tx,
            ty
        )
    }

    /**
     * Maps a normalized visual rectangle (top-down UI normLeft..normRight, normTop..normBottom)
     * into an unrotated PDF axis-aligned box [pdfX, pdfY, pdfW, pdfH] in user space.
     */
    fun normVisualRectToPdfBox(
        normLeft: Float,
        normTop: Float,
        normRight: Float,
        normBottom: Float
    ): FloatArray {
        val vx1 = normLeft * visualWidth
        val vx2 = normRight * visualWidth
        val vyBottom = (1f - normBottom) * visualHeight
        val vyTop = (1f - normTop) * visualHeight

        val w = box.width
        val h = box.height
        val x0 = box.lowerLeftX
        val y0 = box.lowerLeftY

        return when (rotationDegrees) {
            90 -> {
                val px = x0 + (w - vyTop)
                val py = y0 + vx1
                val pw = (vyTop - vyBottom).coerceAtLeast(1f)
                val ph = (vx2 - vx1).coerceAtLeast(1f)
                floatArrayOf(px, py, pw, ph)
            }
            180 -> {
                val px = x0 + (w - vx2)
                val py = y0 + (h - vyTop)
                val pw = (vx2 - vx1).coerceAtLeast(1f)
                val ph = (vyTop - vyBottom).coerceAtLeast(1f)
                floatArrayOf(px, py, pw, ph)
            }
            270 -> {
                val px = x0 + vyBottom
                val py = y0 + (h - vx2)
                val pw = (vyTop - vyBottom).coerceAtLeast(1f)
                val ph = (vx2 - vx1).coerceAtLeast(1f)
                floatArrayOf(px, py, pw, ph)
            }
            else -> {
                floatArrayOf(
                    x0 + vx1,
                    y0 + vyBottom,
                    (vx2 - vx1).coerceAtLeast(1f),
                    (vyTop - vyBottom).coerceAtLeast(1f)
                )
            }
        }
    }

    companion object {
        fun fromPage(page: PDPage): VisualPdfTransform {
            val box = page.cropBox ?: page.mediaBox
            val rot = ((page.rotation % 360) + 360) % 360
            val swapped = rot == 90 || rot == 270
            return VisualPdfTransform(
                box = box,
                visualWidth = if (swapped) box.height else box.width,
                visualHeight = if (swapped) box.width else box.height,
                rotationDegrees = rot
            )
        }
    }
}
