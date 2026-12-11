package com.jarvis.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import android.util.Log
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
import com.jarvis.app.model.LiteRtLocalConversationRuntime
import com.jarvis.app.model.LocalModelFileStore
import com.jarvis.app.model.MicroModelStore
import com.jarvis.app.voice.OnDeviceVoiceController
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
import com.jarvis.app.tools.PhoneInfoTools
import com.jarvis.core.routing.RuleRouter
import com.jarvis.core.routing.TurnRouter
import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolSchemaExporter
import com.jarvis.core.tools.ToolRegistry
import com.jarvis.core.micro.MicroRouter
import com.jarvis.core.conversation.toConversationEvidence

/** [label] describes where an assistant reply came from (model output vs. verified phone data). */
private data class ChatEntry(val role: String, val text: String, val label: String? = null)

private const val MODEL_OUTPUT_LABEL = "Local model output · not independently fact-verified"
private const val TOOL_OUTPUT_LABEL = "Phone information · read from Android and verified"
private const val TOOL_REQUESTED_LABEL = "Request sent to Android · result not independently confirmed"

private const val SETTINGS_PREFS = "jarvis_settings"
private const val KEY_USE_GPU = "use_gpu"
private const val KEY_WAKE_WORD = "wake_word_enabled"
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
    private var microModels by mutableStateOf(emptyList<MicroModelStore.Installed>())
    /** Adopted, switched-on micro-models (spec phase P6); null routes with rules only. Read by CentralTaskEntry. */
    @Volatile private var microRouter: MicroRouter? = null
    private lateinit var callableToolRegistry: ToolRegistry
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
    private val voiceSettings = VoiceSettings()
    private var conversationMode by mutableStateOf(false)
    private var silentTurns = 0
    private var useGpu by mutableStateOf(false)
    /** True from a voice request until the recogniser reports back, so wake listening releases the microphone first. */
    private var voiceStarting by mutableStateOf(false)
    private var wakeWordEnabled by mutableStateOf(false)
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
                reloadSpecialists()
                "Imported ${report.installed.name} ${report.installed.version}. Load ${report.loadMillis} ms, test generation " +
                    "${report.generateMillis} ms (${report.generation.status.name.lowercase()}). " +
                    (report.installed.adoptionProblem?.let { "Not used for commands: $it." } ?: "Adopted: switch it on below to use it for commands.")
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
    }

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceListening()
        else {
            voiceStarting = false
            voiceStatus = "Microphone permission was denied. Voice search is unavailable until permission is granted."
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
                    if (speakWhenComplete && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        voiceController?.speak(answer)
                    }
                    speakWhenComplete = false
                }
            },
            onError = { message ->
                runOnUiThread {
                    modelStatus = message
                    modelBusy = false
                    speakWhenComplete = false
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
        val toolCatalog = JarvisToolCatalog.v1()
        val phoneInfoTools = PhoneInfoTools(applicationContext, toolCatalog)
        val toolBindings = phoneInfoTools.bindings() + PhoneControlTools(applicationContext, toolCatalog).bindings()
        val callableTools = toolCatalog.only(toolBindings.map { it.spec.modelName }.toSet())
        // Micro-models are trained against the full exported tool list, so they must carry this exact hash (spec §3.1).
        callableToolRegistry = callableTools
        microModelStore = MicroModelStore(applicationContext, ToolSchemaExporter().toolsHash(toolCatalog))
        microModels = microModelStore.installed()
        microModelStatus = if (microModels.isEmpty()) "No micro-model imported." else ""
        reloadSpecialists()
        centralTaskEntry = CentralTaskEntry(
            repository = com.jarvis.app.data.RoomTaskRepository(taskDao),
            journal = com.jarvis.app.data.RoomExecutionJournal(taskDao),
            conversation = conversationOrchestrator,
            toolRouter = TurnRouter(listOf(RuleRouter(callableTools))),
            specialistRouter = { microRouter },
            toolBindings = toolBindings,
            isDeviceLocked = phoneInfoTools::isDeviceLocked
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
        voiceController = OnDeviceVoiceController(
            context = applicationContext,
            onStatus = { status ->
                runOnUiThread {
                    if (status.startsWith("Listening")) voiceStarting = false
                    voiceStatus = status
                    voiceListening = status.startsWith("Listening") || status.startsWith("Processing speech")
                    voiceSpeaking = status == "Speaking…"
                }
            },
            onTranscript = { transcript ->
                voiceStarting = false
                searchQuery = transcript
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
                    if (conversationMode) endConversation(spoken = false)
                }
            },
            settings = voiceSettings,
            onSpeechFinished = { runOnUiThread { continueConversation() } },
            onNoSpeech = { message -> runOnUiThread { handleNoSpeech(message) } }
        )
        wakeWordEnabled = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).getBoolean(KEY_WAKE_WORD, false)
        observeWakeWord()
        enableEdgeToEdge()
        setContent { JarvisHome() }
    }

    override fun onStart() {
        super.onStart()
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
        if (!modelReady && request.command.isNotBlank() && (centralTaskEntry.routesToTool(request.command) || microRouter != null)) {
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

    private fun describeMicroModel(model: MicroModelStore.Installed): String =
        "${model.name} ${model.version} · ${model.bytes / 1024} KiB${if (model.quantized) " · int8" else ""} · SHA-256 ${model.sha256.take(16)}… · " +
            (model.adoptionProblem?.let { "not used for commands: $it" } ?: if (model.enabled) "used for commands" else "adopted, switched off")

    /** Rebuilds the micro-model stage from switched-on, adopted models (off the main thread). */
    private fun reloadSpecialists() {
        lifecycleScope.launch {
            val specialists = try {
                withContext(Dispatchers.IO) { microModelStore.loadSpecialists(callableToolRegistry) }
            } catch (error: Exception) {
                microModelStatus = "Could not load micro-models: ${error.message}"
                emptyList()
            }
            microRouter = if (specialists.isEmpty()) null else MicroRouter(specialists, callableToolRegistry, onEvent = { event ->
                // Numbers, codes and model names only; never the user's words or the model's output.
                Log.i(LiteRtLocalConversationRuntime.PERF_TAG, "event=micro_route model=${event.model} status=${event.status} outcome=${event.outcome} ms=${event.millis}")
            })
            microModels = microModelStore.installed()
        }
    }

    private fun switchMicroModel(name: String, enabled: Boolean) {
        try {
            microModelStore.setEnabled(name, enabled)
            microModelStatus = if (enabled) "$name now handles phone commands the rules miss." else "$name switched off; rules only."
        } catch (error: IllegalArgumentException) {
            microModelStatus = error.message ?: "Could not change $name."
        }
        reloadSpecialists()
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
        val ruleTurn = centralTaskEntry.routesToTool(question)
        if (!ruleTurn && microRouter != null) {
            // Ask the adopted micro-models before deciding the turn needs the conversation model; the result is
            // cached, so the turn itself does not run them again.
            if (taskEntryBusy) {
                modelStatus = "JARVIS is still completing the previous task."
                return
            }
            taskEntryBusy = true
            lifecycleScope.launch {
                val claimed = try {
                    centralTaskEntry.routesToToolIncludingSpecialists(question)
                } catch (error: Exception) {
                    false
                }
                taskEntryBusy = false
                beginTurn(question, speakReply, claimed)
            }
            return
        }
        beginTurn(question, speakReply, ruleTurn)
    }

    private fun beginTurn(question: String, speakReply: Boolean, toolTurn: Boolean) {
        // Phone tools answer without the conversation model, so they work before a model is loaded.
        if (!toolTurn && !modelReady) {
            modelStatus = "Load a local .litertlm model before starting a conversation."
            conversationMode = false
            if (speakReply) voiceController?.speak(modelStatus)
            return
        }
        if (taskEntryBusy || (!toolTurn && modelBusy)) {
            modelStatus = "JARVIS is still completing the previous task."
            return
        }
        // Only the model runtime clears modelBusy, so a tool turn must not set it.
        speakWhenComplete = speakReply && !toolTurn
        if (!toolTurn) modelBusy = true
        taskEntryBusy = true
        modelStatus = if (toolTurn) "Checking your phone…" else "JARVIS is recording this turn and preparing its response…"
        chatSources = emptyList()
        chatTranscript = chatTranscript + listOf(ChatEntry("You", question), ChatEntry("JARVIS", ""))
        fun speakNow(text: String) {
            if (speakReply && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) voiceController?.speak(text)
        }
        lifecycleScope.launch {
            try {
                when (val result = centralTaskEntry.submit(question) { partial ->
                    runOnUiThread { updateAssistantMessage(partial) }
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
        lifecycleScope.launch {
            try {
                conversationOrchestrator.resetConversation()
                chatTranscript = emptyList()
                chatSources = emptyList()
                modelStatus = "New conversation started. The model remains loaded."
            } catch (error: Exception) {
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

    @Composable
    private fun JarvisHome() {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text("JARVIS", style = MaterialTheme.typography.headlineLarge)
                Text("Your local-first personal AI")
                Text("Select a document to grant JARVIS read-only access. Text in PDF, TXT and Markdown files is indexed locally. Scanned PDFs need OCR, which is not enabled. JARVIS does not scan your storage.")
                Button(onClick = {
                    documentPicker.launch(arrayOf("application/pdf", "text/plain", "text/markdown", "text/x-markdown"))
                }) {
                    Text("Select a document")
                }
                Text(selectionMessage)
                selectedDocument?.let { document ->
                    Text("Selected: ${document.displayName}")
                    Text("Type: ${document.mediaType.name} · Size: ${document.byteSize} bytes")
                    Text("SHA-256: ${document.contentSha256}", style = MaterialTheme.typography.bodySmall)
                }
                Text("Local conversation model", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { modelPicker.launch(arrayOf("*/*")) }, enabled = !modelBusy && !taskEntryBusy) {
                    Text("Choose .litertlm model")
                }
                Text(modelFileName, style = MaterialTheme.typography.bodySmall)
                Text("JARVIS runs the selected .litertlm model locally. Model weights are not bundled or downloaded. Start with a small quantized model and benchmark it on this phone.", style = MaterialTheme.typography.bodySmall)
                Text(modelStatus, style = MaterialTheme.typography.bodySmall)
                Text("Phone micro-models (experimental)", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { microModelPicker.launch(arrayOf("*/*")) }, enabled = !microModelBusy) {
                    Text("Import .jmm micro-model")
                }
                if (microModelStatus.isNotBlank()) Text(microModelStatus, style = MaterialTheme.typography.bodySmall)
                microModels.forEach { model ->
                    Text(describeMicroModel(model), style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = { switchMicroModel(model.name, !model.enabled) },
                        enabled = !microModelBusy && (model.enabled || model.adoptionProblem == null)
                    ) {
                        Text(if (model.enabled) "Stop using ${model.name} for commands" else "Use ${model.name} for commands")
                    }
                }
                Text("Small models you train yourself for phone commands. Built-in rules always answer first; a model is tried only for phrasings the rules miss, only after it passed evaluation on your own held-out set (training/adopt.py) and only when you switch it on.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { setGpuEnabled(!useGpu) }, enabled = !modelBusy && !taskEntryBusy && !conversationMode) {
                    Text(if (useGpu) "Inference: GPU (tap to use CPU)" else "Inference: CPU (tap to try GPU)")
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Ask JARVIS or search local documents") },
                    singleLine = false
                )
                Button(
                    onClick = { askJarvis(searchQuery) },
                    enabled = searchQuery.isNotBlank() && !taskEntryBusy &&
                        ((modelReady && !modelBusy) || centralTaskEntry.routesToTool(searchQuery))
                ) { Text(if (modelBusy && modelReady) "Thinking…" else "Ask JARVIS") }
                Button(onClick = { searchDocuments(searchQuery, speakResult = false) }, enabled = searchQuery.isNotBlank()) {
                    Text("Search documents only")
                }
                Button(
                    onClick = { if (conversationMode) endConversation(spoken = false) else startConversation() },
                    enabled = modelReady && (conversationMode || (!modelBusy && !taskEntryBusy))
                ) {
                    Text(if (conversationMode) "End conversation" else "Start conversation (hands-free)")
                }
                if (conversationMode) {
                    Text(
                        when {
                            voiceListening -> "Conversation: listening… say \"stop\" or \"bye\" to end."
                            modelBusy || taskEntryBusy -> "Conversation: thinking…"
                            voiceSpeaking -> "Conversation: speaking…"
                            else -> "Conversation: active"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Button(
                    onClick = {
                        if (voiceListening) voiceController?.stopListening() else startVoiceListening()
                    },
                    enabled = !taskEntryBusy && !(modelReady && modelBusy)
                ) {
                    Text(if (voiceListening) "Stop listening" else "Ask JARVIS by voice")
                }
                if (voiceSpeaking) {
                    Button(onClick = { voiceController?.stopSpeaking(); voiceSpeaking = false; voiceStatus = "Speech stopped." }) {
                        Text("Stop speaking")
                    }
                }
                Text(voiceStatus, style = MaterialTheme.typography.bodySmall)
                Text("Wake word", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { changeWakeWord(!wakeWordEnabled) }) {
                    Text(if (wakeWordEnabled) "Stop listening for “Hey JARVIS”" else "Listen for “Hey JARVIS”")
                }
                Text(
                    when {
                        !wakeWordEnabled && (wakeServiceState == WakeWordCoordinator.ServiceState.FAILED ||
                            wakeServiceState == WakeWordCoordinator.ServiceState.USER_STOPPED) -> wakeStatus
                        !wakeWordEnabled -> "Off. When on, JARVIS listens on this device for its name and shows a notification while listening. No audio is recorded or stored. Continuous listening uses extra battery."
                        wakeStatus.isNotBlank() -> wakeStatus
                        else -> "Starting…"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (wakeWordEnabled && !canOpenFromBackground) {
                    Text("While JARVIS is in the background it can only show a “tap to talk” notification. Allow “display over other apps” to let it open by itself when called. It never opens over the lock screen.", style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { requestOpenFromBackground() }) { Text("Allow JARVIS to open when called") }
                }
                Text("Voice and text use the same local conversation model. Relevant passages are retrieved only from documents you imported. Phone questions (time, battery, storage, network, alarms, calendar) and simple phone commands (open an app, set an alarm or timer, torch, settings pages) run through JARVIS's checked tool path, not the language model; model output cannot execute phone actions.", style = MaterialTheme.typography.bodySmall)
                if (chatTranscript.isNotEmpty()) {
                    Text("Conversation", style = MaterialTheme.typography.titleMedium)
                    chatTranscript.takeLast(12).forEach { entry ->
                        Text("${entry.role}: ${entry.text}", style = MaterialTheme.typography.bodyMedium)
                        if (entry.role == "JARVIS" && entry.text.isNotBlank() && entry.label != null) {
                            Text(entry.label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (chatSources.isNotEmpty()) {
                        Text("Local document context", style = MaterialTheme.typography.titleSmall)
                        chatSources.forEach { source ->
                            Text("${source.sourceName} · ${source.location}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Button(onClick = { clearConversation() }, enabled = !modelBusy && !taskEntryBusy) {
                        Text("Clear conversation")
                    }
                }
                Text(searchMessage)
                searchResult?.let { retrieved ->
                    Button(onClick = {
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
                    }, enabled = retrieved.passages.isNotEmpty()) {
                        Text("Review retrieved evidence")
                    }
                }
                Text(reviewMessage, style = MaterialTheme.typography.bodySmall)
                evidenceReview?.let { review ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Extractive evidence review", style = MaterialTheme.typography.titleMedium)
                        Text("These are exact stored passages, not an AI-generated answer.")
                        Text("Pipeline status: ${review.status}", style = MaterialTheme.typography.labelMedium)
                        review.claims.forEachIndexed { index, claim ->
                            val assessment = review.claimEvidenceReport?.assessments?.getOrNull(index)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Evidence excerpt ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                Text(claim.text)
                                Text("Verdict: ${assessment?.verdict?.name ?: "NOT ASSESSED"}", style = MaterialTheme.typography.labelMedium)
                                claim.evidenceIds.forEach { evidenceId ->
                                    val reference = review.evidence[evidenceId]
                                    val source = searchResult?.passages?.firstOrNull { it.passageId == evidenceId.value }
                                    if (reference != null) {
                                        val location = source?.let {
                                            when {
                                                it.locator.pageNumber != null -> "Page ${it.locator.pageNumber}"
                                                it.locator.headingPath.isNotEmpty() -> it.locator.headingPath.joinToString(" › ")
                                                else -> "Passage ${it.ordinal + 1}"
                                            }
                                        } ?: reference.locator
                                        Text("Source: ${source?.sourceDisplayName ?: reference.sourceId.value} · $location", style = MaterialTheme.typography.bodySmall)
                                        Text("Evidence ID: ${evidenceId.value}", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                assessment?.reasons?.forEach { reason ->
                                    Text(reason, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        review.rejectionReason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                searchResult?.passages?.forEach { passage ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(passage.sourceDisplayName, style = MaterialTheme.typography.titleSmall)
                        val location = when {
                            passage.locator.pageNumber != null -> "Page ${passage.locator.pageNumber}"
                            passage.locator.headingPath.isNotEmpty() -> passage.locator.headingPath.joinToString(" › ")
                            else -> "Passage ${passage.ordinal + 1}"
                        }
                        Text(location, style = MaterialTheme.typography.labelSmall)
                        Text(passage.text, style = MaterialTheme.typography.bodyMedium)
                        Text("Matched: ${passage.matchedTerms.joinToString()}", style = MaterialTheme.typography.labelSmall)
                        Button(onClick = {
                            lifecycleScope.launch {
                                evidenceMessage = "Verifying stored passage evidence…"
                                inspectedEvidence = null
                                try {
                                    val result = withContext(Dispatchers.IO) {
                                        evidenceLookup.lookup(listOf(passage.passageId))
                                    }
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
                        }) {
                            Text("Inspect source")
                        }
                    }
                }
                Text(evidenceMessage)
                inspectedEvidence?.let { evidence ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Verified passage evidence", style = MaterialTheme.typography.titleMedium)
                        Text("${evidence.sourceDisplayName} · ${evidence.sourceMediaType}")
                        val sourceLocation = when {
                            evidence.locator.pageNumber != null -> "Page ${evidence.locator.pageNumber}"
                            evidence.locator.headingPath.isNotEmpty() -> evidence.locator.headingPath.joinToString(" › ")
                            else -> "Passage ${evidence.ordinal + 1}"
                        }
                        Text(sourceLocation, style = MaterialTheme.typography.labelSmall)
                        Text(evidence.text)
                        Text("Evidence ID: ${evidence.evidenceId}", style = MaterialTheme.typography.labelSmall)
                        Text("Passage SHA-256: ${evidence.passageTextSha256}", style = MaterialTheme.typography.labelSmall)
                        Text("Source file SHA-256: ${evidence.sourceContentSha256}", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Text("Search and evidence lookup run on-device. Passage text is checked against its stored SHA-256. The source-file hash is the fingerprint recorded at import; original file bytes are not retained for re-hashing.")
            }
        }
    }
}
