package com.example.ui.tools

import android.Manifest
import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.services.ai.ApiKeyPoolManager
import com.example.services.ai.KeySlotStatus
import com.example.services.ai.ManagedApiKeySlot
import com.example.services.device.PermissionManager
import com.example.services.device.ScreenVisionCaptureService
import com.example.ui.components.GlassCard
import com.example.ui.theme.NovaThemeDefaults

enum class ToolsSectionTab {
    DEVICE_CONTROL,
    PERMISSIONS,
    MODULES
}

private data class NovaModuleCard(
    val id: String,
    val title: String,
    val phaseBadge: String,
    val summary: String,
    val architectureDetail: String,
    val icon: ImageVector,
    val accentCyan: Boolean,
    val actionLabel: String? = null
)

private val novaModules = listOf(
    NovaModuleCard(
        id = "device_control",
        title = "Android Device Control",
        phaseBadge = "ACTIVE · VALIDATED",
        summary = "Structured voice & quick commands for Connectivity Settings, Display/Brightness, Media Volume/Playback, Apps, and Telemetry.",
        architectureDetail = "Powered by VoiceCommandParser, DeviceActionValidator, DeviceActionExecutor, DeviceCapabilityManager, and Firestore DeviceActionHistory.",
        icon = Icons.Rounded.PhoneAndroid,
        accentCyan = true,
        actionLabel = "Open Voice Studio"
    ),
    NovaModuleCard(
        id = "privacy_vault",
        title = "Permissions & Privacy Vault",
        phaseBadge = "ACTIVE · ZERO-TRUST",
        summary = "Transparent permission dashboard, non-nagging denial tracking, zero Accessibility workarounds, and zero-trust Firestore isolation.",
        architectureDetail = "Managed by PermissionManager + hardened firestore.rules verified against emulator across all user-scoped collections.",
        icon = Icons.Rounded.Shield,
        accentCyan = false,
        actionLabel = "Manage Preferences"
    ),
    NovaModuleCard(
        id = "gemini_engine",
        title = "Gemini Neural Engine",
        phaseBadge = "ACTIVE · STREAMING",
        summary = "Live streaming Firebase AI Logic inference with structured command JSON schemas, multi-turn memory, retry, and cancellation.",
        architectureDetail = "Powered by FirebaseAiLogicService + NovaAiOrchestrator protected by Firebase App Check. Zero raw API keys in Android client.",
        icon = Icons.Rounded.AutoAwesome,
        accentCyan = true,
        actionLabel = "Open Chat Workspace"
    ),
    NovaModuleCard(
        id = "voice_pipeline",
        title = "Voice Conversation Pipeline",
        phaseBadge = "ACTIVE · STT + TTS",
        summary = "Native Android SpeechRecognizer & TextToSpeech supporting English, Hindi, and Hinglish with integrated device command execution.",
        architectureDetail = "Powered by NovaVoiceEngine + VoiceViewModel + DeviceControlRepository.",
        icon = Icons.Rounded.GraphicEq,
        accentCyan = false,
        actionLabel = "Open Voice Studio"
    ),
    NovaModuleCard(
        id = "subscriptions",
        title = "Subscription Plans & Admin",
        phaseBadge = "ACTIVE · BILLING",
        summary = "Configurable Free/Pro/Ultra plans, Google Play Billing KTX, backend receipt verification, usage quotas, and RBAC Admin Dashboard.",
        architectureDetail = "Powered by SubscriptionManager, PlayBillingService, PurchaseVerificationGateway, and Firebase Custom Claims AdminRepository.",
        icon = Icons.Rounded.WorkspacePremium,
        accentCyan = true,
        actionLabel = "Open Plans & Billing"
    )
)

