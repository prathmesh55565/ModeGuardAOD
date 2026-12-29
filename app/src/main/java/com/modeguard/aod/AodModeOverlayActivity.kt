package com.modeguard.aod

import android.animation.ObjectAnimator
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.media.AudioManager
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
    private val autoDismissRunnable = Runnable { dismissAod() }
    private val delayedRefresh1 = Runnable { renderCurrentMode() }
    private val delayedRefresh2 = Runnable { renderCurrentMode() }
    private var progressAnimator: ObjectAnimator? = null
    private var receiverRegistered = false
    private var isDismissing = false

    private lateinit var content: LinearLayout
    private lateinit var modeIcon: ImageView
    private lateinit var modeLabel: TextView
    private lateinit var vipStatus: TextView
    private lateinit var progressBar: ProgressBar

    private val liveModeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            renderCurrentMode()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableWakeFlags()

        // Keep AOD softly lit for its 10s display window.
        val lp = window.attributes
        lp.screenBrightness = 0.25f
        window.attributes = lp

        setContentView(R.layout.activity_aod_overlay)

        val root = findViewById<View>(R.id.aod_root)
        content = findViewById(R.id.aod_content)
        modeIcon = findViewById(R.id.aod_mode_icon)
        modeLabel = findViewById(R.id.aod_mode_label)
        vipStatus = findViewById(R.id.aod_vip_status)
        progressBar = findViewById(R.id.aod_progress)

        root.setOnClickListener { dismissAod() }
        hideSystemBars()

        refreshAndRestartTimer()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        isDismissing = false
        enableWakeFlags()
        hideSystemBars()
        refreshAndRestartTimer()
    }

    override fun onResume() {
        super.onResume()
        isCurrentlyVisible = true
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            ContextCompat.registerReceiver(
                this,
                liveModeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        }
        renderCurrentMode()
        handler.removeCallbacks(delayedRefresh1)
        handler.removeCallbacks(delayedRefresh2)
        handler.postDelayed(delayedRefresh1, 180L)
        handler.postDelayed(delayedRefresh2, 480L)
    }

    override fun onPause() {
        isCurrentlyVisible = false
        handler.removeCallbacks(delayedRefresh1)
        handler.removeCallbacks(delayedRefresh2)
        if (receiverRegistered) {
            try {
                unregisterReceiver(liveModeReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        isCurrentlyVisible = false
        progressAnimator?.cancel()
        handler.removeCallbacks(autoDismissRunnable)
        handler.removeCallbacks(delayedRefresh1)
        handler.removeCallbacks(delayedRefresh2)
        super.onDestroy()
    }

    private fun enableWakeFlags() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
    }

    private fun disableWakeFlags() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setTurnScreenOn(false)
        } else {
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }

    private fun dismissAod() {
        if (isDismissing) return
        isDismissing = true
        progressAnimator?.cancel()
        handler.removeCallbacks(autoDismissRunnable)

        content.animate().alpha(0f).setDuration(220L).withEndAction {
            disableWakeFlags()
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) {
                ScreenMonitorService.markAodDismissedWhileLocked()
            }
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }.start()
    }

    private fun refreshAndRestartTimer() {
        renderCurrentMode()

        // Subtle OLED burn-in pixel shift
        content.translationX = Random.nextInt(-22, 23).toFloat()
        content.translationY = Random.nextInt(-42, 43).toFloat()
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(300L).start()

        progressAnimator?.cancel()
        progressBar.progress = 100
        progressAnimator = ObjectAnimator.ofInt(progressBar, "progress", 100, 0).apply {
            duration = DISPLAY_DURATION_MS
            interpolator = LinearInterpolator()
            start()
        }

        handler.removeCallbacks(autoDismissRunnable)
        handler.postDelayed(autoDismissRunnable, DISPLAY_DURATION_MS)
    }

    private fun renderCurrentMode() {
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

        @Volatile
        var isCurrentlyVisible = false
    }
}
