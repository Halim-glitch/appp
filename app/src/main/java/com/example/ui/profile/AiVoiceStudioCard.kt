package com.example.ui.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.services.voice.NovaSpeechProfile
import com.example.services.voice.NovaVoiceGender
import com.example.services.voice.NovaVoicePreset
import com.example.services.voice.VoiceOption
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import kotlin.math.roundToInt

/**
 * Rich dark-neon "AI Voice Studio & Persona Selector" card for Profile & Core.
 * Preserves Nova AI's exact dark glass aesthetic while offering:
 * - 4 curated human-like Gemini Native Audio + Google Neural voices with instant "Preview" playback
 * - Dynamically scanned System Device Voices (hi-IN / en-IN high-quality neural voices)
 * - Real-time Voice Playback Speed (0.75x–1.50x) and Voice Tone / Pitch (Deep -> Sweet/High) sliders
 */
@Composable
fun AiVoiceStudioCard(
    selectedVoiceId: String,
    previewingVoiceId: String?,
    deviceVoices: List<VoiceOption>,
    speedValue: Float,
    pitchValue: Float,
    onSelectVoice: (voiceId: String, label: String) -> Unit,
    onPreviewVoice: (voiceId: String, speedOverride: Float?, pitchOverride: Float?) -> Unit,
    onRefreshDeviceVoices: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onSpeedChangeFinished: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onPitchChangeFinished: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    var showSystemVoices by remember { mutableStateOf(false) }

    val activePreset = NovaVoicePreset.fromId(selectedVoiceId)
    val activeVoiceBadge = when {
        previewingVoiceId != null -> "PREVIEWING"
        activePreset != null -> activePreset.displayName.uppercase()
        else -> "DEVICE NEURAL"
    }

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("profile_ai_voice_studio_card"),
        highlighted = previewingVoiceId != null
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = novaColors.neonCyan.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.42f)),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.RecordVoiceOver,
                            contentDescription = null,
                            tint = novaColors.neonCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column {
                    Text(
                        text = "AI Voice Studio & Persona Selector",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Gemini Native Audio + Neural HD · Global Chat & Voice",
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.neonCyan
                    )
                }
            }
            NovaStatusPill(
                label = activeVoiceBadge,
                dotColor = if (previewingVoiceId != null) novaColors.statusOnline else novaColors.electricLavender
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 4 Curated Ultra-Natural AI Voices
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NovaVoicePreset.entries.forEach { preset ->
                val isSelected = selectedVoiceId.equals(preset.id, ignoreCase = true)
                val isPreviewing = previewingVoiceId == preset.id
                val accent = if (preset.gender == NovaVoiceGender.FEMALE) {
                    novaColors.neonCyan
                } else {
                    novaColors.electricLavender
                }

                VoiceStudioRowItem(
                    title = preset.displayName,
                    subtitle = preset.subtitle,
                    badge = preset.badgeLabel,
                    accent = accent,
                    isSelected = isSelected,
                    isPreviewing = isPreviewing,
                    onSelect = { onSelectVoice(preset.id, preset.displayName) },
                    onPreview = {
                        // Use live slider values if auditioning the already-selected voice,
                        // otherwise audition the voice's signature tuned pitch & rate
                        val useSpeed = if (isSelected) speedValue else preset.defaultSpeed
                        val usePitch = if (isSelected) pitchValue else preset.defaultPitch
                        onPreviewVoice(preset.id, useSpeed, usePitch)
                    },
                    rowTag = "voice_studio_option_${preset.id}",
                    previewTag = "voice_studio_preview_${preset.id}"
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // System Device Voices (Auto-Scan) Expandable Drawer
        Surface(
            onClick = { showSystemVoices = !showSystemVoices },
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                if (activePreset == null && selectedVoiceId.isNotBlank()) {
                    novaColors.neonCyan.copy(alpha = 0.65f)
                } else {
                    novaColors.glassBorderSubtle
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("voice_studio_system_voices_toggle")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "System Device Voices (Auto-Scan)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (deviceVoices.isNotEmpty()) {
                                "${deviceVoices.size} high-quality Hindi & English voices found"
                            } else {
                                "Tap refresh to scan installed hi-IN / en-IN neural voices"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onRefreshDeviceVoices,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("voice_studio_rescan_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Rescan device neural voices",
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Icon(
                    imageVector = if (showSystemVoices) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (showSystemVoices) "Collapse system voices" else "Expand system voices",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        AnimatedVisibility(visible = showSystemVoices) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (deviceVoices.isEmpty()) {
                    Text(
                        text = "No extra on-device Hindi/English neural voices reported yet. Install Google Speech Services voice data or use the 4 curated Nova AI voices above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                } else {
                    deviceVoices.forEach { option ->
                        val isSelected = selectedVoiceId == option.id
                        val isPreviewing = previewingVoiceId == option.id
                        val badge = buildString {
                            append(option.localeTag.ifBlank { "TTS" })
                            if (option.isNetworkVoice) append(" · Neural Cloud")
                            else if (option.isNeuralHighQuality) append(" · Studio HD")
                        }
                        VoiceStudioRowItem(
                            title = option.label,
                            subtitle = option.id,
                            badge = badge,
                            accent = if (option.isNeuralHighQuality) novaColors.statusOnline else novaColors.neonCyan,
                            isSelected = isSelected,
                            isPreviewing = isPreviewing,
                            onSelect = { onSelectVoice(option.id, option.label) },
                            onPreview = { onPreviewVoice(option.id, speedValue, pitchValue) },
                            rowTag = "voice_studio_device_${option.id}",
                            previewTag = "voice_studio_device_preview_${option.id}"
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider(color = novaColors.glassBorderSubtle)
        Spacer(modifier = Modifier.height(14.dp))

        // Real-Time Fine-Tuning Sliders Section
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = null,
                tint = novaColors.electricLavender,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Real-Time Voice Prosody Tuning",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 1. Voice Playback Speed Slider (0.75x to 1.50x)
        val formattedSpeed = ((speedValue * 100f).roundToInt() / 100.0)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Voice Playback Speed",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${formattedSpeed}x",
                style = MaterialTheme.typography.labelLarge,
                color = novaColors.neonCyan
            )
        }
        Slider(
            value = speedValue.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED),
            onValueChange = onSpeedChange,
            onValueChangeFinished = {
                val snapped = ((speedValue * 20f).roundToInt() / 20f)
                    .coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED)
                onSpeedChangeFinished(snapped)
            },
            valueRange = NovaSpeechProfile.MIN_SPEED..NovaSpeechProfile.MAX_SPEED,
            colors = SliderDefaults.colors(
                thumbColor = novaColors.neonCyan,
                activeTrackColor = novaColors.neonCyan,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            ),
            modifier = Modifier.testTag("profile_voice_speed_slider")
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("0.75x Calm", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("0.96x Natural", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("1.50x Fast", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 2. Voice Tone / Pitch Slider (0.75x Deep to 1.30x Sweet/High)
        val formattedPitch = ((pitchValue * 100f).roundToInt() / 100.0)
        val pitchDescriptor = when {
            pitchValue < 0.94f -> "Deep"
            pitchValue <= 1.02f -> "Warm Natural"
            pitchValue <= 1.12f -> "Sweet Melodic"
            else -> "Bright / High"
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Voice Tone / Pitch",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${formattedPitch}x · $pitchDescriptor",
                style = MaterialTheme.typography.labelLarge,
                color = novaColors.electricLavender
            )
        }
        Slider(
            value = pitchValue.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH),
            onValueChange = onPitchChange,
            onValueChangeFinished = {
                val snapped = ((pitchValue * 50f).roundToInt() / 50f)
                    .coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH)
                onPitchChangeFinished(snapped)
            },
            valueRange = NovaSpeechProfile.MIN_PITCH..NovaSpeechProfile.MAX_PITCH,
            colors = SliderDefaults.colors(
                thumbColor = novaColors.electricLavender,
                activeTrackColor = novaColors.electricPurple,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            ),
            modifier = Modifier.testTag("profile_voice_pitch_slider")
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Deep (Jarvis)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Warm", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Sweet / High", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Instant "Test Current Voice & Sliders" button
        val isTestingCurrent = previewingVoiceId == selectedVoiceId
        OutlinedButton(
            onClick = { onPreviewVoice(selectedVoiceId, speedValue, pitchValue) },
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(
                1.dp,
                if (isTestingCurrent) novaColors.statusOnline else novaColors.neonCyan.copy(alpha = 0.55f)
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = if (isTestingCurrent) novaColors.statusOnline else novaColors.neonCyan
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("voice_studio_test_tuning_button")
        ) {
            Icon(
                imageVector = if (isTestingCurrent) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isTestingCurrent) "Stop Voice Preview" else "Preview Active Voice with Current Sliders",
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun VoiceStudioRowItem(
    title: String,
    subtitle: String,
    badge: String,
    accent: Color,
    isSelected: Boolean,
    isPreviewing: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
    rowTag: String,
    previewTag: String
) {
    val novaColors = NovaThemeDefaults.colors
    val containerColor = if (isSelected) {
        accent.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val borderColor = when {
        isPreviewing -> novaColors.statusOnline.copy(alpha = 0.85f)
        isSelected -> accent.copy(alpha = 0.78f)
        else -> novaColors.glassBorderSubtle
    }

    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(if (isSelected || isPreviewing) 1.25.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(rowTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Selection indicator dot/check
            Surface(
                shape = CircleShape,
                color = if (isSelected) accent.copy(alpha = 0.22f) else Color.Transparent,
                border = BorderStroke(1.5.dp, if (isSelected) accent else novaColors.glassBorderSubtle),
                modifier = Modifier.size(26.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Selected voice",
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isSelected) accent else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = 0.14f),
                        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Interactive "▶ Preview" / "■ Stop" button (accessible 48dp touch height)
            Surface(
                onClick = onPreview,
                shape = CircleShape,
                color = if (isPreviewing) {
                    novaColors.statusOnline.copy(alpha = 0.22f)
                } else {
                    accent.copy(alpha = 0.16f)
                },
                border = BorderStroke(
                    1.dp,
                    if (isPreviewing) novaColors.statusOnline else accent.copy(alpha = 0.55f)
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(previewTag)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (isPreviewing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPreviewing) "Stop preview" else "Preview $title",
                        tint = if (isPreviewing) novaColors.statusOnline else accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (isPreviewing) "Stop" else "Preview",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isPreviewing) novaColors.statusOnline else accent
                    )
                }
            }
        }
    }
}
