package com.example

import com.example.data.model.UserPreferences
import com.example.services.ai.AiErrorKind
import com.example.services.ai.AiServiceException
import com.example.services.ai.ApiKeyPoolManager
import com.example.services.ai.KeySlotStatus
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceActionValidator
import com.example.services.device.VoiceCommandParser
import com.example.services.subscription.CloudFunctionPurchaseVerificationGateway
import com.example.services.subscription.FeatureAccessDecision
import com.example.services.subscription.PlanTier
import com.example.services.subscription.PremiumFeature
import com.example.services.subscription.SubscriptionEntitlement
import com.example.services.subscription.SubscriptionManager
import com.example.services.subscription.SubscriptionStatus
import com.google.firebase.Timestamp
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/**
 * Part 5 End-to-End Integration, Security & Production-Readiness Verification Suite.
 */
class NovaPart5ProductionReadinessTest {

    @Test
    fun purchaseVerificationGateway_blocksCleartextAndPrivateUrls() {
        assertTrue(
            CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl(
                "https://us-central1-gen-lang-client-0279180894.cloudfunctions.net/verifyPlayPurchase"
            )
        )
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl(""))
        assertFalse(
            CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl(
                "http://us-central1-gen-lang-client-0279180894.cloudfunctions.net/verifyPlayPurchase"
            )
        )
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl("https://localhost:8080/verify"))
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl("https://127.0.0.1/verify"))
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl("https://169.254.169.254/latest/meta-data/"))
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl("https://10.0.0.5/verify"))
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl("https://192.168.1.10/verify"))
        assertFalse(CloudFunctionPurchaseVerificationGateway.isSafePublicHttpsUrl("https://172.16.0.1/verify"))
    }

    @Test
    fun apiKeyPool_rotatesFailsOverOnQuotaAndRejectsRawKeys() = runTest {
        val pool = ApiKeyPoolManager()

        // Strictly reject raw Gemini API keys
        val fakeRawKey = "AI" + "zaSyDummyRawKeyNeverAllowed12345"
        assertFalse(
            pool.addKeySlot(
                keyId = "bad_slot",
                label = "Raw Key Attempt",
                secretManagerRef = fakeRawKey
            )
        )

        // Accept valid Secret Manager resource path
        assertTrue(
            pool.addKeySlot(
                keyId = "sm_extra",
                label = "Backup Secret Slot",
                secretManagerRef = "projects/gen-lang-client-0279180894/secrets/nova-gemini-key-3/versions/latest"
            )
        )

        val now = 1_750_000_000_000L
        var firstKeyId: String? = null
        val outcome = pool.executeWithFailover(
            nowProvider = { now },
            quotaCooldownMs = 60_000L
        ) { slot ->
            if (firstKeyId == null) {
                firstKeyId = slot.keyId
                throw AiServiceException(AiErrorKind.QUOTA_EXCEEDED, "429 quota exceeded")
            }
            "served-by-${slot.keyId}"
        }

        assertNotNull(firstKeyId)
        assertTrue(outcome.startsWith("served-by-"))
        assertFalse(outcome == "served-by-$firstKeyId")

        val firstSlotState = pool.slots.value.first { it.keyId == firstKeyId }
        assertEquals(KeySlotStatus.QUOTA_EXCEEDED, firstSlotState.status)
    }

    @Test
    fun integratedPipeline_voiceCommandAndSubscriptionGatesWorkTogether() = runTest {
        val now = 1_750_000_000_000L
        val manager = SubscriptionManager(
            repository = null,
            userIdProvider = { "uid_part5_user" },
            clockMillis = { now }
        )

        // 1. Free user can run safe device commands and default Flash model
        val parser = VoiceCommandParser(enableGeminiFallback = false)
        val validator = DeviceActionValidator()
        val parsed = parser.parseLocally("Hey Nova, open Bluetooth settings")
        assertNotNull(parsed)
        assertEquals(DeviceActionType.OPEN_SETTINGS, parsed!!.action)
        assertEquals("bluetooth", parsed.target)
        assertTrue(validator.validate(parsed) is DeviceActionValidator.ValidationOutcome.Valid)

        val freeFlash = manager.checkFeatureAccess(
            feature = PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = UserPreferences.DEFAULT_GEMINI_MODEL,
            isVoiceRequest = false
        )
        assertTrue(freeFlash is FeatureAccessDecision.Allowed)

        // 2. Free user is denied Pro model until backend-verified entitlement arrives
        val freeProModel = manager.checkFeatureAccess(
            feature = PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = UserPreferences.PRO_GEMINI_MODEL,
            isVoiceRequest = false
        )
        assertTrue(freeProModel is FeatureAccessDecision.DeniedUpgradeRequired)

        // 3. Verified Pro entitlement unlocks Pro model & higher quotas
        manager.setSnapshotForTesting(
            entitlement = SubscriptionEntitlement(
                id = "uid_part5_user",
                userId = "uid_part5_user",
                planTier = PlanTier.PRO.wireId,
                status = SubscriptionStatus.ACTIVE.wireId,
                productId = "nova_pro_monthly",
                autoRenewing = true,
                verifiedByBackend = true,
                expiresAt = Timestamp(Date(now + 30L * 24 * 60 * 60 * 1000))
            )
        )
        val proAllowed = manager.checkFeatureAccess(
            feature = PremiumFeature.BASIC_AI_CHAT,
            requestedModelId = UserPreferences.PRO_GEMINI_MODEL,
            isVoiceRequest = true
        )
        assertTrue(proAllowed is FeatureAccessDecision.Allowed)
    }
}
