package com.example.services.device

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
import java.util.UUID

/**
 * Manages user-isolated Firestore storage for Android device command history.
 * Uses single-field whereEqualTo + client-side timestamp sorting (no composite index required)
 * and sanitizes commands before persisting so sensitive payloads are never stored.
 */
class DeviceActionHistory(
    private val db: FirebaseFirestore
) {
    private fun historyCollection() = db.collection(COLLECTION_DEVICE_ACTION_HISTORY)

    fun observeHistory(userId: String, limit: Int = 30): Flow<List<DeviceActionRecord>> = flow {
        val uid = Firebase.auth.currentUser?.uid
        check(!uid.isNullOrBlank() && uid == userId) { "Refusing cross-user device history query." }
        emitAll(
            historyCollection()
                .whereEqualTo("userId", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        DeviceActionRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                        .take(limit)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    Log.w(TAG, "Error observing device_action_history", firestoreError ?: error)
                    throw error
                }
        )
    }

    suspend fun recordAction(
        command: String,
        parsedIntent: String,
        actionAttempted: DeviceActionType,
        resultStatus: String,
        resultSummary: String
    ): Result<Unit> = runCatching {
        val uid = Firebase.auth.currentUser?.uid
            ?: throw IllegalStateException("Authentication required to log device action history.")

        val recordId = "act_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val sanitizedCommand = sanitizeForHistory(command).ifBlank { actionAttempted.displayName }.take(240)
        val sanitizedIntent = parsedIntent.trim().ifBlank { actionAttempted.wireId }.take(120)
        val sanitizedSummary = sanitizeForHistory(resultSummary).ifBlank { "Completed." }.take(300)

        val payload = hashMapOf(
            "userId" to uid,
            "command" to sanitizedCommand,
            "parsedIntent" to sanitizedIntent,
            "actionAttempted" to actionAttempted.wireId,
            "resultStatus" to resultStatus,
            "resultSummary" to sanitizedSummary,
            "createdAt" to FieldValue.serverTimestamp()
        )
        historyCollection().document(recordId).set(payload).await()
    }

    suspend fun clearAllHistory(): Result<Int> = runCatching {
        val uid = Firebase.auth.currentUser?.uid
            ?: throw IllegalStateException("Authentication required to clear device history.")

        val docs = historyCollection()
            .whereEqualTo("userId", uid)
            .get()
            .await()
            .documents

        for (chunk in docs.chunked(400)) {
            val batch = db.batch()
            chunk.forEach { batch.delete(it.reference) }
            batch.commit().await()
        }
        docs.size
    }

    companion object {
        private const val TAG = "DeviceActionHistory"
        const val COLLECTION_DEVICE_ACTION_HISTORY = "device_action_history"

        /**
         * Strips potential API keys, emails, passwords, or long digit sequences
         * before saving command logs to Cloud Firestore.
         */
        fun sanitizeForHistory(raw: String): String {
            return raw
                .replace(Regex("AI" + "za[0-9A-Za-z_\\-]{12,}"), "[REDACTED_KEY]")
                .replace(Regex("\\b\\d{6,}\\b"), "[REDACTED_NUMBER]")
                .replace(Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"), "[REDACTED_EMAIL]")
                .replace(Regex("(password|passcode|pin|otp)\\s*[:=]?\\s*\\S+", RegexOption.IGNORE_CASE), "$1 [REDACTED]")
                .trim()
        }
    }
}
