package com.example.services.subscription

import com.example.data.model.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Central access-control and quota enforcement authority for NOVA AI.
 *
 * Verifies:
 * 1. User authentication
 * 2. Feature flag status
 * 3. Backend-verified subscription entitlement & expiration timestamp
 * 4. Feature & model tier eligibility
 * 5. Daily and monthly usage limits
 */
class SubscriptionManager(
    private val repository: SubscriptionRepository? = null,
    private val userIdProvider: () -> String? = { null },
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    val unlimitedModeEnabled: Boolean = false
) : SubscriptionServiceContract {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _products = MutableStateFlow(DefaultSubscriptionCatalog.products)
    val products: StateFlow<List<SubscriptionProduct>> = _products

    private val _usageLimits = MutableStateFlow(DefaultSubscriptionCatalog.usageLimits)
    val usageLimits: StateFlow<Map<PlanTier, UsageLimitConfig>> = _usageLimits

    private val _featureFlags = MutableStateFlow(
        DefaultSubscriptionCatalog.featureFlags.associateBy { it.id }
    )
    val featureFlags: StateFlow<Map<String, FeatureFlagConfig>> = _featureFlags

    private val _entitlement = MutableStateFlow<SubscriptionEntitlement?>(null)
    val entitlement: StateFlow<SubscriptionEntitlement?> = _entitlement

    private val _purchaseRecords = MutableStateFlow<List<PurchaseRecord>>(emptyList())
    val purchaseRecords: StateFlow<List<PurchaseRecord>> = _purchaseRecords

    private val _usageRecords = MutableStateFlow<List<UsageRecord>>(emptyList())
    val usageRecords: StateFlow<List<UsageRecord>> = _usageRecords

    val usageSummary: StateFlow<UsageSummary> = combine(
        _entitlement,
        _usageLimits,
        _usageRecords
    ) { ent, limits, records ->
        computeUsageSummary(ent, limits, records, clockMillis(), unlimitedModeEnabled)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = if (unlimitedModeEnabled) {
            UsageSummary(
                effectiveTier = PlanTier.ULTRA,
                dailyAiLimit = Int.MAX_VALUE,
                monthlyAiLimit = Int.MAX_VALUE,
                dailyVoiceLimit = Int.MAX_VALUE,
                isUnlimitedMode = true
            )
        } else {
            UsageSummary()
        }
    )

    override val currentTier: String
        get() = effectiveTier().wireId

    fun startObserving(userId: String) {
        val repo = repository ?: return
        scope.launch {
            repo.observeProducts().collect { _products.value = it }
        }
        scope.launch {
            repo.observeUsageLimits().collect { _usageLimits.value = it }
        }
        scope.launch {
            repo.observeFeatureFlags().collect { _featureFlags.value = it }
        }
        scope.launch {
            repo.observeEntitlement(userId).collect { _entitlement.value = it }
        }
        scope.launch {
            repo.observePurchaseRecords(userId).collect { _purchaseRecords.value = it }
        }
        scope.launch {
            repo.observeUsageRecords(userId).collect { _usageRecords.value = it }
        }
    }

    /**
     * Used exclusively for deterministic unit testing of entitlement/quota rules.
     */
    internal fun setSnapshotForTesting(
        entitlement: SubscriptionEntitlement?,
        usageRecords: List<UsageRecord> = emptyList(),
        limits: Map<PlanTier, UsageLimitConfig> = DefaultSubscriptionCatalog.usageLimits,
        flags: Map<String, FeatureFlagConfig> = DefaultSubscriptionCatalog.featureFlags.associateBy { it.id }
    ) {
        _entitlement.value = entitlement
        _usageRecords.value = usageRecords
        _usageLimits.value = limits
        _featureFlags.value = flags
    }

    fun effectiveTier(nowMillis: Long = clockMillis()): PlanTier {
        if (unlimitedModeEnabled) return PlanTier.ULTRA
        return _entitlement.value?.effectiveTierAt(nowMillis) ?: PlanTier.FREE
    }

    fun effectiveStatus(nowMillis: Long = clockMillis()): SubscriptionStatus {
        if (unlimitedModeEnabled) return SubscriptionStatus.ACTIVE
        return _entitlement.value?.effectiveStatusAt(nowMillis) ?: SubscriptionStatus.FREE
    }

    fun activeLimitConfig(nowMillis: Long = clockMillis()): UsageLimitConfig {
        val tier = effectiveTier(nowMillis)
        return _usageLimits.value[tier] ?: DefaultSubscriptionCatalog.usageLimits.getValue(PlanTier.FREE)
    }

    fun checkFeatureAccess(
        feature: PremiumFeature,
        requestedModelId: String? = null,
        isVoiceRequest: Boolean = false
    ): FeatureAccessDecision {
        val now = clockMillis()

        // 1. Verify authentication
        val uid = userIdProvider()
        if (uid.isNullOrBlank()) {
            return FeatureAccessDecision.DeniedAuthRequired(
                "Sign in with your Google account to access Nova AI."
            )
        }

        // Personal / testing Unlimited Pro/Ultra mode bypasses all tier, model, and quota caps
        // while keeping the full commercial Plans & Billing engine intact for later activation.
        if (unlimitedModeEnabled) {
            return FeatureAccessDecision.Allowed(PlanTier.ULTRA)
        }

        // 2. Check Admin-managed feature flag
        val flag = _featureFlags.value[feature.flagId]
        if (flag != null && !flag.enabled) {
            return FeatureAccessDecision.DeniedFeatureDisabled(
                "${feature.title} is currently disabled by your administrator."
            )
        }

        // 3. Evaluate entitlement & expiration
        val rawEntitlement = _entitlement.value
        val tier = effectiveTier(now)
        val requiredTier = flag?.minTierEnum ?: feature.defaultMinimumTier

        if (tier.rank < requiredTier.rank) {
            if (rawEntitlement != null &&
                rawEntitlement.tierEnum.rank >= requiredTier.rank &&
                rawEntitlement.isExpiredAt(now)
            ) {
                return FeatureAccessDecision.DeniedExpired(
                    "Your ${rawEntitlement.tierEnum.displayName} subscription has expired. Renew in Plans to regain ${feature.title}."
                )
            }
            return FeatureAccessDecision.DeniedUpgradeRequired(
                requiredTier = requiredTier,
                reason = "${feature.title} requires Nova ${requiredTier.displayName} or higher."
            )
        }

        // 4. Verify requested Gemini model eligibility
        val limits = activeLimitConfig(now)
        if (!requestedModelId.isNullOrBlank() && requestedModelId !in limits.allowedModels) {
            val needed = if (requestedModelId == UserPreferences.PRO_GEMINI_MODEL) PlanTier.PRO else PlanTier.ULTRA
            return FeatureAccessDecision.DeniedUpgradeRequired(
                requiredTier = needed,
                reason = "Model '$requestedModelId' is unlocked on Nova ${needed.displayName} and Ultra plans."
            )
        }

        // 5. Enforce daily & monthly usage limits
        val summary = computeUsageSummary(rawEntitlement, _usageLimits.value, _usageRecords.value, now)
        if (isVoiceRequest && summary.dailyVoiceUsed >= summary.dailyVoiceLimit) {
            return FeatureAccessDecision.DeniedQuotaExceeded(
                used = summary.dailyVoiceUsed,
                limit = summary.dailyVoiceLimit,
                windowLabel = "Daily Voice",
                reason = "You have used ${summary.dailyVoiceUsed}/${summary.dailyVoiceLimit} daily voice requests on ${tier.displayName}. Upgrade for higher limits."
            )
        }
        if (feature == PremiumFeature.BASIC_AI_CHAT || !requestedModelId.isNullOrBlank()) {
            if (summary.dailyAiUsed >= summary.dailyAiLimit) {
                return FeatureAccessDecision.DeniedQuotaExceeded(
                    used = summary.dailyAiUsed,
                    limit = summary.dailyAiLimit,
                    windowLabel = "Daily AI Messages",
                    reason = "You reached your daily limit of ${summary.dailyAiLimit} AI messages on ${tier.displayName}. Upgrade to Pro or Ultra to continue."
                )
            }
            if (summary.monthlyAiUsed >= summary.monthlyAiLimit) {
                return FeatureAccessDecision.DeniedQuotaExceeded(
                    used = summary.monthlyAiUsed,
                    limit = summary.monthlyAiLimit,
                    windowLabel = "Monthly AI Messages",
                    reason = "You reached your monthly limit of ${summary.monthlyAiLimit} AI messages on ${tier.displayName}."
                )
            }
        }

        return FeatureAccessDecision.Allowed(tier)
    }

    suspend fun recordAiInteraction(
        modelId: String,
        isVoice: Boolean,
        charCount: Int
    ) {
        val now = clockMillis()
        val tier = effectiveTier(now)
        val tokenEstimate = (charCount / 4).coerceAtLeast(1)
        val type = if (isVoice) UsageRecord.TYPE_VOICE_REQUEST else UsageRecord.TYPE_AI_MESSAGE
        repository?.recordUsage(
            usageType = type,
            modelId = modelId,
            planTier = tier,
            tokenEstimate = tokenEstimate,
            nowMillis = now
        )
    }

    override suspend fun refreshEntitlements(): Result<String> {
        val uid = userIdProvider()
            ?: return Result.failure(IllegalStateException("User not signed in."))
        val repo = repository ?: return Result.success(currentTier)
        return repo.refreshEntitlementOnce(uid).map { ent ->
            _entitlement.value = ent
            effectiveTier().wireId
        }
    }

    fun close() {
        scope.cancel()
    }

    companion object {
        /**
         * Set to true for personal/testing builds so full Pro/Ultra Unlimited access is unlocked
         * by default. Flip to false when launching commercial Google Play Billing tiers.
         */
        const val DEFAULT_UNLIMITED_MODE_ENABLED = true

        fun computeUsageSummary(
            entitlement: SubscriptionEntitlement?,
            limitsMap: Map<PlanTier, UsageLimitConfig>,
            records: List<UsageRecord>,
            nowMillis: Long,
            unlimitedModeEnabled: Boolean = false
        ): UsageSummary {
            val tier = if (unlimitedModeEnabled) {
                PlanTier.ULTRA
            } else {
                entitlement?.effectiveTierAt(nowMillis) ?: PlanTier.FREE
            }
            val limit = limitsMap[tier] ?: DefaultSubscriptionCatalog.usageLimits.getValue(PlanTier.FREE)
            val (todayKey, monthKey) = SubscriptionRepository.formatUtcDateKeys(nowMillis)

            var dailyAi = 0
            var monthlyAi = 0
            var dailyVoice = 0
            val modelCounts = mutableMapOf<String, Int>()

            for (record in records) {
                if (record.monthKey == monthKey) {
                    modelCounts[record.modelId] = (modelCounts[record.modelId] ?: 0) + 1
                    if (record.usageType == UsageRecord.TYPE_AI_MESSAGE || record.usageType == UsageRecord.TYPE_VOICE_REQUEST) {
                        monthlyAi += 1
                    }
                }
                if (record.dayKey == todayKey) {
                    if (record.usageType == UsageRecord.TYPE_VOICE_REQUEST) {
                        dailyVoice += 1
                        dailyAi += 1
                    } else if (record.usageType == UsageRecord.TYPE_AI_MESSAGE) {
                        dailyAi += 1
                    }
                }
            }

            return UsageSummary(
                effectiveTier = tier,
                dailyAiUsed = dailyAi,
                dailyAiLimit = if (unlimitedModeEnabled) Int.MAX_VALUE else limit.dailyAiMessages,
                monthlyAiUsed = monthlyAi,
                monthlyAiLimit = if (unlimitedModeEnabled) Int.MAX_VALUE else limit.monthlyAiMessages,
                dailyVoiceUsed = dailyVoice,
                dailyVoiceLimit = if (unlimitedModeEnabled) Int.MAX_VALUE else limit.dailyVoiceRequests,
                modelUsageCounts = modelCounts,
                isUnlimitedMode = unlimitedModeEnabled
            )
        }
    }
}
