package com.example.services.device

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.example.MainActivity
import kotlin.math.roundToInt

/**
 * Executes validated [StructuredDeviceCommand] instances using official Android APIs:
 * - Accessibility / DevicePolicyManager screen lock
 * - PowerManager WakeLock + assistant front-bring for wake/unlock
 * - CameraManager torch/flashlight control
 * - AudioManager media & ring volume + playback controls
 * - System brightness (WRITE_SETTINGS)
 * - Real-time battery, storage, RAM, date/time, device model telemetry
 * - Universal app launcher, phone calls/dialer, and WhatsApp messaging
 */
class DeviceActionExecutor(
    context: Context,
    private val capabilityManager: DeviceCapabilityManager,
    private val permissionManager: PermissionManager
) {
    private val appContext = context.applicationContext

    @Volatile
    private var lastKnownTorchState: Boolean = false

    private val cameraManager: CameraManager? by lazy {
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    }

    init {
        registerTorchCallbackSafely()
    }

    private fun registerTorchCallbackSafely() {
        try {
            cameraManager?.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        lastKnownTorchState = enabled
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (_: Exception) {
            // Safe ignore on devices/emulators without camera flash service
        }
    }

    fun execute(command: StructuredDeviceCommand): DeviceExecutionResult {
        return try {
            when (command.action) {
                DeviceActionType.OPEN_SETTINGS -> openSettingsScreen(command.target)
                DeviceActionType.GET_BRIGHTNESS -> readBrightness()
                DeviceActionType.SET_BRIGHTNESS -> setBrightness(command.value ?: -1)
                DeviceActionType.ADJUST_VOLUME -> adjustStreamVolume(AudioManager.STREAM_MUSIC, command.target, "media")
                DeviceActionType.SET_VOLUME -> setStreamVolume(AudioManager.STREAM_MUSIC, command.value ?: -1, "Media")
                DeviceActionType.ADJUST_RING_VOLUME -> adjustStreamVolume(AudioManager.STREAM_RING, command.target, "ring")
                DeviceActionType.SET_RING_VOLUME -> setStreamVolume(AudioManager.STREAM_RING, command.value ?: -1, "Ring")
                DeviceActionType.MEDIA_CONTROL -> controlMediaPlayback(command.target)
                DeviceActionType.TOGGLE_FLASHLIGHT -> toggleFlashlight(command.target)
                DeviceActionType.LOCK_SCREEN -> lockScreen()
                DeviceActionType.WAKE_SCREEN -> wakeScreen()
                DeviceActionType.OPEN_APP -> launchInstalledApp(command.target)
                DeviceActionType.OPEN_CAMERA -> openCamera()
                DeviceActionType.OPEN_DIALER -> openDialer()
                DeviceActionType.MAKE_CALL -> initiatePhoneCall(command.target)
                DeviceActionType.OPEN_MESSAGING -> openMessaging()
                DeviceActionType.SEND_WHATSAPP -> sendWhatsAppMessage(command.target, command.secondaryText.orEmpty())
                DeviceActionType.GET_BATTERY_STATUS -> readBatteryStatus()
                DeviceActionType.GET_DATE_TIME -> readDateTime()
                DeviceActionType.GET_DEVICE_INFO -> readDeviceInfo()
                DeviceActionType.GET_STORAGE_INFO -> readStorageInfo()
                DeviceActionType.SET_DO_NOT_DISTURB -> setDoNotDisturb(command.target)
                DeviceActionType.SET_ALARM -> setAlarm(
                    hour = command.value,
                    minute = command.secondaryText?.toIntOrNull() ?: 0,
                    label = command.target
                )
                DeviceActionType.UNSUPPORTED -> DeviceExecutionResult.Unsupported(
                    explanation = command.reason ?: "This action is not supported on Android.",
                    suggestedSettingsTarget = command.fallbackSettingsTarget
                )
            }
        } catch (e: SecurityException) {
            DeviceExecutionResult.Failed(
                message = "Android blocked this action due to missing permission or system restriction.",
                suggestedSettingsTarget = command.fallbackSettingsTarget ?: "app_details"
            )
        } catch (e: Exception) {
            DeviceExecutionResult.Failed(
                message = e.localizedMessage ?: "Device action could not be completed.",
                suggestedSettingsTarget = command.fallbackSettingsTarget
            )
        }
    }

    fun openSettingsScreen(target: String): DeviceExecutionResult {
        val normalized = target.lowercase()
        val (intent, label) = buildSettingsIntent(normalized)
        val result = launchActivitySafely(
            intent = intent,
            successMessage = "Opened $label.",
            failureMessage = "Could not open $label on this device.",
            action = DeviceActionType.OPEN_SETTINGS,
            fallbackSettings = if (normalized != "main") "main" else null
        )
        // Fallback for battery_optimization if direct request intent isn't resolvable on OEM ROM
        if (result is DeviceExecutionResult.Failed && normalized == "battery_optimization") {
            return launchActivitySafely(
                intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                successMessage = "Opened Battery Optimization Settings.",
                failureMessage = "Could not open Battery Optimization Settings.",
                action = DeviceActionType.OPEN_SETTINGS,
                fallbackSettings = "app_details"
            )
        }
        return result
    }

    internal fun buildSettingsIntent(target: String): Pair<Intent, String> {
        val pkgUri = Uri.fromParts("package", appContext.packageName, null)
        return when (target) {
            "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS) to "Wi-Fi Settings"
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS) to "Bluetooth Settings"
            "mobile_network" -> Intent(Settings.ACTION_DATA_ROAMING_SETTINGS) to "Mobile Network Settings"
            "internet" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) to "Internet Connectivity Panel"
                } else {
                    Intent(Settings.ACTION_WIRELESS_SETTINGS) to "Wireless & Network Settings"
                }
            }
            "airplane_mode" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS) to "Airplane Mode Settings"
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS) to "Display Settings"
            "dark_mode" -> Intent(Settings.ACTION_DISPLAY_SETTINGS) to "Display & Dark Theme Settings"
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS) to "Sound & Volume Settings"
            "notifications" -> {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
                    }
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                }
                intent to "App Notification Settings"
            }
            "write_settings" -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri) to "Modify System Settings"
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri) to "Display Over Other Apps"
            "usage_access" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS) to "App Usage Access Settings"
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) to "Accessibility Settings"
            "device_admin" -> NovaDeviceAdminReceiver.buildActivationIntent(
                context = appContext,
                explanation = "Allows your personal assistant to lock your screen instantly on command."
            ) to "Device Administrator Activation"
            "battery_optimization" -> Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                pkgUri
            ) to "Battery Optimization Exemption"
            "dnd_policy" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) to "Do Not Disturb Access Settings"
            "notification_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) to "Notification Listener Settings"
            "app_details" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri) to "App Settings"
            else -> Intent(Settings.ACTION_SETTINGS) to "Android Settings"
        }
    }

    private fun lockScreen(): DeviceExecutionResult {
        // 1. Prefer Accessibility GLOBAL_ACTION_LOCK_SCREEN (API 28+) so fingerprint/face unlock stays active
        if (NovaAccessibilityService.lockScreen()) {
            return DeviceExecutionResult.Executed(
                action = DeviceActionType.LOCK_SCREEN,
                message = "Screen locked."
            )
        }
        // 2. Fallback to DevicePolicyManager.lockNow() when Device Admin is active
        if (NovaDeviceAdminReceiver.lockDeviceNow(appContext)) {
            return DeviceExecutionResult.Executed(
                action = DeviceActionType.LOCK_SCREEN,
                message = "Screen locked via Device Administrator."
            )
        }
        // 3. Neither authority enabled yet -> guide user with 1-tap Settings launch
        val target = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) "accessibility" else "device_admin"
        return DeviceExecutionResult.PermissionRequired(
            permissionId = if (target == "accessibility") {
                PermissionManager.KEY_ACCESSIBILITY
            } else {
                PermissionManager.KEY_DEVICE_ADMIN
            },
            title = if (target == "accessibility") {
                "Enable Accessibility Service or Device Admin"
            } else {
                "Activate Device Administrator"
            },
            rationale = "To lock your phone immediately by voice or chat, enable Assistant System Control in Accessibility Settings or activate Device Administrator in the Permissions tab.",
            settingsTarget = target
        )
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(): DeviceExecutionResult {
        try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                val wakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "NovaAssistant:WakeScreen"
                )
                wakeLock.acquire(4_000L)
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        if (wakeLock.isHeld) wakeLock.release()
                    } catch (_: Exception) {
                    }
                }, 4_000L)
            }
        } catch (_: Exception) {
            // Continue launching activity with setTurnScreenOn/setShowWhenLocked
        }

        val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isDeviceLocked = keyguard?.isKeyguardLocked == true

        val wakeIntent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_WAKE_ASSISTANT_OVERLAY, true)
        }
        return try {
            appContext.startActivity(wakeIntent)
            if (isDeviceLocked) {
                DeviceExecutionResult.Executed(
                    action = DeviceActionType.WAKE_SCREEN,
                    message = "Screen woken and lock screen shown. Android requires you to unlock your device with your PIN, pattern, password, or biometrics before I can continue."
                )
            } else {
                DeviceExecutionResult.Executed(
                    action = DeviceActionType.WAKE_SCREEN,
                    message = "Screen woken and assistant brought to the front."
                )
            }
        } catch (e: Exception) {
            DeviceExecutionResult.Failed(
                message = e.localizedMessage ?: "Unable to wake and bring assistant to the front."
            )
        }
    }

    private fun toggleFlashlight(desiredMode: String): DeviceExecutionResult {
        val cm = cameraManager
            ?: return DeviceExecutionResult.Failed("Camera flashlight hardware is unavailable on this device.")

        val flashCameraId = try {
            val ids = cm.cameraIdList
            // Prefer back-facing camera with flash
            ids.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: ids.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) {
            null
        } ?: return DeviceExecutionResult.Failed("No flashlight / torch hardware was detected on this device.")

        val targetEnabled = when (desiredMode.lowercase()) {
            "on", "true", "enable", "1" -> true
            "off", "false", "disable", "0" -> false
            else -> !lastKnownTorchState
        }

        return try {
            cm.setTorchMode(flashCameraId, targetEnabled)
            lastKnownTorchState = targetEnabled
            DeviceExecutionResult.Executed(
                action = DeviceActionType.TOGGLE_FLASHLIGHT,
                message = if (targetEnabled) "Flashlight turned on." else "Flashlight turned off."
            )
        } catch (e: Exception) {
            DeviceExecutionResult.Failed(
                message = "Could not change flashlight state: ${e.localizedMessage ?: "camera may be in use"}."
            )
        }
    }

    private fun readBrightness(): DeviceExecutionResult {
        val level = capabilityManager.readBrightnessPercent()
        return if (level != null) {
            DeviceExecutionResult.Executed(
                action = DeviceActionType.GET_BRIGHTNESS,
                message = "Current screen brightness is $level%.",
                detail = if (permissionManager.isWriteSettingsGranted()) {
                    "System brightness write access is enabled."
                } else {
                    "Grant Modify System Settings to allow direct brightness control."
                }
            )
        } else {
            DeviceExecutionResult.Failed(
                message = "Unable to read system screen brightness on this device.",
                suggestedSettingsTarget = "display"
            )
        }
    }

    private fun setBrightness(percent: Int): DeviceExecutionResult {
        if (percent !in 0..100) {
            return DeviceExecutionResult.Failed(
                message = "Brightness must be between 0% and 100%.",
                suggestedSettingsTarget = "display"
            )
        }
        if (!permissionManager.isWriteSettingsGranted()) {
            return DeviceExecutionResult.PermissionRequired(
                permissionId = PermissionManager.KEY_WRITE_SETTINGS,
                title = "Modify System Settings Required",
                rationale = "Android requires the 'Modify system settings' permission before screen brightness can be changed directly.",
                settingsTarget = "write_settings"
            )
        }

        val rawValue = ((percent / 100f) * 255f).roundToInt().coerceIn(1, 255)
        return try {
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val written = Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                rawValue
            )
            if (written) {
                val verifiedPct = capabilityManager.readBrightnessPercent()
                DeviceExecutionResult.Executed(
                    action = DeviceActionType.SET_BRIGHTNESS,
                    message = if (verifiedPct != null) {
                        "Screen brightness set to $percent% (verified at $verifiedPct%)."
                    } else {
                        "Screen brightness set to $percent%."
                    },
                    detail = "Manual brightness mode enabled ($rawValue/255)."
                )
            } else {
                DeviceExecutionResult.Failed(
                    message = "Android rejected the brightness update.",
                    suggestedSettingsTarget = "display"
                )
            }
        } catch (_: SecurityException) {
            DeviceExecutionResult.PermissionRequired(
                permissionId = PermissionManager.KEY_WRITE_SETTINGS,
                title = "Modify System Settings Required",
                rationale = "Grant Modify System Settings to adjust brightness directly.",
                settingsTarget = "write_settings"
            )
        }
    }

    private fun adjustStreamVolume(
        streamType: Int,
        direction: String,
        streamLabel: String
    ): DeviceExecutionResult {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return DeviceExecutionResult.Failed("Audio service unavailable.", "sound")

        val max = audio.getStreamMaxVolume(streamType).coerceAtLeast(1)
        try {
            when (direction) {
                "up" -> audio.adjustStreamVolume(
                    streamType,
                    AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI
                )
                "down" -> audio.adjustStreamVolume(
                    streamType,
                    AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
                "mute" -> audio.setStreamVolume(
                    streamType,
                    0,
                    AudioManager.FLAG_SHOW_UI
                )
                else -> return DeviceExecutionResult.Failed("Unknown volume direction.", "sound")
            }
        } catch (_: SecurityException) {
            return DeviceExecutionResult.Failed(
                message = "Do Not Disturb is blocking $streamLabel volume changes.",
                suggestedSettingsTarget = "sound"
            )
        }

        val updated = audio.getStreamVolume(streamType)
        val pct = ((updated * 100f) / max).roundToInt().coerceIn(0, 100)
        val verb = when (direction) {
            "up" -> "Increased"
            "down" -> "Decreased"
            else -> "Muted"
        }
        val actionType = if (streamType == AudioManager.STREAM_RING) {
            DeviceActionType.ADJUST_RING_VOLUME
        } else {
            DeviceActionType.ADJUST_VOLUME
        }
        return DeviceExecutionResult.Executed(
            action = actionType,
            message = "$verb $streamLabel volume. Current level: $pct% ($updated/$max)."
        )
    }

    private fun setStreamVolume(
        streamType: Int,
        percent: Int,
        streamTitle: String
    ): DeviceExecutionResult {
        if (percent !in 0..100) {
            return DeviceExecutionResult.Failed("Volume must be between 0% and 100%.", "sound")
        }
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return DeviceExecutionResult.Failed("Audio service unavailable.", "sound")

        val max = audio.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val targetIndex = ((percent / 100f) * max).roundToInt().coerceIn(0, max)
        try {
            audio.setStreamVolume(streamType, targetIndex, AudioManager.FLAG_SHOW_UI)
        } catch (_: SecurityException) {
            return DeviceExecutionResult.Failed(
                message = "Do Not Disturb prevented changing $streamTitle volume.",
                suggestedSettingsTarget = "sound"
            )
        }
        val actual = audio.getStreamVolume(streamType)
        val actualPct = ((actual * 100f) / max).roundToInt().coerceIn(0, 100)
        val actionType = if (streamType == AudioManager.STREAM_RING) {
            DeviceActionType.SET_RING_VOLUME
        } else {
            DeviceActionType.SET_VOLUME
        }
        return DeviceExecutionResult.Executed(
            action = actionType,
            message = "$streamTitle volume set to $actualPct% ($actual/$max)."
        )
    }

    private fun controlMediaPlayback(mediaCommand: String): DeviceExecutionResult {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return DeviceExecutionResult.Failed("Audio service unavailable.")

        val keyCode = when (mediaCommand) {
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return DeviceExecutionResult.Failed("Unsupported media command.")
        }

        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))

        val label = when (mediaCommand) {
            "play_pause" -> "Toggled media play/pause"
            "next" -> "Skipped to next media track"
            "previous" -> "Returned to previous media track"
            else -> "Stopped media playback"
        }
        return DeviceExecutionResult.Executed(
            action = DeviceActionType.MEDIA_CONTROL,
            message = "$label via Android media session controls."
        )
    }

    private fun launchInstalledApp(appNameQuery: String): DeviceExecutionResult {
        val pm = appContext.packageManager
        val normalized = appNameQuery.trim().lowercase()

        // 1. Check well-known package aliases first
        val knownPkg = KNOWN_APP_PACKAGES[normalized]
        if (knownPkg != null) {
            val knownIntent = pm.getLaunchIntentForPackage(knownPkg)
            if (knownIntent != null) {
                return launchActivitySafely(
                    intent = knownIntent,
                    successMessage = "Opened ${appNameQuery.replaceFirstChar { it.uppercase() }}.",
                    failureMessage = "Could not launch $appNameQuery.",
                    action = DeviceActionType.OPEN_APP
                )
            }
        }

        // 2. Search installed launcher apps via manifest <queries> (no QUERY_ALL_PACKAGES!)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolvedApps = pm.queryIntentActivities(launcherIntent, 0)
        val matched = resolvedApps.firstOrNull { info ->
            val label = info.loadLabel(pm)?.toString().orEmpty().lowercase()
            label == normalized || label.contains(normalized) || normalized.contains(label)
        }

        if (matched != null) {
            val pkg = matched.activityInfo.packageName
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                val appLabel = matched.loadLabel(pm)?.toString().orEmpty().ifBlank { appNameQuery }
                return launchActivitySafely(
                    intent = launch,
                    successMessage = "Opened $appLabel.",
                    failureMessage = "Unable to open $appLabel.",
                    action = DeviceActionType.OPEN_APP
                )
            }
        }

        return DeviceExecutionResult.Failed(
            message = "'$appNameQuery' does not appear to be installed on this device."
        )
    }

    private fun openCamera(): DeviceExecutionResult {
        val stillCamera = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        val intent = if (stillCamera.resolveActivity(appContext.packageManager) != null) {
            stillCamera
        } else {
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        }
        return launchActivitySafely(
            intent = intent,
            successMessage = "Opened the Camera app.",
            failureMessage = "No camera app is available on this device.",
            action = DeviceActionType.OPEN_CAMERA
        )
    }

    private fun openDialer(): DeviceExecutionResult {
        val intent = Intent(Intent.ACTION_DIAL)
        return launchActivitySafely(
            intent = intent,
            successMessage = "Opened the Phone Dialer.",
            failureMessage = "No phone dialer app is installed on this device.",
            action = DeviceActionType.OPEN_DIALER
        )
    }

    private fun initiatePhoneCall(rawTarget: String, enableSpeaker: Boolean = false): DeviceExecutionResult {
        var resolvedName: String? = null
        var sanitizedDigits = rawTarget.replace(Regex("[^0-9+*#]"), "")

        if (sanitizedDigits.length < 3 && rawTarget.any { it.isLetter() }) {
            when (val resolution = ContactsLookupHelper.resolveContactSafely(appContext, rawTarget)) {
                is ContactResolutionOutcome.Unique -> {
                    resolvedName = resolution.contact.displayName
                    sanitizedDigits = resolution.contact.normalizedDigits
                }
                is ContactResolutionOutcome.Ambiguous -> {
                    return DeviceExecutionResult.Failed(message = resolution.message)
                }
                is ContactResolutionOutcome.PermissionRequired -> {
                    return DeviceExecutionResult.PermissionRequired(
                        permissionId = PermissionManager.KEY_CONTACTS,
                        title = "Contacts Permission Required",
                        rationale = resolution.message,
                        settingsTarget = "app_details"
                    )
                }
                is ContactResolutionOutcome.NotFound -> {
                    return DeviceExecutionResult.Failed(message = resolution.message)
                }
                is ContactResolutionOutcome.InvalidQuery -> {
                    return DeviceExecutionResult.Failed(message = resolution.message)
                }
            }
        }

        if (sanitizedDigits.isBlank()) {
            return openDialer()
        }
        val uri = Uri.parse("tel:${Uri.encode(sanitizedDigits)}")
        val canDirectCall = permissionManager.isCallPhoneGranted()
        val intent = Intent(if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
        val displayLabel = resolvedName?.let { "$it ($sanitizedDigits)" } ?: sanitizedDigits
        val successMsg = if (canDirectCall) {
            "Initiated phone call to $displayLabel."
        } else {
            "Opened the Phone Dialer with $displayLabel (direct call permission not granted; tap Call to dial)."
        }
        val result = launchActivitySafely(
            intent = intent,
            successMessage = successMsg,
            failureMessage = "Could not open phone dialer for $displayLabel.",
            action = DeviceActionType.MAKE_CALL
        )
        if (result is DeviceExecutionResult.Executed && enableSpeaker) {
            val verified = enableSpeakerphoneAndVerify()
            val speakerNote = if (verified) {
                "Speakerphone verified active."
            } else {
                "Could not verify speakerphone state automatically; toggle Speaker on the call screen if needed."
            }
            return result.copy(detail = speakerNote)
        }
        if (result is DeviceExecutionResult.Failed && canDirectCall) {
            return launchActivitySafely(
                intent = Intent(Intent.ACTION_DIAL, uri),
                successMessage = "Opened the Phone Dialer with $displayLabel.",
                failureMessage = "No phone dialer app is available on this device.",
                action = DeviceActionType.MAKE_CALL
            )
        }
        return result
    }

    /**
     * Enables speakerphone using supported Android AudioManager APIs (`setCommunicationDevice`
     * on API 31+ with fallback to `isSpeakerphoneOn`), verifies the active audio route, and
     * resets audio mode to [AudioManager.MODE_NORMAL] once the call ends.
     */
    @Suppress("DEPRECATION")
    fun enableSpeakerphoneAndVerify(): Boolean {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            val verified = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speakerDevice = audio.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speakerDevice != null) {
                    val requested = audio.setCommunicationDevice(speakerDevice)
                    requested && audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    false
                }
            } else {
                audio.mode = AudioManager.MODE_IN_COMMUNICATION
                audio.isSpeakerphoneOn = true
                audio.isSpeakerphoneOn
            }
            if (verified) {
                scheduleAudioModeResetWhenCallEnds(audio)
            }
            verified
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun scheduleAudioModeResetWhenCallEnds(audio: AudioManager) {
        val handler = Handler(Looper.getMainLooper())
        val checkRunnable = object : Runnable {
            var checksRemaining = 24 // Up to ~2 minutes polling while call settles
            override fun run() {
                try {
                    val inCall = audio.mode == AudioManager.MODE_IN_CALL ||
                        audio.mode == AudioManager.MODE_RINGTONE
                    if (!inCall && checksRemaining < 22) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            audio.clearCommunicationDevice()
                        } else {
                            audio.isSpeakerphoneOn = false
                        }
                        audio.mode = AudioManager.MODE_NORMAL
                        return
                    }
                    if (checksRemaining > 0) {
                        checksRemaining--
                        handler.postDelayed(this, 5_000L)
                    }
                } catch (_: Exception) {
                }
            }
        }
        handler.postDelayed(checkRunnable, 5_000L)
    }

    private fun openMessaging(): DeviceExecutionResult {
        val appMessaging = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
        val intent = if (appMessaging.resolveActivity(appContext.packageManager) != null) {
            appMessaging
        } else {
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))
        }
        return launchActivitySafely(
            intent = intent,
            successMessage = "Opened your Messaging app.",
            failureMessage = "No messaging app is installed on this device.",
            action = DeviceActionType.OPEN_MESSAGING
        )
    }

    private fun sendWhatsAppMessage(recipient: String, message: String): DeviceExecutionResult {
        val pm = appContext.packageManager
        val digitsOnly = recipient.replace(Regex("[^0-9]"), "")
        val hasWhatsApp = pm.getLaunchIntentForPackage("com.whatsapp") != null
        val hasWhatsAppBiz = pm.getLaunchIntentForPackage("com.whatsapp.w4b") != null
        val whatsappPkg = when {
            hasWhatsApp -> "com.whatsapp"
            hasWhatsAppBiz -> "com.whatsapp.w4b"
            else -> null
        }

        // 1. Direct wa.me deep link when phone number digits are provided
        if (digitsOnly.length >= 7) {
            val encodedMsg = Uri.encode(message)
            val url = if (message.isNotBlank()) {
                "https://wa.me/$digitsOnly?text=$encodedMsg"
            } else {
                "https://wa.me/$digitsOnly"
            }
            val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                if (whatsappPkg != null) setPackage(whatsappPkg)
            }
            val res = launchActivitySafely(
                intent = waIntent,
                successMessage = if (message.isNotBlank()) {
                    "Opened WhatsApp chat with $recipient with your message ready to send."
                } else {
                    "Opened WhatsApp chat with $recipient."
                },
                failureMessage = "Could not open WhatsApp chat.",
                action = DeviceActionType.SEND_WHATSAPP
            )
            if (res is DeviceExecutionResult.Executed) return res
        }

        // 2. Draft message directly into WhatsApp picker if WhatsApp is installed
        if (whatsappPkg != null) {
            if (message.isNotBlank()) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage(whatsappPkg)
                    putExtra(Intent.EXTRA_TEXT, message)
                }
                val res = launchActivitySafely(
                    intent = shareIntent,
                    successMessage = "Drafted your WhatsApp message—pick ${recipient.ifBlank { "the contact" }} to send.",
                    failureMessage = "Could not draft message in WhatsApp.",
                    action = DeviceActionType.SEND_WHATSAPP
                )
                if (res is DeviceExecutionResult.Executed) return res
            }
            val launchWa = pm.getLaunchIntentForPackage(whatsappPkg)
            if (launchWa != null) {
                return launchActivitySafely(
                    intent = launchWa,
                    successMessage = "Opened WhatsApp.",
                    failureMessage = "Could not launch WhatsApp.",
                    action = DeviceActionType.SEND_WHATSAPP
                )
            }
        }

        // 3. Fallback to SMS composer if WhatsApp is not installed
        val smsUri = Uri.parse("smsto:${Uri.encode(digitsOnly)}")
        val smsIntent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
            if (message.isNotBlank()) putExtra("sms_body", message)
        }
        return launchActivitySafely(
            intent = smsIntent,
            successMessage = "WhatsApp is not installed, so I drafted the message in your default Messaging app.",
            failureMessage = "Neither WhatsApp nor an SMS app was found on this device.",
            action = DeviceActionType.SEND_WHATSAPP
        )
    }

    private fun readBatteryStatus(): DeviceExecutionResult {
        val info = capabilityManager.readBatteryInfo()
        val levelText = info.percent?.let { "$it%" } ?: "unavailable"
        val chargeText = if (info.isCharging) "charging via ${info.sourceLabel}" else "not charging"
        return DeviceExecutionResult.Executed(
            action = DeviceActionType.GET_BATTERY_STATUS,
            message = "Your battery level is $levelText and currently $chargeText."
        )
    }

    private fun readDateTime(): DeviceExecutionResult {
        val snap = capabilityManager.captureStatusSnapshot()
        return DeviceExecutionResult.Executed(
            action = DeviceActionType.GET_DATE_TIME,
            message = "It is ${snap.formattedTime} on ${snap.formattedDate}."
        )
    }

    private fun readDeviceInfo(): DeviceExecutionResult {
        val snap = capabilityManager.captureStatusSnapshot()
        val ramPart = if (snap.availableRamGb != null && snap.totalRamGb != null) {
            " Available RAM: ${snap.availableRamGb} GB of ${snap.totalRamGb} GB."
        } else {
            ""
        }
        return DeviceExecutionResult.Executed(
            action = DeviceActionType.GET_DEVICE_INFO,
            message = "This device is ${snap.deviceModel} running ${snap.androidVersion}. Current time is ${snap.formattedTime} on ${snap.formattedDate}.$ramPart"
        )
    }

    private fun readStorageInfo(): DeviceExecutionResult {
        val (avail, total) = capabilityManager.readStorageGb()
        val (availRam, totalRam) = capabilityManager.readRamGb()
        val storageText = if (avail != null && total != null) {
            "Available internal storage: $avail GB free out of $total GB."
        } else {
            "Internal storage metrics unavailable."
        }
        val ramText = if (availRam != null && totalRam != null) {
            " Available RAM: $availRam GB free out of $totalRam GB."
        } else {
            ""
        }
        return if (avail != null || availRam != null) {
            DeviceExecutionResult.Executed(
                action = DeviceActionType.GET_STORAGE_INFO,
                message = "$storageText$ramText".trim()
            )
        } else {
            DeviceExecutionResult.Failed("Unable to read internal storage or RAM metrics.")
        }
    }

    private fun setDoNotDisturb(desiredMode: String): DeviceExecutionResult {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return DeviceExecutionResult.Failed("Notification service unavailable.", "dnd_policy")

        if (!nm.isNotificationPolicyAccessGranted) {
            return DeviceExecutionResult.PermissionRequired(
                permissionId = PermissionManager.KEY_DND_POLICY,
                title = "Do Not Disturb Access Required",
                rationale = "Android requires Notification Policy Access before Nova can switch Do Not Disturb on or off.",
                settingsTarget = "dnd_policy"
            )
        }

        val currentlyEnabled = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val enable = when (desiredMode.lowercase()) {
            "on", "true", "enable", "1" -> true
            "off", "false", "disable", "0" -> false
            else -> !currentlyEnabled
        }
        return try {
            val filter = if (enable) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            nm.setInterruptionFilter(filter)
            DeviceExecutionResult.Executed(
                action = DeviceActionType.SET_DO_NOT_DISTURB,
                message = if (enable) "Do Not Disturb turned on." else "Do Not Disturb turned off."
            )
        } catch (_: SecurityException) {
            DeviceExecutionResult.PermissionRequired(
                permissionId = PermissionManager.KEY_DND_POLICY,
                title = "Do Not Disturb Access Required",
                rationale = "Grant Do Not Disturb access in Android Settings to toggle Do Not Disturb.",
                settingsTarget = "dnd_policy"
            )
        }
    }

    private fun setAlarm(hour: Int?, minute: Int, label: String): DeviceExecutionResult {
        val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            if (hour != null && hour in 0..23) {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            }
            if (label.isNotBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
            }
            // Keep UI visible for transparency and Android 15 compatibility across OEM clock apps
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        val formattedTime = if (hour != null) {
            String.format(java.util.Locale.US, "%02d:%02d", hour, minute.coerceIn(0, 59))
        } else {
            "your requested time"
        }
        val result = launchActivitySafely(
            intent = alarmIntent,
            successMessage = "Opened your Clock app to set an alarm for $formattedTime.",
            failureMessage = "No Clock/Alarm app responded to AlarmClock intent.",
            action = DeviceActionType.SET_ALARM
        )
        if (result is DeviceExecutionResult.Failed) {
            val showAlarms = Intent(AlarmClock.ACTION_SHOW_ALARMS)
            return launchActivitySafely(
                intent = showAlarms,
                successMessage = "Opened Alarms so you can confirm the alarm for $formattedTime.",
                failureMessage = "Could not open an Alarm or Clock app on this device.",
                action = DeviceActionType.SET_ALARM
            )
        }
        return result
    }

    private fun launchActivitySafely(
        intent: Intent,
        successMessage: String,
        failureMessage: String,
        action: DeviceActionType,
        fallbackSettings: String? = null
    ): DeviceExecutionResult {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = intent.resolveActivity(appContext.packageManager)
        if (resolved == null) {
            return DeviceExecutionResult.Failed(
                message = failureMessage,
                suggestedSettingsTarget = fallbackSettings
            )
        }
        return try {
            appContext.startActivity(intent)
            DeviceExecutionResult.Executed(action = action, message = successMessage)
        } catch (_: ActivityNotFoundException) {
            DeviceExecutionResult.Failed(
                message = failureMessage,
                suggestedSettingsTarget = fallbackSettings
            )
        }
    }

    companion object {
        private val KNOWN_APP_PACKAGES = mapOf(
            "youtube" to "com.google.android.youtube",
            "chrome" to "com.android.chrome",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "spotify" to "com.spotify.music",
            "whatsapp" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b",
            "instagram" to "com.instagram.android",
            "telegram" to "org.telegram.messenger",
            "gmail" to "com.google.android.gm",
            "calendar" to "com.google.android.calendar",
            "clock" to "com.google.android.deskclock",
            "calculator" to "com.google.android.calculator"
        )
    }
}
