package com.example.ui.voice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.state.OrbState
import com.example.ui.components.NovaMarkdownText
import com.example.ui.theme.NovaThemeDefaults
import kotlinx.coroutines.delay

@Composable
fun NovaTranscriptPanel(
    transcript: String,
    assistantReply: String,
    assistantCallsign: String,
    orbState: OrbState,
    sampleCommands: List<String>,
    maxPanelHeight: Dp = 148.dp,
    onReplayAudio: () -> Unit,
    onExpandTranscript: () -> Unit,
    onSelectSampleCommand: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val hasConversation = transcript.isNotBlank() || assistantReply.isNotBlank()

    if (!hasConversation) {
        // Subtle horizontal command suggestions when studio is fresh/empty
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Try saying or tapping",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sampleCommands) { cmd ->
                    Surface(
                        onClick = { onSelectSampleCommand(cmd) },
                        shape = CircleShape,
                        color = colorScheme.surfaceContainer.copy(alpha = 0.65f),
                        border = BorderStroke(0.8.dp, novaColors.glassBorderSubtle)
                    ) {
                        Text(
                            text = cmd,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurface.copy(alpha = 0.90f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
        return
    }

    val panelShape = RoundedCornerShape(22.dp)
    val isSpeaking = orbState == OrbState.SPEAKING

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .clip(panelShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colorScheme.surfaceContainerHigh.copy(alpha = 0.68f),
                        colorScheme.surfaceContainerLow.copy(alpha = 0.86f)
                    )
                )
            )
            .border(0.85.dp, novaColors.glassBorderSubtle, panelShape)
            .clickable(onClick = onExpandTranscript)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("voice_transcript_panel")
    ) {
        // Compact header bar with Replay & Expand actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (assistantReply.isNotBlank()) {
                    assistantCallsign.uppercase()
                } else {
                    "LIVE TRANSCRIPT"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (assistantReply.isNotBlank()) novaColors.electricLavender else novaColors.neonCyan
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (assistantReply.isNotBlank()) {
                    IconButton(
                        onClick = onReplayAudio,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("voice_replay_audio_button")
                    ) {
                        Icon(
                            imageVector = if (isSpeaking) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = if (isSpeaking) "Stop audio" else "Replay audio response",
                            tint = if (isSpeaking) colorScheme.error else novaColors.neonCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onExpandTranscript,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("voice_expand_transcript_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInFull,
                        contentDescription = stringResource(R.string.voice_expand_transcript),
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxPanelHeight)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (transcript.isNotBlank()) {
                Text(
                    text = "“$transcript”",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = colorScheme.onSurfaceVariant,
                    maxLines = if (assistantReply.isNotBlank()) 2 else 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (assistantReply.isNotBlank()) {
                Text(
                    text = assistantReply.replace(Regex("[*`#]+"), "").trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovaFullTranscriptSheet(
    transcript: String,
    assistantReply: String,
    assistantCallsign: String,
    isSpeaking: Boolean,
    onReplayAudio: () -> Unit,
    onDismiss: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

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
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.voice_full_transcript_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colorScheme.onSurface
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (assistantReply.isNotBlank()) {
                        Surface(
                            onClick = {
                                clipboard.setText(AnnotatedString(assistantReply))
                                copied = true
                            },
                            shape = CircleShape,
                            color = colorScheme.surfaceContainer,
                            border = BorderStroke(0.8.dp, novaColors.glassBorderSubtle)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = stringResource(R.string.chat_copy_response),
                                    tint = if (copied) novaColors.statusOnline else colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = stringResource(
                                        if (copied) R.string.chat_copied_response else R.string.chat_copy_response
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (copied) novaColors.statusOnline else colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Surface(
                            onClick = onReplayAudio,
                            shape = CircleShape,
                            color = novaColors.neonCyan.copy(alpha = 0.14f),
                            border = BorderStroke(0.8.dp, novaColors.neonCyan.copy(alpha = 0.40f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSpeaking) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = if (isSpeaking) "Stop audio" else "Replay audio response",
                                    tint = if (isSpeaking) colorScheme.error else novaColors.neonCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (isSpeaking) "Stop" else "Replay",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSpeaking) colorScheme.error else novaColors.neonCyan
                                )
                            }
                        }
                    }
                }
            }

            if (transcript.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "YOU SAID",
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.neonCyan
                    )
                    Text(
                        text = transcript,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colorScheme.onSurface
                    )
                }
            }

            if (transcript.isNotBlank() && assistantReply.isNotBlank()) {
                HorizontalDivider(color = novaColors.glassBorderSubtle)
            }

            if (assistantReply.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = assistantCallsign.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.electricLavender
                    )
                    NovaMarkdownText(
                        markdown = assistantReply,
                        textColor = colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
