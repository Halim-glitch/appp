package com.example.core.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private const val AUTH_TAG = "NovaAuth"

/**
 * Deterministic Firebase Auth session resolution state used by the Splash Screen and root router.
 * Guarantees we never flash the Login screen while Firebase Auth is still restoring the persisted session.
 */
sealed interface AuthSessionState {
    data object Checking : AuthSessionState
    data class Authenticated(val user: FirebaseUser) : AuthSessionState
    data object Unauthenticated : AuthSessionState
}

/**
 * Outcome of an authentication or linking attempt.
 */
sealed interface AuthOperationResult {
    data class Success(val user: FirebaseUser?) : AuthOperationResult
    data object Cancelled : AuthOperationResult
    data class AccountLinkRequired(
        val email: String?,
        val pendingCredential: AuthCredential,
        val message: String
    ) : AuthOperationResult
    data class Error(val message: String, val code: String? = null) : AuthOperationResult
}

/**
 * Callbacks emitted by Firebase Phone Authentication (`PhoneAuthProvider.verifyPhoneNumber`).
 */
interface PhoneVerificationListener {
    fun onCodeSent(verificationId: String, resendToken: PhoneAuthProvider.ForceResendingToken)
    fun onAutoVerified(credential: PhoneAuthCredential)
    fun onVerificationFailed(error: MappedAuthError)
    fun onAutoRetrievalTimeout(verificationId: String)
}

fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        trySend(firebaseAuth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

/**
 * Emits [AuthSessionState.Authenticated] or [AuthSessionState.Unauthenticated] only after
 * Firebase Auth invokes its authoritative [FirebaseAuth.AuthStateListener].
 */
fun FirebaseAuth.authSessionStateFlow(): Flow<AuthSessionState> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        val user = firebaseAuth.currentUser
        trySend(
            if (user != null) {
                AuthSessionState.Authenticated(user)
            } else {
                AuthSessionState.Unauthenticated
            }
        )
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun resolveDefaultWebClientId(context: Context): String? {
    return runCatching {
        context.getString(R.string.default_web_client_id).trim()
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * Silent Google Credential Manager auto sign-in for returning authorized accounts.
 * Uses a single credential option per GetCredentialRequest for Android API 35/36 responsiveness.
 */
fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
    scope: CoroutineScope
) {
    if (Firebase.auth.currentUser != null) {
        onAuthSuccess()
        return
    }
    val clientId = resolveDefaultWebClientId(context) ?: run {
        onUnauthenticated()
        return
    }
    val googleIdOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(clientId)
        .setAutoSelectEnabled(true)
        .build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(googleIdOption)
        .build()

    scope.launch {
        try {
            val activity = context.findActivity() ?: run {
                onUnauthenticated()
                return@launch
            }
            val cred = credentialManager.getCredential(activity, request).credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                Firebase.auth.signInWithCredential(
                    GoogleAuthProvider.getCredential(token, null)
                ).await()
                onAuthSuccess()
            } else {
                onUnauthenticated()
            }
        } catch (_: Exception) {
            onUnauthenticated()
        }
    }
}

/**
 * Interactive Google Sign-In via Jetpack Credential Manager (`GetSignInWithGoogleOption`).
 * Supports account collision detection so existing accounts can be linked safely without duplicates.
 */
suspend fun performGoogleSignIn(
    context: Context,
    credentialManager: CredentialManager,
    pendingDisplayName: String? = null
): AuthOperationResult {
    val projectId = runCatching { Firebase.auth.app.options.projectId }.getOrNull() ?: "unknown"
    val packageName = context.packageName
    Log.i(AUTH_TAG, "performGoogleSignIn initiated [Project: $projectId, Package: $packageName]")

    val clientId = resolveDefaultWebClientId(context)
        ?: run {
            Log.e(AUTH_TAG, "performGoogleSignIn aborted: missing default_web_client_id [Project: $projectId, Package: $packageName]")
            return AuthOperationResult.Error(
                message = context.getString(R.string.auth_error_missing_client_id),
                code = "MISSING_CLIENT_ID"
            )
        }
    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    var googleAuthCredential: AuthCredential? = null
    return try {
        val activity = context.findActivity()
            ?: return AuthOperationResult.Error("Unable to open Google Sign-In dialog from current context.")

        Log.i(AUTH_TAG, "Calling credentialManager.getCredential [Project: $projectId]")
        val credResult = credentialManager.getCredential(activity, request)
        val cred = credResult.credential

        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val idTokenResult = runCatching { GoogleIdTokenCredential.createFrom(cred.data).idToken }
            val idToken = idTokenResult.getOrNull()
            if (idToken == null) {
                Log.e(AUTH_TAG, "Google ID token parsing failed [Project: $projectId]")
                return AuthOperationResult.Error(context.getString(R.string.auth_error_unexpected_credential), "ID_TOKEN_PARSE_FAILED")
            }
            Log.i(AUTH_TAG, "Google ID token parsed successfully [Project: $projectId]")

            val firebaseCred = GoogleAuthProvider.getCredential(idToken, null)
            googleAuthCredential = firebaseCred

            Log.i(AUTH_TAG, "Calling Firebase signInWithCredential [Project: $projectId]")
            val authResult = Firebase.auth.signInWithCredential(firebaseCred).await()
            val firebaseUser = authResult.user
            val observedUid = firebaseUser?.uid
            Log.i(AUTH_TAG, "Firebase signInWithCredential succeeded [Project: $projectId, UID: $observedUid, AuthStateObserved: ${firebaseUser != null}]")

            val cleanName = pendingDisplayName?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
            if (cleanName != null && firebaseUser?.displayName.isNullOrBlank()) {
                val update = UserProfileChangeRequest.Builder()
                    .setDisplayName(cleanName)
                    .build()
                runCatching { firebaseUser?.updateProfile(update)?.await() }
            }
            AuthOperationResult.Success(firebaseUser)
        } else {
            Log.e(AUTH_TAG, "Unexpected credential type returned: ${cred.javaClass.simpleName} [Project: $projectId]")
            AuthOperationResult.Error(context.getString(R.string.auth_error_unexpected_credential), "UNEXPECTED_CREDENTIAL_TYPE")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: GetCredentialCancellationException) {
        Log.w(AUTH_TAG, "Google Sign-In cancelled by user [Project: $projectId]")
        AuthOperationResult.Cancelled
    } catch (e: Exception) {
        val exType = e.javaClass.name
        val firebaseErrorCode = (e as? com.google.firebase.auth.FirebaseAuthException)?.errorCode
        Log.e(AUTH_TAG, "Google Sign-In failed [Project: $projectId, ExType: $exType, FirebaseCode: $firebaseErrorCode]: ${e.message}")
        when (val mapped = AuthErrorMapper.map(e)) {
            MappedAuthError.Cancelled -> AuthOperationResult.Cancelled
            is MappedAuthError.AccountExistsWithDifferentCredential -> {
                val credToLink = googleAuthCredential
                if (credToLink != null) {
                    AuthOperationResult.AccountLinkRequired(
                        email = mapped.email,
                        pendingCredential = credToLink,
                        message = mapped.userMessage
                    )
                } else {
                    AuthOperationResult.Error(mapped.userMessage, "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL")
                }
            }
            is MappedAuthError.Standard -> AuthOperationResult.Error(mapped.userMessage, mapped.code)
        }
    }
}

/**
 * Legacy callback wrapper preserved for compatibility.
 */
fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: () -> Unit = {}
) {
    scope.launch {
        when (val result = performGoogleSignIn(context, credentialManager)) {
            is AuthOperationResult.Success -> onAuthSuccess()
            AuthOperationResult.Cancelled -> onAuthCancelled()
            is AuthOperationResult.AccountLinkRequired -> onAuthError(result.message)
            is AuthOperationResult.Error -> onAuthError(result.message)
        }
    }
}

/**
 * Signs in with Firebase Email & Password and optionally links a pending credential safely
 * onto the same authenticated UID.
 */
