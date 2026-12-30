package com.jarvis.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Small line icons drawn on a canvas, so no icon library dependency is needed. */
enum class JarvisIcon { MIC, STOP, SEND, SETTINGS, CLOSE, LIBRARY, BACK, WAVE, TRASH }

@Composable
fun JarvisGlyph(icon: JarvisIcon, tint: Color, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * w, y * w)
        when (icon) {
            JarvisIcon.MIC -> {
                drawRoundRect(tint, p(0.36f, 0.12f), Size(w * 0.28f, w * 0.46f), CornerRadius(w * 0.14f), style = stroke)
                val cup = Path().apply {
                    moveTo(w * 0.22f, w * 0.46f)
                    cubicTo(w * 0.22f, w * 0.74f, w * 0.78f, w * 0.74f, w * 0.78f, w * 0.46f)
                }
                drawPath(cup, tint, style = stroke)
                drawLine(tint, p(0.5f, 0.70f), p(0.5f, 0.88f), stroke.width, StrokeCap.Round)
                drawLine(tint, p(0.36f, 0.88f), p(0.64f, 0.88f), stroke.width, StrokeCap.Round)
            }
            JarvisIcon.STOP -> drawRoundRect(tint, p(0.26f, 0.26f), Size(w * 0.48f, w * 0.48f), CornerRadius(w * 0.08f))
            JarvisIcon.SEND -> {
                val path = Path().apply {
                    moveTo(w * 0.14f, w * 0.50f); lineTo(w * 0.86f, w * 0.50f)
                    moveTo(w * 0.54f, w * 0.18f); lineTo(w * 0.86f, w * 0.50f); lineTo(w * 0.54f, w * 0.82f)
                }
                drawPath(path, tint, style = stroke)
            }
            JarvisIcon.SETTINGS -> {
                listOf(0.26f to 0.64f, 0.5f to 0.34f, 0.74f to 0.56f).forEach { (y, knob) ->
                    drawLine(tint, p(0.14f, y), p(0.86f, y), stroke.width, StrokeCap.Round)
                    drawCircle(tint, w * 0.07f, p(knob, y))
                }
            }
            JarvisIcon.CLOSE -> {
                drawLine(tint, p(0.26f, 0.26f), p(0.74f, 0.74f), stroke.width, StrokeCap.Round)
                drawLine(tint, p(0.74f, 0.26f), p(0.26f, 0.74f), stroke.width, StrokeCap.Round)
            }
            JarvisIcon.BACK -> {
                val path = Path().apply {
                    moveTo(w * 0.62f, w * 0.22f); lineTo(w * 0.32f, w * 0.50f); lineTo(w * 0.62f, w * 0.78f)
                }
                drawPath(path, tint, style = stroke)
            }
            JarvisIcon.LIBRARY -> {
                drawRoundRect(tint, p(0.22f, 0.14f), Size(w * 0.56f, w * 0.72f), CornerRadius(w * 0.08f), style = stroke)
                drawLine(tint, p(0.34f, 0.36f), p(0.66f, 0.36f), stroke.width, StrokeCap.Round)
                drawLine(tint, p(0.34f, 0.52f), p(0.66f, 0.52f), stroke.width, StrokeCap.Round)
                drawLine(tint, p(0.34f, 0.68f), p(0.54f, 0.68f), stroke.width, StrokeCap.Round)
            }
            JarvisIcon.WAVE -> bars(tint, w, stroke.width)
            JarvisIcon.TRASH -> {
                drawLine(tint, p(0.2f, 0.28f), p(0.8f, 0.28f), stroke.width, StrokeCap.Round)
                drawLine(tint, p(0.40f, 0.18f), p(0.60f, 0.18f), stroke.width, StrokeCap.Round)
                drawRoundRect(tint, p(0.28f, 0.34f), Size(w * 0.44f, w * 0.50f), CornerRadius(w * 0.06f), style = stroke)
            }
        }
    }
}

private fun DrawScope.bars(tint: Color, w: Float, width: Float) {
    listOf(0.2f to 0.18f, 0.35f to 0.34f, 0.5f to 0.5f, 0.65f to 0.34f, 0.8f to 0.18f).forEach { (x, half) ->
        drawLine(tint, Offset(x * w, w * (0.5f - half)), Offset(x * w, w * (0.5f + half)), width, StrokeCap.Round)
    }
}
