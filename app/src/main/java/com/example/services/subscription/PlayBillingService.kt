package com.example.services.subscription

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Official Google Play Billing Library KTX integration for NOVA AI subscriptions.
 *
 * SECURITY INVARIANT:
 * - Client-side purchase callbacks NEVER grant premium entitlements directly.
 * - Every `Purchase` token is forwarded to [PurchaseVerificationGateway] for backend
 *   verification against Google Play Developer API (`subscriptionsv2.get`).
 */
class PlayBillingService(
    context: Context,
    private val verificationGateway: PurchaseVerificationGateway
) : PurchasesUpdatedListener {

    private val appContext = context.applicationContext
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _connectionState = MutableStateFlow(BillingConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BillingConnectionState> = _connectionState.asStateFlow()

    private val _playOffers = MutableStateFlow<Map<String, PlayProductOffer>>(emptyMap())
    val playOffers: StateFlow<Map<String, PlayProductOffer>> = _playOffers.asStateFlow()

    private val _purchaseEvent = MutableStateFlow<BillingPurchaseEvent>(BillingPurchaseEvent.Idle)
    val purchaseEvent: StateFlow<BillingPurchaseEvent> = _purchaseEvent.asStateFlow()

    private val productDetailsCache = mutableMapOf<String, ProductDetails>()
    private var requestedProductIds: List<String> = emptyList()

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .build()

    fun connectAndQueryProducts(productIds: List<String>) {
        val cleanIds = productIds.filter { it.isNotBlank() }.distinct()
        requestedProductIds = cleanIds
        if (cleanIds.isEmpty()) return

        if (billingClient.isReady) {
            _connectionState.value = BillingConnectionState.CONNECTED
            serviceScope.launch { querySubscriptionProducts(cleanIds) }
            return
        }

        if (_connectionState.value == BillingConnectionState.CONNECTING) return
        _connectionState.value = BillingConnectionState.CONNECTING

        try {
            billingClient.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        _connectionState.value = BillingConnectionState.CONNECTED
                        serviceScope.launch {
                            querySubscriptionProducts(requestedProductIds)
                        }
                    } else {
                        _connectionState.value = BillingConnectionState.UNAVAILABLE
                        Log.w(TAG, "Google Play Billing unavailable: code=${billingResult.responseCode}")
                    }
                }

                override fun onBillingServiceDisconnected() {
                    _connectionState.value = BillingConnectionState.DISCONNECTED
                }
            })
        } catch (e: Exception) {
            _connectionState.value = BillingConnectionState.UNAVAILABLE
            Log.w(TAG, "Failed to start BillingClient connection: ${e.localizedMessage}")
        }
    }

    private suspend fun querySubscriptionProducts(productIds: List<String>) {
        if (!billingClient.isReady || productIds.isEmpty()) return
        val products = productIds.map { id ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(products)
            .build()

        val result = billingClient.queryProductDetails(params)
        if (result.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
            val offers = mutableMapOf<String, PlayProductOffer>()
            result.productDetailsList.orEmpty().forEach { details ->
                productDetailsCache[details.productId] = details
                val offer = details.subscriptionOfferDetails?.firstOrNull()
                val pricingPhase = offer?.pricingPhases?.pricingPhaseList?.firstOrNull()
                if (offer != null && pricingPhase != null) {
                    offers[details.productId] = PlayProductOffer(
                        productId = details.productId,
                        formattedPrice = pricingPhase.formattedPrice,
                        priceAmountMicros = pricingPhase.priceAmountMicros,
                        currencyCode = pricingPhase.priceCurrencyCode,
                        offerToken = offer.offerToken,
                        billingPeriodLabel = formatIsoPeriod(pricingPhase.billingPeriod)
                    )
                }
            }
            _playOffers.value = offers
        }
    }

    fun launchSubscriptionPurchase(
        activity: Activity?,
        productId: String,
        obfuscatedUserId: String
    ) {
        if (activity == null) {
            _purchaseEvent.value = BillingPurchaseEvent.Failed(
                "Unable to launch Google Play Billing from this screen context."
            )
            return
        }
        if (!billingClient.isReady) {
            _purchaseEvent.value = BillingPurchaseEvent.Failed(
                "Google Play Billing service is not connected. Verify Google Play Store is available and products are published in Play Console.",
                BillingClient.BillingResponseCode.SERVICE_DISCONNECTED
            )
            return
        }
        val details = productDetailsCache[productId]
        val offerToken = details?.subscriptionOfferDetails?.firstOrNull()?.offerToken
        if (details == null || offerToken.isNullOrBlank()) {
            _purchaseEvent.value = BillingPurchaseEvent.Failed(
                "Product '$productId' is not yet configured or active in Google Play Console. Publish this subscription SKU in Play Console to complete live purchases.",
                BillingClient.BillingResponseCode.ITEM_UNAVAILABLE
            )
            return
        }

        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .setObfuscatedAccountId(obfuscatedUserId.take(64))
            .build()

        val launchResult = billingClient.launchBillingFlow(activity, flowParams)
        if (launchResult.responseCode != BillingClient.BillingResponseCode.OK) {
            _purchaseEvent.value = BillingPurchaseEvent.Failed(
                mapBillingError(launchResult.responseCode, launchResult.debugMessage),
                launchResult.responseCode
            )
        }
    }

    fun restorePurchases() {
        if (!billingClient.isReady) {
            _purchaseEvent.value = BillingPurchaseEvent.Failed(
                "Google Play Billing is not connected. Sign into Google Play Store and try restoring again.",
                BillingClient.BillingResponseCode.SERVICE_DISCONNECTED
            )
            return
        }

        serviceScope.launch {
            val params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
            val result = billingClient.queryPurchasesAsync(params)
            if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                _purchaseEvent.value = BillingPurchaseEvent.Failed(
                    mapBillingError(result.billingResult.responseCode, result.billingResult.debugMessage),
                    result.billingResult.responseCode
                )
                return@launch
            }

            val purchases = result.purchasesList.filter {
                it.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            if (purchases.isEmpty()) {
                _purchaseEvent.value = BillingPurchaseEvent.Restored(
                    restoredCount = 0,
                    message = "No active Google Play subscriptions were found for this Play Store account."
                )
                return@launch
            }

            var verifiedCount = 0
            for (purchase in purchases) {
                val productId = purchase.products.firstOrNull().orEmpty()
                if (productId.isBlank()) continue
                when (val outcome = verificationGateway.verifySubscriptionPurchase(
                    productId = productId,
                    purchaseToken = purchase.purchaseToken,
                    orderId = purchase.orderId
                )) {
                    is PurchaseVerificationResult.Verified -> verifiedCount += 1
                    is PurchaseVerificationResult.BackendNotConfigured -> {
                        _purchaseEvent.value = BillingPurchaseEvent.PendingBackendSetup(
                            productId = productId,
                            message = outcome.message
                        )
                        return@launch
                    }
                    is PurchaseVerificationResult.Rejected -> {
                        _purchaseEvent.value = BillingPurchaseEvent.Failed(outcome.reason)
                        return@launch
                    }
                }
            }

            _purchaseEvent.value = BillingPurchaseEvent.Restored(
                restoredCount = verifiedCount,
                message = "Verified and restored $verifiedCount active Google Play subscription(s)."
            )
        }
    }

    override fun onPurchasesUpdated(
        billingResult: BillingResult,
        purchases: MutableList<Purchase>?
    ) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val validPurchases = purchases.orEmpty()
                if (validPurchases.isEmpty()) return
                serviceScope.launch {
                    for (purchase in validPurchases) {
                        handlePurchaseResult(purchase)
                    }
                }
            }

            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _purchaseEvent.value = BillingPurchaseEvent.Cancelled(
                    "Purchase was cancelled before completion. No charge was made."
                )
            }

            else -> {
                _purchaseEvent.value = BillingPurchaseEvent.Failed(
                    mapBillingError(billingResult.responseCode, billingResult.debugMessage),
                    billingResult.responseCode
                )
            }
        }
    }

    internal suspend fun handlePurchaseResult(purchase: Purchase) {
        if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
            _purchaseEvent.value = BillingPurchaseEvent.Verifying(
                purchase.products.firstOrNull().orEmpty()
            )
            return
        }
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) {
            _purchaseEvent.value = BillingPurchaseEvent.Failed("Purchase did not complete.")
            return
        }

        val productId = purchase.products.firstOrNull().orEmpty()
        _purchaseEvent.value = BillingPurchaseEvent.Verifying(productId)

        when (val verified = verificationGateway.verifySubscriptionPurchase(
            productId = productId,
            purchaseToken = purchase.purchaseToken,
            orderId = purchase.orderId
        )) {
            is PurchaseVerificationResult.Verified -> {
                _purchaseEvent.value = BillingPurchaseEvent.Verified(
                    planTier = verified.planTier,
                    message = "Subscription verified with Google Play (${verified.planTier.displayName})."
                )
            }

            is PurchaseVerificationResult.BackendNotConfigured -> {
                _purchaseEvent.value = BillingPurchaseEvent.PendingBackendSetup(
                    productId = productId,
                    message = verified.message
                )
            }

            is PurchaseVerificationResult.Rejected -> {
                _purchaseEvent.value = BillingPurchaseEvent.Failed(verified.reason)
            }
        }
    }

    fun openPlaySubscriptionManagement(productId: String? = null): Boolean {
        val url = buildPlayManagementUrl(appContext.packageName, productId)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun clearPurchaseEvent() {
        _purchaseEvent.value = BillingPurchaseEvent.Idle
    }

    fun endConnection() {
        runCatching { billingClient.endConnection() }
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "PlayBillingService"

        fun buildPlayManagementUrl(packageName: String, productId: String? = null): String {
            return if (!productId.isNullOrBlank()) {
                "https://play.google.com/store/account/subscriptions?sku=${Uri.encode(productId)}&package=${Uri.encode(packageName)}"
            } else {
                "https://play.google.com/store/account/subscriptions"
            }
        }

        fun mapBillingError(responseCode: Int, debugMessage: String): String {
            return when (responseCode) {
                BillingClient.BillingResponseCode.BILLING_UNAVAILABLE ->
                    "Google Play Billing is unavailable on this device or Play Store account."
                BillingClient.BillingResponseCode.ITEM_UNAVAILABLE ->
                    "This subscription product is not currently available in Google Play Console."
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED ->
                    "You already own this subscription. Tap 'Restore Purchases' to sync your entitlement."
                BillingClient.BillingResponseCode.NETWORK_ERROR ->
                    "Network error while contacting Google Play. Check your connection and try again."
                BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
                BillingClient.BillingResponseCode.SERVICE_DISCONNECTED ->
                    "Google Play service is temporarily unreachable. Please retry shortly."
                BillingClient.BillingResponseCode.USER_CANCELED ->
                    "Purchase cancelled by user."
                else -> debugMessage.ifBlank { "Google Play Billing returned error code $responseCode." }
            }
        }

        private fun formatIsoPeriod(iso: String): String = when (iso.uppercase()) {
            "P1M" -> "month"
            "P1Y" -> "year"
            "P1W" -> "week"
            else -> iso.lowercase()
        }
    }
}