suspend fun performEmailSignIn(
    email: String,
    password: String,
    pendingCredentialToLink: AuthCredential? = null
): AuthOperationResult {
    val cleanEmail = email.trim()
    AuthInputValidator.validateEmail(cleanEmail)?.let {
        return AuthOperationResult.Error(it, "VALIDATION_EMAIL")
    }
    AuthInputValidator.validateLoginPassword(password)?.let {
        return AuthOperationResult.Error(it, "VALIDATION_PASSWORD")
    }

    return try {
        val result = Firebase.auth.signInWithEmailAndPassword(cleanEmail, password).await()
        val user = result.user
        if (user != null && pendingCredentialToLink != null) {
            runCatching { user.linkWithCredential(pendingCredentialToLink).await() }
                .onFailure { linkErr ->
                    Log.w(AUTH_TAG, "Post-signin credential link skipped: ${linkErr.javaClass.simpleName}")
                }
        }
        AuthOperationResult.Success(user)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Email sign-in failed: ${e.javaClass.simpleName}")
        when (val mapped = AuthErrorMapper.map(e)) {
            MappedAuthError.Cancelled -> AuthOperationResult.Cancelled
            is MappedAuthError.AccountExistsWithDifferentCredential ->
                AuthOperationResult.Error(mapped.userMessage, "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL")
            is MappedAuthError.Standard ->
                AuthOperationResult.Error(mapped.userMessage, mapped.code)
        }
    }
}

/**
 * Registers a new Firebase Auth account with Full Name, Email, and Password.
 * Updates Firebase Auth displayName immediately and optionally sends a verification email.
 */
suspend fun performEmailRegistration(
    fullName: String,
    email: String,
    password: String,
    sendVerificationEmail: Boolean = false
): AuthOperationResult {
    val cleanName = fullName.trim().take(80)
    val cleanEmail = email.trim()
    AuthInputValidator.validateFullName(cleanName)?.let {
        return AuthOperationResult.Error(it, "VALIDATION_NAME")
    }
    AuthInputValidator.validateEmail(cleanEmail)?.let {
        return AuthOperationResult.Error(it, "VALIDATION_EMAIL")
    }
    AuthInputValidator.validateRegistrationPassword(password)?.let {
        return AuthOperationResult.Error(it, "VALIDATION_PASSWORD")
    }

    return try {
        val result = Firebase.auth.createUserWithEmailAndPassword(cleanEmail, password).await()
        val user = result.user
        if (user != null) {
            val update = UserProfileChangeRequest.Builder()
                .setDisplayName(cleanName)
                .build()
            runCatching { user.updateProfile(update).await() }
            if (sendVerificationEmail) {
                runCatching { user.sendEmailVerification().await() }
            }
        }
        AuthOperationResult.Success(user)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Email registration failed: ${e.javaClass.simpleName}")
        when (val mapped = AuthErrorMapper.map(e)) {
            MappedAuthError.Cancelled -> AuthOperationResult.Cancelled
            is MappedAuthError.AccountExistsWithDifferentCredential ->
                AuthOperationResult.Error(mapped.userMessage, "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL")
            is MappedAuthError.Standard ->
                AuthOperationResult.Error(mapped.userMessage, mapped.code)
        }
    }
}

/**
 * Sends a Firebase password reset email. Treats non-existent user errors cleanly so account
 * existence is never unnecessarily enumerated.
 */
suspend fun performPasswordReset(email: String): Result<Unit> {
    val cleanEmail = email.trim()
    AuthInputValidator.validateEmail(cleanEmail)?.let {
        return Result.failure(IllegalArgumentException(it))
    }
    return try {
        Firebase.auth.sendPasswordResetEmail(cleanEmail).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Password reset error: ${e.javaClass.simpleName}")
        val mapped = AuthErrorMapper.mapPasswordResetError(e)
        if (mapped == null) {
            // Non-enumerating confirmation: do not reveal whether account exists
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(mapped.userMessage))
        }
    }
}

/**
 * Starts real Firebase Phone Number verification via SMS OTP (`PhoneAuthProvider.verifyPhoneNumber`).
 * Never uses fake/hardcoded OTPs and never stores OTP codes locally or in Firestore.
 */
