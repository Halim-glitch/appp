package com.example.core.firebase

/**
 * Supported country dialing options for Phone OTP authentication.
 * Defaults to India (+91) per Nova AI user requirements.
 */
data class CountryDialCode(
    val isoCode: String,
    val name: String,
    val dialCode: String,
    val minNationalDigits: Int = 7,
    val maxNationalDigits: Int = 12
) {
    val shortLabel: String get() = "$isoCode $dialCode"
}

object SupportedCountryCodes {
    val INDIA = CountryDialCode("IN", "India", "+91", minNationalDigits = 10, maxNationalDigits = 10)
    val UNITED_STATES = CountryDialCode("US", "United States", "+1", minNationalDigits = 10, maxNationalDigits = 10)
    val UNITED_KINGDOM = CountryDialCode("GB", "United Kingdom", "+44", minNationalDigits = 10, maxNationalDigits = 10)
    val UAE = CountryDialCode("AE", "United Arab Emirates", "+971", minNationalDigits = 9, maxNationalDigits = 9)
    val SINGAPORE = CountryDialCode("SG", "Singapore", "+65", minNationalDigits = 8, maxNationalDigits = 8)
    val AUSTRALIA = CountryDialCode("AU", "Australia", "+61", minNationalDigits = 9, maxNationalDigits = 9)
    val CANADA = CountryDialCode("CA", "Canada", "+1", minNationalDigits = 10, maxNationalDigits = 10)
    val GERMANY = CountryDialCode("DE", "Germany", "+49", minNationalDigits = 10, maxNationalDigits = 12)

    val ALL: List<CountryDialCode> = listOf(
        INDIA,
        UNITED_STATES,
        UNITED_KINGDOM,
        UAE,
        SINGAPORE,
        AUSTRALIA,
        CANADA,
        GERMANY
    )
}

enum class PasswordStrength(val label: String, val score: Int) {
    EMPTY("", 0),
    WEAK("Weak", 1),
    FAIR("Fair", 2),
    STRONG("Strong", 3)
}

/**
 * Pure, unit-testable input validation and E.164 phone normalization utilities for Nova AI Auth.
 */
object AuthInputValidator {

    private val EMAIL_REGEX = Regex(
        "^[A-Za-z0-9+_.-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+$"
    )
    private val E164_REGEX = Regex("^\\+[1-9]\\d{7,14}$")

    fun validateFullName(name: String): String? {
        val trimmed = name.trim()
        return when {
            trimmed.isEmpty() -> "Please enter your full name."
            trimmed.length < 2 -> "Name must be at least 2 characters."
            trimmed.length > 80 -> "Name must be 80 characters or fewer."
            else -> null
        }
    }

    fun validateEmail(email: String): String? {
        val trimmed = email.trim()
        return when {
            trimmed.isEmpty() -> "Please enter your email address."
            trimmed.length > 254 -> "Email address is too long."
            !EMAIL_REGEX.matches(trimmed) -> "Please enter a valid email address."
            else -> null
        }
    }

    fun validateLoginPassword(password: String): String? {
        return when {
            password.isEmpty() -> "Please enter your password."
            password.length < 6 -> "Password must be at least 6 characters."
            password.length > 128 -> "Password is too long."
            else -> null
        }
    }

    fun validateRegistrationPassword(password: String): String? {
        return when {
            password.isEmpty() -> "Please create a password."
            password.length < 6 -> "Password must be at least 6 characters."
            password.length > 128 -> "Password must be 128 characters or fewer."
            else -> null
        }
    }

    fun validateConfirmPassword(password: String, confirmPassword: String): String? {
        return when {
            confirmPassword.isEmpty() -> "Please confirm your password."
            password != confirmPassword -> "Passwords do not match."
            else -> null
        }
    }

    fun evaluatePasswordStrength(password: String): PasswordStrength {
        if (password.isEmpty()) return PasswordStrength.EMPTY
        if (password.length < 6) return PasswordStrength.WEAK
        var points = 0
        if (password.length >= 8) points++
        if (password.any { it.isDigit() }) points++
        if (password.any { it.isUpperCase() } && password.any { it.isLowerCase() }) points++
        if (password.any { !it.isLetterOrDigit() }) points++
        return when {
            points >= 3 -> PasswordStrength.STRONG
            points >= 1 -> PasswordStrength.FAIR
            else -> PasswordStrength.WEAK
        }
    }

    /**
     * Normalizes a national phone input + selected country code into E.164 format (e.g. `+919876543210`).
     * If the user explicitly typed a leading `+` with a full international number, respects that.
     */
    fun normalizeToE164(rawInput: String, country: CountryDialCode): String {
        val trimmed = rawInput.trim()
        if (trimmed.startsWith("+")) {
            val digits = trimmed.substring(1).filter { it.isDigit() }
            return "+$digits"
        }
        val digitsOnly = trimmed.filter { it.isDigit() }
        // Strip leading trunk '0' commonly entered in India/UK (e.g. 09876543210 -> 9876543210)
        val stripped = if (digitsOnly.startsWith("0") && digitsOnly.length == country.maxNationalDigits + 1) {
            digitsOnly.drop(1)
        } else {
            digitsOnly
        }
        return "${country.dialCode}$stripped"
    }

    fun validatePhone(rawInput: String, country: CountryDialCode): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return "Please enter your mobile number."
        }
        val e164 = normalizeToE164(trimmed, country)
        if (!E164_REGEX.matches(e164)) {
            return "Enter a valid mobile number for ${country.name} (${country.dialCode})."
        }
        if (!trimmed.startsWith("+")) {
            val national = e164.removePrefix(country.dialCode)
            if (national.length < country.minNationalDigits || national.length > country.maxNationalDigits) {
                return if (country.minNationalDigits == country.maxNationalDigits) {
                    "Enter a valid ${country.minNationalDigits}-digit ${country.name} mobile number."
                } else {
                    "Enter a valid ${country.minNationalDigits}–${country.maxNationalDigits} digit mobile number."
                }
            }
        }
        return null
    }

    fun validateOtpCode(code: String): String? {
        val digits = code.filter { it.isDigit() }
        return when {
            digits.isEmpty() -> "Enter the 6-digit OTP sent to your phone."
            digits.length != 6 -> "OTP must be exactly 6 digits."
            else -> null
        }
    }

    fun formatMaskedPhone(e164Phone: String): String {
        if (e164Phone.length <= 6) return e164Phone
        val prefix = e164Phone.take(4)
        val suffix = e164Phone.takeLast(4)
        return "$prefix •••• $suffix"
    }
}
