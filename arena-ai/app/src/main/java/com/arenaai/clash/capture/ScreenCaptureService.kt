package com.arenaai.clash.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.os.Looper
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
import com.arenaai.clash.R
import com.arenaai.clash.engine.BattleState
import com.arenaai.clash.engine.CardCatalog
import com.arenaai.clash.engine.EnemyElixirTracker
import com.arenaai.clash.engine.Lane
import com.arenaai.clash.engine.TacticalEngine

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var frameCount = 0L
    private var isStopping = false
    private val frameAnalyzer = FrameAnalyzer()
    private val opponentActivityDetector = OpponentActivityDetector()
    private val elixirOcr = ElixirOcr()
    private val matchClockOcr = MatchClockOcr()
    private val handCardRecognizer = HandCardRecognizer()
    private val tacticalEngine = TacticalEngine()
    private val enemyElixirTracker = EnemyElixirTracker()
    private var lastOcrAt = 0L
    private var lastFrameAnalysisAt = 0L
    private var overlayView: TextView? = null
    private var windowManager: WindowManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())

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

        try {
            createNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            startCapture()
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_CAPTURE_ERROR).apply()
        } catch (error: Exception) {
            Log.e(TAG, "Screen capture could not start", error)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_CAPTURE_ERROR, error.javaClass.simpleName + ": " + (error.message ?: "sem detalhes"))
                .putBoolean(KEY_CAPTURE_ACTIVE, false)
                .apply()
            stopCapture()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val mediaProjection = projection ?: return
        // Keep the capture startup lightweight. Loading the PyTorch model here can
        // spike memory on phones and destabilize the game being captured.
        showElixirOverlay()
        // The estimate starts from the game's usual opening elixir. If capture begins
        // mid-match, this is only a rough baseline until opponent plays are recognized.
        enemyElixirTracker.startMatch()
        val metrics = resources.displayMetrics
        // Capture at a reduced resolution to avoid allocating full-screen RGBA buffers
        // on memory-constrained phones while Clash Royale is running.
        val sourceWidth = metrics.widthPixels.coerceAtLeast(1)
        val sourceHeight = metrics.heightPixels.coerceAtLeast(1)
        val scale = minOf(1f, 540f / maxOf(sourceWidth, sourceHeight))
        val width = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).toInt().coerceAtLeast(1)
        val density = metrics.densityDpi

        workerThread = HandlerThread("ArenaScreenFrames").also { it.start() }
        val handler = Handler(workerThread!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage()
            if (image != null) {
                try {
                    val now = System.currentTimeMillis()
                    // Do not analyze every display frame; cap diagnostics to about 4 FPS.
                    val diagnostics = if (now - lastFrameAnalysisAt >= 500L) {
                        lastFrameAnalysisAt = now
                        frameAnalyzer.analyze(image)
                    } else null
                    if (now - lastOcrAt >= 2500L) {
                        lastOcrAt = now
                        val bitmap = imageToBitmap(image)
                        if (bitmap != null) {
                            val activity = opponentActivityDetector.analyze(bitmap)
                            val clockBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                            matchClockOcr.recognize(clockBitmap) { clock ->
                                if (clock != null) {
                                    val now = System.currentTimeMillis()
                                    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                                    val edit = prefs.edit()
                                        .putInt(KEY_MATCH_REMAINING_SECONDS, clock.remainingSeconds)
                                        .putInt(KEY_MATCH_ELAPSED_SECONDS, clock.elapsedSeconds)
                                        .putFloat(KEY_MATCH_CLOCK_CONFIDENCE, clock.confidence)
                                        .putLong(KEY_MATCH_CLOCK_AT, now)
                                    // Clock-only regeneration is safe to show as a rough estimate.
                                    // Never subtract elixir until an opponent card is positively identified.
                                    if (clock.confidence >= MIN_CLOCK_CONFIDENCE) {
                                        val estimate = enemyElixirTracker.current(clock.elapsedSeconds, now)
                                        updateElixirOverlay(estimate.amount.toFloat())
                                        edit.putFloat(KEY_ENEMY_ELIXIR_ESTIMATE, estimate.amount.toFloat())
                                            .putFloat(KEY_ENEMY_ELIXIR_CONFIDENCE, estimate.confidence)
                                            .putInt(KEY_ENEMY_PLAYS_OBSERVED, estimate.observedPlays)
                                            .putLong(KEY_ENEMY_ELIXIR_AT, now)
                                    }
                                    edit.apply()
                                }
                                clockBitmap.recycle()
                            }
                            if (activity != null) {
                                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .putString(KEY_OPPONENT_ACTIVITY, "Atividade visual: ${activity.changedCells} áreas alteradas (${activity.zones.joinToString(", ")})")
                                    .putLong(KEY_OPPONENT_ACTIVITY_AT, activity.timestamp)
                                    .apply()
                            }
                            // Card-model inference is intentionally paused in stability mode.
                            // It will be re-enabled after capture is validated on real devices.
                            val handCandidates = emptyList<HandCardRecognizer.CardCandidate>()
                            val handText = "Pausado temporariamente para evitar travamentos durante a captura."
                            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                            val availableCards = handCandidates.mapNotNull { CardCatalog.find(it.name) }
                            val knownElixir = prefs.getInt(KEY_ELIXIR_CANDIDATE, -1)
                            val elixirConfidence = prefs.getFloat(KEY_ELIXIR_CONFIDENCE, 0f)
                            val hasReliableElixir = prefs.getBoolean(KEY_ELIXIR_FOUND, false) &&
                                knownElixir in 0..10 && elixirConfidence >= 0.75f
                            val suggestion = if (hasReliableElixir && availableCards.isNotEmpty()) {
                                val move = tacticalEngine.chooseMove(
                                    BattleState(
                                        ownElixir = knownElixir,
                                        ownTowerHealthLeft = 1,
                                        ownTowerHealthRight = 1,
                                        enemyTowerHealthLeft = 1,
                                        enemyTowerHealthRight = 1,
                                        threats = emptyList(),
                                        availableCards = availableCards.distinctBy { it.id }.take(4),
                                        secondsRemaining = 180
                                    )
                                )
                                if (move.card == null) "Aguardar: ${move.reason}"
                                else "Sugestão: ${move.card.name} na ${if (move.lane == Lane.LEFT) "esquerda" else "direita"} — ${move.reason}"
                            } else {
                                "Aguardando leitura confiável de elixir e cartas conhecidas."
                            }
                            prefs.edit()
                                .putString(KEY_HAND_CARDS, handText)
                                .putLong(KEY_HAND_CARDS_AT, System.currentTimeMillis())
                                .putBoolean(KEY_HAND_MODEL_READY, false)
                                .putString(KEY_MOVE_SUGGESTION, suggestion)
                                .apply()
                            elixirOcr.recognize(bitmap) { candidate ->
                                val edit = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .putLong(KEY_OCR_AT, System.currentTimeMillis())
                                if (candidate != null) {
                                    edit.putInt(KEY_ELIXIR_CANDIDATE, candidate.value)
                                        .putFloat(KEY_ELIXIR_CONFIDENCE, candidate.confidence)
                                        .putBoolean(KEY_ELIXIR_FOUND, true)
                                } else {
                                    edit.putBoolean(KEY_ELIXIR_FOUND, false)
                                }
                                edit.apply()
                                bitmap.recycle()
                            }
                        }
                    }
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

    private fun showElixirOverlay() {
        if (!Settings.canDrawOverlays(this) || overlayView != null) return
        mainHandler.post {
            if (overlayView != null || !Settings.canDrawOverlays(this)) return@post
            try {
                val view = TextView(this).apply {
                    text = "ELIXIR RIVAL\nLendo partida..."
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(18, 12, 18, 12)
                    background = GradientDrawable().apply {
                        setColor(Color.argb(225, 18, 30, 48))
                        cornerRadius = 22f
                        setStroke(2, Color.rgb(95, 190, 255))
                    }
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    x = 18
                    y = 190
                }
                val manager = getSystemService(WINDOW_SERVICE) as WindowManager
                manager.addView(view, params)
                windowManager = manager
                overlayView = view
            } catch (_: Exception) { overlayView = null }
        }
    }

    private fun updateElixirOverlay(amount: Float) {
        mainHandler.post {
            overlayView?.text = "ELIXIR RIVAL\n" + String.format(java.util.Locale.US, "%.1f", amount.coerceIn(0f, 10f)) + " / 10\nEstimativa"
        }
    }

    private fun removeElixirOverlay() {
        mainHandler.post {
            try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
            overlayView = null
            windowManager = null
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val sourceWidth = image.width
        val sourceHeight = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (sourceWidth <= 0 || sourceHeight <= 0 || pixelStride < 4) return null

        // Downsample before allocating pixels to keep memory use low on phones.
        val scale = minOf(1f, 540f / maxOf(sourceWidth, sourceHeight))
        val width = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).toInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        val source = plane.buffer
        for (y in 0 until height) {
            val sourceY = (y / scale).toInt().coerceIn(0, sourceHeight - 1)
            val row = sourceY * rowStride
            for (x in 0 until width) {
                val sourceX = (x / scale).toInt().coerceIn(0, sourceWidth - 1)
                val index = row + sourceX * pixelStride
                if (index + 3 >= source.limit()) continue
                val r = source.get(index).toInt() and 0xFF
                val g = source.get(index + 1).toInt() and 0xFF
                val b = source.get(index + 2).toInt() and 0xFF
                val a = source.get(index + 3).toInt() and 0xFF
                pixels[y * width + x] = Color.argb(a, r, g, b)
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun stopCapture() {
        if (isStopping) return
        isStopping = true
        removeElixirOverlay()
        opponentActivityDetector.reset()
        try { elixirOcr.close() } catch (_: Exception) {}
        try { matchClockOcr.close() } catch (_: Exception) {}
        try { handCardRecognizer.close() } catch (_: Exception) {}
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
        const val KEY_CAPTURE_ERROR = "capture_error"
        private const val TAG = "ArenaCaptureService"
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
        const val KEY_ELIXIR_FOUND = "elixir_candidate_found"
        const val KEY_ELIXIR_CANDIDATE = "elixir_candidate"
        const val KEY_ELIXIR_CONFIDENCE = "elixir_confidence"
        const val KEY_OCR_AT = "elixir_ocr_at"
        const val KEY_MATCH_REMAINING_SECONDS = "match_remaining_seconds"
        const val KEY_MATCH_ELAPSED_SECONDS = "match_elapsed_seconds"
        const val KEY_MATCH_CLOCK_CONFIDENCE = "match_clock_confidence"
        const val KEY_MATCH_CLOCK_AT = "match_clock_at"
        const val KEY_ENEMY_ELIXIR_ESTIMATE = "enemy_elixir_estimate"
        const val KEY_ENEMY_ELIXIR_CONFIDENCE = "enemy_elixir_confidence"
        const val KEY_ENEMY_PLAYS_OBSERVED = "enemy_plays_observed"
        const val KEY_ENEMY_ELIXIR_AT = "enemy_elixir_at"
        private const val MIN_CLOCK_CONFIDENCE = 0.80f
        const val KEY_HAND_CARDS = "hand_cards"
        const val KEY_HAND_CARDS_AT = "hand_cards_at"
        const val KEY_HAND_MODEL_READY = "hand_model_ready"
        const val KEY_MOVE_SUGGESTION = "move_suggestion"
        const val KEY_OPPONENT_ACTIVITY = "opponent_activity"
        const val KEY_OPPONENT_ACTIVITY_AT = "opponent_activity_at"
        private const val CHANNEL_ID = "arena_capture"
        private const val NOTIFICATION_ID = 7401
    }
}
