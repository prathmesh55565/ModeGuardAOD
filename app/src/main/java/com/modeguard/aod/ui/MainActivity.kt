package com.modeguard.aod.ui

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.modeguard.aod.R
import com.modeguard.aod.core.AuthManager
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.EntitlementRepository
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.SubscriptionManager
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface RefreshableTab {
    fun refreshUi()
}

class MainActivity : AppCompatActivity() {

    lateinit var subscriptionManager: SubscriptionManager
        private set

    private lateinit var bottomNav: BottomNavigationView
    private var receiverRegistered = false
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val modeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (DndController.shouldIgnoreSystemCallback("main_receiver", context.applicationContext)) {
                return
            }
            refreshActiveTab()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applySavedThemeMode(this)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.main_root)
        val dockWrapper = findViewById<View>(R.id.floating_dock_wrapper)
        val baseDockMarginBottom = (dockWrapper.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            findViewById<View>(R.id.fragment_container).setPadding(0, sysBars.top, 0, 0)
            val lp = dockWrapper.layoutParams as android.widget.FrameLayout.LayoutParams
            lp.bottomMargin = baseDockMarginBottom + sysBars.bottom
            dockWrapper.layoutParams = lp
            insets
        }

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
        uiScope.cancel()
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

    fun applyThemeSelection(modeKey: String) {
        AppPrefs.setThemeMode(this, modeKey)
        applySavedThemeMode(this)
    }

    fun applyMode(mode: GuardMode, callerSource: String = "home"): Boolean {
        val ok = DndController.setModeVerified(
            context = this,
            mode = mode,
            onSettled = { actualMode, matched ->
                runOnUiThread {
                    refreshActiveTab()
                    if (!matched) {
                        val msg = if ((mode == GuardMode.RING || mode == GuardMode.VIBRATE) &&
                            DndController.isSystemDndActive(this)
                        ) {
                            "System DND stayed on — check DND schedule or alert slider"
                        } else {
                            "Couldn't switch — phone stayed on ${actualMode.name.replace('_', ' ')}"
                        }
                        toast(msg)
                    }
                }
            },
            callerSource = callerSource
        )
        if (!ok) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Allow Do Not Disturb Access")
                .setMessage("Needed to switch into Silent or Total DND cleanly.")
                .setPositiveButton("Open Settings") { _, _ ->
                    startActivity(PermissionHelper.dndSettingsIntent())
                }
                .setNegativeButton("Not now", null)
                .show()
            return false
        }
        refreshActiveTab()
        return true
    }

    fun setMonitorEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            AppPrefs.setMonitorDesired(this, false)
            stopService(Intent(this, ScreenMonitorService::class.java))
            refreshActiveTab()
            return true
        }

        if (!requireProAccess("10s lock-screen cue")) return false

        val status = PermissionHelper.checkAll(this)
        if (!status.coreAodReady) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Finish Quick Setup")
                .setMessage("Allow Display Overlay and Notifications on Setup so the 10s lock cue appears reliably.")
                .setPositiveButton("Open Setup") { _, _ -> switchToTab(R.id.nav_setup) }
                .setNegativeButton("Later", null)
                .show()
            return false
        }

        AppPrefs.setMonitorDesired(this, true)
        ContextCompat.startForegroundService(this, Intent(this, ScreenMonitorService::class.java))
        bottomNav.postDelayed({ refreshActiveTab() }, 200L)
        return true
    }

    fun openAccountSheet() {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_account, null)
        sheet.setContentView(view)

        val title = view.findViewById<TextView>(R.id.sheet_account_title)
        val subtitle = view.findViewById<TextView>(R.id.sheet_account_subtitle)
        val btnSubscribe = view.findViewById<MaterialButton>(R.id.sheet_btn_subscribe)
        val btnRestore = view.findViewById<TextView>(R.id.sheet_btn_restore)

        val user = AuthManager.currentUser(this)
        val acctLine = when {
            user == null -> "Local session"
            user.isAnonymous -> "Guest session"
            !user.email.isNullOrBlank() -> user.email!!
            else -> "Signed in"
        }

        when {
            subscriptionManager.isSubscribed() -> {
                title.text = getString(R.string.account_pro_active)
                subtitle.text = "$acctLine  •  All features unlocked for the year."
                btnSubscribe.visibility = View.GONE
            }
            subscriptionManager.isTrialActive() -> {
                val days = subscriptionManager.remainingTrialDays()
                title.text = getString(R.string.account_trial_active)
                subtitle.text = "$acctLine  •  $days day${if (days == 1) "" else "s"} remaining, then ₹20 / year."
                btnSubscribe.visibility = View.VISIBLE
            }
            else -> {
                title.text = getString(R.string.account_trial_ended)
                subtitle.text = "$acctLine  •  Continue with ₹20 / year for all features."
                btnSubscribe.visibility = View.VISIBLE
            }
        }

        btnSubscribe.setOnClickListener {
            sheet.dismiss()
            launchSubscribe()
        }
        btnRestore.setOnClickListener {
            sheet.dismiss()
            restorePurchases()
        }
        sheet.show()
    }

    fun restorePurchases() {
        toast("Checking purchases…")
        subscriptionManager.connectBilling()
        uiScope.launch {
            val eval = withContext(Dispatchers.IO) {
                EntitlementRepository.evaluateLocal(this@MainActivity)
            }
            refreshActiveTab()
            ModeGuardWidgetProvider.refreshAll(this@MainActivity)
            toast(
                when {
                    eval.hasAccess && eval.effectiveStatus.wireValue == "active" -> "Pro plan restored"
                    eval.hasAccess -> "Trial active"
                    else -> "No active purchase found"
                }
            )
        }
    }

    fun requireProAccess(featureName: String): Boolean {
        if (subscriptionManager.hasAccess()) return true
        MaterialAlertDialogBuilder(this)
            .setTitle("Free Trial Ended")
            .setMessage("Continue for ₹20 / year to keep using $featureName.")
            .setPositiveButton("Continue") { _, _ -> launchSubscribe() }
            .setNegativeButton("Not now", null)
            .show()
        return false
    }

    fun launchSubscribe() {
        if (!subscriptionManager.launchSubscribeFlow(this)) {
            toast("Billing is unavailable on this build.")
        }
    }

    fun planStatusLabel(): String = when {
        subscriptionManager.isSubscribed() -> getString(R.string.account_pro_active)
        subscriptionManager.isTrialActive() ->
            "3-Day Free Trial (${subscriptionManager.remainingTrialDays()}d left)"
        else -> getString(R.string.account_trial_ended)
    }

    fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        fun normalizeThemeKey(raw: String): String = when (raw.lowercase()) {
            "light" -> "light"
            "system" -> "system"
            else -> "dark" // legacy "oled_dark" maps cleanly to dark
        }

        fun applySavedThemeMode(context: Context) {
            val nightMode = when (normalizeThemeKey(AppPrefs.getThemeMode(context))) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            }
            if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
                AppCompatDelegate.setDefaultNightMode(nightMode)
            }
        }
    }
}
