package com.example.ui.auth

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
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
import com.example.core.firebase.attemptAutoSignIn
import com.example.core.firebase.onGoogleSignInClicked
import com.example.core.firebase.registerWithEmailFlow
import com.example.core.firebase.sendPasswordResetFlow
import com.example.core.firebase.signInWithEmailFlow
import com.example.core.state.OrbState
import com.example.ui.components.AmbientAuroraBackground
import com.example.ui.components.GlassCard
import com.example.ui.components.NeonActionButton
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults

private enum class AuthTab {
    SIGN_IN,
    REGISTER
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
    var preferredCallsign by remember { mutableStateOf("") }
    var emailInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }

    // Silent auto sign-in check on startup for returning authorized users
    LaunchedEffect(Unit) {
        attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = { onAuthSuccess(null) },
            onUnauthenticated = { /* Show interactive Sign in with Google UI */ },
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

            // Brand emblem + live miniature 3D Orb
            NovaOrb(
                orbState = if (isLoading) OrbState.THINKING else OrbState.IDLE,
                size = 152.dp
            )

            Spacer(modifier = Modifier.height(10.dp))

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

            Spacer(modifier = Modifier.height(24.dp))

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
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auth_tab_register")
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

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

                Spacer(modifier = Modifier.height(8.dp))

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

                AnimatedVisibility(visible = selectedTab == AuthTab.REGISTER) {
                    Column {
                        Spacer(modifier = Modifier.height(18.dp))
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
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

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
                                sendPasswordResetFlow(
                                    email = emailInput,
                                    scope = scope,
                                    onSent = {
                                        isLoading = false
                                        infoMessage = context.getString(R.string.auth_reset_sent)
                                    },
                                    onError = { msg ->
                                        isLoading = false
                                        errorMessage = msg
                                    }
                                )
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
                        val customName = if (selectedTab == AuthTab.REGISTER) {
                            preferredCallsign.trim().takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                        if (selectedTab == AuthTab.SIGN_IN) {
                            signInWithEmailFlow(
                                email = emailInput,
                                password = passwordInput,
                                scope = scope,
                                onAuthSuccess = {
                                    isLoading = false
                                    onAuthSuccess(null)
                                },
                                onAuthError = { msg ->
                                    isLoading = false
                                    errorMessage = msg
                                }
                            )
                        } else {
                            registerWithEmailFlow(
                                email = emailInput,
                                password = passwordInput,
                                displayName = customName,
                                scope = scope,
                                onAuthSuccess = {
                                    isLoading = false
                                    onAuthSuccess(customName)
                                },
                                onAuthError = { msg ->
                                    isLoading = false
                                    errorMessage = msg
                                }
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("email_auth_submit_button")
                )

                Spacer(modifier = Modifier.height(14.dp))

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

                Spacer(modifier = Modifier.height(14.dp))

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
                        val customName = if (selectedTab == AuthTab.REGISTER) {
                            preferredCallsign.trim().takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                        onGoogleSignInClicked(
                            context = context,
                            credentialManager = credentialManager,
                            onAuthSuccess = {
                                isLoading = false
                                onAuthSuccess(customName)
                            },
                            onAuthError = { msg ->
                                isLoading = false
                                errorMessage = msg
                            },
                            scope = scope,
                            onAuthCancelled = {
                                isLoading = false
                            }
                        )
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
            .padding(vertical = 12.dp),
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
