package com.example

import com.example.services.ai.AiRequestConfig
import com.example.services.ai.AiStreamEvent
import com.example.services.ai.AiToolExecutor
import com.example.services.ai.ApiKeyRedactor
import com.example.services.ai.DirectGeminiApiClient
import com.example.services.ai.DirectGeminiApiException
import com.example.services.ai.DirectKeyProbeOutcome
import com.example.services.ai.GeminiKeyHealthStatus
import com.example.services.ai.HttpsDirectGeminiApiClient
import com.example.services.ai.KeyVaultPersistence
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.ai.QuotaHealthState
import com.example.services.ai.UserApiKeySecureVault
import com.example.services.ai.UserGeminiKeyRepository
import com.example.services.ai.UserKeyGeminiService
import com.example.services.ai.VaultCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NovaGeminiApiKeyManagerTest {

    private class InMemoryPersistence : KeyVaultPersistence {
        val map = mutableMapOf<String, String>()
        override fun readString(key: String): String? = map[key]
        override fun writeString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private class ReversibleTestCipher : VaultCipher {
        override fun encrypt(plaintext: String): String = "ENC:" + plaintext.reversed()
        override fun decrypt(encodedCiphertext: String): String =
            encodedCiphertext.removePrefix("ENC:").reversed()
    }

    private class FakeDirectGeminiClient(
        private val probeBehavior: (rawKey: String, model: String) -> DirectKeyProbeOutcome,
        private val streamBehavior: (rawKey: String, model: String, prompt: String) -> Flow<AiStreamEvent> = { _, model, _ ->
            flow {
                emit(AiStreamEvent.Chunk("Hello", "Hello"))
                emit(AiStreamEvent.Completed("Hello", model, "Gemini API (User Key)"))
            }
        }
    ) : DirectGeminiApiClient {
        val probedKeys = mutableListOf<String>()
        val streamedKeys = mutableListOf<String>()

        override suspend fun testApiKey(
            rawApiKey: String,
            modelId: String,
            timeoutMs: Long
        ): DirectKeyProbeOutcome {
            probedKeys += rawApiKey
            return probeBehavior(rawApiKey, modelId)
        }

        override fun streamGenerateContent(
            rawApiKey: String,
            modelId: String,
            prompt: String,
            config: AiRequestConfig,
            toolExecutor: AiToolExecutor?
        ): Flow<AiStreamEvent> {
            streamedKeys += rawApiKey
            return streamBehavior(rawApiKey, modelId, prompt)
        }
    }

    @Test
    fun vaultEncryptsSecretsAtRestAndRedactsEverywhere() {
        val persistence = InMemoryPersistence()
        val vault = UserApiKeySecureVault(persistence, ReversibleTestCipher())
        val repo = UserGeminiKeyRepository(vault)

        val secretKey = "AIzaSyTestFakeKeyForUnitTest1234567890"
        val added = repo.addKey("Primary Key", secretKey, setAsPreferred = true).getOrThrow()

        // Masked display by default
        assertEquals("AIza••••••7890", added.maskedKey)
        assertFalse(added.maskedKey.contains("FakeKeyForUnitTest"))

        // Plaintext secret NEVER appears anywhere in persisted storage
        assertTrue(persistence.map.values.none { it.contains(secretKey) })
        assertEquals(secretKey, repo.revealRawKey(added.id))

        // Duplicate key rejected
        assertTrue(repo.addKey("Duplicate Key", secretKey).isFailure)

        // Redactor strips raw keys and query/header tokens
        val redacted = ApiKeyRedactor.redact(
            "Error calling ?key=$secretKey with header x-goog-api-key: $secretKey",
            listOf(secretKey)
        )
        assertFalse(redacted.contains(secretKey))
        assertTrue(redacted.contains("[REDACTED_KEY]"))

        // Permanent deletion removes secret & metadata
        assertTrue(repo.deleteKey(added.id))
        assertNull(repo.revealRawKey(added.id))
        assertTrue(repo.keys.value.isEmpty())
    }

    @Test
    fun httpErrorClassifierDistinguishesAuthQuotaModelAndRetryAfter() {
        val secretKey = "AIzaSySecretKeyNeverEchoed9988776655"

        val authErr = HttpsDirectGeminiApiClient.classifyHttpError(
            httpStatus = 403,
            rawBody = """{"error":{"status":"PERMISSION_DENIED","message":"API key $secretKey not valid"}}""",
            retryAfterHeader = null,
            rawKey = secretKey,
            modelId = "gemini-2.5-flash"
        )
        assertEquals(GeminiKeyHealthStatus.AUTH_ERROR, authErr.status)
        assertFalse(authErr.safeMessage.contains(secretKey))

        val quotaWithRetryHeader = HttpsDirectGeminiApiClient.classifyHttpError(
            httpStatus = 429,
            rawBody = """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Rate limit exceeded"}}""",
            retryAfterHeader = "45",
            rawKey = secretKey,
            modelId = "gemini-2.5-flash"
        )
        assertEquals(GeminiKeyHealthStatus.QUOTA_EXCEEDED, quotaWithRetryHeader.status)
        assertEquals(45L, quotaWithRetryHeader.providerRetryAfterSeconds)
        assertFalse(quotaWithRetryHeader.isEstimatedReset)

        val quotaWithGoogleRetryInfo = HttpsDirectGeminiApiClient.classifyHttpError(
            httpStatus = 429,
            rawBody = """{
                "error":{
                    "status":"RESOURCE_EXHAUSTED",
                    "message":"Quota exceeded",
                    "details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"37.2s"}]
                }
            }""",
            retryAfterHeader = null,
            rawKey = secretKey,
            modelId = "gemini-2.5-flash"
        )
        assertEquals(GeminiKeyHealthStatus.QUOTA_EXCEEDED, quotaWithGoogleRetryInfo.status)
        assertEquals(38L, quotaWithGoogleRetryInfo.providerRetryAfterSeconds)
        assertFalse(quotaWithGoogleRetryInfo.isEstimatedReset)

        val quotaEstimated = HttpsDirectGeminiApiClient.classifyHttpError(
            httpStatus = 429,
            rawBody = """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Daily quota exceeded"}}""",
            retryAfterHeader = null,
            rawKey = secretKey,
            modelId = "gemini-2.5-flash"
        )
        assertEquals(GeminiKeyHealthStatus.QUOTA_EXCEEDED, quotaEstimated.status)
        assertEquals(QuotaHealthState.QUOTA_EXHAUSTED, quotaEstimated.quotaStatus)
        assertNull(quotaEstimated.providerRetryAfterSeconds)
        assertTrue(quotaEstimated.isEstimatedReset)

        val modelMissing = HttpsDirectGeminiApiClient.classifyHttpError(
            httpStatus = 404,
            rawBody = """{"error":{"status":"NOT_FOUND","message":"models/unknown-model is not found"}}""",
            retryAfterHeader = null,
            rawKey = secretKey,
            modelId = "unknown-model"
        )
        assertEquals(GeminiKeyHealthStatus.MODEL_UNAVAILABLE, modelMissing.status)
    }

    @Test
    fun dashboardNeverReportsConnectedUntilRealTestSucceedsAndTestsAllEnabledKeys() = runTest {
        val persistence = InMemoryPersistence()
        val vault = UserApiKeySecureVault(persistence, ReversibleTestCipher())
        var now = 1_000_000L

        val keyOk = "AIzaSyWorkingKeyExample0000000001"
        val keyBad = "AIzaSyAuthErrorKeyExample00000002"
        val keyQuota = "AIzaSyQuotaHitKeyExample000000003"
        val keyDisabled = "AIzaSyDisabledKeyExample000000004"

        val fakeClient = FakeDirectGeminiClient(
            probeBehavior = { rawKey, model ->
                when (rawKey) {
                    keyOk -> DirectKeyProbeOutcome(
                        status = GeminiKeyHealthStatus.WORKING,
                        quotaStatus = QuotaHealthState.AVAILABLE,
                        modelUsed = model,
                        latencyMs = 142L,
                        httpStatusCode = 200,
                        responsePreview = "OK"
                    )
                    keyBad -> DirectKeyProbeOutcome(
                        status = GeminiKeyHealthStatus.AUTH_ERROR,
                        quotaStatus = QuotaHealthState.UNKNOWN,
                        modelUsed = model,
                        latencyMs = 95L,
                        httpStatusCode = 403,
                        errorMessage = "API key invalid"
                    )
                    keyQuota -> DirectKeyProbeOutcome(
                        status = GeminiKeyHealthStatus.QUOTA_EXCEEDED,
                        quotaStatus = QuotaHealthState.RATE_LIMITED,
                        modelUsed = model,
                        latencyMs = 110L,
                        httpStatusCode = 429,
                        errorMessage = "Quota hit",
                        providerRetryAfterSeconds = null,
                        isRetryResetEstimated = true
                    )
                    else -> error("Disabled key should not be probed")
                }
            }
        )

        val repo = UserGeminiKeyRepository(vault, fakeClient, clockMs = { now })
        val k1 = repo.addKey("Key 1", keyOk, setAsPreferred = true).getOrThrow()
        repo.addKey("Key 2", keyBad).getOrThrow()
        repo.addKey("Key 3", keyQuota).getOrThrow()
        val k4 = repo.addKey("Key 4", keyDisabled).getOrThrow()
        repo.setKeyEnabled(k4.id, false)

        // Before testing: NEVER report connected
        assertFalse(repo.dashboard.value.hasVerifiedConnection)
        assertEquals(0, repo.dashboard.value.workingKeys)
        assertEquals(4, repo.dashboard.value.totalKeys)

        val results = repo.testAllKeys()
        assertEquals(3, results.size)
        assertFalse(fakeClient.probedKeys.contains(keyDisabled))

        val summary = repo.dashboard.value
        assertTrue(summary.hasVerifiedConnection)
        assertEquals(1, summary.workingKeys)
        assertEquals(1, summary.failedKeys)
        assertEquals(1, summary.quotaExceededKeys)
        assertEquals(k1.id, summary.currentActiveKeyId)
        assertNotNull(summary.lastLatencyMs)
    }

    @Test
    fun automaticKeyRotationFailsOverFromQuotaExceededKey1ToWorkingKey2AndSkipsCoolingKey() = runTest {
        val persistence = InMemoryPersistence()
        val vault = UserApiKeySecureVault(persistence, ReversibleTestCipher())
        var now = 2_000_000L

        val key1Secret = "AIzaSyQuotaFirstKeyExample0000001"
        val key2Secret = "AIzaSyBackupSecondKeyExample00002"

        val fakeClient = FakeDirectGeminiClient(
            probeBehavior = { _, model ->
                DirectKeyProbeOutcome(
                    status = GeminiKeyHealthStatus.WORKING,
                    quotaStatus = QuotaHealthState.AVAILABLE,
                    modelUsed = model,
                    latencyMs = 100L
                )
            },
            streamBehavior = { rawKey, model, _ ->
                flow {
                    if (rawKey == key1Secret) {
                        throw DirectGeminiApiException(
                            healthStatus = GeminiKeyHealthStatus.QUOTA_EXCEEDED,
                            quotaStatus = QuotaHealthState.RATE_LIMITED,
                            httpStatusCode = 429,
                            latencyMs = 88L,
                            providerRetryAfterSeconds = 60L,
                            isRetryResetEstimated = false,
                            message = "Rate limit exceeded on Key 1"
                        )
                    } else {
                        emit(AiStreamEvent.Chunk("Hello from Key 2", "Hello from Key 2"))
                        emit(AiStreamEvent.Completed("Hello from Key 2", model, "Gemini API"))
                    }
                }
            }
        )

        val repo = UserGeminiKeyRepository(vault, fakeClient, clockMs = { now })
        val k1 = repo.addKey("Key 1", key1Secret, setAsPreferred = true).getOrThrow()
        val k2 = repo.addKey("Key 2", key2Secret, setAsPreferred = false).getOrThrow()

        val service = UserKeyGeminiService(repo, fakeClient, clockMs = { now })
        val orchestrator = NovaAiOrchestrator(
            userKeyRepository = repo,
            userKeyService = service
        )

        // Turn 1: Key 1 hits quota -> automatically rotates to Key 2 -> succeeds!
        val turn1Events = orchestrator.streamReply(
            prompt = "Explain quantum tunneling briefly.",
            config = AiRequestConfig(modelId = "gemini-2.5-flash")
        ).toList()

        val completed1 = turn1Events.filterIsInstance<AiStreamEvent.Completed>().single()
        assertEquals("Hello from Key 2", completed1.fullText)
        assertEquals("Gemini API · Key 2", completed1.providerName)
        assertEquals(listOf(key1Secret, key2Secret), fakeClient.streamedKeys)

        val updatedK1 = repo.keys.value.first { it.id == k1.id }
        assertEquals(GeminiKeyHealthStatus.QUOTA_EXCEEDED, updatedK1.status)
        assertEquals(60L, updatedK1.providerRetryAfterSeconds)
        assertFalse(updatedK1.isRetryResetEstimated)
        assertTrue(updatedK1.isInCooldown(now))
        assertEquals(k2.id, repo.dashboard.value.currentActiveKeyId)

        // Turn 2 (10s later): Key 1 is STILL in cooldown -> skipped completely, goes straight to Key 2!
        now += 10_000L
        fakeClient.streamedKeys.clear()
        val turn2Events = orchestrator.streamReply(
            prompt = "Follow up question",
            config = AiRequestConfig(modelId = "gemini-2.5-flash")
        ).toList()
        assertEquals(1, turn2Events.filterIsInstance<AiStreamEvent.Completed>().size)
        assertEquals(listOf(key2Secret), fakeClient.streamedKeys)

        // Advance past 60s cooldown and refresh status -> Key 1 becomes eligible again!
        now += 65_000L
        val recovered = repo.refreshStatuses()
        assertEquals(1, recovered)
        assertTrue(repo.keys.value.first { it.id == k1.id }.isRetryEligible(now))
    }
}
