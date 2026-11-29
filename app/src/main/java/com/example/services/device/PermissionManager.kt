package com.example.services.device

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Audits real Android permission status, supplies transparent rationales before
 * requesting access, and avoids repeatedly nagging users after denial.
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
        val micGranted = isMicrophoneGranted()
        val micDenied = !micGranted && wasPermissionPreviouslyDenied(KEY_MICROPHONE)

        val notifGranted = isNotificationsGranted()
        val notifDenied = !notifGranted && wasPermissionPreviouslyDenied(KEY_NOTIFICATIONS)
        val notifRuntimeSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        val writeGranted = isWriteSettingsGranted()
        val accessibilityEnabled = isAccessibilityEnabled()
        val deviceAdminActive = isDeviceAdminActive()
        val batteryOptIgnored = isBatteryOptimizationIgnored()
        val callGranted = isCallPhoneGranted()
        val callDenied = !callGranted && wasPermissionPreviouslyDenied(KEY_CALL_PHONE)

        return listOf(
            ManagedPermissionInfo(
                id = KEY_MICROPHONE,
                title = "Microphone Access",
                status = when {
                    micGranted -> PermissionAccessStatus.GRANTED
                    micDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Captures spoken voice commands and hands-free wake words in foreground and background mode.",
                instructions = if (micGranted) {
                    "Active. Disable anytime in Android Settings → Apps → Permissions."
                } else if (micDenied) {
                    "Previously declined. Enable Microphone manually in App Settings."
                } else {
                    "Tap Grant Access to enable live voice and wake-word detection."
                },
                canRequestRuntime = !micGranted && !micDenied,
                settingsTarget = "app_details"
            ),
            ManagedPermissionInfo(
                id = KEY_NOTIFICATIONS,
                title = "Notifications (Background Voice Status)",
                status = when {
                    notifGranted -> PermissionAccessStatus.GRANTED
                    notifDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Shows a clean, low-profile ongoing indicator while Background Hands-Free Mode is active.",
                instructions = if (notifGranted) {
                    "Enabled. Manage notification channels in Android App Notification Settings."
                } else if (notifDenied || !notifRuntimeSupported) {
                    "Enable or disable manually in Android App Notification Settings."
                } else {
                    "Recommended on Android 13+ for hands-free background listening status."
                },
                canRequestRuntime = !notifGranted && !notifDenied && notifRuntimeSupported,
                settingsTarget = "notifications"
            ),
            ManagedPermissionInfo(
                id = KEY_WRITE_SETTINGS,
                title = "Modify System Settings (Brightness)",
                status = if (writeGranted) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.NOT_GRANTED
                },
                purpose = "Allows your assistant to adjust screen brightness directly on voice or chat command.",
                instructions = if (writeGranted) {
                    "Allowed. Revoke anytime in Settings → Special app access → Modify system settings."
                } else {
                    "Open Modify System Settings and toggle Allow to unlock instant brightness control."
                },
                canRequestRuntime = false,
                settingsTarget = "write_settings"
            ),
            ManagedPermissionInfo(
                id = KEY_ACCESSIBILITY,
                title = "Accessibility Service (Biometric-Safe Screen Lock)",
                status = if (accessibilityEnabled) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Enables instant voice-triggered screen locking (keeping fingerprint/face unlock active) without reading screen content.",
                instructions = if (accessibilityEnabled) {
                    "Active. Saying \"Lock my phone\" locks immediately via Android Global Action."
                } else {
                    "Open Accessibility Settings and enable Assistant System Control for biometric-safe screen locking."
                },
                canRequestRuntime = false,
                settingsTarget = "accessibility"
            ),
            ManagedPermissionInfo(
                id = KEY_DEVICE_ADMIN,
                title = "Device Administrator (Instant Screen Lock)",
                status = if (deviceAdminActive) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Alternative system authority for DevicePolicyManager.lockNow() when you ask your assistant to lock your phone.",
                instructions = if (deviceAdminActive) {
                    "Active. Device Administrator lock permission is enabled."
                } else {
                    "Tap Open Settings to activate Device Admin screen lock (can be deactivated anytime)."
                },
                canRequestRuntime = false,
                settingsTarget = "device_admin"
            ),
            ManagedPermissionInfo(
                id = KEY_BATTERY_OPTIMIZATION,
                title = "Unrestricted Background Battery",
                status = if (batteryOptIgnored) {
                    PermissionAccessStatus.GRANTED
                } else {
                    PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Prevents Android OS from killing the Background Hands-Free Wake-Word service while the app is minimized.",
                instructions = if (batteryOptIgnored) {
                    "Unrestricted. Background wake-word service stays reliably alive."
                } else {
                    "Tap Open Settings to exempt the assistant from battery optimization."
                },
                canRequestRuntime = false,
                settingsTarget = "battery_optimization"
            ),
            ManagedPermissionInfo(
                id = KEY_CALL_PHONE,
                title = "Direct Phone Calls (Optional)",
                status = when {
                    callGranted -> PermissionAccessStatus.GRANTED
                    callDenied -> PermissionAccessStatus.DENIED_USE_SETTINGS
                    else -> PermissionAccessStatus.OPTIONAL_NOT_ENABLED
                },
                purpose = "Allows voice-initiated phone calls directly; if off, the assistant safely pre-fills the Phone Dialer instead.",
                instructions = if (callGranted) {
                    "Allowed. Voice call commands dial immediately."
                } else {
                    "Optional: Grant for instant calling, or keep off to review numbers in the Dialer first."
                },
                canRequestRuntime = !callGranted && !callDenied,
                settingsTarget = "app_details"
            )
        )
    }

    companion object {
        private const val PREFS_NAME = "nova_permission_state"
        const val KEY_MICROPHONE = "microphone"
        const val KEY_NOTIFICATIONS = "notifications"
        const val KEY_WRITE_SETTINGS = "write_settings"
        const val KEY_USAGE_ACCESS = "usage_access"
        const val KEY_ACCESSIBILITY = "accessibility"
        const val KEY_DEVICE_ADMIN = "device_admin"
        const val KEY_BATTERY_OPTIMIZATION = "battery_optimization"
        const val KEY_CALL_PHONE = "call_phone"
    }
}
