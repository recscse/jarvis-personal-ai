package com.jarvis.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.components.ActionButton
import com.jarvis.app.ui.components.Body
import com.jarvis.app.ui.components.Chip
import com.jarvis.app.ui.components.GlassCard
import com.jarvis.app.ui.components.Hint
import com.jarvis.app.ui.components.SectionTitle
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.voice.VoicePreferences

@Composable
fun SettingsScreen(state: SettingsUiState, actions: JarvisActions, onBack: () -> Unit) {
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    ScreenScaffold("Settings", onBack) {
        SectionTitle("Brain")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body(state.modelFileName)
                Hint(state.modelStatus)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Choose model", actions.onPickModel, enabled = state.modelControlsEnabled, primary = true)
                    ActionButton(if (state.useGpu) "GPU on" else "GPU off", actions.onToggleGpu, enabled = state.modelControlsEnabled)
                }
                Hint("JARVIS runs a .litertlm model entirely on this phone. Nothing is downloaded or sent anywhere. Start with a small quantized model and try the GPU toggle.")
            }
        }

        SectionTitle("Listening")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body(state.listeningEngine)
                if (state.asrLanguages.isNotEmpty()) {
                    Hint("Language you speak. Switch to Hindi to talk in Hindi; it is written in Devanagari.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.asrLanguages.forEach { option ->
                            Chip(
                                option.label,
                                onClick = { actions.onPickAsrLanguage(option.code) },
                                accent = if (option.selected) JarvisColors.Mint else JarvisColors.Cyan
                            )
                        }
                    }
                }
            }
        }

        SectionTitle("Voice")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body("Speaking speed ${"%.2f".format(state.speechRate)}×")
                Slider(
                    value = state.speechRate,
                    onValueChange = actions.onRateChange,
                    valueRange = VoicePreferences.MIN_RATE..VoicePreferences.MAX_RATE,
                    colors = SliderDefaults.colors(thumbColor = JarvisColors.Cyan, activeTrackColor = JarvisColors.Cyan)
                )
                ActionButton("Preview voice", actions.onPreviewVoice)
                if (state.voiceChoices.isEmpty()) {
                    Hint("No offline voices found. Install a voice in Android Settings › Text-to-speech output, then reopen JARVIS. Higher quality voices sound far more natural.")
                } else {
                    Hint("“Neural” voices are built into JARVIS (Hindi and English, fully offline) and sound the most natural. Hindi sentences automatically use the matching Hindi voice. The rest are your phone’s own voices.")
                    VoiceRow("Automatic (best quality)", null, state.currentVoiceName == null, actions)
                    state.voiceChoices.forEach { voice ->
                        VoiceRow("${voice.name} · ${voice.localeTag} · ${voice.qualityLabel}", voice.name, state.currentVoiceName == voice.name, actions)
                    }
                }
            }
        }

        SectionTitle("Wake word")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(
                    if (state.wakeWordOn) "Stop listening for “Hey JARVIS”" else "Listen for “Hey JARVIS”",
                    actions.onToggleWakeWord, primary = !state.wakeWordOn
                )
                Hint(
                    when {
                        state.wakeStatus.isNotBlank() -> state.wakeStatus
                        state.wakeWordOn -> "Starting…"
                        else -> "Off. When on, JARVIS listens on this device for its name and shows a notification while listening. No audio is recorded or stored. Uses extra battery."
                    }
                )
                if (state.wakeWordOn && !state.canOpenFromBackground) {
                    Hint("Allow “display over other apps” so JARVIS can open itself when called. It never opens over the lock screen.")
                    ActionButton("Allow JARVIS to open when called", actions.onAllowOverlay)
                }
            }
        }

        SectionTitle("Messages and codes")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint("Ask “read my messages”, “what’s my OTP” or “read my notifications”. Messages are read from your phone only when you ask, and are never stored, logged or sent anywhere.")
                ActionButton(
                    if (state.otpWhenLocked) "OTP: speak aloud even when locked (on)" else "OTP: announce only when locked (on)",
                    actions.onToggleOtpWhenLocked, primary = false
                )
                Hint(
                    if (state.otpWhenLocked) "While the phone is locked, JARVIS will read out a code if you ask for it. Anyone nearby can hear it. Tap to keep codes behind the lock."
                    else "While the phone is locked, JARVIS will only say that a code is waiting. Unlock to hear it. Tap to allow speaking codes when locked."
                )
                ActionButton(
                    if (state.notificationAccessOn) "Notification access: on" else "Turn on notification access",
                    actions.onOpenNotificationAccess, primary = !state.notificationAccessOn
                )
                Hint("Needed only for “read my notifications” (chat apps and others). If Android says access is restricted, open JARVIS in App info, tap the three dots and choose “Allow restricted settings”, then try again.")
            }
        }

        SectionTitle("Phone micro-models (experimental)")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint(state.microModelStatus)
                ActionButton("Import .jmm micro-model", actions.onPickMicroModel, enabled = !state.microModelBusy)
                Hint("Small models you train for phone commands. They are checked against JARVIS's current tool list; built-in rules keep answering until a model passes evaluation.")
            }
        }

        SectionTitle("Privacy")
        GlassCard(Modifier.fillMaxWidth()) {
            Hint("Voice, text and documents stay on this device. Phone questions and commands run through a checked tool path, not the language model, so model output cannot execute phone actions. Passwords and one-time codes are never stored.")
        }

        SectionTitle("Diagnostics")
        ActionButton(if (showDiagnostics) "Hide diagnostics" else "Show diagnostics", { showDiagnostics = !showDiagnostics })
        if (showDiagnostics) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Model", style = MaterialTheme.typography.labelMedium, color = JarvisColors.Cyan)
                    Hint(state.modelStatus)
                    Text("Voice", style = MaterialTheme.typography.labelMedium, color = JarvisColors.Cyan)
                    Hint(state.voiceStatus)
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(label: String, name: String?, selected: Boolean, actions: JarvisActions) {
    Row(
        Modifier.fillMaxWidth().clickable { actions.onPickVoice(name) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            (if (selected) "●  " else "○  ") + label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) JarvisColors.Cyan else JarvisColors.TextMid
        )
    }
}
