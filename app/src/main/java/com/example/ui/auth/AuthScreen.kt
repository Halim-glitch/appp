package com.example.ui.auth

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import com.example.R
import com.google.firebase.auth.AuthCredential
import com.example.core.firebase.AuthInputValidator
import com.example.core.firebase.AuthOperationResult
import com.example.core.firebase.CountryDialCode
import com.example.core.firebase.MappedAuthError
import com.example.core.firebase.PhoneVerificationListener
import com.example.core.firebase.SupportedCountryCodes
import com.example.core.firebase.attemptAutoSignIn
import com.example.core.firebase.findActivity
import com.example.core.firebase.performEmailRegistration
import com.example.core.firebase.performEmailSignIn
import com.example.core.firebase.performGoogleSignIn
import com.example.core.firebase.performPasswordReset
import com.example.core.firebase.performPhoneCredentialSignIn
import com.example.core.firebase.startPhoneNumberVerification
import com.example.core.state.OrbState
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthProvider
import com.example.ui.components.AmbientAuroraBackground
import com.example.ui.components.GlassCard
import com.example.ui.components.NeonActionButton
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults
import kotlinx.coroutines.launch

private enum class AuthTab {
    SIGN_IN,
    REGISTER
}

private enum class AuthMethod {
    EMAIL,
    PHONE
}

