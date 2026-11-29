package com.example

import com.example.services.ai.AiErrorKind
import com.example.services.ai.AiRequestConfig
import com.example.services.ai.AiServiceContract
import com.example.services.ai.AiServiceException
import com.example.services.ai.AiStreamEvent
import com.example.services.ai.ApiKeyPoolManager
import com.example.services.ai.KeySlotStatus
import com.example.services.ai.ManagedApiKeySlot
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.voice.NovaVoiceEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NovaPart2UnitTest {

    @Test
    fun apiKeyPool_rejectsRawApiKeysAndAcceptsSecretManagerRefs() {
        val manager = ApiKeyPoolManager(emptyList())

        // Must reject raw Google-style API keys
        val fakeRawKey = "AI" + "zaSyDemoFakeKeyValue1234567890abcdef"
        assertFalse(ApiKeyPoolManager.isSafeSecretReference(fakeRawKey))
        assertFalse(manager.addKeySlot("bad", "Raw Key", fakeRawKey))

        // Must accept valid Secret Manager resource references
        val validRef = "projects/nova-ai-prod/secrets/gemini-key-1/versions/latest"
        assertTrue(ApiKeyPoolManager.isSafeSecretReference(validRef))
        assertTrue(manager.addKeySlot("slot_1", "Primary", validRef))
        assertEquals(1, manager.slots.value.size)
    }

    @Test
    fun apiKeyPool_rotatesRoundRobinAndRespectsDisabledSlots() {
        val manager = ApiKeyPoolManager(
            listOf(
                ManagedApiKeySlot("k1", "Primary", "projects/p/secrets/s1/versions/latest"),
                ManagedApiKeySlot("k2", "Secondary", "projects/p/secrets/s2/versions/latest"),
                ManagedApiKeySlot("k3", "Tertiary", "projects/p/secrets/s3/versions/latest")
            )
        )

        manager.setKeyEnabled("k2", false)

        val first = manager.selectNextAvailableSlot(nowMs = 1000L)
        val second = manager.selectNextAvailableSlot(nowMs = 1000L)
        val third = manager.selectNextAvailableSlot(nowMs = 1000L)

        assertEquals("k1", first?.keyId)
        assertEquals("k3", second?.keyId)
        assertEquals("k1", third?.keyId)

        manager.removeKeySlot("k3")
        assertEquals(2, manager.slots.value.size)
    }

    @Test
    fun apiKeyPool_failsOverOnQuotaAndRecoversAfterCooldown() = runBlocking {
        val manager = ApiKeyPoolManager(
            listOf(
                ManagedApiKeySlot("k1", "Primary", "projects/p/secrets/s1/versions/latest"),
                ManagedApiKeySlot("k2", "Fallback", "projects/p/secrets/s2/versions/latest")
            )
        )

        var now = 10_000L
        val result = manager.executeWithFailover(
            nowProvider = { now },
            quotaCooldownMs = 5_000L
        ) { slot ->
            if (slot.keyId == "k1") {
                throw AiServiceException(AiErrorKind.QUOTA_EXCEEDED, "429 quota exceeded")
            }
            "served-by-${slot.keyId}"
        }

        assertEquals("served-by-k2", result)
        val k1AfterFail = manager.slots.value.first { it.keyId == "k1" }
        val k2AfterSuccess = manager.slots.value.first { it.keyId == "k2" }
        assertEquals(KeySlotStatus.QUOTA_EXCEEDED, k1AfterFail.status)
        assertEquals(1, k1AfterFail.errorCount)
        assertEquals(1, k2AfterSuccess.usageCount)

        // Disable k2 while k1 is still cooling down -> no slot available yet
        manager.setKeyEnabled("k2", false)
        assertNull(manager.selectNextAvailableSlot(nowMs = 12_000L))

        // Advance time past cooldown -> k1 automatically recovers to ACTIVE
        now = 16_000L
        val recovered = manager.selectNextAvailableSlot(nowMs = now)
        assertNotNull(recovered)
        assertEquals("k1", recovered?.keyId)
        assertEquals(KeySlotStatus.ACTIVE, manager.slots.value.first { it.keyId == "k1" }.status)
    }

    @Test
    fun voiceEngine_stripsMarkdownCleanlyForSpeech() {
        val markdown = """
            ## Morning Plan
            - Stay **focused** on *deep work*
            - Run `gradle test`
            ```kotlin
            println("hidden")
            ```
        """.trimIndent()

        val spoken = NovaVoiceEngine.stripMarkdownForSpeech(markdown)
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("```"))
        assertTrue(spoken.contains("Morning Plan"))
        assertTrue(spoken.contains("focused"))
        assertTrue(spoken.contains("code block omitted"))
    }

    @Test
    fun orchestrator_rejectsEmptyPromptAndRetriesTransientTimeout() = runBlocking {
        var attempts = 0
        val flakyService = object : AiServiceContract {
            override val providerId: String = "test_gemini"
            override val providerDisplayName: String = "Test Gemini"
            override val activeModelId: String = "gemini-3.8-flash"

            override fun streamResponse(prompt: String, config: AiRequestConfig): Flow<AiStreamEvent> = flow {
                attempts++
                if (attempts == 1) {
                    throw AiServiceException(AiErrorKind.TIMEOUT, "Simulated timeout")
                }
                emit(AiStreamEvent.Chunk("Hello ", "Hello "))
                emit(
                    AiStreamEvent.Completed(
                        fullText = "Hello Nova",
                        modelUsed = "gemini-3.8-flash",
                        providerName = providerDisplayName
                    )
                )
            }
        }

        val orchestrator = NovaAiOrchestrator(context = null, primaryService = flakyService)
        val testConfig = AiRequestConfig(modelId = "gemini-3.8-flash")

        // Empty prompt must fail cleanly with EMPTY_MESSAGE
        var caughtKind: AiErrorKind? = null
        try {
            orchestrator.streamReply("   ", testConfig).collect()
        } catch (e: AiServiceException) {
            caughtKind = e.kind
        }
        assertEquals(AiErrorKind.EMPTY_MESSAGE, caughtKind)

        // Transient timeout must automatically retry and succeed
        var completed = ""
        orchestrator.streamReply("Hi", testConfig, maxRetries = 1).collect { event ->
            if (event is AiStreamEvent.Completed) {
                completed = event.fullText
            }
        }
        assertEquals(2, attempts)
        assertEquals("Hello Nova", completed)
    }
}
