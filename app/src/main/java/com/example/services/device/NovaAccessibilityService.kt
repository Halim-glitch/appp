package com.example.services.device

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Optional, privacy-preserving Android AccessibilityService dedicated exclusively to
 * user-triggered global system actions (such as locking the screen with biometric unlock
 * preserved via [GLOBAL_ACTION_LOCK_SCREEN], opening quick settings, or notifications).
 *
 * Does NOT inspect screen content or read passwords (`canRetrieveWindowContent = false`).
 */
class NovaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        Log.i(TAG, "NovaAccessibilityService connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally no-op: never scrapes screen content or keystrokes.
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instanceRef.get() === this) {
            instanceRef.clear()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instanceRef.get() === this) {
            instanceRef.clear()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NovaAccessibilitySvc"

        @Volatile
        private var instanceRef: WeakReference<NovaAccessibilityService> = WeakReference(null)

        fun isConnected(): Boolean = instanceRef.get() != null

        fun isEnabledInSystem(context: Context): Boolean {
            if (isConnected()) return true
            return try {
                val expectedComponent = ComponentName(
                    context.applicationContext,
                    NovaAccessibilityService::class.java
                )
                val enabledServices = Settings.Secure.getString(
                    context.applicationContext.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                if (enabledServices.isBlank()) return false
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabledServices)
                while (splitter.hasNext()) {
                    val item = splitter.next()
                    val parsed = ComponentName.unflattenFromString(item)
                    if (parsed != null && parsed == expectedComponent) {
                        return true
                    }
                }
                false
            } catch (_: Exception) {
                false
            }
        }

        fun lockScreen(): Boolean {
            val service = instanceRef.get() ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } catch (e: Exception) {
                Log.w(TAG, "GLOBAL_ACTION_LOCK_SCREEN failed", e)
                false
            }
        }

        fun openQuickSettings(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            } catch (_: Exception) {
                false
            }
        }

        fun openNotificationsShade(): Boolean {
            val service = instanceRef.get() ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            } catch (_: Exception) {
                false
            }
        }
    }
}
