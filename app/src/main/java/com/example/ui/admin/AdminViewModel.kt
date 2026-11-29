package com.example.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.state.UiState
import com.example.services.admin.AdminAnalyticsSnapshot
import com.example.services.admin.AdminRepository
import com.example.services.admin.AdminRoleStatus
import com.example.services.subscription.FeatureFlagConfig
import com.example.services.subscription.SubscriptionProduct
import com.example.services.subscription.UsageLimitConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AdminViewModel(
    private val adminRepository: AdminRepository
) : ViewModel() {

    private val _roleStatus = MutableStateFlow<AdminRoleStatus>(AdminRoleStatus.Checking)
    val roleStatus: StateFlow<AdminRoleStatus> = _roleStatus.asStateFlow()

    private val _analyticsState = MutableStateFlow<UiState<AdminAnalyticsSnapshot>>(UiState.Loading)
    val analyticsState: StateFlow<UiState<AdminAnalyticsSnapshot>> = _analyticsState.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _isMutating = MutableStateFlow(false)
    val isMutating: StateFlow<Boolean> = _isMutating.asStateFlow()

    init {
        refreshAdminDashboard(forceTokenRefresh = true)
    }

    fun refreshAdminDashboard(forceTokenRefresh: Boolean = false) {
        viewModelScope.launch {
            _roleStatus.value = AdminRoleStatus.Checking
            val role = adminRepository.verifyAdminAuthorization(forceRefreshToken = forceTokenRefresh)
            _roleStatus.value = role
            if (role is AdminRoleStatus.Authorized) {
                _analyticsState.value = UiState.Loading
                adminRepository.loadAnalyticsSnapshot()
                    .onSuccess { snapshot -> _analyticsState.value = UiState.Success(snapshot) }
                    .onFailure { err ->
                        _analyticsState.value = UiState.Error(
                            err.localizedMessage ?: "Failed to load admin analytics."
                        )
                    }
            }
        }
    }

    fun seedDefaultCatalog() {
        runAdminMutation("Seeded configurable plans, usage limits, and feature flags in Firestore.") {
            adminRepository.seedDefaultCatalogAndLimits()
        }
    }

    fun toggleFeatureFlag(flag: FeatureFlagConfig, enabled: Boolean) {
        runAdminMutation("Updated feature flag '${flag.title}'.") {
            adminRepository.saveFeatureFlag(flag.copy(enabled = enabled))
        }
    }

    fun updatePlanDailyLimit(limit: UsageLimitConfig, newDailyAi: Int, newMonthlyAi: Int, newDailyVoice: Int) {
        runAdminMutation("Saved ${limit.tierEnum.displayName} quota limits.") {
            adminRepository.saveUsageLimit(
                limit.copy(
                    dailyAiMessages = newDailyAi,
                    monthlyAiMessages = newMonthlyAi.coerceAtLeast(newDailyAi),
                    dailyVoiceRequests = newDailyVoice
                )
            )
        }
    }

    fun updateProductDisplayPrice(product: SubscriptionProduct, label: String, priceMicros: Long) {
        runAdminMutation("Updated configurable display price for ${product.displayName}.") {
            adminRepository.saveProductPriceLabel(product, label, priceMicros)
        }
    }

    fun clearMessage() {
        _actionMessage.value = null
    }

    private fun runAdminMutation(successText: String, block: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            _isMutating.value = true
            _actionMessage.value = null
            block()
                .onSuccess {
                    _actionMessage.value = successText
                    adminRepository.loadAnalyticsSnapshot()
                        .onSuccess { _analyticsState.value = UiState.Success(it) }
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Admin action failed."
                }
            _isMutating.value = false
        }
    }
}
