package com.example.services.admin

import com.example.services.subscription.FeatureFlagConfig
import com.example.services.subscription.PlanTier
import com.example.services.subscription.SubscriptionProduct
import com.example.services.subscription.UsageLimitConfig

sealed interface AdminRoleStatus {
    data object Checking : AdminRoleStatus
    data class Authorized(
        val email: String,
        val authorizationSource: String
    ) : AdminRoleStatus

    data class Unauthorized(
        val reason: String
    ) : AdminRoleStatus
}

data class SystemHealthMetric(
    val id: String,
    val title: String,
    val statusLabel: String,
    val detail: String,
    val healthy: Boolean
)

data class AdminAnalyticsSnapshot(
    val totalUsers: Int = 0,
    val activeSubscribers: Int = 0,
    val freeUsers: Int = 0,
    val proUsers: Int = 0,
    val ultraUsers: Int = 0,
    val verifiedRevenueByCurrency: Map<String, Double> = emptyMap(),
    val verifiedPurchaseCount: Int = 0,
    val totalAiMessages: Int = 0,
    val totalVoiceRequests: Int = 0,
    val modelBreakdown: Map<String, Int> = emptyMap(),
    val geminiKeyPoolCalls: Int = 0,
    val geminiKeyPoolErrors: Int = 0,
    val activeKeySlots: Int = 0,
    val totalKeySlots: Int = 0,
    val systemHealth: List<SystemHealthMetric> = emptyList(),
    val products: List<SubscriptionProduct> = emptyList(),
    val usageLimits: Map<PlanTier, UsageLimitConfig> = emptyMap(),
    val featureFlags: List<FeatureFlagConfig> = emptyList(),
    val lastRefreshedMillis: Long = 0L
)
