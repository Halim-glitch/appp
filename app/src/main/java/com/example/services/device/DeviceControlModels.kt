package com.example.services.device

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

/**
 * Strict, predefined allowlist of permitted Android device actions.
 * Gemini may only map natural language onto these identifiers; arbitrary code
 * or shell execution is strictly impossible.
 */
enum class DeviceActionType(val wireId: String, val displayName: String) {
    OPEN_SETTINGS("open_settings", "Open System Settings"),
    GET_BRIGHTNESS("get_brightness", "Read Screen Brightness"),
    SET_BRIGHTNESS("set_brightness", "Adjust Screen Brightness"),
    ADJUST_VOLUME("adjust_volume", "Adjust Media Volume"),
    SET_VOLUME("set_volume", "Set Media Volume"),
    ADJUST_RING_VOLUME("adjust_ring_volume", "Adjust Ring Volume"),
    SET_RING_VOLUME("set_ring_volume", "Set Ring Volume"),
    MEDIA_CONTROL("media_control", "Media Playback Control"),
    TOGGLE_FLASHLIGHT("toggle_flashlight", "Toggle Flashlight"),
    LOCK_SCREEN("lock_screen", "Lock Device Screen"),
    WAKE_SCREEN("wake_screen", "Wake Screen & Assistant"),
    OPEN_APP("open_app", "Launch Application"),
    OPEN_CAMERA("open_camera", "Open Camera"),
    OPEN_DIALER("open_dialer", "Open Phone Dialer"),
    MAKE_CALL("make_call", "Initiate Phone Call"),
    OPEN_MESSAGING("open_messaging", "Open Messaging App"),
    SEND_WHATSAPP("send_whatsapp", "Send WhatsApp Message"),
    GET_BATTERY_STATUS("get_battery_status", "Read Battery Status"),
    GET_DATE_TIME("get_date_time", "Read Date & Time"),
    GET_DEVICE_INFO("get_device_info", "Read Device Model"),
    GET_STORAGE_INFO("get_storage_info", "Read Storage & RAM Info"),
    SET_DO_NOT_DISTURB("set_do_not_disturb", "Toggle Do Not Disturb"),
    SET_ALARM("set_alarm", "Set Device Alarm"),
    UNSUPPORTED("unsupported", "Unsupported or Restricted Action");

    companion object {
        fun fromWireId(raw: String?): DeviceActionType? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireId == normalized }
        }
    }
}

/**
 * Structured command schema produced by VoiceCommandParser / Function Calling and validated by DeviceActionValidator.
 */
data class StructuredDeviceCommand(
    val rawCommand: String,
    val action: DeviceActionType,
    val target: String = "",
    val value: Int? = null,
    val secondaryText: String? = null,
    val requiresConfirmation: Boolean = false,
    val confirmationDescription: String = "",
    val fallbackSettingsTarget: String? = null,
    val reason: String? = null
) {
    fun intentSignature(): String {
        val parts = buildList {
            add(action.wireId)
            if (target.isNotBlank()) add(target.lowercase().take(48))
            if (value != null) add(value.toString())
        }
        return parts.joinToString(":").take(120)
    }
}

sealed interface DeviceExecutionResult {
    data class Executed(
        val action: DeviceActionType,
        val message: String,
        val detail: String? = null
    ) : DeviceExecutionResult

    data class NeedsConfirmation(
        val command: StructuredDeviceCommand,
        val description: String
    ) : DeviceExecutionResult

    data class PermissionRequired(
        val permissionId: String,
        val title: String,
        val rationale: String,
        val settingsTarget: String? = null
    ) : DeviceExecutionResult

    data class Unsupported(
        val explanation: String,
        val suggestedSettingsTarget: String? = null
    ) : DeviceExecutionResult

    data class Failed(
        val message: String,
        val suggestedSettingsTarget: String? = null
    ) : DeviceExecutionResult
}

data class DeviceStatusSnapshot(
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val chargingSource: String,
    val mediaVolumePercent: Int,
    val mediaVolumeStep: Int,
    val mediaVolumeMax: Int,
    val brightnessPercent: Int?,
    val canWriteSystemSettings: Boolean,
    val deviceModel: String,
    val androidVersion: String,
    val availableStorageGb: Double?,
    val totalStorageGb: Double?,
    val formattedTime: String,
    val formattedDate: String,
    val availableRamGb: Double? = null,
    val totalRamGb: Double? = null,
    val isAccessibilityEnabled: Boolean = false,
    val isDeviceAdminActive: Boolean = false,
    val isBatteryOptimizationIgnored: Boolean = false
)

enum class CapabilitySupportLevel {
    DIRECT_API,
    SETTINGS_REDIRECT,
    PERMISSION_REQUIRED,
    ANDROID_RESTRICTED
}

data class DeviceCapabilityItem(
    val name: String,
    val supportLevel: CapabilitySupportLevel,
    val detail: String
)

enum class PermissionAccessStatus {
    GRANTED,
    NOT_GRANTED,
    DENIED_USE_SETTINGS,
    OPTIONAL_NOT_ENABLED,
    NOT_USED_BY_DESIGN
}

data class ManagedPermissionInfo(
    val id: String,
    val title: String,
    val status: PermissionAccessStatus,
    val purpose: String,
    val instructions: String,
    val canRequestRuntime: Boolean,
    val settingsTarget: String?
)

@Keep
@IgnoreExtraProperties
data class DeviceActionRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val command: String = "",
    val parsedIntent: String = "",
    val actionAttempted: String = "",
    val resultStatus: String = STATUS_SUCCESS,
    val resultSummary: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    companion object {
        const val STATUS_SUCCESS = "success"
        const val STATUS_NEEDS_CONFIRMATION = "needs_confirmation"
        const val STATUS_PERMISSION_REQUIRED = "permission_required"
        const val STATUS_UNSUPPORTED = "unsupported"
        const val STATUS_FAILED = "failed"
        const val STATUS_CANCELLED = "cancelled"
    }
}
