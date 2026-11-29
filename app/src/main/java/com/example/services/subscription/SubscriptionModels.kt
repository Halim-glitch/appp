package com.example.services.subscription

import androidx.annotation.Keep
import com.example.data.model.UserPreferences
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties

enum class PlanTier(val wireId: String, val displayName: String, val rank: Int) {
    FREE("free", "Free", 0),
    PRO("pro", "Pro", 1),
    ULTRA("ultra", "Ultra", 2);

    companion object {
        fun fromWireId(raw: String?): PlanTier =
            entries.firstOrNull { it.wireId.equals(raw?.trim(), ignoreCase = true) } ?: FREE
    }
}

enum class SubscriptionStatus(val wireId: String, val label: String) {
    FREE("free", "Free Plan"),
    ACTIVE("active", "Active"),
    CANCELLED("cancelled", "Cancelled (Active until expiry)"),
    GRACE_PERIOD("grace_period", "Grace Period"),
    ON_HOLD("on_hold", "Account On Hold"),
    PAUSED("paused", "Paused"),
    EXPIRED("expired", "Expired");

    val grantsPaidAccess: Boolean
        get() = this == ACTIVE || this == CANCELLED || this == GRACE_PERIOD

    companion object {
        fun fromWireId(raw: String?): SubscriptionStatus =
            entries.firstOrNull { it.wireId.equals(raw?.trim(), ignoreCase = true) } ?: FREE
    }
}

enum class PremiumFeature(
    val flagId: String,
    val title: String,
    val defaultMinimumTier: PlanTier
) {
    BASIC_AI_CHAT("basic_ai_chat", "AI Chat Conversations", PlanTier.FREE),
    DEVICE_CONTROL("device_control", "Android Device Control", PlanTier.FREE),
    ADVANCED_AI_MODELS("advanced_ai_models", "Advanced Gemini Models", PlanTier.PRO),
    PREMIUM_VOICE("premium_voice", "Premium Voice Assistant", PlanTier.PRO),
    EXTENDED_HISTORY("extended_history", "Extended Conversation History", PlanTier.PRO),
    EXTENDED_PERSONALIZATION("extended_personalization", "Extended AI Personalization", PlanTier.PRO),
    PRIORITY_PROCESSING("priority_processing", "Priority Processing Queue", PlanTier.ULTRA)
}

@Keep
@IgnoreExtraProperties
data class SubscriptionProduct(
    @DocumentId val id: String = "",
    val planTier: String = PlanTier.FREE.wireId,
    val displayName: String = "",
    val tagline: String = "",
    val playProductId: String = "",
    val basePlanId: String = "",
    val fallbackPriceLabel: String = "",
    val priceAmountMicros: Long = 0L,
    val currencyCode: String = "USD",
    val billingPeriod: String = "monthly",
    val badge: String = "",
    val features: List<String> = emptyList(),
    val active: Boolean = true,
    val sortOrder: Int = 0,
    val updatedAt: Timestamp? = null
) {
    val tierEnum: PlanTier
        get() = PlanTier.fromWireId(planTier)
}

