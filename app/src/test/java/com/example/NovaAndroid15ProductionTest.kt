package com.example

import com.example.core.errors.NovaErrorHandler
import com.example.core.errors.NovaErrorType
import com.example.core.state.OrbState
import com.example.services.ai.AiErrorKind
import com.example.services.ai.AiServiceException
import com.example.services.automation.CommandRouteOutcome
import com.example.services.automation.CommandRouter
import com.example.services.automation.NovaCommandCategory
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceActionValidator
import com.example.services.device.PermissionManager
import com.example.services.device.StructuredDeviceCommand
import com.example.services.voice.AudioFocusAction
import com.example.services.voice.AudioFocusEvent
import com.example.services.voice.NovaVoiceEngine
import com.example.services.voice.NovaVoicePreset
import com.example.services.voice.VoiceLoopState
import com.example.services.voice.VoiceLoopStateMachine
import com.example.services.voice.VoiceSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit test suite verifying all Android 15 production fixes:
 * - 7-state VoiceLoopStateMachine & Android 15 audio focus transitions (no red error on transient loss)
 * - Strict mic-off-before-TTS and reopen-only-after-TTS-completion guarantees
 * - VoiceSessionManager lifecycle & duplicate-session prevention
 * - Centralized NovaErrorHandler across all 13 production failure modes + secret sanitization
 * - 22-category CommandRouter allowlist across Hindi, Hinglish, and English + injection rejection
 * - Android 15 DND & Set Alarm validation + 9-permission setup ordering
 * - Preservation of existing TTS engine presets, prosody segmentation, and markdown stripping
 */
class NovaAndroid15ProductionTest {

    // -------------------------------------------------------------------------
    // PART 2: 7-State Voice Loop & Audio Focus Interruption Fix
    // -------------------------------------------------------------------------

    @Test
    fun voiceLoopStateMachine_enforcesExactNormalCycle_andMicOffBeforeTts() {
        val sm = VoiceLoopStateMachine()
        assertEquals(VoiceLoopState.IDLE, sm.state)

        // IDLE -> LISTENING
        sm.startListening(continuousMode = true)
        assertEquals(VoiceLoopState.LISTENING, sm.state)
        assertTrue(sm.isMicrophoneActive)
        assertFalse(sm.isTtsActive)

        // LISTENING -> PROCESSING
        sm.onSpeechCaptured()
        assertEquals(VoiceLoopState.PROCESSING, sm.state)
        assertFalse(sm.isMicrophoneActive)

        // PROCESSING -> SPEAKING (mic guaranteed OFF before TTS starts)
        sm.onStartSpeaking()
        assertEquals(VoiceLoopState.SPEAKING, sm.state)
        assertFalse(sm.isMicrophoneActive)
        assertTrue(sm.isTtsActive)

        // SPEAKING -> RESUMING (mic still OFF until delayed resume fires)
        val postTts = sm.onTtsCompleted(shouldAutoResume = true, audioPlayed = true)
        assertEquals(VoiceLoopState.RESUMING, postTts.newState)
        assertEquals(AudioFocusAction.SCHEDULE_RESUME_LISTENING, postTts.action)
        assertFalse(sm.isTtsActive)
        assertFalse(sm.isMicrophoneActive)
        assertTrue(postTts.resumeDelayMs > 0L)

        // RESUMING -> LISTENING
        sm.startListening(continuousMode = true)
        assertEquals(VoiceLoopState.LISTENING, sm.state)
        assertTrue(sm.isMicrophoneActive)
    }

