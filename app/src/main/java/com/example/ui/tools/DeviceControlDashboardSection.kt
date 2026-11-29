package com.example.ui.tools

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.services.device.DeviceActionRecord
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.DeviceStatusSnapshot
import com.example.services.device.StructuredDeviceCommand
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaOrb
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Locale

private data class QuickDeviceAction(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val command: StructuredDeviceCommand
)

private val quickDeviceActions = listOf(
    QuickDeviceAction(
        id = "wifi",
        label = "Wi-Fi",
        icon = Icons.Rounded.Wifi,
        command = StructuredDeviceCommand("Open Wi-Fi settings", DeviceActionType.OPEN_SETTINGS, "wifi")
    ),
    QuickDeviceAction(
        id = "bluetooth",
        label = "Bluetooth",
        icon = Icons.Rounded.Bluetooth,
        command = StructuredDeviceCommand("Open Bluetooth settings", DeviceActionType.OPEN_SETTINGS, "bluetooth")
    ),
    QuickDeviceAction(
        id = "brightness_70",
        label = "Bright 70%",
        icon = Icons.Rounded.Brightness6,
        command = StructuredDeviceCommand(
            rawCommand = "Set brightness to 70%",
            action = DeviceActionType.SET_BRIGHTNESS,
            target = "brightness",
            value = 70,
            requiresConfirmation = false
        )
    ),
    QuickDeviceAction(
        id = "vol_up",
        label = "Vol +",
        icon = Icons.AutoMirrored.Rounded.VolumeUp,
        command = StructuredDeviceCommand("Increase media volume", DeviceActionType.ADJUST_VOLUME, "up")
    ),
    QuickDeviceAction(
        id = "vol_down",
        label = "Vol -",
        icon = Icons.AutoMirrored.Rounded.VolumeDown,
        command = StructuredDeviceCommand("Decrease media volume", DeviceActionType.ADJUST_VOLUME, "down")
    ),
    QuickDeviceAction(
        id = "camera",
        label = "Camera",
        icon = Icons.Rounded.CameraAlt,
        command = StructuredDeviceCommand("Open camera", DeviceActionType.OPEN_CAMERA, "camera")
    ),
    QuickDeviceAction(
        id = "battery",
        label = "Battery",
        icon = Icons.Rounded.BatteryStd,
        command = StructuredDeviceCommand("Check battery level", DeviceActionType.GET_BATTERY_STATUS, "battery")
    ),
    QuickDeviceAction(
        id = "storage",
        label = "Storage",
        icon = Icons.Rounded.Storage,
        command = StructuredDeviceCommand("Check available storage", DeviceActionType.GET_STORAGE_INFO, "storage")
    )
)

