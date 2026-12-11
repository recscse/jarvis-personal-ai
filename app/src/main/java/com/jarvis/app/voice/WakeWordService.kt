package com.jarvis.app.voice

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.jarvis.app.MainActivity
import com.jarvis.core.voice.WakeMatch
import com.jarvis.core.voice.WakePhraseMatcher
import com.jarvis.core.voice.WakeWordSettings
import java.util.Locale

/**
 * Visible microphone foreground service that listens for "Hey JARVIS" (decision D-008).
 *
 * Detection uses the on-device [SpeechRecognizer] only; there is no network fallback. Audio is never recorded
 * or stored, transcripts are matched in memory and discarded, and logs contain counts only. Wake listening
 * pauses whenever the app itself is using voice (see [WakeWordCoordinator]).
 */
class WakeWordService : Service(), WakeWordCoordinator.MicrophoneOwner {
    private val handler = Handler(Looper.getMainLooper())
    private val settings = WakeWordSettings()
    private val matcher = WakePhraseMatcher(settings)
    private var recognizer: SpeechRecognizer? = null
    private var session = 0
    private var consecutiveErrors = 0
    private var handedOff = false
    private var running = false
    private var sessionsStarted = 0
    private val resumeRunnable = Runnable { beginSession() }
    private val handoffTimeout = Runnable { onHandoffTimeout() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        WakeWordCoordinator.attach(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            WakeWordCoordinator.setServiceState(WakeWordCoordinator.ServiceState.USER_STOPPED, "Wake word turned off from the notification.")
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        // Every startForegroundService() call must be answered with startForeground(), even when already running.
        if (!enterForeground()) return START_NOT_STICKY
        if (!running) {
            running = true
            Log.i(TAG, "wake service started")
            if (WakeWordCoordinator.foregroundVoiceActive) setState(WakeWordCoordinator.ServiceState.PAUSED, PAUSED_TEXT)
            else beginSession()
        }
        // Not sticky: a microphone foreground service may only be started while the user is in the app.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        releaseRecognizer()
        notificationManager().cancel(ALERT_NOTIFICATION_ID)
        WakeWordCoordinator.detach(this)
        val finalState = WakeWordCoordinator.serviceState.value
        if (finalState != WakeWordCoordinator.ServiceState.FAILED && finalState != WakeWordCoordinator.ServiceState.USER_STOPPED) {
            WakeWordCoordinator.setServiceState(WakeWordCoordinator.ServiceState.STOPPED, "Wake word is off.")
        }
        Log.i(TAG, "wake service stopped sessions=$sessionsStarted")
        super.onDestroy()
    }

    override fun onForegroundVoiceChanged(active: Boolean) {
        if (!running) return
        handler.removeCallbacks(resumeRunnable)
        if (active) {
            // The app owns the microphone now: release it immediately so its recogniser can start.
            handler.removeCallbacks(handoffTimeout)
            handedOff = false
            releaseRecognizer()
            notificationManager().cancel(ALERT_NOTIFICATION_ID)
            setState(WakeWordCoordinator.ServiceState.PAUSED, PAUSED_TEXT)
        } else if (!handedOff) {
            handler.postDelayed(resumeRunnable, settings.resumeDelayMillis)
        }
    }

    private fun enterForeground(): Boolean {
        val notification = statusNotification(
            if (WakeWordCoordinator.serviceState.value == WakeWordCoordinator.ServiceState.PAUSED) PAUSED_TEXT else LISTENING_TEXT
        )
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(STATUS_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(STATUS_NOTIFICATION_ID, notification)
            }
            true
        } catch (error: RuntimeException) {
            // ForegroundServiceStartNotAllowedException / SecurityException: not started from the visible app.
            Log.w(TAG, "wake service could not enter foreground: ${error.javaClass.simpleName}")
            fail("Android did not allow the listening service to start. Open JARVIS and turn the wake word on again.")
            false
        }
    }