fun startPhoneNumberVerification(
    context: Context,
    e164PhoneNumber: String,
    resendToken: PhoneAuthProvider.ForceResendingToken? = null,
    timeoutSeconds: Long = 60L,
    listener: PhoneVerificationListener
) {
    val activity = context.findActivity()
    if (activity == null) {
        listener.onVerificationFailed(
            MappedAuthError.Standard(
                code = "MISSING_ACTIVITY",
                userMessage = "Unable to start phone verification from the current screen."
            )
        )
        return
    }

    val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
        override fun onVerificationCompleted(credential: PhoneAuthCredential) {
            // Automatic SMS retrieval or instant verification succeeded
            listener.onAutoVerified(credential)
        }

        override fun onVerificationFailed(e: FirebaseException) {
            val projectId = runCatching { Firebase.auth.app.options.projectId }.getOrNull() ?: "unknown"
            val errorCode = (e as? com.google.firebase.auth.FirebaseAuthException)?.errorCode ?: e.javaClass.simpleName
            Log.e(AUTH_TAG, "Phone verification failed [Project: $projectId, Code: $errorCode]: ${e.message}")
            listener.onVerificationFailed(AuthErrorMapper.map(e))
        }

        override fun onCodeSent(
            verificationId: String,
            token: PhoneAuthProvider.ForceResendingToken
        ) {
            listener.onCodeSent(verificationId, token)
        }

        override fun onCodeAutoRetrievalTimeOut(verificationId: String) {
            listener.onAutoRetrievalTimeout(verificationId)
        }
    }

    try {
        val builder = PhoneAuthOptions.newBuilder(Firebase.auth)
            .setPhoneNumber(e164PhoneNumber)
            .setTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .setActivity(activity)
            .setCallbacks(callbacks)
        if (resendToken != null) {
            builder.setForceResendingToken(resendToken)
        }
        PhoneAuthProvider.verifyPhoneNumber(builder.build())
    } catch (e: Exception) {
        val projectId = runCatching { Firebase.auth.app.options.projectId }.getOrNull() ?: "unknown"
        val errorCode = (e as? com.google.firebase.auth.FirebaseAuthException)?.errorCode ?: e.javaClass.simpleName
        Log.e(AUTH_TAG, "PhoneAuthOptions launch exception [Project: $projectId, Code: $errorCode]: ${e.message}")
        listener.onVerificationFailed(AuthErrorMapper.map(e))
    }
}

/**
 * Completes sign-in using a verified [PhoneAuthCredential] (either from user-entered 6-digit OTP
 * or Android automatic SMS verification).
 */
suspend fun performPhoneCredentialSignIn(
    credential: PhoneAuthCredential,
    fullNameIfRegistering: String? = null,
    pendingCredentialToLink: AuthCredential? = null
): AuthOperationResult {
    return try {
        val result = Firebase.auth.signInWithCredential(credential).await()
        val user = result.user
        val cleanName = fullNameIfRegistering?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
        if (user != null && cleanName != null && user.displayName.isNullOrBlank()) {
            val update = UserProfileChangeRequest.Builder()
                .setDisplayName(cleanName)
                .build()
            runCatching { user.updateProfile(update).await() }
        }
        if (user != null && pendingCredentialToLink != null) {
            runCatching { user.linkWithCredential(pendingCredentialToLink).await() }
                .onFailure { linkErr ->
                    Log.w(AUTH_TAG, "Post-phone-signin link skipped: ${linkErr.javaClass.simpleName}")
                }
        }
        AuthOperationResult.Success(user)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Phone credential sign-in failed: ${e.javaClass.simpleName}")
        when (val mapped = AuthErrorMapper.map(e)) {
            MappedAuthError.Cancelled -> AuthOperationResult.Cancelled
            is MappedAuthError.AccountExistsWithDifferentCredential ->
                AuthOperationResult.AccountLinkRequired(
                    email = mapped.email,
                    pendingCredential = credential,
                    message = mapped.userMessage
                )
            is MappedAuthError.Standard ->
                AuthOperationResult.Error(mapped.userMessage, mapped.code)
        }
    }
}

/**
 * Links Google Sign-In to the currently authenticated Firebase user, preserving the exact same UID.
 */
suspend fun linkGoogleToCurrentUser(
    context: Context,
    credentialManager: CredentialManager
): AuthOperationResult {
    val currentUser = Firebase.auth.currentUser
        ?: return AuthOperationResult.Error("Sign in first to link another sign-in method.")
    val clientId = resolveDefaultWebClientId(context)
        ?: return AuthOperationResult.Error(context.getString(R.string.auth_error_missing_client_id))

    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    return try {
        val activity = context.findActivity()
            ?: return AuthOperationResult.Error("Activity context required to link Google account.")
        val cred = credentialManager.getCredential(activity, request).credential
        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val idToken = GoogleIdTokenCredential.createFrom(cred.data).idToken
            val googleCred = GoogleAuthProvider.getCredential(idToken, null)
            val linked = currentUser.linkWithCredential(googleCred).await()
            AuthOperationResult.Success(linked.user)
        } else {
            AuthOperationResult.Error(context.getString(R.string.auth_error_unexpected_credential))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: GetCredentialCancellationException) {
        Log.w(AUTH_TAG, "Google account linking cancelled by user")
        AuthOperationResult.Cancelled
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Google account linking failed: ${e.javaClass.simpleName}")
        val mapped = AuthErrorMapper.map(e)
        AuthOperationResult.Error(mapped.userMessage)
    }
}

