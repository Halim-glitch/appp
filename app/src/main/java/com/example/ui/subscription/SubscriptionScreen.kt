package com.example.ui.subscription

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.services.subscription.BillingConnectionState
import com.example.services.subscription.BillingPurchaseEvent
import com.example.services.subscription.PlanTier
import com.example.services.subscription.PlayProductOffer
import com.example.services.subscription.SubscriptionEntitlement
import com.example.services.subscription.SubscriptionProduct
import com.example.services.subscription.SubscriptionStatus
import com.example.services.subscription.UsageSummary
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SubscriptionScreen(
    viewModel: SubscriptionViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val products by viewModel.products.collectAsStateWithLifecycle()
    val entitlement by viewModel.entitlement.collectAsStateWithLifecycle()
    val usageSummary by viewModel.usageSummary.collectAsStateWithLifecycle()
    val billingConnection by viewModel.billingConnection.collectAsStateWithLifecycle()
    val playOffers by viewModel.playOffers.collectAsStateWithLifecycle()
    val purchaseEvent by viewModel.purchaseEvent.collectAsStateWithLifecycle()
    val pendingConfirmProduct by viewModel.selectedProductForConfirm.collectAsStateWithLifecycle()
    val statusNotice by viewModel.statusNotice.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val activity = context.findActivity()
    val novaColors = NovaThemeDefaults.colors

    val effectiveTier = usageSummary.effectiveTier
    val effectiveStatus = entitlement?.effectiveStatusAt(System.currentTimeMillis()) ?: SubscriptionStatus.FREE

    // Purchase Confirmation Dialog before launching Google Play Billing sheet
    pendingConfirmProduct?.let { prod ->
        val liveOffer = playOffers[prod.playProductId]
        val displayPrice = liveOffer?.formattedPrice ?: prod.fallbackPriceLabel
        AlertDialog(
            onDismissRequest = viewModel::dismissPurchaseConfirmation,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = "Confirm ${prod.displayName}",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Price: $displayPrice (${prod.billingPeriod})",
                        style = MaterialTheme.typography.titleSmall,
                        color = novaColors.neonCyan
                    )
                    Text(
                        text = "Billing is processed exclusively by Google Play. Your subscription activates automatically after secure backend receipt verification.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Cancel anytime in Google Play → Payments & subscriptions.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmAndLaunchPlayPurchase(activity) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = novaColors.neonCyan,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("sub_confirm_purchase_button")
                ) {
                    Text(stringResource(R.string.sub_continue_to_play))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPurchaseConfirmation) {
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
            // Top bar
            item(key = "sub_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("sub_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.sub_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.sub_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = viewModel::refreshEntitlements,
                        modifier = Modifier.testTag("sub_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh subscription",
                            tint = novaColors.neonCyan
                        )
                    }
                }
            }

            // Billing Purchase / Verification Feedback Banner
            when (val event = purchaseEvent) {
                is BillingPurchaseEvent.Idle -> Unit
                is BillingPurchaseEvent.Verifying -> {
                    item(key = "sub_verifying") {
                        GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = novaColors.neonCyan,
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = "Verifying purchase with backend (${event.productId})…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                is BillingPurchaseEvent.Verified -> {
                    item(key = "sub_verified") {
                        StatusAlertBanner(
                            message = event.message,
                            accent = novaColors.statusOnline,
                            onDismiss = viewModel::dismissPurchaseEvent
                        )
                    }
                }

                is BillingPurchaseEvent.Restored -> {
                    item(key = "sub_restored") {
                        StatusAlertBanner(
                            message = event.message,
                            accent = novaColors.neonCyan,
                            onDismiss = viewModel::dismissPurchaseEvent
                        )
                    }
                }

                is BillingPurchaseEvent.PendingBackendSetup -> {
                    item(key = "sub_pending_backend") {
                        StatusAlertBanner(
                            message = event.message,
                            accent = novaColors.statusWarning,
                            onDismiss = viewModel::dismissPurchaseEvent
                        )
                    }
                }

                is BillingPurchaseEvent.Cancelled -> {
                    item(key = "sub_cancelled") {
                        StatusAlertBanner(
                            message = event.message,
                            accent = MaterialTheme.colorScheme.onSurfaceVariant,
                            onDismiss = viewModel::dismissPurchaseEvent
                        )
                    }
                }

                is BillingPurchaseEvent.Failed -> {
                    item(key = "sub_failed") {
                        NovaErrorBanner(
                            message = event.message,
                            onRetry = viewModel::dismissPurchaseEvent
                        )
                    }
                }
            }

            if (statusNotice != null) {
                item(key = "sub_notice") {
                    StatusAlertBanner(
                        message = statusNotice!!,
                        accent = novaColors.neonCyan,
                        onDismiss = viewModel::dismissPurchaseEvent
                    )
                }
            }

            // Current Subscription Status Hero Card
            item(key = "sub_status_card") {
                CurrentSubscriptionCard(
                    effectiveTier = effectiveTier,
                    effectiveStatus = effectiveStatus,
                    isUnlimitedMode = usageSummary.isUnlimitedMode,
                    entitlement = entitlement,
                    billingConnection = billingConnection,
                    onRestorePurchases = viewModel::restorePurchases,
                    onManageInPlay = viewModel::openPlaySubscriptionManagement
                )
            }

            // Usage Dashboard Card
            item(key = "sub_usage_dashboard") {
                UsageDashboardCard(usage = usageSummary)
            }

            // Section Title
            item(key = "sub_plans_heading") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.sub_choose_plan),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    val playLabel = when (billingConnection) {
                        BillingConnectionState.CONNECTED -> "Google Play Connected"
                        BillingConnectionState.CONNECTING -> "Connecting Play…"
                        BillingConnectionState.UNAVAILABLE -> "Play Setup Pending"
                        BillingConnectionState.DISCONNECTED -> "Play Offline"
                    }
                    NovaStatusPill(
                        label = playLabel,
                        dotColor = if (billingConnection == BillingConnectionState.CONNECTED) {
                            novaColors.statusOnline
                        } else {
                            novaColors.statusWarning
                        }
                    )
                }
            }

            // Visually Distinctive 3D Pricing Cards
            items(products, key = { it.id.ifBlank { it.planTier } }) { product ->
                PlanPricingCard(
                    product = product,
                    liveOffer = playOffers[product.playProductId],
                    isCurrentPlan = product.tierEnum == effectiveTier,
                    onSelectPlan = { viewModel.requestPurchaseConfirmation(product) }
                )
            }

            // Plan Feature Comparison Matrix
            item(key = "sub_comparison_matrix") {
                PlanComparisonMatrixCard()
            }

            // Payment Security Disclosure Card
            item(key = "sub_security_footer") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = novaColors.statusOnline,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.sub_security_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.sub_security_body),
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
private fun CurrentSubscriptionCard(
    effectiveTier: PlanTier,
    effectiveStatus: SubscriptionStatus,
    isUnlimitedMode: Boolean,
    entitlement: SubscriptionEntitlement?,
    billingConnection: BillingConnectionState,
    onRestorePurchases: () -> Unit,
    onManageInPlay: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val statusColor = when {
        isUnlimitedMode -> novaColors.statusOnline
        effectiveStatus == SubscriptionStatus.ACTIVE -> novaColors.statusOnline
        effectiveStatus == SubscriptionStatus.CANCELLED || effectiveStatus == SubscriptionStatus.GRACE_PERIOD -> novaColors.statusWarning
        effectiveStatus == SubscriptionStatus.EXPIRED || effectiveStatus == SubscriptionStatus.ON_HOLD -> MaterialTheme.colorScheme.error
        else -> novaColors.neonCyan
    }

    val expiryText = entitlement?.expiresAt?.toDate()?.let { date ->
        SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(date)
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sub_current_status_card"),
        highlighted = true
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = novaColors.neonCyan.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.4f)),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.WorkspacePremium,
                            contentDescription = null,
                            tint = novaColors.neonCyan
                        )
                    }
                }
                Column {
                    Text(
                        text = if (isUnlimitedMode) {
                            "Nova Pro / Ultra (Unlimited)"
                        } else {
                            "Nova ${effectiveTier.displayName} Plan"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when {
                            isUnlimitedMode -> "Full Pro/Ultra access unlocked · Commercial billing preserved"
                            entitlement?.verifiedByBackend == true -> "Backend-verified Google Play entitlement"
                            else -> "Standard free entitlement"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            NovaStatusPill(
                label = if (isUnlimitedMode) "UNLIMITED" else effectiveStatus.label,
                dotColor = statusColor
            )
        }

        if (expiryText != null && effectiveTier != PlanTier.FREE) {
            Spacer(modifier = Modifier.height(12.dp))
            val renewalLine = when {
                effectiveStatus == SubscriptionStatus.CANCELLED ->
                    "Cancelled · Access remains active until $expiryText"
                effectiveStatus == SubscriptionStatus.EXPIRED ->
                    "Expired on $expiryText · Account downgraded to Free"
                entitlement?.autoRenewing == true ->
                    "Auto-renews on $expiryText via Google Play"
                else ->
                    "Valid through $expiryText"
            }
            Text(
                text = renewalLine,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor
            )
        }

        if (billingConnection != BillingConnectionState.CONNECTED) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Note: Publish SKU products in Google Play Console & deploy verifyPlayPurchase to complete live Play Store transactions.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onRestorePurchases,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.5f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = novaColors.neonCyan),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("sub_restore_purchases_button")
            ) {
                Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.sub_restore))
            }
            OutlinedButton(
                onClick = onManageInPlay,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, novaColors.electricPurple.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = novaColors.electricLavender),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("sub_manage_play_button")
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.sub_manage_play))
            }
        }
    }
}

