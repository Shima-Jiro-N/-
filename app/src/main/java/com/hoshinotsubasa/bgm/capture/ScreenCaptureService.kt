package com.hoshinotsubasa.bgm.capture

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
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hoshinotsubasa.bgm.MainActivity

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
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var currentCaptureWidth = 0
    private var currentCaptureHeight = 0
    private var currentDensityDpi = 0
    private var lastProcessedTimeMs = 0L
    private var isReleased = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                if (!isReleased) {
                    CaptureStateHolder.markStoppedBySystem(
                        "画面共有が終了されました（画面ロック、共有停止ボタン、または対象アプリの終了）。"
                    )
                    releaseResources()
                    stopSelf()
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            captureHandler?.post {
                if (!isReleased && mediaProjection != null) {
                    reconfigureVirtualDisplayIfNeeded()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CaptureStateHolder.markStoppedByUser()
            releaseResources()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (intent == null) {
            null
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            startAsMediaProjectionForeground("画面取得の許可データがありません")
            CaptureStateHolder.markError("画面取得の許可データを受け取れませんでした。")
            stopSelf()
            return START_NOT_STICKY
        }

        // Android 14以降の必須順序：先にForegroundServiceを開始してからMediaProjectionを取得する
        startAsMediaProjectionForeground("画面取得中（第1段階テスト）")

        releaseResources()
        isReleased = false

        try {
            val thread = HandlerThread("ScreenCaptureThread").apply { start() }
            handlerThread = thread
            captureHandler = Handler(thread.looper)

            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                CaptureStateHolder.markError("MediaProjectionの取得に失敗しました。")
                releaseResources()
                stopSelf()
                return START_NOT_STICKY
            }

            mediaProjection = projection
            projection.registerCallback(projectionCallback, mainHandler)

            val displayManager = getSystemService(DisplayManager::class.java)
            displayManager.registerDisplayListener(displayListener, mainHandler)

            CaptureStateHolder.markStarted()
            setupVirtualDisplay(projection)
        } catch (e: Exception) {
            CaptureStateHolder.markError("開始エラー: ${e.javaClass.simpleName}: ${e.message}")
            releaseResources()
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (!isReleased && CaptureStateHolder.state.value.status == CaptureStatus.RUNNING) {
            CaptureStateHolder.markStoppedByUser()
        }
        releaseResources()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsMediaProjectionForeground(statusText: String) {
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(statusText),
            fgType
        )
    }

    private fun setupVirtualDisplay(projection: MediaProjection) {
        val (w, h, dpi) = computeTargetDimensions()
        currentCaptureWidth = w
        currentCaptureHeight = h
        currentDensityDpi = dpi

        val reader = createImageReader(w, h)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "HoshinoBgmCapture",
            w,
            h,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
    }

    private fun reconfigureVirtualDisplayIfNeeded() {
        val display = virtualDisplay ?: return
        val (newW, newH, newDpi) = computeTargetDimensions()
        if (newW == currentCaptureWidth && newH == currentCaptureHeight) return

        val oldReader = imageReader
        val newReader = createImageReader(newW, newH)
        currentCaptureWidth = newW
        currentCaptureHeight = newH
        currentDensityDpi = newDpi
        imageReader = newReader

        display.resize(newW, newH, newDpi)
        display.setSurface(newReader.surface)
        oldReader?.close()
    }

    private fun createImageReader(width: Int, height: Int): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                processLatestImage(reader)
            }, captureHandler)
        }
    }

    private fun processLatestImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        try {
            val now = System.currentTimeMillis()
            if (now - lastProcessedTimeMs < SAMPLE_INTERVAL_MS) {
                return
            }
            lastProcessedTimeMs = now

            val width = image.width
            val height = image.height
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width

            val bitmap = if (rowPadding <= 0) {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                    copyPixelsFromBuffer(buffer)
                }
            } else {
                val paddedWidth = width + rowPadding / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                padded.recycle()
                cropped
            }

            val avgLuma = calculateAverageLuma(bitmap)
            val isLandscape = bitmap.width > bitmap.height
            CaptureStateHolder.updateFrame(
                bitmap = bitmap,
                avgLuma = avgLuma,
                isLandscape = isLandscape
            )
        } catch (e: Exception) {
            CaptureStateHolder.markError("画像変換エラー: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun calculateAverageLuma(bitmap: Bitmap): Float {
        val stepX = (bitmap.width / 24).coerceAtLeast(1)
        val stepY = (bitmap.height / 12).coerceAtLeast(1)
        var sum = 0.0
        var count = 0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val c = bitmap.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                sum += 0.299 * r + 0.587 * g + 0.114 * b
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    private fun computeTargetDimensions(): Triple<Int, Int, Int> {
        val densityDpi = resources.displayMetrics.densityDpi
        val rawW: Int
        val rawH: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm.maximumWindowMetrics.bounds
            rawW = bounds.width().coerceAtLeast(1)
            rawH = bounds.height().coerceAtLeast(1)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            val display = (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            @Suppress("DEPRECATION")
            display.getRealMetrics(dm)
            rawW = dm.widthPixels.coerceAtLeast(1)
            rawH = dm.heightPixels.coerceAtLeast(1)
        }

        val scale = TARGET_LONG_EDGE_PX.toFloat() / maxOf(rawW, rawH).toFloat()
        val targetW = (rawW * scale).toInt().coerceAtLeast(64)
        val targetH = (rawH * scale).toInt().coerceAtLeast(64)
        return Triple(targetW, targetH, densityDpi)
    }

    private fun releaseResources() {
        isReleased = true
        try {
            val displayManager = getSystemService(DisplayManager::class.java)
            displayManager.unregisterDisplayListener(displayListener)
        } catch (_: Exception) {
        }
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null

        try {
            handlerThread?.quitSafely()
        } catch (_: Exception) {
        }
        handlerThread = null
        captureHandler = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "画面取得テスト",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("星の翼 BGM自動切替")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .addAction(0, "停止", stopPendingIntent)
            .build()
    }
}
