package com.example.services.device

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Minimal opt-in Android NotificationListenerService.
 *
 * Privacy guarantee:
 * - Never logs, persists, or transmits notification payloads in the background.
 * - Exists strictly so users who explicitly grant Notification Listener access
 *   in the Permission Setup screen have verified Android OS permission status.
 */
class NovaNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnectedFlag = true
    }

    override fun onListenerDisconnected() {
        isConnectedFlag = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Privacy-by-design: no background notification scraping or logging.
    }

    companion object {
        @Volatile
        private var isConnectedFlag: Boolean = false

        fun isConnected(): Boolean = isConnectedFlag

        fun isEnabledInSystem(context: Context): Boolean {
            return try {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                val expectedFlat = ComponentName(
                    context.applicationContext,
                    NovaNotificationListenerService::class.java
                ).flattenToString()
                val expectedShort = ComponentName(
                    context.applicationContext,
                    NovaNotificationListenerService::class.java
                ).flattenToShortString()
                enabled.split(':').any { entry ->
                    entry.equals(expectedFlat, ignoreCase = true) ||
                        entry.equals(expectedShort, ignoreCase = true) ||
                        entry.contains(context.packageName, ignoreCase = true)
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
