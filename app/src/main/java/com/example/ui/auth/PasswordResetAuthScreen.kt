package com.example.ui.auth

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.core.firebase.AuthInputValidator
import com.example.core.state.OrbState
import com.example.ui.components.AmbientAuroraBackground
import com.example.ui.components.GlassCard
import com.example.ui.components.NeonActionButton
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults

enum class ResetStep {
    REQUEST_EMAIL,
    ENTER_OTP,
    NEW_PASSWORD,
    SUCCESS
}

@Composable
fun PasswordResetAuthScreen(
    onBack: () -> Unit,
    onRequestEmailOtp: (email: String) -> Unit,
    onVerifyEmailOtp: (otp: String) -> Unit,
    onUpdatePassword: (newPass: String, confirmPass: String) -> Unit,
    resetStep: ResetStep,
    infoMessage: String?,
    isLoading: Boolean,
    errorMessage: String?,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    var emailInput by remember { mutableStateOf("") }
    var otpInput by remember { mutableStateOf("") }
    var newPasswordInput by remember { mutableStateOf("") }
    var confirmPasswordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    AmbientAuroraBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .widthIn(max = 520.dp)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            NovaOrb(
                orbState = if (isLoading) OrbState.THINKING else OrbState.IDLE,
                size = 130.dp
            )

            Spacer(modifier = Modifier.height(16.dp))

            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                highlighted = true
            ) {
                Text(
                    text = when (resetStep) {
                        ResetStep.REQUEST_EMAIL -> "Reset Password"
                        ResetStep.ENTER_OTP -> "Verify Email OTP"
                        ResetStep.NEW_PASSWORD -> "Create New Password"
                        ResetStep.SUCCESS -> "Password Updated"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = when (resetStep) {
                        ResetStep.REQUEST_EMAIL -> "Enter your registered email address to receive a secure 6-digit recovery OTP."
                        ResetStep.ENTER_OTP -> infoMessage ?: "Enter the 6-digit OTP code sent to your email inbox."
                        ResetStep.NEW_PASSWORD -> "Choose a secure new password for your Nova AI core."
                        ResetStep.SUCCESS -> "Your password has been successfully updated. You can now sign in with your new credentials."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(18.dp))

                if (errorMessage != null) {
                    NovaErrorBanner(
                        message = errorMessage,
                        modifier = Modifier.padding(bottom = 14.dp)
                    )
                }

                when (resetStep) {
                    ResetStep.REQUEST_EMAIL -> {
                        OutlinedTextField(
                            value = emailInput,
                            onValueChange = { if (it.length <= 160) emailInput = it },
                            label = { Text("Email Address") },
                            placeholder = { Text("you@example.com") },
                            leadingIcon = {
                                Icon(imageVector = Icons.Rounded.Email, contentDescription = null, tint = novaColors.neonCyan)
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
                                .testTag("reset_email_input")
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        NeonActionButton(
                            text = if (isLoading) "Sending OTP…" else "Send Recovery OTP",
                            icon = Icons.Rounded.Email,
                            loading = isLoading,
                            enabled = !isLoading,
                            onClick = { onRequestEmailOtp(emailInput) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("send_reset_otp_button")
                        )
                    }

                    ResetStep.ENTER_OTP -> {
                        OutlinedTextField(
                            value = otpInput,
                            onValueChange = { if (it.length <= 6) otpInput = it },
                            label = { Text("6-Digit OTP Code") },
                            placeholder = { Text("123456") },
                            leadingIcon = {
                                Icon(imageVector = Icons.Rounded.Key, contentDescription = null, tint = novaColors.electricLavender)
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
                                .testTag("reset_otp_input")
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        NeonActionButton(
                            text = if (isLoading) "Verifying…" else "Verify OTP",
                            icon = Icons.Rounded.VerifiedUser,
                            loading = isLoading,
                            enabled = !isLoading && otpInput.length == 6,
                            onClick = { onVerifyEmailOtp(otpInput) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("verify_reset_otp_button")
                        )
                    }

                    ResetStep.NEW_PASSWORD -> {
                        OutlinedTextField(
                            value = newPasswordInput,
                            onValueChange = { if (it.length <= 128) newPasswordInput = it },
                            label = { Text("New Password") },
                            placeholder = { Text("Minimum 6 characters") },
                            leadingIcon = {
                                Icon(imageVector = Icons.Rounded.Key, contentDescription = null, tint = novaColors.electricLavender)
                            },
                            trailingIcon = {
                                IconButton(onClick = { showPassword = !showPassword }) {
                                    Icon(
                                        imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null,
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
                                .testTag("new_password_input")
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        OutlinedTextField(
                            value = confirmPasswordInput,
                            onValueChange = { if (it.length <= 128) confirmPasswordInput = it },
                            label = { Text("Confirm New Password") },
                            placeholder = { Text("Re-enter new password") },
                            leadingIcon = {
                                Icon(imageVector = Icons.Rounded.Key, contentDescription = null, tint = novaColors.electricLavender)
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
                                .testTag("confirm_new_password_input")
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        NeonActionButton(
                            text = if (isLoading) "Updating Password…" else "Update Password",
                            icon = Icons.Rounded.VerifiedUser,
                            loading = isLoading,
                            enabled = !isLoading,
                            onClick = { onUpdatePassword(newPasswordInput, confirmPasswordInput) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("update_password_button")
                        )
                    }

                    ResetStep.SUCCESS -> {
                        Spacer(modifier = Modifier.height(16.dp))
                        NeonActionButton(
                            text = "Return to Sign In",
                            icon = Icons.Rounded.VerifiedUser,
                            loading = false,
                            enabled = true,
                            onClick = onBack,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("return_to_signin_button")
                        )
                    }
                }
            }
        }
    }
}
