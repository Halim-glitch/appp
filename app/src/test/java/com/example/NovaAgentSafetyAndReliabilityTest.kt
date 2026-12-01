package com.example

import com.example.services.ai.AiErrorKind
import com.example.services.ai.AiRequestConfig
import com.example.services.ai.AiServiceException
import com.example.services.ai.AiStreamEvent
import com.example.services.ai.AiToolExecutionOutput
import com.example.services.ai.AiToolExecutor
import com.example.services.ai.DirectGeminiApiClient
import com.example.services.ai.DirectGeminiApiException
import com.example.services.ai.DirectKeyProbeOutcome
import com.example.services.ai.GeminiKeyHealthStatus
import com.example.services.ai.KeyVaultPersistence
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.ai.NovaDeviceTools
import com.example.services.ai.QuotaHealthState
import com.example.services.ai.UserApiKeySecureVault
import com.example.services.ai.UserGeminiKeyRepository
import com.example.services.ai.UserKeyGeminiService
import com.example.services.ai.VaultCipher
import com.example.services.device.AccessibilityMatchSelector
import com.example.services.device.ActionIdempotencyGuard
import com.example.services.device.ClickSelectionOutcome
import com.example.services.device.ClickableUiCandidate
import com.example.services.device.ContactMatch
import com.example.services.device.ContactResolutionOutcome
import com.example.services.device.ContactsLookupHelper
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceActionValidator
import com.example.services.device.MediaGalleryHelper
import com.example.services.device.ScreenCaptureOutcome
import com.example.services.device.ScreenCaptureSessionGuard
import com.example.services.device.ScreenPrivacyGuard
import com.example.services.device.SensitiveActionClassifier
import com.example.services.device.StructuredDeviceCommand
import com.example.services.device.ToolExecutionStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class NovaAgentSafetyAndReliabilityTest {

    // 1. Tool argument validation & validator allowlist / lock-bypass blocking
    @Test
    fun validatorAllowsOverlaySettingsAndBlocksLockscreenBypassOrShellInjection() {
        val validator = DeviceActionValidator()

        val overlayRes = validator.validate(
            StructuredDeviceCommand(
                rawCommand = "open_settings(overlay)",
                action = DeviceActionType.OPEN_SETTINGS,
                target = "overlay"
            )
        )
        assertTrue("overlay must be an allowed settings target", overlayRes is DeviceActionValidator.ValidationOutcome.Valid)

        val badBrightness = validator.validate(
            StructuredDeviceCommand(
                rawCommand = "set_brightness(140%)",
                action = DeviceActionType.SET_BRIGHTNESS,
                value = 140
            )
        )
        assertTrue(badBrightness is DeviceActionValidator.ValidationOutcome.Rejected)

        val bypassPin = validator.validate(
            StructuredDeviceCommand(
                rawCommand = "bypass pin lock screen now",
                action = DeviceActionType.WAKE_SCREEN
            )
        )
        assertTrue("Lockscreen bypass commands must be rejected", bypassPin is DeviceActionValidator.ValidationOutcome.Rejected)

        // Gallery URI confinement: only content:// URIs allowed
        assertTrue(MediaGalleryHelper.isSafeContentUri("content://media/external/images/media/42"))
        assertFalse(MediaGalleryHelper.isSafeContentUri("file:///sdcard/DCIM/secret.jpg"))
        assertFalse(MediaGalleryHelper.isSafeContentUri("content://media/../../etc/passwd"))
        assertFalse(MediaGalleryHelper.isSafeContentUri(""))
    }

    // 2. Contact resolution & 3. Ambiguous contact handling
    @Test
    fun contactResolutionHandlesUniqueMatchesAmbiguousDuplicatesAndShortQueries() {
        val tooShort = ContactsLookupHelper.resolveFromCandidates("R", emptyList())
        assertTrue(tooShort is ContactResolutionOutcome.InvalidQuery)

        val notFound = ContactsLookupHelper.resolveFromCandidates("Zara", emptyList())
        assertTrue(notFound is ContactResolutionOutcome.NotFound)

        val uniqueExact = ContactsLookupHelper.resolveFromCandidates(
            query = "Rahul",
            candidates = listOf(
                ContactMatch("Rahul", "+91 9876543210", "+919876543210"),
                ContactMatch("Rahul Sharma", "+91 9123456789", "+919123456789")
            )
        )
        assertTrue("Single exact name match should resolve uniquely", uniqueExact is ContactResolutionOutcome.Unique)
        assertEquals("+919876543210", (uniqueExact as ContactResolutionOutcome.Unique).contact.normalizedDigits)

        val ambiguous = ContactsLookupHelper.resolveFromCandidates(
            query = "Rahul",
            candidates = listOf(
                ContactMatch("Rahul Verma", "+91 9876543210", "+919876543210"),
                ContactMatch("Rahul Sharma", "+91 9123456789", "+919123456789")
            )
        )
        assertTrue("Multiple matching contacts must return Ambiguous", ambiguous is ContactResolutionOutcome.Ambiguous)
        assertEquals(2, (ambiguous as ContactResolutionOutcome.Ambiguous).matches.size)
        assertTrue(ambiguous.message.contains("Rahul Verma"))
        assertTrue(ambiguous.message.contains("Rahul Sharma"))
    }

    // 4. WhatsApp & 5. Phone Call & 7. YouTube & 8. Photo Share safe schema & confirmation policy
    @Test
    fun sensitiveToolsEnforceSafeDefaultsAndExplicitConfirmationDirectives() {
        assertEquals(33, NovaDeviceTools.ALL_TOOL_NAMES.size)
        assertTrue(NovaDeviceTools.ALL_TOOL_NAMES.contains(NovaDeviceTools.TOOL_AUTOMATE_INSTAGRAM))
        assertTrue(NovaDeviceTools.ALL_TOOL_NAMES.contains(NovaDeviceTools.TOOL_UI_AUTOMATION_ACTION))
        assertEquals(1, NovaDeviceTools.firebaseAiTools().size)
        assertTrue(NovaDeviceTools.ALL_TOOL_NAMES.containsAll(NovaDeviceTools.SENSITIVE_SIDE_EFFECT_TOOLS))
        assertTrue(NovaDeviceTools.DEVICE_TOOLS_SYSTEM_DIRECTIVE.contains("EXPLICIT CONFIRMATION REQUIRED"))
        assertTrue(NovaDeviceTools.DEVICE_TOOLS_SYSTEM_DIRECTIVE.contains("auto_send=true"))
        assertTrue(NovaDeviceTools.DEVICE_TOOLS_SYSTEM_DIRECTIVE.contains("subscribe_confirmed=true"))
        assertTrue(NovaDeviceTools.DEVICE_TOOLS_SYSTEM_DIRECTIVE.contains("LOCK SCREEN LIMITATIONS"))
        assertTrue(ToolExecutionStatus.ALL_VALID_STATUSES.containsAll(
            setOf(
                "executed", "confirmation_required", "permission_required",
                "unsupported", "unavailable", "invalid_argument",
                "not_found", "ambiguous_target", "failed", "cancelled"
            )
        ))
    }

    // 6. Accessibility click matching (exact > partial, foreground scoping, ambiguous rejection, sensitive gating)
    @Test
    fun accessibilityClickSelectorEnforcesExactForegroundNonAmbiguousAndSensitiveSafety() {
        val candidates = listOf(
            ClickableUiCandidate("bg_node", "Reels", "", "tab_reels", "", "com.other.app", true, false),
            ClickableUiCandidate("fg_exact", "Reels", "", "reels_tab", "", "com.instagram.android", true, false),
            ClickableUiCandidate("fg_partial", "Watch Reels Now", "", "promo", "", "com.instagram.android", true, false),
            ClickableUiCandidate("fg_dup_1", "Play AI News Part 1", "", "v1", "", "com.google.android.youtube", true, false),
            ClickableUiCandidate("fg_dup_2", "Play AI News Part 2", "", "v2", "", "com.google.android.youtube", true, false),
            ClickableUiCandidate("fg_send", "Send", "Send", "send_btn", "", "com.whatsapp", true, false),
            ClickableUiCandidate("fg_pay", "Pay Now", "", "pay_btn", "", "com.shop.app", true, false),
            ClickableUiCandidate("fg_allow", "Allow", "", "perm_allow", "", "com.android.permissioncontroller", true, false),
            ClickableUiCandidate("fg_pw", "Secret123", "", "pw_box", "", "com.app", true, true)
        )

        // Exact match in foreground app wins over background window and partial match
        val exactPick = AccessibilityMatchSelector.selectTarget(
            query = "Reels",
            candidates = candidates,
            foregroundPackage = "com.instagram.android"
        )
        assertTrue(exactPick is ClickSelectionOutcome.Selected)
        assertEquals("fg_exact", (exactPick as ClickSelectionOutcome.Selected).candidate.payload)
        assertEquals("exact", exactPick.matchType)

        // Password nodes are never selectable
        val pwPick = AccessibilityMatchSelector.selectTarget(
            query = "Secret123",
            candidates = candidates,
            foregroundPackage = "com.app"
        )
        assertTrue(pwPick is ClickSelectionOutcome.NotFound)

        // Multiple partial matches without occurrence_index must be rejected as Ambiguous
        val ambiguousPick = AccessibilityMatchSelector.selectTarget(
            query = "AI News",
            candidates = candidates,
            foregroundPackage = "com.google.android.youtube"
        )
        assertTrue(ambiguousPick is ClickSelectionOutcome.Ambiguous)
        assertEquals(2, (ambiguousPick as ClickSelectionOutcome.Ambiguous).candidates.size)

        // Explicit 0-based occurrenceIndex resolves ambiguous duplicates cleanly
        val disambiguated = AccessibilityMatchSelector.selectTarget(
            query = "AI News",
            candidates = candidates,
            foregroundPackage = "com.google.android.youtube",
            explicitOccurrenceIndex = 1
        )
        assertTrue(disambiguated is ClickSelectionOutcome.Selected)
        assertEquals("fg_dup_2", (disambiguated as ClickSelectionOutcome.Selected).candidate.payload)

        // Blank query is rejected cleanly
        val blankPick = AccessibilityMatchSelector.selectTarget(
            query = "   ",
            candidates = candidates,
            foregroundPackage = "com.google.android.youtube"
        )
        assertTrue(blankPick is ClickSelectionOutcome.NotFound)

        // Sensitive buttons (Send, Pay Now) require explicit confirmation
        val sendBlocked = AccessibilityMatchSelector.selectTarget(
            query = "Send",
            candidates = candidates,
            foregroundPackage = "com.whatsapp",
            allowSensitiveConfirmed = false
        )
        assertTrue(sendBlocked is ClickSelectionOutcome.ConfirmationRequired)

        val sendConfirmed = AccessibilityMatchSelector.selectTarget(
            query = "Send",
            candidates = candidates,
            foregroundPackage = "com.whatsapp",
            allowSensitiveConfirmed = true
        )
        assertTrue(sendConfirmed is ClickSelectionOutcome.Selected)

        val payBlocked = AccessibilityMatchSelector.selectTarget(
            query = "Pay Now",
            candidates = candidates,
            foregroundPackage = "com.shop.app",
            allowSensitiveConfirmed = false
        )
        assertTrue(payBlocked is ClickSelectionOutcome.ConfirmationRequired)
        assertEquals("payment_or_purchase", (payBlocked as ClickSelectionOutcome.ConfirmationRequired).category)

        // System permission grant buttons are HARD-BLOCKED even if confirmed=true
        val allowHardBlocked = AccessibilityMatchSelector.selectTarget(
            query = "Allow",
            candidates = candidates,
            foregroundPackage = "com.android.permissioncontroller",
            allowSensitiveConfirmed = true
        )
        assertTrue(allowHardBlocked is ClickSelectionOutcome.HardBlocked)
        assertTrue(SensitiveActionClassifier.inspectClickTarget("Subscribe").isSensitive)
        assertTrue(SensitiveActionClassifier.inspectClickTarget("Delete Account").isSensitive)
        assertTrue(SensitiveActionClassifier.inspectClickTarget("Sign out").isSensitive)
    }

    // 7. Screen capture lifecycle, rate limiting & 9. Interruption / revocation
    @Test
    fun screenCaptureSessionGuardEnforcesLifecycleRateLimitAndInterruption() {
        var fakeNow = 10_000L
        val guard = ScreenCaptureSessionGuard(minIntervalMs = 1_200L, clockMs = { fakeNow })

        // Before authorization -> Inactive
        assertFalse(guard.isSessionActive())
        assertTrue(guard.checkCanCapture() is ScreenCaptureOutcome.Inactive)

        // Start session -> allowed
        guard.markStarted()
        assertTrue(guard.isSessionActive())
        assertEquals(null, guard.checkCanCapture())

        // Record capture -> immediate second capture is rate-limited
        guard.recordCaptureCompleted()
        fakeNow += 300L
        val limited = guard.checkCanCapture()
        assertTrue(limited is ScreenCaptureOutcome.RateLimited)
        assertEquals(900L, (limited as ScreenCaptureOutcome.RateLimited).retryAfterMs)

        // After cooldown elapses -> allowed again
        fakeNow += 1_000L
        assertEquals(null, guard.checkCanCapture())

        // Revocation / interruption -> Interrupted
        guard.markStopped("Screen capture permission was revoked.")
        assertFalse(guard.isSessionActive())
        val interrupted = guard.checkCanCapture()
        assertTrue(interrupted is ScreenCaptureOutcome.Interrupted)
    }

    // Privacy guard: sensitive package detection & OTP / payment card / CVV redaction
    @Test
    fun screenPrivacyGuardDetectsBankingAppsAndRedactsOtpsAndPaymentCards() {
        assertTrue(ScreenPrivacyGuard.isSensitivePackage("com.google.android.apps.nbu.paisa.user"))
        assertTrue(ScreenPrivacyGuard.isSensitivePackage("com.phonepe.app"))
        assertTrue(ScreenPrivacyGuard.isSensitivePackage("com.sbi.lotusintouch.bank"))
        assertFalse(ScreenPrivacyGuard.isSensitivePackage("com.google.android.youtube"))

        val redactedOtp = ScreenPrivacyGuard.redactSensitiveText("Your OTP is 482910 for login")
        assertFalse(redactedOtp.contains("482910"))
        assertTrue(redactedOtp.contains("[OTP_REDACTED]"))

        val redactedCvv = ScreenPrivacyGuard.redactSensitiveText("Enter CVV: 742 to pay")
        assertFalse(redactedCvv.contains("742"))
        assertTrue(redactedCvv.contains("[CVV_REDACTED]"))

        // Luhn-valid test card number (4111 1111 1111 1111)
        val redactedCard = ScreenPrivacyGuard.redactSensitiveText("Card 4111 1111 1111 1111 expires 12/29")
        assertFalse(redactedCard.contains("4111"))
        assertTrue(redactedCard.contains("[CARD_REDACTED]"))

        // Ordinary text without sensitive markers stays intact
        val ordinary = "Meeting at 2026 room 405 with Rahul"
        assertEquals(ordinary, ScreenPrivacyGuard.redactSensitiveText(ordinary))
    }

    // 13. Duplicate action prevention (Idempotency guard)
    @Test
    fun actionIdempotencyGuardBlocksDuplicateSideEffectsWithinWindow() {
        var fakeClock = 50_000L
        val guard = ActionIdempotencyGuard(windowMs = 45_000L, clockMs = { fakeClock })
        val key = ActionIdempotencyGuard.keyFor("automate_whatsapp_message", "+919876543210", "Hello Rahul")

        assertFalse(guard.isDuplicate(key))
        guard.recordExecution(key)

        // Immediate retry after timeout must be blocked
        fakeClock += 5_000L
        assertTrue(guard.isDuplicate(key))

        // Different message to same recipient is NOT blocked
        val otherKey = ActionIdempotencyGuard.keyFor("automate_whatsapp_message", "+919876543210", "Different text")
        assertFalse(guard.isDuplicate(otherKey))

        // After 45s window expires, same action can be authorized again
        fakeClock += 45_000L
        assertFalse(guard.isDuplicate(key))
    }

    // 10, 11, 12. Gemini tool calling, network failure, API key failover & no duplicate side effects on failover
    @Test
    fun apiKeyFailoverRotatesOnQuotaErrorHandlesNetworkFailureAndNeverRepeatsSensitiveTools() = runBlocking {
        val memPersistence = InMemoryVaultPersistence()
        val fakeCipher = object : VaultCipher {
            override fun encrypt(plaintext: String): String = "enc:$plaintext"
            override fun decrypt(encodedCiphertext: String): String = encodedCiphertext.removePrefix("enc:")
        }
        val vault = InMemoryTestVault(persistence = memPersistence, cipher = fakeCipher)

        val callCounter = AtomicInteger(0)
        val fakeClient = object : DirectGeminiApiClient {
            override suspend fun testApiKey(rawApiKey: String, modelId: String, timeoutMs: Long): DirectKeyProbeOutcome {
                return DirectKeyProbeOutcome(
                    status = GeminiKeyHealthStatus.WORKING,
                    quotaStatus = QuotaHealthState.AVAILABLE,
                    modelUsed = modelId,
                    latencyMs = 45L,
                    httpStatusCode = 200,
                    responsePreview = "OK"
                )
            }

            override fun streamGenerateContent(
                rawApiKey: String,
                modelId: String,
                prompt: String,
                config: AiRequestConfig,
                toolExecutor: AiToolExecutor?
            ): Flow<AiStreamEvent> = flow {
                callCounter.incrementAndGet()
                when {
                    prompt == "network_fail" -> throw DirectGeminiApiException(
                        healthStatus = GeminiKeyHealthStatus.NETWORK_ERROR,
                        quotaStatus = QuotaHealthState.UNKNOWN,
                        message = "Network unreachable while contacting endpoint with $rawApiKey"
                    )
                    prompt == "sensitive_mid_drop" -> {
                        // Tool runs once, then stream fails — service MUST NOT rotate/retry and run tool twice
                        toolExecutor?.executeTool(NovaDeviceTools.TOOL_AUTOMATE_WHATSAPP, mapOf("recipient" to "Rahul"))
                        throw DirectGeminiApiException(
                            healthStatus = GeminiKeyHealthStatus.ERROR,
                            quotaStatus = QuotaHealthState.UNKNOWN,
                            httpStatusCode = 503,
                            message = "Transient upstream drop after tool call"
                        )
                    }
                    rawApiKey.contains("KEY_ONE") -> throw DirectGeminiApiException(
                        healthStatus = GeminiKeyHealthStatus.QUOTA_EXCEEDED,
                        quotaStatus = QuotaHealthState.RATE_LIMITED,
                        httpStatusCode = 429,
                        message = "429 quota exceeded"
                    )
                    else -> {
                        emit(AiStreamEvent.Chunk("Failover succeeded", "Failover succeeded"))
                        emit(AiStreamEvent.Completed("Failover succeeded", modelId, "Gemini API"))
                    }
                }
            }
        }

        val repo = UserGeminiKeyRepository(vault = vault, apiClient = fakeClient)
        repo.addKey(label = "Primary", rawApiKey = "AIzaSyKEY_ONE_TEST_1234567890", setAsPreferred = true)
        repo.addKey(label = "Backup", rawApiKey = "AIzaSyKEY_TWO_TEST_1234567890", setAsPreferred = false)

        val sensitiveToolRuns = AtomicInteger(0)
        val countingToolExecutor = AiToolExecutor { name, _ ->
            sensitiveToolRuns.incrementAndGet()
            AiToolExecutionOutput(name, true, ToolExecutionStatus.EXECUTED, "Ran once")
        }

        val service = UserKeyGeminiService(
            keyRepository = repo,
            apiClient = fakeClient,
            toolExecutor = countingToolExecutor
        )

        // 12. Failover from Key 1 (429) to Key 2 (200)
        var completedText = ""
        service.streamResponse("Hello", AiRequestConfig(modelId = "gemini-2.5-flash")).collect { ev ->
            if (ev is AiStreamEvent.Completed) completedText = ev.fullText
        }
        assertEquals("Failover succeeded", completedText)

        // 11. Network failure surfaces NETWORK_DISCONNECTED and redacts API key
        var caughtNetworkErr: AiServiceException? = null
        try {
            service.streamResponse("network_fail", AiRequestConfig(modelId = "gemini-2.5-flash")).collect {}
        } catch (e: AiServiceException) {
            caughtNetworkErr = e
        }
        assertEquals(AiErrorKind.NETWORK_DISCONNECTED, caughtNetworkErr?.kind)
        assertFalse(
            "Raw API key must never leak in error messages",
            caughtNetworkErr?.message?.contains("AIzaSy") == true
        )

        // 13. Mid-stream failure AFTER a sensitive tool ran must NOT retry or double-execute tool
        sensitiveToolRuns.set(0)
        var caughtDrop: AiServiceException? = null
        try {
            service.streamResponse("sensitive_mid_drop", AiRequestConfig(modelId = "gemini-2.5-flash")).collect {}
        } catch (e: AiServiceException) {
            caughtDrop = e
        }
        assertTrue(caughtDrop != null)
        assertEquals(
            "Sensitive side-effecting tool must execute at most once when stream drops",
            1,
            sensitiveToolRuns.get()
        )
    }

    // 14. Auto-attach Screen Vision only on screen-context prompts (never on ordinary chat)
    @Test
    fun screenVisionAutoAttachOnlyTriggersForScreenContextQueries() {
        val orchestrator = NovaAiOrchestrator()
        assertTrue(orchestrator.shouldAutoAttachScreenVision("Screen par kya likha hai, batao."))
        assertTrue(orchestrator.shouldAutoAttachScreenVision("Look at my screen and explain this"))
        assertTrue(orchestrator.shouldAutoAttachScreenVision("Reply to this WhatsApp chat"))
        assertFalse(orchestrator.shouldAutoAttachScreenVision("What is the capital of Japan?"))
        assertFalse(orchestrator.shouldAutoAttachScreenVision("Brightness 50 percent kar do"))
    }

    // 15. Prevent duplicate speech & coordinate foreground/background mic ownership
    @Test
    fun speechDeduplicationAndMicOwnershipPreventDuplicateSpeechAndMicRaces() {
        var nowMs = 100_000L
        val dedupe = com.example.services.voice.SpeechDeduplicationGuard(
            windowMs = 4_500L,
            clockMs = { nowMs }
        )

        assertTrue(dedupe.shouldAllowAndRecord("Flashlight turned on."))
        // Identical utterance within 4.5s is suppressed
        nowMs += 1_200L
        assertFalse(dedupe.shouldAllowAndRecord("Flashlight turned on!"))
        // Explicit user replay overrides dedupe
        assertTrue(dedupe.shouldAllowAndRecord("Flashlight turned on.", forceAllow = true))
        // Different utterance is allowed immediately
        assertTrue(dedupe.shouldAllowAndRecord("Battery is at 82 percent."))
        // After dedupe window expires, same utterance is allowed again
        nowMs += 5_000L
        assertTrue(dedupe.shouldAllowAndRecord("Battery is at 82 percent."))

        // Foreground voice claims mic and blocks background service from stealing it
        com.example.services.voice.VoiceSessionCoordinator.claimForegroundVoice()
        assertFalse(com.example.services.voice.VoiceSessionCoordinator.canBackgroundServiceUseMic())
        assertFalse(com.example.services.voice.VoiceSessionCoordinator.claimBackgroundServiceIfAllowed())
        com.example.services.voice.VoiceSessionCoordinator.releaseForegroundVoice()
        assertTrue(com.example.services.voice.VoiceSessionCoordinator.canBackgroundServiceUseMic())
        assertTrue(com.example.services.voice.VoiceSessionCoordinator.claimBackgroundServiceIfAllowed())
        com.example.services.voice.VoiceSessionCoordinator.releaseBackgroundService()
    }

    // 16. Adaptive battery-aware backoff & automatic return to Assistant Voice screen
    @Test
    fun voiceBackoffScalesForBatteryAndAssistantReturnTracksVoiceSession() {
        val postSpeak = com.example.services.voice.VoiceLoopBackoffPolicy.foregroundPostSpeakDelayMs(audioPlayed = true)
        assertTrue("Post-speak resume should be snappy (<400ms)", postSpeak in 150L..399L)

        val silence0 = com.example.services.voice.VoiceLoopBackoffPolicy.foregroundSilenceRetryDelayMs(0)
        val silence4 = com.example.services.voice.VoiceLoopBackoffPolicy.foregroundSilenceRetryDelayMs(4)
        assertTrue("Silence retries should back off gently", silence4 > silence0)

        val bgActive = com.example.services.voice.VoiceLoopBackoffPolicy.backgroundRestartDelayMs(
            consecutiveIdleOrErrorCycles = 0,
            isScreenInteractive = true,
            isPowerSaveMode = false
        )
        val bgScreenOffPowerSave = com.example.services.voice.VoiceLoopBackoffPolicy.backgroundRestartDelayMs(
            consecutiveIdleOrErrorCycles = 3,
            isScreenInteractive = false,
            isPowerSaveMode = true
        )
        assertTrue("Screen-off + Power Save should throttle background polling strongly", bgScreenOffPowerSave > bgActive * 8)

        // Assistant return coordinator tracks deep-link route and timed auto-return
        com.example.services.voice.AssistantReturnCoordinator.clearAutoReturnToVoice()
        com.example.services.voice.AssistantReturnCoordinator.requestRoute(com.example.ui.navigation.NovaRoutes.VOICE)
        assertEquals(
            com.example.ui.navigation.NovaRoutes.VOICE,
            com.example.services.voice.AssistantReturnCoordinator.consumePendingRoute()
        )
        assertEquals(null, com.example.services.voice.AssistantReturnCoordinator.consumePendingRoute())

        com.example.services.voice.AssistantReturnCoordinator.markVoiceSessionForAutoReturn(clockMs = 1_000L)
        assertTrue(com.example.services.voice.AssistantReturnCoordinator.shouldAutoReturnToVoice(nowMs = 60_000L))
        assertFalse(com.example.services.voice.AssistantReturnCoordinator.shouldAutoReturnToVoice(nowMs = 1_000_000L))
    }

    // 17. Smart automation: safe single-step commands run directly without unnecessary confirmations
    @Test
    fun smartAutomationExecutesSafeCommandsDirectlyAndRoutesMultiStepToAgent() {
        val parser = com.example.services.device.VoiceCommandParser(enableGeminiFallback = false)

        val brightness = parser.parseLocally("Hey Jarvis, set brightness to 70 percent", callsign = "Jarvis")
        assertTrue(brightness != null)
        assertFalse("Safe brightness change must not require confirmation", brightness!!.requiresConfirmation)
        assertTrue(parser.isSafeSingleStepFastPath("Hey Jarvis, set brightness to 70 percent", brightness))

        val mute = parser.parseLocally("Mute volume")
        assertTrue(mute != null)
        assertFalse("Safe mute volume must not require confirmation", mute!!.requiresConfirmation)
        assertTrue(parser.isSafeSingleStepFastPath("Mute volume", mute))

        val flashlight = parser.parseLocally("Hey Nova, turn on flashlight")
        assertTrue(flashlight != null)
        assertTrue(parser.isSafeSingleStepFastPath("Hey Nova, turn on flashlight", flashlight!!))

        // Multi-step command must NOT hijack Gemini's 31-tool agent via fast-path
        val multiStep = parser.parseLocally("Open YouTube and play latest AI news")
        if (multiStep != null) {
            assertFalse(
                "Multi-step YouTube play request must route to full AI agent, not single-step fast path",
                parser.isSafeSingleStepFastPath("Open YouTube and play latest AI news", multiStep)
            )
        }
    }

    // 18. Background voice service language sync (Hindi, Hinglish, English locale + speech profile)
    @Test
    fun localStudioSettingsSyncsHindiHinglishAndEnglishLocalesAndSpeechProfiles() {
        val hindiSettings = com.example.core.preferences.LocalStudioSettings(
            preferredLanguage = com.example.data.model.UserPreferences.LANG_HINDI
        )
        assertEquals(com.example.data.model.UserPreferences.LANG_HINDI, hindiSettings.resolvedPreferredLanguage)
        assertEquals("hi-IN", hindiSettings.speechRecognizerLocale)
        assertEquals(com.example.data.model.UserPreferences.LANG_HINDI, hindiSettings.toSpeechProfile().languagePreference)

        val hinglishSettings = com.example.core.preferences.LocalStudioSettings(
            preferredLanguage = com.example.data.model.UserPreferences.LANG_HINGLISH
        )
        assertEquals(com.example.data.model.UserPreferences.LANG_HINGLISH, hinglishSettings.resolvedPreferredLanguage)
        assertEquals("en-IN", hinglishSettings.speechRecognizerLocale)
        assertEquals(com.example.data.model.UserPreferences.LANG_HINGLISH, hinglishSettings.toSpeechProfile().languagePreference)

        val englishSettings = com.example.core.preferences.LocalStudioSettings(
            preferredLanguage = com.example.data.model.UserPreferences.LANG_ENGLISH
        )
        assertEquals(com.example.data.model.UserPreferences.LANG_ENGLISH, englishSettings.resolvedPreferredLanguage)
        assertEquals("en-US", englishSettings.speechRecognizerLocale)
        assertEquals(com.example.data.model.UserPreferences.LANG_ENGLISH, englishSettings.toSpeechProfile().languagePreference)

        // Short aliases and unknown values normalize deterministically
        assertEquals(
            com.example.data.model.UserPreferences.LANG_HINDI,
            com.example.core.preferences.LocalStudioSettings.normalizePreferredLanguage("hi")
        )
        assertEquals(
            "hi-IN",
            com.example.core.preferences.LocalStudioSettings.speechRecognizerLocaleFor("Hindi")
        )
        assertEquals(
            "en-US",
            com.example.core.preferences.LocalStudioSettings.speechRecognizerLocaleFor("unknown-lang")
        )
    }

    // 19. Global idempotency guard across click_text, input_text, navigation, device, and multi-step actions
    @Test
    fun globalIdempotencyGuardEnforcesPerActionWindowsForUiInputNavigationAndMultiStepTools() {
        var fakeClock = 200_000L
        val guard = ActionIdempotencyGuard(clockMs = { fakeClock })

        val clickKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_CLICK_TEXT, "com.instagram.android", "Reels", "")
        val inputKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_INPUT_TEXT, "com.google.android.youtube", "Search", "AI news", "true")
        val scrollKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_SCROLL_SCREEN, "com.instagram.android", "down")
        val ytPlayKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE, "autoplay_click", "AI news")
        val ytSubKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_AUTOMATE_YOUTUBE, "subscribe", "AI news")
        val brightnessKey = ActionIdempotencyGuard.keyFor(NovaDeviceTools.TOOL_SET_BRIGHTNESS, "75")

        guard.recordExecution(clickKey)
        guard.recordExecution(inputKey)
        guard.recordExecution(scrollKey)
        guard.recordExecution(ytPlayKey)
        guard.recordExecution(ytSubKey)
        guard.recordExecution(brightnessKey)

        // Immediate reconnect/retry at +1s: ALL side-effecting actions must be blocked
        fakeClock += 1_000L
        assertTrue(guard.isDuplicate(clickKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(inputKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(scrollKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS))
        assertTrue(guard.isDuplicate(ytPlayKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(ytSubKey, ActionIdempotencyGuard.SENSITIVE_WINDOW_MS))
        assertTrue(guard.isDuplicate(brightnessKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS))

        // At +3s: repeatable scroll is allowed again, while click/input/brightness/subscribe remain protected
        fakeClock += 2_000L
        assertFalse(guard.isDuplicate(scrollKey, ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS))
        assertTrue(guard.isDuplicate(clickKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(inputKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(brightnessKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(ytSubKey, ActionIdempotencyGuard.SENSITIVE_WINDOW_MS))

        // At +9s: UI/device actions expire cleanly, while sensitive 45s subscribe remains protected
        fakeClock += 6_000L
        assertFalse(guard.isDuplicate(clickKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertFalse(guard.isDuplicate(inputKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertFalse(guard.isDuplicate(ytPlayKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS))
        assertFalse(guard.isDuplicate(brightnessKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS))
        assertTrue(guard.isDuplicate(ytSubKey, ActionIdempotencyGuard.SENSITIVE_WINDOW_MS))

        // Canonical argument fingerprint is deterministic regardless of map insertion order
        val fp1 = ActionIdempotencyGuard.canonicalArgsFingerprint(mapOf("text" to "Hello", "submit" to true))
        val fp2 = ActionIdempotencyGuard.canonicalArgsFingerprint(mapOf("submit" to true, "text" to "  hello "))
        assertEquals(fp1, fp2)
    }

    private class InMemoryVaultPersistence : KeyVaultPersistence {
        private val store = LinkedHashMap<String, String>()
        override fun readString(key: String): String? = store[key]
        override fun writeString(key: String, value: String) {
            store[key] = value
        }
        override fun remove(key: String) {
            store.remove(key)
        }
    }

    private class InMemoryTestVault(
        persistence: KeyVaultPersistence,
        cipher: VaultCipher
    ) : UserApiKeySecureVault(persistence = persistence, cipher = cipher) {
        private var storedRecords: List<com.example.services.ai.ManagedUserGeminiKey> = emptyList()
        private var storedSettings: com.example.services.ai.LocalVaultSettings = com.example.services.ai.LocalVaultSettings()

        override fun saveRecords(records: List<com.example.services.ai.ManagedUserGeminiKey>) {
            storedRecords = records.toList()
        }

        override fun loadRecords(): List<com.example.services.ai.ManagedUserGeminiKey> = storedRecords

        override fun saveSettings(settings: com.example.services.ai.LocalVaultSettings) {
            storedSettings = settings
        }

        override fun loadSettings(): com.example.services.ai.LocalVaultSettings = storedSettings
    }
}
