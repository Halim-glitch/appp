package com.example.services.device

import java.util.Locale

/**
 * Standardized execution status codes returned across all AI device control & automation tools.
 */
object ToolExecutionStatus {
    const val EXECUTED = "executed"
    const val CONFIRMATION_REQUIRED = "confirmation_required"
    const val PERMISSION_REQUIRED = "permission_required"
    const val UNSUPPORTED = "unsupported"
    const val UNAVAILABLE = "unavailable"
    const val INVALID_ARGUMENT = "invalid_argument"
    const val NOT_FOUND = "not_found"
    const val AMBIGUOUS_TARGET = "ambiguous_target"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"

    val ALL_VALID_STATUSES: Set<String> = setOf(
        EXECUTED,
        CONFIRMATION_REQUIRED,
        PERMISSION_REQUIRED,
        UNSUPPORTED,
        UNAVAILABLE,
        INVALID_ARGUMENT,
        NOT_FOUND,
        AMBIGUOUS_TARGET,
        FAILED,
        CANCELLED
    )
}

/**
 * Privacy guardrails for Screen Vision and Accessibility UI tree inspection.
 *
 * - Identifies sensitive banking, payment, UPI, wallet, authenticator, and password-manager apps.
 * - Redacts OTPs, authentication codes, payment card numbers, CVVs, and PIN-like secrets before
 *   screen text is handed to any AI model.
 */
object ScreenPrivacyGuard {

    private val SENSITIVE_PACKAGE_KEYWORDS = listOf(
        "bank", "paytm", "phonepe", "paisa", "gpay", "tez", "bhim", "upi",
        "razorpay", "paypal", "stripe", "venmo", "cashapp", "wallet",
        "authenticator", "authy", "1password", "bitwarden", "keepass", "lastpass", "dashlane",
        "cred", "hdfc", "icici", "sbi", "axis", "kotak", "yono", "chase", "wellsfargo",
        "citibank", "amex", "revolut", "wise", "binance", "coinbase", "metamask", "trustwallet",
        "keyguard", "biometric", "lockscreen", "credential"
    )

    private val SENSITIVE_TEXT_KEYWORDS = listOf(
        "enter upi pin", "upi pin", "enter mpin", "mpin", "enter cvv", "cvv",
        "card number", "expiry date", "one time password", "verification code",
        "security code", "enter otp", "your otp", "2fa code", "authenticator code",
        "netbanking password", "transaction pin", "atm pin"
    )

    private val OTP_CONTEXT_REGEX = Regex(
        pattern = "(?i)(otp|verification\\s+code|security\\s+code|passcode|auth(?:entication)?\\s+code|pin|code\\s+is)([^0-9]{0,16})(\\b\\d{4,8}\\b)"
    )

    private val CARD_NUMBER_REGEX = Regex(
        pattern = "\\b(?:\\d[ -]?){13,19}\\b"
    )

    private val CVV_CONTEXT_REGEX = Regex(
        pattern = "(?i)\\b(cvv|cvc|cid)\\b(\\s*[:#-]?\\s*)(\\d{3,4})\\b"
    )

    fun isSensitivePackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.US).orEmpty()
        if (pkg.isBlank()) return false
        return SENSITIVE_PACKAGE_KEYWORDS.any { pkg.contains(it) }
    }

    fun containsSensitiveFinancialOrAuthContext(text: String?): Boolean {
        val lower = text?.trim()?.lowercase(Locale.US).orEmpty()
        if (lower.isBlank()) return false
        return SENSITIVE_TEXT_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * Masks OTP codes, card numbers, and CVV values in visible screen text so private
     * authentication or payment credentials are never sent to the AI model.
     */
    fun redactSensitiveText(rawText: String): String {
        if (rawText.isBlank()) return rawText
        var sanitized = OTP_CONTEXT_REGEX.replace(rawText) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[OTP_REDACTED]"
        }
        sanitized = CVV_CONTEXT_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[CVV_REDACTED]"
        }
        sanitized = CARD_NUMBER_REGEX.replace(sanitized) { match ->
            val digitsOnly = match.value.filter { it.isDigit() }
            if (digitsOnly.length in 13..19 && looksLikePaymentCard(digitsOnly)) {
                "[CARD_REDACTED]"
            } else {
                match.value
            }
        }
        return sanitized
    }

    /**
     * Standard Luhn checksum check so regular long reference/order IDs are not over-redacted
     * while real payment card numbers (13–19 digits passing Luhn) are reliably masked.
     */
    private fun looksLikePaymentCard(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }
}

