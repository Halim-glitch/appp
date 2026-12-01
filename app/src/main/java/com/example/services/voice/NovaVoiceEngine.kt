package com.example.services.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.model.UserPreferences
import com.example.services.ai.UserGeminiKeyRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

private data class PendingSpeechRequest(
    val text: String,
    val languagePreference: String,
    val speechRate: Float,
    val speechPitch: Float,
    val preferredVoiceId: String,
    val previewTagId: String?,
    val onStart: () -> Unit,
    val onComplete: () -> Unit,
    val onError: (String) -> Unit
)

internal data class ProsodicSegment(
    val text: String,
    val trailingPauseMs: Long
)

/**
 * Production-grade Android SpeechRecognizer + Ultra-Natural Dual-Tier TTS Engine.
 *
 * Audio Synthesis Tiers:
 * 1. Gemini Native Audio Voices (`Aoede`, `Kore`, `Charon`, `Puck`) via GeminiNativeAudioSynthesizer
 *    when a curated NovaVoicePreset is active and the user has an enabled Gemini API key.
 * 2. High-Quality Google Neural Network TTS (`com.google.android.tts`, `Voice.QUALITY_VERY_HIGH`,
 *    network neural voices) with warm prosody tuning (natural rate 0.95x–1.0x, tuned pitch,
 *    Devanagari/Hindi auto-detection, and micro-pauses at commas & sentence endings).
 */
