package com.example.ui.voice

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.errors.NovaErrorHandler
import com.example.core.errors.NovaErrorType
import com.example.core.preferences.LocalNovaPreferencesStore
import com.example.core.preferences.LocalStudioSettings
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.UserPreferences
import com.example.data.repository.ChatRepository
import com.example.data.repository.UserRepository
import com.example.services.ai.AiConversationTurn
import com.example.services.ai.AiErrorKind
import com.example.services.ai.AiRequestConfig
import com.example.services.ai.AiServiceException
import com.example.services.ai.AiStreamEvent
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.automation.ActionContextTracker
import com.example.services.automation.CommandRouteOutcome
import com.example.services.automation.CommandRouter
import com.example.services.automation.GenericAppAutomationEngine
import com.example.services.automation.NaturalLanguageAutomationPlanner
import com.example.services.automation.NovaCommandCategory
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.NovaAccessibilityService
import com.example.services.device.PermissionManager
import com.example.services.device.StructuredDeviceCommand
import com.example.services.subscription.FeatureAccessDecision
import com.example.services.subscription.PremiumFeature
import com.example.services.subscription.SubscriptionManager
import com.example.services.voice.AssistantReturnCoordinator
import com.example.services.voice.AudioFocusEvent
import com.example.services.voice.NovaVoiceEngine
import com.example.services.voice.VoiceLoopBackoffPolicy
import com.example.services.voice.VoiceLoopState
import com.example.services.voice.VoiceSessionCoordinator
import com.example.services.voice.VoiceSessionManager
import com.example.ui.tools.SettingsActionPrompt
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.example.services.rtdb.NovaAccessGateResult
import com.example.services.rtdb.NovaAccountSessionManager
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VoiceViewModel(
    private val userRepository: UserRepository,
    private val chatRepository: ChatRepository,
    private val aiOrchestrator: NovaAiOrchestrator,
    private val voiceEngine: NovaVoiceEngine,
    private val deviceControlRepository: DeviceControlRepository,
    private val currentUserId: String,
    private val subscriptionManager: SubscriptionManager? = null,
    private val localStudioStore: LocalNovaPreferencesStore? = null,
    private val automationEngine: GenericAppAutomationEngine? = null,
    private val accountSessionManager: NovaAccountSessionManager? = null
) : ViewModel() {

    private var lastSyncedLocalLanguage: String? = null

    val studioSettingsState: StateFlow<LocalStudioSettings> =
        (localStudioStore?.studioSettings ?: flowOf(LocalStudioSettings()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = LocalStudioSettings()
            )

    private val _orbState = MutableStateFlow(OrbState.IDLE)
    val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript.asStateFlow()

    private val _assistantReply = MutableStateFlow("")
    val assistantReply: StateFlow<String> = _assistantReply.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError: StateFlow<String?> = _actionError.asStateFlow()

    private val _pendingDeviceConfirmation =
        MutableStateFlow<DeviceExecutionResult.NeedsConfirmation?>(null)
    val pendingDeviceConfirmation: StateFlow<DeviceExecutionResult.NeedsConfirmation?> =
        _pendingDeviceConfirmation.asStateFlow()

    private val _suggestedSettingsAction = MutableStateFlow<SettingsActionPrompt?>(null)
    val suggestedSettingsAction: StateFlow<SettingsActionPrompt?> =
        _suggestedSettingsAction.asStateFlow()

    private val _upgradePromptReason = MutableStateFlow<String?>(null)
    val upgradePromptReason: StateFlow<String?> = _upgradePromptReason.asStateFlow()

    /** Continuous Live Voice Mode: automatically resumes listening after speaking each reply. */
    private val _isLiveConversationMode = MutableStateFlow(true)
    val isLiveConversationMode: StateFlow<Boolean> = _isLiveConversationMode.asStateFlow()

    /** Instant speaker mute/unmute override synced with user's voiceEnabled preference. */
    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    val isRecognitionAvailable: StateFlow<Boolean> = voiceEngine.isRecognitionAvailable
    val rmsLevel: StateFlow<Float> = voiceEngine.rmsLevel

    private val sessionManager = VoiceSessionManager(viewModelScope)

    val voiceLoopState: StateFlow<VoiceLoopState> = sessionManager.loopState
    val transientStatusNotice: StateFlow<String?> = sessionManager.transientStatusNotice

    private var voiceSessionId: String? = null
    private val recentVoiceTurns = mutableListOf<AiConversationTurn>()
    private var activeAiJob: Job? = null
    private var autoResumeJob: Job? = null
    private var activeTurnToken: Long = 0L
    private var isLiveSessionActive: Boolean = false
    private var wasLiveActiveBeforeBackground: Boolean = false
    private var isScreenInForeground: Boolean = false
    private var hasAutoStartedForCurrentEntry: Boolean = false
    private var pausedByAudioInterruption: Boolean = false
    private var consecutiveSilenceCount: Int = 0
    private var consecutiveErrorCount: Int = 0

    init {
        voiceEngine.setAudioFocusEventListener { event ->
            handleAudioFocusEvent(event)
        }
        voiceEngine.setAudioInterruptionListener(
            onInterrupted = { _ ->
                handleAudioFocusEvent(AudioFocusEvent.LOSS_TRANSIENT)
            },
            onRestored = {
                handleAudioFocusEvent(AudioFocusEvent.GAIN)
            }
        )
    }

    private fun handleAudioFocusEvent(event: AudioFocusEvent) {
        val transition = sessionManager.handleAudioFocusEvent(
            event = event,
            onStopHardware = {
                autoResumeJob?.cancel()
                autoResumeJob = null
                voiceEngine.cancelListening()
                voiceEngine.stopSpeaking()
            },
            onStopSpeakingOnly = {
                voiceEngine.stopSpeaking()
            },
            onResumeListening = {
                if (isScreenInForeground && isLiveSessionActive && _isLiveConversationMode.value) {
                    pausedByAudioInterruption = false
                    startListening(fromAutoResume = true)
                }
            }
        )
        when (transition.newState) {
            VoiceLoopState.WAITING_FOR_AUDIO_FOCUS -> {
                pausedByAudioInterruption = true
                // Transient interruption: show subtle status notice, NEVER a permanent red error banner!
                _actionError.value = null
                _orbState.value = OrbState.IDLE
            }
            VoiceLoopState.RESUMING -> {
                pausedByAudioInterruption = false
                _actionError.value = null
                _orbState.value = OrbState.IDLE
            }
            VoiceLoopState.IDLE -> {
                if (event == AudioFocusEvent.LOSS || event == AudioFocusEvent.BECOMING_NOISY) {
                    isLiveSessionActive = false
                    pausedByAudioInterruption = false
                    _actionError.value = null
                    _orbState.value = OrbState.IDLE
                }
            }
            else -> Unit
        }
    }

    /**
     * Called when VoiceScreen becomes active & resumed in the foreground.
     * Claims foreground mic ownership, clears auto-return flags, and seamlessly starts or resumes
     * continuous conversation without forcing the user to tap the mic repeatedly.
     */
    fun onVoiceScreenResumed() {
        isScreenInForeground = true
        sessionManager.onScreenResumed()
        consecutiveErrorCount = 0
        consecutiveSilenceCount = 0

        val canListen = voiceEngine.hasRecordAudioPermission() && voiceEngine.isRecognitionAvailable.value
        val shouldAutoResume = when {
            !canListen -> false
            !_isLiveConversationMode.value -> false
            _pendingDeviceConfirmation.value != null -> false
            voiceEngine.isPhoneCallActive() -> false
            _orbState.value == OrbState.LISTENING ||
                _orbState.value == OrbState.THINKING ||
                _orbState.value == OrbState.SPEAKING ||
                _orbState.value == OrbState.EXECUTING -> false
            wasLiveActiveBeforeBackground || pausedByAudioInterruption -> true
            !hasAutoStartedForCurrentEntry && _orbState.value == OrbState.IDLE -> true
            else -> false
        }

        wasLiveActiveBeforeBackground = false
        pausedByAudioInterruption = false
        if (shouldAutoResume) {
            hasAutoStartedForCurrentEntry = true
            isLiveSessionActive = true
            _actionError.value = null
            scheduleLiveResumeListening(delayMs = 340L)
        }
    }

    /**
     * Called when VoiceScreen pauses/stops (user switched apps, opened Settings, or navigated away).
     * Releases the foreground mic cleanly without losing conversation history or session state,
     * and marks auto-return when leaving the app from an active voice session.
     */
    fun onVoiceScreenBackgrounded(leavingApp: Boolean) {
        val wasActiveNow = isLiveSessionActive ||
            _orbState.value == OrbState.LISTENING ||
            _orbState.value == OrbState.SPEAKING ||
            _orbState.value == OrbState.THINKING ||
            _orbState.value == OrbState.EXECUTING
        isScreenInForeground = false
        hasAutoStartedForCurrentEntry = false
        autoResumeJob?.cancel()
        autoResumeJob = null

        if (wasActiveNow && _isLiveConversationMode.value) {
            wasLiveActiveBeforeBackground = true
        }

        sessionManager.onScreenBackgrounded(
            leavingApp = leavingApp,
            hasConversationContext = wasActiveNow || recentVoiceTurns.isNotEmpty() || _transcript.value.isNotBlank(),
            onStopHardware = {
                activeTurnToken++
                voiceEngine.cancelListening()
            }
        )
        if (_orbState.value == OrbState.LISTENING) {
            _orbState.value = OrbState.IDLE
        }
    }

    val preferencesState: StateFlow<UiState<UserPreferences>> = userRepository
        .observeUserPreferences(currentUserId)
        .map<UserPreferences?, UiState<UserPreferences>> { prefs ->
            val resolved = prefs ?: UserPreferences(userId = currentUserId)
            _isSpeakerMuted.value = !resolved.voiceEnabled
            val normalizedLang = LocalStudioSettings.normalizePreferredLanguage(resolved.preferredLanguage)
            if (normalizedLang != lastSyncedLocalLanguage) {
                lastSyncedLocalLanguage = normalizedLang
                localStudioStore?.let { store ->
                    viewModelScope.launch {
                        runCatching { store.setPreferredLanguage(normalizedLang) }
                    }
                }
            }
            UiState.Success(resolved)
        }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing voice preferences", rootError)
            emit(UiState.Error(rootError.localizedMessage ?: "Failed to load voice preferences."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    private fun currentPrefs(): UserPreferences =
        (preferencesState.value as? UiState.Success)?.data ?: UserPreferences(userId = currentUserId)

    private fun isAudioOutputAllowed(prefs: UserPreferences): Boolean =
        !_isSpeakerMuted.value && prefs.voiceEnabled

    fun canPromptMicrophoneAgain(): Boolean =
        deviceControlRepository.permissionManager.canPromptRuntimeAgain(PermissionManager.KEY_MICROPHONE)

    fun onMicPermissionResult(granted: Boolean) {
        deviceControlRepository.permissionManager.recordPermissionResult(
            PermissionManager.KEY_MICROPHONE,
            granted
        )
        if (granted) {
            startListening()
        } else {
            isLiveSessionActive = false
            _orbState.value = OrbState.ERROR
            _actionError.value =
                "Microphone permission denied. Enable it in App Settings or use the quick prompt box below."
            _suggestedSettingsAction.value = SettingsActionPrompt(
                target = "app_details",
                label = "Open App Settings",
                detail = "Grant Microphone access for hands-free voice commands."
            )
        }
    }

    fun onMicAlreadyDeniedUseSettings() {
        isLiveSessionActive = false
        _orbState.value = OrbState.ERROR
        _actionError.value =
            "Microphone access was previously declined. Open App Settings to enable it, or type a command below."
        _suggestedSettingsAction.value = SettingsActionPrompt(
            target = "app_details",
            label = "Open App Settings",
            detail = "Enable Microphone permission for your assistant."
        )
    }

    fun clearError() {
        _actionError.value = null
        _suggestedSettingsAction.value = null
        _upgradePromptReason.value = null
        if (_orbState.value == OrbState.ERROR) {
            _orbState.value = OrbState.IDLE
        }
    }

    fun toggleLiveConversationMode(enabled: Boolean) {
        _isLiveConversationMode.value = enabled
        if (!enabled) {
            isLiveSessionActive = false
            autoResumeJob?.cancel()
            autoResumeJob = null
        }
    }

    fun toggleSpeakerMute() {
        val nextMuted = !_isSpeakerMuted.value
        _isSpeakerMuted.value = nextMuted
        if (nextMuted) {
            voiceEngine.stopSpeaking()
            if (_orbState.value == OrbState.SPEAKING) {
                _orbState.value = OrbState.IDLE
            }
        }
        viewModelScope.launch {
            userRepository.updatePreferences(voiceEnabled = !nextMuted)
        }
    }

    fun replayLastResponse() {
        val reply = _assistantReply.value.trim()
        if (reply.isEmpty()) return
        autoResumeJob?.cancel()
        autoResumeJob = null
        if (_orbState.value == OrbState.SPEAKING) {
            voiceEngine.stopSpeaking()
            _orbState.value = OrbState.IDLE
            return
        }
        val prefs = currentPrefs()
        val speechProfile = studioSettingsState.value.toSpeechProfile(prefs.preferredLanguage)
        _orbState.value = OrbState.SPEAKING
        voiceEngine.speak(
            text = reply,
            languagePreference = prefs.preferredLanguage,
            speechRate = speechProfile.effectiveSpeed,
            preferredVoiceName = speechProfile.selectedVoiceId,
            speechPitch = speechProfile.effectivePitch,
            allowDuplicate = true,
            onStart = { _orbState.value = OrbState.SPEAKING },
            onComplete = {
                if (_orbState.value == OrbState.SPEAKING) {
                    _orbState.value = OrbState.IDLE
                    if (isLiveSessionActive && _isLiveConversationMode.value && isScreenInForeground) {
                        scheduleLiveResumeListening(delayMs = VoiceLoopBackoffPolicy.foregroundPostSpeakDelayMs(audioPlayed = true))
                    }
                }
            },
            onError = { err ->
                _orbState.value = OrbState.IDLE
                _actionError.value = err
            }
        )
    }

    fun startListening(fromAutoResume: Boolean = false) {
        autoResumeJob?.cancel()
        autoResumeJob = null
        activeAiJob?.cancel()
        activeAiJob = null
        voiceEngine.stopSpeaking()

        if (!fromAutoResume) {
            consecutiveSilenceCount = 0
            consecutiveErrorCount = 0
            pausedByAudioInterruption = false
            isLiveSessionActive = _isLiveConversationMode.value
        }

        val turnToken = ++activeTurnToken
        _actionError.value = null
        _suggestedSettingsAction.value = null
        _pendingDeviceConfirmation.value = null

        if (!voiceEngine.isRecognitionAvailable.value) {
            isLiveSessionActive = false
            _orbState.value = OrbState.ERROR
            _actionError.value =
                "Voice recognition is unavailable on this device. You can still type your command below."
            return
        }

        if (!voiceEngine.hasRecordAudioPermission()) {
            isLiveSessionActive = false
            _orbState.value = OrbState.ERROR
            _actionError.value =
                "Microphone permission is required for voice input. Grant Microphone access or type below."
            return
        }

        sessionManager.beginListening(continuousMode = isLiveSessionActive)

        if (!fromAutoResume) {
            _transcript.value = ""
        }
        _orbState.value = OrbState.LISTENING

        val prefs = currentPrefs()
        voiceEngine.startListening(
            languagePreference = prefs.preferredLanguage,
            onPartialResult = { partial ->
                if (turnToken == activeTurnToken) {
                    _transcript.value = partial
                }
            },
            onFinalResult = { finalText ->
                if (turnToken != activeTurnToken) return@startListening
                consecutiveSilenceCount = 0
                consecutiveErrorCount = 0
                sessionManager.onSpeechResultCaptured()
                _transcript.value = finalText
                submitVoicePrompt(finalText, preserveLiveSession = true)
            },
            onError = { message ->
                if (turnToken != activeTurnToken) return@startListening
                isLiveSessionActive = false
                consecutiveErrorCount = 0
                sessionManager.onFatalError()
                val mapped = NovaErrorHandler.fromType(NovaErrorType.SPEECH_RECOGNITION_FAILURE, message)
                _orbState.value = OrbState.ERROR
                _actionError.value = mapped.userMessage
            },
            onRecoverableError = { message ->
                if (turnToken != activeTurnToken) return@startListening
                val transition = sessionManager.onRecoverableError(
                    canRetry = isScreenInForeground && isLiveSessionActive && _isLiveConversationMode.value,
                    onResumeListening = { startListening(fromAutoResume = true) }
                )
                if (transition.newState == VoiceLoopState.RESUMING) {
                    consecutiveErrorCount++
                    _orbState.value = OrbState.IDLE
                    _actionError.value = null
                } else {
                    isLiveSessionActive = false
                    consecutiveErrorCount = 0
                    val mapped = NovaErrorHandler.fromType(NovaErrorType.SPEECH_RECOGNITION_FAILURE, message)
                    _orbState.value = OrbState.ERROR
                    _actionError.value = mapped.userMessage
                }
            },
            onNoSpeech = { _ ->
                if (turnToken != activeTurnToken) return@startListening
                // In Continuous Live Mode, seamlessly re-arm listening with battery-aware backoff
                if (isScreenInForeground &&
                    isLiveSessionActive &&
                    _isLiveConversationMode.value &&
                    consecutiveSilenceCount < VoiceLoopBackoffPolicy.MAX_FOREGROUND_SILENCE_RETRIES
                ) {
                    val delayMs = VoiceLoopBackoffPolicy.foregroundSilenceRetryDelayMs(consecutiveSilenceCount)
                    consecutiveSilenceCount++
                    sessionManager.stopAll(disableContinuous = false)
                    _orbState.value = OrbState.IDLE
                    scheduleLiveResumeListening(delayMs = delayMs)
                } else {
                    isLiveSessionActive = false
                    consecutiveSilenceCount = 0
                    sessionManager.stopAll(disableContinuous = true)
                    _orbState.value = OrbState.IDLE
                }
            }
        )
    }

    fun stopListening() {
        isLiveSessionActive = false
        wasLiveActiveBeforeBackground = false
        consecutiveSilenceCount = 0
        consecutiveErrorCount = 0
        autoResumeJob?.cancel()
        autoResumeJob = null
        activeTurnToken++
        sessionManager.stopAll(disableContinuous = true) {
            voiceEngine.cancelListening()
        }
        if (_orbState.value == OrbState.LISTENING) {
            _orbState.value = OrbState.IDLE
        }
    }

    fun stopSpeaking() {
        isLiveSessionActive = false
        wasLiveActiveBeforeBackground = false
        consecutiveSilenceCount = 0
        consecutiveErrorCount = 0
        autoResumeJob?.cancel()
        autoResumeJob = null
        activeTurnToken++
        activeAiJob?.cancel()
        activeAiJob = null
        sessionManager.stopAll(disableContinuous = true) {
            voiceEngine.stopSpeaking()
        }
        _orbState.value = OrbState.IDLE
    }

    fun interruptAssistantAndListen() {
        autoResumeJob?.cancel()
        autoResumeJob = null
        activeAiJob?.cancel()
        activeAiJob = null
        voiceEngine.stopSpeaking()
        startListening(fromAutoResume = false)
    }

    private fun scheduleLiveResumeListening(delayMs: Long = VoiceLoopBackoffPolicy.foregroundPostSpeakDelayMs(audioPlayed = true)) {
        if (!isScreenInForeground || !isLiveSessionActive || !_isLiveConversationMode.value) return
        if (!voiceEngine.hasRecordAudioPermission()) return
        autoResumeJob?.cancel()
        autoResumeJob = viewModelScope.launch {
            delay(delayMs)
            if (isScreenInForeground &&
                isLiveSessionActive &&
                _isLiveConversationMode.value &&
                _orbState.value == OrbState.IDLE &&
                _pendingDeviceConfirmation.value == null
            ) {
                startListening(fromAutoResume = true)
            }
        }
    }

    fun confirmPendingDeviceAction() {
        val pending = _pendingDeviceConfirmation.value ?: return
        _pendingDeviceConfirmation.value = null
        val turnToken = ++activeTurnToken
        activeAiJob = viewModelScope.launch {
            _orbState.value = OrbState.EXECUTING
            val result = deviceControlRepository.processStructuredCommand(
                command = pending.command,
                confirmed = true
            )
            presentDeviceControlResult(
                prompt = pending.command.rawCommand,
                result = result,
                prefs = currentPrefs(),
                turnToken = turnToken
            )
        }
    }

    fun cancelPendingDeviceAction() {
        val pending = _pendingDeviceConfirmation.value ?: return
        _pendingDeviceConfirmation.value = null
        viewModelScope.launch {
            deviceControlRepository.cancelPendingCommand(pending.command)
            _assistantReply.value = "Okay, I cancelled that device action."
            _orbState.value = OrbState.IDLE
        }
    }

    fun openSuggestedSettings() {
        val prompt = _suggestedSettingsAction.value ?: return
        _suggestedSettingsAction.value = null
        val turnToken = ++activeTurnToken
        viewModelScope.launch {
            _orbState.value = OrbState.EXECUTING
            val result = deviceControlRepository.openSettingsFallback(prompt.target, prompt.label)
            presentDeviceControlResult(
                prompt = prompt.label,
                result = result,
                prefs = currentPrefs(),
                turnToken = turnToken
            )
        }
    }

    fun submitVoicePrompt(promptText: String, preserveLiveSession: Boolean = false) {
        val clean = promptText.trim()
        if (clean.isEmpty()) {
            _orbState.value = OrbState.IDLE
            _actionError.value = "Please speak or enter a prompt."
            return
        }

        autoResumeJob?.cancel()
        autoResumeJob = null
        activeAiJob?.cancel()
        voiceEngine.stopSpeaking()

        if (preserveLiveSession) {
            isLiveSessionActive = _isLiveConversationMode.value
        } else if (!isLiveSessionActive) {
            isLiveSessionActive = false
        }

        val turnToken = ++activeTurnToken
        _actionError.value = null
        _suggestedSettingsAction.value = null
        _upgradePromptReason.value = null
        _pendingDeviceConfirmation.value = null
        _transcript.value = clean
        _assistantReply.value = ""
        _orbState.value = OrbState.THINKING

        activeAiJob = viewModelScope.launch {
            val prefs = currentPrefs()
            val studio = studioSettingsState.value

            // Persist user turn asynchronously so Firestore I/O NEVER adds latency to voice response
            viewModelScope.launch {
                val sid = runCatching { ensureVoiceSession(clean) }.getOrNull()
                if (sid != null) {
                    runCatching {
                        chatRepository.sendUserMessage(
                            sessionId = sid,
                            content = clean,
                            currentSessionTitle = "Voice · ${clean.take(36)}",
                            inputSource = ChatMessage.INPUT_VOICE
                        )
                    }
                }
            }

            try {
                // Step 0: Structured 22-category CommandRouter fast-path for Android 15 controls & Accessibility-first screen ops (strictly off Main Thread)
                val routedOutcome = withContext(Dispatchers.Default) {
                    CommandRouter.route(clean, studio.resolvedCallsign)
                }
                if (routedOutcome is CommandRouteOutcome.Rejected) {
                    if (turnToken != activeTurnToken) return@launch
                    val err = NovaErrorHandler.fromType(NovaErrorType.UNSUPPORTED_COMMAND, routedOutcome.reason)
                    _actionError.value = err.userMessage
                    _assistantReply.value = err.userMessage
                    speakIfEnabled(
                        text = err.userMessage,
                        prefs = prefs,
                        idleStateAfter = OrbState.IDLE,
                        turnToken = turnToken,
                        resumeLiveAfter = isLiveSessionActive && _isLiveConversationMode.value
                    )
                    return@launch
                }
                if (routedOutcome is CommandRouteOutcome.Routed) {
                    val directRouterResult = withContext(Dispatchers.IO) {
                        executeDirectRoutedCommandIfHandled(routedOutcome.command)
                    }
                    if (directRouterResult != null) {
                        if (turnToken != activeTurnToken) return@launch
                        presentDeviceControlResult(
                            prompt = clean,
                            result = directRouterResult,
                            prefs = prefs,
                            existingSessionId = voiceSessionId,
                            turnToken = turnToken
                        )
                        return@launch
                    }
                }

                // Fast-path: execute clear, safe, single-step local device actions immediately (<100ms, off Main Thread)
                val fastLocalResult = withContext(Dispatchers.IO) {
                    runCatching {
                        deviceControlRepository.tryExecuteSafeLocalFastPath(
                            input = clean,
                            callsign = studio.resolvedCallsign
                        )
                    }.getOrNull()
                }
                if (fastLocalResult != null) {
                    if (turnToken != activeTurnToken) return@launch
                    presentDeviceControlResult(
                        prompt = clean,
                        result = fastLocalResult,
                        prefs = prefs,
                        existingSessionId = voiceSessionId,
                        turnToken = turnToken
                    )
                    return@launch
                }

                // Multi-step UI automation fast-path (Instagram, YouTube, Settings combos, context follow-ups, safe delete/uninstall)
                val engine = automationEngine
                if (engine != null) {
                    val plannedAutomation = withContext(Dispatchers.IO) {
                        val liveSnapshot = runCatching {
                            if (NovaAccessibilityService.isConnected()) {
                                NovaAccessibilityService.captureUiTreeSummary(maxNodes = 120)
                            } else {
                                null
                            }
                        }.getOrNull()
                        runCatching {
                            NaturalLanguageAutomationPlanner.plan(
                                rawCommand = clean,
                                callsign = studio.resolvedCallsign,
                                contextTracker = ActionContextTracker.GLOBAL,
                                liveSnapshot = liveSnapshot
                            )
                        }.getOrNull()
                    }
                    if (plannedAutomation != null) {
                        _orbState.value = OrbState.EXECUTING
                        val automationResult = withContext(Dispatchers.IO) {
                            engine.executePlan(
                                plan = plannedAutomation,
                                languageCode = prefs.preferredLanguage,
                                onProgress = { progressHint ->
                                    if (turnToken == activeTurnToken && progressHint.isNotBlank()) {
                                        _assistantReply.value = progressHint
                                    }
                                }
                            )
                        }
                        if (turnToken != activeTurnToken) return@launch
                        val spokenReply = automationResult.message.ifBlank { "Done." }
                        if (automationResult.isPermissionBlocked) {
                            _actionError.value = spokenReply
                            _suggestedSettingsAction.value = SettingsActionPrompt(
                                target = "accessibility",
                                label = "Open Accessibility Settings",
                                detail = spokenReply
                            )
                        } else if (!automationResult.success &&
                            !automationResult.requiresConfirmation &&
                            automationResult.clarificationPrompt.isNullOrBlank()
                        ) {
                            _actionError.value = spokenReply
                        }
                        _assistantReply.value = spokenReply
                        recordMemoryTurn(prefs, clean, spokenReply)
                        persistAssistantTurnAsync(clean, spokenReply, prefs.preferredModel)
                        speakIfEnabled(
                            text = spokenReply,
                            prefs = prefs,
                            idleStateAfter = OrbState.IDLE,
                            turnToken = turnToken,
                            resumeLiveAfter = isLiveSessionActive && _isLiveConversationMode.value
                        )
                        return@launch
                    }
                }

                // Check real-time Firebase RTDB account status, expiry, maintenance mode, and quota
                val rtdbGate = accountSessionManager?.checkAccessBeforeAiRequest(currentUserId)
                if (rtdbGate is NovaAccessGateResult.Blocked) {
                    if (rtdbGate.isQuotaExceeded || rtdbGate.isExpired) {
                        _upgradePromptReason.value = rtdbGate.message
                    }
                    isLiveSessionActive = false
                    _orbState.value = OrbState.ERROR
                    _actionError.value = rtdbGate.message
                    _assistantReply.value = rtdbGate.message
                    return@launch
                }

                // Check subscription access
                val voiceAccess = subscriptionManager?.checkFeatureAccess(
                    feature = PremiumFeature.BASIC_AI_CHAT,
                    requestedModelId = prefs.preferredModel,
                    isVoiceRequest = true
                )
                if (voiceAccess != null && voiceAccess !is FeatureAccessDecision.Allowed) {
                    val denialText = when (voiceAccess) {
                        is FeatureAccessDecision.DeniedAuthRequired -> voiceAccess.reason
                        is FeatureAccessDecision.DeniedUpgradeRequired -> {
                            _upgradePromptReason.value = voiceAccess.reason
                            voiceAccess.reason
                        }
                        is FeatureAccessDecision.DeniedExpired -> {
                            _upgradePromptReason.value = voiceAccess.reason
                            voiceAccess.reason
                        }
                        is FeatureAccessDecision.DeniedQuotaExceeded -> {
                            _upgradePromptReason.value = voiceAccess.reason
                            voiceAccess.reason
                        }
                        is FeatureAccessDecision.DeniedFeatureDisabled -> voiceAccess.reason
                        is FeatureAccessDecision.Allowed -> ""
                    }
                    isLiveSessionActive = false
                    _orbState.value = OrbState.ERROR
                    _actionError.value = denialText
                    _assistantReply.value = denialText
                    return@launch
                }

                val config = AiRequestConfig(
                    modelId = prefs.preferredModel,
                    assistantName = studio.resolvedCallsign,
                    brandName = studio.resolvedBrandName,
                    creatorName = studio.resolvedCreatorName,
                    preferredLanguage = prefs.preferredLanguage,
                    responseStyle = prefs.responseStyle,
                    customSystemPrompt = studio.effectiveSystemPersonaPrompt(),
                    memoryEnabled = prefs.memoryEnabled,
                    history = if (prefs.memoryEnabled) recentVoiceTurns.toList() else emptyList(),
                    timeoutMs = VOICE_AI_TIMEOUT_MS,
                    isVoiceMode = true
                )

                var finalReply = ""
                aiOrchestrator.streamReply(prompt = clean, config = config, maxRetries = 1).collect { event ->
                    if (turnToken != activeTurnToken) return@collect
                    when (event) {
                        is AiStreamEvent.Chunk -> {
                            _assistantReply.value = event.accumulatedText
                            finalReply = event.accumulatedText
                        }

                        is AiStreamEvent.Completed -> {
                            finalReply = event.fullText
                            _assistantReply.value = event.fullText
                        }
                    }
                }

                if (turnToken != activeTurnToken) return@launch

                if (finalReply.isNotBlank()) {
                    recordMemoryTurn(prefs, clean, finalReply)
                    persistAssistantTurnAsync(clean, finalReply, prefs.preferredModel)

                    speakIfEnabled(
                        text = finalReply,
                        prefs = prefs,
                        idleStateAfter = OrbState.IDLE,
                        turnToken = turnToken,
                        resumeLiveAfter = isLiveSessionActive && _isLiveConversationMode.value
                    )
                } else {
                    _orbState.value = OrbState.IDLE
                    if (isLiveSessionActive && _isLiveConversationMode.value) {
                        scheduleLiveResumeListening(delayMs = VoiceLoopBackoffPolicy.foregroundPostSpeakDelayMs(audioPlayed = false))
                    }
                }
            } catch (e: CancellationException) {
                if (_orbState.value == OrbState.THINKING) {
                    _orbState.value = OrbState.IDLE
                }
                throw e
            } catch (e: AiServiceException) {
                if (turnToken != activeTurnToken) return@launch
                // Offline or timeout fallback: still execute local device commands when disconnected/slow
                if (e.kind == AiErrorKind.NETWORK_DISCONNECTED || e.kind == AiErrorKind.TIMEOUT) {
                    val offlineResult = runCatching {
                        deviceControlRepository.processNaturalLanguageCommand(
                            input = clean,
                            modelId = prefs.preferredModel
                        )
                    }.getOrNull()
                    if (offlineResult != null) {
                        presentDeviceControlResult(
                            prompt = clean,
                            result = offlineResult,
                            prefs = prefs,
                            existingSessionId = voiceSessionId,
                            turnToken = turnToken
                        )
                        return@launch
                    }
                }
                val errMsg = when (e.kind) {
                    AiErrorKind.TIMEOUT -> "That took too long to reach the server. Please try again."
                    AiErrorKind.NETWORK_DISCONNECTED -> "You appear offline right now. Try again once connected."
                    else -> e.message.ifBlank { "I hit a snag processing that. Please try again." }
                }
                _actionError.value = errMsg
                _assistantReply.value = errMsg
                // Keep continuous loop alive after transient network/timeout hiccups so user never has to tap mic again
                val shouldRecoverLive = isLiveSessionActive &&
                    _isLiveConversationMode.value &&
                    (e.kind == AiErrorKind.TIMEOUT || e.kind == AiErrorKind.NETWORK_DISCONNECTED)
                speakIfEnabled(
                    text = errMsg,
                    prefs = prefs,
                    idleStateAfter = OrbState.IDLE,
                    turnToken = turnToken,
                    resumeLiveAfter = shouldRecoverLive
                )
            } catch (e: Exception) {
                if (turnToken != activeTurnToken) return@launch
                Log.e(TAG, "Voice AI generation error", e)
                val errMsg = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "I could not complete that request right now. Please try again."
                _actionError.value = errMsg
                _assistantReply.value = errMsg
                speakIfEnabled(
                    text = errMsg,
                    prefs = prefs,
                    idleStateAfter = OrbState.IDLE,
                    turnToken = turnToken,
                    resumeLiveAfter = isLiveSessionActive && _isLiveConversationMode.value
                )
            } finally {
                // Guarantee Voice Orb NEVER gets stuck on THINKING or EXECUTING
                if (turnToken == activeTurnToken &&
                    (_orbState.value == OrbState.THINKING || _orbState.value == OrbState.EXECUTING)
                ) {
                    _orbState.value = OrbState.IDLE
                }
            }
        }
    }

    private fun recordMemoryTurn(prefs: UserPreferences, userText: String, assistantText: String) {
        if (!prefs.memoryEnabled) return
        recentVoiceTurns.add(AiConversationTurn("user", userText))
        recentVoiceTurns.add(AiConversationTurn("model", assistantText))
        while (recentVoiceTurns.size > 16) {
            recentVoiceTurns.removeAt(0)
            if (recentVoiceTurns.isNotEmpty()) recentVoiceTurns.removeAt(0)
        }
    }

    private fun persistAssistantTurnAsync(cleanPrompt: String, reply: String, modelId: String) {
        viewModelScope.launch {
            runCatching {
                subscriptionManager?.recordAiInteraction(
                    modelId = modelId,
                    isVoice = true,
                    charCount = cleanPrompt.length + reply.length
                )
            }
            val sid = voiceSessionId ?: runCatching { ensureVoiceSession(cleanPrompt) }.getOrNull()
            if (sid != null) {
                runCatching {
                    chatRepository.saveAssistantMessage(
                        sessionId = sid,
                        content = reply,
                        currentSessionTitle = "Voice · ${cleanPrompt.take(36)}",
                        inputSource = ChatMessage.INPUT_VOICE
                    )
                }
            }
        }
    }

    private suspend fun presentDeviceControlResult(
        prompt: String,
        result: DeviceExecutionResult,
        prefs: UserPreferences,
        existingSessionId: String? = voiceSessionId,
        turnToken: Long = activeTurnToken
    ) {
        val spokenMessage: String
        val postSpeakState: OrbState

        when (result) {
            is DeviceExecutionResult.Executed -> {
                _orbState.value = OrbState.EXECUTING
                spokenMessage = listOfNotNull(result.message, result.detail).joinToString(" ")
                postSpeakState = OrbState.IDLE
            }

            is DeviceExecutionResult.NeedsConfirmation -> {
                _pendingDeviceConfirmation.value = result
                _orbState.value = OrbState.CONFIRMING
                spokenMessage = "${result.description} Please confirm on screen."
                postSpeakState = OrbState.CONFIRMING
            }

            is DeviceExecutionResult.PermissionRequired -> {
                _orbState.value = OrbState.ERROR
                _actionError.value = result.rationale
                result.settingsTarget?.let { target ->
                    _suggestedSettingsAction.value = SettingsActionPrompt(
                        target = target,
                        label = "Open ${result.title}",
                        detail = result.rationale
                    )
                }
                spokenMessage = result.rationale
                postSpeakState = OrbState.IDLE
            }

            is DeviceExecutionResult.Unsupported -> {
                _orbState.value = OrbState.ERROR
                _actionError.value = result.explanation
                result.suggestedSettingsTarget?.let { target ->
                    _suggestedSettingsAction.value = SettingsActionPrompt(
                        target = target,
                        label = "Open ${target.replace('_', ' ').replaceFirstChar { it.uppercase() }} Settings",
                        detail = result.explanation
                    )
                }
                spokenMessage = result.explanation
                postSpeakState = OrbState.IDLE
            }

            is DeviceExecutionResult.Failed -> {
                _orbState.value = OrbState.ERROR
                _actionError.value = result.message
                result.suggestedSettingsTarget?.let { target ->
                    _suggestedSettingsAction.value = SettingsActionPrompt(
                        target = target,
                        label = "Open Settings",
                        detail = result.message
                    )
                }
                spokenMessage = result.message
                postSpeakState = OrbState.IDLE
            }
        }

        _assistantReply.value = spokenMessage
        if (spokenMessage.isNotBlank()) {
            recordMemoryTurn(prefs, prompt, spokenMessage)
            persistAssistantTurnAsync(prompt, spokenMessage, prefs.preferredModel)
        }
        speakIfEnabled(
            text = spokenMessage,
            prefs = prefs,
            idleStateAfter = postSpeakState,
            turnToken = turnToken,
            resumeLiveAfter = isLiveSessionActive && _isLiveConversationMode.value && postSpeakState == OrbState.IDLE
        )
    }

    private fun speakIfEnabled(
        text: String,
        prefs: UserPreferences,
        idleStateAfter: OrbState,
        turnToken: Long,
        resumeLiveAfter: Boolean
    ) {
        if (turnToken != activeTurnToken) return
        if (isAudioOutputAllowed(prefs) && text.isNotBlank()) {
            sessionManager.onTtsStarted()
            _orbState.value = OrbState.SPEAKING
            val speechProfile = studioSettingsState.value.toSpeechProfile(prefs.preferredLanguage)
            voiceEngine.speak(
                text = text,
                languagePreference = prefs.preferredLanguage,
                speechRate = speechProfile.effectiveSpeed,
                preferredVoiceName = speechProfile.selectedVoiceId,
                speechPitch = speechProfile.effectivePitch,
                onStart = {
                    if (turnToken == activeTurnToken) {
                        sessionManager.onTtsStarted()
                        _orbState.value = OrbState.SPEAKING
                    }
                },
                onComplete = {
                    if (turnToken != activeTurnToken) return@speak
                    _orbState.value = idleStateAfter
                    sessionManager.onTtsCompleted(
                        shouldAutoResume = resumeLiveAfter && idleStateAfter == OrbState.IDLE,
                        audioPlayed = true,
                        onResumeListening = {
                            if (isScreenInForeground &&
                                isLiveSessionActive &&
                                _isLiveConversationMode.value &&
                                _pendingDeviceConfirmation.value == null
                            ) {
                                startListening(fromAutoResume = true)
                            }
                        }
                    )
                },
                onError = { err ->
                    if (turnToken != activeTurnToken) return@speak
                    _orbState.value = idleStateAfter
                    val mapped = NovaErrorHandler.fromType(NovaErrorType.TTS_FAILURE, err)
                    if (!mapped.isTransientStatusOnly) {
                        _actionError.value = mapped.userMessage
                    }
                    sessionManager.onTtsCompleted(
                        shouldAutoResume = resumeLiveAfter && idleStateAfter == OrbState.IDLE,
                        audioPlayed = false,
                        onResumeListening = { startListening(fromAutoResume = true) }
                    )
                }
            )
        } else {
            _orbState.value = idleStateAfter
            sessionManager.onTtsCompleted(
                shouldAutoResume = resumeLiveAfter && idleStateAfter == OrbState.IDLE,
                audioPlayed = false,
                onResumeListening = { startListening(fromAutoResume = true) }
            )
        }
    }

    private suspend fun executeDirectRoutedCommandIfHandled(
        routed: com.example.services.automation.RoutedCommand
    ): DeviceExecutionResult? {
        return when (routed.category) {
            NovaCommandCategory.DO_NOT_DISTURB -> {
                deviceControlRepository.processStructuredCommand(
                    StructuredDeviceCommand(
                        rawCommand = routed.rawUtterance,
                        action = DeviceActionType.SET_DO_NOT_DISTURB,
                        target = routed.target
                    ),
                    confirmed = true
                )
            }
            NovaCommandCategory.SET_ALARM -> {
                deviceControlRepository.processStructuredCommand(
                    StructuredDeviceCommand(
                        rawCommand = routed.rawUtterance,
                        action = DeviceActionType.SET_ALARM,
                        target = routed.target,
                        value = routed.intValue,
                        secondaryText = routed.secondIntValue?.toString()
                    ),
                    confirmed = true
                )
            }
            NovaCommandCategory.OPEN_RECENTS -> {
                if (!NovaAccessibilityService.isConnected()) {
                    DeviceExecutionResult.PermissionRequired(
                        permissionId = PermissionManager.KEY_ACCESSIBILITY,
                        title = "Accessibility Service Required",
                        rationale = "Enable Nova Accessibility Service in Tools → Permissions to open Recent Apps.",
                        settingsTarget = "accessibility"
                    )
                } else if (NovaAccessibilityService.openRecents()) {
                    DeviceExecutionResult.Executed(DeviceActionType.OPEN_APP, "Opened Recent Apps.")
                } else {
                    DeviceExecutionResult.Failed("Could not open Recent Apps on this screen.")
                }
            }
            NovaCommandCategory.CLICK_RESOURCE_ID -> {
                val res = NovaAccessibilityService.clickByResourceId(routed.target)
                if (res.success) {
                    DeviceExecutionResult.Executed(DeviceActionType.OPEN_APP, res.message)
                } else if (res.status == com.example.services.device.ToolExecutionStatus.PERMISSION_REQUIRED) {
                    DeviceExecutionResult.PermissionRequired(
                        permissionId = PermissionManager.KEY_ACCESSIBILITY,
                        title = "Accessibility Service Required",
                        rationale = res.message,
                        settingsTarget = "accessibility"
                    )
                } else {
                    DeviceExecutionResult.Failed(res.message)
                }
            }
            NovaCommandCategory.READ_SCREEN -> {
                // Accessibility-first screen reading (fast, zero screenshot upload for plain text reading)
                val snap = NovaAccessibilityService.captureUiTreeSummary(maxNodes = 160)
                if (snap == null) {
                    DeviceExecutionResult.PermissionRequired(
                        permissionId = PermissionManager.KEY_ACCESSIBILITY,
                        title = "Accessibility Service Required",
                        rationale = "Enable Nova Accessibility Service in Tools → Permissions so I can read what is on your screen.",
                        settingsTarget = "accessibility"
                    )
                } else if (snap.isSensitiveScreen) {
                    DeviceExecutionResult.Unsupported(
                        explanation = "This looks like a protected or sensitive screen, so I will not read private details aloud."
                    )
                } else {
                    val summary = snap.visibleTexts.take(8).joinToString(". ").trim()
                    val msg = if (summary.isNotBlank()) {
                        "On your screen right now: $summary"
                    } else {
                        "Your screen is currently open on ${snap.foregroundPackage.ifBlank { "an app" }}, with no readable text blocks."
                    }
                    DeviceExecutionResult.Executed(DeviceActionType.GET_DEVICE_INFO, msg)
                }
            }
            else -> null
        }
    }

    private suspend fun ensureVoiceSession(cleanPrompt: String): String? {
        return voiceSessionId ?: chatRepository.createSession(
            title = "Voice · ${cleanPrompt.take(36)}",
            mode = ChatSession.MODE_VOICE
        ).getOrNull()?.also { voiceSessionId = it }
    }

    fun setLanguage(languageCode: String) {
        val normalized = LocalStudioSettings.normalizePreferredLanguage(languageCode)
        lastSyncedLocalLanguage = normalized
        viewModelScope.launch {
            _actionError.value = null
            runCatching { localStudioStore?.setPreferredLanguage(normalized) }
            userRepository.updatePreferences(preferredLanguage = normalized)
                .onFailure { _actionError.value = it.localizedMessage ?: "Could not save language." }
        }
    }

    fun toggleVoiceEnabled(enabled: Boolean) {
        _isSpeakerMuted.value = !enabled
        if (!enabled) voiceEngine.stopSpeaking()
        viewModelScope.launch {
            _actionError.value = null
            userRepository.updatePreferences(voiceEnabled = enabled)
                .onFailure { _actionError.value = it.localizedMessage ?: "Could not update preference." }
        }
    }

    fun toggleAmbientEffects(enabled: Boolean) {
        viewModelScope.launch {
            _actionError.value = null
            userRepository.updatePreferences(ambientOrbEffects = enabled)
                .onFailure { _actionError.value = it.localizedMessage ?: "Could not update preference." }
        }
    }

    override fun onCleared() {
        super.onCleared()
        isScreenInForeground = false
        isLiveSessionActive = false
        wasLiveActiveBeforeBackground = false
        autoResumeJob?.cancel()
        activeAiJob?.cancel()
        voiceEngine.setAudioFocusEventListener(null)
        voiceEngine.setAudioInterruptionListener(null, null)
        sessionManager.release {
            voiceEngine.cancelListening()
            voiceEngine.stopSpeaking()
        }
    }

    private companion object {
        const val TAG = "VoiceViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
        const val VOICE_AI_TIMEOUT_MS = 20_000L
    }
}