/**
 * Classifies UI click targets that require explicit user confirmation before Accessibility
 * automation is permitted to tap them.
 */
object SensitiveActionClassifier {

    data class SensitiveCheck(
        val isSensitive: Boolean,
        val category: String = "",
        val reason: String = ""
    )

    private val PAYMENT_PATTERNS = listOf(
        Regex("(?i)\\b(pay|pay\\s+now|confirm\\s+pay|checkout|place\\s+order|buy\\s+now|purchase|confirm\\s+purchase|complete\\s+payment|transfer\\s+money|send\\s+money|proceed\\s+to\\s+pay)\\b")
    )

    private val DELETE_PATTERNS = listOf(
        Regex("(?i)\\b(delete|remove\\s+permanently|erase|wipe|uninstall|clear\\s+all|factory\\s+reset|deactivate\\s+account|delete\\s+account)\\b")
    )

    private val SEND_PATTERNS = listOf(
        Regex("(?i)^(send|send\\s+message|post|publish|submit\\s+payment|tweet)$")
    )

    private val SUBSCRIBE_PATTERNS = listOf(
        Regex("(?i)^(subscribe|unsubscribe|start\\s+trial|confirm\\s+subscription)$")
    )

    private val ACCOUNT_SECURITY_PATTERNS = listOf(
        Regex("(?i)\\b(sign\\s+out|log\\s+out|logout|change\\s+password|reset\\s+password|two-factor|2fa|revoke\\s+access|disable\\s+lock|remove\\s+pin)\\b")
    )

    private val PERMISSION_GRANT_PATTERNS = listOf(
        Regex("(?i)^(allow|while\\s+using\\s+the\\s+app|only\\s+this\\s+time|allow\\s+all|grant|start\\s+now|activate\\s+this\\s+device\\s+admin\\s+app|turn\\s+on\\s+accessibility)$")
    )

    fun inspectClickTarget(label: String): SensitiveCheck {
        val clean = label.trim()
        if (clean.isBlank()) return SensitiveCheck(false)

        if (PAYMENT_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SensitiveCheck(
                isSensitive = true,
                category = "payment_or_purchase",
                reason = "Clicking '$clean' appears to confirm a payment or purchase and requires your explicit confirmation."
            )
        }
        if (DELETE_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SensitiveCheck(
                isSensitive = true,
                category = "destructive_delete",
                reason = "Clicking '$clean' is a destructive delete/remove action and requires your explicit confirmation."
            )
        }
        if (SEND_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SensitiveCheck(
                isSensitive = true,
                category = "send_or_publish",
                reason = "Clicking '$clean' sends or publishes content externally and requires your explicit confirmation."
            )
        }
        if (SUBSCRIBE_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SensitiveCheck(
                isSensitive = true,
                category = "subscription",
                reason = "Clicking '$clean' changes a channel or plan subscription and requires your explicit confirmation."
            )
        }
        if (ACCOUNT_SECURITY_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SensitiveCheck(
                isSensitive = true,
                category = "account_security",
                reason = "Clicking '$clean' modifies account sign-in or security settings and requires your explicit confirmation."
            )
        }
        if (PERMISSION_GRANT_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SensitiveCheck(
                isSensitive = true,
                category = "system_permission_grant",
                reason = "System permission dialog button '$clean' cannot be auto-granted without direct user tap."
            )
        }
        return SensitiveCheck(false)
    }

    /**
     * System permission grant dialogs should NEVER be auto-clicked by Accessibility, even if confirmed.
     */
    fun isHardBlockedSystemPermissionButton(label: String): Boolean {
        val clean = label.trim()
        return PERMISSION_GRANT_PATTERNS.any { it.containsMatchIn(clean) }
    }
}

/**
 * Pure-Kotlin node candidate model for deterministic, unit-testable Accessibility click selection.
 */
data class ClickableUiCandidate<T>(
    val payload: T,
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val hint: String,
    val packageName: String,
    val isClickable: Boolean,
    val isPassword: Boolean
) {
    val displayLabel: String
        get() = listOf(text, contentDescription, hint, viewId)
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
}

