package com.example.services.device

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Audits real Android permission status across all unified assistant capabilities:
 * Accessibility Service, Screen Capture (MediaProjection) & Overlay, Contacts & Phone,
 * Photos & Media, Modify System Settings, Device Admin, Microphone, Notifications, and Battery.
 */
class PermissionManager(
    context: Context,
    private val writeSettingsChecker: (() -> Boolean)? = null
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isMicrophoneGranted(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun isNotificationsGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }
    }

    fun isWriteSettingsGranted(): Boolean {
        writeSettingsChecker?.let { return it() }
        return try {
            Settings.System.canWrite(appContext)
        } catch (_: Exception) {
            false
        }
    }

    fun isOverlayPermissionGranted(): Boolean {
        return try {
            Settings.canDrawOverlays(appContext)
        } catch (_: Exception) {
            false
        }
    }

    fun isScreenVisionActive(): Boolean = ScreenVisionCaptureService.isActive()

    fun isContactsGranted(): Boolean =
        ContactsLookupHelper.isContactsPermissionGranted(appContext)

    fun isMediaImagesGranted(): Boolean =
        MediaGalleryHelper.isPhotosPermissionGranted(appContext)

    fun isCallPhoneGranted(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

    fun isAccessibilityEnabled(): Boolean =
        NovaAccessibilityService.isEnabledInSystem(appContext)

    fun isDeviceAdminActive(): Boolean =
        NovaDeviceAdminReceiver.isAdminActive(appContext)

    fun isBatteryOptimizationIgnored(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return false
            pm.isIgnoringBatteryOptimizations(appContext.packageName)
        } catch (_: Exception) {
            false
        }
    }

    fun isNotificationListenerEnabled(): Boolean =
        NovaNotificationListenerService.isEnabledInSystem(appContext)

    fun isDndPolicyAccessGranted(): Boolean {
        return try {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false
            nm.isNotificationPolicyAccessGranted
        } catch (_: Exception) {
            false
        }
    }

    fun isOnboardingSetupCompleted(): Boolean =
        prefs.getBoolean(PREF_ONBOARDING_COMPLETED, false)

    fun setOnboardingSetupCompleted(completed: Boolean) {
        prefs.edit().putBoolean(PREF_ONBOARDING_COMPLETED, completed).apply()
    }

    fun isPermissionSkipped(permissionKey: String): Boolean =
        prefs.getBoolean("skipped_$permissionKey", false)

    fun setPermissionSkipped(permissionKey: String, skipped: Boolean) {
        prefs.edit().putBoolean("skipped_$permissionKey", skipped).apply()
    }

    fun isUsageAccessGranted(): Boolean {
        return try {
            val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    appContext.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    appContext.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun wasPermissionPreviouslyDenied(permissionKey: String): Boolean =
        prefs.getBoolean("denied_$permissionKey", false)

    fun recordPermissionResult(permissionKey: String, granted: Boolean) {
        prefs.edit().putBoolean("denied_$permissionKey", !granted).apply()
    }

    fun canPromptRuntimeAgain(permissionKey: String): Boolean =
        !wasPermissionPreviouslyDenied(permissionKey)

    fun auditAllPermissions(): List<ManagedPermissionInfo> {
        val accessibilityEnabled = isAccessibilityEnabled()
        val screenVisionActive = isScreenVisionActive()
        val overlayGranted = isOverlayPermissionGranted()

        val contactsGranted = isContactsGranted()
        val contactsDenied = !contactsGranted && wasPermissionPreviouslyDenied(KEY_CONTACTS)

        val callGranted = isCallPhoneGranted()
        val callDenied = !callGranted && wasPermissionPreviouslyDenied(KEY_CALL_PHONE)

        val mediaGranted = isMediaImagesGranted()
        val mediaDenied = !mediaGranted && wasPermissionPreviouslyDenied(KEY_MEDIA_IMAGES)

        val writeGranted = isWriteSettingsGranted()
        val deviceAdminActive = isDeviceAdminActive()

        val micGranted = isMicrophoneGranted()
        val micDenied = !micGranted && wasPermissionPreviouslyDenied(KEY_MICROPHONE)

        val notifGranted = isNotificationsGranted()
        val notifDenied = !notifGranted && wasPermissionPreviouslyDenied(KEY_NOTIFICATIONS)
        val notifRuntimeSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        val batteryOptIgnored = isBatteryOptimizationIgnored()
        val notifListenerEnabled = isNotificationListenerEnabled()
        val dndPolicyGranted = isDndPolicyAccessGranted()

        return listOf(
            // 1. Accessibility Service (Full autonomous screen control, auto-click, typing & scrolling)
            ManagedPermissionInfo(
                id = KEY_ACCESSIBILITY,
                title = "Accessibility Service (Full Screen Control)",
                status = if (accessibilityEnabled) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Powers autonomous UI control: reading visible screens, tapping buttons (WhatsApp Send, YouTube Subscribe), typing replies, scrolling Instagram Reels, screenshots, and screen lock.",
                instructions = if (accessibilityEnabled) {
                    "Active. Autonomous app control, screen UI reading, and biometric-safe lock are ready."
                } else {
                    "Tap Open Settings → Installed Apps → Assistant System Control → Turn ON."
                },
                canRequestRuntime = false,
                settingsTarget = "accessibility"
            ),
            // 2A. Live Screen Vision (MediaProjection)
            ManagedPermissionInfo(
                id = KEY_SCREEN_VISION,
                title = "Screen Capture (Live Screen Vision)",
                status = if (screenVisionActive) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Captures your live screen frame on demand when you ask \"Look at my screen\", \"Read this message\", or \"Reply to this chat\".",
                instructions = if (screenVisionActive) {
                    "Live Screen Vision is ACTIVE. Tap Disable Vision anytime to stop screen capture."
                } else {
                    "Tap Grant Access to start the Android MediaProjection screen vision session."
                },
                canRequestRuntime = true,
                settingsTarget = null
            ),
            // 2B. Overlay Permission (Display Over Other Apps)
            ManagedPermissionInfo(
                id = KEY_OVERLAY,
                title = "Display Over Other Apps (Overlay)",
                status = if (overlayGranted) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Allows hands-free assistant overlays and seamless switching back while operating other apps.",
                instructions = if (overlayGranted) {
                    "Allowed. Assistant overlay can display cleanly over other apps."
                } else {
                    "Tap Open Settings and toggle Allow display over other apps."
                },
                canRequestRuntime = false,
                settingsTarget = "overlay"
            ),
            // 3A. Contacts Access
            ManagedPermissionInfo(
                id = KEY_CONTACTS,
                title = "Contacts Access (Calling & WhatsApp)",
                status = when {
                    contactsGranted -> PermissionAccessStatus.GRANTED
                    contactsDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Resolves spoken contact names (like \"Call Mom\" or \"WhatsApp Rahul\") directly from your phone book.",
                instructions = if (contactsGranted) {
                    "Granted. Voice and chat commands can look up saved contacts automatically."
                } else if (contactsDenied) {
                    "Previously declined. Enable Contacts in Android App Settings."
                } else {
                    "Tap Grant Access to unlock calling and WhatsApp messaging by contact name."
                },
                canRequestRuntime = !contactsGranted && !contactsDenied,
                settingsTarget = "app_details"
            ),
            // 3B. Direct Phone Calls
            ManagedPermissionInfo(
                id = KEY_CALL_PHONE,
                title = "Phone Call Access (Hands-Free Dialing)",
                status = when {
                    callGranted -> PermissionAccessStatus.GRANTED
                    callDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Places hands-free phone calls immediately (with optional speakerphone); if off, opens the Dialer instead.",
                instructions = if (callGranted) {
                    "Granted. Commands like \"Call Mom on speaker\" dial right away."
                } else if (callDenied) {
                    "Previously declined. Enable Phone permission in Android App Settings."
                } else {
                    "Tap Grant Access for instant hands-free phone calls."
                },
                canRequestRuntime = !callGranted && !callDenied,
                settingsTarget = "app_details"
            ),
            // 4. Storage / Photos & Media Access
            ManagedPermissionInfo(
                id = KEY_MEDIA_IMAGES,
                title = "Photos & Media Access (Gallery Share)",
                status = when {
                    mediaGranted -> PermissionAccessStatus.GRANTED
                    mediaDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Searches photos in your Gallery by folder or date and shares selected images directly to WhatsApp, Instagram, or Telegram.",
                instructions = if (mediaGranted) {
                    "Granted. Say \"Find my latest photo and share it on WhatsApp\"."
                } else if (mediaDenied) {
                    "Previously declined. Enable Photos & Media in Android App Settings."
                } else {
                    "Tap Grant Access to enable Gallery photo search and hands-free sharing."
                },
                canRequestRuntime = !mediaGranted && !mediaDenied,
                settingsTarget = "app_details"
            ),
            // 5A. Modify System Settings
            ManagedPermissionInfo(
                id = KEY_WRITE_SETTINGS,
                title = "Modify System Settings (Brightness)",
                status = if (writeGranted) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Allows direct screen brightness adjustment on voice or chat command.",
                instructions = if (writeGranted) {
                    "Allowed. Direct brightness control is active."
                } else {
                    "Tap Open Settings and toggle Allow modifying system settings."
                },
                canRequestRuntime = false,
                settingsTarget = "write_settings"
            ),
            // 5B. Device Administrator
            ManagedPermissionInfo(
                id = KEY_DEVICE_ADMIN,
                title = "Device Administrator (Instant Screen Lock)",
                status = if (deviceAdminActive) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Backup hardware lock authority via DevicePolicyManager when you ask to lock your phone.",
                instructions = if (deviceAdminActive) {
                    "Active. Device Administrator lock permission is enabled."
                } else {
                    "Optional backup alongside Accessibility: tap Open Settings to activate."
                },
                canRequestRuntime = false,
                settingsTarget = "device_admin"
            ),
            // Core Audio, Background Notifications & Battery
            ManagedPermissionInfo(
                id = KEY_MICROPHONE,
                title = "Microphone Access (Live Voice & Wake Word)",
                status = when {
                    micGranted -> PermissionAccessStatus.GRANTED
                    micDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Captures continuous live voice conversations and background wake words.",
                instructions = if (micGranted) {
                    "Active. Continuous Live Voice Mode and wake-word listening are ready."
                } else if (micDenied) {
                    "Previously declined. Enable Microphone in Android App Settings."
                } else {
                    "Tap Grant Access to enable live voice conversation."
                },
                canRequestRuntime = !micGranted && !micDenied,
                settingsTarget = "app_details"
            ),
            ManagedPermissionInfo(
                id = KEY_NOTIFICATIONS,
                title = "Notifications (Live Vision & Background Voice)",
                status = when {
                    notifGranted -> PermissionAccessStatus.GRANTED
                    notifDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Shows a clean ongoing status bar indicator while Live Screen Vision or Background Hands-Free Voice is active.",
                instructions = if (notifGranted) {
                    "Enabled. Manage channels in Android App Notification Settings."
                } else if (notifDenied || !notifRuntimeSupported) {
                    "Enable manually in Android App Notification Settings."
                } else {
                    "Tap Grant Access for active background voice & screen vision status."
                },
                canRequestRuntime = !notifGranted && !notifDenied && notifRuntimeSupported,
                settingsTarget = "notifications"
            ),
            ManagedPermissionInfo(
                id = KEY_BATTERY_OPTIMIZATION,
                title = "Unrestricted Background Battery",
                status = if (batteryOptIgnored) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Keeps Background Hands-Free Wake-Word and Live Screen Vision alive reliably when minimized.",
                instructions = if (batteryOptIgnored) {
                    "Unrestricted. Background services stay reliably active."
                } else {
                    "Tap Open Settings to exempt your assistant from battery optimization."
                },
                canRequestRuntime = false,
                settingsTarget = "battery_optimization"
            ),
            ManagedPermissionInfo(
                id = KEY_NOTIFICATION_LISTENER,
                title = "Notification Listener Access (Optional)",
                status = if (notifListenerEnabled) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Optional permission that lets Nova check notification state when you ask—never reads or logs notifications in the background.",
                instructions = if (notifListenerEnabled) {
                    "Enabled. Manage anytime in Android Notification Access Settings."
                } else {
                    "Optional: Tap Open Settings → Nova AI → Allow notification access."
                },
                canRequestRuntime = false,
                settingsTarget = "notification_listener"
            ),
            ManagedPermissionInfo(
                id = KEY_DND_POLICY,
                title = "Do Not Disturb Access (Notification Policy)",
                status = if (dndPolicyGranted) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Allows Nova to switch Do Not Disturb on or off directly on Android 15 when you ask.",
                instructions = if (dndPolicyGranted) {
                    "Granted. Say \"Turn on Do Not Disturb\" or \"DND band karo\"."
                } else {
                    "Optional: Tap Open Settings → Nova AI → Allow Do Not Disturb access."
                },
                canRequestRuntime = false,
                settingsTarget = "dnd_policy"
            )
        )
    }

    companion object {
        private const val PREFS_NAME = "nova_permission_state"
        private const val PREF_ONBOARDING_COMPLETED = "onboarding_permissions_completed"
        const val KEY_MICROPHONE = "microphone"
        const val KEY_NOTIFICATIONS = "notifications"
        const val KEY_WRITE_SETTINGS = "write_settings"
        const val KEY_USAGE_ACCESS = "usage_access"
        const val KEY_ACCESSIBILITY = "accessibility"
        const val KEY_SCREEN_VISION = "screen_vision"
        const val KEY_OVERLAY = "overlay"
        const val KEY_CONTACTS = "contacts"
        const val KEY_MEDIA_IMAGES = "media_images"
        const val KEY_DEVICE_ADMIN = "device_admin"
        const val KEY_BATTERY_OPTIMIZATION = "battery_optimization"
        const val KEY_CALL_PHONE = "call_phone"
        const val KEY_NOTIFICATION_LISTENER = "notification_listener"
        const val KEY_DND_POLICY = "dnd_policy"

        /**
         * Ordered 9-step core permission checklist for Android 15 setup wizard.
         */
        val CORE_SETUP_PERMISSION_IDS: List<String> = listOf(
            KEY_MICROPHONE,
            KEY_ACCESSIBILITY,
            KEY_SCREEN_VISION,
            KEY_OVERLAY,
            KEY_NOTIFICATION_LISTENER,
            KEY_WRITE_SETTINGS,
            KEY_BATTERY_OPTIMIZATION,
            KEY_NOTIFICATIONS,
            KEY_DND_POLICY
        )
    }
}
