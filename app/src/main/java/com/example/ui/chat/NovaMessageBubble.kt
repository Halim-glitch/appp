package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.ChatMessage
import com.example.ui.components.NovaMarkdownText
import com.example.ui.theme.NovaThemeDefaults
import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Locale

private data class SuggestedPromptCard(
    val title: String,
    val prompt: String,
    val icon: ImageVector,
    val accentCyan: Boolean
)

private val curatedStarterPrompts = listOf(
    SuggestedPromptCard(
        title = "Explain simply",
        prompt = "Explain quantum computing simply with bullet points",
        icon = Icons.Rounded.Lightbulb,
        accentCyan = true
    ),
    SuggestedPromptCard(
        title = "Write Kotlin",
        prompt = "Write a concise Kotlin coroutine snippet with flow",
        icon = Icons.Rounded.Code,
        accentCyan = false
    ),
    SuggestedPromptCard(
        title = "Plan my day",
        prompt = "Plan my productive day in Hinglish",
        icon = Icons.Rounded.Schedule,
        accentCyan = true
    ),
    SuggestedPromptCard(
        title = "Summarize & draft",
        prompt = "Draft a crisp executive email announcing a product launch",
        icon = Icons.Rounded.Bolt,
        accentCyan = false
    )
)

@Composable
fun NovaMessageBubble(
    message: ChatMessage,
    assistantName: String,
    isCopied: Boolean,
    isSpeaking: Boolean,
    showRegenerate: Boolean,
    onCopy: () -> Unit,
    onReplayAudio: () -> Unit,
    onRegenerate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val isUser = message.role == ChatMessage.ROLE_USER
    val formattedTime = remember(message.createdAt) {
        formatMessageTimestamp(message.createdAt)
    }

    var appeared by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(message.id) { appeared = true }

    AnimatedVisibility(
        visible = appeared,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 8 },
        modifier = modifier.fillMaxWidth()
    ) {
        if (isUser) {
            UserMessageBubble(
                content = message.content,
                isVoiceInput = message.inputSource == ChatMessage.INPUT_VOICE,
                formattedTime = formattedTime
            )
        } else {
            AssistantMessageBlock(
                messageId = message.id,
                assistantName = assistantName.ifBlank { "Nova" },
                content = message.content,
                formattedTime = formattedTime,
                isCopied = isCopied,
                isSpeaking = isSpeaking,
                showRegenerate = showRegenerate,
                onCopy = onCopy,
                onReplayAudio = onReplayAudio,
                onRegenerate = onRegenerate,
                accentColor = novaColors.neonCyan,
                surfaceBorder = novaColors.glassBorderSubtle,
                textColor = colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun UserMessageBubble(
    content: String,
    isVoiceInput: Boolean,
    formattedTime: String
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val bubbleShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 20.dp,
        bottomEnd = 6.dp
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 312.dp)
                .clip(bubbleShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            colorScheme.surfaceContainerHighest.copy(alpha = 0.94f),
                            novaColors.electricPurple.copy(alpha = 0.24f)
                        )
                    )
                )
                .border(
                    width = 0.85.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            novaColors.neonCyan.copy(alpha = 0.30f),
                            novaColors.electricPurple.copy(alpha = 0.32f)
                        )
                    ),
                    shape = bubbleShape
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (isVoiceInput) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(bottom = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = novaColors.neonCyan.copy(alpha = 0.85f),
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "VOICE",
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.neonCyan.copy(alpha = 0.85f)
                    )
                }
            }
            Text(
                text = content,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                ),
                color = colorScheme.onSurface
            )
        }
        if (formattedTime.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = formattedTime,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                modifier = Modifier.padding(end = 4.dp)
            )
        }
    }
}

@Composable
private fun AssistantMessageBlock(
    messageId: String,
    assistantName: String,
    content: String,
    formattedTime: String,
    isCopied: Boolean,
    isSpeaking: Boolean,
    showRegenerate: Boolean,
    onCopy: () -> Unit,
    onReplayAudio: () -> Unit,
    onRegenerate: () -> Unit,
    accentColor: Color,
    surfaceBorder: Color,
    textColor: Color
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        // Editorial Nova Identity Row
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                novaColors.neonCyan.copy(alpha = 0.22f),
                                novaColors.electricPurple.copy(alpha = 0.26f)
                            )
                        )
                    )
                    .border(0.8.dp, accentColor.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = assistantName,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurface
            )
            if (formattedTime.isNotEmpty()) {
                Text(
                    text = "· $formattedTime",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Clean full-width prose layout for superior long-form readability
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 34.dp)
        ) {
            NovaMarkdownText(
                markdown = content,
                textColor = textColor
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Restrained action bar
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MessageActionPill(
                    icon = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    label = stringResource(
                        if (isCopied) R.string.chat_copied_response else R.string.chat_copy_response
                    ),
                    tint = if (isCopied) novaColors.statusOnline else colorScheme.onSurfaceVariant,
                    borderColor = if (isCopied) novaColors.statusOnline.copy(alpha = 0.40f) else surfaceBorder,
                    onClick = onCopy,
                    tag = "chat_copy_button_$messageId"
                )

                MessageActionPill(
                    icon = if (isSpeaking) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                    label = if (isSpeaking) "Stop" else "Listen",
                    tint = if (isSpeaking) colorScheme.error else colorScheme.onSurfaceVariant,
                    borderColor = if (isSpeaking) colorScheme.error.copy(alpha = 0.45f) else surfaceBorder,
                    onClick = onReplayAudio,
                    tag = "chat_replay_button_$messageId"
                )

                if (showRegenerate) {
                    MessageActionPill(
                        icon = Icons.Rounded.Refresh,
                        label = stringResource(R.string.chat_regenerate_response),
                        tint = novaColors.neonCyan.copy(alpha = 0.90f),
                        borderColor = novaColors.neonCyan.copy(alpha = 0.28f),
                        onClick = onRegenerate,
                        tag = "chat_regenerate_button"
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageActionPill(
    icon: ImageVector,
    label: String,
    tint: Color,
    borderColor: Color,
    onClick: () -> Unit,
    tag: String
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f),
        border = BorderStroke(0.75.dp, borderColor),
        modifier = Modifier.testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint
            )
        }
    }
}

