package com.example.services.rtdb

import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Authoritative account states stored under `/nova/users/{uid}/accountStatus`.
 */
enum class AccountStatus(val wireValue: String, val displayLabel: String) {
    ACTIVE("active", "Active"),
    DISABLED("disabled", "Disabled"),
    BLOCKED("blocked", "Blocked"),
    EXPIRED("expired", "Expired");

    companion object {
        fun fromWire(value: String?): AccountStatus {
            val normalized = value?.trim()?.lowercase(Locale.US).orEmpty()
            return entries.firstOrNull { it.wireValue == normalized } ?: ACTIVE
        }
    }
}

/**
 * Subscription plans stored under `/nova/plans/{planId}`.
 */
enum class NovaPlanId(val wireValue: String, val displayName: String, val rank: Int) {
    FREE("free", "Free", 0),
    BASIC("basic", "Basic", 1),
    PRO("pro", "Pro", 2),
    PREMIUM("premium", "Premium", 3);

    companion object {
        fun fromWire(value: String?): NovaPlanId {
            val normalized = value?.trim()?.lowercase(Locale.US).orEmpty()
            return entries.firstOrNull { it.wireValue == normalized } ?: FREE
        }
    }
}

/**
 * Global runtime configuration under `/nova/appConfig`.
 */
data class NovaAppConfig(
    val maintenanceMode: Boolean = false,
    val maintenanceMessage: String = "Nova AI is undergoing scheduled maintenance. Please check back shortly.",
    val minSupportedVersionCode: Int = 1,
    val defaultPlan: String = NovaPlanId.FREE.wireValue,
    val enforceBackendQuota: Boolean = true,
    val backendBaseUrl: String = "",
    val updatedAt: Long = 0L
)

/**
 * Admin-configurable subscription plan definition under `/nova/plans/{planId}`.
 */
data class NovaSubscriptionPlan(
    val planId: String = NovaPlanId.FREE.wireValue,
    val name: String = "Free",
    val price: Double = 0.0,
    val currency: String = "USD",
    val billingPeriod: String = "monthly",
    val dailyRequestLimit: Int = 100,
    val monthlyRequestLimit: Int = 2000,
    val durationDays: Int = 0,
    val enabled: Boolean = true,
    val featurePermissions: Map<String, Boolean> = emptyMap()
) {
    val planEnum: NovaPlanId get() = NovaPlanId.fromWire(planId)
}

/**
 * Authoritative user record under `/nova/users/{uid}`.
 * Passwords are NEVER stored here.
 */
data class NovaUserRecord(
    val uid: String = "",
    val email: String = "",
    val displayName: String = "",
    val accountStatus: String = AccountStatus.ACTIVE.wireValue,
    val statusReason: String = "",
    val registeredAt: Long = 0L,
    val lastActiveAt: Long = 0L,
    val subscriptionPlan: String = NovaPlanId.FREE.wireValue,
    val subscriptionStartAt: Long = 0L,
    val subscriptionExpiryAt: Long = 0L,
    val dailyRequestLimit: Int = 100,
    val monthlyRequestLimit: Int = 2000,
    val totalRequestCount: Long = 0L,
    val dailyUsage: Int = 0,
    val monthlyUsage: Int = 0,
    val successfulRequests: Long = 0L,
    val failedRequests: Long = 0L,
    val dailyResetDate: String = "",
    val monthlyResetKey: String = ""
) {
    val statusEnum: AccountStatus get() = AccountStatus.fromWire(accountStatus)
    val planEnum: NovaPlanId get() = NovaPlanId.fromWire(subscriptionPlan)

    fun isSubscriptionExpiredAt(nowMillis: Long): Boolean {
        if (planEnum == NovaPlanId.FREE) return false
        return subscriptionExpiryAt in 1L..nowMillis
    }

    fun effectiveAccountStatusAt(nowMillis: Long): AccountStatus {
        return when (statusEnum) {
            AccountStatus.BLOCKED -> AccountStatus.BLOCKED
            AccountStatus.DISABLED -> AccountStatus.DISABLED
            AccountStatus.EXPIRED -> AccountStatus.EXPIRED
            AccountStatus.ACTIVE -> if (isSubscriptionExpiredAt(nowMillis)) {
                AccountStatus.EXPIRED
            } else {
                AccountStatus.ACTIVE
            }
        }
    }

    fun effectiveDailyUsageAt(nowMillis: Long): Int {
        val today = NovaRtdbDateKeys.utcDayKey(nowMillis)
        return if (dailyResetDate.isNotBlank() && dailyResetDate != today) 0 else dailyUsage.coerceAtLeast(0)
    }

    fun effectiveMonthlyUsageAt(nowMillis: Long): Int {
        val month = NovaRtdbDateKeys.utcMonthKey(nowMillis)
        return if (monthlyResetKey.isNotBlank() && monthlyResetKey != month) 0 else monthlyUsage.coerceAtLeast(0)
    }

    fun effectiveDailyLimit(plan: NovaSubscriptionPlan?): Int {
        return when {
            dailyRequestLimit > 0 -> dailyRequestLimit
            plan != null -> plan.dailyRequestLimit.coerceAtLeast(0)
            else -> NovaRtdbDefaults.plans[planEnum.wireValue]?.dailyRequestLimit ?: 100
        }
    }

    fun effectiveMonthlyLimit(plan: NovaSubscriptionPlan?): Int {
        return when {
            monthlyRequestLimit > 0 -> monthlyRequestLimit
            plan != null -> plan.monthlyRequestLimit.coerceAtLeast(0)
            else -> NovaRtdbDefaults.plans[planEnum.wireValue]?.monthlyRequestLimit ?: 2000
        }
    }

    fun remainingDailyRequests(plan: NovaSubscriptionPlan?, nowMillis: Long): Int {
        return (effectiveDailyLimit(plan) - effectiveDailyUsageAt(nowMillis)).coerceAtLeast(0)
    }

    fun remainingMonthlyRequests(plan: NovaSubscriptionPlan?, nowMillis: Long): Int {
        return (effectiveMonthlyLimit(plan) - effectiveMonthlyUsageAt(nowMillis)).coerceAtLeast(0)
    }
}

