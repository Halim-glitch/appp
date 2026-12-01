package com.example.services.device

import android.util.Log
import com.example.data.model.UserPreferences
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Parses natural-language voice or text prompts into a strict, predefined
 * [StructuredDeviceCommand].
 *
 * Uses a fast deterministic local parser first (instant, offline-capable), and
 * optionally consults Gemini via Firebase AI Logic with a strict JSON responseSchema
 * for natural-language phrasing that looks like a device command.
 *
 * Returns `null` when the input is a normal conversational question rather than
 * a device command.
 */
class VoiceCommandParser(
    private val enableGeminiFallback: Boolean = true
) {

    suspend fun parse(
        input: String,
        modelId: String = UserPreferences.DEFAULT_GEMINI_MODEL
    ): StructuredDeviceCommand? {
        val cleaned = input.trim()
        if (cleaned.isEmpty()) return null

        // 1. Fast deterministic local parsing (handles English & Hinglish commands instantly)
        parseLocally(cleaned)?.let { return it }

        // 2. If enabled and the utterance contains device-action cues, ask Gemini for strict structured JSON
        if (enableGeminiFallback && looksLikeDeviceIntent(cleaned)) {
            parseWithGeminiSchema(cleaned, modelId)?.let { return it }
        }

        return null
    }

    fun parseLocally(rawInput: String, callsign: String = "Nova"): StructuredDeviceCommand? {
        val trimmed = rawInput.trim()
        val normalized = stripWakePhrase(trimmed, callsign).lowercase()
        if (normalized.isEmpty()) return null

        // --- LOCK & WAKE SCREEN ---
        if (Regex("\\b(lock\\s+(my\\s+|the\\s+)?(phone|screen|device)|phone\\s+lock\\s+kar|screen\\s+lock\\s+kar)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.LOCK_SCREEN,
                target = "lock"
            )
        }
        if (Regex("\\b(wake\\s+(up|my\\s+phone|screen)|unlock\\s+(my\\s+|the\\s+)?(phone|screen|device))\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.WAKE_SCREEN,
                target = "wake"
            )
        }

        // --- FLASHLIGHT / TORCH ---
        if (Regex("\\b(flashlight|torch|flash\\s+light)\\b").containsMatchIn(normalized)) {
            val mode = when {
                Regex("\\b(off|disable|band|close|stop)\\b").containsMatchIn(normalized) -> "off"
                Regex("\\b(on|enable|chalu|start|open)\\b").containsMatchIn(normalized) -> "on"
                else -> "toggle"
            }
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.TOGGLE_FLASHLIGHT,
                target = mode
            )
        }

        // --- CONNECTIVITY TOGGLES (Open Official Android Panels/Settings Directly) ---
        if (Regex("\\b(turn\\s+on|turn\\s+off|enable|disable|toggle|switch\\s+on|switch\\s+off|band\\s+kar|chalu\\s+kar)\\b").containsMatchIn(normalized)) {
            when {
                normalized.contains("wi-fi") || normalized.contains("wifi") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "internet"
                )
                normalized.contains("bluetooth") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "bluetooth"
                )
                normalized.contains("airplane") || normalized.contains("flight mode") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "airplane_mode"
                )
                normalized.contains("mobile data") || normalized.contains("cellular") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "mobile_network"
                )
                normalized.contains("dark mode") || normalized.contains("dark theme") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "dark_mode"
                )
            }
        }

        // --- CONNECTIVITY & SYSTEM SETTINGS ---
        if (normalized.contains("settings") || normalized.contains("setting") || normalized.startsWith("open ") || normalized.startsWith("kholo ")) {
            when {
                normalized.contains("bluetooth") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "bluetooth"
                )
                normalized.contains("wi-fi") || normalized.contains("wifi") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "wifi"
                )
                normalized.contains("mobile network") || normalized.contains("cellular") || normalized.contains("mobile data") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "mobile_network"
                )
                normalized.contains("internet") || normalized.contains("connectivity") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "internet"
                )
                normalized.contains("airplane") || normalized.contains("flight mode") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "airplane_mode"
                )
                normalized.contains("dark mode") || normalized.contains("dark theme") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "dark_mode"
                )
                normalized.contains("display settings") || normalized.contains("screen settings") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "display"
                )
                normalized.contains("sound settings") || normalized.contains("audio settings") || normalized.contains("volume settings") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "sound"
                )
                normalized.contains("notification settings") -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "notifications"
                )
                normalized == "open settings" || normalized == "settings" || normalized == "open android settings" -> return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "main"
                )
            }
        }

        // --- DISPLAY & BRIGHTNESS (Safe: execute directly, only ask for WRITE_SETTINGS permission if missing) ---
        if (normalized.contains("brightness")) {
            val number = extractPercentNumber(normalized)
            return when {
                number != null -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.SET_BRIGHTNESS,
                    target = "brightness",
                    value = number,
                    requiresConfirmation = false
                )
                Regex("\\b(max|maximum|full|high)\\b").containsMatchIn(normalized) -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.SET_BRIGHTNESS,
                    target = "brightness",
                    value = 100,
                    requiresConfirmation = false
                )
                Regex("\\b(low|dim|min|minimum)\\b").containsMatchIn(normalized) -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.SET_BRIGHTNESS,
                    target = "brightness",
                    value = 25,
                    requiresConfirmation = false
                )
                Regex("\\b(what|tell|check|current|read|show|kitna)\\b").containsMatchIn(normalized) -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.GET_BRIGHTNESS,
                    target = "brightness"
                )
                else -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "display"
                )
            }
        }

        // --- AUDIO & MEDIA VOLUME (Safe: execute directly) ---
        if (normalized.contains("volume") || normalized.contains("sound level")) {
            val number = extractPercentNumber(normalized)
            return when {
                number != null -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.SET_VOLUME,
                    target = "media",
                    value = number
                )
                Regex("\\b(increase|up|raise|louder|boost|badha|zyada)\\b").containsMatchIn(normalized) -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.ADJUST_VOLUME,
                    target = "up"
                )
                Regex("\\b(decrease|down|lower|quieter|reduce|kam)\\b").containsMatchIn(normalized) -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.ADJUST_VOLUME,
                    target = "down"
                )
                Regex("\\b(mute|silent|zero)\\b").containsMatchIn(normalized) -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.ADJUST_VOLUME,
                    target = "mute",
                    requiresConfirmation = false
                )
                else -> StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_SETTINGS,
                    target = "sound"
                )
            }
        }

        // --- MEDIA PLAYBACK ---
        when {
            Regex("\\b(pause|resume|play)\\s+(music|media|song|track|playback)\\b").containsMatchIn(normalized) -> {
                return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.MEDIA_CONTROL,
                    target = "play_pause"
                )
            }
            Regex("\\b(next|skip)\\s+(song|track|music|media)\\b").containsMatchIn(normalized) -> {
                return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.MEDIA_CONTROL,
                    target = "next"
                )
            }
            Regex("\\b(previous|last)\\s+(song|track|music|media)\\b").containsMatchIn(normalized) -> {
                return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.MEDIA_CONTROL,
                    target = "previous"
                )
            }
            Regex("\\bstop\\s+(music|media|playback)\\b").containsMatchIn(normalized) -> {
                return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.MEDIA_CONTROL,
                    target = "stop"
                )
            }
        }

        // --- SYSTEM INFORMATION ---
        if (Regex("\\b(battery|charging|charge level)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.GET_BATTERY_STATUS,
                target = "battery"
            )
        }
        if (Regex("\\b(what time|current time|time is it|what date|today'?s date|current date|aaj ki date|kya time)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.GET_DATE_TIME,
                target = "date_time"
            )
        }
        if (Regex("\\b(device model|phone model|which phone|device info|android version)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.GET_DEVICE_INFO,
                target = "device_info"
            )
        }
        if (Regex("\\b(storage|free space|available space|disk space|memory left)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.GET_STORAGE_INFO,
                target = "storage"
            )
        }

        // --- APPLICATIONS (Camera, Dialer, Messaging, Installed Apps) ---
        if (Regex("\\b(open|launch|start)\\s+(the\\s+)?camera\\b").containsMatchIn(normalized) || normalized == "camera") {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.OPEN_CAMERA,
                target = "camera"
            )
        }
        if (Regex("\\b(open|launch)\\s+(the\\s+)?(dialer|phone|phone app|keypad)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.OPEN_DIALER,
                target = "dialer",
                requiresConfirmation = false
            )
        }
        if (Regex("\\b(open|launch)\\s+(the\\s+)?(messages|messaging|sms|text messages)\\b").containsMatchIn(normalized)) {
            return StructuredDeviceCommand(
                rawCommand = trimmed,
                action = DeviceActionType.OPEN_MESSAGING,
                target = "messaging",
                requiresConfirmation = false
            )
        }

        val openAppMatch = Regex("^(?:open|launch|start)\\s+([a-z0-9][a-z0-9 .+\\-]{1,40})$").find(normalized)
        if (openAppMatch != null) {
            val candidate = openAppMatch.groupValues[1]
                .removeSuffix(" app")
                .removePrefix("the ")
                .trim()
            if (candidate.isNotBlank()) {
                return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_APP,
                    target = candidate
                )
            }
        }

        val hindiOpenMatch = Regex("^([a-z0-9][a-z0-9 .+\\-]{1,35})\\s+(?:kholo|khol\\s+do|chalu\\s+karo|open\\s+karo)$").find(normalized)
        if (hindiOpenMatch != null) {
            val candidate = hindiOpenMatch.groupValues[1]
                .removeSuffix(" app")
                .trim()
            if (candidate.isNotBlank() &&
                !candidate.contains(" ") &&
                candidate !in setOf("settings", "setting", "camera", "wifi", "bluetooth", "flashlight", "torch")
            ) {
                return StructuredDeviceCommand(
                    rawCommand = trimmed,
                    action = DeviceActionType.OPEN_APP,
                    target = candidate
                )
            }
        }

        return null
    }

    private suspend fun parseWithGeminiSchema(
        rawCommand: String,
        modelId: String
    ): StructuredDeviceCommand? {
        return try {
            val responseSchema = Schema.obj(
                properties = mapOf(
                    "is_device_command" to Schema.boolean(),
                    "action" to Schema.enumeration(
                        values = DeviceActionType.entries.map { it.wireId }
                    ),
                    "target" to Schema.string(),
                    "value" to Schema.integer(),
                    "requires_confirmation" to Schema.boolean(),
                    "fallback_settings_target" to Schema.string(),
                    "reason" to Schema.string()
                ),
                optionalProperties = listOf("target", "value", "fallback_settings_target", "reason")
            )

            val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelId,
                generationConfig = generationConfig {
                    temperature = 0.0f
                    maxOutputTokens = 256
                    responseMimeType = "application/json"
                    this.responseSchema = responseSchema
                },
                systemInstruction = content {
                    text(
                        """
                        You are Nova AI's strict Android intent classifier.
                        Decide if the user message is an Android device control request or a general chat question.
                        If it is a general question, set is_device_command=false and action="unsupported".
                        If it is a device command, map it ONLY to the predefined enum actions.
                        Valid open_settings targets: wifi, bluetooth, mobile_network, internet, airplane_mode, display, dark_mode, sound, notifications, main.
                        For direct toggles restricted by Android (turning Wi-Fi/Bluetooth/Airplane Mode on or off directly), set action="unsupported" and set fallback_settings_target to the matching settings screen.
                        Never output shell commands or code.
                        """.trimIndent()
                    )
                }
            )

            val response = withTimeoutOrNull(8_000L) {
                model.generateContent(rawCommand)
            } ?: return null

            val jsonText = response.text?.trim() ?: return null
            parseStructuredJson(rawCommand, jsonText)
        } catch (e: Exception) {
            Log.w(TAG, "Gemini structured intent parsing skipped/failed: ${e.localizedMessage}")
            null
        }
    }

    internal fun parseStructuredJson(rawCommand: String, jsonText: String): StructuredDeviceCommand? {
        return try {
            val obj = JSONObject(jsonText)
            if (!obj.optBoolean("is_device_command", false)) return null
            val action = DeviceActionType.fromWireId(obj.optString("action")) ?: return null
            val target = obj.optString("target", "").trim()
            val value = if (obj.has("value") && !obj.isNull("value")) obj.optInt("value") else null
            val requiresConfirmation = obj.optBoolean("requires_confirmation", false)
            val fallback = obj.optString("fallback_settings_target", "").trim().ifBlank { null }
            val reason = obj.optString("reason", "").trim().ifBlank { null }

            StructuredDeviceCommand(
                rawCommand = rawCommand,
                action = action,
                target = target,
                value = value,
                requiresConfirmation = requiresConfirmation,
                fallbackSettingsTarget = fallback,
                reason = reason
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns true ONLY when [command] is a clean, unambiguous, safe single-step local action
     * that can execute instantly on-device without waiting for a cloud LLM round-trip.
     * Multi-step instructions (e.g., "open YouTube and play AI news", "message Rahul") always
     * return false so they route to Gemini's full 31-tool agent.
     */
    fun isSafeSingleStepFastPath(rawInput: String, command: StructuredDeviceCommand): Boolean {
        if (command.requiresConfirmation) return false
        val lower = rawInput.lowercase()
        val multiStepMarkers = listOf(
            " and ", " aur ", " then ", " phir ", " after ", " karke ", " message ", " send ",
            " bhejo", " call ", " play ", " chalao", " search ", " subscribe", " follow",
            " unfollow", " like ", " reel", " shorts", " video", " channel", " profile",
            " followers", " delete", " uninstall", " hatao", " seek", " minute", " fullscreen",
            " full screen", " share ", " photo", " screen", " par ", " pe ", " mein "
        )
        if (multiStepMarkers.any { lower.contains(it) }) return false

        return when (command.action) {
            DeviceActionType.TOGGLE_FLASHLIGHT,
            DeviceActionType.SET_BRIGHTNESS,
            DeviceActionType.GET_BRIGHTNESS,
            DeviceActionType.ADJUST_VOLUME,
            DeviceActionType.SET_VOLUME,
            DeviceActionType.ADJUST_RING_VOLUME,
            DeviceActionType.SET_RING_VOLUME,
            DeviceActionType.MEDIA_CONTROL,
            DeviceActionType.GET_BATTERY_STATUS,
            DeviceActionType.GET_DATE_TIME,
            DeviceActionType.GET_DEVICE_INFO,
            DeviceActionType.GET_STORAGE_INFO,
            DeviceActionType.OPEN_CAMERA,
            DeviceActionType.OPEN_SETTINGS,
            DeviceActionType.OPEN_DIALER,
            DeviceActionType.OPEN_MESSAGING,
            DeviceActionType.OPEN_APP,
            DeviceActionType.LOCK_SCREEN,
            DeviceActionType.WAKE_SCREEN -> true
            else -> false
        }
    }

    private fun stripWakePhrase(input: String, callsign: String = "Nova"): String {
        val escapedCallsign = Regex.escape(callsign.trim().ifBlank { "Nova" })
        val wakeRegex = Regex(
            "^(?:(?:hey|ok|okay|hi|hello)\\s+(?:$escapedCallsign|nova)|$escapedCallsign|nova)[,\\s:]+",
            RegexOption.IGNORE_CASE
        )
        return input
            .replace(wakeRegex, "")
            .replace(Regex("^(please|can you|could you|kindly)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', '?', '!')
    }

    private fun extractPercentNumber(text: String): Int? {
        val match = Regex("(\\d{1,3})\\s*(%|percent|pct)?").find(text) ?: return null
        return match.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
    }

    private fun looksLikeDeviceIntent(text: String): Boolean {
        val lower = text.lowercase()
        val keywords = listOf(
            "bluetooth", "wi-fi", "wifi", "brightness", "volume", "battery",
            "storage", "settings", "camera", "dialer", "messages", "airplane",
            "dark mode", "mobile data", "open ", "launch ", "pause music", "skip song",
            "device model", "what time", "today's date"
        )
        return keywords.any { lower.contains(it) }
    }

    private companion object {
        const val TAG = "VoiceCommandParser"
    }
}
