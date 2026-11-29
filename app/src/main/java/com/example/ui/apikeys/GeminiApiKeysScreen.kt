package com.example.ui.apikeys

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.services.ai.ManagedUserGeminiKey
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.theme.NovaThemeDefaults
import kotlinx.coroutines.delay

@Composable
fun GeminiApiKeysScreen(
    viewModel: GeminiApiKeysViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val keys by viewModel.keys.collectAsStateWithLifecycle()
    val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
    val isTestingAll by viewModel.isTestingAll.collectAsStateWithLifecycle()
    val testingKeyIds by viewModel.testingKeyIds.collectAsStateWithLifecycle()
    val revealedKeyId by viewModel.revealedKeyId.collectAsStateWithLifecycle()
    val revealedPlaintext by viewModel.revealedKeyPlaintext.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val novaColors = NovaThemeDefaults.colors

    var pendingDeleteKey by remember { mutableStateOf<ManagedUserGeminiKey?>(null) }
    var showCustomModelDialog by remember { mutableStateOf(false) }
    var customModelDraft by remember(dashboard.selectedDirectModel) {
        mutableStateOf(dashboard.selectedDirectModel)
    }

    // Live ticker only while at least one key is actively cooling down
    var currentNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val hasActiveCooldown = keys.any { it.isInCooldown(currentNowMs) }
    LaunchedEffect(hasActiveCooldown) {
        while (hasActiveCooldown) {
            delay(1_000L)
            currentNowMs = System.currentTimeMillis()
            if (keys.any { it.retryEligibleAtMs != null && it.retryEligibleAtMs <= currentNowMs }) {
                viewModel.refreshKeyStatuses()
            }
        }
    }

    // Never keep decrypted key plaintext in UI state after leaving this screen
    DisposableEffect(Unit) {
        onDispose {
            viewModel.hideRevealedKey()
        }
    }

    // Delete Confirmation Dialog
    val deleteTarget = pendingDeleteKey
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteKey = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = stringResource(R.string.api_keys_delete_dialog_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = "Remove \"${deleteTarget.label}\" (${deleteTarget.maskedKey})? " +
                        stringResource(R.string.api_keys_delete_dialog_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteKey(deleteTarget.id)
                        pendingDeleteKey = null
                    },
                    modifier = Modifier.testTag("api_key_delete_confirm_button")
                ) {
                    Text(
                        text = stringResource(R.string.api_keys_delete_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteKey = null }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            }
        )
    }

    // Custom Model Dialog
    if (showCustomModelDialog) {
        AlertDialog(
            onDismissRequest = { showCustomModelDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = "Custom Gemini Model ID",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter any valid Generative Language API model ID (for example: gemini-2.5-flash, gemini-2.5-pro, gemini-2.0-flash).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = customModelDraft,
                        onValueChange = { if (it.length <= 64) customModelDraft = it },
                        singleLine = true,
                        label = { Text("Model ID") },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = novaColors.neonCyan,
                            unfocusedBorderColor = novaColors.glassBorderSubtle
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("api_keys_custom_model_input")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setSelectedDirectModel(customModelDraft)
                        showCustomModelDialog = false
                    },
                    modifier = Modifier.testTag("api_keys_custom_model_apply")
                ) {
                    Text("Apply", color = novaColors.neonCyan)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomModelDialog = false }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top Bar Header
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = {
                            viewModel.hideRevealedKey()
                            onNavigateBack()
                        },
                        modifier = Modifier.testTag("api_keys_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Navigate back to Settings",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.api_keys_screen_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.ai_provider_breadcrumb),
                            style = MaterialTheme.typography.labelSmall,
                            color = novaColors.neonCyan
                        )
                    }
                    IconButton(
                        onClick = {
                            currentNowMs = System.currentTimeMillis()
                            viewModel.refreshKeyStatuses()
                        },
                        modifier = Modifier.testTag("api_keys_header_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh key status",
                            tint = novaColors.neonCyan
                        )
                    }
                }
            }

            if (errorMessage != null) {
                item(key = "error_banner") {
                    NovaErrorBanner(
                        message = errorMessage!!,
                        onRetry = { viewModel.clearNotices() }
                    )
                }
            }

            if (feedbackMessage != null) {
                item(key = "feedback_banner") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = novaColors.statusOnline.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, novaColors.statusOnline.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = novaColors.statusOnline,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = feedbackMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Premium API Testing Dashboard
            item(key = "dashboard") {
                ApiTestingDashboardCard(
                    dashboard = dashboard,
                    isTestingAll = isTestingAll,
                    onTestAllKeys = { viewModel.testAllKeys() },
                    onRefreshStatus = {
                        currentNowMs = System.currentTimeMillis()
                        viewModel.refreshKeyStatuses()
                    },
                    onToggleUseUserKeys = { viewModel.setUseUserKeysWhenAvailable(it) },
                    onSelectModel = { viewModel.setSelectedDirectModel(it) },
                    onOpenCustomModelDialog = {
                        customModelDraft = dashboard.selectedDirectModel
                        showCustomModelDialog = true
                    }
                )
            }

            // Add New API Key Section
            item(key = "add_key_form") {
                AddGeminiApiKeyCard(
                    onSaveKey = { label, rawKey, preferred, autoTest, onReset ->
                        viewModel.addApiKey(
                            label = label,
                            rawApiKey = rawKey,
                            setAsPreferred = preferred,
                            runImmediateTest = autoTest,
                            onSaved = onReset
                        )
                    }
                )
            }

            // Saved Keys Section Header
            item(key = "saved_keys_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Saved Gemini API Keys (${keys.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Auto-failover enabled",
                        style = MaterialTheme.typography.labelSmall,
                        color = novaColors.electricLavender
                    )
                }
            }

            if (keys.isEmpty()) {
                item(key = "empty_keys_card") {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(34.dp)
                            )
                            Text(
                                text = "No Gemini API keys added yet",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Add one or more Gemini API keys above to run real API connectivity tests and enable automatic quota failover during chat and voice conversations.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(keys, key = { it.id }) { keyItem ->
                    ManagedGeminiKeyCard(
                        item = keyItem,
                        isActiveKey = dashboard.currentActiveKeyId == keyItem.id,
                        isTesting = keyItem.id in testingKeyIds,
                        isRevealed = revealedKeyId == keyItem.id,
                        revealedPlaintext = if (revealedKeyId == keyItem.id) revealedPlaintext else null,
                        nowMs = currentNowMs,
                        onToggleReveal = { viewModel.toggleRevealKey(keyItem.id) },
                        onToggleEnabled = { enabled -> viewModel.toggleKeyEnabled(keyItem.id, enabled) },
                        onTestKey = { viewModel.testKey(keyItem.id) },
                        onSetPreferred = { viewModel.setPreferredKey(keyItem.id) },
                        onRequestDelete = { pendingDeleteKey = keyItem }
                    )
                }
            }

            // Security Architecture Notice Card
            item(key = "security_notice") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = novaColors.statusOnline,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Local Security Safeguards",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "• Keys are encrypted on-device with Android Keystore AES-256-GCM.\n" +
                            "• Encrypted storage is excluded from Android cloud backup & device transfer.\n" +
                            "• Keys are sent only in HTTPS x-goog-api-key headers — never logged, never stored in Firebase Firestore, and redacted from error messages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
