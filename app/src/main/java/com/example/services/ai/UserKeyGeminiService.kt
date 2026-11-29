package com.example.services.ai

import com.example.data.model.UserPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Direct Gemini AI provider backed by the user's Keystore-encrypted API key pool.
 *
 * Stability & failover guarantees:
 * - Automatic key rotation on HTTP 429 quota/rate limits, 401/403 auth rejections, and 503 overload.
 * - Seamless model fallback between gemini-3.8-flash <-> gemini-2.5-flash <-> gemini-2.0-flash
 *   when a specific model returns HTTP 404 or 503, preventing crashes during model switches.
 * - Automatic fallback from live SSE streaming (:streamGenerateContent) to standard
 *   generateContent (:generateContent) on stream drops/timeouts so voice & chat never stall.
 */
class UserKeyGeminiService(
    private val keyRepository: UserGeminiKeyRepository,
    private val apiClient: DirectGeminiApiClient = HttpsDirectGeminiApiClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val toolExecutor: AiToolExecutor? = null
) : AiServiceContract {

    override val providerId: String = "user_gemini_api_keys"
    override val providerDisplayName: String = "Gemini API · Managed Keys"

    override val activeModelId: String
        get() = keyRepository.selectedDirectModel()

    override fun streamResponse(prompt: String, config: AiRequestConfig): Flow<AiStreamEvent> = flow {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            throw AiServiceException(
                kind = AiErrorKind.EMPTY_MESSAGE,
                message = "Please enter a message before sending."
            )
        }

        val candidates = keyRepository.selectOrderedCandidatesForRequest()
        if (candidates.isEmpty()) {
            val earliestRetry = keyRepository.earliestRetryEligibleMs()
            val now = clockMs()
            if (earliestRetry != null && earliestRetry > now) {
                val waitSeconds = ((earliestRetry - now) / 1000L).coerceAtLeast(1L)
                throw AiServiceException(
                    kind = AiErrorKind.QUOTA_EXCEEDED,
                    message = "All enabled Gemini API keys are currently cooling down after quota/rate limits. Next key eligible in ~${waitSeconds}s (add another key or refresh status in Settings → AI Provider)."
                )
            }
            throw AiServiceException(
                kind = AiErrorKind.INVALID_CONFIGURATION,
                message = "No working or eligible Gemini API keys are enabled. Check Settings → AI Provider → Gemini API Keys to test, enable, or add a key."
            )
        }

        val effectiveConfig = config.copy(timeoutMs = config.timeoutMs.coerceAtLeast(30_000L))
        val modelChain = buildModelFallbackChain(config.modelId)
        var lastError: DirectGeminiApiException? = null
        val triedKeyIds = mutableSetOf<String>()

        for (candidate in candidates) {
            if (!triedKeyIds.add(candidate.id)) continue
            val rawKey = keyRepository.revealRawKey(candidate.id)
            if (rawKey.isNullOrBlank()) {
                keyRepository.recordLiveFailure(
                    keyId = candidate.id,
                    status = GeminiKeyHealthStatus.ERROR,
                    quotaStatus = QuotaHealthState.UNKNOWN,
                    errorMessage = "Unable to decrypt key from Android Keystore.",
                    modelUsed = modelChain.first(),
                    latencyMs = 0L
                )
                continue
            }

            var rotateToNextKey = false
            for (modelToTry in modelChain) {
                var emittedAnyChunk = false
                var sensitiveToolRan = false
                val trackedToolExecutor = toolExecutor?.let { delegate ->
                    AiToolExecutor { toolName, toolArgs ->
                        if (toolName.trim().lowercase() in NovaDeviceTools.SENSITIVE_SIDE_EFFECT_TOOLS) {
                            sensitiveToolRan = true
                        }
                        delegate.executeTool(toolName, toolArgs)
                    }
                }
                val attemptStartMs = clockMs()
                try {
                    apiClient.streamGenerateContent(
                        rawApiKey = rawKey,
                        modelId = modelToTry,
                        prompt = cleanPrompt,
                        config = effectiveConfig,
                        toolExecutor = trackedToolExecutor
                    ).collect { event ->
                        when (event) {
                            is AiStreamEvent.Chunk -> {
                                emittedAnyChunk = true
                                emit(event)
                            }
                            is AiStreamEvent.Completed -> {
                                val latencyMs = (clockMs() - attemptStartMs).coerceAtLeast(1L)
                                keyRepository.recordLiveSuccess(
                                    keyId = candidate.id,
                                    modelUsed = event.modelUsed,
                                    latencyMs = latencyMs
                                )
                                emit(
                                    event.copy(
                                        providerName = "Gemini API · ${candidate.label}"
                                    )
                                )
                            }
                        }
                    }
                    return@flow
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DirectGeminiApiException) {
                    lastError = e

                    // 1. Model 404 (e.g., gemini-3.8-flash not available on public REST key):
                    // Seamlessly try the next compatible model (e.g., gemini-2.5-flash) on the SAME key!
                    if (e.healthStatus == GeminiKeyHealthStatus.MODEL_UNAVAILABLE &&
                        !emittedAnyChunk &&
                        !sensitiveToolRan &&
                        modelToTry != modelChain.last()
                    ) {
                        continue
                    }

                    // 2. Streaming dropped / transient 503 / brief network hiccup before output:
                    // Automatically fall back to standard non-streaming :generateContent once ONLY if no sensitive tool ran!
                    val shouldTryNonStreamingFallback = !emittedAnyChunk && !sensitiveToolRan && (
                        e.healthStatus == GeminiKeyHealthStatus.NETWORK_ERROR ||
                            e.healthStatus == GeminiKeyHealthStatus.ERROR ||
                            e.httpStatusCode == 503
                        )
                    if (shouldTryNonStreamingFallback) {
                        delay(400L)
                        try {
                            val fallbackStart = clockMs()
                            val completed = apiClient.generateContentOnce(
                                rawApiKey = rawKey,
                                modelId = modelToTry,
                                prompt = cleanPrompt,
                                config = effectiveConfig,
                                toolExecutor = toolExecutor
                            )
                            val latencyMs = (clockMs() - fallbackStart).coerceAtLeast(1L)
                            keyRepository.recordLiveSuccess(
                                keyId = candidate.id,
                                modelUsed = completed.modelUsed,
                                latencyMs = latencyMs
                            )
                            emit(
                                AiStreamEvent.Chunk(
                                    deltaText = completed.fullText,
                                    accumulatedText = completed.fullText
                                )
                            )
                            emit(
                                completed.copy(
                                    providerName = "Gemini API · ${candidate.label}"
                                )
                            )
                            return@flow
                        } catch (fallbackCancel: CancellationException) {
                            throw fallbackCancel
                        } catch (fallbackErr: DirectGeminiApiException) {
                            lastError = fallbackErr
                            // If fallback hit 404/503 on this model, try next fallback model before rotating key
                            if ((fallbackErr.healthStatus == GeminiKeyHealthStatus.MODEL_UNAVAILABLE ||
                                    fallbackErr.httpStatusCode == 503) &&
                                modelToTry != modelChain.last()
                            ) {
                                continue
                            }
                        }
                    }

                    val activeFailure = lastError ?: e
                    val latencyMs = if (activeFailure.latencyMs > 0L) {
                        activeFailure.latencyMs
                    } else {
                        (clockMs() - attemptStartMs).coerceAtLeast(1L)
                    }
                    keyRepository.recordLiveFailure(
                        keyId = candidate.id,
                        status = activeFailure.healthStatus,
                        quotaStatus = activeFailure.quotaStatus,
                        errorMessage = activeFailure.message,
                        modelUsed = modelToTry,
                        latencyMs = latencyMs,
                        providerRetryAfterSeconds = activeFailure.providerRetryAfterSeconds,
                        isRetryResetEstimated = activeFailure.isRetryResetEstimated
                    )

                    if (activeFailure.healthStatus == GeminiKeyHealthStatus.NETWORK_ERROR) {
                        throw AiServiceException(
                            kind = AiErrorKind.NETWORK_DISCONNECTED,
                            message = ApiKeyRedactor.redact(activeFailure.message, listOf(rawKey)),
                            cause = activeFailure
                        )
                    }

                    if (emittedAnyChunk || sensitiveToolRan) {
                        throw mapToAiServiceException(activeFailure, rawKey)
                    }

                    // Rotate immediately to the next saved Gemini API key
                    rotateToNextKey = true
                    break
                }
            }
            if (rotateToNextKey) continue
        }

        val finalFailure = lastError
        if (finalFailure != null) {
            throw mapToAiServiceException(finalFailure, rawKey = null)
        }
        throw AiServiceException(
            kind = AiErrorKind.QUOTA_EXCEEDED,
            message = "All enabled Gemini API keys failed or hit quota limits. Check Settings → AI Provider → Gemini API Keys."
        )
    }

    internal fun buildModelFallbackChain(requestedModel: String): List<String> =
        resolveModelFallbackChain(
            requestedModel = requestedModel,
            configuredDirect = keyRepository.selectedDirectModel()
        )

    companion object {
        internal fun resolveModelFallbackChain(
            requestedModel: String,
            configuredDirect: String
        ): List<String> {
            val preferredPrimary = when {
                requestedModel == UserPreferences.FLASH_25_GEMINI_MODEL -> DirectGeminiModels.DEFAULT_DIRECT_MODEL
                requestedModel == UserPreferences.DEFAULT_GEMINI_MODEL &&
                    configuredDirect == DirectGeminiModels.FLASH_38_MODEL -> DirectGeminiModels.FLASH_38_MODEL
                requestedModel == UserPreferences.FAST_GEMINI_MODEL &&
                    configuredDirect == DirectGeminiModels.DEFAULT_DIRECT_MODEL -> DirectGeminiModels.FLASH_LITE_MODEL
                requestedModel == UserPreferences.PRO_GEMINI_MODEL &&
                    configuredDirect == DirectGeminiModels.DEFAULT_DIRECT_MODEL -> DirectGeminiModels.PRO_DIRECT_MODEL
                ApiKeyRedactor.isValidModelId(configuredDirect) -> configuredDirect
                else -> DirectGeminiModels.DEFAULT_DIRECT_MODEL
            }

            return linkedSetOf(
                preferredPrimary,
                DirectGeminiModels.DEFAULT_DIRECT_MODEL,
                DirectGeminiModels.LEGACY_FLASH_MODEL
            ).toList()
        }
    }

    private fun mapToAiServiceException(
        e: DirectGeminiApiException,
        rawKey: String?
    ): AiServiceException {
        val kind = when (e.healthStatus) {
            GeminiKeyHealthStatus.QUOTA_EXCEEDED -> AiErrorKind.QUOTA_EXCEEDED
            GeminiKeyHealthStatus.AUTH_ERROR,
            GeminiKeyHealthStatus.MODEL_UNAVAILABLE -> AiErrorKind.INVALID_CONFIGURATION
            GeminiKeyHealthStatus.NETWORK_ERROR -> AiErrorKind.NETWORK_DISCONNECTED
            else -> AiErrorKind.UNKNOWN
        }
        val secrets = if (rawKey != null) listOf(rawKey) else emptyList()
        return AiServiceException(
            kind = kind,
            message = ApiKeyRedactor.redact(e.message, secrets)
                .ifBlank { "Gemini API request failed across all configured keys." },
            cause = e
        )
    }
}
