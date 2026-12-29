package com.modeguard.aod

import android.content.Context
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.random.Random

class AodModeOverlayActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val (modeLabel, accentColor) = when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "SILENT" to Color.parseColor("#FF5252")
            AudioManager.RINGER_MODE_VIBRATE -> "VIBRATE" to Color.parseColor("#FFB74D")
            AudioManager.RINGER_MODE_NORMAL -> "RING" to Color.parseColor("#69F0AE")
            else -> "UNKNOWN" to Color.WHITE
        }

        // Subtle burn-in pixel shift
        val shiftX = Random.nextInt(-24, 25)
        val shiftY = Random.nextInt(-48, 49)

        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            setOnClickListener { finish() }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            translationX = shiftX.toFloat()
            translationY = shiftY.toFloat()
        }

        val modeView = TextView(this).apply {
            text = modeLabel
            textSize = 42f
            setTextColor(accentColor)
            gravity = Gravity.CENTER
        }

        val subtitleView = TextView(this).apply {
            text = "RINGER MODE • 10s AOD"
            textSize = 13f
            setTextColor(Color.parseColor("#888888"))
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 0)
        }

        content.addView(modeView)
        content.addView(subtitleView)

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        container.addView(content, params)
        setContentView(container)

        hideSystemBars()
        handler.postDelayed(autoDismissRunnable, 10_000L)
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoDismissRunnable)
        super.onDestroy()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }
}
