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

    val isRecognitionAvailable: StateFlow<Boolean> = voiceEngine.isRecognitionAvailable
    val rmsLevel: StateFlow<Float> = voiceEngine.rmsLevel

    private var voiceSessionId: String? = null
    private val recentVoiceTurns = mutableListOf<AiConversationTurn>()
    private var activeAiJob: Job? = null

    val preferencesState: StateFlow<UiState<UserPreferences>> = userRepository
        .observeUserPreferences(currentUserId)
        .map<UserPreferences?, UiState<UserPreferences>> { prefs ->
            UiState.Success(prefs ?: UserPreferences(userId = currentUserId))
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
            _orbState.value = OrbState.ERROR
            _actionError.value =
                "Microphone permission denied. Nova will not re-prompt automatically — enable it in App Settings or use the quick prompt box below."
            _suggestedSettingsAction.value = SettingsActionPrompt(
                target = "app_details",
                label = "Open App Settings",
                detail = "Grant Microphone access for hands-free voice commands."
            )
        }
    }

    fun onMicAlreadyDeniedUseSettings() {
        _orbState.value = OrbState.ERROR
        _actionError.value =
            "Microphone access was previously declined. Open App Settings to enable it, or type a command below."
        _suggestedSettingsAction.value = SettingsActionPrompt(
            target = "app_details",
            label = "Open App Settings",
            detail = "Enable Microphone permission for Nova AI."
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

    fun startListening() {
        activeAiJob?.cancel()
        activeAiJob = null
        voiceEngine.stopSpeaking()

        _actionError.value = null
        _suggestedSettingsAction.value = null
        _pendingDeviceConfirmation.value = null
        _transcript.value = ""
        _orbState.value = OrbState.LISTENING

        val prefs = currentPrefs()
        voiceEngine.startListening(
            languagePreference = prefs.preferredLanguage,
            onPartialResult = { partial ->
                _transcript.value = partial
            },
            onFinalResult = { finalText ->
                _transcript.value = finalText
                submitVoicePrompt(finalText)
            },
            onError = { message ->
                _orbState.value = OrbState.ERROR
                _actionError.value = message
            },
            onNoSpeech = { hint ->
                // Return calmly to IDLE instead of locking into red SIGNAL INTERRUPTED on silence
                _orbState.value = OrbState.IDLE
                if (hint.isNotBlank()) {
                    _actionError.value = null
                }
            }
        )
    }

    fun stopListening() {
        voiceEngine.stopListening()
        if (_orbState.value == OrbState.LISTENING) {
            _orbState.value = OrbState.IDLE
        }
    }

    fun stopSpeaking() {
        activeAiJob?.cancel()
        activeAiJob = null
        voiceEngine.stopSpeaking()
        _orbState.value = OrbState.IDLE
    }

    fun interruptAssistantAndListen() {
        stopSpeaking()
        startListening()
    }

    fun confirmPendingDeviceAction() {
        val pending = _pendingDeviceConfirmation.value ?: return
        _pendingDeviceConfirmation.value = null
        activeAiJob = viewModelScope.launch {
            _orbState.value = OrbState.EXECUTING
            val result = deviceControlRepository.processStructuredCommand(
                command = pending.command,
                confirmed = true
            )
            presentDeviceControlResult(
                prompt = pending.command.rawCommand,
                result = result,
                prefs = currentPrefs()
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
        viewModelScope.launch {
            _orbState.value = OrbState.EXECUTING
            val result = deviceControlRepository.openSettingsFallback(prompt.target, prompt.label)
            presentDeviceControlResult(
                prompt = prompt.label,
                result = result,
                prefs = currentPrefs()
            )
        }
    }

    fun submitVoicePrompt(promptText: String) {
        val clean = promptText.trim()
        if (clean.isEmpty()) {
            _orbState.value = OrbState.ERROR
            _actionError.value = "Please speak or enter a prompt."
            return
        }

        activeAiJob?.cancel()
        voiceEngine.stopSpeaking()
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
                // Ensure a Firestore voice session exists and save the user message
                val sessionId = ensureVoiceSession(clean)
                if (sessionId != null) {
                    chatRepository.sendUserMessage(
                        sessionId = sessionId,
                        content = clean,
                        currentSessionTitle = "Voice · ${clean.take(36)}",
                        inputSource = ChatMessage.INPUT_VOICE
                    )
                }

                // Step 1: Enforce subscription quota & model access before Gemini Function Calling & streaming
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
                    _orbState.value = OrbState.ERROR
                    _actionError.value = denialText
                    _assistantReply.value = denialText
                    return@launch
                }

                // General conversational streaming response with white-label identity & voice mode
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
                    timeoutMs = 30_000L,
                    isVoiceMode = true
                )

                var finalReply = ""
                aiOrchestrator.streamReply(prompt = clean, config = config).collect { event ->
                    when (event) {
                        is AiStreamEvent.Chunk -> {
                            _assistantReply.value = event.accumulatedText
                        }

                        is AiStreamEvent.Completed -> {
                            finalReply = event.fullText
                            _assistantReply.value = event.fullText
                        }
                    }
                }

                if (finalReply.isNotBlank()) {
                    subscriptionManager?.recordAiInteraction(
                        modelId = prefs.preferredModel,
                        isVoice = true,
                        charCount = clean.length + finalReply.length
                    )
                    if (prefs.memoryEnabled) {
                        recentVoiceTurns.add(AiConversationTurn("user", clean))
                        recentVoiceTurns.add(AiConversationTurn("model", finalReply))
                        if (recentVoiceTurns.size > 16) {
                            recentVoiceTurns.removeAt(0)
                            recentVoiceTurns.removeAt(0)
                        }
                    }

                    if (sessionId != null) {
                        chatRepository.saveAssistantMessage(
                            sessionId = sessionId,
                            content = finalReply,
                            currentSessionTitle = "Voice · ${clean.take(36)}",
                            inputSource = ChatMessage.INPUT_VOICE
                        )
                    }

                    speakIfEnabled(finalReply, prefs, idleStateAfter = OrbState.IDLE)
                } else {
                    _orbState.value = OrbState.IDLE
                }
            } catch (e: CancellationException) {
                if (_orbState.value == OrbState.THINKING) {
                    _orbState.value = OrbState.IDLE
                }
                throw e
            } catch (e: AiServiceException) {
                // Offline fallback: if network is unavailable, still try local on-device command execution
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
                            existingSessionId = voiceSessionId
                        )
                        return@launch
                    }
                }
                _orbState.value = OrbState.IDLE
                _actionError.value = e.message
            } catch (e: Exception) {
                Log.e(TAG, "Voice AI generation error", e)
                _orbState.value = OrbState.IDLE
                _actionError.value = e.localizedMessage ?: "Voice assistant failed to respond."
            } finally {
                // Guarantee Voice Core never gets stuck on NEURAL SYNTHESIS (THINKING)
                if (_orbState.value == OrbState.THINKING) {
                    _orbState.value = OrbState.IDLE
                }
            }
        }
    }

    private suspend fun presentDeviceControlResult(
        prompt: String,
        result: DeviceExecutionResult,
        prefs: UserPreferences,
        existingSessionId: String? = voiceSessionId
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
                postSpeakState = OrbState.ERROR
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
                postSpeakState = OrbState.ERROR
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
                postSpeakState = OrbState.ERROR
            }
        }

        _assistantReply.value = spokenMessage
        if (existingSessionId != null && spokenMessage.isNotBlank()) {
            chatRepository.saveAssistantMessage(
                sessionId = existingSessionId,
                content = spokenMessage,
                currentSessionTitle = "Voice · ${prompt.take(36)}",
                inputSource = ChatMessage.INPUT_VOICE
            )
        }
        speakIfEnabled(spokenMessage, prefs, idleStateAfter = postSpeakState)
    }

    private fun speakIfEnabled(
        text: String,
        prefs: UserPreferences,
        idleStateAfter: OrbState
    ) {
        if (prefs.voiceEnabled) {
            _orbState.value = OrbState.SPEAKING
            val speechProfile = studioSettingsState.value.toSpeechProfile(prefs.preferredLanguage)
            voiceEngine.speak(
                text = text,
                languagePreference = prefs.preferredLanguage,
                speechRate = speechProfile.effectiveSpeed,
                preferredVoiceName = speechProfile.selectedVoiceId,
                speechPitch = speechProfile.effectivePitch,
                onStart = { _orbState.value = OrbState.SPEAKING },
                onComplete = {
                    if (_orbState.value == OrbState.SPEAKING) {
                        _orbState.value = idleStateAfter
                    }
                },
                onError = { err ->
                    _orbState.value = idleStateAfter
                    _actionError.value = err
                }
            )
        } else {
            _orbState.value = idleStateAfter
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
        activeAiJob?.cancel()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
    }

    private companion object {
        const val TAG = "VoiceViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