/**
 * Links a verified [PhoneAuthCredential] to the currently authenticated Firebase user,
 * preserving the same Firebase UID and avoiding duplicate profiles.
 */
suspend fun linkPhoneCredentialToCurrentUser(
    credential: PhoneAuthCredential
): AuthOperationResult {
    val currentUser = Firebase.auth.currentUser
        ?: return AuthOperationResult.Error("Sign in first to link a phone number.")
    return try {
        val linked = currentUser.linkWithCredential(credential).await()
        AuthOperationResult.Success(linked.user)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Phone account linking failed: ${e.javaClass.simpleName}")
        val mapped = AuthErrorMapper.map(e)
        AuthOperationResult.Error(mapped.userMessage)
    }
}

/**
 * Links an Email & Password credential to the currently authenticated Firebase user.
 */
suspend fun linkEmailPasswordToCurrentUser(
    email: String,
    password: String
): AuthOperationResult {
    val currentUser = Firebase.auth.currentUser
        ?: return AuthOperationResult.Error("Sign in first to link an email and password.")
    val cleanEmail = email.trim()
    AuthInputValidator.validateEmail(cleanEmail)?.let {
        return AuthOperationResult.Error(it)
    }
    AuthInputValidator.validateRegistrationPassword(password)?.let {
        return AuthOperationResult.Error(it)
    }
    return try {
        val credential = EmailAuthProvider.getCredential(cleanEmail, password)
        val linked = currentUser.linkWithCredential(credential).await()
        AuthOperationResult.Success(linked.user)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Email account linking failed: ${e.javaClass.simpleName}")
        val mapped = AuthErrorMapper.map(e)
        AuthOperationResult.Error(mapped.userMessage)
    }
}

/**
 * Returns the distinct linked provider IDs for the given [FirebaseUser] (e.g. `google.com`, `password`, `phone`).
 */
fun extractLinkedProviderIds(user: FirebaseUser): List<String> {
    return user.providerData
        .mapNotNull { it.providerId.trim().takeIf { id -> id.isNotEmpty() && id != "firebase" } }
        .distinct()
        .take(6)
}

fun signOutUser(
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onSignOutComplete: () -> Unit = {}
) {
    scope.launch {
        withContext(NonCancellable) {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(AUTH_TAG, "Failed to clear credential state: ${e.javaClass.simpleName}")
            } finally {
                Firebase.auth.signOut()
                onSignOutComplete()
            }
        }
    }
}

// Preserved legacy wrappers for backward compatibility with any existing callers
fun signInWithEmailFlow(
    email: String,
    password: String,
    scope: CoroutineScope,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit
) {
    scope.launch {
        when (val result = performEmailSignIn(email, password)) {
            is AuthOperationResult.Success -> onAuthSuccess()
            AuthOperationResult.Cancelled -> Unit
            is AuthOperationResult.AccountLinkRequired -> onAuthError(result.message)
            is AuthOperationResult.Error -> onAuthError(result.message)
        }
    }
}

fun registerWithEmailFlow(
    email: String,
    password: String,
    displayName: String?,
    scope: CoroutineScope,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit
) {
    scope.launch {
        val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: "Nova Explorer"
        when (val result = performEmailRegistration(resolvedName, email, password)) {
            is AuthOperationResult.Success -> onAuthSuccess()
            AuthOperationResult.Cancelled -> Unit
            is AuthOperationResult.AccountLinkRequired -> onAuthError(result.message)
            is AuthOperationResult.Error -> onAuthError(result.message)
        }
    }
}

fun sendPasswordResetFlow(
    email: String,
    scope: CoroutineScope,
    onSent: () -> Unit,
    onError: (String) -> Unit
) {
    scope.launch {
        performPasswordReset(email)
            .onSuccess { onSent() }
            .onFailure { err -> onError(err.localizedMessage ?: "Unable to send password reset email.") }
    }
}
