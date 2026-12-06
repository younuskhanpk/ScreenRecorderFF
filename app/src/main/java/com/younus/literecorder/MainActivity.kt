package com.younus.literecorder

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var quality: Spinner
    private lateinit var frameRate: Spinner
    private lateinit var audioSource: Spinner
    private lateinit var status: TextView
    private lateinit var headline: TextView
    private lateinit var detail: TextView
    private lateinit var timer: TextView
    private lateinit var start: TextView
    private lateinit var stop: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false

    companion object {
        private const val REQUEST_CAPTURE = 4101
        private const val REQUEST_NOTIFICATIONS = 4102
        private const val REQUEST_AUDIO = 4103
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val EXTRA_MAX_EDGE = "max_edge"
        private const val EXTRA_FPS = "fps"
        private const val EXTRA_AUDIO_MODE = "audio_mode"
        private const val PREFS = "lite_recorder_state"
        private const val KEY_RECORDING = "is_recording"
        private const val KEY_START_TIME = "start_time"
        private const val KEY_LAST_DURATION = "last_duration"
        private const val KEY_LAST_STATUS = "last_status"
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshStatus()
            val message = intent?.getStringExtra(ScreenRecorderService.EXTRA_MESSAGE) ?: ""
            when (intent?.action) {
                ScreenRecorderService.ACTION_RECORDING_STARTED -> AlertDialog.Builder(this@MainActivity)
                    .setTitle("🔴 Recording started")
                    .setMessage("Your screen is now being recorded. You can open Free Fire.\n\nThe REC timer is running, and you can also stop recording from the notification.")
                    .setPositiveButton("GOT IT", null).show()
                ScreenRecorderService.ACTION_RECORDING_STOPPED -> {
                    val ok = intent.getBooleanExtra(ScreenRecorderService.EXTRA_SUCCESS, false)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(if (ok) "Video saved!" else "Recording stopped")
                        .setMessage(message)
                        .setPositiveButton("OK", null).show()
                }
                ScreenRecorderService.ACTION_RECORDING_FAILED -> AlertDialog.Builder(this@MainActivity)
                    .setTitle("Could not start recording")
                    .setMessage(message.ifBlank { "Please try again." })
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF0B1118.toInt()
        window.navigationBarColor = 0xFF0B1118.toInt()

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(0xFF0B1118.toInt())
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(25), dp(22), dp(28))
        }
        scroll.addView(page)

        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val logo = text("▶", 22f, 0xFF07130E.toInt(), true).apply {
            gravity = Gravity.CENTER
            background = shape(0xFF43D391.toInt(), 15)
        }
        brand.addView(logo, LinearLayout.LayoutParams(dp(48), dp(48)))
        val brandText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        brandText.addView(text("CLUTCHREC", 22f, 0xFFFFFFFF.toInt(), true))
        brandText.addView(text("GAMEPLAY SCREEN CAPTURE", 10f, 0xFF8295A4.toInt(), true).apply {
            letterSpacing = 0.12f; setPadding(0, dp(3), 0, 0)
        })
        brand.addView(brandText)
        page.addView(brand)
        space(page, 22)

        val liveCard = card()
        val liveTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        status = text("● READY", 11f, 0xFF43D391.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = shape(0xFF153428.toInt(), 25)
        }
        liveTop.addView(status)
        liveTop.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        liveTop.addView(text("LIVE STATUS", 10f, 0xFF8295A4.toInt(), true))
        liveCard.addView(liveTop)
        space(liveCard, 17)
        headline = text("Ready when you are", 20f, 0xFFFFFFFF.toInt(), true)
        liveCard.addView(headline)
        detail = text("Recording is currently off. 720p / 30 FPS is the smooth preset.", 12f, 0xFF9EADB9.toInt()).apply {
            setPadding(0, dp(5), 0, 0)
        }
        liveCard.addView(detail)
        space(liveCard, 16)
        val timerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(0xFF101B24.toInt(), 12)
            setPadding(dp(13), dp(11), dp(13), dp(11))
        }
        timerRow.addView(text("RECORDING TIME", 10f, 0xFF8FA2B1.toInt(), true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        timer = text("00:00:00", 21f, 0xFFFFFFFF.toInt(), true).apply { typeface = Typeface.MONOSPACE }
        timerRow.addView(timer)
        liveCard.addView(timerRow)
        page.addView(liveCard)
        space(page, 20)

        page.addView(text("RECORDING SETTINGS", 12f, 0xFF43D391.toInt(), true))
        space(page, 9)
        val settings = card()
        settings.addView(text("Video quality", 14f, 0xFFFFFFFF.toInt(), true))
        settings.addView(text("720p is tuned for a balance of clarity and smooth gameplay.", 11f, 0xFF8FA2B1.toInt()).apply {
            setPadding(0, dp(3), 0, dp(9))
        })
        quality = spinner(listOf("540p  •  Smoothest", "720p  •  Balanced", "1080p  •  HD"))
        quality.setSelection(1)
        settings.addView(quality, fullWidth(48))
        space(settings, 15)
        settings.addView(text("Frame rate", 14f, 0xFFFFFFFF.toInt(), true))
        settings.addView(text("60 FPS looks smoother but can add more load.", 11f, 0xFF8FA2B1.toInt()).apply {
            setPadding(0, dp(3), 0, dp(9))
        })
        frameRate = spinner(listOf("30 FPS  •  Recommended", "60 FPS  •  Smoother"))
        settings.addView(frameRate, fullWidth(48))
        space(settings, 15)
        settings.addView(text("Audio source", 14f, 0xFFFFFFFF.toInt(), true))
        settings.addView(text("Off gives the lowest load. Game audio works only when Android/the game allows playback capture.", 11f, 0xFF8FA2B1.toInt()).apply {
            setPadding(0, dp(3), 0, dp(9))
        })
        audioSource = spinner(listOf(
            "Off  •  Lowest lag",
            "Microphone",
            "Game / device sound  •  Android 10+"
        ))
        settings.addView(audioSource, fullWidth(48))
        page.addView(settings)
        space(page, 20)

        val controls = card()
        controls.addView(text("RECORDING CONTROLS", 11f, 0xFF8FA2B1.toInt(), true))
        space(controls, 12)
        start = button("●   START RECORDING", 0xFF43D391.toInt(), 0xFF07130E.toInt())
        start.setOnClickListener { confirmStart() }
        controls.addView(start, fullWidth(54))
        space(controls, 10)
        stop = button("■   STOP RECORDING", 0xFF2A3945.toInt(), 0xFF8B9AA5.toInt())
        stop.setOnClickListener { confirmStop() }
        controls.addView(stop, fullWidth(54))
        page.addView(controls)
        space(page, 18)

        val saveCard = card()
        saveCard.addView(text("WHERE ARE MY VIDEOS?", 11f, 0xFF43D391.toInt(), true))
        saveCard.addView(text("Gallery  →  Movies  →  ClutchRec", 14f, 0xFFFFFFFF.toInt(), true).apply {
            setPadding(0, dp(7), 0, 0)
        })
        saveCard.addView(text("Choose Off for the smoothest gameplay, Microphone for your voice, or Game / device sound for eligible app playback. Audio capture can add some extra load.", 11f, 0xFF9EADB9.toInt()).apply {
            setPadding(0, dp(10), 0, 0)
        })
        page.addView(saveCard)
        space(page, 18)
        page.addView(text("Optimized gameplay capture  •  ClutchRec", 10f, 0xFF617381.toInt()).apply {
            gravity = Gravity.CENTER
        })

        setContentView(scroll)
        refreshStatus()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(ScreenRecorderService.ACTION_RECORDING_STARTED)
            addAction(ScreenRecorderService.ACTION_RECORDING_STOPPED)
            addAction(ScreenRecorderService.ACTION_RECORDING_FAILED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
        receiverRegistered = true
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onStop() {
        if (receiverRegistered) {
            try { unregisterReceiver(receiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun confirmStart() {
        if (isRecording()) return
        val resolution = if (quality.selectedItemPosition == 1) "1080p" else "720p"
        val fps = if (frameRate.selectedItemPosition == 1) "60 FPS" else "30 FPS"
        val audio = when (audioSource.selectedItemPosition) {
            1 -> "Microphone"
            2 -> "Game / device sound"
            else -> "Off (lowest load)"
        }
        AlertDialog.Builder(this)
            .setTitle("Start screen recording?")
            .setMessage("Quality: $resolution\nFrame rate: $fps\n\nAndroid will ask permission to capture your screen. Recording begins after you allow it.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("START") { _, _ -> requestCapturePermission() }
            .show()
    }

    private fun confirmStop() {
        if (!isRecording()) {
            Toast.makeText(this, "No recording is running.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Stop recording?")
            .setMessage("The video will be finalized and saved to Gallery → Movies → LiteRecorder.")
            .setNegativeButton("KEEP RECORDING", null)
            .setPositiveButton("STOP & SAVE") { _, _ ->
                startService(Intent(this, ScreenRecorderService::class.java).apply {
                    action = ScreenRecorderService.ACTION_STOP
                })
                Toast.makeText(this, "Stopping and saving video…", Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun requestCapturePermission() {
        if (audioSource.selectedItemPosition != 0 &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS
            )
            return
        }
        launchCapturePermission()
    }

    private fun launchCapturePermission() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Permission callback for notification access")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO) {
            if (grantResults.isEmpty() || grantResults[0] != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                audioSource.setSelection(0)
                Toast.makeText(this, "Audio permission denied. Recording without sound.", Toast.LENGTH_LONG).show()
            }
            requestCapturePermission()
            return
        }
        if (requestCode == REQUEST_NOTIFICATIONS) {
            if (grantResults.isEmpty() || grantResults[0] != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Notifications are off. Recording controls may not appear in the shade.", Toast.LENGTH_LONG).show()
            }
            launchCapturePermission()
            return
        }
        if (requestCode != REQUEST_NOTIFICATIONS) return
        if (grantResults.isNotEmpty() &&
            grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            launchCapturePermission()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Notifications are needed")
                .setMessage("Android is hiding the recording notification and Stop button because notification access is off. Allow notifications for ClutchRec in App Settings, then start recording again.")
                .setNegativeButton("LATER", null)
                .setPositiveButton("OPEN SETTINGS") { _, _ ->
                    startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.parse("package:$packageName"))
                    )
                }
                .show()
        }
    }

    @Deprecated("Used for compatibility with the MediaProjection result flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            AlertDialog.Builder(this).setTitle("Permission not granted")
                .setMessage("Screen recording permission is required to start recording.")
                .setPositiveButton("OK", null).show()
            return
        }
        val edge = when (quality.selectedItemPosition) {
            0 -> 540
            2 -> 1080
            else -> 720
        }
        val fps = if (frameRate.selectedItemPosition == 1) 60 else 30
        val audioMode = audioSource.selectedItemPosition
        val serviceIntent = Intent(this, ScreenRecorderService::class.java).apply {
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
            putExtra(EXTRA_MAX_EDGE, edge)
            putExtra(EXTRA_FPS, fps)
            putExtra(EXTRA_AUDIO_MODE, audioMode)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            Toast.makeText(this, "Preparing recorder…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            AlertDialog.Builder(this).setTitle("Could not start")
                .setMessage(e.localizedMessage ?: "Please try again.")
                .setPositiveButton("OK", null).show()
        }
    }

    private fun refreshStatus() {
        if (!::status.isInitialized) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val recording = prefs.getBoolean(KEY_RECORDING, false)
        val started = prefs.getLong(KEY_START_TIME, 0L)
        val lastDuration = prefs.getLong(KEY_LAST_DURATION, 0L)
        val lastStatus = prefs.getString(KEY_LAST_STATUS, null)
        if (recording && started > 0L) {
            status.text = "●  REC"
            status.setTextColor(0xFFFF6B6B.toInt())
            status.background = shape(0xFF3B2026.toInt(), 25)
            headline.text = "Recording is in progress"
            detail.text = "Your screen is being captured right now."
            timer.text = formatDuration(System.currentTimeMillis() - started)
        } else {
            status.text = "●  READY"
            status.setTextColor(0xFF43D391.toInt())
            status.background = shape(0xFF153428.toInt(), 25)
            headline.text = lastStatus ?: "Ready when you are"
            detail.text = if (lastDuration > 0L) "Last recording length: ${formatDuration(lastDuration)}"
                else "Recording is currently off. 720p / 30 FPS is the smooth preset."
            timer.text = if (lastDuration > 0L) formatDuration(lastDuration) else "00:00:00"
        }
        start.isEnabled = !recording
        start.alpha = if (recording) 0.45f else 1f
        stop.isEnabled = recording
        stop.alpha = if (recording) 1f else 0.5f
    }

    private fun isRecording() = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_RECORDING, false)

    private fun formatDuration(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600L, (s % 3600L) / 60L, s % 60L)
    }

    private fun spinner(options: List<String>): Spinner {
        val view = Spinner(this)
        view.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, options) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                TextView(this@MainActivity).apply {
                    text = getItem(position); textSize = 14f; setTextColor(0xFFFFFFFF.toInt())
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(13), 0, dp(8), 0)
                }
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                TextView(this@MainActivity).apply {
                    text = getItem(position); textSize = 14f; setTextColor(0xFF17232C.toInt())
                    setBackgroundColor(0xFFF1F5F7.toInt()); gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                }
        }
        view.background = shape(0xFF172630.toInt(), 12, 0xFF2B3D49.toInt())
        return view
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(0xFF17232D.toInt(), 17, 0xFF263641.toInt())
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    private fun button(label: String, bg: Int, fg: Int) = text(label, 14f, fg, true).apply {
        gravity = Gravity.CENTER
        background = shape(bg, 13)
        isClickable = true
        isFocusable = true
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun space(parent: LinearLayout, height: Int) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun fullWidth(height: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height))

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
