package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ChatSession
import com.example.ui.theme.NovaThemeDefaults

@Composable
fun NovaChatHeader(
    brandName: String,
    activeSession: ChatSession?,
    sessions: List<ChatSession>,
    selectedSessionId: String?,
    searchQuery: String,
    showSearchBar: Boolean,
    isGenerating: Boolean,
    isSpeakerMuted: Boolean,
    subtitleMeta: String,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onNewSession: () -> Unit,
    onSelectSession: (String) -> Unit,
    onRenameSession: (ChatSession) -> Unit,
    onTogglePinSession: (ChatSession) -> Unit,
    onDeleteSession: (ChatSession) -> Unit,
    onToggleSpeakerMute: () -> Unit,
    onOpenSessionsSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    var showOverflowMenu by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Nova Workspace Identity + Current Session Selector
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenSessionsSheet)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier.size(36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        novaColors.neonCyan.copy(alpha = 0.22f),
                                        novaColors.electricPurple.copy(alpha = 0.26f)
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = novaColors.neonCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    // Subtle live status dot
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(colorScheme.background)
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(
                                if (isGenerating) novaColors.electricLavender else novaColors.statusOnline
                            )
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = brandName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Surface(
                            shape = CircleShape,
                            color = (if (isGenerating) novaColors.electricPurple else novaColors.statusOnline)
                                .copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = stringResource(
                                    if (isGenerating) R.string.chat_status_responding else R.string.chat_status_online
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isGenerating) novaColors.electricLavender else novaColors.statusOnline,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (activeSession?.pinned == true) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = novaColors.neonCyan.copy(alpha = 0.85f),
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        Text(
                            text = activeSession?.title?.ifBlank {
                                stringResource(R.string.chat_new_session)
                            } ?: subtitleMeta,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.chat_all_sessions),
                            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            // Right: Restrained 3-action cluster (Search, New Session, Overflow Menu)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = onToggleSearch,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_search_toggle_button")
                ) {
                    Icon(
                        imageVector = if (showSearchBar) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.chat_search_placeholder),
                        tint = if (showSearchBar) novaColors.neonCyan else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(21.dp)
                    )
                }

                Surface(
                    onClick = onNewSession,
                    shape = CircleShape,
                    color = novaColors.neonCyan.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.36f)),
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("chat_new_session_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.chat_new_session),
                            tint = novaColors.neonCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Box {
                    IconButton(
                        onClick = { showOverflowMenu = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("chat_session_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.chat_more_actions_cd),
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        containerColor = colorScheme.surfaceContainerHigh
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_all_sessions)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Forum,
                                    contentDescription = null,
                                    tint = novaColors.neonCyan
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onOpenSessionsSheet()
                            }
                        )

                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (isSpeakerMuted) {
                                            R.string.chat_unmute_audio_action
                                        } else {
                                            R.string.chat_mute_audio_action
                                        }
                                    )
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isSpeakerMuted) {
                                        Icons.AutoMirrored.Rounded.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Rounded.VolumeUp
                                    },
                                    contentDescription = null,
                                    tint = if (isSpeakerMuted) colorScheme.error else novaColors.neonCyan
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onToggleSpeakerMute()
                            },
                            modifier = Modifier.testTag("chat_speaker_toggle_button")
                        )

                        if (activeSession != null) {
                            HorizontalDivider(color = novaColors.glassBorderSubtle)
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_rename_session_cd)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = null,
                                        tint = colorScheme.onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onRenameSession(activeSession)
                                },
                                modifier = Modifier.testTag("chat_rename_session_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (activeSession.pinned) {
                                                R.string.chat_unpin_action
                                            } else {
                                                R.string.chat_pin_action
                                            }
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.PushPin,
                                        contentDescription = null,
                                        tint = if (activeSession.pinned) novaColors.neonCyan else colorScheme.onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onTogglePinSession(activeSession)
                                },
                                modifier = Modifier.testTag("chat_pin_session_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.chat_delete_session_cd),
                                        color = colorScheme.error
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = colorScheme.error
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onDeleteSession(activeSession)
                                },
                                modifier = Modifier.testTag("chat_delete_session_button")
                            )
                        }
                    }
                }
            }
        }

        // Expandable Conversation Search Input
        AnimatedVisibility(
            visible = showSearchBar,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text(
                        text = stringResource(R.string.chat_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(19.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colorScheme.surfaceContainer,
                    unfocusedContainerColor = colorScheme.surfaceContainerLow,
                    focusedBorderColor = novaColors.neonCyan.copy(alpha = 0.72f),
                    unfocusedBorderColor = novaColors.glassBorderSubtle,
                    cursorColor = novaColors.neonCyan
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp)
                    .testTag("chat_search_input")
            )
        }

        // Subtle Quick-Switch Session Strip (only when searching or multiple sessions exist)
        if (sessions.size > 1 || (showSearchBar && sessions.isNotEmpty())) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    val selected = session.id == selectedSessionId
                    Surface(
                        onClick = { onSelectSession(session.id) },
                        shape = CircleShape,
                        color = if (selected) {
                            novaColors.neonCyan.copy(alpha = 0.14f)
                        } else {
                            colorScheme.surfaceContainer.copy(alpha = 0.62f)
                        },
                        border = BorderStroke(
                            width = 0.85.dp,
                            color = if (selected) {
                                novaColors.neonCyan.copy(alpha = 0.45f)
                            } else {
                                novaColors.glassBorderSubtle
                            }
                        ),
                        modifier = Modifier.testTag("chat_session_chip_${session.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (session.pinned) {
                                Icon(
                                    imageVector = Icons.Rounded.PushPin,
                                    contentDescription = null,
                                    tint = novaColors.neonCyan,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            Text(
                                text = session.title.ifBlank { stringResource(R.string.chat_new_session) },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (selected) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 156.dp)
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.6.dp,
            color = novaColors.glassBorderSubtle.copy(alpha = 0.55f)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovaSessionsBottomSheet(
    sessions: List<ChatSession>,
    selectedSessionId: String?,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectSession: (String) -> Unit,
    onNewSession: () -> Unit,
    onRenameSession: (ChatSession) -> Unit,
    onTogglePinSession: (ChatSession) -> Unit,
    onDeleteSession: (ChatSession) -> Unit,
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
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.chat_all_sessions),
                    style = MaterialTheme.typography.titleLarge,
                    color = colorScheme.onSurface
                )
                Surface(
                    onClick = {
                        onNewSession()
                        onDismiss()
                    },
                    shape = CircleShape,
                    color = novaColors.neonCyan.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.42f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = novaColors.neonCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.chat_new_session),
                            style = MaterialTheme.typography.labelLarge,
                            color = novaColors.neonCyan
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text(stringResource(R.string.chat_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = novaColors.neonCyan,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colorScheme.surfaceContainer,
                    unfocusedContainerColor = colorScheme.surfaceContainer,
                    focusedBorderColor = novaColors.neonCyan.copy(alpha = 0.72f),
                    unfocusedBorderColor = novaColors.glassBorderSubtle
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (sessions.isEmpty()) {
                Text(
                    text = stringResource(R.string.chat_sessions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(sessions, key = { "sheet_${it.id}" }) { session ->
                        val isSelected = session.id == selectedSessionId
                        Surface(
                            onClick = {
                                onSelectSession(session.id)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = if (isSelected) {
                                novaColors.neonCyan.copy(alpha = 0.12f)
                            } else {
                                colorScheme.surfaceContainer.copy(alpha = 0.72f)
                            },
                            border = BorderStroke(
                                width = 0.85.dp,
                                color = if (isSelected) {
                                    novaColors.neonCyan.copy(alpha = 0.42f)
                                } else {
                                    novaColors.glassBorderSubtle
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (session.pinned) {
                                            Icon(
                                                imageVector = Icons.Rounded.PushPin,
                                                contentDescription = null,
                                                tint = novaColors.neonCyan,
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                        Text(
                                            text = session.title.ifBlank { stringResource(R.string.chat_new_session) },
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            color = colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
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
                                IconButton(
                                    onClick = { onTogglePinSession(session) },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PushPin,
                                        contentDescription = stringResource(R.string.chat_pin_session_cd),
                                        tint = if (session.pinned) novaColors.neonCyan else colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        onDismiss()
                                        onRenameSession(session)
                                    },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = stringResource(R.string.chat_rename_session_cd),
                                        tint = colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteSession(session) },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.chat_delete_session_cd),
                                        tint = colorScheme.error.copy(alpha = 0.85f),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
