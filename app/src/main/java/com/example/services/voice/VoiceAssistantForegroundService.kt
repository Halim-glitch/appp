package com.example.services.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.core.preferences.LocalNovaPreferencesStore
import com.example.core.preferences.LocalStudioSettings
import com.example.data.model.UserPreferences
import com.example.services.ai.AiRequestConfig
import com.example.services.ai.AiStreamEvent
import com.example.services.ai.DeviceControlToolExecutor
import com.example.services.ai.HttpsDirectGeminiApiClient
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.ai.UserApiKeySecureVault
import com.example.services.ai.UserGeminiKeyRepository
import com.example.services.ai.UserKeyGeminiService
import com.example.services.automation.ActionContextTracker
import com.example.services.automation.AndroidUiAutomationBackend
import com.example.services.automation.GenericAppAutomationEngine
import com.example.services.automation.NaturalLanguageAutomationPlanner
import com.example.services.device.DeviceActionExecutor
import com.example.services.device.DeviceActionValidator
import com.example.services.device.DeviceCapabilityManager
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.NovaAccessibilityService
import com.example.services.device.PermissionManager
import com.example.services.device.VoiceCommandParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Persistent Android Foreground Service for Hands-Free Background Wake-Word Detection
 * and Voice Assistant Execution (works cleanly even when the app is minimized).
 *
 * Uses `android:foregroundServiceType="microphone"` with a clean, low-profile ongoing
 * notification that dynamically reflects the user's configured White-Label Brand Name
 * and Assistant Callsign (e.g., "Hey Nova", "Hey Jarvis", "Hey Friday").
 */
class VoiceAssistantForegroundService : Service() {

    private enum class ListenPhase {
        IDLE,
        WAKE_WORD,
        COMMAND_CAPTURE,
        PROCESSING,
        SPEAKING
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var preferencesStore: LocalNovaPreferencesStore
    private lateinit var userKeyRepository: UserGeminiKeyRepository
    private lateinit var deviceControlRepository: DeviceControlRepository
    private lateinit var automationEngine: GenericAppAutomationEngine
    private lateinit var aiOrchestrator: NovaAiOrchestrator
    private lateinit var voiceEngine: NovaVoiceEngine

    private var speechRecognizer: SpeechRecognizer? = null
    private var activeCommandJob: Job? = null
    private var settingsObserverJob: Job? = null

    private var currentSettings: LocalStudioSettings = LocalStudioSettings()
    private var phase: ListenPhase = ListenPhase.IDLE
    private var latestPartial: String = ""
    private var sessionToken: Long = 0L
    private var isPausedForForegroundApp: Boolean = false
    private var isDestroyed: Boolean = false
    private var consecutiveIdleOrErrorCycles: Int = 0
    private var pendingFollowUpWindow: Boolean = false