@Keep
@IgnoreExtraProperties
data class SubscriptionEntitlement(
    @DocumentId val id: String = "",
    val userId: String = "",
    val planTier: String = PlanTier.FREE.wireId,
    val status: String = SubscriptionStatus.FREE.wireId,
    val productId: String = "",
    val autoRenewing: Boolean = false,
    val verifiedByBackend: Boolean = false,
    val currentPeriodStart: Timestamp? = null,
    val expiresAt: Timestamp? = null,
    val cancelledAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    val tierEnum: PlanTier
        get() = PlanTier.fromWireId(planTier)

    val statusEnum: SubscriptionStatus
        get() = SubscriptionStatus.fromWireId(status)

    fun isExpiredAt(nowMillis: Long): Boolean {
        if (tierEnum == PlanTier.FREE) return false
        if (statusEnum == SubscriptionStatus.EXPIRED || statusEnum == SubscriptionStatus.ON_HOLD || statusEnum == SubscriptionStatus.PAUSED) {
            return true
        }
        val exp = expiresAt?.toDate()?.time ?: return false
        return exp <= nowMillis
    }

    fun effectiveTierAt(nowMillis: Long): PlanTier {
        if (tierEnum == PlanTier.FREE) return PlanTier.FREE
        if (!verifiedByBackend) return PlanTier.FREE
        if (!statusEnum.grantsPaidAccess) return PlanTier.FREE
        if (isExpiredAt(nowMillis)) return PlanTier.FREE
        return tierEnum
    }

    fun effectiveStatusAt(nowMillis: Long): SubscriptionStatus {
        if (tierEnum == PlanTier.FREE) return SubscriptionStatus.FREE
        if (!verifiedByBackend) return SubscriptionStatus.FREE
        if (isExpiredAt(nowMillis)) return SubscriptionStatus.EXPIRED
        return statusEnum
    }
}

@Keep
@IgnoreExtraProperties
data class PurchaseRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val orderId: String = "",
    val productId: String = "",
    val planTier: String = PlanTier.PRO.wireId,
    val priceAmountMicros: Long = 0L,
    val currencyCode: String = "USD",
    val purchaseState: String = STATE_VERIFIED,
    val verifiedByBackend: Boolean = false,
    val purchasedAt: Timestamp? = null
) {
    companion object {
        const val STATE_VERIFIED = "verified"
        const val STATE_PENDING = "pending"
        const val STATE_CANCELLED = "cancelled"
        const val STATE_REFUNDED = "refunded"
        const val STATE_EXPIRED = "expired"
    }
}

@Keep
@IgnoreExtraProperties
data class UsageLimitConfig(
    @DocumentId val id: String = "",
    val planTier: String = PlanTier.FREE.wireId,
    val dailyAiMessages: Int = 20,
    val monthlyAiMessages: Int = 300,
    val dailyVoiceRequests: Int = 15,
    val maxHistorySessions: Int = 20,
    val allowedModels: List<String> = listOf(
        UserPreferences.DEFAULT_GEMINI_MODEL,
        UserPreferences.FAST_GEMINI_MODEL
    ),
    val priorityProcessing: Boolean = false,
    val premiumVoiceEnabled: Boolean = false,
    val extendedPersonalizationEnabled: Boolean = false,
    val updatedAt: Timestamp? = null
) {
    val tierEnum: PlanTier
        get() = PlanTier.fromWireId(planTier)
}

@Keep
@IgnoreExtraProperties
data class UsageRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val usageType: String = TYPE_AI_MESSAGE,
    val modelId: String = UserPreferences.DEFAULT_GEMINI_MODEL,
    val planTier: String = PlanTier.FREE.wireId,
    val dayKey: String = "",
    val monthKey: String = "",
    val tokenEstimate: Int = 0,
    val createdAt: Timestamp? = null
) {
    companion object {
        const val TYPE_AI_MESSAGE = "ai_message"
        const val TYPE_VOICE_REQUEST = "voice_request"
    }
}

@Keep
@IgnoreExtraProperties
data class FeatureFlagConfig(
    @DocumentId val id: String = "",
    val title: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val minimumTier: String = PlanTier.FREE.wireId,
    val updatedAt: Timestamp? = null
) {
    val minTierEnum: PlanTier
        get() = PlanTier.fromWireId(minimumTier)
}

