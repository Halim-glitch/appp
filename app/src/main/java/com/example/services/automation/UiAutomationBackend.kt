package com.example.services.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.example.services.device.AccessibilityActionResult
import com.example.services.device.DeviceActionType
import com.example.services.device.DeviceControlRepository
import com.example.services.device.DeviceExecutionResult
import com.example.services.device.NovaAccessibilityService
import com.example.services.device.ScreenCaptureOutcome
import com.example.services.device.ScreenPrivacyGuard
import com.example.services.device.ScreenUiTreeSnapshot
import com.example.services.device.ScreenVisionCaptureService
import com.example.services.device.StructuredDeviceCommand
import com.example.services.device.ToolExecutionStatus
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.content
import android.graphics.BitmapFactory
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Platform abstraction for observing the Android screen and performing verified UI actions.
 * Backed by [AndroidUiAutomationBackend] in production and deterministic fakes in JVM unit tests.
 */
interface UiAutomationBackend {
    fun isAccessibilityConnected(): Boolean
    fun currentForegroundPackage(): String
    fun captureScreenTree(maxNodes: Int = 160): ScreenUiTreeSnapshot?
    fun clickTarget(query: String, occurrenceIndex: Int? = null, allowSensitiveConfirmed: Boolean = false): AccessibilityActionResult
    fun longClickTarget(query: String, occurrenceIndex: Int? = null, allowSensitiveConfirmed: Boolean = false): AccessibilityActionResult
    fun inputText(text: String, fieldHint: String? = null, submit: Boolean = false): AccessibilityActionResult
    fun scroll(direction: String): AccessibilityActionResult
    fun seekSlider(progressFraction: Float): AccessibilityActionResult
    fun tapNormalizedFallback(xFraction: Float, yFraction: Float): Boolean
    fun goBack(): Boolean
    suspend fun launchApp(appName: String, packageHint: String = ""): Boolean
    suspend fun openUriInApp(uriString: String, packageHint: String = ""): Boolean
    suspend fun openSettingsTarget(target: String): Boolean
    suspend fun openUninstallFlow(packageNameOrApp: String): AccessibilityActionResult
    suspend fun visualOcrFallback(targetDescription: String, screenFingerprint: String): VisualTargetMatch?
}

/**
 * Production Android implementation backed by [NovaAccessibilityService], [DeviceControlRepository],
 * and on-demand [ScreenVisionCaptureService] + Gemini Vision OCR fallback when Accessibility nodes
 * are unavailable or incomplete.
 */
