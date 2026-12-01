package com.example.services.voice

import com.example.core.state.OrbState

/**
 * Production 7-state voice loop state machine designed for Android 15 (API 35) and OEM ROMs
 * (including Vivo OriginOS / FuntouchOS).
 *
 * Strictly enforces:
 * - Normal conversational cycle:
 *   IDLE -> LISTENING -> PROCESSING -> SPEAKING -> RESUMING -> LISTENING
 * - Microphone MUST stop before TTS starts.
 * - Microphone reopens ONLY after actual TTS completion callback.
 * - Transient audio focus interruptions enter WAITING_FOR_AUDIO_FOCUS (not ERROR)
 *   and recover cleanly on AUDIOFOCUS_GAIN with bounded retries.
 */
enum class VoiceLoopState {
    IDLE,
    LISTENING,
    PROCESSING,
    SPEAKING,
    WAITING_FOR_AUDIO_FOCUS,
    RESUMING,
    ERROR;

    fun toOrbState(hasPendingConfirmation: Boolean = false, isExecutingDeviceAction: Boolean = false): OrbState {
        if (hasPendingConfirmation) return OrbState.CONFIRMING
        if (isExecutingDeviceAction && this == PROCESSING) return OrbState.EXECUTING
        return when (this) {
            IDLE -> OrbState.IDLE
            LISTENING -> OrbState.LISTENING
            PROCESSING -> OrbState.THINKING
            SPEAKING -> OrbState.SPEAKING
            WAITING_FOR_AUDIO_FOCUS -> OrbState.IDLE
            RESUMING -> OrbState.IDLE
            ERROR -> OrbState.ERROR
        }
    }
}

/**
 * Typed audio focus and hardware audio route events observed by [NovaVoiceEngine].
 */
enum class AudioFocusEvent {
    GAIN,
    LOSS,
    LOSS_TRANSIENT,
    LOSS_TRANSIENT_CAN_DUCK,
    PHONE_CALL_STARTED,
    PHONE_CALL_ENDED,
    BECOMING_NOISY,
    AUDIO_ROUTE_CHANGED
}

/**
 * Deterministic action returned by [VoiceLoopStateMachine] when an [AudioFocusEvent] arrives.
 */
enum class AudioFocusAction {
    NO_OP,
    DUCK_OR_CONTINUE,
    PAUSE_AND_WAIT_FOR_FOCUS,
    STOP_SESSION_CLEANLY,
    SCHEDULE_RESUME_LISTENING,
    STOP_SPEAKING_CLEANLY
}

data class VoiceLoopTransitionResult(
    val previousState: VoiceLoopState,
    val newState: VoiceLoopState,
    val action: AudioFocusAction,
    val statusNotice: String? = null,
    val resumeDelayMs: Long = 0L
)

/**
 * Pure Kotlin state machine (zero Android framework dependencies, 100% JVM unit-testable)
 * coordinating listening, processing, speaking, audio focus interruptions, and bounded recovery.
 */