@Composable
fun ToolsScreen(
    deviceControlViewModel: DeviceControlViewModel,
    keyPoolManager: ApiKeyPoolManager,
    onOpenChat: () -> Unit,
    onOpenVoice: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenSubscriptions: () -> Unit = {},
    initialTab: ToolsSectionTab? = null,
    onInitialTabConsumed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val lifecycleOwner = LocalLifecycleOwner.current

    val orbState by deviceControlViewModel.orbState.collectAsStateWithLifecycle()
    val statusSnapshot by deviceControlViewModel.statusSnapshot.collectAsStateWithLifecycle()
    val permissions by deviceControlViewModel.permissions.collectAsStateWithLifecycle()
    val isPermissionSetupCompleted by deviceControlViewModel.isPermissionSetupCompleted.collectAsStateWithLifecycle()
    val skippedPermissionIds by deviceControlViewModel.skippedPermissionIds.collectAsStateWithLifecycle()
    val commandInput by deviceControlViewModel.commandInput.collectAsStateWithLifecycle()
    val lastResultMessage by deviceControlViewModel.lastResultMessage.collectAsStateWithLifecycle()
    val errorMessage by deviceControlViewModel.errorMessage.collectAsStateWithLifecycle()
    val pendingConfirmation by deviceControlViewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val settingsPrompt by deviceControlViewModel.settingsPrompt.collectAsStateWithLifecycle()
    val historyState by deviceControlViewModel.historyState.collectAsStateWithLifecycle()
    val isClearingHistory by deviceControlViewModel.isClearingHistory.collectAsStateWithLifecycle()
    val keySlots by keyPoolManager.slots.collectAsStateWithLifecycle()

    var activeTab by remember { mutableStateOf(initialTab ?: ToolsSectionTab.DEVICE_CONTROL) }

    LaunchedEffect(initialTab) {
        if (initialTab != null) {
            activeTab = initialTab
            deviceControlViewModel.refreshDeviceState()
            onInitialTabConsumed()
        }
    }
    var expandedModuleId by remember { mutableStateOf<String?>("device_control") }
    var showAddSlotDialog by remember { mutableStateOf(false) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var slotLabelDraft by remember { mutableStateOf("") }
    var slotRefDraft by remember {
        mutableStateOf("projects/gen-lang-client-0279180894/secrets/nova-gemini-key-3/versions/latest")
    }
    var slotValidationError by remember { mutableStateOf<String?>(null) }

    // Refresh live battery, brightness, volume, and permission state whenever user returns from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                deviceControlViewModel.refreshDeviceState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val context = LocalContext.current
    val isScreenVisionActive by ScreenVisionCaptureService.isProjectionActive.collectAsStateWithLifecycle()

    LaunchedEffect(isScreenVisionActive) {
        deviceControlViewModel.refreshDeviceState()
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_MICROPHONE, granted)
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_NOTIFICATIONS, granted)
    }

    val callPhonePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_CALL_PHONE, granted)
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_CONTACTS, granted)
    }

    val mediaImagesPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_MEDIA_IMAGES, granted)
    }

    val screenVisionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenVisionCaptureService.startWithPermission(context, result.resultCode, data)
            deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_SCREEN_VISION, true)
        } else {
            deviceControlViewModel.recordPermissionGrantResult(PermissionManager.KEY_SCREEN_VISION, false)
        }
    }

    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = stringResource(R.string.device_clear_history_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.device_clear_history_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryDialog = false
                        deviceControlViewModel.clearActionHistory()
                    },
                    modifier = Modifier.testTag("device_clear_history_confirm")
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

    if (showAddSlotDialog) {
        AlertDialog(
            onDismissRequest = {
                showAddSlotDialog = false
                slotValidationError = null
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = stringResource(R.string.tools_keypool_add_slot),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter a Google Cloud Secret Manager resource path. Raw API keys are strictly blocked.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = slotLabelDraft,
                        onValueChange = { if (it.length <= 40) slotLabelDraft = it },
                        label = { Text("Slot Label") },
                        placeholder = { Text("e.g. Regional Backup Key") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tools_slot_label_input")
                    )
                    OutlinedTextField(
                        value = slotRefDraft,
                        onValueChange = { if (it.length <= 220) slotRefDraft = it },
                        label = { Text("Secret Manager Reference") },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tools_slot_ref_input")
                    )
                    if (slotValidationError != null) {
                        Text(
                            text = slotValidationError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = "sm_${System.currentTimeMillis().toString().takeLast(6)}"
                        val added = keyPoolManager.addKeySlot(
                            keyId = id,
                            label = slotLabelDraft,
                            secretManagerRef = slotRefDraft
                        )
                        if (added) {
                            slotLabelDraft = ""
                            slotValidationError = null
                            showAddSlotDialog = false
                        } else {
                            slotValidationError =
                                "Invalid reference. Use format projects/<id>/secrets/<name>/versions/latest (never paste raw keys)."
                        }
                    },
                    modifier = Modifier.testTag("tools_slot_confirm_button")
                ) {
                    Text(stringResource(R.string.profile_save), color = novaColors.neonCyan)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAddSlotDialog = false
                        slotValidationError = null
                    }
                ) {
                    Text(stringResource(R.string.chat_cancel))
                }
            }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "tools_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.tools_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.tools_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ToolsSectionTab.entries) { tab ->
                            val selected = activeTab == tab
                            val label = when (tab) {
                                ToolsSectionTab.DEVICE_CONTROL -> stringResource(R.string.tools_tab_control)
                                ToolsSectionTab.PERMISSIONS -> stringResource(R.string.tools_tab_permissions)
                                ToolsSectionTab.MODULES -> stringResource(R.string.tools_tab_modules)
                            }
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    activeTab = tab
                                    deviceControlViewModel.refreshDeviceState()
                                },
                                label = {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                },
                                shape = CircleShape,
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = novaColors.neonCyan.copy(alpha = 0.22f),
                                    selectedLabelColor = novaColors.neonCyan,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = novaColors.glassBorderSubtle,
                                    selectedBorderColor = novaColors.neonCyan
                                ),
                                modifier = Modifier.testTag("tools_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            when (activeTab) {
                ToolsSectionTab.DEVICE_CONTROL -> {
                    deviceControlDashboardItems(
                        orbState = orbState,
                        snapshot = statusSnapshot,
                        commandInput = commandInput,
                        lastResultMessage = lastResultMessage,
                        errorMessage = errorMessage,
                        pendingConfirmation = pendingConfirmation,
                        settingsPrompt = settingsPrompt,
                        historyState = historyState,
                        isClearingHistory = isClearingHistory,
                        onCommandInputChange = deviceControlViewModel::updateCommandInput,
                        onSubmitCommand = { deviceControlViewModel.submitCommand() },
                        onRunQuickCommand = deviceControlViewModel::runQuickCommand,
                        onConfirmAction = deviceControlViewModel::confirmPendingAction,
                        onCancelAction = deviceControlViewModel::cancelPendingAction,
                        onOpenSettingsTarget = deviceControlViewModel::openSettingsTarget,
                        onOpenVoice = onOpenVoice,
                        onRefreshTelemetry = deviceControlViewModel::refreshDeviceState,
                        onDismissError = deviceControlViewModel::dismissNotices,
                        onRequestClearHistory = { showClearHistoryDialog = true }
                    )
                }

                ToolsSectionTab.PERMISSIONS -> {
                    permissionDashboardItems(
                        permissions = permissions,
                        capabilities = deviceControlViewModel.capabilities,
                        isSetupCompleted = isPermissionSetupCompleted,
                        skippedPermissionIds = skippedPermissionIds,
                        onRequestRuntimePermission = { permId ->
                            when (permId) {
                                PermissionManager.KEY_MICROPHONE -> {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                                PermissionManager.KEY_NOTIFICATIONS -> {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        deviceControlViewModel.openSettingsTarget("notifications", "Open Notification Settings")
                                    }
                                }
                                PermissionManager.KEY_CALL_PHONE -> {
                                    callPhonePermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                                }
                                PermissionManager.KEY_CONTACTS -> {
                                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                }
                                PermissionManager.KEY_MEDIA_IMAGES -> {
                                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        Manifest.permission.READ_MEDIA_IMAGES
                                    } else {
                                        Manifest.permission.READ_EXTERNAL_STORAGE
                                    }
                                    mediaImagesPermissionLauncher.launch(perm)
                                }
                                PermissionManager.KEY_SCREEN_VISION -> {
                                    if (ScreenVisionCaptureService.isActive()) {
                                        ScreenVisionCaptureService.stop(context)
                                        deviceControlViewModel.refreshDeviceState()
                                    } else {
                                        val projMgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                                        if (projMgr != null) {
                                            screenVisionLauncher.launch(projMgr.createScreenCaptureIntent())
                                        }
                                    }
                                }
                            }
                        },
                        onOpenSettingsTarget = deviceControlViewModel::openSettingsTarget,
                        onSkipOptionalPermission = deviceControlViewModel::skipOptionalPermission,
                        onToggleSetupCompleted = deviceControlViewModel::setPermissionSetupCompleted
                    )
                }

                ToolsSectionTab.MODULES -> {
                    // Preserved Part 2 Multi-Key Pool & Secret Manager Architecture Card
                    item(key = "tools_keypool_card") {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tools_keypool_card"),
                            highlighted = true
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = novaColors.neonCyan.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.4f)),
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Key,
                                            contentDescription = null,
                                            tint = novaColors.neonCyan
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.tools_keypool_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Backend: backend/functions/index.ts · Secret Manager",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = novaColors.neonCyan
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.tools_keypool_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                keySlots.forEach { slot ->
                                    KeySlotRow(
                                        slot = slot,
                                        onToggleEnabled = { enabled ->
                                            keyPoolManager.setKeyEnabled(slot.keyId, enabled)
                                        },
                                        onRemove = { keyPoolManager.removeKeySlot(slot.keyId) }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = { showAddSlotDialog = true },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = novaColors.neonCyan.copy(alpha = 0.20f),
                                    contentColor = novaColors.neonCyan
                                ),
                                border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("tools_add_key_slot_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.tools_keypool_add_slot))
                            }
                        }
                    }

                    items(novaModules, key = { it.id }) { module ->
                        val expanded = expandedModuleId == module.id
                        val accent: Color = if (module.accentCyan) novaColors.neonCyan else novaColors.electricLavender

                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tools_module_${module.id}"),
                            highlighted = expanded,
                            onClick = {
                                expandedModuleId = if (expanded) null else module.id
                            }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = accent.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = module.icon,
                                            contentDescription = module.title,
                                            tint = accent,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Surface(
                                        shape = CircleShape,
                                        color = accent.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = module.phaseBadge,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = accent,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = module.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }

                                Icon(
                                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = module.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            AnimatedVisibility(visible = expanded) {
                                Column {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = module.architectureDetail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }

                                    if (module.actionLabel != null) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        TextButton(
                                            onClick = {
                                                when (module.id) {
                                                    "gemini_engine" -> onOpenChat()
                                                    "voice_pipeline", "device_control" -> onOpenVoice()
                                                    "privacy_vault" -> onOpenProfile()
                                                    "subscriptions" -> onOpenSubscriptions()
                                                }
                                            },
                                            modifier = Modifier.testTag("tools_action_${module.id}")
                                        ) {
                                            Text(
                                                text = module.actionLabel,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = accent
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
private fun KeySlotRow(
    slot: ManagedApiKeySlot,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val novaColors = NovaThemeDefaults.colors
    val statusColor = when (slot.status) {
        KeySlotStatus.ACTIVE -> novaColors.statusOnline
        KeySlotStatus.COOLDOWN, KeySlotStatus.QUOTA_EXCEEDED -> novaColors.statusWarning
        KeySlotStatus.ERROR -> MaterialTheme.colorScheme.error
        KeySlotStatus.DISABLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = slot.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = slot.secretManagerRef.substringAfter("/secrets/"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${slot.status.name} · Uses ${slot.usageCount} · Errors ${slot.errorCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
            }

            Switch(
                checked = slot.enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = novaColors.neonCyan
                ),
                modifier = Modifier.testTag("tools_slot_switch_${slot.keyId}")
            )

            IconButton(
                onClick = onRemove,
                modifier = Modifier.testTag("tools_slot_remove_${slot.keyId}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Remove key slot",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
