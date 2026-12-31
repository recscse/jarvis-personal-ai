package com.jarvis.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.AssistantPhase
import com.jarvis.app.ui.theme.JarvisColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The assistant's presence: a reactive HUD orb. Rings turn slowly while idle, the spokes follow the microphone while
 * listening, travel as a pulse while thinking, and swell with speech while speaking.
 *
 * [levelProvider] is read inside the draw phase, so a changing microphone level redraws only this canvas.
 */
@Composable
fun JarvisOrb(
    phase: AssistantPhase,
    levelProvider: () -> Float,
    size: Dp,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "orb")
    val slow by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(46_000, easing = LinearEasing)), label = "slow")
    val mid by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "mid")
    val fast by transition.animateFloat(360f, 0f, infiniteRepeatable(tween(11_000, easing = LinearEasing)), label = "fast")
    val breathe by transition.animateFloat(
        0f, 1f, infiniteRepeatable(tween(3_600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe"
    )
    val wave by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_700, easing = LinearEasing)), label = "wave")

    val accent by animateColorAsState(
        when (phase) {
            AssistantPhase.IDLE -> JarvisColors.Cyan
            AssistantPhase.LISTENING -> JarvisColors.Mint
            AssistantPhase.THINKING -> JarvisColors.Amber
            AssistantPhase.SPEAKING -> JarvisColors.Ice
        },
        animationSpec = tween(500), label = "accent"
    )
    val energy by animateFloatAsState(
        when (phase) {
            AssistantPhase.IDLE -> 0.18f
            AssistantPhase.LISTENING -> 0.55f
            AssistantPhase.THINKING -> 0.7f
            AssistantPhase.SPEAKING -> 0.85f
        },
        animationSpec = tween(600), label = "energy"
    )

    val click = if (onClick != null) {
        Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
    } else Modifier
    Box(
        modifier = modifier.size(size).then(click).semantics {
            contentDescription = "JARVIS, " + when (phase) {
                AssistantPhase.IDLE -> "idle"
                AssistantPhase.LISTENING -> "listening"
                AssistantPhase.THINKING -> "thinking"
                AssistantPhase.SPEAKING -> "speaking"
            }
        }
    ) {
        Canvas(Modifier.size(size)) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val radius = this.size.minDimension / 2f
            val level = levelProvider().coerceIn(0f, 1f)
            val pulse = 0.5f + 0.5f * sin(breathe * PI.toFloat())
            drawGlow(center, radius, accent, 0.16f + 0.2f * energy + 0.06f * pulse)
            drawTicks(center, radius * 0.97f, slow, accent)
            drawSpokes(center, radius, phase, level, wave, accent, energy)
            drawArcs(center, radius * 0.70f, mid, accent)
            drawDashed(center, radius * 0.60f, fast, accent)
            drawCore(center, radius * (0.30f + 0.03f * pulse + 0.10f * level), accent, energy)
        }
    }
}

private fun DrawScope.drawGlow(center: Offset, radius: Float, accent: Color, alpha: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = alpha), accent.copy(alpha = alpha * 0.35f), Color.Transparent),
            center = center, radius = radius
        ),
        radius = radius, center = center
    )
}

private fun DrawScope.drawTicks(center: Offset, radius: Float, degrees: Float, accent: Color) {
    val count = 72
    rotate(degrees, center) {
        for (i in 0 until count) {
            val major = i % 6 == 0
            val angle = (i * 2.0 * PI / count).toFloat()
            val inner = radius - if (major) radius * 0.055f else radius * 0.03f
            drawLine(
                color = accent.copy(alpha = if (major) 0.55f else 0.22f),
                start = Offset(center.x + cos(angle) * inner, center.y + sin(angle) * inner),
                end = Offset(center.x + cos(angle) * radius, center.y + sin(angle) * radius),
                strokeWidth = if (major) 2.2f else 1.2f,
                cap = StrokeCap.Round
            )
        }
    }
}

private fun DrawScope.drawSpokes(
    center: Offset, radius: Float, phase: AssistantPhase, level: Float, wave: Float, accent: Color, energy: Float
) {
    val count = 64
    val base = radius * 0.40f
    val maxLength = radius * 0.26f
    for (i in 0 until count) {
        val t = i / count.toFloat()
        val angle = (t * 2.0 * PI).toFloat()
        val amount = when (phase) {
            AssistantPhase.LISTENING -> level * (0.45f + 0.55f * abs(sin((t * 6f + wave) * PI.toFloat()))) + 0.08f
            AssistantPhase.SPEAKING -> 0.25f + 0.55f * abs(sin((t * 9f + wave * 2f) * PI.toFloat())) * (0.6f + 0.4f * abs(sin(wave * 2f * PI.toFloat())))
            AssistantPhase.THINKING -> {
                val d = abs(((t - wave + 1.5f) % 1f) - 0.5f)
                0.1f + 0.9f * (1f - (d * 3f).coerceIn(0f, 1f))
            }
            AssistantPhase.IDLE -> 0.06f + 0.05f * sin((t * 4f + wave) * 2f * PI.toFloat())
        }.coerceIn(0.04f, 1f)
        val length = maxLength * amount
        drawLine(
            color = accent.copy(alpha = (0.25f + 0.6f * amount) * (0.5f + 0.5f * energy)),
            start = Offset(center.x + cos(angle) * base, center.y + sin(angle) * base),
            end = Offset(center.x + cos(angle) * (base + length), center.y + sin(angle) * (base + length)),
            strokeWidth = 3f,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawArcs(center: Offset, radius: Float, degrees: Float, accent: Color) {
    val topLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2, radius * 2)
    rotate(degrees, center) {
        listOf(0f to 70f, 120f to 70f, 240f to 70f).forEach { (start, sweep) ->
            drawArc(accent.copy(alpha = 0.7f), start, sweep, false, topLeft, arcSize, style = Stroke(3.2f, cap = StrokeCap.Round))
        }
    }
    drawCircle(accent.copy(alpha = 0.12f), radius, center, style = Stroke(1.2f))
}

private fun DrawScope.drawDashed(center: Offset, radius: Float, degrees: Float, accent: Color) {
    rotate(degrees, center) {
        drawCircle(
            color = accent.copy(alpha = 0.35f), radius = radius, center = center,
            style = Stroke(1.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 11f)))
        )
    }
}

private fun DrawScope.drawCore(center: Offset, radius: Float, accent: Color, energy: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = 0.95f), accent.copy(alpha = 0.85f), accent.copy(alpha = 0.0f)),
            center = center, radius = radius * 1.7f
        ),
        radius = radius * 1.7f, center = center, alpha = 0.55f + 0.4f * energy
    )
    drawCircle(accent.copy(alpha = 0.9f), radius * 0.62f, center)
    drawCircle(Color.White.copy(alpha = 0.9f), radius * 0.28f, center)
}
