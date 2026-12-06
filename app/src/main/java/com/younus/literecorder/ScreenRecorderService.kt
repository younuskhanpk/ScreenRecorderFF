package com.younus.literecorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

class ScreenRecorderService : Service() {
    companion object {
        const val ACTION_STOP = "com.younus.literecorder.STOP"
        private const val CHANNEL_ID = "lite_recorder_channel"
        private const val NOTIFICATION_ID = 77
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val EXTRA_MAX_EDGE = "max_edge"
        private const val EXTRA_FPS = "fps"
    }

    private val stopRequested = AtomicBoolean(false)
    @Volatile private var recorderThread: Thread? = null
    @Volatile private var projection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRequested.set(true)
            return START_NOT_STICKY
        }

        if (recorderThread?.isAlive == true) return START_NOT_STICKY
        stopRequested.set(false)
        createNotificationChannel()
        val notification = buildNotification("Preparing screen recorder…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        val maxEdge = intent?.getIntExtra(EXTRA_MAX_EDGE, 720) ?: 720
        val fps = intent?.getIntExtra(EXTRA_FPS, 30) ?: 30

        if (resultData == null || resultCode == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        recorderThread = Thread {
            runRecorder(resultCode, resultData, maxEdge, fps)
        }.apply {
            name = "LiteRecorderWorker"
            start()
        }
        return START_NOT_STICKY
    }

    private fun runRecorder(resultCode: Int, resultData: Intent, maxEdge: Int, fps: Int) {
        var outputUri: Uri? = null
        var fileDescriptor: android.os.ParcelFileDescriptor? = null
        var mediaRecorder: MediaRecorder? = null
        var virtualDisplay: VirtualDisplay? = null
        var localProjection: MediaProjection? = null
        var recordingStarted = false
        var captureFailed = false

        try {
            val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            localProjection = projectionManager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("Screen capture permission expired")
            projection = localProjection
            localProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopRequested.set(true)
                }
            }, Handler(Looper.getMainLooper()))

            val (screenWidth, screenHeight, densityDpi) = screenMetrics()
            val scale = min(1f, maxEdge.toFloat() / maxOf(screenWidth, screenHeight).toFloat())
            val videoWidth = even((screenWidth * scale).toInt())
            val videoHeight = even((screenHeight * scale).toInt())
            val bitrate = when {
                maxEdge >= 1080 && fps >= 60 -> 12_000_000
                maxEdge >= 1080 -> 8_000_000
                fps >= 60 -> 7_000_000
                else -> 5_000_000
            }

            outputUri = createOutputUri()
            fileDescriptor = contentResolver.openFileDescriptor(outputUri, "w")
                ?: throw IllegalStateException("Could not create output video")

            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mediaRecorder.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(videoWidth, videoHeight)
                setVideoFrameRate(fps)
                setVideoEncodingBitRate(bitrate)
                setOutputFile(fileDescriptor!!.fileDescriptor)
                prepare()
            }

            virtualDisplay = localProjection.createVirtualDisplay(
                "LiteRecorderDisplay",
                videoWidth,
                videoHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                mediaRecorder.surface,
                null,
                null
            ) ?: throw IllegalStateException("Could not create screen display")

            mediaRecorder.start()
            recordingStarted = true
            updateNotification("Recording gameplay • ${maxEdge}p / ${fps} FPS")

            while (!stopRequested.get()) {
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                    break
                }
            }
        } catch (e: Exception) {
            captureFailed = true
            updateNotification("Recorder stopped: ${e.localizedMessage ?: "error"}")
        } finally {
            try { virtualDisplay?.release() } catch (_: Exception) {}
            if (recordingStarted) {
                try { mediaRecorder?.stop() } catch (_: RuntimeException) { captureFailed = true }
            }
            try { mediaRecorder?.reset() } catch (_: Exception) {}
            try { mediaRecorder?.release() } catch (_: Exception) {}
            try { fileDescriptor?.close() } catch (_: Exception) {}
            try { localProjection?.stop() } catch (_: Exception) {}
            projection = null

            if (outputUri != null) {
                try {
                    if (recordingStarted && !captureFailed) {
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        contentResolver.update(outputUri, values, null, null)
                    } else {
                        contentResolver.delete(outputUri, null, null)
                    }
                } catch (_: Exception) {}
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun screenMetrics(): Triple<Int, Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
    }

    private fun even(value: Int): Int = (value.coerceAtLeast(2) / 2) * 2

    private fun createOutputUri(): Uri {
        val name = "LiteRecorder_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LiteRecorder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Gallery storage is unavailable")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Lite Recorder",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Shows when gameplay recording is active" }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, ScreenRecorderService::class.java).apply { action = ACTION_STOP }
        val pending = PendingIntent.getService(
            this,
            78,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("Lite Recorder")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", pending)
            .build()
    }

    private fun updateNotification(message: String) {
        try {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(message))
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        stopRequested.set(true)
        super.onDestroy()
    }
}
