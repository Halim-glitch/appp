package com.example.ui.subscription

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.services.subscription.BillingConnectionState
import com.example.services.subscription.BillingPurchaseEvent
import com.example.services.subscription.PlanTier
import com.example.services.subscription.PlayBillingService
import com.example.services.subscription.PlayProductOffer
import com.example.services.subscription.PurchaseRecord
import com.example.services.subscription.SubscriptionEntitlement
import com.example.services.subscription.SubscriptionManager
import com.example.services.subscription.SubscriptionProduct
import com.example.services.subscription.SubscriptionStatus
import com.example.services.subscription.UsageLimitConfig
import com.example.services.subscription.UsageSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SubscriptionViewModel(
    private val subscriptionManager: SubscriptionManager,
    private val playBillingService: PlayBillingService,
    private val currentUserId: String
) : ViewModel() {

    val products: StateFlow<List<SubscriptionProduct>> = subscriptionManager.products
    val usageLimits: StateFlow<Map<PlanTier, UsageLimitConfig>> = subscriptionManager.usageLimits
    val entitlement: StateFlow<SubscriptionEntitlement?> = subscriptionManager.entitlement
    val purchaseRecords: StateFlow<List<PurchaseRecord>> = subscriptionManager.purchaseRecords
    val usageSummary: StateFlow<UsageSummary> = subscriptionManager.usageSummary

    val billingConnection: StateFlow<BillingConnectionState> = playBillingService.connectionState
    val playOffers: StateFlow<Map<String, PlayProductOffer>> = playBillingService.playOffers
    val purchaseEvent: StateFlow<BillingPurchaseEvent> = playBillingService.purchaseEvent

    private val _selectedProductForConfirm = MutableStateFlow<SubscriptionProduct?>(null)
    val selectedProductForConfirm: StateFlow<SubscriptionProduct?> = _selectedProductForConfirm.asStateFlow()

    private val _statusNotice = MutableStateFlow<String?>(null)
    val statusNotice: StateFlow<String?> = _statusNotice.asStateFlow()

    init {
        viewModelScope.launch {
            products.collect { list ->
                val skus = list.mapNotNull { it.playProductId.takeIf(String::isNotBlank) }
                if (skus.isNotEmpty()) {
                    playBillingService.connectAndQueryProducts(skus)
                }
            }
        }
    }

    fun effectiveTier(): PlanTier = subscriptionManager.effectiveTier()
    fun effectiveStatus(): SubscriptionStatus = subscriptionManager.effectiveStatus()

    fun requestPurchaseConfirmation(product: SubscriptionProduct) {
        if (product.tierEnum == PlanTier.FREE) return
        _selectedProductForConfirm.value = product
    }

    fun dismissPurchaseConfirmation() {
        _selectedProductForConfirm.value = null
    }

    fun confirmAndLaunchPlayPurchase(activity: Activity?) {
        val product = _selectedProductForConfirm.value ?: return
        _selectedProductForConfirm.value = null
        playBillingService.launchSubscriptionPurchase(
            activity = activity,
            productId = product.playProductId,
            obfuscatedUserId = currentUserId
        )
    }

    fun restorePurchases() {
        _statusNotice.value = null
        playBillingService.restorePurchases()
        viewModelScope.launch {
            subscriptionManager.refreshEntitlements()
        }
    }

    fun openPlaySubscriptionManagement() {
        val activeSku = entitlement.value?.productId?.takeIf { it.isNotBlank() }
        val opened = playBillingService.openPlaySubscriptionManagement(activeSku)
        if (!opened) {
            _statusNotice.value = "Unable to open Google Play Subscriptions on this device."
        }
    }

    fun refreshEntitlements() {
        viewModelScope.launch {
            subscriptionManager.refreshEntitlements()
                .onSuccess { tier -> _statusNotice.value = "Subscription synced (${tier.uppercase()} tier)." }
                .onFailure { err -> _statusNotice.value = err.localizedMessage ?: "Failed to sync entitlements." }
        }
    }

    fun dismissPurchaseEvent() {
        playBillingService.clearPurchaseEvent()
        _statusNotice.value = null
    }
}