    private val restartRunnable = Runnable {
        if (!isDestroyed &&
            !isPausedForForegroundApp &&
            VoiceSessionCoordinator.canBackgroundServiceUseMic() &&
            phase != ListenPhase.PROCESSING &&
            phase != ListenPhase.SPEAKING
        ) {
            val nextPhase = if (pendingFollowUpWindow) {
                pendingFollowUpWindow = false
                ListenPhase.COMMAND_CAPTURE
            } else {
                ListenPhase.WAKE_WORD
            }
            startRecognizerCycle(targetPhase = nextPhase)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isDestroyed = false
        createNotificationChannel()

        preferencesStore = LocalNovaPreferencesStore(applicationContext)
        val directClient = HttpsDirectGeminiApiClient()
        userKeyRepository = UserGeminiKeyRepository(
            vault = UserApiKeySecureVault(applicationContext),
            apiClient = directClient
        )
        val permissionManager = PermissionManager(applicationContext)
        val capabilityManager = DeviceCapabilityManager(applicationContext)
        deviceControlRepository = DeviceControlRepository(
            capabilityManager = capabilityManager,
            permissionManager = permissionManager,
            parser = VoiceCommandParser(enableGeminiFallback = false),
            validator = DeviceActionValidator(),
            executor = DeviceActionExecutor(applicationContext, capabilityManager, permissionManager),
            history = null
        )
        automationEngine = GenericAppAutomationEngine(
            backend = AndroidUiAutomationBackend(
                appContext = applicationContext,
                deviceControlRepository = deviceControlRepository
            ),
            contextTracker = ActionContextTracker.GLOBAL
        )
        val toolExecutor = DeviceControlToolExecutor(
            repository = deviceControlRepository,
            appContext = applicationContext,
            automationEngineOverride = automationEngine
        )
        aiOrchestrator = NovaAiOrchestrator(
            context = applicationContext,
            toolExecutor = toolExecutor,
            userKeyRepository = userKeyRepository,
            userKeyService = UserKeyGeminiService(
                keyRepository = userKeyRepository,
                apiClient = directClient,
                toolExecutor = toolExecutor
            )
        )
        voiceEngine = NovaVoiceEngine(applicationContext, userKeyRepository).apply {
            setAudioFocusEventListener { event ->
                when (event) {
                    AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK -> Unit
                    AudioFocusEvent.LOSS_TRANSIENT,
                    AudioFocusEvent.PHONE_CALL_STARTED -> {
                        if (!isDestroyed && (phase == ListenPhase.SPEAKING || phase == ListenPhase.WAKE_WORD || phase == ListenPhase.COMMAND_CAPTURE)) {
                            phase = ListenPhase.IDLE
                            VoiceSessionCoordinator.releaseBackgroundService()
                            if (!isPausedForForegroundApp) {
                                consecutiveIdleOrErrorCycles++
                                scheduleAdaptiveWakeRestart(isNetworkError = false)
                            }
                        }
                    }
                    AudioFocusEvent.LOSS -> {
                        if (!isDestroyed) {
                            phase = ListenPhase.IDLE
                            VoiceSessionCoordinator.releaseBackgroundService()
                            if (!isPausedForForegroundApp) {
                                scheduleWakeRestart(delayMs = 4_000L)
                            }
                        }
                    }
                    AudioFocusEvent.GAIN,
                    AudioFocusEvent.PHONE_CALL_ENDED -> {
                        if (!isDestroyed && !isPausedForForegroundApp && phase == ListenPhase.IDLE) {
                            scheduleWakeRestart(delayMs = 800L)
                        }
                    }
                    AudioFocusEvent.BECOMING_NOISY,
                    AudioFocusEvent.AUDIO_ROUTE_CHANGED -> {
                        if (!isDestroyed && !isPausedForForegroundApp && phase != ListenPhase.PROCESSING) {
                            phase = ListenPhase.IDLE
                            scheduleWakeRestart(delayMs = 700L)
                        }
                    }
                }
            }
        }

        settingsObserverJob = serviceScope.launch {
            preferencesStore.studioSettings.collectLatest { settings ->
                val languageChanged = currentSettings.resolvedPreferredLanguage != settings.resolvedPreferredLanguage
                currentSettings = settings
                if (_isRunning.value) {
                    updateOngoingNotification(currentNotificationSubtitle())
                    if (languageChanged && !isPausedForForegroundApp && phase == ListenPhase.WAKE_WORD) {
                        cancelActiveRecognizer()
                        phase = ListenPhase.IDLE
                        scheduleWakeRestart(delayMs = 250L)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServiceCleanly()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_MIC -> {
                isPausedForForegroundApp = true
                pendingFollowUpWindow = false
                cancelActiveRecognizer()
                VoiceSessionCoordinator.releaseBackgroundService()
                _activeStatus.value = "Paused while Voice screen is active"
                updateOngoingNotification("Paused · In-app voice active")
                return START_STICKY
            }
            ACTION_RESUME_MIC -> {
                isPausedForForegroundApp = false
                consecutiveIdleOrErrorCycles = 0
                if (_isRunning.value && phase != ListenPhase.PROCESSING && phase != ListenPhase.SPEAKING) {
                    scheduleWakeRestart(delayMs = 550L)
                }
                return START_STICKY
            }
            ACTION_LISTEN_NOW -> {
                if (!hasRecordAudioPermission()) {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
                if (!_isRunning.value) {
                    if (!promoteToForeground()) {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    _isRunning.value = true
                }
                isPausedForForegroundApp = false
                playActivationChime()
                startRecognizerCycle(targetPhase = ListenPhase.COMMAND_CAPTURE)
                return START_STICKY
            }
            else -> {
                if (!hasRecordAudioPermission()) {
                    Log.w(TAG, "Cannot start background voice service without RECORD_AUDIO permission")
                    _isRunning.value = false
                    _activeStatus.value = "Microphone permission required"
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!_isRunning.value) {
                    if (!promoteToForeground()) {
                        _isRunning.value = false
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    _isRunning.value = true
                }
                isPausedForForegroundApp = false
                _activeStatus.value = "Listening for \"Hey ${currentSettings.resolvedCallsign}\""
                updateOngoingNotification(currentNotificationSubtitle())
                if (phase == ListenPhase.IDLE) {
                    scheduleWakeRestart(delayMs = 350L)
                }
                return START_STICKY
            }
        }
    }

    private fun promoteToForeground(): Boolean {
        return try {
            val notification = buildNotification(currentNotificationSubtitle())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start microphone foreground service", e)
            false
        }
    }

    private fun startRecognizerCycle(targetPhase: ListenPhase) {
        mainHandler.post {
            if (isDestroyed || isPausedForForegroundApp) return@post
            if (!VoiceSessionCoordinator.claimBackgroundServiceIfAllowed()) {
                _activeStatus.value = "Paused while Voice screen is active"
                return@post
            }
            if (!hasRecordAudioPermission()) {
                stopServiceCleanly()
                return@post
            }
            if (!SpeechRecognizer.isRecognitionAvailable(applicationContext)) {
                _activeStatus.value = "Speech recognition unavailable on device"
                updateOngoingNotification("Speech recognizer unavailable")
                VoiceSessionCoordinator.releaseBackgroundService()
                return@post
            }

            mainHandler.removeCallbacks(restartRunnable)
            voiceEngine.stopSpeaking()
            phase = targetPhase
            latestPartial = ""
            val token = ++sessionToken

            val subtitle = when (targetPhase) {
                ListenPhase.COMMAND_CAPTURE -> "Listening for your command..."
                else -> "Listening for \"Hey ${currentSettings.resolvedCallsign}\""
            }
            _activeStatus.value = subtitle
            updateOngoingNotification(subtitle)

            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
                val recognizer = SpeechRecognizer.createSpeechRecognizer(applicationContext)
                speechRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (token != sessionToken || isDestroyed) return
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (text.isBlank()) return
                        latestPartial = text

                        // Fast wake detection when waiting for wake word and user says ONLY wake word + pause
                        if (phase == ListenPhase.WAKE_WORD) {
                            val detection = WakeWordDetector.detect(text, currentSettings.resolvedCallsign)
                            if (detection.triggered && detection.inlineCommand.isBlank()) {
                                _activeStatus.value = "Wake word heard: ${detection.matchedWakePhrase}"
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (token != sessionToken || isDestroyed) return
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val best = matches.firstOrNull { it.isNotBlank() }?.trim()
                            ?: latestPartial.trim()
                        latestPartial = ""
                        handleRecognizedUtterance(best, targetPhase)
                    }

                    override fun onError(error: Int) {
                        if (token != sessionToken || isDestroyed) return
                        val recovered = latestPartial.trim()
                        latestPartial = ""
                        if (recovered.isNotEmpty() &&
                            (error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        ) {
                            handleRecognizedUtterance(recovered, targetPhase)
                            return
                        }

                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                            stopServiceCleanly()
                            return
                        }
                        if (!isPausedForForegroundApp) {
                            phase = ListenPhase.IDLE
                            VoiceSessionCoordinator.releaseBackgroundService()
                            consecutiveIdleOrErrorCycles++
                            val isNetErr = error == SpeechRecognizer.ERROR_NETWORK ||
                                error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                            scheduleAdaptiveWakeRestart(isNetworkError = isNetErr)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val recognizerLocale = currentSettings.speechRecognizerLocale
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognizerLocale)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, recognizerLocale)
                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1_200L)
                    putExtra(
                        RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                        if (targetPhase == ListenPhase.COMMAND_CAPTURE) 2_400L else 1_600L
                    )
                    putExtra(
                        RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                        if (targetPhase == ListenPhase.COMMAND_CAPTURE) 1_900L else 1_300L
                    )
                }
                recognizer.startListening(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Recognizer cycle failed, retrying shortly", e)
                phase = ListenPhase.IDLE
                scheduleWakeRestart(delayMs = 1_500L)
            }
        }
    }

    private fun handleRecognizedUtterance(transcript: String, activePhase: ListenPhase) {
        if (transcript.isBlank()) {
            phase = ListenPhase.IDLE
            VoiceSessionCoordinator.releaseBackgroundService()
            consecutiveIdleOrErrorCycles++
            scheduleAdaptiveWakeRestart(isNetworkError = false)
            return
        }

        if (activePhase == ListenPhase.WAKE_WORD) {
            val wake = WakeWordDetector.detect(transcript, currentSettings.resolvedCallsign)
            if (!wake.triggered) {
                phase = ListenPhase.IDLE
                VoiceSessionCoordinator.releaseBackgroundService()
                consecutiveIdleOrErrorCycles++
                scheduleAdaptiveWakeRestart(isNetworkError = false)
                return
            }

            consecutiveIdleOrErrorCycles = 0
            playActivationChime()
            if (wake.inlineCommand.isNotBlank()) {
                executeBackgroundCommand(wake.inlineCommand)
            } else {
                // User spoke just "Hey [Callsign]" — capture their follow-up command immediately
                startRecognizerCycle(targetPhase = ListenPhase.COMMAND_CAPTURE)
            }
        } else {
            consecutiveIdleOrErrorCycles = 0
            // Command capture phase — strip optional repeated wake phrase if user repeated it
            val wake = WakeWordDetector.detect(transcript, currentSettings.resolvedCallsign)
            val finalCommand = if (wake.triggered && wake.inlineCommand.isNotBlank()) {
                wake.inlineCommand
            } else {
                transcript
            }
            executeBackgroundCommand(finalCommand)
        }
    }

    private fun executeBackgroundCommand(commandText: String) {
        cancelActiveRecognizer()
        phase = ListenPhase.PROCESSING
        _activeStatus.value = "Processing: \"$commandText\""
        updateOngoingNotification("Thinking…")

        activeCommandJob?.cancel()
        activeCommandJob = serviceScope.launch {
            val settings = currentSettings
            val callsign = settings.resolvedCallsign
            val brandName = settings.resolvedBrandName
            val creatorName = settings.resolvedCreatorName

            // Fast-path: execute safe single-step local commands immediately off Main Thread (<100ms, saves battery & latency)
            val fastLocal = withContext(Dispatchers.IO) {
                runCatching {
                    deviceControlRepository.tryExecuteSafeLocalFastPath(commandText, callsign)
                }.getOrNull()
            }
            if (fastLocal != null) {
                val quickReply = when (fastLocal) {
                    is DeviceExecutionResult.Executed -> listOfNotNull(fastLocal.message, fastLocal.detail).joinToString(" ")
                    is DeviceExecutionResult.PermissionRequired -> fastLocal.rationale
                    is DeviceExecutionResult.NeedsConfirmation -> fastLocal.description
                    is DeviceExecutionResult.Unsupported -> fastLocal.explanation
                    is DeviceExecutionResult.Failed -> fastLocal.message
                }
                speakAndResumeWakeLoop(quickReply.ifBlank { "Done." }, offerFollowUp = true)
                return@launch
            }

            // Multi-step UI automation fast-path (Instagram, YouTube, Settings combos, follow-ups) off Main Thread
            val preferredLang = settings.resolvedPreferredLanguage
            val plannedAutomation = withContext(Dispatchers.IO) {
                runCatching {
                    val liveSnapshot = if (NovaAccessibilityService.isConnected()) {
                        NovaAccessibilityService.captureUiTreeSummary(maxNodes = 120)
                    } else {
                        null
                    }
                    NaturalLanguageAutomationPlanner.plan(
                        rawCommand = commandText,
                        callsign = callsign,
                        contextTracker = ActionContextTracker.GLOBAL,
                        liveSnapshot = liveSnapshot
                    )
                }.getOrNull()
            }
            if (plannedAutomation != null) {
                try {
                    val autoResult = withContext(Dispatchers.IO) {
                        automationEngine.executePlan(
                            plan = plannedAutomation,
                            languageCode = preferredLang,
                            onProgress = { progressHint ->
                                if (progressHint.isNotBlank()) {
                                    _activeStatus.value = progressHint
                                    updateOngoingNotification(progressHint)
                                }
                            }
                        )
                    }
                    speakAndResumeWakeLoop(
                        responseText = autoResult.message.ifBlank { "Done." },
                        offerFollowUp = true
                    )
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Background UI automation error", e)
                    speakAndResumeWakeLoop(
                        responseText = e.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: "Could not complete that screen action right now.",
                        offerFollowUp = true
                    )
                    return@launch
                }
            }

            val config = AiRequestConfig(
                modelId = UserPreferences.DEFAULT_GEMINI_MODEL,
                assistantName = callsign,
                brandName = brandName,
                creatorName = creatorName,
                preferredLanguage = preferredLang,
                responseStyle = "concise",
                customSystemPrompt = settings.effectiveSystemPersonaPrompt(),
                memoryEnabled = false,
                timeoutMs = 20_000L,
                enableDeviceTools = true,
                isVoiceMode = true
            )

            var finalReply = ""
            try {
                aiOrchestrator.streamReply(
                    prompt = commandText,
                    config = config,
                    maxRetries = 1
                ).collect { event ->
                    when (event) {
                        is AiStreamEvent.Chunk -> finalReply = event.accumulatedText
                        is AiStreamEvent.Completed -> finalReply = event.fullText
                    }
                }
            } catch (_: CancellationException) {
                return@launch
            } catch (e: Exception) {
                Log.w(TAG, "Background AI failed, attempting offline device control fallback", e)
                val offlineResult = try {
                    deviceControlRepository.processNaturalLanguageCommand(commandText)
                } catch (_: Exception) {
                    null
                }
                finalReply = when (offlineResult) {
                    is DeviceExecutionResult.Executed -> offlineResult.message
                    is DeviceExecutionResult.PermissionRequired -> offlineResult.rationale
                    is DeviceExecutionResult.NeedsConfirmation -> offlineResult.description
                    is DeviceExecutionResult.Unsupported -> offlineResult.explanation
                    is DeviceExecutionResult.Failed -> offlineResult.message
                    null -> "I'm having trouble connecting right now, please try again in a moment."
                }
            }

            val spokenResponse = finalReply.trim()
                .ifBlank { "Done." }
            speakAndResumeWakeLoop(spokenResponse, offerFollowUp = true)
        }
    }

    private fun speakAndResumeWakeLoop(responseText: String, offerFollowUp: Boolean = false) {
        if (isDestroyed) return
        if (!VoiceSessionCoordinator.canBackgroundServiceUseMic()) {
            phase = ListenPhase.IDLE
            return
        }
        phase = ListenPhase.SPEAKING
        _activeStatus.value = "Speaking response..."
        updateOngoingNotification("${currentSettings.resolvedCallsign} is speaking…")

        val preferredLang = currentSettings.resolvedPreferredLanguage
        val speechProfile = currentSettings.toSpeechProfile(preferredLang)
        voiceEngine.speak(
            text = responseText,
            languagePreference = speechProfile.languagePreference,
            speechRate = speechProfile.effectiveSpeed,
            preferredVoiceName = speechProfile.selectedVoiceId,
            speechPitch = speechProfile.effectivePitch,
            onStart = {
                _activeStatus.value = "Speaking..."
            },
            onComplete = {
                phase = ListenPhase.IDLE
                VoiceSessionCoordinator.releaseBackgroundService()
                if (!isDestroyed && !isPausedForForegroundApp) {
                    // Offer one immediate continuous follow-up window before dropping back to battery-friendly wake-word mode
                    pendingFollowUpWindow = offerFollowUp
                    scheduleWakeRestart(delayMs = if (offerFollowUp) 380L else 600L)
                }
            },
            onError = {
                phase = ListenPhase.IDLE
                VoiceSessionCoordinator.releaseBackgroundService()
                if (!isDestroyed && !isPausedForForegroundApp) {
                    pendingFollowUpWindow = false
                    consecutiveIdleOrErrorCycles++
                    scheduleAdaptiveWakeRestart(isNetworkError = false)
                }
            }
        )
    }

    private fun scheduleAdaptiveWakeRestart(isNetworkError: Boolean) {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isInteractive = try { pm?.isInteractive ?: true } catch (_: Exception) { true }
        val isPowerSave = try { pm?.isPowerSaveMode ?: false } catch (_: Exception) { false }
        val delayMs = VoiceLoopBackoffPolicy.backgroundRestartDelayMs(
            consecutiveIdleOrErrorCycles = consecutiveIdleOrErrorCycles,
            isScreenInteractive = isInteractive,
            isPowerSaveMode = isPowerSave,
            isNetworkError = isNetworkError
        )
        scheduleWakeRestart(delayMs)
    }

    private fun playActivationChime() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 130)
            mainHandler.postDelayed({
                try {
                    tone.release()
                } catch (_: Exception) {
                }
            }, 220L)
        } catch (e: Exception) {
            Log.w(TAG, "Could not play wake chime", e)
        }
    }

    private fun scheduleWakeRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (!isDestroyed && !isPausedForForegroundApp) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun cancelActiveRecognizer() {
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.post {
            sessionToken++
            latestPartial = ""
            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
                speechRecognizer = null
            } catch (e: Exception) {
                Log.w(TAG, "Error cancelling background recognizer", e)
            }
        }
    }

    private fun stopServiceCleanly() {
        _isRunning.value = false
        _activeStatus.value = "Stopped"
        phase = ListenPhase.IDLE
        pendingFollowUpWindow = false
        cancelActiveRecognizer()
        activeCommandJob?.cancel()
        voiceEngine.stopSpeaking()
        VoiceSessionCoordinator.releaseBackgroundService()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun currentNotificationSubtitle(): String {
        val callsign = currentSettings.resolvedCallsign
        return if (isPausedForForegroundApp) {
            "Paused · In-app voice active"
        } else {
            "Hands-free active · Say \"Hey $callsign\""
        }
    }

    private fun updateOngoingNotification(subtitle: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(NOTIFICATION_ID, buildNotification(subtitle))
        } catch (e: Exception) {
            Log.w(TAG, "Could not update foreground notification", e)
        }
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, com.example.ui.navigation.NovaRoutes.VOICE)
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val listenIntent = Intent(this, VoiceAssistantForegroundService::class.java).apply {
            action = ACTION_LISTEN_NOW
        }
        val listenPending = PendingIntent.getService(
            this,
            101,
            listenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, VoiceAssistantForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val brand = currentSettings.resolvedBrandName
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("$brand · Hands-Free Mode")
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(0, "Listen Now", listenPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hands-Free Voice Assistant",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Low-profile indicator while background wake-word detection is active."
                setShowBadge(false)
                setSound(null, null)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isDestroyed = true
        _isRunning.value = false
        _activeStatus.value = "Inactive"
        VoiceSessionCoordinator.releaseBackgroundService()
        mainHandler.removeCallbacksAndMessages(null)
        settingsObserverJob?.cancel()
        activeCommandJob?.cancel()
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Exception) {
        }
        if (::voiceEngine.isInitialized) {
            voiceEngine.release()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VoiceBgService"
        private const val CHANNEL_ID = "nova_hands_free_voice_channel"
        private const val NOTIFICATION_ID = 4109

        const val ACTION_START = "com.example.voice.ACTION_START"
        const val ACTION_STOP = "com.example.voice.ACTION_STOP"
        const val ACTION_LISTEN_NOW = "com.example.voice.ACTION_LISTEN_NOW"
        const val ACTION_PAUSE_MIC = "com.example.voice.ACTION_PAUSE_MIC"
        const val ACTION_RESUME_MIC = "com.example.voice.ACTION_RESUME_MIC"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _activeStatus = MutableStateFlow("Inactive")
        val activeStatus: StateFlow<String> = _activeStatus.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, VoiceAssistantForegroundService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: Exception) {
                Log.e(TAG, "Unable to start VoiceAssistantForegroundService", e)
            }
        }

        fun stop(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context.applicationContext, VoiceAssistantForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.applicationContext.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to stop VoiceAssistantForegroundService", e)
            }
        }

        fun pauseForForegroundMic(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context.applicationContext, VoiceAssistantForegroundService::class.java).apply {
                action = ACTION_PAUSE_MIC
            }
            try {
                context.applicationContext.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun resumeAfterForegroundMic(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context.applicationContext, VoiceAssistantForegroundService::class.java).apply {
                action = ACTION_RESUME_MIC
            }
            try {
                context.applicationContext.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            return try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
                pm.isIgnoringBatteryOptimizations(context.packageName)
            } catch (_: Exception) {
                false
            }
        }

        fun requestBatteryOptimizationExemption(context: Context): Boolean {
            return try {
                val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(directIntent)
                true
            } catch (_: Exception) {
                try {
                    val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fallback)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
    }
}