    private fun beginSession() {
        if (!running || handedOff || WakeWordCoordinator.foregroundVoiceActive) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Microphone permission was removed. The wake word is off.")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            fail("On-device speech recognition is unavailable, so the wake word cannot run. Install an offline speech pack.")
            return
        }
        releaseRecognizer()
        val created = try {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        } catch (error: RuntimeException) {
            onSessionError(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        val token = ++session
        recognizer = created
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onError(error: Int) {
                if (token != session) return
                releaseRecognizer()
                onSessionError(error)
            }
            override fun onResults(results: Bundle?) {
                if (token != session) return
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                releaseRecognizer()
                consecutiveErrors = 0
                // Transcripts are matched here and discarded; they are never logged or stored.
                val match = matcher.match(candidates)
                if (match != null) onWake(match) else scheduleSession(settings.restartDelayMillis)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            created.startListening(intent)
            sessionsStarted++
            setState(WakeWordCoordinator.ServiceState.LISTENING, LISTENING_TEXT)
        } catch (error: RuntimeException) {
            releaseRecognizer()
            onSessionError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun onSessionError(error: Int) {
        when (error) {
            // Silence or nothing recognisable is the normal idle case: listen again.
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                consecutiveErrors = 0
                scheduleSession(settings.restartDelayMillis)
            }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                fail("Microphone permission is required for the wake word.")
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                fail("The device language is not available for on-device recognition. Install its offline speech pack.")
            else -> {
                consecutiveErrors++
                Log.i(TAG, "wake recognition error code=$error consecutive=$consecutiveErrors")
                val delay = settings.delayAfterErrors(consecutiveErrors)
                if (delay == null) fail("Speech recognition kept failing, so the wake word was turned off.")
                else scheduleSession(delay)
            }
        }
    }

    private fun scheduleSession(delayMillis: Long) {
        handler.removeCallbacks(resumeRunnable)
        if (running && !handedOff) handler.postDelayed(resumeRunnable, delayMillis)
    }

    private fun onWake(match: WakeMatch) {
        handedOff = true
        Log.i(TAG, "wake detected commandChars=${match.command.length}")
        setState(WakeWordCoordinator.ServiceState.HANDED_OFF, "Heard “Hey JARVIS”.")
        handler.removeCallbacks(handoffTimeout)
        handler.postDelayed(handoffTimeout, settings.handoffTimeoutMillis)
        val request = WakeWordCoordinator.WakeRequest(match.command)
        if (WakeWordCoordinator.publishWake(request)) return
        val keyguard = getSystemService(KeyguardManager::class.java)
        when {
            // Lock-screen tiers (ARCHITECTURE §6): never open the conversation over the lock screen.
            keyguard?.isKeyguardLocked == true -> postAlert("JARVIS heard you", "Unlock your phone and tap to talk.")
            Settings.canDrawOverlays(this) && openConversationScreen() -> Unit
            else -> postAlert("JARVIS heard you", "Tap to talk to JARVIS.")
        }
    }

    /** Opening an activity from the background is allowed only with the user-granted "display over other apps" access. */
    private fun openConversationScreen(): Boolean = try {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        true
    } catch (error: RuntimeException) {
        Log.w(TAG, "could not open conversation screen: ${error.javaClass.simpleName}")
        false
    }

    private fun onHandoffTimeout() {
        if (!handedOff) return
        handedOff = false
        WakeWordCoordinator.clearPendingWake()
        notificationManager().cancel(ALERT_NOTIFICATION_ID)
        beginSession()
    }

    private fun fail(message: String) {
        Log.w(TAG, "wake service failed")
        WakeWordCoordinator.setServiceState(WakeWordCoordinator.ServiceState.FAILED, message)
        running = false
        handler.removeCallbacksAndMessages(null)
        releaseRecognizer()
        stopSelf()
    }

    private fun setState(state: WakeWordCoordinator.ServiceState, text: String) {
        val changed = WakeWordCoordinator.serviceState.value != state
        WakeWordCoordinator.setServiceState(state, text)
        if (changed && running) notificationManager().notify(STATUS_NOTIFICATION_ID, statusNotification(text))
    }

    private fun releaseRecognizer() {
        val current = recognizer ?: return
        recognizer = null
        session++
        try {
            current.cancel()
        } catch (_: RuntimeException) {
            // The recognition service may already have ended the session.
        }
        current.destroy()
    }

    private fun createChannels() {
        val manager = notificationManager()
        manager.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "Wake word listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while JARVIS listens for its name."
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, "JARVIS was called", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when JARVIS hears its name while the app is closed."
            }
        )
    }

    private fun statusNotification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 0, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(text)
            .setContentText("On-device only. No audio is recorded or stored.")
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Stop listening", stop).build())
            .build()
    }

    private fun postAlert(title: String, text: String) {
        val notification = Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setTimeoutAfter(settings.handoffTimeoutMillis)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        notificationManager().notify(ALERT_NOTIFICATION_ID, notification)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notificationManager(): NotificationManager = getSystemService(NotificationManager::class.java)

    companion object {
        private const val TAG = "JarvisWake"
        private const val ACTION_STOP = "com.jarvis.app.wake.STOP"
        private const val STATUS_CHANNEL = "jarvis_wake_status"
        private const val ALERT_CHANNEL = "jarvis_wake_alert"
        private const val STATUS_NOTIFICATION_ID = 41
        private const val ALERT_NOTIFICATION_ID = 42
        private const val LISTENING_TEXT = "Listening for “Hey JARVIS”"
        private const val PAUSED_TEXT = "Paused while you talk to JARVIS"

        /** Must be called while the app is visible: Android forbids starting a microphone service from the background. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, WakeWordService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }
}
