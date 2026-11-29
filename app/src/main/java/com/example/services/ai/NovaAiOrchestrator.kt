package com.example.services.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class AiEngineDiagnostics(
    val primaryProviderName: String,
    val appCheckProtected: Boolean,
    val multiKeyBackendConfigured: Boolean,
    val configuredSlotCount: Int
)

/**
 * Coordinates Gemini streaming inference, network availability checks,
 * retry logic on transient errors, and optional multi-key backend failover.
 */
class NovaAiOrchestrator(
    private val context: Context? = null,
    val toolExecutor: AiToolExecutor? = null,
    private val primaryService: AiServiceContract = FirebaseAiLogicService(toolExecutor = toolExecutor),
    val backendGateway: SecureBackendAiGateway = SecureBackendAiGateway(),
    val userKeyRepository: UserGeminiKeyRepository? = null,
    private val userKeyService: UserKeyGeminiService? = userKeyRepository?.let {
        UserKeyGeminiService(keyRepository = it, toolExecutor = toolExecutor)
    }
) {

    fun diagnostics(): AiEngineDiagnostics {
        val usingUserKeys = userKeyRepository?.shouldRouteThroughUserKeys() == true && userKeyService != null
        val activeName = if (usingUserKeys) {
            val activeLabel = userKeyRepository?.dashboard?.value?.currentActiveKeyLabel
            if (activeLabel != null) "Gemini API · $activeLabel" else userKeyService!!.providerDisplayName
        } else {
            primaryService.providerDisplayName
        }
        return AiEngineDiagnostics(
            primaryProviderName = activeName,
            appCheckProtected = !usingUserKeys,
            multiKeyBackendConfigured = backendGateway.isConfigured || usingUserKeys,
            configuredSlotCount = if (usingUserKeys) {
                userKeyRepository?.keys?.value?.size ?: 0
            } else {
                backendGateway.keyPoolManager.slots.value.size
            }
        )
    }

    fun streamReply(
        prompt: String,
        config: AiRequestConfig,
        maxRetries: Int = 2
    ): Flow<AiStreamEvent> = flow {
        if (prompt.trim().isEmpty()) {
            throw AiServiceException(
                kind = AiErrorKind.EMPTY_MESSAGE,
                message = "Message cannot be empty."
            )
        }

        if (context != null && !isNetworkConnected(context)) {
            throw AiServiceException(
                kind = AiErrorKind.NETWORK_DISCONNECTED,
                message = "You appear to be offline. Reconnect to talk with Nova AI."
            )
        }

        var attachedBase64 = config.attachedScreenJpegBase64
        if (attachedBase64 == null && config.enableDeviceTools && shouldAutoAttachScreenVision(prompt)) {
            val fgPkg = com.example.services.device.NovaAccessibilityService.currentForegroundPackage()
            val isSensitiveApp = com.example.services.device.ScreenPrivacyGuard.isSensitivePackage(fgPkg)
            if (!isSensitiveApp && com.example.services.device.ScreenVisionCaptureService.isActive()) {
                val frame = com.example.services.device.ScreenVisionCaptureService.captureLatestScreenFrame()
                if (frame != null && frame.jpegBytes.isNotEmpty()) {
                    attachedBase64 = android.util.Base64.encodeToString(
                        frame.jpegBytes,
                        android.util.Base64.NO_WRAP
                    )
                }
            }
        }

        val effectiveTimeoutMs = if (config.isVoiceMode) {
            config.timeoutMs.coerceIn(15_000L, 35_000L)
        } else {
            config.timeoutMs.coerceAtLeast(45_000L)
        }
        val effectiveMaxRetries = if (config.isVoiceMode) minOf(maxRetries, 1) else maxRetries

        val stableConfig = config.copy(
            timeoutMs = effectiveTimeoutMs,
            attachedScreenJpegBase64 = attachedBase64
        )
        val useDirectUserKeys = userKeyRepository != null &&
            userKeyService != null &&
            userKeyRepository.shouldRouteThroughUserKeys()

        var attempt = 0
        while (true) {
            try {
                if (useDirectUserKeys) {
                    userKeyService!!.streamResponse(prompt, stableConfig).collect { event ->
                        emit(event)
                    }
                } else {
                    primaryService.streamResponse(prompt, stableConfig).collect { event ->
                        emit(event)
                    }
                }
                return@flow
            } catch (e: AiServiceException) {
                val retryable = e.kind == AiErrorKind.TIMEOUT ||
                    e.kind == AiErrorKind.NETWORK_DISCONNECTED ||
                    e.kind == AiErrorKind.UNKNOWN
                if (retryable && attempt < effectiveMaxRetries) {
                    attempt++
                    delay(500L * attempt)
                } else {
                    throw e
                }
            }
        }
    }

    internal fun shouldAutoAttachScreenVision(prompt: String): Boolean {
        val lower = prompt.lowercase()
        val keywords = listOf(
            "screen", "look at", "what's on", "whats on", "see my", "read this",
            "reply to this", "explain this", "summarize this", "what is this",
            "dekho", "kya dikh", "screen par", "screen pe", "message padh",
            "whatsapp chat", "is email", "this page", "this app", "this photo"
        )
        return keywords.any { lower.contains(it) }
    }

    private fun isNetworkConnected(ctx: Context): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }
}
