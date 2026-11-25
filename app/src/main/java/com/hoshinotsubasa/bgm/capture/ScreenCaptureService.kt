package com.hoshinotsubasa.bgm.capture

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hoshinotsubasa.bgm.MainActivity
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger
import com.hoshinotsubasa.bgm.recognition.LobbyBattleRecognizer

class ScreenCaptureService : Service() {
    companion object {
        private const val CHANNEL_ID = "screen_capture_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.hoshinotsubasa.bgm.capture.ACTION_START"
        private const val ACTION_STOP = "com.hoshinotsubasa.bgm.capture.ACTION_STOP"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val SAMPLE_INTERVAL_MS = 500L
        private const val TARGET_LONG_EDGE_PX = 480

        fun start(context: Context, resultCode: Int, data: Intent) {
            ContextCompat.startForegroundService(context, Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START; putExtra(EXTRA_RESULT_CODE, resultCode); putExtra(EXTRA_RESULT_DATA, data)
            })
        }
        fun stop(context: Context) { context.stopService(Intent(context, ScreenCaptureService::class.java)) }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureLock = Any()
    private val recognizer = LobbyBattleRecognizer()
    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var currentW = 0
    private var currentH = 0
    private var lastProcessedMs = 0L
    private var lastLoggedDisplayId = Int.MIN_VALUE
    @Volatile private var isReleased = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            DiagLogger.logEvent(applicationContext, "CAP", "MediaProjection.Callback.onStop()")
            mainHandler.post {
                if (!isReleased) {
                    CaptureStateHolder.markStoppedBySystem("画面共有が終了されました（画面ロック・停止操作・対象アプリ終了）。")
                    releaseResources(); stopSelf()
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = DiagLogger.logEvent(applicationContext, "CAP", "onDisplayAdded id=$displayId")
        override fun onDisplayRemoved(displayId: Int) = DiagLogger.logEvent(applicationContext, "CAP", "onDisplayRemoved id=$displayId")
        override fun onDisplayChanged(displayId: Int) {
            if (lastLoggedDisplayId != displayId) {
                lastLoggedDisplayId = displayId
                DiagLogger.logEvent(applicationContext, "CAP", "onDisplayChanged id=$displayId")
            }
            captureHandler?.post {
                if (!isReleased && mediaProjection != null) reconfigureVirtualDisplayIfNeeded(displayId)
            }
        }
    }

    override fun onCreate() { super.onCreate(); createNotificationChannel() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DiagLogger.logEvent(applicationContext, "CAP", "cmd=${intent?.action}")
        if (intent?.action == ACTION_STOP) { CaptureStateHolder.markStoppedByUser(); releaseResources(); stopSelf(); return START_NOT_STICKY }
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (intent == null) null
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)

        if (code != Activity.RESULT_OK || data == null) {
            startAsFg("許可データなし"); CaptureStateHolder.markError("許可データがありません。"); stopSelf(); return START_NOT_STICKY
        }
        startAsFg("画面取得・認識テスト中")
        releaseResources()
        isReleased = false
        lastLoggedDisplayId = Int.MIN_VALUE
        recognizer.reset()

        try {
            val thread = HandlerThread("ScreenCaptureThread").apply { start() }
            handlerThread = thread; captureHandler = Handler(thread.looper)
            val proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            if (proj == null) { CaptureStateHolder.markError("MediaProjection取得失敗"); releaseResources(); stopSelf(); return START_NOT_STICKY }
            mediaProjection = proj
            proj.registerCallback(projectionCallback, mainHandler)
            getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, mainHandler)
            CaptureStateHolder.markStarted()
            setupVirtualDisplay(proj)
        } catch (e: Exception) {
            DiagLogger.saveException(applicationContext, "CAP_START", e)
            CaptureStateHolder.markError("開始エラー: ${e.javaClass.simpleName}: ${e.message}")
            releaseResources(); stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        DiagLogger.logEvent(applicationContext, "CAP", "onDestroy")
        if (!isReleased && CaptureStateHolder.state.value.status == CaptureStatus.RUNNING) CaptureStateHolder.markStoppedByUser()
        releaseResources(); super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsFg(text: String) {
        val t = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), t)
    }

    private fun setupVirtualDisplay(proj: MediaProjection) = synchronized(captureLock) {
        val (w, h, dpi) = computeTargetDimensions()
        currentW = w; currentH = h
        val reader = createImageReader(w, h)
        imageReader = reader
        virtualDisplay = proj.createVirtualDisplay("HoshinoBgmCapture", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, captureHandler)
        DiagLogger.logEvent(applicationContext, "CAP", "VirtualDisplay作成 ${w}x${h}")
    }

    private fun reconfigureVirtualDisplayIfNeeded(triggerId: Int) {
        try {
            synchronized(captureLock) {
                if (isReleased) return
                val display = virtualDisplay ?: return
                val (newW, newH, newDpi) = computeTargetDimensions()
                if (newW == currentW && newH == currentH) return
                DiagLogger.logEvent(applicationContext, "CAP", "reconfigure(id=$triggerId) ${currentW}x${currentH}->${newW}x${newH}")
                val oldReader = imageReader
                oldReader?.setOnImageAvailableListener(null, null)
                val newReader = createImageReader(newW, newH)
                currentW = newW; currentH = newH; imageReader = newReader
                display.resize(newW, newH, newDpi)
                display.setSurface(newReader.surface)
                oldReader?.close()
            }
        } catch (e: Exception) {
            DiagLogger.saveException(applicationContext, "CAP_RECONFIG", e)
            CaptureStateHolder.markError("再構成エラー: ${e.javaClass.simpleName}: ${e.message}")
            mainHandler.post { releaseResources(); stopSelf() }
        }
    }

    private fun createImageReader(w: Int, h: Int): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ r -> processLatestImage(r) }, captureHandler)
        }

    private fun processLatestImage(reader: ImageReader) {
        synchronized(captureLock) {
            if (isReleased || reader !== imageReader) return
            val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
            try {
                val now = System.currentTimeMillis()
                if (now - lastProcessedMs < SAMPLE_INTERVAL_MS) return
                lastProcessedMs = now
                val w = image.width; val h = image.height
                val plane = image.planes[0]
                val rowPad = plane.rowStride - plane.pixelStride * w
                val bitmap = if (rowPad <= 0) {
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(plane.buffer) }
                } else {
                    val padded = Bitmap.createBitmap(w + rowPad / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(padded, 0, 0, w, h)
                    padded.recycle(); cropped
                }
                val luma = calcLuma(bitmap)
                val land = bitmap.width > bitmap.height
                CaptureStateHolder.updateFrame(bitmap, luma, land)
                recognizer.analyze(applicationContext, bitmap, luma)
            } catch (e: Exception) {
                DiagLogger.saveException(applicationContext, "CAP_IMAGE", e)
                CaptureStateHolder.markError("画像処理エラー: ${e.javaClass.simpleName}: ${e.message}")
                mainHandler.post { releaseResources(); stopSelf() }
            } finally {
                image.close()
            }
        }
    }

    private fun calcLuma(b: Bitmap): Float {
        val sx = (b.width / 24).coerceAtLeast(1); val sy = (b.height / 12).coerceAtLeast(1)
        var sum = 0.0; var cnt = 0; var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val c = b.getPixel(x, y)
                sum += 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
                cnt++; x += sx
            }
            y += sy
        }
        return if (cnt > 0) (sum / cnt).toFloat() else 0f
    }

    private fun computeTargetDimensions(): Triple<Int, Int, Int> {
        val dpi = resources.displayMetrics.densityDpi
        val rawW: Int; val rawH: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            rawW = b.width().coerceAtLeast(1); rawH = b.height().coerceAtLeast(1)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
            rawW = dm.widthPixels.coerceAtLeast(1); rawH = dm.heightPixels.coerceAtLeast(1)
        }
        val scale = TARGET_LONG_EDGE_PX.toFloat() / maxOf(rawW, rawH).toFloat()
        return Triple((rawW * scale).toInt().coerceAtLeast(64), (rawH * scale).toInt().coerceAtLeast(64), dpi)
    }

    private fun releaseResources() {
        isReleased = true
        try { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) } catch (_: Exception) {}
        synchronized(captureLock) {
            try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
            try { virtualDisplay?.release() } catch (_: Exception) {}
            virtualDisplay = null
            try { imageReader?.close() } catch (_: Exception) {}
            imageReader = null
        }
        try { mediaProjection?.unregisterCallback(projectionCallback); mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        try { handlerThread?.quitSafely() } catch (_: Exception) {}
        handlerThread = null; captureHandler = null
    }

    private fun createNotificationChannel() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "画面取得", NotificationManager.IMPORTANCE_LOW)) }
    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopPi = PendingIntent.getService(this, 1, Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID).setContentTitle("星の翼 画面取得").setContentText(text).setSmallIcon(android.R.drawable.ic_menu_camera).setContentIntent(pi).setOngoing(true).addAction(0, "停止", stopPi).build()
    }
}
