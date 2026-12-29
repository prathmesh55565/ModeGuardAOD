package com.modeguard.aod

import android.animation.ObjectAnimator
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.random.Random

class AodModeOverlayActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable { finish() }
    private var progressAnimator: ObjectAnimator? = null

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

        // Keep AOD softly lit for its 10s display window.
        val lp = window.attributes
        lp.screenBrightness = 0.25f
        window.attributes = lp

        setContentView(R.layout.activity_aod_overlay)

        val root = findViewById<View>(R.id.aod_root)
        val content = findViewById<LinearLayout>(R.id.aod_content)
        val modeIcon = findViewById<ImageView>(R.id.aod_mode_icon)
        val modeLabel = findViewById<TextView>(R.id.aod_mode_label)
        val vipStatus = findViewById<TextView>(R.id.aod_vip_status)
        val progressBar = findViewById<ProgressBar>(R.id.aod_progress)

        val mode = DndController.getCurrentMode(this)
        val (label, iconRes, colorRes) = when (mode) {
            GuardMode.RING -> Triple("RING", R.drawable.ic_ring, R.color.mode_ring)
            GuardMode.VIBRATE -> Triple("VIBRATE", R.drawable.ic_vibrate, R.color.mode_vibrate)
            GuardMode.SILENT -> Triple("SILENT", R.drawable.ic_silent, R.color.mode_silent)
            GuardMode.TOTAL_DND -> Triple("TOTAL DND", R.drawable.ic_dnd, R.color.mode_dnd)
        }

        val accentColor = ContextCompat.getColor(this, colorRes)
        modeIcon.setImageResource(iconRes)
        modeIcon.imageTintList = ColorStateList.valueOf(accentColor)
        modeLabel.text = label
        modeLabel.setTextColor(accentColor)

        val vipCount = ModeGuardPrefs.getVipContacts(this).size
        val vipEnabled = ModeGuardPrefs.isVipEnabled(this)
        val vipBypassTotal = ModeGuardPrefs.isVipBypassTotalSilent(this)

        vipStatus.text = when {
            mode == GuardMode.TOTAL_DND && !vipBypassTotal -> "Total Silent • Even VIP Calls Muted"
            mode == GuardMode.TOTAL_DND && vipBypassTotal -> "Total Silent • VIP Calls Allowed"
            !vipEnabled -> "VIP Call Override Off"
            vipCount > 0 -> "VIP Shield On • $vipCount VIP Contact${if (vipCount == 1) "" else "s"}"
            else -> "Repeat Caller Shield Active"
        }

        progressBar.progressTintList = ColorStateList.valueOf(accentColor)

        // Subtle OLED burn-in pixel shift
        content.translationX = Random.nextInt(-22, 23).toFloat()
        content.translationY = Random.nextInt(-42, 43).toFloat()
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(350L).start()

        root.setOnClickListener { finish() }

        hideSystemBars()

        progressAnimator = ObjectAnimator.ofInt(progressBar, "progress", 100, 0).apply {
            duration = DISPLAY_DURATION_MS
            interpolator = LinearInterpolator()
            start()
        }
        handler.postDelayed(autoDismissRunnable, DISPLAY_DURATION_MS)
    }

    override fun onDestroy() {
        progressAnimator?.cancel()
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

    companion object {
        private const val DISPLAY_DURATION_MS = 10_000L
    }
}