sealed interface ClickSelectionOutcome<out T> {
    data class Selected<T>(
        val candidate: ClickableUiCandidate<T>,
        val matchType: String
    ) : ClickSelectionOutcome<T>

    data class Ambiguous<T>(
        val candidates: List<ClickableUiCandidate<T>>,
        val message: String
    ) : ClickSelectionOutcome<T>

    data class ConfirmationRequired(
        val targetLabel: String,
        val category: String,
        val message: String
    ) : ClickSelectionOutcome<Nothing>

    data class HardBlocked(
        val targetLabel: String,
        val message: String
    ) : ClickSelectionOutcome<Nothing>

    data class NotFound(
        val message: String
    ) : ClickSelectionOutcome<Nothing>
}

/**
 * Deterministic Accessibility target selector:
 * 1. Restricts matches to the active foreground app package when known.
 * 2. Excludes password nodes.
 * 3. Prefers exact matches over partial matches.
 * 4. Refuses to blindly click when multiple ambiguous matches exist (unless explicit occurrenceIndex provided).
 * 5. Blocks sensitive UI buttons (payment, delete, send, subscribe, sign-out, permissions) unless authorized.
 */
object AccessibilityMatchSelector {

    fun <T> selectTarget(
        query: String,
        candidates: List<ClickableUiCandidate<T>>,
        foregroundPackage: String?,
        explicitOccurrenceIndex: Int? = null,
        allowSensitiveConfirmed: Boolean = false
    ): ClickSelectionOutcome<T> {
        val cleaned = query.trim()
        if (cleaned.isBlank()) {
            return ClickSelectionOutcome.NotFound("Target label for click cannot be blank.")
        }

        // System permission grant buttons are NEVER auto-clickable by Accessibility
        if (SensitiveActionClassifier.isHardBlockedSystemPermissionButton(cleaned)) {
            return ClickSelectionOutcome.HardBlocked(
                targetLabel = cleaned,
                message = "For Android security, permission dialog button '$cleaned' must be tapped directly by you."
            )
        }

        val fgPkg = foregroundPackage?.trim().orEmpty()
        val scopedCandidates = candidates.filter { c ->
            !c.isPassword && (fgPkg.isBlank() || c.packageName.isBlank() || c.packageName == fgPkg)
        }

        val exactMatches = mutableListOf<ClickableUiCandidate<T>>()
        val partialMatches = mutableListOf<ClickableUiCandidate<T>>()

        for (c in scopedCandidates) {
            val isExact = c.text.equals(cleaned, ignoreCase = true) ||
                c.contentDescription.equals(cleaned, ignoreCase = true) ||
                c.viewId.equals(cleaned, ignoreCase = true) ||
                c.hint.equals(cleaned, ignoreCase = true)

            if (isExact) {
                exactMatches += c
            } else {
                val isPartial = c.text.contains(cleaned, ignoreCase = true) ||
                    c.contentDescription.contains(cleaned, ignoreCase = true) ||
                    c.viewId.contains(cleaned, ignoreCase = true) ||
                    c.hint.contains(cleaned, ignoreCase = true)
                if (isPartial) {
                    partialMatches += c
                }
            }
        }

        val chosenPool: List<ClickableUiCandidate<T>>
        val matchType: String
        when {
            exactMatches.isNotEmpty() -> {
                // Prefer clickable exact matches if both clickable and non-clickable labels match
                val clickableExact = exactMatches.filter { it.isClickable }
                chosenPool = if (clickableExact.isNotEmpty()) clickableExact else exactMatches
                matchType = "exact"
            }
            partialMatches.isNotEmpty() -> {
                val clickablePartial = partialMatches.filter { it.isClickable }
                chosenPool = if (clickablePartial.isNotEmpty()) clickablePartial else partialMatches
                matchType = "partial"
            }
            else -> {
                return ClickSelectionOutcome.NotFound(
                    message = "Could not find any visible element matching '$cleaned' in the current foreground app."
                )
            }
        }

        // Deduplicate by displayLabel + viewId to detect genuinely ambiguous distinct targets
        val distinctLabels = chosenPool.map { it.displayLabel.lowercase(Locale.US) }.distinct()
        if (chosenPool.size > 1 && explicitOccurrenceIndex == null) {
            val isAmbiguous = matchType == "partial" || distinctLabels.size > 1 || chosenPool.size > 1
            if (isAmbiguous) {
                val preview = chosenPool.take(5).mapIndexed { idx, c ->
                    "[$idx] ${c.displayLabel.ifBlank { c.viewId }}"
                }.joinToString(", ")
                return ClickSelectionOutcome.Ambiguous(
                    candidates = chosenPool,
                    message = "Multiple visible elements matched '$cleaned': $preview. Specify an exact label or occurrence_index."
                )
            }
        }

        val idx = (explicitOccurrenceIndex ?: 0)
        if (idx !in chosenPool.indices) {
            return ClickSelectionOutcome.NotFound(
                message = "Requested occurrence_index $idx is out of bounds (${chosenPool.size} matching element(s))."
            )
        }

        val picked = chosenPool[idx]
        val pickedLabel = picked.displayLabel.ifBlank { cleaned }

        if (SensitiveActionClassifier.isHardBlockedSystemPermissionButton(pickedLabel)) {
            return ClickSelectionOutcome.HardBlocked(
                targetLabel = pickedLabel,
                message = "For Android security, permission dialog button '$pickedLabel' must be tapped directly by you."
            )
        }

        val sensitiveCheck = SensitiveActionClassifier.inspectClickTarget(pickedLabel)
        if (sensitiveCheck.isSensitive && !allowSensitiveConfirmed) {
            return ClickSelectionOutcome.ConfirmationRequired(
                targetLabel = pickedLabel,
                category = sensitiveCheck.category,
                message = sensitiveCheck.reason
            )
        }

        return ClickSelectionOutcome.Selected(
            candidate = picked,
            matchType = matchType
        )
    }
}

