package com.jarvis.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.components.Chip
import com.jarvis.app.ui.components.GlassCard
import com.jarvis.app.ui.components.GlyphButton
import com.jarvis.app.ui.components.JarvisGlyph
import com.jarvis.app.ui.components.JarvisIcon
import com.jarvis.app.ui.components.JarvisOrb
import com.jarvis.app.ui.components.StatusPill
import com.jarvis.app.ui.theme.JarvisColors
import java.time.LocalTime

private val SUGGESTIONS = listOf(
    "What's my battery?",
    "What's on my calendar today?",
    "Set a timer for 10 minutes",
    "Turn on the torch",
    "Aaj meeting hai kya?"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    micLevel: () -> Float,
    actions: JarvisActions,
    onOpenSettings: () -> Unit,
    onOpenLibrary: () -> Unit
) {
    var input by rememberSaveable { mutableStateOf("") }
    val empty = state.messages.isEmpty()
    val orbSize by animateDpAsState(if (empty) 250.dp else 96.dp, tween(450), label = "orbSize")

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(JarvisColors.Void, JarvisColors.Deep, JarvisColors.Void)))
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            TopBar(state, onOpenSettings, onOpenLibrary)

            if (state.notice.isNotBlank()) {
                GlassCard(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
                    accent = JarvisColors.Amber
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = JarvisColors.TextHigh,
                            modifier = Modifier.weight(1f)
                        )
                        GlyphButton(JarvisIcon.CLOSE, "Dismiss message", actions.onDismissNotice, size = 36.dp)
                    }
                }
            }

            if (empty) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    JarvisOrb(state.phase, micLevel, orbSize, onClick = actions.onMicTap)
                    Spacer(Modifier.height(20.dp))
                    Text(greeting(), style = MaterialTheme.typography.headlineMedium, color = JarvisColors.TextHigh, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        captionFor(state),
                        style = MaterialTheme.typography.bodyMedium,
                        color = JarvisColors.TextMid,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.animateContentSize()
                    )
                    Spacer(Modifier.height(22.dp))
                    if (!state.modelReady) {
                        GlassCard(Modifier.fillMaxWidth().clickable(onClick = onOpenSettings), accent = JarvisColors.Amber) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Set up your on-device brain", style = MaterialTheme.typography.titleSmall, color = JarvisColors.TextHigh)
                                Text(
                                    "Phone questions and commands already work. Choose a local model in Settings to chat about anything.",
                                    style = MaterialTheme.typography.bodySmall, color = JarvisColors.TextMid
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SUGGESTIONS.forEach { suggestion ->
                            Chip(suggestion, onClick = { actions.onSend(suggestion) }, enabled = state.canSend(suggestion))
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    JarvisOrb(state.phase, micLevel, orbSize, onClick = actions.onMicTap)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(phaseTitle(state.phase), style = MaterialTheme.typography.titleMedium, color = JarvisColors.TextHigh)
                        Text(
                            captionFor(state),
                            style = MaterialTheme.typography.bodySmall,
                            color = JarvisColors.TextMid,
                            maxLines = 2
                        )
                    }
                    GlyphButton(JarvisIcon.TRASH, "Clear conversation", actions.onClearChat, size = 40.dp)
                }
                ChatList(state, Modifier.weight(1f))
            }

            Dock(
                state = state,
                input = input,
                onInput = { input = it },
                onSend = {
                    val text = input.trim()
                    if (text.isNotEmpty()) { actions.onSend(text); input = "" }
                },
                actions = actions
            )
        }
    }
}

@Composable
private fun TopBar(state: HomeUiState, onOpenSettings: () -> Unit, onOpenLibrary: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("J.A.R.V.I.S", style = MaterialTheme.typography.titleLarge, color = JarvisColors.Ice, letterSpacing = 4.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    if (state.modelReady) "Brain ready" else "No model",
                    if (state.modelReady) JarvisColors.Mint else JarvisColors.Amber
                )
                if (state.wakeWordOn) StatusPill("Wake on", JarvisColors.Cyan)
            }
        }
        GlyphButton(JarvisIcon.LIBRARY, "Documents", onOpenLibrary)
        Spacer(Modifier.width(8.dp))
        GlyphButton(JarvisIcon.SETTINGS, "Settings", onOpenSettings)
    }
}