fun LazyListScope.deviceControlDashboardItems(
    orbState: OrbState,
    snapshot: DeviceStatusSnapshot,
    commandInput: String,
    lastResultMessage: String?,
    errorMessage: String?,
    pendingConfirmation: DeviceExecutionResult.NeedsConfirmation?,
    settingsPrompt: SettingsActionPrompt?,
    historyState: UiState<List<DeviceActionRecord>>,
    isClearingHistory: Boolean,
    onCommandInputChange: (String) -> Unit,
    onSubmitCommand: () -> Unit,
    onRunQuickCommand: (StructuredDeviceCommand) -> Unit,
    onConfirmAction: () -> Unit,
    onCancelAction: () -> Unit,
    onOpenSettingsTarget: (String, String) -> Unit,
    onOpenVoice: () -> Unit,
    onRefreshTelemetry: () -> Unit,
    onDismissError: () -> Unit,
    onRequestClearHistory: () -> Unit
) {
    // 1. Live Reactive Orb + Voice/Text Device Command Console
    item(key = "device_command_hub") {
        val novaColors = NovaThemeDefaults.colors
        val orbLabel = when (orbState) {
            OrbState.IDLE -> stringResource(R.string.orb_status_idle)
            OrbState.LISTENING -> stringResource(R.string.orb_status_listening)
            OrbState.THINKING -> stringResource(R.string.orb_status_thinking)
            OrbState.SPEAKING -> stringResource(R.string.orb_status_speaking)
            OrbState.EXECUTING -> stringResource(R.string.orb_status_executing)
            OrbState.CONFIRMING -> stringResource(R.string.orb_status_confirming)
            OrbState.ERROR -> stringResource(R.string.orb_status_error)
        }
        val orbDot = when (orbState) {
            OrbState.EXECUTING -> novaColors.statusOnline
            OrbState.CONFIRMING -> novaColors.statusWarning
            OrbState.ERROR -> MaterialTheme.colorScheme.error
            OrbState.THINKING -> novaColors.electricPurple
            else -> novaColors.neonCyan
        }

        GlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("device_control_command_hub"),
            highlighted = true
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                NovaOrb(
                    orbState = orbState,
                    size = 86.dp,
                    onClick = onOpenVoice
                )
                Column(modifier = Modifier.weight(1f)) {
                    NovaStatusPill(label = orbLabel, dotColor = orbDot)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = snapshot.deviceModel,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${snapshot.androidVersion} · ${snapshot.formattedTime}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRefreshTelemetry,
                    modifier = Modifier.testTag("device_refresh_telemetry_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh telemetry",
                        tint = novaColors.neonCyan
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = commandInput,
                    onValueChange = onCommandInputChange,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.device_command_placeholder),
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = novaColors.neonCyan,
                        unfocusedBorderColor = novaColors.glassBorderSubtle
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("device_command_input")
                )
                IconButton(
                    onClick = onSubmitCommand,
                    enabled = commandInput.isNotBlank(),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("device_command_send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Run device command",
                        tint = if (commandInput.isNotBlank()) novaColors.neonCyan else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    onClick = onOpenVoice,
                    shape = CircleShape,
                    color = novaColors.electricPurple.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, novaColors.electricPurple.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("device_open_voice_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Speak voice command",
                            tint = novaColors.electricLavender
                        )
                    }
                }
            }

            if (lastResultMessage != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = novaColors.statusOnline.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, novaColors.statusOnline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = lastResultMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }

    // 2. Action Confirmation Banner (for sensitive actions like brightness/dialer/messaging/mute)
    if (pendingConfirmation != null) {
        item(key = "device_pending_confirmation") {
            val novaColors = NovaThemeDefaults.colors
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("device_confirmation_card"),
                highlighted = true
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = novaColors.statusWarning
                    )
                    Text(
                        text = stringResource(R.string.device_confirm_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = novaColors.statusWarning
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = pendingConfirmation.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onCancelAction,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("device_confirm_cancel")
                    ) {
                        Text(stringResource(R.string.chat_cancel))
                    }
                    Button(
                        onClick = onConfirmAction,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = novaColors.neonCyan,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("device_confirm_run")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.device_confirm_execute))
                    }
                }
            }
        }
    }

    if (errorMessage != null) {
        item(key = "device_error_banner") {
            NovaErrorBanner(message = errorMessage, onRetry = onDismissError)
        }
    }

    if (settingsPrompt != null) {
        item(key = "device_settings_prompt") {
            val novaColors = NovaThemeDefaults.colors
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = settingsPrompt.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = { onOpenSettingsTarget(settingsPrompt.target, settingsPrompt.label) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = novaColors.neonCyan.copy(alpha = 0.22f),
                        contentColor = novaColors.neonCyan
                    ),
                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_open_fallback_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(settingsPrompt.label)
                }
            }
        }
    }

    // 3. Live Device Telemetry Status Cards (Battery, Volume, Brightness, Storage)
    item(key = "device_telemetry_grid") {
        val novaColors = NovaThemeDefaults.colors
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DeviceStatusTile(
                    icon = if (snapshot.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                    title = "Battery",
                    value = snapshot.batteryPercent?.let { "$it%" } ?: "N/A",
                    subtitle = if (snapshot.isCharging) "Charging · ${snapshot.chargingSource}" else "On Battery",
                    accent = novaColors.statusOnline,
                    modifier = Modifier.weight(1f)
                )
                DeviceStatusTile(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    title = "Media Volume",
                    value = "${snapshot.mediaVolumePercent}%",
                    subtitle = "Step ${snapshot.mediaVolumeStep}/${snapshot.mediaVolumeMax}",
                    accent = novaColors.neonCyan,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DeviceStatusTile(
                    icon = Icons.Rounded.Brightness6,
                    title = "Brightness",
                    value = snapshot.brightnessPercent?.let { "$it%" } ?: "System",
                    subtitle = if (snapshot.canWriteSystemSettings) "Write allowed" else "Permission needed",
                    accent = novaColors.electricLavender,
                    modifier = Modifier.weight(1f)
                )
                DeviceStatusTile(
                    icon = Icons.Rounded.Storage,
                    title = "Free Storage",
                    value = snapshot.availableStorageGb?.let { "${it} GB" } ?: "N/A",
                    subtitle = snapshot.totalStorageGb?.let { "of ${it} GB total" } ?: "Internal",
                    accent = novaColors.statusWarning,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    // 4. Quick Actions Strip
    item(key = "device_quick_actions") {
        val novaColors = NovaThemeDefaults.colors
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.device_quick_actions),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(quickDeviceActions, key = { it.id }) { action ->
                    FilterChip(
                        selected = false,
                        onClick = { onRunQuickCommand(action.command) },
                        leadingIcon = {
                            Icon(
                                imageVector = action.icon,
                                contentDescription = null,
                                tint = novaColors.neonCyan,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        shape = CircleShape,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            labelColor = MaterialTheme.colorScheme.onSurface
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = false,
                            borderColor = novaColors.neonCyan.copy(alpha = 0.32f)
                        ),
                        modifier = Modifier.testTag("device_quick_${action.id}")
                    )
                }
            }
        }
    }

    // 5. Recent Device Action History (Firestore synced)
    item(key = "device_history_header") {
        val novaColors = NovaThemeDefaults.colors
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.device_recent_actions),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            TextButton(
                onClick = onRequestClearHistory,
                enabled = !isClearingHistory,
                modifier = Modifier.testTag("device_clear_history_button")
            ) {
                if (isClearingHistory) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = novaColors.statusWarning,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = null,
                        tint = novaColors.statusWarning,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Clear",
                    style = MaterialTheme.typography.labelMedium,
                    color = novaColors.statusWarning
                )
            }
        }
    }

    when (historyState) {
        is UiState.Loading -> {
            item(key = "device_history_loading") {
                NovaLoadingState(message = "Syncing device action history…")
            }
        }

        is UiState.Error -> {
            item(key = "device_history_error") {
                NovaErrorBanner(message = historyState.message)
            }
        }

        is UiState.Success -> {
            val records = historyState.data
            if (records.isEmpty()) {
                item(key = "device_history_empty") {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = NovaThemeDefaults.colors.neonCyan
                            )
                            Text(
                                text = "No device actions logged yet. Run a quick action or voice command above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(records, key = { it.id }) { record ->
                    DeviceActionHistoryRow(record = record)
                }
            }
        }
    }
}

@Composable
private fun DeviceStatusTile(
    icon: ImageVector,
    title: String,
    value: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier,
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DeviceActionHistoryRow(record: DeviceActionRecord) {
    val novaColors = NovaThemeDefaults.colors
    val badgeColor = when (record.resultStatus) {
        DeviceActionRecord.STATUS_SUCCESS -> novaColors.statusOnline
        DeviceActionRecord.STATUS_NEEDS_CONFIRMATION,
        DeviceActionRecord.STATUS_PERMISSION_REQUIRED -> novaColors.statusWarning
        DeviceActionRecord.STATUS_CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.error
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("device_history_row_${record.id}"),
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = record.parsedIntent,
                style = MaterialTheme.typography.labelSmall,
                color = novaColors.neonCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = CircleShape,
                color = badgeColor.copy(alpha = 0.16f)
            ) {
                Text(
                    text = record.resultStatus.replace('_', ' ').uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = record.command,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = record.resultSummary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val ts = formatActionTimestamp(record.createdAt)
        if (ts.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = ts,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
    }
}

private fun formatActionTimestamp(ts: Timestamp?): String {
    val date = ts?.toDate() ?: return ""
    return SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(date)
}
