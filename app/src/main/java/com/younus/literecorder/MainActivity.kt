package com.younus.literecorder

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var resolutionSpinner: Spinner
    private lateinit var fpsSpinner: Spinner

    companion object {
        private const val REQUEST_CAPTURE = 4101
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val EXTRA_MAX_EDGE = "max_edge"
        private const val EXTRA_FPS = "fps"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
            setBackgroundColor(0xFF101820.toInt())
        }

        val title = TextView(this).apply {
            text = "LITE RECORDER"
            textSize = 27f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            letterSpacing = 0.08f
        }
        root.addView(title, matchWrap())

        val subtitle = TextView(this).apply {
            text = "Simple gameplay screen recording"
            textSize = 14f
            setTextColor(0xFFB7C4CC.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(28))
        }
        root.addView(subtitle, matchWrap())

        addLabel(root, "VIDEO QUALITY")
        resolutionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("720p — Low lag (recommended)", "1080p HD — More load")
            )
        }
        root.addView(resolutionSpinner, matchWrap())

        addLabel(root, "FRAME RATE")
        fpsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("30 FPS — Recommended", "60 FPS — More load")
            )
        }
        root.addView(fpsSpinner, matchWrap())

        val note = TextView(this).apply {
            text = "For smoother Free Fire gameplay, start with 720p / 30 FPS. 1080p recording depends on your phone's hardware. This version records video only; game audio is not included."
            textSize = 13f
            setTextColor(0xFFD6DEE3.toInt())
            setPadding(dp(2), dp(22), dp(2), dp(20))
        }
        root.addView(note, matchWrap())

        val startButton = Button(this).apply {
            text = "START RECORDING"
            isAllCaps = false
            setOnClickListener { requestCapturePermission() }
        }
        root.addView(startButton, matchWidth())

        val stopButton = Button(this).apply {
            text = "STOP RECORDING"
            isAllCaps = false
            setOnClickListener {
                startService(Intent(this@MainActivity, ScreenRecorderService::class.java).apply {
                    action = ScreenRecorderService.ACTION_STOP
                })
                Toast.makeText(this@MainActivity, "Stopping recorder…", Toast.LENGTH_SHORT).show()
            }
        }
        val stopParams = matchWidth().apply { topMargin = dp(10) }
        root.addView(stopButton, stopParams)

        val footer = TextView(this).apply {
            text = "Saved videos: Gallery → Movies → LiteRecorder"
            textSize = 12f
            setTextColor(0xFF91A3AD.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
        }
        root.addView(footer, matchWrap())

        setContentView(root)
    }

    private fun requestCapturePermission() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Used for compatibility with the MediaProjection result flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen recording permission was not granted", Toast.LENGTH_SHORT).show()
            return
        }

        val maxEdge = if (resolutionSpinner.selectedItemPosition == 1) 1080 else 720
        val fps = if (fpsSpinner.selectedItemPosition == 1) 60 else 30
        val serviceIntent = Intent(this, ScreenRecorderService::class.java).apply {
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
            putExtra(EXTRA_MAX_EDGE, maxEdge)
            putExtra(EXTRA_FPS, fps)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            Toast.makeText(this, "Recorder starting…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start recorder: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun addLabel(parent: LinearLayout, value: String) {
        parent.addView(TextView(this).apply {
            text = value
            textSize = 12f
            setTextColor(0xFF35D18A.toInt())
            setPadding(0, dp(14), 0, dp(5))
        }, matchWidth())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun matchWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        dp(52)
    )
}
