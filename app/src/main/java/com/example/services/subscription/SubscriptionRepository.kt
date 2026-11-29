package com.example.services.subscription

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Cloud Firestore data layer for configurable subscription products, verified user entitlements,
 * verified purchase records, configurable usage limits, append-only usage telemetry, and feature flags.
 *
 * Uses single-field whereEqualTo queries + client-side sorting (zero composite index requirements).
 */
class SubscriptionRepository(
    private val db: FirebaseFirestore
) {
    fun observeProducts(): Flow<List<SubscriptionProduct>> =
        db.collection(COLLECTION_PRODUCTS)
            .snapshots()
            .map { snapshot ->
                val list = snapshot.toObjects(
                    SubscriptionProduct::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ).filter { it.active }.sortedBy { it.sortOrder }
                if (list.isEmpty()) DefaultSubscriptionCatalog.products else list
            }
            .catch { error ->
                if (isPureCancellation(error)) throw error
                Log.w(TAG, "Falling back to default configurable subscription catalog", error)
                emit(DefaultSubscriptionCatalog.products)
            }

    fun observeUsageLimits(): Flow<Map<PlanTier, UsageLimitConfig>> =
        db.collection(COLLECTION_USAGE_LIMITS)
            .snapshots()
            .map { snapshot ->
                val fetched = snapshot.toObjects(
                    UsageLimitConfig::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ).associateBy { it.tierEnum }
                DefaultSubscriptionCatalog.usageLimits + fetched
            }
            .catch { error ->
                if (isPureCancellation(error)) throw error
                Log.w(TAG, "Falling back to default usage limits", error)
                emit(DefaultSubscriptionCatalog.usageLimits)
            }

    fun observeFeatureFlags(): Flow<Map<String, FeatureFlagConfig>> =
        db.collection(COLLECTION_FEATURE_FLAGS)
            .snapshots()
            .map { snapshot ->
                val defaults = DefaultSubscriptionCatalog.featureFlags.associateBy { it.id }
                val fetched = snapshot.toObjects(
                    FeatureFlagConfig::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ).associateBy { it.id }
                defaults + fetched
            }
            .catch { error ->
                if (isPureCancellation(error)) throw error
                Log.w(TAG, "Falling back to default feature flags", error)
                emit(DefaultSubscriptionCatalog.featureFlags.associateBy { it.id })
            }

    fun observeEntitlement(userId: String): Flow<SubscriptionEntitlement?> = flow {
        val uid = Firebase.auth.currentUser?.uid
        check(!uid.isNullOrBlank() && uid == userId) { "Refusing cross-user entitlement query." }
        emitAll(
            db.collection(COLLECTION_ENTITLEMENTS)
                .document(uid)
                .snapshots()
                .map { doc ->
                    if (!doc.exists()) null
                    else doc.toObject(
                        SubscriptionEntitlement::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    if (isPureCancellation(error)) throw error
                    Log.w(TAG, "Error observing subscription_entitlements", error)
                    emit(null)
                }
        )
    }

    fun observePurchaseRecords(userId: String): Flow<List<PurchaseRecord>> = flow {
        val uid = Firebase.auth.currentUser?.uid
        check(!uid.isNullOrBlank() && uid == userId) { "Refusing cross-user purchase history query." }
        emitAll(
            db.collection(COLLECTION_PURCHASE_RECORDS)
                .whereEqualTo("userId", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        PurchaseRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.purchasedAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    if (isPureCancellation(error)) throw error
                    Log.w(TAG, "Error observing purchase_records", error)
                    emit(emptyList())
                }
        )
    }

    fun observeUsageRecords(userId: String): Flow<List<UsageRecord>> = flow {
        val uid = Firebase.auth.currentUser?.uid
        check(!uid.isNullOrBlank() && uid == userId) { "Refusing cross-user usage query." }
        emitAll(
            db.collection(COLLECTION_USAGE_RECORDS)
                .whereEqualTo("userId", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        UsageRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    if (isPureCancellation(error)) throw error
                    Log.w(TAG, "Error observing usage_records", error)
                    emit(emptyList())
                }
        )
    }

    suspend fun recordUsage(
        usageType: String,
        modelId: String,
        planTier: PlanTier,
        tokenEstimate: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<Unit> = runCatching {
        val uid = Firebase.auth.currentUser?.uid
            ?: throw IllegalStateException("Authentication required to record usage.")
        val (dayKey, monthKey) = formatUtcDateKeys(nowMillis)
        val recordId = "usg_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val payload = hashMapOf(
            "userId" to uid,
            "usageType" to usageType,
            "modelId" to modelId,
            "planTier" to planTier.wireId,
            "dayKey" to dayKey,
            "monthKey" to monthKey,
            "tokenEstimate" to tokenEstimate.coerceIn(0, 200_000),
            "createdAt" to FieldValue.serverTimestamp()
        )
        db.collection(COLLECTION_USAGE_RECORDS).document(recordId).set(payload).await()
    }

    suspend fun refreshEntitlementOnce(userId: String): Result<SubscriptionEntitlement?> = runCatching {
        val uid = Firebase.auth.currentUser?.uid
        check(!uid.isNullOrBlank() && uid == userId) { "Authentication required." }
        val snap = db.collection(COLLECTION_ENTITLEMENTS).document(uid).get().await()
        if (!snap.exists()) null
        else snap.toObject(
            SubscriptionEntitlement::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        )
    }

    private fun isPureCancellation(error: Throwable): Boolean {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        return firestoreError == null && error is CancellationException
    }

    companion object {
        private const val TAG = "SubscriptionRepository"
        const val COLLECTION_PRODUCTS = "subscription_products"
        const val COLLECTION_ENTITLEMENTS = "subscription_entitlements"
        const val COLLECTION_PURCHASE_RECORDS = "purchase_records"
        const val COLLECTION_USAGE_LIMITS = "usage_limits"
        const val COLLECTION_USAGE_RECORDS = "usage_records"
        const val COLLECTION_FEATURE_FLAGS = "feature_flags"

        fun formatUtcDateKeys(epochMillis: Long): Pair<String, String> {
            val utc = TimeZone.getTimeZone("UTC")
            val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = utc }
            val monthFmt = SimpleDateFormat("yyyy-MM", Locale.US).apply { timeZone = utc }
            val date = Date(epochMillis)
            return dayFmt.format(date) to monthFmt.format(date)
        }
    }
}
