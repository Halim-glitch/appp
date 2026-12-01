package com.example.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.state.UiState
import com.example.data.model.ChatMessage
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaMarkdownText
import com.example.ui.theme.NovaThemeDefaults
import com.google.firebase.Timestamp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Locale

private val starterPrompts = listOf(
    "Explain quantum computing simply with bullet points",
    "Write a concise Kotlin coroutine snippet with flow",
    "Plan my productive day in Hinglish"
)

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    initialSessionId: String? = null,
    onInitialSessionConsumed: () -> Unit = {},
    onOpenSubscriptions: () -> Unit = {},
    bottomBarHeight: Dp = 0.dp,
    hasBottomBar: Boolean = false,
    modifier: Modifier = Modifier
) {
    val sessionsState by viewModel.sessionsState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferencesState.collectAsStateWithLifecycle()
    val studioSettings by viewModel.studioSettingsState.collectAsStateWithLifecycle()
    val selectedSessionId by viewModel.selectedSessionId.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val composerText by viewModel.composerText.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
    val streamingResponse by viewModel.streamingResponse.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val lastFailedPrompt by viewModel.lastFailedPrompt.collectAsStateWithLifecycle()
    val upgradePromptReason by viewModel.upgradePromptReason.collectAsStateWithLifecycle()
    val isSpeakerMuted by viewModel.isSpeakerMuted.collectAsStateWithLifecycle()
    val speakingMessageId by viewModel.speakingMessageId.collectAsStateWithLifecycle()
    val novaColors = NovaThemeDefaults.colors
    val clipboard = LocalClipboardManager.current
    val activeBrandName = studioSettings.resolvedBrandName
    val activeCallsign = studioSettings.resolvedCallsign

    var showSearchBar by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember { mutableStateOf("") }
    var copiedMessageId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedMessageId) {
        if (copiedMessageId != null) {
            delay(1800)
            copiedMessageId = null
        }
    }

    LaunchedEffect(initialSessionId) {
        if (!initialSessionId.isNullOrBlank()) {
            viewModel.selectSession(initialSessionId)
            onInitialSessionConsumed()
        }
    }

    val sessions = (sessionsState as? UiState.Success)?.data.orEmpty()
    val activeSession = sessions.firstOrNull { it.id == selectedSessionId }
    val messages = (messagesState as? UiState.Success)?.data.orEmpty()
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        val totalItems = messages.size + if (isGenerating) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    val streamScrollBucket = (streamingResponse?.length ?: 0) / 36
    LaunchedEffect(isGenerating, streamScrollBucket) {
        if (isGenerating) {
            val totalItems = messages.size + 1
            listState.scrollToItem(totalItems - 1)
        }
    }

    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    LaunchedEffect(isImeVisible) {
        if (isImeVisible) {
            val totalItems = messages.size + if (isGenerating) 1 else 0
            if (totalItems > 0) {
                listState.animateScrollToItem(totalItems - 1)
            }
        }
    }

    if (showRenameDialog && activeSession != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = stringResource(R.string.chat_rename_dialog_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { if (it.length <= 80) renameDraft = it },
                    label = { Text(stringResource(R.string.chat_rename_label)) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_rename_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.renameSession(activeSession.id, renameDraft)
                        showRenameDialog = false
                    },
                    enabled = renameDraft.trim().isNotEmpty(),
                    modifier = Modifier.testTag("chat_rename_confirm")
                ) {
                    Text(stringResource(R.string.profile_save), color = novaColors.neonCyan)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            }
        )
    }

    val reservedBottomInsets = when {
        bottomBarHeight > 0.dp -> WindowInsets(bottom = bottomBarHeight)
        hasBottomBar -> WindowInsets.navigationBars.add(WindowInsets(bottom = 86.dp))
        else -> WindowInsets.navigationBars
    }
    val bottomClearanceInsets = imeInsets
        .union(reservedBottomInsets)
        .only(WindowInsetsSides.Bottom)

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .windowInsetsPadding(bottomClearanceInsets)
        ) {
            // Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeBrandName,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeSession?.title ?: stringResource(R.string.chat_new_session),
                        style = MaterialTheme.typography.bodySmall,
                        color = novaColors.neonCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { viewModel.toggleSpeakerMute() },
                        modifier = Modifier.testTag("chat_speaker_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (isSpeakerMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                            contentDescription = if (isSpeakerMuted) "Unmute spoken replies" else "Mute spoken replies",
                            tint = if (isSpeakerMuted) MaterialTheme.colorScheme.error else novaColors.neonCyan
                        )
                    }

                    IconButton(
                        onClick = {
                            showSearchBar = !showSearchBar
                            if (!showSearchBar) viewModel.updateSearchQuery("")
                        },
                        modifier = Modifier.testTag("chat_search_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (showSearchBar) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.chat_search_placeholder),
                            tint = if (showSearchBar) novaColors.neonCyan else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (activeSession != null) {
                        IconButton(
                            onClick = {
                                renameDraft = activeSession.title
                                showRenameDialog = true
                            },
                            modifier = Modifier.testTag("chat_rename_session_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = stringResource(R.string.chat_rename_session_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { viewModel.togglePin(activeSession) },
                            modifier = Modifier.testTag("chat_pin_session_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = stringResource(R.string.chat_pin_session_cd),
                                tint = if (activeSession.pinned) novaColors.neonCyan else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { viewModel.deleteSession(activeSession.id) },
                            modifier = Modifier.testTag("chat_delete_session_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.chat_delete_session_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        onClick = { viewModel.createNewSession() },
                        shape = CircleShape,
                        color = novaColors.neonCyan.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("chat_new_session_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.chat_new_session),
                                tint = novaColors.neonCyan
                            )
                        }
                    }
                }
            }

            // Expandable Search Conversations Field
            if (showSearchBar) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.updateSearchQuery(it) },
                    placeholder = { Text(stringResource(R.string.chat_search_placeholder)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = novaColors.neonCyan
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedBorderColor = novaColors.neonCyan,
                        unfocusedBorderColor = novaColors.glassBorderSubtle
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .testTag("chat_search_input")
                )
            }

            // Session Selector Strip
            if (sessions.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(sessions, key = { it.id }) { session ->
                        val selected = session.id == selectedSessionId
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.selectSession(session.id) },
                            label = {
                                Text(
                                    text = if (session.pinned) "★ ${session.title}" else session.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp)
                                )
                            },
                            shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = novaColors.electricPurple.copy(alpha = 0.25f),
                                selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = novaColors.glassBorderSubtle,
                                selectedBorderColor = novaColors.electricPurple
                            ),
                            modifier = Modifier.testTag("chat_session_chip_${session.id}")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Live Gemini Status Bar
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.24f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "$activeBrandName · ${preferences.responseStyle} · ${preferences.preferredLanguage}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (upgradePromptReason != null) {
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .testTag("chat_upgrade_banner"),
                    highlighted = true,
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WorkspacePremium,
                            contentDescription = null,
                            tint = novaColors.neonCyan,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = upgradePromptReason!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                viewModel.clearError()
                                onOpenSubscriptions()
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = novaColors.neonCyan,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("chat_upgrade_cta_button")
                        ) {
                            Text("Upgrade", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            } else if (actionError != null) {
                NovaErrorBanner(
                    message = actionError!!,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    onRetry = if (lastFailedPrompt != null) {
                        { viewModel.retryLastError() }
                    } else {
                        { viewModel.clearError() }
                    }
                )
            }

            // Messages List Area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when {
                    sessionsState is UiState.Loading -> {
                        NovaLoadingState(
                            message = "Loading synced sessions…",
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    sessionsState is UiState.Error -> {
                        NovaErrorBanner(
                            message = (sessionsState as UiState.Error).message,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(20.dp)
                        )
                    }

                    messagesState is UiState.Loading -> {
                        NovaLoadingState(
                            message = "Loading conversation stream…",
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    messagesState is UiState.Error -> {
                        NovaErrorBanner(
                            message = (messagesState as UiState.Error).message,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(20.dp)
                        )
                    }

                    else -> {
                        if (messages.isEmpty() && !isGenerating) {
                            ChatEmptyState(
                                onPromptClick = { prompt -> viewModel.sendMessage(prompt) },
                                modifier = Modifier.align(Alignment.Center)
                            )
                        } else {
                            val lastAssistantIndex = messages.indexOfLast {
                                it.role == ChatMessage.ROLE_ASSISTANT
                            }
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 20.dp,
                                    end = 20.dp,
                                    top = 10.dp,
                                    bottom = 6.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)
                            ) {
                                itemsIndexed(messages, key = { _, msg -> msg.id }) { index, message ->
                                    ChatMessageBubble(
                                        message = message,
                                        assistantName = activeCallsign,
                                        isCopied = copiedMessageId == message.id,
                                        isSpeaking = speakingMessageId == message.id,
                                        showRegenerate = index == lastAssistantIndex && !isGenerating,
                                        onCopy = {
                                            clipboard.setText(AnnotatedString(message.content))
                                            copiedMessageId = message.id
                                        },
                                        onReplayAudio = {
                                            viewModel.replayMessageAudio(message.id, message.content)
                                        },
                                        onRegenerate = { viewModel.regenerateLastResponse() }
                                    )
                                }

                                if (isGenerating) {
                                    item(key = "streaming_assistant_bubble") {
                                        StreamingAssistantBubble(
                                            assistantName = activeCallsign,
                                            partialText = streamingResponse.orEmpty(),
                                            onStop = { viewModel.stopGeneration(savePartial = true) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Glass Composer Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = composerText,
                    onValueChange = { viewModel.updateComposerText(it) },
                    placeholder = {
                        Text(
                            text = "Ask $activeCallsign anything…",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedBorderColor = novaColors.neonCyan,
                        unfocusedBorderColor = novaColors.glassBorderSubtle,
                        cursorColor = novaColors.neonCyan
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_message_input")
                )

                val canSend = composerText.isNotBlank() && !isGenerating
                Surface(
                    onClick = {
                        if (isGenerating) {
                            viewModel.stopGeneration(savePartial = true)
                        } else if (canSend) {
                            viewModel.sendMessage()
                        }
                    },
                    enabled = isGenerating || canSend,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isGenerating -> Brush.linearGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.error,
                                        novaColors.electricPurple
                                    )
                                )
                                canSend -> Brush.linearGradient(
                                    listOf(novaColors.neonCyan, novaColors.electricPurple)
                                )
                                else -> Brush.linearGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surfaceContainerHigh,
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    )
                                )
                            }
                        )
                        .testTag(if (isGenerating) "chat_stop_button" else "chat_send_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isGenerating) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = stringResource(R.string.chat_stop_cd),
                                tint = MaterialTheme.colorScheme.onError
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = stringResource(R.string.chat_send_cd),
                                tint = if (canSend) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatEmptyState(
    onPromptClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = novaColors.neonCyan.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.45f)),
            modifier = Modifier.size(60.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = novaColors.neonCyan,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.chat_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.chat_empty_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(18.dp))
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            starterPrompts.forEachIndexed { index, prompt ->
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_starter_prompt_$index"),
                    onClick = { onPromptClick(prompt) },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessage,
    assistantName: String,
    isCopied: Boolean,
    isSpeaking: Boolean,
    showRegenerate: Boolean,
    onCopy: () -> Unit,
    onReplayAudio: () -> Unit,
    onRegenerate: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val isUser = message.role == ChatMessage.ROLE_USER
    val formattedTime = remember(message.createdAt) {
        formatMessageTimestamp(message.createdAt)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        val bubbleShape = RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomStart = if (isUser) 20.dp else 6.dp,
            bottomEnd = if (isUser) 6.dp else 20.dp
        )

        Column(
            modifier = Modifier
                .widthIn(max = 330.dp)
                .clip(bubbleShape)
                .background(
                    if (isUser) {
                        Brush.linearGradient(
                            listOf(
                                novaColors.neonCyan.copy(alpha = 0.22f),
                                novaColors.electricPurple.copy(alpha = 0.28f)
                            )
                        )
                    } else {
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                                MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                    }
                )
                .border(
                    width = 1.dp,
                    color = if (isUser) novaColors.neonCyan.copy(alpha = 0.45f) else novaColors.glassBorderSubtle,
                    shape = bubbleShape
                )
                .padding(horizontal = 15.dp, vertical = 11.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isUser) {
                        if (message.inputSource == ChatMessage.INPUT_VOICE) "YOU · VOICE" else "YOU"
                    } else {
                        assistantName.ifBlank { "NOVA AI" }.uppercase()
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) novaColors.neonCyan else novaColors.electricLavender
                )
                if (formattedTime.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (isUser) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            } else {
                NovaMarkdownText(
                    markdown = message.content,
                    textColor = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onCopy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("chat_copy_button_${message.id}")
                    ) {
                        Icon(
                            imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.chat_copy_response),
                            tint = if (isCopied) novaColors.statusOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(
                                if (isCopied) R.string.chat_copied_response else R.string.chat_copy_response
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isCopied) novaColors.statusOnline else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    TextButton(
                        onClick = onReplayAudio,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("chat_replay_button_${message.id}")
                    ) {
                        Icon(
                            imageVector = if (isSpeaking) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                            contentDescription = if (isSpeaking) "Stop audio playback" else "Replay message audio",
                            tint = if (isSpeaking) MaterialTheme.colorScheme.error else novaColors.electricLavender,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isSpeaking) "Stop" else "Listen",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSpeaking) MaterialTheme.colorScheme.error else novaColors.electricLavender
                        )
                    }

                    if (showRegenerate) {
                        TextButton(
                            onClick = onRegenerate,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.testTag("chat_regenerate_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.chat_regenerate_response),
                                tint = novaColors.neonCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.chat_regenerate_response),
                                style = MaterialTheme.typography.labelSmall,
                                color = novaColors.neonCyan
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    assistantName: String,
    partialText: String,
    onStop: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val bubbleShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 6.dp,
        bottomEnd = 20.dp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 330.dp)
                .clip(bubbleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                            novaColors.electricPurple.copy(alpha = 0.14f)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    color = novaColors.neonCyan.copy(alpha = 0.55f),
                    shape = bubbleShape
                )
                .padding(horizontal = 15.dp, vertical = 11.dp)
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
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = novaColors.neonCyan,
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "${assistantName.ifBlank { "NOVA AI" }.uppercase()} · STREAMING",
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.neonCyan
                    )
                }

                TextButton(
                    onClick = onStop,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.testTag("chat_inline_stop_button")
                ) {
                    Text(
                        text = stringResource(R.string.chat_stop_generation),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (partialText.isBlank()) {
                Text(
                    text = "Synthesizing response…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                NovaMarkdownText(
                    markdown = "$partialText▌",
                    textColor = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

private fun formatMessageTimestamp(timestamp: Timestamp?): String {
    val date = timestamp?.toDate() ?: return ""
    return SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
}