/**
 * Per-request AI telemetry record under `/nova/usage/{uid}/{eventId}`.
 * Stores metadata only — never raw private conversation transcripts or secret API keys.
 */
data class NovaUsageLogEntry(
    val eventId: String = "",
    val uid: String = "",
    val provider: String = "gemini",
    val modelName: String = "",
    val requestType: String = "chat",
    val timestamp: Long = 0L,
    val success: Boolean = true,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val totalTokens: Int = 0,
    val estimatedCostUsd: Double = 0.0,
    val apiKeyId: String = ""
)

/**
 * Global announcement under `/nova/announcements/{id}`.
 */
data class NovaAnnouncement(
    val id: String = "",
    val title: String = "",
    val message: String = "",
    val severity: String = "info",
    val active: Boolean = true,
    val createdAt: Long = 0L,
    val expiresAt: Long = 0L
)

/**
 * Hashed user API key record under `/nova/apiKeyHashes/{keyId}`.
 * Only the SHA-256 hash and non-sensitive prefix are persisted — never the raw key.
 */
data class NovaApiKeyHashRecord(
    val keyId: String = "",
    val uid: String = "",
    val label: String = "",
    val sha256Hash: String = "",
    val prefix: String = "",
    val revoked: Boolean = false,
    val createdAt: Long = 0L,
    val rotatedFromKeyId: String = "",
    val lastUsedAt: Long = 0L,
    val requestCount: Long = 0L
)

sealed interface NovaAccessGateResult {
    data class Allowed(
        val effectivePlan: NovaPlanId,
        val dailyUsed: Int,
        val dailyLimit: Int,
        val monthlyUsed: Int,
        val monthlyLimit: Int
    ) : NovaAccessGateResult {
        val remainingDaily: Int get() = (dailyLimit - dailyUsed).coerceAtLeast(0)
        val remainingMonthly: Int get() = (monthlyLimit - monthlyUsed).coerceAtLeast(0)
    }

    data class Blocked(
        val code: String,
        val title: String,
        val message: String,
        val isAccountRestriction: Boolean = false,
        val isMaintenance: Boolean = false,
        val isQuotaExceeded: Boolean = false,
        val isExpired: Boolean = false
    ) : NovaAccessGateResult
}

/**
 * Pure, deterministic access & quota policy evaluator used both in real-time UI state
 * and mirrored on the trusted Cloud Functions backend.
 */
object NovaRtdbAccessPolicy {

    const val CODE_UNAUTHENTICATED = "unauthenticated"
    const val CODE_MAINTENANCE = "maintenance_mode"
    const val CODE_ACCOUNT_BLOCKED = "account_blocked"
    const val CODE_ACCOUNT_DISABLED = "account_disabled"
    const val CODE_SUBSCRIPTION_EXPIRED = "subscription_expired"
    const val CODE_PLAN_DISABLED = "plan_disabled"
    const val CODE_DAILY_QUOTA_EXCEEDED = "daily_quota_exceeded"
    const val CODE_MONTHLY_QUOTA_EXCEEDED = "monthly_quota_exceeded"

