package com.example.services.ai

import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.StructuredDeviceCommand
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Structured result returned by an Android native device tool via FunctionResponse.
 */
data class AiToolExecutionOutput(
    val toolName: String,
    val success: Boolean,
    val status: String,
    val message: String,
    val data: Map<String, String> = emptyMap()
) {
    fun toKotlinxJsonObject(): JsonObject {
        val entries = linkedMapOf<String, JsonElement>(
            "tool" to JsonPrimitive(toolName),
            "success" to JsonPrimitive(success),
            "status" to JsonPrimitive(status),
            "message" to JsonPrimitive(message)
        )
        data.forEach { (k, v) ->
            entries[k] = JsonPrimitive(v)
        }
        return JsonObject(entries)
    }

    fun toOrgJsonObject(): JSONObject = JSONObject().apply {
        put("tool", toolName)
        put("success", success)
        put("status", status)
        put("message", message)
        data.forEach { (k, v) -> put(k, v) }
    }
}

/**
 * Provider-agnostic bridge invoked whenever the AI emits a FunctionCall targeting an Android native tool.
 */
fun interface AiToolExecutor {
    suspend fun executeTool(name: String, args: Map<String, Any?>): AiToolExecutionOutput
}

/**
 * Single source of truth for all Android Device Control Function Calling tool declarations,
 * supplying both Firebase AI Logic SDK [Tool] declarations and direct REST API v1beta JSON schemas.
 */
object NovaDeviceTools {

    const val TOOL_LOCK_SCREEN = "lock_screen"
    const val TOOL_WAKE_SCREEN = "wake_screen"
    const val TOOL_TOGGLE_FLASHLIGHT = "toggle_flashlight"
    const val TOOL_SET_BRIGHTNESS = "set_brightness"
    const val TOOL_GET_BRIGHTNESS = "get_brightness"
    const val TOOL_ADJUST_VOLUME = "adjust_volume"
    const val TOOL_TOGGLE_WIFI = "toggle_wifi"
    const val TOOL_TOGGLE_BLUETOOTH = "toggle_bluetooth"
    const val TOOL_TOGGLE_AIRPLANE_MODE = "toggle_airplane_mode"
    const val TOOL_GET_BATTERY_STATUS = "get_battery_status"
    const val TOOL_GET_STORAGE_INFO = "get_storage_info"
    const val TOOL_GET_DEVICE_INFO = "get_device_info"
    const val TOOL_OPEN_APP = "open_app"
    const val TOOL_OPEN_CAMERA = "open_camera"
    const val TOOL_OPEN_SETTINGS = "open_settings"
    const val TOOL_MAKE_PHONE_CALL = "make_phone_call"
    const val TOOL_SEND_WHATSAPP_MESSAGE = "send_whatsapp_message"

    const val DEVICE_TOOLS_SYSTEM_DIRECTIVE =
        "You have direct native Android device control tools connected right now: " +
            "lock_screen, wake_screen, toggle_flashlight, set_brightness, get_brightness, adjust_volume (media & ring), " +
            "toggle_wifi, toggle_bluetooth, toggle_airplane_mode, get_battery_status, get_storage_info (Storage & RAM), " +
            "get_device_info (model, Android version, current date & time), open_app, open_camera, open_settings, " +
            "make_phone_call, and send_whatsapp_message. " +
            "Whenever the user asks (in English, Hindi, or Hinglish) to lock or wake/unlock the phone, turn flashlight/torch on or off, " +
            "change or check brightness, adjust media or ring volume, toggle Wi-Fi/Bluetooth/Airplane Mode, check battery, check storage/RAM, " +
            "tell the current time or date, open any installed app (YouTube, WhatsApp, Camera, Settings, etc.), call a number, or draft/send a WhatsApp message, " +
            "you MUST IMMEDIATELY invoke the corresponding tool function instead of saying you don't have access to system controls. " +
            "After receiving the tool result, confirm the real outcome naturally, warmly, and concisely in the user's language. " +
            "Never fabricate device metrics—always rely strictly on the tool output."

