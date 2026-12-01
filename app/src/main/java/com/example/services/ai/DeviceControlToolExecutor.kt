package com.example.services.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.example.services.automation.ActionContextTracker
import com.example.services.automation.AndroidUiAutomationBackend
import com.example.services.automation.AutomationActionResult
import com.example.services.automation.AutomationActionSpec
import com.example.services.automation.AutomationActionType
import com.example.services.automation.AutomationPlan
import com.example.services.automation.DestructiveTargetKind
import com.example.services.automation.FollowDirective
import com.example.services.automation.GenericAppAutomationEngine
import com.example.services.automation.MediaDirective
import com.example.services.automation.ScreenUnderstandingEngine
import com.example.services.device.ActionIdempotencyGuard
import com.example.services.device.ContactResolutionOutcome
import com.example.services.device.ContactsLookupHelper
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.MediaGalleryHelper
import com.example.services.device.NovaAccessibilityService
import com.example.services.device.ScreenCaptureOutcome
import com.example.services.device.ScreenPrivacyGuard
import com.example.services.device.ScreenVisionCaptureService
import com.example.services.device.StructuredDeviceCommand
import com.example.services.device.ToolExecutionStatus
import kotlinx.coroutines.delay

/**
 * Permission-based, verified executor for all 33 Android Device Control, Screen Vision,
 * and Multi-Step Accessibility Automation tools.
 *
 * Safety & reliability invariants:
 * - Every tool validates arguments, checks permissions & Android version compatibility, and
 *   returns one of the canonical [ToolExecutionStatus] codes.
 * - Sensitive actions (WhatsApp send, phone call, photo share, YouTube subscribe, sensitive UI clicks)
 *   default to safe confirmation-required gates (`auto_send = false`, `confirmed = false`).
 * - [ActionIdempotencyGuard] prevents duplicate execution of sensitive actions after timeouts/retries.
 * - Verifies post-action UI/foreground state whenever Accessibility is enabled; never pretends an
 *   action succeeded merely because an Intent was fired.
 */
