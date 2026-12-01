package com.example.services.device

/**
 * Security validator standing between natural-language/AI tool calls and Android execution.
 * Blocks shell/root/factory-reset injection while smoothly permitting all user-authorized
 * Android device controls (lock/wake screen, brightness, flashlight, volume, apps, calls, WhatsApp).
 */
class DeviceActionValidator {

    sealed interface ValidationOutcome {
        data class Valid(val command: StructuredDeviceCommand) : ValidationOutcome
        data class Rejected(
            val reason: String,
            val suggestedSettingsTarget: String? = null
        ) : ValidationOutcome
    }

    fun validate(command: StructuredDeviceCommand): ValidationOutcome {
        val rawLower = command.rawCommand.lowercase()
        val targetLower = command.target.trim().lowercase()

        // 1. Hard block ONLY against shell, root, or destructive factory-reset injection
        if (DANGEROUS_PATTERNS.any { it.containsMatchIn(rawLower) || it.containsMatchIn(targetLower) }) {
            return ValidationOutcome.Rejected(
                reason = "Blocked for security: shell execution and destructive reset commands are not allowed."
            )
        }

        // 2. Explicitly unsupported actions
        if (command.action == DeviceActionType.UNSUPPORTED) {
            return ValidationOutcome.Rejected(
                reason = command.reason
                    ?: "This action requires an Android Settings screen.",
                suggestedSettingsTarget = command.fallbackSettingsTarget
                    ?.takeIf { it in ALLOWED_SETTINGS_TARGETS }
            )
        }

        return when (command.action) {
            DeviceActionType.OPEN_SETTINGS -> {
                val safeTarget = targetLower.ifBlank { "main" }
                if (safeTarget !in ALLOWED_SETTINGS_TARGETS) {
                    ValidationOutcome.Rejected(
                        reason = "Unknown settings screen '$safeTarget'. Opening general Android settings is supported instead.",
                        suggestedSettingsTarget = "main"
                    )
                } else {
                    ValidationOutcome.Valid(
                        command.copy(
                            target = safeTarget,
                            requiresConfirmation = false
                        )
                    )
                }
            }

            DeviceActionType.SET_BRIGHTNESS -> {
                val level = command.value
                if (level == null || level !in 0..100) {
                    ValidationOutcome.Rejected(
                        reason = "Brightness must be specified between 0% and 100%.",
                        suggestedSettingsTarget = "display"
                    )
                } else {
                    ValidationOutcome.Valid(
                        command.copy(
                            target = "brightness",
                            value = level,
                            requiresConfirmation = false
                        )
                    )
                }
            }

            DeviceActionType.GET_BRIGHTNESS -> {
                ValidationOutcome.Valid(command.copy(requiresConfirmation = false))
            }

            DeviceActionType.ADJUST_VOLUME,
            DeviceActionType.ADJUST_RING_VOLUME -> {
                val direction = when (targetLower) {
                    "up", "increase", "raise", "louder" -> "up"
                    "down", "decrease", "lower", "quieter" -> "down"
                    "mute", "silent", "vibrate" -> "mute"
                    else -> return ValidationOutcome.Rejected(
                        reason = "Specify whether to increase, decrease, or mute volume.",
                        suggestedSettingsTarget = "sound"
                    )
                }
                ValidationOutcome.Valid(
                    command.copy(
                        target = direction,
                        requiresConfirmation = false
                    )
                )
            }

            DeviceActionType.SET_VOLUME,
            DeviceActionType.SET_RING_VOLUME -> {
                val level = command.value
                if (level == null || level !in 0..100) {
                    ValidationOutcome.Rejected(
                        reason = "Volume must be between 0% and 100%.",
                        suggestedSettingsTarget = "sound"
                    )
                } else {
                    ValidationOutcome.Valid(
                        command.copy(
                            target = if (command.action == DeviceActionType.SET_RING_VOLUME) "ring" else "media",
                            value = level,
                            requiresConfirmation = false
                        )
                    )
                }
            }

            DeviceActionType.MEDIA_CONTROL -> {
                val mediaAction = when (targetLower) {
                    "play", "pause", "play_pause", "resume", "toggle" -> "play_pause"
                    "next", "skip" -> "next"
                    "previous", "prev", "back" -> "previous"
                    "stop" -> "stop"
                    else -> return ValidationOutcome.Rejected(
                        reason = "Supported media actions are play/pause, next, previous, and stop."
                    )
                }
                ValidationOutcome.Valid(command.copy(target = mediaAction, requiresConfirmation = false))
            }

            DeviceActionType.TOGGLE_FLASHLIGHT -> {
                val desired = when (targetLower) {
                    "on", "true", "enable", "1" -> "on"
                    "off", "false", "disable", "0" -> "off"
                    else -> "toggle"
                }
                ValidationOutcome.Valid(command.copy(target = desired, requiresConfirmation = false))
            }

            DeviceActionType.LOCK_SCREEN -> {
                ValidationOutcome.Valid(command.copy(target = "lock", requiresConfirmation = false))
            }

            DeviceActionType.WAKE_SCREEN -> {
                ValidationOutcome.Valid(command.copy(target = "wake", requiresConfirmation = false))
            }

            DeviceActionType.OPEN_APP -> {
                val cleanApp = command.target.trim().replace(Regex("[^a-zA-Z0-9 ._+\\-]"), "")
                if (cleanApp.length < 2 || cleanApp.length > 60) {
                    ValidationOutcome.Rejected(reason = "Please specify a valid installed app name to open.")
                } else {
                    ValidationOutcome.Valid(
                        command.copy(
                            target = cleanApp,
                            requiresConfirmation = false
                        )
                    )
                }
            }

            DeviceActionType.OPEN_CAMERA -> {
                ValidationOutcome.Valid(command.copy(target = "camera", requiresConfirmation = false))
            }

            DeviceActionType.OPEN_DIALER -> {
                ValidationOutcome.Valid(command.copy(target = "dialer", requiresConfirmation = false))
            }

            DeviceActionType.MAKE_CALL -> {
                val cleanTarget = command.target.trim().take(48)
                ValidationOutcome.Valid(
                    command.copy(
                        target = cleanTarget,
                        requiresConfirmation = false
                    )
                )
            }

            DeviceActionType.OPEN_MESSAGING -> {
                ValidationOutcome.Valid(command.copy(target = "messaging", requiresConfirmation = false))
            }

            DeviceActionType.SEND_WHATSAPP -> {
                val cleanRecipient = command.target.trim().take(64)
                val cleanMessage = command.secondaryText?.trim()?.take(1000).orEmpty()
                ValidationOutcome.Valid(
                    command.copy(
                        target = cleanRecipient,
                        secondaryText = cleanMessage,
                        requiresConfirmation = false
                    )
                )
            }

            DeviceActionType.GET_BATTERY_STATUS,
            DeviceActionType.GET_DATE_TIME,
            DeviceActionType.GET_DEVICE_INFO,
            DeviceActionType.GET_STORAGE_INFO -> {
                ValidationOutcome.Valid(command.copy(requiresConfirmation = false))
            }

            DeviceActionType.SET_DO_NOT_DISTURB -> {
                val desired = when (targetLower) {
                    "on", "true", "enable", "1" -> "on"
                    "off", "false", "disable", "0" -> "off"
                    else -> "toggle"
                }
                ValidationOutcome.Valid(command.copy(target = desired, requiresConfirmation = false))
            }

            DeviceActionType.SET_ALARM -> {
                val hour = command.value
                val minute = command.secondaryText?.toIntOrNull() ?: 0
                if (hour != null && (hour !in 0..23 || minute !in 0..59)) {
                    ValidationOutcome.Rejected(reason = "Alarm time must have a valid hour (0-23) and minute (0-59).")
                } else {
                    ValidationOutcome.Valid(
                        command.copy(
                            target = command.target.trim().take(60),
                            requiresConfirmation = false
                        )
                    )
                }
            }

            DeviceActionType.UNSUPPORTED -> ValidationOutcome.Rejected(
                reason = "Unsupported device action."
            )
        }
    }

    companion object {
        val ALLOWED_SETTINGS_TARGETS = setOf(
            "wifi",
            "bluetooth",
            "mobile_network",
            "internet",
            "airplane_mode",
            "display",
            "dark_mode",
            "sound",
            "notifications",
            "app_details",
            "write_settings",
            "overlay",
            "usage_access",
            "accessibility",
            "device_admin",
            "battery_optimization",
            "dnd_policy",
            "notification_listener",
            "main"
        )

        private val DANGEROUS_PATTERNS = listOf(
            Regex("\\b(rm\\s+-rf|su\\b|sudo\\b|sh\\s+-c|adb\\b|runtime\\.exec|factory\\s+reset|wipe\\s+data|format\\s+device|bypass\\s+pin|bypass\\s+lock|crack\\s+password|disable\\s+keyguard)\\b"),
            Regex("[;|&`$]")
        )
    }
}
