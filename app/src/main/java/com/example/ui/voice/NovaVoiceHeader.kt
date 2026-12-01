package com.example.ui.voice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.UserPreferences
import com.example.ui.theme.NovaThemeDefaults

@Composable
fun NovaVoiceHeader(
    brandName: String,
    selectedLanguage: String,
    isSpeakerMuted: Boolean,
    onSelectLanguage: (String) -> Unit,
    onToggleSpeakerMute: () -> Unit,
    onOpenStudioSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    var showLanguageMenu by remember { mutableStateOf(false) }

    val shortLanguageLabel = when (selectedLanguage) {
        UserPreferences.LANG_HINDI -> "हिन्दी"
        UserPreferences.LANG_HINGLISH -> "Hinglish"
        else -> "EN"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left: Compact 1-tap Language Switcher Pill
        Box {
            Surface(
                onClick = { showLanguageMenu = true },
                shape = CircleShape,
                color = colorScheme.surfaceContainer.copy(alpha = 0.72f),
                border = BorderStroke(0.85.dp, novaColors.glassBorderSubtle),
                modifier = Modifier.testTag("voice_language_picker_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = stringResource(R.string.voice_language_label),
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = shortLanguageLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.onSurface
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = showLanguageMenu,
                onDismissRequest = { showLanguageMenu = false },
                containerColor = colorScheme.surfaceContainerHigh
            ) {
                UserPreferences.SUPPORTED_LANGUAGES.forEach { langCode ->
                    val isSelected = selectedLanguage == langCode
                    val label = when (langCode) {
                        UserPreferences.LANG_HINDI -> stringResource(R.string.voice_lang_hi)
                        UserPreferences.LANG_HINGLISH -> stringResource(R.string.voice_lang_hinglish)
                        else -> stringResource(R.string.voice_lang_en)
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                color = if (isSelected) novaColors.neonCyan else colorScheme.onSurface
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = novaColors.neonCyan,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            showLanguageMenu = false
                            onSelectLanguage(langCode)
                        },
                        modifier = Modifier.testTag("voice_lang_$langCode")
                    )
                }
            }
        }

        // Center: Minimal Studio Brand Title
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
        ) {
            Text(
                text = brandName,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "VOICE STUDIO",
                style = MaterialTheme.typography.labelSmall,
                color = novaColors.neonCyan.copy(alpha = 0.78f),
                maxLines = 1
            )
        }

        // Right: Speaker Mute & Studio Preferences
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = onToggleSpeakerMute,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("voice_speaker_toggle_button")
            ) {
                Icon(
                    imageVector = if (isSpeakerMuted) {
                        Icons.AutoMirrored.Rounded.VolumeOff
                    } else {
                        Icons.AutoMirrored.Rounded.VolumeUp
                    },
                    contentDescription = if (isSpeakerMuted) {
                        "Unmute assistant voice"
                    } else {
                        "Mute assistant voice"
                    },
                    tint = if (isSpeakerMuted) colorScheme.error else novaColors.neonCyan,
                    modifier = Modifier.size(21.dp)
                )
            }

            IconButton(
                onClick = onOpenStudioSettings,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("voice_studio_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = stringResource(R.string.voice_studio_settings_cd),
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
}
