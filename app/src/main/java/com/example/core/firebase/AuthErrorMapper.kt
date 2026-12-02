package com.example.core.firebase

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException

/**
 * Categorized authentication failure result so the UI can distinguish normal errors
 * from recoverable account-linking conflicts or user cancellations.
 */
sealed class MappedAuthError(val userMessage: String) {
    data object Cancelled : MappedAuthError("")
    class AccountExistsWithDifferentCredential(
        val email: String?,
        userMessage: String
    ) : MappedAuthError(userMessage)

    class Standard(
        val code: String?,
        userMessage: String
    ) : MappedAuthError(userMessage)
}

/**
 * Translates Firebase Auth, Credential Manager, and network exceptions into
 * clear, user-friendly messages without exposing raw stack traces or credentials.
 */
object AuthErrorMapper {

    fun map(throwable: Throwable): MappedAuthError {
        if (throwable is GetCredentialCancellationException) {
            return MappedAuthError.Cancelled
        }
        if (throwable is NoCredentialException) {
            return MappedAuthError.Standard(
                code = "NO_CREDENTIAL",
                userMessage = "No Google account found on this device. Add a Google account in device settings or sign in with Email or Phone."
            )
        }
        if (throwable is GetCredentialException) {
            val typeName = throwable.type
            val msg = throwable.message.orEmpty()
            val isConfigIssue = msg.contains("16:", ignoreCase = true) ||
                msg.contains("10:", ignoreCase = true) ||
                msg.contains("developer", ignoreCase = true) ||
                msg.contains("reauth", ignoreCase = true) ||
                typeName.contains("UNSUPPORTED", ignoreCase = true)
            return MappedAuthError.Standard(
                code = typeName,
                userMessage = if (isConfigIssue) {
                    "Google Sign-In is not configured for this build yet. Verify SHA-1/SHA-256 fingerprints and OAuth client settings in Firebase Console, or sign in with Email or Phone."
                } else {
                    "Unable to complete Google Sign-In right now. Please try again or use Email or Phone."
                }
            )
        }
        if (throwable is FirebaseNetworkException) {
            return MappedAuthError.Standard(
                code = "NETWORK_ERROR",
                userMessage = "No internet connection. Check your network and try again."
            )
        }
        if (throwable is FirebaseTooManyRequestsException) {
            return MappedAuthError.Standard(
                code = "ERROR_TOO_MANY_REQUESTS",
                userMessage = "Too many attempts. Please wait a few minutes before trying again."
            )
        }
        if (throwable is FirebaseAuthUserCollisionException) {
            val code = throwable.errorCode
            if (code == "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL") {
                return MappedAuthError.AccountExistsWithDifferentCredential(
                    email = throwable.email,
                    userMessage = "An account already exists with this email using a different sign-in method. Sign in with your original method to safely link this credential."
                )
            }
            return mapFirebaseCode(code)
        }
        if (throwable is FirebaseAuthWeakPasswordException) {
            return MappedAuthError.Standard(
                code = throwable.errorCode,
                userMessage = "Password is too weak. Use at least 6 characters with a mix of letters and numbers."
            )
        }
        if (throwable is FirebaseAuthInvalidCredentialsException) {
            return mapFirebaseCode(throwable.errorCode)
        }
        if (throwable is FirebaseAuthInvalidUserException) {
            return mapFirebaseCode(throwable.errorCode)
        }
        if (throwable is FirebaseAuthException) {
            return mapFirebaseCode(throwable.errorCode)
        }

        val raw = throwable.message.orEmpty()
        return when {
            raw.contains("network", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ||
                raw.contains("unable to resolve host", ignoreCase = true) ->
                MappedAuthError.Standard(
                    code = "NETWORK_ERROR",
                    userMessage = "Network error. Please check your internet connection and retry."
                )

            raw.contains("missing_client_id", ignoreCase = true) ||
                raw.contains("default_web_client_id", ignoreCase = true) ->
                MappedAuthError.Standard(
                    code = "MISSING_CLIENT_ID",
                    userMessage = "Google Sign-In configuration is incomplete (missing Web Client ID)."
                )

            else -> MappedAuthError.Standard(
                code = "UNKNOWN",
                userMessage = "Authentication could not be completed. Please try again."
            )
        }
    }

    fun mapFirebaseCode(errorCode: String?): MappedAuthError {
        val normalized = errorCode?.uppercase().orEmpty()
        val message = when (normalized) {
            "ERROR_INVALID_EMAIL" ->
                "Please enter a valid email address."

            "ERROR_WRONG_PASSWORD" ->
                "Incorrect password. Please try again or reset your password."

            "ERROR_INVALID_CREDENTIAL", "ERROR_INVALID_LOGIN_CREDENTIALS" ->
                "Invalid email or password. Double-check your credentials or reset your password."

            "ERROR_USER_NOT_FOUND" ->
                "No account found with these credentials. Check your details or create a new account."

            "ERROR_USER_DISABLED" ->
                "This account has been disabled. Contact support for assistance."

            "ERROR_EMAIL_ALREADY_IN_USE" ->
                "An account with this email already exists. Try signing in instead."

            "ERROR_WEAK_PASSWORD" ->
                "Password is too weak. Use at least 6 characters with a mix of letters and numbers."

            "ERROR_INVALID_PHONE_NUMBER" ->
                "Invalid phone number. Enter a valid mobile number including the country code."

            "ERROR_MISSING_PHONE_NUMBER" ->
                "Please enter your mobile phone number."

            "ERROR_INVALID_VERIFICATION_CODE" ->
                "Invalid OTP code. Please check the 6-digit code and try again."

            "ERROR_INVALID_VERIFICATION_ID" ->
                "Verification session is invalid. Please request a new OTP."

            "ERROR_SESSION_EXPIRED" ->
                "This OTP has expired. Tap Resend OTP to receive a fresh code."

            "ERROR_QUOTA_EXCEEDED" ->
                "SMS verification quota has been temporarily reached. Please try again later or sign in with Google or Email."

            "ERROR_TOO_MANY_REQUESTS" ->
                "Too many verification attempts from this device. Please wait a few minutes and retry."

            "ERROR_OPERATION_NOT_ALLOWED" ->
                "This sign-in method is not enabled in Firebase Console yet. Please enable it in Firebase Authentication settings or use another sign-in method."

            "ERROR_APP_NOT_AUTHORIZED", "ERROR_INVALID_APP_CREDENTIAL", "ERROR_CAPTCHA_CHECK_FAILED" ->
                "App verification failed. Ensure SHA-1/SHA-256 fingerprints and Play Integrity / reCAPTCHA are configured in Firebase Console."

            "ERROR_CREDENTIAL_ALREADY_IN_USE" ->
                "This credential is already linked to another Nova AI account. Sign in with that account directly."

            "ERROR_PROVIDER_ALREADY_LINKED" ->
                "This sign-in method is already linked to your account."

            "ERROR_REQUIRES_RECENT_LOGIN" ->
                "For your security, please sign in again before modifying your account credentials."

            "ERROR_NETWORK_REQUEST_FAILED" ->
                "Network connection failed. Check your internet and try again."

            "ERROR_INTERNAL_ERROR", "ERROR_SERVICE_UNAVAILABLE" ->
                "Authentication service is temporarily unavailable. Please try again in a moment."

            else ->
                "Authentication failed. Please check your details and try again."
        }
        return MappedAuthError.Standard(code = normalized.ifBlank { null }, userMessage = message)
    }

    /**
     * Safe error message for password reset so we do not enumerate whether an email exists.
     */
    fun mapPasswordResetError(throwable: Throwable): MappedAuthError? {
        if (throwable is FirebaseAuthInvalidUserException ||
            (throwable is FirebaseAuthException && throwable.errorCode == "ERROR_USER_NOT_FOUND")
        ) {
            // Return null to signal the UI to show the generic non-enumerating confirmation message
            return null
        }
        return map(throwable)
    }
}
