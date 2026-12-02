package com.example.ui.auth

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.example.R
import com.example.core.firebase.AuthSessionState
import com.example.core.firebase.authSessionStateFlow
import com.example.core.preferences.OnboardingPreferencesStore
import com.example.core.state.OrbState
import com.example.ui.components.AmbientAuroraBackground
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    onNavigateOnboarding: () -> Unit,
    onNavigateAuth: () -> Unit,
    onNavigateMain: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val onboardingStore = remember(context) { OnboardingPreferencesStore(context.applicationContext) }
    val onboardingCompleted by onboardingStore.hasCompletedOnboarding
        .collectAsStateWithLifecycle(initialValue = null)

    val sessionState by Firebase.auth.authSessionStateFlow()
        .collectAsStateWithLifecycle(initialValue = AuthSessionState.Checking)

    val scaleAnim = remember { Animatable(0.85f) }
    val alphaAnim = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        scaleAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 800, easing = FastOutSlowInEasing)
        )
    }

    LaunchedEffect(Unit) {
        alphaAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing)
        )
    }

    // Deterministic navigation routing once preferences and auth session state are resolved
    LaunchedEffect(onboardingCompleted, sessionState) {
        val completed = onboardingCompleted ?: return@LaunchedEffect
        val state = sessionState
        if (state is AuthSessionState.Checking) return@LaunchedEffect

        // Ensure minimum splash display duration for polished brand entrance (800ms)
        delay(800L)

        if (!completed) {
            onNavigateOnboarding()
        } else if (state is AuthSessionState.Unauthenticated) {
            onNavigateAuth()
        } else if (state is AuthSessionState.Authenticated) {
            onNavigateMain()
        }
    }

    val novaColors = NovaThemeDefaults.colors

    AmbientAuroraBackground(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .scale(scaleAnim.value)
                    .alpha(alphaAnim.value),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                NovaOrb(
                    orbState = OrbState.THINKING,
                    size = 160.dp
                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = stringResource(R.string.brand_wordmark),
                    style = MaterialTheme.typography.displayLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.brand_tagline),
                    style = MaterialTheme.typography.bodyLarge,
                    color = novaColors.neonCyan
                )

                Spacer(modifier = Modifier.height(40.dp))

                NovaLoadingState(
                    message = "Initializing Neural Core…"
                )
            }
        }
    }
}
