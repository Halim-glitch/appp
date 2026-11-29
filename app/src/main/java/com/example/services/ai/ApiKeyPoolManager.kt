package com.example.services.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

enum class KeySlotStatus {
    ACTIVE,
    COOLDOWN,
    QUOTA_EXCEEDED,
    ERROR,
    DISABLED
}

/**
 * Metadata-only representation of a Secret Manager backed Gemini API key slot.
 * Raw API keys are NEVER stored in Android code, Firestore, or client state.
 */
data class ManagedApiKeySlot(
    val keyId: String,
    val label: String,
    val secretManagerRef: String,
    val enabled: Boolean = true,
    val status: KeySlotStatus = KeySlotStatus.ACTIVE,
    val usageCount: Int = 0,
    val errorCount: Int = 0,
    val lastErrorSummary: String? = null,
    val cooldownUntilMs: Long = 0L,
    val lastUsedMs: Long = 0L
)

/**
 * Pure, testable multi-key rotation, quota fallback, and cooldown state machine.
 * Used both to model admin-managed backend key pools and to execute failover safely.
 */
class ApiKeyPoolManager(
    initialSlots: List<ManagedApiKeySlot> = defaultMetadataSlots()
) {
    private val _slots = MutableStateFlow(initialSlots)
    val slots: StateFlow<List<ManagedApiKeySlot>> = _slots.asStateFlow()

    private var rotationCursor = 0

    @Synchronized
    fun addKeySlot(keyId: String, label: String, secretManagerRef: String): Boolean {
        val cleanId = keyId.trim()
        val cleanLabel = label.trim()
        val cleanRef = secretManagerRef.trim()
        if (cleanId.isEmpty() || cleanLabel.isEmpty() || !isSafeSecretReference(cleanRef)) {
            return false
        }
        if (_slots.value.any { it.keyId == cleanId }) return false
        _slots.update { current ->
            current + ManagedApiKeySlot(
                keyId = cleanId,
                label = cleanLabel,
                secretManagerRef = cleanRef
            )
        }
        return true
    }

    @Synchronized
    fun setKeyEnabled(keyId: String, enabled: Boolean) {
        _slots.update { list ->
            list.map { slot ->
                if (slot.keyId == keyId) {
                    slot.copy(
                        enabled = enabled,
                        status = if (enabled) KeySlotStatus.ACTIVE else KeySlotStatus.DISABLED,
                        cooldownUntilMs = if (enabled) 0L else slot.cooldownUntilMs
                    )
                } else {
                    slot
                }
            }
        }
    }

    @Synchronized
    fun removeKeySlot(keyId: String) {
        _slots.update { list -> list.filterNot { it.keyId == keyId } }
    }

    @Synchronized
    fun selectNextAvailableSlot(nowMs: Long = System.currentTimeMillis()): ManagedApiKeySlot? {
        // Recover any slots whose cooldown window has elapsed
        _slots.update { list ->
            list.map { slot ->
                if (slot.enabled &&
                    (slot.status == KeySlotStatus.COOLDOWN || slot.status == KeySlotStatus.QUOTA_EXCEEDED) &&
                    slot.cooldownUntilMs in 1..nowMs
                ) {
                    slot.copy(status = KeySlotStatus.ACTIVE, cooldownUntilMs = 0L)
                } else {
                    slot
                }
            }
        }

        val current = _slots.value
        if (current.isEmpty()) return null

        val total = current.size
        for (offset in 0 until total) {
            val idx = (rotationCursor + offset) % total
            val candidate = current[idx]
            if (candidate.enabled && candidate.status == KeySlotStatus.ACTIVE) {
                rotationCursor = (idx + 1) % total
                return candidate
            }
        }
        return null
    }

    @Synchronized
    fun recordSuccess(keyId: String, nowMs: Long = System.currentTimeMillis()) {
        _slots.update { list ->
            list.map { slot ->
                if (slot.keyId == keyId) {
                    slot.copy(
                        status = if (slot.enabled) KeySlotStatus.ACTIVE else KeySlotStatus.DISABLED,
                        usageCount = slot.usageCount + 1,
                        lastUsedMs = nowMs,
                        lastErrorSummary = null,
                        cooldownUntilMs = 0L
                    )
                } else {
                    slot
                }
            }
        }
    }

    @Synchronized
    fun recordQuotaExceeded(
        keyId: String,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_QUOTA_COOLDOWN_MS
    ) {
        _slots.update { list ->
            list.map { slot ->
                if (slot.keyId == keyId) {
                    slot.copy(
                        status = KeySlotStatus.QUOTA_EXCEEDED,
                        errorCount = slot.errorCount + 1,
                        lastErrorSummary = "Quota exceeded · cooling down",
                        cooldownUntilMs = nowMs + cooldownMs
                    )
                } else {
                    slot
                }
            }
        }
    }

    @Synchronized
    fun recordTransientError(
        keyId: String,
        summary: String,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_ERROR_COOLDOWN_MS
    ) {
        val safeSummary = summary.replace(Regex("AIza[0-9A-Za-z\\-_]{16,}"), "[REDACTED]").take(120)
        _slots.update { list ->
            list.map { slot ->
                if (slot.keyId == keyId) {
                    slot.copy(
                        status = KeySlotStatus.COOLDOWN,
                        errorCount = slot.errorCount + 1,
                        lastErrorSummary = safeSummary,
                        cooldownUntilMs = nowMs + cooldownMs
                    )
                } else {
                    slot
                }
            }
        }
    }

    /**
     * Executes an operation with automatic key rotation & quota/error failover across
     * all enabled, non-cooled-down slots.
     */
    suspend fun <T> executeWithFailover(
        nowProvider: () -> Long = { System.currentTimeMillis() },
        quotaCooldownMs: Long = DEFAULT_QUOTA_COOLDOWN_MS,
        errorCooldownMs: Long = DEFAULT_ERROR_COOLDOWN_MS,
        block: suspend (ManagedApiKeySlot) -> T
    ): T {
        val tried = mutableSetOf<String>()
        var lastError: Throwable? = null

        while (true) {
            val now = nowProvider()
            val slot = selectNextAvailableSlot(now) ?: break
            if (!tried.add(slot.keyId)) break

            try {
                val result = block(slot)
                recordSuccess(slot.keyId, nowProvider())
                return result
            } catch (e: AiServiceException) {
                lastError = e
                when (e.kind) {
                    AiErrorKind.QUOTA_EXCEEDED ->
                        recordQuotaExceeded(slot.keyId, nowProvider(), quotaCooldownMs)
                    AiErrorKind.BACKEND_UNAVAILABLE, AiErrorKind.TIMEOUT, AiErrorKind.UNKNOWN ->
                        recordTransientError(slot.keyId, e.message, nowProvider(), errorCooldownMs)
                    else -> throw e
                }
            } catch (e: Exception) {
                lastError = e
                recordTransientError(
                    slot.keyId,
                    e.localizedMessage ?: "Provider slot failed",
                    nowProvider(),
                    errorCooldownMs
                )
            }
        }

        throw AiServiceException(
            kind = AiErrorKind.QUOTA_EXCEEDED,
            message = "All configured backend API key slots are cooling down or exhausted.",
            cause = lastError
        )
    }

    companion object {
        const val DEFAULT_QUOTA_COOLDOWN_MS = 60_000L
        const val DEFAULT_ERROR_COOLDOWN_MS = 15_000L

        /**
         * Ensures only Secret Manager resource references (never raw API keys) are accepted.
         */
        fun isSafeSecretReference(ref: String): Boolean {
            if (ref.startsWith("AIza") || ref.length > 220) return false
            return Regex("^projects/[a-z0-9\\-]+/secrets/[a-zA-Z0-9_\\-]+(/versions/(latest|[0-9]+))?$")
                .matches(ref)
        }

        fun defaultMetadataSlots(): List<ManagedApiKeySlot> = listOf(
            ManagedApiKeySlot(
                keyId = "sm_primary",
                label = "Primary Secret Slot",
                secretManagerRef = "projects/gen-lang-client-0279180894/secrets/nova-gemini-key-1/versions/latest"
            ),
            ManagedApiKeySlot(
                keyId = "sm_fallback",
                label = "Fallback Secret Slot",
                secretManagerRef = "projects/gen-lang-client-0279180894/secrets/nova-gemini-key-2/versions/latest"
            )
        )
    }
}

/**
 * Client gateway contract for the optional Cloud Functions / Cloud Run multi-key proxy.
 * Raw API keys never reach this Android client; only Firebase ID tokens are sent to the backend.
 */
class SecureBackendAiGateway(
    val backendEndpointUrl: String? = null,
    val keyPoolManager: ApiKeyPoolManager = ApiKeyPoolManager()
) : AiServiceContract {

    val isConfigured: Boolean
        get() = !backendEndpointUrl.isNullOrBlank()

    override val providerId: String = "secure_backend_proxy"
    override val providerDisplayName: String = "Cloud Run · Secret Manager Key Pool"
    override val activeModelId: String = "backend-managed"

    override fun streamResponse(prompt: String, config: AiRequestConfig): Flow<AiStreamEvent> = flow {
        if (!isConfigured) {
            throw AiServiceException(
                kind = AiErrorKind.BACKEND_UNAVAILABLE,
                message = "Optional multi-key backend endpoint is not deployed yet. Using Firebase AI Logic instead."
            )
        }
        throw AiServiceException(
            kind = AiErrorKind.BACKEND_UNAVAILABLE,
            message = "Deploy backend/functions/index.ts to Cloud Functions and configure its HTTPS URL to route through Secret Manager."
        )
    }
}
