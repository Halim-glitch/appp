package com.example.core.errors

import com.example.services.ai.AiErrorKind
import com.example.services.ai.AiServiceException
import com.example.services.device.PermissionManager

/**
 * Complete catalog of production runtime failure modes handled centrally across Nova AI.
 */
enum class NovaErrorType {
    MICROPHONE_DENIED,
    AUDIO_FOCUS_LOSS,
    SPEECH_RECOGNITION_FAILURE,
    TTS_FAILURE,
    NETWORK_DISCONNECTED,
    API_TIMEOUT,
    API_QUOTA_OR_RATE_LIMIT,
    ACCESSIBILITY_UNAVAILABLE,
    MEDIA_PROJECTION_DENIED,
    UNSUPPORTED_COMMAND,
    SETTINGS_PERMISSION_MISSING,
    BACKGROUND_SERVICE_BLOCKED,
    UNKNOWN
}

/**
 * Sanitized, user-facing error representation produced by [NovaErrorHandler].
 * Never contains raw stack traces, API keys, or private screen/message content.
 */
data class NovaUserError(
    val type: NovaErrorType,
    val userMessage: String,
    val isTransientStatusOnly: Boolean = false,
    val shouldAutoRetry: Boolean = false,
    val suggestedSettingsTarget: String? = null,
    val suggestedPermissionKey: String? = null
)

/**
 * Centralized error mapping & security sanitization utility for all Nova AI subsystems.
 */
object NovaErrorHandler {

    private val SECRET_LIKE_PATTERN = Regex("(AIza[0-9A-Za-z_\\-]{20,}|sk-[0-9A-Za-z]{16,}|Bearer\\s+[0-9A-Za-z._\\-]{16,})")

    fun sanitizeMessage(raw: String?, fallback: String): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return fallback
        val redacted = SECRET_LIKE_PATTERN.replace(text, "[redacted]")
        val firstLine = redacted.lineSequence().firstOrNull()?.trim().orEmpty()
        if (firstLine.startsWith("java.") || firstLine.startsWith("kotlin.") || firstLine.contains("Exception:")) {
            return fallback
        }
        return firstLine.take(220).ifBlank { fallback }
    }

    fun fromType(
        type: NovaErrorType,
        detail: String? = null,
        settingsTargetOverride: String? = null
    ): NovaUserError {
        return when (type) {
            NovaErrorType.MICROPHONE_DENIED -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Microphone permission is required for voice commands. Grant Microphone access in App Settings or type below."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false,
                suggestedSettingsTarget = settingsTargetOverride ?: "app_details",
                suggestedPermissionKey = PermissionManager.KEY_MICROPHONE
            )

            NovaErrorType.AUDIO_FOCUS_LOSS -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Voice paused while another app or call uses audio. Nova will resume automatically."
                ),
                isTransientStatusOnly = true,
                shouldAutoRetry = false
            )

            NovaErrorType.SPEECH_RECOGNITION_FAILURE -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Couldn't capture speech clearly. Tap the orb or speak again."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = true
            )

            NovaErrorType.TTS_FAILURE -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Voice playback was briefly unavailable, so the reply is shown on screen."
                ),
                isTransientStatusOnly = true,
                shouldAutoRetry = false
            )

            NovaErrorType.NETWORK_DISCONNECTED -> NovaUserError(
                type = type,
                userMessage = "You appear offline right now. On-device commands still work, or try again once connected.",
                isTransientStatusOnly = false,
                shouldAutoRetry = false
            )

            NovaErrorType.API_TIMEOUT -> NovaUserError(
                type = type,
                userMessage = "The server took too long to respond. Please try again.",
                isTransientStatusOnly = false,
                shouldAutoRetry = false
            )

            NovaErrorType.API_QUOTA_OR_RATE_LIMIT -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "API rate limit or quota reached. Please wait a moment or check your API key pool in Tools."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false
            )

            NovaErrorType.ACCESSIBILITY_UNAVAILABLE -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Enable Nova Accessibility Service in Android Settings to read screens and tap buttons automatically."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false,
                suggestedSettingsTarget = settingsTargetOverride ?: "accessibility",
                suggestedPermissionKey = PermissionManager.KEY_ACCESSIBILITY
            )

            NovaErrorType.MEDIA_PROJECTION_DENIED -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Screen Capture permission was not granted. Enable Screen Vision in Tools → Permissions to analyze screen visuals."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false,
                suggestedPermissionKey = PermissionManager.KEY_SCREEN_VISION
            )

            NovaErrorType.UNSUPPORTED_COMMAND -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Android does not allow third-party apps to perform that action directly."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false,
                suggestedSettingsTarget = settingsTargetOverride
            )

            NovaErrorType.SETTINGS_PERMISSION_MISSING -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Additional Android system permission is needed to complete this setting change."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false,
                suggestedSettingsTarget = settingsTargetOverride ?: "write_settings",
                suggestedPermissionKey = PermissionManager.KEY_WRITE_SETTINGS
            )

            NovaErrorType.BACKGROUND_SERVICE_BLOCKED -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Background voice was restricted by battery optimization. Allow Unrestricted Battery in Tools → Permissions."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false,
                suggestedSettingsTarget = settingsTargetOverride ?: "battery_optimization",
                suggestedPermissionKey = PermissionManager.KEY_BATTERY_OPTIMIZATION
            )

            NovaErrorType.UNKNOWN -> NovaUserError(
                type = type,
                userMessage = sanitizeMessage(
                    detail,
                    "Something went wrong while completing that request. Please try again."
                ),
                isTransientStatusOnly = false,
                shouldAutoRetry = false
            )
        }
    }

    fun fromThrowable(throwable: Throwable): NovaUserError {
        if (throwable is AiServiceException) {
            return when (throwable.kind) {
                AiErrorKind.NETWORK_DISCONNECTED -> fromType(NovaErrorType.NETWORK_DISCONNECTED)
                AiErrorKind.TIMEOUT -> fromType(NovaErrorType.API_TIMEOUT)
                AiErrorKind.QUOTA_EXCEEDED -> fromType(NovaErrorType.API_QUOTA_OR_RATE_LIMIT, throwable.message)
                AiErrorKind.EMPTY_MESSAGE -> fromType(NovaErrorType.UNKNOWN, "Please say or type a command first.")
                AiErrorKind.INVALID_CONFIGURATION,
                AiErrorKind.BACKEND_UNAVAILABLE -> fromType(NovaErrorType.API_QUOTA_OR_RATE_LIMIT, throwable.message)
                AiErrorKind.UNKNOWN -> fromType(NovaErrorType.UNKNOWN, throwable.message)
            }
        }
        val msg = throwable.localizedMessage?.lowercase().orEmpty()
        return when {
            throwable is SecurityException && msg.contains("notification policy") ->
                fromType(NovaErrorType.SETTINGS_PERMISSION_MISSING, "Grant Do Not Disturb access in Android Settings.", "dnd_policy")
            throwable is SecurityException && msg.contains("write_settings") ->
                fromType(NovaErrorType.SETTINGS_PERMISSION_MISSING, "Grant Modify System Settings to adjust brightness.", "write_settings")
            throwable is SecurityException ->
                fromType(NovaErrorType.SETTINGS_PERMISSION_MISSING, throwable.localizedMessage, "app_details")
            msg.contains("timeout") -> fromType(NovaErrorType.API_TIMEOUT)
            msg.contains("unable to resolve host") || msg.contains("network") -> fromType(NovaErrorType.NETWORK_DISCONNECTED)
            else -> fromType(NovaErrorType.UNKNOWN, throwable.localizedMessage)
        }
    }
}
