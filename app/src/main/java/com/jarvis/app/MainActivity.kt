package com.jarvis.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.content.ComponentName
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jarvis.app.data.DocumentImportOutcome
import com.jarvis.app.data.DocumentImportUseCase
import com.jarvis.app.data.PdfDocumentExtractor
import com.jarvis.app.data.JarvisDatabase
import com.jarvis.app.data.RoomDocumentRepository
import com.jarvis.app.data.SelectedDocument
import com.jarvis.app.model.InferenceBackend
import com.jarvis.app.model.ModelRuntimeSettings
import com.jarvis.app.voice.VoiceSettings
import com.jarvis.app.asr.TinyAsrModels
import com.jarvis.app.ui.AsrLanguageOption
import com.jarvis.app.voice.VoicePreferences
import com.jarvis.app.voice.VoiceChoice
import com.jarvis.app.ui.AssistantPhase
import com.jarvis.app.ui.ChatMessage
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.JarvisActions
import com.jarvis.app.ui.JarvisApp
import com.jarvis.app.ui.LibraryUiState
import com.jarvis.app.ui.SettingsUiState
import com.jarvis.core.voice.SpokenSentenceStream
import androidx.activity.SystemBarStyle
import com.jarvis.app.model.LiteRtLocalConversationRuntime
import com.jarvis.app.model.LocalModelFileStore
import com.jarvis.app.model.MicroModelStore
import com.jarvis.app.voice.OnDeviceVoiceController
import com.jarvis.app.voice.neural.KokoroModels
import com.jarvis.app.voice.WakeWordCoordinator
import com.jarvis.app.voice.WakeWordService
import com.jarvis.core.voice.VoiceSearchResponseFormatter
import com.jarvis.core.documents.PassageSearchResult
import com.jarvis.core.documents.PassageSearchService
import com.jarvis.core.documents.PassageEvidenceLookupService
import com.jarvis.core.documents.VerifiedPassageEvidence
import com.jarvis.core.model.AnswerGenerationResult
import com.jarvis.core.model.AnswerGenerationService
import com.jarvis.core.model.DeterministicExtractiveModelGateway
import com.jarvis.core.conversation.ConversationEvidence
import com.jarvis.core.conversation.ConversationEvidenceRetriever
import com.jarvis.core.conversation.ConversationOrchestrator
import com.jarvis.core.orchestration.CentralTaskEntry
import com.jarvis.core.orchestration.CentralTaskEntryResult
import com.jarvis.app.tools.PhoneControlTools
import com.jarvis.app.tools.MessageTools
import com.jarvis.app.tools.PhoneInfoTools
import com.jarvis.core.routing.DefaultToolRules
import com.jarvis.core.routing.RuleRouter
import com.jarvis.core.routing.TurnRouter
import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ReplyComposer
import com.jarvis.core.tools.ToolSchemaExporter
import com.jarvis.core.conversation.toConversationEvidence

/** [label] describes where an assistant reply came from (model output vs. verified phone data). */
private data class ChatEntry(val role: String, val text: String, val label: String? = null)

private const val MODEL_OUTPUT_LABEL = "Local model · not fact-checked"
private const val TOOL_OUTPUT_LABEL = "Read from your phone · verified"
private const val TOOL_REQUESTED_LABEL = "Sent to Android · result not confirmed"

private const val SETTINGS_PREFS = "jarvis_settings"
private const val KEY_USE_GPU = "use_gpu"
private const val KEY_WAKE_WORD = "wake_word_enabled"
private const val KEY_OTP_LOCKED = "otp_when_locked"
private const val KEY_ASR_LANGUAGE = "asr_language"
/** Time given to the wake-word recogniser to release the microphone before the app starts its own session. */
private const val MICROPHONE_HANDOFF_MILLIS = 400L
/** How long a wake heard while the model is still loading waits for it. */
private const val DEFERRED_WAKE_TIMEOUT_MILLIS = 30_000L

