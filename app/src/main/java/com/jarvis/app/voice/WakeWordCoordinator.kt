package com.jarvis.app.voice

import android.os.Looper
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process handoff between [WakeWordService] and the conversation UI. All methods run on the main thread.
 *
 * Only one speech recogniser can use the microphone at a time. The app reports when it is using voice
 * (listening, thinking about a spoken turn, or speaking); the service pauses wake listening for that time.
 * A detected wake command is held only in memory and handed to the UI once.
 */
object WakeWordCoordinator {
    /** Implemented by the running service. */
    interface MicrophoneOwner {
        /** Called synchronously when the app starts or stops using voice. */
        fun onForegroundVoiceChanged(active: Boolean)
    }

    data class WakeRequest(val command: String)

    private val _serviceState = MutableStateFlow(ServiceState.STOPPED)
    val serviceState: StateFlow<ServiceState> = _serviceState.asStateFlow()

    private val _statusText = MutableStateFlow("")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _wakeRequests = MutableSharedFlow<WakeRequest>(extraBufferCapacity = 1)
    /** Emits when a wake is detected while the conversation screen is visible. */
    val wakeRequests: SharedFlow<WakeRequest> = _wakeRequests.asSharedFlow()

    private var owner: MicrophoneOwner? = null
    private var pendingWake: WakeRequest? = null

    /** True while the conversation screen is started (visible). */
    var uiVisible: Boolean = false
        private set

    /** True while the app itself is using voice; the service must not listen. */
    var foregroundVoiceActive: Boolean = false
        private set

    enum class ServiceState {
        STOPPED, STARTING, LISTENING, PAUSED, HANDED_OFF,
        /** Stopped from the notification: the app should turn the setting off. */
        USER_STOPPED,
        /** Could not keep running: the app should turn the setting off and show the reason. */
        FAILED
    }

    fun attach(service: MicrophoneOwner) { checkMain(); owner = service }

    fun detach(service: MicrophoneOwner) {
        checkMain()
        if (owner === service) owner = null
        pendingWake = null
    }

    fun setServiceState(state: ServiceState, status: String) {
        checkMain()
        _serviceState.value = state
        _statusText.value = status
    }

    fun setUiVisible(visible: Boolean) { checkMain(); uiVisible = visible }

    /** Reports whether the app is using voice; the running service pauses or resumes wake listening to match. */
    fun setForegroundVoiceActive(active: Boolean) {
        checkMain()
        if (foregroundVoiceActive == active) return
        foregroundVoiceActive = active
        owner?.onForegroundVoiceChanged(active)
    }

    /** Called by the service on a wake. Returns true when the visible UI received it directly. */
    fun publishWake(request: WakeRequest): Boolean {
        checkMain()
        pendingWake = request
        if (uiVisible && _wakeRequests.tryEmit(request)) {
            pendingWake = null
            return true
        }
        return false
    }

    /** Takes a wake that arrived while the UI was not visible (for example after the service opened it). */
    fun consumePendingWake(): WakeRequest? {
        checkMain()
        return pendingWake.also { pendingWake = null }
    }

    /** Discards a wake that nobody took over in time. */
    fun clearPendingWake() { checkMain(); pendingWake = null }

    private fun checkMain() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "WakeWordCoordinator must be used on the main thread" }
    }
}
