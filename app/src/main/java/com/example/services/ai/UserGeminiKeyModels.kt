package com.example.services.ai

import kotlin.math.ceil

enum class GeminiKeyHealthStatus(val displayLabel: String) {
    UNTESTED("Untested"),
    TESTING("Testing…"),
    WORKING("Working"),
    AUTH_ERROR("Auth Error"),
    QUOTA_EXCEEDED("Quota Exceeded"),
    MODEL_UNAVAILABLE("Model Unavailable"),
    NETWORK_ERROR("Network Error"),
    ERROR("Error"),
    DISABLED("Disabled")
}

enum class QuotaHealthState(val displayLabel: String) {
    UNKNOWN("Unknown"),
    AVAILABLE("Available"),
    RATE_LIMITED("Rate Limited"),
    QUOTA_EXHAUSTED("Quota Exhausted")
}

/**
 * Persistent local metadata & health memory for a user-supplied Gemini API key.
 * Raw API keys are NEVER stored in this data class, Firestore, logs, or error strings;
 * secrets live strictly in Android Keystore AES-256-GCM encrypted local storage.
 */
data class ManagedUserGeminiKey(
    val id: String,
    val label: String,
    val maskedKey: String,
    val enabled: Boolean = true,
    val isPreferred: Boolean = false,
    val status: GeminiKeyHealthStatus = GeminiKeyHealthStatus.UNTESTED,
    val lastSuccessfulTestAtMs: Long? = null,
    val lastTestedAtMs: Long? = null,
    val lastLatencyMs: Long? = null,
    val lastError: String? = null,
    val lastModelUsed: String? = null,
    val quotaStatus: QuotaHealthState = QuotaHealthState.UNKNOWN,
    val cooldownStartTimeMs: Long? = null,
    val retryEligibleAtMs: Long? = null,
    val providerRetryAfterSeconds: Long? = null,
    val isRetryResetEstimated: Boolean = false,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun isInCooldown(nowMs: Long = System.currentTimeMillis()): Boolean {
        val eligibleAt = retryEligibleAtMs ?: return false
        return eligibleAt > nowMs
    }

    fun remainingCooldownSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        val eligibleAt = retryEligibleAtMs ?: return 0L
        val remainingMs = (eligibleAt - nowMs).coerceAtLeast(0L)
        return ceil(remainingMs / 1000.0).toLong()
    }

    fun isRetryEligible(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!enabled) return false
        if (status == GeminiKeyHealthStatus.AUTH_ERROR) return false
        return !isInCooldown(nowMs)
    }

    fun isFailedStatus(): Boolean = when (status) {
        GeminiKeyHealthStatus.AUTH_ERROR,
        GeminiKeyHealthStatus.MODEL_UNAVAILABLE,
        GeminiKeyHealthStatus.NETWORK_ERROR,
        GeminiKeyHealthStatus.ERROR -> true
        else -> false
    }
}

data class GeminiKeyTestResult(
    val keyId: String,
    val keyLabel: String,
    val status: GeminiKeyHealthStatus,
    val quotaStatus: QuotaHealthState,
    val modelUsed: String,
    val latencyMs: Long,
    val httpStatusCode: Int? = null,
    val responsePreview: String? = null,
    val errorMessage: String? = null,
    val providerRetryAfterSeconds: Long? = null,
    val isRetryResetEstimated: Boolean = false,
    val testedAtMs: Long = System.currentTimeMillis()
) {
    val isSuccess: Boolean
        get() = status == GeminiKeyHealthStatus.WORKING
}

data class GeminiKeysDashboardSummary(
    val totalKeys: Int = 0,
    val enabledKeys: Int = 0,
    val workingKeys: Int = 0,
    val failedKeys: Int = 0,
    val quotaExceededKeys: Int = 0,
    val untestedKeys: Int = 0,
    val currentActiveKeyId: String? = null,
    val currentActiveKeyLabel: String? = null,
    val currentActiveKeyMasked: String? = null,
    val hasVerifiedConnection: Boolean = false,
    val lastTestResultSummary: String? = null,
    val lastTestStatus: GeminiKeyHealthStatus? = null,
    val lastLatencyMs: Long? = null,
    val lastTestedModel: String? = null,
    val useUserKeysWhenAvailable: Boolean = true,
    val selectedDirectModel: String = DirectGeminiModels.DEFAULT_DIRECT_MODEL
)

object DirectGeminiModels {
    const val DEFAULT_DIRECT_MODEL = "gemini-2.5-flash"
    const val FLASH_38_MODEL = "gemini-3.8-flash"
    const val FLASH_LITE_MODEL = "gemini-2.5-flash-lite"
    const val PRO_DIRECT_MODEL = "gemini-2.5-pro"
    const val LEGACY_FLASH_MODEL = "gemini-2.0-flash"

    val RECOMMENDED_MODELS: List<String> = listOf(
        DEFAULT_DIRECT_MODEL,
        FLASH_38_MODEL,
        FLASH_LITE_MODEL,
        PRO_DIRECT_MODEL,
        LEGACY_FLASH_MODEL
    )
}

object ApiKeyRedactor {
    private val GOOGLE_API_KEY_REGEX = Regex("AIza[0-9A-Za-z\\-_]{16,}")
    private val QUERY_KEY_REGEX = Regex("(?i)([?&]key=)[^&\\s\"']+")
    private val HEADER_KEY_REGEX = Regex("(?i)(x-goog-api-key\\s*[:=]\\s*)[^\\s,;\"']+")
    private val SAFE_MODEL_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$")

    fun maskKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        if (trimmed.length <= 8) return "••••••••"
        val prefix = trimmed.take(4)
        val suffix = trimmed.takeLast(4)
        return "$prefix••••••$suffix"
    }

    fun redact(text: String?, extraSecrets: Collection<String> = emptyList()): String {
        if (text.isNullOrBlank()) return ""
        var sanitized = text
            .replace(GOOGLE_API_KEY_REGEX, "[REDACTED_KEY]")
            .replace(QUERY_KEY_REGEX, "$1[REDACTED_KEY]")
            .replace(HEADER_KEY_REGEX, "$1[REDACTED_KEY]")

        for (secret in extraSecrets) {
            val clean = secret.trim()
            if (clean.length >= 6 && sanitized.contains(clean)) {
                sanitized = sanitized.replace(clean, "[REDACTED_KEY]")
            }
        }
        return sanitized.trim().take(280)
    }

    fun isValidModelId(modelId: String): Boolean {
        val clean = modelId.trim()
        return SAFE_MODEL_ID_REGEX.matches(clean) && !clean.contains("..")
    }
}