data class UsageSummary(
    val effectiveTier: PlanTier = PlanTier.FREE,
    val dailyAiUsed: Int = 0,
    val dailyAiLimit: Int = 20,
    val monthlyAiUsed: Int = 0,
    val monthlyAiLimit: Int = 300,
    val dailyVoiceUsed: Int = 0,
    val dailyVoiceLimit: Int = 15,
    val modelUsageCounts: Map<String, Int> = emptyMap(),
    val isUnlimitedMode: Boolean = false
) {
    val dailyAiRemaining: Int
        get() = if (isUnlimitedMode) Int.MAX_VALUE else (dailyAiLimit - dailyAiUsed).coerceAtLeast(0)
    val monthlyAiRemaining: Int
        get() = if (isUnlimitedMode) Int.MAX_VALUE else (monthlyAiLimit - monthlyAiUsed).coerceAtLeast(0)
    val dailyVoiceRemaining: Int
        get() = if (isUnlimitedMode) Int.MAX_VALUE else (dailyVoiceLimit - dailyVoiceUsed).coerceAtLeast(0)
}

sealed interface FeatureAccessDecision {
    data class Allowed(val tier: PlanTier) : FeatureAccessDecision
    data class DeniedAuthRequired(val reason: String) : FeatureAccessDecision
    data class DeniedUpgradeRequired(
        val requiredTier: PlanTier,
        val reason: String
    ) : FeatureAccessDecision
    data class DeniedExpired(val reason: String) : FeatureAccessDecision
    data class DeniedQuotaExceeded(
        val used: Int,
        val limit: Int,
        val windowLabel: String,
        val reason: String
    ) : FeatureAccessDecision
    data class DeniedFeatureDisabled(val reason: String) : FeatureAccessDecision
}

enum class BillingConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    UNAVAILABLE
}

data class PlayProductOffer(
    val productId: String,
    val formattedPrice: String,
    val priceAmountMicros: Long,
    val currencyCode: String,
    val offerToken: String,
    val billingPeriodLabel: String
)

sealed interface BillingPurchaseEvent {
    data object Idle : BillingPurchaseEvent
    data class Verifying(val productId: String) : BillingPurchaseEvent
    data class Verified(val planTier: PlanTier, val message: String) : BillingPurchaseEvent
    data class Restored(val restoredCount: Int, val message: String) : BillingPurchaseEvent
    data class PendingBackendSetup(val productId: String, val message: String) : BillingPurchaseEvent
    data class Cancelled(val message: String) : BillingPurchaseEvent
    data class Failed(val message: String, val responseCode: Int? = null) : BillingPurchaseEvent
}

object DefaultSubscriptionCatalog {

    val products: List<SubscriptionProduct> = listOf(
        SubscriptionProduct(
            id = PlanTier.FREE.wireId,
            planTier = PlanTier.FREE.wireId,
            displayName = "Nova Free",
            tagline = "Essential Gemini chat, voice commands, and Android controls.",
            playProductId = "",
            basePlanId = "",
            fallbackPriceLabel = "Free",
            priceAmountMicros = 0L,
            currencyCode = "USD",
            billingPeriod = "free",
            badge = "STARTER",
            features = listOf(
                "20 daily AI messages (300/month)",
                "Standard Gemini Flash models",
                "Basic voice assistant & TTS",
                "Core Android device commands",
                "Up to 20 saved conversation threads"
            ),
            active = true,
            sortOrder = 0
        ),
        SubscriptionProduct(
            id = PlanTier.PRO.wireId,
            planTier = PlanTier.PRO.wireId,
            displayName = "Nova Pro",
            tagline = "Expanded daily limits, advanced Gemini models, and premium voice.",
            playProductId = "nova_pro_monthly",
            basePlanId = "pro-monthly",
            fallbackPriceLabel = "Configured in Play",
            priceAmountMicros = 9990000L,
            currencyCode = "USD",
            billingPeriod = "monthly",
            badge = "MOST POPULAR",
            features = listOf(
                "150 daily AI messages (3,000/month)",
                "Access to Gemini Pro / Argon models",
                "Premium multi-language voice assistant",
                "Extended conversation history (200 threads)",
                "Extended assistant persona & voice customization"
            ),
            active = true,
            sortOrder = 1
        ),
        SubscriptionProduct(
            id = PlanTier.ULTRA.wireId,
            planTier = PlanTier.ULTRA.wireId,
            displayName = "Nova Ultra",
            tagline = "Maximum capacity, priority processing, and flagship neural capabilities.",
            playProductId = "nova_ultra_monthly",
            basePlanId = "ultra-monthly",
            fallbackPriceLabel = "Configured in Play",
            priceAmountMicros = 24990000L,
            currencyCode = "USD",
            billingPeriod = "monthly",
            badge = "FLAGSHIP",
            features = listOf(
                "600 daily AI messages (15,000/month)",
                "All Gemini models with priority processing",
                "Unlimited-feel voice studio (300 daily requests)",
                "Extended cloud archive (1,000 threads)",
                "Full personalization & early feature access"
            ),
            active = true,
            sortOrder = 2
        )
    )