/**
 * Prevents duplicate execution of UI and device side-effecting actions (WhatsApp send, phone call,
 * photo share, YouTube automation, click_text, input_text, scroll/navigation, hardware toggles,
 * app launches, and multi-step execution steps) caused by retries, reconnects, timeouts, or
 * repeated model tool calls.
 */
class ActionIdempotencyGuard(
    private val windowMs: Long = SENSITIVE_WINDOW_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val recentExecutions = LinkedHashMap<String, Long>()

    @Synchronized
    fun isDuplicate(actionKey: String, customWindowMs: Long = windowMs): Boolean {
        val now = clockMs()
        pruneExpired(now)
        val lastAt = recentExecutions[actionKey] ?: return false
        val effectiveWindow = customWindowMs.coerceAtLeast(0L)
        return (now - lastAt) < effectiveWindow
    }

    @Synchronized
    fun recordExecution(actionKey: String) {
        val now = clockMs()
        pruneExpired(now)
        recentExecutions[actionKey] = now
    }

    @Synchronized
    fun clear() {
        recentExecutions.clear()
    }

    private fun pruneExpired(now: Long) {
        val retentionWindow = maxOf(windowMs, MAX_RETENTION_WINDOW_MS)
        val iterator = recentExecutions.entries.iterator()
        while (iterator.hasNext()) {
            if ((now - iterator.next().value) >= retentionWindow) {
                iterator.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 45_000L
        const val SENSITIVE_WINDOW_MS = 45_000L
        const val UI_ACTION_WINDOW_MS = 8_000L
        const val DEVICE_ACTION_WINDOW_MS = 6_000L
        const val NAVIGATION_STEP_WINDOW_MS = 2_500L
        private const val MAX_RETENTION_WINDOW_MS = 60_000L

        /**
         * Process-wide shared idempotency guard used across foreground UI, background voice
         * service, fast-path device commands, and Gemini reconnect/failover tool loops.
         */
        val GLOBAL: ActionIdempotencyGuard = ActionIdempotencyGuard()

        fun keyFor(toolName: String, vararg parts: String): String {
            return buildString {
                append(toolName.trim().lowercase(Locale.US))
                parts.forEach { p ->
                    append("|")
                    append(p.trim().lowercase(Locale.US))
                }
            }
        }

        /**
         * Produces a deterministic fingerprint string from arbitrary tool arguments so
         * multi-step actions with identical parameters map to the same idempotency key.
         */
        fun canonicalArgsFingerprint(args: Map<String, Any?>): String {
            if (args.isEmpty()) return ""
            return args.entries
                .sortedBy { it.key.lowercase(Locale.US) }
                .joinToString("&") { (k, v) ->
                    "${k.trim().lowercase(Locale.US)}=${v?.toString()?.trim()?.lowercase(Locale.US).orEmpty()}"
                }
        }
    }
}
