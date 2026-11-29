package com.example.ui.tools

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.services.device.CapabilitySupportLevel
import com.example.services.device.DeviceCapabilityItem
import com.example.services.device.ManagedPermissionInfo
import com.example.services.device.PermissionAccessStatus
import com.example.services.device.PermissionManager
import com.example.ui.components.GlassCard
import com.example.ui.theme.NovaThemeDefaults

fun LazyListScope.permissionDashboardItems(
    permissions: List<ManagedPermissionInfo>,
    capabilities: List<DeviceCapabilityItem>,
    onRequestRuntimePermission: (String) -> Unit,
    onOpenSettingsTarget: (String, String) -> Unit
) {
    item(key = "permissions_intro") {
        val novaColors = NovaThemeDefaults.colors
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            highlighted = true
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = novaColors.neonCyan,
                    modifier = Modifier.size(24.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.permissions_dashboard_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.permissions_dashboard_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    items(permissions, key = { it.id }) { info ->
        PermissionAuditCard(
            info = info,
            onRequestRuntime = { onRequestRuntimePermission(info.id) },
            onOpenSettings = { target ->
                onOpenSettingsTarget(target, "Open ${info.title} settings")
            }
        )
    }

    // Android API Transparency Matrix (Direct vs Settings vs Permission vs Restricted)
    item(key = "android_capabilities_matrix") {
        val novaColors = NovaThemeDefaults.colors
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Android Capability Transparency",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Nova respects Android security boundaries and never pretends restricted toggles succeeded.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                capabilities.forEach { item ->
                    val (label, color) = when (item.supportLevel) {
                        CapabilitySupportLevel.DIRECT_API -> "DIRECT API" to novaColors.statusOnline
                        CapabilitySupportLevel.SETTINGS_REDIRECT -> "SETTINGS" to novaColors.neonCyan
                        CapabilitySupportLevel.PERMISSION_REQUIRED -> "PERMISSION" to novaColors.statusWarning
                        CapabilitySupportLevel.ANDROID_RESTRICTED -> "RESTRICTED" to MaterialTheme.colorScheme.error
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, color.copy(alpha = 0.28f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = color.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = color,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = item.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionAuditCard(
    info: ManagedPermissionInfo,
    onRequestRuntime: () -> Unit,
    onOpenSettings: (String) -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val icon: ImageVector = when (info.id) {
        PermissionManager.KEY_MICROPHONE -> Icons.Rounded.Mic
        PermissionManager.KEY_NOTIFICATIONS -> Icons.Rounded.Notifications
        PermissionManager.KEY_WRITE_SETTINGS -> Icons.Rounded.Brightness6
        PermissionManager.KEY_USAGE_ACCESS -> Icons.Rounded.DataUsage
        PermissionManager.KEY_ACCESSIBILITY -> Icons.Rounded.AccessibilityNew
        PermissionManager.KEY_SCREEN_VISION -> Icons.Rounded.ScreenshotMonitor
        PermissionManager.KEY_OVERLAY -> Icons.Rounded.Layers
        PermissionManager.KEY_CONTACTS -> Icons.Rounded.Contacts
        PermissionManager.KEY_MEDIA_IMAGES -> Icons.Rounded.PhotoLibrary
        PermissionManager.KEY_DEVICE_ADMIN -> Icons.Rounded.AdminPanelSettings
        PermissionManager.KEY_BATTERY_OPTIMIZATION -> Icons.Rounded.BatteryChargingFull
        PermissionManager.KEY_CALL_PHONE -> Icons.Rounded.Phone
        else -> Icons.Rounded.Shield
    }

    val (statusLabel, statusColor) = when (info.status) {
        PermissionAccessStatus.GRANTED -> "GRANTED" to novaColors.statusOnline
        PermissionAccessStatus.NOT_GRANTED -> "REQUIRED" to novaColors.statusWarning
        PermissionAccessStatus.DENIED_USE_SETTINGS -> "DECLINED · USE SETTINGS" to MaterialTheme.colorScheme.error
        PermissionAccessStatus.OPTIONAL_NOT_ENABLED -> "OPTIONAL · OFF" to MaterialTheme.colorScheme.onSurfaceVariant
        PermissionAccessStatus.NOT_USED_BY_DESIGN -> "NOT USED · PLAY COMPLIANT" to novaColors.neonCyan
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("permission_card_${info.id}"),
        contentPadding = PaddingValues(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = info.title,
                tint = statusColor,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Surface(
                    shape = CircleShape,
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = info.purpose,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = info.instructions,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (info.canRequestRuntime || info.settingsTarget != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (info.canRequestRuntime) {
                    val isStopVision = info.id == PermissionManager.KEY_SCREEN_VISION &&
                        info.status == PermissionAccessStatus.GRANTED
                    Button(
                        onClick = onRequestRuntime,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isStopVision) MaterialTheme.colorScheme.error.copy(alpha = 0.20f) else novaColors.neonCyan,
                            contentColor = if (isStopVision) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("permission_grant_${info.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            when {
                                isStopVision -> "Stop Vision"
                                info.id == PermissionManager.KEY_SCREEN_VISION -> "Enable Screen Vision"
                                else -> "Grant Access"
                            }
                        )
                    }
                }

                if (info.settingsTarget != null) {
                    OutlinedButton(
                        onClick = { onOpenSettings(info.settingsTarget) },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("permission_settings_${info.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = novaColors.neonCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (info.status == PermissionAccessStatus.GRANTED) "Manage" else "Open Settings",
                            color = novaColors.neonCyan
                        )
                    }
                }
            }
        }
    }
}
