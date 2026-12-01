package com.example.ui.tools

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.services.device.DeviceActionRecord
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceCapabilityItem
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.DeviceStatusSnapshot
import com.example.services.device.ManagedPermissionInfo
import com.example.services.device.StructuredDeviceCommand
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsActionPrompt(
    val target: String,
    val label: String,
    val detail: String
)

class DeviceControlViewModel(
    private val repository: DeviceControlRepository,
    currentUserId: String
) : ViewModel() {

    private val _orbState = MutableStateFlow(OrbState.IDLE)
    val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    private val _statusSnapshot = MutableStateFlow(
        DeviceStatusSnapshot(
            batteryPercent = null,
            isCharging = false,
            chargingSource = "Checking…",
            mediaVolumePercent = 0,
            mediaVolumeStep = 0,
            mediaVolumeMax = 15,
            brightnessPercent = null,
            canWriteSystemSettings = false,
            deviceModel = android.os.Build.MODEL ?: "Android",
            androidVersion = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
            availableStorageGb = null,
            totalStorageGb = null,
            formattedTime = "",
            formattedDate = ""
        )
    )
    val statusSnapshot: StateFlow<DeviceStatusSnapshot> = _statusSnapshot.asStateFlow()

    private val _permissions = MutableStateFlow<List<ManagedPermissionInfo>>(emptyList())
    val permissions: StateFlow<List<ManagedPermissionInfo>> = _permissions.asStateFlow()

    private val _isPermissionSetupCompleted = MutableStateFlow(
        repository.permissionManager.isOnboardingSetupCompleted()
    )
    val isPermissionSetupCompleted: StateFlow<Boolean> = _isPermissionSetupCompleted.asStateFlow()

    private val _skippedPermissionIds = MutableStateFlow<Set<String>>(emptySet())
    val skippedPermissionIds: StateFlow<Set<String>> = _skippedPermissionIds.asStateFlow()

    val capabilities: List<DeviceCapabilityItem> = repository.capabilityMatrix()

    private val _commandInput = MutableStateFlow("")
    val commandInput: StateFlow<String> = _commandInput.asStateFlow()

    private val _lastResultMessage = MutableStateFlow<String?>(null)
    val lastResultMessage: StateFlow<String?> = _lastResultMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<DeviceExecutionResult.NeedsConfirmation?>(null)
    val pendingConfirmation: StateFlow<DeviceExecutionResult.NeedsConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _settingsPrompt = MutableStateFlow<SettingsActionPrompt?>(null)
    val settingsPrompt: StateFlow<SettingsActionPrompt?> = _settingsPrompt.asStateFlow()

    private val _isClearingHistory = MutableStateFlow(false)
    val isClearingHistory: StateFlow<Boolean> = _isClearingHistory.asStateFlow()

    val historyState: StateFlow<UiState<List<DeviceActionRecord>>> = repository
        .observeActionHistory(currentUserId)
        .map<List<DeviceActionRecord>, UiState<List<DeviceActionRecord>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            Log.w(TAG, "Error observing device action history", firestoreError ?: error)
            emit(UiState.Error((firestoreError ?: error).localizedMessage ?: "Failed to load device history."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = UiState.Loading
        )

    init {
        refreshDeviceState()
    }

    fun updateCommandInput(value: String) {
        if (value.length <= 240) {
            _commandInput.value = value
        }
    }

    /**
     * Refreshes telemetry and Android OS permission state strictly off the Main Thread
     * so switching tabs or returning from Settings never causes frame drops or UI freezing.
     */
    fun refreshDeviceState() {
        viewModelScope.launch {
            val (snap, perms, skipped) = withContext(Dispatchers.IO) {
                val s = repository.captureStatusSnapshot()
                val p = repository.auditPermissions()
                val sk = com.example.services.device.PermissionManager.CORE_SETUP_PERMISSION_IDS
                    .filter { repository.permissionManager.isPermissionSkipped(it) }
                    .toSet()
                Triple(s, p, sk)
            }
            _statusSnapshot.value = snap
            _permissions.value = perms
            _skippedPermissionIds.value = skipped
        }
    }

    fun recordPermissionGrantResult(permissionKey: String, granted: Boolean) {
        repository.permissionManager.recordPermissionResult(permissionKey, granted)
        if (granted) {
            repository.permissionManager.setPermissionSkipped(permissionKey, false)
        }
        refreshDeviceState()
    }

    fun skipOptionalPermission(permissionKey: String) {
        repository.permissionManager.setPermissionSkipped(permissionKey, true)
        _skippedPermissionIds.value = _skippedPermissionIds.value + permissionKey
    }

    fun setPermissionSetupCompleted(completed: Boolean) {
        repository.permissionManager.setOnboardingSetupCompleted(completed)
        _isPermissionSetupCompleted.value = completed
    }

    fun submitCommand(overrideCommand: String? = null) {
        val raw = (overrideCommand ?: _commandInput.value).trim()
        if (raw.isEmpty()) {
            _errorMessage.value = "Enter or speak a device command first."
            return
        }

        viewModelScope.launch {
            _errorMessage.value = null
            _settingsPrompt.value = null
            _pendingConfirmation.value = null
            _orbState.value = OrbState.THINKING

            val result = withContext(Dispatchers.IO) {
                repository.processNaturalLanguageCommand(raw)
            }
            if (overrideCommand == null) {
                _commandInput.value = ""
            }

            if (result == null) {
                _orbState.value = OrbState.ERROR
                _errorMessage.value =
                    "\"$raw\" did not match a supported Android device command. Try asking in Chat or Voice for general questions."
                return@launch
            }

            handleExecutionResult(result)
        }
    }

    fun runQuickCommand(command: StructuredDeviceCommand) {
        viewModelScope.launch {
            _errorMessage.value = null
            _settingsPrompt.value = null
            _pendingConfirmation.value = null
            _orbState.value = OrbState.EXECUTING
            val result = withContext(Dispatchers.IO) {
                repository.processStructuredCommand(command, confirmed = false)
            }
            handleExecutionResult(result)
        }
    }

    fun confirmPendingAction() {
        val pending = _pendingConfirmation.value ?: return
        viewModelScope.launch {
            _pendingConfirmation.value = null
            _orbState.value = OrbState.EXECUTING
            val result = withContext(Dispatchers.IO) {
                repository.processStructuredCommand(pending.command, confirmed = true)
            }
            handleExecutionResult(result)
        }
    }

    fun cancelPendingAction() {
        val pending = _pendingConfirmation.value ?: return
        viewModelScope.launch {
            _pendingConfirmation.value = null
            withContext(Dispatchers.IO) {
                repository.cancelPendingCommand(pending.command)
            }
            _lastResultMessage.value = "Action cancelled before execution."
            _orbState.value = OrbState.IDLE
        }
    }

    fun openSettingsTarget(target: String, label: String = "Open Settings") {
        viewModelScope.launch {
            _orbState.value = OrbState.EXECUTING
            _settingsPrompt.value = null
            _errorMessage.value = null
            val result = withContext(Dispatchers.IO) {
                repository.openSettingsFallback(target, label)
            }
            handleExecutionResult(result)
        }
    }

    fun clearActionHistory() {
        viewModelScope.launch {
            _isClearingHistory.value = true
            _errorMessage.value = null
            repository.clearHistory()
                .onSuccess { count ->
                    _lastResultMessage.value = if (count > 0) {
                        "Cleared $count device action log(s)."
                    } else {
                        "Device action history is already empty."
                    }
                }
                .onFailure { err ->
                    _errorMessage.value = err.localizedMessage ?: "Failed to clear device action history."
                }
            _isClearingHistory.value = false
        }
    }

    fun dismissNotices() {
        _errorMessage.value = null
        _settingsPrompt.value = null
        if (_orbState.value == OrbState.ERROR) {
            _orbState.value = OrbState.IDLE
        }
    }

    private suspend fun handleExecutionResult(result: DeviceExecutionResult) {
        refreshDeviceState()
        when (result) {
            is DeviceExecutionResult.Executed -> {
                _orbState.value = OrbState.EXECUTING
                _lastResultMessage.value = listOfNotNull(result.message, result.detail).joinToString(" ")
                delay(1200)
                if (_orbState.value == OrbState.EXECUTING) {
                    _orbState.value = OrbState.IDLE
                }
            }

            is DeviceExecutionResult.NeedsConfirmation -> {
                _orbState.value = OrbState.CONFIRMING
                _pendingConfirmation.value = result
                _lastResultMessage.value = result.description
            }

            is DeviceExecutionResult.PermissionRequired -> {
                _orbState.value = OrbState.ERROR
                _errorMessage.value = result.rationale
                result.settingsTarget?.let { target ->
                    _settingsPrompt.value = SettingsActionPrompt(
                        target = target,
                        label = "Open ${result.title}",
                        detail = result.rationale
                    )
                }
            }

            is DeviceExecutionResult.Unsupported -> {
                _orbState.value = OrbState.ERROR
                _errorMessage.value = result.explanation
                result.suggestedSettingsTarget?.let { target ->
                    _settingsPrompt.value = SettingsActionPrompt(
                        target = target,
                        label = "Open ${prettySettingsLabel(target)}",
                        detail = result.explanation
                    )
                }
            }

            is DeviceExecutionResult.Failed -> {
                _orbState.value = OrbState.ERROR
                _errorMessage.value = result.message
                result.suggestedSettingsTarget?.let { target ->
                    _settingsPrompt.value = SettingsActionPrompt(
                        target = target,
                        label = "Open ${prettySettingsLabel(target)}",
                        detail = result.message
                    )
                }
            }
        }
    }

    private fun prettySettingsLabel(target: String): String = when (target) {
        "wifi" -> "Wi-Fi Settings"
        "bluetooth" -> "Bluetooth Settings"
        "mobile_network" -> "Mobile Network Settings"
        "internet" -> "Internet Panel"
        "airplane_mode" -> "Airplane Mode Settings"
        "display", "dark_mode" -> "Display Settings"
        "sound" -> "Sound Settings"
        "notifications" -> "Notification Settings"
        "write_settings" -> "Modify System Settings"
        "overlay" -> "Display Over Other Apps"
        "accessibility" -> "Accessibility Settings"
        "device_admin" -> "Device Admin Activation"
        "battery_optimization" -> "Battery Optimization Settings"
        "dnd_policy" -> "Do Not Disturb Access"
        "notification_listener" -> "Notification Listener Settings"
        "app_details" -> "App Settings"
        else -> "Android Settings"
    }

    private companion object {
        const val TAG = "DeviceControlViewModel"
    }
}