    @Test
    fun audioFocus_transientLossAndGain_waitsGracefullyWithoutErrorBanner() {
        val sm = VoiceLoopStateMachine(maxRecoveryAttempts = 3)
        sm.startListening(continuousMode = true)

        // Notification or system prompt causes LOSS_TRANSIENT_CAN_DUCK -> never abort!
        val duck = sm.onAudioFocusEvent(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isScreenInForeground = true)
        assertEquals(VoiceLoopState.LISTENING, duck.newState)
        assertEquals(AudioFocusAction.DUCK_OR_CONTINUE, duck.action)

        // Incoming phone call or transient interruption -> WAITING_FOR_AUDIO_FOCUS (NOT ERROR!)
        val transientLoss = sm.onAudioFocusEvent(AudioFocusEvent.PHONE_CALL_STARTED, isScreenInForeground = true)
        assertEquals(VoiceLoopState.WAITING_FOR_AUDIO_FOCUS, transientLoss.newState)
        assertEquals(AudioFocusAction.PAUSE_AND_WAIT_FOR_FOCUS, transientLoss.action)
        assertFalse(sm.isMicrophoneActive)
        assertEquals(OrbState.IDLE, transientLoss.newState.toOrbState())

        // Focus restored -> RESUMING with bounded delay
        val gained = sm.onAudioFocusEvent(AudioFocusEvent.GAIN, isScreenInForeground = true)
        assertEquals(VoiceLoopState.RESUMING, gained.newState)
        assertEquals(AudioFocusAction.SCHEDULE_RESUME_LISTENING, gained.action)
        assertEquals(1, sm.recoveryAttemptCount)
    }

    @Test
    fun audioFocus_permanentLossAndBoundedRetries_neverLoopsInfinitely() {
        val sm = VoiceLoopStateMachine(maxRecoveryAttempts = 2)
        sm.startListening(continuousMode = true)

        // Permanent loss -> cleanly stops to IDLE (no fighting other media apps)
        val permanent = sm.onAudioFocusEvent(AudioFocusEvent.LOSS, isScreenInForeground = true)
        assertEquals(VoiceLoopState.IDLE, permanent.newState)
        assertEquals(AudioFocusAction.STOP_SESSION_CLEANLY, permanent.action)
        assertFalse(sm.isContinuousModeActive)

        // Verify bounded recovery cap prevents infinite retry loops
        sm.startListening(continuousMode = true)
        repeat(2) {
            sm.onAudioFocusEvent(AudioFocusEvent.LOSS_TRANSIENT, isScreenInForeground = true)
            val resumed = sm.onAudioFocusEvent(AudioFocusEvent.GAIN, isScreenInForeground = true)
            assertEquals(VoiceLoopState.RESUMING, resumed.newState)
            sm.startListening(continuousMode = true)
        }
        // 3rd transient loss + gain exceeds maxRecoveryAttempts = 2 -> stops cleanly to IDLE
        sm.onAudioFocusEvent(AudioFocusEvent.LOSS_TRANSIENT, isScreenInForeground = true)
        val capped = sm.onAudioFocusEvent(AudioFocusEvent.GAIN, isScreenInForeground = true)
        assertEquals(VoiceLoopState.IDLE, capped.newState)
        assertEquals(AudioFocusAction.STOP_SESSION_CLEANLY, capped.action)
    }

    @Test
    fun audioFocus_becomingNoisyAndWaitTimeout_handledSafely() {
        val sm = VoiceLoopStateMachine()
        sm.onStartSpeaking()

        val noisy = sm.onAudioFocusEvent(AudioFocusEvent.BECOMING_NOISY, isScreenInForeground = true)
        assertEquals(VoiceLoopState.IDLE, noisy.newState)
        assertEquals(AudioFocusAction.STOP_SPEAKING_CLEANLY, noisy.action)
        assertFalse(sm.isTtsActive)

        // Wait timeout transitions WAITING_FOR_AUDIO_FOCUS -> IDLE cleanly
        sm.startListening(continuousMode = true)
        sm.onAudioFocusEvent(AudioFocusEvent.LOSS_TRANSIENT, isScreenInForeground = true)
        assertEquals(VoiceLoopState.WAITING_FOR_AUDIO_FOCUS, sm.state)
        val timedOut = sm.onAudioFocusWaitTimedOut()
        assertEquals(VoiceLoopState.IDLE, timedOut.newState)
    }

    // -------------------------------------------------------------------------
    // PART 4: Lifecycle-Aware VoiceSessionManager
    // -------------------------------------------------------------------------

    @Test
    fun voiceSessionManager_preventsDuplicateTokensAndReleasesCleanly() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val manager = VoiceSessionManager(scope)
            manager.onScreenResumed()
            assertTrue(manager.isScreenInForeground)

            val token1 = manager.beginListening(continuousMode = true)
            assertEquals(VoiceLoopState.LISTENING, manager.loopState.value)
            assertTrue(manager.isCurrentToken(token1))

