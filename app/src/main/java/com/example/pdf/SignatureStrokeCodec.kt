package com.example.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import org.json.JSONArray
import org.json.JSONObject

data class NormPoint(
    val x: Float,
    val y: Float
)

data class SignatureStroke(
    val points: List<NormPoint>
)

object SignatureStrokeCodec {

    fun encodeStrokes(strokes: List<SignatureStroke>): String {
        val root = JSONArray()
        strokes.forEach { stroke ->
            val ptsArray = JSONArray()
            stroke.points.forEach { pt ->
                ptsArray.put(
                    JSONObject().apply {
                        put("x", pt.x.toDouble())
                        put("y", pt.y.toDouble())
                    }
                )
            }
            root.put(ptsArray)
        }
        return root.toString()
    }

    fun sanitizeNormalizedCoord(raw: Float): Float? =
        if (raw.isFinite()) raw.coerceIn(0f, 1f) else null

    fun decodeStrokes(json: String): List<SignatureStroke> {
        if (json.isBlank()) return emptyList()
        return try {
            val root = JSONArray(json)
            buildList {
                for (i in 0 until root.length()) {
                    val ptsArray = root.getJSONArray(i)
                    val pts = buildList {
                        for (j in 0 until ptsArray.length()) {
                            val obj = ptsArray.getJSONObject(j)
                            val cleanX = sanitizeNormalizedCoord(obj.getDouble("x").toFloat())
                            val cleanY = sanitizeNormalizedCoord(obj.getDouble("y").toFloat())
                            if (cleanX != null && cleanY != null) {
                                add(NormPoint(x = cleanX, y = cleanY))
                            }
                        }
                    }
                    if (pts.isNotEmpty()) add(SignatureStroke(pts))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun renderSignatureBitmap(
        strokes: List<SignatureStroke>,
        colorArgb: Int,
        strokeWidthFactor: Float,
        widthPx: Int = 720,
        heightPx: Int = 300
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = (widthPx * strokeWidthFactor).coerceIn(3f, 24f)
        }

        strokes.forEach { stroke ->
            val pts = stroke.points
            if (pts.isEmpty()) return@forEach
            if (pts.size == 1) {
                canvas.drawPoint(pts[0].x * widthPx, pts[0].y * heightPx, paint)
            } else {
                val path = Path()
                path.moveTo(pts[0].x * widthPx, pts[0].y * heightPx)
                for (i in 1 until pts.size) {
                    val prev = pts[i - 1]
                    val curr = pts[i]
                    val midX = ((prev.x + curr.x) / 2f) * widthPx
                    val midY = ((prev.y + curr.y) / 2f) * heightPx
                    path.quadTo(prev.x * widthPx, prev.y * heightPx, midX, midY)
                }
                val last = pts.last()
                path.lineTo(last.x * widthPx, last.y * heightPx)
                canvas.drawPath(path, paint)
            }
        }
        return bitmap
    }
}
