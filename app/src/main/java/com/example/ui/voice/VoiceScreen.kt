package com.example.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WorkspacePremium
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.data.model.UserPreferences
import com.example.services.voice.VoiceAssistantForegroundService
import com.example.ui.components.GlassCard
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaMarkdownText
import com.example.ui.components.NovaOrb
import com.example.ui.components.NovaStatusPill
import com.example.ui.theme.NovaThemeDefaults
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private fun buildSampleVoiceCommands(callsign: String): List<String> = listOf(
    "Hey $callsign, turn on flashlight",
    "$callsign, tell me my battery level",
    "$callsign, lock my phone",
    "$callsign, set brightness to 70 percent"
)

@Composable
fun VoiceScreen(
    viewModel: VoiceViewModel,
    visualCoreMode: VisualCoreMode = VisualCoreMode.CLASSIC_ORB,
    onOpenSubscriptions: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val orbState by viewModel.orbState.collectAsStateWithLifecycle()
    val preferencesState by viewModel.preferencesState.collectAsStateWithLifecycle()
    val transcript by viewModel.transcript.collectAsStateWithLifecycle()
    val assistantReply by viewModel.assistantReply.collectAsStateWithLifecycle()
    val isRecognitionAvailable by viewModel.isRecognitionAvailable.collectAsStateWithLifecycle()
    val rmsLevel by viewModel.rmsLevel.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val upgradePromptReason by viewModel.upgradePromptReason.collectAsStateWithLifecycle()
    val pendingConfirmation by viewModel.pendingDeviceConfirmation.collectAsStateWithLifecycle()
    val suggestedSettings by viewModel.suggestedSettingsAction.collectAsStateWithLifecycle()
    val studioSettings by viewModel.studioSettingsState.collectAsStateWithLifecycle()
    val isLiveConversationMode by viewModel.isLiveConversationMode.collectAsStateWithLifecycle()
    val isSpeakerMuted by viewModel.isSpeakerMuted.collectAsStateWithLifecycle()
    val voiceLoopState by viewModel.voiceLoopState.collectAsStateWithLifecycle()
    val transientStatusNotice by viewModel.transientStatusNotice.collectAsStateWithLifecycle()
    val novaColors = NovaThemeDefaults.colors

    val activeCallsign = studioSettings.resolvedCallsign
    val sampleCommands = remember(activeCallsign) { buildSampleVoiceCommands(activeCallsign) }
    val prefs = (preferencesState as? UiState.Success)?.data
    val selectedLang = prefs?.preferredLanguage ?: UserPreferences.LANG_ENGLISH
    var fallbackPrompt by remember { mutableStateOf("") }

    val lifecycleOwner = LocalLifecycleOwner.current

    // Lifecycle-aware mic ownership & automatic continuous conversation resume/recovery:
    // - Keeps background wake-word service paused for the entire time VoiceScreen is in foreground
    //   so foreground continuous listening never races with the background service on IDLE gaps.
    // - Releases mic cleanly on ON_STOP (saving live state & auto-return) and resumes automatically on ON_RESUME.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    VoiceAssistantForegroundService.pauseForForegroundMic(context)
                    viewModel.onVoiceScreenResumed()
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.onVoiceScreenBackgrounded(leavingApp = true)
                    VoiceAssistantForegroundService.resumeAfterForegroundMic(context)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            VoiceAssistantForegroundService.pauseForForegroundMic(context)
            viewModel.onVoiceScreenResumed()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onVoiceScreenBackgrounded(leavingApp = false)
            VoiceAssistantForegroundService.resumeAfterForegroundMic(context)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onMicPermissionResult(granted)
    }

    val requestStartListening: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startListening()
        } else if (viewModel.canPromptMicrophoneAgain()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            viewModel.onMicAlreadyDeniedUseSettings()
        }
    }

    val handlePrimaryOrbClick: () -> Unit = {
        when (orbState) {
            OrbState.IDLE, OrbState.ERROR, OrbState.CONFIRMING -> requestStartListening()
            OrbState.LISTENING -> viewModel.stopListening()
            OrbState.THINKING, OrbState.SPEAKING, OrbState.EXECUTING -> viewModel.interruptAssistantAndListen()
        }
    }

    val statusText = when (voiceLoopState) {
        com.example.services.voice.VoiceLoopState.WAITING_FOR_AUDIO_FOCUS -> "AUDIO PAUSED"
        com.example.services.voice.VoiceLoopState.RESUMING -> "RESUMING…"
        else -> when (orbState) {
            OrbState.IDLE -> stringResource(R.string.orb_status_idle)
            OrbState.LISTENING -> stringResource(R.string.orb_status_listening)
            OrbState.THINKING -> stringResource(R.string.orb_status_thinking)
            OrbState.SPEAKING -> stringResource(R.string.orb_status_speaking)
            OrbState.EXECUTING -> stringResource(R.string.orb_status_executing)
            OrbState.CONFIRMING -> stringResource(R.string.orb_status_confirming)
            OrbState.ERROR -> stringResource(R.string.orb_status_error)
        }
    }

    val statusColor = when (voiceLoopState) {
        com.example.services.voice.VoiceLoopState.WAITING_FOR_AUDIO_FOCUS -> novaColors.statusWarning
        com.example.services.voice.VoiceLoopState.RESUMING -> novaColors.neonCyan
        else -> when (orbState) {
            OrbState.IDLE -> novaColors.neonCyan
            OrbState.LISTENING -> novaColors.statusOnline
            OrbState.THINKING -> novaColors.electricPurple
            OrbState.SPEAKING -> novaColors.electricLavender
            OrbState.EXECUTING -> novaColors.statusOnline
            OrbState.CONFIRMING -> novaColors.statusWarning
            OrbState.ERROR -> MaterialTheme.colorScheme.error
        }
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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Spacer(modifier = Modifier.size(48.dp))
                        Text(
                            text = "${studioSettings.resolvedBrandName} Voice",
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { viewModel.toggleSpeakerMute() },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("voice_speaker_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (isSpeakerMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = if (isSpeakerMuted) "Unmute assistant voice" else "Mute assistant voice",
                                tint = if (isSpeakerMuted) MaterialTheme.colorScheme.error else novaColors.neonCyan
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isLiveConversationMode) {
                            "Live Voice Mode ON · Tap orb or say \"Hey $activeCallsign\" for continuous conversation"
                        } else {
                            "Tap the orb or say \"Hey $activeCallsign\" for live voice & Android control"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Sensitive Device Action Confirmation Card
            if (pendingConfirmation != null) {
                item {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_action_confirmation_card"),
                        highlighted = true
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = novaColors.statusWarning
                            )
                            Text(
                                text = stringResource(R.string.device_confirm_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = novaColors.statusWarning
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = pendingConfirmation!!.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.cancelPendingDeviceAction() },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_confirm_cancel_button")
                            ) {
                                Text(stringResource(R.string.chat_cancel))
                            }
                            Button(
                                onClick = { viewModel.confirmPendingDeviceAction() },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = novaColors.neonCyan,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_confirm_execute_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.device_confirm_execute))
                            }
                        }
                    }
                }
            }

            if (upgradePromptReason != null) {
                item(key = "voice_upgrade_banner") {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_upgrade_banner"),
                        highlighted = true
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WorkspacePremium,
                                contentDescription = null,
                                tint = novaColors.neonCyan,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = upgradePromptReason!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    viewModel.clearError()
                                    onOpenSubscriptions()
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = novaColors.neonCyan,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("voice_upgrade_cta_button")
                            ) {
                                Text("Upgrade", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            } else if (actionError != null) {
                item {
                    NovaErrorBanner(
                        message = actionError!!,
                        onRetry = { viewModel.clearError() }
                    )
                }
            } else if (!transientStatusNotice.isNullOrBlank()) {
                item {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_transient_status_card"),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NovaStatusPill(
                                label = if (voiceLoopState == com.example.services.voice.VoiceLoopState.WAITING_FOR_AUDIO_FOCUS) {
                                    "PAUSED"
                                } else {
                                    "VOICE"
                                },
                                dotColor = statusColor
                            )
                            Text(
                                text = transientStatusNotice.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Suggested Settings / Permission Fallback Card
            if (suggestedSettings != null) {
                item {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_suggested_settings_card")
                    ) {
                        Text(
                            text = suggestedSettings!!.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { viewModel.openSuggestedSettings() },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = novaColors.neonCyan.copy(alpha = 0.22f),
                                contentColor = novaColors.neonCyan
                            ),
                            border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_open_suggested_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(suggestedSettings!!.label)
                        }
                    }
                }
            }

            // Centerstage Full-Scale 3D Orb & Live Acoustic Telemetry
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    highlighted = true,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            NovaStatusPill(label = statusText, dotColor = statusColor)
                            FilterChip(
                                selected = isLiveConversationMode,
                                onClick = { viewModel.toggleLiveConversationMode(!isLiveConversationMode) },
                                label = {
                                    Text(
                                        text = if (isLiveConversationMode) "LIVE LOOP ON" else "SINGLE TURN",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                shape = CircleShape,
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = novaColors.statusOnline.copy(alpha = 0.20f),
                                    selectedLabelColor = novaColors.statusOnline,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isLiveConversationMode,
                                    borderColor = novaColors.glassBorderSubtle,
                                    selectedBorderColor = novaColors.statusOnline.copy(alpha = 0.65f)
                                ),
                                modifier = Modifier.testTag("voice_live_mode_chip")
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        NovaOrb(
                            orbState = orbState,
                            size = 248.dp,
                            ambientEnabled = prefs?.ambientOrbEffects ?: true,
                            audioLevel = rmsLevel,
                            visualCoreMode = visualCoreMode,
                            onClick = handlePrimaryOrbClick
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        AcousticWaveformBar(
                            orbState = orbState,
                            audioLevel = rmsLevel,
                            ambientEnabled = prefs?.ambientOrbEffects ?: true,
                            modifier = Modifier
                                .fillMaxWidth(0.86f)
                                .height(42.dp)
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        // Language Selection Chips (English / Hindi / Hinglish)
                        Text(
                            text = stringResource(R.string.voice_language_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(UserPreferences.SUPPORTED_LANGUAGES) { langCode ->
                                val selected = selectedLang == langCode
                                val label = when (langCode) {
                                    UserPreferences.LANG_HINDI -> stringResource(R.string.voice_lang_hi)
                                    UserPreferences.LANG_HINGLISH -> stringResource(R.string.voice_lang_hinglish)
                                    else -> stringResource(R.string.voice_lang_en)
                                }
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setLanguage(langCode) },
                                    label = {
                                        Text(
                                            text = label,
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
                                    modifier = Modifier.testTag("voice_lang_$langCode")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        Surface(
                            onClick = handlePrimaryOrbClick,
                            shape = CircleShape,
                            color = statusColor.copy(alpha = 0.20f),
                            border = BorderStroke(1.5.dp, statusColor),
                            modifier = Modifier
                                .size(68.dp)
                                .testTag("voice_primary_trigger")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = when (orbState) {
                                        OrbState.LISTENING -> Icons.Rounded.Stop
                                        OrbState.THINKING, OrbState.SPEAKING, OrbState.EXECUTING -> Icons.Rounded.RecordVoiceOver
                                        else -> Icons.Rounded.Mic
                                    },
                                    contentDescription = statusText,
                                    tint = statusColor,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = when (orbState) {
                                OrbState.LISTENING -> stringResource(R.string.voice_stop_listening)
                                OrbState.THINKING, OrbState.SPEAKING -> stringResource(R.string.voice_interrupt_speak)
                                OrbState.EXECUTING -> "Executing Android device command…"
                                OrbState.CONFIRMING -> "Awaiting confirmation above"
                                else -> stringResource(R.string.voice_tap_to_speak)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (orbState == OrbState.THINKING || orbState == OrbState.SPEAKING) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { viewModel.stopSpeaking() },
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_stop_speaking_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VolumeOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.voice_stop_speaking))
                                }

                                Button(
                                    onClick = requestStartListening,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = novaColors.neonCyan,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_interrupt_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Mic,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.voice_interrupt_speak))
                                }
                            }
                        }
                    }
                }
            }

            // Voice Command Quick Chips
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sampleCommands) { cmd ->
                        FilterChip(
                            selected = false,
                            onClick = { viewModel.submitVoicePrompt(cmd) },
                            label = { Text(cmd, style = MaterialTheme.typography.labelSmall) },
                            shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.onSurface
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = false,
                                borderColor = novaColors.neonCyan.copy(alpha = 0.30f)
                            )
                        )
                    }
                }
            }

            // Live Transcript & Gemini / Device Control Response Card
            if (transcript.isNotBlank() || assistantReply.isNotBlank()) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        if (transcript.isNotBlank()) {
                            Text(
                                text = "YOU SAID",
                                style = MaterialTheme.typography.labelSmall,
                                color = novaColors.neonCyan
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = transcript,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (transcript.isNotBlank() && assistantReply.isNotBlank()) {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        if (assistantReply.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = activeCallsign.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = novaColors.electricLavender
                                )
                                IconButton(
                                    onClick = { viewModel.replayLastResponse() },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .testTag("voice_replay_audio_button")
                                ) {
                                    Icon(
                                        imageVector = if (orbState == OrbState.SPEAKING) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                                        contentDescription = if (orbState == OrbState.SPEAKING) "Stop audio" else "Replay audio response",
                                        tint = if (orbState == OrbState.SPEAKING) MaterialTheme.colorScheme.error else novaColors.neonCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            NovaMarkdownText(
                                markdown = assistantReply,
                                textColor = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Quick Text-to-Voice / Command Fallback Input
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = novaColors.electricLavender,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (isRecognitionAvailable) {
                                stringResource(R.string.voice_fallback_title)
                            } else {
                                "Speech Recognition Unavailable · Type Voice Command"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = fallbackPrompt,
                            onValueChange = { if (it.length <= 500) fallbackPrompt = it },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.voice_fallback_placeholder),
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
                                .testTag("voice_fallback_input")
                        )
                        IconButton(
                            onClick = {
                                val text = fallbackPrompt.trim()
                                if (text.isNotEmpty()) {
                                    fallbackPrompt = ""
                                    viewModel.submitVoicePrompt(text)
                                }
                            },
                            enabled = fallbackPrompt.isNotBlank(),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("voice_fallback_send")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = stringResource(R.string.chat_send_cd),
                                tint = if (fallbackPrompt.isNotBlank()) novaColors.neonCyan else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Firestore-Backed Live Voice Controls
            if (prefs != null) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Acoustic Preferences (Cloud Synced)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        VoicePreferenceSwitchRow(
                            label = stringResource(R.string.voice_toggle_responses),
                            checked = prefs.voiceEnabled,
                            onCheckedChange = viewModel::toggleVoiceEnabled,
                            tag = "voice_switch_responses"
                        )
                        VoicePreferenceSwitchRow(
                            label = stringResource(R.string.voice_toggle_ambient),
                            checked = prefs.ambientOrbEffects,
                            onCheckedChange = viewModel::toggleAmbientEffects,
                            tag = "voice_switch_ambient"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AcousticWaveformBar(
    orbState: OrbState,
    audioLevel: Float,
    ambientEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val errorColor = MaterialTheme.colorScheme.error
    val phase: Float = if (ambientEnabled || orbState != OrbState.IDLE) {
        val transition = rememberInfiniteTransition(label = "voice_waveform")
        val animatedPhase by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "waveform_phase"
        )
        animatedPhase
    } else {
        0.5f
    }

    val energy = when (orbState) {
        OrbState.IDLE -> 0.16f
        OrbState.LISTENING -> (0.55f + audioLevel.coerceIn(0f, 1f) * 0.45f)
        OrbState.THINKING -> 0.52f
        OrbState.SPEAKING -> 0.96f
        OrbState.EXECUTING -> 0.88f
        OrbState.CONFIRMING -> 0.44f
        OrbState.ERROR -> 0.22f
    }

    Canvas(modifier = modifier) {
        val barCount = 24
        val spacing = size.width / barCount
        val barWidth = spacing * 0.48f
        val centerY = size.height / 2f
        val brush = when (orbState) {
            OrbState.ERROR -> Brush.horizontalGradient(listOf(errorColor, novaColors.statusWarning, errorColor))
            OrbState.EXECUTING -> Brush.horizontalGradient(listOf(novaColors.statusOnline, novaColors.neonCyan, novaColors.statusOnline))
            OrbState.CONFIRMING -> Brush.horizontalGradient(listOf(novaColors.statusWarning, novaColors.neonCyan, novaColors.statusWarning))
            else -> Brush.horizontalGradient(listOf(novaColors.neonCyan, novaColors.electricPurple, novaColors.neonCyan))
        }

        for (i in 0 until barCount) {
            val normalizedPos = i.toFloat() / (barCount - 1)
            val envelope = sin(normalizedPos * PI).toFloat()
            val wave = abs(sin((phase + i * 0.55f).toDouble()).toFloat())
            val barHeight = (size.height * (0.14f + energy * envelope * wave * 0.86f))
                .coerceAtLeast(6f)
            val left = i * spacing + (spacing - barWidth) / 2f
            drawRoundRect(
                brush = brush,
                topLeft = Offset(left, centerY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

@Composable
private fun VoicePreferenceSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    val novaColors = NovaThemeDefaults.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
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
