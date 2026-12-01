package com.example.ui.admin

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.state.UiState
import com.example.services.admin.AdminAnalyticsSnapshot
import com.example.services.admin.AdminRoleStatus
import com.example.services.subscription.PlanTier
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import java.util.Locale

private enum class AdminTab(val label: String) {
    USERS("Users"),
    ANALYTICS("Analytics & Revenue"),
    HEALTH("API & Health"),
    CONFIG("Plans & Flags")
}

@Composable
fun AdminDashboardScreen(
    viewModel: AdminViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val roleStatus by viewModel.roleStatus.collectAsStateWithLifecycle()
    val analyticsState by viewModel.analyticsState.collectAsStateWithLifecycle()
    val actionMessage by viewModel.actionMessage.collectAsStateWithLifecycle()
    val isMutating by viewModel.isMutating.collectAsStateWithLifecycle()
    val allUsers by viewModel.allUsers.collectAsStateWithLifecycle()
    val filteredUsers by viewModel.filteredUsers.collectAsStateWithLifecycle()
    val userSearchQuery by viewModel.userSearchQuery.collectAsStateWithLifecycle()
    val rtdbPlans by viewModel.rtdbPlans.collectAsStateWithLifecycle()
    val rtdbAppConfig by viewModel.rtdbAppConfig.collectAsStateWithLifecycle()

    val novaColors = NovaThemeDefaults.colors
    var activeTab by remember { mutableStateOf(AdminTab.USERS) }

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
            item(key = "admin_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("admin_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.admin_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.admin_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { viewModel.refreshAdminDashboard(forceTokenRefresh = true) },
                        modifier = Modifier.testTag("admin_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh Admin Dashboard",
                            tint = novaColors.neonCyan
                        )
                    }
                }
            }

            when (val role = roleStatus) {
                is AdminRoleStatus.Checking -> {
                    item(key = "admin_checking") {
                        NovaLoadingState(message = "Verifying Firebase role-based admin claims…")
                    }
                }

                is AdminRoleStatus.Unauthorized -> {
                    item(key = "admin_denied") {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("admin_access_denied_card")
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "Access denied",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(44.dp)
                                )
                                Text(
                                    text = stringResource(R.string.admin_denied_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = role.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Admin permissions are enforced via Firebase Auth Custom Claims and Firestore Security Rules. Ordinary users cannot self-elevate.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                is AdminRoleStatus.Authorized -> {
                    item(key = "admin_role_banner") {
                        GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AdminPanelSettings,
                                        contentDescription = null,
                                        tint = novaColors.neonCyan
                                    )
                                    Column {
                                        Text(
                                            text = role.email.ifBlank { "Verified Admin" },
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = role.authorizationSource,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = novaColors.statusOnline
                                        )
                                    }
                                }
                                NovaStatusPill(label = "ADMIN RBAC", dotColor = novaColors.statusOnline)
                            }
                        }
                    }

                    if (actionMessage != null) {
                        item(key = "admin_msg") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = novaColors.neonCyan.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = actionMessage!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = viewModel::clearMessage) {
                                        Text("OK", color = novaColors.neonCyan)
                                    }
                                }
                            }
                        }
                    }

                    item(key = "admin_tabs") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(AdminTab.entries) { tab ->
                                val selected = activeTab == tab
                                FilterChip(
                                    selected = selected,
                                    onClick = { activeTab = tab },
                                    label = { Text(tab.label, style = MaterialTheme.typography.labelLarge) },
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
                                    modifier = Modifier.testTag("admin_tab_${tab.name.lowercase()}")
                                )
                            }
                        }
                    }

                    if (activeTab == AdminTab.USERS) {
                        item(key = "admin_rtdb_users_section") {
                            AdminUsersManagementSection(
                                users = filteredUsers,
                                totalUserCount = allUsers.size,
                                searchQuery = userSearchQuery,
                                plans = rtdbPlans,
                                isMutating = isMutating,
                                onSearchQueryChange = viewModel::updateUserSearchQuery,
                                onSetStatus = viewModel::setUserStatus,
                                onChangePlan = viewModel::changeUserPlan,
                                onUpdateLimits = viewModel::updateUserLimits,
                                onExtendExpiry = viewModel::extendUserExpiry,
                                onResetUsage = viewModel::resetUserUsage
                            )
                        }
                    } else {
                        when (val state = analyticsState) {
                            is UiState.Loading -> {
                                item(key = "admin_loading") {
                                    NovaLoadingState(message = "Aggregating verified analytics…")
                                }
                            }

                            is UiState.Error -> {
                                item(key = "admin_error") {
                                    NovaErrorBanner(
                                        message = state.message,
                                        onRetry = { viewModel.refreshAdminDashboard(forceTokenRefresh = false) }
                                    )
                                }
                            }

                            is UiState.Success -> {
                                val snap = state.data
                                when (activeTab) {
                                    AdminTab.USERS -> Unit

                                    AdminTab.ANALYTICS -> {
                                        item(key = "admin_kpi_grid") {
                                            AdminAnalyticsSection(snap = snap)
                                        }
                                    }

                                    AdminTab.HEALTH -> {
                                        item(key = "admin_health_section") {
                                            AdminSystemHealthSection(snap = snap)
                                        }
                                    }

                                    AdminTab.CONFIG -> {
                                        item(key = "admin_rtdb_governance_section") {
                                            AdminRtdbGovernanceSection(
                                                appConfig = rtdbAppConfig,
                                                plans = rtdbPlans,
                                                isMutating = isMutating,
                                                onSetMaintenanceMode = viewModel::setMaintenanceMode,
                                                onSavePlan = viewModel::saveRtdbPlan
                                            )
                                        }
                                        item(key = "admin_config_section") {
                                            AdminConfigSection(
                                                snap = snap,
                                                isMutating = isMutating,
                                                onSeedDefaults = viewModel::seedDefaultCatalog,
                                                onToggleFlag = viewModel::toggleFeatureFlag,
                                                onSaveLimit = viewModel::updatePlanDailyLimit,
                                                onSavePrice = viewModel::updateProductDisplayPrice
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
    }
}

@Composable
private fun AdminAnalyticsSection(snap: AdminAnalyticsSnapshot) {
    val novaColors = NovaThemeDefaults.colors

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // KPI Row 1
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AdminKpiCard(
                label = "Registered Users",
                value = snap.totalUsers.toString(),
                accent = novaColors.neonCyan,
                modifier = Modifier.weight(1f)
            )
            AdminKpiCard(
                label = "Active Subscribers",
                value = snap.activeSubscribers.toString(),
                accent = novaColors.statusOnline,
                modifier = Modifier.weight(1f)
            )
        }

        // KPI Row 2 (Distribution)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AdminKpiCard(
                label = "Free",
                value = snap.freeUsers.toString(),
                accent = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            AdminKpiCard(
                label = "Pro",
                value = snap.proUsers.toString(),
                accent = novaColors.neonCyan,
                modifier = Modifier.weight(1f)
            )
            AdminKpiCard(
                label = "Ultra",
                value = snap.ultraUsers.toString(),
                accent = novaColors.electricLavender,
                modifier = Modifier.weight(1f)
            )
        }

        // Subscription Distribution Bars
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Subscription Tier Distribution",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(12.dp))
            val denom = snap.totalUsers.coerceAtLeast(1).toFloat()
            DistributionBar("Free Tier", snap.freeUsers, snap.freeUsers / denom, MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(8.dp))
            DistributionBar("Pro Tier", snap.proUsers, snap.proUsers / denom, novaColors.neonCyan)
            Spacer(modifier = Modifier.height(8.dp))
            DistributionBar("Ultra Tier", snap.ultraUsers, snap.ultraUsers / denom, novaColors.electricPurple)
        }

        // Verified Billing Revenue
        GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
            Text(
                text = "Verified Billing Revenue",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Calculated strictly from backend-verified Google Play purchase_records (${snap.verifiedPurchaseCount} verified orders).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            if (snap.verifiedRevenueByCurrency.isEmpty()) {
                Text(
                    text = "$0.00 USD (No verified Play Billing purchases recorded yet)",
                    style = MaterialTheme.typography.titleLarge,
                    color = novaColors.neonCyan
                )
            } else {
                snap.verifiedRevenueByCurrency.forEach { (currency, amount) ->
                    Text(
                        text = String.format(Locale.US, "%.2f %s", amount, currency),
                        style = MaterialTheme.typography.headlineSmall,
                        color = novaColors.statusOnline
                    )
                }
            }
        }

        // Usage Analytics
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "AI & Voice Usage Analytics",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AdminKpiCard(
                    label = "AI Messages",
                    value = snap.totalAiMessages.toString(),
                    accent = novaColors.neonCyan,
                    modifier = Modifier.weight(1f)
                )
                AdminKpiCard(
                    label = "Voice Requests",
                    value = snap.totalVoiceRequests.toString(),
                    accent = novaColors.electricLavender,
                    modifier = Modifier.weight(1f)
                )
            }
            if (snap.modelBreakdown.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                snap.modelBreakdown.forEach { (model, count) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(model, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        Text("$count calls", style = MaterialTheme.typography.labelMedium, color = novaColors.neonCyan)
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminSystemHealthSection(snap: AdminAnalyticsSnapshot) {
    val novaColors = NovaThemeDefaults.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Gemini API Pool Telemetry",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AdminKpiCard("API Calls", snap.geminiKeyPoolCalls.toString(), novaColors.neonCyan, Modifier.weight(1f))
                AdminKpiCard("API Errors", snap.geminiKeyPoolErrors.toString(), if (snap.geminiKeyPoolErrors > 0) MaterialTheme.colorScheme.error else novaColors.statusOnline, Modifier.weight(1f))
                AdminKpiCard("Active Slots", "${snap.activeKeySlots}/${snap.totalKeySlots}", novaColors.electricLavender, Modifier.weight(1f))
            }
        }

        snap.systemHealth.forEach { metric ->
            val tint = if (metric.healthy) novaColors.statusOnline else novaColors.statusWarning
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = metric.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    NovaStatusPill(label = metric.statusLabel, dotColor = tint)
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = metric.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AdminConfigSection(
    snap: AdminAnalyticsSnapshot,
    isMutating: Boolean,
    onSeedDefaults: () -> Unit,
    onToggleFlag: (com.example.services.subscription.FeatureFlagConfig, Boolean) -> Unit,
    onSaveLimit: (com.example.services.subscription.UsageLimitConfig, Int, Int, Int) -> Unit,
    onSavePrice: (com.example.services.subscription.SubscriptionProduct, String, Long) -> Unit
) {
    val novaColors = NovaThemeDefaults.colors

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        OutlinedButton(
            onClick = onSeedDefaults,
            enabled = !isMutating,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = novaColors.neonCyan),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("admin_seed_catalog_button")
        ) {
            Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Seed / Reset Default Plans & Quotas in Firestore")
        }

        // Feature Flags Management
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Feature Management Flags",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            snap.featureFlags.forEach { flag ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(flag.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "${flag.description} (Min: ${flag.minimumTier.uppercase()})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = flag.enabled,
                        enabled = !isMutating,
                        onCheckedChange = { onToggleFlag(flag, it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = novaColors.neonCyan
                        ),
                        modifier = Modifier.testTag("admin_flag_${flag.id}")
                    )
                }
            }
        }

        // Configurable Plan Quotas Editor
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Configurable Plan Usage Quotas",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            PlanTier.entries.forEach { tier ->
                val cfg = snap.usageLimits[tier] ?: return@forEach
                var dailyDraft by remember(cfg.dailyAiMessages) { mutableStateOf(cfg.dailyAiMessages.toString()) }
                var monthlyDraft by remember(cfg.monthlyAiMessages) { mutableStateOf(cfg.monthlyAiMessages.toString()) }
                var voiceDraft by remember(cfg.dailyVoiceRequests) { mutableStateOf(cfg.dailyVoiceRequests.toString()) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${tier.displayName} Plan Limits",
                        style = MaterialTheme.typography.titleSmall,
                        color = novaColors.neonCyan
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = dailyDraft,
                            onValueChange = { if (it.length <= 6) dailyDraft = it.filter(Char::isDigit) },
                            label = { Text("Daily AI") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = monthlyDraft,
                            onValueChange = { if (it.length <= 7) monthlyDraft = it.filter(Char::isDigit) },
                            label = { Text("Monthly AI") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = voiceDraft,
                            onValueChange = { if (it.length <= 5) voiceDraft = it.filter(Char::isDigit) },
                            label = { Text("Voice/Day") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = {
                            onSaveLimit(
                                cfg,
                                dailyDraft.toIntOrNull() ?: cfg.dailyAiMessages,
                                monthlyDraft.toIntOrNull() ?: cfg.monthlyAiMessages,
                                voiceDraft.toIntOrNull() ?: cfg.dailyVoiceRequests
                            )
                        },
                        enabled = !isMutating,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = novaColors.neonCyan.copy(alpha = 0.2f),
                            contentColor = novaColors.neonCyan
                        ),
                        modifier = Modifier.testTag("admin_save_limit_${tier.wireId}")
                    ) {
                        Text("Save ${tier.displayName} Limits")
                    }
                }
            }
        }

        // Configurable Catalog Prices
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Configurable Subscription Display Prices",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Fallback labels used before Google Play Console live localized prices load.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            snap.products.filter { it.tierEnum != PlanTier.FREE }.forEach { prod ->
                var labelDraft by remember(prod.fallbackPriceLabel) { mutableStateOf(prod.fallbackPriceLabel) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = labelDraft,
                        onValueChange = { if (it.length <= 40) labelDraft = it },
                        label = { Text("${prod.displayName} (${prod.playProductId})") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onSavePrice(prod, labelDraft, prod.priceAmountMicros) },
                        enabled = !isMutating && labelDraft.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = novaColors.electricPurple,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        ),
                        modifier = Modifier.testTag("admin_save_price_${prod.planTier}")
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminKpiCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.30f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                color = accent
            )
        }
    }
}

@Composable
private fun DistributionBar(
    label: String,
    count: Int,
    fraction: Float,
    color: Color
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "$count (${(fraction * 100).toInt()}%)",
                style = MaterialTheme.typography.labelMedium,
                color = color
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
        )
    }
}
