package com.arenaai.clash.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import com.arenaai.clash.R

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var frameCount = 0L
    private var isStopping = false
    private val frameAnalyzer = FrameAnalyzer()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCapture()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultData == null || resultCode == 0) {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            startCapture()
        } catch (_: Exception) {
            stopCapture()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val mediaProjection = projection ?: return
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi

        workerThread = HandlerThread("ArenaScreenFrames").also { it.start() }
        val handler = Handler(workerThread!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage()
            if (image != null) {
                try {
                    val diagnostics = frameAnalyzer.analyze(image)
                    if (diagnostics != null) {
                        frameCount += 1
                        val editor = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putLong(KEY_FRAME_COUNT, frameCount)
                            .putLong(KEY_LAST_FRAME_AT, System.currentTimeMillis())
                            .putInt(KEY_FRAME_WIDTH, diagnostics.width)
                            .putInt(KEY_FRAME_HEIGHT, diagnostics.height)
                            .putInt(KEY_AVG_RED, diagnostics.red)
                            .putInt(KEY_AVG_GREEN, diagnostics.green)
                            .putInt(KEY_AVG_BLUE, diagnostics.blue)
                            .putInt(KEY_TOP_BRIGHTNESS, diagnostics.topBrightness)
                            .putInt(KEY_MIDDLE_BRIGHTNESS, diagnostics.middleBrightness)
                            .putInt(KEY_BOTTOM_BRIGHTNESS, diagnostics.bottomBrightness)
                            .putInt(KEY_FRAME_SAMPLES, diagnostics.samples)
                        diagnostics.regionBrightness.forEachIndexed { index, value ->
                            editor.putInt(KEY_REGION_BRIGHTNESS_PREFIX + index, value)
                        }
                        editor.apply()
                    }
                } finally {
                    image.close()
                }
            }
        }, handler)

        mediaProjection.registerCallback(projectionCallback, handler)
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "ArenaAI-Screen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_CAPTURE_ACTIVE, true)
            .putLong(KEY_FRAME_COUNT, 0L)
            .apply()
    }

    private fun stopCapture() {
        if (isStopping) return
        isStopping = true
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        val activeProjection = projection
        projection = null
        try { activeProjection?.unregisterCallback(projectionCallback) } catch (_: Exception) {}
        try { activeProjection?.stop() } catch (_: Exception) {}
        workerThread?.quitSafely()
        workerThread = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_CAPTURE_ACTIVE, false)
            .apply()
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Captura Arena AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Arena AI")
                .setContentText("Captura de tela autorizada ativa")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Arena AI")
                .setContentText("Captura de tela autorizada ativa")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.arenaai.clash.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        const val PREFS = "arena_capture"
        const val KEY_CAPTURE_ACTIVE = "capture_active"
        const val KEY_FRAME_COUNT = "frame_count"
        const val KEY_LAST_FRAME_AT = "last_frame_at"
        const val KEY_FRAME_WIDTH = "frame_width"
        const val KEY_FRAME_HEIGHT = "frame_height"
        const val KEY_AVG_RED = "avg_red"
        const val KEY_AVG_GREEN = "avg_green"
        const val KEY_AVG_BLUE = "avg_blue"
        const val KEY_TOP_BRIGHTNESS = "top_brightness"
        const val KEY_MIDDLE_BRIGHTNESS = "middle_brightness"
        const val KEY_BOTTOM_BRIGHTNESS = "bottom_brightness"
        const val KEY_FRAME_SAMPLES = "frame_samples"
        const val KEY_REGION_BRIGHTNESS_PREFIX = "region_brightness_"
        private const val CHANNEL_ID = "arena_capture"
        private const val NOTIFICATION_ID = 7401
    }
}
