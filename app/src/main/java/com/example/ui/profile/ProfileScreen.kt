package com.example.ui.profile

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.core.preferences.LocalNovaPreferencesStore
import com.example.core.preferences.PersonaPreset
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.UiState
import com.example.data.model.UserPreferences
import com.example.services.ai.GeminiKeysDashboardSummary
import com.example.services.admin.AdminRoleStatus
import com.example.services.subscription.UsageSummary
import com.example.services.voice.VoiceAssistantForegroundService
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import kotlin.math.roundToInt

@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel,
    onSignOut: () -> Unit,
    usageSummary: UsageSummary = UsageSummary(),
    apiKeysDashboard: GeminiKeysDashboardSummary = GeminiKeysDashboardSummary(),
    onOpenSubscriptions: () -> Unit = {},
    onOpenAdminDashboard: () -> Unit = {},
    onOpenPermissionsDashboard: () -> Unit = {},
    onOpenGeminiApiKeys: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
    val isClearingHistory by viewModel.isClearingHistory.collectAsStateWithLifecycle()
    val availableVoices by viewModel.availableVoices.collectAsStateWithLifecycle()
    val previewingVoiceId by viewModel.previewingVoiceId.collectAsStateWithLifecycle()
    val studioSettings by viewModel.studioSettings.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val adminRoleStatus by viewModel.adminRoleStatus.collectAsStateWithLifecycle()
    val isAdminAuthorized = adminRoleStatus is AdminRoleStatus.Authorized
    val isBgServiceRunning by VoiceAssistantForegroundService.isRunning.collectAsStateWithLifecycle()
    val bgServiceStatus by VoiceAssistantForegroundService.activeStatus.collectAsStateWithLifecycle()
    val novaColors = NovaThemeDefaults.colors

    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var isBatteryOptIgnored by remember {
        mutableStateOf(VoiceAssistantForegroundService.isIgnoringBatteryOptimizations(context))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBatteryOptIgnored =
                    VoiceAssistantForegroundService.isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val bgPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            viewModel.setBackgroundHandsFreeEnabled(true)
            VoiceAssistantForegroundService.start(context)
        } else {
            viewModel.setBackgroundHandsFreeEnabled(false)
        }
    }

    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = stringResource(R.string.profile_clear_history_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.profile_clear_history_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryDialog = false
                        viewModel.clearAllChatHistory()
                    },
                    modifier = Modifier.testTag("profile_clear_history_confirm")
                ) {
                    Text(
                        text = stringResource(R.string.profile_clear_history_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryDialog = false }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        when (val state = uiState) {
            is UiState.Loading -> {
                NovaLoadingState(
                    message = "Loading your Nova profile…",
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            is UiState.Error -> {
                NovaErrorBanner(
                    message = state.message,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(20.dp)
                )
            }

            is UiState.Success -> {
                val profile = state.data.profile
                val prefs = state.data.preferences
                var nameDraft by remember(profile?.displayName) {
                    mutableStateOf(profile?.displayName.orEmpty())
                }
                var brandNameDraft by remember(studioSettings.brandName) {
                    mutableStateOf(studioSettings.resolvedBrandName)
                }
                var assistantNameDraft by remember(studioSettings.assistantCallsign) {
                    mutableStateOf(studioSettings.resolvedCallsign)
                }
                var creatorNameDraft by remember(studioSettings.creatorName) {
                    mutableStateOf(studioSettings.resolvedCreatorName)
                }
                var speedDraft by remember(studioSettings.voicePlaybackSpeed) {
                    mutableFloatStateOf(studioSettings.voicePlaybackSpeed.coerceIn(0.75f, 1.50f))
                }
                var pitchDraft by remember(studioSettings.voicePitch) {
                    mutableFloatStateOf(studioSettings.voicePitch.coerceIn(0.75f, 1.30f))
                }
                var selectedPersonaPreset by remember(studioSettings.personaPreset) {
                    mutableStateOf(studioSettings.personaPreset)
                }
                var customBehaviorDraft by remember(
                    studioSettings.customSystemPrompt,
                    studioSettings.personaPreset
                ) {
                    mutableStateOf(
                        studioSettings.customSystemPrompt.ifBlank {
                            studioSettings.personaPreset.promptTemplate
                        }
                    )
                }

                LaunchedEffect(profile?.displayName) {
                    if (nameDraft.isBlank() && !profile?.displayName.isNullOrBlank()) {
                        nameDraft = profile!!.displayName
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 640.dp),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item {
                        Text(
                            text = stringResource(R.string.profile_title),
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    if (errorMessage != null) {
                        item {
                            NovaErrorBanner(
                                message = errorMessage!!,
                                onRetry = { viewModel.clearNotices() }
                            )
                        }
                    }

                    if (feedbackMessage != null) {
                        item {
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

                    // Identity & Plan Hero Card
                    item {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            highlighted = true
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.linearGradient(
                                                listOf(novaColors.neonCyan, novaColors.electricPurple)
                                            )
                                        )
                                        .border(2.dp, novaColors.neonCyan.copy(alpha = 0.7f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (!profile?.photoUrl.isNullOrBlank()) {
                                        AsyncImage(
                                            model = profile?.photoUrl,
                                            contentDescription = profile?.displayName ?: "Profile avatar",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(CircleShape)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Person,
                                            contentDescription = "Profile avatar",
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(32.dp)
                                        )
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile?.displayName?.ifBlank { "Nova Explorer" } ?: "Nova Explorer",
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = profile?.email.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    NovaStatusPill(
                                        label = if (usageSummary.isUnlimitedMode) {
                                            "PRO / ULTRA · UNLIMITED"
                                        } else {
                                            "${usageSummary.effectiveTier.displayName.uppercase()} TIER"
                                        },
                                        dotColor = if (usageSummary.isUnlimitedMode) {
                                            novaColors.statusOnline
                                        } else {
                                            novaColors.neonCyan
                                        }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(18.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = nameDraft,
                                    onValueChange = { if (it.length <= 80) nameDraft = it },
                                    label = { Text(stringResource(R.string.profile_edit_name)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = novaColors.neonCyan,
                                        unfocusedBorderColor = novaColors.glassBorderSubtle,
                                        focusedLabelColor = novaColors.neonCyan
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("profile_display_name_input")
                                )
                                Button(
                                    onClick = { viewModel.saveDisplayName(nameDraft) },
                                    enabled = !isSaving && nameDraft.trim().isNotEmpty(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = novaColors.neonCyan,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier
                                        .height(52.dp)
                                        .testTag("profile_save_name_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.profile_save),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }

                    // Part 4 Subscription Plan, Usage & Admin Governance Card
                    item(key = "profile_subscription_card") {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_subscription_card")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (usageSummary.isUnlimitedMode) {
                                            "${studioSettings.resolvedBrandName} Pro / Ultra (Unlimited)"
                                        } else {
                                            "${studioSettings.resolvedBrandName} ${usageSummary.effectiveTier.displayName} Plan"
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (usageSummary.isUnlimitedMode) {
                                            "Unlimited AI messages · Unlimited voice · All models unlocked"
                                        } else {
                                            "Daily AI: ${usageSummary.dailyAiUsed}/${usageSummary.dailyAiLimit} · Voice: ${usageSummary.dailyVoiceUsed}/${usageSummary.dailyVoiceLimit}"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                NovaStatusPill(
                                    label = if (usageSummary.isUnlimitedMode) {
                                        "UNLIMITED"
                                    } else {
                                        "${usageSummary.dailyAiRemaining} LEFT"
                                    },
                                    dotColor = novaColors.statusOnline
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onOpenSubscriptions,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = novaColors.neonCyan,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("profile_open_subscriptions_button")
                                ) {
                                    Icon(Icons.Rounded.WorkspacePremium, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Plans & Usage")
                                }
                                if (isAdminAuthorized) {
                                    OutlinedButton(
                                        onClick = onOpenAdminDashboard,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, novaColors.electricPurple.copy(alpha = 0.55f)),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = novaColors.electricLavender
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("profile_open_admin_button")
                                    ) {
                                        Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Admin Panel")
                                    }
                                }
                            }
                        }
                    }

                    // White-Label Brand Identity & AI Personalization Card
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.whitelabel_section_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(R.string.whitelabel_section_subtitle),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = novaColors.neonCyan
                                    )
                                }
                                NovaStatusPill(
                                    label = "WHITE-LABEL",
                                    dotColor = novaColors.electricLavender
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))

                            OutlinedTextField(
                                value = brandNameDraft,
                                onValueChange = {
                                    if (it.length <= LocalNovaPreferencesStore.MAX_BRAND_FIELD_CHARS) {
                                        brandNameDraft = it
                                    }
                                },
                                label = { Text(stringResource(R.string.whitelabel_brand_name_label)) },
                                placeholder = { Text("e.g. Nova AI, Jarvis OS, Aura AI") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = novaColors.neonCyan,
                                    unfocusedBorderColor = novaColors.glassBorderSubtle,
                                    focusedLabelColor = novaColors.neonCyan
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_brand_name_input")
                            )

                            Spacer(modifier = Modifier.height(10.dp))

                            OutlinedTextField(
                                value = assistantNameDraft,
                                onValueChange = {
                                    if (it.length <= LocalNovaPreferencesStore.MAX_CALLSIGN_CHARS) {
                                        assistantNameDraft = it
                                    }
                                },
                                label = { Text(stringResource(R.string.whitelabel_callsign_label)) },
                                placeholder = { Text("e.g. Nova, Jarvis, Friday, Aura") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = novaColors.electricPurple,
                                    unfocusedBorderColor = novaColors.glassBorderSubtle,
                                    focusedLabelColor = novaColors.electricLavender
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_assistant_name_input")
                            )

                            Spacer(modifier = Modifier.height(10.dp))

                            OutlinedTextField(
                                value = creatorNameDraft,
                                onValueChange = {
                                    if (it.length <= LocalNovaPreferencesStore.MAX_BRAND_FIELD_CHARS) {
                                        creatorNameDraft = it
                                    }
                                },
                                label = { Text(stringResource(R.string.whitelabel_creator_label)) },
                                placeholder = { Text("e.g. BlueIcon Studio") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = novaColors.neonCyan,
                                    unfocusedBorderColor = novaColors.glassBorderSubtle,
                                    focusedLabelColor = novaColors.neonCyan
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_creator_name_input")
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Button(
                                onClick = {
                                    viewModel.saveWhiteLabelIdentity(
                                        brandName = brandNameDraft,
                                        callsign = assistantNameDraft,
                                        creatorName = creatorNameDraft
                                    )
                                },
                                enabled = !isSaving &&
                                    brandNameDraft.trim().isNotEmpty() &&
                                    assistantNameDraft.trim().isNotEmpty() &&
                                    creatorNameDraft.trim().isNotEmpty(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = novaColors.electricPurple,
                                    contentColor = MaterialTheme.colorScheme.onSecondary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("profile_save_white_label_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Save,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.whitelabel_save_button),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = stringResource(R.string.profile_language_section),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(UserPreferences.SUPPORTED_LANGUAGES) { langCode ->
                                    val selected = prefs.preferredLanguage == langCode
                                    val label = when (langCode) {
                                        UserPreferences.LANG_HINDI -> stringResource(R.string.voice_lang_hi)
                                        UserPreferences.LANG_HINGLISH -> stringResource(R.string.voice_lang_hinglish)
                                        else -> stringResource(R.string.voice_lang_en)
                                    }
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.updatePreference(preferredLanguage = langCode) },
                                        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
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
                                        modifier = Modifier.testTag("profile_lang_$langCode")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.profile_style_section),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(UserPreferences.SUPPORTED_RESPONSE_STYLES) { style ->
                                    val selected = prefs.responseStyle == style
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.updatePreference(responseStyle = style) },
                                        label = {
                                            Text(
                                                text = style.replaceFirstChar { it.uppercase() },
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        },
                                        shape = CircleShape,
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = novaColors.electricPurple.copy(alpha = 0.25f),
                                            selectedLabelColor = novaColors.electricLavender,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = selected,
                                            borderColor = novaColors.glassBorderSubtle,
                                            selectedBorderColor = novaColors.electricPurple
                                        ),
                                        modifier = Modifier.testTag("profile_style_$style")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            ProfileToggleRow(
                                title = stringResource(R.string.profile_pref_memory),
                                checked = prefs.memoryEnabled,
                                onCheckedChange = { viewModel.updatePreference(memoryEnabled = it) },
                                tag = "profile_toggle_memory"
                            )
                        }
                    }

                    // Settings -> AI Provider -> Gemini API Keys
                    item(key = "profile_ai_provider_card") {
                        val providerStatusLabel = when {
                            apiKeysDashboard.hasVerifiedConnection && apiKeysDashboard.useUserKeysWhenAvailable ->
                                "API CONNECTED"
                            apiKeysDashboard.totalKeys > 0 && apiKeysDashboard.useUserKeysWhenAvailable ->
                                "${apiKeysDashboard.totalKeys} KEYS · UNVERIFIED"
                            else -> "FIREBASE AI LOGIC"
                        }
                        val providerDotColor = when {
                            apiKeysDashboard.hasVerifiedConnection && apiKeysDashboard.useUserKeysWhenAvailable ->
                                novaColors.statusOnline
                            apiKeysDashboard.totalKeys > 0 && apiKeysDashboard.useUserKeysWhenAvailable ->
                                novaColors.statusWarning
                            else -> novaColors.neonCyan
                        }
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_ai_provider_card"),
                            highlighted = apiKeysDashboard.hasVerifiedConnection
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.ai_provider_section_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(R.string.ai_provider_breadcrumb),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = novaColors.neonCyan
                                    )
                                }
                                NovaStatusPill(
                                    label = providerStatusLabel,
                                    dotColor = providerDotColor
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = if (apiKeysDashboard.totalKeys > 0) {
                                    "Total: ${apiKeysDashboard.totalKeys} · Working: ${apiKeysDashboard.workingKeys} · Quota: ${apiKeysDashboard.quotaExceededKeys} · Model: ${apiKeysDashboard.selectedDirectModel}"
                                } else {
                                    "Add one or more Gemini API keys in Android Keystore encrypted storage for real API testing, latency diagnostics, and automatic quota failover."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = onOpenGeminiApiKeys,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = novaColors.neonCyan,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("profile_open_gemini_api_keys_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Key,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.ai_provider_manage_keys),
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    // Custom AI Behavior & Persona (System Prompt) Card
                    item(key = "profile_custom_behavior_card") {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_custom_behavior_card")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Psychology,
                                        contentDescription = null,
                                        tint = novaColors.electricLavender,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "Custom AI Behavior & Persona (System Prompt)",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Injected into every Gemini Chat & Voice session",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = novaColors.neonCyan
                                        )
                                    }
                                }
                                NovaStatusPill(
                                    label = selectedPersonaPreset.label.uppercase(),
                                    dotColor = novaColors.electricLavender
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(PersonaPreset.entries) { preset ->
                                    val isSelected = selectedPersonaPreset == preset
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = {
                                            selectedPersonaPreset = preset
                                            if (preset != PersonaPreset.CUSTOM) {
                                                customBehaviorDraft = preset.promptTemplate
                                            }
                                        },
                                        label = {
                                            Text(
                                                text = preset.label,
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        },
                                        shape = CircleShape,
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = novaColors.electricPurple.copy(alpha = 0.25f),
                                            selectedLabelColor = novaColors.electricLavender,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = isSelected,
                                            borderColor = novaColors.glassBorderSubtle,
                                            selectedBorderColor = novaColors.electricPurple
                                        ),
                                        modifier = Modifier.testTag("profile_persona_preset_${preset.wireId}")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            OutlinedTextField(
                                value = customBehaviorDraft,
                                onValueChange = { next ->
                                    if (next.length <= LocalNovaPreferencesStore.MAX_SYSTEM_PROMPT_CHARS) {
                                        customBehaviorDraft = next
                                        if (selectedPersonaPreset != PersonaPreset.CUSTOM &&
                                            next.trim() != selectedPersonaPreset.promptTemplate.trim()
                                        ) {
                                            selectedPersonaPreset = PersonaPreset.CUSTOM
                                        }
                                    }
                                },
                                label = { Text("System Prompt / Personality Rules") },
                                placeholder = {
                                    Text(
                                        text = "e.g., Talk like my witty Hinglish best friend, or Act as a strict coding mentor, or Speak like Jarvis",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                minLines = 3,
                                maxLines = 6,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = novaColors.neonCyan,
                                    unfocusedBorderColor = novaColors.glassBorderSubtle,
                                    focusedLabelColor = novaColors.neonCyan
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_custom_behavior_input")
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${customBehaviorDraft.length}/${LocalNovaPreferencesStore.MAX_SYSTEM_PROMPT_CHARS} chars · Saved locally on device",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Button(
                                onClick = {
                                    viewModel.saveCustomBehavior(
                                        preset = selectedPersonaPreset,
                                        customPrompt = customBehaviorDraft
                                    )
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = novaColors.neonCyan,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("profile_save_behavior_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Save,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Save Behavior",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }

                    // Active Gemini Model Selector
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.profile_model_section),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(UserPreferences.SUPPORTED_MODELS) { modelId ->
                                    val selected = prefs.preferredModel == modelId
                                    val requiresPro = !usageSummary.isUnlimitedMode &&
                                        modelId == UserPreferences.PRO_GEMINI_MODEL &&
                                        usageSummary.effectiveTier.rank < 1
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            viewModel.updatePreference(preferredModel = modelId)
                                        },
                                        label = {
                                            Text(
                                                text = if (requiresPro) "$modelId · PRO" else modelId,
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        },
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
                                        modifier = Modifier.testTag("profile_model_$modelId")
                                    )
                                }
                            }
                        }
                    }

                    // Live Firestore Preferences
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.profile_preferences_section),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(10.dp))

                            ProfileToggleRow(
                                title = stringResource(R.string.profile_pref_voice),
                                checked = prefs.voiceEnabled,
                                onCheckedChange = { viewModel.updatePreference(voiceEnabled = it) },
                                tag = "profile_toggle_voice"
                            )
                            ProfileToggleRow(
                                title = stringResource(R.string.profile_pref_haptics),
                                checked = prefs.hapticsEnabled,
                                onCheckedChange = { viewModel.updatePreference(hapticsEnabled = it) },
                                tag = "profile_toggle_haptics"
                            )
                            ProfileToggleRow(
                                title = stringResource(R.string.profile_pref_ambient),
                                checked = prefs.ambientOrbEffects,
                                onCheckedChange = { viewModel.updatePreference(ambientOrbEffects = it) },
                                tag = "profile_toggle_ambient"
                            )
                            ProfileToggleRow(
                                title = stringResource(R.string.profile_pref_wake),
                                checked = prefs.wakeWordEnabled,
                                onCheckedChange = { viewModel.updatePreference(wakeWordEnabled = it) },
                                tag = "profile_toggle_wake"
                            )

                            // Background Hands-Free Mode (Run when minimized) + Battery Exemption
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(
                                    1.dp,
                                    if (studioSettings.backgroundHandsFreeEnabled && isBgServiceRunning) {
                                        novaColors.statusOnline.copy(alpha = 0.45f)
                                    } else {
                                        novaColors.glassBorderSubtle
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.RecordVoiceOver,
                                                contentDescription = null,
                                                tint = if (isBgServiceRunning) novaColors.statusOnline else novaColors.neonCyan,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Column {
                                                Text(
                                                    text = stringResource(R.string.profile_pref_background_hands_free),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    text = if (isBgServiceRunning) {
                                                        bgServiceStatus
                                                    } else {
                                                        "Say \"Hey ${studioSettings.resolvedCallsign}\" even while minimized"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isBgServiceRunning) {
                                                        novaColors.statusOnline
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    }
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = studioSettings.backgroundHandsFreeEnabled,
                                            onCheckedChange = { enable ->
                                                if (enable) {
                                                    val hasMic = ContextCompat.checkSelfPermission(
                                                        context,
                                                        Manifest.permission.RECORD_AUDIO
                                                    ) == PackageManager.PERMISSION_GRANTED
                                                    val needsNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                                        ContextCompat.checkSelfPermission(
                                                            context,
                                                            Manifest.permission.POST_NOTIFICATIONS
                                                        ) != PackageManager.PERMISSION_GRANTED
                                                    if (hasMic && !needsNotif) {
                                                        viewModel.setBackgroundHandsFreeEnabled(true)
                                                        VoiceAssistantForegroundService.start(context)
                                                    } else {
                                                        val toRequest = buildList {
                                                            if (!hasMic) add(Manifest.permission.RECORD_AUDIO)
                                                            if (needsNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                                add(Manifest.permission.POST_NOTIFICATIONS)
                                                            }
                                                        }.toTypedArray()
                                                        bgPermissionLauncher.launch(toRequest)
                                                    }
                                                } else {
                                                    viewModel.setBackgroundHandsFreeEnabled(false)
                                                    VoiceAssistantForegroundService.stop(context)
                                                }
                                            },
                                            modifier = Modifier.testTag("profile_toggle_background_hands_free"),
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                                checkedTrackColor = novaColors.statusOnline,
                                                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                                            )
                                        )
                                    }

                                    if (!isBatteryOptIgnored) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        OutlinedButton(
                                            onClick = {
                                                VoiceAssistantForegroundService.requestBatteryOptimizationExemption(context)
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.50f)),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = novaColors.neonCyan
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("profile_battery_optimization_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.BatteryChargingFull,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = stringResource(R.string.profile_battery_opt_button),
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        }
                                    }
                                }
                            }

                            ProfileToggleRow(
                                title = stringResource(R.string.profile_pref_analytics),
                                checked = prefs.privacyAnalyticsEnabled,
                                onCheckedChange = { viewModel.updatePreference(privacyAnalyticsEnabled = it) },
                                tag = "profile_toggle_analytics"
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = novaColors.neonCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Visual Core Style (Home & Voice)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(VisualCoreMode.entries) { mode ->
                                    val isSelected = studioSettings.visualCoreMode == mode
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = { viewModel.setVisualCoreMode(mode) },
                                        label = {
                                            Text(
                                                text = mode.displayName,
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        },
                                        shape = CircleShape,
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = novaColors.neonCyan.copy(alpha = 0.22f),
                                            selectedLabelColor = novaColors.neonCyan,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = isSelected,
                                            borderColor = novaColors.glassBorderSubtle,
                                            selectedBorderColor = novaColors.neonCyan
                                        ),
                                        modifier = Modifier.testTag("profile_visual_core_${mode.wireId}")
                                    )
                                }
                            }
                        }
                    }

                    // AI Voice Studio & Persona Selector (Gemini Native Audio + Neural Voices + Speed/Pitch Sliders)
                    item(key = "profile_ai_voice_studio_card") {
                        AiVoiceStudioCard(
                            selectedVoiceId = studioSettings.selectedVoiceId,
                            previewingVoiceId = previewingVoiceId,
                            deviceVoices = availableVoices,
                            speedValue = speedDraft,
                            pitchValue = pitchDraft,
                            onSelectVoice = { voiceId, label ->
                                viewModel.selectVoice(voiceId = voiceId, displayLabel = label)
                            },
                            onPreviewVoice = { voiceId, speedOverride, pitchOverride ->
                                viewModel.previewVoice(
                                    voiceId = voiceId,
                                    languagePreference = prefs.preferredLanguage,
                                    speedOverride = speedOverride,
                                    pitchOverride = pitchOverride
                                )
                            },
                            onRefreshDeviceVoices = { viewModel.refreshDeviceVoices() },
                            onSpeedChange = { speedDraft = it },
                            onSpeedChangeFinished = { snapped ->
                                speedDraft = snapped
                                viewModel.saveVoiceSpeed(snapped)
                            },
                            onPitchChange = { pitchDraft = it },
                            onPitchChangeFinished = { snapped ->
                                pitchDraft = snapped
                                viewModel.saveVoicePitch(snapped)
                            }
                        )
                    }

                    // Clear Chat History Action
                    item {
                        OutlinedButton(
                            onClick = { showClearHistoryDialog = true },
                            enabled = !isClearingHistory,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, novaColors.statusWarning.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = novaColors.statusWarning
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("profile_clear_history_button")
                        ) {
                            if (isClearingHistory) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = novaColors.statusWarning,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteSweep,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.profile_clear_history),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    // Privacy & Security Dashboard Card
                    item(key = "profile_privacy_dashboard") {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_privacy_dashboard")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDone,
                                    contentDescription = null,
                                    tint = novaColors.statusOnline,
                                    modifier = Modifier.size(24.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Privacy & Security Dashboard",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(R.string.profile_cloud_vault_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "• Private UID-scoped Firestore rules (zero cross-user access)\n" +
                                    "• User-entered Gemini API keys are encrypted locally via Android Keystore (never uploaded to Firebase)\n" +
                                    "• Sensitive device commands require explicit confirmation",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = onOpenPermissionsDashboard,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = novaColors.neonCyan
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("profile_open_permissions_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Manage Android Permissions & Device Safety")
                            }
                        }
                    }

                    // Sign Out Action
                    item {
                        OutlinedButton(
                            onClick = onSignOut,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("profile_sign_out_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Logout,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.profile_sign_out),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    val novaColors = NovaThemeDefaults.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = novaColors.neonCyan,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
        )
    }
}
