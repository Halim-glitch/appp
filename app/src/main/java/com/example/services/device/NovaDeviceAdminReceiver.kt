package com.example.services.device

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * User-authorized Device Administrator receiver enabling instant screen locking
 * via [DevicePolicyManager.lockNow] when requested by Chat or Voice command.
 */
class NovaDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.i(TAG, "Device admin enabled for instant screen lock.")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Log.i(TAG, "Device admin disabled by user.")
    }

    companion object {
        private const val TAG = "NovaDeviceAdminReceiver"

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, NovaDeviceAdminReceiver::class.java)

        fun isAdminActive(context: Context): Boolean {
            return try {
                val dpm = context.applicationContext
                    .getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                    ?: return false
                dpm.isAdminActive(componentName(context))
            } catch (_: Exception) {
                false
            }
        }

        fun buildActivationIntent(context: Context, explanation: String): Intent {
            return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName(context))
                putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, explanation)
            }
        }

        fun lockDeviceNow(context: Context): Boolean {
            return try {
                val dpm = context.applicationContext
                    .getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                    ?: return false
                if (!dpm.isAdminActive(componentName(context))) return false
                dpm.lockNow()
                true
            } catch (e: Exception) {
                Log.w(TAG, "lockNow failed", e)
                false
            }
        }
    }
}
