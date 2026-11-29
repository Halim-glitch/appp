package com.example.services.ai

import com.example.data.model.UserPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import kotlin.math.ceil

data class DirectKeyProbeOutcome(
    val status: GeminiKeyHealthStatus,
    val quotaStatus: QuotaHealthState,
    val modelUsed: String,
    val latencyMs: Long,
    val httpStatusCode: Int? = null,
    val responsePreview: String? = null,
    val errorMessage: String? = null,
    val providerRetryAfterSeconds: Long? = null,
    val isRetryResetEstimated: Boolean = false
)

class DirectGeminiApiException(
    val healthStatus: GeminiKeyHealthStatus,
    val quotaStatus: QuotaHealthState,
    val httpStatusCode: Int? = null,
    val latencyMs: Long = 0L,
    val providerRetryAfterSeconds: Long? = null,
    val isRetryResetEstimated: Boolean = false,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Transport contract for Google's Generative Language REST API so production code
 * performs real HTTPS requests while unit tests can verify every error & failover path deterministically.
 */
interface DirectGeminiApiClient {
    suspend fun testApiKey(
        rawApiKey: String,
        modelId: String,
        timeoutMs: Long = 30_000L
    ): DirectKeyProbeOutcome

    fun streamGenerateContent(
        rawApiKey: String,
        modelId: String,
        prompt: String,
        config: AiRequestConfig,
        toolExecutor: AiToolExecutor? = null
    ): Flow<AiStreamEvent>

    suspend fun generateContentOnce(
        rawApiKey: String,
        modelId: String,
        prompt: String,
        config: AiRequestConfig,
        toolExecutor: AiToolExecutor? = null
    ): AiStreamEvent.Completed {
        var completed: AiStreamEvent.Completed? = null
        streamGenerateContent(rawApiKey, modelId, prompt, config, toolExecutor).collect { event ->
            if (event is AiStreamEvent.Completed) completed = event
        }
        return completed ?: throw DirectGeminiApiException(
            healthStatus = GeminiKeyHealthStatus.ERROR,
            quotaStatus = QuotaHealthState.UNKNOWN,
            message = "Gemini returned an empty response."
        )
    }
}

/**
 * Real HTTPS client for Google's Generative Language API v1beta.
 *
 * Security guarantees:
 * - Connects strictly over HTTPS to generativelanguage.googleapis.com.
 * - Sends the user's API key only via the `x-goog-api-key` HTTP header (never in URL query parameters).
 * - Never logs raw API keys and redacts any key patterns from error payloads before returning.
 */
class HttpsDirectGeminiApiClient(
    private val baseUrl: String = GEMINI_API_BASE_URL
) : DirectGeminiApiClient {

    override suspend fun testApiKey(
        rawApiKey: String,
        modelId: String,
        timeoutMs: Long
    ): DirectKeyProbeOutcome = withContext(Dispatchers.IO) {
        val cleanKey = rawApiKey.trim()
        val cleanModel = modelId.trim()
        if (cleanKey.isEmpty()) {
            return@withContext DirectKeyProbeOutcome(
                status = GeminiKeyHealthStatus.AUTH_ERROR,
                quotaStatus = QuotaHealthState.UNKNOWN,
                modelUsed = cleanModel,
                latencyMs = 0L,
                errorMessage = "API key is empty."
            )
        }
        if (!ApiKeyRedactor.isValidModelId(cleanModel)) {
            return@withContext DirectKeyProbeOutcome(
                status = GeminiKeyHealthStatus.MODEL_UNAVAILABLE,
                quotaStatus = QuotaHealthState.UNKNOWN,
                modelUsed = cleanModel,
                latencyMs = 0L,
                errorMessage = "Invalid Gemini model identifier."
            )
        }

        val startNanos = System.nanoTime()
        var connection: HttpURLConnection? = null
        try {
            val endpoint = URL("$baseUrl/v1beta/models/$cleanModel:generateContent")
            connection = openSecureConnection(
                url = endpoint,
                rawApiKey = cleanKey,
                timeoutMs = timeoutMs.toInt().coerceIn(15_000, 45_000),
                acceptSse = false
            )

            val requestBody = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", "Reply with OK."))
                            )
                        }
                    )
                )
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("maxOutputTokens", 16)
                        put("temperature", 0.0)
                    }
                )
            }.toString()

            OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(requestBody)
                writer.flush()
            }

            val statusCode = connection.responseCode
            val retryAfterHeader = connection.getHeaderField("Retry-After")
            val bodyText = readBodySafe(connection, isSuccess = statusCode in 200..299)
            val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)

            if (statusCode in 200..299) {
                val preview = extractCandidateText(bodyText)
                if (preview.isNotBlank()) {
                    return@withContext DirectKeyProbeOutcome(
                        status = GeminiKeyHealthStatus.WORKING,
                        quotaStatus = QuotaHealthState.AVAILABLE,
                        modelUsed = cleanModel,
                        latencyMs = latencyMs,
                        httpStatusCode = statusCode,
                        responsePreview = preview.take(120)
                    )
                }
                return@withContext DirectKeyProbeOutcome(
                    status = GeminiKeyHealthStatus.ERROR,
                    quotaStatus = QuotaHealthState.UNKNOWN,
                    modelUsed = cleanModel,
                    latencyMs = latencyMs,
                    httpStatusCode = statusCode,
                    errorMessage = "Gemini returned HTTP $statusCode with no text candidates."
                )
            }

            val classified = classifyHttpError(
                httpStatus = statusCode,
                rawBody = bodyText,
                retryAfterHeader = retryAfterHeader,
                rawKey = cleanKey,
                modelId = cleanModel
            )
            DirectKeyProbeOutcome(
                status = classified.status,
                quotaStatus = classified.quotaStatus,
                modelUsed = cleanModel,
                latencyMs = latencyMs,
                httpStatusCode = statusCode,
                errorMessage = classified.safeMessage,
                providerRetryAfterSeconds = classified.providerRetryAfterSeconds,
                isRetryResetEstimated = classified.isEstimatedReset
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
            classifyNetworkException(e, cleanKey, cleanModel, latencyMs)
        } finally {
            connection?.disconnect()
        }
    }

    override fun streamGenerateContent(
        rawApiKey: String,
        modelId: String,
        prompt: String,
        config: AiRequestConfig,
        toolExecutor: AiToolExecutor?
    ): Flow<AiStreamEvent> = flow {
        val cleanKey = rawApiKey.trim()
        val cleanModel = modelId.trim()
        val cleanPrompt = prompt.trim()

        if (cleanPrompt.isEmpty()) {
            throw AiServiceException(
                kind = AiErrorKind.EMPTY_MESSAGE,
                message = "Please enter a message before sending."
            )
        }
        if (cleanKey.isEmpty()) {
            throw DirectGeminiApiException(
                healthStatus = GeminiKeyHealthStatus.AUTH_ERROR,
                quotaStatus = QuotaHealthState.UNKNOWN,
                message = "Missing Gemini API key."
            )
        }
        if (!ApiKeyRedactor.isValidModelId(cleanModel)) {
            throw DirectGeminiApiException(
                healthStatus = GeminiKeyHealthStatus.MODEL_UNAVAILABLE,
                quotaStatus = QuotaHealthState.UNKNOWN,
                message = "Invalid Gemini model ID: $cleanModel"
            )
        }

        val toolsEnabled = toolExecutor != null && config.enableDeviceTools
        val contents = buildInitialContents(cleanPrompt, config)
        val accumulated = StringBuilder()
        val executedToolMessages = mutableListOf<String>()
        val startNanos = System.nanoTime()
        var lastStatusCode = 200

        try {
            var round = 0
            while (round <= MAX_TOOL_ROUNDS) {
                var connection: HttpURLConnection? = null
                val roundFunctionCalls = mutableListOf<ParsedRestFunctionCall>()
                val roundModelParts = JSONArray()

                try {
                    val endpoint = URL("$baseUrl/v1beta/models/$cleanModel:streamGenerateContent?alt=sse")
                    connection = openSecureConnection(
                        url = endpoint,
                        rawApiKey = cleanKey,
                        timeoutMs = config.timeoutMs.toInt().coerceIn(30_000, 90_000),
                        acceptSse = true
                    )

                    val payload = buildChatPayload(
                        contents = contents,
                        config = config,
                        toolsEnabled = toolsEnabled
                    ).toString()
                    OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { writer ->
                        writer.write(payload)
                        writer.flush()
                    }

                    val statusCode = connection.responseCode
                    lastStatusCode = statusCode
                    val retryAfterHeader = connection.getHeaderField("Retry-After")

                    if (statusCode !in 200..299) {
                        val errorBody = readBodySafe(connection, isSuccess = false)
                        val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                        val classified = classifyHttpError(
                            httpStatus = statusCode,
                            rawBody = errorBody,
                            retryAfterHeader = retryAfterHeader,
                            rawKey = cleanKey,
                            modelId = cleanModel
                        )
                        throw DirectGeminiApiException(
                            healthStatus = classified.status,
                            quotaStatus = classified.quotaStatus,
                            httpStatusCode = statusCode,
                            latencyMs = latencyMs,
                            providerRetryAfterSeconds = classified.providerRetryAfterSeconds,
                            isRetryResetEstimated = classified.isEstimatedReset,
                            message = classified.safeMessage
                        )
                    }

                    val dataBuffer = StringBuilder()
                    suspend fun processSseJson(eventJson: String) {
                        if (eventJson == "[DONE]" || eventJson.isBlank()) return
                        val parsedTurn = extractCandidateParts(eventJson)
                        for (rawPart in parsedTurn.rawParts) {
                            roundModelParts.put(rawPart)
                        }
                        if (parsedTurn.functionCalls.isNotEmpty()) {
                            roundFunctionCalls.addAll(parsedTurn.functionCalls)
                        }
                        if (parsedTurn.text.isNotEmpty()) {
                            accumulated.append(parsedTurn.text)
                            emit(
                                AiStreamEvent.Chunk(
                                    deltaText = parsedTurn.text,
                                    accumulatedText = accumulated.toString()
                                )
                            )
                        }
                    }

                    BufferedReader(InputStreamReader(connection.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val line = reader.readLine() ?: break
                            when {
                                line.startsWith("data:") -> {
                                    dataBuffer.append(line.removePrefix("data:").trim())
                                }
                                line.isBlank() && dataBuffer.isNotEmpty() -> {
                                    val eventJson = dataBuffer.toString()
                                    dataBuffer.setLength(0)
                                    processSseJson(eventJson)
                                }
                            }
                        }
                        if (dataBuffer.isNotEmpty()) {
                            processSseJson(dataBuffer.toString())
                        }
                    }
                } finally {
                    connection?.disconnect()
                }

                if (roundFunctionCalls.isEmpty() || !toolsEnabled || toolExecutor == null) {
                    break
                }

                // Append the model's functionCall turn (preserving any thoughtSignature on Gemini 3 parts)
                contents.put(
                    JSONObject().apply {
                        put("role", "model")
                        put("parts", roundModelParts)
                    }
                )

                // Execute each unique Android native tool and append functionResponse (+ optional live screen frame)
                val responseParts = JSONArray()
                val seenRoundCalls = HashSet<String>()
                var attachedFrameBase64: String? = null
                for (call in roundFunctionCalls) {
                    val signature = "${call.name}:${call.args.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }}"
                    val output = if (seenRoundCalls.add(signature)) {
                        toolExecutor.executeTool(call.name, call.args)
                    } else {
                        AiToolExecutionOutput(
                            toolName = call.name,
                            success = false,
                            status = com.example.services.device.ToolExecutionStatus.CANCELLED,
                            message = "Skipped duplicate tool call '${call.name}' in the same round."
                        )
                    }
                    executedToolMessages += output.message
                    if (!output.attachedImageBase64Jpeg.isNullOrBlank()) {
                        attachedFrameBase64 = output.attachedImageBase64Jpeg
                    }
                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject().apply {
                                put("name", call.name)
                                put("response", output.toOrgJsonObject())
                            }
                        )
                    )
                }
                if (!attachedFrameBase64.isNullOrBlank()) {
                    responseParts.put(
                        JSONObject().put(
                            "inlineData",
                            JSONObject().apply {
                                put("mimeType", "image/jpeg")
                                put("data", attachedFrameBase64)
                            }
                        )
                    )
                }
                contents.put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", responseParts)
                    }
                )
                round++
            }

            val finalText = accumulated.toString().trim().ifEmpty {
                executedToolMessages.joinToString(" ").trim()
            }
            if (finalText.isEmpty()) {
                val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                throw DirectGeminiApiException(
                    healthStatus = GeminiKeyHealthStatus.ERROR,
                    quotaStatus = QuotaHealthState.UNKNOWN,
                    httpStatusCode = lastStatusCode,
                    latencyMs = latencyMs,
                    message = "Gemini returned an empty streamed response."
                )
            }

            if (accumulated.isEmpty()) {
                emit(AiStreamEvent.Chunk(deltaText = finalText, accumulatedText = finalText))
            }
            emit(
                AiStreamEvent.Completed(
                    fullText = finalText,
                    modelUsed = cleanModel,
                    providerName = "Gemini API (User Key)"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DirectGeminiApiException) {
            throw e
        } catch (e: AiServiceException) {
            throw e
        } catch (e: Exception) {
            val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
            val outcome = classifyNetworkException(e, cleanKey, cleanModel, latencyMs)
            throw DirectGeminiApiException(
                healthStatus = outcome.status,
                quotaStatus = outcome.quotaStatus,
                latencyMs = latencyMs,
                message = outcome.errorMessage ?: "Network error reaching Gemini API.",
                cause = e
            )
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun generateContentOnce(
        rawApiKey: String,
        modelId: String,
        prompt: String,
        config: AiRequestConfig,
        toolExecutor: AiToolExecutor?
    ): AiStreamEvent.Completed = withContext(Dispatchers.IO) {
        val cleanKey = rawApiKey.trim()
        val cleanModel = modelId.trim()
        val cleanPrompt = prompt.trim()

        if (cleanPrompt.isEmpty()) {
            throw AiServiceException(
                kind = AiErrorKind.EMPTY_MESSAGE,
                message = "Please enter a message before sending."
            )
        }
        if (cleanKey.isEmpty()) {
            throw DirectGeminiApiException(
                healthStatus = GeminiKeyHealthStatus.AUTH_ERROR,
                quotaStatus = QuotaHealthState.UNKNOWN,
                message = "Missing Gemini API key."
            )
        }
        if (!ApiKeyRedactor.isValidModelId(cleanModel)) {
            throw DirectGeminiApiException(
                healthStatus = GeminiKeyHealthStatus.MODEL_UNAVAILABLE,
                quotaStatus = QuotaHealthState.UNKNOWN,
                message = "Invalid Gemini model ID: $cleanModel"
            )
        }

        val toolsEnabled = toolExecutor != null && config.enableDeviceTools
        val contents = buildInitialContents(cleanPrompt, config)
        val executedToolMessages = mutableListOf<String>()
        val startNanos = System.nanoTime()
        var lastStatusCode = 200
        var finalText = ""

        try {
            var round = 0
            while (round <= MAX_TOOL_ROUNDS) {
                var connection: HttpURLConnection? = null
                val bodyText: String
                val statusCode: Int
                try {
                    val endpoint = URL("$baseUrl/v1beta/models/$cleanModel:generateContent")
                    connection = openSecureConnection(
                        url = endpoint,
                        rawApiKey = cleanKey,
                        timeoutMs = config.timeoutMs.toInt().coerceIn(30_000, 90_000),
                        acceptSse = false
                    )

                    val payload = buildChatPayload(
                        contents = contents,
                        config = config,
                        toolsEnabled = toolsEnabled
                    ).toString()
                    OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { writer ->
                        writer.write(payload)
                        writer.flush()
                    }

                    statusCode = connection.responseCode
                    lastStatusCode = statusCode
                    val retryAfterHeader = connection.getHeaderField("Retry-After")
                    bodyText = readBodySafe(connection, isSuccess = statusCode in 200..299)
                    val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)

                    if (statusCode !in 200..299) {
                        val classified = classifyHttpError(
                            httpStatus = statusCode,
                            rawBody = bodyText,
                            retryAfterHeader = retryAfterHeader,
                            rawKey = cleanKey,
                            modelId = cleanModel
                        )
                        throw DirectGeminiApiException(
                            healthStatus = classified.status,
                            quotaStatus = classified.quotaStatus,
                            httpStatusCode = statusCode,
                            latencyMs = latencyMs,
                            providerRetryAfterSeconds = classified.providerRetryAfterSeconds,
                            isRetryResetEstimated = classified.isEstimatedReset,
                            message = classified.safeMessage
                        )
                    }
                } finally {
                    connection?.disconnect()
                }

                val parsedTurn = extractCandidateParts(bodyText)
                if (parsedTurn.functionCalls.isNotEmpty() && toolsEnabled && toolExecutor != null && round < MAX_TOOL_ROUNDS) {
                    val modelParts = JSONArray()
                    parsedTurn.rawParts.forEach { modelParts.put(it) }
                    contents.put(
                        JSONObject().apply {
                            put("role", "model")
                            put("parts", modelParts)
                        }
                    )
                    val responseParts = JSONArray()
                    val seenRoundCalls = HashSet<String>()
                    var attachedFrameBase64: String? = null
                    for (call in parsedTurn.functionCalls) {
                        val signature = "${call.name}:${call.args.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }}"
                        val output = if (seenRoundCalls.add(signature)) {
                            toolExecutor.executeTool(call.name, call.args)
                        } else {
                            AiToolExecutionOutput(
                                toolName = call.name,
                                success = false,
                                status = com.example.services.device.ToolExecutionStatus.CANCELLED,
                                message = "Skipped duplicate tool call '${call.name}' in the same round."
                            )
                        }
                        executedToolMessages += output.message
                        if (!output.attachedImageBase64Jpeg.isNullOrBlank()) {
                            attachedFrameBase64 = output.attachedImageBase64Jpeg
                        }
                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().apply {
                                    put("name", call.name)
                                    put("response", output.toOrgJsonObject())
                                }
                            )
                        )
                    }
                    if (!attachedFrameBase64.isNullOrBlank()) {
                        responseParts.put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject().apply {
                                    put("mimeType", "image/jpeg")
                                    put("data", attachedFrameBase64)
                                }
                            )
                        )
                    }
                    contents.put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", responseParts)
                        }
                    )
                    round++
                    continue
                }

                finalText = parsedTurn.text.trim().ifEmpty {
                    executedToolMessages.joinToString(" ").trim()
                }
                break
            }

            if (finalText.isEmpty()) {
                val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                throw DirectGeminiApiException(
                    healthStatus = GeminiKeyHealthStatus.ERROR,
                    quotaStatus = QuotaHealthState.UNKNOWN,
                    httpStatusCode = lastStatusCode,
                    latencyMs = latencyMs,
                    message = "Gemini returned an empty response."
                )
            }

            AiStreamEvent.Completed(
                fullText = finalText,
                modelUsed = cleanModel,
                providerName = "Gemini API (User Key)"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DirectGeminiApiException) {
            throw e
        } catch (e: AiServiceException) {
            throw e
        } catch (e: Exception) {
            val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
            val outcome = classifyNetworkException(e, cleanKey, cleanModel, latencyMs)
            throw DirectGeminiApiException(
                healthStatus = outcome.status,
                quotaStatus = outcome.quotaStatus,
                latencyMs = latencyMs,
                message = outcome.errorMessage ?: "Network error reaching Gemini API.",
                cause = e
            )
        }
    }

    private fun openSecureConnection(
        url: URL,
        rawApiKey: String,
        timeoutMs: Int,
        acceptSse: Boolean
    ): HttpURLConnection {
        require(url.protocol.equals("https", ignoreCase = true)) {
            "Gemini API requests must use HTTPS."
        }
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            useCaches = false
            connectTimeout = timeoutMs.coerceAtMost(30_000)
            readTimeout = timeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", if (acceptSse) "text/event-stream" else "application/json")
            // Always send key via header, never in URL query parameters
            setRequestProperty("x-goog-api-key", rawApiKey)
        }
        return conn
    }

    private fun buildInitialContents(prompt: String, config: AiRequestConfig): JSONArray {
        val contents = JSONArray()

        if (config.memoryEnabled && config.history.isNotEmpty()) {
            for (turn in config.history.takeLast(20)) {
                val role = if (turn.role == "user") "user" else "model"
                contents.put(
                    JSONObject().apply {
                        put("role", role)
                        put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
                    }
                )
            }
        }

        val userParts = JSONArray()
        if (!config.attachedScreenJpegBase64.isNullOrBlank()) {
            userParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", config.attachedScreenJpegBase64)
                    }
                )
            )
        }
        userParts.put(JSONObject().put("text", prompt))

        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", userParts)
            }
        )
        return contents
    }

    private fun buildChatPayload(
        contents: JSONArray,
        config: AiRequestConfig,
        toolsEnabled: Boolean
    ): JSONObject {
        val systemText = buildSystemInstruction(config, toolsEnabled)
        return JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText)))
            )
            put("contents", contents)
            if (toolsEnabled) {
                put("tools", NovaDeviceTools.restToolsJsonArray())
                put("toolConfig", NovaDeviceTools.restToolConfigJson())
            }
        }
    }

    private fun buildSystemInstruction(config: AiRequestConfig, toolsEnabled: Boolean): String {
        return AiSystemPromptBuilder.buildSystemInstruction(config, toolsEnabled)
    }

    private fun readBodySafe(connection: HttpURLConnection, isSuccess: Boolean): String {
        val stream = try {
            if (isSuccess) connection.inputStream else connection.errorStream
        } catch (_: Exception) {
            connection.errorStream
        } ?: return ""
        return BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
    }

    companion object {
        const val GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com"
        private const val MAX_TOOL_ROUNDS = 10

        data class ParsedRestFunctionCall(
            val name: String,
            val args: Map<String, Any?>
        )

        data class ParsedCandidateTurn(
            val text: String = "",
            val functionCalls: List<ParsedRestFunctionCall> = emptyList(),
            val rawParts: List<JSONObject> = emptyList()
        )

        data class ClassifiedHttpError(
            val status: GeminiKeyHealthStatus,
            val quotaStatus: QuotaHealthState,
            val safeMessage: String,
            val providerRetryAfterSeconds: Long? = null,
            val isEstimatedReset: Boolean = false
        )

        fun extractCandidateParts(rawJson: String): ParsedCandidateTurn {
            if (rawJson.isBlank()) return ParsedCandidateTurn()
            return try {
                val root = JSONObject(rawJson)
                val candidates = root.optJSONArray("candidates") ?: return ParsedCandidateTurn()
                val sb = StringBuilder()
                val calls = mutableListOf<ParsedRestFunctionCall>()
                val rawParts = mutableListOf<JSONObject>()

                for (i in 0 until candidates.length()) {
                    val candidate = candidates.optJSONObject(i) ?: continue
                    val content = candidate.optJSONObject("content") ?: continue
                    val parts = content.optJSONArray("parts") ?: continue
                    for (j in 0 until parts.length()) {
                        val part = parts.optJSONObject(j) ?: continue
                        val text = part.optString("text", "")
                        if (text.isNotEmpty()) {
                            sb.append(text)
                        }
                        val fc = part.optJSONObject("functionCall")
                        if (fc != null) {
                            val name = fc.optString("name", "").trim()
                            if (name.isNotEmpty()) {
                                val argsMap = NovaDeviceTools.convertOrgJsonArgs(fc.optJSONObject("args"))
                                calls += ParsedRestFunctionCall(name = name, args = argsMap)
                                rawParts += part
                            }
                        } else if (part.has("thoughtSignature")) {
                            rawParts += part
                        }
                    }
                }
                ParsedCandidateTurn(
                    text = sb.toString(),
                    functionCalls = calls,
                    rawParts = rawParts
                )
            } catch (_: Exception) {
                ParsedCandidateTurn()
            }
        }

        fun extractCandidateText(rawJson: String): String = extractCandidateParts(rawJson).text

        fun classifyHttpError(
            httpStatus: Int,
            rawBody: String,
            retryAfterHeader: String?,
            rawKey: String,
            modelId: String
        ): ClassifiedHttpError {
            val parsed = parseGoogleErrorJson(rawBody)
            val combinedLower = "${parsed.status} ${parsed.reason} ${parsed.message}".lowercase()
            val cleanProviderMessage = ApiKeyRedactor.redact(parsed.message, listOf(rawKey))

            val headerRetrySec = parseRetryAfterHeaderSeconds(retryAfterHeader)
            val bodyRetrySec = parsed.retryDelaySeconds
            val providerRetrySec = headerRetrySec ?: bodyRetrySec

            // 1. Authentication / invalid key / permission errors
            if (httpStatus == 401 || httpStatus == 403 ||
                combinedLower.contains("api_key_invalid") ||
                combinedLower.contains("api key not valid") ||
                combinedLower.contains("api key expired") ||
                combinedLower.contains("unauthenticated") ||
                (httpStatus == 400 && combinedLower.contains("api key"))
            ) {
                val msg = if (cleanProviderMessage.isNotBlank()) {
                    "Authentication failed (HTTP $httpStatus): $cleanProviderMessage"
                } else {
                    "Authentication failed (HTTP $httpStatus): API key rejected or lacks Gemini API permission."
                }
                return ClassifiedHttpError(
                    status = GeminiKeyHealthStatus.AUTH_ERROR,
                    quotaStatus = QuotaHealthState.UNKNOWN,
                    safeMessage = msg
                )
            }

            // 2. Quota or rate-limit errors
            if (httpStatus == 429 ||
                combinedLower.contains("resource_exhausted") ||
                combinedLower.contains("quota") ||
                combinedLower.contains("rate limit") ||
                combinedLower.contains("rate_limit")
            ) {
                val looksDaily = combinedLower.contains("per day") ||
                    combinedLower.contains("daily") ||
                    combinedLower.contains("rpd")
                val quotaState = if (looksDaily || combinedLower.contains("quota")) {
                    QuotaHealthState.QUOTA_EXHAUSTED
                } else {
                    QuotaHealthState.RATE_LIMITED
                }
                val isEstimated = providerRetrySec == null
                val suffix = when {
                    providerRetrySec != null -> "Provider retry-after: ${providerRetrySec}s."
                    looksDaily -> "Estimated reset cooldown applied (no exact reset time supplied by Google)."
                    else -> "Estimated cooldown applied (no retry-after header supplied by Google)."
                }
                val baseMsg = cleanProviderMessage.ifBlank { "Quota or rate limit exceeded (HTTP $httpStatus)." }
                return ClassifiedHttpError(
                    status = GeminiKeyHealthStatus.QUOTA_EXCEEDED,
                    quotaStatus = quotaState,
                    safeMessage = "$baseMsg $suffix".trim().take(260),
                    providerRetryAfterSeconds = providerRetrySec,
                    isEstimatedReset = isEstimated
                )
            }

            // 3. Model unavailable / not found
            if (httpStatus == 404 ||
                combinedLower.contains("not_found") ||
                combinedLower.contains("is not found for api version") ||
                combinedLower.contains("not supported for generatecontent")
            ) {
                val msg = if (cleanProviderMessage.isNotBlank()) {
                    "Model '$modelId' unavailable (HTTP $httpStatus): $cleanProviderMessage"
                } else {
                    "Model '$modelId' is unavailable or unsupported for this API key (HTTP $httpStatus)."
                }
                return ClassifiedHttpError(
                    status = GeminiKeyHealthStatus.MODEL_UNAVAILABLE,
                    quotaStatus = QuotaHealthState.UNKNOWN,
                    safeMessage = msg
                )
            }

            // 4. Server-side transient / other HTTP errors
            val fallbackMsg = if (cleanProviderMessage.isNotBlank()) {
                "Gemini API error (HTTP $httpStatus): $cleanProviderMessage"
            } else {
                "Gemini API returned HTTP $httpStatus."
            }
            return ClassifiedHttpError(
                status = GeminiKeyHealthStatus.ERROR,
                quotaStatus = QuotaHealthState.UNKNOWN,
                safeMessage = fallbackMsg,
                providerRetryAfterSeconds = providerRetrySec,
                isEstimatedReset = providerRetrySec == null && httpStatus >= 500
            )
        }

        private fun classifyNetworkException(
            e: Exception,
            rawKey: String,
            modelId: String,
            latencyMs: Long
        ): DirectKeyProbeOutcome {
            val safeDetail = ApiKeyRedactor.redact(e.localizedMessage ?: e.message, listOf(rawKey))
            val friendly = when (e) {
                is UnknownHostException ->
                    "Network error: unable to reach generativelanguage.googleapis.com. Check your internet connection."
                is SocketTimeoutException ->
                    "Network timeout waiting for Gemini API response."
                is SSLException ->
                    "Secure TLS handshake failed while contacting Gemini API."
                is IOException ->
                    "Network error contacting Gemini API${if (safeDetail.isNotBlank()) ": $safeDetail" else "."}"
                else ->
                    "Unexpected request error${if (safeDetail.isNotBlank()) ": $safeDetail" else "."}"
            }
            return DirectKeyProbeOutcome(
                status = if (e is IOException || e is UnknownHostException || e is SocketTimeoutException || e is SSLException) {
                    GeminiKeyHealthStatus.NETWORK_ERROR
                } else {
                    GeminiKeyHealthStatus.ERROR
                },
                quotaStatus = QuotaHealthState.UNKNOWN,
                modelUsed = modelId,
                latencyMs = latencyMs,
                errorMessage = friendly
            )
        }

        private data class ParsedGoogleError(
            val status: String = "",
            val reason: String = "",
            val message: String = "",
            val retryDelaySeconds: Long? = null
        )

        private fun parseGoogleErrorJson(rawBody: String): ParsedGoogleError {
            if (rawBody.isBlank()) return ParsedGoogleError()
            return try {
                val root = JSONObject(rawBody)
                val err = root.optJSONObject("error") ?: return ParsedGoogleError(message = rawBody.take(200))
                val status = err.optString("status", "")
                val message = err.optString("message", "")
                var reason = ""
                var retrySeconds: Long? = null

                val details = err.optJSONArray("details")
                if (details != null) {
                    for (i in 0 until details.length()) {
                        val item = details.optJSONObject(i) ?: continue
                        val type = item.optString("@type", "")
                        if (type.contains("ErrorInfo") && reason.isEmpty()) {
                            reason = item.optString("reason", "")
                        }
                        if (type.contains("RetryInfo") && retrySeconds == null) {
                            retrySeconds = parseDurationSeconds(item.optString("retryDelay", ""))
                        }
                    }
                }
                ParsedGoogleError(
                    status = status,
                    reason = reason,
                    message = message,
                    retryDelaySeconds = retrySeconds
                )
            } catch (_: Exception) {
                ParsedGoogleError(message = rawBody.take(200))
            }
        }

        fun parseRetryAfterHeaderSeconds(headerValue: String?): Long? {
            val clean = headerValue?.trim().orEmpty()
            if (clean.isEmpty()) return null
            clean.toLongOrNull()?.let { seconds ->
                if (seconds > 0L) return seconds
            }
            return null
        }

        fun parseDurationSeconds(duration: String?): Long? {
            val clean = duration?.trim().orEmpty()
            if (!clean.endsWith("s")) return null
            val numeric = clean.removeSuffix("s").toDoubleOrNull() ?: return null
            if (numeric <= 0.0) return null
            return ceil(numeric).toLong()
        }
    }
}
