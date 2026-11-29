package com.example.services.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.util.Base64
import android.util.Log
import com.example.services.ai.ApiKeyRedactor
import com.example.services.ai.UserGeminiKeyRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/**
 * Synthesizes ultra-natural human speech using Gemini Native Audio Voices
 * (`Aoede`, `Kore`, `Charon`, `Puck`) via Google's Generative Language TTS models
 * (`gemini-2.5-flash-preview-tts` / `gemini-3.1-flash-tts-preview`) when a user-configured
 * Gemini API key is available, and plays the 24kHz 16-bit PCM stream smoothly via Android AudioTrack.
 *
 * Security & Reliability:
 * - Uses only the user's Keystore-encrypted Gemini API keys (never hardcoded).
 * - Sends the API key strictly via `x-goog-api-key` header over HTTPS.
 * - Fails fast (within a short connect/read window) and returns `false` so NovaVoiceEngine
 *   seamlessly falls back to Google Neural Network Android TTS with zero audible errors or silence.
 */
class GeminiNativeAudioSynthesizer(
    private val userKeyRepository: UserGeminiKeyRepository? = null,
    private val baseUrl: String = GEMINI_API_BASE_URL
) {
    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var isCancelled: Boolean = false

    @Volatile
    private var nativeTtsCooldownUntilMs: Long = 0L

    fun hasEligibleNativeKey(): Boolean {
        if (System.currentTimeMillis() < nativeTtsCooldownUntilMs) return false
        val repo = userKeyRepository ?: return false
        return repo.shouldRouteThroughUserKeys() && repo.selectOrderedCandidatesForRequest().isNotEmpty()
    }

    /**
     * Attempts to synthesize and play [text] using Gemini Native Audio for [preset].
     * Uses a tight latency budget and automatic cooldown circuit breaker so replies
     * never stall waiting on slow/unavailable native TTS endpoints.
     */
    suspend fun synthesizeAndPlay(
        text: String,
        preset: NovaVoicePreset,
        speed: Float,
        pitch: Float,
        onPlaybackStarted: () -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() < nativeTtsCooldownUntilMs) return@withContext false
        val repo = userKeyRepository ?: return@withContext false
        if (!repo.shouldRouteThroughUserKeys()) return@withContext false
        val candidate = repo.selectOrderedCandidatesForRequest().firstOrNull() ?: return@withContext false

        // Keep native TTS turns snappy so replies begin speaking quickly
        val trimmedText = text.trim().take(MAX_NATIVE_TTS_CHARS)
        if (trimmedText.isEmpty()) return@withContext false

        isCancelled = false
        currentCoroutineContext().ensureActive()
        val rawKey = repo.revealRawKey(candidate.id) ?: return@withContext false
        val ttsModel = NATIVE_TTS_MODELS.first()
        if (isCancelled) return@withContext true

        val pcmAudio = requestPcmAudio(
            rawApiKey = rawKey,
            modelId = ttsModel,
            text = trimmedText,
            preset = preset
        )
        if (pcmAudio != null && pcmAudio.pcmBytes.isNotEmpty()) {
            playPcmAudio(
                pcmBytes = pcmAudio.pcmBytes,
                sampleRateHz = pcmAudio.sampleRateHz,
                speed = speed,
                pitch = pitch,
                onPlaybackStarted = onPlaybackStarted
            )
            return@withContext true
        }

        // Trip short circuit breaker so subsequent turns speak immediately via Google Neural TTS
        if (!isCancelled) {
            nativeTtsCooldownUntilMs = System.currentTimeMillis() + NATIVE_TTS_FAILURE_COOLDOWN_MS
        }
        false
    }

    fun stop() {
        isCancelled = true
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            } catch (_: Exception) {
            } finally {
                try {
                    track.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private data class DecodedPcmAudio(
        val pcmBytes: ByteArray,
        val sampleRateHz: Int
    )

    private fun requestPcmAudio(
        rawApiKey: String,
        modelId: String,
        text: String,
        preset: NovaVoicePreset
    ): DecodedPcmAudio? {
        var connection: HttpURLConnection? = null
        return try {
            val endpoint = URL("$baseUrl/v1beta/models/$modelId:generateContent")
            connection = (endpoint.openConnection() as HttpURLConnection).apply {
                if (this is HttpsURLConnection) {
                    instanceFollowRedirects = false
                }
                requestMethod = "POST"
                connectTimeout = 2_500
                readTimeout = 4_500
                doInput = true
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", rawApiKey)
            }

            val payload = buildTtsPayload(text = text, preset = preset).toString()
            OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(payload)
                writer.flush()
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                Log.d(TAG, "Gemini Native TTS model=$modelId returned HTTP $status; falling back")
                return null
            }

            val rawResponse = BufferedReader(
                InputStreamReader(connection.inputStream, StandardCharsets.UTF_8)
            ).use { it.readText() }

            extractInlineAudioPcm(rawResponse)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeMsg = ApiKeyRedactor.redact(e.message.orEmpty(), listOf(rawApiKey))
            Log.d(TAG, "Gemini Native TTS unavailable on $modelId ($safeMsg); using Neural TTS fallback")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun playPcmAudio(
        pcmBytes: ByteArray,
        sampleRateHz: Int,
        speed: Float,
        pitch: Float,
        onPlaybackStarted: () -> Unit
    ) {
        if (isCancelled || pcmBytes.isEmpty()) return

        val channelMask = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, encoding)
            .coerceAtLeast(4096)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val audioFormat = AudioFormat.Builder()
            .setSampleRate(sampleRateHz)
            .setChannelMask(channelMask)
            .setEncoding(encoding)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(audioAttrs)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        try {
            // Apply subtle real-time playback speed & pitch fine-tuning cleanly
            try {
                val safeSpeed = speed.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED)
                val safePitch = pitch.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH)
                val params = PlaybackParams().apply {
                    this.speed = safeSpeed
                    this.pitch = safePitch
                }
                track.playbackParams = params
            } catch (e: Exception) {
                Log.w(TAG, "Could not apply PlaybackParams on AudioTrack", e)
            }

            track.setVolume(AudioTrack.getMaxVolume())
            track.play()
            onPlaybackStarted()

            var offset = 0
            val chunkSize = 4096
            while (offset < pcmBytes.size && !isCancelled) {
                val count = minOf(chunkSize, pcmBytes.size - offset)
                val written = track.write(pcmBytes, offset, count)
                if (written <= 0) break
                offset += written
            }

            if (!isCancelled) {
                // Allow hardware audio buffer to drain smoothly before releasing
                val drainMs = ((minBuf.toFloat() / (sampleRateHz * 2f)) * 1000f).toLong().coerceIn(80L, 350L)
                Thread.sleep(drainMs)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack playback error", e)
        } finally {
            if (activeTrack === track) {
                activeTrack = null
            }
            try {
                track.stop()
            } catch (_: Exception) {
            }
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val TAG = "GeminiNativeAudio"
        private const val GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com"
        private const val MAX_NATIVE_TTS_CHARS = 900
        private const val DEFAULT_PCM_SAMPLE_RATE = 24_000
        private const val NATIVE_TTS_FAILURE_COOLDOWN_MS = 10 * 60 * 1000L

        val NATIVE_TTS_MODELS = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-3.1-flash-tts-preview"
        )

        internal fun buildTtsPayload(text: String, preset: NovaVoicePreset): JSONObject {
            val directedPrompt = "${preset.prosodyDirective}\nSay the following naturally without adding extra commentary:\n$text"
            return JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", directedPrompt)))
                        }
                    )
                )
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put(
                            "speechConfig",
                            JSONObject().apply {
                                put(
                                    "voiceConfig",
                                    JSONObject().apply {
                                        put(
                                            "prebuiltVoiceConfig",
                                            JSONObject().put("voiceName", preset.geminiVoiceName)
                                        )
                                    }
                                )
                            }
                        )
                    }
                )
            }
        }

        internal fun parseSampleRateFromMime(mimeType: String?): Int {
            if (mimeType.isNullOrBlank()) return DEFAULT_PCM_SAMPLE_RATE
            val match = Regex("rate=(\\d+)").find(mimeType)
            return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(8_000, 48_000)
                ?: DEFAULT_PCM_SAMPLE_RATE
        }

        private fun extractInlineAudioPcm(rawJson: String): DecodedPcmAudio? {
            return try {
                val root = JSONObject(rawJson)
                val candidates = root.optJSONArray("candidates") ?: return null
                for (i in 0 until candidates.length()) {
                    val content = candidates.optJSONObject(i)?.optJSONObject("content") ?: continue
                    val parts = content.optJSONArray("parts") ?: continue
                    for (j in 0 until parts.length()) {
                        val inlineData = parts.optJSONObject(j)?.optJSONObject("inlineData") ?: continue
                        val mimeType = inlineData.optString("mimeType")
                        val b64 = inlineData.optString("data")
                        if (b64.isNotBlank() && mimeType.startsWith("audio/", ignoreCase = true)) {
                            val bytes = Base64.decode(b64, Base64.DEFAULT)
                            // Only play raw PCM directly on AudioTrack; skip compressed containers safely
                            if (mimeType.contains("pcm", ignoreCase = true) || mimeType.contains("L16", ignoreCase = true)) {
                                return DecodedPcmAudio(
                                    pcmBytes = bytes,
                                    sampleRateHz = parseSampleRateFromMime(mimeType)
                                )
                            }
                        }
                    }
                }
                null
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse Gemini TTS audio payload", e)
                null
            }
        }
    }
}
