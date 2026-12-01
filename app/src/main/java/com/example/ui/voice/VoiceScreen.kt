package com.example.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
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
import com.example.ui.components.NovaOrb
import com.example.ui.theme.NovaThemeDefaults

private fun buildSampleVoiceCommands(callsign: String): List<String> = listOf(
    "Hey $callsign, turn on flashlight",
    "$callsign, tell me my battery level",
    "$callsign, set brightness to 70 percent",
    "$callsign, lock my phone"
)

@Composable
fun VoiceScreen(
    viewModel: VoiceViewModel,
    visualCoreMode: VisualCoreMode = VisualCoreMode.CLASSIC_ORB,
    onOpenSubscriptions: () -> Unit = {},
    bottomBarHeight: Dp = 0.dp,
    hasBottomBar: Boolean = false,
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
    val ambientEnabled = prefs?.ambientOrbEffects ?: true

    var fallbackPrompt by remember { mutableStateOf("") }
    var showKeyboardInput by remember { mutableStateOf(false) }
    var showStudioSettingsSheet by remember { mutableStateOf(false) }
    var showFullTranscriptSheet by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isScreenResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    // Preserved lifecycle-aware mic ownership & automatic continuous conversation resume/recovery:
    // - Keeps background wake-word service paused while VoiceScreen is in foreground.
    // - Releases mic cleanly on ON_STOP and resumes automatically on ON_RESUME.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isScreenResumed = true
                    VoiceAssistantForegroundService.pauseForForegroundMic(context)
                    viewModel.onVoiceScreenResumed()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isScreenResumed = false
                }
                Lifecycle.Event.ON_STOP -> {
                    isScreenResumed = false
                    viewModel.onVoiceScreenBackgrounded(leavingApp = true)
                    VoiceAssistantForegroundService.resumeAfterForegroundMic(context)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            isScreenResumed = true
            VoiceAssistantForegroundService.pauseForForegroundMic(context)
            viewModel.onVoiceScreenResumed()
        }
        onDispose {
            isScreenResumed = false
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

    val statusPresentation = rememberVoiceStatusPresentation(
        orbState = orbState,
        voiceLoopState = voiceLoopState
    )

    if (showStudioSettingsSheet) {
        NovaVoicePreferencesSheet(
            selectedLang = selectedLang,
            isLiveConversationMode = isLiveConversationMode,
            prefs = prefs,
            onSelectLanguage = viewModel::setLanguage,
            onToggleLiveMode = viewModel::toggleLiveConversationMode,
            onToggleVoiceEnabled = viewModel::toggleVoiceEnabled,
            onToggleAmbientEffects = viewModel::toggleAmbientEffects,
            onDismiss = { showStudioSettingsSheet = false }
        )
    }

    if (showFullTranscriptSheet) {
        NovaFullTranscriptSheet(
            transcript = transcript,
            assistantReply = assistantReply,
            assistantCallsign = activeCallsign,
            isSpeaking = orbState == OrbState.SPEAKING,
            onReplayAudio = { viewModel.replayLastResponse() },
            onDismiss = { showFullTranscriptSheet = false }
        )
    }

    val imeInsets = WindowInsets.ime
    val reservedBottomInsets = when {
        bottomBarHeight > 0.dp -> WindowInsets(bottom = bottomBarHeight)
        hasBottomBar -> WindowInsets.navigationBars.add(WindowInsets(bottom = 86.dp))
        else -> WindowInsets.navigationBars
    }
    val bottomClearanceInsets = imeInsets
        .union(reservedBottomInsets)
        .only(WindowInsetsSides.Bottom)

    val stageGlowColor = statusPresentation.accentColor

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                if (ambientEnabled) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                stageGlowColor.copy(alpha = 0.14f),
                                novaColors.electricPurple.copy(alpha = 0.06f),
                                Color.Transparent
                            ),
                            center = Offset(size.width / 2f, size.height * 0.42f),
                            radius = size.minDimension * 0.72f
                        ),
                        radius = size.minDimension * 0.72f,
                        center = Offset(size.width / 2f, size.height * 0.42f)
                    )
                }
            }
            .statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .windowInsetsPadding(bottomClearanceInsets)
        ) {
            // 1. Minimal Studio Header
            NovaVoiceHeader(
                brandName = studioSettings.resolvedBrandName,
                selectedLanguage = selectedLang,
                isSpeakerMuted = isSpeakerMuted,
                onSelectLanguage = viewModel::setLanguage,
                onToggleSpeakerMute = { viewModel.toggleSpeakerMute() },
                onOpenStudioSettings = { showStudioSettingsSheet = true }
            )

            // 2. Centerstage Responsive Voice Viewport
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val isCompactHeight = maxHeight < 460.dp
                val orbSize = when {
                    maxHeight < 360.dp -> 156.dp
                    isCompactHeight -> 192.dp
                    maxHeight < 580.dp -> 228.dp
                    else -> 252.dp
                }
                val transcriptMaxHeight = if (isCompactHeight) 92.dp else 134.dp

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Contextual Alerts & Confirmation Cards (only shown when active)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        NovaVoiceStatus(
                            presentation = statusPresentation,
                            isLiveConversationMode = isLiveConversationMode,
                            transientNotice = if (actionError == null && upgradePromptReason == null) {
                                transientStatusNotice
                            } else {
                                null
                            },
                            onToggleLiveMode = {
                                viewModel.toggleLiveConversationMode(!isLiveConversationMode)
                            }
                        )

                        AnimatedVisibility(
                            visible = pendingConfirmation != null,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            pendingConfirmation?.let { pending ->
                                GlassCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("voice_action_confirmation_card"),
                                    highlighted = true,
                                    contentPadding = PaddingValues(14.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Shield,
                                            contentDescription = null,
                                            tint = novaColors.statusWarning,
                                            modifier = Modifier.size(19.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.device_confirm_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = novaColors.statusWarning
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = pending.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { viewModel.cancelPendingDeviceAction() },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("voice_confirm_cancel_button")
                                        ) {
                                            Text(stringResource(R.string.chat_cancel))
                                        }
                                        Button(
                                            onClick = { viewModel.confirmPendingDeviceAction() },
                                            shape = RoundedCornerShape(12.dp),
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
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(R.string.device_confirm_execute))
                                        }
                                    }
                                }
                            }
                        }

                        if (upgradePromptReason != null) {
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("voice_upgrade_banner"),
                                highlighted = true,
                                contentPadding = PaddingValues(12.dp)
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
                                        modifier = Modifier.size(20.dp)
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
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("voice_upgrade_cta_button")
                                    ) {
                                        Text("Upgrade", style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        } else if (actionError != null) {
                            NovaErrorBanner(
                                message = actionError!!,
                                onRetry = { viewModel.clearError() }
                            )
                        }

                        if (suggestedSettings != null) {
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("voice_suggested_settings_card"),
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                Text(
                                    text = suggestedSettings!!.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Button(
                                    onClick = { viewModel.openSuggestedSettings() },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = novaColors.neonCyan.copy(alpha = 0.20f),
                                        contentColor = novaColors.neonCyan
                                    ),
                                    border = BorderStroke(1.dp, novaColors.neonCyan.copy(alpha = 0.50f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("voice_open_suggested_settings_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(suggestedSettings!!.label)
                                }
                            }
                        }
                    }

                    // Hero Centerstage: NovaOrb + Real RMS Audio Visualizer
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = if (isCompactHeight) 4.dp else 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 6.dp else 12.dp)
                    ) {
                        NovaOrb(
                            orbState = orbState,
                            size = orbSize,
                            ambientEnabled = ambientEnabled && isScreenResumed,
                            audioLevel = rmsLevel,
                            visualCoreMode = visualCoreMode,
                            onClick = handlePrimaryOrbClick
                        )

                        NovaAudioVisualizer(
                            orbState = orbState,
                            rmsLevel = rmsLevel,
                            isScreenVisible = isScreenResumed,
                            ambientEnabled = ambientEnabled,
                            modifier = Modifier
                                .fillMaxWidth(0.76f)
                                .height(34.dp)
                                .testTag("voice_audio_visualizer")
                        )
                    }

                    // Refined Compact Transcript & Response Panel (or Quick Suggestions)
                    NovaTranscriptPanel(
                        transcript = transcript,
                        assistantReply = assistantReply,
                        assistantCallsign = activeCallsign,
                        orbState = orbState,
                        sampleCommands = sampleCommands,
                        maxPanelHeight = transcriptMaxHeight,
                        onReplayAudio = { viewModel.replayLastResponse() },
                        onExpandTranscript = { showFullTranscriptSheet = true },
                        onSelectSampleCommand = { cmd -> viewModel.submitVoicePrompt(cmd) },
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
            }

            // 3. Docked Studio Controls (anchored cleanly above keyboard / bottom nav bar)
            NovaVoiceControlPanel(
                orbState = orbState,
                statusAccent = statusPresentation.accentColor,
                statusLabel = statusPresentation.label,
                isRecognitionAvailable = isRecognitionAvailable,
                hasAssistantReply = assistantReply.isNotBlank(),
                showKeyboardInput = showKeyboardInput,
                fallbackPrompt = fallbackPrompt,
                onFallbackPromptChange = { fallbackPrompt = it },
                onSubmitFallbackPrompt = {
                    val text = fallbackPrompt.trim()
                    if (text.isNotEmpty()) {
                        fallbackPrompt = ""
                        viewModel.submitVoicePrompt(text)
                    }
                },
                onToggleKeyboardInput = { showKeyboardInput = !showKeyboardInput },
                onPrimaryTriggerClick = handlePrimaryOrbClick,
                onStopSpeaking = { viewModel.stopSpeaking() },
                onInterruptAndSpeak = requestStartListening,
                onReplayLastResponse = { viewModel.replayLastResponse() },
                onOpenStudioSettings = { showStudioSettingsSheet = true }
            )
        }
    }
}
