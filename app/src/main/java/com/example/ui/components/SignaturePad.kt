package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.example.pdf.NormPoint
import com.example.pdf.SignatureStroke

@Composable
fun SignatureDrawCanvas(
    strokes: List<SignatureStroke>,
    onStrokesChanged: (List<SignatureStroke>) -> Unit,
    inkColor: Color,
    strokeWidthFactor: Float,
    modifier: Modifier = Modifier
) {
    val activeStroke = remember { mutableStateListOf<NormPoint>() }
    val currentStrokes by rememberUpdatedState(strokes)
    val currentOnStrokesChanged by rememberUpdatedState(onStrokesChanged)

    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(Color.White)
            .border(1.5.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val pt = NormPoint((offset.x / w).coerceIn(0f, 1f), (offset.y / h).coerceIn(0f, 1f))
                    currentOnStrokesChanged(currentStrokes + SignatureStroke(listOf(pt)))
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        activeStroke.clear()
                        activeStroke.add(
                            NormPoint((offset.x / w).coerceIn(0f, 1f), (offset.y / h).coerceIn(0f, 1f))
                        )
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        activeStroke.add(
                            NormPoint(
                                (change.position.x / w).coerceIn(0f, 1f),
                                (change.position.y / h).coerceIn(0f, 1f)
                            )
                        )
                    },
                    onDragEnd = {
                        if (activeStroke.isNotEmpty()) {
                            currentOnStrokesChanged(currentStrokes + SignatureStroke(activeStroke.toList()))
                            activeStroke.clear()
                        }
                    },
                    onDragCancel = {
                        activeStroke.clear()
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Subtle baseline rule for signing
            val baselineY = size.height * 0.74f
            drawLine(
                color = Color(0xFFE2DDD2),
                start = Offset(size.width * 0.08f, baselineY),
                end = Offset(size.width * 0.92f, baselineY),
                strokeWidth = 2f
            )
            drawSignatureStrokes(
                strokes = strokes,
                inkColor = inkColor,
                strokeWidthFactor = strokeWidthFactor
            )
            if (activeStroke.isNotEmpty()) {
                drawSignatureStrokes(
                    strokes = listOf(SignatureStroke(activeStroke.toList())),
                    inkColor = inkColor,
                    strokeWidthFactor = strokeWidthFactor
                )
            }
        }
        if (strokes.isEmpty() && activeStroke.isEmpty()) {
            Text(
                text = "Sign cleanly above the line",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF9AA1AE),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            )
        }
    }
}

@Composable
fun SignaturePreviewBox(
    strokes: List<SignatureStroke>,
    inkColor: Color,
    strokeWidthFactor: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        drawSignatureStrokes(
            strokes = strokes,
            inkColor = inkColor,
            strokeWidthFactor = strokeWidthFactor
        )
    }
}

private fun DrawScope.drawSignatureStrokes(
    strokes: List<SignatureStroke>,
    inkColor: Color,
    strokeWidthFactor: Float
) {
    val widthPx = size.width
    val heightPx = size.height
    val strokePx = (widthPx * strokeWidthFactor).coerceIn(2.5f, 18f)

    strokes.forEach { stroke ->
        val pts = stroke.points
        if (pts.isEmpty()) return@forEach
        if (pts.size == 1) {
            drawCircle(
                color = inkColor,
                radius = strokePx / 2f,
                center = Offset(pts[0].x * widthPx, pts[0].y * heightPx)
            )
        } else {
            val path = Path().apply {
                moveTo(pts[0].x * widthPx, pts[0].y * heightPx)
                for (i in 1 until pts.size) {
                    val prev = pts[i - 1]
                    val curr = pts[i]
                    val midX = ((prev.x + curr.x) / 2f) * widthPx
                    val midY = ((prev.y + curr.y) / 2f) * heightPx
                    quadraticTo(prev.x * widthPx, prev.y * heightPx, midX, midY)
                }
                val last = pts.last()
                lineTo(last.x * widthPx, last.y * heightPx)
            }
            drawPath(
                path = path,
                color = inkColor,
                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}
