package com.example.ui.profile

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.preferences.LocalNovaPreferencesStore
import com.example.core.preferences.LocalStudioSettings
import com.example.core.preferences.PersonaPreset
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.UiState
import com.example.data.model.UserPreferences
import com.example.data.model.UserProfile
import com.example.data.repository.ChatRepository
import com.example.data.repository.UserRepository
import com.example.services.voice.NovaVoiceEngine
import com.example.services.voice.NovaVoicePreset
import com.example.services.voice.VoiceOption
import com.example.services.admin.AdminRepository
import com.example.services.admin.AdminRoleStatus
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

data class ProfileScreenData(
    val profile: UserProfile?,
    val preferences: UserPreferences
)

class ProfileViewModel(
    private val userRepository: UserRepository,
    private val chatRepository: ChatRepository,
    private val voiceEngine: NovaVoiceEngine,
    currentUserId: String,
    private val localStudioStore: LocalNovaPreferencesStore? = null,
    private val adminRepository: AdminRepository? = null
) : ViewModel() {

    private val _adminRoleStatus = MutableStateFlow<AdminRoleStatus>(AdminRoleStatus.Checking)
    val adminRoleStatus: StateFlow<AdminRoleStatus> = _adminRoleStatus.asStateFlow()

    init {
        checkAdminRole()
    }

    fun checkAdminRole() {
        viewModelScope.launch {
            if (adminRepository != null) {
                _adminRoleStatus.value = adminRepository.verifyAdminAuthorization(false)
            } else {
                val user = Firebase.auth.currentUser
                if (user != null) {
                    val tokenResult = runCatching { user.getIdToken(false).await() }.getOrNull()
                    val claims = tokenResult?.claims ?: emptyMap()
                    _adminRoleStatus.value = AdminRepository.evaluateClaims(claims, user.email.orEmpty(), user.isEmailVerified)
                } else {
                    _adminRoleStatus.value = AdminRoleStatus.Unauthorized("Not signed in")
                }
            }
        }
    }

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _isClearingHistory = MutableStateFlow(false)
    val isClearingHistory: StateFlow<Boolean> = _isClearingHistory.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    val availableVoices: StateFlow<List<VoiceOption>> = voiceEngine.availableVoices
    val previewingVoiceId: StateFlow<String?> = voiceEngine.previewingVoiceId

    val studioSettings: StateFlow<LocalStudioSettings> =
        (localStudioStore?.studioSettings ?: flowOf(LocalStudioSettings()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = LocalStudioSettings()
            )

    private var lastSyncedLocalLanguage: String? = null

    val uiState: StateFlow<UiState<ProfileScreenData>> = combine(
        userRepository.observeUserProfile(currentUserId),
        userRepository.observeUserPreferences(currentUserId)
    ) { profile, prefs ->
        val resolvedPrefs = prefs ?: UserPreferences(userId = currentUserId)
        val normalizedLang = LocalStudioSettings.normalizePreferredLanguage(resolvedPrefs.preferredLanguage)
        if (normalizedLang != lastSyncedLocalLanguage) {
            lastSyncedLocalLanguage = normalizedLang
            localStudioStore?.let { store ->
                viewModelScope.launch {
                    runCatching { store.setPreferredLanguage(normalizedLang) }
                }
            }
        }
        UiState.Success(
            ProfileScreenData(
                profile = profile,
                preferences = resolvedPrefs
            )
        ) as UiState<ProfileScreenData>
    }.catch { error ->
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing profile", rootError)
        emit(UiState.Error(rootError.localizedMessage ?: "Failed to load profile."))
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading
    )

    fun saveDisplayName(newName: String) {
        viewModelScope.launch {
            _isSaving.value = true
            _errorMessage.value = null
            _feedbackMessage.value = null
            userRepository.updateDisplayName(newName)
                .onSuccess { _feedbackMessage.value = "Display name synced to cloud." }
                .onFailure { _errorMessage.value = it.localizedMessage ?: "Failed to save display name." }
            _isSaving.value = false
        }
    }

    fun saveAssistantName(newName: String) {
        viewModelScope.launch {
            _isSaving.value = true
            _errorMessage.value = null
            _feedbackMessage.value = null
            userRepository.updatePreferences(assistantName = newName)
                .onSuccess { _feedbackMessage.value = "Assistant callsign updated." }
                .onFailure { _errorMessage.value = it.localizedMessage ?: "Invalid assistant name." }
            _isSaving.value = false
        }
    }

    fun saveWhiteLabelIdentity(
        brandName: String,
        callsign: String,
        creatorName: String
    ) {
        viewModelScope.launch {
            _isSaving.value = true
            _errorMessage.value = null
            _feedbackMessage.value = null
            val cleanBrand = brandName.trim().ifBlank { LocalStudioSettings.DEFAULT_BRAND_NAME }
            val cleanCallsign = callsign.trim().ifBlank { LocalStudioSettings.DEFAULT_ASSISTANT_CALLSIGN }
            val cleanCreator = creatorName.trim().ifBlank { LocalStudioSettings.DEFAULT_CREATOR_NAME }

            localStudioStore?.saveWhiteLabelIdentity(
                brandName = cleanBrand,
                assistantCallsign = cleanCallsign,
                creatorName = cleanCreator
            )
            // Keep cloud preference callsign synchronized as well
            userRepository.updatePreferences(assistantName = cleanCallsign)
            _feedbackMessage.value =
                "White-label identity saved: $cleanBrand · Wake \"Hey $cleanCallsign\" · By $cleanCreator."
            _isSaving.value = false
        }
    }

    fun setBackgroundHandsFreeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            _errorMessage.value = null
            localStudioStore?.setBackgroundHandsFreeEnabled(enabled)
            userRepository.updatePreferences(wakeWordEnabled = enabled)
            val callsign = studioSettings.value.resolvedCallsign
            _feedbackMessage.value = if (enabled) {
                "Background Hands-Free Mode active — say \"Hey $callsign\" anytime."
            } else {
                "Background Hands-Free Mode turned off."
            }
        }
    }

    fun updatePreference(
        voiceEnabled: Boolean? = null,
        hapticsEnabled: Boolean? = null,
        ambientOrbEffects: Boolean? = null,
        wakeWordEnabled: Boolean? = null,
        voiceSpeed: Double? = null,
        preferredModel: String? = null,
        privacyAnalyticsEnabled: Boolean? = null,
        preferredLanguage: String? = null,
        responseStyle: String? = null,
        voiceName: String? = null,
        memoryEnabled: Boolean? = null
    ) {
        viewModelScope.launch {
            _errorMessage.value = null
            val normalizedLang = preferredLanguage?.let {
                LocalStudioSettings.normalizePreferredLanguage(it)
            }
            if (normalizedLang != null) {
                lastSyncedLocalLanguage = normalizedLang
                runCatching { localStudioStore?.setPreferredLanguage(normalizedLang) }
            }
            userRepository.updatePreferences(
                voiceEnabled = voiceEnabled,
                hapticsEnabled = hapticsEnabled,
                ambientOrbEffects = ambientOrbEffects,
                wakeWordEnabled = wakeWordEnabled,
                voiceSpeed = voiceSpeed,
                preferredModel = preferredModel,
                privacyAnalyticsEnabled = privacyAnalyticsEnabled,
                preferredLanguage = normalizedLang,
                responseStyle = responseStyle,
                voiceName = voiceName,
                memoryEnabled = memoryEnabled
            ).onFailure {
                _errorMessage.value = it.localizedMessage ?: "Failed to sync preference."
            }
        }
    }

    fun clearAllChatHistory() {
        viewModelScope.launch {
            _isClearingHistory.value = true
            _errorMessage.value = null
            _feedbackMessage.value = null
            chatRepository.clearAllHistory()
                .onSuccess { count ->
                    _feedbackMessage.value = if (count > 0) {
                        "Cleared $count synced conversation(s)."
                    } else {
                        "Your chat history is already empty."
                    }
                }
                .onFailure { err ->
                    _errorMessage.value = err.localizedMessage ?: "Failed to clear chat history."
                }
            _isClearingHistory.value = false
        }
    }

    fun setVisualCoreMode(mode: VisualCoreMode) {
        viewModelScope.launch {
            _errorMessage.value = null
            localStudioStore?.setVisualCoreMode(mode)
            _feedbackMessage.value = "Visual core switched to ${mode.displayName}."
        }
    }

    fun saveCustomBehavior(preset: PersonaPreset, customPrompt: String) {
        viewModelScope.launch {
            _errorMessage.value = null
            _feedbackMessage.value = null
            localStudioStore?.saveCustomBehavior(preset = preset, customPrompt = customPrompt)
            _feedbackMessage.value = "AI behavior & persona saved (${preset.label}) and active for Chat & Voice."
        }
    }

    fun selectVoice(voiceId: String, displayLabel: String? = null) {
        val preset = NovaVoicePreset.fromId(voiceId)
        viewModelScope.launch {
            _errorMessage.value = null
            localStudioStore?.saveVoiceSelection(
                voiceId = voiceId,
                tunedSpeed = preset?.defaultSpeed,
                tunedPitch = preset?.defaultPitch
            )
            // Also keep cloud preference voiceName synced cleanly
            userRepository.updatePreferences(
                voiceName = voiceId,
                voiceSpeed = preset?.defaultSpeed?.toDouble()
            )
            val resolvedName = displayLabel ?: preset?.displayName ?: "Neural Voice"
            _feedbackMessage.value = "Active AI voice set to $resolvedName across Chat & Voice."
        }
    }

    fun previewVoice(
        voiceId: String,
        languagePreference: String,
        speedOverride: Float? = null,
        pitchOverride: Float? = null
    ) {
        val preset = NovaVoicePreset.fromId(voiceId)
        val current = studioSettings.value
        val useSpeed = speedOverride ?: preset?.defaultSpeed ?: current.voicePlaybackSpeed
        val usePitch = pitchOverride ?: preset?.defaultPitch ?: current.voicePitch
        voiceEngine.previewVoice(
            voiceId = voiceId,
            languagePreference = languagePreference,
            speechRate = useSpeed,
            speechPitch = usePitch
        )
    }

    fun stopVoicePreview() {
        voiceEngine.stopSpeaking()
    }

    fun refreshDeviceVoices() {
        voiceEngine.refreshDeviceVoices()
        _feedbackMessage.value = "Rescanned high-quality neural voices on this device."
    }

    fun saveVoiceSpeed(speed: Float) {
        viewModelScope.launch {
            localStudioStore?.setVoiceSpeed(speed)
            userRepository.updatePreferences(voiceSpeed = speed.toDouble())
        }
    }

    fun saveVoicePitch(pitch: Float) {
        viewModelScope.launch {
            localStudioStore?.setVoicePitch(pitch)
        }
    }

    fun clearNotices() {
        _feedbackMessage.value = null
        _errorMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
    }

    private companion object {
        const val TAG = "ProfileViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
