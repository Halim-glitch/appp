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
    val bounds: String
)

data class ScreenUiTreeSnapshot(
    val foregroundPackage: String,
    val totalNodesScanned: Int,
    val visibleTexts: List<String>,
    val clickableItems: List<String>,
    val editableFields: List<String>,
    val elements: List<ScreenUiElementSummary>
) {
    fun toCompactPromptText(): String {
        val sb = StringBuilder()
        sb.appendLine("Active Foreground App Package: ${foregroundPackage.ifBlank { "unknown" }}")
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
        return sb.toString().trim()
    }
}

data class AccessibilityActionResult(
    val success: Boolean,
    val message: String,
    val matchedLabel: String? = null
)

/**
 * Full-capability Android AccessibilityService powering hands-free screen understanding
 * and autonomous UI automation (clicking buttons, typing text, scrolling feeds/reels,
 * navigating back/home, taking screenshots, and biometric-safe screen locking).
 *
 * Security guardrail: password fields (`node.isPassword`) are always masked and never read.
 */
class NovaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        Log.i(TAG, "NovaAccessibilityService connected with UI automation & gesture support.")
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

    private fun getAllRootNodes(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { roots.add(it) }
        } catch (_: Exception) {
        }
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

    private fun performTapAt(x: Float, y: Float): Boolean {
        if (x <= 0f || y <= 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 70L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSync(gesture)
    }

    private fun performSwipe(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(320f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(480f)
        val cx = w * 0.5f
        val cy = h * 0.5f

        val (startX, startY, endX, endY) = when (direction.lowercase()) {
            // Scroll down = swipe finger UP so content moves down (next reel / lower items)
            "down", "next" -> Quad(cx, h * 0.76f, cx, h * 0.24f)
            // Scroll up = swipe finger DOWN so content moves up (previous reel / top)
            "up", "previous" -> Quad(cx, h * 0.26f, cx, h * 0.78f)
            // Scroll right = swipe finger LEFT
            "right" -> Quad(w * 0.82f, cy, w * 0.18f, cy)
            // Scroll left = swipe finger RIGHT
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
        } catch (e: Exception) {
            Log.w(TAG, "dispatchGesture failed", e)
            false
        }
        if (!accepted) return false
        return try {
            latch.await(900L, TimeUnit.MILLISECONDS)
            completed.get() || accepted
        } catch (_: InterruptedException) {
            accepted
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

        fun captureUiTreeSummary(maxNodes: Int = 140): ScreenUiTreeSnapshot? {
            val service = instanceRef.get() ?: return null
            val roots = service.getAllRootNodes()
            if (roots.isEmpty()) return null

            val visibleTexts = LinkedHashSet<String>()
            val clickableItems = LinkedHashSet<String>()
            val editableFields = LinkedHashSet<String>()
            val elements = mutableListOf<ScreenUiElementSummary>()
            var scanned = 0
            val pkg = currentForegroundPackage()

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }

            while (queue.isNotEmpty() && scanned < maxNodes) {
                val node = queue.removeFirst()
                scanned++
                if (!node.isVisibleToUser) continue

                val isSensitivePassword = node.isPassword
                val rawText = if (isSensitivePassword) "[PASSWORD_HIDDEN]" else node.text?.toString()?.trim().orEmpty()
                val rawDesc = if (isSensitivePassword) "" else node.contentDescription?.toString()?.trim().orEmpty()
                val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isSensitivePassword) {
                    node.hintText?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
                val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val className = node.className?.toString()?.substringAfterLast('.').orEmpty()
                val bestLabel = listOf(rawText, rawDesc, hintText).firstOrNull { it.isNotBlank() }.orEmpty()

                if (rawText.isNotBlank()) {
                    visibleTexts.add(rawText.take(180))
                } else if (rawDesc.isNotBlank()) {
                    visibleTexts.add(rawDesc.take(180))
                }

                if (node.isClickable && bestLabel.isNotBlank()) {
                    clickableItems.add(bestLabel.take(90))
                }

                val isEdit = node.isEditable || className.contains("EditText", ignoreCase = true)
                if (isEdit) {
                    val label = bestLabel.ifBlank { viewId.ifBlank { "Text Input" } }
                    editableFields.add(label.take(90))
                }

                if (bestLabel.isNotBlank() || isEdit || node.isClickable) {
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
                            bounds = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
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
                elements = elements
            )
        }

        fun clickByTextOrDescription(query: String, occurrenceIndex: Int = 0): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions to click UI elements automatically."
                )
            val cleaned = query.trim()
            if (cleaned.isBlank()) {
                return AccessibilityActionResult(false, "Target label for click cannot be blank.")
            }

            val roots = service.getAllRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(false, "No active window is currently accessible on screen.")
            }

            val exactMatches = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
            val partialMatches = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            roots.forEach { queue.add(it) }
            var visited = 0

            while (queue.isNotEmpty() && visited < 400) {
                val node = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser || node.isPassword) continue

                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim().orEmpty()
                } else ""

                val exact = text.equals(cleaned, ignoreCase = true) ||
                    desc.equals(cleaned, ignoreCase = true) ||
                    viewId.equals(cleaned, ignoreCase = true) ||
                    hint.equals(cleaned, ignoreCase = true)

                val partial = !exact && (
                    text.contains(cleaned, ignoreCase = true) ||
                        desc.contains(cleaned, ignoreCase = true) ||
                        viewId.contains(cleaned, ignoreCase = true) ||
                        hint.contains(cleaned, ignoreCase = true)
                    )

                val matchedLabel = listOf(text, desc, hint, viewId).firstOrNull { it.isNotBlank() } ?: cleaned
                if (exact) {
                    exactMatches.add(node to matchedLabel)
                } else if (partial) {
                    partialMatches.add(node to matchedLabel)
                }

                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }

            val candidates = if (exactMatches.isNotEmpty()) exactMatches else partialMatches
            if (candidates.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    message = "Could not find any visible element matching '$cleaned' on the current screen."
                )
            }

            val pickedIndex = occurrenceIndex.coerceIn(0, candidates.lastIndex)
            val (targetNode, label) = candidates[pickedIndex]

            // Walk up to nearest clickable ancestor and try ACTION_CLICK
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
                        message = "Tapped '$label'.",
                        matchedLabel = label
                    )
                }
            }

            // Fallback: gesture tap right at the center of the node bounds
            val rect = Rect()
            targetNode.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                val tapped = service.performTapAt(rect.exactCenterX(), rect.exactCenterY())
                if (tapped) {
                    return AccessibilityActionResult(
                        success = true,
                        message = "Tapped '$label' via screen gesture.",
                        matchedLabel = label
                    )
                }
            }

            return AccessibilityActionResult(
                success = false,
                message = "Found '$label' on screen, but the target app blocked the click action.",
                matchedLabel = label
            )
        }

        fun inputText(
            text: String,
            targetFieldHint: String? = null,
            autoClickSubmit: Boolean = false
        ): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions to type text automatically."
                )
            val roots = service.getAllRootNodes()
            if (roots.isEmpty()) {
                return AccessibilityActionResult(false, "No active window is currently accessible.")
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
                    message = "No editable text input box is currently visible on screen."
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
                    message = "Located the input field, but Android could not inject text into it."
                )
            }

            if (autoClickSubmit) {
                // Try IME enter action first (API 30+), then common Send/Search buttons
                var submitted = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    submitted = targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                if (!submitted) {
                    val submitCandidates = listOf("Send", "Search", "Go", "Done", "Post")
                    for (candidate in submitCandidates) {
                        if (clickByTextOrDescription(candidate).success) {
                            submitted = true
                            break
                        }
                    }
                }
                return AccessibilityActionResult(
                    success = true,
                    message = if (submitted) {
                        "Typed '$text' and submitted."
                    } else {
                        "Typed '$text' into the field."
                    }
                )
            }

            return AccessibilityActionResult(
                success = true,
                message = "Typed '$text' into the input field."
            )
        }

        fun scrollScreen(direction: String): AccessibilityActionResult {
            val service = instanceRef.get()
                ?: return AccessibilityActionResult(
                    success = false,
                    message = "Accessibility Service is not enabled. Enable it in Tools → Permissions to scroll screens."
                )
            val normalized = direction.trim().lowercase().ifBlank { "down" }
            val swiped = service.performSwipe(normalized)
            return if (swiped) {
                AccessibilityActionResult(true, "Scrolled $normalized.")
            } else {
                AccessibilityActionResult(false, "Could not perform $normalized scroll gesture.")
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
            } catch (e: Exception) {
                Log.w(TAG, "GLOBAL_ACTION_TAKE_SCREENSHOT failed", e)
                false
            }
        }

        fun lockScreen(): Boolean {
            val service = instanceRef.get() ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } catch (e: Exception) {
                Log.w(TAG, "GLOBAL_ACTION_LOCK_SCREEN failed", e)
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
    }
}