@Composable
fun NovaStreamingAssistantBubble(
    assistantName: String,
    partialText: String,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "chat_streaming_pulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 720, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "stream_pulse_alpha"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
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
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(novaColors.neonCyan.copy(alpha = 0.20f))
                        .border(1.dp, novaColors.neonCyan.copy(alpha = pulseAlpha), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier
                            .size(14.dp)
                            .alpha(pulseAlpha)
                    )
                }
                Text(
                    text = assistantName.ifBlank { "Nova" },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                Text(
                    text = "· Thinking",
                    style = MaterialTheme.typography.labelSmall,
                    color = novaColors.neonCyan.copy(alpha = pulseAlpha)
                )
            }

            Surface(
                onClick = onStop,
                shape = CircleShape,
                color = colorScheme.errorContainer.copy(alpha = 0.55f),
                border = BorderStroke(0.8.dp, colorScheme.error.copy(alpha = 0.45f)),
                modifier = Modifier.testTag("chat_inline_stop_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = stringResource(R.string.chat_stop_cd),
                        tint = colorScheme.error,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.chat_stop_generation),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.error
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 34.dp)
        ) {
            if (partialText.isBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    repeat(3) { index ->
                        val dotAlpha = ((pulseAlpha + index * 0.25f) % 1f).coerceIn(0.28f, 1f)
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(novaColors.neonCyan.copy(alpha = dotAlpha))
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Synthesizing response…",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            } else {
                NovaMarkdownText(
                    markdown = "$partialText▌",
                    textColor = colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
fun NovaChatEmptyState(
    brandName: String,
    responseStyle: String,
    preferredLanguage: String,
    onPromptClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Subtle Ambient Emblem
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            novaColors.neonCyan.copy(alpha = 0.24f),
                            novaColors.electricPurple.copy(alpha = 0.14f),
                            Color.Transparent
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            novaColors.neonCyan.copy(alpha = 0.45f),
                            novaColors.electricPurple.copy(alpha = 0.35f)
                        )
                    ),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = novaColors.neonCyan,
                modifier = Modifier.size(30.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.chat_empty_title),
            style = MaterialTheme.typography.headlineMedium,
            color = colorScheme.onBackground,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(R.string.chat_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            shape = CircleShape,
            color = colorScheme.surfaceContainer.copy(alpha = 0.70f),
            border = BorderStroke(0.75.dp, novaColors.glassBorderSubtle)
        ) {
            Text(
                text = "$brandName · $responseStyle · $preferredLanguage",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Responsive 2-column or 1-column suggested prompt cards
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val useTwoColumns = maxWidth >= 340.dp
            if (useTwoColumns) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    curatedStarterPrompts.chunked(2).forEachIndexed { rowIdx, rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEachIndexed { colIdx, item ->
                                val globalIndex = rowIdx * 2 + colIdx
                                StarterPromptTile(
                                    card = item,
                                    onClick = { onPromptClick(item.prompt) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("chat_starter_prompt_$globalIndex")
                                )
                            }
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    curatedStarterPrompts.forEachIndexed { index, item ->
                        StarterPromptTile(
                            card = item,
                            onClick = { onPromptClick(item.prompt) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("chat_starter_prompt_$index")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StarterPromptTile(
    card: SuggestedPromptCard,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (card.accentCyan) novaColors.neonCyan else novaColors.electricLavender
    val shape = RoundedCornerShape(18.dp)

    Column(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        colorScheme.surfaceContainerHigh.copy(alpha = 0.68f),
                        colorScheme.surfaceContainerLow.copy(alpha = 0.86f)
                    )
                )
            )
            .border(0.85.dp, novaColors.glassBorderSubtle, shape)
            .clickable(onClick = onClick)
            .padding(PaddingValues(horizontal = 14.dp, vertical = 14.dp)),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                imageVector = card.icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = card.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = card.prompt,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatMessageTimestamp(timestamp: Timestamp?): String {
    val date = timestamp?.toDate() ?: return ""
    return SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
}
