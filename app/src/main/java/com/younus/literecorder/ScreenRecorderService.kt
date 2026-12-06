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
        const val ACTION_RECORDING_STARTED = "com.younus.literecorder.RECORDING_STARTED"
        const val ACTION_RECORDING_STOPPED = "com.younus.literecorder.RECORDING_STOPPED"
        const val ACTION_RECORDING_FAILED = "com.younus.literecorder.RECORDING_FAILED"
        const val EXTRA_SUCCESS = "success"
        const val EXTRA_MESSAGE = "message"

        private const val CHANNEL_ID = "clutchrec_recording"
        private const val ALERT_CHANNEL_ID = "clutchrec_alerts"
        private const val NOTIFICATION_ID = 77
        private const val FINISHED_NOTIFICATION_ID = 78
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val EXTRA_MAX_EDGE = "max_edge"
        private const val EXTRA_FPS = "fps"
        private const val PREFS = "lite_recorder_state"
        private const val KEY_RECORDING = "is_recording"
        private const val KEY_START_TIME = "start_time"
        private const val KEY_LAST_DURATION = "last_duration"
        private const val KEY_LAST_STATUS = "last_status"
    }

    private val stopRequested = AtomicBoolean(false)
    @Volatile private var recorderThread: Thread? = null
    @Volatile private var projection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRequested.set(true)
            updateRecordingNotification("Stopping and saving your video…")
            return START_NOT_STICKY
        }

        if (recorderThread?.isAlive == true) return START_NOT_STICKY
        stopRequested.set(false)
        createNotificationChannels()

        val foregroundNotification = buildRecordingNotification("Preparing ClutchRec…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                foregroundNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, foregroundNotification)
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
            val message = "Screen capture permission was not received. Please try again."
            saveStoppedState(0L, "Ready when you are")
            stopForeground(STOP_FOREGROUND_REMOVE)
            sendStatus(ACTION_RECORDING_FAILED, false, message)
            showFinishedNotification(false, 0L, message)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        recorderThread = Thread {
            runRecorder(resultCode, resultData, maxEdge, fps)
        }.apply {
            name = "ClutchRecEncoder"
            start()
        }
        return START_NOT_STICKY
    }

    private fun runRecorder(resultCode: Int, resultData: Intent, targetShortSide: Int, fps: Int) {
        var outputUri: Uri? = null
        var fileDescriptor: android.os.ParcelFileDescriptor? = null
        var mediaRecorder: MediaRecorder? = null
        var virtualDisplay: VirtualDisplay? = null
        var localProjection: MediaProjection? = null
        var recordingStarted = false
        var captureFailed = false
        var failureMessage = "Recording could not be completed."
        var recordingStartedAt = 0L
        var lastNotificationAt = 0L

        try {
            val projectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            localProjection = projectionManager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("Screen capture permission expired")
            projection = localProjection

            localProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopRequested.set(true)
                }
            }, Handler(Looper.getMainLooper()))

            val (screenWidth, screenHeight, densityDpi) = screenMetrics()

            // For portrait phones, 720p means 720 pixels across the short side,
            // not a total long-edge size of only 720 pixels.
            val sourceShortSide = min(screenWidth, screenHeight).coerceAtLeast(2)
            val scale = min(1f, targetShortSide.toFloat() / sourceShortSide.toFloat())
            val videoWidth = even((screenWidth * scale).toInt())
            val videoHeight = even((screenHeight * scale).toInt())

            // Hardware H.264 encoding is used by MediaRecorder. A higher bitrate
            // reduces blockiness without adding audio capture or a software encoder.
            val bitrate = when {
                targetShortSide >= 1080 && fps >= 60 -> 20_000_000
                targetShortSide >= 1080 -> 14_000_000
                fps >= 60 -> 10_000_000
                else -> 7_000_000
            }

            outputUri = createOutputUri()
            fileDescriptor = contentResolver.openFileDescriptor(outputUri, "w")
                ?: throw IllegalStateException("Could not create the output video")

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
                "ClutchRecScreen",
                videoWidth,
                videoHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                mediaRecorder.surface,
                null,
                null
            ) ?: throw IllegalStateException("Could not create the virtual screen")

            mediaRecorder.start()
            recordingStarted = true
            recordingStartedAt = System.currentTimeMillis()

            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_RECORDING, true)
                .putLong(KEY_START_TIME, recordingStartedAt)
                .putString(KEY_LAST_STATUS, "Ready when you are")
                .apply()

            val startedMessage = "● REC  •  ${formatDuration(0L)}  •  ${targetShortSide}p / ${fps} FPS"
            updateRecordingNotification(startedMessage)
            sendStatus(
                ACTION_RECORDING_STARTED,
                true,
                "ClutchRec is recording at ${targetShortSide}p / ${fps} FPS."
            )

            // Keep the service responsive but do not spin a busy loop.
            while (!stopRequested.get()) {
                try {
                    Thread.sleep(500L)
                } catch (_: InterruptedException) {
                    break
                }

                val now = System.currentTimeMillis()
                if (now - lastNotificationAt >= 5000L) {
                    updateRecordingNotification(
                        "● REC  •  ${formatDuration(now - recordingStartedAt)}  •  Tap Stop to finish"
                    )
                    lastNotificationAt = now
                }
            }
        } catch (e: Exception) {
            captureFailed = true
            failureMessage = e.localizedMessage ?: "Please try again with 720p / 30 FPS."
            updateRecordingNotification("ClutchRec error: $failureMessage")
        } finally {
            try { virtualDisplay?.release() } catch (_: Exception) {}

            if (recordingStarted) {
                try {
                    mediaRecorder?.stop()
                } catch (_: RuntimeException) {
                    captureFailed = true
                    failureMessage =
                        "The video could not be finalized. Try 720p / 30 FPS and record a shorter clip."
                }
            }

            try { mediaRecorder?.reset() } catch (_: Exception) {}
            try { mediaRecorder?.release() } catch (_: Exception) {}
            try { fileDescriptor?.close() } catch (_: Exception) {}
            try { localProjection?.stop() } catch (_: Exception) {}
            projection = null

            val duration = if (recordingStartedAt > 0L) {
                (System.currentTimeMillis() - recordingStartedAt).coerceAtLeast(0L)
            } else {
                0L
            }
            val succeeded = recordingStarted && !captureFailed
            val finalMessage = if (succeeded) {
                "Your video is saved in Gallery → Movies → ClutchRec."
            } else {
                failureMessage
            }

            if (outputUri != null) {
                try {
                    if (succeeded) {
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        contentResolver.update(outputUri, values, null, null)
                    } else {
                        contentResolver.delete(outputUri, null, null)
                    }
                } catch (_: Exception) {}
            }

            saveStoppedState(duration, if (succeeded) "Video saved!" else "Recording stopped")
            stopForeground(STOP_FOREGROUND_REMOVE)

            if (recordingStarted) {
                sendStatus(ACTION_RECORDING_STOPPED, succeeded, finalMessage)
            } else {
                sendStatus(ACTION_RECORDING_FAILED, false, finalMessage)
            }
            showFinishedNotification(succeeded, duration, finalMessage)
            stopSelf()
        }
    }

    private fun saveStoppedState(duration: Long, label: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_RECORDING, false)
            .putLong(KEY_LAST_DURATION, duration)
            .putString(KEY_LAST_STATUS, label)
            .apply()
    }

    private fun sendStatus(action: String, success: Boolean, message: String) {
        val statusIntent = Intent(action).setPackage(packageName).apply {
            putExtra(EXTRA_SUCCESS, success)
            putExtra(EXTRA_MESSAGE, message)
        }
        sendBroadcast(statusIntent)
    }

    private fun screenMetrics(): Triple<Int, Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(metrics)
        return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
    }

    private fun even(value: Int): Int = (value.coerceAtLeast(2) / 2) * 2

    private fun formatDuration(milliseconds: Long): String {
        val seconds = (milliseconds / 1000L).coerceAtLeast(0L)
        val hours = seconds / 3600L
        val minutes = (seconds % 3600L) / 60L
        val remaining = seconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, remaining)
    }

    private fun createOutputUri(): Uri {
        val name = "ClutchRec_" +
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                Environment.DIRECTORY_MOVIES + "/ClutchRec"
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Gallery storage is unavailable")
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

            val recordingChannel = NotificationChannel(
                CHANNEL_ID,
                "ClutchRec recording",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows whether screen recording is active"
                setShowBadge(false)
            }

            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "ClutchRec alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts when recordings finish or fail"
            }

            manager.createNotificationChannel(recordingChannel)
            manager.createNotificationChannel(alertChannel)
        }
    }

    private fun buildRecordingNotification(message: String): Notification {
        val stopIntent = Intent(this, ScreenRecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            78,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPending = PendingIntent.getActivity(
            this,
            79,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val startedAt = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getLong(KEY_START_TIME, 0L)

        return builder
            .setContentTitle("🔴 ClutchRec • Recording")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText("$message\\nTap Stop to finish and save your video."))
            .setContentIntent(openPending)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setWhen(if (startedAt > 0L) startedAt else System.currentTimeMillis())
            .setUsesChronometer(startedAt > 0L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "STOP RECORDING", stopPending)
            .build()
    }

    private fun updateRecordingNotification(message: String) {
        try {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildRecordingNotification(message))
        } catch (_: Exception) {}
    }

    private fun showFinishedNotification(success: Boolean, duration: Long, message: String) {
        try {
            val openPending = PendingIntent.getActivity(
                this,
                80,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = if (success) "Recording saved!" else "Recording not saved"
            val detail = if (success) {
                "Duration ${formatDuration(duration)} • Gallery → Movies → ClutchRec"
            } else {
                message
            }

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, ALERT_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }

            val notification = builder
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(Notification.BigTextStyle().bigText(detail))
                .setContentIntent(openPending)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setAutoCancel(true)
                .setOngoing(false)
                .build()

            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(FINISHED_NOTIFICATION_ID, notification)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        stopRequested.set(true)
        super.onDestroy()
    }
}
