package com.example.ui.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.preferences.LocalNovaPreferencesStore
import com.example.core.preferences.LocalStudioSettings
import com.example.core.state.UiState
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.UserPreferences
import com.example.data.repository.ChatRepository
import com.example.data.repository.UserRepository
import com.example.services.ai.AiConversationTurn
import com.example.services.ai.AiRequestConfig
import com.example.services.ai.AiServiceException
import com.example.services.ai.AiStreamEvent
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.rtdb.NovaAccessGateResult
import com.example.services.rtdb.NovaAccountSessionManager
import com.example.services.subscription.FeatureAccessDecision
import com.example.services.subscription.PremiumFeature
import com.example.services.subscription.SubscriptionManager
import com.example.services.voice.NovaVoiceEngine
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ChatViewModel(
    private val chatRepository: ChatRepository,
    private val userRepository: UserRepository,
    private val aiOrchestrator: NovaAiOrchestrator,
    private val currentUserId: String,
    private val subscriptionManager: SubscriptionManager? = null,
    private val voiceEngine: NovaVoiceEngine? = null,
    localStudioStore: LocalNovaPreferencesStore? = null,
    private val accountSessionManager: NovaAccountSessionManager? = null
) : ViewModel() {

    val studioSettingsState: StateFlow<LocalStudioSettings> =
        (localStudioStore?.studioSettings ?: flowOf(LocalStudioSettings()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = LocalStudioSettings()
            )

    private val _selectedSessionId = MutableStateFlow<String?>(null)
    val selectedSessionId: StateFlow<String?> = _selectedSessionId.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _composerText = MutableStateFlow("")
    val composerText: StateFlow<String> = _composerText.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _streamingResponse = MutableStateFlow<String?>(null)
    val streamingResponse: StateFlow<String?> = _streamingResponse.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError: StateFlow<String?> = _actionError.asStateFlow()

    private val _lastFailedPrompt = MutableStateFlow<String?>(null)
    val lastFailedPrompt: StateFlow<String?> = _lastFailedPrompt.asStateFlow()

    private val _upgradePromptReason = MutableStateFlow<String?>(null)
    val upgradePromptReason: StateFlow<String?> = _upgradePromptReason.asStateFlow()

    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

    private var activeGenerationJob: Job? = null

    val preferencesState: StateFlow<UserPreferences> = userRepository
        .observeUserPreferences(currentUserId)
        .map { prefs ->
            val resolved = prefs ?: UserPreferences(userId = currentUserId)
            _isSpeakerMuted.value = !resolved.voiceEnabled
            resolved
        }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            Log.w(TAG, "Error observing preferences in ChatViewModel", firestoreError ?: error)
            emit(UserPreferences(userId = currentUserId))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UserPreferences(userId = currentUserId)
        )

    private val rawSessionsState: StateFlow<UiState<List<ChatSession>>> = chatRepository
        .observeSessions(currentUserId)
        .map<List<ChatSession>, UiState<List<ChatSession>>> { sessions ->
            if (_selectedSessionId.value == null && sessions.isNotEmpty()) {
                _selectedSessionId.value = sessions.first().id
            } else if (_selectedSessionId.value != null && sessions.none { it.id == _selectedSessionId.value }) {
                _selectedSessionId.value = sessions.firstOrNull()?.id
            }
            UiState.Success(sessions)
        }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing chat sessions", rootError)
            emit(UiState.Error(rootError.localizedMessage ?: "Failed to load chat sessions."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    val sessionsState: StateFlow<UiState<List<ChatSession>>> = combine(
        rawSessionsState,
        _searchQuery
    ) { state, query ->
        val trimmed = query.trim().lowercase()
        if (state is UiState.Success && trimmed.isNotEmpty()) {
            UiState.Success(
                state.data.filter { session ->
                    session.title.lowercase().contains(trimmed) ||
                        session.preview.lowercase().contains(trimmed)
                }
            )
        } else {
            state
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val messagesState: StateFlow<UiState<List<ChatMessage>>> = _selectedSessionId
        .flatMapLatest { sessionId ->
            if (sessionId.isNullOrBlank()) {
                flowOf(UiState.Success(emptyList()))
            } else {
                chatRepository.observeMessages(currentUserId, sessionId)
                    .map<List<ChatMessage>, UiState<List<ChatMessage>>> { UiState.Success(it) }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        val rootError = firestoreError ?: error
                        Log.w(TAG, "Error observing chat messages", rootError)
                        emit(UiState.Error(rootError.localizedMessage ?: "Failed to load messages."))
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    fun selectSession(sessionId: String) {
        if (_selectedSessionId.value != sessionId) {
            stopGeneration(savePartial = false)
        }
        _selectedSessionId.value = sessionId
        _actionError.value = null
        _lastFailedPrompt.value = null
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query.take(80)
    }

    fun updateComposerText(value: String) {
        if (value.length <= 10000) {
            _composerText.value = value
        }
    }

    fun clearError() {
        _actionError.value = null
        _lastFailedPrompt.value = null
        _upgradePromptReason.value = null
    }

    fun toggleSpeakerMute() {
        val nextMuted = !_isSpeakerMuted.value
        _isSpeakerMuted.value = nextMuted
        if (nextMuted) {
            voiceEngine?.stopSpeaking()
            _speakingMessageId.value = null
        }
        viewModelScope.launch {
            userRepository.updatePreferences(voiceEnabled = !nextMuted)
        }
    }

    fun replayMessageAudio(messageId: String, content: String) {
        val engine = voiceEngine ?: return
        if (_speakingMessageId.value == messageId) {
            engine.stopSpeaking()
            _speakingMessageId.value = null
            return
        }
        val clean = content.trim()
        if (clean.isEmpty()) return
        val prefs = preferencesState.value
        val speechProfile = studioSettingsState.value.toSpeechProfile(prefs.preferredLanguage)
        _speakingMessageId.value = messageId
        engine.speak(
            text = clean,
            languagePreference = prefs.preferredLanguage,
            speechRate = speechProfile.effectiveSpeed,
            preferredVoiceName = speechProfile.selectedVoiceId,
            speechPitch = speechProfile.effectivePitch,
            onStart = { _speakingMessageId.value = messageId },
            onComplete = {
                if (_speakingMessageId.value == messageId) {
                    _speakingMessageId.value = null
                }
            },
            onError = {
                if (_speakingMessageId.value == messageId) {
                    _speakingMessageId.value = null
                }
            }
        )
    }

    fun createNewSession() {
        stopGeneration(savePartial = false)
        viewModelScope.launch {
            _actionError.value = null
            chatRepository.createSession()
                .onSuccess { newId ->
                    _selectedSessionId.value = newId
                }
                .onFailure { error ->
                    _actionError.value = error.localizedMessage ?: "Could not create session."
                }
        }
    }

    fun sendMessage(overrideContent: String? = null) {
        val text = (overrideContent ?: _composerText.value).trim()
        if (text.isEmpty()) {
            _actionError.value = "Please enter a message first."
            return
        }
        if (_isGenerating.value) return

        val existingMessages = (messagesState.value as? UiState.Success)?.data.orEmpty()

        voiceEngine?.stopSpeaking()
        activeGenerationJob = viewModelScope.launch {
            _isGenerating.value = true
            _actionError.value = null
            _lastFailedPrompt.value = null
            _upgradePromptReason.value = null
            _streamingResponse.value = ""

            try {
                val (sessionId, sessionTitle) = ensureActiveSession(text)
                    ?: return@launch

                val saveUserResult = chatRepository.sendUserMessage(
                    sessionId = sessionId,
                    content = text,
                    currentSessionTitle = sessionTitle
                )
                if (saveUserResult.isFailure) {
                    _actionError.value = saveUserResult.exceptionOrNull()?.localizedMessage
                        ?: "Failed to save your message."
                    _lastFailedPrompt.value = text
                    return@launch
                }

                if (overrideContent == null) {
                    _composerText.value = ""
                }

                streamGeminiAndPersist(
                    sessionId = sessionId,
                    sessionTitle = sessionTitle,
                    prompt = text,
                    priorMessages = existingMessages
                )
            } finally {
                _isGenerating.value = false
                _streamingResponse.value = null
            }
        }
    }

    fun regenerateLastResponse() {
        if (_isGenerating.value) return
        val sessionId = _selectedSessionId.value ?: return
        val messages = (messagesState.value as? UiState.Success)?.data.orEmpty()
        val lastUserIndex = messages.indexOfLast { it.role == ChatMessage.ROLE_USER }
        if (lastUserIndex < 0) return

        val prompt = messages[lastUserIndex].content
        val priorContext = messages.take(lastUserIndex)
        val currentSessions = (rawSessionsState.value as? UiState.Success)?.data.orEmpty()
        val sessionTitle = currentSessions.firstOrNull { it.id == sessionId }?.title ?: "Nova Session"

        activeGenerationJob = viewModelScope.launch {
            _isGenerating.value = true
            _actionError.value = null
            _lastFailedPrompt.value = null
            _streamingResponse.value = ""
            try {
                streamGeminiAndPersist(
                    sessionId = sessionId,
                    sessionTitle = sessionTitle,
                    prompt = prompt,
                    priorMessages = priorContext
                )
            } finally {
                _isGenerating.value = false
                _streamingResponse.value = null
            }
        }
    }

    fun retryLastError() {
        val failed = _lastFailedPrompt.value ?: return
        val sessionId = _selectedSessionId.value
        val messages = (messagesState.value as? UiState.Success)?.data.orEmpty()
        val alreadySaved = messages.lastOrNull()?.let {
            it.role == ChatMessage.ROLE_USER && it.content == failed
        } == true

        if (alreadySaved && sessionId != null) {
            regenerateLastResponse()
        } else {
            sendMessage(overrideContent = failed)
        }
    }

    fun stopGeneration(savePartial: Boolean = true) {
        val partial = _streamingResponse.value?.trim().orEmpty()
        val sessionId = _selectedSessionId.value
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        voiceEngine?.stopSpeaking()
        _isGenerating.value = false
        _streamingResponse.value = null

        if (savePartial && partial.isNotEmpty() && !sessionId.isNullOrBlank()) {
            val currentSessions = (rawSessionsState.value as? UiState.Success)?.data.orEmpty()
            val title = currentSessions.firstOrNull { it.id == sessionId }?.title ?: "Nova Session"
            viewModelScope.launch {
                chatRepository.saveAssistantMessage(
                    sessionId = sessionId,
                    content = "$partial\n\n_(Generation stopped)_",
                    currentSessionTitle = title
                )
            }
        }
    }

    private suspend fun ensureActiveSession(firstPrompt: String): Pair<String, String>? {
        val currentSessions = (rawSessionsState.value as? UiState.Success)?.data.orEmpty()
        val existingId = _selectedSessionId.value
        if (existingId != null) {
            val existing = currentSessions.firstOrNull { it.id == existingId }
            val resolvedTitle = existing?.title?.takeIf {
                it.isNotBlank() && it != "New Nova Session"
            } ?: firstPrompt.take(48)
            return existingId to resolvedTitle
        }

        val created = chatRepository.createSession(title = firstPrompt.take(48))
        if (created.isFailure) {
            _actionError.value = created.exceptionOrNull()?.localizedMessage
                ?: "Unable to start a new chat session."
            _lastFailedPrompt.value = firstPrompt
            return null
        }
        val newId = created.getOrThrow()
        _selectedSessionId.value = newId
        return newId to firstPrompt.take(48)
    }

    private suspend fun streamGeminiAndPersist(
        sessionId: String,
        sessionTitle: String,
        prompt: String,
        priorMessages: List<ChatMessage>
    ) {
        val prefs = preferencesState.value
        val rtdbGate = accountSessionManager?.checkAccessBeforeAiRequest(currentUserId)
        if (rtdbGate is NovaAccessGateResult.Blocked) {
            _actionError.value = rtdbGate.message
            if (rtdbGate.isQuotaExceeded || rtdbGate.isExpired) {
                _upgradePromptReason.value = rtdbGate.message
            }
            return
        }

        val accessDecision = subscriptionManager?.checkFeatureAccess(
            feature = PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = prefs.preferredModel,
            isVoiceRequest = false
        )
        when (accessDecision) {
            is FeatureAccessDecision.DeniedAuthRequired -> {
                _actionError.value = accessDecision.reason
                return
            }
            is FeatureAccessDecision.DeniedUpgradeRequired -> {
                _actionError.value = accessDecision.reason
                _upgradePromptReason.value = accessDecision.reason
                return
            }
            is FeatureAccessDecision.DeniedExpired -> {
                _actionError.value = accessDecision.reason
                _upgradePromptReason.value = accessDecision.reason
                return
            }
            is FeatureAccessDecision.DeniedQuotaExceeded -> {
                _actionError.value = accessDecision.reason
                _upgradePromptReason.value = accessDecision.reason
                return
            }
            is FeatureAccessDecision.DeniedFeatureDisabled -> {
                _actionError.value = accessDecision.reason
                return
            }
            is FeatureAccessDecision.Allowed, null -> Unit
        }

        val historyTurns = if (prefs.memoryEnabled) {
            priorMessages.mapNotNull { msg ->
                when (msg.role) {
                    ChatMessage.ROLE_USER -> AiConversationTurn("user", msg.content)
                    ChatMessage.ROLE_ASSISTANT -> AiConversationTurn("model", msg.content)
                    else -> null
                }
            }
        } else {
            emptyList()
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
            history = historyTurns,
            timeoutMs = 30_000L,
            isVoiceMode = false
        )

        var completedText = ""
        try {
            val trustedBackendUrl = accountSessionManager?.resolvedBackendBaseUrl().orEmpty()
            if (trustedBackendUrl.isNotBlank() && accountSessionManager != null) {
                val backendRes = accountSessionManager.repository.executeProtectedBackendAiRequest(
                    backendBaseUrl = trustedBackendUrl,
                    prompt = prompt,
                    modelName = prefs.preferredModel,
                    requestType = "chat",
                    systemInstruction = studio.effectiveSystemPersonaPrompt()
                ).getOrThrow()
                completedText = backendRes.text
                _streamingResponse.value = completedText
            } else {
                aiOrchestrator.streamReply(prompt = prompt, config = config).collect { event ->
                    when (event) {
                        is AiStreamEvent.Chunk -> {
                            _streamingResponse.value = event.accumulatedText
                        }

                        is AiStreamEvent.Completed -> {
                            completedText = event.fullText
                            _streamingResponse.value = event.fullText
                        }
                    }
                }
            }

            if (completedText.isNotBlank()) {
                subscriptionManager?.recordAiInteraction(
                    modelId = prefs.preferredModel,
                    isVoice = false,
                    charCount = prompt.length + completedText.length
                )
                chatRepository.saveAssistantMessage(
                    sessionId = sessionId,
                    content = completedText,
                    currentSessionTitle = sessionTitle
                ).onFailure { err ->
                    _actionError.value = err.localizedMessage ?: "Reply generated but failed to sync."
                }

                // Speak Chat responses aloud cleanly using the globally selected AI Voice Studio profile
                if (!_isSpeakerMuted.value && prefs.voiceEnabled && voiceEngine != null) {
                    val speechProfile = studioSettingsState.value.toSpeechProfile(prefs.preferredLanguage)
                    voiceEngine.speak(
                        text = completedText,
                        languagePreference = prefs.preferredLanguage,
                        speechRate = speechProfile.effectiveSpeed,
                        preferredVoiceName = speechProfile.selectedVoiceId,
                        speechPitch = speechProfile.effectivePitch,
                        onComplete = { _speakingMessageId.value = null },
                        onError = { _speakingMessageId.value = null }
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiServiceException) {
            _actionError.value = e.message
            _lastFailedPrompt.value = prompt
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected Gemini error in ChatViewModel", e)
            _actionError.value = e.localizedMessage ?: "Nova AI encountered an error."
            _lastFailedPrompt.value = prompt
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        viewModelScope.launch {
            chatRepository.renameSession(sessionId, newTitle)
                .onFailure { error ->
                    _actionError.value = error.localizedMessage ?: "Failed to rename conversation."
                }
        }
    }

    fun togglePin(session: ChatSession) {
        viewModelScope.launch {
            chatRepository.togglePinSession(
                sessionId = session.id,
                currentTitle = session.title,
                pinned = !session.pinned
            ).onFailure { error ->
                _actionError.value = error.localizedMessage ?: "Failed to update pin status."
            }
        }
    }

    fun deleteSession(sessionId: String) {
        stopGeneration(savePartial = false)
        viewModelScope.launch {
            chatRepository.deleteSession(sessionId)
                .onFailure { error ->
                    _actionError.value = error.localizedMessage ?: "Failed to delete session."
                }
        }
    }

    override fun onCleared() {
        super.onCleared()
        activeGenerationJob?.cancel()
    }

    private companion object {
        const val TAG = "ChatViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
