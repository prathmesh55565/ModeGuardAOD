package com.modeguard.aod.ui

import android.animation.ObjectAnimator
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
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
import com.modeguard.aod.R
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.ModeSnapshot
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.random.Random

class AodModeOverlayActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable { dismissAod() }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var modeCollectorJob: Job? = null
    private var progressAnimator: ObjectAnimator? = null
    private var isDismissing = false

    private lateinit var content: LinearLayout
    private lateinit var modeIcon: ImageView
    private lateinit var modeLabel: TextView
    private lateinit var vipBadge: TextView
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableWakeFlags()

        val lp = window.attributes
        lp.screenBrightness = 0.16f
        window.attributes = lp

        setContentView(R.layout.activity_aod_overlay)

        val root = findViewById<View>(R.id.aod_root)
        content = findViewById(R.id.aod_content)
        modeIcon = findViewById(R.id.aod_mode_icon)
        modeLabel = findViewById(R.id.aod_mode_label)
        vipBadge = findViewById(R.id.aod_vip_badge)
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
        renderSnapshot(RingerModeController.refreshSnapshot(this, source = "aod_resume"))
        modeCollectorJob?.cancel()
        modeCollectorJob = uiScope.launch {
            RingerModeController.modeState.collect { snapshot ->
                renderSnapshot(snapshot)
            }
        }
    }

    override fun onPause() {
        isCurrentlyVisible = false
        modeCollectorJob?.cancel()
        modeCollectorJob = null
        super.onPause()
    }

    override fun onDestroy() {
        isCurrentlyVisible = false
        modeCollectorJob?.cancel()
        uiScope.cancel()
        progressAnimator?.cancel()
        handler.removeCallbacks(autoDismissRunnable)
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

        content.animate().alpha(0f).setDuration(300L).withEndAction {
            disableWakeFlags()
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) ScreenMonitorService.markAodDismissedWhileLocked()
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }.start()
    }

    private fun refreshAndRestartTimer() {
        renderSnapshot(RingerModeController.currentSnapshot)

        // Classic off-center burn-in drift per launch.
        val density = resources.displayMetrics.density
        content.translationX = Random.nextInt(-22, 23) * density
        content.translationY = Random.nextInt(-48, 36) * density
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(380L).start()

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

    private fun renderSnapshot(snapshot: ModeSnapshot) {
        val mode = snapshot.mode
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

        vipBadge.text = when {
            mode == GuardMode.TOTAL_DND && !AppPrefs.isVipBypassTotalSilent(this) -> "ALL MUTED"
            AppPrefs.isVipEnabled(this) -> "VIP ON"
            else -> "VIP OFF"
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
