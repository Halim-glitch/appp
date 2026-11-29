package com.example.services.device

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class CapturedScreenFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int
)

sealed interface ScreenCaptureOutcome {
    data class Captured(val frame: CapturedScreenFrame) : ScreenCaptureOutcome
    data class ProtectedScreen(val reason: String) : ScreenCaptureOutcome
    data class RateLimited(val retryAfterMs: Long, val reason: String) : ScreenCaptureOutcome
    data class Inactive(val reason: String) : ScreenCaptureOutcome
    data class Interrupted(val reason: String) : ScreenCaptureOutcome
    data class Failed(val reason: String) : ScreenCaptureOutcome
}

/**
 * Pure-Kotlin lifecycle & rate-limit tracker for on-demand Screen Vision captures.
 * Prevents excessive capture frequency and cleanly surfaces interruption/revocation states.
 */
class ScreenCaptureSessionGuard(
    private val minIntervalMs: Long = MIN_CAPTURE_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var active: Boolean = false
    private var interruptedReason: String? = null
    private var lastCaptureAtMs: Long = 0L

    @Synchronized
    fun markStarted() {
        active = true
        interruptedReason = null
    }

    @Synchronized
    fun markStopped(reason: String = "Screen sharing was stopped.") {
        active = false
        interruptedReason = reason
    }

    @Synchronized
    fun isSessionActive(): Boolean = active

    @Synchronized
    fun checkCanCapture(): ScreenCaptureOutcome? {
        if (!active) {
            val interrupted = interruptedReason
            return if (interrupted != null) {
                ScreenCaptureOutcome.Interrupted(interrupted)
            } else {
                ScreenCaptureOutcome.Inactive(
                    "Live Screen Vision is not enabled. Authorize it in Tools → Permissions."
                )
            }
        }
        val now = clockMs()
        val elapsed = now - lastCaptureAtMs
        if (lastCaptureAtMs > 0L && elapsed in 0 until minIntervalMs) {
            val remaining = minIntervalMs - elapsed
            return ScreenCaptureOutcome.RateLimited(
                retryAfterMs = remaining,
                reason = "Screen capture rate limit active; wait ${remaining}ms before capturing again."
            )
        }
        return null
    }

    @Synchronized
    fun recordCaptureCompleted() {
        lastCaptureAtMs = clockMs()
    }

    @Synchronized
    fun resetForTesting() {
        active = false
        interruptedReason = null
        lastCaptureAtMs = 0L
    }

    companion object {
        const val MIN_CAPTURE_COOLDOWN_MS = 1_200L
    }
}

/**
 * Foreground Service (`foregroundServiceType="mediaProjection"`) holding an active,
 * user-consented Android [MediaProjection] session for strictly on-demand single-frame
 * visual understanding.
 *
 * Lifecycle & privacy guarantees:
 * - Never captures continuously in the background; creates and immediately releases its
 *   [VirtualDisplay] and [ImageReader] around each on-demand capture.
 * - Handles display rotation/resolution changes and Android 14+ content visibility/resize callbacks.
 * - Detects `FLAG_SECURE` / black protected frames and reports them honestly without attempting bypass.
 * - Never writes screenshots to permanent storage and never logs image bytes or screen text.
 */
class ScreenVisionCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val captureLock = Any()

    private val currentTargetWidth = AtomicInteger(0)
    private val currentTargetHeight = AtomicInteger(0)
    private val isContentVisible = AtomicBoolean(true)

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system or user.")
            sessionGuard.markStopped("Screen sharing ended or permission was revoked by Android.")
            mediaProjection = null
            _isProjectionActive.value = false
            stopForegroundSafely()
            stopSelf()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0) {
                currentTargetWidth.set(width)
                currentTargetHeight.set(height)
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            isContentVisible.set(isVisible)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instanceRef = WeakReference(this)
        refreshDisplayDimensions()
        captureThread = HandlerThread("NovaScreenVisionThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayDimensions()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            sessionGuard.markStopped("Screen sharing stopped by user.")
            releaseProjection()
            stopForegroundSafely()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            Log.w(TAG, "Missing valid MediaProjection consent data; stopping service.")
            sessionGuard.markStopped("Screen capture consent was not granted.")
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MediaProjection foreground service", e)
            sessionGuard.markStopped("Android blocked starting the screen vision foreground service.")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            releaseProjection()
            refreshDisplayDimensions()
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            val projection = mgr?.getMediaProjection(resultCode, resultData)
            if (projection != null) {
                projection.registerCallback(projectionCallback, captureHandler)
                mediaProjection = projection
                isContentVisible.set(true)
                sessionGuard.markStarted()
                _isProjectionActive.value = true
                Log.i(TAG, "Screen Vision MediaProjection session is ACTIVE.")
            } else {
                sessionGuard.markStopped("MediaProjection token was rejected or expired.")
                _isProjectionActive.value = false
                stopForegroundSafely()
                stopSelf()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not obtain MediaProjection", e)
            sessionGuard.markStopped("Could not initialize screen capture session.")
            _isProjectionActive.value = false
            stopForegroundSafely()
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseProjection()
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        if (instanceRef.get() === this) {
            instanceRef.clear()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopForegroundSafely() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun refreshDisplayDimensions() {
        val dm = resources.displayMetrics
        currentTargetWidth.set(dm.widthPixels.coerceAtLeast(360))
        currentTargetHeight.set(dm.heightPixels.coerceAtLeast(640))
    }

    private fun releaseProjection() {
        synchronized(captureLock) {
            try {
                mediaProjection?.unregisterCallback(projectionCallback)
                mediaProjection?.stop()
            } catch (_: Exception) {
            }
            mediaProjection = null
            _isProjectionActive.value = false
        }
    }

    private fun captureFrameBlocking(): ScreenCaptureOutcome {
        val guardFailure = sessionGuard.checkCanCapture()
        if (guardFailure != null) return guardFailure

        if (!isContentVisible.get()) {
            return ScreenCaptureOutcome.ProtectedScreen(
                "The captured window is currently hidden or protected by Android."
            )
        }

        // Refuse to capture known banking, UPI, payment, authenticator, or lock-screen apps
        val fgPkg = NovaAccessibilityService.currentForegroundPackage()
        if (ScreenPrivacyGuard.isSensitivePackage(fgPkg)) {
            return ScreenCaptureOutcome.ProtectedScreen(
                "Screen capture is paused on sensitive financial or authentication app '$fgPkg' to protect your privacy."
            )
        }

        synchronized(captureLock) {
            val projection = mediaProjection
                ?: return ScreenCaptureOutcome.Interrupted("Screen sharing session ended before capture.")
            val handler = captureHandler
                ?: return ScreenCaptureOutcome.Failed("Capture worker thread is not ready.")

            refreshDisplayDimensions()
            val dm = resources.displayMetrics
            val rawW = currentTargetWidth.get().coerceAtLeast(dm.widthPixels).coerceAtLeast(360)
            val rawH = currentTargetHeight.get().coerceAtLeast(dm.heightPixels).coerceAtLeast(640)
            val density = dm.densityDpi.coerceAtLeast(160)

            val maxDim = 1080
            val scale = if (maxOf(rawW, rawH) > maxDim) {
                maxDim.toFloat() / maxOf(rawW, rawH).toFloat()
            } else {
                1f
            }
            val targetW = (rawW * scale).toInt().coerceAtLeast(240)
            val targetH = (rawH * scale).toInt().coerceAtLeast(240)

            var imageReader: ImageReader? = null
            var virtualDisplay: VirtualDisplay? = null

            return try {
                val reader = ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, 2)
                imageReader = reader
                val latch = CountDownLatch(1)
                val outcomeRef = AtomicReference<ScreenCaptureOutcome?>(null)

                reader.setOnImageAvailableListener({ r ->
                    if (outcomeRef.get() != null) return@setOnImageAvailableListener
                    val image = try {
                        r.acquireLatestImage()
                    } catch (_: Exception) {
                        null
                    } ?: return@setOnImageAvailableListener

                    var rawBitmap: Bitmap? = null
                    var cropped: Bitmap? = null
                    try {
                        val plane = image.planes[0]
                        val buffer = plane.buffer
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        val rowPadding = rowStride - pixelStride * targetW
                        val paddedWidth = targetW + rowPadding / pixelStride

                        rawBitmap = Bitmap.createBitmap(
                            paddedWidth,
                            targetH,
                            Bitmap.Config.ARGB_8888
                        )
                        rawBitmap.copyPixelsFromBuffer(buffer)
                        cropped = if (paddedWidth != targetW) {
                            Bitmap.createBitmap(rawBitmap, 0, 0, targetW, targetH)
                        } else {
                            rawBitmap
                        }

                        // Detect FLAG_SECURE / DRM completely black frames honestly
                        if (isLikelySecureBlackFrame(cropped)) {
                            outcomeRef.set(
                                ScreenCaptureOutcome.ProtectedScreen(
                                    "This screen is protected by Android (FLAG_SECURE) and cannot be captured."
                                )
                            )
                        } else {
                            val out = ByteArrayOutputStream()
                            cropped.compress(Bitmap.CompressFormat.JPEG, 78, out)
                            val bytes = out.toByteArray()
                            if (bytes.isEmpty()) {
                                outcomeRef.set(ScreenCaptureOutcome.Failed("Captured screen frame was empty."))
                            } else {
                                outcomeRef.set(
                                    ScreenCaptureOutcome.Captured(
                                        CapturedScreenFrame(bytes, targetW, targetH)
                                    )
                                )
                            }
                        }
                    } catch (_: Exception) {
                        outcomeRef.set(ScreenCaptureOutcome.Failed("Unable to decode captured screen frame."))
                    } finally {
                        try {
                            if (cropped != null && cropped !== rawBitmap && !cropped.isRecycled) {
                                cropped.recycle()
                            }
                            if (rawBitmap != null && !rawBitmap.isRecycled) {
                                rawBitmap.recycle()
                            }
                        } catch (_: Exception) {
                        }
                        try {
                            image.close()
                        } catch (_: Exception) {
                        }
                        latch.countDown()
                    }
                }, handler)

                virtualDisplay = projection.createVirtualDisplay(
                    "NovaScreenVisionDisplay",
                    targetW,
                    targetH,
                    density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler
                )

                val completed = latch.await(1_800L, TimeUnit.MILLISECONDS)
                val outcome = outcomeRef.get()
                if (!completed || outcome == null) {
                    ScreenCaptureOutcome.Failed("Timed out waiting for a screen frame from Android.")
                } else {
                    if (outcome is ScreenCaptureOutcome.Captured) {
                        sessionGuard.recordCaptureCompleted()
                    }
                    outcome
                }
            } catch (_: SecurityException) {
                sessionGuard.markStopped("Screen capture permission was revoked by Android.")
                _isProjectionActive.value = false
                ScreenCaptureOutcome.Interrupted(
                    "Screen capture permission was revoked by Android. Re-enable Screen Vision in Tools → Permissions."
                )
            } catch (_: Exception) {
                ScreenCaptureOutcome.Failed("Screen frame capture failed unexpectedly.")
            } finally {
                try {
                    virtualDisplay?.release()
                } catch (_: Exception) {
                }
                try {
                    imageReader?.setOnImageAvailableListener(null, null)
                    imageReader?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Samples a grid of pixels across the bitmap to detect solid-black `FLAG_SECURE` frames
     * rendered by Android for protected apps (banking, incognito, DRM video, lock screens).
     */
    private fun isLikelySecureBlackFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        val stepX = (w / 10).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        var sampled = 0
        var nonBlack = 0
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                sampled++
                if (r > 6 || g > 6 || b > 6) {
                    nonBlack++
                    if (nonBlack >= 3) return false
                }
                x += stepX
            }
            y += stepY
        }
        return sampled > 0 && nonBlack < 3
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Live Screen Vision",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active while screen sharing is authorized for on-demand screen help."
                    setShowBadge(false)
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            301,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ScreenVisionCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            302,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Screen Sharing Active")
            .setContentText("Captures on demand only. Tap Stop Screen Sharing to end.")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop Screen Sharing",
                stopPending
            )
            .build()
    }

    companion object {
        private const val TAG = "ScreenVisionCaptureSvc"
        private const val CHANNEL_ID = "nova_screen_vision_channel"
        private const val NOTIFICATION_ID = 4209
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val ACTION_STOP = "com.example.action.STOP_SCREEN_VISION"

        @Volatile
        private var instanceRef: WeakReference<ScreenVisionCaptureService> = WeakReference(null)

        private val sessionGuard = ScreenCaptureSessionGuard()

        private val _isProjectionActive = MutableStateFlow(false)
        val isProjectionActive: StateFlow<Boolean> = _isProjectionActive.asStateFlow()

        fun isActive(): Boolean =
            _isProjectionActive.value && sessionGuard.isSessionActive() && instanceRef.get() != null

        fun startWithPermission(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context.applicationContext, ScreenVisionCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            sessionGuard.markStopped("Screen sharing stopped by user.")
            _isProjectionActive.value = false
            val intent = Intent(context.applicationContext, ScreenVisionCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.applicationContext.startService(intent)
            } catch (_: Exception) {
            }
        }

        suspend fun captureLatestScreenFrameDetailed(): ScreenCaptureOutcome = withContext(Dispatchers.IO) {
            val svc = instanceRef.get()
            if (svc == null) {
                sessionGuard.checkCanCapture()
                    ?: ScreenCaptureOutcome.Inactive(
                        "Live Screen Vision is not enabled. Authorize it in Tools → Permissions."
                    )
            } else {
                svc.captureFrameBlocking()
            }
        }

        suspend fun captureLatestScreenFrame(): CapturedScreenFrame? {
            return (captureLatestScreenFrameDetailed() as? ScreenCaptureOutcome.Captured)?.frame
        }
    }
}
