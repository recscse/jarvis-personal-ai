package com.jarvis.app.ui

import androidx.compose.runtime.Immutable
import com.jarvis.app.data.SelectedDocument
import com.jarvis.app.voice.VoiceChoice
import com.jarvis.core.conversation.ConversationEvidence
import com.jarvis.core.documents.PassageSearchResult
import com.jarvis.core.documents.VerifiedPassageEvidence
import com.jarvis.core.model.AnswerGenerationResult

enum class AssistantPhase { IDLE, LISTENING, THINKING, SPEAKING }

enum class Screen { HOME, SETTINGS, LIBRARY }

/** [badge] says where a JARVIS reply came from, e.g. model output vs. data read from the phone. */
@Immutable
data class ChatMessage(val fromUser: Boolean, val text: String, val badge: String? = null)

@Immutable
data class HomeUiState(
    val phase: AssistantPhase,
    val messages: List<ChatMessage>,
    val sources: List<ConversationEvidence>,
    val liveCaption: String,
    val notice: String,
    val modelReady: Boolean,
    val modelBusy: Boolean,
    val wakeWordOn: Boolean,
    val handsFree: Boolean,
    val canSend: (String) -> Boolean
)

@Immutable
data class AsrLanguageOption(val code: String, val label: String, val selected: Boolean)

@Immutable
data class SettingsUiState(
    val modelFileName: String,
    val modelStatus: String,
    val modelControlsEnabled: Boolean,
    val useGpu: Boolean,
    val listeningEngine: String,
    val asrLanguages: List<AsrLanguageOption>,
    val voiceChoices: List<VoiceChoice>,
    val currentVoiceName: String?,
    val speechRate: Float,
    val wakeWordOn: Boolean,
    val otpWhenLocked: Boolean,
    val notificationAccessOn: Boolean,
    val wakeStatus: String,
    val canOpenFromBackground: Boolean,
    val microModelStatus: String,
    val microModelBusy: Boolean,
    val voiceStatus: String
)

@Immutable
data class LibraryUiState(
    val query: String,
    val selectionMessage: String,
    val selectedDocument: SelectedDocument?,
    val searchMessage: String,
    val searchResult: PassageSearchResult?,
    val reviewMessage: String,
    val evidenceReview: AnswerGenerationResult?,
    val evidenceMessage: String,
    val inspectedEvidence: VerifiedPassageEvidence?
)

/** Everything the screens can ask the activity to do. */
class JarvisActions(
    val onSend: (String) -> Unit,
    val onMicTap: () -> Unit,
    val onToggleHandsFree: () -> Unit,
    val onStopSpeaking: () -> Unit,
    val onClearChat: () -> Unit,
    val onDismissNotice: () -> Unit,
    val onPickModel: () -> Unit,
    val onToggleGpu: () -> Unit,
    val onPickVoice: (String?) -> Unit,
    val onPickAsrLanguage: (String) -> Unit,
    val onPreviewVoice: () -> Unit,
    val onRateChange: (Float) -> Unit,
    val onToggleWakeWord: () -> Unit,
    val onToggleOtpWhenLocked: () -> Unit,
    val onOpenNotificationAccess: () -> Unit,
    val onAllowOverlay: () -> Unit,
    val onPickMicroModel: () -> Unit,
    val onPickDocument: () -> Unit,
    val onLibraryQueryChange: (String) -> Unit,
    val onSearchDocuments: () -> Unit,
    val onReviewEvidence: () -> Unit,
    val onInspectPassage: (String) -> Unit
)
