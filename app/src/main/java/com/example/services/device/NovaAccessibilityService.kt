package com.example.services.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class ScreenUiElementSummary(
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val className: String,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val bounds: String,
    val isSelected: Boolean = false,
    val isChecked: Boolean = false,
    val isEnabled: Boolean = true,
    val isLongClickable: Boolean = false
)

data class ScreenUiTreeSnapshot(
    val foregroundPackage: String,
    val totalNodesScanned: Int,
    val visibleTexts: List<String>,
    val clickableItems: List<String>,
    val editableFields: List<String>,
    val scrollableContainers: List<String> = emptyList(),
    val isSensitiveScreen: Boolean = false,
    val sensitiveReason: String? = null,
    val elements: List<ScreenUiElementSummary>
) {
    fun toCompactPromptText(): String {
        val sb = StringBuilder()
        sb.appendLine("Active Foreground App Package: ${foregroundPackage.ifBlank { "unknown" }}")
        if (isSensitiveScreen) {
            sb.appendLine("PRIVACY NOTICE: ${sensitiveReason ?: "Sensitive screen detected; private fields are redacted."}")
        }
        if (visibleTexts.isNotEmpty()) {
            sb.appendLine("Visible Screen Text:")
            visibleTexts.take(45).forEach { line ->
                sb.appendLine("- $line")
            }
        }
        if (clickableItems.isNotEmpty()) {
            sb.appendLine("Clickable Buttons / Targets:")
            clickableItems.take(30).forEach { label ->
                sb.appendLine("- [CLICK] $label")
            }
        }
        if (editableFields.isNotEmpty()) {
            sb.appendLine("Editable Text Input Fields:")
            editableFields.take(10).forEach { field ->
                sb.appendLine("- [INPUT] $field")
            }
        }
        if (scrollableContainers.isNotEmpty()) {
            sb.appendLine("Scrollable Containers: ${scrollableContainers.take(6).joinToString(", ")}")
        }
        return sb.toString().trim()
    }
}

data class AccessibilityActionResult(
    val success: Boolean,
    val message: String,
    val matchedLabel: String? = null,
    val status: String = if (success) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
    val candidates: List<String> = emptyList(),
    val sensitiveCategory: String? = null
)

/**
 * Permission-based Android AccessibilityService powering sanitized screen inspection
 * and verified UI automation (exact-first click matching, foreground-app scoping,
 * ambiguous-target rejection, sensitive-button protection, text entry, directional scrolling,
 * Back/Home/Notifications/Quick Settings, screenshot, and lock screen).
 *
 * Privacy guardrails:
 * - Password fields (`node.isPassword`) are always masked.
 * - OTP codes, payment card numbers, and CVV values are redacted via [ScreenPrivacyGuard].
 * - Sensitive financial/auth packages are flagged so full screen data is protected.
 * - Screen text and private messages are never written to Logcat.
 */
class NovaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        Log.i(TAG, "NovaAccessibilityService connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()?.trim()
        if (!pkg.isNullOrBlank() && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastForegroundPackage = pkg
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instanceRef.get() === this) {
            instanceRef.clear()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instanceRef.get() === this) {
            instanceRef.clear()
        }
        super.onDestroy()
    }

    private fun getForegroundRootNodes(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { roots.add(it) }
        } catch (_: Exception) {
        }
        if (roots.isNotEmpty()) return roots

        try {
            windows?.forEach { win ->
                val winRoot = win.root
                if (winRoot != null && roots.none { it == winRoot }) {
                    roots.add(winRoot)
                }
            }
        } catch (_: Exception) {
        }
        return roots
    }

    private fun performTapAt(x: Float, y: Float, durationMs: Long = 70L): Boolean {
        if (x <= 0f || y <= 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(50L, 1_200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSync(gesture)
    }

    private fun performTapAtNormalized(xFraction: Float, yFraction: Float): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(320f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(480f)
        val x = (xFraction.coerceIn(0.02f, 0.98f)) * w
        val y = (yFraction.coerceIn(0.02f, 0.98f)) * h
        return performTapAt(x, y)
    }

    private fun performSwipe(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(320f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(480f)
        val cx = w * 0.5f
        val cy = h * 0.5f

        val (startX, startY, endX, endY) = when (direction.lowercase()) {
            "down", "next" -> Quad(cx, h * 0.76f, cx, h * 0.24f)
            "up", "previous" -> Quad(cx, h * 0.26f, cx, h * 0.78f)
            "right" -> Quad(w * 0.82f, cy, w * 0.18f, cy)
            "left" -> Quad(w * 0.18f, cy, w * 0.82f, cy)
            else -> Quad(cx, h * 0.76f, cx, h * 0.24f)
        }

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 320L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSync(gesture)
    }

    private fun dispatchGestureSync(gesture: GestureDescription): Boolean {
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val accepted = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed.set(true)
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        completed.set(false)
                        latch.countDown()
                    }
                },
                null
            )
        } catch (_: Exception) {
            false
        }
        if (!accepted) return false
        return try {
            val finishedInTime = latch.await(1_000L, TimeUnit.MILLISECONDS)
            finishedInTime && completed.get()
        } catch (_: InterruptedException) {
            false
        }
    }

    private data class Quad(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    companion object {
        private const val TAG = "NovaAccessibilitySvc"

        @Volatile
        private var instanceRef: WeakReference<NovaAccessibilityService> = WeakReference(null)

        @Volatile
        private var lastForegroundPackage: String = ""

        fun isConnected(): Boolean = instanceRef.get() != null

        fun currentForegroundPackage(): String {
            val svc = instanceRef.get()
            val activePkg = try {
                svc?.rootInActiveWindow?.packageName?.toString()
            } catch (_: Exception) {
                null
            }
            return activePkg?.takeIf { it.isNotBlank() } ?: lastForegroundPackage
        }

        fun isForegroundPackageOneOf(vararg packages: String): Boolean {
            val fg = currentForegroundPackage().lowercase()
            if (fg.isBlank()) return false
            return packages.any { pkg ->
                val clean = pkg.trim().lowercase()
                clean.isNotBlank() && (fg == clean || fg.contains(clean))
            }
        }

        fun hasVisibleTextMatching(vararg keywords: String): Boolean {
            val snapshot = captureUiTreeSummary(maxNodes = 120) ?: return false
            val combined = (snapshot.visibleTexts + snapshot.clickableItems)
                .joinToString(" ")
                .lowercase()
            return keywords.any { kw -> kw.isNotBlank() && combined.contains(kw.lowercase()) }
        }

        fun isEnabledInSystem(context: Context): Boolean {
            if (isConnected()) return true
            return try {
                val expectedComponent = ComponentName(
                    context.applicationContext,
                    NovaAccessibilityService::class.java
                )
                val enabledServices = Settings.Secure.getString(
                    context.applicationContext.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                if (enabledServices.isBlank()) return false
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabledServices)
                while (splitter.hasNext()) {
                    val item = splitter.next()
                    val parsed = ComponentName.unflattenFromString(item)
                    if (parsed != null && parsed == expectedComponent) {
                        return true
                    }
                }
                false
            } catch (_: Exception) {
                false
            }
        }

        fun captureUiTreeSummary(maxNodes: Int = 150): ScreenUiTreeSnapshot? {
            val service = instanceRef.get() ?: return null
            val roots = service.getForegroundRootNodes()
            if (roots.isEmpty()) return null

            val pkg = currentForegroundPackage()
            if (ScreenPrivacyGuard.isSensitivePackage(pkg)) {
                return ScreenUiTreeSnapshot(
                    foregroundPackage = pkg,
                    totalNodesScanned = 0,
                    visibleTexts = emptyList(),
                    clickableItems = emptyList(),
                    editableFields = emptyList(),
                    scrollableContainers = emptyList(),
                    isSensitiveScreen = true,
                    sensitiveReason = "Sensitive financial, payment, or authentication app ('$pkg') is active. Screen content is withheld for privacy.",
                    elements = emptyList()
                )
            }

            val visibleTexts = LinkedHashSet<String>()
            val clickableItems = LinkedHashSet<String>()
            val editableFields = LinkedHashSet<String>()
            val scrollableContainers = LinkedHashSet<String>()
            val elements = mutableListOf<ScreenUiElementSummary>()
            var scanned = 0
            var sensitiveContextDetected = false

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }

            while (queue.isNotEmpty() && scanned < maxNodes) {
                val node = queue.removeFirst()
                scanned++
                if (!node.isVisibleToUser) continue

                val isSensitivePassword = node.isPassword
                val rawText = if (isSensitivePassword) {
                    "[PASSWORD_HIDDEN]"
                } else {
                    ScreenPrivacyGuard.redactSensitiveText(node.text?.toString()?.trim().orEmpty())
                }
                val rawDesc = if (isSensitivePassword) {
                    ""
                } else {
                    ScreenPrivacyGuard.redactSensitiveText(node.contentDescription?.toString()?.trim().orEmpty())
                }
                val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isSensitivePassword) {
                    ScreenPrivacyGuard.redactSensitiveText(node.hintText?.toString()?.trim().orEmpty())
                } else {
                    ""
                }

                if (isSensitivePassword ||
                    ScreenPrivacyGuard.containsSensitiveFinancialOrAuthContext(rawText) ||
                    ScreenPrivacyGuard.containsSensitiveFinancialOrAuthContext(hintText)
                ) {
                    sensitiveContextDetected = true
                }

                val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val className = node.className?.toString()?.substringAfterLast('.').orEmpty()
                val bestLabel = listOf(rawText, rawDesc, hintText).firstOrNull { it.isNotBlank() }.orEmpty()

                if (rawText.isNotBlank()) {
                    visibleTexts.add(rawText.take(180))
                } else if (rawDesc.isNotBlank()) {
                    visibleTexts.add(rawDesc.take(180))
                }

                if (node.isClickable && bestLabel.isNotBlank() && !isSensitivePassword) {
                    clickableItems.add(bestLabel.take(90))
                }

                val isEdit = node.isEditable || className.contains("EditText", ignoreCase = true)
                if (isEdit) {
                    val label = if (isSensitivePassword) {
                        "[PASSWORD_FIELD]"
                    } else {
                        bestLabel.ifBlank { viewId.ifBlank { "Text Input" } }
                    }
                    editableFields.add(label.take(90))
                }

                if (node.isScrollable) {
                    scrollableContainers.add(viewId.ifBlank { className.ifBlank { "ScrollableView" } })
                }

                if (bestLabel.isNotBlank() || isEdit || node.isClickable || node.isScrollable) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    elements.add(
                        ScreenUiElementSummary(
                            text = rawText.take(120),
                            contentDescription = rawDesc.take(120),
                            viewId = viewId,
                            className = className,
                            isClickable = node.isClickable,
                            isEditable = isEdit,
                            isScrollable = node.isScrollable,
                            bounds = "${rect.left},${rect.top},${rect.right},${rect.bottom}",
                            isSelected = node.isSelected,
                            isChecked = node.isChecked,
                            isEnabled = node.isEnabled,
                            isLongClickable = node.isLongClickable
                        )
                    )
                }

                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { child ->
                        queue.add(child)
                    }
                }
            }

            return ScreenUiTreeSnapshot(
                foregroundPackage = pkg,
                totalNodesScanned = scanned,
                visibleTexts = visibleTexts.toList(),
                clickableItems = clickableItems.toList(),
                editableFields = editableFields.toList(),
                scrollableContainers = scrollableContainers.toList(),
                isSensitiveScreen = sensitiveContextDetected,
                sensitiveReason = if (sensitiveContextDetected) {
                    "Sensitive authentication or payment input fields were detected and masked."
                } else {
                    null
                },
                elements = elements
            )
        }

        fun clickByTextOrDescription(
            query: String,
            occurrenceIndex: Int? = null,
            allowSensitiveConfirmed: Boolean = false
        ): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions to click UI elements.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            val cleaned = query.trim()
            if (cleaned.isBlank()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Target label for click cannot be blank.",
                    status = ToolExecutionStatus.INVALID_ARGUMENT
                )
            }

            val fgPackage = currentForegroundPackage()
            if (ScreenPrivacyGuard.isSensitivePackage(fgPackage)) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Automated clicking is blocked inside sensitive financial or authentication app '$fgPackage'.",
                    status = ToolExecutionStatus.UNSUPPORTED
                )
            }

            val roots = service.getForegroundRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No active window is currently accessible on screen.",
                    status = ToolExecutionStatus.UNAVAILABLE
                )
            }

            val allCandidates = mutableListOf<ClickableUiCandidate<AccessibilityNodeInfo>>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }
            var visited = 0

            while (queue.isNotEmpty() && visited < 400) {
                val node = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser) continue

                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim().orEmpty()
                } else ""
                val nodePkg = node.packageName?.toString()?.trim().orEmpty()

                if (text.isNotBlank() || desc.isNotBlank() || viewId.isNotBlank() || hint.isNotBlank()) {
                    allCandidates += ClickableUiCandidate(
                        payload = node,
                        text = text,
                        contentDescription = desc,
                        viewId = viewId,
                        hint = hint,
                        packageName = nodePkg,
                        isClickable = node.isClickable,
                        isPassword = node.isPassword
                    )
                }

                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }

            return when (
                val selection = AccessibilityMatchSelector.selectTarget(
                    query = cleaned,
                    candidates = allCandidates,
                    foregroundPackage = fgPackage,
                    explicitOccurrenceIndex = occurrenceIndex,
                    allowSensitiveConfirmed = allowSensitiveConfirmed
                )
            ) {
                is ClickSelectionOutcome.NotFound -> AccessibilityActionResult(
                    success = false,
                    message = selection.message,
                    status = ToolExecutionStatus.NOT_FOUND
                )

                is ClickSelectionOutcome.Ambiguous -> AccessibilityActionResult(
                    success = false,
                    message = selection.message,
                    status = ToolExecutionStatus.AMBIGUOUS_TARGET,
                    candidates = selection.candidates.take(6).map { it.displayLabel }
                )

                is ClickSelectionOutcome.ConfirmationRequired -> AccessibilityActionResult(
                    success = false,
                    message = selection.message,
                    matchedLabel = selection.targetLabel,
                    status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                    sensitiveCategory = selection.category
                )

                is ClickSelectionOutcome.HardBlocked -> AccessibilityActionResult(
                    success = false,
                    message = selection.message,
                    matchedLabel = selection.targetLabel,
                    status = ToolExecutionStatus.UNSUPPORTED
                )

                is ClickSelectionOutcome.Selected -> {
                    val targetNode = selection.candidate.payload
                    val label = selection.candidate.displayLabel.ifBlank { cleaned }

                    var clickable: AccessibilityNodeInfo? = targetNode
                    var depth = 0
                    while (clickable != null && !clickable.isClickable && depth < 6) {
                        clickable = clickable.parent
                        depth++
                    }
                    if (clickable != null && clickable.isClickable) {
                        if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return AccessibilityActionResult(
                                success = true,
                                message = "Tapped '$label' (${selection.matchType} match).",
                                matchedLabel = label,
                                status = ToolExecutionStatus.EXECUTED
                            )
                        }
                    }

                    val rect = Rect()
                    targetNode.getBoundsInScreen(rect)
                    if (!rect.isEmpty) {
                        val tapped = service.performTapAt(rect.exactCenterX(), rect.exactCenterY())
                        if (tapped) {
                            return AccessibilityActionResult(
                                success = true,
                                message = "Tapped '$label' via screen gesture.",
                                matchedLabel = label,
                                status = ToolExecutionStatus.EXECUTED
                            )
                        }
                    }

                    AccessibilityActionResult(
                        success = false,
                        message = "Found '$label' on screen, but the target app rejected the click action.",
                        matchedLabel = label,
                        status = ToolExecutionStatus.FAILED
                    )
                }
            }
        }

        fun inputText(
            text: String,
            targetFieldHint: String? = null,
            autoClickSubmit: Boolean = false
        ): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions to type text.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            val fgPkg = currentForegroundPackage()
            if (ScreenPrivacyGuard.isSensitivePackage(fgPkg)) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Automated text entry is blocked inside sensitive app '$fgPkg'.",
                    status = ToolExecutionStatus.UNSUPPORTED
                )
            }
            val roots = service.getForegroundRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No active window is currently accessible.",
                    status = ToolExecutionStatus.UNAVAILABLE
                )
            }

            val editableNodes = mutableListOf<AccessibilityNodeInfo>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }
            var visited = 0
            while (queue.isNotEmpty() && visited < 400) {
                val node = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser || node.isPassword) continue
                val cls = node.className?.toString().orEmpty()
                if (node.isEditable || cls.contains("EditText", ignoreCase = true)) {
                    editableNodes.add(node)
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }

            if (editableNodes.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No editable text input box is currently visible on screen.",
                    status = ToolExecutionStatus.NOT_FOUND
                )
            }

            val hintQuery = targetFieldHint?.trim().orEmpty()
            val targetNode = when {
                hintQuery.isNotBlank() -> editableNodes.firstOrNull { node ->
                    val t = node.text?.toString().orEmpty()
                    val d = node.contentDescription?.toString().orEmpty()
                    val h = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString().orEmpty()
                    } else ""
                    val id = node.viewIdResourceName.orEmpty()
                    t.contains(hintQuery, true) ||
                        d.contains(hintQuery, true) ||
                        h.contains(hintQuery, true) ||
                        id.contains(hintQuery, true)
                } ?: editableNodes.firstOrNull { it.isFocused } ?: editableNodes.first()
                else -> editableNodes.firstOrNull { it.isFocused } ?: editableNodes.first()
            }

            targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val typed = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!typed) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Located the input field, but Android could not inject text into it.",
                    status = ToolExecutionStatus.FAILED
                )
            }

            if (autoClickSubmit) {
                // Only trigger IME search/enter action (never auto-tap sensitive Send/Post buttons here)
                var submitted = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    submitted = targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                if (!submitted) {
                    val safeSubmitCandidates = listOf("Search", "Go", "Done")
                    for (candidate in safeSubmitCandidates) {
                        if (clickByTextOrDescription(candidate, allowSensitiveConfirmed = false).success) {
                            submitted = true
                            break
                        }
                    }
                }
                return AccessibilityActionResult(
                    success = true,
                    message = if (submitted) {
                        "Entered text and triggered Search/Enter."
                    } else {
                        "Entered text into the input field."
                    },
                    status = ToolExecutionStatus.EXECUTED
                )
            }

            return AccessibilityActionResult(
                success = true,
                message = "Entered text into the input field.",
                status = ToolExecutionStatus.EXECUTED
            )
        }

        fun scrollScreen(direction: String): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions to scroll screens.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            val normalized = direction.trim().lowercase().ifBlank { "down" }
            if (normalized !in setOf("down", "up", "left", "right", "next", "previous")) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Unsupported scroll direction '$direction'. Use down, up, left, right, next, or previous.",
                    status = ToolExecutionStatus.INVALID_ARGUMENT
                )
            }
            val swiped = service.performSwipe(normalized)
            return if (swiped) {
                AccessibilityActionResult(
                    success = true,
                    message = "Scrolled $normalized.",
                    status = ToolExecutionStatus.EXECUTED
                )
            } else {
                AccessibilityActionResult(
                    success = false,
                    message = "Could not complete $normalized scroll gesture.",
                    status = ToolExecutionStatus.FAILED
                )
            }
        }

        fun goBack(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
                false
            }
        }

        fun goHome(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_HOME)
            } catch (_: Exception) {
                false
            }
        }

        fun openRecents(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_RECENTS)
            } catch (_: Exception) {
                false
            }
        }

        fun takeScreenshot(): Boolean {
            val service = instanceRef.get() ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            } catch (_: Exception) {
                false
            }
        }

        fun lockScreen(): Boolean {
            val service = instanceRef.get() ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } catch (_: Exception) {
                false
            }
        }

        fun openQuickSettings(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            } catch (_: Exception) {
                false
            }
        }

        fun openNotificationsShade(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Long-presses a visible UI element matching [query] via AccessibilityNodeInfo.ACTION_LONG_CLICK
         * first, falling back to a 650ms press gesture on the node's live bounds.
         */
        fun longClickByTextOrDescription(
            query: String,
            occurrenceIndex: Int? = null,
            allowSensitiveConfirmed: Boolean = false
        ): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            val cleaned = query.trim()
            if (cleaned.isBlank()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Target label for long-press cannot be blank.",
                    status = ToolExecutionStatus.INVALID_ARGUMENT
                )
            }
            val fgPackage = currentForegroundPackage()
            if (ScreenPrivacyGuard.isSensitivePackage(fgPackage)) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Automated long-press is blocked inside sensitive app '$fgPackage'.",
                    status = ToolExecutionStatus.UNSUPPORTED
                )
            }
            val roots = service.getForegroundRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No active window is currently accessible on screen.",
                    status = ToolExecutionStatus.UNAVAILABLE
                )
            }
            val allCandidates = mutableListOf<ClickableUiCandidate<AccessibilityNodeInfo>>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }
            var visited = 0
            while (queue.isNotEmpty() && visited < 400) {
                val node = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser) continue
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim().orEmpty()
                } else ""
                val nodePkg = node.packageName?.toString()?.trim().orEmpty()
                if (text.isNotBlank() || desc.isNotBlank() || viewId.isNotBlank() || hint.isNotBlank()) {
                    allCandidates += ClickableUiCandidate(
                        payload = node,
                        text = text,
                        contentDescription = desc,
                        viewId = viewId,
                        hint = hint,
                        packageName = nodePkg,
                        isClickable = node.isLongClickable || node.isClickable,
                        isPassword = node.isPassword
                    )
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }

            return when (
                val selection = AccessibilityMatchSelector.selectTarget(
                    query = cleaned,
                    candidates = allCandidates,
                    foregroundPackage = fgPackage,
                    explicitOccurrenceIndex = occurrenceIndex,
                    allowSensitiveConfirmed = allowSensitiveConfirmed
                )
            ) {
                is ClickSelectionOutcome.NotFound -> AccessibilityActionResult(false, selection.message, status = ToolExecutionStatus.NOT_FOUND)
                is ClickSelectionOutcome.Ambiguous -> AccessibilityActionResult(
                    false, selection.message, status = ToolExecutionStatus.AMBIGUOUS_TARGET,
                    candidates = selection.candidates.take(6).map { it.displayLabel }
                )
                is ClickSelectionOutcome.ConfirmationRequired -> AccessibilityActionResult(
                    false, selection.message, matchedLabel = selection.targetLabel,
                    status = ToolExecutionStatus.CONFIRMATION_REQUIRED, sensitiveCategory = selection.category
                )
                is ClickSelectionOutcome.HardBlocked -> AccessibilityActionResult(
                    false, selection.message, matchedLabel = selection.targetLabel, status = ToolExecutionStatus.UNSUPPORTED
                )
                is ClickSelectionOutcome.Selected -> {
                    val targetNode = selection.candidate.payload
                    val label = selection.candidate.displayLabel.ifBlank { cleaned }
                    var longClickable: AccessibilityNodeInfo? = targetNode
                    var depth = 0
                    while (longClickable != null && !longClickable.isLongClickable && depth < 6) {
                        longClickable = longClickable.parent
                        depth++
                    }
                    if (longClickable != null && longClickable.isLongClickable) {
                        if (longClickable.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                            return AccessibilityActionResult(
                                success = true,
                                message = "Long-pressed '$label'.",
                                matchedLabel = label,
                                status = ToolExecutionStatus.EXECUTED
                            )
                        }
                    }
                    val rect = Rect()
                    targetNode.getBoundsInScreen(rect)
                    if (!rect.isEmpty && service.performTapAt(rect.exactCenterX(), rect.exactCenterY(), durationMs = 680L)) {
                        return AccessibilityActionResult(
                            success = true,
                            message = "Long-pressed '$label' via screen gesture.",
                            matchedLabel = label,
                            status = ToolExecutionStatus.EXECUTED
                        )
                    }
                    AccessibilityActionResult(
                        success = false,
                        message = "Found '$label', but could not perform long-press.",
                        matchedLabel = label,
                        status = ToolExecutionStatus.FAILED
                    )
                }
            }
        }

        /**
         * Dynamic fallback coordinate tap used ONLY when Accessibility node lookup fails
         * and OCR/visual analysis returned a verified normalized coordinate on the unchanged screen.
         */
        fun tapNormalizedCoordinates(xFraction: Float, yFraction: Float): Boolean {
            val service = instanceRef.get() ?: return false
            val fgPkg = currentForegroundPackage()
            if (ScreenPrivacyGuard.isSensitivePackage(fgPkg)) return false
            return service.performTapAtNormalized(xFraction, yFraction)
        }

        /**
         * Locates a visible SeekBar / media timebar node and scrubs proportionally to [progressFraction] (0f..1f).
         */
        fun seekHorizontalSlider(progressFraction: Float): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is required to seek video playback.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            val roots = service.getForegroundRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No active media player window found.",
                    status = ToolExecutionStatus.UNAVAILABLE
                )
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }
            var visited = 0
            var seekBarNode: AccessibilityNodeInfo? = null
            while (queue.isNotEmpty() && visited < 350) {
                val node = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser) continue
                val cls = node.className?.toString().orEmpty()
                val viewId = node.viewIdResourceName.orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                if (cls.contains("SeekBar", ignoreCase = true) ||
                    viewId.contains("time_bar", ignoreCase = true) ||
                    viewId.contains("seekbar", ignoreCase = true) ||
                    desc.contains("seek", ignoreCase = true)
                ) {
                    seekBarNode = node
                    break
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
            val bar = seekBarNode ?: return AccessibilityActionResult(
                success = false,
                message = "Could not locate a visible video seek bar on screen.",
                status = ToolExecutionStatus.NOT_FOUND
            )
            val rect = Rect()
            bar.getBoundsInScreen(rect)
            if (rect.isEmpty || rect.width() < 40) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Video seek bar bounds are not currently interactive.",
                    status = ToolExecutionStatus.UNAVAILABLE
                )
            }
            val clamped = progressFraction.coerceIn(0.02f, 0.98f)
            val targetX = rect.left + rect.width() * clamped
            val targetY = rect.exactCenterY()
            val ok = service.performTapAt(targetX, targetY)
            return AccessibilityActionResult(
                success = ok,
                message = if (ok) "Adjusted playback position on the seek bar." else "Seek gesture was cancelled by the media player.",
                status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED
            )
        }

        /**
         * Finds and clicks a visible UI element by Android view resource ID (exact full ID or short suffix
         * after `/`), scoped strictly to the foreground non-sensitive app.
         */
        fun clickByResourceId(
            resourceId: String,
            allowSensitiveConfirmed: Boolean = false
        ): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            val cleaned = resourceId.trim()
            if (cleaned.isBlank()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Resource ID cannot be blank.",
                    status = ToolExecutionStatus.INVALID_ARGUMENT
                )
            }
            val fgPackage = currentForegroundPackage()
            if (ScreenPrivacyGuard.isSensitivePackage(fgPackage)) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Automated interaction is blocked inside sensitive app '$fgPackage'.",
                    status = ToolExecutionStatus.UNSUPPORTED
                )
            }
            val roots = service.getForegroundRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No active window is currently accessible on screen.",
                    status = ToolExecutionStatus.UNAVAILABLE
                )
            }

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }
            var visited = 0
            var matchedNode: AccessibilityNodeInfo? = null
            val targetLower = cleaned.lowercase()

            while (queue.isNotEmpty() && visited < 450) {
                val node = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser || node.isPassword) continue
                val fullId = node.viewIdResourceName?.trim().orEmpty()
                val shortId = fullId.substringAfterLast('/')
                if (fullId.isNotBlank() &&
                    (fullId.equals(targetLower, ignoreCase = true) || shortId.equals(targetLower, ignoreCase = true))
                ) {
                    matchedNode = node
                    break
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }

            val targetNode = matchedNode ?: return AccessibilityActionResult(
                success = false,
                message = "No visible UI element matched resource ID '$cleaned'.",
                status = ToolExecutionStatus.NOT_FOUND
            )

            val label = targetNode.text?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                ?: targetNode.contentDescription?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                ?: cleaned

            if (SensitiveActionClassifier.isHardBlockedSystemPermissionButton(label)) {
                return AccessibilityActionResult(
                    success = false,
                    message = "System permission dialog button '$label' cannot be auto-clicked. Please tap it manually.",
                    matchedLabel = label,
                    status = ToolExecutionStatus.UNSUPPORTED
                )
            }
            val sensitiveCheck = SensitiveActionClassifier.inspectClickTarget(label)
            if (sensitiveCheck.isSensitive && !allowSensitiveConfirmed) {
                return AccessibilityActionResult(
                    success = false,
                    message = sensitiveCheck.reason.ifBlank {
                        "Explicit confirmation is required before tapping sensitive control '$label'."
                    },
                    matchedLabel = label,
                    status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                    sensitiveCategory = sensitiveCheck.category
                )
            }

            var clickable: AccessibilityNodeInfo? = targetNode
            var depth = 0
            while (clickable != null && !clickable.isClickable && depth < 6) {
                clickable = clickable.parent
                depth++
            }
            if (clickable != null && clickable.isClickable && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return AccessibilityActionResult(
                    success = true,
                    message = "Tapped '$label' ($cleaned).",
                    matchedLabel = label,
                    status = ToolExecutionStatus.EXECUTED
                )
            }
            val rect = Rect()
            targetNode.getBoundsInScreen(rect)
            if (!rect.isEmpty && service.performTapAt(rect.exactCenterX(), rect.exactCenterY())) {
                return AccessibilityActionResult(
                    success = true,
                    message = "Tapped '$label' ($cleaned) via screen gesture.",
                    matchedLabel = label,
                    status = ToolExecutionStatus.EXECUTED
                )
            }
            return AccessibilityActionResult(
                success = false,
                message = "Found '$cleaned', but could not click it.",
                matchedLabel = label,
                status = ToolExecutionStatus.FAILED
            )
        }

        /**
         * Copies sanitized visible screen text to Android clipboard when screen is non-sensitive.
         */
        fun copyVisibleScreenText(context: Context): AccessibilityActionResult {
            val snapshot = captureUiTreeSummary(maxNodes = 180)
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Enable Accessibility Service in Tools → Permissions to read or copy screen text.",
                    status = ToolExecutionStatus.PERMISSION_REQUIRED
                )
            if (snapshot.isSensitiveScreen) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Screen copying is blocked on sensitive/protected screens for your privacy.",
                    status = ToolExecutionStatus.UNSUPPORTED
                )
            }
            val joined = snapshot.visibleTexts.take(30).joinToString("\n").trim()
            if (joined.isBlank()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "No visible text was found on the current screen to copy.",
                    status = ToolExecutionStatus.NOT_FOUND
                )
            }
            return try {
                val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Nova Screen Text", joined))
                    AccessibilityActionResult(
                        success = true,
                        message = "Copied visible screen text to clipboard.",
                        status = ToolExecutionStatus.EXECUTED
                    )
                } else {
                    AccessibilityActionResult(
                        success = false,
                        message = "Clipboard service is unavailable.",
                        status = ToolExecutionStatus.UNAVAILABLE
                    )
                }
            } catch (_: Exception) {
                AccessibilityActionResult(
                    success = false,
                    message = "Could not copy screen text to clipboard.",
                    status = ToolExecutionStatus.FAILED
                )
            }
        }
    }
}