class VoiceLoopStateMachine(
    private val maxRecoveryAttempts: Int = MAX_RECOVERY_ATTEMPTS
) {
    var state: VoiceLoopState = VoiceLoopState.IDLE
        private set

    var isContinuousModeActive: Boolean = false
        private set

    var recoveryAttemptCount: Int = 0
        private set

    var isMicrophoneActive: Boolean = false
        private set

    var isTtsActive: Boolean = false
        private set

    private var stateBeforeFocusWait: VoiceLoopState = VoiceLoopState.IDLE

    fun startListening(continuousMode: Boolean): VoiceLoopTransitionResult {
        val prev = state
        // Enforce strict invariant: TTS must never run while microphone opens
        isTtsActive = false
        isMicrophoneActive = true
        isContinuousModeActive = continuousMode
        state = VoiceLoopState.LISTENING
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.NO_OP
        )
    }

    fun onSpeechCaptured(): VoiceLoopTransitionResult {
        val prev = state
        isMicrophoneActive = false
        recoveryAttemptCount = 0
        state = VoiceLoopState.PROCESSING
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.NO_OP
        )
    }

    fun onStartProcessing(preserveContinuousMode: Boolean): VoiceLoopTransitionResult {
        val prev = state
        isMicrophoneActive = false
        isTtsActive = false
        if (preserveContinuousMode) {
            isContinuousModeActive = true
        }
        state = VoiceLoopState.PROCESSING
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.NO_OP
        )
    }

    /**
     * Strict guarantee: microphone is explicitly marked stopped BEFORE TTS starts.
     */
    fun onStartSpeaking(): VoiceLoopTransitionResult {
        val prev = state
        isMicrophoneActive = false
        isTtsActive = true
        state = VoiceLoopState.SPEAKING
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.NO_OP
        )
    }

    /**
     * Called ONLY after TTS `onComplete` finishes (never while TTS is still speaking).
     * Transitions to [VoiceLoopState.RESUMING] if continuous conversation is active in foreground,
     * otherwise returns cleanly to [VoiceLoopState.IDLE].
     */
    fun onTtsCompleted(
        shouldAutoResume: Boolean,
        audioPlayed: Boolean = true
    ): VoiceLoopTransitionResult {
        val prev = state
        isTtsActive = false
        isMicrophoneActive = false
        if (shouldAutoResume && isContinuousModeActive) {
            state = VoiceLoopState.RESUMING
            return VoiceLoopTransitionResult(
                previousState = prev,
                newState = state,
                action = AudioFocusAction.SCHEDULE_RESUME_LISTENING,
                statusNotice = "Listening again shortly…",
                resumeDelayMs = VoiceLoopBackoffPolicy.foregroundPostSpeakDelayMs(audioPlayed = audioPlayed)
            )
        }
        state = VoiceLoopState.IDLE
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.NO_OP
        )
    }

    fun onAudioFocusEvent(
        event: AudioFocusEvent,
        isScreenInForeground: Boolean
    ): VoiceLoopTransitionResult {
        val prev = state
        return when (event) {
            AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK -> {
                // Notification chime or brief navigation prompt: never abort voice session!
                VoiceLoopTransitionResult(
                    previousState = prev,
                    newState = state,
                    action = AudioFocusAction.DUCK_OR_CONTINUE
                )
            }

            AudioFocusEvent.LOSS_TRANSIENT,
            AudioFocusEvent.PHONE_CALL_STARTED -> {
                if (state == VoiceLoopState.IDLE || state == VoiceLoopState.ERROR) {
                    return VoiceLoopTransitionResult(prev, state, AudioFocusAction.NO_OP)
                }
                stateBeforeFocusWait = state
                isMicrophoneActive = false
                isTtsActive = false
                state = VoiceLoopState.WAITING_FOR_AUDIO_FOCUS
                val notice = if (event == AudioFocusEvent.PHONE_CALL_STARTED) {
                    "Paused during phone call — will resume when call ends."
                } else {
                    "Paused for system audio — will resume automatically."
                }
                VoiceLoopTransitionResult(
                    previousState = prev,
                    newState = state,
                    action = AudioFocusAction.PAUSE_AND_WAIT_FOR_FOCUS,
                    statusNotice = notice
                )
            }

            AudioFocusEvent.GAIN,
            AudioFocusEvent.PHONE_CALL_ENDED -> {
                if (state != VoiceLoopState.WAITING_FOR_AUDIO_FOCUS) {
                    return VoiceLoopTransitionResult(prev, state, AudioFocusAction.NO_OP)
                }
                if (!isScreenInForeground || !isContinuousModeActive) {
                    state = VoiceLoopState.IDLE
                    return VoiceLoopTransitionResult(
                        previousState = prev,
                        newState = state,
                        action = AudioFocusAction.NO_OP
                    )
                }
                if (recoveryAttemptCount >= maxRecoveryAttempts) {
                    isContinuousModeActive = false
                    state = VoiceLoopState.IDLE
                    return VoiceLoopTransitionResult(
                        previousState = prev,
                        newState = state,
                        action = AudioFocusAction.STOP_SESSION_CLEANLY,
                        statusNotice = "Tap the orb whenever you are ready to resume."
                    )
                }
                recoveryAttemptCount++
                state = VoiceLoopState.RESUMING
                val delayMs = (600L + (recoveryAttemptCount - 1) * 400L).coerceAtMost(2_000L)
                VoiceLoopTransitionResult(
                    previousState = prev,
                    newState = state,
                    action = AudioFocusAction.SCHEDULE_RESUME_LISTENING,
                    statusNotice = "Audio restored — resuming voice…",
                    resumeDelayMs = delayMs
                )
            }

            AudioFocusEvent.LOSS -> {
                // Another app permanently took audio focus (e.g., user started music/video).
                // Stop gracefully without fighting for focus or showing a red error banner.
                isMicrophoneActive = false
                isTtsActive = false
                isContinuousModeActive = false
                state = VoiceLoopState.IDLE
                VoiceLoopTransitionResult(
                    previousState = prev,
                    newState = state,
                    action = AudioFocusAction.STOP_SESSION_CLEANLY,
                    statusNotice = "Paused because another app started audio playback."
                )
            }

            AudioFocusEvent.BECOMING_NOISY -> {
                // Bluetooth / wired headphones unplugged while speaking
                if (state == VoiceLoopState.SPEAKING) {
                    isTtsActive = false
                    state = VoiceLoopState.IDLE
                    VoiceLoopTransitionResult(
                        previousState = prev,
                        newState = state,
                        action = AudioFocusAction.STOP_SPEAKING_CLEANLY,
                        statusNotice = "Audio output disconnected — speech paused."
                    )
                } else {
                    VoiceLoopTransitionResult(prev, state, AudioFocusAction.NO_OP)
                }
            }

            AudioFocusEvent.AUDIO_ROUTE_CHANGED -> {
                // Bluetooth / headset connected or disconnected while listening -> smoothly re-arm if active
                if (state == VoiceLoopState.LISTENING && isScreenInForeground && isContinuousModeActive) {
                    if (recoveryAttemptCount < maxRecoveryAttempts) {
                        recoveryAttemptCount++
                        isMicrophoneActive = false
                        state = VoiceLoopState.RESUMING
                        VoiceLoopTransitionResult(
                            previousState = prev,
                            newState = state,
                            action = AudioFocusAction.SCHEDULE_RESUME_LISTENING,
                            statusNotice = "Audio device changed — switching microphone…",
                            resumeDelayMs = 450L
                        )
                    } else {
                        isMicrophoneActive = false
                        isContinuousModeActive = false
                        state = VoiceLoopState.IDLE
                        VoiceLoopTransitionResult(prev, state, AudioFocusAction.STOP_SESSION_CLEANLY)
                    }
                } else {
                    VoiceLoopTransitionResult(prev, state, AudioFocusAction.NO_OP)
                }
            }
        }
    }

    fun onAudioFocusWaitTimedOut(): VoiceLoopTransitionResult {
        val prev = state
        if (state != VoiceLoopState.WAITING_FOR_AUDIO_FOCUS) {
            return VoiceLoopTransitionResult(prev, state, AudioFocusAction.NO_OP)
        }
        isMicrophoneActive = false
        isTtsActive = false
        isContinuousModeActive = false
        state = VoiceLoopState.IDLE
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.STOP_SESSION_CLEANLY,
            statusNotice = "Tap the orb when you're ready to talk again."
        )
    }

    fun onRecoverableError(canRetry: Boolean): VoiceLoopTransitionResult {
        val prev = state
        isMicrophoneActive = false
        isTtsActive = false
        if (canRetry && isContinuousModeActive && recoveryAttemptCount < maxRecoveryAttempts) {
            recoveryAttemptCount++
            state = VoiceLoopState.RESUMING
            return VoiceLoopTransitionResult(
                previousState = prev,
                newState = state,
                action = AudioFocusAction.SCHEDULE_RESUME_LISTENING,
                resumeDelayMs = VoiceLoopBackoffPolicy.foregroundRecoverableErrorDelayMs(recoveryAttemptCount - 1)
            )
        }
        isContinuousModeActive = false
        state = VoiceLoopState.ERROR
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.STOP_SESSION_CLEANLY
        )
    }

    fun onFatalError(): VoiceLoopTransitionResult {
        val prev = state
        isMicrophoneActive = false
        isTtsActive = false
        isContinuousModeActive = false
        state = VoiceLoopState.ERROR
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.STOP_SESSION_CLEANLY
        )
    }

    fun stopToIdle(disableContinuous: Boolean = true): VoiceLoopTransitionResult {
        val prev = state
        isMicrophoneActive = false
        isTtsActive = false
        if (disableContinuous) {
            isContinuousModeActive = false
        }
        recoveryAttemptCount = 0
        state = VoiceLoopState.IDLE
        return VoiceLoopTransitionResult(
            previousState = prev,
            newState = state,
            action = AudioFocusAction.NO_OP
        )
    }

    fun resetRecoveryCounters() {
        recoveryAttemptCount = 0
    }

    companion object {
        const val MAX_RECOVERY_ATTEMPTS = 3
        const val MAX_AUDIO_FOCUS_WAIT_MS = 18_000L
    }
}