    val usageLimits: Map<PlanTier, UsageLimitConfig> = mapOf(
        PlanTier.FREE to UsageLimitConfig(
            id = PlanTier.FREE.wireId,
            planTier = PlanTier.FREE.wireId,
            dailyAiMessages = 20,
            monthlyAiMessages = 300,
            dailyVoiceRequests = 15,
            maxHistorySessions = 20,
            allowedModels = listOf(
                UserPreferences.DEFAULT_GEMINI_MODEL,
                UserPreferences.FAST_GEMINI_MODEL
            ),
            priorityProcessing = false,
            premiumVoiceEnabled = false,
            extendedPersonalizationEnabled = false
        ),
        PlanTier.PRO to UsageLimitConfig(
            id = PlanTier.PRO.wireId,
            planTier = PlanTier.PRO.wireId,
            dailyAiMessages = 150,
            monthlyAiMessages = 3000,
            dailyVoiceRequests = 80,
            maxHistorySessions = 200,
            allowedModels = UserPreferences.SUPPORTED_MODELS,
            priorityProcessing = false,
            premiumVoiceEnabled = true,
            extendedPersonalizationEnabled = true
        ),
        PlanTier.ULTRA to UsageLimitConfig(
            id = PlanTier.ULTRA.wireId,
            planTier = PlanTier.ULTRA.wireId,
            dailyAiMessages = 600,
            monthlyAiMessages = 15000,
            dailyVoiceRequests = 300,
            maxHistorySessions = 1000,
            allowedModels = UserPreferences.SUPPORTED_MODELS,
            priorityProcessing = true,
            premiumVoiceEnabled = true,
            extendedPersonalizationEnabled = true
        )
    )

    val featureFlags: List<FeatureFlagConfig> = listOf(
        FeatureFlagConfig(
            id = PremiumFeature.ADVANCED_AI_MODELS.flagId,
            title = "Advanced Gemini Models",
            description = "Unlocks Gemini Pro / Argon models for Pro and Ultra plans.",
            enabled = true,
            minimumTier = PlanTier.PRO.wireId
        ),
        FeatureFlagConfig(
            id = PremiumFeature.PREMIUM_VOICE.flagId,
            title = "Premium Voice Studio",
            description = "Higher daily voice quotas and custom TTS voice selection.",
            enabled = true,
            minimumTier = PlanTier.PRO.wireId
        ),
        FeatureFlagConfig(
            id = PremiumFeature.EXTENDED_PERSONALIZATION.flagId,
            title = "Extended Personalization",
            description = "Custom assistant callsigns, styles, and persistent memory controls.",
            enabled = true,
            minimumTier = PlanTier.PRO.wireId
        ),
        FeatureFlagConfig(
            id = PremiumFeature.PRIORITY_PROCESSING.flagId,
            title = "Priority Processing",
            description = "Routes Ultra requests through priority Gemini capacity when backend proxy is enabled.",
            enabled = true,
            minimumTier = PlanTier.ULTRA.wireId
        )
    )
}
