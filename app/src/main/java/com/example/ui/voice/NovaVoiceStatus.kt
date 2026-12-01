package com.example.ui.voice

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.state.OrbState
import com.example.services.voice.VoiceLoopState
import com.example.ui.theme.NovaThemeDefaults

data class VoiceStatusPresentation(
    val label: String,
    val icon: ImageVector,
    val accentColor: Color
)

@Composable
fun rememberVoiceStatusPresentation(
    orbState: OrbState,
    voiceLoopState: VoiceLoopState
): VoiceStatusPresentation {
    val novaColors = NovaThemeDefaults.colors
    val errorColor = MaterialTheme.colorScheme.error

    val label = when (voiceLoopState) {
        VoiceLoopState.WAITING_FOR_AUDIO_FOCUS -> stringResource(R.string.voice_status_audio_focus)
        VoiceLoopState.RESUMING -> stringResource(R.string.voice_status_resuming)
        else -> when (orbState) {
            OrbState.IDLE -> stringResource(R.string.voice_status_ready)
            OrbState.LISTENING -> stringResource(R.string.voice_status_listening)
            OrbState.THINKING -> stringResource(R.string.voice_status_thinking)
            OrbState.SPEAKING -> stringResource(R.string.voice_status_speaking)
            OrbState.EXECUTING -> stringResource(R.string.voice_status_executing)
            OrbState.CONFIRMING -> stringResource(R.string.voice_status_confirming)
            OrbState.ERROR -> stringResource(R.string.voice_status_error)
        }
    }

    val icon = when (voiceLoopState) {
        VoiceLoopState.WAITING_FOR_AUDIO_FOCUS -> Icons.Rounded.PauseCircleOutline
        VoiceLoopState.RESUMING -> Icons.Rounded.Sync
        else -> when (orbState) {
            OrbState.IDLE -> Icons.Rounded.GraphicEq
            OrbState.LISTENING -> Icons.Rounded.Mic
            OrbState.THINKING -> Icons.Rounded.AutoAwesome
            OrbState.SPEAKING -> Icons.AutoMirrored.Rounded.VolumeUp
            OrbState.EXECUTING -> Icons.Rounded.Bolt
            OrbState.CONFIRMING -> Icons.Rounded.Shield
            OrbState.ERROR -> Icons.Rounded.ErrorOutline
        }
    }

    val rawColor = when (voiceLoopState) {
        VoiceLoopState.WAITING_FOR_AUDIO_FOCUS -> novaColors.statusWarning
        VoiceLoopState.RESUMING -> novaColors.neonCyan
        else -> when (orbState) {
            OrbState.IDLE -> novaColors.neonCyan
            OrbState.LISTENING -> novaColors.statusOnline
            OrbState.THINKING -> novaColors.electricPurple
            OrbState.SPEAKING -> novaColors.electricLavender
            OrbState.EXECUTING -> novaColors.statusOnline
            OrbState.CONFIRMING -> novaColors.statusWarning
            OrbState.ERROR -> errorColor
        }
    }

    val animatedColor by animateColorAsState(
        targetValue = rawColor,
        animationSpec = tween(260),
        label = "voice_status_accent"
    )

    return VoiceStatusPresentation(
        label = label,
        icon = icon,
        accentColor = animatedColor
    )
}

@Composable
fun NovaVoiceStatus(
    presentation: VoiceStatusPresentation,
    isLiveConversationMode: Boolean,
    transientNotice: String?,
    onToggleLiveMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Primary Engine State Pill (Icon + Label + Color)
            Surface(
                shape = CircleShape,
                color = colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                border = BorderStroke(0.9.dp, presentation.accentColor.copy(alpha = 0.42f)),
                modifier = Modifier.testTag("voice_status_pill")
            ) {
                AnimatedContent(
                    targetState = presentation.label,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "voice_status_label"
                ) { stateLabel ->
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = presentation.icon,
                            contentDescription = null,
                            tint = presentation.accentColor,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = stateLabel.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = colorScheme.onSurface
                        )
                    }
                }
            }

            // Live Continuous Loop Toggle Pill
            Surface(
                onClick = onToggleLiveMode,
                shape = CircleShape,
                color = if (isLiveConversationMode) {
                    novaColors.statusOnline.copy(alpha = 0.14f)
                } else {
                    colorScheme.surfaceContainer.copy(alpha = 0.65f)
                },
                border = BorderStroke(
                    width = 0.85.dp,
                    color = if (isLiveConversationMode) {
                        novaColors.statusOnline.copy(alpha = 0.45f)
                    } else {
                        novaColors.glassBorderSubtle
                    }
                ),
                modifier = Modifier.testTag("voice_live_mode_chip")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isLiveConversationMode) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(novaColors.statusOnline)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.AllInclusive,
                            contentDescription = null,
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Text(
                        text = stringResource(
                            if (isLiveConversationMode) {
                                R.string.voice_live_mode_on
                            } else {
                                R.string.voice_live_mode_off
                            }
                        ).uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isLiveConversationMode) {
                            novaColors.statusOnline
                        } else {
                            colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }

        if (!transientNotice.isNullOrBlank()) {
            Text(
                text = transientNotice,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .testTag("voice_transient_status_card")
            )
        }
    }
}
