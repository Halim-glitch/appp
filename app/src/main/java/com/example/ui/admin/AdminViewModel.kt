package com.example.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.state.UiState
import com.example.services.admin.AdminAnalyticsSnapshot
import com.example.services.admin.AdminRepository
import com.example.services.admin.AdminRoleStatus
import com.example.services.rtdb.AccountStatus
import com.example.services.rtdb.NovaAppConfig
import com.example.services.rtdb.NovaPlanId
import com.example.services.rtdb.NovaRtdbDefaults
import com.example.services.rtdb.NovaSubscriptionPlan
import com.example.services.rtdb.NovaUserRecord
import com.example.services.subscription.FeatureFlagConfig
import com.example.services.subscription.SubscriptionProduct
import com.example.services.subscription.UsageLimitConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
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

    private val _allUsers = MutableStateFlow<List<NovaUserRecord>>(emptyList())
    val allUsers: StateFlow<List<NovaUserRecord>> = _allUsers.asStateFlow()

    private val _userSearchQuery = MutableStateFlow("")
    val userSearchQuery: StateFlow<String> = _userSearchQuery.asStateFlow()

    val filteredUsers: StateFlow<List<NovaUserRecord>> = combine(_allUsers, _userSearchQuery) { users, q ->
        AdminRepository.filterUsers(users, q)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    private val _rtdbPlans = MutableStateFlow(NovaRtdbDefaults.plans)
    val rtdbPlans: StateFlow<Map<String, NovaSubscriptionPlan>> = _rtdbPlans.asStateFlow()

    private val _rtdbAppConfig = MutableStateFlow(NovaAppConfig())
    val rtdbAppConfig: StateFlow<NovaAppConfig> = _rtdbAppConfig.asStateFlow()

    private val rtdbObserverJobs = mutableListOf<Job>()

    init {
        refreshAdminDashboard(forceTokenRefresh = true)
    }

    fun refreshAdminDashboard(forceTokenRefresh: Boolean = false) {
        viewModelScope.launch {
            _roleStatus.value = AdminRoleStatus.Checking
            val role = adminRepository.verifyAdminAuthorization(forceRefreshToken = forceTokenRefresh)
            _roleStatus.value = role
            if (role is AdminRoleStatus.Authorized) {
                startRtdbAdminObserversIfNeeded()
                _analyticsState.value = UiState.Loading
                adminRepository.loadAnalyticsSnapshot()
                    .onSuccess { snapshot -> _analyticsState.value = UiState.Success(snapshot) }
                    .onFailure { err ->
                        _analyticsState.value = UiState.Error(
                            err.localizedMessage ?: "Failed to load admin analytics."
                        )
                    }
            } else {
                stopRtdbAdminObservers()
            }
        }
    }

    private fun startRtdbAdminObserversIfNeeded() {
        if (rtdbObserverJobs.isNotEmpty()) return
        rtdbObserverJobs += viewModelScope.launch {
            adminRepository.observeRtdbUsers().collect { _allUsers.value = it }
        }
        rtdbObserverJobs += viewModelScope.launch {
            adminRepository.observeRtdbPlans().collect { plans ->
                if (plans.isNotEmpty()) _rtdbPlans.value = plans
            }
        }
        rtdbObserverJobs += viewModelScope.launch {
            adminRepository.observeRtdbAppConfig().collect { _rtdbAppConfig.value = it }
        }
    }

    private fun stopRtdbAdminObservers() {
        rtdbObserverJobs.forEach { it.cancel() }
        rtdbObserverJobs.clear()
        _allUsers.value = emptyList()
    }

    fun updateUserSearchQuery(query: String) {
        _userSearchQuery.value = query.take(120)
    }

    fun setUserStatus(targetUid: String, status: AccountStatus, reason: String = "") {
        val label = when (status) {
            AccountStatus.ACTIVE -> "Enabled / Unblocked"
            AccountStatus.DISABLED -> "Disabled"
            AccountStatus.BLOCKED -> "Blocked"
            AccountStatus.EXPIRED -> "Marked expired"
        }
        runRtdbAdminMutation("$label user $targetUid in real time.") {
            adminRepository.setUserAccountStatus(
                targetUid = targetUid,
                status = status,
                reason = reason,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
        }
    }

    fun changeUserPlan(targetUid: String, plan: NovaPlanId) {
        val def = _rtdbPlans.value[plan.wireValue] ?: NovaRtdbDefaults.plans[plan.wireValue]
        runRtdbAdminMutation("Updated plan to ${plan.displayName} for user $targetUid.") {
            adminRepository.changeUserSubscriptionPlan(
                targetUid = targetUid,
                plan = plan,
                planDef = def,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
        }
    }

    fun updateUserLimits(targetUid: String, dailyLimit: Int, monthlyLimit: Int) {
        runRtdbAdminMutation("Updated daily/monthly request limits for $targetUid.") {
            adminRepository.updateUserRequestLimits(
                targetUid = targetUid,
                dailyLimit = dailyLimit,
                monthlyLimit = monthlyLimit,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
        }
    }

    fun extendUserExpiry(targetUid: String, currentExpiryAt: Long, extraDays: Int) {
        runRtdbAdminMutation("Extended subscription expiry by +$extraDays days for $targetUid.") {
            adminRepository.extendUserSubscriptionExpiry(
                targetUid = targetUid,
                currentExpiryAt = currentExpiryAt,
                extraDays = extraDays,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
        }
    }

    fun resetUserUsage(targetUid: String) {
        runRtdbAdminMutation("Reset daily and monthly request usage counters for $targetUid.") {
            adminRepository.resetUserUsage(
                targetUid = targetUid,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
        }
    }

    fun saveRtdbPlan(plan: NovaSubscriptionPlan) {
        runRtdbAdminMutation("Saved '${plan.name}' plan configuration in Realtime Database.") {
            adminRepository.saveRtdbSubscriptionPlan(
                plan = plan,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
        }
    }

    fun setMaintenanceMode(enabled: Boolean, message: String) {
        val statusWord = if (enabled) "enabled" else "disabled"
        runRtdbAdminMutation("Global maintenance mode $statusWord.") {
            adminRepository.updateMaintenanceMode(
                enabled = enabled,
                message = message,
                currentConfig = _rtdbAppConfig.value,
                backendBaseUrl = _rtdbAppConfig.value.backendBaseUrl
            )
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

    private fun runRtdbAdminMutation(successText: String, block: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            _isMutating.value = true
            _actionMessage.value = null
            block()
                .onSuccess { _actionMessage.value = successText }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Admin RTDB update failed."
                }
            _isMutating.value = false
        }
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

    override fun onCleared() {
        stopRtdbAdminObservers()
        super.onCleared()
    }
}
