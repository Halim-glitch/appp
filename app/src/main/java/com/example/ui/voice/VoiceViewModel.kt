package com.example.ui.voice

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.PermissionManager
import com.example.services.subscription.FeatureAccessDecision
import com.example.services.subscription.PremiumFeature
import com.example.services.subscription.SubscriptionManager
import com.example.services.voice.NovaVoiceEngine
import com.example.ui.tools.SettingsActionPrompt
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VoiceViewModel(
    private val userRepository: UserRepository,
    private val chatRepository: ChatRepository,
    private val aiOrchestrator: NovaAiOrchestrator,
    private val voiceEngine: NovaVoiceEngine,
    private val deviceControlRepository: DeviceControlRepository,
    private val currentUserId: String,
    private val subscriptionManager: SubscriptionManager? = null,
    localStudioStore: LocalNovaPreferencesStore? = null
) : ViewModel() {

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

    private var voiceSessionId: String? = null
    private val recentVoiceTurns = mutableListOf<AiConversationTurn>()
    private var activeAiJob: Job? = null
    private var autoResumeJob: Job? = null
    private var activeTurnToken: Long = 0L
    private var isLiveSessionActive: Boolean = false
    private var consecutiveSilenceCount: Int = 0

    val preferencesState: StateFlow<UiState<UserPreferences>> = userRepository
        .observeUserPreferences(currentUserId)
        .map<UserPreferences?, UiState<UserPreferences>> { prefs ->
            val resolved = prefs ?: UserPreferences(userId = currentUserId)
            _isSpeakerMuted.value = !resolved.voiceEnabled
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
            onStart = { _orbState.value = OrbState.SPEAKING },
            onComplete = {
                if (_orbState.value == OrbState.SPEAKING) {
                    _orbState.value = OrbState.IDLE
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
                _transcript.value = finalText
                submitVoicePrompt(finalText, preserveLiveSession = true)
            },
            onError = { message ->
                if (turnToken != activeTurnToken) return@startListening
                isLiveSessionActive = false
                _orbState.value = OrbState.ERROR
                _actionError.value = message
            },
            onNoSpeech = { _ ->
                if (turnToken != activeTurnToken) return@startListening
                // In Continuous Live Mode, seamlessly re-arm listening for brief pauses (up to 4 windows)
                if (isLiveSessionActive && _isLiveConversationMode.value && consecutiveSilenceCount < MAX_AUTO_SILENCE_RETRIES) {
                    consecutiveSilenceCount++
                    _orbState.value = OrbState.IDLE
                    scheduleLiveResumeListening(delayMs = 550L)
                } else {
                    isLiveSessionActive = false
                    consecutiveSilenceCount = 0
                    _orbState.value = OrbState.IDLE
                }
            }
        )
    }

    fun stopListening() {
        isLiveSessionActive = false
        consecutiveSilenceCount = 0
        autoResumeJob?.cancel()
        autoResumeJob = null
        activeTurnToken++
        voiceEngine.cancelListening()
        if (_orbState.value == OrbState.LISTENING) {
            _orbState.value = OrbState.IDLE
        }
    }

    fun stopSpeaking() {
        isLiveSessionActive = false
        consecutiveSilenceCount = 0
        autoResumeJob?.cancel()
        autoResumeJob = null
        activeTurnToken++
        activeAiJob?.cancel()
        activeAiJob = null
        voiceEngine.stopSpeaking()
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

    private fun scheduleLiveResumeListening(delayMs: Long = 450L) {
        if (!isLiveSessionActive || !_isLiveConversationMode.value) return
        if (!voiceEngine.hasRecordAudioPermission()) return
        autoResumeJob?.cancel()
        autoResumeJob = viewModelScope.launch {
            delay(delayMs)
            if (isLiveSessionActive &&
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

        if (!preserveLiveSession) {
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
            try {
                // Save user message to Firestore (non-blocking failure tolerance so offline/slow DB never blocks voice)
                val sessionId = runCatching { ensureVoiceSession(clean) }.getOrNull()
                if (sessionId != null) {
                    runCatching {
                        chatRepository.sendUserMessage(
                            sessionId = sessionId,
                            content = clean,
                            currentSessionTitle = "Voice · ${clean.take(36)}",
                            inputSource = ChatMessage.INPUT_VOICE
                        )
                    }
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

                val studio = studioSettingsState.value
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
                    timeoutMs = 60_000L,
                    isVoiceMode = true
                )

                var finalReply = ""
                aiOrchestrator.streamReply(prompt = clean, config = config).collect { event ->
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
                    runCatching {
                        subscriptionManager?.recordAiInteraction(
                            modelId = prefs.preferredModel,
                            isVoice = true,
                            charCount = clean.length + finalReply.length
                        )
                    }
                    if (prefs.memoryEnabled) {
                        recentVoiceTurns.add(AiConversationTurn("user", clean))
                        recentVoiceTurns.add(AiConversationTurn("model", finalReply))
                        if (recentVoiceTurns.size > 16) {
                            recentVoiceTurns.removeAt(0)
                            recentVoiceTurns.removeAt(0)
                        }
                    }

                    if (sessionId != null) {
                        runCatching {
                            chatRepository.saveAssistantMessage(
                                sessionId = sessionId,
                                content = finalReply,
                                currentSessionTitle = "Voice · ${clean.take(36)}",
                                inputSource = ChatMessage.INPUT_VOICE
                            )
                        }
                    }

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
                        scheduleLiveResumeListening(delayMs = 600L)
                    }
                }
            } catch (e: CancellationException) {
                if (_orbState.value == OrbState.THINKING) {
                    _orbState.value = OrbState.IDLE
                }
                throw e
            } catch (e: AiServiceException) {
                if (turnToken != activeTurnToken) return@launch
                // Offline fallback: still execute local device commands when disconnected
                if (e.kind == AiErrorKind.NETWORK_DISCONNECTED) {
                    val offlineResult = deviceControlRepository.processNaturalLanguageCommand(
                        input = clean,
                        modelId = prefs.preferredModel
                    )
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
                val errMsg = e.message.ifBlank { "I hit a snag processing that. Please try again." }
                _actionError.value = errMsg
                _assistantReply.value = errMsg
                speakIfEnabled(
                    text = errMsg,
                    prefs = prefs,
                    idleStateAfter = OrbState.IDLE,
                    turnToken = turnToken,
                    resumeLiveAfter = false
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
                    resumeLiveAfter = false
                )
            } finally {
                // Guarantee Voice Orb NEVER gets stuck on THINKING
                if (turnToken == activeTurnToken && _orbState.value == OrbState.THINKING) {
                    _orbState.value = OrbState.IDLE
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
        if (existingSessionId != null && spokenMessage.isNotBlank()) {
            runCatching {
                chatRepository.saveAssistantMessage(
                    sessionId = existingSessionId,
                    content = spokenMessage,
                    currentSessionTitle = "Voice · ${prompt.take(36)}",
                    inputSource = ChatMessage.INPUT_VOICE
                )
            }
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
                        _orbState.value = OrbState.SPEAKING
                    }
                },
                onComplete = {
                    if (turnToken != activeTurnToken) return@speak
                    _orbState.value = idleStateAfter
                    if (resumeLiveAfter && idleStateAfter == OrbState.IDLE) {
                        scheduleLiveResumeListening(delayMs = 450L)
                    }
                },
                onError = { err ->
                    if (turnToken != activeTurnToken) return@speak
                    _orbState.value = idleStateAfter
                    _actionError.value = err
                    if (resumeLiveAfter && idleStateAfter == OrbState.IDLE) {
                        scheduleLiveResumeListening(delayMs = 700L)
                    }
                }
            )
        } else {
            _orbState.value = idleStateAfter
            if (resumeLiveAfter && idleStateAfter == OrbState.IDLE) {
                scheduleLiveResumeListening(delayMs = 700L)
            }
        }
    }

    private suspend fun ensureVoiceSession(cleanPrompt: String): String? {
        return voiceSessionId ?: chatRepository.createSession(
            title = "Voice · ${cleanPrompt.take(36)}",
            mode = ChatSession.MODE_VOICE
        ).getOrNull()?.also { voiceSessionId = it }
    }

    fun setLanguage(languageCode: String) {
        viewModelScope.launch {
            _actionError.value = null
            userRepository.updatePreferences(preferredLanguage = languageCode)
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
        isLiveSessionActive = false
        autoResumeJob?.cancel()
        activeAiJob?.cancel()
        voiceEngine.cancelListening()
        voiceEngine.stopSpeaking()
    }

    private companion object {
        const val TAG = "VoiceViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
        const val MAX_AUTO_SILENCE_RETRIES = 4
    }
}