@Composable
private fun ChatList(state: HomeUiState, modifier: Modifier) {
    val listState = rememberLazyListState()
    val lastLength = state.messages.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(state.messages.size, lastLength) {
        val last = state.messages.lastIndex
        if (last >= 0) {
            listState.scrollToItem(last)
            listState.scrollBy(100_000f)
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        itemsIndexed(state.messages) { index, message ->
            if (message.fromUser) UserBubble(message.text)
            else AssistantBlock(
                message = message,
                thinking = message.text.isBlank() && state.phase == AssistantPhase.THINKING,
                sources = if (index == state.messages.lastIndex) state.sources.map { "${it.sourceName} · ${it.location}" } else emptyList()
            )
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = JarvisColors.TextHigh,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                .background(JarvisColors.Cyan.copy(alpha = 0.16f))
                .border(1.dp, JarvisColors.Cyan.copy(alpha = 0.3f), RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun AssistantBlock(message: ChatMessage, thinking: Boolean, sources: List<String>) {
    Row(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .width(2.dp)
                .height(if (thinking) 22.dp else 40.dp)
                .clip(CircleShape)
                .background(Brush.verticalGradient(listOf(JarvisColors.Cyan, JarvisColors.Cyan.copy(alpha = 0.1f))))
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (thinking) ThinkingDots()
            else Text(message.text, style = MaterialTheme.typography.bodyLarge, color = JarvisColors.TextHigh)
            if (!thinking && message.text.isNotBlank() && message.badge != null) {
                Text(message.badge, style = MaterialTheme.typography.labelSmall, color = JarvisColors.TextLow)
            }
            sources.forEach {
                Text("Source · $it", style = MaterialTheme.typography.labelSmall, color = JarvisColors.Cyan.copy(alpha = 0.7f))
            }
        }
    }
}

@Composable
private fun ThinkingDots() {
    val transition = rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        repeat(3) { i ->
            val a by transition.animateFloat(
                0.2f, 1f,
                infiniteRepeatable(tween(600 + i * 120, easing = LinearEasing), RepeatMode.Reverse),
                label = "dot$i"
            )
            Box(Modifier.size(7.dp).alpha(a).clip(CircleShape).background(JarvisColors.Amber))
        }
    }
}

@Composable
private fun Dock(
    state: HomeUiState,
    input: String,
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    actions: JarvisActions
) {
    val listening = state.phase == AssistantPhase.LISTENING
    val speaking = state.phase == AssistantPhase.SPEAKING
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(
                if (state.handsFree) "Hands-free on" else "Hands-free",
                onClick = actions.onToggleHandsFree,
                accent = if (state.handsFree) JarvisColors.Mint else JarvisColors.Cyan,
                enabled = state.modelReady
            )
            if (speaking) Chip("Stop speaking", onClick = actions.onStopSpeaking, accent = JarvisColors.Rose)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(28.dp))
                    .background(JarvisColors.Panel.copy(alpha = 0.9f))
                    .border(1.dp, JarvisColors.Stroke, RoundedCornerShape(28.dp))
                    .padding(start = 18.dp, end = 6.dp)
                    .height(52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.weight(1f)) {
                    if (input.isEmpty()) {
                        Text("Ask or tell JARVIS…", style = MaterialTheme.typography.bodyLarge, color = JarvisColors.TextLow)
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = onInput,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = JarvisColors.TextHigh),
                        cursorBrush = SolidColor(JarvisColors.Cyan),
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSend() }),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Message JARVIS" }
                    )
                }
                if (input.isNotBlank()) {
                    val ok = state.canSend(input)
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(JarvisColors.Cyan.copy(alpha = if (ok) 0.9f else 0.25f))
                            .clickable(enabled = ok, role = Role.Button, onClick = onSend)
                            .semantics { contentDescription = "Send" },
                        contentAlignment = Alignment.Center
                    ) { JarvisGlyph(JarvisIcon.SEND, JarvisColors.Void, size = 22.dp) }
                }
            }
            val micColor = when {
                listening -> JarvisColors.Rose
                else -> JarvisColors.Cyan
            }
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(micColor.copy(alpha = 0.18f))
                    .border(1.5.dp, micColor.copy(alpha = 0.8f), CircleShape)
                    .clickable(role = Role.Button, onClick = actions.onMicTap)
                    .semantics { contentDescription = if (listening) "Stop listening" else "Talk to JARVIS" },
                contentAlignment = Alignment.Center
            ) { JarvisGlyph(if (listening) JarvisIcon.STOP else JarvisIcon.MIC, micColor, size = 28.dp) }
        }
    }
}

private fun greeting(): String {
    val hour = LocalTime.now().hour
    return when {
        hour < 5 -> "Burning the midnight oil?"
        hour < 12 -> "Good morning."
        hour < 17 -> "Good afternoon."
        hour < 22 -> "Good evening."
        else -> "Good night."
    }
}

private fun phaseTitle(phase: AssistantPhase): String = when (phase) {
    AssistantPhase.IDLE -> "Ready"
    AssistantPhase.LISTENING -> "Listening"
    AssistantPhase.THINKING -> "Thinking"
    AssistantPhase.SPEAKING -> "Speaking"
}

private fun captionFor(state: HomeUiState): String = when {
    state.phase == AssistantPhase.LISTENING && state.liveCaption.isNotBlank() -> "“${state.liveCaption}”"
    state.phase == AssistantPhase.LISTENING -> "I'm listening…"
    state.phase == AssistantPhase.THINKING -> "Working on it…"
    state.phase == AssistantPhase.SPEAKING -> "Tap the orb to interrupt"
    else -> "Tap the orb and speak, or type below."
}

