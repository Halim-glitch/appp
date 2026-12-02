package com.example.ui.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.state.OrbState
import com.example.ui.components.AmbientAuroraBackground
import com.example.ui.components.GlassCard
import com.example.ui.components.NeonActionButton
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults

@Composable
fun WelcomeAuthScreen(
    onNavigateSignIn: () -> Unit,
    onNavigateRegister: () -> Unit,
    onGoogleSignInClicked: () -> Unit,
    isLoading: Boolean,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors

    AmbientAuroraBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = 520.dp)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Spacer(modifier = Modifier.weight(1f))

            NovaOrb(
                orbState = if (isLoading) OrbState.THINKING else OrbState.IDLE,
                size = 180.dp
            )

            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = stringResource(R.string.brand_wordmark),
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.brand_tagline),
                style = MaterialTheme.typography.bodyLarge,
                color = novaColors.neonCyan,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.weight(1f))

            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                highlighted = true
            ) {
                NeonActionButton(
                    text = "Sign In to Nova Core",
                    icon = Icons.Rounded.Email,
                    loading = false,
                    enabled = !isLoading,
                    onClick = onNavigateSignIn,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("welcome_sign_in_button")
                )

                Spacer(modifier = Modifier.height(14.dp))

                NeonActionButton(
                    text = "Create New Account",
                    icon = Icons.Rounded.PersonAdd,
                    loading = false,
                    enabled = !isLoading,
                    onClick = onNavigateRegister,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("welcome_register_button")
                )

                Spacer(modifier = Modifier.height(14.dp))

                NeonActionButton(
                    text = stringResource(R.string.auth_continue_google),
                    icon = Icons.Rounded.VerifiedUser,
                    loading = isLoading,
                    enabled = !isLoading,
                    onClick = onGoogleSignInClicked,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("welcome_google_button")
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