class NovaVoiceEngine(
    context: Context,
    userKeyRepository: UserGeminiKeyRepository? = null
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nativeAudioSynthesizer = GeminiNativeAudioSynthesizer(userKeyRepository)

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var isTtsReady = false
    private var isTtsInitializing = false
    private var pendingSpeechRequest: PendingSpeechRequest? = null
    private var activeFinalUtteranceId: String? = null
    private var activeNativeSpeechJob: Job? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var becomingNoisyReceiver: BroadcastReceiver? = null
    private var isNoisyReceiverRegistered: Boolean = false
    private var isFocusHeldForSpeaking: Boolean = false
    private var onAudioInterruptedCallback: ((String) -> Unit)? = null
    private var onAudioRestoredCallback: (() -> Unit)? = null
    private var onAudioFocusEventCallback: ((AudioFocusEvent) -> Unit)? = null
    private var latestPartialTranscript: String = ""
    private var activeSessionToken: Long = 0L
    private var sttResultWatchdog: Runnable? = null
    private var ttsCompletionWatchdog: Runnable? = null
    private var activeSpeechToken: Long = 0L

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    // Notification chime or brief navigation prompt: never abort speech or show error.
                    onAudioFocusEventCallback?.invoke(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    // Only react if our TTS actually holds audio focus or a real call/external app interrupted
                    if (_isSpeaking.value) {
                        stopSpeakingInternal(abandonFocus = false)
                    }
                    if (_isListening.value && isPhoneCallActive()) {
                        cancelListeningInternal(abandonFocus = false)
                    }
                    val event = if (isPhoneCallActive()) {
                        AudioFocusEvent.PHONE_CALL_STARTED
                    } else {
                        AudioFocusEvent.LOSS_TRANSIENT
                    }
                    onAudioFocusEventCallback?.invoke(event)
                    if (onAudioFocusEventCallback == null && (_isListening.value || _isSpeaking.value || isFocusHeldForSpeaking)) {
                        onAudioInterruptedCallback?.invoke("Voice paused briefly for system audio.")
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    // Another app permanently took audio focus (e.g. user started music/video).
                    isFocusHeldForSpeaking = false
                    val wasActive = _isListening.value || _isSpeaking.value
                    if (_isListening.value) {
                        cancelListeningInternal(abandonFocus = false)
                    }
                    if (_isSpeaking.value) {
                        stopSpeakingInternal(abandonFocus = false)
                    }
                    abandonAudioFocus()
                    onAudioFocusEventCallback?.invoke(AudioFocusEvent.LOSS)
                    if (onAudioFocusEventCallback == null && wasActive) {
                        onAudioInterruptedCallback?.invoke("Paused because another app started audio playback.")
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    onAudioFocusEventCallback?.invoke(AudioFocusEvent.GAIN)
                    onAudioRestoredCallback?.invoke()
                }
            }
        }
    }

    private val _isRecognitionAvailable = MutableStateFlow(
        SpeechRecognizer.isRecognitionAvailable(appContext)
    )
    val isRecognitionAvailable: StateFlow<Boolean> = _isRecognitionAvailable.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _previewingVoiceId = MutableStateFlow<String?>(null)
    val previewingVoiceId: StateFlow<String?> = _previewingVoiceId.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<VoiceOption>>(emptyList())
    val availableVoices: StateFlow<List<VoiceOption>> = _availableVoices.asStateFlow()

    init {
        initTts()
        registerAudioDeviceMonitor()
        registerBecomingNoisyReceiver()
    }

    fun setAudioInterruptionListener(
        onInterrupted: ((String) -> Unit)?,
        onRestored: (() -> Unit)? = null
    ) {
        onAudioInterruptedCallback = onInterrupted
        onAudioRestoredCallback = onRestored
    }

    fun setAudioFocusEventListener(listener: ((AudioFocusEvent) -> Unit)?) {
        onAudioFocusEventCallback = listener
    }

    fun isPhoneCallActive(): Boolean {
        val am = audioManager ?: return false
        return try {
            val mode = am.mode
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
        } catch (_: Exception) {
            false
        }
    }

    private fun registerBecomingNoisyReceiver() {
        if (isNoisyReceiverRegistered) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    mainHandler.post {
                        if (_isSpeaking.value) {
                            stopSpeakingInternal(abandonFocus = true)
                            onAudioFocusEventCallback?.invoke(AudioFocusEvent.BECOMING_NOISY)
                        }
                    }
                }
            }
        }
        try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            becomingNoisyReceiver = receiver
            isNoisyReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "ACTION_AUDIO_BECOMING_NOISY registration skipped", e)
        }
    }

    private fun registerAudioDeviceMonitor() {
        val am = audioManager ?: return
        try {
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    val hadMicOrBtDisconnect = removedDevices?.any { dev ->
                        dev.isSource ||
                            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
                    } == true
                    if (hadMicOrBtDisconnect && (_isListening.value || _isSpeaking.value)) {
                        Log.w(TAG, "Audio input/headset disconnected during active voice turn; resetting cleanly")
                        if (_isListening.value) {
                            cancelListeningInternal(abandonFocus = false)
                        }
                        if (onAudioFocusEventCallback != null) {
                            onAudioFocusEventCallback?.invoke(AudioFocusEvent.AUDIO_ROUTE_CHANGED)
                        } else {
                            onAudioInterruptedCallback?.invoke("Audio device changed — switching microphone…")
                        }
                    }
                }
            }
            audioDeviceCallback = callback
            am.registerAudioDeviceCallback(callback, mainHandler)
        } catch (e: Exception) {
            Log.w(TAG, "AudioDeviceCallback registration skipped", e)
        }
    }

    private fun initTts() {
        if (isTtsInitializing) return
        isTtsInitializing = true
        try {
            textToSpeech?.shutdown()
            // Prefer Google Speech Services engine for genuine Neural Network voices when installed
            val googleEngineInstalled = isGoogleTtsEngineInstalled()
            val listener = TextToSpeech.OnInitListener { status ->
                mainHandler.post {
                    isTtsInitializing = false
                    isTtsReady = (status == TextToSpeech.SUCCESS)
                    if (isTtsReady) {
                        configureTtsAudioAttributes(textToSpeech)
                        scanHighQualityDeviceVoices()
                        val queued = pendingSpeechRequest
                        pendingSpeechRequest = null
                        if (queued != null) {
                            speakWithAndroidNeuralTtsOnMain(queued)
                        }
                    } else if (googleEngineInstalled) {
                        // Retry with default system TTS engine if Google engine init failed
                        Log.w(TAG, "Google TTS init failed (status=$status); retrying default engine")
                        initDefaultSystemTtsFallback()
                    } else {
                        Log.w(TAG, "TextToSpeech initialization returned status=$status")
                        val queued = pendingSpeechRequest
                        pendingSpeechRequest = null
                        _previewingVoiceId.value = null
                        queued?.onComplete?.invoke()
                    }
                }
            }
            textToSpeech = if (googleEngineInstalled) {
                TextToSpeech(appContext, listener, GOOGLE_TTS_PACKAGE)
            } else {
                TextToSpeech(appContext, listener)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize TextToSpeech", e)
            isTtsInitializing = false
            isTtsReady = false
        }
    }

    private fun initDefaultSystemTtsFallback() {
        try {
            textToSpeech?.shutdown()
            textToSpeech = TextToSpeech(appContext) { status ->
                mainHandler.post {
                    isTtsReady = (status == TextToSpeech.SUCCESS)
                    if (isTtsReady) {
                        configureTtsAudioAttributes(textToSpeech)
                        scanHighQualityDeviceVoices()
                        val queued = pendingSpeechRequest
                        pendingSpeechRequest = null
                        if (queued != null) {
                            speakWithAndroidNeuralTtsOnMain(queued)
                        }
                    } else {
                        val queued = pendingSpeechRequest
                        pendingSpeechRequest = null
                        _previewingVoiceId.value = null
                        queued?.onComplete?.invoke()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fallback TextToSpeech init failed", e)
        }
    }

    private fun isGoogleTtsEngineInstalled(): Boolean {
        return try {
            appContext.packageManager.getPackageInfo(GOOGLE_TTS_PACKAGE, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun configureTtsAudioAttributes(tts: TextToSpeech?) {
        if (tts == null) return
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            tts.setAudioAttributes(attrs)
        } catch (e: Exception) {
            Log.w(TAG, "Could not set TTS AudioAttributes", e)
        }
    }

    /**
     * Dynamically scans all installed high-quality Hindi (`hi-IN`) and English (`en-IN`, `en-US`, `en-GB`)
     * neural voices available on the user's device, ranking `Voice.QUALITY_VERY_HIGH` and network neural voices first.
     */
    fun refreshDeviceVoices() {
        mainHandler.post {
            if (!isTtsReady) {
                initTts()
            } else {
                scanHighQualityDeviceVoices()
            }
        }
    }

    private fun scanHighQualityDeviceVoices() {
        val tts = textToSpeech ?: return
        try {
            val rawVoices = tts.voices.orEmpty()
            val scored = rawVoices
                .filter { v ->
                    val lang = v.locale?.language?.lowercase().orEmpty()
                    val features = v.features.orEmpty()
                    val notInstalled = features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                    (lang == "hi" || lang == "en") && !notInstalled
                }
                .map { v ->
                    val score = scoreDeviceVoice(v)
                    v to score
                }
                .sortedByDescending { it.second }
                .take(18)
                .mapIndexed { idx, (v, score) ->
                    val langName = v.locale?.displayLanguage?.takeIf { it.isNotBlank() } ?: "Voice"
                    val country = v.locale?.country?.takeIf { it.isNotBlank() }
                    val regionSuffix = when (country) {
                        "IN" -> "India"
                        "US" -> "US"
                        "GB" -> "UK"
                        else -> country.orEmpty()
                    }
                    val isNeural = v.quality >= Voice.QUALITY_HIGH ||
                        v.isNetworkConnectionRequired ||
                        v.name.contains("network", ignoreCase = true) ||
                        v.name.contains("neural", ignoreCase = true)
                    val qualityTag = when {
                        v.quality >= Voice.QUALITY_VERY_HIGH && v.isNetworkConnectionRequired -> "Neural HD"
                        v.quality >= Voice.QUALITY_VERY_HIGH -> "Studio HD"
                        v.isNetworkConnectionRequired -> "Neural"
                        v.quality >= Voice.QUALITY_HIGH -> "High"
                        else -> "Standard"
                    }
                    val shortCode = v.name
                        .substringAfter("-x-", "")
                        .substringBefore("-")
                        .uppercase()
                        .take(4)
                        .ifBlank { "${idx + 1}" }
                    val regionPart = if (regionSuffix.isNotBlank()) " ($regionSuffix)" else ""
                    VoiceOption(
                        id = v.name,
                        label = "$langName$regionPart · $qualityTag $shortCode",
                        localeTag = v.locale?.toLanguageTag().orEmpty(),
                        isNeuralHighQuality = isNeural,
                        isNetworkVoice = v.isNetworkConnectionRequired,
                        qualityScore = score
                    )
                }
            _availableVoices.value = scored
        } catch (e: Exception) {
            Log.w(TAG, "Could not enumerate TTS voices", e)
        }
    }

    private fun scoreDeviceVoice(v: Voice): Int {
        var score = 0
        when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> score += 1000
            v.quality >= Voice.QUALITY_HIGH -> score += 650
            v.quality >= Voice.QUALITY_NORMAL -> score += 300
            else -> score -= 300
        }
        if (v.isNetworkConnectionRequired || v.name.contains("network", ignoreCase = true)) {
            score += 450
        }
        val tag = v.locale?.toLanguageTag()?.lowercase().orEmpty()
        when {
            tag == "hi-in" -> score += 350
            tag == "en-in" -> score += 330
            tag == "en-us" -> score += 220
            tag == "en-gb" -> score += 200
        }
        val nameLower = v.name.lowercase()
        if (nameLower.contains("espeak") || nameLower.contains("pico")) {
            score -= 800
        }
        return score
    }

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startListening(
        languagePreference: String,
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit,
        onNoSpeech: (String) -> Unit = onError,
        onRecoverableError: (String) -> Unit = onError
    ) {
        startListeningInternal(
            languagePreference = languagePreference,
            onPartialResult = onPartialResult,
            onFinalResult = onFinalResult,
            onError = onError,
            onNoSpeech = onNoSpeech,
            onRecoverableError = onRecoverableError,
            retryAttempt = 0
        )
    }

    private fun startListeningInternal(
        languagePreference: String,
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit,
        onNoSpeech: (String) -> Unit,
        onRecoverableError: (String) -> Unit,
        retryAttempt: Int
    ) {
        mainHandler.post {
            // Strict rule: ensure TTS playback & any TTS audio focus are fully stopped before opening mic.
            stopSpeakingInternal(abandonFocus = true)

            if (!hasRecordAudioPermission()) {
                _isListening.value = false
                onError("Microphone permission is required for voice input.")
                return@post
            }

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                _isRecognitionAvailable.value = false
                onError("Speech recognition service is unavailable on this device. Use the quick prompt box below.")
                return@post
            }

            // If a real phone call or incoming ringtone is active, wait cleanly instead of fighting for mic.
            if (isPhoneCallActive()) {
                _isListening.value = false
                onAudioFocusEventCallback?.invoke(AudioFocusEvent.PHONE_CALL_STARTED)
                if (onAudioFocusEventCallback == null) {
                    onRecoverableError("Paused during active phone call.")
                }
                return@post
            }

            // IMPORTANT (Android 15 / Vivo fix): Do NOT request AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            // or open a competing AudioRecord probe right before SpeechRecognizer.startListening().
            // Android's RecognitionService acquires its own capture focus; holding our own exclusive
            // focus request causes immediate self-interruption (AUDIOFOCUS_LOSS_TRANSIENT).
            latestPartialTranscript = ""
            val sessionToken = ++activeSessionToken

            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                speechRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (sessionToken != activeSessionToken) return
                        _isListening.value = true
                    }

                    override fun onBeginningOfSpeech() = Unit

                    override fun onRmsChanged(rmsdB: Float) {
                        if (sessionToken != activeSessionToken) return
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        _rmsLevel.value = normalized
                    }

                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() {
                        if (sessionToken != activeSessionToken) return
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        // Watchdog: if Android SpeechRecognizer stalls after onEndOfSpeech without calling onResults/onError
                        cancelSttWatchdog()
                        val watchdog = Runnable {
                            if (sessionToken != activeSessionToken) return@Runnable
                            activeSessionToken++
                            _isListening.value = false
                            _rmsLevel.value = 0f
                            abandonAudioFocus()
                            val recovered = latestPartialTranscript.trim()
                            latestPartialTranscript = ""
                            if (recovered.isNotEmpty()) {
                                onFinalResult(recovered)
                            } else {
                                onNoSpeech("")
                            }
                        }
                        sttResultWatchdog = watchdog
                        mainHandler.postDelayed(watchdog, 2_600L)
                    }

                    override fun onError(error: Int) {
                        if (sessionToken != activeSessionToken) return
                        cancelSttWatchdog()
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        abandonAudioFocus()

                        val recovered = latestPartialTranscript.trim()
                        if (recovered.isNotEmpty() && (
                                error == SpeechRecognizer.ERROR_NO_MATCH ||
                                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                                )
                        ) {
                            latestPartialTranscript = ""
                            onFinalResult(recovered)
                            return
                        }

                        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && retryAttempt == 0) {
                            mainHandler.postDelayed({
                                startListeningInternal(
                                    languagePreference = languagePreference,
                                    onPartialResult = onPartialResult,
                                    onFinalResult = onFinalResult,
                                    onError = onError,
                                    onNoSpeech = onNoSpeech,
                                    onRecoverableError = onRecoverableError,
                                    retryAttempt = 1
                                )
                            }, 320L)
                            return
                        }

                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                onNoSpeech("Listening paused — tap the orb whenever you're ready to speak.")
                            }
                            SpeechRecognizer.ERROR_CLIENT -> onNoSpeech("")
                            SpeechRecognizer.ERROR_AUDIO ->
                                onRecoverableError("Microphone audio stream interrupted. Reconnecting…")
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                onError("Microphone permission is required.")
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                onRecoverableError("Speech recognition network drop. Retrying…")
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                                onRecoverableError("Speech recognizer was briefly busy. Reconnecting…")
                            SpeechRecognizer.ERROR_SERVER ->
                                onRecoverableError("Speech service hiccup. Reconnecting…")
                            else ->
                                onNoSpeech("Tap the orb and speak clearly.")
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (sessionToken != activeSessionToken) return
                        cancelSttWatchdog()
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        abandonAudioFocus()

                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val best = matches.firstOrNull { it.isNotBlank() }?.trim()
                            ?: latestPartialTranscript.trim()
                        latestPartialTranscript = ""

                        if (best.isNotEmpty()) {
                            onFinalResult(best)
                        } else {
                            onNoSpeech("Listening paused — tap the orb and speak clearly.")
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (sessionToken != activeSessionToken) return
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (text.isNotEmpty()) {
                            latestPartialTranscript = text
                            onPartialResult(text)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val intent = buildRecognitionIntent(languagePreference)
                recognizer.startListening(intent)
                _isListening.value = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start SpeechRecognizer", e)
                _isListening.value = false
                abandonAudioFocus()
                onError("Unable to start voice recognition on this device.")
            }
        }
    }

    private fun buildRecognitionIntent(languagePreference: String): Intent {
        val primaryLocale = com.example.core.preferences.LocalStudioSettings
            .speechRecognizerLocaleFor(languagePreference)
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLocale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, primaryLocale)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_350L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_050L)
        }
    }

    fun stopListening() {
        mainHandler.post {
            cancelSttWatchdog()
            try {
                speechRecognizer?.stopListening()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping recognizer", e)
            } finally {
                _isListening.value = false
                _rmsLevel.value = 0f
                abandonAudioFocus()
            }
        }
    }

    fun cancelListening() {
        mainHandler.post {
            cancelListeningInternal(abandonFocus = false)
        }
    }

    private fun cancelListeningInternal(abandonFocus: Boolean = false) {
        activeSessionToken++
        cancelSttWatchdog()
        latestPartialTranscript = ""
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (e: Exception) {
            Log.w(TAG, "Error cancelling recognizer", e)
        } finally {
            _isListening.value = false
            _rmsLevel.value = 0f
            if (abandonFocus) {
                abandonAudioFocus()
            }
        }
    }

    /**
     * Immediately speaks a short, sweet sample line in the exact chosen voice (preset or scanned device voice)
     * so users can audition and compare voices in AI Voice Studio before selecting.
     */
    fun previewVoice(
        voiceId: String,
        languagePreference: String,
        speechRate: Float,
        speechPitch: Float
    ) {
        if (_previewingVoiceId.value == voiceId && _isSpeaking.value) {
            stopSpeaking()
            return
        }
        val preset = NovaVoicePreset.fromId(voiceId)
        val sampleText = preset?.previewLineForLanguage(languagePreference)
            ?: if (voiceId.startsWith("hi", ignoreCase = true) || languagePreference == UserPreferences.LANG_HINDI) {
                NovaVoicePreset.NOVA_SWEET.previewSampleHindi
            } else {
                NovaVoicePreset.NOVA_SWEET.previewSampleHindi
            }

        speak(
            text = sampleText,
            languagePreference = languagePreference,
            speechRate = speechRate,
            preferredVoiceName = voiceId,
            speechPitch = speechPitch,
            previewTagId = voiceId
        )
    }

    fun speak(
        text: String,
        languagePreference: String,
        speechRate: Float,
        preferredVoiceName: String,
        speechPitch: Float = 1.0f,
        previewTagId: String? = null,
        allowDuplicate: Boolean = false,
        onStart: () -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val spokenText = stripMarkdownForSpeech(text)
        if (spokenText.isBlank()) {
            onComplete()
            return
        }

        val shouldBypassDedupe = allowDuplicate || previewTagId != null
        if (!VoiceSessionCoordinator.globalSpeechDedupe.shouldAllowAndRecord(spokenText, forceAllow = shouldBypassDedupe)) {
            Log.d(TAG, "Suppressed duplicate speech output within deduplication window")
            onComplete()
            return
        }

        val resolvedPreset = NovaVoicePreset.fromId(preferredVoiceName)
        val clampedRate = speechRate.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED)
        val clampedPitch = speechPitch.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH)

        val request = PendingSpeechRequest(
            text = spokenText,
            languagePreference = languagePreference,
            speechRate = clampedRate,
            speechPitch = clampedPitch,
            preferredVoiceId = preferredVoiceName.ifBlank { NovaVoicePreset.NOVA_SWEET.id },
            previewTagId = previewTagId,
            onStart = onStart,
            onComplete = onComplete,
            onError = onError
        )

        mainHandler.post {
            // Strict rule: microphone MUST be stopped before TTS starts speaking.
            cancelListeningInternal(abandonFocus = false)
            stopSpeakingInternal(abandonFocus = false)
            val speechToken = ++activeSpeechToken
            _previewingVoiceId.value = previewTagId

            // Tier 1: Fast Gemini Native Audio (with short timeout + failure circuit breaker)
            if (resolvedPreset != null && nativeAudioSynthesizer.hasEligibleNativeKey()) {
                activeNativeSpeechJob = engineScope.launch {
                    try {
                        requestAudioFocus(forSpeaking = true)
                        ensureMediaStreamAudible()
                        _isSpeaking.value = true
                        var startedCallbackFired = false
                        val played = nativeAudioSynthesizer.synthesizeAndPlay(
                            text = spokenText,
                            preset = resolvedPreset,
                            speed = clampedRate,
                            pitch = clampedPitch,
                            onPlaybackStarted = {
                                mainHandler.post {
                                    if (speechToken == activeSpeechToken && !startedCallbackFired) {
                                        startedCallbackFired = true
                                        _isSpeaking.value = true
                                        request.onStart()
                                    }
                                }
                            }
                        )
                        if (speechToken != activeSpeechToken) return@launch
                        if (played) {
                            _isSpeaking.value = false
                            _previewingVoiceId.value = null
                            abandonAudioFocus()
                            request.onComplete()
                        } else {
                            // Seamless instant fallback to Tier 2 Google Neural Network TTS
                            enqueueAndroidNeuralTtsOnMain(request)
                        }
                    } catch (_: CancellationException) {
                        if (speechToken == activeSpeechToken) {
                            _isSpeaking.value = false
                            _previewingVoiceId.value = null
                            abandonAudioFocus()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Gemini native audio fallback triggered", e)
                        if (speechToken == activeSpeechToken) {
                            enqueueAndroidNeuralTtsOnMain(request)
                        }
                    }
                }
            } else {
                enqueueAndroidNeuralTtsOnMain(request)
            }
        }
    }

    private fun enqueueAndroidNeuralTtsOnMain(request: PendingSpeechRequest) {
        if (textToSpeech == null || (!isTtsReady && !isTtsInitializing)) {
            pendingSpeechRequest = request
            initTts()
            scheduleTtsInitFallback(request)
            return
        }
        if (!isTtsReady) {
            pendingSpeechRequest = request
            scheduleTtsInitFallback(request)
            return
        }
        speakWithAndroidNeuralTtsOnMain(request)
    }

    private fun scheduleTtsInitFallback(request: PendingSpeechRequest) {
        cancelTtsWatchdog()
        val speechToken = ++activeSpeechToken
        val watchdog = Runnable {
            if (speechToken == activeSpeechToken && pendingSpeechRequest === request && !isTtsReady) {
                pendingSpeechRequest = null
                _isSpeaking.value = false
                _previewingVoiceId.value = null
                abandonAudioFocus()
                request.onComplete()
            }
        }
        ttsCompletionWatchdog = watchdog
        mainHandler.postDelayed(watchdog, 4_500L)
    }

    private fun speakWithAndroidNeuralTtsOnMain(request: PendingSpeechRequest) {
        val tts = textToSpeech ?: run {
            _isSpeaking.value = false
            _previewingVoiceId.value = null
            request.onComplete()
            return
        }
        try {
            requestAudioFocus(forSpeaking = true)
            ensureMediaStreamAudible()
            configureTtsAudioAttributes(tts)

            val hasDevanagari = containsDevanagari(request.text)
            val effectiveLang = if (hasDevanagari) UserPreferences.LANG_HINDI else request.languagePreference
            val resolvedLocale = resolveBestTtsLocale(tts, effectiveLang)
            tts.language = resolvedLocale

            // Select the highest-quality Google Neural Network voice matching user selection / persona
            val bestVoice = resolveBestNeuralVoice(
                tts = tts,
                preferredVoiceId = request.preferredVoiceId,
                targetLocale = resolvedLocale,
                preferHindi = hasDevanagari || request.languagePreference == UserPreferences.LANG_HINDI
            )
            if (bestVoice != null) {
                tts.voice = bestVoice
            }

            // Apply warm human-like speech prosody (speed 0.75x–1.50x and pitch 0.75x–1.30x)
            tts.setSpeechRate(request.speechRate.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED))
            tts.setPitch(request.speechPitch.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH))

            val segments = splitProsodicSegments(request.text)
            if (segments.isEmpty()) {
                _isSpeaking.value = false
                _previewingVoiceId.value = null
                abandonAudioFocus()
                request.onComplete()
                return
            }

            val baseId = UUID.randomUUID().toString()
            val finalUtteranceId = "${baseId}_seg_${segments.lastIndex}"
            activeFinalUtteranceId = finalUtteranceId
            val speechToken = ++activeSpeechToken
            var completionNotified = false

            fun notifyCompletedOnce() {
                if (completionNotified) return
                completionNotified = true
                cancelTtsWatchdog()
                _isSpeaking.value = false
                _previewingVoiceId.value = null
                abandonAudioFocus()
                request.onComplete()
            }

            // Safety watchdog so dropped Android TTS onDone callbacks never freeze the Orb on SPEAKING
            cancelTtsWatchdog()
            val estimatedMs = ((request.text.length * 105L) / request.speechRate.coerceAtLeast(0.75f)).toLong()
                .coerceIn(9_000L, 60_000L)
            val watchdog = Runnable {
                if (speechToken == activeSpeechToken && !completionNotified) {
                    Log.w(TAG, "TTS completion watchdog recovered speech state after ${estimatedMs}ms")
                    notifyCompletedOnce()
                }
            }
            ttsCompletionWatchdog = watchdog
            mainHandler.postDelayed(watchdog, estimatedMs)

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    if (id?.startsWith(baseId) == true) {
                        mainHandler.post {
                            if (speechToken == activeSpeechToken) {
                                _isSpeaking.value = true
                                request.onStart()
                            }
                        }
                    }
                }

                override fun onDone(id: String?) {
                    if (id == activeFinalUtteranceId) {
                        mainHandler.post {
                            if (speechToken == activeSpeechToken) {
                                notifyCompletedOnce()
                            }
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    mainHandler.post {
                        if (speechToken == activeSpeechToken && !completionNotified) {
                            completionNotified = true
                            cancelTtsWatchdog()
                            _isSpeaking.value = false
                            _previewingVoiceId.value = null
                            abandonAudioFocus()
                            request.onError("Voice playback interrupted.")
                        }
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    mainHandler.post {
                        if (speechToken == activeSpeechToken && !completionNotified) {
                            completionNotified = true
                            cancelTtsWatchdog()
                            _isSpeaking.value = false
                            _previewingVoiceId.value = null
                            abandonAudioFocus()
                            request.onError("Voice playback error (code $errorCode).")
                        }
                    }
                }
            })

            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }

            _isSpeaking.value = true
            var isFirstQueued = true
            segments.forEachIndexed { index, segment ->
                val queueMode = if (isFirstQueued) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                isFirstQueued = false
                val segId = "${baseId}_seg_$index"
                val result = tts.speak(segment.text, queueMode, params, segId)
                if (result == TextToSpeech.ERROR) {
                    Log.w(TAG, "TTS speak returned ERROR on segment $index")
                    if (index == 0) {
                        cancelTtsWatchdog()
                        completionNotified = true
                        _isSpeaking.value = false
                        _previewingVoiceId.value = null
                        abandonAudioFocus()
                        request.onError("Unable to start audio playback on this device.")
                        return
                    }
                }
                // Insert natural human breathing micro-pauses between sentences and clauses
                if (segment.trailingPauseMs > 0L && index < segments.lastIndex) {
                    tts.playSilentUtterance(
                        segment.trailingPauseMs,
                        TextToSpeech.QUEUE_ADD,
                        "${baseId}_pause_$index"
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "TTS speak failed", e)
            cancelTtsWatchdog()
            _isSpeaking.value = false
            _previewingVoiceId.value = null
            abandonAudioFocus()
            request.onError("Unable to play spoken response.")
        }
    }

    /**
     * Resolves the highest-quality Google Neural Network voice on the device for either:
     * - An explicitly chosen System Device Voice ID (e.g. `hi-in-x-hia-network`), OR
     * - A curated NovaVoicePreset (`Nova Sweet`, `Aarohi Natural`, `Jarvis Prime`, `Arjun Friendly`),
     *   prioritizing `Voice.QUALITY_VERY_HIGH` and `isNetworkConnectionRequired = true`.
     */
    private fun resolveBestNeuralVoice(
        tts: TextToSpeech,
        preferredVoiceId: String,
        targetLocale: Locale,
        preferHindi: Boolean
    ): Voice? {
        val voices = try {
            tts.voices.orEmpty().filter { v ->
                val notInstalled = v.features.orEmpty()
                    .contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                !notInstalled
            }
        } catch (_: Exception) {
            emptyList()
        }
        if (voices.isEmpty()) return null

        val preset = NovaVoicePreset.fromId(preferredVoiceId)

        // 1. Direct exact match when user picked a specific scanned System Device Voice
        if (preset == null && preferredVoiceId.isNotBlank()) {
            val exact = voices.firstOrNull { it.name == preferredVoiceId }
            if (exact != null) return exact
        }

        // 2. Score all candidate voices for Neural quality + locale + persona gender hints
        val desiredLang = if (preferHindi) "hi" else targetLocale.language.lowercase()
        val desiredCountry = targetLocale.country.uppercase()
        val hints = preset?.preferredAndroidVoiceHints.orEmpty()

        return voices
            .filter { v ->
                val lang = v.locale?.language?.lowercase().orEmpty()
                lang == desiredLang || lang == "en" || lang == "hi"
            }
            .maxByOrNull { v ->
                var score = scoreDeviceVoice(v)
                val vLang = v.locale?.language?.lowercase().orEmpty()
                val vCountry = v.locale?.country?.uppercase().orEmpty()
                val nameLower = v.name.lowercase()

                if (vLang == desiredLang) score += 900
                if (vLang == desiredLang && vCountry == desiredCountry) score += 350

                // Match curated persona voice hints (ordered by priority)
                hints.forEachIndexed { hintIndex, hint ->
                    if (nameLower.contains(hint.lowercase())) {
                        score += (500 - hintIndex * 30).coerceAtLeast(120)
                    }
                }
                score
            }
    }

    private fun resolveBestTtsLocale(tts: TextToSpeech, languagePreference: String): Locale {
        val candidates = when (languagePreference) {
            UserPreferences.LANG_HINDI -> listOf(
                Locale.forLanguageTag("hi-IN"),
                Locale.forLanguageTag("en-IN"),
                Locale.US,
                Locale.getDefault()
            )
            UserPreferences.LANG_HINGLISH -> listOf(
                Locale.forLanguageTag("en-IN"),
                Locale.forLanguageTag("hi-IN"),
                Locale.US,
                Locale.getDefault()
            )
            else -> listOf(
                Locale.forLanguageTag("en-IN"),
                Locale.US,
                Locale.ENGLISH,
                Locale.getDefault()
            )
        }
        for (locale in candidates) {
            val availability = try {
                tts.isLanguageAvailable(locale)
            } catch (_: Exception) {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                return locale
            }
        }
        return Locale.US
    }

    private fun ensureMediaStreamAudible() {
        val am = audioManager ?: return
        try {
            val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (current == 0 && max > 0) {
                val target = (max * 0.75f).toInt().coerceAtLeast(1)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not inspect/adjust media stream volume", e)
        }
    }

    private fun requestAudioFocus(forSpeaking: Boolean): Boolean {
        if (!forSpeaking) {
            // SpeechRecognizer manages capture focus internally on Android 15; avoid self-conflict.
            return true
        }
        val am = audioManager ?: return true
        return try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Release any prior focus request before creating a new one
                audioFocusRequest?.let { oldReq ->
                    runCatching { am.abandonAudioFocusRequest(oldReq) }
                }
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(audioFocusChangeListener, mainHandler)
                    .setAcceptsDelayedFocusGain(true)
                    .setWillPauseWhenDucked(false)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    audioFocusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
            isFocusHeldForSpeaking = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            result != AudioManager.AUDIOFOCUS_REQUEST_FAILED
        } catch (e: Exception) {
            Log.w(TAG, "AudioFocus request skipped", e)
            true
        }
    }

    private fun abandonAudioFocus() {
        isFocusHeldForSpeaking = false
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(audioFocusChangeListener)
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioFocus abandon skipped", e)
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            stopSpeakingInternal()
        }
    }

    private fun cancelSttWatchdog() {
        sttResultWatchdog?.let { mainHandler.removeCallbacks(it) }
        sttResultWatchdog = null
    }

    private fun cancelTtsWatchdog() {
        ttsCompletionWatchdog?.let { mainHandler.removeCallbacks(it) }
        ttsCompletionWatchdog = null
    }

    private fun stopSpeakingInternal(abandonFocus: Boolean = true) {
        activeSpeechToken++
        cancelTtsWatchdog()
        pendingSpeechRequest = null
        activeFinalUtteranceId = null
        activeNativeSpeechJob?.cancel()
        activeNativeSpeechJob = null
        nativeAudioSynthesizer.stop()
        try {
            textToSpeech?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping TTS", e)
        } finally {
            _isSpeaking.value = false
            _previewingVoiceId.value = null
            if (abandonFocus) {
                abandonAudioFocus()
            }
        }
    }

    fun release() {
        mainHandler.post {
            activeSessionToken++
            activeSpeechToken++
            cancelSttWatchdog()
            cancelTtsWatchdog()
            onAudioInterruptedCallback = null
            onAudioRestoredCallback = null
            onAudioFocusEventCallback = null
            pendingSpeechRequest = null
            activeFinalUtteranceId = null
            activeNativeSpeechJob?.cancel()
            activeNativeSpeechJob = null
            nativeAudioSynthesizer.stop()
            engineScope.cancel()
            try {
                if (isNoisyReceiverRegistered) {
                    becomingNoisyReceiver?.let { appContext.unregisterReceiver(it) }
                    isNoisyReceiverRegistered = false
                    becomingNoisyReceiver = null
                }
            } catch (_: Exception) {
            }
            try {
                audioDeviceCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
                audioDeviceCallback = null
            } catch (_: Exception) {
            }
            try {
                speechRecognizer?.destroy()
                speechRecognizer = null
                textToSpeech?.stop()
                textToSpeech?.shutdown()
                textToSpeech = null
                abandonAudioFocus()
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing voice engine", e)
            } finally {
                _isListening.value = false
                _isSpeaking.value = false
                _previewingVoiceId.value = null
            }
        }
    }

    companion object {
        private const val TAG = "NovaVoiceEngine"
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        private const val MAX_TTS_CHUNK_LEN = 750
        private const val SENTENCE_PAUSE_MS = 210L
        private const val CLAUSE_PAUSE_MS = 85L

        fun containsDevanagari(text: String): Boolean =
            text.any { ch -> ch in '\u0900'..'\u097F' }

        /**
         * Strips ALL markdown syntax (`*`, `#`, `_`, `` ` ``, bullets, links, URLs)
         * and ALL Unicode emojis / pictographs / symbols so the speech engine never
         * reads out formatting symbols or emoji descriptions awkwardly.
         */
        fun stripMarkdownForSpeech(raw: String): String {
            val noMarkdown = raw
                .replace(Regex("```[\\s\\S]*?```"), " code block omitted. ")
                .replace(Regex("`([^`]*)`"), "$1")
                .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
                .replace(Regex("https?://\\S+"), "")
                .replace(Regex("^\\s*#{1,6}\\s+", RegexOption.MULTILINE), "")
                .replace(Regex("^\\s*[-*•◦▪▸]+\\s+", RegexOption.MULTILINE), "")
                .replace(Regex("^\\s*\\d+\\.\\s+", RegexOption.MULTILINE), "")
                .replace(Regex("\\*{1,3}([^*]+)\\*{1,3}"), "$1")
                .replace(Regex("_{1,3}([^_]+)_{1,3}"), "$1")
                .replace(Regex("[*#_~|>]+"), " ")

            // Remove Unicode emojis, pictographs, dingbats, variation selectors, and ZWJ sequences
            val sb = StringBuilder(noMarkdown.length)
            var i = 0
            while (i < noMarkdown.length) {
                val cp = noMarkdown.codePointAt(i)
                val charCount = Character.charCount(cp)
                if (!isEmojiOrNonSpeechSymbol(cp)) {
                    sb.appendCodePoint(cp)
                }
                i += charCount
            }

            return sb.toString()
                .replace(Regex("\\s+([,.!?;:।])"), "$1")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(3500)
        }

        private fun isEmojiOrNonSpeechSymbol(cp: Int): Boolean {
            return when {
                cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E -> true // ZWJ & variation selectors
                cp in 0x1F300..0x1FAFF -> true // Main emoji & pictograph blocks
                cp in 0x2600..0x27BF -> true   // Misc symbols & Dingbats
                cp in 0x2300..0x23FF -> true   // Misc technical icons
                cp in 0x2B00..0x2BFF -> true   // Stars & arrows
                cp in 0x1F1E6..0x1F1FF -> true // Regional indicator flags
                else -> false
            }
        }

        /**
         * Splits speech text into smooth prosodic segments with natural human micro-pauses
         * at sentence boundaries (210ms) and long clause commas (85ms).
         */
        internal fun splitProsodicSegments(text: String): List<ProsodicSegment> {
            val clean = text.trim()
            if (clean.isEmpty()) return emptyList()

            val sentenceRegex = Regex("(?<=[.!?।])\\s+")
            val rawSentences = sentenceRegex.split(clean).map { it.trim() }.filter { it.isNotEmpty() }
            val result = mutableListOf<ProsodicSegment>()

            for (sentence in rawSentences) {
                if (sentence.length <= 130) {
                    result += ProsodicSegment(text = sentence, trailingPauseMs = SENTENCE_PAUSE_MS)
                } else {
                    // Break longer sentences cleanly at natural commas / semicolons for breathing room
                    val clauses = Regex("(?<=[,;—:])\\s+").split(sentence).map { it.trim() }.filter { it.isNotEmpty() }
                    clauses.forEachIndexed { idx, clause ->
                        val pause = if (idx == clauses.lastIndex) SENTENCE_PAUSE_MS else CLAUSE_PAUSE_MS
                        for (sub in chunkSpeechText(clause)) {
                            result += ProsodicSegment(text = sub, trailingPauseMs = pause)
                        }
                    }
                }
            }
            return result
        }

        fun chunkSpeechText(text: String): List<String> {
            val clean = text.trim()
            if (clean.isEmpty()) return emptyList()
            if (clean.length <= MAX_TTS_CHUNK_LEN) return listOf(clean)

            val chunks = mutableListOf<String>()
            var remaining = clean
            while (remaining.length > MAX_TTS_CHUNK_LEN) {
                val window = remaining.substring(0, MAX_TTS_CHUNK_LEN)
                val cut = maxOf(
                    window.lastIndexOf(". "),
                    window.lastIndexOf("। "),
                    window.lastIndexOf("? "),
                    window.lastIndexOf("! "),
                    window.lastIndexOf(", "),
                    window.lastIndexOf(' ')
                ).let { if (it > MAX_TTS_CHUNK_LEN / 2) it + 1 else MAX_TTS_CHUNK_LEN }
                chunks += remaining.substring(0, cut).trim()
                remaining = remaining.substring(cut).trim()
            }
            if (remaining.isNotEmpty()) {
                chunks += remaining
            }
            return chunks
        }
    }
}
