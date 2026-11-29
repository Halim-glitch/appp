package com.example.services.subscription

import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

sealed interface PurchaseVerificationResult {
    data class Verified(
        val planTier: PlanTier,
        val status: SubscriptionStatus,
        val autoRenewing: Boolean,
        val expiresAtMillis: Long,
        val orderId: String
    ) : PurchaseVerificationResult

    data class BackendNotConfigured(val message: String) : PurchaseVerificationResult
    data class Rejected(val reason: String) : PurchaseVerificationResult
}

/**
 * Sends Google Play Billing purchase tokens to the authenticated Cloud Functions backend
 * (`verifyPlayPurchase`) for official Google Play Developer API verification.
 *
 * SECURITY:
 * - Never grants or modifies entitlements locally without backend confirmation.
 * - Never logs raw purchase tokens or billing credentials.
 * - Strictly enforces a public HTTPS endpoint (rejecting cleartext HTTP and local/private hosts).
 */
interface PurchaseVerificationGateway {
    val isBackendConfigured: Boolean
    suspend fun verifySubscriptionPurchase(
        productId: String,
        purchaseToken: String,
        orderId: String?
    ): PurchaseVerificationResult
}

class CloudFunctionPurchaseVerificationGateway(
    private val verifyEndpointUrl: String = ""
) : PurchaseVerificationGateway {

    override val isBackendConfigured: Boolean
        get() = isSafePublicHttpsUrl(verifyEndpointUrl)

    companion object {
        internal fun isSafePublicHttpsUrl(rawUrl: String): Boolean {
            if (rawUrl.isBlank()) return false
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase()?.trim().orEmpty()
            if (host.isBlank()) return false
            if (host == "localhost" ||
                host == "127.0.0.1" ||
                host == "::1" ||
                host.startsWith("10.") ||
                host.startsWith("192.168.") ||
                host.startsWith("169.254.") ||
                host.matches(Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*"))
            ) {
                return false
            }
            return true
        }
    }

    override suspend fun verifySubscriptionPurchase(
        productId: String,
        purchaseToken: String,
        orderId: String?
    ): PurchaseVerificationResult {
        if (!isBackendConfigured) {
            return PurchaseVerificationResult.BackendNotConfigured(
                "Purchase received by Google Play, awaiting backend verification deployment (`verifyPlayPurchase` in backend/functions/index.ts). Entitlements are never self-granted on the client."
            )
        }

        val idToken = runCatching {
            Firebase.auth.currentUser?.getIdToken(false)?.await()?.token
        }.getOrNull()
        if (idToken.isNullOrBlank()) {
            return PurchaseVerificationResult.Rejected("Sign in with Google before verifying a subscription purchase.")
        }

        return withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(verifyEndpointUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $idToken")
                }

                val payload = JSONObject().apply {
                    put("productId", productId)
                    put("purchaseToken", purchaseToken)
                    if (!orderId.isNullOrBlank()) put("orderId", orderId)
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }

                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()

                val json = runCatching { JSONObject(body) }.getOrNull()
                if (code in 200..299 && json?.optBoolean("verified", false) == true) {
                    PurchaseVerificationResult.Verified(
                        planTier = PlanTier.fromWireId(json.optString("planTier")),
                        status = SubscriptionStatus.fromWireId(json.optString("status")),
                        autoRenewing = json.optBoolean("autoRenewing", false),
                        expiresAtMillis = json.optLong("expiresAtMillis", 0L),
                        orderId = json.optString("orderId", orderId.orEmpty())
                    )
                } else {
                    val err = json?.optString("error").orEmpty().ifBlank {
                        "Backend purchase verification failed (HTTP $code)."
                    }
                    PurchaseVerificationResult.Rejected(err)
                }
            } catch (e: Exception) {
                PurchaseVerificationResult.Rejected(
                    e.localizedMessage ?: "Network error while verifying subscription purchase."
                )
            } finally {
                conn?.disconnect()
            }
        }
    }
}
