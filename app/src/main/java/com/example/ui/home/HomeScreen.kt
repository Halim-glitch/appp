package com.example.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.UiState
import com.example.services.subscription.UsageSummary
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenChat: (sessionId: String?) -> Unit,
    onOpenVoice: () -> Unit,
    onOpenTools: () -> Unit,
    usageSummary: UsageSummary = UsageSummary(),
    visualCoreMode: VisualCoreMode = VisualCoreMode.CLASSIC_ORB,
    brandName: String = "Nova AI",
    assistantCallsign: String = "Nova",
    onOpenSubscriptions: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val dashboardState by viewModel.dashboardState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var isScreenResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isScreenResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isScreenResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val successData = (dashboardState as? UiState.Success)?.data
    val ambientEnabled = (successData?.preferences?.ambientOrbEffects ?: true) && isScreenResumed
    val resolvedBrandName = brandName.trim().ifBlank {
        successData?.preferences?.assistantName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.brand_wordmark)
    }
    val profileDisplayName = successData?.profile?.displayName
    val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val orbSize = when {
            maxHeight < 640.dp -> 172.dp
            maxHeight < 780.dp -> 196.dp
            else -> 214.dp
        }
        // Keep last section comfortably above the floating NovaBottomBar on phones
        val bottomClearance = if (maxWidth >= 700.dp) {
            navBarBottomPadding + 28.dp
        } else {
            navBarBottomPadding + 104.dp
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 660.dp),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 14.dp,
                bottom = bottomClearance
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // A. Premium Personalized Header
            item(key = "home_header") {
                NovaHomeHeader(
                    displayName = profileDisplayName,
                    brandName = resolvedBrandName,
                    dashboardState = dashboardState
                )
            }

            // B & C. Futuristic AI Core Hero Stage + Clear Voice & Chat Primary Actions
            item(key = "home_hero_stage") {
                NovaHomeHeroStage(
                    brandName = resolvedBrandName,
                    assistantCallsign = assistantCallsign,
                    orbSize = orbSize,
                    ambientEnabled = ambientEnabled,
                    visualCoreMode = visualCoreMode,
                    onOpenVoice = onOpenVoice,
                    onOpenChat = { onOpenChat(null) }
                )
            }

            // D. Compact Quick Actions (Chat, Voice, Device Tools)
            item(key = "home_quick_actions") {
                NovaHomeQuickActions(
                    onOpenChat = { onOpenChat(null) },
                    onOpenVoice = onOpenVoice,
                    onOpenTools = onOpenTools
                )
            }

            // E & F. Live Cloud Dashboard Data (Recent Conversations + Real Usage & Tools)
            when (val state = dashboardState) {
                is UiState.Loading -> {
                    item(key = "home_loading") {
                        NovaLoadingState(message = "Syncing your workspace…")
                    }
                }

                is UiState.Error -> {
                    item(key = "home_error") {
                        NovaErrorBanner(message = state.message)
                    }
                }

                is UiState.Success -> {
                    val data = state.data

                    item(key = "home_recent_header") {
                        NovaHomeSectionHeader(
                            title = stringResource(R.string.home_recent_sessions),
                            badgeText = "${data.totalSessionCount} synced"
                        )
                    }

                    if (data.recentSessions.isEmpty()) {
                        item(key = "home_recent_empty") {
                            NovaHomeEmptySessionsCard(
                                onStartChat = { onOpenChat(null) }
                            )
                        }
                    } else {
                        items(data.recentSessions, key = { it.id }) { session ->
                            NovaHomeRecentSessionRow(
                                session = session,
                                onClick = { onOpenChat(session.id) }
                            )
                        }
                    }

                    item(key = "home_usage_and_tools") {
                        NovaHomeSubscriptionAndToolsCard(
                            usageSummary = usageSummary,
                            onOpenSubscriptions = onOpenSubscriptions,
                            onOpenTools = onOpenTools
                        )
                    }
                }
            }
        }
    }
}
