package com.example.services.rtdb

import android.content.Context
import android.util.Log
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lifecycle-aware Firebase Realtime Database repository for the `/nova` SaaS schema.
 *
 * SECURITY & RELIABILITY:
 * - Connects to the configured Realtime Database URL (`R.string.nova_rtdb_url`) without hardcoding secrets.
 * - Never writes passwords or raw API keys to Realtime Database.
 * - All listeners are wrapped in `callbackFlow` and detach cleanly on cancellation/screen exit.
 * - All network and parsing operations execute off the Main Thread (`Dispatchers.IO`).
 * - Privileged admin actions & quota enforcement route through Cloud Functions when configured,
 *   with zero-trust RTDB Security Rules as backstop.
 */
class NovaRealtimeDatabaseRepository(
    context: Context? = null,
    private val rtdbUrlOverride: String? = null,
    private val functionsBaseUrlOverride: String? = null
) {
    private val resolvedRtdbUrl: String = rtdbUrlOverride?.trim().takeUnless { it.isNullOrBlank() }
        ?: runCatching { context?.applicationContext?.getString(R.string.nova_rtdb_url).orEmpty().trim() }
            .getOrDefault("")
            .ifBlank { DEFAULT_RTDB_URL }

    private val configuredFunctionsBaseUrl: String =
        functionsBaseUrlOverride?.trim().takeUnless { it.isNullOrBlank() }
            ?: runCatching { context?.applicationContext?.getString(R.string.nova_functions_base_url).orEmpty().trim() }
                .getOrDefault("")

    private val database: FirebaseDatabase? by lazy {
        runCatching {
            FirebaseDatabase.getInstance(resolvedRtdbUrl)
        }.onFailure { err ->
            Log.w(TAG, "Realtime Database unavailable for $resolvedRtdbUrl: ${err.message}")
        }.getOrNull()
    }

    private fun novaRoot(): DatabaseReference? = database?.reference?.child(NODE_NOVA)

    fun observeAppConfig(): Flow<NovaAppConfig> = callbackFlow {
        val ref = novaRoot()?.child(NODE_APP_CONFIG)
        if (ref == null) {
            trySend(NovaAppConfig())
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                trySend(parseAppConfig(snapshot))
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeAppConfig cancelled: ${error.message}")
                trySend(NovaAppConfig())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    fun observePlans(): Flow<Map<String, NovaSubscriptionPlan>> = callbackFlow {
        val ref = novaRoot()?.child(NODE_PLANS)
        if (ref == null) {
            trySend(NovaRtdbDefaults.plans)
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val parsed = linkedMapOf<String, NovaSubscriptionPlan>()
                parsed.putAll(NovaRtdbDefaults.plans)
                snapshot.children.forEach { child ->
                    val plan = parsePlan(child)
                    if (plan != null) {
                        parsed[plan.planId] = plan
                    }
                }
                trySend(parsed)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observePlans cancelled: ${error.message}")
                trySend(NovaRtdbDefaults.plans)
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    fun observeUser(uid: String): Flow<NovaUserRecord?> = callbackFlow {
        val ref = novaRoot()?.child(NODE_USERS)?.child(uid)
        if (ref == null || uid.isBlank()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                trySend(if (snapshot.exists()) parseUser(uid, snapshot) else null)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeUser($uid) cancelled: ${error.message}")
                trySend(null)
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    fun observeIsAdminUid(uid: String): Flow<Boolean> = callbackFlow {
        val ref = novaRoot()?.child(NODE_ADMIN_UIDS)?.child(uid)
        if (ref == null || uid.isBlank()) {
            trySend(false)
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                trySend(snapshot.getValue(Boolean::class.java) == true)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeIsAdminUid cancelled: ${error.message}")
                trySend(false)
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    suspend fun checkIsAdminUidOnce(uid: String): Boolean = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext false
        val ref = novaRoot()?.child(NODE_ADMIN_UIDS)?.child(uid) ?: return@withContext false
        runCatching {
            ref.get().await().getValue(Boolean::class.java) == true
        }.getOrDefault(false)
    }

    fun observeAnnouncements(): Flow<List<NovaAnnouncement>> = callbackFlow {
        val ref = novaRoot()?.child(NODE_ANNOUNCEMENTS)
        if (ref == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val now = System.currentTimeMillis()
                val items = snapshot.children.mapNotNull { parseAnnouncement(it) }
                    .filter { it.active && (it.expiresAt == 0L || it.expiresAt > now) }
                    .sortedByDescending { it.createdAt }
                trySend(items)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeAnnouncements cancelled: ${error.message}")
                trySend(emptyList())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    /**
     * Admin-only real-time listener for all registered users under `/nova/users`.
     */
    fun observeAllUsers(): Flow<List<NovaUserRecord>> = callbackFlow {
        val ref = novaRoot()?.child(NODE_USERS)
        if (ref == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val list = snapshot.children.mapNotNull { child ->
                    val uid = child.key ?: return@mapNotNull null
                    parseUser(uid, child)
                }.sortedByDescending { it.registeredAt }
                trySend(list)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeAllUsers cancelled: ${error.message}")
                trySend(emptyList())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    fun observeRecentUsageForUser(uid: String, limit: Int = 40): Flow<List<NovaUsageLogEntry>> = callbackFlow {
        val ref = novaRoot()?.child(NODE_USAGE)?.child(uid)?.limitToLast(limit.coerceIn(1, 200))
        if (ref == null || uid.isBlank()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val items = snapshot.children.mapNotNull { parseUsageLog(uid, it) }
                    .sortedByDescending { it.timestamp }
                trySend(items)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeRecentUsageForUser cancelled: ${error.message}")
                trySend(emptyList())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }.flowOn(Dispatchers.IO)

    /**
     * Synchronizes ONLY the safe, client-permitted profile fields (`uid`, `email`, `displayName`,
     * `registeredAt`, `lastActiveAt`) on sign-in, and calls `bootstrapNovaUser` Cloud Function when configured
     * so privileged quota/subscription/status fields are initialized exclusively on the server.
     *
     * Passwords are NEVER written to Realtime Database.
     */
    suspend fun ensureUserProfileSynced(
        firebaseUser: FirebaseUser,
        preferredDisplayName: String? = null,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val effectiveBackend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            val safeName = (preferredDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: firebaseUser.displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: firebaseUser.email?.substringBefore('@')
                ?: "Nova User").take(80)

            if (effectiveBackend.isNotBlank()) {
                val idToken = firebaseUser.getIdToken(false).await().token
                if (!idToken.isNullOrBlank()) {
                    val body = JSONObject().apply {
                        put("displayName", safeName)
                    }
                    postAuthenticatedFunction(
                        baseUrl = effectiveBackend,
                        functionName = "bootstrapNovaUser",
                        idToken = idToken,
                        payload = body
                    ).onSuccess { return@runCatching }
                }
            }

            val userRef = novaRoot()?.child(NODE_USERS)?.child(firebaseUser.uid) ?: return@runCatching
            val existing = runCatching { userRef.get().await() }.getOrNull()
            val updates = hashMapOf<String, Any>(
                "displayName" to safeName,
                "lastActiveAt" to ServerValue.TIMESTAMP
            )
            if (existing == null || !existing.hasChild("uid")) {
                updates["uid"] = firebaseUser.uid
            }
            if (existing == null || !existing.hasChild("email")) {
                updates["email"] = firebaseUser.email.orEmpty().take(160)
            }
            if (existing == null || !existing.hasChild("registeredAt")) {
                updates["registeredAt"] = ServerValue.TIMESTAMP
            }
            userRef.updateChildren(updates).await()
        }
    }

    /**
     * Authoritative backend AI request gate: calls Cloud Function `novaProtectedAiRequest` when a
     * trusted Functions base URL is configured. Performs server-side auth, status, subscription expiry,
     * atomic quota check/increment, Gemini execution, and usage logging.
     */
    suspend fun executeProtectedBackendAiRequest(
        backendBaseUrl: String,
        prompt: String,
        modelName: String,
        requestType: String,
        systemInstruction: String? = null
    ): Result<ProtectedBackendAiResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val base = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            require(base.isNotBlank()) { "Cloud Functions backend URL is not configured." }
            val user = Firebase.auth.currentUser
                ?: throw SecurityException("Sign in required before calling protected AI backend.")
            val token = user.getIdToken(false).await().token
                ?: throw SecurityException("Unable to obtain Firebase ID token.")

            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("model", modelName)
                put("requestType", requestType)
                if (!systemInstruction.isNullOrBlank()) {
                    put("systemInstruction", systemInstruction)
                }
            }

            val responseJson = postAuthenticatedFunction(
                baseUrl = base,
                functionName = "novaProtectedAiRequest",
                idToken = token,
                payload = payload
            ).getOrThrow()

            ProtectedBackendAiResponse(
                text = responseJson.optString("text", ""),
                model = responseJson.optString("model", modelName),
                dailyUsed = responseJson.optInt("dailyUsed", 0),
                dailyLimit = responseJson.optInt("dailyLimit", 100),
                monthlyUsed = responseJson.optInt("monthlyUsed", 0),
                monthlyLimit = responseJson.optInt("monthlyLimit", 2000),
                totalTokens = responseJson.optInt("totalTokens", 0)
            )
        }
    }

    // ============================================================================================
    // Admin User Management Mutations (Verified Admin Only)
    // ============================================================================================

    suspend fun adminSetUserStatus(
        targetUid: String,
        status: AccountStatus,
        reason: String = "",
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(targetUid.isNotBlank()) { "Target UID is required." }
            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManageUser",
                    payload = JSONObject().apply {
                        put("action", "set_status")
                        put("targetUid", targetUid)
                        put("accountStatus", status.wireValue)
                        put("statusReason", reason.trim().take(200))
                    }
                ).getOrThrow()
                return@runCatching
            }
            val userRef = novaRoot()?.child(NODE_USERS)?.child(targetUid)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            userRef.updateChildren(
                mapOf(
                    "accountStatus" to status.wireValue,
                    "statusReason" to reason.trim().take(200)
                )
            ).await()
        }
    }

    suspend fun adminChangeUserPlan(
        targetUid: String,
        plan: NovaPlanId,
        planDefinition: NovaSubscriptionPlan?,
        durationDaysOverride: Int? = null,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(targetUid.isNotBlank()) { "Target UID is required." }
            val resolvedPlan = planDefinition ?: NovaRtdbDefaults.plans.getValue(plan.wireValue)
            val now = System.currentTimeMillis()
            val durationDays = durationDaysOverride ?: resolvedPlan.durationDays
            val expiryAt = if (plan == NovaPlanId.FREE || durationDays <= 0) {
                0L
            } else {
                now + durationDays * MILLIS_PER_DAY
            }

            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManageUser",
                    payload = JSONObject().apply {
                        put("action", "change_plan")
                        put("targetUid", targetUid)
                        put("subscriptionPlan", plan.wireValue)
                        put("durationDays", durationDays)
                        put("dailyRequestLimit", resolvedPlan.dailyRequestLimit)
                        put("monthlyRequestLimit", resolvedPlan.monthlyRequestLimit)
                    }
                ).getOrThrow()
                return@runCatching
            }

            val userRef = novaRoot()?.child(NODE_USERS)?.child(targetUid)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            userRef.updateChildren(
                mapOf(
                    "subscriptionPlan" to plan.wireValue,
                    "subscriptionStartAt" to now,
                    "subscriptionExpiryAt" to expiryAt,
                    "dailyRequestLimit" to resolvedPlan.dailyRequestLimit,
                    "monthlyRequestLimit" to resolvedPlan.monthlyRequestLimit,
                    "accountStatus" to AccountStatus.ACTIVE.wireValue,
                    "statusReason" to ""
                )
            ).await()
        }
    }

    suspend fun adminUpdateUserLimits(
        targetUid: String,
        dailyLimit: Int,
        monthlyLimit: Int,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val safeDaily = dailyLimit.coerceIn(0, 1_000_000)
            val safeMonthly = monthlyLimit.coerceIn(safeDaily, 30_000_000)
            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManageUser",
                    payload = JSONObject().apply {
                        put("action", "set_limits")
                        put("targetUid", targetUid)
                        put("dailyRequestLimit", safeDaily)
                        put("monthlyRequestLimit", safeMonthly)
                    }
                ).getOrThrow()
                return@runCatching
            }
            val userRef = novaRoot()?.child(NODE_USERS)?.child(targetUid)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            userRef.updateChildren(
                mapOf(
                    "dailyRequestLimit" to safeDaily,
                    "monthlyRequestLimit" to safeMonthly
                )
            ).await()
        }
    }

    suspend fun adminExtendUserExpiry(
        targetUid: String,
        currentExpiryAt: Long,
        extraDays: Int,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val safeDays = extraDays.coerceIn(1, 3650)
            val now = System.currentTimeMillis()
            val baseTime = maxOf(now, currentExpiryAt)
            val newExpiryAt = baseTime + safeDays * MILLIS_PER_DAY
            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManageUser",
                    payload = JSONObject().apply {
                        put("action", "extend_expiry")
                        put("targetUid", targetUid)
                        put("extraDays", safeDays)
                    }
                ).getOrThrow()
                return@runCatching
            }
            val userRef = novaRoot()?.child(NODE_USERS)?.child(targetUid)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            userRef.updateChildren(
                mapOf(
                    "subscriptionExpiryAt" to newExpiryAt,
                    "accountStatus" to AccountStatus.ACTIVE.wireValue,
                    "statusReason" to ""
                )
            ).await()
        }
    }

    suspend fun adminResetUserUsage(
        targetUid: String,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val todayKey = NovaRtdbDateKeys.utcDayKey(now)
            val monthKey = NovaRtdbDateKeys.utcMonthKey(now)
            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManageUser",
                    payload = JSONObject().apply {
                        put("action", "reset_usage")
                        put("targetUid", targetUid)
                    }
                ).getOrThrow()
                return@runCatching
            }
            val userRef = novaRoot()?.child(NODE_USERS)?.child(targetUid)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            userRef.updateChildren(
                mapOf(
                    "dailyUsage" to 0,
                    "monthlyUsage" to 0,
                    "dailyResetDate" to todayKey,
                    "monthlyResetKey" to monthKey
                )
            ).await()
        }
    }

    suspend fun adminSavePlan(
        plan: NovaSubscriptionPlan,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val safeDaily = plan.dailyRequestLimit.coerceIn(0, 1_000_000)
            val safeMonthly = plan.monthlyRequestLimit.coerceIn(safeDaily, 30_000_000)
            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManagePlan",
                    payload = JSONObject().apply {
                        put("planId", plan.planId)
                        put("name", plan.name.trim().take(40))
                        put("price", plan.price.coerceAtLeast(0.0))
                        put("currency", plan.currency.trim().take(6).ifBlank { "USD" })
                        put("billingPeriod", plan.billingPeriod.trim().take(24).ifBlank { "monthly" })
                        put("dailyRequestLimit", safeDaily)
                        put("monthlyRequestLimit", safeMonthly)
                        put("durationDays", plan.durationDays.coerceIn(0, 3650))
                        put("enabled", plan.enabled)
                    }
                ).getOrThrow()
                return@runCatching
            }
            val planRef = novaRoot()?.child(NODE_PLANS)?.child(plan.planId)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            planRef.setValue(
                mapOf(
                    "planId" to plan.planId,
                    "name" to plan.name.trim().take(40),
                    "price" to plan.price.coerceAtLeast(0.0),
                    "currency" to plan.currency.trim().take(6).ifBlank { "USD" },
                    "billingPeriod" to plan.billingPeriod.trim().take(24).ifBlank { "monthly" },
                    "dailyRequestLimit" to safeDaily,
                    "monthlyRequestLimit" to safeMonthly,
                    "durationDays" to plan.durationDays.coerceIn(0, 3650),
                    "enabled" to plan.enabled,
                    "featurePermissions" to plan.featurePermissions
                )
            ).await()
        }
    }

    suspend fun adminSetMaintenanceMode(
        enabled: Boolean,
        message: String,
        currentConfig: NovaAppConfig,
        backendBaseUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanMsg = message.trim().take(240).ifBlank { currentConfig.maintenanceMessage }
            val backend = backendBaseUrl.ifBlank { configuredFunctionsBaseUrl }
            if (backend.isNotBlank()) {
                callAdminBackend(
                    baseUrl = backend,
                    functionName = "adminManageAppConfig",
                    payload = JSONObject().apply {
                        put("maintenanceMode", enabled)
                        put("maintenanceMessage", cleanMsg)
                    }
                ).getOrThrow()
                return@runCatching
            }
            val cfgRef = novaRoot()?.child(NODE_APP_CONFIG)
                ?: throw IllegalStateException("Realtime Database unavailable.")
            cfgRef.updateChildren(
                mapOf(
                    "maintenanceMode" to enabled,
                    "maintenanceMessage" to cleanMsg,
                    "defaultPlan" to currentConfig.defaultPlan.ifBlank { NovaPlanId.FREE.wireValue },
                    "updatedAt" to ServerValue.TIMESTAMP
                )
            ).await()
        }
    }

    private suspend fun callAdminBackend(
        baseUrl: String,
        functionName: String,
        payload: JSONObject
    ): Result<JSONObject> {
        val user = Firebase.auth.currentUser
            ?: return Result.failure(SecurityException("Administrator sign-in required."))
        val token = user.getIdToken(false).await().token
            ?: return Result.failure(SecurityException("Unable to fetch administrator ID token."))
        return postAuthenticatedFunction(baseUrl, functionName, token, payload)
    }

    private fun postAuthenticatedFunction(
        baseUrl: String,
        functionName: String,
        idToken: String,
        payload: JSONObject
    ): Result<JSONObject> = runCatching {
        val trimmedBase = baseUrl.trimEnd('/')
        require(trimmedBase.startsWith("https://")) {
            "Backend Cloud Functions URL must use HTTPS."
        }
        val url = URL("$trimmedBase/$functionName")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $idToken")
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(bodyText) }.getOrElse { JSONObject() }
            if (code !in 200..299) {
                val errMsg = json.optString("error").ifBlank { "Backend request failed (HTTP $code)." }
                throw IllegalStateException(errMsg)
            }
            json
        } finally {
            conn.disconnect()
        }
    }

    // ============================================================================================
    // Snapshot Parsers
    // ============================================================================================

    private fun parseAppConfig(snapshot: DataSnapshot): NovaAppConfig {
        if (!snapshot.exists()) return NovaAppConfig()
        return NovaAppConfig(
            maintenanceMode = snapshot.child("maintenanceMode").getValue(Boolean::class.java) ?: false,
            maintenanceMessage = snapshot.child("maintenanceMessage").getValue(String::class.java)
                ?.takeIf { it.isNotBlank() }
                ?: NovaAppConfig().maintenanceMessage,
            minSupportedVersionCode = snapshot.child("minSupportedVersionCode").longOrInt(1),
            defaultPlan = snapshot.child("defaultPlan").getValue(String::class.java)
                ?.takeIf { it.isNotBlank() } ?: NovaPlanId.FREE.wireValue,
            enforceBackendQuota = snapshot.child("enforceBackendQuota").getValue(Boolean::class.java) ?: true,
            backendBaseUrl = snapshot.child("backendBaseUrl").getValue(String::class.java).orEmpty().trim(),
            updatedAt = snapshot.child("updatedAt").longVal(0L)
        )
    }

    private fun parsePlan(snapshot: DataSnapshot): NovaSubscriptionPlan? {
        val id = snapshot.key?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val perms = linkedMapOf<String, Boolean>()
        snapshot.child("featurePermissions").children.forEach { p ->
            val key = p.key ?: return@forEach
            perms[key] = p.getValue(Boolean::class.java) == true
        }
        return NovaSubscriptionPlan(
            planId = id,
            name = snapshot.child("name").getValue(String::class.java)?.ifBlank { id.replaceFirstChar { it.uppercase() } }
                ?: id.replaceFirstChar { it.uppercase() },
            price = snapshot.child("price").doubleVal(0.0),
            currency = snapshot.child("currency").getValue(String::class.java)?.ifBlank { "USD" } ?: "USD",
            billingPeriod = snapshot.child("billingPeriod").getValue(String::class.java)?.ifBlank { "monthly" } ?: "monthly",
            dailyRequestLimit = snapshot.child("dailyRequestLimit").longOrInt(100),
            monthlyRequestLimit = snapshot.child("monthlyRequestLimit").longOrInt(2000),
            durationDays = snapshot.child("durationDays").longOrInt(0),
            enabled = snapshot.child("enabled").getValue(Boolean::class.java) ?: true,
            featurePermissions = perms
        )
    }

    private fun parseUser(uid: String, snapshot: DataSnapshot): NovaUserRecord {
        return NovaUserRecord(
            uid = snapshot.child("uid").getValue(String::class.java)?.ifBlank { uid } ?: uid,
            email = snapshot.child("email").getValue(String::class.java).orEmpty(),
            displayName = snapshot.child("displayName").getValue(String::class.java).orEmpty(),
            accountStatus = snapshot.child("accountStatus").getValue(String::class.java)
                ?.ifBlank { AccountStatus.ACTIVE.wireValue } ?: AccountStatus.ACTIVE.wireValue,
            statusReason = snapshot.child("statusReason").getValue(String::class.java).orEmpty(),
            registeredAt = snapshot.child("registeredAt").longVal(0L),
            lastActiveAt = snapshot.child("lastActiveAt").longVal(0L),
            subscriptionPlan = snapshot.child("subscriptionPlan").getValue(String::class.java)
                ?.ifBlank { NovaPlanId.FREE.wireValue } ?: NovaPlanId.FREE.wireValue,
            subscriptionStartAt = snapshot.child("subscriptionStartAt").longVal(0L),
            subscriptionExpiryAt = snapshot.child("subscriptionExpiryAt").longVal(0L),
            dailyRequestLimit = snapshot.child("dailyRequestLimit").longOrInt(0),
            monthlyRequestLimit = snapshot.child("monthlyRequestLimit").longOrInt(0),
            totalRequestCount = snapshot.child("totalRequestCount").longVal(0L),
            dailyUsage = snapshot.child("dailyUsage").longOrInt(0),
            monthlyUsage = snapshot.child("monthlyUsage").longOrInt(0),
            successfulRequests = snapshot.child("successfulRequests").longVal(0L),
            failedRequests = snapshot.child("failedRequests").longVal(0L),
            dailyResetDate = snapshot.child("dailyResetDate").getValue(String::class.java).orEmpty(),
            monthlyResetKey = snapshot.child("monthlyResetKey").getValue(String::class.java).orEmpty()
        )
    }

    private fun parseAnnouncement(snapshot: DataSnapshot): NovaAnnouncement? {
        val id = snapshot.key ?: return null
        val title = snapshot.child("title").getValue(String::class.java).orEmpty()
        val message = snapshot.child("message").getValue(String::class.java).orEmpty()
        if (title.isBlank() && message.isBlank()) return null
        return NovaAnnouncement(
            id = id,
            title = title,
            message = message,
            severity = snapshot.child("severity").getValue(String::class.java)?.ifBlank { "info" } ?: "info",
            active = snapshot.child("active").getValue(Boolean::class.java) ?: true,
            createdAt = snapshot.child("createdAt").longVal(0L),
            expiresAt = snapshot.child("expiresAt").longVal(0L)
        )
    }

    private fun parseUsageLog(uid: String, snapshot: DataSnapshot): NovaUsageLogEntry? {
        val id = snapshot.key ?: return null
        return NovaUsageLogEntry(
            eventId = id,
            uid = uid,
            provider = snapshot.child("provider").getValue(String::class.java).orEmpty().ifBlank { "gemini" },
            modelName = snapshot.child("modelName").getValue(String::class.java).orEmpty(),
            requestType = snapshot.child("requestType").getValue(String::class.java).orEmpty().ifBlank { "chat" },
            timestamp = snapshot.child("timestamp").longVal(0L),
            success = snapshot.child("success").getValue(Boolean::class.java) ?: true,
            inputTokens = snapshot.child("inputTokens").longOrInt(0),
            outputTokens = snapshot.child("outputTokens").longOrInt(0),
            totalTokens = snapshot.child("totalTokens").longOrInt(0),
            estimatedCostUsd = snapshot.child("estimatedCostUsd").doubleVal(0.0),
            apiKeyId = snapshot.child("apiKeyId").getValue(String::class.java).orEmpty()
        )
    }

    private fun DataSnapshot.longVal(default: Long): Long {
        return when (val v = value) {
            is Long -> v
            is Int -> v.toLong()
            is Double -> v.toLong()
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: default
            else -> default
        }
    }

    private fun DataSnapshot.longOrInt(default: Int): Int {
        return longVal(default.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    }

    private fun DataSnapshot.doubleVal(default: Double): Double {
        return when (val v = value) {
            is Double -> v
            is Float -> v.toDouble()
            is Long -> v.toDouble()
            is Int -> v.toDouble()
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull() ?: default
            else -> default
        }
    }

    companion object {
        private const val TAG = "NovaRtdbRepo"
        const val DEFAULT_RTDB_URL = "https://mera-app-5cbc1-default-rtdb.firebaseio.com/"
        const val NODE_NOVA = "nova"
        const val NODE_APP_CONFIG = "appConfig"
        const val NODE_PLANS = "plans"
        const val NODE_USERS = "users"
        const val NODE_USAGE = "usage"
        const val NODE_ADMIN_UIDS = "adminUids"
        const val NODE_ANNOUNCEMENTS = "announcements"
        const val NODE_API_KEY_HASHES = "apiKeyHashes"
        const val NODE_REQUEST_LOCKS = "requestLocks"
        private const val MILLIS_PER_DAY = 86_400_000L
    }
}

data class ProtectedBackendAiResponse(
    val text: String,
    val model: String,
    val dailyUsed: Int,
    val dailyLimit: Int,
    val monthlyUsed: Int,
    val monthlyLimit: Int,
    val totalTokens: Int
)