class AndroidUiAutomationBackend(
    private val appContext: Context,
    private val deviceControlRepository: DeviceControlRepository
) : UiAutomationBackend {

    private var lastOcrFingerprint: String = ""
    private var lastOcrTarget: String = ""

    override fun isAccessibilityConnected(): Boolean = NovaAccessibilityService.isConnected()

    override fun currentForegroundPackage(): String = NovaAccessibilityService.currentForegroundPackage()

    override fun captureScreenTree(maxNodes: Int): ScreenUiTreeSnapshot? =
        NovaAccessibilityService.captureUiTreeSummary(maxNodes = maxNodes)

    override fun clickTarget(
        query: String,
        occurrenceIndex: Int?,
        allowSensitiveConfirmed: Boolean
    ): AccessibilityActionResult = NovaAccessibilityService.clickByTextOrDescription(
        query = query,
        occurrenceIndex = occurrenceIndex,
        allowSensitiveConfirmed = allowSensitiveConfirmed
    )

    override fun longClickTarget(
        query: String,
        occurrenceIndex: Int?,
        allowSensitiveConfirmed: Boolean
    ): AccessibilityActionResult = NovaAccessibilityService.longClickByTextOrDescription(
        query = query,
        occurrenceIndex = occurrenceIndex,
        allowSensitiveConfirmed = allowSensitiveConfirmed
    )

    override fun inputText(text: String, fieldHint: String?, submit: Boolean): AccessibilityActionResult =
        NovaAccessibilityService.inputText(text = text, targetFieldHint = fieldHint, autoClickSubmit = submit)

    override fun scroll(direction: String): AccessibilityActionResult =
        NovaAccessibilityService.scrollScreen(direction)

    override fun seekSlider(progressFraction: Float): AccessibilityActionResult =
        NovaAccessibilityService.seekHorizontalSlider(progressFraction)

    override fun tapNormalizedFallback(xFraction: Float, yFraction: Float): Boolean =
        NovaAccessibilityService.tapNormalizedCoordinates(xFraction, yFraction)

    override fun goBack(): Boolean = NovaAccessibilityService.goBack()

    override suspend fun launchApp(appName: String, packageHint: String): Boolean {
        if (packageHint.isNotBlank()) {
            try {
                val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageHint)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    appContext.startActivity(launchIntent)
                    return true
                }
            } catch (_: Exception) {
            }
        }
        val cmd = StructuredDeviceCommand(
            rawCommand = "open_app($appName)",
            action = DeviceActionType.OPEN_APP,
            target = appName
        )
        return deviceControlRepository.processStructuredCommand(cmd, confirmed = true) is DeviceExecutionResult.Executed
    }

    override suspend fun openUriInApp(uriString: String, packageHint: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
                if (packageHint.isNotBlank() && appContext.packageManager.getLaunchIntentForPackage(packageHint) != null) {
                    setPackage(packageHint)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun openSettingsTarget(target: String): Boolean {
        val res = deviceControlRepository.openSettingsFallback(target, "open_settings($target)")
        return res is DeviceExecutionResult.Executed
    }

    override suspend fun openUninstallFlow(packageNameOrApp: String): AccessibilityActionResult {
        val raw = packageNameOrApp.trim()
        val resolvedPkg = when {
            raw.contains(".") && !raw.contains(" ") -> raw
            raw.equals("current app", ignoreCase = true) -> {
                currentForegroundPackage().takeUnless {
                    it.isBlank() || it.contains("novaai", ignoreCase = true) || it == "com.example"
                }.orEmpty()
            }
            else -> resolvePackageNameByAppLabel(raw).orEmpty()
        }

        if (resolvedPkg.isBlank()) {
            val openedManageApps = try {
                val intent = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
            return AccessibilityActionResult(
                success = openedManageApps,
                message = if (openedManageApps) {
                    "Opened Android Apps Settings so you can select the app to uninstall safely."
                } else {
                    "Could not resolve which app to uninstall."
                },
                status = if (openedManageApps) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.NOT_FOUND
            )
        }

        // Launch Android's official system uninstall prompt (never bypasses system confirmation)
        val launched = try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$resolvedPkg")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: Exception) {
            try {
                val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$resolvedPkg")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(details)
                true
            } catch (_: Exception) {
                false
            }
        }
        return AccessibilityActionResult(
            success = launched,
            message = if (launched) {
                "Opened the official Android uninstall screen for '$resolvedPkg'. Please tap Uninstall/OK on screen to confirm."
            } else {
                "Could not open Android's uninstall flow for '$resolvedPkg'."
            },
            matchedLabel = resolvedPkg,
            status = if (launched) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED
        )
    }

    /**
     * Visual / OCR fallback used ONLY when Accessibility node lookup failed and MediaProjection
     * Screen Vision is active. Skips redundant calls when neither screen nor target changed,
     * and refuses protected/sensitive screens.
     */
    override suspend fun visualOcrFallback(
        targetDescription: String,
        screenFingerprint: String
    ): VisualTargetMatch? {
        if (!ScreenVisionCaptureService.isActive()) return null
        val fgPkg = currentForegroundPackage()
        if (ScreenPrivacyGuard.isSensitivePackage(fgPkg)) return null

        // Avoid redundant OCR when screen & target haven't changed
        if (screenFingerprint.isNotBlank() &&
            screenFingerprint == lastOcrFingerprint &&
            targetDescription.equals(lastOcrTarget, ignoreCase = true)
        ) {
            return null
        }

        val outcome = ScreenVisionCaptureService.captureLatestScreenFrameDetailed()
        val frame = (outcome as? ScreenCaptureOutcome.Captured)?.frame ?: return null
        lastOcrFingerprint = screenFingerprint
        lastOcrTarget = targetDescription

        return withTimeoutOrNull(6_000L) {
            try {
                val bitmap = BitmapFactory.decodeByteArray(frame.jpegBytes, 0, frame.jpegBytes.size)
                    ?: return@withTimeoutOrNull null
                val model = Firebase.ai.generativeModel(modelName = "gemini-2.5-flash")
                val prompt = """
                    Locate the UI button or text matching "$targetDescription" on this Android screenshot.
                    Return ONLY compact JSON: {"found":true/false,"label":"visible label","x":0.5,"y":0.5,"confidence":0.9}
                    where x and y are normalized screen coordinates from 0.0 to 1.0.
                    If not clearly visible or if it is a system permission/payment/password dialog, return {"found":false}.
                """.trimIndent()
                val response = model.generateContent(
                    content {
                        image(bitmap)
                        text(prompt)
                    }
                )
                val raw = response.text?.trim().orEmpty()
                val jsonStart = raw.indexOf('{')
                val jsonEnd = raw.lastIndexOf('}')
                if (jsonStart < 0 || jsonEnd <= jsonStart) return@withTimeoutOrNull null
                val obj = JSONObject(raw.substring(jsonStart, jsonEnd + 1))
                if (!obj.optBoolean("found", false)) return@withTimeoutOrNull null
                val x = obj.optDouble("x", -1.0).toFloat()
                val y = obj.optDouble("y", -1.0).toFloat()
                val conf = obj.optDouble("confidence", 0.0).toFloat()
                val label = obj.optString("label", targetDescription)
                if (x !in 0.02f..0.98f || y !in 0.02f..0.98f || conf < 0.65f) return@withTimeoutOrNull null
                VisualTargetMatch(label = label, normalizedCenterX = x, normalizedCenterY = y, confidence = conf)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun resolvePackageNameByAppLabel(appLabel: String): String? {
        val clean = appLabel.trim().lowercase()
        if (clean.isBlank()) return null
        return try {
            val pm = appContext.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(mainIntent, 0)
            resolved.firstOrNull { info ->
                val label = info.loadLabel(pm)?.toString()?.trim()?.lowercase().orEmpty()
                label == clean || label.contains(clean)
            }?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
    }
}
