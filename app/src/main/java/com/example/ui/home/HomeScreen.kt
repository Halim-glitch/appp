package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.data.model.ChatSession
import com.example.services.subscription.UsageSummary
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaOrb
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults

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
    val orbState by viewModel.orbState.collectAsStateWithLifecycle()
    val novaColors = NovaThemeDefaults.colors

    val orbStatusText = when (orbState) {
        OrbState.IDLE -> stringResource(R.string.orb_status_idle)
        OrbState.LISTENING -> stringResource(R.string.orb_status_listening)
        OrbState.THINKING -> stringResource(R.string.orb_status_thinking)
        OrbState.SPEAKING -> stringResource(R.string.orb_status_speaking)
        OrbState.EXECUTING -> stringResource(R.string.orb_status_executing)
        OrbState.CONFIRMING -> stringResource(R.string.orb_status_confirming)
        OrbState.ERROR -> stringResource(R.string.orb_status_error)
    }

    val orbStatusColor = when (orbState) {
        OrbState.IDLE -> novaColors.neonCyan
        OrbState.LISTENING -> novaColors.statusOnline
        OrbState.THINKING -> novaColors.electricPurple
        OrbState.SPEAKING -> novaColors.electricLavender
        OrbState.EXECUTING -> novaColors.statusOnline
        OrbState.CONFIRMING -> novaColors.statusWarning
        OrbState.ERROR -> MaterialTheme.colorScheme.error
    }

    val prefs = (dashboardState as? UiState.Success)?.data?.preferences
    val ambientEnabled = prefs?.ambientOrbEffects ?: true
    val assistantTitle = brandName.trim().ifBlank {
        prefs?.assistantName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.brand_wordmark)
    }.uppercase()
    val callsignUpper = assistantCallsign.trim().ifBlank { "NOVA" }.uppercase()
    val displayName = (dashboardState as? UiState.Success)?.data?.profile?.displayName
        ?.takeIf { it.isNotBlank() }
        ?: "Commander"

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Header row: Brand & Cloud Sync pill
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.home_greeting_prefix),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    NovaStatusPill(
                        label = stringResource(R.string.home_cloud_synced),
                        dotColor = novaColors.statusOnline
                    )
                }
            }

            // Hero 3D Animated AI Orb Centerpiece
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    highlighted = true,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        NovaStatusPill(
                            label = orbStatusText,
                            dotColor = orbStatusColor
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        NovaOrb(
                            orbState = orbState,
                            size = 228.dp,
                            ambientEnabled = ambientEnabled,
                            visualCoreMode = visualCoreMode,
                            onClick = { viewModel.cycleOrbState() }
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = assistantTitle,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Tap the orb or pick a neural state",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        // Interactive 5-State Orb Selector Chips
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(OrbState.entries) { state ->
                                val selected = orbState == state
                                val stateLabel = when (state) {
                                    OrbState.IDLE -> stringResource(R.string.orb_state_idle)
                                    OrbState.LISTENING -> stringResource(R.string.orb_state_listening)
                                    OrbState.THINKING -> stringResource(R.string.orb_state_thinking)
                                    OrbState.SPEAKING -> stringResource(R.string.orb_state_speaking)
                                    OrbState.EXECUTING -> stringResource(R.string.orb_state_executing)
                                    OrbState.CONFIRMING -> stringResource(R.string.orb_state_confirming)
                                    OrbState.ERROR -> stringResource(R.string.orb_state_error)
                                }
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setOrbState(state) },
                                    label = {
                                        Text(
                                            text = stateLabel,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    shape = CircleShape,
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = novaColors.neonCyan.copy(alpha = 0.20f),
                                        selectedLabelColor = novaColors.neonCyan,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = selected,
                                        borderColor = novaColors.glassBorderSubtle,
                                        selectedBorderColor = novaColors.neonCyan.copy(alpha = 0.7f)
                                    ),
                                    modifier = Modifier.testTag("home_orb_chip_${state.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            // Quick Action Dual Cards (Chat & Voice)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    QuickLaunchTile(
                        title = stringResource(R.string.home_quick_chat),
                        subtitle = "Live neural stream",
                        icon = Icons.Rounded.ChatBubble,
                        accent = novaColors.neonCyan,
                        onClick = { onOpenChat(null) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_quick_chat_card")
                    )
                    QuickLaunchTile(
                        title = stringResource(R.string.home_quick_voice),
                        subtitle = "Live STT & TTS",
                        icon = Icons.Rounded.GraphicEq,
                        accent = novaColors.electricPurple,
                        onClick = onOpenVoice,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_quick_voice_card")
                    )
                }
            }

            // Dashboard Firestore Data Section (Loading / Error / Success)
            when (val state = dashboardState) {
                is UiState.Loading -> {
                    item {
                        NovaLoadingState(message = "Syncing your Nova cloud workspace…")
                    }
                }

                is UiState.Error -> {
                    item {
                        NovaErrorBanner(message = state.message)
                    }
                }

                is UiState.Success -> {
                    val data = state.data

                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.home_recent_sessions),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "${data.totalSessionCount} synced",
                                style = MaterialTheme.typography.labelMedium,
                                color = novaColors.neonCyan
                            )
                        }
                    }

                    if (data.recentSessions.isEmpty()) {
                        item {
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("home_empty_sessions_card"),
                                onClick = { onOpenChat(null) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = novaColors.neonCyan.copy(alpha = 0.14f),
                                        modifier = Modifier.size(46.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Rounded.AutoAwesome,
                                                contentDescription = null,
                                                tint = novaColors.neonCyan
                                            )
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.home_no_sessions_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = stringResource(R.string.home_no_sessions_body),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                        contentDescription = null,
                                        tint = novaColors.neonCyan
                                    )
                                }
                            }
                        }
                    } else {
                        items(data.recentSessions, key = { it.id }) { session ->
                            RecentSessionRow(
                                session = session,
                                onClick = { onOpenChat(session.id) }
                            )
                        }
                    }

                    // System Matrix & Subscription Quick Telemetry Card
                    item {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_foundation_card"),
                            onClick = onOpenTools
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.home_system_matrix),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "$callsignUpper CORE · LIVE",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = novaColors.statusOnline
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                TelemetryBadge(
                                    icon = Icons.Rounded.WorkspacePremium,
                                    label = if (usageSummary.isUnlimitedMode) "Active Tier" else "Plan · Daily AI",
                                    value = if (usageSummary.isUnlimitedMode) {
                                        "PRO / ULTRA · Unlimited"
                                    } else {
                                        "${usageSummary.effectiveTier.displayName} · ${usageSummary.dailyAiRemaining}/${usageSummary.dailyAiLimit}"
                                    },
                                    tint = novaColors.statusOnline,
                                    onClick = onOpenSubscriptions,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("home_plan_telemetry_button")
                                )
                                TelemetryBadge(
                                    icon = Icons.Rounded.Shield,
                                    label = "Neural Core",
                                    value = "${brandName.trim().ifBlank { "Nova AI" }} · Active",
                                    tint = novaColors.neonCyan,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLaunchTile(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier,
        onClick = onClick,
        contentPadding = PaddingValues(16.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = accent.copy(alpha = 0.15f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.38f)),
            modifier = Modifier.size(44.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RecentSessionRow(
    session: ChatSession,
    onClick: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_session_${session.id}"),
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title.ifBlank { "Nova Session" },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = session.preview.ifBlank { "Empty cloud thread" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "${session.messageCount} msg",
                style = MaterialTheme.typography.labelSmall,
                color = novaColors.neonCyan
            )
        }
    }
}

@Composable
private fun TelemetryBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    tint: Color,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
        ) {
            TelemetryBadgeContent(icon = icon, label = label, value = value, tint = tint)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, tint.copy(alpha = 0.25f))
        ) {
            TelemetryBadgeContent(icon = icon, label = label, value = value, tint = tint)
        }
    }
}

@Composable
private fun TelemetryBadgeContent(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    tint: Color
) {
    Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
