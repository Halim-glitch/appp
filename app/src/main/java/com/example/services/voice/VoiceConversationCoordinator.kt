package com.example.services.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Pure-Kotlin speech deduplication guard preventing identical responses from being spoken
 * twice in quick succession (e.g., overlapping stream completion, retry callbacks, or
 * foreground + background voice race conditions).
 */
class SpeechDeduplicationGuard(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var lastFingerprint: String? = null
    private var lastSpokenAtMs: Long = 0L

    @Synchronized
    fun shouldAllowAndRecord(text: String, forceAllow: Boolean = false): Boolean {
        val fingerprint = normalizeFingerprint(text)
        if (fingerprint.isEmpty()) return false
        val now = clockMs()
        if (!forceAllow &&
            fingerprint == lastFingerprint &&
            (now - lastSpokenAtMs) in 0L until windowMs
        ) {
            return false
        }
        lastFingerprint = fingerprint
        lastSpokenAtMs = now
        return true
    }

    @Synchronized
    fun clear() {
        lastFingerprint = null
        lastSpokenAtMs = 0L
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 4_500L

        fun normalizeFingerprint(text: String): String = text
            .lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(240)
    }
}

/**
 * Adaptive, battery-aware backoff policy for foreground continuous conversation
 * and background wake-word listening loops.
 */
object VoiceLoopBackoffPolicy {

    const val MAX_FOREGROUND_SILENCE_RETRIES = 6
    const val MAX_FOREGROUND_ERROR_RETRIES = 3

    /**
     * Delay after assistant finishes speaking before automatically re-arming foreground mic.
     * Kept crisp for natural turn-taking while letting speaker audio decay cleanly.
     */
    fun foregroundPostSpeakDelayMs(audioPlayed: Boolean): Long =
        if (audioPlayed) 280L else 360L

    /**
     * Gentle exponential backoff during foreground silence windows so brief thinking pauses
     * stay seamless while prolonged inactivity steps back to save battery.
     */
    fun foregroundSilenceRetryDelayMs(consecutiveSilenceCount: Int): Long = when (consecutiveSilenceCount) {
        0 -> 350L
        1 -> 650L
        2 -> 1_100L
        3 -> 1_800L
        4 -> 2_800L
        else -> 4_000L
    }

    /**
     * Bounded backoff for recoverable foreground STT hiccups (mic busy, transient audio/network drop).
     */
    fun foregroundRecoverableErrorDelayMs(consecutiveErrorCount: Int): Long = when (consecutiveErrorCount) {
        0 -> 700L
        1 -> 1_600L
        else -> 3_000L
    }

    /**
     * Battery-aware backoff for background wake-word service:
     * - Fast when recently active and screen is on.
     * - Scales down smoothly during quiet periods, screen-off, or Android Power Save Mode.
     */
    fun backgroundRestartDelayMs(
        consecutiveIdleOrErrorCycles: Int,
        isScreenInteractive: Boolean,
        isPowerSaveMode: Boolean,
        isNetworkError: Boolean = false
    ): Long {
        val baseMs = if (isNetworkError) {
            when {
                consecutiveIdleOrErrorCycles <= 1 -> 3_000L
                consecutiveIdleOrErrorCycles == 2 -> 6_000L
                else -> 12_000L
            }
        } else {
            when {
                consecutiveIdleOrErrorCycles <= 0 -> 500L
                consecutiveIdleOrErrorCycles == 1 -> 900L
                consecutiveIdleOrErrorCycles == 2 -> 1_800L
                consecutiveIdleOrErrorCycles == 3 -> 3_500L
                consecutiveIdleOrErrorCycles <= 5 -> 6_000L
                else -> 10_000L
            }
        }
        var multiplier = 1.0
        if (!isScreenInteractive) multiplier *= 2.0
        if (isPowerSaveMode) multiplier *= 1.75
        return (baseMs * multiplier).toLong().coerceIn(450L, 25_000L)
    }
}

/**
 * Shared process-wide coordinator that prevents foreground VoiceViewModel and
 * VoiceAssistantForegroundService from fighting over the microphone or speaking simultaneously.
 */
object VoiceSessionCoordinator {
    enum class MicOwner {
        NONE,
        FOREGROUND_VOICE,
        BACKGROUND_SERVICE
    }

    private val _micOwner = MutableStateFlow(MicOwner.NONE)
    val micOwner: StateFlow<MicOwner> = _micOwner.asStateFlow()

    val globalSpeechDedupe = SpeechDeduplicationGuard()

    @Synchronized
    fun claimForegroundVoice() {
        _micOwner.value = MicOwner.FOREGROUND_VOICE
    }

    @Synchronized
    fun releaseForegroundVoice() {
        if (_micOwner.value == MicOwner.FOREGROUND_VOICE) {
            _micOwner.value = MicOwner.NONE
        }
    }

    @Synchronized
    fun canBackgroundServiceUseMic(): Boolean =
        _micOwner.value != MicOwner.FOREGROUND_VOICE

    @Synchronized
    fun claimBackgroundServiceIfAllowed(): Boolean {
        if (_micOwner.value == MicOwner.FOREGROUND_VOICE) return false
        _micOwner.value = MicOwner.BACKGROUND_SERVICE
        return true
    }

    @Synchronized
    fun releaseBackgroundService() {
        if (_micOwner.value == MicOwner.BACKGROUND_SERVICE) {
            _micOwner.value = MicOwner.NONE
        }
    }
}

/**
 * Coordinates automatic navigation back to the Assistant Voice screen when appropriate
 * (e.g., from notifications, wake intents, or after returning from a voice-triggered external
 * app/settings switch) without losing active conversation state.
 */
object AssistantReturnCoordinator {

    private const val AUTO_RETURN_WINDOW_MS = 10 * 60 * 1000L // 10 minutes

    private val _pendingRoute = MutableStateFlow<String?>(null)
    val pendingRoute: StateFlow<String?> = _pendingRoute.asStateFlow()

    @Volatile
    private var returnToVoiceRequestedAtMs: Long = 0L

    @Volatile
    private var shouldReturnToVoiceOnAppResume: Boolean = false

    fun requestRoute(route: String) {
        if (route.isNotBlank()) {
            _pendingRoute.value = route
        }
    }

    fun consumePendingRoute(): String? {
        val current = _pendingRoute.value
        _pendingRoute.value = null
        return current
    }

    /**
     * Marks that the user had an active Voice session when leaving the app (e.g. for Settings,
     * permissions, or a voice-triggered action), so returning to Nova routes directly back to Voice.
     */
    fun markVoiceSessionForAutoReturn(clockMs: Long = System.currentTimeMillis()) {
        shouldReturnToVoiceOnAppResume = true
        returnToVoiceRequestedAtMs = clockMs
    }

    fun clearAutoReturnToVoice() {
        shouldReturnToVoiceOnAppResume = false
        returnToVoiceRequestedAtMs = 0L
    }

    fun shouldAutoReturnToVoice(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!shouldReturnToVoiceOnAppResume) return false
        val ageMs = nowMs - returnToVoiceRequestedAtMs
        if (ageMs !in 0L..AUTO_RETURN_WINDOW_MS) {
            clearAutoReturnToVoice()
            return false
        }
        return true
    }
}