class MainActivity : ComponentActivity() {
    private lateinit var documentImport: DocumentImportUseCase
    private lateinit var passageSearch: PassageSearchService
    private lateinit var evidenceLookup: PassageEvidenceLookupService
    private lateinit var answerGeneration: AnswerGenerationService
    private lateinit var conversationOrchestrator: ConversationOrchestrator
    private lateinit var centralTaskEntry: CentralTaskEntry
    private lateinit var modelFileStore: LocalModelFileStore
    private lateinit var microModelStore: MicroModelStore
    private var microModelStatus by mutableStateOf("")
    private var microModelBusy by mutableStateOf(false)
    private var localModelRuntime: LiteRtLocalConversationRuntime? = null
    private var evidenceReview by mutableStateOf<AnswerGenerationResult?>(null)
    private var reviewMessage by mutableStateOf("Evidence review uses exact stored excerpts and deterministic checks; it is separate from conversational model output.")
    private var inspectedEvidence by mutableStateOf<VerifiedPassageEvidence?>(null)
    private var evidenceMessage by mutableStateOf("Select a result to inspect its stored source evidence")
    private var searchQuery by mutableStateOf("")
    private var searchResult by mutableStateOf<PassageSearchResult?>(null)
    private var searchMessage by mutableStateOf("Search your imported documents")
    private var selectedDocument by mutableStateOf<SelectedDocument?>(null)
    private var selectionMessage by mutableStateOf("No document selected")
    private var voiceStatus by mutableStateOf("Voice is on-device only. The device language is used for recognition.")
    private var voiceListening by mutableStateOf(false)
    private var voiceSpeaking by mutableStateOf(false)
    private var voiceController: OnDeviceVoiceController? = null
    private val voiceResponseFormatter = VoiceSearchResponseFormatter()
    private var modelFileName by mutableStateOf("No local model selected")
    private var modelStatus by mutableStateOf("Choose a .litertlm model file to enable local conversation.")
    private var modelReady by mutableStateOf(false)
    private var modelBusy by mutableStateOf(false)
    private var taskEntryBusy by mutableStateOf(false)
    private var chatTranscript by mutableStateOf(emptyList<ChatEntry>())
    private var chatSources by mutableStateOf(emptyList<ConversationEvidence>())
    private var speakWhenComplete by mutableStateOf(false)
    private var voiceSettings by mutableStateOf(VoiceSettings())
    private var micLevel by mutableFloatStateOf(0f)
    private var asrLanguage by mutableStateOf(TinyAsrModels.Language.ENGLISH)
    private var asrModels: TinyAsrModels? = null
    private var liveCaption by mutableStateOf("")
    private var notice by mutableStateOf("")
    private var voiceChoiceList by mutableStateOf(emptyList<VoiceChoice>())
    private var selectedVoiceName by mutableStateOf<String?>(null)
    /** Non-null while a model reply is being spoken sentence by sentence as it is generated. */
    private var speechStream: SpokenSentenceStream? = null
    private var conversationMode by mutableStateOf(false)
    private var silentTurns = 0
    private var useGpu by mutableStateOf(false)
    /** True from a voice request until the recogniser reports back, so wake listening releases the microphone first. */
    private var voiceStarting by mutableStateOf(false)
    private var wakeWordEnabled by mutableStateOf(false)
    /** Owner choice D-013: speak a requested one-time code even while the phone is locked. Default on, as chosen. */
    private var otpWhenLocked by mutableStateOf(true)
    private var notificationAccessTick by mutableStateOf(0)
    private var wakeServiceState by mutableStateOf(WakeWordCoordinator.ServiceState.STOPPED)
    private var wakeStatus by mutableStateOf("")
    private var canOpenFromBackground by mutableStateOf(false)
    /** A wake heard while the model was still loading; handled once it is ready. */
    private var deferredWake by mutableStateOf<WakeWordCoordinator.WakeRequest?>(null)

