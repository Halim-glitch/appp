package com.example.ui.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.state.OrbState
import com.example.data.model.UserPreferences
import com.example.ui.theme.NovaThemeDefaults

@Composable
fun NovaVoiceControlPanel(
    orbState: OrbState,
    statusAccent: Color,
    statusLabel: String,
    isRecognitionAvailable: Boolean,
    hasAssistantReply: Boolean,
    showKeyboardInput: Boolean,
    fallbackPrompt: String,
    onFallbackPromptChange: (String) -> Unit,
    onSubmitFallbackPrompt: () -> Unit,
    onToggleKeyboardInput: () -> Unit,
    onPrimaryTriggerClick: () -> Unit,
    onStopSpeaking: () -> Unit,
    onInterruptAndSpeak: () -> Unit,
    onReplayLastResponse: () -> Unit,
    onOpenStudioSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val isSpeakingOrThinking = orbState == OrbState.THINKING || orbState == OrbState.SPEAKING
    val shouldShowTextInput = showKeyboardInput || !isRecognitionAvailable

    val primarySurfaceColor by animateColorAsState(
        targetValue = statusAccent.copy(alpha = if (orbState == OrbState.LISTENING) 0.24f else 0.16f),
        animationSpec = tween(220),
        label = "voice_primary_surface"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Contextual Stop Speaking / Interrupt & Speak Controls
        AnimatedVisibility(
            visible = isSpeakingOrThinking,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onStopSpeaking,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = colorScheme.error
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("voice_stop_speaking_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.voice_stop_speaking),
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                Button(
                    onClick = onInterruptAndSpeak,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = novaColors.neonCyan,
                        contentColor = colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("voice_interrupt_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.voice_interrupt_speak),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

        // Collapsible Glass Fallback Text Input Bar
        AnimatedVisibility(
            visible = shouldShowTextInput,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = fallbackPrompt,
                    onValueChange = { if (it.length <= 500) onFallbackPromptChange(it) },
                    placeholder = {
                        Text(
                            text = if (isRecognitionAvailable) {
                                stringResource(R.string.voice_fallback_placeholder)
                            } else {
                                "Speech recognition unavailable · Type command…"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
                        unfocusedContainerColor = colorScheme.surfaceContainer.copy(alpha = 0.84f),
                        focusedBorderColor = novaColors.neonCyan.copy(alpha = 0.72f),
                        unfocusedBorderColor = novaColors.glassBorderSubtle,
                        cursorColor = novaColors.neonCyan
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("voice_fallback_input")
                )

                val canSend = fallbackPrompt.isNotBlank()
                Surface(
                    onClick = onSubmitFallbackPrompt,
                    enabled = canSend,
                    shape = CircleShape,
                    color = colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) {
                                Brush.linearGradient(listOf(novaColors.neonCyan, novaColors.electricPurple))
                            } else {
                                Brush.linearGradient(
                                    listOf(
                                        colorScheme.surfaceContainerHigh,
                                        colorScheme.surfaceContainerHigh
                                    )
                                )
                            }
                        )
                        .testTag("voice_fallback_send")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = stringResource(R.string.chat_send_cd),
                            tint = if (canSend) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Studio Primary Control Dock (Keyboard | Primary Mic Hero | Replay/Settings)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            // Left: Keyboard fallback toggle
            Surface(
                onClick = onToggleKeyboardInput,
                shape = CircleShape,
                color = if (shouldShowTextInput) {
                    novaColors.neonCyan.copy(alpha = 0.16f)
                } else {
                    colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
                },
                border = BorderStroke(
                    width = 0.9.dp,
                    color = if (shouldShowTextInput) {
                        novaColors.neonCyan.copy(alpha = 0.50f)
                    } else {
                        novaColors.glassBorderSubtle
                    }
                ),
                modifier = Modifier
                    .size(50.dp)
                    .testTag("voice_keyboard_toggle_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (shouldShowTextInput) {
                            Icons.Rounded.KeyboardHide
                        } else {
                            Icons.Rounded.Keyboard
                        },
                        contentDescription = stringResource(R.string.voice_keyboard_toggle_cd),
                        tint = if (shouldShowTextInput) novaColors.neonCyan else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // Center: Hero Primary Voice Trigger
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(74.dp)
                        .clip(CircleShape)
                        .border(
                            width = 1.dp,
                            color = statusAccent.copy(alpha = 0.28f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = onPrimaryTriggerClick,
                        shape = CircleShape,
                        color = primarySurfaceColor,
                        border = BorderStroke(1.6.dp, statusAccent),
                        modifier = Modifier
                            .size(64.dp)
                            .testTag("voice_primary_trigger")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = when (orbState) {
                                    OrbState.LISTENING -> Icons.Rounded.Stop
                                    OrbState.THINKING, OrbState.SPEAKING, OrbState.EXECUTING -> {
                                        Icons.Rounded.RecordVoiceOver
                                    }
                                    else -> Icons.Rounded.Mic
                                },
                                contentDescription = statusLabel,
                                tint = statusAccent,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }

                Text(
                    text = when (orbState) {
                        OrbState.LISTENING -> stringResource(R.string.voice_stop_listening)
                        OrbState.THINKING, OrbState.SPEAKING -> stringResource(R.string.voice_interrupt_speak)
                        OrbState.EXECUTING -> stringResource(R.string.voice_status_executing)
                        OrbState.CONFIRMING -> stringResource(R.string.voice_status_confirming)
                        else -> stringResource(R.string.voice_tap_to_speak)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }

            // Right: Contextual Replay Last Response (or Studio Preferences if no reply yet)
            val showReplayAction = hasAssistantReply || orbState == OrbState.SPEAKING
            Surface(
                onClick = if (showReplayAction) onReplayLastResponse else onOpenStudioSettings,
                shape = CircleShape,
                color = if (orbState == OrbState.SPEAKING) {
                    colorScheme.errorContainer.copy(alpha = 0.72f)
                } else {
                    colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
                },
                border = BorderStroke(
                    width = 0.9.dp,
                    color = if (orbState == OrbState.SPEAKING) {
                        colorScheme.error.copy(alpha = 0.55f)
                    } else {
                        novaColors.glassBorderSubtle
                    }
                ),
                modifier = Modifier
                    .size(50.dp)
                    .testTag("voice_secondary_dock_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when {
                            orbState == OrbState.SPEAKING -> Icons.Rounded.Stop
                            hasAssistantReply -> Icons.AutoMirrored.Rounded.VolumeUp
                            else -> Icons.Rounded.Tune
                        },
                        contentDescription = when {
                            orbState == OrbState.SPEAKING -> "Stop speaking"
                            hasAssistantReply -> "Replay last response"
                            else -> stringResource(R.string.voice_studio_settings_cd)
                        },
                        tint = when {
                            orbState == OrbState.SPEAKING -> colorScheme.error
                            hasAssistantReply -> novaColors.neonCyan
                            else -> colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovaVoicePreferencesSheet(
    selectedLang: String,
    isLiveConversationMode: Boolean,
    prefs: UserPreferences?,
    onSelectLanguage: (String) -> Unit,
    onToggleLiveMode: (Boolean) -> Unit,
    onToggleVoiceEnabled: (Boolean) -> Unit,
    onToggleAmbientEffects: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surfaceContainerLow,
        contentColor = colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.voice_studio_preferences_title),
                style = MaterialTheme.typography.titleLarge,
                color = colorScheme.onSurface
            )

            // Language Chips
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.voice_language_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(UserPreferences.SUPPORTED_LANGUAGES) { langCode ->
                        val selected = selectedLang == langCode
                        val label = when (langCode) {
                            UserPreferences.LANG_HINDI -> stringResource(R.string.voice_lang_hi)
                            UserPreferences.LANG_HINGLISH -> stringResource(R.string.voice_lang_hinglish)
                            else -> stringResource(R.string.voice_lang_en)
                        }
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectLanguage(langCode) },
                            label = {
                                Text(text = label, style = MaterialTheme.typography.labelLarge)
                            },
                            shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = novaColors.neonCyan.copy(alpha = 0.20f),
                                selectedLabelColor = novaColors.neonCyan,
                                containerColor = colorScheme.surfaceContainer
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = novaColors.glassBorderSubtle,
                                selectedBorderColor = novaColors.neonCyan
                            )
                        )
                    }
                }
            }

            HorizontalDivider(color = novaColors.glassBorderSubtle)

            // Live Continuous Mode Switch
            StudioSwitchRow(
                title = stringResource(R.string.voice_live_mode_on),
                subtitle = stringResource(R.string.voice_live_mode_desc),
                checked = isLiveConversationMode,
                onCheckedChange = onToggleLiveMode,
                tag = "voice_live_mode_sheet_switch"
            )

            if (prefs != null) {
                StudioSwitchRow(
                    title = stringResource(R.string.voice_toggle_responses),
                    subtitle = "Speak AI replies aloud automatically",
                    checked = prefs.voiceEnabled,
                    onCheckedChange = onToggleVoiceEnabled,
                    tag = "voice_switch_responses"
                )
                StudioSwitchRow(
                    title = stringResource(R.string.voice_toggle_ambient),
                    subtitle = "Luminous orb halo and acoustic atmosphere",
                    checked = prefs.ambientOrbEffects,
                    onCheckedChange = onToggleAmbientEffects,
                    tag = "voice_switch_ambient"
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun StudioSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = colorScheme.onPrimary,
                checkedTrackColor = novaColors.neonCyan,
                uncheckedTrackColor = colorScheme.surfaceContainerHighest
            )
        )
    }
}
