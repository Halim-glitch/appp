package com.example.ui.apikeys

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.services.ai.DirectGeminiModels
import com.example.services.ai.GeminiKeyHealthStatus
import com.example.services.ai.GeminiKeysDashboardSummary
import com.example.services.ai.ManagedUserGeminiKey
import com.example.services.ai.QuotaHealthState
import com.example.ui.components.GlassCard
import com.example.ui.components.NeonActionButton
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ApiTestingDashboardCard(
    dashboard: GeminiKeysDashboardSummary,
    isTestingAll: Boolean,
    onTestAllKeys: () -> Unit,
    onRefreshStatus: () -> Unit,
    onToggleUseUserKeys: (Boolean) -> Unit,
    onSelectModel: (String) -> Unit,
    onOpenCustomModelDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors

    // Strict honesty: never show "API CONNECTED" unless a real test/request verified at least one key
    val (badgeLabel, badgeColor) = when {
        isTestingAll -> "TESTING API…" to novaColors.neonCyan
        dashboard.hasVerifiedConnection -> "API CONNECTED" to novaColors.statusOnline
        dashboard.totalKeys == 0 -> "NO KEYS ADDED" to MaterialTheme.colorScheme.onSurfaceVariant
        dashboard.quotaExceededKeys > 0 && dashboard.workingKeys == 0 ->
            "QUOTA LIMITED" to novaColors.statusWarning
        dashboard.failedKeys > 0 && dashboard.workingKeys == 0 ->
            "VERIFICATION FAILED" to MaterialTheme.colorScheme.error
        else -> "UNVERIFIED" to novaColors.statusWarning
    }

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("api_keys_dashboard_card"),
        highlighted = dashboard.hasVerifiedConnection
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.api_keys_dashboard_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Real HTTPS verification & automatic failover pool",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            NovaStatusPill(label = badgeLabel, dotColor = badgeColor)
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 4 KPI Metric Tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DashboardMetricTile(
                label = "Total",
                value = dashboard.totalKeys.toString(),
                accent = novaColors.neonCyan,
                modifier = Modifier.weight(1f)
            )
            DashboardMetricTile(
                label = "Working",
                value = dashboard.workingKeys.toString(),
                accent = novaColors.statusOnline,
                modifier = Modifier.weight(1f)
            )
            DashboardMetricTile(
                label = "Failed",
                value = dashboard.failedKeys.toString(),
                accent = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
            DashboardMetricTile(
                label = "Quota",
                value = dashboard.quotaExceededKeys.toString(),
                accent = novaColors.statusWarning,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Active Key, Last Result, and Latency Readout
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f),
            border = BorderStroke(1.dp, novaColors.glassBorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TelemetryKeyValueRow(
                    label = "Current Active Key",
                    value = if (dashboard.currentActiveKeyLabel != null) {
                        "${dashboard.currentActiveKeyLabel} (${dashboard.currentActiveKeyMasked.orEmpty()})"
                    } else {
                        "None verified yet"
                    },
                    valueColor = if (dashboard.hasVerifiedConnection) {
                        novaColors.statusOnline
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                TelemetryKeyValueRow(
                    label = "Gemini Latency",
                    value = dashboard.lastLatencyMs?.let { "$it ms" } ?: "Not measured",
                    valueColor = novaColors.neonCyan
                )
                TelemetryKeyValueRow(
                    label = "Last Test Result",
                    value = dashboard.lastTestResultSummary ?: "Run \"Test API Key\" to verify",
                    valueColor = statusColorFor(dashboard.lastTestStatus, novaColors)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Routing Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Use My Gemini API Keys for Chat & Voice",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (dashboard.useUserKeysWhenAvailable && dashboard.enabledKeys > 0) {
                        "Active: direct Gemini API with automatic key failover"
                    } else {
                        "Fallback: built-in Firebase AI Logic active"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = dashboard.useUserKeysWhenAvailable,
                onCheckedChange = onToggleUseUserKeys,
                modifier = Modifier.testTag("api_keys_use_direct_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = novaColors.neonCyan,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Direct API Model Selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Test & Direct API Model",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = dashboard.selectedDirectModel,
                style = MaterialTheme.typography.labelMedium,
                color = novaColors.neonCyan
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(DirectGeminiModels.RECOMMENDED_MODELS) { modelId ->
                val selected = dashboard.selectedDirectModel == modelId
                FilterChip(
                    selected = selected,
                    onClick = { onSelectModel(modelId) },
                    label = { Text(modelId, style = MaterialTheme.typography.labelMedium) },
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = novaColors.neonCyan.copy(alpha = 0.22f),
                        selectedLabelColor = novaColors.neonCyan,
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = novaColors.glassBorderSubtle,
                        selectedBorderColor = novaColors.neonCyan
                    ),
                    modifier = Modifier.testTag("api_keys_model_$modelId")
                )
            }
            item(key = "custom_model_chip") {
                val isCustom = dashboard.selectedDirectModel !in DirectGeminiModels.RECOMMENDED_MODELS
                FilterChip(
                    selected = isCustom,
                    onClick = onOpenCustomModelDialog,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text("Custom…", style = MaterialTheme.typography.labelMedium) },
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = novaColors.electricPurple.copy(alpha = 0.24f),
                        selectedLabelColor = novaColors.electricLavender,
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.testTag("api_keys_custom_model_chip")
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Primary Dashboard Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NeonActionButton(
                text = stringResource(R.string.api_keys_test_all),
                onClick = onTestAllKeys,
                icon = Icons.Rounded.Bolt,
                enabled = dashboard.enabledKeys > 0,
                loading = isTestingAll,
                modifier = Modifier
                    .weight(1.35f)
                    .testTag("api_keys_test_all_button")
            )
            OutlinedButton(
                onClick = onRefreshStatus,
                enabled = !isTestingAll,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = novaColors.neonCyan),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .testTag("api_keys_refresh_status_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.api_keys_refresh_status),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun AddGeminiApiKeyCard(
    onSaveKey: (label: String, rawKey: String, preferred: Boolean, autoTest: Boolean, onReset: () -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    var labelInput by remember { mutableStateOf("") }
    var rawKeyInput by remember { mutableStateOf("") }
    var showInputKey by remember { mutableStateOf(false) }
    var setPreferred by remember { mutableStateOf(false) }

    val resetFields: () -> Unit = {
        labelInput = ""
        rawKeyInput = ""
        showInputKey = false
        setPreferred = false
    }

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("api_keys_add_card")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = novaColors.neonCyan,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.api_keys_add_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Encrypted on-device via Android Keystore (AES-256-GCM). Never uploaded to Firebase.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedTextField(
            value = labelInput,
            onValueChange = { if (it.length <= 60) labelInput = it },
            label = { Text(stringResource(R.string.api_keys_label_hint)) },
            placeholder = { Text("e.g. Primary Key, Backup Key 2") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = novaColors.neonCyan,
                unfocusedBorderColor = novaColors.glassBorderSubtle,
                focusedLabelColor = novaColors.neonCyan
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("api_keys_label_input")
        )

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = rawKeyInput,
            onValueChange = { if (it.length <= 200) rawKeyInput = it },
            label = { Text(stringResource(R.string.api_keys_input_hint)) },
            placeholder = { Text("Paste your Gemini API key") },
            singleLine = true,
            visualTransformation = if (showInputKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password
            ),
            trailingIcon = {
                IconButton(
                    onClick = { showInputKey = !showInputKey },
                    modifier = Modifier.testTag("api_keys_input_toggle_visibility")
                ) {
                    Icon(
                        imageVector = if (showInputKey) {
                            Icons.Rounded.VisibilityOff
                        } else {
                            Icons.Rounded.Visibility
                        },
                        contentDescription = if (showInputKey) "Hide API key" else "Show API key",
                        tint = novaColors.neonCyan
                    )
                }
            },
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = novaColors.electricPurple,
                unfocusedBorderColor = novaColors.glassBorderSubtle,
                focusedLabelColor = novaColors.electricLavender
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("api_keys_secret_input")
        )

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Checkbox(
                checked = setPreferred,
                onCheckedChange = { setPreferred = it },
                colors = CheckboxDefaults.colors(
                    checkedColor = novaColors.neonCyan,
                    checkmarkColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.testTag("api_keys_preferred_checkbox")
            )
            Text(
                text = "Set as preferred primary key",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        val canSave = labelInput.trim().isNotEmpty() && rawKeyInput.trim().length >= 16
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { onSaveKey(labelInput, rawKeyInput, setPreferred, false, resetFields) },
                enabled = canSave,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, novaColors.glassBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("api_keys_save_only_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.api_keys_save_only))
            }

            Button(
                onClick = { onSaveKey(labelInput, rawKeyInput, setPreferred, true, resetFields) },
                enabled = canSave,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = novaColors.neonCyan,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier
                    .weight(1.15f)
                    .height(48.dp)
                    .testTag("api_keys_save_and_test_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.api_keys_save_and_test))
            }
        }
    }
}

@Composable
internal fun ManagedGeminiKeyCard(
    item: ManagedUserGeminiKey,
    isActiveKey: Boolean,
    isTesting: Boolean,
    isRevealed: Boolean,
    revealedPlaintext: String?,
    nowMs: Long,
    onToggleReveal: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onTestKey: () -> Unit,
    onSetPreferred: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val statusColor = statusColorFor(item.status, novaColors)
    val inCooldown = item.isInCooldown(nowMs)
    val remainingSec = item.remainingCooldownSeconds(nowMs)

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("api_key_card_${item.id}"),
        highlighted = isActiveKey || item.isPreferred
    ) {
        // Header row: Label, Preferred/Active badges, Enable Switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(statusColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(20.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.isPreferred) {
                        SmallBadge(text = "PREFERRED", color = novaColors.neonCyan)
                    }
                    if (isActiveKey && item.status == GeminiKeyHealthStatus.WORKING) {
                        SmallBadge(text = "ACTIVE", color = novaColors.statusOnline)
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                NovaStatusPill(
                    label = item.status.displayLabel.uppercase(),
                    dotColor = statusColor
                )
            }

            Switch(
                checked = item.enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("api_key_enable_switch_${item.id}"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = novaColors.neonCyan,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Masked / Revealed Key Box
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, novaColors.glassBorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (isRevealed && !revealedPlaintext.isNullOrBlank()) {
                        revealedPlaintext
                    } else {
                        item.maskedKey
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onToggleReveal,
                    modifier = Modifier.testTag("api_key_reveal_button_${item.id}")
                ) {
                    Icon(
                        imageVector = if (isRevealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (isRevealed) "Hide saved API key" else "Show saved API key",
                        tint = novaColors.neonCyan
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Status Memory Details
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TelemetryKeyValueRow(
                label = "Last Successful Test",
                value = item.lastSuccessfulTestAtMs?.let { formatTimestamp(it) } ?: "Never verified",
                valueColor = if (item.lastSuccessfulTestAtMs != null) {
                    novaColors.statusOnline
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            TelemetryKeyValueRow(
                label = "Model & Latency",
                value = buildString {
                    append(item.lastModelUsed ?: "Not tested")
                    item.lastLatencyMs?.let { append(" · ${it} ms") }
                },
                valueColor = MaterialTheme.colorScheme.onSurface
            )
            TelemetryKeyValueRow(
                label = "Quota / Rate Limit",
                value = item.quotaStatus.displayLabel,
                valueColor = when (item.quotaStatus) {
                    QuotaHealthState.AVAILABLE -> novaColors.statusOnline
                    QuotaHealthState.RATE_LIMITED,
                    QuotaHealthState.QUOTA_EXHAUSTED -> novaColors.statusWarning
                    QuotaHealthState.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            // Cooldown & Retry Eligibility block
            if (item.cooldownStartTimeMs != null || item.retryEligibleAtMs != null) {
                item.cooldownStartTimeMs?.let { startMs ->
                    TelemetryKeyValueRow(
                        label = "Cooldown Started",
                        value = formatTimestamp(startMs),
                        valueColor = novaColors.statusWarning
                    )
                }
                val retryDetail = when {
                    inCooldown && item.providerRetryAfterSeconds != null && !item.isRetryResetEstimated ->
                        "In ${remainingSec}s (Provider retry-after: ${item.providerRetryAfterSeconds}s)"
                    inCooldown ->
                        "In ~${remainingSec}s · ${item.retryEligibleAtMs?.let { formatTimestamp(it) }.orEmpty()} (Estimated reset)"
                    else ->
                        "Retry eligible now"
                }
                TelemetryKeyValueRow(
                    label = "Retry Eligibility",
                    value = retryDetail,
                    valueColor = if (inCooldown) novaColors.statusWarning else novaColors.statusOnline
                )
            } else {
                TelemetryKeyValueRow(
                    label = "Retry Eligibility",
                    value = when {
                        !item.enabled -> "Disabled"
                        item.status == GeminiKeyHealthStatus.AUTH_ERROR -> "Blocked until re-tested (Auth error)"
                        else -> "Eligible"
                    },
                    valueColor = if (item.isRetryEligible(nowMs)) {
                        novaColors.statusOnline
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        if (!item.lastError.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Last error: ${item.lastError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Key Action Buttons Row: Test API Key | Set Preferred | Delete Key
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onTestKey,
                enabled = !isTesting,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = novaColors.neonCyan,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1.2f)
                    .height(48.dp)
                    .testTag("api_key_test_button_${item.id}")
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Testing…", style = MaterialTheme.typography.labelMedium)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test API Key", style = MaterialTheme.typography.labelMedium)
                }
            }

            OutlinedButton(
                onClick = onSetPreferred,
                enabled = !item.isPreferred,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (item.isPreferred) novaColors.neonCyan else novaColors.glassBorder
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = if (item.isPreferred) novaColors.neonCyan else MaterialTheme.colorScheme.onSurface
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("api_key_prefer_button_${item.id}")
            ) {
                Icon(
                    imageVector = if (item.isPreferred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (item.isPreferred) "Preferred" else "Set Preferred",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onRequestDelete,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("api_key_delete_button_${item.id}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete API Key",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun DashboardMetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                color = accent
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TelemetryKeyValueRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = valueColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmallBadge(text: String, color: Color) {
    Surface(
        shape = CircleShape,
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun statusColorFor(
    status: GeminiKeyHealthStatus?,
    novaColors: com.example.ui.theme.NovaExtendedColors
): Color = when (status) {
    GeminiKeyHealthStatus.WORKING -> novaColors.statusOnline
    GeminiKeyHealthStatus.TESTING -> novaColors.neonCyan
    GeminiKeyHealthStatus.QUOTA_EXCEEDED -> novaColors.statusWarning
    GeminiKeyHealthStatus.AUTH_ERROR,
    GeminiKeyHealthStatus.MODEL_UNAVAILABLE,
    GeminiKeyHealthStatus.NETWORK_ERROR,
    GeminiKeyHealthStatus.ERROR -> MaterialTheme.colorScheme.error
    GeminiKeyHealthStatus.DISABLED,
    GeminiKeyHealthStatus.UNTESTED,
    null -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun formatTimestamp(epochMs: Long): String {
    return try {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
    } catch (_: Exception) {
        epochMs.toString()
    }
}
