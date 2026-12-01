package com.example.services.device

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Inspects real Android device telemetry and accurately reports supported hardware
 * and system controls (battery, RAM, storage, brightness, volume, lock screen, torch).
 */
class DeviceCapabilityManager(
    context: Context
) {
    private val appContext = context.applicationContext

    fun captureStatusSnapshot(): DeviceStatusSnapshot {
        val battery = readBatteryInfo()
        val (volStep, volMax, volPercent) = readMediaVolume()
        val brightness = readBrightnessPercent()
        val canWrite = canWriteSystemSettings()
        val (availGb, totalGb) = readStorageGb()
        val (availRamGb, totalRamGb) = readRamGb()
        val now = Date()

        val batteryOptIgnored = try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false
        } catch (_: Exception) {
            false
        }

        return DeviceStatusSnapshot(
            batteryPercent = battery.percent,
            isCharging = battery.isCharging,
            chargingSource = battery.sourceLabel,
            mediaVolumePercent = volPercent,
            mediaVolumeStep = volStep,
            mediaVolumeMax = volMax,
            brightnessPercent = brightness,
            canWriteSystemSettings = canWrite,
            deviceModel = readDeviceModel(),
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            availableStorageGb = availGb,
            totalStorageGb = totalGb,
            formattedTime = SimpleDateFormat("h:mm a", Locale.getDefault()).format(now),
            formattedDate = SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault()).format(now),
            availableRamGb = availRamGb,
            totalRamGb = totalRamGb,
            isAccessibilityEnabled = NovaAccessibilityService.isEnabledInSystem(appContext),
            isDeviceAdminActive = NovaDeviceAdminReceiver.isAdminActive(appContext),
            isBatteryOptimizationIgnored = batteryOptIgnored
        )
    }

    data class BatteryTelemetry(
        val percent: Int?,
        val isCharging: Boolean,
        val sourceLabel: String
    )

    fun readBatteryInfo(): BatteryTelemetry {
        return try {
            val intent = appContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val intentPercent = if (level >= 0 && scale > 0) {
                ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
            } else {
                null
            }

            val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val bmCapacity = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 }

            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val source = when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "AC Power"
                BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
                else -> if (isCharging) "Charging" else "Battery"
            }

            BatteryTelemetry(
                percent = intentPercent ?: bmCapacity,
                isCharging = isCharging,
                sourceLabel = source
            )
        } catch (_: Exception) {
            BatteryTelemetry(percent = null, isCharging = false, sourceLabel = "Unavailable")
        }
    }

    fun readMediaVolume(): Triple<Int, Int, Int> {
        return try {
            val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return Triple(0, 15, 0)
            val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val percent = ((current * 100f) / max).roundToInt().coerceIn(0, 100)
            Triple(current, max, percent)
        } catch (_: Exception) {
            Triple(0, 15, 0)
        }
    }

    fun readBrightnessPercent(): Int? {
        return try {
            val raw = Settings.System.getInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS
            )
            ((raw.coerceIn(0, 255) * 100f) / 255f).roundToInt().coerceIn(0, 100)
        } catch (_: Exception) {
            null
        }
    }

    fun canWriteSystemSettings(): Boolean {
        return try {
            Settings.System.canWrite(appContext)
        } catch (_: Exception) {
            false
        }
    }

    fun readStorageGb(): Pair<Double?, Double?> {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val availableBytes = stat.availableBytes.toDouble()
            val totalBytes = stat.totalBytes.toDouble()
            val gb = 1024.0 * 1024.0 * 1024.0
            val avail = ((availableBytes / gb) * 10.0).roundToInt() / 10.0
            val total = ((totalBytes / gb) * 10.0).roundToInt() / 10.0
            avail to total
        } catch (_: Exception) {
            null to null
        }
    }

    fun readRamGb(): Pair<Double?, Double?> {
        return try {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return null to null
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val gb = 1024.0 * 1024.0 * 1024.0
            val avail = ((info.availMem.toDouble() / gb) * 10.0).roundToInt() / 10.0
            val total = ((info.totalMem.toDouble() / gb) * 10.0).roundToInt() / 10.0
            avail to total
        } catch (_: Exception) {
            null to null
        }
    }

    fun readDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return if (model.startsWith(manufacturer, ignoreCase = true)) {
            model.replaceFirstChar { it.uppercase() }
        } else {
            "${manufacturer.replaceFirstChar { it.uppercase() }} $model".trim()
        }.ifBlank { "Android Device" }
    }

    fun capabilityMatrix(): List<DeviceCapabilityItem> = listOf(
        DeviceCapabilityItem(
            name = "Flashlight / Torch, Media & Ring Volume",
            supportLevel = CapabilitySupportLevel.DIRECT_API,
            detail = "Directly controlled via CameraManager.setTorchMode and AudioManager streams."
        ),
        DeviceCapabilityItem(
            name = "Battery, Storage, Live RAM & Date/Time",
            supportLevel = CapabilitySupportLevel.DIRECT_API,
            detail = "Read live via BatteryManager, StatFs, ActivityManager.MemoryInfo, and Build APIs."
        ),
        DeviceCapabilityItem(
            name = "Launch Any App, Phone Calls & WhatsApp",
            supportLevel = CapabilitySupportLevel.DIRECT_API,
            detail = "Launches installed apps, places/dials calls, and drafts WhatsApp messages via Android intents."
        ),
        DeviceCapabilityItem(
            name = "Lock & Wake Screen",
            supportLevel = CapabilitySupportLevel.PERMISSION_REQUIRED,
            detail = "Locks instantly via Accessibility Global Action or Device Administrator; wakes screen via PowerManager WakeLock."
        ),
        DeviceCapabilityItem(
            name = "Screen Brightness & Do Not Disturb",
            supportLevel = CapabilitySupportLevel.PERMISSION_REQUIRED,
            detail = "Adjusts brightness via WRITE_SETTINGS and toggles Do Not Disturb via Notification Policy Access."
        ),
        DeviceCapabilityItem(
            name = "Alarms, Clock & Safe Dialer",
            supportLevel = CapabilitySupportLevel.DIRECT_API,
            detail = "Creates alarms via AlarmClock.ACTION_SET_ALARM and initiates calls with explicit confirmation."
        ),
        DeviceCapabilityItem(
            name = "Wi-Fi, Bluetooth & Airplane Mode",
            supportLevel = CapabilitySupportLevel.SETTINGS_REDIRECT,
            detail = "Opens official Android 15 Connectivity Panels and Settings screens for 1-tap switching."
        )
    )
}