@Composable
fun AuthScreen(
    onAuthSuccess: (preferredDisplayName: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val novaColors = NovaThemeDefaults.colors

    var selectedTab by remember { mutableStateOf(AuthTab.SIGN_IN) }
    var selectedMethod by remember { mutableStateOf(AuthMethod.EMAIL) }

    var preferredCallsign by remember { mutableStateOf("") }
    var emailInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var confirmPasswordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    // Phone OTP state
    var selectedCountry by remember { mutableStateOf(SupportedCountryCodes.INDIA) }
    var countryDropdownExpanded by remember { mutableStateOf(false) }
    var phoneInput by remember { mutableStateOf("") }
    var otpInput by remember { mutableStateOf("") }
    var isOtpSent by remember { mutableStateOf(false) }
    var verificationIdState by remember { mutableStateOf<String?>(null) }
    var resendTokenState by remember { mutableStateOf<PhoneAuthProvider.ForceResendingToken?>(null) }

    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }

    // Account linking conflict state
    var accountLinkConflict by remember {
        mutableStateOf<Triple<String?, AuthCredential?, String>?>(null)
    }
    var pendingCredentialToLink by remember { mutableStateOf<AuthCredential?>(null) }

    // Silent auto sign-in check on startup for returning authorized users
    LaunchedEffect(Unit) {
        attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = { onAuthSuccess(null) },
            onUnauthenticated = { /* Show interactive authentication UI */ },
            scope = scope
        )
    }

    AmbientAuroraBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .widthIn(max = 520.dp)
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            NovaOrb(
                orbState = if (isLoading) OrbState.THINKING else OrbState.IDLE,
                size = 140.dp
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.brand_wordmark),
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.brand_tagline),
                style = MaterialTheme.typography.labelMedium,
                color = novaColors.neonCyan
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Segmented Sign In / Create Account toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(
                        width = 1.dp,
                        color = novaColors.glassBorderSubtle,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(4.dp)
            ) {
                AuthModeSegment(
                    label = stringResource(R.string.auth_tab_sign_in),
                    selected = selectedTab == AuthTab.SIGN_IN,
                    onClick = {
                        selectedTab = AuthTab.SIGN_IN
                        errorMessage = null
                        infoMessage = null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auth_tab_sign_in")
                )
                AuthModeSegment(
                    label = stringResource(R.string.auth_tab_register),
                    selected = selectedTab == AuthTab.REGISTER,
                    onClick = {
                        selectedTab = AuthTab.REGISTER
                        errorMessage = null
                        infoMessage = null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auth_tab_register")
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Auth Method Sub-selector (Email vs Phone)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AuthMethodChip(
                    label = "Email",
                    icon = Icons.Rounded.Email,
                    selected = selectedMethod == AuthMethod.EMAIL,
                    onClick = {
                        selectedMethod = AuthMethod.EMAIL
                        errorMessage = null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auth_method_email")
                )
                AuthMethodChip(
                    label = stringResource(R.string.auth_tab_phone),
                    icon = Icons.Rounded.Phone,
                    selected = selectedMethod == AuthMethod.PHONE,
                    onClick = {
                        selectedMethod = AuthMethod.PHONE
                        errorMessage = null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auth_method_phone")
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                highlighted = true
            ) {
                Text(
                    text = stringResource(
                        if (selectedTab == AuthTab.SIGN_IN) {
                            R.string.auth_sign_in_headline
                        } else {
                            R.string.auth_register_headline
                        }
                    ),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(
                        if (selectedTab == AuthTab.SIGN_IN) {
                            R.string.auth_sign_in_subtitle
                        } else {
                            R.string.auth_register_subtitle
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Optional Callsign for Registration
                AnimatedVisibility(visible = selectedTab == AuthTab.REGISTER) {
                    Column {
                        OutlinedTextField(
                            value = preferredCallsign,
                            onValueChange = { if (it.length <= 80) preferredCallsign = it },
                            label = { Text(stringResource(R.string.auth_callsign_label)) },
                            placeholder = { Text(stringResource(R.string.auth_callsign_placeholder)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Person,
                                    contentDescription = null,
                                    tint = novaColors.neonCyan
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = novaColors.neonCyan,
                                unfocusedBorderColor = novaColors.glassBorderSubtle,
                                focusedLabelColor = novaColors.neonCyan,
                                cursorColor = novaColors.neonCyan
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_callsign_input")
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                }

                // Email Flow vs Phone OTP Flow
                if (selectedMethod == AuthMethod.EMAIL) {
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { if (it.length <= 160) emailInput = it },
                        label = { Text(stringResource(R.string.auth_email_label)) },
                        placeholder = { Text(stringResource(R.string.auth_email_placeholder)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Email,
                                contentDescription = null,
                                tint = novaColors.neonCyan
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = novaColors.neonCyan,
                            unfocusedBorderColor = novaColors.glassBorderSubtle,
                            focusedLabelColor = novaColors.neonCyan,
                            cursorColor = novaColors.neonCyan
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_email_input")
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { if (it.length <= 128) passwordInput = it },
                        label = { Text(stringResource(R.string.auth_password_label)) },
                        placeholder = { Text(stringResource(R.string.auth_password_placeholder)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = novaColors.electricLavender
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showPassword) "Hide password" else "Show password",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = novaColors.neonCyan,
                            unfocusedBorderColor = novaColors.glassBorderSubtle,
                            focusedLabelColor = novaColors.neonCyan,
                            cursorColor = novaColors.neonCyan
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_password_input")
                    )

                    if (selectedTab == AuthTab.REGISTER) {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = confirmPasswordInput,
                            onValueChange = { if (it.length <= 128) confirmPasswordInput = it },
                            label = { Text("Confirm Password") },
                            placeholder = { Text("Re-enter password") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Key,
                                    contentDescription = null,
                                    tint = novaColors.electricLavender
                                )
                            },
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = novaColors.neonCyan,
                                unfocusedBorderColor = novaColors.glassBorderSubtle,
                                focusedLabelColor = novaColors.neonCyan,
                                cursorColor = novaColors.neonCyan
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_confirm_password_input")
                        )
                    }

                    if (selectedTab == AuthTab.SIGN_IN) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = {
                                    errorMessage = null
                                    infoMessage = null
                                    isLoading = true
                                    scope.launch {
                                        val res = performPasswordReset(emailInput)
                                        isLoading = false
                                        res.onSuccess {
                                            infoMessage = context.getString(R.string.auth_reset_sent)
                                        }.onFailure { err ->
                                            errorMessage = err.localizedMessage ?: "Unable to send password reset."
                                        }
                                    }
                                },
                                enabled = !isLoading,
                                modifier = Modifier.testTag("auth_forgot_password_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.auth_forgot_password),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = novaColors.neonCyan
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    if (infoMessage != null) {
                        Text(
                            text = infoMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = novaColors.statusOnline,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }

                    if (errorMessage != null) {
                        NovaErrorBanner(
                            message = errorMessage!!,
                            modifier = Modifier.padding(bottom = 14.dp)
                        )
                    }

                    NeonActionButton(
                        text = when {
                            isLoading -> stringResource(R.string.auth_signing_in)
                            selectedTab == AuthTab.SIGN_IN -> stringResource(R.string.auth_continue_email)
                            else -> stringResource(R.string.auth_register_email)
                        },
                        icon = Icons.Rounded.Email,
                        loading = isLoading,
                        enabled = !isLoading,
                        onClick = {
                            errorMessage = null
                            infoMessage = null
                            isLoading = true
                            val customName = preferredCallsign.trim().takeIf { it.isNotEmpty() }

                            scope.launch {
                                val result = if (selectedTab == AuthTab.SIGN_IN) {
                                    performEmailSignIn(emailInput, passwordInput, pendingCredentialToLink)
                                } else {
                                    val matchErr = AuthInputValidator.validateConfirmPassword(passwordInput, confirmPasswordInput)
                                    if (matchErr != null) {
                                        isLoading = false
                                        errorMessage = matchErr
                                        return@launch
                                    }
                                    performEmailRegistration(
                                        fullName = customName ?: "Nova Explorer",
                                        email = emailInput,
                                        password = passwordInput,
                                        sendVerificationEmail = true
                                    )
                                }
                                isLoading = false
                                when (result) {
                                    is AuthOperationResult.Success -> {
                                        pendingCredentialToLink = null
                                        onAuthSuccess(customName)
                                    }
                                    is AuthOperationResult.AccountLinkRequired -> {
                                        pendingCredentialToLink = result.pendingCredential
                                        accountLinkConflict = Triple(result.email, result.pendingCredential, result.message)
                                    }
                                    is AuthOperationResult.Error -> {
                                        errorMessage = result.message
                                    }
                                    AuthOperationResult.Cancelled -> {}
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("email_auth_submit_button")
                    )

                } else {
                    // Phone Number OTP Flow
                    if (!isOtpSent) {
                        // Phone entry step with Country Code Selector
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.width(120.dp)) {
                                OutlinedTextField(
                                    value = selectedCountry.shortLabel,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Country") },
                                    trailingIcon = {
                                        TextButton(onClick = { countryDropdownExpanded = true }) {
                                            Text("▼", color = novaColors.neonCyan)
                                        }
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = novaColors.neonCyan,
                                        unfocusedBorderColor = novaColors.glassBorderSubtle
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { countryDropdownExpanded = true }
                                        .testTag("country_code_selector")
                                )
                                DropdownMenu(
                                    expanded = countryDropdownExpanded,
                                    onDismissRequest = { countryDropdownExpanded = false }
                                ) {
                                    SupportedCountryCodes.ALL.forEach { country ->
                                        DropdownMenuItem(
                                            text = { Text("${country.name} (${country.dialCode})") },
                                            onClick = {
                                                selectedCountry = country
                                                countryDropdownExpanded = false
                                            }
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = phoneInput,
                                onValueChange = { if (it.length <= 15) phoneInput = it },
                                label = { Text(stringResource(R.string.auth_phone_label)) },
                                placeholder = { Text(stringResource(R.string.auth_phone_placeholder)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Phone,
                                        contentDescription = null,
                                        tint = novaColors.neonCyan
                                    )
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = novaColors.neonCyan,
                                    unfocusedBorderColor = novaColors.glassBorderSubtle,
                                    focusedLabelColor = novaColors.neonCyan,
                                    cursorColor = novaColors.neonCyan
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("auth_phone_input")
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        if (errorMessage != null) {
                            NovaErrorBanner(
                                message = errorMessage!!,
                                modifier = Modifier.padding(bottom = 14.dp)
                            )
                        }

                        NeonActionButton(
                            text = if (isLoading) "Sending OTP…" else stringResource(R.string.auth_send_otp),
                            icon = Icons.Rounded.Phone,
                            loading = isLoading,
                            enabled = !isLoading,
                            onClick = {
                                errorMessage = null
                                val valErr = AuthInputValidator.validatePhone(phoneInput, selectedCountry)
                                if (valErr != null) {
                                    errorMessage = valErr
                                    return@NeonActionButton
                                }
                                isLoading = true
                                val e164 = AuthInputValidator.normalizeToE164(phoneInput, selectedCountry)
                                val activity = context.findActivity()
                                if (activity == null) {
                                    isLoading = false
                                    errorMessage = "Activity required to start phone verification."
                                    return@NeonActionButton
                                }

                                startPhoneNumberVerification(
                                    context = activity,
                                    e164PhoneNumber = e164,
                                    listener = object : PhoneVerificationListener {
                                        override fun onCodeSent(verificationId: String, resendToken: PhoneAuthProvider.ForceResendingToken) {
                                            isLoading = false
                                            verificationIdState = verificationId
                                            resendTokenState = resendToken
                                            isOtpSent = true
                                            infoMessage = "${context.getString(R.string.auth_otp_sent_notice)} ${AuthInputValidator.formatMaskedPhone(e164)}"
                                        }

                                        override fun onAutoVerified(credential: PhoneAuthCredential) {
                                            scope.launch {
                                                val customName = preferredCallsign.trim().takeIf { it.isNotEmpty() }
                                                val res = performPhoneCredentialSignIn(credential, customName)
                                                isLoading = false
                                                when (res) {
                                                    is AuthOperationResult.Success -> onAuthSuccess(customName)
                                                    is AuthOperationResult.Error -> errorMessage = res.message
                                                    else -> {}
                                                }
                                            }
                                        }

                                        override fun onVerificationFailed(error: MappedAuthError) {
                                            isLoading = false
                                            errorMessage = error.userMessage
                                        }

                                        override fun onAutoRetrievalTimeout(verificationId: String) {
                                            verificationIdState = verificationId
                                        }
                                    }
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_send_otp_button")
                        )

                    } else {
                        // OTP Verification Step
                        Text(
                            text = infoMessage ?: stringResource(R.string.auth_otp_sent_notice),
                            style = MaterialTheme.typography.bodyMedium,
                            color = novaColors.neonCyan
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        OutlinedTextField(
                            value = otpInput,
                            onValueChange = { if (it.length <= 6) otpInput = it },
                            label = { Text(stringResource(R.string.auth_otp_label)) },
                            placeholder = { Text("123456") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Key,
                                    contentDescription = null,
                                    tint = novaColors.electricLavender
                                )
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = novaColors.neonCyan,
                                unfocusedBorderColor = novaColors.glassBorderSubtle,
                                focusedLabelColor = novaColors.neonCyan,
                                cursorColor = novaColors.neonCyan
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_otp_input")
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        if (errorMessage != null) {
                            NovaErrorBanner(
                                message = errorMessage!!,
                                modifier = Modifier.padding(bottom = 14.dp)
                            )
                        }

                        NeonActionButton(
                            text = if (isLoading) "Verifying…" else stringResource(R.string.auth_verify_otp),
                            icon = Icons.Rounded.VerifiedUser,
                            loading = isLoading,
                            enabled = !isLoading && otpInput.length == 6,
                            onClick = {
                                val verId = verificationIdState
                                if (verId == null) {
                                    errorMessage = "Verification session expired. Request a new OTP."
                                    return@NeonActionButton
                                }
                                val otpErr = AuthInputValidator.validateOtpCode(otpInput)
                                if (otpErr != null) {
                                    errorMessage = otpErr
                                    return@NeonActionButton
                                }
                                isLoading = true
                                errorMessage = null
                                scope.launch {
                                    val credential = PhoneAuthProvider.getCredential(verId, otpInput)
                                    val customName = preferredCallsign.trim().takeIf { it.isNotEmpty() }
                                    val res = performPhoneCredentialSignIn(credential, customName)
                                    isLoading = false
                                    when (res) {
                                        is AuthOperationResult.Success -> {
                                            onAuthSuccess(customName)
                                        }
                                        is AuthOperationResult.AccountLinkRequired -> {
                                            accountLinkConflict = Triple(res.email, res.pendingCredential, res.message)
                                        }
                                        is AuthOperationResult.Error -> {
                                            errorMessage = res.message
                                        }
                                        AuthOperationResult.Cancelled -> {}
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_verify_otp_button")
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(
                                onClick = {
                                    isOtpSent = false
                                    otpInput = ""
                                    errorMessage = null
                                }
                            ) {
                                Text(stringResource(R.string.auth_edit_phone), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(
                                onClick = {
                                    val e164 = AuthInputValidator.normalizeToE164(phoneInput, selectedCountry)
                                    val activity = context.findActivity() ?: return@TextButton
                                    startPhoneNumberVerification(
                                        context = activity,
                                        e164PhoneNumber = e164,
                                        resendToken = resendTokenState,
                                        listener = object : PhoneVerificationListener {
                                            override fun onCodeSent(verificationId: String, resendToken: PhoneAuthProvider.ForceResendingToken) {
                                                verificationIdState = verificationId
                                                resendTokenState = resendToken
                                                infoMessage = "New OTP code sent."
                                            }
                                            override fun onAutoVerified(credential: PhoneAuthCredential) {}
                                            override fun onVerificationFailed(error: MappedAuthError) {
                                                errorMessage = error.userMessage
                                            }
                                            override fun onAutoRetrievalTimeout(verificationId: String) {}
                                        }
                                    )
                                }
                            ) {
                                Text(stringResource(R.string.auth_resend_otp), color = novaColors.neonCyan)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        color = novaColors.glassBorderSubtle
                    )
                    Text(
                        text = stringResource(R.string.auth_or_divider),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        color = novaColors.glassBorderSubtle
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                NeonActionButton(
                    text = when {
                        isLoading -> stringResource(R.string.auth_signing_in)
                        selectedTab == AuthTab.SIGN_IN -> stringResource(R.string.auth_continue_google)
                        else -> stringResource(R.string.auth_register_google)
                    },
                    icon = Icons.Rounded.VerifiedUser,
                    loading = isLoading,
                    enabled = !isLoading,
                    onClick = {
                        errorMessage = null
                        infoMessage = null
                        isLoading = true
                        val customName = preferredCallsign.trim().takeIf { it.isNotEmpty() }
                        scope.launch {
                            when (val res = performGoogleSignIn(context, credentialManager, customName)) {
                                is AuthOperationResult.Success -> {
                                    isLoading = false
                                    onAuthSuccess(customName)
                                }
                                AuthOperationResult.Cancelled -> {
                                    isLoading = false
                                }
                                is AuthOperationResult.AccountLinkRequired -> {
                                    isLoading = false
                                    accountLinkConflict = Triple(res.email, res.pendingCredential, res.message)
                                }
                                is AuthOperationResult.Error -> {
                                    isLoading = false
                                    errorMessage = res.message
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("google_sign_in_button")
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = novaColors.statusOnline,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.auth_security_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    // Account Linking Collision Dialog
    val conflict = accountLinkConflict
    if (conflict != null) {
        val (email, _, message) = conflict
        AlertDialog(
            onDismissRequest = { accountLinkConflict = null },
            title = { Text(stringResource(R.string.auth_link_account_title)) },
            text = {
                Text(
                    text = if (email != null) "$message\n\nEmail: $email" else message,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        accountLinkConflict = null
                        selectedMethod = AuthMethod.EMAIL
                        selectedTab = AuthTab.SIGN_IN
                        if (email != null) {
                            emailInput = email
                        }
                    },
                    modifier = Modifier.testTag("link_conflict_confirm_button")
                ) {
                    Text(stringResource(R.string.auth_link_account_confirm), color = novaColors.neonCyan)
                }
            },
            dismissButton = {
                TextButton(onClick = { accountLinkConflict = null }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }
}

@Composable
private fun AuthModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) {
                    Brush.horizontalGradient(
                        listOf(
                            novaColors.neonCyan.copy(alpha = 0.24f),
                            novaColors.electricPurple.copy(alpha = 0.26f)
                        )
                    )
                } else {
                    Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
                }
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
private fun AuthMethodChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) novaColors.neonCyan.copy(alpha = 0.16f)
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .border(
                width = 1.dp,
                color = if (selected) novaColors.neonCyan else novaColors.glassBorderSubtle,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) novaColors.neonCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