    fun evaluateAccess(
        uid: String?,
        user: NovaUserRecord?,
        plans: Map<String, NovaSubscriptionPlan>,
        appConfig: NovaAppConfig,
        nowMillis: Long,
        isAdmin: Boolean = false
    ): NovaAccessGateResult {
        if (uid.isNullOrBlank()) {
            return NovaAccessGateResult.Blocked(
                code = CODE_UNAUTHENTICATED,
                title = "Authentication Required",
                message = "Please sign in to access Nova AI.",
                isAccountRestriction = true
            )
        }

        if (appConfig.maintenanceMode && !isAdmin) {
            return NovaAccessGateResult.Blocked(
                code = CODE_MAINTENANCE,
                title = "Scheduled Maintenance",
                message = appConfig.maintenanceMessage.ifBlank {
                    "Nova AI is temporarily in maintenance mode. Please try again later."
                },
                isMaintenance = true
            )
        }

        // If RTDB user record hasn't arrived yet (e.g., offline first boot), fall back to Free defaults
        // while backend enforcement remains authoritative when connected.
        if (user == null) {
            val defaultPlan = plans[appConfig.defaultPlan]
                ?: NovaRtdbDefaults.plans[NovaPlanId.FREE.wireValue]!!
            return NovaAccessGateResult.Allowed(
                effectivePlan = defaultPlan.planEnum,
                dailyUsed = 0,
                dailyLimit = defaultPlan.dailyRequestLimit,
                monthlyUsed = 0,
                monthlyLimit = defaultPlan.monthlyRequestLimit
            )
        }

        val effectiveStatus = user.effectiveAccountStatusAt(nowMillis)
        when (effectiveStatus) {
            AccountStatus.BLOCKED -> {
                val detail = user.statusReason.takeIf { it.isNotBlank() }
                    ?: "Your Nova AI account has been blocked by an administrator."
                return NovaAccessGateResult.Blocked(
                    code = CODE_ACCOUNT_BLOCKED,
                    title = "Account Blocked",
                    message = detail,
                    isAccountRestriction = true
                )
            }

            AccountStatus.DISABLED -> {
                val detail = user.statusReason.takeIf { it.isNotBlank() }
                    ?: "Your Nova AI account is currently disabled by an administrator."
                return NovaAccessGateResult.Blocked(
                    code = CODE_ACCOUNT_DISABLED,
                    title = "Account Disabled",
                    message = detail,
                    isAccountRestriction = true
                )
            }

            AccountStatus.EXPIRED -> {
                return NovaAccessGateResult.Blocked(
                    code = CODE_SUBSCRIPTION_EXPIRED,
                    title = "Subscription Expired",
                    message = "Your ${user.planEnum.displayName} subscription has expired. Renew or contact support to restore access.",
                    isExpired = true
                )
            }

            AccountStatus.ACTIVE -> Unit
        }

        val planDef = plans[user.subscriptionPlan.lowercase(Locale.US)]
            ?: NovaRtdbDefaults.plans[user.planEnum.wireValue]
            ?: NovaRtdbDefaults.plans.getValue(NovaPlanId.FREE.wireValue)

        if (!planDef.enabled && !isAdmin) {
            return NovaAccessGateResult.Blocked(
                code = CODE_PLAN_DISABLED,
                title = "Plan Temporarily Unavailable",
                message = "The ${planDef.name} plan is currently disabled by an administrator.",
                isAccountRestriction = true
            )
        }

        val dailyUsed = user.effectiveDailyUsageAt(nowMillis)
        val dailyLimit = user.effectiveDailyLimit(planDef)
        val monthlyUsed = user.effectiveMonthlyUsageAt(nowMillis)
        val monthlyLimit = user.effectiveMonthlyLimit(planDef)

        if (!isAdmin && dailyLimit >= 0 && dailyUsed >= dailyLimit) {
            return NovaAccessGateResult.Blocked(
                code = CODE_DAILY_QUOTA_EXCEEDED,
                title = "Daily Request Limit Reached",
                message = "You have used $dailyUsed/$dailyLimit requests today on the ${planDef.name} plan. Your quota resets automatically at UTC midnight.",
                isQuotaExceeded = true
            )
        }

        if (!isAdmin && monthlyLimit >= 0 && monthlyUsed >= monthlyLimit) {
            return NovaAccessGateResult.Blocked(
                code = CODE_MONTHLY_QUOTA_EXCEEDED,
                title = "Monthly Request Limit Reached",
                message = "You have used $monthlyUsed/$monthlyLimit requests this month on the ${planDef.name} plan. Upgrade your subscription or wait for next month's reset.",
                isQuotaExceeded = true
            )
        }

        return NovaAccessGateResult.Allowed(
            effectivePlan = planDef.planEnum,
            dailyUsed = dailyUsed,
            dailyLimit = dailyLimit,
            monthlyUsed = monthlyUsed,
            monthlyLimit = monthlyLimit
        )
    }
}

