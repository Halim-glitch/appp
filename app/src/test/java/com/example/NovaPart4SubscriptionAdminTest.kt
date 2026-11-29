package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.example.data.model.UserPreferences
import com.example.services.admin.AdminRepository
import com.example.services.admin.AdminRoleStatus
import com.example.services.subscription.BillingPurchaseEvent
import com.example.services.subscription.DefaultSubscriptionCatalog
import com.example.services.subscription.FeatureAccessDecision
import com.example.services.subscription.PlanTier
import com.example.services.subscription.PlayBillingService
import com.example.services.subscription.PremiumFeature
import com.example.services.subscription.PurchaseRecord
import com.example.services.subscription.PurchaseVerificationGateway
import com.example.services.subscription.PurchaseVerificationResult
import com.example.services.subscription.SubscriptionEntitlement
import com.example.services.subscription.SubscriptionManager
import com.example.services.subscription.SubscriptionRepository
import com.example.services.subscription.SubscriptionStatus
import com.example.services.subscription.UsageRecord
import com.google.firebase.Timestamp
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NovaPart4SubscriptionAdminTest {

    private lateinit var app: Application
    private val fixedNowMillis = 1_795_000_000_000L // Fixed UTC test clock

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun createManager(
        uid: String? = "user_test_001",
        nowMillis: Long = fixedNowMillis
    ): SubscriptionManager = SubscriptionManager(
        repository = null,
        userIdProvider = { uid },
        clockMillis = { nowMillis }
    )

    @Test
    fun freeUserGetsBasicAccessAndIsBlockedFromProAndUltraFeatures() {
        val manager = createManager()
        manager.setSnapshotForTesting(entitlement = null)

        assertEquals(PlanTier.FREE, manager.effectiveTier())
        assertTrue(
            manager.checkFeatureAccess(
                PremiumFeature.BASIC_AI_CHAT,
                requestedModelId = UserPreferences.DEFAULT_GEMINI_MODEL
            ) is FeatureAccessDecision.Allowed
        )

        // Pro model denied for Free user
        val proModelDecision = manager.checkFeatureAccess(
            PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = UserPreferences.PRO_GEMINI_MODEL
        )
        assertTrue(proModelDecision is FeatureAccessDecision.DeniedUpgradeRequired)
        assertEquals(PlanTier.PRO, (proModelDecision as FeatureAccessDecision.DeniedUpgradeRequired).requiredTier)

        // Ultra priority processing denied for Free user
        val ultraDecision = manager.checkFeatureAccess(PremiumFeature.PRIORITY_PROCESSING)
        assertTrue(ultraDecision is FeatureAccessDecision.DeniedUpgradeRequired)
        assertEquals(PlanTier.ULTRA, (ultraDecision as FeatureAccessDecision.DeniedUpgradeRequired).requiredTier)
    }

    @Test
    fun proSubscriberUnlocksProModelsAndVoiceButNotUltraPriority() {
        val manager = createManager()
        manager.setSnapshotForTesting(
            entitlement = SubscriptionEntitlement(
                userId = "user_test_001",
                planTier = PlanTier.PRO.wireId,
                status = SubscriptionStatus.ACTIVE.wireId,
                productId = "nova_pro_monthly",
                autoRenewing = true,
                verifiedByBackend = true,
                expiresAt = Timestamp(Date(fixedNowMillis + 86_400_000L * 30))
            )
        )

        assertEquals(PlanTier.PRO, manager.effectiveTier())
        assertTrue(
            manager.checkFeatureAccess(
                PremiumFeature.BASIC_AI_CHAT,
                requestedModelId = UserPreferences.PRO_GEMINI_MODEL
            ) is FeatureAccessDecision.Allowed
        )
        assertTrue(manager.checkFeatureAccess(PremiumFeature.PREMIUM_VOICE) is FeatureAccessDecision.Allowed)

        val ultraOnly = manager.checkFeatureAccess(PremiumFeature.PRIORITY_PROCESSING)
        assertTrue(ultraOnly is FeatureAccessDecision.DeniedUpgradeRequired)
        assertEquals(PlanTier.ULTRA, (ultraOnly as FeatureAccessDecision.DeniedUpgradeRequired).requiredTier)
    }

    @Test
    fun ultraSubscriberUnlocksAllFeaturesAndHighestQuotas() {
        val manager = createManager()
        manager.setSnapshotForTesting(
            entitlement = SubscriptionEntitlement(
                userId = "user_test_001",
                planTier = PlanTier.ULTRA.wireId,
                status = SubscriptionStatus.ACTIVE.wireId,
                productId = "nova_ultra_monthly",
                autoRenewing = true,
                verifiedByBackend = true,
                expiresAt = Timestamp(Date(fixedNowMillis + 86_400_000L * 30))
            )
        )

        assertEquals(PlanTier.ULTRA, manager.effectiveTier())
        assertTrue(manager.checkFeatureAccess(PremiumFeature.PRIORITY_PROCESSING) is FeatureAccessDecision.Allowed)
        assertEquals(600, manager.activeLimitConfig().dailyAiMessages)
        assertEquals(15000, manager.activeLimitConfig().monthlyAiMessages)
    }

    @Test
    fun expiredSubscriptionAutomaticallyDowngradesToFreeAndBlocksPremium() {
        val manager = createManager()
        manager.setSnapshotForTesting(
            entitlement = SubscriptionEntitlement(
                userId = "user_test_001",
                planTier = PlanTier.PRO.wireId,
                status = SubscriptionStatus.ACTIVE.wireId,
                productId = "nova_pro_monthly",
                autoRenewing = false,
                verifiedByBackend = true,
                expiresAt = Timestamp(Date(fixedNowMillis - 60_000L)) // Expired 1 minute ago
            )
        )

        assertEquals(PlanTier.FREE, manager.effectiveTier())
        assertEquals(SubscriptionStatus.EXPIRED, manager.effectiveStatus())
        val decision = manager.checkFeatureAccess(PremiumFeature.PREMIUM_VOICE)
        assertTrue(decision is FeatureAccessDecision.DeniedExpired)
    }

    @Test
    fun cancelledSubscriptionRetainsAccessUntilExpirationThenDowngrades() {
        val expiryMillis = fixedNowMillis + 86_400_000L * 5 // 5 days left
        val entitlement = SubscriptionEntitlement(
            userId = "user_test_001",
            planTier = PlanTier.PRO.wireId,
            status = SubscriptionStatus.CANCELLED.wireId,
            productId = "nova_pro_monthly",
            autoRenewing = false,
            verifiedByBackend = true,
            expiresAt = Timestamp(Date(expiryMillis))
        )

        // Before expiry: still entitled to Pro
        val activeBeforeExpiry = createManager(nowMillis = fixedNowMillis)
        activeBeforeExpiry.setSnapshotForTesting(entitlement = entitlement)
        assertEquals(PlanTier.PRO, activeBeforeExpiry.effectiveTier())
        assertEquals(SubscriptionStatus.CANCELLED, activeBeforeExpiry.effectiveStatus())
        assertTrue(activeBeforeExpiry.checkFeatureAccess(PremiumFeature.PREMIUM_VOICE) is FeatureAccessDecision.Allowed)

        // After expiry: automatically revoked to Free
        val expiredAfterCutoff = createManager(nowMillis = expiryMillis + 1_000L)
        expiredAfterCutoff.setSnapshotForTesting(entitlement = entitlement)
        assertEquals(PlanTier.FREE, expiredAfterCutoff.effectiveTier())
        assertEquals(SubscriptionStatus.EXPIRED, expiredAfterCutoff.effectiveStatus())
        assertTrue(expiredAfterCutoff.checkFeatureAccess(PremiumFeature.PREMIUM_VOICE) is FeatureAccessDecision.DeniedExpired)
    }

    @Test
    fun usageLimitExceededBlocksFurtherAiAndVoiceRequests() {
        val manager = createManager()
        val (dayKey, monthKey) = SubscriptionRepository.formatUtcDateKeys(fixedNowMillis)

        // Free daily AI limit is 20 -> create 20 usage records for today
        val twentyMessages = List(20) { idx ->
            UsageRecord(
                id = "u_$idx",
                userId = "user_test_001",
                usageType = UsageRecord.TYPE_AI_MESSAGE,
                modelId = UserPreferences.DEFAULT_GEMINI_MODEL,
                planTier = PlanTier.FREE.wireId,
                dayKey = dayKey,
                monthKey = monthKey
            )
        }
        manager.setSnapshotForTesting(entitlement = null, usageRecords = twentyMessages)

        val aiDecision = manager.checkFeatureAccess(
            PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = UserPreferences.DEFAULT_GEMINI_MODEL
        )
        assertTrue(aiDecision is FeatureAccessDecision.DeniedQuotaExceeded)
        assertEquals(20, (aiDecision as FeatureAccessDecision.DeniedQuotaExceeded).limit)

        // Voice daily limit on Free is 15 -> 15 voice requests triggers Daily Voice limit
        val fifteenVoice = List(15) { idx ->
            UsageRecord(
                id = "v_$idx",
                userId = "user_test_001",
                usageType = UsageRecord.TYPE_VOICE_REQUEST,
                modelId = UserPreferences.DEFAULT_GEMINI_MODEL,
                planTier = PlanTier.FREE.wireId,
                dayKey = dayKey,
                monthKey = monthKey
            )
        }
        manager.setSnapshotForTesting(entitlement = null, usageRecords = fifteenVoice)
        val voiceDecision = manager.checkFeatureAccess(
            PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = UserPreferences.DEFAULT_GEMINI_MODEL,
            isVoiceRequest = true
        )
        assertTrue(voiceDecision is FeatureAccessDecision.DeniedQuotaExceeded)
        assertEquals("Daily Voice", (voiceDecision as FeatureAccessDecision.DeniedQuotaExceeded).windowLabel)
    }

    @Test
    fun unauthorizedPremiumAccessAndUnverifiedEntitlementsAreBlocked() {
        // Unauthenticated user is denied
        val unauthManager = createManager(uid = null)
        assertTrue(unauthManager.checkFeatureAccess(PremiumFeature.BASIC_AI_CHAT) is FeatureAccessDecision.DeniedAuthRequired)

        // Client-forged / unverified entitlement (`verifiedByBackend = false`) NEVER grants Pro/Ultra
        val tamperedManager = createManager()
        tamperedManager.setSnapshotForTesting(
            entitlement = SubscriptionEntitlement(
                userId = "user_test_001",
                planTier = PlanTier.ULTRA.wireId,
                status = SubscriptionStatus.ACTIVE.wireId,
                verifiedByBackend = false,
                expiresAt = Timestamp(Date(fixedNowMillis + 86_400_000L * 365))
            )
        )
        assertEquals(PlanTier.FREE, tamperedManager.effectiveTier())
        assertTrue(
            tamperedManager.checkFeatureAccess(PremiumFeature.PRIORITY_PROCESSING)
                is FeatureAccessDecision.DeniedUpgradeRequired
        )
    }

    @Test
    fun failedAndCancelledBillingCallbacksAreHandledWithoutElevatingTier() = runTest {
        val rejectingGateway = object : PurchaseVerificationGateway {
            override val isBackendConfigured: Boolean = true
            override suspend fun verifySubscriptionPurchase(
                productId: String,
                purchaseToken: String,
                orderId: String?
            ) = PurchaseVerificationResult.Rejected("Google Play rejected receipt token.")
        }
        val billing = PlayBillingService(app, rejectingGateway)

        // User cancelled purchase callback
        val cancelResult = BillingResult.newBuilder()
            .setResponseCode(BillingClient.BillingResponseCode.USER_CANCELED)
            .build()
        billing.onPurchasesUpdated(cancelResult, null)
        assertTrue(billing.purchaseEvent.value is BillingPurchaseEvent.Cancelled)

        // Item unavailable / billing error
        val errorResult = BillingResult.newBuilder()
            .setResponseCode(BillingClient.BillingResponseCode.ITEM_UNAVAILABLE)
            .build()
        billing.onPurchasesUpdated(errorResult, null)
        assertTrue(billing.purchaseEvent.value is BillingPurchaseEvent.Failed)

        // Valid-looking Play purchase JSON that fails server verification must still emit Failed
        val samplePurchase = Purchase(
            """{"orderId":"GPA.1111","packageName":"com.aistudio.novaai.k7m4xp","productId":"nova_pro_monthly","purchaseTime":1700000000000,"purchaseState":0,"purchaseToken":"fake_token"}""",
            "sig"
        )
        billing.handlePurchaseResult(samplePurchase)
        assertTrue(billing.purchaseEvent.value is BillingPurchaseEvent.Failed)
        billing.endConnection()
    }

    @Test
    fun restoredAndVerifiedPurchaseRequiresBackendConfirmation() = runTest {
        val approvingGateway = object : PurchaseVerificationGateway {
            override val isBackendConfigured: Boolean = true
            override suspend fun verifySubscriptionPurchase(
                productId: String,
                purchaseToken: String,
                orderId: String?
            ) = PurchaseVerificationResult.Verified(
                planTier = PlanTier.PRO,
                status = SubscriptionStatus.ACTIVE,
                autoRenewing = true,
                expiresAtMillis = fixedNowMillis + 86_400_000L * 30,
                orderId = orderId ?: "GPA.9999"
            )
        }
        val billing = PlayBillingService(app, approvingGateway)
        val restoredPurchase = Purchase(
            """{"orderId":"GPA.9999","packageName":"com.aistudio.novaai.k7m4xp","productId":"nova_pro_monthly","purchaseTime":1700000000000,"purchaseState":0,"purchaseToken":"valid_token"}""",
            "sig"
        )
        billing.handlePurchaseResult(restoredPurchase)
        val event = billing.purchaseEvent.value
        assertTrue(event is BillingPurchaseEvent.Verified)
        assertEquals(PlanTier.PRO, (event as BillingPurchaseEvent.Verified).planTier)
        billing.endConnection()
    }

    @Test
    fun adminRbacDeniesOrdinaryUsersAndRevenueCountsOnlyVerifiedPurchases() {
        // Ordinary user denied admin access
        val ordinary = AdminRepository.evaluateClaims(
            claims = emptyMap(),
            email = "ordinary.user@example.com",
            isEmailVerified = true
        )
        assertTrue(ordinary is AdminRoleStatus.Unauthorized)

        // Custom claim admin == true granted
        val customClaimAdmin = AdminRepository.evaluateClaims(
            claims = mapOf("admin" to true),
            email = "ops@nova.ai",
            isEmailVerified = true
        )
        assertTrue(customClaimAdmin is AdminRoleStatus.Authorized)

        // Revenue aggregation counts ONLY verifiedByBackend == true & purchaseState == verified
        val snapshot = AdminRepository.aggregateAnalytics(
            totalUsers = 5,
            entitlements = listOf(
                SubscriptionEntitlement(
                    userId = "u1",
                    planTier = PlanTier.PRO.wireId,
                    status = SubscriptionStatus.ACTIVE.wireId,
                    verifiedByBackend = true,
                    expiresAt = Timestamp(Date(fixedNowMillis + 86_400_000L * 20))
                ),
                SubscriptionEntitlement(
                    userId = "u2",
                    planTier = PlanTier.ULTRA.wireId,
                    status = SubscriptionStatus.ACTIVE.wireId,
                    verifiedByBackend = true,
                    expiresAt = Timestamp(Date(fixedNowMillis + 86_400_000L * 20))
                ),
                SubscriptionEntitlement(
                    userId = "u3",
                    planTier = PlanTier.PRO.wireId,
                    status = SubscriptionStatus.EXPIRED.wireId,
                    verifiedByBackend = true,
                    expiresAt = Timestamp(Date(fixedNowMillis - 10_000L))
                )
            ),
            purchases = listOf(
                PurchaseRecord(
                    orderId = "GPA_1",
                    planTier = PlanTier.PRO.wireId,
                    priceAmountMicros = 9_990_000L,
                    currencyCode = "USD",
                    purchaseState = PurchaseRecord.STATE_VERIFIED,
                    verifiedByBackend = true
                ),
                PurchaseRecord(
                    orderId = "GPA_2",
                    planTier = PlanTier.ULTRA.wireId,
                    priceAmountMicros = 24_990_000L,
                    currencyCode = "USD",
                    purchaseState = PurchaseRecord.STATE_VERIFIED,
                    verifiedByBackend = true
                ),
                // Unverified / refunded records must NOT inflate revenue
                PurchaseRecord(
                    orderId = "GPA_FAKE",
                    planTier = PlanTier.ULTRA.wireId,
                    priceAmountMicros = 99_990_000L,
                    currencyCode = "USD",
                    purchaseState = PurchaseRecord.STATE_VERIFIED,
                    verifiedByBackend = false
                )
            ),
            usageRecords = emptyList(),
            products = DefaultSubscriptionCatalog.products,
            limits = DefaultSubscriptionCatalog.usageLimits,
            flags = DefaultSubscriptionCatalog.featureFlags,
            geminiPoolCalls = 12,
            geminiPoolErrors = 1,
            activeKeySlots = 2,
            totalKeySlots = 2,
            billingBackendConfigured = false,
            nowMillis = fixedNowMillis
        )

        assertEquals(5, snapshot.totalUsers)
        assertEquals(2, snapshot.activeSubscribers)
        assertEquals(3, snapshot.freeUsers)
        assertEquals(1, snapshot.proUsers)
        assertEquals(1, snapshot.ultraUsers)
        assertEquals(2, snapshot.verifiedPurchaseCount)
        assertEquals(34.98, snapshot.verifiedRevenueByCurrency["USD"] ?: 0.0, 0.001)
    }
}
