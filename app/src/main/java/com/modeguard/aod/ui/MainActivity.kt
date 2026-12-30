package com.modeguard.aod.ui

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.modeguard.aod.R
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.SubscriptionManager
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService
import com.modeguard.aod.widget.ModeGuardWidgetProvider

interface RefreshableTab {
    fun refreshUi()
}

class MainActivity : AppCompatActivity() {

    lateinit var subscriptionManager: SubscriptionManager
        private set

    private lateinit var bottomNav: BottomNavigationView
    private var receiverRegistered = false

    private val modeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshActiveTab()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        subscriptionManager = SubscriptionManager(this) {
            runOnUiThread {
                refreshActiveTab()
                ModeGuardWidgetProvider.refreshAll(this)
            }
        }
        subscriptionManager.connectBilling()

        bottomNav = findViewById(R.id.bottom_nav)
        bottomNav.setOnItemSelectedListener { item ->
            val fragment: Fragment = when (item.itemId) {
                R.id.nav_home -> HomeFragment()
                R.id.nav_vip -> VipFragment()
                R.id.nav_setup -> SetupFragment()
                else -> return@setOnItemSelectedListener false
            }
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, fragment)
                .commit()
            true
        }

        if (savedInstanceState == null) {
            bottomNav.selectedItemId = R.id.nav_home
        }
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            ContextCompat.registerReceiver(this, modeChangeReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            receiverRegistered = true
        }
        refreshActiveTab()
        ModeGuardWidgetProvider.refreshAll(this)
    }

    override fun onPause() {
        if (receiverRegistered) {
            try { unregisterReceiver(modeChangeReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        subscriptionManager.destroy()
        super.onDestroy()
    }

    fun switchToTab(itemId: Int) {
        bottomNav.selectedItemId = itemId
    }

    fun refreshActiveTab() {
        val current = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (current is RefreshableTab && current.isAdded) {
            current.refreshUi()
        }
    }

    fun applyMode(mode: GuardMode): Boolean {
        val ok = DndController.setMode(this, mode)
        if (!ok) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Do Not Disturb Access Needed")
                .setMessage("Allow Do Not Disturb access to switch into Silent or Total Silent DND mode.")
                .setPositiveButton("Open Settings") { _, _ ->
                    startActivity(PermissionHelper.dndSettingsIntent())
                }
                .setNegativeButton("Cancel", null)
                .show()
            return false
        }
        refreshActiveTab()
        bottomNav.postDelayed({ refreshActiveTab() }, 200L)
        bottomNav.postDelayed({ refreshActiveTab() }, 500L)
        return true
    }

    fun setMonitorEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            AppPrefs.setMonitorDesired(this, false)
            stopService(Intent(this, ScreenMonitorService::class.java))
            toast("Screen-off AOD monitor stopped")
            refreshActiveTab()
            return true
        }

        if (!requireProAccess("Screen-Off 10s AOD")) return false

        val status = PermissionHelper.checkAll(this)
        if (!status.coreAodReady) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Setup Required")
                .setMessage("Please grant Overlay and Notifications permissions on the Setup tab so the 10s AOD works reliably.")
                .setPositiveButton("Open Setup") { _, _ -> switchToTab(R.id.nav_setup) }
                .setNegativeButton("Cancel", null)
                .show()
            return false
        }

        AppPrefs.setMonitorDesired(this, true)
        ContextCompat.startForegroundService(this, Intent(this, ScreenMonitorService::class.java))
        toast("Screen-off AOD monitor active")
        bottomNav.postDelayed({ refreshActiveTab() }, 200L)
        return true
    }

    fun requireProAccess(featureName: String): Boolean {
        if (subscriptionManager.hasAccess()) return true
        MaterialAlertDialogBuilder(this)
            .setTitle("Trial Expired")
            .setMessage("Your 3-day free trial has ended. Subscribe for ₹20/year to continue using $featureName.")
            .setPositiveButton("Subscribe (₹20/yr)") { _, _ -> launchSubscribe() }
            .setNegativeButton("Later", null)
            .show()
        return false
    }

    fun launchSubscribe() {
        if (!subscriptionManager.launchSubscribeFlow(this)) {
            toast("Play Billing requires Play Console setup for '${SubscriptionManager.PRODUCT_ID_YEARLY}'.")
        }
    }

    fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