/**
 * Cryptographically strong API key generator & SHA-256 hasher.
 * Raw keys are returned once to the user and NEVER written to Realtime Database.
 */
object NovaApiKeyHasher {
    private val secureRandom = SecureRandom()
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    data class GeneratedApiKey(
        val keyId: String,
        val rawKey: String,
        val prefix: String,
        val sha256Hash: String
    )

    fun generateSecureUserKey(): GeneratedApiKey {
        val randomSuffix = buildString(40) {
            repeat(40) {
                append(ALPHABET[secureRandom.nextInt(ALPHABET.length)])
            }
        }
        val rawKey = "nova_live_$randomSuffix"
        val keyId = "key_" + buildString(12) {
            repeat(12) {
                append(ALPHABET[secureRandom.nextInt(ALPHABET.length)].lowercaseChar())
            }
        }
        return GeneratedApiKey(
            keyId = keyId,
            rawKey = rawKey,
            prefix = rawKey.take(14) + "…",
            sha256Hash = sha256Hex(rawKey)
        )
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}

object NovaRtdbDateKeys {
    fun utcDayKey(nowMillis: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(nowMillis))
    }

    fun utcMonthKey(nowMillis: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(nowMillis))
    }
}

object NovaRtdbDefaults {
    val plans: Map<String, NovaSubscriptionPlan> = mapOf(
        NovaPlanId.FREE.wireValue to NovaSubscriptionPlan(
            planId = NovaPlanId.FREE.wireValue,
            name = "Free",
            price = 0.0,
            currency = "USD",
            billingPeriod = "monthly",
            dailyRequestLimit = 100,
            monthlyRequestLimit = 2000,
            durationDays = 0,
            enabled = true,
            featurePermissions = mapOf(
                "chat" to true,
                "voice" to true,
                "deviceControl" to true,
                "screenAutomation" to false,
                "priorityModels" to false,
                "customApiKeys" to false
            )
        ),
        NovaPlanId.BASIC.wireValue to NovaSubscriptionPlan(
            planId = NovaPlanId.BASIC.wireValue,
            name = "Basic",
            price = 4.99,
            currency = "USD",
            billingPeriod = "monthly",
            dailyRequestLimit = 300,
            monthlyRequestLimit = 6000,
            durationDays = 30,
            enabled = true,
            featurePermissions = mapOf(
                "chat" to true,
                "voice" to true,
                "deviceControl" to true,
                "screenAutomation" to true,
                "priorityModels" to false,
                "customApiKeys" to true
            )
        ),
        NovaPlanId.PRO.wireValue to NovaSubscriptionPlan(
            planId = NovaPlanId.PRO.wireValue,
            name = "Pro",
            price = 14.99,
            currency = "USD",
            billingPeriod = "monthly",
            dailyRequestLimit = 1000,
            monthlyRequestLimit = 25000,
            durationDays = 30,
            enabled = true,
            featurePermissions = mapOf(
                "chat" to true,
                "voice" to true,
                "deviceControl" to true,
                "screenAutomation" to true,
                "priorityModels" to true,
                "customApiKeys" to true
            )
        ),
        NovaPlanId.PREMIUM.wireValue to NovaSubscriptionPlan(
            planId = NovaPlanId.PREMIUM.wireValue,
            name = "Premium",
            price = 29.99,
            currency = "USD",
            billingPeriod = "monthly",
            dailyRequestLimit = 5000,
            monthlyRequestLimit = 120000,
            durationDays = 30,
            enabled = true,
            featurePermissions = mapOf(
                "chat" to true,
                "voice" to true,
                "deviceControl" to true,
                "screenAutomation" to true,
                "priorityModels" to true,
                "customApiKeys" to true
            )
        )
    )
}
