package com.example.services.subscription

/**
 * Contract prepared for Part 4: Subscription plans, usage limits,
 * billing entitlements, and admin governance.
 */
interface SubscriptionServiceContract {
    val currentTier: String
    suspend fun refreshEntitlements(): Result<String>
}
