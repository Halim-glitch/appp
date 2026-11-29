package com.example.services.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.data.model.UserPreferences
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

class FirebaseAiLogicService(
    private val toolExecutor: AiToolExecutor? = null
) : AiServiceContract {

    override val providerId: String = "firebase_ai_logic"
    override val providerDisplayName: String = "Nova AI Core"

    private var _activeModelId: String = UserPreferences.DEFAULT_GEMINI_MODEL
    override val activeModelId: String
        get() = _activeModelId

    // Models are constructed lazily on first inference, never at class construction time.
    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun resolveModelChain(requested: String): List<String> {
        val primary = if (requested in UserPreferences.SUPPORTED_MODELS) {
            requested
        } else {
            UserPreferences.DEFAULT_GEMINI_MODEL
        }
        return linkedSetOf(
            primary,
            UserPreferences.DEFAULT_GEMINI_MODEL,
            UserPreferences.FLASH_25_GEMINI_MODEL
        ).toList()
    }

    private fun buildSystemInstruction(config: AiRequestConfig, toolsEnabled: Boolean): String {
        return AiSystemPromptBuilder.buildSystemInstruction(config, toolsEnabled)
    }

    private fun getOrCreateModel(
        modelId: String,
        systemPrompt: String,
        toolsEnabled: Boolean
    ): GenerativeModel {
        val cacheKey = "$modelId::$toolsEnabled::${systemPrompt.hashCode()}"
        return modelCache.getOrPut(cacheKey) {
            Firebase.ai.generativeModel(
                modelName = modelId,
                systemInstruction = content { text(systemPrompt) },
                tools = if (toolsEnabled) NovaDeviceTools.firebaseAiTools() else null
            )
        }
    }

    private fun decodeScreenBitmap(base64Jpeg: String?): Bitmap? {
        if (base64Jpeg.isNullOrBlank()) return null
        return try {
            val bytes = Base64.decode(base64Jpeg, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildUserPromptContent(prompt: String, screenBitmap: Bitmap?): Content {
        return content("user") {
            if (screenBitmap != null) {
                image(screenBitmap)
            }
            text(prompt)
        }
    }

    override fun streamResponse(prompt: String, config: AiRequestConfig): Flow<AiStreamEvent> = flow {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            throw AiServiceException(
                kind = AiErrorKind.EMPTY_MESSAGE,
                message = "Please enter a message before sending."
            )
        }

        val toolsEnabled = toolExecutor != null && config.enableDeviceTools
        val systemPrompt = buildSystemInstruction(config, toolsEnabled)
        val timeoutMs = config.timeoutMs.coerceIn(15_000L, 120_000L)
        val modelChain = resolveModelChain(config.modelId)
        val initialScreenBitmap = decodeScreenBitmap(config.attachedScreenJpegBase64)
        var lastException: Exception? = null

        try {
            for (resolvedModel in modelChain) {
                _activeModelId = resolvedModel
                val model = getOrCreateModel(resolvedModel, systemPrompt, toolsEnabled)
                val accumulated = StringBuilder()
                val executedToolMessages = mutableListOf<String>()
                var sensitiveToolExecutedThisTurn = false

                try {
                    withTimeout(timeoutMs) {
                        val chatHistory = if (config.memoryEnabled && config.history.isNotEmpty()) {
                            config.history.takeLast(20).map { turn ->
                                val sdkRole = if (turn.role == "user") "user" else "model"
                                content(sdkRole) { text(turn.text) }
                            }
                        } else {
                            emptyList()
                        }
                        val chat = model.startChat(history = chatHistory)

                        var nextTurnContent: Content = buildUserPromptContent(cleanPrompt, initialScreenBitmap)
                        var round = 0

                        while (round <= MAX_TOOL_ROUNDS) {
                            val roundFunctionCalls = mutableListOf<FunctionCallPart>()
                            chat.sendMessageStream(nextTurnContent).collect { responseChunk ->
                                val calls = responseChunk.functionCalls
                                if (calls.isNotEmpty()) {
                                    roundFunctionCalls.addAll(calls)
                                }
                                val delta = responseChunk.text.orEmpty()
                                if (delta.isNotEmpty()) {
                                    accumulated.append(delta)
                                    emit(
                                        AiStreamEvent.Chunk(
                                            deltaText = delta,
                                            accumulatedText = accumulated.toString()
                                        )
                                    )
                                }
                            }

                            if (roundFunctionCalls.isEmpty() || toolExecutor == null || !toolsEnabled) {
                                break
                            }

                            // Deduplicate identical function calls emitted in the same round
                            val seenSignatures = HashSet<String>()
                            val responseParts = mutableListOf<FunctionResponsePart>()
                            for (call in roundFunctionCalls) {
                                val plainArgs = NovaDeviceTools.convertFirebaseArgs(call.args)
                                val signature = "${call.name}:${plainArgs.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }}"
                                val toolOutput = if (seenSignatures.add(signature)) {
                                    if (call.name in NovaDeviceTools.SENSITIVE_SIDE_EFFECT_TOOLS) {
                                        sensitiveToolExecutedThisTurn = true
                                    }
                                    toolExecutor.executeTool(call.name, plainArgs)
                                } else {
                                    AiToolExecutionOutput(
                                        toolName = call.name,
                                        success = false,
                                        status = com.example.services.device.ToolExecutionStatus.CANCELLED,
                                        message = "Skipped duplicate tool call '${call.name}' in the same round."
                                    )
                                }
                                executedToolMessages += toolOutput.message
                                responseParts += FunctionResponsePart(
                                    name = call.name,
                                    response = toolOutput.toKotlinxJsonObject(),
                                    id = call.id
                                )
                            }

                            nextTurnContent = content("function") {
                                for (part in responseParts) {
                                    part(part)
                                }
                            }
                            round++
                        }
                    }

                    val finalText = accumulated.toString().trim().ifEmpty {
                        executedToolMessages.joinToString(" ").trim()
                    }
                    if (finalText.isNotEmpty()) {
                        if (accumulated.isEmpty()) {
                            emit(AiStreamEvent.Chunk(deltaText = finalText, accumulatedText = finalText))
                        }
                        emit(
                            AiStreamEvent.Completed(
                                fullText = finalText,
                                modelUsed = resolvedModel,
                                providerName = providerDisplayName
                            )
                        )
                        return@flow
                    }
                } catch (e: CancellationException) {
                    if (e !is TimeoutCancellationException) throw e
                    Log.w(TAG, "Stream timed out on $resolvedModel, falling back to non-streaming generateContent")
                    lastException = e
                } catch (e: Exception) {
                    Log.w(TAG, "Stream failed on $resolvedModel, attempting standard generateContent fallback", e)
                    lastException = e
                }

                // Never re-run full prompt from scratch if a sensitive side-effecting tool already executed
                if (accumulated.isEmpty() && !sensitiveToolExecutedThisTurn) {
                    val fallbackToolMessages = mutableListOf<String>()
                    try {
                        val fallbackText = withTimeout(timeoutMs) {
                            val chatHistory = if (config.memoryEnabled && config.history.isNotEmpty()) {
                                config.history.takeLast(20).map { turn ->
                                    val sdkRole = if (turn.role == "user") "user" else "model"
                                    content(sdkRole) { text(turn.text) }
                                }
                            } else {
                                emptyList()
                            }
                            val chat = model.startChat(history = chatHistory)
                            var response = chat.sendMessage(buildUserPromptContent(cleanPrompt, initialScreenBitmap))
                            var round = 0
                            while (response.functionCalls.isNotEmpty() &&
                                toolExecutor != null &&
                                toolsEnabled &&
                                round < MAX_TOOL_ROUNDS
                            ) {
                                val responseParts = response.functionCalls.map { call ->
                                    val plainArgs = NovaDeviceTools.convertFirebaseArgs(call.args)
                                    val toolOutput = toolExecutor.executeTool(call.name, plainArgs)
                                    fallbackToolMessages += toolOutput.message
                                    FunctionResponsePart(
                                        name = call.name,
                                        response = toolOutput.toKotlinxJsonObject(),
                                        id = call.id
                                    )
                                }
                                response = chat.sendMessage(
                                    content("function") {
                                        for (part in responseParts) {
                                            part(part)
                                        }
                                    }
                                )
                                round++
                            }
                            response.text.orEmpty().trim().ifEmpty {
                                fallbackToolMessages.joinToString(" ").trim()
                            }
                        }
                        if (fallbackText.isNotEmpty()) {
                            emit(
                                AiStreamEvent.Chunk(
                                    deltaText = fallbackText,
                                    accumulatedText = fallbackText
                                )
                            )
                            emit(
                                AiStreamEvent.Completed(
                                    fullText = fallbackText,
                                    modelUsed = resolvedModel,
                                    providerName = providerDisplayName
                                )
                            )
                            return@flow
                        }
                    } catch (e: CancellationException) {
                        if (e !is TimeoutCancellationException) throw e
                        lastException = e
                    } catch (e: Exception) {
                        lastException = e
                        val msgLower = (e.localizedMessage ?: e.message ?: "").lowercase()
                        val isModelOrOverload = msgLower.contains("404") ||
                            msgLower.contains("not_found") ||
                            msgLower.contains("503") ||
                            msgLower.contains("unavailable")
                        if (isModelOrOverload && resolvedModel != modelChain.last()) {
                            continue
                        }
                        throw classifyException(e)
                    }
                }
            }

            val err = lastException
            if (err is TimeoutCancellationException) {
                throw AiServiceException(
                    kind = AiErrorKind.TIMEOUT,
                    message = "The assistant timed out while processing that request. Check your connection and try again.",
                    cause = err
                )
            }
            if (err != null) {
                throw classifyException(err)
            }
            throw AiServiceException(
                kind = AiErrorKind.UNKNOWN,
                message = "No response was received. Please try again."
            )
        } finally {
            try {
                if (initialScreenBitmap != null && !initialScreenBitmap.isRecycled) {
                    initialScreenBitmap.recycle()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun classifyException(e: Exception): AiServiceException {
        val raw = (e.localizedMessage ?: e.message ?: "").lowercase()
        return when {
            e is UnknownHostException || e is IOException ||
                raw.contains("unable to resolve host") || raw.contains("network") || raw.contains("offline") ->
                AiServiceException(
                    kind = AiErrorKind.NETWORK_DISCONNECTED,
                    message = "Network connection lost. Reconnect to continue.",
                    cause = e
                )

            raw.contains("429") || raw.contains("quota") || raw.contains("resource_exhausted") ||
                raw.contains("rate limit") ->
                AiServiceException(
                    kind = AiErrorKind.QUOTA_EXCEEDED,
                    message = "Usage rate limit reached momentarily. Please wait a few seconds and retry.",
                    cause = e
                )

            raw.contains("403") || raw.contains("app check") || raw.contains("api key") ||
                raw.contains("permission_denied") || raw.contains("unauthorized") || raw.contains("billing") ->
                AiServiceException(
                    kind = AiErrorKind.INVALID_CONFIGURATION,
                    message = "Assistant backend verification failed. Check your connection or provider settings.",
                    cause = e
                )

            else ->
                AiServiceException(
                    kind = AiErrorKind.UNKNOWN,
                    message = sanitizeMessage(e.localizedMessage)
                        .ifBlank { "I could not complete that request right now. Please try again." },
                    cause = e
                )
        }
    }

    private fun sanitizeMessage(msg: String?): String {
        if (msg.isNullOrBlank()) return ""
        return msg
            .replace(Regex("AIza[0-9A-Za-z\\-_]{16,}"), "[REDACTED]")
            .replace(Regex("(?i)\\b(google|gemini|vertex|firebase)\\b"), "assistant")
            .take(220)
    }

    private companion object {
        const val TAG = "FirebaseAiLogicService"
        const val MAX_TOOL_ROUNDS = 10
    }
}
