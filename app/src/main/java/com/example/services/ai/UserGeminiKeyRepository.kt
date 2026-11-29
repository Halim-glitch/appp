package com.example.services.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Single source of truth for user-entered Gemini API keys, Android Keystore encrypted persistence,
 * real API connectivity testing, status memory, cooldown tracking, and failover candidate ordering.
 */
class UserGeminiKeyRepository(
    private val vault: UserApiKeySecureVault,
    private val apiClient: DirectGeminiApiClient = HttpsDirectGeminiApiClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val initialSettings = vault.loadSettings()
    private val initialKeys = vault.loadRecords()

    private val _keys = MutableStateFlow(initialKeys)
    val keys: StateFlow<List<ManagedUserGeminiKey>> = _keys.asStateFlow()

    private val _settings = MutableStateFlow(initialSettings)
    val settings: StateFlow<LocalVaultSettings> = _settings.asStateFlow()

    private val _isTestingAll = MutableStateFlow(false)
    val isTestingAll: StateFlow<Boolean> = _isTestingAll.asStateFlow()

    private val _testingKeyIds = MutableStateFlow<Set<String>>(emptySet())
    val testingKeyIds: StateFlow<Set<String>> = _testingKeyIds.asStateFlow()

    private val _dashboard = MutableStateFlow(computeDashboard(initialKeys, initialSettings))
    val dashboard: StateFlow<GeminiKeysDashboardSummary> = _dashboard.asStateFlow()

    init {
        refreshStatuses()
    }

    @Synchronized
    fun addKey(
        label: String,
        rawApiKey: String,
        setAsPreferred: Boolean = false
    ): Result<ManagedUserGeminiKey> {
        val cleanLabel = label.trim()
        val cleanKey = rawApiKey.trim()

        if (cleanLabel.isEmpty()) {
            return Result.failure(IllegalArgumentException("Please enter a name or label for this API key."))
        }
        if (cleanLabel.length > 60) {
            return Result.failure(IllegalArgumentException("Key label must be 60 characters or fewer."))
        }
        if (cleanKey.length < 16) {
            return Result.failure(IllegalArgumentException("Please enter a valid Gemini API key."))
        }
        if (cleanKey.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("API key cannot contain spaces or line breaks."))
        }

        // Prevent duplicate keys without ever logging or exposing raw secrets
        val existingList = _keys.value
        val duplicateExists = existingList.any { existing ->
            vault.readRawKey(existing.id) == cleanKey
        }
        if (duplicateExists) {
            return Result.failure(IllegalArgumentException("This API key is already saved in your key manager."))
        }

        val keyId = "gk_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        return try {
            vault.saveRawKey(keyId, cleanKey)
            val shouldBePreferred = setAsPreferred || existingList.isEmpty()
            val newRecord = ManagedUserGeminiKey(
                id = keyId,
                label = cleanLabel,
                maskedKey = ApiKeyRedactor.maskKey(cleanKey),
                enabled = true,
                isPreferred = shouldBePreferred,
                status = GeminiKeyHealthStatus.UNTESTED,
                quotaStatus = QuotaHealthState.UNKNOWN,
                createdAtMs = clockMs()
            )
            val updatedList = existingList.map { item ->
                if (shouldBePreferred && item.isPreferred) item.copy(isPreferred = false) else item
            } + newRecord

            persistState(updatedList, _settings.value)
            Result.success(newRecord)
        } catch (e: Exception) {
            Result.failure(
                SecurityException(
                    ApiKeyRedactor.redact(e.message, listOf(cleanKey))
                        .ifBlank { "Failed to store API key securely in Android Keystore." }
                )
            )
        }
    }

    fun revealRawKey(keyId: String): String? = vault.readRawKey(keyId)

    @Synchronized
    fun setKeyEnabled(keyId: String, enabled: Boolean) {
        val now = clockMs()
        val updated = _keys.value.map { key ->
            if (key.id != keyId) {
                key
            } else if (!enabled) {
                key.copy(
                    enabled = false,
                    status = GeminiKeyHealthStatus.DISABLED
                )
            } else {
                val restoredStatus = when {
                    key.isInCooldown(now) -> GeminiKeyHealthStatus.QUOTA_EXCEEDED
                    key.lastSuccessfulTestAtMs != null && key.lastError == null -> GeminiKeyHealthStatus.WORKING
                    else -> GeminiKeyHealthStatus.UNTESTED
                }
                key.copy(
                    enabled = true,
                    status = restoredStatus
                )
            }
        }
        val currentSettings = _settings.value
        val nextActiveId = if (!enabled && currentSettings.currentActiveKeyId == keyId) {
            updated.firstOrNull { it.enabled && it.status == GeminiKeyHealthStatus.WORKING }?.id
        } else {
            currentSettings.currentActiveKeyId
        }
        persistState(updated, currentSettings.copy(currentActiveKeyId = nextActiveId))
    }

    @Synchronized
    fun setPreferredKey(keyId: String) {
        if (_keys.value.none { it.id == keyId }) return
        val updated = _keys.value.map { key ->
            key.copy(isPreferred = key.id == keyId)
        }
        persistState(updated, _settings.value)
    }

    @Synchronized
    fun deleteKey(keyId: String): Boolean {
        if (_keys.value.none { it.id == keyId }) return false
        vault.deleteRawKey(keyId)
        val remaining = _keys.value.filterNot { it.id == keyId }
        val normalized = if (remaining.isNotEmpty() && remaining.none { it.isPreferred }) {
            val promotedId = remaining.firstOrNull { it.enabled }?.id ?: remaining.first().id
            remaining.map { it.copy(isPreferred = it.id == promotedId) }
        } else {
            remaining
        }
        val currentSettings = _settings.value
        val nextActiveId = if (currentSettings.currentActiveKeyId == keyId) {
            normalized.firstOrNull { it.enabled && it.status == GeminiKeyHealthStatus.WORKING }?.id
        } else {
            currentSettings.currentActiveKeyId
        }
        persistState(normalized, currentSettings.copy(currentActiveKeyId = nextActiveId))
        return true
    }

    @Synchronized
    fun setUseUserKeysWhenAvailable(enabled: Boolean) {
        persistState(_keys.value, _settings.value.copy(useUserKeysWhenAvailable = enabled))
    }

    @Synchronized
    fun setSelectedDirectModel(modelId: String): Boolean {
        val clean = modelId.trim()
        if (!ApiKeyRedactor.isValidModelId(clean)) return false
        persistState(_keys.value, _settings.value.copy(selectedDirectModel = clean))
        return true
    }

    fun shouldRouteThroughUserKeys(): Boolean {
        val currentSettings = _settings.value
        if (!currentSettings.useUserKeysWhenAvailable) return false
        return _keys.value.any { it.enabled }
    }

    fun selectedDirectModel(): String = _settings.value.selectedDirectModel

    /**
     * Re-evaluates all cooldown windows against the current clock and clears expired cooldowns
     * so previously rate-limited keys become retry-eligible again.
     */
    @Synchronized
    fun refreshStatuses(): Int {
        val now = clockMs()
        var recoveredCount = 0
        val updated = _keys.value.map { key ->
            val eligibleAt = key.retryEligibleAtMs
            if (key.enabled && eligibleAt != null && eligibleAt <= now) {
                recoveredCount++
                key.copy(
                    status = if (key.status == GeminiKeyHealthStatus.QUOTA_EXCEEDED) {
                        GeminiKeyHealthStatus.UNTESTED
                    } else {
                        key.status
                    },
                    quotaStatus = if (key.quotaStatus == QuotaHealthState.RATE_LIMITED ||
                        key.quotaStatus == QuotaHealthState.QUOTA_EXHAUSTED
                    ) {
                        QuotaHealthState.UNKNOWN
                    } else {
                        key.quotaStatus
                    },
                    cooldownStartTimeMs = null,
                    retryEligibleAtMs = null,
                    providerRetryAfterSeconds = null,
                    isRetryResetEstimated = false
                )
            } else {
                key
            }
        }
        persistState(updated, _settings.value)
        return recoveredCount
    }

    /**
     * Executes a REAL Gemini API request against the selected model to verify this key.
     * Never fakes success or marks a key WORKING unless a real HTTP 200 response completes.
     */
    suspend fun testKey(
        keyId: String,
        modelOverride: String? = null
    ): GeminiKeyTestResult {
        val target = _keys.value.firstOrNull { it.id == keyId }
            ?: return GeminiKeyTestResult(
                keyId = keyId,
                keyLabel = "Unknown Key",
                status = GeminiKeyHealthStatus.ERROR,
                quotaStatus = QuotaHealthState.UNKNOWN,
                modelUsed = modelOverride ?: selectedDirectModel(),
                latencyMs = 0L,
                errorMessage = "API key was not found.",
                testedAtMs = clockMs()
            )

        val modelToUse = (modelOverride?.trim()?.takeIf { ApiKeyRedactor.isValidModelId(it) })
            ?: _settings.value.selectedDirectModel

        val rawKey = vault.readRawKey(keyId)
        if (rawKey.isNullOrBlank()) {
            val now = clockMs()
            val failure = GeminiKeyTestResult(
                keyId = keyId,
                keyLabel = target.label,
                status = GeminiKeyHealthStatus.ERROR,
                quotaStatus = QuotaHealthState.UNKNOWN,
                modelUsed = modelToUse,
                latencyMs = 0L,
                errorMessage = "Encrypted key material could not be decrypted from Android Keystore. Please delete and re-add this key.",
                testedAtMs = now
            )
            applyTestResult(failure)
            return failure
        }

        _testingKeyIds.update { it + keyId }
        markKeyTesting(keyId)

        return try {
            val probe = apiClient.testApiKey(rawApiKey = rawKey, modelId = modelToUse)
            val testedAt = clockMs()
            val result = GeminiKeyTestResult(
                keyId = keyId,
                keyLabel = target.label,
                status = probe.status,
                quotaStatus = probe.quotaStatus,
                modelUsed = probe.modelUsed,
                latencyMs = probe.latencyMs,
                httpStatusCode = probe.httpStatusCode,
                responsePreview = probe.responsePreview,
                errorMessage = probe.errorMessage,
                providerRetryAfterSeconds = probe.providerRetryAfterSeconds,
                isRetryResetEstimated = probe.isRetryResetEstimated,
                testedAtMs = testedAt
            )
            applyTestResult(result)
            result
        } finally {
            _testingKeyIds.update { it - keyId }
        }
    }

    /**
     * Runs real API verification across all enabled keys sequentially and refreshes dashboard telemetry.
     */
    suspend fun testAllKeys(modelOverride: String? = null): List<GeminiKeyTestResult> {
        if (_isTestingAll.value) return emptyList()
        _isTestingAll.value = true
        return try {
            refreshStatuses()
            val enabledIds = _keys.value.filter { it.enabled }.map { it.id }
            val results = mutableListOf<GeminiKeyTestResult>()
            for (id in enabledIds) {
                results += testKey(id, modelOverride)
            }
            results
        } finally {
            _isTestingAll.value = false
        }
    }

    /**
     * Returns enabled, retry-eligible keys ordered for automatic rotation & failover:
     * 1. Preferred key (if eligible)
     * 2. Verified WORKING keys (most recent success, lowest failures)
     * 3. Untested keys (so newly entered keys can be verified on first live turn)
     * 4. Other non-cooldown, non-auth-error keys
     *
     * Keys currently rate-limited / quota-exhausted in cooldown, disabled, or auth-rejected
     * are intentionally skipped to avoid hammering failing keys.
     */
    @Synchronized
    fun selectOrderedCandidatesForRequest(): List<ManagedUserGeminiKey> {
        refreshStatuses()
        val now = clockMs()
        val eligible = _keys.value.filter { it.isRetryEligible(now) }
        return eligible.sortedWith(
            compareBy<ManagedUserGeminiKey>(
                { if (it.isPreferred) 0 else 1 },
                {
                    when (it.status) {
                        GeminiKeyHealthStatus.WORKING -> 0
                        GeminiKeyHealthStatus.UNTESTED -> 1
                        else -> 2
                    }
                },
                { it.failureCount },
                { -(it.lastSuccessfulTestAtMs ?: 0L) }
            )
        )
    }

    @Synchronized
    fun earliestRetryEligibleMs(): Long? {
        val now = clockMs()
        return _keys.value
            .filter { it.enabled && it.isInCooldown(now) }
            .mapNotNull { it.retryEligibleAtMs }
            .minOrNull()
    }

    @Synchronized
    fun recordLiveSuccess(
        keyId: String,
        modelUsed: String,
        latencyMs: Long
    ) {
        val now = clockMs()
        val keyLabel = _keys.value.firstOrNull { it.id == keyId }?.label ?: "Gemini Key"
        val updated = _keys.value.map { key ->
            if (key.id == keyId) {
                key.copy(
                    status = if (key.enabled) GeminiKeyHealthStatus.WORKING else GeminiKeyHealthStatus.DISABLED,
                    lastSuccessfulTestAtMs = now,
                    lastTestedAtMs = now,
                    lastLatencyMs = latencyMs,
                    lastError = null,
                    lastModelUsed = modelUsed,
                    quotaStatus = QuotaHealthState.AVAILABLE,
                    cooldownStartTimeMs = null,
                    retryEligibleAtMs = null,
                    providerRetryAfterSeconds = null,
                    isRetryResetEstimated = false,
                    successCount = key.successCount + 1
                )
            } else {
                key
            }
        }
        val nextSettings = _settings.value.copy(
            currentActiveKeyId = keyId,
            lastTestResultSummary = "$keyLabel · Connected ($modelUsed · ${latencyMs}ms)",
            lastTestStatus = GeminiKeyHealthStatus.WORKING,
            lastLatencyMs = latencyMs,
            lastTestedModel = modelUsed
        )
        persistState(updated, nextSettings)
    }

    @Synchronized
    fun recordLiveFailure(
        keyId: String,
        status: GeminiKeyHealthStatus,
        quotaStatus: QuotaHealthState,
        errorMessage: String,
        modelUsed: String,
        latencyMs: Long,
        providerRetryAfterSeconds: Long? = null,
        isRetryResetEstimated: Boolean = false
    ) {
        val now = clockMs()
        val keyLabel = _keys.value.firstOrNull { it.id == keyId }?.label ?: "Gemini Key"
        val cooldownMs = computeCooldownMs(status, quotaStatus, providerRetryAfterSeconds)
        val cooldownStart = if (cooldownMs != null) now else null
        val retryEligibleAt = if (cooldownMs != null) now + cooldownMs else null
        val estimatedFlag = if (cooldownMs != null) {
            providerRetryAfterSeconds == null || isRetryResetEstimated
        } else {
            false
        }
        val safeError = ApiKeyRedactor.redact(errorMessage)

        val updated = _keys.value.map { key ->
            if (key.id == keyId) {
                key.copy(
                    status = if (key.enabled) status else GeminiKeyHealthStatus.DISABLED,
                    lastTestedAtMs = now,
                    lastLatencyMs = latencyMs.takeIf { it > 0L } ?: key.lastLatencyMs,
                    lastError = safeError,
                    lastModelUsed = modelUsed,
                    quotaStatus = quotaStatus,
                    cooldownStartTimeMs = cooldownStart,
                    retryEligibleAtMs = retryEligibleAt,
                    providerRetryAfterSeconds = providerRetryAfterSeconds,
                    isRetryResetEstimated = estimatedFlag,
                    failureCount = key.failureCount + 1
                )
            } else {
                key
            }
        }

        val currentSettings = _settings.value
        val nextActiveId = if (currentSettings.currentActiveKeyId == keyId) {
            updated.firstOrNull { it.enabled && it.status == GeminiKeyHealthStatus.WORKING }?.id
        } else {
            currentSettings.currentActiveKeyId
        }
        val nextSettings = currentSettings.copy(
            currentActiveKeyId = nextActiveId,
            lastTestResultSummary = "$keyLabel · ${status.displayLabel}: $safeError".take(180),
            lastTestStatus = status,
            lastLatencyMs = latencyMs.takeIf { it > 0L },
            lastTestedModel = modelUsed
        )
        persistState(updated, nextSettings)
    }

    @Synchronized
    private fun markKeyTesting(keyId: String) {
        val updated = _keys.value.map { key ->
            if (key.id == keyId) key.copy(status = GeminiKeyHealthStatus.TESTING) else key
        }
        _keys.value = updated
        _dashboard.value = computeDashboard(updated, _settings.value)
    }

    @Synchronized
    private fun applyTestResult(result: GeminiKeyTestResult) {
        val cooldownMs = computeCooldownMs(
            status = result.status,
            quotaStatus = result.quotaStatus,
            providerRetryAfterSeconds = result.providerRetryAfterSeconds
        )
        val cooldownStart = if (cooldownMs != null) result.testedAtMs else null
        val retryEligibleAt = if (cooldownMs != null) result.testedAtMs + cooldownMs else null
        val estimatedFlag = if (cooldownMs != null) {
            result.providerRetryAfterSeconds == null || result.isRetryResetEstimated
        } else {
            false
        }

        val updated = _keys.value.map { key ->
            if (key.id != result.keyId) {
                key
            } else if (result.isSuccess) {
                key.copy(
                    status = if (key.enabled) GeminiKeyHealthStatus.WORKING else GeminiKeyHealthStatus.DISABLED,
                    lastSuccessfulTestAtMs = result.testedAtMs,
                    lastTestedAtMs = result.testedAtMs,
                    lastLatencyMs = result.latencyMs,
                    lastError = null,
                    lastModelUsed = result.modelUsed,
                    quotaStatus = QuotaHealthState.AVAILABLE,
                    cooldownStartTimeMs = null,
                    retryEligibleAtMs = null,
                    providerRetryAfterSeconds = null,
                    isRetryResetEstimated = false,
                    successCount = key.successCount + 1
                )
            } else {
                key.copy(
                    status = if (key.enabled) result.status else GeminiKeyHealthStatus.DISABLED,
                    lastTestedAtMs = result.testedAtMs,
                    lastLatencyMs = result.latencyMs.takeIf { it > 0L },
                    lastError = ApiKeyRedactor.redact(result.errorMessage),
                    lastModelUsed = result.modelUsed,
                    quotaStatus = result.quotaStatus,
                    cooldownStartTimeMs = cooldownStart,
                    retryEligibleAtMs = retryEligibleAt,
                    providerRetryAfterSeconds = result.providerRetryAfterSeconds,
                    isRetryResetEstimated = estimatedFlag,
                    failureCount = key.failureCount + 1
                )
            }
        }

        val currentSettings = _settings.value
        val nextActiveId = when {
            result.isSuccess && updated.any { it.id == result.keyId && it.enabled } -> result.keyId
            currentSettings.currentActiveKeyId == result.keyId && !result.isSuccess ->
                updated.firstOrNull { it.enabled && it.status == GeminiKeyHealthStatus.WORKING }?.id
            else -> currentSettings.currentActiveKeyId
        }
        val summaryLine = if (result.isSuccess) {
            "${result.keyLabel} · Verified (${result.modelUsed} · ${result.latencyMs}ms)"
        } else {
            "${result.keyLabel} · ${result.status.displayLabel}: ${ApiKeyRedactor.redact(result.errorMessage)}".take(180)
        }

        val nextSettings = currentSettings.copy(
            currentActiveKeyId = nextActiveId,
            lastTestResultSummary = summaryLine,
            lastTestStatus = result.status,
            lastLatencyMs = result.latencyMs.takeIf { it > 0L },
            lastTestedModel = result.modelUsed
        )
        persistState(updated, nextSettings)
    }

    private fun computeCooldownMs(
        status: GeminiKeyHealthStatus,
        quotaStatus: QuotaHealthState,
        providerRetryAfterSeconds: Long?
    ): Long? {
        if (providerRetryAfterSeconds != null && providerRetryAfterSeconds > 0L) {
            return providerRetryAfterSeconds * 1000L
        }
        return when (status) {
            GeminiKeyHealthStatus.QUOTA_EXCEEDED -> {
                if (quotaStatus == QuotaHealthState.QUOTA_EXHAUSTED) {
                    ESTIMATED_DAILY_QUOTA_COOLDOWN_MS
                } else {
                    ESTIMATED_RATE_LIMIT_COOLDOWN_MS
                }
            }
            GeminiKeyHealthStatus.ERROR -> ESTIMATED_TRANSIENT_ERROR_COOLDOWN_MS
            else -> null
        }
    }

    private fun persistState(records: List<ManagedUserGeminiKey>, settings: LocalVaultSettings) {
        vault.saveRecords(records)
        vault.saveSettings(settings)
        _keys.value = records
        _settings.value = settings
        _dashboard.value = computeDashboard(records, settings)
    }

    private fun computeDashboard(
        records: List<ManagedUserGeminiKey>,
        settings: LocalVaultSettings
    ): GeminiKeysDashboardSummary {
        val working = records.count { it.enabled && it.status == GeminiKeyHealthStatus.WORKING }
        val quotaExceeded = records.count { it.enabled && it.status == GeminiKeyHealthStatus.QUOTA_EXCEEDED }
        val failed = records.count { it.enabled && it.isFailedStatus() }
        val untested = records.count { it.enabled && it.status == GeminiKeyHealthStatus.UNTESTED }

        val verifiedActiveKey = records.firstOrNull {
            it.id == settings.currentActiveKeyId && it.enabled && it.status == GeminiKeyHealthStatus.WORKING
        } ?: records.firstOrNull {
            it.enabled && it.isPreferred && it.status == GeminiKeyHealthStatus.WORKING
        } ?: records.firstOrNull {
            it.enabled && it.status == GeminiKeyHealthStatus.WORKING
        }

        // Strict truthfulness rule: NEVER claim verified/connected unless a real API test/call succeeded
        val hasVerified = verifiedActiveKey != null && verifiedActiveKey.lastSuccessfulTestAtMs != null

        return GeminiKeysDashboardSummary(
            totalKeys = records.size,
            enabledKeys = records.count { it.enabled },
            workingKeys = working,
            failedKeys = failed,
            quotaExceededKeys = quotaExceeded,
            untestedKeys = untested,
            currentActiveKeyId = verifiedActiveKey?.id,
            currentActiveKeyLabel = verifiedActiveKey?.label,
            currentActiveKeyMasked = verifiedActiveKey?.maskedKey,
            hasVerifiedConnection = hasVerified,
            lastTestResultSummary = settings.lastTestResultSummary,
            lastTestStatus = settings.lastTestStatus,
            lastLatencyMs = settings.lastLatencyMs,
            lastTestedModel = settings.lastTestedModel,
            useUserKeysWhenAvailable = settings.useUserKeysWhenAvailable,
            selectedDirectModel = settings.selectedDirectModel
        )
    }

    companion object {
        const val ESTIMATED_RATE_LIMIT_COOLDOWN_MS = 60_000L
        const val ESTIMATED_DAILY_QUOTA_COOLDOWN_MS = 15 * 60_000L
        const val ESTIMATED_TRANSIENT_ERROR_COOLDOWN_MS = 20_000L
    }
}
