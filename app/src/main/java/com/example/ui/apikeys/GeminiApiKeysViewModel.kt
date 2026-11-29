package com.example.ui.apikeys

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.services.ai.ApiKeyRedactor
import com.example.services.ai.GeminiKeysDashboardSummary
import com.example.services.ai.ManagedUserGeminiKey
import com.example.services.ai.UserGeminiKeyRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class GeminiApiKeysViewModel(
    private val keyRepository: UserGeminiKeyRepository
) : ViewModel() {

    val keys: StateFlow<List<ManagedUserGeminiKey>> = keyRepository.keys
    val dashboard: StateFlow<GeminiKeysDashboardSummary> = keyRepository.dashboard
    val isTestingAll: StateFlow<Boolean> = keyRepository.isTestingAll
    val testingKeyIds: StateFlow<Set<String>> = keyRepository.testingKeyIds

    private val _revealedKeyId = MutableStateFlow<String?>(null)
    val revealedKeyId: StateFlow<String?> = _revealedKeyId.asStateFlow()

    private val _revealedKeyPlaintext = MutableStateFlow<String?>(null)
    val revealedKeyPlaintext: StateFlow<String?> = _revealedKeyPlaintext.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun addApiKey(
        label: String,
        rawApiKey: String,
        setAsPreferred: Boolean,
        runImmediateTest: Boolean,
        onSaved: () -> Unit = {}
    ) {
        _errorMessage.value = null
        _feedbackMessage.value = null

        val addResult = keyRepository.addKey(
            label = label,
            rawApiKey = rawApiKey,
            setAsPreferred = setAsPreferred
        )
        addResult.onFailure { err ->
            _errorMessage.value = ApiKeyRedactor.redact(err.message, listOf(rawApiKey))
                .ifBlank { "Unable to save API key." }
        }.onSuccess { savedKey ->
            onSaved()
            if (runImmediateTest) {
                _feedbackMessage.value = "Saved \"${savedKey.label}\" in Android Keystore. Running real Gemini API test…"
                testKey(savedKey.id)
            } else {
                _feedbackMessage.value = "Saved \"${savedKey.label}\" in encrypted local storage (untested)."
            }
        }
    }

    fun testKey(keyId: String) {
        viewModelScope.launch {
            _errorMessage.value = null
            _feedbackMessage.value = null
            val result = keyRepository.testKey(keyId)
            if (result.isSuccess) {
                _feedbackMessage.value =
                    "${result.keyLabel}: Verified on ${result.modelUsed} in ${result.latencyMs} ms."
            } else {
                _errorMessage.value =
                    "${result.keyLabel} (${result.status.displayLabel}): ${result.errorMessage ?: "Test failed."}"
            }
        }
    }

    fun testAllKeys() {
        viewModelScope.launch {
            _errorMessage.value = null
            _feedbackMessage.value = null
            val enabledCount = keys.value.count { it.enabled }
            if (enabledCount == 0) {
                _errorMessage.value = "Add or enable at least one Gemini API key before testing."
                return@launch
            }
            val results = keyRepository.testAllKeys()
            val working = results.count { it.isSuccess }
            val failed = results.size - working
            if (working > 0 && failed == 0) {
                _feedbackMessage.value = "All $working enabled key(s) verified via real Gemini API calls."
            } else if (working > 0) {
                _feedbackMessage.value = "Tested ${results.size} key(s): $working working, $failed failed or quota-limited."
            } else {
                _errorMessage.value = "Tested ${results.size} key(s): none passed verification. Inspect each key's status below."
            }
        }
    }

    fun refreshKeyStatuses() {
        _errorMessage.value = null
        val recovered = keyRepository.refreshStatuses()
        _feedbackMessage.value = if (recovered > 0) {
            "Refreshed key status: $recovered key(s) recovered from cooldown and are retry-eligible."
        } else {
            "Key statuses and cooldown timers refreshed."
        }
    }

    fun toggleKeyEnabled(keyId: String, enabled: Boolean) {
        _errorMessage.value = null
        keyRepository.setKeyEnabled(keyId, enabled)
        if (!enabled && _revealedKeyId.value == keyId) {
            hideRevealedKey()
        }
    }

    fun setPreferredKey(keyId: String) {
        _errorMessage.value = null
        keyRepository.setPreferredKey(keyId)
        val label = keys.value.firstOrNull { it.id == keyId }?.label ?: "Key"
        _feedbackMessage.value = "\"$label\" set as preferred primary Gemini key."
    }

    fun deleteKey(keyId: String) {
        _errorMessage.value = null
        val label = keys.value.firstOrNull { it.id == keyId }?.label ?: "API key"
        if (_revealedKeyId.value == keyId) {
            hideRevealedKey()
        }
        if (keyRepository.deleteKey(keyId)) {
            _feedbackMessage.value = "Deleted \"$label\" permanently from local encrypted storage."
        }
    }

    fun toggleRevealKey(keyId: String) {
        if (_revealedKeyId.value == keyId) {
            hideRevealedKey()
            return
        }
        val secret = keyRepository.revealRawKey(keyId)
        if (secret.isNullOrBlank()) {
            _errorMessage.value = "Unable to decrypt this key from Android Keystore."
            hideRevealedKey()
        } else {
            _revealedKeyId.value = keyId
            _revealedKeyPlaintext.value = secret
        }
    }

    fun hideRevealedKey() {
        _revealedKeyId.value = null
        _revealedKeyPlaintext.value = null
    }

    fun setUseUserKeysWhenAvailable(enabled: Boolean) {
        keyRepository.setUseUserKeysWhenAvailable(enabled)
        _feedbackMessage.value = if (enabled) {
            "Live Chat & Voice will use your enabled Gemini API keys with automatic failover."
        } else {
            "Switched live routing back to built-in Firebase AI Logic."
        }
    }

    fun setSelectedDirectModel(modelId: String) {
        _errorMessage.value = null
        if (keyRepository.setSelectedDirectModel(modelId)) {
            _feedbackMessage.value = "Direct Gemini API test & chat model set to $modelId."
        } else {
            _errorMessage.value = "Invalid model ID. Use letters, digits, dots, dashes, or underscores (e.g. gemini-2.5-flash)."
        }
    }

    fun clearNotices() {
        _feedbackMessage.value = null
        _errorMessage.value = null
    }

    override fun onCleared() {
        hideRevealedKey()
        super.onCleared()
    }
}
