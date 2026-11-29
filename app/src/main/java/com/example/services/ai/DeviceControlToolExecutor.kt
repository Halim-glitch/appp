package com.example.services.ai

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.util.Base64
import com.example.services.device.ContactsLookupHelper
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.MediaGalleryHelper
import com.example.services.device.NovaAccessibilityService
import com.example.services.device.ScreenVisionCaptureService
import com.example.services.device.StructuredDeviceCommand
import kotlinx.coroutines.delay

/**
 * Executes all 29 validated AI function calls against native Android APIs:
 * - Core hardware & system controls via [DeviceControlRepository]
 * - Real-time Screen Vision ([ScreenVisionCaptureService] + [NovaAccessibilityService] UI tree)
 * - Autonomous Accessibility UI control (click, type, scroll, back, home, screenshot)
 * - Native Contacts lookup & direct speakerphone calls
 * - MediaStore Gallery photo search & direct sharing to WhatsApp/Instagram/Telegram
 * - High-reliability multi-step WhatsApp & YouTube autonomous workflows
 */
class DeviceControlToolExecutor(
    private val repository: DeviceControlRepository,
    private val appContext: Context? = null
) : AiToolExecutor {

    override suspend fun executeTool(
        name: String,
        args: Map<String, Any?>
    ): AiToolExecutionOutput {
        return when (name.trim().lowercase()) {
            NovaDeviceTools.TOOL_CAPTURE_SCREEN -> handleCaptureScreen()
            NovaDeviceTools.TOOL_CLICK_TEXT -> handleClickText(args)
            NovaDeviceTools.TOOL_INPUT_TEXT -> handleInputText(args)
            NovaDeviceTools.TOOL_SCROLL_SCREEN -> handleScrollScreen(args)
            NovaDeviceTools.TOOL_GO_BACK -> handleGoBack()
            NovaDeviceTools.TOOL_GO_HOME -> handleGoHome()
            NovaDeviceTools.TOOL_TAKE_SCREENSHOT -> handleTakeScreenshot()
            NovaDeviceTools.TOOL_SEARCH_CONTACT -> handleSearchContact(args)
            NovaDeviceTools.TOOL_SEARCH_PHOTOS -> handleSearchPhotos(args)
            NovaDeviceTools.TOOL_SHARE_PHOTO -> handleSharePhoto(args)
            NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP -> handleAutomateWhatsApp(args)
            NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE -> handleAutomateYouTube(args)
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

    private suspend fun handleCaptureScreen(): AiToolExecutionOutput {
        val uiSnapshot = NovaAccessibilityService.captureUiTreeSummary(maxNodes = 150)
        val screenFrame = if (ScreenVisionCaptureService.isActive()) {
            ScreenVisionCaptureService.captureLatestScreenFrame()
        } else {
            null
        }
        val frameBase64 = screenFrame?.jpegBytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }

        if (uiSnapshot == null && frameBase64 == null) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CAPTURE_SCREEN,
                success = false,
                status = "permission_required",
                message = "To see and read your screen, enable Accessibility Service or Screen Vision in Tools → Permissions.",
                data = mapOf("required_permissions" to "accessibility,screen_vision")
            )
        }

        val uiText = uiSnapshot?.toCompactPromptText().orEmpty()
        val data = buildMap {
            put("foreground_package", uiSnapshot?.foregroundPackage.orEmpty().ifBlank { "unknown" })
            put("visual_frame_attached", (frameBase64 != null).toString())
            if (uiText.isNotBlank()) {
                put("ui_tree", uiText.take(3200))
            }
            if (uiSnapshot != null) {
                put("clickable_count", uiSnapshot.clickableItems.size.toString())
                put("editable_count", uiSnapshot.editableFields.size.toString())
            }
        }
        val summaryMsg = buildString {
            append("Captured live screen context")
            if (uiSnapshot != null) {
                append(" (${uiSnapshot.foregroundPackage.ifBlank { "active app" }}, ${uiSnapshot.visibleTexts.size} visible text items)")
            }
            if (frameBase64 != null) {
                append(" with live visual frame attached")
            }
            append(".")
        }

        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_CAPTURE_SCREEN,
            success = true,
            status = "executed",
            message = summaryMsg,
            data = data,
            attachedImageBase64Jpeg = frameBase64
        )
    }

    private suspend fun handleClickText(args: Map<String, Any?>): AiToolExecutionOutput {
        val target = (args["target"] ?: args["text"] ?: args["label"] ?: "").toString().trim()
        val occurrence = extractInt(args["occurrence_index"]) ?: 0
        if (target.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
                success = false,
                status = "invalid_argument",
                message = "Please specify the visible label or button text to tap."
            )
        }
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
                success = false,
                status = "permission_required",
                message = "Accessibility Service is required to tap buttons automatically. Enable it in Tools → Permissions."
            )
        }
        val res = NovaAccessibilityService.clickByTextOrDescription(target, occurrence)
        if (res.success) {
            delay(650L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
            success = res.success,
            status = if (res.success) "executed" else "not_found",
            message = res.message,
            data = buildMap {
                put("requested_target", target)
                res.matchedLabel?.let { put("matched_label", it) }
            }
        )
    }

    private suspend fun handleInputText(args: Map<String, Any?>): AiToolExecutionOutput {
        val text = (args["text"] ?: args["value"] ?: "").toString()
        val hint = args["field_hint"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val submit = extractBoolean(args["submit"]) ?: false
        if (text.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
                success = false,
                status = "invalid_argument",
                message = "Text to input cannot be empty."
            )
        }
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
                success = false,
                status = "permission_required",
                message = "Accessibility Service is required to type text automatically. Enable it in Tools → Permissions."
            )
        }
        val res = NovaAccessibilityService.inputText(text = text, targetFieldHint = hint, autoClickSubmit = submit)
        if (res.success) {
            delay(500L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
            success = res.success,
            status = if (res.success) "executed" else "failed",
            message = res.message,
            data = mapOf("submitted" to submit.toString())
        )
    }

    private suspend fun handleScrollScreen(args: Map<String, Any?>): AiToolExecutionOutput {
        val direction = (args["direction"] ?: "down").toString().trim().lowercase()
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SCROLL_SCREEN,
                success = false,
                status = "permission_required",
                message = "Accessibility Service is required to scroll screens automatically. Enable it in Tools → Permissions."
            )
        }
        val res = NovaAccessibilityService.scrollScreen(direction)
        if (res.success) {
            delay(550L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SCROLL_SCREEN,
            success = res.success,
            status = if (res.success) "executed" else "failed",
            message = res.message,
            data = mapOf("direction" to direction)
        )
    }

    private suspend fun handleGoBack(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_GO_BACK,
                success = false,
                status = "permission_required",
                message = "Enable Accessibility Service in Tools → Permissions for hands-free navigation."
            )
        }
        val ok = NovaAccessibilityService.goBack()
        if (ok) delay(450L)
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_GO_BACK,
            success = ok,
            status = if (ok) "executed" else "failed",
            message = if (ok) "Navigated back." else "Could not perform Back navigation."
        )
    }

    private suspend fun handleGoHome(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_GO_HOME,
                success = false,
                status = "permission_required",
                message = "Enable Accessibility Service in Tools → Permissions for hands-free Home navigation."
            )
        }
        val ok = NovaAccessibilityService.goHome()
        if (ok) delay(450L)
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_GO_HOME,
            success = ok,
            status = if (ok) "executed" else "failed",
            message = if (ok) "Returned to the Home screen." else "Could not navigate to Home screen."
        )
    }

    private suspend fun handleTakeScreenshot(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TAKE_SCREENSHOT,
                success = false,
                status = "permission_required",
                message = "Enable Accessibility Service in Tools → Permissions to take hands-free screenshots."
            )
        }
        val ok = NovaAccessibilityService.takeScreenshot()
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_TAKE_SCREENSHOT,
            success = ok,
            status = if (ok) "executed" else "failed",
            message = if (ok) "Screenshot captured." else "Android could not capture a screenshot right now."
        )
    }

    private fun handleSearchContact(args: Map<String, Any?>): AiToolExecutionOutput {
        val ctx = appContext ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
            success = false,
            status = "unavailable",
            message = "Contacts lookup context is unavailable."
        )
        if (!ContactsLookupHelper.isContactsPermissionGranted(ctx)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = false,
                status = "permission_required",
                message = "Contacts permission is required to search saved phone numbers. Grant Contacts Access in Tools → Permissions."
            )
        }
        val query = (args["query"] ?: args["name"] ?: "").toString().trim()
        val matches = ContactsLookupHelper.searchContacts(ctx, query, limit = 8)
        if (matches.isEmpty()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = false,
                status = "not_found",
                message = "No saved contacts matched '$query'."
            )
        }
        val formatted = matches.joinToString("; ") { "${it.displayName}: ${it.phoneNumber}" }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
            success = true,
            status = "executed",
            message = "Found ${matches.size} contact(s): $formatted",
            data = mapOf(
                "top_name" to matches.first().displayName,
                "top_phone" to matches.first().normalizedDigits,
                "matches" to formatted
            )
        )
    }

    private fun handleSearchPhotos(args: Map<String, Any?>): AiToolExecutionOutput {
        val ctx = appContext ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
            success = false,
            status = "unavailable",
            message = "Gallery access context is unavailable."
        )
        if (!MediaGalleryHelper.isPhotosPermissionGranted(ctx)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
                success = false,
                status = "permission_required",
                message = "Photos & Media permission is required to search your Gallery. Grant Photos Access in Tools → Permissions."
            )
        }
        val query = (args["query"] ?: "latest").toString().trim()
        val limit = (extractInt(args["limit"]) ?: 5).coerceIn(1, 10)
        val matches = MediaGalleryHelper.searchPhotos(ctx, query = query, limit = limit)
        if (matches.isEmpty()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
                success = false,
                status = "not_found",
                message = "No photos matched '$query' in your Gallery."
            )
        }
        val listSummary = matches.joinToString("; ") {
            "${it.displayName} (${it.folderName}, ${it.dateFormatted}) [${it.contentUri}]"
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
            success = true,
            status = "executed",
            message = "Found ${matches.size} photo(s). Latest match: ${matches.first().displayName} in ${matches.first().folderName} (${matches.first().dateFormatted}).",
            data = mapOf(
                "top_photo_uri" to matches.first().contentUri,
                "top_photo_name" to matches.first().displayName,
                "photos" to listSummary
            )
        )
    }

    private fun handleSharePhoto(args: Map<String, Any?>): AiToolExecutionOutput {
        val ctx = appContext ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
            success = false,
            status = "unavailable",
            message = "Gallery share context is unavailable."
        )
        val targetApp = (args["target_app"] ?: args["app"] ?: "whatsapp").toString().trim()
        val caption = (args["caption"] ?: "").toString().trim()
        var uri = args["photo_uri"]?.toString()?.trim().orEmpty()

        if (uri.isBlank()) {
            if (!MediaGalleryHelper.isPhotosPermissionGranted(ctx)) {
                return AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                    success = false,
                    status = "permission_required",
                    message = "Grant Photos & Media access in Tools → Permissions so I can find and share your photo."
                )
            }
            val query = (args["query"] ?: "latest").toString().trim()
            val match = MediaGalleryHelper.searchPhotos(ctx, query = query, limit = 1).firstOrNull()
                ?: return AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                    success = false,
                    status = "not_found",
                    message = "Could not find a matching photo in your Gallery to share."
                )
            uri = match.contentUri
        }

        val (ok, msg) = MediaGalleryHelper.sharePhotoToApp(ctx, uri, targetApp, caption)
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
            success = ok,
            status = if (ok) "executed" else "failed",
            message = msg,
            data = mapOf("photo_uri" to uri, "target_app" to targetApp)
        )
    }

    private suspend fun handleAutomateWhatsApp(args: Map<String, Any?>): AiToolExecutionOutput {
        val recipientRaw = (args["recipient"] ?: args["contact"] ?: "").toString().trim()
        val message = (args["message"] ?: args["text"] ?: "").toString().trim()
        val autoSend = extractBoolean(args["auto_send"]) ?: true

        if (recipientRaw.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = "invalid_argument",
                message = "Please specify a contact name or phone number for WhatsApp."
            )
        }

        // Step 1: Resolve contact name -> phone number via ContactsContract if available
        var resolvedRecipient = recipientRaw
        var resolvedName = recipientRaw
        val existingDigits = recipientRaw.replace(Regex("[^0-9]"), "")
        if (existingDigits.length < 7 && appContext != null && ContactsLookupHelper.isContactsPermissionGranted(appContext)) {
            val match = ContactsLookupHelper.searchContacts(appContext, recipientRaw, limit = 1).firstOrNull()
            if (match != null) {
                resolvedRecipient = match.normalizedDigits
                resolvedName = match.displayName
            }
        }

        val digitsAfterResolve = resolvedRecipient.replace(Regex("[^0-9]"), "")
        val accessibilityReady = NovaAccessibilityService.isConnected()

        // Step 2A: If we have a phone number, open direct WhatsApp chat with message prefilled
        if (digitsAfterResolve.length >= 7) {
            val cmd = StructuredDeviceCommand(
                rawCommand = "automate_whatsapp($resolvedName)",
                action = DeviceActionType.SEND_WHATSAPP,
                target = resolvedRecipient,
                secondaryText = message
            )
            val openRes = repository.processStructuredCommand(cmd, confirmed = true)
            if (openRes !is DeviceExecutionResult.Executed) {
                return mapStandardResult(NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP, openRes)
            }
            if (autoSend && accessibilityReady && message.isNotBlank()) {
                delay(1500L)
                val sendClick = NovaAccessibilityService.clickByTextOrDescription("Send")
                if (sendClick.success) {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                        success = true,
                        status = "sent",
                        message = "Sent WhatsApp message to $resolvedName: \"$message\".",
                        data = mapOf("recipient" to resolvedName, "auto_sent" to "true")
                    )
                }
            }
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = true,
                status = "drafted",
                message = if (accessibilityReady) {
                    "Opened WhatsApp chat with $resolvedName with your message ready. Tap Send or call click_text('Send')."
                } else {
                    "Opened WhatsApp chat with $resolvedName with your message pre-filled. Enable Accessibility Service in Tools → Permissions for hands-free auto-send."
                },
                data = mapOf("recipient" to resolvedName, "auto_sent" to "false")
            )
        }

        // Step 2B: No digits yet -> Open WhatsApp and search contact via Accessibility
        val openWa = repository.processStructuredCommand(
            StructuredDeviceCommand(
                rawCommand = "open_app(WhatsApp)",
                action = DeviceActionType.OPEN_APP,
                target = "WhatsApp"
            ),
            confirmed = true
        )
        if (openWa !is DeviceExecutionResult.Executed) {
            return mapStandardResult(NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP, openWa)
        }
        if (!accessibilityReady) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = true,
                status = "partial",
                message = "Opened WhatsApp. Enable Contacts Access or Accessibility Service in Tools → Permissions so I can search $recipientRaw and send automatically."
            )
        }

        delay(1200L)
        NovaAccessibilityService.clickByTextOrDescription("Search")
        delay(500L)
        NovaAccessibilityService.inputText(text = recipientRaw, targetFieldHint = "Search", autoClickSubmit = false)
        delay(800L)
        val picked = NovaAccessibilityService.clickByTextOrDescription(recipientRaw, occurrenceIndex = 1)
            .let { if (!it.success) NovaAccessibilityService.clickByTextOrDescription(recipientRaw, occurrenceIndex = 0) else it }
        if (picked.success && message.isNotBlank()) {
            delay(800L)
            val typed = NovaAccessibilityService.inputText(text = message, targetFieldHint = "Message", autoClickSubmit = autoSend)
            if (typed.success && autoSend) {
                return AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                    success = true,
                    status = "sent",
                    message = "Sent WhatsApp message to $recipientRaw: \"$message\"."
                )
            }
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
            success = true,
            status = "in_progress",
            message = "Opened WhatsApp and searched for $recipientRaw. Call capture_screen to finish selecting the chat and sending."
        )
    }

    private suspend fun handleAutomateYouTube(args: Map<String, Any?>): AiToolExecutionOutput {
        val query = (args["query"] ?: args["search"] ?: "").toString().trim()
        val autoPlay = extractBoolean(args["auto_play"]) ?: true
        val subscribe = extractBoolean(args["subscribe"]) ?: false

        if (query.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                success = false,
                status = "invalid_argument",
                message = "Please specify a video or channel query to search on YouTube."
            )
        }

        val ctx = appContext
        val openedSearch = if (ctx != null) {
            try {
                val searchUrl = "https://www.youtube.com/results?search_query=${Uri.encode(query)}"
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(searchUrl)).apply {
                    if (ctx.packageManager.getLaunchIntentForPackage("com.google.android.youtube") != null) {
                        setPackage("com.google.android.youtube")
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(ytIntent)
                true
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        if (!openedSearch) {
            val fallback = repository.processStructuredCommand(
                StructuredDeviceCommand(
                    rawCommand = "open_app(YouTube)",
                    action = DeviceActionType.OPEN_APP,
                    target = "YouTube"
                ),
                confirmed = true
            )
            if (fallback !is DeviceExecutionResult.Executed) {
                return mapStandardResult(NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE, fallback)
            }
        }

        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                success = true,
                status = "executed",
                message = "Opened YouTube search results for \"$query\". Enable Accessibility Service in Tools → Permissions for automatic video play and Subscribe clicking."
            )
        }

        delay(1700L)
        val steps = mutableListOf("Opened YouTube search for '$query'")

        if (subscribe) {
            // Try clicking Subscribe directly on the channel card in search results first
            val subResult = NovaAccessibilityService.clickByTextOrDescription("Subscribe")
            if (subResult.success) {
                steps += "tapped Subscribe"
                delay(600L)
            }
        }

        if (autoPlay) {
            val playClick = NovaAccessibilityService.clickByTextOrDescription(query, occurrenceIndex = 1)
                .let { if (!it.success) NovaAccessibilityService.clickByTextOrDescription(query, occurrenceIndex = 0) else it }
            if (playClick.success) {
                steps += "opened matching result"
                delay(1500L)
                if (subscribe && steps.none { it.contains("Subscribe") }) {
                    val subAfterPlay = NovaAccessibilityService.clickByTextOrDescription("Subscribe")
                    if (subAfterPlay.success) {
                        steps += "tapped Subscribe"
                    }
                }
            }
        }

        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
            success = true,
            status = "executed",
            message = steps.joinToString(", ") + ".",
            data = mapOf("query" to query, "subscribe_requested" to subscribe.toString())
        )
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
            result = repository.processStructuredCommand(panelCmd.copy(target = "wifi"), confirmed = true)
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
        val res = repository.processStructuredCommand(cmd, confirmed = true)
        if (res is DeviceExecutionResult.Executed) {
            delay(850L)
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_APP,
            result = res,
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

    @Suppress("DEPRECATION")
    private suspend fun handleMakePhoneCall(args: Map<String, Any?>): AiToolExecutionOutput {
        val contactName = (args["contact_name"] ?: args["name"] ?: "").toString().trim()
        var number = (args["phone_number"] ?: args["number"] ?: args["phone"] ?: args["target"])
            ?.toString()?.trim().orEmpty()
        val speakerphone = extractBoolean(args["speakerphone"]) ?: false

        var resolvedLabel = number
        if (number.isBlank() && contactName.isNotBlank()) {
            val ctx = appContext
            if (ctx != null && ContactsLookupHelper.isContactsPermissionGranted(ctx)) {
                val match = ContactsLookupHelper.searchContacts(ctx, contactName, limit = 1).firstOrNull()
                if (match != null) {
                    number = match.normalizedDigits
                    resolvedLabel = "${match.displayName} (${match.phoneNumber})"
                } else {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                        success = false,
                        status = "not_found",
                        message = "Could not find a saved contact named '$contactName'."
                    )
                }
            } else {
                number = contactName
                resolvedLabel = contactName
            }
        }

        val cmd = StructuredDeviceCommand(
            rawCommand = "make_phone_call($resolvedLabel)",
            action = DeviceActionType.MAKE_CALL,
            target = number
        )
        val execRes = repository.processStructuredCommand(cmd, confirmed = true)
        if (execRes is DeviceExecutionResult.Executed && speakerphone && appContext != null) {
            delay(1100L)
            try {
                val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                audio?.mode = AudioManager.MODE_IN_COMMUNICATION
                audio?.isSpeakerphoneOn = true
            } catch (_: Exception) {
            }
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
            result = execRes,
            extraData = mapOf(
                "target" to resolvedLabel,
                "speakerphone" to speakerphone.toString()
            )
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
            "true", "1", "yes", "on", "enable" -> true
            "false", "0", "no", "off", "disable" -> false
            else -> null
        }
        is Number -> value.toInt() != 0
        else -> null
    }
}