    val ALL_TOOL_NAMES: Set<String> = setOf(
        TOOL_LOCK_SCREEN,
        TOOL_WAKE_SCREEN,
        TOOL_TOGGLE_FLASHLIGHT,
        TOOL_SET_BRIGHTNESS,
        TOOL_GET_BRIGHTNESS,
        TOOL_ADJUST_VOLUME,
        TOOL_TOGGLE_WIFI,
        TOOL_TOGGLE_BLUETOOTH,
        TOOL_TOGGLE_AIRPLANE_MODE,
        TOOL_GET_BATTERY_STATUS,
        TOOL_GET_STORAGE_INFO,
        TOOL_GET_DEVICE_INFO,
        TOOL_OPEN_APP,
        TOOL_OPEN_CAMERA,
        TOOL_OPEN_SETTINGS,
        TOOL_MAKE_PHONE_CALL,
        TOOL_SEND_WHATSAPP_MESSAGE
    )

    private val SETTINGS_TARGETS = listOf(
        "wifi",
        "bluetooth",
        "internet",
        "display",
        "dark_mode",
        "sound",
        "notifications",
        "mobile_network",
        "airplane_mode",
        "accessibility",
        "device_admin",
        "battery_optimization",
        "main"
    )

    /**
     * Firebase AI Logic SDK tool declarations.
     */
    fun firebaseAiTools(): List<Tool> {
        val declarations = listOf(
            FunctionDeclaration(
                name = TOOL_LOCK_SCREEN,
                description = "Immediately lock the Android device screen using Accessibility Global Action or Device Administrator.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_WAKE_SCREEN,
                description = "Wake up the Android screen and bring the personal assistant overlay to the front.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_FLASHLIGHT,
                description = "Turn the Android camera flashlight / torch on, off, or toggle it.",
                parameters = mapOf(
                    "enable" to Schema.boolean(
                        description = "True to turn flashlight on, false to turn it off, or omit to toggle."
                    )
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_SET_BRIGHTNESS,
                description = "Set the Android phone screen brightness to a specific percentage from 0 to 100.",
                parameters = mapOf(
                    "percent" to Schema.integer(
                        description = "Target screen brightness percentage from 0 (dimmest) to 100 (brightest)."
                    )
                )
            ),
            FunctionDeclaration(
                name = TOOL_GET_BRIGHTNESS,
                description = "Read the current Android screen brightness percentage.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_ADJUST_VOLUME,
                description = "Adjust Android media or ringtone volume up, down, mute, or set it to an exact percentage from 0 to 100.",
                parameters = mapOf(
                    "stream" to Schema.enumeration(
                        values = listOf("media", "ring"),
                        description = "Audio stream to adjust: 'media' (default) or 'ring'."
                    ),
                    "direction" to Schema.enumeration(
                        values = listOf("up", "down", "mute"),
                        description = "Relative volume adjustment: 'up', 'down', or 'mute'."
                    ),
                    "percent" to Schema.integer(
                        description = "Exact volume percentage from 0 to 100."
                    )
                ),
                optionalParameters = listOf("stream", "direction", "percent")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_WIFI,
                description = "Toggle Wi-Fi on or off by opening the official Android Wi-Fi / Internet connectivity panel.",
                parameters = mapOf(
                    "enable" to Schema.boolean(
                        description = "True to turn Wi-Fi on, false to turn Wi-Fi off, or omit to toggle."
                    )
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_BLUETOOTH,
                description = "Toggle Bluetooth on or off by opening the official Android Bluetooth settings screen.",
                parameters = mapOf(
                    "enable" to Schema.boolean(
                        description = "True to turn Bluetooth on, false to turn Bluetooth off, or omit to toggle."
                    )
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_AIRPLANE_MODE,
                description = "Toggle Airplane / Flight Mode by opening Android Airplane Mode settings.",
                parameters = mapOf(
                    "enable" to Schema.boolean(
                        description = "True to enable Airplane Mode, false to disable, or omit to toggle."
                    )
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_GET_BATTERY_STATUS,
                description = "Check real-time Android battery percentage, charging status, and charging power source.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_GET_STORAGE_INFO,
                description = "Check real-time available and total internal Storage (GB) AND available/total RAM (GB).",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_GET_DEVICE_INFO,
                description = "Read the Android device model, OS version, RAM, and exact current local time and date.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_APP,
                description = "Launch any installed Android application by name (e.g., YouTube, WhatsApp, Instagram, Telegram, Chrome, Maps, Spotify, Gmail, Clock, Calculator, Camera, Settings).",
                parameters = mapOf(
                    "app_name" to Schema.string(
                        description = "Human-readable name of the Android app to open."
                    )
                )
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_CAMERA,
                description = "Open the Android device Camera app.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_SETTINGS,
                description = "Open a specific Android system settings screen such as wifi, bluetooth, display, sound, notifications, airplane_mode, accessibility, device_admin, battery_optimization, or main.",
                parameters = mapOf(
                    "target" to Schema.enumeration(
                        values = SETTINGS_TARGETS,
                        description = "The Android settings screen to open."
                    )
                )
            ),
            FunctionDeclaration(
                name = TOOL_MAKE_PHONE_CALL,
                description = "Initiate a phone call or open the Phone Dialer pre-filled with a phone number.",
                parameters = mapOf(
                    "phone_number" to Schema.string(
                        description = "Phone number digits to dial (leave empty to open the Phone Dialer)."
                    )
                ),
                optionalParameters = listOf("phone_number")
            ),
            FunctionDeclaration(
                name = TOOL_SEND_WHATSAPP_MESSAGE,
                description = "Send or draft a WhatsApp message to a phone number or contact.",
                parameters = mapOf(
                    "recipient" to Schema.string(
                        description = "Recipient phone number (with country code if available) or contact name."
                    ),
                    "message" to Schema.string(
                        description = "Message text to pre-fill in WhatsApp."
                    )
                ),
                optionalParameters = listOf("recipient", "message")
            )
        )
        return listOf(Tool.functionDeclarations(declarations))
    }

    /**
     * Direct REST API v1beta `tools` JSON array for user-supplied API keys.
     */
    fun restToolsJsonArray(): JSONArray {
        val declarations = JSONArray().apply {
            put(
                buildRestDeclaration(
                    name = TOOL_LOCK_SCREEN,
                    description = "Immediately lock the Android device screen using Accessibility Global Action or Device Administrator."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_WAKE_SCREEN,
                    description = "Wake up the Android screen and bring the personal assistant overlay to the front."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TOGGLE_FLASHLIGHT,
                    description = "Turn the Android camera flashlight / torch on, off, or toggle it.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to turn flashlight on, false to turn it off.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SET_BRIGHTNESS,
                    description = "Set the Android phone screen brightness to a specific percentage from 0 to 100.",
                    properties = mapOf(
                        "percent" to jsonParam("INTEGER", "Target screen brightness percentage from 0 (dimmest) to 100 (brightest).")
                    ),
                    required = listOf("percent")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_BRIGHTNESS,
                    description = "Read the current Android screen brightness percentage."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_ADJUST_VOLUME,
                    description = "Adjust Android media or ringtone volume up, down, mute, or set it to an exact percentage from 0 to 100.",
                    properties = mapOf(
                        "stream" to jsonEnumParam(listOf("media", "ring"), "Audio stream: 'media' or 'ring'."),
                        "direction" to jsonEnumParam(listOf("up", "down", "mute"), "Relative volume adjustment: 'up', 'down', or 'mute'."),
                        "percent" to jsonParam("INTEGER", "Exact volume percentage from 0 to 100.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TOGGLE_WIFI,
                    description = "Toggle Wi-Fi on or off by opening the official Android Wi-Fi / Internet connectivity panel.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to turn Wi-Fi on, false to turn Wi-Fi off.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TOGGLE_BLUETOOTH,
                    description = "Toggle Bluetooth on or off by opening the official Android Bluetooth settings screen.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to turn Bluetooth on, false to turn Bluetooth off.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TOGGLE_AIRPLANE_MODE,
                    description = "Toggle Airplane / Flight Mode by opening Android Airplane Mode settings.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to enable Airplane Mode, false to disable.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_BATTERY_STATUS,
                    description = "Check real-time Android battery percentage, charging status, and charging power source."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_STORAGE_INFO,
                    description = "Check real-time available and total internal Storage (GB) AND available/total RAM (GB)."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_DEVICE_INFO,
                    description = "Read the Android device model, OS version, RAM, and exact current local time and date."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_OPEN_APP,
                    description = "Launch any installed Android application by name (YouTube, WhatsApp, Instagram, Chrome, Maps, Spotify, Gmail, Camera, Settings, etc.).",
                    properties = mapOf(
                        "app_name" to jsonParam("STRING", "Human-readable name of the Android app to open.")
                    ),
                    required = listOf("app_name")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_OPEN_CAMERA,
                    description = "Open the Android device Camera app."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_OPEN_SETTINGS,
                    description = "Open a specific Android system settings screen.",
                    properties = mapOf(
                        "target" to jsonEnumParam(SETTINGS_TARGETS, "The Android settings screen to open.")
                    ),
                    required = listOf("target")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_MAKE_PHONE_CALL,
                    description = "Initiate a phone call or open the Phone Dialer pre-filled with a phone number.",
                    properties = mapOf(
                        "phone_number" to jsonParam("STRING", "Phone number digits to dial.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SEND_WHATSAPP_MESSAGE,
                    description = "Send or draft a WhatsApp message to a phone number or contact.",
                    properties = mapOf(
                        "recipient" to jsonParam("STRING", "Recipient phone number or contact name."),
                        "message" to jsonParam("STRING", "Message text to pre-fill in WhatsApp.")
                    )
                )
            )
        }

        return JSONArray().put(
            JSONObject().put("functionDeclarations", declarations)
        )
    }

    fun restToolConfigJson(): JSONObject = JSONObject().put(
        "functionCallingConfig",
        JSONObject().put("mode", "AUTO")
    )

    private fun buildRestDeclaration(
        name: String,
        description: String,
        properties: Map<String, JSONObject> = emptyMap(),
        required: List<String> = emptyList()
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        if (properties.isNotEmpty()) {
            val propsObj = JSONObject()
            properties.forEach { (key, schema) -> propsObj.put(key, schema) }
            val paramsObj = JSONObject().apply {
                put("type", "OBJECT")
                put("properties", propsObj)
                if (required.isNotEmpty()) {
                    put("required", JSONArray(required))
                }
            }
            put("parameters", paramsObj)
        }
    }

    private fun jsonParam(type: String, description: String): JSONObject = JSONObject().apply {
        put("type", type)
        put("description", description)
    }

    private fun jsonEnumParam(values: List<String>, description: String): JSONObject = JSONObject().apply {
        put("type", "STRING")
        put("enum", JSONArray(values))
        put("description", description)
    }

    fun convertFirebaseArgs(args: Map<String, JsonElement>): Map<String, Any?> {
        return args.mapValues { (_, element) -> unwrapJsonElement(element) }
    }

    private fun unwrapJsonElement(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonPrimitive -> {
            if (element.isString) {
                element.content
            } else {
                element.booleanOrNull
                    ?: element.intOrNull
                    ?: element.doubleOrNull
                    ?: element.content
            }
        }
        is JsonArray -> element.map { unwrapJsonElement(it) }
        is JsonObject -> element.mapValues { (_, v) -> unwrapJsonElement(v) }
    }

    fun convertOrgJsonArgs(jsonObj: JSONObject?): Map<String, Any?> {
        if (jsonObj == null) return emptyMap()
        val result = linkedMapOf<String, Any?>()
        val keys = jsonObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = jsonObj.opt(key)
            result[key] = if (value == JSONObject.NULL) null else value
        }
        return result
    }
}

/**
 * Executes validated AI function calls directly against [DeviceControlRepository],
 * handling all 17 native Android device controls with real hardware & system execution.
 */
class DeviceControlToolExecutor(
    private val repository: DeviceControlRepository
) : AiToolExecutor {

    override suspend fun executeTool(
        name: String,
        args: Map<String, Any?>
    ): AiToolExecutionOutput {
        return when (name.trim().lowercase()) {
            NovaDeviceTools.TOOL_LOCK_SCREEN -> handleLockScreen()
            NovaDeviceTools.TOOL_WAKE_SCREEN -> handleWakeScreen()
            NovaDeviceTools.TOOL_TOGGLE_FLASHLIGHT -> handleToggleFlashlight(args)
            NovaDeviceTools.TOOL_SET_BRIGHTNESS -> handleSetBrightness(args)
            NovaDeviceTools.TOOL_GET_BRIGHTNESS -> handleGetBrightness()
            NovaDeviceTools.TOOL_ADJUST_VOLUME -> handleAdjustVolume(args)
            NovaDeviceTools.TOOL_TOGGLE_WIFI -> handleToggleWifi(args)
            NovaDeviceTools.TOOL_TOGGLE_BLUETOOTH -> handleToggleBluetooth(args)
            NovaDeviceTools.TOOL_TOGGLE_AIRPLANE_MODE -> handleToggleAirplaneMode(args)
            NovaDeviceTools.TOOL_GET_BATTERY_STATUS -> handleGetBatteryStatus()
            NovaDeviceTools.TOOL_GET_STORAGE_INFO -> handleGetStorageInfo()
            NovaDeviceTools.TOOL_GET_DEVICE_INFO -> handleGetDeviceInfo()
            NovaDeviceTools.TOOL_OPEN_APP -> handleOpenApp(args)
            NovaDeviceTools.TOOL_OPEN_CAMERA -> handleOpenCamera()
            NovaDeviceTools.TOOL_OPEN_SETTINGS -> handleOpenSettings(args)
            NovaDeviceTools.TOOL_MAKE_PHONE_CALL -> handleMakePhoneCall(args)
            NovaDeviceTools.TOOL_SEND_WHATSAPP_MESSAGE -> handleSendWhatsApp(args)
            else -> AiToolExecutionOutput(
                toolName = name,
                success = false,
                status = "unsupported",
                message = "Unknown device control tool '$name'."
            )
        }
    }

    private suspend fun handleLockScreen(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "lock_screen()",
            action = DeviceActionType.LOCK_SCREEN,
            target = "lock"
        )
        return when (val result = repository.processStructuredCommand(cmd, confirmed = true)) {
            is DeviceExecutionResult.Executed -> AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_LOCK_SCREEN,
                success = true,
                status = "executed",
                message = result.message
            )
            is DeviceExecutionResult.PermissionRequired -> {
                result.settingsTarget?.let { target ->
                    repository.openSettingsFallback(target, "Enable Screen Lock Permission")
                }
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_LOCK_SCREEN,
                    success = false,
                    status = "permission_required",
                    message = "${result.rationale} I opened the Settings screen so you can enable it in one tap.",
                    data = mapOf("settings_opened" to (result.settingsTarget ?: "accessibility"))
                )
            }
            else -> mapStandardResult(NovaDeviceTools.TOOL_LOCK_SCREEN, result)
        }
    }

    private suspend fun handleWakeScreen(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "wake_screen()",
            action = DeviceActionType.WAKE_SCREEN,
            target = "wake"
        )
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_WAKE_SCREEN,
            result = repository.processStructuredCommand(cmd, confirmed = true)
        )
    }

    private suspend fun handleToggleFlashlight(args: Map<String, Any?>): AiToolExecutionOutput {
        val enable = extractBoolean(args["enable"])
        val target = when (enable) {
            true -> "on"
            false -> "off"
            null -> "toggle"
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "toggle_flashlight($target)",
            action = DeviceActionType.TOGGLE_FLASHLIGHT,
            target = target
        )
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_TOGGLE_FLASHLIGHT,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = mapOf("requested_state" to target)
        )
    }

    private suspend fun handleSetBrightness(args: Map<String, Any?>): AiToolExecutionOutput {
        val percent = extractInt(args["percent"]) ?: extractInt(args["level"]) ?: extractInt(args["value"])
        if (percent == null || percent !in 0..100) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                success = false,
                status = "invalid_argument",
                message = "Brightness percentage must be a number between 0 and 100."
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "set_brightness($percent%)",
            action = DeviceActionType.SET_BRIGHTNESS,
            target = "brightness",
            value = percent
        )
        return when (val result = repository.processStructuredCommand(cmd, confirmed = true)) {
            is DeviceExecutionResult.Executed -> AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                success = true,
                status = "executed",
                message = result.message,
                data = mapOf("brightness_percent" to percent.toString())
            )
            is DeviceExecutionResult.PermissionRequired -> {
                result.settingsTarget?.let { target ->
                    repository.openSettingsFallback(target, "Grant Modify System Settings")
                }
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                    success = false,
                    status = "permission_required",
                    message = "${result.rationale} I opened Modify System Settings—enable it and try again.",
                    data = mapOf("settings_opened" to (result.settingsTarget ?: "write_settings"))
                )
            }
            else -> mapStandardResult(NovaDeviceTools.TOOL_SET_BRIGHTNESS, result)
        }
    }

    private suspend fun handleGetBrightness(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "get_brightness()",
            action = DeviceActionType.GET_BRIGHTNESS,
            target = "brightness"
        )
        val snap = repository.captureStatusSnapshot()
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_GET_BRIGHTNESS,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = buildMap {
                snap.brightnessPercent?.let { put("brightness_percent", it.toString()) }
                put("can_write_system_settings", snap.canWriteSystemSettings.toString())
            }
        )
    }

    private suspend fun handleAdjustVolume(args: Map<String, Any?>): AiToolExecutionOutput {
        val stream = args["stream"]?.toString()?.trim()?.lowercase().orEmpty()
        val isRing = stream == "ring" || stream == "ringtone" || stream == "ringer"
        val percent = extractInt(args["percent"])
        val direction = args["direction"]?.toString()?.trim()?.lowercase().orEmpty()
        val cmd = when {
            percent != null -> StructuredDeviceCommand(
                rawCommand = "adjust_volume(stream=${if (isRing) "ring" else "media"}, percent=$percent)",
                action = if (isRing) DeviceActionType.SET_RING_VOLUME else DeviceActionType.SET_VOLUME,
                target = if (isRing) "ring" else "media",
                value = percent.coerceIn(0, 100)
            )
            direction.isNotBlank() -> StructuredDeviceCommand(
                rawCommand = "adjust_volume(stream=${if (isRing) "ring" else "media"}, direction=$direction)",
                action = if (isRing) DeviceActionType.ADJUST_RING_VOLUME else DeviceActionType.ADJUST_VOLUME,
                target = direction
            )
            else -> return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_ADJUST_VOLUME,
                success = false,
                status = "invalid_argument",
                message = "Specify either direction ('up', 'down', 'mute') or percent (0-100)."
            )
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_ADJUST_VOLUME,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = mapOf("stream" to if (isRing) "ring" else "media")
        )
    }

    private suspend fun handleToggleWifi(args: Map<String, Any?>): AiToolExecutionOutput {
        val enable = extractBoolean(args["enable"])
        val intentLabel = when (enable) {
            true -> "turn Wi-Fi on"
            false -> "turn Wi-Fi off"
            null -> "toggle Wi-Fi"
        }
        val panelCmd = StructuredDeviceCommand(
            rawCommand = "toggle_wifi($enable)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = "internet"
        )
        var result = repository.processStructuredCommand(panelCmd, confirmed = true)
        if (result !is DeviceExecutionResult.Executed) {
            result = repository.processStructuredCommand(
                panelCmd.copy(target = "wifi"),
                confirmed = true
            )
        }
        return if (result is DeviceExecutionResult.Executed) {
            AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_WIFI,
                success = true,
                status = "settings_opened",
                message = "Opened the Wi-Fi & Internet panel so you can $intentLabel in one tap.",
                data = mapOf("requested_state" to (enable?.toString() ?: "toggle"))
            )
        } else {
            mapStandardResult(NovaDeviceTools.TOOL_TOGGLE_WIFI, result)
        }
    }

    private suspend fun handleToggleBluetooth(args: Map<String, Any?>): AiToolExecutionOutput {
        val enable = extractBoolean(args["enable"])
        val intentLabel = when (enable) {
            true -> "turn Bluetooth on"
            false -> "turn Bluetooth off"
            null -> "toggle Bluetooth"
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "toggle_bluetooth($enable)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = "bluetooth"
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        return if (result is DeviceExecutionResult.Executed) {
            AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_BLUETOOTH,
                success = true,
                status = "settings_opened",
                message = "Opened Bluetooth Settings so you can $intentLabel in one tap.",
                data = mapOf("requested_state" to (enable?.toString() ?: "toggle"))
            )
        } else {
            mapStandardResult(NovaDeviceTools.TOOL_TOGGLE_BLUETOOTH, result)
        }
    }

    private suspend fun handleToggleAirplaneMode(args: Map<String, Any?>): AiToolExecutionOutput {
        val enable = extractBoolean(args["enable"])
        val intentLabel = when (enable) {
            true -> "turn Airplane Mode on"
            false -> "turn Airplane Mode off"
            null -> "toggle Airplane Mode"
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "toggle_airplane_mode($enable)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = "airplane_mode"
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        return if (result is DeviceExecutionResult.Executed) {
            AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_AIRPLANE_MODE,
                success = true,
                status = "settings_opened",
                message = "Opened Airplane Mode settings so you can $intentLabel in one tap.",
                data = mapOf("requested_state" to (enable?.toString() ?: "toggle"))
            )
        } else {
            mapStandardResult(NovaDeviceTools.TOOL_TOGGLE_AIRPLANE_MODE, result)
        }
    }

    private suspend fun handleGetBatteryStatus(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "get_battery_status()",
            action = DeviceActionType.GET_BATTERY_STATUS,
            target = "battery"
        )
        val snap = repository.captureStatusSnapshot()
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_GET_BATTERY_STATUS,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = buildMap {
                snap.batteryPercent?.let { put("battery_percent", it.toString()) }
                put("is_charging", snap.isCharging.toString())
                put("charging_source", snap.chargingSource)
            }
        )
    }

    private suspend fun handleGetStorageInfo(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "get_storage_info()",
            action = DeviceActionType.GET_STORAGE_INFO,
            target = "storage"
        )
        val snap = repository.captureStatusSnapshot()
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_GET_STORAGE_INFO,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = buildMap {
                snap.availableStorageGb?.let { put("available_storage_gb", it.toString()) }
                snap.totalStorageGb?.let { put("total_storage_gb", it.toString()) }
                snap.availableRamGb?.let { put("available_ram_gb", it.toString()) }
                snap.totalRamGb?.let { put("total_ram_gb", it.toString()) }
            }
        )
    }

    private suspend fun handleGetDeviceInfo(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "get_device_info()",
            action = DeviceActionType.GET_DEVICE_INFO,
            target = "device"
        )
        val snap = repository.captureStatusSnapshot()
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_GET_DEVICE_INFO,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = buildMap {
                put("device_model", snap.deviceModel)
                put("android_version", snap.androidVersion)
                put("local_time", snap.formattedTime)
                put("local_date", snap.formattedDate)
                snap.availableRamGb?.let { put("available_ram_gb", it.toString()) }
                snap.totalRamGb?.let { put("total_ram_gb", it.toString()) }
            }
        )
    }

    private suspend fun handleOpenApp(args: Map<String, Any?>): AiToolExecutionOutput {
        val rawApp = (args["app_name"] ?: args["appName"] ?: args["target"] ?: args["name"])
            ?.toString()?.trim().orEmpty()
        if (rawApp.isEmpty()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_APP,
                success = false,
                status = "invalid_argument",
                message = "Please specify the name of the Android app to open."
            )
        }
        val normalized = rawApp.lowercase()
        val cmd = when {
            normalized == "camera" -> StructuredDeviceCommand(
                rawCommand = "open_app(camera)",
                action = DeviceActionType.OPEN_CAMERA,
                target = "camera"
            )
            normalized == "settings" || normalized == "android settings" -> StructuredDeviceCommand(
                rawCommand = "open_app(settings)",
                action = DeviceActionType.OPEN_SETTINGS,
                target = "main"
            )
            normalized == "wifi" || normalized == "wi-fi" -> StructuredDeviceCommand(
                rawCommand = "open_app(wifi)",
                action = DeviceActionType.OPEN_SETTINGS,
                target = "wifi"
            )
            normalized == "bluetooth" -> StructuredDeviceCommand(
                rawCommand = "open_app(bluetooth)",
                action = DeviceActionType.OPEN_SETTINGS,
                target = "bluetooth"
            )
            else -> StructuredDeviceCommand(
                rawCommand = "open_app($rawApp)",
                action = DeviceActionType.OPEN_APP,
                target = rawApp
            )
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_APP,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = mapOf("app_name" to rawApp)
        )
    }

    private suspend fun handleOpenCamera(): AiToolExecutionOutput {
        val cmd = StructuredDeviceCommand(
            rawCommand = "open_camera()",
            action = DeviceActionType.OPEN_CAMERA,
            target = "camera"
        )
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_CAMERA,
            result = repository.processStructuredCommand(cmd, confirmed = true)
        )
    }

    private suspend fun handleOpenSettings(args: Map<String, Any?>): AiToolExecutionOutput {
        val target = args["target"]?.toString()?.trim()?.lowercase().orEmpty().ifBlank { "main" }
        val cmd = StructuredDeviceCommand(
            rawCommand = "open_settings($target)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = target
        )
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_SETTINGS,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = mapOf("target" to target)
        )
    }

    private suspend fun handleMakePhoneCall(args: Map<String, Any?>): AiToolExecutionOutput {
        val number = (args["phone_number"] ?: args["number"] ?: args["phone"] ?: args["target"])
            ?.toString()?.trim().orEmpty()
        val cmd = StructuredDeviceCommand(
            rawCommand = "make_phone_call($number)",
            action = DeviceActionType.MAKE_CALL,
            target = number
        )
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = mapOf("phone_number" to number)
        )
    }

    private suspend fun handleSendWhatsApp(args: Map<String, Any?>): AiToolExecutionOutput {
        val recipient = (args["recipient"] ?: args["phone_number"] ?: args["contact"] ?: "")
            .toString().trim()
        val message = (args["message"] ?: args["text"] ?: "").toString().trim()
        val cmd = StructuredDeviceCommand(
            rawCommand = "send_whatsapp_message($recipient)",
            action = DeviceActionType.SEND_WHATSAPP,
            target = recipient,
            secondaryText = message
        )
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_SEND_WHATSAPP_MESSAGE,
            result = repository.processStructuredCommand(cmd, confirmed = true),
            extraData = mapOf(
                "recipient" to recipient,
                "message_preview" to message.take(80)
            )
        )
    }

    private fun mapStandardResult(
        toolName: String,
        result: DeviceExecutionResult,
        extraData: Map<String, String> = emptyMap()
    ): AiToolExecutionOutput = when (result) {
        is DeviceExecutionResult.Executed -> AiToolExecutionOutput(
            toolName = toolName,
            success = true,
            status = "executed",
            message = listOfNotNull(result.message, result.detail).joinToString(" "),
            data = extraData
        )
        is DeviceExecutionResult.PermissionRequired -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = "permission_required",
            message = result.rationale,
            data = extraData
        )
        is DeviceExecutionResult.Unsupported -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = "unsupported",
            message = result.explanation,
            data = extraData
        )
        is DeviceExecutionResult.Failed -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = "failed",
            message = result.message,
            data = extraData
        )
        is DeviceExecutionResult.NeedsConfirmation -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = "needs_confirmation",
            message = result.description,
            data = extraData
        )
    }

    private fun extractInt(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> value.toInt()
        is Double -> value.toInt()
        is Float -> value.toInt()
        is Number -> value.toInt()
        is String -> value.trim().removeSuffix("%").toDoubleOrNull()?.toInt()
        else -> null
    }

    private fun extractBoolean(value: Any?): Boolean? = when (value) {
        is Boolean -> value
        is String -> when (value.trim().lowercase()) {
            "true", "on", "enable", "1" -> true
            "false", "off", "disable", "0" -> false
            else -> null
        }
        else -> null
    }
}