@Composable
private fun UsageDashboardCard(usage: UsageSummary) {
    val novaColors = NovaThemeDefaults.colors

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sub_usage_dashboard_card")
    ) {
        Text(
            text = stringResource(R.string.sub_usage_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (usage.isUnlimitedMode) {
                "All message, voice, memory, and advanced Gemini model quotas are bypassed in Pro / Ultra Unlimited mode."
            } else {
                "Tracked per UTC day and billing month for your ${usage.effectiveTier.displayName} tier."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(14.dp))

        if (usage.isUnlimitedMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NovaStatusPill(label = "AI CHAT: UNLIMITED", dotColor = novaColors.neonCyan)
                NovaStatusPill(label = "VOICE: UNLIMITED", dotColor = novaColors.statusOnline)
            }
        } else {
            QuotaBarRow(
                label = "Daily AI Messages",
                used = usage.dailyAiUsed,
                limit = usage.dailyAiLimit,
                remaining = usage.dailyAiRemaining,
                accent = novaColors.neonCyan
            )
            Spacer(modifier = Modifier.height(12.dp))
            QuotaBarRow(
                label = "Monthly AI Messages",
                used = usage.monthlyAiUsed,
                limit = usage.monthlyAiLimit,
                remaining = usage.monthlyAiRemaining,
                accent = novaColors.electricPurple
            )
            Spacer(modifier = Modifier.height(12.dp))
            QuotaBarRow(
                label = "Daily Voice Requests",
                used = usage.dailyVoiceUsed,
                limit = usage.dailyVoiceLimit,
                remaining = usage.dailyVoiceRemaining,
                accent = novaColors.statusOnline
            )
        }
    }
}

