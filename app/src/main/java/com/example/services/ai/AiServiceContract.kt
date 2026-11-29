package com.example.services.ai

import kotlinx.coroutines.flow.Flow

data class AiConversationTurn(
    val role: String, // "user" or "model"
    val text: String
)

data class AiRequestConfig(
    val modelId: String,
    val assistantName: String = "Nova",
    val brandName: String = "Nova AI",
    val creatorName: String = "BlueIcon Studio",
    val preferredLanguage: String = "en-US",
    val responseStyle: String = "balanced",
    val customSystemPrompt: String = "",
    val memoryEnabled: Boolean = true,
    val history: List<AiConversationTurn> = emptyList(),
    val timeoutMs: Long = 30_000L,
    val enableDeviceTools: Boolean = true,
    val isVoiceMode: Boolean = false,
    val attachedScreenJpegBase64: String? = null
)

sealed interface AiStreamEvent {
    data class Chunk(
        val deltaText: String,
        val accumulatedText: String
    ) : AiStreamEvent

    data class Completed(
        val fullText: String,
        val modelUsed: String,
        val providerName: String
    ) : AiStreamEvent
}

enum class AiErrorKind {
    EMPTY_MESSAGE,
    NETWORK_DISCONNECTED,
    QUOTA_EXCEEDED,
    TIMEOUT,
    INVALID_CONFIGURATION,
    BACKEND_UNAVAILABLE,
    UNKNOWN
}

class AiServiceException(
    val kind: AiErrorKind,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Modular provider contract so Gemini (Firebase AI Logic), a Secret-Manager-backed
 * Cloud Functions multi-key proxy, or future AI providers can be plugged in seamlessly.
 */
interface AiServiceContract {
    val providerId: String
    val providerDisplayName: String
    val activeModelId: String
    fun streamResponse(prompt: String, config: AiRequestConfig): Flow<AiStreamEvent>
}