    private val documentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) {
            selectionMessage = "Document selection cancelled"
            return@registerForActivityResult
        }
        selectionMessage = "Reading selected document…"
        lifecycleScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) { documentImport.import(uri) }
                when (outcome) {
                    is DocumentImportOutcome.Indexed -> {
                        selectedDocument = outcome.selected
                        selectionMessage = when (val result = outcome.result) {
                            is com.jarvis.core.documents.DocumentIngestionResult.Imported ->
                                "Indexed ${result.passageCount} passages locally."
                            is com.jarvis.core.documents.DocumentIngestionResult.AlreadyIndexed ->
                                "This document's content is already indexed locally."
                            is com.jarvis.core.documents.DocumentIngestionResult.SourceChanged ->
                                "This selected file changed since it was indexed. A re-index is required."
                        }
                    }
                }
            } catch (error: Exception) {
                selectedDocument = null
                selectionMessage = error.message ?: "Could not access the selected document"
            }
        }
    }

    private val modelPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) {
            modelStatus = "Model selection cancelled."
            return@registerForActivityResult
        }
        modelStatus = "Importing the selected model into private app storage…"
        lifecycleScope.launch {
            try {
                val model = withContext(Dispatchers.IO) { modelFileStore.importModel(uri) }
                modelFileName = modelFileStore.savedModelDisplayName() ?: model.name
                modelStatus = "Model imported. Loading on-device runtime…"
                localModelRuntime?.load(model.absolutePath)
            } catch (error: Exception) {
                modelReady = false
                modelStatus = error.message ?: "Could not import the selected model."
            }
        }
    }

    private val microModelPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        microModelBusy = true
        microModelStatus = "Checking and importing the micro-model…"
        lifecycleScope.launch {
            microModelStatus = try {
                val report = withContext(Dispatchers.Default) { microModelStore.import(uri) }
                "Imported ${report.installed.name} ${report.installed.version}. Load ${report.loadMillis} ms, test generation " +
                    "${report.generateMillis} ms (${report.generation.status.name.lowercase()}). Not used for commands until it passes evaluation."
            } catch (error: Exception) {
                error.message ?: "Could not import the micro-model."
            } finally {
                microModelBusy = false
            }
        }
    }

    private val toolPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        modelStatus = if (results.values.all { it }) "Permission granted. Ask again and JARVIS will answer."
        else "Permission was not granted, so JARVIS cannot answer that."
        notice = modelStatus
    }

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceListening()
        else {
            voiceStarting = false
            voiceStatus = "Microphone permission was denied. Voice search is unavailable until permission is granted."
            notice = voiceStatus
            conversationMode = false
        }
    }

    private val wakeWordPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWakeWordPermissions()) changeWakeWord(true)
        else {
            wakeWordEnabled = false
            wakeStatus = "The wake word needs microphone access and a visible notification while it listens. Both permissions are required."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = JarvisDatabase.getInstance(this)
        val documentRepository = RoomDocumentRepository(database.documentDao())
        passageSearch = PassageSearchService(documentRepository)
        evidenceLookup = PassageEvidenceLookupService(documentRepository)
        answerGeneration = AnswerGenerationService(
            evidenceLookup = evidenceLookup,
            modelGateway = DeterministicExtractiveModelGateway()
        )
        modelFileStore = LocalModelFileStore(applicationContext)
        useGpu = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).getBoolean(KEY_USE_GPU, false)
        localModelRuntime = LiteRtLocalConversationRuntime(
            context = applicationContext,
            initialSettings = ModelRuntimeSettings(backend = if (useGpu) InferenceBackend.GPU else InferenceBackend.CPU),
            onStatus = { status, ready, busy ->
                runOnUiThread {
                    modelStatus = status
                    modelReady = ready
                    modelBusy = busy
                    deferredWake?.let { pending ->
                        if (ready && !busy) { deferredWake = null; handleWake(pending) }
                        else if (!ready && !busy) { deferredWake = null; voiceStatus = "JARVIS heard you, but the local model could not load." }
                    }
                }
            },
            onComplete = { answer ->
                runOnUiThread {
                    updateAssistantMessage(answer)
                    val stream = speechStream
                    speechStream = null
                    val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    if (stream != null) {
                        if (started) {
                            stream.finish(answer).forEach { voiceController?.speakChunk(it) }
                            voiceController?.endSpeech()
                        } else voiceController?.stopSpeaking()
                    } else if (speakWhenComplete && started) {
                        voiceController?.speak(answer)
                    }
                    speakWhenComplete = false
                }
            },
            onError = { message ->
                runOnUiThread {
                    modelStatus = message
                    notice = message
                    modelBusy = false
                    speakWhenComplete = false
                    abortSpeechStream()
                }
            }
        )
        conversationOrchestrator = ConversationOrchestrator(
            model = localModelRuntime!!,
            evidenceRetriever = ConversationEvidenceRetriever { query ->
                withContext(Dispatchers.IO) {
                    val retrieved = passageSearch.search(query, limit = 4)
                    val integrityChecked = evidenceLookup.lookup(retrieved.passages.map { it.passageId })
                    integrityChecked.verified.map { it.toConversationEvidence() }
                }
            }
        )
        val taskDao = database.jarvisDao()
        // Phone tools: only tools with an executor on this device are routable (SPECIALIST_MODELS_SPEC §4, phases P2–P3).
        val toolCatalog = JarvisToolCatalog.v2()
        val phoneInfoTools = PhoneInfoTools(applicationContext, toolCatalog)
        val toolBindings = phoneInfoTools.bindings() + PhoneControlTools(applicationContext, toolCatalog).bindings() +
            MessageTools(applicationContext, toolCatalog).bindings()
        val callableTools = toolCatalog.only(toolBindings.map { it.spec.modelName }.toSet())
        // Micro-models are trained against the full exported tool list, so they must carry this exact hash (spec §3.1).
        microModelStore = MicroModelStore(applicationContext, ToolSchemaExporter().toolsHash(JarvisToolCatalog.v1()))
        microModelStatus = describeMicroModels()
        centralTaskEntry = CentralTaskEntry(
            repository = com.jarvis.app.data.RoomTaskRepository(taskDao),
            journal = com.jarvis.app.data.RoomExecutionJournal(taskDao),
            conversation = conversationOrchestrator,
            toolRouter = TurnRouter(listOf(RuleRouter(callableTools, DefaultToolRules.v2()))),
            toolBindings = toolBindings,
            isDeviceLocked = phoneInfoTools::isDeviceLocked,
            replyComposer = ReplyComposer(speakSecretWhenLocked = { otpWhenLocked })
        )
        modelFileStore.savedModel()?.let { savedModel ->
            modelFileName = modelFileStore.savedModelDisplayName() ?: savedModel.name
            modelStatus = "Loading previously selected local model…"
            localModelRuntime?.load(savedModel.absolutePath)
        }
        documentImport = DocumentImportUseCase(
            contentResolver = contentResolver,
            documentRepository = documentRepository,
            pdfExtractor = PdfDocumentExtractor(applicationContext)
        )
        voiceSettings = VoicePreferences.load(getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE))
        asrModels = TinyAsrModels(applicationContext)
        asrLanguage = TinyAsrModels.Language.entries.firstOrNull {
            it.code == getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).getString(KEY_ASR_LANGUAGE, null)
        } ?: TinyAsrModels.Language.ENGLISH
        voiceController = OnDeviceVoiceController(
            context = applicationContext,
            onStatus = { status ->
                runOnUiThread {
                    if (status.startsWith("Listening")) voiceStarting = false
                    voiceStatus = status
                    voiceListening = status.startsWith("Listening") || status.startsWith("Processing speech")
                    voiceSpeaking = status == "Speaking…"
                    if (!voiceListening) { liveCaption = ""; micLevel = 0f }
                    if (status.startsWith("Offline voice ready")) refreshVoices()
                    if (status.startsWith("No installed offline") || status.startsWith("Offline speech")) notice = status
                }
            },
            onTranscript = { transcript ->
                voiceStarting = false
                liveCaption = ""
                voiceListening = false
                voiceStatus = "Heard: $transcript"
                if (conversationMode && voiceSettings.isEndPhrase(transcript)) {
                    endConversation(spoken = true)
                } else {
                    silentTurns = 0
                    askJarvis(transcript, speakReply = true)
                }
            },
            onError = { message ->
                runOnUiThread {
                    voiceStarting = false
                    voiceListening = false
                    voiceSpeaking = false
                    voiceStatus = message
                    notice = message
                    if (conversationMode) endConversation(spoken = false)
                }
            },
            settings = voiceSettings,
            onSpeechFinished = { runOnUiThread { continueConversation() } },
            onNoSpeech = { message -> runOnUiThread { handleNoSpeech(message) } },
            onLevel = { level -> runOnUiThread { micLevel = micLevel * 0.55f + level * 0.45f } },
            onPartialTranscript = { partial -> runOnUiThread { liveCaption = partial } },
            asrModels = asrModels,
            asrLanguage = { asrLanguage },
            neuralModels = KokoroModels(applicationContext)
        )
        wakeWordEnabled = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).getBoolean(KEY_WAKE_WORD, false)
        otpWhenLocked = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).getBoolean(KEY_OTP_LOCKED, true)
        observeWakeWord()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        val actions = buildActions()
        setContent {
            JarvisApp(
                home = { homeState() },
                settings = { settingsState() },
                library = { libraryState() },
                micLevel = { micLevel },
                actions = actions
            )
        }
    }

    override fun onStart() {
        super.onStart()
        notificationAccessTick++ // re-check notification access after returning from Android settings
        WakeWordCoordinator.setUiVisible(true)
        canOpenFromBackground = Settings.canDrawOverlays(this)
        if (wakeWordEnabled) {
            // A microphone foreground service may only be started while the app is visible.
            if (hasWakeWordPermissions()) WakeWordService.start(this)
            else { wakeWordEnabled = false; persistWakeWord(false) }
        }
        WakeWordCoordinator.consumePendingWake()?.let { handleWake(it) }
    }

    private fun observeWakeWord() {
        lifecycleScope.launch {
            WakeWordCoordinator.serviceState.collect { state ->
                wakeServiceState = state
                if ((state == WakeWordCoordinator.ServiceState.FAILED || state == WakeWordCoordinator.ServiceState.USER_STOPPED) &&
                    wakeWordEnabled
                ) {
                    wakeWordEnabled = false
                    persistWakeWord(false)
                }
            }
        }
        lifecycleScope.launch { WakeWordCoordinator.statusText.collect { wakeStatus = it } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WakeWordCoordinator.wakeRequests.collect { handleWake(it) }
            }
        }
        // Wake listening must not compete with JARVIS's own listening or hear its own spoken reply.
        // This collector is the only writer of the coordinator's voice flag, so the two can never drift apart.
        lifecycleScope.launch {
            snapshotFlow {
                conversationMode || voiceStarting || voiceListening || voiceSpeaking || deferredWake != null ||
                    (speakWhenComplete && (modelBusy || taskEntryBusy))
            }.collect { active -> WakeWordCoordinator.setForegroundVoiceActive(active) }
        }
    }

    /** Responds to "Hey JARVIS": a command spoken with the name is answered at once; otherwise a conversation starts. */
    private fun handleWake(request: WakeWordCoordinator.WakeRequest) {
        if (conversationMode || voiceStarting || voiceListening || taskEntryBusy || (modelReady && modelBusy)) return
        // Phone-tool commands ("Hey JARVIS, battery kitni hai") are answered from Android and need no model.
        if (!modelReady && request.command.isNotBlank() && centralTaskEntry.routesToTool(request.command)) {
            askJarvis(request.command, speakReply = true)
            return
        }
        if (!modelReady) {
            if (modelBusy) {
                deferredWake = request
                voiceStatus = "Heard you. Waiting for the local model to finish loading…"
                window.decorView.postDelayed({
                    if (deferredWake === request) { deferredWake = null; voiceStatus = "The local model did not finish loading in time." }
                }, DEFERRED_WAKE_TIMEOUT_MILLIS)
            } else {
                voiceStatus = "JARVIS heard you, but no local model is loaded."
                voiceController?.speak("Please load a local model first.")
            }
            return
        }
        if (request.command.isBlank()) {
            startConversation()
        } else {
            conversationMode = true
            silentTurns = 0
            askJarvis(request.command, speakReply = true)
        }
    }

    private fun describeMicroModels(): String {
        val installed = microModelStore.installed()
        if (installed.isEmpty()) return "No micro-model imported."
        return installed.joinToString("\n") { "${it.name} ${it.version} · ${it.bytes / 1024} KiB${if (it.quantized) " · int8" else ""} · SHA-256 ${it.sha256.take(16)}…" }
    }

    private fun hasWakeWordPermissions(): Boolean = requiredWakeWordPermissions().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requiredWakeWordPermissions(): Array<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private fun changeWakeWord(enabled: Boolean) {
        if (enabled && !hasWakeWordPermissions()) {
            wakeWordPermissions.launch(requiredWakeWordPermissions())
            return
        }
        wakeWordEnabled = enabled
        persistWakeWord(enabled)
        if (enabled) {
            WakeWordCoordinator.setServiceState(WakeWordCoordinator.ServiceState.STARTING, "Starting…")
            WakeWordService.start(this)
        } else {
            WakeWordService.stop(this)
        }
    }

    private fun persistWakeWord(enabled: Boolean) {
        getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_WAKE_WORD, enabled).apply()
    }

    private fun requestOpenFromBackground() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (error: RuntimeException) {
            wakeStatus = "Open Android settings › Apps › JARVIS › Display over other apps to allow this."
        }
    }

    private fun startVoiceListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        // Setting voiceStarting makes the voice-activity collector take the microphone from wake listening;
        // the wake recogniser then needs a moment to shut down before ours can start.
        val wakeWasListening = WakeWordCoordinator.serviceState.value == WakeWordCoordinator.ServiceState.LISTENING
        voiceStarting = true
        if (wakeWasListening) {
            window.decorView.postDelayed({
                if (voiceStarting && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) voiceController?.startListening()
                else voiceStarting = false
            }, MICROPHONE_HANDOFF_MILLIS)
        } else {
            voiceController?.startListening()
        }
    }

    /** Hands-free mode: JARVIS listens, answers aloud, then listens again until an end phrase, silence or Stop. */
    private fun startConversation() {
        if (!modelReady) {
            modelStatus = "Load a local .litertlm model before starting a conversation."
            return
        }
        conversationMode = true
        silentTurns = 0
        val controller = voiceController
        if (controller != null && controller.canSpeak()) controller.speak(voiceSettings.conversationGreeting)
        else startVoiceListening()
    }

    private fun endConversation(spoken: Boolean) {
        conversationMode = false
        silentTurns = 0
        voiceController?.cancelListening()
        voiceListening = false
        if (spoken && voiceController?.canSpeak() == true) voiceController?.speak(voiceSettings.conversationFarewell)
        voiceStatus = "Conversation ended."
    }

    private fun continueConversation() {
        voiceSpeaking = false
        if (!conversationMode || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (modelBusy || taskEntryBusy || voiceListening) return
        window.decorView.postDelayed({
            if (conversationMode && !voiceListening && !modelBusy && !taskEntryBusy &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) startVoiceListening()
        }, voiceSettings.relistenDelayMillis)
    }

    private fun handleNoSpeech(message: String) {
        voiceStarting = false
        voiceListening = false
        voiceStatus = message
        if (!conversationMode) return
        silentTurns += 1
        if (silentTurns >= voiceSettings.maxSilentTurns) endConversation(spoken = true)
        else window.decorView.postDelayed({
            if (conversationMode && !voiceListening && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) startVoiceListening()
        }, voiceSettings.relistenDelayMillis * 2)
    }

    private fun setGpuEnabled(enabled: Boolean) {
        useGpu = enabled
        getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_USE_GPU, enabled).apply()
        val runtime = localModelRuntime ?: return
        runtime.updateSettings(runtime.settings.copy(backend = if (enabled) InferenceBackend.GPU else InferenceBackend.CPU))
        modelFileStore.savedModel()?.let { runtime.load(it.absolutePath) }
    }

    private fun askJarvis(message: String, speakReply: Boolean = false) {
        val question = message.trim()
        if (question.isBlank()) return
        // Phone tools answer without the conversation model, so they work before a model is loaded.
        val toolTurn = centralTaskEntry.routesToTool(question)
        if (!toolTurn && !modelReady) {
            modelStatus = "Load a local .litertlm model in Settings to chat. Phone commands work without one."
            notice = modelStatus
            conversationMode = false
            if (speakReply) voiceController?.speak(modelStatus)
            return
        }
        if (taskEntryBusy || (!toolTurn && modelBusy)) {
            modelStatus = "JARVIS is still completing the previous task."
            notice = modelStatus
            return
        }
        // Only the model runtime clears modelBusy, so a tool turn must not set it.
        speakWhenComplete = speakReply && !toolTurn
        abortSpeechStream()
        if (speakReply && !toolTurn && voiceController?.canSpeak() == true) {
            // Speak sentence by sentence while the model is still writing, so the voice starts almost at once.
            speechStream = SpokenSentenceStream()
            voiceController?.beginSpeech()
        }
        notice = ""
        if (!toolTurn) modelBusy = true
        taskEntryBusy = true
        modelStatus = if (toolTurn) "Checking your phone…" else "JARVIS is recording this turn and preparing its response…"
        chatSources = emptyList()
        chatTranscript = chatTranscript + listOf(ChatEntry("You", question), ChatEntry("JARVIS", ""))
        fun speakNow(text: String) {
            abortSpeechStream()
            if (speakReply && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) voiceController?.speak(text)
        }
        lifecycleScope.launch {
            try {
                when (val result = centralTaskEntry.submit(question) { partial ->
                    runOnUiThread {
                        updateAssistantMessage(partial)
                        speechStream?.feed(partial)?.forEach { voiceController?.speakChunk(it) }
                    }
                }) {
                    is CentralTaskEntryResult.Completed -> {
                        chatSources = result.evidence
                        if (result.toolName != null) {
                            updateAssistantMessage(result.answer, TOOL_OUTPUT_LABEL)
                            modelStatus = "Task ${result.taskId.value} completed; ${result.toolName} verified."
                            speakNow(result.answer)
                        } else {
                            updateAssistantMessage(result.answer)
                            modelStatus = "Task ${result.taskId.value} completed; response generation verified."
                            // Normally onComplete closed the stream already; this covers an empty reply.
                            if (speechStream != null) { speechStream = null; voiceController?.endSpeech() }
                        }
                    }
                    is CentralTaskEntryResult.NotCompleted -> {
                        val messageText = result.message.ifBlank { "JARVIS could not complete this turn." }
                        updateAssistantMessage(messageText, label = null)
                        modelStatus = "Task ${result.taskId.value}: $messageText"
                        if (!toolTurn) modelBusy = false
                        speakWhenComplete = false
                        speakNow(messageText)
                    }
                    is CentralTaskEntryResult.PermissionRequired -> {
                        updateAssistantMessage(result.message, label = null)
                        modelStatus = result.message
                        if (!toolTurn) modelBusy = false
                        speakWhenComplete = false
                        speakNow(result.message)
                        toolPermissions.launch(result.permissions.toTypedArray())
                    }
                    is CentralTaskEntryResult.Requested -> {
                        updateAssistantMessage(result.message, TOOL_REQUESTED_LABEL)
                        modelStatus = "Task ${result.taskId.value}: ${result.toolName} requested; Android could not confirm the result."
                        speakWhenComplete = false
                        speakNow(result.message)
                    }
                    is CentralTaskEntryResult.Declined -> {
                        updateAssistantMessage(result.message, label = null)
                        modelStatus = result.message
                        if (!toolTurn) modelBusy = false
                        speakWhenComplete = false
                        speakNow(result.message)
                    }
                    is CentralTaskEntryResult.Clarification -> {
                        updateAssistantMessage(result.question, label = null)
                        modelStatus = result.question
                        if (!toolTurn) modelBusy = false
                        speakWhenComplete = false
                        speakNow(result.question)
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val messageText = error.message ?: "The local model could not answer this message."
                updateAssistantMessage(messageText, label = null)
                modelStatus = messageText
                if (!toolTurn) modelBusy = false
                speakWhenComplete = false
                abortSpeechStream()
                if (speakReply && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    voiceController?.speak("Sorry, I could not answer that.")
                }
            } finally {
                taskEntryBusy = false
            }
        }
    }

    private fun updateAssistantMessage(text: String, label: String? = MODEL_OUTPUT_LABEL) {
        val current = chatTranscript.toMutableList()
        val lastAssistant = current.indexOfLast { it.role == "JARVIS" }
        if (lastAssistant >= 0) current[lastAssistant] = current[lastAssistant].copy(text = text, label = label)
        else current.add(ChatEntry("JARVIS", text, label))
        chatTranscript = current
    }

    private fun clearConversation() {
        if (modelBusy || taskEntryBusy) return
        chatTranscript = emptyList()
        chatSources = emptyList()
        lifecycleScope.launch {
            try {
                conversationOrchestrator.resetConversation()
                modelStatus = "New conversation started. The model remains loaded."
            } catch (error: Exception) {
                // No model loaded yet: only the on-screen conversation needed clearing.
                modelStatus = error.message ?: "Could not reset the conversation."
            }
        }
    }

    private fun searchDocuments(query: String, speakResult: Boolean) {
        lifecycleScope.launch {
            searchMessage = "Searching local index…"
            searchResult = null
            evidenceReview = null
            try {
                val result = withContext(Dispatchers.IO) { passageSearch.search(query) }
                searchResult = result
                evidenceReview = null
                reviewMessage = "Evidence review uses exact stored excerpts and deterministic checks; it is separate from conversational model output."
                searchMessage = if (result.passages.isEmpty()) {
                    "No matching passages found in imported documents."
                } else {
                    "Found ${result.passages.size} relevant passages."
                }
                if (speakResult && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    voiceController?.speak(voiceResponseFormatter.format(result))
                }
            } catch (error: Exception) {
                searchResult = null
                searchMessage = error.message ?: "Local search failed"
                if (speakResult && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    voiceController?.speak("The local document search failed. ${searchMessage}")
                }
            }
        }
    }

    override fun onStop() {
        speechStream = null
        WakeWordCoordinator.setUiVisible(false)
        deferredWake = null
        voiceStarting = false
        conversationMode = false
        voiceController?.cancelListening()
        voiceController?.stopSpeaking()
        localModelRuntime?.cancelCurrentGeneration()
        voiceListening = false
        voiceSpeaking = false
        super.onStop()
    }

    override fun onDestroy() {
        voiceController?.shutdown()
        voiceController = null
        localModelRuntime?.shutdown()
        localModelRuntime = null
        super.onDestroy()
    }

    /** Stops feeding a half-spoken reply (error, interruption, or a non-model result replacing it). */
    private fun abortSpeechStream() {
        if (speechStream != null) {
            speechStream = null
            voiceController?.stopSpeaking()
        }
    }

    private fun refreshVoices() {
        voiceChoiceList = voiceController?.voiceChoices().orEmpty()
        selectedVoiceName = voiceController?.currentVoiceName()
    }

    private fun applyVoiceSettings(updated: VoiceSettings) {
        voiceSettings = updated
        voiceController?.updateSettings(updated)
        selectedVoiceName = voiceController?.currentVoiceName()
    }

    /** The orb and mic button: tap to talk, tap again to stop, tap while JARVIS speaks to interrupt and talk. */
    private fun onMicTap() {
        when {
            voiceSpeaking -> {
                speechStream = null
                voiceController?.stopSpeaking()
                voiceSpeaking = false
                if (!taskEntryBusy && !(modelReady && modelBusy)) startVoiceListening()
            }
            voiceListening -> voiceController?.stopListening()
            voiceStarting -> Unit
            taskEntryBusy || (modelReady && modelBusy) -> Unit
            else -> startVoiceListening()
        }
    }

    private fun reviewEvidence() {
        val retrieved = searchResult ?: return
        lifecycleScope.launch {
            evidenceReview = null
            reviewMessage = "Verifying retrieved passages and checking for conflicting evidence…"
            try {
                val ids = retrieved.passages.map { it.passageId }.take(8)
                val result = withContext(Dispatchers.IO) {
                    answerGeneration.answer(searchQuery, ids, maxClaims = ids.size.coerceAtLeast(1))
                }
                evidenceReview = result
                reviewMessage = when (result.status) {
                    com.jarvis.core.model.AnswerGenerationStatus.EVIDENCE_VERIFICATION_VALIDATED ->
                        "All displayed excerpts passed the current deterministic evidence checks. This is not semantic truth verification."
                    com.jarvis.core.model.AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED ->
                        "Evidence review found contradictions or uncertainty. Do not treat these excerpts as a settled answer."
                    else -> "Evidence review could not validate the excerpts: ${result.rejectionReason ?: result.status.name}"
                }
            } catch (error: Exception) {
                evidenceReview = null
                reviewMessage = error.message ?: "Evidence review failed"
            }
        }
    }

    private fun inspectPassage(passageId: String) {
        lifecycleScope.launch {
            evidenceMessage = "Verifying stored passage evidence…"
            inspectedEvidence = null
            try {
                val result = withContext(Dispatchers.IO) { evidenceLookup.lookup(listOf(passageId)) }
                inspectedEvidence = result.verified.singleOrNull()
                evidenceMessage = when {
                    inspectedEvidence != null -> "Passage integrity verified against its stored SHA-256."
                    result.missingIds.isNotEmpty() -> "The indexed passage no longer exists."
                    else -> "Stored passage integrity check failed."
                }
            } catch (error: Exception) {
                evidenceMessage = error.message ?: "Could not inspect source evidence"
            }
        }
    }

    private fun buildActions() = JarvisActions(
        onSend = { askJarvis(it) },
        onMicTap = { onMicTap() },
        onToggleHandsFree = { if (conversationMode) endConversation(spoken = false) else startConversation() },
        onStopSpeaking = {
            speechStream = null
            voiceController?.stopSpeaking()
            voiceSpeaking = false
            voiceStatus = "Speech stopped."
        },
        onClearChat = { clearConversation() },
        onDismissNotice = { notice = "" },
        onPickModel = { modelPicker.launch(arrayOf("*/*")) },
        onToggleGpu = { setGpuEnabled(!useGpu) },
        onPickVoice = { name ->
            VoicePreferences.saveVoiceName(getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE), name)
            applyVoiceSettings(voiceSettings.copy(preferredVoiceName = name))
            voiceController?.speak("Hello, I'm JARVIS. This is how I sound.")
        },
        onPreviewVoice = { voiceController?.speak("Hello, I'm JARVIS. This is how I sound.") },
        onRateChange = { rate ->
            VoicePreferences.saveRate(getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE), rate)
            applyVoiceSettings(voiceSettings.copy(speechRate = rate))
        },
        onPickAsrLanguage = { code ->
            TinyAsrModels.Language.entries.firstOrNull { it.code == code }?.let { language ->
                asrLanguage = language
                getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).edit().putString(KEY_ASR_LANGUAGE, code).apply()
            }
        },
        onToggleWakeWord = { changeWakeWord(!wakeWordEnabled) },
        onToggleOtpWhenLocked = {
            otpWhenLocked = !otpWhenLocked
            getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_OTP_LOCKED, otpWhenLocked).apply()
        },
        onOpenNotificationAccess = {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        },
        onAllowOverlay = { requestOpenFromBackground() },
        onPickMicroModel = { microModelPicker.launch(arrayOf("*/*")) },
        onPickDocument = { documentPicker.launch(arrayOf("application/pdf", "text/plain", "text/markdown", "text/x-markdown")) },
        onLibraryQueryChange = { searchQuery = it },
        onSearchDocuments = { searchDocuments(searchQuery, speakResult = false) },
        onReviewEvidence = { reviewEvidence() },
        onInspectPassage = { inspectPassage(it) }
    )

    private fun homeState(): HomeUiState {
        val phase = when {
            voiceSpeaking -> AssistantPhase.SPEAKING
            voiceListening || voiceStarting -> AssistantPhase.LISTENING
            taskEntryBusy || (modelReady && modelBusy) -> AssistantPhase.THINKING
            else -> AssistantPhase.IDLE
        }
        return HomeUiState(
            phase = phase,
            messages = chatTranscript.takeLast(40).map { ChatMessage(it.role == "You", it.text, it.label) },
            sources = chatSources,
            liveCaption = liveCaption,
            notice = notice,
            modelReady = modelReady,
            modelBusy = modelBusy,
            wakeWordOn = wakeWordEnabled,
            handsFree = conversationMode,
            canSend = { text ->
                text.isNotBlank() && !taskEntryBusy &&
                    ((modelReady && !modelBusy) || centralTaskEntry.routesToTool(text.trim()))
            }
        )
    }

    /** True when the owner has switched on notification access for JARVIS in Android settings. */
    private fun isNotificationAccessOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        return enabled.split(':').any { ComponentName.unflattenFromString(it)?.packageName == packageName }
    }

    private fun settingsState() = SettingsUiState(
        modelFileName = modelFileName,
        modelStatus = modelStatus,
        modelControlsEnabled = !modelBusy && !taskEntryBusy && !conversationMode,
        useGpu = useGpu,
        listeningEngine = if (voiceController?.usesBundledRecognizer() == true) "Bundled TinyASR (offline, streaming)"
            else "Android on-device recogniser (this build has no bundled speech models)",
        asrLanguages = asrModels?.available().orEmpty().map { AsrLanguageOption(it.code, it.label, it == asrLanguage) },
        voiceChoices = voiceChoiceList,
        currentVoiceName = selectedVoiceName,
        speechRate = voiceSettings.speechRate,
        wakeWordOn = wakeWordEnabled,
        otpWhenLocked = otpWhenLocked,
        notificationAccessOn = notificationAccessTick >= 0 && isNotificationAccessOn(),
        wakeStatus = when {
            !wakeWordEnabled && (wakeServiceState == WakeWordCoordinator.ServiceState.FAILED ||
                wakeServiceState == WakeWordCoordinator.ServiceState.USER_STOPPED) -> wakeStatus
            !wakeWordEnabled -> ""
            else -> wakeStatus
        },
        canOpenFromBackground = canOpenFromBackground,
        microModelStatus = microModelStatus,
        microModelBusy = microModelBusy,
        voiceStatus = voiceStatus
    )

    private fun libraryState() = LibraryUiState(
        query = searchQuery,
        selectionMessage = selectionMessage,
        selectedDocument = selectedDocument,
        searchMessage = searchMessage,
        searchResult = searchResult,
        reviewMessage = reviewMessage,
        evidenceReview = evidenceReview,
        evidenceMessage = evidenceMessage,
        inspectedEvidence = inspectedEvidence
    )
}
