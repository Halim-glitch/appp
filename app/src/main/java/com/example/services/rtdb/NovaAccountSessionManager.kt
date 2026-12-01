package com.example.services.rtdb

import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Real-time, lifecycle-aware session manager for Firebase Realtime Database (`/nova`).
 *
 * Automatically observes:
 * - `/nova/appConfig` (maintenance mode, backend URL, default plan)
 * - `/nova/plans` (Free, Basic, Pro, Premium limits & enabled flags)
 * - `/nova/users/{uid}` (accountStatus, plan, expiry, daily/monthly usage & limits)
 * - `/nova/adminUids/{uid}` (read-only server-assigned admin flag)
 * - `/nova/announcements` (active system announcements)
 *
 * Prevents duplicate listeners and removes all listeners cleanly on sign-out or shell disposal.
 */
class NovaAccountSessionManager(
    val repository: NovaRealtimeDatabaseRepository,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeUid: String? = null
    private val observerJobs = mutableListOf<Job>()

    private val _appConfig = MutableStateFlow(NovaAppConfig())
    val appConfig: StateFlow<NovaAppConfig> = _appConfig.asStateFlow()

    private val _plans = MutableStateFlow(NovaRtdbDefaults.plans)
    val plans: StateFlow<Map<String, NovaSubscriptionPlan>> = _plans.asStateFlow()

    private val _userRecord = MutableStateFlow<NovaUserRecord?>(null)
    val userRecord: StateFlow<NovaUserRecord?> = _userRecord.asStateFlow()

    private val _isAdminInRtdb = MutableStateFlow(false)
    val isAdminInRtdb: StateFlow<Boolean> = _isAdminInRtdb.asStateFlow()

    private val _announcements = MutableStateFlow<List<NovaAnnouncement>>(emptyList())
    val announcements: StateFlow<List<NovaAnnouncement>> = _announcements.asStateFlow()

    val accessGate: StateFlow<NovaAccessGateResult> = combine(
        _userRecord,
        _plans,
        _appConfig,
        _isAdminInRtdb
    ) { user, plans, cfg, isAdmin ->
        NovaRtdbAccessPolicy.evaluateAccess(
            uid = activeUid ?: user?.uid,
            user = user,
            plans = plans,
            appConfig = cfg,
            nowMillis = clockMillis(),
            isAdmin = isAdmin
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = NovaAccessGateResult.Allowed(
            effectivePlan = NovaPlanId.FREE,
            dailyUsed = 0,
            dailyLimit = 100,
            monthlyUsed = 0,
            monthlyLimit = 2000
        )
    )

    @Synchronized
    fun startObserving(firebaseUser: FirebaseUser, preferredDisplayName: String? = null) {
        val uid = firebaseUser.uid
        if (activeUid == uid && observerJobs.isNotEmpty()) {
            return
        }
        stopObserving()
        activeUid = uid

        observerJobs += scope.launch {
            repository.ensureUserProfileSynced(
                firebaseUser = firebaseUser,
                preferredDisplayName = preferredDisplayName,
                backendBaseUrl = _appConfig.value.backendBaseUrl
            )
        }
        observerJobs += scope.launch {
            repository.observeAppConfig().collect { _appConfig.value = it }
        }
        observerJobs += scope.launch {
            repository.observePlans().collect { _plans.value = it }
        }
        observerJobs += scope.launch {
            repository.observeUser(uid).collect { _userRecord.value = it }
        }
        observerJobs += scope.launch {
            repository.observeIsAdminUid(uid).collect { _isAdminInRtdb.value = it }
        }
        observerJobs += scope.launch {
            repository.observeAnnouncements().collect { _announcements.value = it }
        }
    }

    /**
     * Evaluates the live real-time gate immediately before any protected AI request.
     * Admin changes to `accountStatus`, `subscriptionExpiryAt`, `dailyRequestLimit`, or
     * `maintenanceMode` take effect immediately without restarting the app.
     */
    fun checkAccessBeforeAiRequest(uid: String? = activeUid): NovaAccessGateResult {
        return NovaRtdbAccessPolicy.evaluateAccess(
            uid = uid,
            user = _userRecord.value,
            plans = _plans.value,
            appConfig = _appConfig.value,
            nowMillis = clockMillis(),
            isAdmin = _isAdminInRtdb.value
        )
    }

    fun resolvedBackendBaseUrl(): String = _appConfig.value.backendBaseUrl

    @Synchronized
    fun stopObserving() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        activeUid = null
    }

    fun close() {
        stopObserving()
        scope.cancel()
    }
}