            val token2 = manager.beginListening(continuousMode = true)
            assertFalse(manager.isCurrentToken(token1))
            assertTrue(manager.isCurrentToken(token2))

            var hardwareStopped = false
            manager.onScreenBackgrounded(
                leavingApp = false,
                hasConversationContext = true,
                onStopHardware = { hardwareStopped = true }
            )
            assertTrue(hardwareStopped)
            assertFalse(manager.isScreenInForeground)
            assertEquals(VoiceLoopState.IDLE, manager.loopState.value)
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // PART 6 & 7: 22-Category Allowlisted CommandRouter
    // -------------------------------------------------------------------------

    @Test
    fun commandRouter_coversAll22AllowlistedCategories_andBlocksInjection() {
        assertEquals(22, NovaCommandCategory.entries.size)

        // Natural-language Hindi, Hinglish, and English routing checks
        val cases = listOf(
            "YouTube kholo" to NovaCommandCategory.APP_LAUNCH,
            "Instagram par Rahul Sharma ko search karo" to NovaCommandCategory.APP_SEARCH,
            "YouTube par Arijit Singh songs search karo" to NovaCommandCategory.YOUTUBE_SEARCH,
            "First video chalao" to NovaCommandCategory.YOUTUBE_PLAY,
            "Click Subscribe" to NovaCommandCategory.CLICK_TEXT,
            "Click resource id com.google.android.youtube:id/like_button" to NovaCommandCategory.CLICK_RESOURCE_ID,
            "Type Hello Rahul" to NovaCommandCategory.TYPE_TEXT,
            "Scroll up" to NovaCommandCategory.SCROLL_UP,
            "Neeche scroll karo" to NovaCommandCategory.SCROLL_DOWN,
            "Go back" to NovaCommandCategory.GO_BACK,
            "Home screen" to NovaCommandCategory.GO_HOME,
            "Recent apps kholo" to NovaCommandCategory.OPEN_RECENTS,
            "मेरी स्क्रीन पर क्या है?" to NovaCommandCategory.READ_SCREEN,
            "इस image में क्या लिखा है?" to NovaCommandCategory.SCREEN_ANALYSIS,
            "इस screen पर कौन सा button है?" to NovaCommandCategory.SCREEN_ANALYSIS,
            "Flashlight on karo" to NovaCommandCategory.FLASHLIGHT,
            "Brightness 70%" to NovaCommandCategory.BRIGHTNESS,
            "Volume badha do" to NovaCommandCategory.VOLUME,
            "Wi-Fi settings kholo" to NovaCommandCategory.WIFI_SETTINGS,
            "Bluetooth band karo" to NovaCommandCategory.BLUETOOTH_SETTINGS,
            "Do Not Disturb on karo" to NovaCommandCategory.DO_NOT_DISTURB,
            "Subah 6:30 baje alarm lagao" to NovaCommandCategory.SET_ALARM,
            "Call Mom" to NovaCommandCategory.MAKE_CALL
        )

        cases.forEach { (utterance, expectedCategory) ->
            val outcome = CommandRouter.route(utterance)
            assertTrue("Expected Routed for '$utterance' but got $outcome", outcome is CommandRouteOutcome.Routed)
            val routed = (outcome as CommandRouteOutcome.Routed).command
            assertEquals("Category mismatch for '$utterance'", expectedCategory, routed.category)
        }

        // Verify structured validation accepts every single one of the 22 categories
        NovaCommandCategory.entries.forEach { cat ->
            val validated = CommandRouter.validateStructured(cat.wireId, "test command")
            assertTrue("Expected Valid for ${cat.wireId}", validated is CommandRouteOutcome.Routed)
        }

        // Security: reject unknown categories and shell/root injections
        assertTrue(CommandRouter.validateStructured("exec_shell", "ls") is CommandRouteOutcome.Rejected)
        assertTrue(CommandRouter.route("run rm -rf /") is CommandRouteOutcome.Rejected)
        assertTrue(CommandRouter.route("sudo su && wipe data") is CommandRouteOutcome.Rejected)
        assertTrue(CommandRouter.route("Tell me a joke about space") is CommandRouteOutcome.ConversationalFallback)
    }

