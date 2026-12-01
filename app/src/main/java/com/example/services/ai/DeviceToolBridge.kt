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
 * Single source of truth for all 31 Android Device Control, Screen Vision, and
 * Permission-Based Multi-Step UI Automation Function Calling tool declarations.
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

    // Screen Vision, Accessibility Automation, System Shades, Contacts, Gallery & Multi-App Flows (16)
    const val TOOL_CAPTURE_SCREEN = "capture_screen"
    const val TOOL_CLICK_TEXT = "click_text"
    const val TOOL_INPUT_TEXT = "input_text"
    const val TOOL_SCROLL_SCREEN = "scroll_screen"
    const val TOOL_GO_BACK = "go_back"
    const val TOOL_GO_HOME = "go_home"
    const val TOOL_OPEN_NOTIFICATIONS = "open_notifications"
    const val TOOL_OPEN_QUICK_SETTINGS = "open_quick_settings"
    const val TOOL_TAKE_SCREENSHOT = "take_screenshot"
    const val TOOL_SEARCH_CONTACT = "search_contact"
    const val TOOL_SEARCH_PHOTOS = "search_photos"
    const val TOOL_SHARE_PHOTO = "share_photo"
    const val TOOL_AUTOMATE_WHATSAPP = "automate_whatsapp_message"
    const val TOOL_AUTOMATE_YOUTUBE = "automate_youtube"
    const val TOOL_AUTOMATE_INSTAGRAM = "automate_instagram"
    const val TOOL_UI_AUTOMATION_ACTION = "ui_automation_action"

    /**
     * Tools with external or destructive side effects that must NEVER be blindly re-executed
     * automatically during network-timeout fallback or retry loops.
     */
    val SENSITIVE_SIDE_EFFECT_TOOLS: Set<String> = setOf(
        TOOL_AUTOMATE_WHATSAPP,
        TOOL_SEND_WHATSAPP_MESSAGE,
        TOOL_MAKE_PHONE_CALL,
        TOOL_SHARE_PHOTO,
        TOOL_CLICK_TEXT,
        TOOL_INPUT_TEXT,
        TOOL_LOCK_SCREEN,
        TOOL_AUTOMATE_YOUTUBE,
        TOOL_AUTOMATE_INSTAGRAM,
        TOOL_UI_AUTOMATION_ACTION,
        TOOL_TAKE_SCREENSHOT
    )

    const val DEVICE_TOOLS_SYSTEM_DIRECTIVE =
        "You are a permission-based, multi-step Android AI UI automation agent with 33 verified native device, Screen Vision, and Accessibility tools: " +
            "capture_screen, click_text, input_text, scroll_screen, go_back, go_home, open_notifications, open_quick_settings, take_screenshot, " +
            "search_contact, make_phone_call, automate_whatsapp_message, send_whatsapp_message, automate_youtube, automate_instagram, ui_automation_action, " +
            "search_photos, share_photo, open_app, open_camera, open_settings, lock_screen, wake_screen, toggle_flashlight, " +
            "set_brightness, get_brightness, adjust_volume, toggle_wifi, toggle_bluetooth, toggle_airplane_mode, " +
            "get_battery_status, get_storage_info, and get_device_info. " +
            "AGENT PLANNING, OBSERVE-ACT-VERIFY & SAFETY RULES (ENGLISH, HINDI, HINGLISH): " +
            "1. Plan multi-step tasks immediately, execute safe reversible steps via the Observe -> Act -> Verify loop, inspect the screen via capture_screen when needed, and verify every important outcome before reporting completion. " +
            "2. NEVER claim an action succeeded unless the tool returned status='executed' with verified confirmation. If a tool returns permission_required, unsupported, unavailable, ambiguous_target, not_found, or failed, stop and report honestly. " +
            "2b. DIRECT EXECUTION FOR SAFE ACTIONS: Execute safe reversible actions IMMEDIATELY without asking 'Should I proceed?' — including flashlight, brightness, volume, battery/storage/device status, opening apps/camera/settings, scrolling, Back/Home, notifications/quick settings, screenshots, Instagram search/profile/follow/like/reels, YouTube search/play/pause/like/fullscreen/seek/next, and screen lock/wake. Only pause to ask when an Android permission is missing, multiple targets are ambiguous, or the action is genuinely sensitive/destructive below. " +
            "2c. STATE-AWARE SOCIAL & MEDIA CONTROLS: Never blindly toggle an already-liked post off, never unfollow when asked to follow, and never unsubscribe when asked to subscribe. Report clearly if already liked, already followed, or already subscribed. " +
            "3. EXPLICIT CONFIRMATION REQUIRED FOR SENSITIVE ACTIONS: " +
            "- WhatsApp (automate_whatsapp_message / send_whatsapp_message): NEVER pass confirmed=true or auto_send=true until the user explicitly confirms the resolved recipient name, phone number, and exact message text. Never invent message text the user did not provide. " +
            "- Phone calls (make_phone_call): NEVER pass confirmed=true until the user explicitly confirms the contact name and phone number. If multiple contacts match, ask the user to choose one. " +
            "- Photo sharing (share_photo): NEVER pass confirmed=true until the user explicitly confirms which photo and destination app to share to. " +
            "- YouTube Subscribe (automate_youtube): NEVER pass subscribe_confirmed=true until the user explicitly confirms subscribing to that channel (or explicitly asked in the current command to subscribe to the active channel). " +
            "- Destructive deletions, bulk/account deletion, or sensitive UI buttons (click_text on payment, purchase, delete, send, subscribe, sign out, account security): NEVER pass confirmed_sensitive=true without explicit user approval. System permission dialogs can NEVER be auto-clicked. " +
            "4. LOCK SCREEN LIMITATIONS: Android does not allow bypassing PIN, pattern, password, or biometric lock. If the user asks to unlock the phone, call wake_screen to show the lock screen and politely ask them to unlock normally before continuing. " +
            "5. PRIVACY: Never request or read passwords, OTPs, card numbers, CVVs, or banking screens; if capture_screen reports a protected/FLAG_SECURE or sensitive financial screen, inform the user honestly. " +
            "6. Reply warmly, concisely, and naturally in the user's language (English, Hindi, or Hinglish)."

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
        TOOL_OPEN_NOTIFICATIONS,
        TOOL_OPEN_QUICK_SETTINGS,
        TOOL_TAKE_SCREENSHOT,
        TOOL_SEARCH_CONTACT,
        TOOL_SEARCH_PHOTOS,
        TOOL_SHARE_PHOTO,
        TOOL_AUTOMATE_WHATSAPP,
        TOOL_AUTOMATE_YOUTUBE,
        TOOL_AUTOMATE_INSTAGRAM,
        TOOL_UI_AUTOMATION_ACTION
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
     * Firebase AI Logic SDK tool declarations (all 31 tools).
     */
    fun firebaseAiTools(): List<Tool> {
        val declarations = listOf(
            FunctionDeclaration(
                name = TOOL_CAPTURE_SCREEN,
                description = "Inspect the current Android screen on demand: returns sanitized foreground app context, visible text, clickable buttons, input fields, scrollable containers, and attaches a live visual screenshot when authorized (respects FLAG_SECURE and privacy redaction).",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_CLICK_TEXT,
                description = "Tap a visible UI element in the current foreground app via Accessibility. Prefers exact unique matches, rejects ambiguous targets, and requires explicit user confirmation for sensitive actions (pay, buy, delete, send, subscribe, sign out).",
                parameters = mapOf(
                    "target" to Schema.string(description = "Exact visible text, content description, or button label to tap."),
                    "occurrence_index" to Schema.integer(description = "Optional 0-based index only when disambiguating multiple matches after user or screen inspection."),
                    "confirmed_sensitive" to Schema.boolean(description = "Must remain false unless the user explicitly confirmed tapping a sensitive button (payment, delete, send, subscribe, account security).")
                ),
                optionalParameters = listOf("occurrence_index", "confirmed_sensitive")
            ),
            FunctionDeclaration(
                name = TOOL_INPUT_TEXT,
                description = "Type text into a visible editable field on screen (never password fields), and optionally press Search/Enter.",
                parameters = mapOf(
                    "text" to Schema.string(description = "Exact text to enter into the input field."),
                    "field_hint" to Schema.string(description = "Optional hint or label of the target input box (e.g., 'Search', 'Message')."),
                    "submit" to Schema.boolean(description = "Defaults to false. True only to trigger Search/IME Enter after typing.")
                ),
                optionalParameters = listOf("field_hint", "submit")
            ),
            FunctionDeclaration(
                name = TOOL_SCROLL_SCREEN,
                description = "Scroll or swipe the current Android screen vertically or horizontally.",
                parameters = mapOf(
                    "direction" to Schema.enumeration(
                        values = SCROLL_DIRECTIONS,
                        description = "Swipe direction: down, up, left, right, next, or previous."
                    )
                )
            ),
            FunctionDeclaration(
                name = TOOL_GO_BACK,
                description = "Press the Android Back navigation button globally via Accessibility.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_GO_HOME,
                description = "Navigate to the Android Home screen globally via Accessibility.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_NOTIFICATIONS,
                description = "Open the Android notification shade via Accessibility.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_QUICK_SETTINGS,
                description = "Open Android Quick Settings via Accessibility.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_TAKE_SCREENSHOT,
                description = "Take a native Android system screenshot (Android 9+ with Accessibility enabled).",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_SEARCH_CONTACT,
                description = "Search saved Android Contacts by specific name or phone digits (returns up to 5 matching names and phone numbers; never dumps the full contact book).",
                parameters = mapOf(
                    "query" to Schema.string(description = "Contact name or partial phone digits (minimum 2 characters).")
                )
            ),
            FunctionDeclaration(
                name = TOOL_SEARCH_PHOTOS,
                description = "Search recent photos in Android Gallery via scoped MediaStore by folder, filename, date, or 'latest'. Returns content:// URIs only.",
                parameters = mapOf(
                    "query" to Schema.string(description = "Keyword such as 'latest', 'Camera', 'Screenshots', or filename."),
                    "limit" to Schema.integer(description = "Maximum number of photo matches to return (1 to 8).")
                ),
                optionalParameters = listOf("query", "limit")
            ),
            FunctionDeclaration(
                name = TOOL_SHARE_PHOTO,
                description = "Share a Gallery photo (scoped content:// URI) to WhatsApp, Instagram, Telegram, or another app. Requires explicit user confirmation before opening the share target.",
                parameters = mapOf(
                    "photo_uri" to Schema.string(description = "Scoped content:// URI from search_photos (optional if query is provided)."),
                    "query" to Schema.string(description = "Keyword such as 'latest' if photo_uri is omitted."),
                    "target_app" to Schema.string(description = "Destination app such as 'whatsapp', 'instagram', 'telegram', or 'gmail'."),
                    "caption" to Schema.string(description = "Optional caption provided by the user."),
                    "confirmed" to Schema.boolean(description = "Defaults to false. Set true ONLY after the user explicitly confirmed sharing this photo.")
                ),
                optionalParameters = listOf("photo_uri", "query", "target_app", "caption", "confirmed")
            ),
            FunctionDeclaration(
                name = TOOL_AUTOMATE_WHATSAPP,
                description = "Prepare and (only after explicit user confirmation) send a WhatsApp message. Resolves contact safely, detects ambiguous contacts, previews recipient + message, and defaults auto_send and confirmed to false.",
                parameters = mapOf(
                    "recipient" to Schema.string(description = "Contact name or phone number."),
                    "message" to Schema.string(description = "Exact message text provided by the user."),
                    "auto_send" to Schema.boolean(description = "Defaults to false. Set true ONLY when confirmed=true and user asked to send."),
                    "confirmed" to Schema.boolean(description = "Defaults to false. Set true ONLY after the user explicitly confirmed recipient, phone number, and message preview.")
                ),
                optionalParameters = listOf("auto_send", "confirmed")
            ),
            FunctionDeclaration(
                name = TOOL_AUTOMATE_YOUTUBE,
                description = "Full state-aware YouTube UI automation: open YouTube, search videos, open top or Nth result, verify playback, play/pause/resume, state-aware like (never unlikes), state-aware subscribe (never unsubscribes), fullscreen, seek timestamp, or next video.",
                parameters = mapOf(
                    "query" to Schema.string(description = "Optional video title, topic, or channel name to search on YouTube (omit when controlling the currently open video)."),
                    "auto_play" to Schema.boolean(description = "Defaults to true when query is given. Opens matching video result and verifies playback."),
                    "result_index" to Schema.integer(description = "Optional 1-based result index to open from search results (e.g., 2 for second video)."),
                    "action" to Schema.enumeration(
                        values = listOf("play", "pause", "resume", "next", "fullscreen", "like", "subscribe", "search_only"),
                        description = "Optional player/channel control action to perform on YouTube."
                    ),
                    "seek_seconds" to Schema.integer(description = "Optional timestamp in seconds to seek to in the current YouTube video."),
                    "like" to Schema.boolean(description = "Defaults to false. True to like the current or opened video (never unlikes if already liked)."),
                    "subscribe" to Schema.boolean(description = "Defaults to false. True if the user requested subscribing to the channel."),
                    "subscribe_confirmed" to Schema.boolean(description = "Defaults to false. Set true ONLY when user explicitly confirmed or explicitly requested subscribing.")
                ),
                optionalParameters = listOf("query", "auto_play", "result_index", "action", "seek_seconds", "like", "subscribe", "subscribe_confirmed")
            ),
            FunctionDeclaration(
                name = TOOL_AUTOMATE_INSTAGRAM,
                description = "Full Observe-Act-Verify Instagram UI automation: launch Instagram, search a username/person, detect ambiguous profile matches instead of guessing, verify opened profile identity, follow/unfollow (state-aware, never blindly toggles), like current post/reel, open reels, next reel, open profile, or open followers.",
                parameters = mapOf(
                    "search_query" to Schema.string(description = "Optional person name or @username to search on Instagram."),
                    "action" to Schema.enumeration(
                        values = listOf("open", "search", "follow", "unfollow", "like", "reels", "next_reel", "open_profile", "open_followers"),
                        description = "Instagram action to perform."
                    ),
                    "open_top_profile" to Schema.boolean(description = "Defaults to true when search_query is set. Opens the best unambiguous matching profile.")
                ),
                optionalParameters = listOf("search_query", "action", "open_top_profile")
            ),
            FunctionDeclaration(
                name = TOOL_UI_AUTOMATION_ACTION,
                description = "Generic verified UI automation helper for long-press, slider seek, safe benign dialog dismissal, toggling visible Settings switches, launching official Android app uninstall flow, or targeted reversible delete flow (irreversible/bulk delete always asks confirmation).",
                parameters = mapOf(
                    "action" to Schema.enumeration(
                        values = listOf("long_press", "seek_slider", "dismiss_safe_dialog", "toggle_setting", "uninstall_app", "delete_item"),
                        description = "The reusable UI automation action to execute."
                    ),
                    "target" to Schema.string(description = "Target element text, setting name (e.g., 'Bluetooth'), or app name to uninstall."),
                    "enable" to Schema.boolean(description = "Optional desired on/off state for toggle_setting."),
                    "progress_percent" to Schema.integer(description = "0 to 100 progress percentage for seek_slider."),
                    "confirmed_destructive" to Schema.boolean(description = "Defaults to false. Must stay false unless user explicitly confirmed a destructive deletion.")
                ),
                optionalParameters = listOf("target", "enable", "progress_percent", "confirmed_destructive")
            ),
            FunctionDeclaration(
                name = TOOL_LOCK_SCREEN,
                description = "Lock the Android device screen using supported Accessibility Global Action or Device Administrator.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_WAKE_SCREEN,
                description = "Wake the Android screen and show the lock screen or assistant. Cannot bypass PIN, pattern, password, or biometric authentication.",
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
                description = "Set the Android phone screen brightness to a specific percentage from 0 to 100 (requires Modify System Settings) and verify the updated value.",
                parameters = mapOf(
                    "percent" to Schema.integer(description = "Target screen brightness percentage from 0 to 100.")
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
                description = "Open the official Android Wi-Fi / Internet connectivity panel (Android restricts apps from toggling Wi-Fi directly).",
                parameters = mapOf(
                    "enable" to Schema.boolean(description = "True to turn Wi-Fi on, false to turn Wi-Fi off, or omit to toggle.")
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_BLUETOOTH,
                description = "Open the official Android Bluetooth settings screen so the user can toggle Bluetooth safely.",
                parameters = mapOf(
                    "enable" to Schema.boolean(description = "True to turn Bluetooth on, false to turn Bluetooth off, or omit to toggle.")
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_TOGGLE_AIRPLANE_MODE,
                description = "Open Android Airplane Mode settings (Android prohibits third-party apps from toggling Airplane Mode directly).",
                parameters = mapOf(
                    "enable" to Schema.boolean(description = "True to enable Airplane Mode, false to disable, or omit to toggle.")
                ),
                optionalParameters = listOf("enable")
            ),
            FunctionDeclaration(
                name = TOOL_GET_BATTERY_STATUS,
                description = "Read real-time Android battery percentage, charging status, and power source.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_GET_STORAGE_INFO,
                description = "Read real-time available and total internal Storage (GB) and RAM (GB).",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_GET_DEVICE_INFO,
                description = "Read Android device model, OS version, RAM, and local date/time.",
                parameters = emptyMap()
            ),
            FunctionDeclaration(
                name = TOOL_OPEN_APP,
                description = "Launch an installed Android application by name and verify the launch when Accessibility is enabled.",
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
                description = "Resolve a contact or phone number and place a call (ACTION_CALL when CALL_PHONE is granted, otherwise ACTION_DIAL) ONLY after explicit user confirmation. Detects ambiguous contacts and verifies speakerphone state.",
                parameters = mapOf(
                    "contact_name" to Schema.string(description = "Saved contact name to look up."),
                    "phone_number" to Schema.string(description = "Phone number digits to dial if calling by number."),
                    "speakerphone" to Schema.boolean(description = "Defaults to false. True to request verified speakerphone routing."),
                    "confirmed" to Schema.boolean(description = "Defaults to false. Set true ONLY after the user explicitly confirmed the contact name and number.")
                ),
                optionalParameters = listOf("contact_name", "phone_number", "speakerphone", "confirmed")
            ),
            FunctionDeclaration(
                name = TOOL_SEND_WHATSAPP_MESSAGE,
                description = "Draft or prepare a WhatsApp message to a phone number or contact. Requires explicit confirmation (confirmed=true) before opening WhatsApp.",
                parameters = mapOf(
                    "recipient" to Schema.string(description = "Recipient phone number or contact name."),
                    "message" to Schema.string(description = "Exact message text provided by the user."),
                    "confirmed" to Schema.boolean(description = "Defaults to false. Set true ONLY after the user explicitly confirmed recipient and message preview.")
                ),
                optionalParameters = listOf("recipient", "message", "confirmed")
            )
        )
        return listOf(Tool.functionDeclarations(declarations))
    }

    /**
     * Direct REST API v1beta `tools` JSON array for user-supplied API keys (all 31 tools).
     */
    fun restToolsJsonArray(): JSONArray {
        val declarations = JSONArray().apply {
            put(
                buildRestDeclaration(
                    name = TOOL_CAPTURE_SCREEN,
                    description = "Inspect the current Android screen on demand: returns sanitized foreground app context, visible text, clickable buttons, input fields, scrollable containers, and attaches a live visual screenshot when authorized."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_CLICK_TEXT,
                    description = "Tap a visible UI element in the current foreground app via Accessibility. Prefers exact unique matches, rejects ambiguous targets, and requires explicit confirmation for sensitive buttons.",
                    properties = mapOf(
                        "target" to jsonParam("STRING", "Exact visible text, content description, or button label to tap."),
                        "occurrence_index" to jsonParam("INTEGER", "Optional 0-based index only when disambiguating multiple matches."),
                        "confirmed_sensitive" to jsonParam("BOOLEAN", "Defaults to false. True only after user explicitly confirmed tapping a sensitive button.")
                    ),
                    required = listOf("target")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_INPUT_TEXT,
                    description = "Type text into a visible editable field on screen (never password fields), and optionally trigger Search/Enter.",
                    properties = mapOf(
                        "text" to jsonParam("STRING", "Exact text to enter into the input field."),
                        "field_hint" to jsonParam("STRING", "Optional hint or label of the target input box."),
                        "submit" to jsonParam("BOOLEAN", "Defaults to false. True only to trigger Search/Enter after typing.")
                    ),
                    required = listOf("text")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SCROLL_SCREEN,
                    description = "Scroll or swipe the current Android screen vertically or horizontally.",
                    properties = mapOf(
                        "direction" to jsonEnumParam(SCROLL_DIRECTIONS, "Swipe direction.")
                    ),
                    required = listOf("direction")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GO_BACK,
                    description = "Press the Android Back navigation button globally via Accessibility."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GO_HOME,
                    description = "Navigate to the Android Home screen globally via Accessibility."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_OPEN_NOTIFICATIONS,
                    description = "Open the Android notification shade via Accessibility."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_OPEN_QUICK_SETTINGS,
                    description = "Open Android Quick Settings via Accessibility."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TAKE_SCREENSHOT,
                    description = "Take a native Android system screenshot (Android 9+ with Accessibility enabled)."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SEARCH_CONTACT,
                    description = "Search saved Android Contacts by specific name or phone digits (minimum 2 characters, up to 5 matches).",
                    properties = mapOf(
                        "query" to jsonParam("STRING", "Contact name or partial phone digits.")
                    ),
                    required = listOf("query")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SEARCH_PHOTOS,
                    description = "Search recent photos in Android Gallery via scoped MediaStore by folder, filename, date, or 'latest'.",
                    properties = mapOf(
                        "query" to jsonParam("STRING", "Keyword such as 'latest', 'Camera', 'Screenshots', or filename."),
                        "limit" to jsonParam("INTEGER", "Maximum number of photo matches to return (1 to 8).")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SHARE_PHOTO,
                    description = "Share a Gallery photo (scoped content:// URI) to WhatsApp, Instagram, Telegram, or another app after explicit user confirmation.",
                    properties = mapOf(
                        "photo_uri" to jsonParam("STRING", "Scoped content:// URI from search_photos."),
                        "query" to jsonParam("STRING", "Keyword such as 'latest' if photo_uri is omitted."),
                        "target_app" to jsonParam("STRING", "Destination app such as 'whatsapp', 'instagram', or 'telegram'."),
                        "caption" to jsonParam("STRING", "Optional caption provided by the user."),
                        "confirmed" to jsonParam("BOOLEAN", "Defaults to false. Set true ONLY after explicit user confirmation.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_AUTOMATE_WHATSAPP,
                    description = "Prepare and (only after explicit user confirmation) send a WhatsApp message. Resolves contacts safely and defaults auto_send and confirmed to false.",
                    properties = mapOf(
                        "recipient" to jsonParam("STRING", "Contact name or phone number."),
                        "message" to jsonParam("STRING", "Exact message text provided by the user."),
                        "auto_send" to jsonParam("BOOLEAN", "Defaults to false. Set true ONLY when confirmed=true."),
                        "confirmed" to jsonParam("BOOLEAN", "Defaults to false. Set true ONLY after explicit user confirmation.")
                    ),
                    required = listOf("recipient", "message")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_AUTOMATE_YOUTUBE,
                    description = "Full state-aware YouTube UI automation: search, open top or Nth result, verify playback, play/pause/resume, state-aware like, state-aware subscribe, fullscreen, timestamp seek, or next video.",
                    properties = mapOf(
                        "query" to jsonParam("STRING", "Optional video title, topic, or channel name to search on YouTube."),
                        "auto_play" to jsonParam("BOOLEAN", "Defaults to true when query is provided. Opens matching video and verifies playback."),
                        "result_index" to jsonParam("INTEGER", "Optional 1-based result index to open from search results (e.g., 2 for second video)."),
                        "action" to jsonEnumParam(listOf("play", "pause", "resume", "next", "fullscreen", "like", "subscribe", "search_only"), "Optional YouTube playback/channel action."),
                        "seek_seconds" to jsonParam("INTEGER", "Optional timestamp in seconds to seek to in the current video."),
                        "like" to jsonParam("BOOLEAN", "Defaults to false. True to like the video without unliking if already liked."),
                        "subscribe" to jsonParam("BOOLEAN", "Defaults to false. True if the user asked to subscribe."),
                        "subscribe_confirmed" to jsonParam("BOOLEAN", "Defaults to false. Set true ONLY after explicit user confirmation.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_AUTOMATE_INSTAGRAM,
                    description = "Full Observe-Act-Verify Instagram UI automation: launch, search, ambiguity-safe profile selection, verify profile identity, follow/unfollow, like post/reel, reels, next reel, profile, or followers.",
                    properties = mapOf(
                        "search_query" to jsonParam("STRING", "Optional person name or @username to search on Instagram."),
                        "action" to jsonEnumParam(listOf("open", "search", "follow", "unfollow", "like", "reels", "next_reel", "open_profile", "open_followers"), "Instagram action to perform."),
                        "open_top_profile" to jsonParam("BOOLEAN", "Defaults to true when search_query is provided.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_UI_AUTOMATION_ACTION,
                    description = "Generic verified UI automation helper for long-press, slider seek, safe dialog dismissal, toggling visible Settings switches, official Android uninstall flow, or targeted reversible delete flow.",
                    properties = mapOf(
                        "action" to jsonEnumParam(listOf("long_press", "seek_slider", "dismiss_safe_dialog", "toggle_setting", "uninstall_app", "delete_item"), "Reusable UI automation action."),
                        "target" to jsonParam("STRING", "Target text, setting name, or app name."),
                        "enable" to jsonParam("BOOLEAN", "Optional desired on/off state for toggle_setting."),
                        "progress_percent" to jsonParam("INTEGER", "0 to 100 progress percentage for seek_slider."),
                        "confirmed_destructive" to jsonParam("BOOLEAN", "Defaults to false. True only after explicit user confirmation for destructive delete.")
                    ),
                    required = listOf("action")
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_LOCK_SCREEN,
                    description = "Lock the Android device screen using supported Accessibility Global Action or Device Administrator."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_WAKE_SCREEN,
                    description = "Wake the Android screen and show the lock screen or assistant. Cannot bypass device lock credentials."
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
                    description = "Set the Android phone screen brightness to a specific percentage from 0 to 100 and verify the result.",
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
                    description = "Open the official Android Wi-Fi / Internet connectivity panel.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to turn Wi-Fi on, false to turn Wi-Fi off.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TOGGLE_BLUETOOTH,
                    description = "Open the official Android Bluetooth settings screen.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to turn Bluetooth on, false to turn Bluetooth off.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_TOGGLE_AIRPLANE_MODE,
                    description = "Open Android Airplane Mode settings.",
                    properties = mapOf(
                        "enable" to jsonParam("BOOLEAN", "True to enable Airplane Mode, false to disable.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_BATTERY_STATUS,
                    description = "Read real-time Android battery percentage, charging status, and power source."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_STORAGE_INFO,
                    description = "Read real-time available and total internal Storage (GB) and RAM (GB)."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_GET_DEVICE_INFO,
                    description = "Read Android device model, OS version, RAM, and local date/time."
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_OPEN_APP,
                    description = "Launch an installed Android application by name and verify when Accessibility is enabled.",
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
                    description = "Resolve a contact or phone number and place a call (or open dialer) ONLY after explicit user confirmation.",
                    properties = mapOf(
                        "contact_name" to jsonParam("STRING", "Saved contact name to look up."),
                        "phone_number" to jsonParam("STRING", "Phone number digits to dial."),
                        "speakerphone" to jsonParam("BOOLEAN", "Defaults to false. True to request verified speakerphone routing."),
                        "confirmed" to jsonParam("BOOLEAN", "Defaults to false. Set true ONLY after explicit user confirmation.")
                    )
                )
            )
            put(
                buildRestDeclaration(
                    name = TOOL_SEND_WHATSAPP_MESSAGE,
                    description = "Draft or prepare a WhatsApp message to a phone number or contact after explicit user confirmation.",
                    properties = mapOf(
                        "recipient" to jsonParam("STRING", "Recipient phone number or contact name."),
                        "message" to jsonParam("STRING", "Exact message text provided by the user."),
                        "confirmed" to jsonParam("BOOLEAN", "Defaults to false. Set true ONLY after explicit user confirmation.")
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
