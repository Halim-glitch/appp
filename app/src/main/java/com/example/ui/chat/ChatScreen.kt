package com.example.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.state.UiState
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.theme.NovaThemeDefaults
import kotlinx.coroutines.delay

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    initialSessionId: String? = null,
    onInitialSessionConsumed: () -> Unit = {},
    onOpenSubscriptions: () -> Unit = {},
    onOpenVoice: (() -> Unit)? = null,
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
    var showSessionsSheet by remember { mutableStateOf(false) }
    var sessionToRename by remember { mutableStateOf<ChatSession?>(null) }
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

    val targetRename = sessionToRename
    if (targetRename != null) {
        AlertDialog(
            onDismissRequest = { sessionToRename = null },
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
                        viewModel.renameSession(targetRename.id, renameDraft)
                        sessionToRename = null
                    },
                    enabled = renameDraft.trim().isNotEmpty(),
                    modifier = Modifier.testTag("chat_rename_confirm")
                ) {
                    Text(stringResource(R.string.profile_save), color = novaColors.neonCyan)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionToRename = null }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            }
        )
    }

    if (showSessionsSheet) {
        NovaSessionsBottomSheet(
            sessions = sessions,
            selectedSessionId = selectedSessionId,
            searchQuery = searchQuery,
            onSearchQueryChange = { viewModel.updateSearchQuery(it) },
            onSelectSession = { viewModel.selectSession(it) },
            onNewSession = { viewModel.createNewSession() },
            onRenameSession = { session ->
                renameDraft = session.title
                sessionToRename = session
            },
            onTogglePinSession = { viewModel.togglePin(it) },
            onDeleteSession = { viewModel.deleteSession(it.id) },
            onDismiss = { showSessionsSheet = false }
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
                .widthIn(max = 760.dp)
                .windowInsetsPadding(bottomClearanceInsets)
        ) {
            NovaChatHeader(
                brandName = activeBrandName,
                activeSession = activeSession,
                sessions = sessions,
                selectedSessionId = selectedSessionId,
                searchQuery = searchQuery,
                showSearchBar = showSearchBar,
                isGenerating = isGenerating,
                isSpeakerMuted = isSpeakerMuted,
                subtitleMeta = "${preferences.responseStyle} · ${preferences.preferredLanguage}",
                onToggleSearch = {
                    showSearchBar = !showSearchBar
                    if (!showSearchBar) viewModel.updateSearchQuery("")
                },
                onSearchQueryChange = { viewModel.updateSearchQuery(it) },
                onNewSession = { viewModel.createNewSession() },
                onSelectSession = { viewModel.selectSession(it) },
                onRenameSession = { session ->
                    renameDraft = session.title
                    sessionToRename = session
                },
                onTogglePinSession = { viewModel.togglePin(it) },
                onDeleteSession = { viewModel.deleteSession(it.id) },
                onToggleSpeakerMute = { viewModel.toggleSpeakerMute() },
                onOpenSessionsSheet = { showSessionsSheet = true }
            )

            if (upgradePromptReason != null) {
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 8.dp)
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
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    onRetry = if (lastFailedPrompt != null) {
                        { viewModel.retryLastError() }
                    } else {
                        { viewModel.clearError() }
                    }
                )
            }

            // Conversation Workspace
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when {
                    sessionsState is UiState.Loading -> {
                        NovaLoadingState(
                            message = "Loading conversations…",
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
                            message = "Loading messages…",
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

                    messages.isEmpty() && !isGenerating -> {
                        NovaChatEmptyState(
                            brandName = activeBrandName,
                            responseStyle = preferences.responseStyle,
                            preferredLanguage = preferences.preferredLanguage,
                            onPromptClick = { prompt -> viewModel.sendMessage(prompt) },
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    else -> {
                        val lastAssistantIndex = remember(messages) {
                            messages.indexOfLast { it.role == ChatMessage.ROLE_ASSISTANT }
                        }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 18.dp,
                                end = 18.dp,
                                top = 14.dp,
                                bottom = 8.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom)
                        ) {
                            itemsIndexed(messages, key = { _, msg -> msg.id }) { index, message ->
                                NovaMessageBubble(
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
                                    NovaStreamingAssistantBubble(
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

            // Floating Glass Composer anchored tightly above keyboard / bottom bar
            NovaChatComposer(
                value = composerText,
                assistantCallsign = activeCallsign,
                isGenerating = isGenerating,
                onValueChange = { viewModel.updateComposerText(it) },
                onSend = { viewModel.sendMessage() },
                onStop = { viewModel.stopGeneration(savePartial = true) },
                onOpenVoice = onOpenVoice
            )
        }
    }
}