    @Test
    fun android15Validator_validatesDoNotDisturbAlarmAndNineCorePermissions() {
        val validator = DeviceActionValidator()

        val dndValid = validator.validate(
            StructuredDeviceCommand("Turn on DND", DeviceActionType.SET_DO_NOT_DISTURB, target = "on")
        )
        assertTrue(dndValid is DeviceActionValidator.ValidationOutcome.Valid)

        val alarmValid = validator.validate(
            StructuredDeviceCommand("Set alarm 6:30", DeviceActionType.SET_ALARM, target = "Morning", value = 6, secondaryText = "30")
        )
        assertTrue(alarmValid is DeviceActionValidator.ValidationOutcome.Valid)

        val alarmInvalid = validator.validate(
            StructuredDeviceCommand("Set alarm 29:99", DeviceActionType.SET_ALARM, target = "Bad", value = 29, secondaryText = "99")
        )
        assertTrue(alarmInvalid is DeviceActionValidator.ValidationOutcome.Rejected)

        // All 9 core setup permissions must be present in exact setup checklist
        assertEquals(9, PermissionManager.CORE_SETUP_PERMISSION_IDS.size)
        assertTrue(PermissionManager.KEY_MICROPHONE in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_ACCESSIBILITY in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_SCREEN_VISION in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_OVERLAY in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_NOTIFICATION_LISTENER in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_WRITE_SETTINGS in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_BATTERY_OPTIMIZATION in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_NOTIFICATIONS in PermissionManager.CORE_SETUP_PERMISSION_IDS)
        assertTrue(PermissionManager.KEY_DND_POLICY in PermissionManager.CORE_SETUP_PERMISSION_IDS)
    }

    // -------------------------------------------------------------------------
    // PART 13: Centralized Error Handler & Secret Redaction
    // -------------------------------------------------------------------------

    @Test
    fun errorHandler_coversAll13FailureModes_andRedactsSecretsAndStackTraces() {
        assertEquals(13, NovaErrorType.entries.size)
        NovaErrorType.entries.forEach { type ->
            val mapped = NovaErrorHandler.fromType(type)
            assertTrue("Empty message for $type", mapped.userMessage.isNotBlank())
        }

        // Transient audio focus loss must NOT trigger a permanent error banner
        val audioLoss = NovaErrorHandler.fromType(NovaErrorType.AUDIO_FOCUS_LOSS)
        assertTrue(audioLoss.isTransientStatusOnly)

        // Secret redaction & raw Java exception hiding
        val leakedKey = NovaErrorHandler.sanitizeMessage("Error with key AIzaSyB1234567890abcdefghijk123456", "Fallback")
        assertFalse(leakedKey.contains("AIzaSyB"))
        assertTrue(leakedKey.contains("[redacted]"))

        val javaEx = NovaErrorHandler.sanitizeMessage("java.lang.IllegalStateException: crash", "Safe fallback")
        assertEquals("Safe fallback", javaEx)

        val timeoutErr = NovaErrorHandler.fromThrowable(AiServiceException(AiErrorKind.TIMEOUT, "timeout"))
        assertEquals(NovaErrorType.API_TIMEOUT, timeoutErr.type)
    }

    // -------------------------------------------------------------------------
    // CRITICAL RULE: Existing TTS Engine, Presets & Prosody Preserved Intact
    // -------------------------------------------------------------------------

    @Test
    fun existingTtsEngineHelpersAndVoicePresets_remain100PercentIntact() {
        assertNotNull(NovaVoicePreset.fromId(NovaVoicePreset.NOVA_SWEET.id))
        assertTrue(NovaVoicePreset.entries.size >= 4)

        val cleaned = NovaVoiceEngine.stripMarkdownForSpeech("**Hello** Nova! 🚀 `code`")
        assertEquals("Hello Nova! code", cleaned)
        assertTrue(NovaVoiceEngine.containsDevanagari("मेरी स्क्रीन पर क्या है?"))

        val segments = NovaVoiceEngine.splitProsodicSegments("Hello there. How can I help you today?")
        assertEquals(2, segments.size)
        assertNull(NovaVoicePreset.fromId("non_existent_voice_id"))
    }
}
