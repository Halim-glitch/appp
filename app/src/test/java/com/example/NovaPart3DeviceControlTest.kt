package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.services.device.DeviceActionExecutor
import com.example.services.device.DeviceActionHistory
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceActionValidator
import com.example.services.device.DeviceCapabilityManager
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.PermissionAccessStatus
import com.example.services.device.PermissionManager
import com.example.services.device.StructuredDeviceCommand
import com.example.services.device.VoiceCommandParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NovaPart3DeviceControlTest {

    private lateinit var app: Application
    private lateinit var capabilityManager: DeviceCapabilityManager
    private lateinit var permissionManager: PermissionManager
    private lateinit var parser: VoiceCommandParser
    private lateinit var validator: DeviceActionValidator
    private lateinit var executor: DeviceActionExecutor
    private lateinit var repository: DeviceControlRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        capabilityManager = DeviceCapabilityManager(app)
        permissionManager = PermissionManager(app)
        parser = VoiceCommandParser(enableGeminiFallback = false)
        validator = DeviceActionValidator()
        executor = DeviceActionExecutor(app, capabilityManager, permissionManager)
        repository = DeviceControlRepository(
            capabilityManager = capabilityManager,
            permissionManager = permissionManager,
            parser = parser,
            validator = validator,
            executor = executor,
            history = null
        )
    }

    @Test
    fun wifiAndBluetoothSettingsIntentsResolveAndExecute() = runTest {
        val shadowPm = Shadows.shadowOf(app.packageManager)

        val wifiComponent = ComponentName("com.android.settings", "com.android.settings.WifiSettings")
        shadowPm.addActivityIfNotPresent(wifiComponent)
        shadowPm.addIntentFilterForActivity(
            wifiComponent,
            IntentFilter(Settings.ACTION_WIFI_SETTINGS).apply { addCategory(Intent.CATEGORY_DEFAULT) }
        )

        val btComponent = ComponentName("com.android.settings", "com.android.settings.BluetoothSettings")
        shadowPm.addActivityIfNotPresent(btComponent)
        shadowPm.addIntentFilterForActivity(
            btComponent,
            IntentFilter(Settings.ACTION_BLUETOOTH_SETTINGS).apply { addCategory(Intent.CATEGORY_DEFAULT) }
        )

        val wifiResult = repository.processNaturalLanguageCommand("Hey Nova, open Wi-Fi settings.")
        assertTrue(wifiResult is DeviceExecutionResult.Executed)
        val startedWifi = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedWifi)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, startedWifi.action)

        val btResult = repository.processNaturalLanguageCommand("Nova, open Bluetooth settings.")
        assertTrue(btResult is DeviceExecutionResult.Executed)
        val startedBt = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedBt)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, startedBt.action)
    }

    @Test
    fun installedAppLaunchesAndMissingAppFailsCleanly() = runTest {
        val shadowPm = Shadows.shadowOf(app.packageManager)
        val ytComponent = ComponentName("com.google.android.youtube", "com.google.android.youtube.HomeActivity")
        shadowPm.addActivityIfNotPresent(ytComponent)
        shadowPm.addIntentFilterForActivity(
            ytComponent,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        )

        val launchResult = repository.processNaturalLanguageCommand("Nova, open YouTube.")
        assertTrue(launchResult is DeviceExecutionResult.Executed)
        val startedYt = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedYt)
        assertEquals("com.google.android.youtube", startedYt.component?.packageName ?: startedYt.`package`)

        val missingResult = repository.processNaturalLanguageCommand("Nova, open NonExistentQuantumApp.")
        assertTrue(missingResult is DeviceExecutionResult.Failed)
    }

    @Test
    fun batteryLevelAndChargingStatusAreReadAccurately() = runTest {
        val batteryIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 78)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
            putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
        }
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(batteryIntent)

        val result = repository.processNaturalLanguageCommand("Nova, tell me my battery level.")
        assertTrue(result is DeviceExecutionResult.Executed)
        val executed = result as DeviceExecutionResult.Executed
        assertEquals(DeviceActionType.GET_BATTERY_STATUS, executed.action)
        assertTrue(executed.message.contains("78%"))
        assertTrue(executed.message.contains("charging via AC Power"))
    }

    @Test
    fun brightnessReadAndPermissionGatedWriteWithConfirmation() = runTest {
        Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)

        var writeSettingsAllowed = false
        val controlledPermissions = PermissionManager(app) { writeSettingsAllowed }
        val controlledExecutor = DeviceActionExecutor(app, capabilityManager, controlledPermissions)
        val controlledRepo = DeviceControlRepository(
            capabilityManager = capabilityManager,
            permissionManager = controlledPermissions,
            parser = parser,
            validator = validator,
            executor = controlledExecutor,
            history = null
        )

        val readResult = controlledRepo.processNaturalLanguageCommand("Nova, what is my current brightness?")
        assertTrue("Expected Executed for readBrightness, got $readResult", readResult is DeviceExecutionResult.Executed)
        assertTrue((readResult as DeviceExecutionResult.Executed).message.contains("50%"))

        val setResult = controlledRepo.processNaturalLanguageCommand("Nova, set brightness to 70 percent.")
        assertTrue("Expected NeedsConfirmation for setBrightness, got $setResult", setResult is DeviceExecutionResult.NeedsConfirmation)
        val confirm = setResult as DeviceExecutionResult.NeedsConfirmation
        assertEquals(DeviceActionType.SET_BRIGHTNESS, confirm.command.action)
        assertEquals(70, confirm.command.value)

        // Confirming without WRITE_SETTINGS granted must return PermissionRequired (never fake success)
        writeSettingsAllowed = false
        val deniedResult = controlledRepo.processStructuredCommand(confirm.command, confirmed = true)
        assertTrue("Expected PermissionRequired when WRITE_SETTINGS denied, got $deniedResult", deniedResult is DeviceExecutionResult.PermissionRequired)
        val permReq = deniedResult as DeviceExecutionResult.PermissionRequired
        assertEquals(PermissionManager.KEY_WRITE_SETTINGS, permReq.permissionId)
        assertEquals("write_settings", permReq.settingsTarget)

        // Confirming with WRITE_SETTINGS granted updates system brightness cleanly
        writeSettingsAllowed = true
        val grantedResult = controlledRepo.processStructuredCommand(confirm.command, confirmed = true)
        assertTrue("Expected Executed when WRITE_SETTINGS granted, got $grantedResult", grantedResult is DeviceExecutionResult.Executed)
        assertTrue((grantedResult as DeviceExecutionResult.Executed).message.contains("70%"))
    }

    @Test
    fun mediaVolumeIncreaseDecreaseAndSetWorkThroughAudioManager() = runTest {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(10)
        val baseline = (max / 2).coerceAtLeast(2)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, baseline, 0)

        val upResult = repository.processNaturalLanguageCommand("Nova, increase media volume.")
        assertTrue(upResult is DeviceExecutionResult.Executed)
        assertTrue(audio.getStreamVolume(AudioManager.STREAM_MUSIC) >= baseline)

        val afterUp = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val downResult = repository.processNaturalLanguageCommand("Nova, decrease media volume.")
        assertTrue(downResult is DeviceExecutionResult.Executed)
        assertTrue(audio.getStreamVolume(AudioManager.STREAM_MUSIC) <= afterUp)

        val setMidResult = repository.processNaturalLanguageCommand("Nova, set media volume to 50 percent.")
        assertTrue(setMidResult is DeviceExecutionResult.Executed)

        val setHighResult = repository.processNaturalLanguageCommand("Nova, set media volume to 95 percent.")
        assertTrue(setHighResult is DeviceExecutionResult.NeedsConfirmation)
    }

    @Test
    fun permissionManagerTracksDenialsWithoutNaggingAndDisclosesNoAccessibility() {
        assertTrue(permissionManager.canPromptRuntimeAgain(PermissionManager.KEY_MICROPHONE))
        permissionManager.recordPermissionResult(PermissionManager.KEY_MICROPHONE, granted = false)
        assertFalse(permissionManager.canPromptRuntimeAgain(PermissionManager.KEY_MICROPHONE))

        val audited = permissionManager.auditAllPermissions()
        val mic = audited.first { it.id == PermissionManager.KEY_MICROPHONE }
        assertEquals(PermissionAccessStatus.DENIED_USE_SETTINGS, mic.status)
        assertFalse(mic.canRequestRuntime)

        val accessibility = audited.first { it.id == PermissionManager.KEY_ACCESSIBILITY }
        assertEquals(PermissionAccessStatus.NOT_USED_BY_DESIGN, accessibility.status)
        assertNull(accessibility.settingsTarget)
    }

    @Test
    fun voiceCommandParserHandlesEnglishHinglishRestrictedTogglesAndGeminiJson() = runTest {
        val restrictedWifi = repository.processNaturalLanguageCommand("Hey Nova, turn off Wi-Fi")
        assertTrue(restrictedWifi is DeviceExecutionResult.Unsupported)
        assertEquals("wifi", (restrictedWifi as DeviceExecutionResult.Unsupported).suggestedSettingsTarget)

        val hinglishVol = parser.parseLocally("Nova, volume badha do")
        assertNotNull(hinglishVol)
        assertEquals(DeviceActionType.ADJUST_VOLUME, hinglishVol!!.action)
        assertEquals("up", hinglishVol.target)

        val chatPrompt = parser.parse("Explain how black holes radiate energy.")
        assertNull(chatPrompt)

        val geminiValidJson = """
            {
              "is_device_command": true,
              "action": "open_settings",
              "target": "bluetooth",
              "requires_confirmation": false
            }
        """.trimIndent()
        val parsedJson = parser.parseStructuredJson("pair my headphones", geminiValidJson)
        assertNotNull(parsedJson)
        assertEquals(DeviceActionType.OPEN_SETTINGS, parsedJson!!.action)
        assertEquals("bluetooth", parsedJson.target)

        val geminiChatJson = """{"is_device_command": false, "action": "unsupported"}"""
        assertNull(parser.parseStructuredJson("tell me a joke", geminiChatJson))
    }

    @Test
    fun validatorBlocksShellInjectionAndRequiresConfirmationForSensitiveApps() {
        val shellAttempt = StructuredDeviceCommand(
            rawCommand = "open wifi && rm -rf /",
            action = DeviceActionType.OPEN_SETTINGS,
            target = "wifi"
        )
        assertTrue(validator.validate(shellAttempt) is DeviceActionValidator.ValidationOutcome.Rejected)

        val rootAttempt = StructuredDeviceCommand(
            rawCommand = "su -c reboot",
            action = DeviceActionType.OPEN_APP,
            target = "su"
        )
        assertTrue(validator.validate(rootAttempt) is DeviceActionValidator.ValidationOutcome.Rejected)

        val dialerOutcome = validator.validate(
            StructuredDeviceCommand(rawCommand = "open dialer", action = DeviceActionType.OPEN_DIALER)
        )
        assertTrue(dialerOutcome is DeviceActionValidator.ValidationOutcome.Valid)
        assertTrue((dialerOutcome as DeviceActionValidator.ValidationOutcome.Valid).command.requiresConfirmation)

        val msgOutcome = validator.validate(
            StructuredDeviceCommand(rawCommand = "open messages", action = DeviceActionType.OPEN_MESSAGING)
        )
        assertTrue(msgOutcome is DeviceActionValidator.ValidationOutcome.Valid)
        assertTrue((msgOutcome as DeviceActionValidator.ValidationOutcome.Valid).command.requiresConfirmation)
    }

    @Test
    fun historySanitizerRedactsSensitiveData() {
        val sampleKey = "AI" + "zaSyDemo1234567890SecretValue"
        val raw = "send otp 998877 to user@example.com with key $sampleKey and pin: 4455"
        val sanitized = DeviceActionHistory.sanitizeForHistory(raw)

        assertFalse(sanitized.contains(sampleKey))
        assertFalse(sanitized.contains("user@example.com"))
        assertFalse(sanitized.contains("998877"))
        assertFalse(sanitized.contains("4455"))
        assertTrue(sanitized.contains("[REDACTED_KEY]"))
        assertTrue(sanitized.contains("[REDACTED_EMAIL]"))
    }
}
