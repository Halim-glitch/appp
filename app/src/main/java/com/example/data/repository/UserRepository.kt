package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.core.firebase.OperationType
import com.example.core.firebase.handleFirestoreError
import com.example.data.model.UserPreferences
import com.example.data.model.UserProfile
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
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

class UserRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeUserProfile(userId: String): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user profile observation." }
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeUserPreferences(userId: String): Flow<UserPreferences?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user preferences observation." }
        val path = "user_preferences/$uid"
        emitAll(
            db.collection("user_preferences").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserPreferences::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureUserInitialized(
        firebaseUser: FirebaseUser,
        preferredDisplayName: String? = null
    ): Result<Unit> {
        val uid = firebaseUser.uid
        var activePath = "users/$uid"
        return try {
            val currentUid = requireUserId()
            check(currentUid == uid) { "Authenticated UID mismatch." }

            val userDocRef = db.collection("users").document(uid)
            val userSnap = userDocRef.get().await()

            val sanitizedCustomName = preferredDisplayName
                ?.trim()
                ?.take(80)
                ?.takeIf { it.isNotEmpty() }

            val verifiedPhone = firebaseUser.phoneNumber
                ?.trim()
                ?.take(24)
                ?.takeIf { it.isNotEmpty() }

            val providerIds = com.example.core.firebase.extractLinkedProviderIds(firebaseUser)
            val resolvedPhoto = firebaseUser.photoUrl?.toString()?.take(500)
            val realEmail = firebaseUser.email
                ?.trim()
                ?.take(254)
                ?.takeIf { it.length >= 3 }

            if (!userSnap.exists()) {
                val resolvedName = (sanitizedCustomName
                    ?: firebaseUser.displayName?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
                    ?: "Nova Explorer")
                val resolvedEmail = realEmail ?: "user_${uid.take(8)}@nova.local"

                val profilePayload = buildMap<String, Any> {
                    put("userId", uid)
                    put("displayName", resolvedName)
                    put("email", resolvedEmail)
                    if (!verifiedPhone.isNullOrBlank()) {
                        put("phoneNumber", verifiedPhone)
                    }
                    if (!resolvedPhoto.isNullOrBlank()) {
                        put("photoUrl", resolvedPhoto)
                    }
                    if (providerIds.isNotEmpty()) {
                        put("authProviders", providerIds)
                    }
                    put("planTier", "free")
                    put("onboardingComplete", true)
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                    put("lastSignInAt", FieldValue.serverTimestamp())
                }
                userDocRef.set(profilePayload).await()
            } else {
                val existingName = userSnap.getString("displayName").orEmpty()
                val existingEmail = userSnap.getString("email").orEmpty()
                val updates = buildMap<String, Any> {
                    if (sanitizedCustomName != null) {
                        put("displayName", sanitizedCustomName)
                    } else if (existingName.isBlank() || existingName == "Nova Explorer") {
                        firebaseUser.displayName?.trim()?.take(80)?.takeIf { it.isNotEmpty() }?.let {
                            put("displayName", it)
                        }
                    }
                    if (realEmail != null && (existingEmail.isBlank() || existingEmail.endsWith("@nova.local"))) {
                        put("email", realEmail)
                    }
                    if (!verifiedPhone.isNullOrBlank()) {
                        put("phoneNumber", verifiedPhone)
                    }
                    if (!resolvedPhoto.isNullOrBlank()) {
                        put("photoUrl", resolvedPhoto)
                    }
                    if (providerIds.isNotEmpty()) {
                        put("authProviders", providerIds)
                    }
                    put("lastSignInAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                userDocRef.update(updates).await()
            }

            activePath = "user_preferences/$uid"
            val prefsDocRef = db.collection("user_preferences").document(uid)
            val prefsSnap = prefsDocRef.get().await()
            if (!prefsSnap.exists()) {
                val prefsPayload = mapOf(
                    "userId" to uid,
                    "voiceEnabled" to true,
                    "hapticsEnabled" to true,
                    "ambientOrbEffects" to true,
                    "wakeWordEnabled" to false,
                    "voiceSpeed" to 1.0,
                    "preferredModel" to UserPreferences.DEFAULT_GEMINI_MODEL,
                    "privacyAnalyticsEnabled" to false,
                    "preferredLanguage" to UserPreferences.LANG_ENGLISH,
                    "assistantName" to UserPreferences.DEFAULT_ASSISTANT_NAME,
                    "responseStyle" to UserPreferences.STYLE_BALANCED,
                    "voiceName" to "",
                    "memoryEnabled" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                prefsDocRef.set(prefsPayload).await()
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, activePath)
            Result.failure(e)
        }
    }

    suspend fun updateDisplayName(newDisplayName: String): Result<Unit> {
        val trimmed = newDisplayName.trim()
        if (trimmed.isEmpty() || trimmed.length > 80) {
            return Result.failure(IllegalArgumentException("Display name must be 1 to 80 characters."))
        }
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid)
            path = docRef.path
            docRef.update(
                mapOf(
                    "displayName" to trimmed,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updatePreferences(
        voiceEnabled: Boolean? = null,
        hapticsEnabled: Boolean? = null,
        ambientOrbEffects: Boolean? = null,
        wakeWordEnabled: Boolean? = null,
        voiceSpeed: Double? = null,
        preferredModel: String? = null,
        privacyAnalyticsEnabled: Boolean? = null,
        preferredLanguage: String? = null,
        assistantName: String? = null,
        responseStyle: String? = null,
        voiceName: String? = null,
        memoryEnabled: Boolean? = null
    ): Result<Unit> {
        var path = "user_preferences/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val updates = buildMap<String, Any> {
                voiceEnabled?.let { put("voiceEnabled", it) }
                hapticsEnabled?.let { put("hapticsEnabled", it) }
                ambientOrbEffects?.let { put("ambientOrbEffects", it) }
                wakeWordEnabled?.let { put("wakeWordEnabled", it) }
                voiceSpeed?.let {
                    val clamped = it.coerceIn(0.5, 2.0)
                    put("voiceSpeed", clamped)
                }
                preferredModel?.let {
                    require(it in UserPreferences.SUPPORTED_MODELS) {
                        "Unsupported model selection."
                    }
                    put("preferredModel", it)
                }
                privacyAnalyticsEnabled?.let { put("privacyAnalyticsEnabled", it) }
                preferredLanguage?.let {
                    require(it in UserPreferences.SUPPORTED_LANGUAGES) {
                        "Unsupported language selection."
                    }
                    put("preferredLanguage", it)
                }
                assistantName?.let {
                    val cleaned = it.trim()
                    require(cleaned.isNotEmpty() && cleaned.length <= 40) {
                        "Assistant name must be 1 to 40 characters."
                    }
                    put("assistantName", cleaned)
                }
                responseStyle?.let {
                    require(it in UserPreferences.SUPPORTED_RESPONSE_STYLES) {
                        "Unsupported response style."
                    }
                    put("responseStyle", it)
                }
                voiceName?.let {
                    put("voiceName", it.trim().take(80))
                }
                memoryEnabled?.let { put("memoryEnabled", it) }
                put("updatedAt", FieldValue.serverTimestamp())
            }
            if (updates.size <= 1) return Result.success(Unit)

            val docRef = db.collection("user_preferences").document(uid)
            path = docRef.path
            docRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }
}
