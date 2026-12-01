package com.example.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.NovaThemeDefaults

@Composable
fun NovaChatComposer(
    value: String,
    assistantCallsign: String,
    isGenerating: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onOpenVoice: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    var isFocused by remember { mutableStateOf(false) }

    val canSend = value.isNotBlank() && !isGenerating
    val borderColor by animateColorAsState(
        targetValue = when {
            isGenerating -> novaColors.electricPurple.copy(alpha = 0.55f)
            isFocused -> novaColors.neonCyan.copy(alpha = 0.62f)
            else -> novaColors.glassBorderSubtle
        },
        animationSpec = tween(200),
        label = "composer_border_color"
    )

    val capsuleShape = RoundedCornerShape(26.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(capsuleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                            colorScheme.surfaceContainer.copy(alpha = 0.96f)
                        )
                    )
                )
                .border(width = 1.dp, color = borderColor, shape = capsuleShape)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (onOpenVoice != null) {
                IconButton(
                    onClick = onOpenVoice,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("chat_open_voice_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = stringResource(R.string.chat_open_voice_cd),
                        tint = novaColors.neonCyan.copy(alpha = 0.85f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 4.dp, vertical = 9.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = "Ask $assistantCallsign anything…",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        maxLines = 1
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        color = colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(novaColors.neonCyan),
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isFocused = it.isFocused }
                        .testTag("chat_message_input")
                )
            }

            Surface(
                onClick = {
                    if (isGenerating) {
                        onStop()
                    } else if (canSend) {
                        onSend()
                    }
                },
                enabled = isGenerating || canSend,
                shape = CircleShape,
                color = colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isGenerating -> Brush.linearGradient(
                                listOf(colorScheme.error, novaColors.electricPurple)
                            )
                            canSend -> Brush.linearGradient(
                                listOf(novaColors.neonCyan, novaColors.electricPurple)
                            )
                            else -> Brush.linearGradient(
                                listOf(
                                    colorScheme.surfaceContainerHighest.copy(alpha = 0.75f),
                                    colorScheme.surfaceContainerHighest.copy(alpha = 0.75f)
                                )
                            )
                        }
                    )
                    .testTag(if (isGenerating) "chat_stop_button" else "chat_send_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AnimatedContent(
                        targetState = isGenerating,
                        transitionSpec = {
                            (fadeIn(tween(150)) + scaleIn(initialScale = 0.85f)) togetherWith
                                (fadeOut(tween(120)) + scaleOut(targetScale = 0.85f))
                        },
                        label = "composer_action_icon"
                    ) { generating ->
                        if (generating) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = stringResource(R.string.chat_stop_cd),
                                tint = colorScheme.onError,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = stringResource(R.string.chat_send_cd),
                                tint = if (canSend) {
                                    colorScheme.onPrimary
                                } else {
                                    colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                },
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