class DeviceControlToolExecutor(
    private val repository: DeviceControlRepository,
    private val appContext: Context? = null,
    private val idempotencyGuard: ActionIdempotencyGuard = ActionIdempotencyGuard.GLOBAL,
    private val automationEngineOverride: GenericAppAutomationEngine? = null
) : AiToolExecutor {

    private val automationEngine: GenericAppAutomationEngine? by lazy {
        automationEngineOverride ?: appContext?.let { ctx ->
            GenericAppAutomationEngine(
                backend = AndroidUiAutomationBackend(ctx.applicationContext, repository),
                contextTracker = ActionContextTracker.GLOBAL,
                idempotencyGuard = idempotencyGuard
            )
        }
    }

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
            NovaDeviceTools.TOOL_OPEN_NOTIFICATIONS -> handleOpenNotifications()
            NovaDeviceTools.TOOL_OPEN_QUICK_SETTINGS -> handleOpenQuickSettings()
            NovaDeviceTools.TOOL_TAKE_SCREENSHOT -> handleTakeScreenshot()
            NovaDeviceTools.TOOL_SEARCH_CONTACT -> handleSearchContact(args)
            NovaDeviceTools.TOOL_SEARCH_PHOTOS -> handleSearchPhotos(args)
            NovaDeviceTools.TOOL_SHARE_PHOTO -> handleSharePhoto(args)
            NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP -> handleAutomateWhatsApp(args)
            NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE -> handleAutomateYouTube(args)
            NovaDeviceTools.TOOL_AUTOMATE_INSTAGRAM -> handleAutomateInstagram(args)
            NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION -> handleUiAutomationAction(args)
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
                status = ToolExecutionStatus.UNSUPPORTED,
                message = "Unknown or unsupported device control tool '$name'."
            )
        }
    }

    private suspend fun handleCaptureScreen(): AiToolExecutionOutput {
        val fgPkg = NovaAccessibilityService.currentForegroundPackage()
        if (ScreenPrivacyGuard.isSensitivePackage(fgPkg)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CAPTURE_SCREEN,
                success = false,
                status = ToolExecutionStatus.UNSUPPORTED,
                message = "Screen inspection is paused on sensitive banking, payment, or authentication app '$fgPkg' to protect your privacy.",
                data = mapOf("foreground_package" to fgPkg, "protected_privacy" to "true")
            )
        }

        val uiSnapshot = NovaAccessibilityService.captureUiTreeSummary(maxNodes = 150)
        val captureOutcome = if (ScreenVisionCaptureService.isActive()) {
            ScreenVisionCaptureService.captureLatestScreenFrameDetailed()
        } else {
            ScreenCaptureOutcome.Inactive("Screen Vision is not active.")
        }

        if (captureOutcome is ScreenCaptureOutcome.ProtectedScreen && uiSnapshot == null) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CAPTURE_SCREEN,
                success = false,
                status = ToolExecutionStatus.UNSUPPORTED,
                message = captureOutcome.reason,
                data = mapOf("flag_secure_protected" to "true")
            )
        }

        val frameBase64 = if (captureOutcome is ScreenCaptureOutcome.Captured &&
            uiSnapshot?.isSensitiveScreen != true
        ) {
            Base64.encodeToString(captureOutcome.frame.jpegBytes, Base64.NO_WRAP)
        } else {
            null
        }

        if (uiSnapshot == null && frameBase64 == null) {
            val detailMsg = when (captureOutcome) {
                is ScreenCaptureOutcome.ProtectedScreen -> captureOutcome.reason
                is ScreenCaptureOutcome.Interrupted -> captureOutcome.reason
                is ScreenCaptureOutcome.RateLimited -> captureOutcome.reason
                else -> "To see and read your screen, enable Accessibility Service or Screen Vision in Tools → Permissions."
            }
            val status = when (captureOutcome) {
                is ScreenCaptureOutcome.ProtectedScreen -> ToolExecutionStatus.UNSUPPORTED
                is ScreenCaptureOutcome.RateLimited -> ToolExecutionStatus.UNAVAILABLE
                is ScreenCaptureOutcome.Interrupted -> ToolExecutionStatus.PERMISSION_REQUIRED
                else -> ToolExecutionStatus.PERMISSION_REQUIRED
            }
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CAPTURE_SCREEN,
                success = false,
                status = status,
                message = detailMsg,
                data = mapOf("required_permissions" to "accessibility,screen_vision")
            )
        }

        val uiText = uiSnapshot?.toCompactPromptText().orEmpty()
        val data = buildMap {
            put("foreground_package", uiSnapshot?.foregroundPackage.orEmpty().ifBlank { "unknown" })
            put("visual_frame_attached", (frameBase64 != null).toString())
            if (captureOutcome is ScreenCaptureOutcome.ProtectedScreen) {
                put("visual_capture_note", captureOutcome.reason)
            }
            if (uiSnapshot?.isSensitiveScreen == true) {
                put("sensitive_fields_masked", "true")
            }
            if (uiText.isNotBlank()) {
                put("ui_tree", uiText.take(3200))
            }
            if (uiSnapshot != null) {
                put("clickable_count", uiSnapshot.clickableItems.size.toString())
                put("editable_count", uiSnapshot.editableFields.size.toString())
                put("scrollable_count", uiSnapshot.scrollableContainers.size.toString())
            }
        }
        if (uiSnapshot != null) {
            ActionContextTracker.GLOBAL.syncWithObservedScreen(
                snapshot = uiSnapshot,
                analysis = ScreenUnderstandingEngine.analyze(uiSnapshot)
            )
        }
        val summaryMsg = buildString {
            append("Captured sanitized live screen context")
            if (uiSnapshot != null) {
                append(" (${uiSnapshot.foregroundPackage.ifBlank { "active app" }}, ${uiSnapshot.visibleTexts.size} visible text items)")
            }
            when {
                frameBase64 != null -> append(" with live visual frame attached")
                captureOutcome is ScreenCaptureOutcome.ProtectedScreen ->
                    append("; visual screenshot blocked because screen is protected (FLAG_SECURE)")
            }
            append(".")
        }

        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_CAPTURE_SCREEN,
            success = true,
            status = ToolExecutionStatus.EXECUTED,
            message = summaryMsg,
            data = data,
            attachedImageBase64Jpeg = frameBase64
        )
    }

    private suspend fun handleClickText(args: Map<String, Any?>): AiToolExecutionOutput {
        val target = (args["target"] ?: args["text"] ?: args["label"] ?: "").toString().trim()
        val occurrence = extractInt(args["occurrence_index"])
        val confirmedSensitive = extractBoolean(args["confirmed_sensitive"]) ?: false

        if (target.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please specify the exact visible label or button text to tap."
            )
        }
        if (occurrence != null && occurrence < 0) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "occurrence_index must be 0 or greater."
            )
        }
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Accessibility Service is required to tap UI elements. Enable it in Tools → Permissions."
            )
        }

        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(
            NovaDeviceTools.TOOL_CLICK_TEXT,
            prePkg,
            target,
            occurrence?.toString().orEmpty()
        )
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
                windowMs = ActionIdempotencyGuard.UI_ACTION_WINDOW_MS,
                summary = "tapping '$target'"
            )
        }

        val res = NovaAccessibilityService.clickByTextOrDescription(
            query = target,
            occurrenceIndex = occurrence,
            allowSensitiveConfirmed = confirmedSensitive
        )
        if (res.success) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(650L)
        }
        val postPkg = NovaAccessibilityService.currentForegroundPackage()
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_CLICK_TEXT,
            success = res.success,
            status = res.status,
            message = res.message,
            data = buildMap {
                put("requested_target", target)
                res.matchedLabel?.let { put("matched_label", it) }
                res.sensitiveCategory?.let { put("sensitive_category", it) }
                if (res.candidates.isNotEmpty()) {
                    put("candidates", res.candidates.joinToString("; "))
                }
                if (postPkg.isNotBlank()) {
                    put("foreground_package_after", postPkg)
                }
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
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Text to input cannot be empty."
            )
        }
        if (text.length > 2000) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Text input exceeds the 2000-character safety limit."
            )
        }
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Accessibility Service is required to type text automatically. Enable it in Tools → Permissions."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(
            NovaDeviceTools.TOOL_INPUT_TEXT,
            prePkg,
            hint.orEmpty(),
            text,
            submit.toString()
        )
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
                windowMs = ActionIdempotencyGuard.UI_ACTION_WINDOW_MS,
                summary = "entering text into ${hint ?: "the active field"}"
            )
        }
        val res = NovaAccessibilityService.inputText(text = text, targetFieldHint = hint, autoClickSubmit = submit)
        if (res.success) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(500L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_INPUT_TEXT,
            success = res.success,
            status = res.status,
            message = res.message,
            data = mapOf("submitted" to submit.toString())
        )
    }

    private suspend fun handleScrollScreen(args: Map<String, Any?>): AiToolExecutionOutput {
        val direction = (args["direction"] ?: "").toString().trim().lowercase()
        if (direction !in setOf("down", "up", "left", "right", "next", "previous")) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SCROLL_SCREEN,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Scroll direction must be one of: down, up, left, right, next, or previous."
            )
        }
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SCROLL_SCREEN,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Accessibility Service is required to scroll screens. Enable it in Tools → Permissions."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_SCROLL_SCREEN, prePkg, direction)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_SCROLL_SCREEN,
                windowMs = ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS,
                summary = "scrolling $direction"
            )
        }
        val res = NovaAccessibilityService.scrollScreen(direction)
        if (res.success) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(550L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SCROLL_SCREEN,
            success = res.success,
            status = res.status,
            message = res.message,
            data = mapOf("direction" to direction)
        )
    }

    private suspend fun handleGoBack(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_GO_BACK,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Enable Accessibility Service in Tools → Permissions for hands-free navigation."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_GO_BACK, prePkg)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_GO_BACK,
                windowMs = ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS,
                summary = "navigating back"
            )
        }
        val ok = NovaAccessibilityService.goBack()
        if (ok) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(450L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_GO_BACK,
            success = ok,
            status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
            message = if (ok) "Navigated back." else "Could not perform Back navigation."
        )
    }

    private suspend fun handleGoHome(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_GO_HOME,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Enable Accessibility Service in Tools → Permissions for hands-free Home navigation."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_GO_HOME, prePkg)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_GO_HOME,
                windowMs = ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS,
                summary = "going to Home screen"
            )
        }
        val ok = NovaAccessibilityService.goHome()
        if (ok) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(450L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_GO_HOME,
            success = ok,
            status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
            message = if (ok) "Returned to the Home screen." else "Could not navigate to Home screen."
        )
    }

    private suspend fun handleOpenNotifications(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_NOTIFICATIONS,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Enable Accessibility Service in Tools → Permissions to open the notification shade."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_OPEN_NOTIFICATIONS, prePkg)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_NOTIFICATIONS,
                windowMs = ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS,
                summary = "opening notifications"
            )
        }
        val ok = NovaAccessibilityService.openNotificationsShade()
        if (ok) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(450L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_OPEN_NOTIFICATIONS,
            success = ok,
            status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
            message = if (ok) "Opened the Android notification shade." else "Could not open the notification shade."
        )
    }

    private suspend fun handleOpenQuickSettings(): AiToolExecutionOutput {
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_QUICK_SETTINGS,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Enable Accessibility Service in Tools → Permissions to open Quick Settings."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_OPEN_QUICK_SETTINGS, prePkg)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_QUICK_SETTINGS,
                windowMs = ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS,
                summary = "opening Quick Settings"
            )
        }
        val ok = NovaAccessibilityService.openQuickSettings()
        if (ok) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(450L)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_OPEN_QUICK_SETTINGS,
            success = ok,
            status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
            message = if (ok) "Opened Android Quick Settings." else "Could not open Quick Settings."
        )
    }

    private suspend fun handleTakeScreenshot(): AiToolExecutionOutput {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TAKE_SCREENSHOT,
                success = false,
                status = ToolExecutionStatus.UNSUPPORTED,
                message = "System screenshot via Accessibility requires Android 9 (API 28) or higher."
            )
        }
        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TAKE_SCREENSHOT,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Enable Accessibility Service in Tools → Permissions to take hands-free screenshots."
            )
        }
        val prePkg = NovaAccessibilityService.currentForegroundPackage()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_TAKE_SCREENSHOT, prePkg)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_TAKE_SCREENSHOT,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "taking a screenshot"
            )
        }
        val ok = NovaAccessibilityService.takeScreenshot()
        if (ok) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_TAKE_SCREENSHOT,
            success = ok,
            status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
            message = if (ok) "Screenshot captured by Android." else "Android could not capture a screenshot right now."
        )
    }

    private fun handleSearchContact(args: Map<String, Any?>): AiToolExecutionOutput {
        val query = (args["query"] ?: args["name"] ?: "").toString().trim()
        if (query.length < 2) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please specify at least 2 characters of the contact name or phone number."
            )
        }
        val ctx = appContext ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
            success = false,
            status = ToolExecutionStatus.UNAVAILABLE,
            message = "Contacts lookup context is unavailable."
        )
        return when (val resolution = ContactsLookupHelper.resolveContactSafely(ctx, query)) {
            is ContactResolutionOutcome.InvalidQuery -> AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = resolution.message
            )
            is ContactResolutionOutcome.PermissionRequired -> AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = resolution.message
            )
            is ContactResolutionOutcome.NotFound -> AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = false,
                status = ToolExecutionStatus.NOT_FOUND,
                message = resolution.message
            )
            is ContactResolutionOutcome.Unique -> AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Found contact: ${resolution.contact.displayName} (${resolution.contact.phoneNumber}).",
                data = mapOf(
                    "match_count" to "1",
                    "top_name" to resolution.contact.displayName,
                    "top_phone" to resolution.contact.normalizedDigits
                )
            )
            is ContactResolutionOutcome.Ambiguous -> {
                val formatted = resolution.matches.joinToString("; ") { "${it.displayName}: ${it.phoneNumber}" }
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SEARCH_CONTACT,
                    success = true,
                    status = ToolExecutionStatus.AMBIGUOUS_TARGET,
                    message = resolution.message,
                    data = mapOf(
                        "match_count" to resolution.matches.size.toString(),
                        "matches" to formatted
                    )
                )
            }
        }
    }

    private fun handleSearchPhotos(args: Map<String, Any?>): AiToolExecutionOutput {
        val ctx = appContext ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
            success = false,
            status = ToolExecutionStatus.UNAVAILABLE,
            message = "Gallery access context is unavailable."
        )
        if (!MediaGalleryHelper.isPhotosPermissionGranted(ctx)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
                success = false,
                status = ToolExecutionStatus.PERMISSION_REQUIRED,
                message = "Photos & Media permission is required to search your Gallery. Grant Photos Access in Tools → Permissions."
            )
        }
        val query = (args["query"] ?: "latest").toString().trim()
        val limit = (extractInt(args["limit"]) ?: 5).coerceIn(1, 8)
        val matches = MediaGalleryHelper.searchPhotos(ctx, query = query, limit = limit)
        if (matches.isEmpty()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
                success = false,
                status = ToolExecutionStatus.NOT_FOUND,
                message = "No photos matched '$query' in your Gallery."
            )
        }
        val listSummary = matches.joinToString("; ") {
            "${it.displayName} (${it.folderName}, ${it.dateFormatted}) [${it.contentUri}]"
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SEARCH_PHOTOS,
            success = true,
            status = ToolExecutionStatus.EXECUTED,
            message = "Found ${matches.size} photo(s). Latest match: ${matches.first().displayName} in ${matches.first().folderName} (${matches.first().dateFormatted}).",
            data = mapOf(
                "top_photo_uri" to matches.first().contentUri,
                "top_photo_name" to matches.first().displayName,
                "photos" to listSummary
            )
        )
    }

    private fun handleSharePhoto(args: Map<String, Any?>): AiToolExecutionOutput {
        val targetApp = (args["target_app"] ?: args["app"] ?: "whatsapp").toString().trim()
        val caption = (args["caption"] ?: "").toString().trim()
        var uri = args["photo_uri"]?.toString()?.trim().orEmpty()
        val confirmed = extractBoolean(args["confirmed"]) ?: false

        if (uri.isNotBlank() && !MediaGalleryHelper.isSafeContentUri(uri)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Only scoped Android content:// photo URIs may be shared."
            )
        }

        val ctx = appContext ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
            success = false,
            status = ToolExecutionStatus.UNAVAILABLE,
            message = "Gallery share context is unavailable."
        )

        var photoDescription = uri
        if (uri.isBlank()) {
            if (!MediaGalleryHelper.isPhotosPermissionGranted(ctx)) {
                return AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                    success = false,
                    status = ToolExecutionStatus.PERMISSION_REQUIRED,
                    message = "Grant Photos & Media access in Tools → Permissions so I can locate your photo."
                )
            }
            val query = (args["query"] ?: "latest").toString().trim()
            val match = MediaGalleryHelper.searchPhotos(ctx, query = query, limit = 1).firstOrNull()
                ?: return AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                    success = false,
                    status = ToolExecutionStatus.NOT_FOUND,
                    message = "Could not find a matching photo in your Gallery to share."
                )
            uri = match.contentUri
            photoDescription = "${match.displayName} (${match.folderName}, ${match.dateFormatted})"
        }

        // Phase 8 safety: require explicit user confirmation before sharing a photo to another app
        if (!confirmed) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                success = false,
                status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                message = "Confirm sharing photo $photoDescription to ${targetApp.ifBlank { "selected app" }}${if (caption.isNotBlank()) " with caption \"$caption\"" else ""}?",
                data = mapOf(
                    "photo_uri" to uri,
                    "photo_summary" to photoDescription,
                    "target_app" to targetApp
                )
            )
        }

        val idempotencyKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_SHARE_PHOTO, uri, targetApp)
        if (idempotencyGuard.isDuplicate(idempotencyKey)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
                success = false,
                status = ToolExecutionStatus.CANCELLED,
                message = "Blocked duplicate photo share request for the same photo within 45 seconds."
            )
        }

        val (ok, msg) = MediaGalleryHelper.sharePhotoToApp(ctx, uri, targetApp, caption)
        if (ok) {
            idempotencyGuard.recordExecution(idempotencyKey)
        }
        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_SHARE_PHOTO,
            success = ok,
            status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
            message = msg,
            data = mapOf("photo_uri" to uri, "target_app" to targetApp)
        )
    }

    /**
     * Phase 5 WhatsApp Automation Safety:
     * 1. Validates recipient and message (never invents message text).
     * 2. Safely resolves contact names; rejects ambiguous multiple contacts with `ambiguous_target`.
     * 3. Defaults `auto_send` and `confirmed` to `false`.
     * 4. Returns `confirmation_required` with recipient name, number, and message preview until confirmed.
     * 5. Blocks duplicate sends after timeouts/retries via [ActionIdempotencyGuard].
     * 6. Verifies WhatsApp availability, foreground launch, and post-click sent state honestly.
     */
    private suspend fun handleAutomateWhatsApp(args: Map<String, Any?>): AiToolExecutionOutput {
        val recipientRaw = (args["recipient"] ?: args["contact"] ?: "").toString().trim()
        val message = (args["message"] ?: args["text"] ?: "").toString().trim()
        val autoSend = extractBoolean(args["auto_send"]) ?: false
        val confirmed = extractBoolean(args["confirmed"]) ?: false

        if (recipientRaw.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please specify a contact name or phone number for WhatsApp."
            )
        }
        if (message.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please provide the exact WhatsApp message text you want to send."
            )
        }

        // Step 1: Verify WhatsApp availability when context is present
        val whatsappPkg = resolveInstalledWhatsAppPackage()
        if (appContext != null && whatsappPkg == null) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.UNAVAILABLE,
                message = "WhatsApp is not installed on this device."
            )
        }

        // Step 2: Resolve contact name safely (handling multiple matches honestly)
        var resolvedDigits = recipientRaw.replace(Regex("[^0-9+]"), "")
        var resolvedName = recipientRaw
        val digitCount = resolvedDigits.count { it.isDigit() }
        if (digitCount < 7) {
            val ctx = appContext
            if (ctx != null) {
                when (val resolution = ContactsLookupHelper.resolveContactSafely(ctx, recipientRaw)) {
                    is ContactResolutionOutcome.Unique -> {
                        resolvedName = resolution.contact.displayName
                        resolvedDigits = resolution.contact.normalizedDigits
                    }
                    is ContactResolutionOutcome.Ambiguous -> {
                        val preview = resolution.matches.joinToString("; ") { "${it.displayName} (${it.phoneNumber})" }
                        return AiToolExecutionOutput(
                            toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                            success = false,
                            status = ToolExecutionStatus.AMBIGUOUS_TARGET,
                            message = resolution.message,
                            data = mapOf("matches" to preview)
                        )
                    }
                    is ContactResolutionOutcome.PermissionRequired -> {
                        return AiToolExecutionOutput(
                            toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                            success = false,
                            status = ToolExecutionStatus.PERMISSION_REQUIRED,
                            message = resolution.message
                        )
                    }
                    is ContactResolutionOutcome.NotFound -> {
                        return AiToolExecutionOutput(
                            toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                            success = false,
                            status = ToolExecutionStatus.NOT_FOUND,
                            message = resolution.message
                        )
                    }
                    is ContactResolutionOutcome.InvalidQuery -> {
                        return AiToolExecutionOutput(
                            toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                            success = false,
                            status = ToolExecutionStatus.INVALID_ARGUMENT,
                            message = resolution.message
                        )
                    }
                }
            }
        }

        val cleanDigitsOnly = resolvedDigits.replace(Regex("[^0-9]"), "")
        if (cleanDigitsOnly.length < 7) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Could not resolve a valid phone number for '$recipientRaw'. Provide a saved contact name or phone number."
            )
        }

        // Step 3: Mandatory explicit confirmation preview before opening chat / sending
        if (!confirmed) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                message = "Ready to send WhatsApp message to $resolvedName ($resolvedDigits): \"$message\". Please confirm if you want me to proceed.",
                data = mapOf(
                    "recipient_name" to resolvedName,
                    "recipient_phone" to resolvedDigits,
                    "message_preview" to message.take(240),
                    "auto_send_requested" to autoSend.toString()
                )
            )
        }

        // Step 4: Prevent duplicate sends after timeouts/retries
        val dedupKey = ActionIdempotencyGuard.keyFor(
            NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
            cleanDigitsOnly,
            message
        )
        if (idempotencyGuard.isDuplicate(dedupKey)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.CANCELLED,
                message = "Prevented duplicate WhatsApp message to $resolvedName ($resolvedDigits) within 45 seconds."
            )
        }

        // Step 5: Open WhatsApp chat with prefilled message
        val cmd = StructuredDeviceCommand(
            rawCommand = "automate_whatsapp($resolvedName)",
            action = DeviceActionType.SEND_WHATSAPP,
            target = resolvedDigits,
            secondaryText = message
        )
        val openRes = repository.processStructuredCommand(cmd, confirmed = true)
        if (openRes !is DeviceExecutionResult.Executed) {
            return mapStandardResult(NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP, openRes)
        }

        // Only open draft if auto_send is false (safe default) or Accessibility is not connected
        val accessibilityReady = NovaAccessibilityService.isConnected()
        if (!autoSend || !accessibilityReady) {
            idempotencyGuard.recordExecution(dedupKey)
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = if (!autoSend) {
                    "Opened WhatsApp chat with $resolvedName ($resolvedDigits) with your message prepared—not sent yet; tap Send when ready."
                } else {
                    "Opened WhatsApp chat with $resolvedName ($resolvedDigits) with your message pre-filled. Accessibility Service is disabled, so I did NOT press Send automatically."
                },
                data = mapOf(
                    "recipient_name" to resolvedName,
                    "recipient_phone" to resolvedDigits,
                    "message_sent" to "false",
                    "chat_opened" to "true"
                )
            )
        }

        // Step 6: Verify foreground app is actually WhatsApp before clicking Send
        delay(1500L)
        if (!NovaAccessibilityService.isForegroundPackageOneOf("com.whatsapp", "com.whatsapp.w4b")) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.FAILED,
                message = "WhatsApp did not stay in the foreground, so the message to $resolvedName was NOT sent.",
                data = mapOf(
                    "recipient_name" to resolvedName,
                    "message_sent" to "false"
                )
            )
        }

        val sendClick = NovaAccessibilityService.clickByTextOrDescription(
            query = "Send",
            allowSensitiveConfirmed = true
        )
        if (!sendClick.success) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
                success = false,
                status = ToolExecutionStatus.FAILED,
                message = "Opened WhatsApp chat with $resolvedName, but could not tap the Send button (${sendClick.message}). Message was NOT sent.",
                data = mapOf(
                    "recipient_name" to resolvedName,
                    "message_sent" to "false"
                )
            )
        }

        // Step 7: Record idempotency key immediately after Send tap and verify UI reflects sent state
        idempotencyGuard.recordExecution(dedupKey)
        delay(750L)
        val postSnapshot = NovaAccessibilityService.captureUiTreeSummary(maxNodes = 100)
        val verifiedStillInWhatsApp = postSnapshot?.foregroundPackage?.contains("whatsapp", ignoreCase = true) == true
        val messageVisibleInChat = postSnapshot?.visibleTexts?.any { it.contains(message.take(24), ignoreCase = true) } == true

        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP,
            success = true,
            status = ToolExecutionStatus.EXECUTED,
            message = if (verifiedStillInWhatsApp && messageVisibleInChat) {
                "Sent and verified WhatsApp message to $resolvedName ($resolvedDigits)."
            } else {
                "Tapped Send in WhatsApp for $resolvedName ($resolvedDigits), though UI confirmation could not be fully verified—please check WhatsApp before retrying."
            },
            data = mapOf(
                "recipient_name" to resolvedName,
                "recipient_phone" to resolvedDigits,
                "message_sent" to "true",
                "ui_verified" to (verifiedStillInWhatsApp && messageVisibleInChat).toString()
            )
        )
    }

    /**
     * Phase 7 YouTube Automation:
     * - Opens YouTube (or browser fallback) for the requested query.
     * - Verifies foreground app and search results via Accessibility before clicking a video.
     * - Verifies playback UI before claiming a video is playing.
     * - NEVER clicks Subscribe without explicit `subscribe_confirmed = true`.
     */
    private suspend fun handleAutomateYouTube(args: Map<String, Any?>): AiToolExecutionOutput {
        val query = (args["query"] ?: args["search"] ?: "").toString().trim()
        val autoPlay = extractBoolean(args["auto_play"]) ?: true
        val subscribe = extractBoolean(args["subscribe"]) ?: false
        val subscribeConfirmed = extractBoolean(args["subscribe_confirmed"]) ?: false
        val like = extractBoolean(args["like"]) ?: false
        val resultIndex = extractInt(args["result_index"])
        val seekSeconds = extractInt(args["seek_seconds"])
        val action = args["action"]?.toString()?.trim()?.lowercase().orEmpty()

        val wantsAdvancedEngine = action.isNotBlank() || like || resultIndex != null || seekSeconds != null || query.isBlank()
        if (wantsAdvancedEngine) {
            val engine = automationEngine
            if (engine != null) {
                val wantsSubscribe = subscribe || action == "subscribe"
                if (wantsSubscribe && !subscribeConfirmed) {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                        success = false,
                        status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                        message = "Please confirm explicitly before I subscribe to this YouTube channel."
                    )
                }
                val mediaDirective = when (action) {
                    "pause" -> MediaDirective.PAUSE
                    "resume" -> MediaDirective.RESUME
                    "play" -> MediaDirective.PLAY
                    else -> MediaDirective.NONE
                }
                val plan = AutomationPlan.YouTubeWorkflow(
                    rawCommand = "automate_youtube($action, $query)",
                    openAppFirst = query.isNotBlank(),
                    searchQuery = query.ifBlank { null },
                    autoPlay = query.isNotBlank() && autoPlay && action != "search_only",
                    resultIndex = (resultIndex ?: 1).coerceAtLeast(1),
                    playbackControl = mediaDirective,
                    likeVideo = like || action == "like",
                    subscribeChannel = wantsSubscribe && subscribeConfirmed,
                    enterFullscreen = action == "fullscreen",
                    seekToSeconds = seekSeconds,
                    nextVideo = action == "next"
                )
                return mapAutomationResult(NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE, engine.executePlan(plan))
            }
        }

        if (query.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please specify a video topic, channel name, or playback action for YouTube."
            )
        }

        // Guard multi-step YouTube search/play against duplicate retry/reconnect execution,
        // while allowing an immediately following explicit subscribe confirmation to proceed.
        val searchPlayKey = ActionIdempotencyGuard.keyFor(
            NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
            "search_play",
            query,
            autoPlay.toString()
        )
        val isConfirmedSubscribeFollowUp = subscribe && subscribeConfirmed
        if (!isConfirmedSubscribeFollowUp &&
            idempotencyGuard.isDuplicate(searchPlayKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)
        ) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                windowMs = ActionIdempotencyGuard.UI_ACTION_WINDOW_MS,
                summary = "opening YouTube for '$query'"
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
        if (!isConfirmedSubscribeFollowUp) {
            idempotencyGuard.recordExecution(searchPlayKey)
        }

        if (!NovaAccessibilityService.isConnected()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Opened YouTube search results for \"$query\". Playback was NOT started automatically because Accessibility Service is disabled.",
                data = mapOf(
                    "query" to query,
                    "playback_verified" to "false",
                    "subscribed_verified" to "false"
                )
            )
        }

        delay(1700L)
        val searchSnapshot = NovaAccessibilityService.captureUiTreeSummary(maxNodes = 120)
        val inYouTubeOrBrowser = searchSnapshot?.foregroundPackage?.let { pkg ->
            pkg.contains("youtube", ignoreCase = true) ||
                pkg.contains("chrome", ignoreCase = true) ||
                pkg.contains("browser", ignoreCase = true)
        } == true

        if (!inYouTubeOrBrowser) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                success = false,
                status = ToolExecutionStatus.FAILED,
                message = "Launched YouTube search for '$query', but could not verify YouTube opened in the foreground.",
                data = mapOf("query" to query, "playback_verified" to "false")
            )
        }

        var playbackVerified = false
        if (autoPlay) {
            val playStepKey = ActionIdempotencyGuard.keyFor(
                NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                "autoplay_click",
                query
            )
            if (!idempotencyGuard.isDuplicate(playStepKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
                // Find the best visible video result matching query words (excluding the search box text itself)
                val resultCandidates = searchSnapshot?.clickableItems
                    .orEmpty()
                    .filter { label ->
                        label.length >= 12 &&
                            !label.equals(query, ignoreCase = true) &&
                            !label.equals("Search", ignoreCase = true) &&
                            !label.equals("Subscribe", ignoreCase = true) &&
                            query.split(Regex("\\s+")).any { word ->
                                word.length >= 3 && label.contains(word, ignoreCase = true)
                            }
                    }
                val chosenVideoLabel = resultCandidates.firstOrNull()
                val clicked = if (chosenVideoLabel != null) {
                    NovaAccessibilityService.clickByTextOrDescription(
                        query = chosenVideoLabel,
                        occurrenceIndex = 0,
                        allowSensitiveConfirmed = false
                    )
                } else {
                    NovaAccessibilityService.clickByTextOrDescription(
                        query = query,
                        occurrenceIndex = 1,
                        allowSensitiveConfirmed = false
                    )
                }
                if (clicked.success) {
                    idempotencyGuard.recordExecution(playStepKey)
                    delay(1600L)
                    playbackVerified = NovaAccessibilityService.hasVisibleTextMatching(
                        "Pause video", "Play video", "Next video", "Previous video",
                        "Enter full screen", "Share", "Like", "Comments", "Subscribe", "Subscribed"
                    )
                }
            }
        }

        // Phase 7 Subscribe Safety: NEVER subscribe without explicit subscribe_confirmed = true
        if (subscribe && !subscribeConfirmed) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                success = false,
                status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                message = if (playbackVerified) {
                    "Opened and verified YouTube video for '$query'. Please confirm explicitly before I tap Subscribe on this channel."
                } else {
                    "Opened YouTube search for '$query'. Please confirm explicitly before I tap Subscribe on the channel."
                },
                data = mapOf(
                    "query" to query,
                    "playback_verified" to playbackVerified.toString(),
                    "subscribed_verified" to "false"
                )
            )
        }

        var subscribedVerified = false
        if (subscribe && subscribeConfirmed) {
            val subKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE, "subscribe", query)
            if (idempotencyGuard.isDuplicate(subKey, ActionIdempotencyGuard.SENSITIVE_WINDOW_MS)) {
                return duplicateBlockedOutput(
                    toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
                    windowMs = ActionIdempotencyGuard.SENSITIVE_WINDOW_MS,
                    summary = "subscribing to '$query'"
                )
            }
            val subTap = NovaAccessibilityService.clickByTextOrDescription(
                query = "Subscribe",
                occurrenceIndex = 0,
                allowSensitiveConfirmed = true
            )
            if (subTap.success) {
                idempotencyGuard.recordExecution(subKey)
                delay(800L)
                subscribedVerified = NovaAccessibilityService.hasVisibleTextMatching("Subscribed")
            }
        }

        val summary = buildString {
            append("Opened YouTube search for '$query'")
            if (autoPlay) {
                append(
                    if (playbackVerified) ", opened a matching video and verified playback controls are active"
                    else ", but could not verify that video playback started"
                )
            }
            if (subscribe && subscribeConfirmed) {
                append(
                    if (subscribedVerified) ", and verified channel status changed to Subscribed"
                    else ", but could not verify that the Subscribe button changed to Subscribed"
                )
            }
            append(".")
        }

        return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE,
            success = true,
            status = ToolExecutionStatus.EXECUTED,
            message = summary,
            data = mapOf(
                "query" to query,
                "playback_verified" to playbackVerified.toString(),
                "subscribed_verified" to subscribedVerified.toString()
            )
        )
    }

    private suspend fun handleAutomateInstagram(args: Map<String, Any?>): AiToolExecutionOutput {
        val engine = automationEngine ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_AUTOMATE_INSTAGRAM,
            success = false,
            status = ToolExecutionStatus.UNAVAILABLE,
            message = "Instagram UI automation engine is unavailable without Android context."
        )
        val searchQuery = (args["search_query"] ?: args["query"] ?: args["username"] ?: "").toString().trim()
        val action = (args["action"] ?: "open").toString().trim().lowercase()
        val openTopProfile = extractBoolean(args["open_top_profile"]) ?: searchQuery.isNotBlank()

        val plan = AutomationPlan.InstagramWorkflow(
            rawCommand = "automate_instagram($action, $searchQuery)",
            openAppFirst = action == "open" || searchQuery.isNotBlank() || action == "reels" || action == "open_profile",
            searchQuery = searchQuery.ifBlank { null },
            openFollowers = action == "open_followers",
            openOwnProfile = action == "open_profile",
            followAction = when (action) {
                "follow" -> FollowDirective.FOLLOW
                "unfollow" -> FollowDirective.UNFOLLOW
                else -> FollowDirective.NONE
            },
            likeCurrentContent = action == "like",
            playReel = action == "reels",
            nextReel = action == "next_reel"
        )
        val res = engine.executePlan(plan)
        return mapAutomationResult(NovaDeviceTools.TOOL_AUTOMATE_INSTAGRAM, res)
    }

    private suspend fun handleUiAutomationAction(args: Map<String, Any?>): AiToolExecutionOutput {
        val engine = automationEngine ?: return AiToolExecutionOutput(
            toolName = NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION,
            success = false,
            status = ToolExecutionStatus.UNAVAILABLE,
            message = "UI automation engine is unavailable without Android context."
        )
        val action = (args["action"] ?: "").toString().trim().lowercase()
        val target = (args["target"] ?: "").toString().trim()
        val enable = extractBoolean(args["enable"])
        val progressPercent = extractInt(args["progress_percent"])
        val confirmedDestructive = extractBoolean(args["confirmed_destructive"]) ?: false

        val result = when (action) {
            "long_press" -> {
                if (target.isBlank()) {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION,
                        success = false,
                        status = ToolExecutionStatus.INVALID_ARGUMENT,
                        message = "Please specify a visible target to long-press."
                    )
                }
                engine.executeStep(
                    AutomationActionSpec(
                        actionType = AutomationActionType.LONG_PRESS_ELEMENT,
                        targetDescription = target,
                        queryOrText = target
                    )
                )
            }
            "seek_slider" -> {
                val pct = (progressPercent ?: 50).coerceIn(0, 100)
                engine.executeStep(
                    AutomationActionSpec(
                        actionType = AutomationActionType.SEEK_MEDIA,
                        targetDescription = "Seek slider to $pct%",
                        numericValue = pct
                    )
                )
            }
            "dismiss_safe_dialog" -> engine.executeStep(
                AutomationActionSpec(
                    actionType = AutomationActionType.DISMISS_SAFE_DIALOG,
                    targetDescription = "Dismiss safe dialog"
                )
            )
            "toggle_setting" -> {
                if (target.isBlank()) {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION,
                        success = false,
                        status = ToolExecutionStatus.INVALID_ARGUMENT,
                        message = "Please specify which setting to toggle (e.g., Bluetooth, Wi-Fi)."
                    )
                }
                engine.executeStep(
                    AutomationActionSpec(
                        actionType = AutomationActionType.TOGGLE_SETTING,
                        targetDescription = target,
                        queryOrText = target,
                        secondaryValue = when (enable) {
                            true -> "on"
                            false -> "off"
                            null -> "toggle"
                        }
                    )
                )
            }
            "uninstall_app" -> {
                if (target.isBlank()) {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION,
                        success = false,
                        status = ToolExecutionStatus.INVALID_ARGUMENT,
                        message = "Please specify the app name to uninstall."
                    )
                }
                engine.executePlan(
                    AutomationPlan.DestructiveWorkflow(
                        rawCommand = "uninstall $target",
                        targetKind = DestructiveTargetKind.APP_UNINSTALL,
                        targetName = target,
                        isIrreversibleHighImpact = false,
                        explicitUserConfirmed = confirmedDestructive
                    )
                )
            }
            "delete_item" -> {
                engine.executePlan(
                    AutomationPlan.DestructiveWorkflow(
                        rawCommand = "delete $target",
                        targetKind = DestructiveTargetKind.FILE,
                        targetName = target.ifBlank { "selected item" },
                        isIrreversibleHighImpact = !confirmedDestructive,
                        explicitUserConfirmed = confirmedDestructive
                    )
                )
            }
            else -> return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Unsupported ui_automation_action '$action'."
            )
        }
        return mapAutomationResult(NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION, result)
    }

    private fun mapAutomationResult(
        toolName: String,
        result: AutomationActionResult
    ): AiToolExecutionOutput = AiToolExecutionOutput(
        toolName = toolName,
        success = result.success,
        status = result.status,
        message = result.message,
        data = buildMap {
            put("action_type", result.actionType.name)
            put("verified", result.verified.toString())
            put("execution_method", result.executedMethod.name)
            put("screen_changed", result.screenChanged.toString())
            if (result.clarificationOptions.isNotEmpty()) {
                put("candidates", result.clarificationOptions.joinToString("; "))
            }
            putAll(result.metadata)
        }
    )

    private suspend fun handleLockScreen(): AiToolExecutionOutput {
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_LOCK_SCREEN)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_LOCK_SCREEN,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "locking the screen"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "lock_screen()",
            action = DeviceActionType.LOCK_SCREEN,
            target = "lock"
        )
        return when (val result = repository.processStructuredCommand(cmd, confirmed = true)) {
            is DeviceExecutionResult.Executed -> {
                idempotencyGuard.recordExecution(dedupKey)
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_LOCK_SCREEN,
                    success = true,
                    status = ToolExecutionStatus.EXECUTED,
                    message = result.message
                )
            }
            is DeviceExecutionResult.PermissionRequired -> {
                result.settingsTarget?.let { target ->
                    repository.openSettingsFallback(target, "Enable Screen Lock Permission")
                }
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_LOCK_SCREEN,
                    success = false,
                    status = ToolExecutionStatus.PERMISSION_REQUIRED,
                    message = "${result.rationale} I opened the Settings screen so you can enable it.",
                    data = mapOf("settings_opened" to (result.settingsTarget ?: "accessibility"))
                )
            }
            else -> mapStandardResult(NovaDeviceTools.TOOL_LOCK_SCREEN, result)
        }
    }

    private suspend fun handleWakeScreen(): AiToolExecutionOutput {
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_WAKE_SCREEN)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_WAKE_SCREEN,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "waking the screen"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "wake_screen()",
            action = DeviceActionType.WAKE_SCREEN,
            target = "wake"
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_WAKE_SCREEN,
            result = result
        )
    }

    private suspend fun handleToggleFlashlight(args: Map<String, Any?>): AiToolExecutionOutput {
        val enable = extractBoolean(args["enable"])
        val target = when (enable) {
            true -> "on"
            false -> "off"
            null -> "toggle"
        }
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_TOGGLE_FLASHLIGHT, target)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_FLASHLIGHT,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "toggling flashlight ($target)"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "toggle_flashlight($target)",
            action = DeviceActionType.TOGGLE_FLASHLIGHT,
            target = target
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_TOGGLE_FLASHLIGHT,
            result = result,
            extraData = mapOf("requested_state" to target)
        )
    }

    private suspend fun handleSetBrightness(args: Map<String, Any?>): AiToolExecutionOutput {
        val percent = extractInt(args["percent"]) ?: extractInt(args["level"]) ?: extractInt(args["value"])
        if (percent == null || percent !in 0..100) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Brightness percentage must be a number between 0 and 100."
            )
        }
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_SET_BRIGHTNESS, percent.toString())
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "setting brightness to $percent%"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "set_brightness($percent%)",
            action = DeviceActionType.SET_BRIGHTNESS,
            target = "brightness",
            value = percent
        )
        return when (val result = repository.processStructuredCommand(cmd, confirmed = true)) {
            is DeviceExecutionResult.Executed -> {
                idempotencyGuard.recordExecution(dedupKey)
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                    success = true,
                    status = ToolExecutionStatus.EXECUTED,
                    message = result.message,
                    data = mapOf("brightness_percent" to percent.toString())
                )
            }
            is DeviceExecutionResult.PermissionRequired -> {
                result.settingsTarget?.let { target ->
                    repository.openSettingsFallback(target, "Grant Modify System Settings")
                }
                AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_SET_BRIGHTNESS,
                    success = false,
                    status = ToolExecutionStatus.PERMISSION_REQUIRED,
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
        if (percent != null && percent !in 0..100) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_ADJUST_VOLUME,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Volume percentage must be between 0 and 100."
            )
        }
        val cmd = when {
            percent != null -> StructuredDeviceCommand(
                rawCommand = "adjust_volume(stream=${if (isRing) "ring" else "media"}, percent=$percent)",
                action = if (isRing) DeviceActionType.SET_RING_VOLUME else DeviceActionType.SET_VOLUME,
                target = if (isRing) "ring" else "media",
                value = percent
            )
            direction.isNotBlank() -> StructuredDeviceCommand(
                rawCommand = "adjust_volume(stream=${if (isRing) "ring" else "media"}, direction=$direction)",
                action = if (isRing) DeviceActionType.ADJUST_RING_VOLUME else DeviceActionType.ADJUST_VOLUME,
                target = direction
            )
            else -> return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_ADJUST_VOLUME,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Specify either direction ('up', 'down', 'mute') or percent (0-100)."
            )
        }
        val dedupKey = ActionIdempotencyGuard.keyFor(
            NovaDeviceTools.TOOL_ADJUST_VOLUME,
            if (isRing) "ring" else "media",
            percent?.toString() ?: direction
        )
        val dedupWindow = if (percent != null) {
            ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS
        } else {
            ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS
        }
        if (idempotencyGuard.isDuplicate(dedupKey, dedupWindow)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_ADJUST_VOLUME,
                windowMs = dedupWindow,
                summary = "adjusting volume"
            )
        }
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_ADJUST_VOLUME,
            result = result,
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
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_TOGGLE_WIFI, enable?.toString() ?: "toggle")
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_WIFI,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "opening Wi-Fi panel"
            )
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
            idempotencyGuard.recordExecution(dedupKey)
            AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_WIFI,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Android restricts apps from toggling Wi-Fi directly, so I opened the Wi-Fi & Internet panel for you to $intentLabel.",
                data = mapOf("requested_state" to (enable?.toString() ?: "toggle"), "fallback_mode" to "settings_panel")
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
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_TOGGLE_BLUETOOTH, enable?.toString() ?: "toggle")
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_BLUETOOTH,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "opening Bluetooth Settings"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "toggle_bluetooth($enable)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = "bluetooth"
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        return if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
            AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_BLUETOOTH,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Opened Bluetooth Settings so you can $intentLabel safely.",
                data = mapOf("requested_state" to (enable?.toString() ?: "toggle"), "fallback_mode" to "settings_screen")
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
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_TOGGLE_AIRPLANE_MODE, enable?.toString() ?: "toggle")
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_AIRPLANE_MODE,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "opening Airplane Mode Settings"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "toggle_airplane_mode($enable)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = "airplane_mode"
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        return if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
            AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_TOGGLE_AIRPLANE_MODE,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Android does not permit apps to toggle Airplane Mode directly, so I opened Airplane Mode Settings for you to $intentLabel.",
                data = mapOf("requested_state" to (enable?.toString() ?: "toggle"), "fallback_mode" to "settings_screen")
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
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please specify the name of the Android app to open."
            )
        }
        val normalized = rawApp.lowercase()
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_OPEN_APP, normalized)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_APP,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "opening $rawApp"
            )
        }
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
        var verifiedPkg = ""
        if (res is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(850L)
            if (NovaAccessibilityService.isConnected()) {
                verifiedPkg = NovaAccessibilityService.currentForegroundPackage()
            }
            ActionContextTracker.GLOBAL.recordAppContext(
                packageName = verifiedPkg,
                appName = rawApp,
                actionType = AutomationActionType.OPEN_APP
            )
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_APP,
            result = res,
            extraData = buildMap {
                put("app_name", rawApp)
                if (verifiedPkg.isNotBlank()) put("foreground_package_after", verifiedPkg)
            }
        )
    }

    private suspend fun handleOpenCamera(): AiToolExecutionOutput {
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_OPEN_CAMERA)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_CAMERA,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "opening Camera"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "open_camera()",
            action = DeviceActionType.OPEN_CAMERA,
            target = "camera"
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_CAMERA,
            result = result
        )
    }

    private suspend fun handleOpenSettings(args: Map<String, Any?>): AiToolExecutionOutput {
        val target = args["target"]?.toString()?.trim()?.lowercase().orEmpty().ifBlank { "main" }
        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_OPEN_SETTINGS, target)
        if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return duplicateBlockedOutput(
                toolName = NovaDeviceTools.TOOL_OPEN_SETTINGS,
                windowMs = ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS,
                summary = "opening $target settings"
            )
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "open_settings($target)",
            action = DeviceActionType.OPEN_SETTINGS,
            target = target
        )
        val result = repository.processStructuredCommand(cmd, confirmed = true)
        if (result is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_OPEN_SETTINGS,
            result = result,
            extraData = mapOf("target" to target)
        )
    }

    /**
     * Phase 6 Phone Call Safety:
     * - Resolves contacts safely and rejects ambiguous matches (`ambiguous_target`).
     * - Requires explicit `confirmed = true` before launching call/dialer.
     * - Uses ACTION_CALL only with CALL_PHONE permission; otherwise ACTION_DIAL and reports honestly.
     * - Prevents duplicate calls via [ActionIdempotencyGuard].
     * - Verifies dialer/call foreground package when Accessibility is connected.
     */
    private suspend fun handleMakePhoneCall(args: Map<String, Any?>): AiToolExecutionOutput {
        val contactName = (args["contact_name"] ?: args["name"] ?: "").toString().trim()
        var number = (args["phone_number"] ?: args["number"] ?: args["phone"] ?: args["target"])
            ?.toString()?.trim().orEmpty()
        val speakerphone = extractBoolean(args["speakerphone"]) ?: false
        val confirmed = extractBoolean(args["confirmed"]) ?: false

        if (contactName.isBlank() && number.isBlank()) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Please specify a contact name or phone number to call."
            )
        }

        var resolvedDisplayName = contactName
        if (number.isBlank() && contactName.isNotBlank()) {
            val ctx = appContext
            if (ctx == null) {
                return AiToolExecutionOutput(
                    toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                    success = false,
                    status = ToolExecutionStatus.UNAVAILABLE,
                    message = "Contacts lookup context is unavailable."
                )
            }
            when (val resolution = ContactsLookupHelper.resolveContactSafely(ctx, contactName)) {
                is ContactResolutionOutcome.Unique -> {
                    number = resolution.contact.normalizedDigits
                    resolvedDisplayName = resolution.contact.displayName
                }
                is ContactResolutionOutcome.Ambiguous -> {
                    val preview = resolution.matches.joinToString("; ") { "${it.displayName} (${it.phoneNumber})" }
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                        success = false,
                        status = ToolExecutionStatus.AMBIGUOUS_TARGET,
                        message = resolution.message,
                        data = mapOf("matches" to preview)
                    )
                }
                is ContactResolutionOutcome.PermissionRequired -> {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                        success = false,
                        status = ToolExecutionStatus.PERMISSION_REQUIRED,
                        message = resolution.message
                    )
                }
                is ContactResolutionOutcome.NotFound -> {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                        success = false,
                        status = ToolExecutionStatus.NOT_FOUND,
                        message = resolution.message
                    )
                }
                is ContactResolutionOutcome.InvalidQuery -> {
                    return AiToolExecutionOutput(
                        toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                        success = false,
                        status = ToolExecutionStatus.INVALID_ARGUMENT,
                        message = resolution.message
                    )
                }
            }
        }

        val sanitizedDigits = number.replace(Regex("[^0-9+*#]"), "")
        if (sanitizedDigits.length < 3) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                success = false,
                status = ToolExecutionStatus.INVALID_ARGUMENT,
                message = "Invalid phone number '$number'."
            )
        }

        val displayTarget = if (resolvedDisplayName.isNotBlank()) {
            "$resolvedDisplayName ($sanitizedDigits)"
        } else {
            sanitizedDigits
        }
        val canDirectCall = repository.permissionManager.isCallPhoneGranted()
        val callModeLabel = if (canDirectCall) "direct call (ACTION_CALL)" else "Phone Dialer (ACTION_DIAL)"

        // Mandatory confirmation before initiating a call
        if (!confirmed) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                success = false,
                status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                message = "Confirm calling $displayTarget via $callModeLabel${if (speakerphone) " with speakerphone" else ""}?",
                data = mapOf(
                    "contact_name" to resolvedDisplayName,
                    "phone_number" to sanitizedDigits,
                    "call_mode" to if (canDirectCall) "ACTION_CALL" else "ACTION_DIAL",
                    "speakerphone" to speakerphone.toString()
                )
            )
        }

        val dedupKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_MAKE_PHONE_CALL, sanitizedDigits)
        if (idempotencyGuard.isDuplicate(dedupKey)) {
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                success = false,
                status = ToolExecutionStatus.CANCELLED,
                message = "Prevented duplicate phone call to $displayTarget within 45 seconds."
            )
        }

        val cmd = StructuredDeviceCommand(
            rawCommand = "make_phone_call($displayTarget)",
            action = DeviceActionType.MAKE_CALL,
            target = sanitizedDigits
        )
        val execRes = repository.processStructuredCommand(cmd, confirmed = true)
        if (execRes is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
            delay(950L)
            val dialerVerified = if (NovaAccessibilityService.isConnected()) {
                NovaAccessibilityService.isForegroundPackageOneOf("dialer", "telecom", "incallui", "phone", "contacts")
            } else {
                false
            }
            return AiToolExecutionOutput(
                toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = listOfNotNull(execRes.message, execRes.detail).joinToString(" "),
                data = mapOf(
                    "target" to displayTarget,
                    "call_mode" to if (canDirectCall) "ACTION_CALL" else "ACTION_DIAL",
                    "speakerphone_requested" to speakerphone.toString(),
                    "dialer_ui_verified" to dialerVerified.toString()
                )
            )
        }

        return mapStandardResult(
            toolName = NovaDeviceTools.TOOL_MAKE_PHONE_CALL,
            result = execRes,
            extraData = mapOf("target" to displayTarget)
        )
    }

    private suspend fun handleSendWhatsApp(args: Map<String, Any?>): AiToolExecutionOutput {
        // Delegate through the same hardened confirmation & disambiguation pipeline with auto_send = false
        val safeArgs = args.toMutableMap()
        safeArgs["auto_send"] = false
        return handleAutomateWhatsApp(safeArgs).copy(toolName = NovaDeviceTools.TOOL_SEND_WHATSAPP_MESSAGE)
    }

    private fun resolveInstalledWhatsAppPackage(): String? {
        val pm = appContext?.packageManager ?: return null
        return when {
            pm.getLaunchIntentForPackage("com.whatsapp") != null -> "com.whatsapp"
            pm.getLaunchIntentForPackage("com.whatsapp.w4b") != null -> "com.whatsapp.w4b"
            else -> null
        }
    }

    private fun mapStandardResult(
        toolName: String,
        result: DeviceExecutionResult,
        extraData: Map<String, String> = emptyMap()
    ): AiToolExecutionOutput = when (result) {
        is DeviceExecutionResult.Executed -> AiToolExecutionOutput(
            toolName = toolName,
            success = true,
            status = ToolExecutionStatus.EXECUTED,
            message = listOfNotNull(result.message, result.detail).joinToString(" "),
            data = extraData
        )
        is DeviceExecutionResult.PermissionRequired -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = ToolExecutionStatus.PERMISSION_REQUIRED,
            message = result.rationale,
            data = extraData
        )
        is DeviceExecutionResult.Unsupported -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = ToolExecutionStatus.UNSUPPORTED,
            message = result.explanation,
            data = extraData
        )
        is DeviceExecutionResult.Failed -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = ToolExecutionStatus.FAILED,
            message = result.message,
            data = extraData
        )
        is DeviceExecutionResult.NeedsConfirmation -> AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
            message = result.description,
            data = extraData
        )
    }

    private fun duplicateBlockedOutput(
        toolName: String,
        windowMs: Long,
        summary: String
    ): AiToolExecutionOutput {
        val seconds = ((windowMs + 500L) / 1000L).coerceAtLeast(1L)
        return AiToolExecutionOutput(
            toolName = toolName,
            success = false,
            status = ToolExecutionStatus.CANCELLED,
            message = "Prevented duplicate action ($summary) within ${seconds}s to avoid accidental retry side effects.",
            data = mapOf(
                "idempotency_blocked" to "true",
                "window_ms" to windowMs.toString()
            )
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
