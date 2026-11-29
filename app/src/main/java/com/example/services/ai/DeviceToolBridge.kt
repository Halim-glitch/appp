package com.example.services.ai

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
 * Structured result returned by an Android native device / automation tool via FunctionResponse.
 * May optionally carry a downscaled Base64 JPEG frame captured from live Screen Vision.
 */
data class AiToolExecutionOutput(
    val toolName: String,
    val success: Boolean,
    val status: String,
    val message: String,
    val data: Map<String, String> = emptyMap(),
    val attachedImageBase64Jpeg: String? = null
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
 * Single source of truth for all 29 Android Device Control, Live Screen Vision, and
 * Multi-Step Autonomous UI Automation Function Calling tool declarations.
 */
object NovaDeviceTools {

    // Core Hardware & System Control (17)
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

    // Live Screen Vision, Accessibility Automation, Contacts, Gallery & Multi-App Flows (12)
    const val TOOL_CAPTURE_SCREEN = "capture_screen"
    const val TOOL_CLICK_TEXT = "click_text"
    const val TOOL_INPUT_TEXT = "input_text"
    const val TOOL_SCROLL_SCREEN = "scroll_screen"
    const val TOOL_GO_BACK = "go_back"
    const val TOOL_GO_HOME = "go_home"
    const val TOOL_TAKE_SCREENSHOT = "take_screenshot"
    const val TOOL_SEARCH_CONTACT = "search_contact"
    const val TOOL_SEARCH_PHOTOS = "search_photos"
    const val TOOL_SHARE_PHOTO = "share_photo"
    const val TOOL_AUTOMATE_WHATSAPP = "automate_whatsapp_message"
    const val TOOL_AUTOMATE_YOUTUBE = "automate_youtube"

    const val DEVICE_TOOLS_SYSTEM_DIRECTIVE =
        "You have full autonomous Android phone control, live screen vision, and UI automation tools connected right now (29 tools): " +
            "capture_screen (sees foreground app, visible text/messages, clickable buttons, input fields, and live visual screenshot), " +
            "click_text, input_text, scroll_screen (up/down/left/right/next/previous), go_back, go_home, take_screenshot, " +
            "search_contact, make_phone_call (supports contact_name, phone_number, and speakerphone), " +
            "automate_whatsapp_message, send_whatsapp_message, automate_youtube (search, play video, and tap Subscribe), " +
            "search_photos, share_photo (share gallery photos to WhatsApp/Instagram/Telegram), " +
            "open_app, open_camera, open_settings, lock_screen, wake_screen, toggle_flashlight, set_brightness, get_brightness, " +
            "adjust_volume (media & ring), toggle_wifi, toggle_bluetooth, toggle_airplane_mode, get_battery_status, get_storage_info, and get_device_info. " +
            "MULTI-STEP AUTONOMOUS EXECUTION RULES: " +
            "1. Whenever the user asks (in English, Hindi, or Hinglish) to look at the screen, read a message, reply to a chat, control hardware, call a contact, " +
            "send a WhatsApp message, search/play/subscribe on YouTube, scroll Instagram reels, find/share a photo, or perform any multi-step task across apps, " +
            "IMMEDIATELY chain the appropriate tool calls step by step instead of claiming you lack access! " +
            "2. For 'Look at my screen' / 'Read this message' / 'Reply to this chat': call capture_screen first to inspect visible content; if replying, call input_text(text=..., submit=true) or click_text('Send'). " +
            "3. For 'Call <Name> on speaker': call make_phone_call(contact_name=..., speakerphone=true) (or search_contact first if ambiguous). " +
            "4. For 'Send WhatsApp message to <Name> saying <Text>': call automate_whatsapp_message(recipient=..., message=..., auto_send=true). " +
            "5. For 'Open YouTube, search <Query>, play and subscribe': call automate_youtube(query=..., auto_play=true, subscribe=true), then optionally capture_screen and click_text('Subscribe') if needed. " +
            "6. For 'Find my latest photo and share it on WhatsApp': call search_photos(query='latest') then share_photo(photo_uri=..., target_app='whatsapp'). " +
            "7. For 'Open Instagram and scroll reels': call open_app('Instagram'), then capture_screen / click_text('Reels') / scroll_screen('down'). " +
            "8. If a tool returns permission_required, calmly tell the user which permission to enable in Tools → Permissions (one tap). " +
            "9. After completing the steps, confirm the real outcome naturally, warmly, and concisely in the user's language. Never fabricate device metrics or actions that failed."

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
        TOOL_SEND_WHATSAPP_MESSAGE,
        TOOL_CAPTURE_SCREEN,
        TOOL_CLICK_TEXT,
        TOOL_INPUT_TEXT,
        TOOL_SCROLL_SCREEN,
        TOOL_GO_BACK,
        TOOL_GO_HOME,
        TOOL_TAKE_SCREENSHOT,
        TOOL_SEARCH_CONTACT,
        TOOL_SEARCH_PHOTOS,
        TOOL_SHARE_PHOTO,
        TOOL_AUTOMATE_WHATSAPP,
        TOOL_AUTOMATE_YOUTUBE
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
        "overlay",
        "device_admin",
        "battery_optimization",
        "main"
    )

    private val SCROLL_DIRECTIONS = listOf("down", "up", "left", "right", "next", "previous")

    /**
     * Firebase AI Logic SDK tool declarations (all 29 tools).
     */
    fun firebaseAiTools(): List<Tool> {
        val declarations = listOf(
            FunctionDeclaration(
                name = TOOL_CAPTURE_SCREEN,
                description = "Inspect what is currently visible on the user's Android screen: returns foreground app package, visible text/messages, clickable buttons, editable fields, and attaches a live visual screenshot when Screen Vision is active.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_CLICK_TEXT,
                description = "Tap/click a visible button, icon, tab, video, contact, or text item on the current Android screen via Accessibility.",
                parameters = mapOf(
                    "target" to Schema.string(description = "Visible text, content description, or button label to tap (e.g., 'Send', 'Subscribe', 'Search', 'Reels', 'Like')."),
                    "occurrence_index" to Schema.integer(description = "Optional 0-based index when multiple matches appear on screen.")
                ),
                optionalParameters = listOf("occurrence_index")
            ),
            FunctionDeclaration(
                name = TOOL_INPUT_TEXT,
                description = "Type text into the focused or specified input box on screen, and optionally press Send/Search.",
                parameters = mapOf(
                    "text" to Schema.string(description = "Text to enter into the input box."),
                    "field_hint" to Schema.string(description = "Optional hint/label of the input box (e.g., 'Message', 'Search')."),
                    "submit" to Schema.boolean(description = "True to automatically press Send/Search/Enter after typing.")
                ),
                optionalParameters = listOf("field_hint", "submit")
            ),
            FunctionDeclaration(
                name = TOOL_SCROLL_SCREEN,
                description = "Scroll or swipe the current Android screen (e.g., 'down' for next Instagram Reel or lower feed items, 'up' for previous).",
                parameters = mapOf(
                    "direction" to Schema.enumeration(
                        values = SCROLL_DIRECTIONS,
                        description = "Swipe direction: down, up, left, right, next, or previous."
                    )
                )
            ),
            FunctionDeclaration(
                name = TOOL_GO_BACK,
                description = "Press the Android Back navigation button globally.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_GO_HOME,
                description = "Navigate to the Android Home screen globally.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_TAKE_SCREENSHOT,
                description = "Take a native Android system screenshot of the current screen.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_SEARCH_CONTACT,
                description = "Search the user's saved Android Contacts by name or phone number.",
                parameters = mapOf(
                    "query" to Schema.string(description = "Contact name or partial phone digits to search for (e.g., 'Mom', 'Rahul').")
                )
            ),
            FunctionDeclaration(
                name = TOOL_SEARCH_PHOTOS,
                description = "Search photos in the user's Android Gallery / MediaStore by folder, filename, date, or 'latest'.",
                parameters = mapOf(
                    "query" to Schema.string(description = "Search keyword such as 'latest', 'Camera', 'Screenshots', 'WhatsApp', or filename."),
                    "limit" to Schema.integer(description = "Maximum number of photo matches to return (1 to 10).")
                ),
                optionalParameters = listOf("query", "limit")
            ),
            FunctionDeclaration(
                name = TOOL_SHARE_PHOTO,
                description = "Share a Gallery photo (by content URI or query like 'latest') directly to WhatsApp, Instagram, Telegram, or another app.",
                parameters = mapOf(
                    "photo_uri" to Schema.string(description = "Exact content:// URI from search_photos (optional if query is provided)."),
                    "query" to Schema.string(description = "Keyword such as 'latest' or folder name if photo_uri is omitted."),
                    "target_app" to Schema.string(description = "Destination app such as 'whatsapp', 'instagram', 'telegram', or 'gmail'."),
                    "caption" to Schema.string(description = "Optional caption or message to include with the shared photo.")
                ),
                optionalParameters = listOf("photo_uri", "query", "target_app", "caption")
            ),
            FunctionDeclaration(
                name = TOOL_AUTOMATE_WHATSAPP,
                description = "Autonomously resolve a contact name or phone number, open their WhatsApp chat, enter the message, and tap Send automatically via Accessibility.",
                parameters = mapOf(
                    "recipient" to Schema.string(description = "Contact name (e.g., 'Rahul', 'Mom') or phone number."),
                    "message" to Schema.string(description = "Message text to type and send."),
                    "auto_send" to Schema.boolean(description = "True (default) to automatically click Send once the chat opens.")
                ),
                optionalParameters = listOf("auto_send")
            ),
            FunctionDeclaration(
                name = TOOL_AUTOMATE_YOUTUBE,
                description = "Open YouTube, search for a channel or video query, optionally play the top video, and optionally tap the Subscribe button automatically.",
                parameters = mapOf(
                    "query" to Schema.string(description = "Video title, topic, or channel name to search on YouTube."),
                    "auto_play" to Schema.boolean(description = "True to automatically open/play the top matching video or channel."),
                    "subscribe" to Schema.boolean(description = "True to automatically find and tap the Subscribe button.")
                ),
                optionalParameters = listOf("auto_play", "subscribe")
            ),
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
                    "enable" to Schema.boolean(description = "True to turn flashlight on, false to turn it off, or omit to toggle.")
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_SET_BRIGHTNESS,
                description = "Set the Android phone screen brightness to a specific percentage from 0 to 100.",
                parameters = mapOf(
                    "percent" to Schema.integer(description = "Target screen brightness percentage from 0 (dimmest) to 100 (brightest).")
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
                    "stream" to Schema.enumeration(values = listOf("media", "ring"), description = "Audio stream: 'media' or 'ring'."),
                    "direction" to Schema.enumeration(values = listOf("up", "down", "mute"), description = "Relative volume adjustment: 'up', 'down', or 'mute'."),
                    "percent" to Schema.integer(description = "Exact volume percentage from 0 to 100.")
                ),
                optionalParameters = listOf("stream", "direction", "percent")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_WIFI,
                description = "Toggle Wi-Fi on or off by opening the official Android Wi-Fi / Internet connectivity panel.",
                parameters = mapOf(
                    "enable" to Schema.boolean(description = "True to turn Wi-Fi on, false to turn Wi-Fi off, or omit to toggle.")
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_BLUETOOTH,
                description = "Toggle Bluetooth on or off by opening the official Android Bluetooth settings screen.",
                parameters = mapOf(
                    "enable" to Schema.boolean(description = "True to turn Bluetooth on, false to turn Bluetooth off, or omit to toggle.")
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_AIRPLANE_MODE,
                description = "Toggle Airplane / Flight Mode by opening Android Airplane Mode settings.",
                parameters = mapOf(
                    "enable" to Schema.boolean(description = "True to enable Airplane Mode, false to disable, or omit to toggle.")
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
                description = "Launch any installed Android application by name (YouTube, WhatsApp, Instagram, Telegram, Gallery, Photos, Chrome, Maps, Spotify, Gmail, Camera, Settings, etc.).",
                parameters = mapOf(
                    "app_name" to Schema.string(description = "Human-readable name of the Android app to open.")
                )
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_CAMERA,
                description = "Open the Android device Camera app.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_SETTINGS,
                description = "Open a specific Android system settings screen such as wifi, bluetooth, display, sound, notifications, airplane_mode, accessibility, overlay, device_admin, battery_optimization, or main.",
                parameters = mapOf(
                    "target" to Schema.enumeration(values = SETTINGS_TARGETS, description = "The Android settings screen to open.")
                )
            ),
            FunctionDeclaration(
                name = TOOL_MAKE_PHONE_CALL,
                description = "Call a saved contact by name or dial a phone number directly, with optional speakerphone.",
                parameters = mapOf(
                    "contact_name" to Schema.string(description = "Saved contact name to look up and call (e.g., 'Mom', 'Dad')."),
                    "phone_number" to Schema.string(description = "Phone number digits to dial if calling by number."),
                    "speakerphone" to Schema.boolean(description = "True to automatically enable speakerphone during the call.")
                ),
                optionalParameters = listOf("contact_name", "phone_number", "speakerphone")
            ),
            FunctionDeclaration(
                name = TOOL_SEND_WHATSAPP_MESSAGE,
                description = "Send or draft a WhatsApp message to a phone number or contact.",
                parameters = mapOf(
                    "recipient" to Schema.string(description = "Recipient phone number or contact name."),
                    "message" to Schema.string(description = "Message text to pre-fill in WhatsApp.")
                ),
                optionalParameters = listOf("recipient", "message")
            )
        )
        return listOf(Tool.functionDeclarations(declarations))
    }

    /**
     * Direct REST API v1beta `tools` JSON array for user-supplied API keys (all 29 tools).
     */
    fun restToolsJsonArray(): JSONArray {
        val declarations = JSONArray().apply {
            put(
                buildRestDeclaration(
                    name = TOOL_CAPTURE_SCREEN,
                    description = "Inspect what is currently visible on the user's Android screen: foreground app, visible text/messages, clickable buttons, input fields, and live visual screenshot."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_CLICK_TEXT,
                    description = "Tap/click a visible button, icon, tab, video, contact, or text item on the current Android screen via Accessibility.",
                    properties = mapOf(
                        "target" to jsonParam("STRING", "Visible text, content description, or button label to tap."),
                        "occurrence_index" to jsonParam("INTEGER", "Optional 0-based index when multiple matches appear.")
                    ),
                    required = listOf("target")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_INPUT_TEXT,
                    description = "Type text into the focused or specified input box on screen, and optionally press Send/Search.",
                    properties = mapOf(
                        "text" to jsonParam("STRING", "Text to enter into the input box."),
                        "field_hint" to jsonParam("STRING", "Optional hint/label of the input box."),
                        "submit" to jsonParam("BOOLEAN", "True to automatically press Send/Search/Enter after typing.")
                    ),
                    required = listOf("text")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SCROLL_SCREEN,
                    description = "Scroll or swipe the current Android screen (down, up, left, right, next, previous).",
                    properties = mapOf(
                        "direction" to jsonEnumParam(SCROLL_DIRECTIONS, "Swipe direction.")
                    ),
                    required = listOf("direction")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GO_BACK,
                    description = "Press the Android Back navigation button globally."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GO_HOME,
                    description = "Navigate to the Android Home screen globally."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TAKE_SCREENSHOT,
                    description = "Take a native Android system screenshot of the current screen."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SEARCH_CONTACT,
                    description = "Search the user's saved Android Contacts by name or phone number.",
                    properties = mapOf(
                        "query" to jsonParam("STRING", "Contact name or partial phone digits to search for.")
                    ),
                    required = listOf("query")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SEARCH_PHOTOS,
                    description = "Search photos in the user's Android Gallery / MediaStore by folder, filename, date, or 'latest'.",
                    properties = mapOf(
                        "query" to jsonParam("STRING", "Keyword such as 'latest', 'Camera', 'Screenshots', or filename."),
                        "limit" to jsonParam("INTEGER", "Maximum number of photo matches to return.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SHARE_PHOTO,
                    description = "Share a Gallery photo directly to WhatsApp, Instagram, Telegram, or another app.",
                    properties = mapOf(
                        "photo_uri" to jsonParam("STRING", "Exact content:// URI from search_photos."),
                        "query" to jsonParam("STRING", "Keyword such as 'latest' if photo_uri is omitted."),
                        "target_app" to jsonParam("STRING", "Destination app such as 'whatsapp', 'instagram', or 'telegram'."),
                        "caption" to jsonParam("STRING", "Optional caption to include with the photo.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_AUTOMATE_WHATSAPP,
                    description = "Autonomously resolve a contact name or phone number, open their WhatsApp chat, type the message, and tap Send automatically via Accessibility.",
                    properties = mapOf(
                        "recipient" to jsonParam("STRING", "Contact name or phone number."),
                        "message" to jsonParam("STRING", "Message text to send."),
                        "auto_send" to jsonParam("BOOLEAN", "True to click Send automatically.")
                    ),
                    required = listOf("recipient", "message")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_AUTOMATE_YOUTUBE,
                    description = "Open YouTube, search for a channel or video query, optionally play the top video, and optionally tap Subscribe.",
                    properties = mapOf(
                        "query" to jsonParam("STRING", "Video title, topic, or channel name to search on YouTube."),
                        "auto_play" to jsonParam("BOOLEAN", "True to open/play the top matching video."),
                        "subscribe" to jsonParam("BOOLEAN", "True to automatically tap Subscribe.")
                    ),
                    required = listOf("query")
                )
            )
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
                        "percent" to jsonParam("INTEGER", "Target screen brightness percentage from 0 to 100.")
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
                    description = "Launch any installed Android application by name (YouTube, WhatsApp, Instagram, Gallery, Photos, Chrome, Maps, Spotify, Gmail, Camera, Settings, etc.).",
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
                    description = "Call a saved contact by name or dial a phone number directly, with optional speakerphone.",
                    properties = mapOf(
                        "contact_name" to jsonParam("STRING", "Saved contact name to look up and call."),
                        "phone_number" to jsonParam("STRING", "Phone number digits to dial."),
                        "speakerphone" to jsonParam("BOOLEAN", "True to enable speakerphone during the call.")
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
