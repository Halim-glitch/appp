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
import java.util.concurrent.atomic.AtomicReference

data class CapturedScreenFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int
)

/**
 * Foreground Service (`foregroundServiceType="mediaProjection"`) holding an active
 * Android [MediaProjection] session so the assistant can capture a live, downscaled
 * screenshot on demand for multimodal visual screen understanding.
 */
class ScreenVisionCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system or user.")
            mediaProjection = null
            _isProjectionActive.value = false
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instanceRef = WeakReference(this)
        captureThread = HandlerThread("NovaScreenVisionThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseProjection()
            stopForeground(STOP_FOREGROUND_REMOVE)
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
            Log.w(TAG, "Missing valid MediaProjection consent data; stopping ScreenVisionCaptureService.")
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
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            releaseProjection()
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            val projection = mgr?.getMediaProjection(resultCode, resultData)
            if (projection != null) {
                projection.registerCallback(projectionCallback, captureHandler)
                mediaProjection = projection
                _isProjectionActive.value = true
                Log.i(TAG, "Screen Vision MediaProjection session is ACTIVE.")
            } else {
                _isProjectionActive.value = false
                stopSelf()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not obtain MediaProjection", e)
            _isProjectionActive.value = false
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

    private fun releaseProjection() {
        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
        _isProjectionActive.value = false
    }

    private fun captureFrameBlocking(): CapturedScreenFrame? {
        val projection = mediaProjection ?: return null
        val handler = captureHandler ?: return null

        val dm = resources.displayMetrics
        val rawW = dm.widthPixels.coerceAtLeast(360)
        val rawH = dm.heightPixels.coerceAtLeast(640)
        val density = dm.densityDpi.coerceAtLeast(160)

        // Downscale so AI vision payloads stay crisp, fast, and under ~180KB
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
            val resultRef = AtomicReference<CapturedScreenFrame?>(null)

            reader.setOnImageAvailableListener({ r ->
                if (resultRef.get() != null) return@setOnImageAvailableListener
                val image = try {
                    r.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * targetW
                    val paddedWidth = targetW + rowPadding / pixelStride

                    val rawBitmap = Bitmap.createBitmap(
                        paddedWidth,
                        targetH,
                        Bitmap.Config.ARGB_8888
                    )
                    rawBitmap.copyPixelsFromBuffer(buffer)
                    val cropped = if (paddedWidth != targetW) {
                        Bitmap.createBitmap(rawBitmap, 0, 0, targetW, targetH).also {
                            rawBitmap.recycle()
                        }
                    } else {
                        rawBitmap
                    }

                    val out = ByteArrayOutputStream()
                    cropped.compress(Bitmap.CompressFormat.JPEG, 78, out)
                    val bytes = out.toByteArray()
                    cropped.recycle()

                    resultRef.set(CapturedScreenFrame(bytes, targetW, targetH))
                } catch (e: Exception) {
                    Log.w(TAG, "Frame decode failed", e)
                } finally {
                    image.close()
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

            latch.await(1_800L, TimeUnit.MILLISECONDS)
            resultRef.get()
        } catch (e: Exception) {
            Log.w(TAG, "Screen frame capture failed", e)
            null
        } finally {
            try {
                virtualDisplay?.release()
            } catch (_: Exception) {
            }
            try {
                imageReader?.close()
            } catch (_: Exception) {
            }
        }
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
                    description = "Allows your assistant to see your screen when you ask for visual help."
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
            .setContentTitle("Live Screen Vision Active")
            .setContentText("Your assistant can see your screen on command.")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Vision", stopPending)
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

        private val _isProjectionActive = MutableStateFlow(false)
        val isProjectionActive: StateFlow<Boolean> = _isProjectionActive.asStateFlow()

        fun isActive(): Boolean = _isProjectionActive.value && instanceRef.get() != null

        fun startWithPermission(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context.applicationContext, ScreenVisionCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, ScreenVisionCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            context.applicationContext.startService(intent)
        }

        suspend fun captureLatestScreenFrame(): CapturedScreenFrame? = withContext(Dispatchers.IO) {
            instanceRef.get()?.captureFrameBlocking()
        }
    }
}
