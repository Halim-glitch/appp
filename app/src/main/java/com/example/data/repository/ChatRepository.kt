package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.core.firebase.OperationType
import com.example.core.firebase.handleFirestoreError
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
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

class ChatRepository(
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

    fun observeSessions(userId: String): Flow<List<ChatSession>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user session query." }
        val path = "chat_sessions"
        emitAll(
            db.collection(path)
                .whereEqualTo("userId", uid)
                .limit(MAX_SESSIONS_LIMIT)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatSession::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedWith(
                        compareByDescending<ChatSession> { it.pinned }
                            .thenByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeMessages(userId: String, sessionId: String): Flow<List<ChatMessage>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user message query." }
        require(sessionId.isNotBlank()) { "Session ID must not be blank." }
        val path = "chat_messages"
        emitAll(
            db.collection(path)
                .whereEqualTo("userId", uid)
                .whereEqualTo("sessionId", sessionId)
                .limit(MAX_MESSAGES_LIMIT)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createSession(
        title: String = "New Nova Session",
        mode: String = ChatSession.MODE_CHAT
    ): Result<String> {
        val safeTitle = title.trim().ifEmpty { "New Nova Session" }.take(120)
        val safeMode = if (mode in listOf(
                ChatSession.MODE_CHAT,
                ChatSession.MODE_VOICE,
                ChatSession.MODE_TOOLS
            )
        ) mode else ChatSession.MODE_CHAT

        var path = "chat_sessions"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("chat_sessions").document()
            path = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "preview" to "",
                "mode" to safeMode,
                "pinned" to false,
                "messageCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun sendUserMessage(
        sessionId: String,
        content: String,
        currentSessionTitle: String,
        inputSource: String = ChatMessage.INPUT_TEXT
    ): Result<Unit> {
        val trimmed = content.trim()
        if (trimmed.isEmpty() || trimmed.length > 10000) {
            return Result.failure(IllegalArgumentException("Message must be 1 to 10000 characters."))
        }
        val safeSource = if (inputSource in listOf(
                ChatMessage.INPUT_TEXT,
                ChatMessage.INPUT_VOICE
            )
        ) inputSource else ChatMessage.INPUT_TEXT

        var path = "chat_messages"
        return try {
            val uid = requireUserId()
            require(sessionId.isNotBlank()) { "Session ID is required." }

            val msgRef = db.collection("chat_messages").document()
            path = msgRef.path
            val msgPayload = mapOf(
                "userId" to uid,
                "sessionId" to sessionId,
                "role" to ChatMessage.ROLE_USER,
                "content" to trimmed,
                "inputSource" to safeSource,
                "createdAt" to FieldValue.serverTimestamp()
            )
            msgRef.set(msgPayload).await()

            val sessionRef = db.collection("chat_sessions").document(sessionId)
            path = sessionRef.path
            val updatedTitle = if (currentSessionTitle == "New Nova Session" || currentSessionTitle.isBlank()) {
                trimmed.take(48)
            } else {
                currentSessionTitle.take(120)
            }
            sessionRef.update(
                mapOf(
                    "title" to updatedTitle,
                    "preview" to trimmed.take(140),
                    "messageCount" to FieldValue.increment(1L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun saveAssistantMessage(
        sessionId: String,
        content: String,
        currentSessionTitle: String,
        inputSource: String = ChatMessage.INPUT_TEXT
    ): Result<Unit> {
        val trimmed = content.trim().take(10000)
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Assistant response cannot be empty."))
        }
        val safeSource = if (inputSource in listOf(
                ChatMessage.INPUT_TEXT,
                ChatMessage.INPUT_VOICE
            )
        ) inputSource else ChatMessage.INPUT_TEXT

        var path = "chat_messages"
        return try {
            val uid = requireUserId()
            require(sessionId.isNotBlank()) { "Session ID is required." }

            val msgRef = db.collection("chat_messages").document()
            path = msgRef.path
            val msgPayload = mapOf(
                "userId" to uid,
                "sessionId" to sessionId,
                "role" to ChatMessage.ROLE_ASSISTANT,
                "content" to trimmed,
                "inputSource" to safeSource,
                "createdAt" to FieldValue.serverTimestamp()
            )
            msgRef.set(msgPayload).await()

            val sessionRef = db.collection("chat_sessions").document(sessionId)
            path = sessionRef.path
            val safeTitle = currentSessionTitle.trim().ifEmpty { "Nova Session" }.take(120)
            sessionRef.update(
                mapOf(
                    "title" to safeTitle,
                    "preview" to trimmed.replace("\n", " ").take(140),
                    "messageCount" to FieldValue.increment(1L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun renameSession(sessionId: String, newTitle: String): Result<Unit> {
        val cleaned = newTitle.trim()
        if (cleaned.isEmpty() || cleaned.length > 120) {
            return Result.failure(IllegalArgumentException("Conversation title must be 1 to 120 characters."))
        }
        var path = "chat_sessions/$sessionId"
        return try {
            requireUserId()
            require(sessionId.isNotBlank())
            val sessionRef = db.collection("chat_sessions").document(sessionId)
            path = sessionRef.path
            sessionRef.update(
                mapOf(
                    "title" to cleaned,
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

    suspend fun togglePinSession(sessionId: String, currentTitle: String, pinned: Boolean): Result<Unit> {
        var path = "chat_sessions/$sessionId"
        return try {
            requireUserId()
            require(sessionId.isNotBlank())
            val sessionRef = db.collection("chat_sessions").document(sessionId)
            path = sessionRef.path
            sessionRef.update(
                mapOf(
                    "title" to currentTitle.trim().ifEmpty { "Nova Session" }.take(120),
                    "pinned" to pinned,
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

    suspend fun deleteSession(sessionId: String): Result<Unit> {
        var path = "chat_sessions/$sessionId"
        return try {
            val uid = requireUserId()
            require(sessionId.isNotBlank())

            // Clean up child messages in chunked WriteBatches while scoped to userId
            val messagesSnap = db.collection("chat_messages")
                .whereEqualTo("userId", uid)
                .whereEqualTo("sessionId", sessionId)
                .get()
                .await()
            deleteDocumentsInBatches(messagesSnap.documents)

            val sessionRef = db.collection("chat_sessions").document(sessionId)
            path = sessionRef.path
            sessionRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun clearAllHistory(): Result<Int> {
        var path = "chat_messages"
        return try {
            val uid = requireUserId()
            val messagesSnap = db.collection("chat_messages")
                .whereEqualTo("userId", uid)
                .get()
                .await()
            deleteDocumentsInBatches(messagesSnap.documents)

            path = "chat_sessions"
            val sessionsSnap = db.collection("chat_sessions")
                .whereEqualTo("userId", uid)
                .get()
                .await()
            deleteDocumentsInBatches(sessionsSnap.documents)
            Result.success(sessionsSnap.size())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    private suspend fun deleteDocumentsInBatches(docs: List<DocumentSnapshot>) {
        docs.chunked(MAX_BATCH_DELETE_SIZE).forEach { chunk ->
            val batch = db.batch()
            chunk.forEach { doc -> batch.delete(doc.reference) }
            batch.commit().await()
        }
    }

    private companion object {
        const val MAX_SESSIONS_LIMIT = 100L
        const val MAX_MESSAGES_LIMIT = 300L
        const val MAX_BATCH_DELETE_SIZE = 450
    }
}
