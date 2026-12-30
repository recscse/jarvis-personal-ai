package com.jarvis.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.theme.JarvisColors

private val CardShape = RoundedCornerShape(20.dp)

/** A translucent panel with a hairline border. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    accent: Color = JarvisColors.Cyan,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .clip(CardShape)
            .background(Brush.verticalGradient(listOf(JarvisColors.PanelHigh.copy(alpha = 0.72f), JarvisColors.Panel.copy(alpha = 0.72f))))
            .border(BorderStroke(1.dp, accent.copy(alpha = 0.18f)), CardShape)
            .padding(16.dp)
    ) { content() }
}

@Composable
fun GlyphButton(
    icon: JarvisIcon,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = JarvisColors.TextMid,
    size: Dp = 44.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(JarvisColors.GlassFill)
            .border(1.dp, JarvisColors.Stroke, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) { JarvisGlyph(icon, tint, size = size * 0.5f) }
}

@Composable
fun Chip(text: String, onClick: (() -> Unit)? = null, accent: Color = JarvisColors.Cyan, enabled: Boolean = true) {
    val shape = RoundedCornerShape(50)
    val base = Modifier
        .clip(shape)
        .background(accent.copy(alpha = 0.10f))
        .border(1.dp, accent.copy(alpha = if (enabled) 0.35f else 0.15f), shape)
    val clickable = if (onClick != null && enabled) base.clickable(role = Role.Button, onClick = onClick) else base
    Text(
        text = text,
        modifier = clickable.padding(horizontal = 14.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (enabled) JarvisColors.Ice else JarvisColors.TextLow
    )
}

/** A status pill: a coloured dot and a short label. */
@Composable
fun StatusPill(text: String, dot: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(JarvisColors.GlassFill)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
        Text(text, style = MaterialTheme.typography.labelSmall, color = JarvisColors.TextMid)
    }
}

/** Primary / secondary text button used on the settings and library screens. */
@Composable
fun ActionButton(text: String, onClick: () -> Unit, enabled: Boolean = true, primary: Boolean = false) {
    val shape = RoundedCornerShape(14.dp)
    val fill = if (primary) JarvisColors.Cyan.copy(alpha = if (enabled) 0.9f else 0.25f) else JarvisColors.GlassFill
    val border = if (primary) Color.Transparent else JarvisColors.Stroke
    val textColor = when {
        !enabled -> JarvisColors.TextLow
        primary -> JarvisColors.Void
        else -> JarvisColors.Ice
    }
    Box(
        modifier = Modifier
            .clip(shape)
            .background(fill)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = textColor) }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = JarvisColors.Cyan.copy(alpha = 0.85f),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = JarvisColors.TextLow, modifier = modifier)
}

@Composable
fun Body(text: String, modifier: Modifier = Modifier, color: Color = JarvisColors.TextHigh) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = modifier)
}

/** Vertical stack with consistent spacing for card contents. */
@Composable
fun CardColumn(spacing: Dp = 10.dp, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(spacing)) { content() }
}
