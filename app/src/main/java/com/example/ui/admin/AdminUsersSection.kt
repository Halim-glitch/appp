package com.example.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.services.rtdb.AccountStatus
import com.example.services.rtdb.NovaAppConfig
import com.example.services.rtdb.NovaPlanId
import com.example.services.rtdb.NovaSubscriptionPlan
import com.example.services.rtdb.NovaUserRecord
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminUsersManagementSection(
    users: List<NovaUserRecord>,
    totalUserCount: Int,
    searchQuery: String,
    plans: Map<String, NovaSubscriptionPlan>,
    isMutating: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSetStatus: (String, AccountStatus, String) -> Unit,
    onChangePlan: (String, NovaPlanId) -> Unit,
    onUpdateLimits: (String, Int, Int) -> Unit,
    onExtendExpiry: (String, Long, Int) -> Unit,
    onResetUsage: (String) -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val now = remember(users) { System.currentTimeMillis() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Registered Users (Realtime Database)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Showing ${users.size} of $totalUserCount live users under /nova/users. Changes sync instantly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search by email, UID, or name…") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = novaColors.neonCyan
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear user search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = novaColors.neonCyan,
                    unfocusedBorderColor = novaColors.glassBorderSubtle
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_user_search_input")
            )
        }

        if (users.isEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (totalUserCount == 0) {
                        "No registered users found in /nova/users yet. Users appear automatically after signing in with Firebase Authentication."
                    } else {
                        "No users match \"$searchQuery\"."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            users.forEach { user ->
                AdminUserRecordCard(
                    user = user,
                    planDef = plans[user.subscriptionPlan],
                    nowMillis = now,
                    isMutating = isMutating,
                    onSetStatus = onSetStatus,
                    onChangePlan = onChangePlan,
                    onUpdateLimits = onUpdateLimits,
                    onExtendExpiry = onExtendExpiry,
                    onResetUsage = onResetUsage
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminUserRecordCard(
    user: NovaUserRecord,
    planDef: NovaSubscriptionPlan?,
    nowMillis: Long,
    isMutating: Boolean,
    onSetStatus: (String, AccountStatus, String) -> Unit,
    onChangePlan: (String, NovaPlanId) -> Unit,
    onUpdateLimits: (String, Int, Int) -> Unit,
    onExtendExpiry: (String, Long, Int) -> Unit,
    onResetUsage: (String) -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val effectiveStatus = user.effectiveAccountStatusAt(nowMillis)
    val statusColor = when (effectiveStatus) {
        AccountStatus.ACTIVE -> novaColors.statusOnline
        AccountStatus.DISABLED -> novaColors.statusWarning
        AccountStatus.BLOCKED -> MaterialTheme.colorScheme.error
        AccountStatus.EXPIRED -> novaColors.electricLavender
    }

    val effDailyLimit = user.effectiveDailyLimit(planDef)
    val effMonthlyLimit = user.effectiveMonthlyLimit(planDef)
    val effDailyUsed = user.effectiveDailyUsageAt(nowMillis)
    val effMonthlyUsed = user.effectiveMonthlyUsageAt(nowMillis)

    var dailyLimitDraft by remember(user.uid, effDailyLimit) { mutableStateOf(effDailyLimit.toString()) }
    var monthlyLimitDraft by remember(user.uid, effMonthlyLimit) { mutableStateOf(effMonthlyLimit.toString()) }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_user_card_${user.uid}"),
        highlighted = effectiveStatus == AccountStatus.BLOCKED || effectiveStatus == AccountStatus.DISABLED
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = user.email.ifBlank { user.displayName.ifBlank { "Unnamed User" } },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "UID: ${user.uid}",
                    style = MaterialTheme.typography.labelSmall,
                    color = novaColors.neonCyan
                )
            }
            NovaStatusPill(label = effectiveStatus.displayLabel.uppercase(), dotColor = statusColor)
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Registered: ${formatAdminDate(user.registeredAt)} · Plan: ${user.planEnum.displayName} · Expiry: ${
                if (user.subscriptionExpiryAt > 0L) formatAdminDate(user.subscriptionExpiryAt) else "No expiry"
            }",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Daily: $effDailyUsed/$effDailyLimit · Monthly: $effMonthlyUsed/$effMonthlyLimit · Total: ${user.totalRequestCount} (OK: ${user.successfulRequests} / Err: ${user.failedRequests})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Account status controls: Enable / Disable / Block / Unblock
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (effectiveStatus != AccountStatus.ACTIVE) {
                Button(
                    onClick = { onSetStatus(user.uid, AccountStatus.ACTIVE, "") },
                    enabled = !isMutating,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = novaColors.statusOnline.copy(alpha = 0.2f),
                        contentColor = novaColors.statusOnline
                    ),
                    modifier = Modifier.testTag("admin_enable_user_${user.uid}")
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (effectiveStatus == AccountStatus.BLOCKED) "Unblock" else "Enable")
                }
            }
            if (effectiveStatus != AccountStatus.DISABLED) {
                OutlinedButton(
                    onClick = {
                        onSetStatus(user.uid, AccountStatus.DISABLED, "Disabled by administrator.")
                    },
                    enabled = !isMutating,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, novaColors.statusWarning.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = novaColors.statusWarning),
                    modifier = Modifier.testTag("admin_disable_user_${user.uid}")
                ) {
                    Icon(Icons.Rounded.PersonOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Disable")
                }
            }
            if (effectiveStatus != AccountStatus.BLOCKED) {
                OutlinedButton(
                    onClick = {
                        onSetStatus(user.uid, AccountStatus.BLOCKED, "Account blocked by administrator.")
                    },
                    enabled = !isMutating,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("admin_block_user_${user.uid}")
                ) {
                    Icon(Icons.Rounded.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Block")
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Subscription Plan Assignment (Free / Basic / Pro / Premium)
        Text(
            text = "Assign Subscription Plan",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            NovaPlanId.entries.forEach { planId ->
                val selected = user.planEnum == planId
                FilterChip(
                    selected = selected,
                    enabled = !isMutating,
                    onClick = { onChangePlan(user.uid, planId) },
                    label = { Text(planId.displayName, style = MaterialTheme.typography.labelSmall) },
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = novaColors.neonCyan.copy(alpha = 0.22f),
                        selectedLabelColor = novaColors.neonCyan
                    ),
                    modifier = Modifier.testTag("admin_user_plan_${user.uid}_${planId.wireValue}")
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Custom Daily & Monthly Limit Override
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = dailyLimitDraft,
                onValueChange = { if (it.length <= 6) dailyLimitDraft = it.filter(Char::isDigit) },
                label = { Text("Daily Limit") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = monthlyLimitDraft,
                onValueChange = { if (it.length <= 7) monthlyLimitDraft = it.filter(Char::isDigit) },
                label = { Text("Monthly Limit") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val d = dailyLimitDraft.toIntOrNull() ?: effDailyLimit
                    val m = monthlyLimitDraft.toIntOrNull() ?: effMonthlyLimit
                    onUpdateLimits(user.uid, d, m.coerceAtLeast(d))
                },
                enabled = !isMutating,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = novaColors.neonCyan.copy(alpha = 0.2f),
                    contentColor = novaColors.neonCyan
                ),
                modifier = Modifier.testTag("admin_save_user_limits_${user.uid}")
            ) {
                Text("Save")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Extend Expiry & Reset Usage
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = { onExtendExpiry(user.uid, user.subscriptionExpiryAt, 30) },
                enabled = !isMutating,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("+30d Expiry")
            }
            OutlinedButton(
                onClick = { onExtendExpiry(user.uid, user.subscriptionExpiryAt, 90) },
                enabled = !isMutating,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("+90d Expiry")
            }
            OutlinedButton(
                onClick = { onResetUsage(user.uid) },
                enabled = !isMutating,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("admin_reset_usage_${user.uid}")
            ) {
                Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset Usage")
            }
        }
    }
}

@Composable
fun AdminRtdbGovernanceSection(
    appConfig: NovaAppConfig,
    plans: Map<String, NovaSubscriptionPlan>,
    isMutating: Boolean,
    onSetMaintenanceMode: (Boolean, String) -> Unit,
    onSavePlan: (NovaSubscriptionPlan) -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    var maintenanceMessageDraft by remember(appConfig.maintenanceMessage) {
        mutableStateOf(appConfig.maintenanceMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = appConfig.maintenanceMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Global Maintenance Mode (RTDB)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Immediately pauses AI access for non-admin users in real time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = appConfig.maintenanceMode,
                    enabled = !isMutating,
                    onCheckedChange = { enabled ->
                        onSetMaintenanceMode(enabled, maintenanceMessageDraft)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onError,
                        checkedTrackColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.testTag("admin_maintenance_switch")
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = maintenanceMessageDraft,
                onValueChange = { if (it.length <= 240) maintenanceMessageDraft = it },
                label = { Text("Maintenance Banner Message") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "RTDB Subscription Plans (/nova/plans)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Configure Free, Basic, Pro, and Premium limits, pricing, and enabled status in real time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            NovaPlanId.entries.forEach { planId ->
                val plan = plans[planId.wireValue] ?: return@forEach
                var dailyDraft by remember(plan.dailyRequestLimit) { mutableStateOf(plan.dailyRequestLimit.toString()) }
                var monthlyDraft by remember(plan.monthlyRequestLimit) { mutableStateOf(plan.monthlyRequestLimit.toString()) }
                var priceDraft by remember(plan.price) { mutableStateOf(plan.price.toString()) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${plan.name} (${plan.billingPeriod})",
                            style = MaterialTheme.typography.titleSmall,
                            color = novaColors.neonCyan
                        )
                        Switch(
                            checked = plan.enabled,
                            enabled = !isMutating,
                            onCheckedChange = { enabled -> onSavePlan(plan.copy(enabled = enabled)) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                checkedTrackColor = novaColors.neonCyan
                            ),
                            modifier = Modifier.testTag("admin_rtdb_plan_toggle_${plan.planId}")
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = priceDraft,
                            onValueChange = { if (it.length <= 8) priceDraft = it },
                            label = { Text("Price (${plan.currency})") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = dailyDraft,
                            onValueChange = { if (it.length <= 6) dailyDraft = it.filter(Char::isDigit) },
                            label = { Text("Daily Cap") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = monthlyDraft,
                            onValueChange = { if (it.length <= 7) monthlyDraft = it.filter(Char::isDigit) },
                            label = { Text("Monthly Cap") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = {
                            val d = dailyDraft.toIntOrNull() ?: plan.dailyRequestLimit
                            val m = (monthlyDraft.toIntOrNull() ?: plan.monthlyRequestLimit).coerceAtLeast(d)
                            val p = priceDraft.toDoubleOrNull() ?: plan.price
                            onSavePlan(
                                plan.copy(
                                    price = p,
                                    dailyRequestLimit = d,
                                    monthlyRequestLimit = m
                                )
                            )
                        },
                        enabled = !isMutating,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = novaColors.neonCyan.copy(alpha = 0.2f),
                            contentColor = novaColors.neonCyan
                        ),
                        modifier = Modifier.testTag("admin_rtdb_plan_save_${plan.planId}")
                    ) {
                        Text("Save ${plan.name} Plan")
                    }
                }
            }
        }
    }
}

private fun formatAdminDate(epochMillis: Long): String {
    if (epochMillis <= 0L) return "Pending"
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    return fmt.format(Date(epochMillis))
}
