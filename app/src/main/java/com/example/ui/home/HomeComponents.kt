package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.data.model.ChatSession
import com.example.services.subscription.UsageSummary
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults

@Composable
internal fun NovaHomeHeader(
    displayName: String?,
    brandName: String,
    dashboardState: UiState<HomeDashboardData>,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
    val initials = remember(resolvedName) { extractUserInitials(resolvedName) }

    val (syncLabel, syncIcon, syncColor) = when (dashboardState) {
        is UiState.Loading -> Triple("Syncing", Icons.Rounded.CloudSync, novaColors.neonCyan)
        is UiState.Error -> Triple("Sync Error", Icons.Rounded.CloudOff, colorScheme.error)
        is UiState.Success -> Triple("Synced", Icons.Rounded.CloudDone, novaColors.statusOnline)
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Subtle user identity emblem derived from real profile displayName
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                novaColors.neonCyan.copy(alpha = 0.20f),
                                novaColors.electricPurple.copy(alpha = 0.24f)
                            )
                        )
                    )
                    .border(0.9.dp, novaColors.glassBorderSubtle, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (initials != null) {
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (resolvedName != null) {
                        stringResource(R.string.home_greeting_prefix)
                    } else {
                        brandName
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = resolvedName ?: stringResource(R.string.brand_tagline),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Compact real cloud sync status pill
        Surface(
            shape = CircleShape,
            color = colorScheme.surfaceContainer.copy(alpha = 0.78f),
            border = BorderStroke(0.85.dp, syncColor.copy(alpha = 0.36f)),
            modifier = Modifier.testTag("home_sync_status_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = syncIcon,
                    contentDescription = null,
                    tint = syncColor,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = syncLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
internal fun NovaHomeHeroStage(
    brandName: String,
    assistantCallsign: String,
    orbSize: Dp,
    ambientEnabled: Boolean,
    visualCoreMode: VisualCoreMode,
    onOpenVoice: () -> Unit,
    onOpenChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val displayBrand = brandName.trim().ifBlank { stringResource(R.string.brand_wordmark) }
    val displayCallsign = assistantCallsign.trim().ifBlank { "Nova" }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                if (ambientEnabled) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                novaColors.neonCyan.copy(alpha = 0.14f),
                                novaColors.electricPurple.copy(alpha = 0.08f),
                                Color.Transparent
                            ),
                            center = Offset(size.width / 2f, size.height * 0.42f),
                            radius = size.minDimension * 0.62f
                        ),
                        radius = size.minDimension * 0.62f,
                        center = Offset(size.width / 2f, size.height * 0.42f)
                    )
                }
            }
            .padding(top = 4.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Minimal brand identity eyebrow
        Surface(
            shape = CircleShape,
            color = colorScheme.surfaceContainer.copy(alpha = 0.66f),
            border = BorderStroke(0.75.dp, novaColors.glassBorderSubtle)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = novaColors.neonCyan,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = displayBrand.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurface.copy(alpha = 0.90f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Authentic idle 3D centerpiece; tapping enters live Voice Mode directly
        NovaOrb(
            orbState = OrbState.IDLE,
            size = orbSize,
            ambientEnabled = ambientEnabled,
            visualCoreMode = visualCoreMode,
            onClick = onOpenVoice
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "$displayCallsign is ready",
            style = MaterialTheme.typography.titleLarge,
            color = colorScheme.onBackground,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Tap the core to speak or start a new conversation",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Clear primary actions: Voice Mode + New Chat
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Primary Voice CTA
            Surface(
                onClick = onOpenVoice,
                shape = RoundedCornerShape(18.dp),
                color = Color.Transparent,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(novaColors.neonCyan, novaColors.electricPurple)
                        )
                    )
                    .testTag("home_hero_voice_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = colorScheme.onPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.home_quick_voice),
                        style = MaterialTheme.typography.labelLarge,
                        color = colorScheme.onPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Secondary New Chat CTA
            Surface(
                onClick = onOpenChat,
                shape = RoundedCornerShape(18.dp),
                color = colorScheme.surfaceContainerHigh.copy(alpha = 0.84f),
                border = BorderStroke(0.9.dp, novaColors.neonCyan.copy(alpha = 0.34f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp)
                    .testTag("home_hero_chat_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChatBubble,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.home_quick_chat),
                        style = MaterialTheme.typography.labelLarge,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun NovaHomeQuickActions(
    onOpenChat: () -> Unit,
    onOpenVoice: () -> Unit,
    onOpenTools: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HomeCompactActionTile(
            title = stringResource(R.string.nav_chat),
            subtitle = "Workspace",
            icon = Icons.Rounded.ChatBubble,
            accent = novaColors.neonCyan,
            onClick = onOpenChat,
            modifier = Modifier
                .weight(1f)
                .testTag("home_quick_chat_card")
        )
        HomeCompactActionTile(
            title = stringResource(R.string.nav_voice),
            subtitle = "Voice Studio",
            icon = Icons.Rounded.GraphicEq,
            accent = novaColors.electricLavender,
            onClick = onOpenVoice,
            modifier = Modifier
                .weight(1f)
                .testTag("home_quick_voice_card")
        )
        HomeCompactActionTile(
            title = stringResource(R.string.nav_tools),
            subtitle = "Device Hub",
            icon = Icons.Rounded.GridView,
            accent = novaColors.statusOnline,
            onClick = onOpenTools,
            modifier = Modifier
                .weight(1f)
                .testTag("home_quick_tools_card")
        )
    }
}

@Composable
private fun HomeCompactActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)

    Column(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colorScheme.surfaceContainerHigh.copy(alpha = 0.68f),
                        colorScheme.surfaceContainerLow.copy(alpha = 0.88f)
                    )
                )
            )
            .border(0.85.dp, novaColors.glassBorderSubtle, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun NovaHomeSectionHeader(
    title: String,
    badgeText: String,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colorScheme.onBackground
        )
        Surface(
            shape = CircleShape,
            color = novaColors.neonCyan.copy(alpha = 0.12f)
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                color = novaColors.neonCyan,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
internal fun NovaHomeEmptySessionsCard(
    onStartChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colorScheme.surfaceContainerHigh.copy(alpha = 0.62f),
                        colorScheme.surfaceContainerLow.copy(alpha = 0.86f)
                    )
                )
            )
            .border(0.85.dp, novaColors.glassBorderSubtle, shape)
            .clickable(onClick = onStartChat)
            .padding(horizontal = 18.dp, vertical = 18.dp)
            .testTag("home_empty_sessions_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(novaColors.neonCyan.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = novaColors.neonCyan,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.home_no_sessions_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.home_no_sessions_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }

        Button(
            onClick = onStartChat,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = novaColors.neonCyan.copy(alpha = 0.16f),
                contentColor = novaColors.neonCyan
            ),
            border = BorderStroke(0.9.dp, novaColors.neonCyan.copy(alpha = 0.42f)),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("home_empty_start_chat_button")
        ) {
            Text(
                text = stringResource(R.string.home_quick_chat),
                style = MaterialTheme.typography.labelLarge
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
internal fun NovaHomeRecentSessionRow(
    session: ChatSession,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colorScheme.surfaceContainer.copy(alpha = 0.72f))
            .border(0.8.dp, novaColors.glassBorderSubtle, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp)
            .testTag("home_session_${session.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(novaColors.electricPurple.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ChatBubble,
                contentDescription = null,
                tint = novaColors.electricLavender,
                modifier = Modifier.size(16.dp)
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = session.title.ifBlank { stringResource(R.string.chat_new_session) },
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (session.preview.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = session.preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = colorScheme.surfaceContainerHigh.copy(alpha = 0.90f)
        ) {
            Text(
                text = "${session.messageCount} msg",
                style = MaterialTheme.typography.labelSmall,
                color = novaColors.neonCyan,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = "Open conversation",
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
internal fun NovaHomeSubscriptionAndToolsCard(
    usageSummary: UsageSummary,
    onOpenSubscriptions: () -> Unit,
    onOpenTools: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val remainingFraction = if (usageSummary.isUnlimitedMode) {
        1f
    } else if (usageSummary.dailyAiLimit > 0) {
        (usageSummary.dailyAiRemaining.toFloat() / usageSummary.dailyAiLimit.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colorScheme.surfaceContainerHigh.copy(alpha = 0.66f),
                        colorScheme.surfaceContainerLow.copy(alpha = 0.90f)
                    )
                )
            )
            .border(0.85.dp, novaColors.glassBorderSubtle, shape)
    ) {
        // Subscription & Real Usage Quota Section
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenSubscriptions)
                .padding(horizontal = 16.dp, vertical = 15.dp)
                .testTag("home_plan_telemetry_button"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WorkspacePremium,
                        contentDescription = null,
                        tint = if (usageSummary.isUnlimitedMode) novaColors.statusOnline else novaColors.neonCyan,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = usageSummary.effectiveTier.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.sub_title),
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.neonCyan
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (usageSummary.isUnlimitedMode) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = novaColors.statusOnline.copy(alpha = 0.12f),
                    border = BorderStroke(0.75.dp, novaColors.statusOnline.copy(alpha = 0.32f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Unlimited Mode Active",
                            style = MaterialTheme.typography.labelLarge,
                            color = novaColors.statusOnline
                        )
                        Text(
                            text = "No daily cap",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Daily AI requests remaining",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${usageSummary.dailyAiRemaining} / ${usageSummary.dailyAiLimit}",
                            style = MaterialTheme.typography.labelLarge,
                            color = colorScheme.onSurface
                        )
                    }

                    // Clean progress indicator reflecting real remaining quota
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(colorScheme.surfaceContainerHighest)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction = remainingFraction)
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(novaColors.neonCyan, novaColors.electricPurple)
                                    )
                                )
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.7.dp,
            color = novaColors.glassBorderSubtle.copy(alpha = 0.65f)
        )

        // Device Tools & Control Hub Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenTools)
                .padding(horizontal = 16.dp, vertical = 13.dp)
                .testTag("home_foundation_card"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GridView,
                    contentDescription = null,
                    tint = novaColors.electricLavender,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.tools_title),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colorScheme.onSurface
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = stringResource(R.string.nav_tools),
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun extractUserInitials(name: String?): String? {
    if (name.isNullOrBlank()) return null
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> null
        parts.size == 1 -> parts[0].take(1).uppercase()
        else -> (parts[0].take(1) + parts[1].take(1)).uppercase()
    }
}
