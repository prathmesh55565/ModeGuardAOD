package com.modeguard.aod

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var ringerText: TextView
    private lateinit var planText: TextView
    private lateinit var subscriptionManager: SubscriptionManager

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startMonitorService()
            } else {
                statusText.text = "Notification permission denied. Service cannot run in foreground."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "ModeGuard AOD"
            textSize = 26f
            gravity = Gravity.CENTER
        }

        ringerText = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 24)
        }

        statusText = TextView(this).apply {
            text = "Service idle"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        }

        planText = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }

        subscriptionManager = SubscriptionManager(this) {
            runOnUiThread {
                planText.text = subscriptionManager.getStatusLabel()
            }
        }
        subscriptionManager.connectBilling()
        planText.text = subscriptionManager.getStatusLabel()

        val startButton = Button(this).apply {
            text = "Start Screen-Off Monitor"
            setOnClickListener { ensurePermissionAndStart() }
        }

        val stopButton = Button(this).apply {
            text = "Stop Monitor"
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenMonitorService::class.java))
                statusText.text = "Service stopped"
            }
        }

        val previewButton = Button(this).apply {
            text = "Preview 10s AOD Overlay"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, AodModeOverlayActivity::class.java))
            }
        }

        val subscribeButton = Button(this).apply {
            text = "Subscribe (₹20 / year)"
            setOnClickListener {
                val launched = subscriptionManager.launchSubscribeFlow(this@MainActivity)
                if (!launched) {
                    statusText.text = "Play Billing unavailable in debug/sideloaded build. Configure '${SubscriptionManager.PRODUCT_ID_YEARLY}' in Play Console."
                }
            }
        }

        root.addView(title)
        root.addView(ringerText)
        root.addView(statusText)
        root.addView(planText)
        root.addView(startButton)
        root.addView(stopButton)
        root.addView(previewButton)
        root.addView(subscribeButton)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val modeLabel = when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "SILENT"
            AudioManager.RINGER_MODE_VIBRATE -> "VIBRATE"
            AudioManager.RINGER_MODE_NORMAL -> "RING"
            else -> "UNKNOWN"
        }
        ringerText.text = "Current Ringer Mode: $modeLabel"
    }

    private fun ensurePermissionAndStart() {
        if (!subscriptionManager.hasAccess()) {
            statusText.text = "Your 3-day free trial has ended. Subscribe for ₹20/year to continue."
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            statusText.text = "Please allow 'Display over other apps' so AOD works from outside the app."
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startMonitorService()
    }

    private fun startMonitorService() {
        val intent = Intent(this, ScreenMonitorService::class.java)
        ContextCompat.startForegroundService(this, intent)
        statusText.text = "Monitoring ACTION_SCREEN_OFF"
    }

    override fun onDestroy() {
        subscriptionManager.destroy()
        super.onDestroy()
    }
}
