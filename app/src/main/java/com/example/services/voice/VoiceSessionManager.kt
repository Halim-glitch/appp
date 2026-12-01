package com.example.services.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Lifecycle-aware manager owning the single active foreground voice session state.
 *
 * Guarantees:
 * - No duplicate concurrent microphone sessions.
 * - Automatic cancellation of stale AI processing, resume, and audio-focus-wait jobs.
 * - Clean resource release when leaving the Voice screen (stopping mic when background
 *   listening is OFF, or handing off cleanly without mic conflict when user enabled
 *   [VoiceAssistantForegroundService]).
 * - Exposes reactive [StateFlow] streams for [VoiceViewModel] and [VoiceScreen].
 */
class VoiceSessionManager(
    private val scope: CoroutineScope,
    private val stateMachine: VoiceLoopStateMachine = VoiceLoopStateMachine()
) {
    private val _loopState = MutableStateFlow(VoiceLoopState.IDLE)
    val loopState: StateFlow<VoiceLoopState> = _loopState.asStateFlow()

    private val _transientStatusNotice = MutableStateFlow<String?>(null)
    val transientStatusNotice: StateFlow<String?> = _transientStatusNotice.asStateFlow()

    @Volatile
    var isScreenInForeground: Boolean = false
        private set

    @Volatile
    var activeSessionToken: Long = 0L
        private set

    private var resumeJob: Job? = null
    private var focusWaitTimeoutJob: Job? = null
    private var activeProcessingJob: Job? = null

    val isContinuousModeActive: Boolean
        get() = stateMachine.isContinuousModeActive

    val currentLoopState: VoiceLoopState
        get() = stateMachine.state

    fun nextSessionToken(): Long {
        activeSessionToken++
        return activeSessionToken
    }

    fun isCurrentToken(token: Long): Boolean = token == activeSessionToken

    fun onScreenResumed(): Boolean {
        isScreenInForeground = true
        VoiceSessionCoordinator.claimForegroundVoice()
        AssistantReturnCoordinator.clearAutoReturnToVoice()
        stateMachine.resetRecoveryCounters()
        return true
    }

    /**
     * Releases foreground voice ownership cleanly on pause/exit.
     * Cancels pending auto-resume timers and audio-focus-wait timers so nothing fires
     * in the background when the user has navigated away.
     */
    fun onScreenBackgrounded(
        leavingApp: Boolean,
        hasConversationContext: Boolean,
        onStopHardware: () -> Unit
    ) {
        val wasActive = stateMachine.state == VoiceLoopState.LISTENING ||
            stateMachine.state == VoiceLoopState.SPEAKING ||
            stateMachine.state == VoiceLoopState.PROCESSING ||
            stateMachine.state == VoiceLoopState.WAITING_FOR_AUDIO_FOCUS ||
            stateMachine.state == VoiceLoopState.RESUMING

        isScreenInForeground = false
        cancelResumeAndWaitJobs()

        if (leavingApp && (wasActive || hasConversationContext)) {
            AssistantReturnCoordinator.markVoiceSessionForAutoReturn()
        }

        // Stop active mic/recognizer cleanly; never keep orphan SpeechRecognizer in background
        if (stateMachine.state == VoiceLoopState.LISTENING ||
            stateMachine.state == VoiceLoopState.WAITING_FOR_AUDIO_FOCUS ||
            stateMachine.state == VoiceLoopState.RESUMING
        ) {
            nextSessionToken()
            onStopHardware()
            val transition = stateMachine.stopToIdle(disableContinuous = false)
            _loopState.value = transition.newState
            _transientStatusNotice.value = null
        } else {
            onStopHardware()
        }

        // Release foreground mic lock so user-enabled background wake service (if ON) can resume
        VoiceSessionCoordinator.releaseForegroundVoice()
    }

    fun beginListening(continuousMode: Boolean): Long {
        cancelResumeAndWaitJobs()
        cancelProcessingJob()
        VoiceSessionCoordinator.claimForegroundVoice()
        val token = nextSessionToken()
        val transition = stateMachine.startListening(continuousMode = continuousMode)
        _loopState.value = transition.newState
        _transientStatusNotice.value = null
        return token
    }

    fun onSpeechResultCaptured() {
        cancelResumeAndWaitJobs()
        val transition = stateMachine.onSpeechCaptured()
        _loopState.value = transition.newState
        _transientStatusNotice.value = null
    }

    fun beginProcessing(preserveContinuousMode: Boolean, block: suspend (Long) -> Unit): Long {
        cancelResumeAndWaitJobs()
        cancelProcessingJob()
        val token = nextSessionToken()
        val transition = stateMachine.onStartProcessing(preserveContinuousMode = preserveContinuousMode)
        _loopState.value = transition.newState
        _transientStatusNotice.value = null
        activeProcessingJob = scope.launch {
            block(token)
        }
        return token
    }

    fun onTtsStarted() {
        cancelResumeAndWaitJobs()
        val transition = stateMachine.onStartSpeaking()
        _loopState.value = transition.newState
        _transientStatusNotice.value = null
    }

    fun onTtsCompleted(
        shouldAutoResume: Boolean,
        audioPlayed: Boolean,
        onResumeListening: () -> Unit
    ) {
        val transition = stateMachine.onTtsCompleted(
            shouldAutoResume = shouldAutoResume && isScreenInForeground,
            audioPlayed = audioPlayed
        )
        _loopState.value = transition.newState
        _transientStatusNotice.value = transition.statusNotice
        if (transition.action == AudioFocusAction.SCHEDULE_RESUME_LISTENING) {
            scheduleResume(transition.resumeDelayMs, onResumeListening)
        }
    }

    fun handleAudioFocusEvent(
        event: AudioFocusEvent,
        onStopHardware: () -> Unit,
        onStopSpeakingOnly: () -> Unit,
        onResumeListening: () -> Unit
    ): VoiceLoopTransitionResult {
        val transition = stateMachine.onAudioFocusEvent(
            event = event,
            isScreenInForeground = isScreenInForeground
        )
        _loopState.value = transition.newState
        _transientStatusNotice.value = transition.statusNotice

        when (transition.action) {
            AudioFocusAction.NO_OP,
            AudioFocusAction.DUCK_OR_CONTINUE -> Unit

            AudioFocusAction.PAUSE_AND_WAIT_FOR_FOCUS -> {
                cancelResumeAndWaitJobs()
                onStopHardware()
                startFocusWaitTimeout()
            }

            AudioFocusAction.STOP_SESSION_CLEANLY -> {
                cancelResumeAndWaitJobs()
                nextSessionToken()
                onStopHardware()
            }

            AudioFocusAction.STOP_SPEAKING_CLEANLY -> {
                cancelResumeAndWaitJobs()
                onStopSpeakingOnly()
            }

            AudioFocusAction.SCHEDULE_RESUME_LISTENING -> {
                cancelFocusWaitTimeout()
                scheduleResume(transition.resumeDelayMs, onResumeListening)
            }
        }
        return transition
    }

    fun onRecoverableError(
        canRetry: Boolean,
        onResumeListening: () -> Unit
    ): VoiceLoopTransitionResult {
        cancelResumeAndWaitJobs()
        val transition = stateMachine.onRecoverableError(canRetry = canRetry && isScreenInForeground)
        _loopState.value = transition.newState
        if (transition.action == AudioFocusAction.SCHEDULE_RESUME_LISTENING) {
            _transientStatusNotice.value = "Reconnecting microphone…"
            scheduleResume(transition.resumeDelayMs, onResumeListening)
        }
        return transition
    }

    fun onFatalError() {
        cancelResumeAndWaitJobs()
        val transition = stateMachine.onFatalError()
        _loopState.value = transition.newState
        _transientStatusNotice.value = null
    }

    fun stopAll(disableContinuous: Boolean = true, onStopHardware: () -> Unit = {}) {
        cancelResumeAndWaitJobs()
        cancelProcessingJob()
        nextSessionToken()
        onStopHardware()
        val transition = stateMachine.stopToIdle(disableContinuous = disableContinuous)
        _loopState.value = transition.newState
        _transientStatusNotice.value = null
    }

    fun clearTransientNotice() {
        _transientStatusNotice.value = null
    }

    fun scheduleResume(delayMs: Long, onResumeListening: () -> Unit) {
        if (!isScreenInForeground) return
        resumeJob?.cancel()
        resumeJob = scope.launch {
            delay(delayMs.coerceAtLeast(150L))
            if (isScreenInForeground &&
                (stateMachine.state == VoiceLoopState.RESUMING || stateMachine.state == VoiceLoopState.IDLE)
            ) {
                onResumeListening()
            }
        }
    }

    private fun startFocusWaitTimeout() {
        focusWaitTimeoutJob?.cancel()
        focusWaitTimeoutJob = scope.launch {
            delay(VoiceLoopStateMachine.MAX_AUDIO_FOCUS_WAIT_MS)
            val transition = stateMachine.onAudioFocusWaitTimedOut()
            _loopState.value = transition.newState
            _transientStatusNotice.value = transition.statusNotice
        }
    }

    private fun cancelFocusWaitTimeout() {
        focusWaitTimeoutJob?.cancel()
        focusWaitTimeoutJob = null
    }

    private fun cancelResumeAndWaitJobs() {
        resumeJob?.cancel()
        resumeJob = null
        cancelFocusWaitTimeout()
    }

    private fun cancelProcessingJob() {
        activeProcessingJob?.cancel()
        activeProcessingJob = null
    }

    fun release(onStopHardware: () -> Unit) {
        isScreenInForeground = false
        stopAll(disableContinuous = true, onStopHardware = onStopHardware)
        VoiceSessionCoordinator.releaseForegroundVoice()
    }
}