@Composable
private fun QuotaBarRow(
    label: String,
    used: Int,
    limit: Int,
    remaining: Int,
    accent: Color
) {
    val progress = if (limit > 0) (used.toFloat() / limit.toFloat()).coerceIn(0f, 1f) else 0f
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "$used / $limit  ($remaining left)",
                style = MaterialTheme.typography.labelMedium,
                color = accent
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { progress },
            color = accent,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(CircleShape)
        )
    }
}

@Composable
private fun PlanPricingCard(
    product: SubscriptionProduct,
    liveOffer: PlayProductOffer?,
    isCurrentPlan: Boolean,
    onSelectPlan: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val tier = product.tierEnum
    val accent = when (tier) {
        PlanTier.FREE -> MaterialTheme.colorScheme.onSurfaceVariant
        PlanTier.PRO -> novaColors.neonCyan
        PlanTier.ULTRA -> novaColors.electricLavender
    }

    val priceLabel = liveOffer?.formattedPrice ?: product.fallbackPriceLabel
    val periodSuffix = when {
        liveOffer != null -> " / ${liveOffer.billingPeriodLabel}"
        product.billingPeriod == "monthly" -> " / mo"
        product.billingPeriod == "yearly" -> " / yr"
        else -> ""
    }

    val borderBrush = Brush.linearGradient(
        when (tier) {
            PlanTier.ULTRA -> listOf(novaColors.electricPurple, novaColors.neonCyan)
            PlanTier.PRO -> listOf(novaColors.neonCyan, novaColors.electricPurple.copy(alpha = 0.6f))
            PlanTier.FREE -> listOf(novaColors.glassBorderSubtle, novaColors.glassBorderSubtle)
        }
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sub_plan_card_${product.planTier}"),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
        border = BorderStroke(if (tier != PlanTier.FREE) 1.5.dp else 1.dp, borderBrush)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = when (tier) {
                            PlanTier.ULTRA -> Icons.Rounded.AutoAwesome
                            PlanTier.PRO -> Icons.Rounded.Bolt
                            PlanTier.FREE -> Icons.Rounded.WorkspacePremium
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = product.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (product.badge.isNotBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = product.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = product.tagline,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = priceLabel,
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (periodSuffix.isNotBlank() && !priceLabel.contains("/")) {
                    Text(
                        text = periodSuffix,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                product.features.forEach { feature ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = feature,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            if (isCurrentPlan) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = novaColors.statusOnline.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, novaColors.statusOnline.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.sub_current_plan_badge),
                            style = MaterialTheme.typography.labelLarge,
                            color = novaColors.statusOnline
                        )
                    }
                }
            } else if (tier != PlanTier.FREE) {
                Button(
                    onClick = onSelectPlan,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (tier == PlanTier.ULTRA) novaColors.electricPurple else novaColors.neonCyan,
                        contentColor = if (tier == PlanTier.ULTRA) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("sub_upgrade_button_${product.planTier}")
                ) {
                    Text(
                        text = "Upgrade to ${product.displayName}",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanComparisonMatrixCard() {
    val novaColors = NovaThemeDefaults.colors
    val rows = listOf(
        Triple("Daily AI Messages", "20", "150 / 600"),
        Triple("Advanced Gemini Models", "Standard", "Pro & Ultra"),
        Triple("Voice Assistant & TTS", "Basic", "Premium"),
        Triple("Saved Chat History", "20 threads", "200 / 1,000"),
        Triple("Priority Processing", "Standard", "Ultra Priority")
    )

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.sub_comparison_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Capability",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1.3f)
            )
            Text(
                text = "Free",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.75f)
            )
            Text(
                text = "Pro / Ultra",
                style = MaterialTheme.typography.labelMedium,
                color = novaColors.neonCyan,
                modifier = Modifier.weight(0.95f)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        rows.forEach { (feature, freeVal, paidVal) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = feature,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1.3f)
                )
                Text(
                    text = freeVal,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.75f)
                )
                Text(
                    text = paidVal,
                    style = MaterialTheme.typography.labelMedium,
                    color = novaColors.neonCyan,
                    modifier = Modifier.weight(0.95f)
                )
            }
        }
    }
}

@Composable
private fun StatusAlertBanner(
    message: String,
    accent: Color,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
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
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) {
                Text("OK", color = accent)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
