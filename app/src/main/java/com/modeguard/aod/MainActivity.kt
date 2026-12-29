package com.modeguard.aod

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var subscriptionManager: SubscriptionManager

    // Header & plan
    private lateinit var headerPlanBadge: TextView
    private lateinit var planTitleText: TextView
    private lateinit var planSubtitleText: TextView
    private lateinit var btnSubscribe: MaterialButton

    // Hero mode
    private lateinit var heroModeDot: ImageView
    private lateinit var heroModeIcon: ImageView
    private lateinit var heroModeTitle: TextView
    private lateinit var heroModeSubtitle: TextView
    private lateinit var btnModeRing: LinearLayout
    private lateinit var btnModeVibrate: LinearLayout
    private lateinit var btnModeSilent: LinearLayout
    private lateinit var btnModeDnd: LinearLayout
    private lateinit var iconModeRing: ImageView
    private lateinit var iconModeVibrate: ImageView
    private lateinit var iconModeSilent: ImageView
    private lateinit var iconModeDnd: ImageView
    private lateinit var labelModeRing: TextView
    private lateinit var labelModeVibrate: TextView
    private lateinit var labelModeSilent: TextView
    private lateinit var labelModeDnd: TextView

    // AOD Monitor
    private lateinit var switchAodEnabled: MaterialSwitch
    private lateinit var serviceStatusText: TextView

    // VIP & Total Silent DND
    private lateinit var switchTotalSilentDnd: MaterialSwitch
    private lateinit var switchVipBypassDnd: MaterialSwitch
    private lateinit var vipTotalSilentDesc: TextView
    private lateinit var switchVipEnabled: MaterialSwitch
    private lateinit var switchRepeatCaller: MaterialSwitch
    private lateinit var vipListHeader: TextView
    private lateinit var vipContactsContainer: LinearLayout
    private lateinit var vipEmptyText: TextView

    // Permission badges
    private lateinit var badgePermOverlay: TextView
    private lateinit var badgePermDnd: TextView
    private lateinit var badgePermNotifications: TextView
    private lateinit var badgePermPhone: TextView
    private lateinit var badgePermBattery: TextView

    private var suppressSwitchCallbacks = false
    private var receiverRegistered = false

    private val modeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshModeUi()
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refreshPermissionBadges()
            if (granted) {
                startMonitorService()
            } else {
                toast("Notifications permission is needed for the background monitor.")
            }
        }

    private val phonePermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            refreshPermissionBadges()
            val allGranted = results.values.all { it }
            if (allGranted) {
                toast("VIP call detection permissions enabled!")
            } else {
                toast("Grant Phone & Call Log permissions to identify VIP callers.")
            }
        }

    private val pickContactLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = result.data?.data ?: return@registerForActivityResult
            handlePickedContact(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()

        subscriptionManager = SubscriptionManager(this) {
            runOnUiThread {
                refreshPlanUi()
                ModeGuardWidgetProvider.refreshAll(this)
            }
        }
        subscriptionManager.connectBilling()

        setupListeners()
        refreshAllUi()
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            ContextCompat.registerReceiver(
                this,
                modeChangeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        }
        refreshAllUi()
        ModeGuardWidgetProvider.refreshAll(this)
    }

    override fun onPause() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(modeChangeReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        subscriptionManager.destroy()
        super.onDestroy()
    }

    private fun bindViews() {
        headerPlanBadge = findViewById(R.id.header_plan_badge)
        planTitleText = findViewById(R.id.plan_title_text)
        planSubtitleText = findViewById(R.id.plan_subtitle_text)
        btnSubscribe = findViewById(R.id.btn_subscribe)

        heroModeDot = findViewById(R.id.hero_mode_dot)
        heroModeIcon = findViewById(R.id.hero_mode_icon)
        heroModeTitle = findViewById(R.id.hero_mode_title)
        heroModeSubtitle = findViewById(R.id.hero_mode_subtitle)
        btnModeRing = findViewById(R.id.btn_mode_ring)
        btnModeVibrate = findViewById(R.id.btn_mode_vibrate)
        btnModeSilent = findViewById(R.id.btn_mode_silent)
        btnModeDnd = findViewById(R.id.btn_mode_dnd)
        iconModeRing = findViewById(R.id.icon_mode_ring)
        iconModeVibrate = findViewById(R.id.icon_mode_vibrate)
        iconModeSilent = findViewById(R.id.icon_mode_silent)
        iconModeDnd = findViewById(R.id.icon_mode_dnd)
        labelModeRing = findViewById(R.id.label_mode_ring)
        labelModeVibrate = findViewById(R.id.label_mode_vibrate)
        labelModeSilent = findViewById(R.id.label_mode_silent)
        labelModeDnd = findViewById(R.id.label_mode_dnd)

        switchAodEnabled = findViewById(R.id.switch_aod_enabled)
        serviceStatusText = findViewById(R.id.service_status_text)

        switchTotalSilentDnd = findViewById(R.id.switch_total_silent_dnd)
        switchVipBypassDnd = findViewById(R.id.switch_vip_bypass_dnd)
        vipTotalSilentDesc = findViewById(R.id.vip_total_silent_desc)
        switchVipEnabled = findViewById(R.id.switch_vip_enabled)
        switchRepeatCaller = findViewById(R.id.switch_repeat_caller)
        vipListHeader = findViewById(R.id.vip_list_header)
        vipContactsContainer = findViewById(R.id.vip_contacts_container)
        vipEmptyText = findViewById(R.id.vip_empty_text)

        badgePermOverlay = findViewById(R.id.badge_perm_overlay)
        badgePermDnd = findViewById(R.id.badge_perm_dnd)
        badgePermNotifications = findViewById(R.id.badge_perm_notifications)
        badgePermPhone = findViewById(R.id.badge_perm_phone)
        badgePermBattery = findViewById(R.id.badge_perm_battery)
    }

    private fun setupListeners() {
        // Quick mode selector buttons
        btnModeRing.setOnClickListener { applyModeFromUi(GuardMode.RING) }
        btnModeVibrate.setOnClickListener { applyModeFromUi(GuardMode.VIBRATE) }
        btnModeSilent.setOnClickListener { applyModeFromUi(GuardMode.SILENT) }
        btnModeDnd.setOnClickListener {
            if (!requireProAccess("Total Silent DND")) return@setOnClickListener
            applyModeFromUi(GuardMode.TOTAL_DND)
        }

        // Subscription
        btnSubscribe.setOnClickListener {
            val launched = subscriptionManager.launchSubscribeFlow(this)
            if (!launched) {
                toast("Play Billing requires Play Console setup for '${SubscriptionManager.PRODUCT_ID_YEARLY}'.")
            }
        }

        // AOD Monitor controls
        switchAodEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            ModeGuardPrefs.setAodEnabled(this, isChecked)
            refreshServiceStatusUi()
        }

        findViewById<MaterialButton>(R.id.btn_start_service).setOnClickListener {
            ensurePermissionAndStart()
        }
        findViewById<MaterialButton>(R.id.btn_stop_service).setOnClickListener {
            stopService(Intent(this, ScreenMonitorService::class.java))
            ModeGuardPrefs.setMonitorRunning(this, false)
            refreshServiceStatusUi()
            toast("Screen-off monitor stopped")
        }
        findViewById<MaterialButton>(R.id.btn_preview_aod).setOnClickListener {
            startActivity(Intent(this, AodModeOverlayActivity::class.java))
        }

        // Total Silent DND & VIP toggles
        switchTotalSilentDnd.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            if (isChecked && !requireProAccess("Total Silent DND")) {
                suppressSwitchCallbacks = true
                switchTotalSilentDnd.isChecked = false
                suppressSwitchCallbacks = false
                return@setOnCheckedChangeListener
            }
            val target = if (isChecked) GuardMode.TOTAL_DND else GuardMode.RING
            val ok = applyModeFromUi(target)
            if (!ok && isChecked) {
                suppressSwitchCallbacks = true
                switchTotalSilentDnd.isChecked = false
                suppressSwitchCallbacks = false
            }
        }

        switchVipBypassDnd.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            ModeGuardPrefs.setVipBypassTotalSilent(this, isChecked)
            refreshVipControlsUi()
            ModeGuardWidgetProvider.refreshAll(this)
        }

        switchVipEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            if (isChecked && !requireProAccess("VIP Call Alerts")) {
                suppressSwitchCallbacks = true
                switchVipEnabled.isChecked = false
                suppressSwitchCallbacks = false
                return@setOnCheckedChangeListener
            }
            ModeGuardPrefs.setVipEnabled(this, isChecked)
            if (isChecked && !hasPhonePermissions()) {
                requestPhonePermissions()
            }
            ModeGuardWidgetProvider.refreshAll(this)
        }

        switchRepeatCaller.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            if (isChecked && !requireProAccess("Repeat Caller Breakthrough")) {
                suppressSwitchCallbacks = true
                switchRepeatCaller.isChecked = false
                suppressSwitchCallbacks = false
                return@setOnCheckedChangeListener
            }
            ModeGuardPrefs.setRepeatCallerEnabled(this, isChecked)
            if (isChecked && !hasPhonePermissions()) {
                requestPhonePermissions()
            }
        }

        // VIP Contact Actions
        findViewById<MaterialButton>(R.id.btn_pick_vip).setOnClickListener {
            if (!requireProAccess("VIP Contacts")) return@setOnClickListener
            val pickIntent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
            try {
                pickContactLauncher.launch(pickIntent)
            } catch (_: Exception) {
                showAddVipDialog()
            }
        }
        findViewById<MaterialButton>(R.id.btn_add_vip_manual).setOnClickListener {
            if (!requireProAccess("VIP Contacts")) return@setOnClickListener
            showAddVipDialog()
        }
        findViewById<MaterialButton>(R.id.btn_test_vip_alarm).setOnClickListener {
            VipAlertPlayer.startAlert(this, "Test VIP", isTest = true, maxDurationMs = 5_000L)
            toast("Playing your original phone ringtone (5s test)")
        }

        // Widget pin
        findViewById<MaterialButton>(R.id.btn_pin_widget).setOnClickListener {
            pinHomeScreenWidget()
        }

        // Permission rows
        findViewById<View>(R.id.row_perm_overlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else {
                toast("Display over other apps is already enabled")
            }
        }
        findViewById<View>(R.id.row_perm_dnd).setOnClickListener {
            if (!DndController.hasDndAccess(this)) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } else {
                toast("Do Not Disturb access is already enabled")
            }
        }
        findViewById<View>(R.id.row_perm_notifications).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                toast("Notifications permission is already enabled")
            }
        }
        findViewById<View>(R.id.row_perm_phone).setOnClickListener {
            if (!hasPhonePermissions()) {
                requestPhonePermissions()
            } else {
                toast("Phone & Call Log permissions are already enabled")
            }
        }
        findViewById<View>(R.id.row_perm_battery).setOnClickListener {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            } else {
                toast("Unrestricted battery is already enabled")
            }
        }
    }

    private fun refreshAllUi() {
        refreshPlanUi()
        refreshModeUi()
        refreshServiceStatusUi()
        refreshVipControlsUi()
        refreshVipListUi()
        refreshPermissionBadges()
    }

    private fun refreshPlanUi() {
        val isSubscribed = subscriptionManager.isSubscribed()
        val isTrial = subscriptionManager.isTrialActive()
        val daysLeft = subscriptionManager.remainingTrialDays()

        when {
            isSubscribed -> {
                headerPlanBadge.text = "PRO"
                headerPlanBadge.setTextColor(ContextCompat.getColor(this, R.color.mode_ring))
                planTitleText.text = "ModeGuard Pro Active"
                planSubtitleText.text = "Thank you! All premium features are unlocked for the year."
                btnSubscribe.visibility = View.GONE
            }
            isTrial -> {
                headerPlanBadge.text = "${daysLeft}D TRIAL"
                headerPlanBadge.setTextColor(ContextCompat.getColor(this, R.color.pro_gold))
                planTitleText.text = "3-Day Free Trial • $daysLeft day${if (daysLeft == 1) "" else "s"} left"
                planSubtitleText.text = "Enjoy 10s AOD, VIP Call Breakthrough, Total Silent DND & Widget. Then ₹20/year."
                btnSubscribe.visibility = View.VISIBLE
                btnSubscribe.text = "Subscribe for ₹20 / year"
            }
            else -> {
                headerPlanBadge.text = "EXPIRED"
                headerPlanBadge.setTextColor(ContextCompat.getColor(this, R.color.mode_silent))
                planTitleText.text = "Free Trial Ended"
                planSubtitleText.text = "Subscribe for ₹20/year to unlock AOD, VIP Call Alerts & Total Silent DND."
                btnSubscribe.visibility = View.VISIBLE
                btnSubscribe.text = "Unlock Pro • ₹20 / year"
            }
        }
    }

    private fun refreshModeUi() {
        val mode = DndController.getCurrentMode(this)
        val vipBypass = ModeGuardPrefs.isVipBypassTotalSilent(this)

        val (title, subtitle, iconRes, colorRes) = when (mode) {
            GuardMode.RING -> Quad("RING", "Normal sound & vibration active", R.drawable.ic_ring, R.color.mode_ring)
            GuardMode.VIBRATE -> Quad("VIBRATE", "Calls & alerts vibrate only", R.drawable.ic_vibrate, R.color.mode_vibrate)
            GuardMode.SILENT -> Quad("SILENT", "Ringer muted (VIP override ready)", R.drawable.ic_silent, R.color.mode_silent)
            GuardMode.TOTAL_DND -> Quad(
                "TOTAL DND",
                if (vipBypass) "All silenced • VIP calls allowed" else "Total silence — even VIP calls muted",
                R.drawable.ic_dnd,
                R.color.mode_dnd
            )
        }

        val accent = ContextCompat.getColor(this, colorRes)
        heroModeDot.imageTintList = ColorStateList.valueOf(accent)
        heroModeIcon.setImageResource(iconRes)
        heroModeIcon.imageTintList = ColorStateList.valueOf(accent)
        heroModeTitle.text = title
        heroModeTitle.setTextColor(accent)
        heroModeSubtitle.text = subtitle

        styleModeChip(btnModeRing, iconModeRing, labelModeRing, mode == GuardMode.RING, R.color.mode_ring)
        styleModeChip(btnModeVibrate, iconModeVibrate, labelModeVibrate, mode == GuardMode.VIBRATE, R.color.mode_vibrate)
        styleModeChip(btnModeSilent, iconModeSilent, labelModeSilent, mode == GuardMode.SILENT, R.color.mode_silent)
        styleModeChip(btnModeDnd, iconModeDnd, labelModeDnd, mode == GuardMode.TOTAL_DND, R.color.mode_dnd)

        suppressSwitchCallbacks = true
        switchTotalSilentDnd.isChecked = (mode == GuardMode.TOTAL_DND)
        suppressSwitchCallbacks = false
    }

    private fun styleModeChip(
        container: LinearLayout,
        icon: ImageView,
        label: TextView,
        active: Boolean,
        activeColorRes: Int
    ) {
        container.setBackgroundResource(
            if (active) R.drawable.bg_widget_btn_active else R.drawable.bg_mode_chip
        )
        val color = ContextCompat.getColor(this, if (active) activeColorRes else R.color.text_secondary)
        icon.imageTintList = ColorStateList.valueOf(color)
        label.setTextColor(color)
    }

    private fun refreshServiceStatusUi() {
        suppressSwitchCallbacks = true
        switchAodEnabled.isChecked = ModeGuardPrefs.isAodEnabled(this)
        suppressSwitchCallbacks = false

        val running = ModeGuardPrefs.isMonitorRunning(this)
        val aodOn = ModeGuardPrefs.isAodEnabled(this)
        serviceStatusText.text = when {
            running && aodOn -> "Active • Shows 10s AMOLED overlay when screen turns off"
            running && !aodOn -> "Running • AOD overlay paused (keeping widget synced)"
            else -> "Monitor idle — tap Start Monitor to watch screen-off events"
        }
        serviceStatusText.setTextColor(
            ContextCompat.getColor(this, if (running) R.color.mode_ring else R.color.text_secondary)
        )
    }

    private fun refreshVipControlsUi() {
        val bypass = ModeGuardPrefs.isVipBypassTotalSilent(this)
        suppressSwitchCallbacks = true
        switchVipBypassDnd.isChecked = bypass
        switchVipEnabled.isChecked = ModeGuardPrefs.isVipEnabled(this)
        switchRepeatCaller.isChecked = ModeGuardPrefs.isRepeatCallerEnabled(this)
        suppressSwitchCallbacks = false

        vipTotalSilentDesc.text = if (bypass) {
            "ON: VIP calls break through Total Silent DND with alarm sound"
        } else {
            "OFF: Even VIP calls stay completely silent in Total Silent DND"
        }
        vipTotalSilentDesc.setTextColor(
            ContextCompat.getColor(this, if (bypass) R.color.mode_ring else R.color.text_secondary)
        )
    }

    private fun refreshVipListUi() {
        val contacts = ModeGuardPrefs.getVipContacts(this)
        vipListHeader.text = "VIP CONTACTS (${contacts.size})"
        vipContactsContainer.removeAllViews()

        if (contacts.isEmpty()) {
            vipEmptyText.visibility = View.VISIBLE
            return
        }
        vipEmptyText.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        for (contact in contacts) {
            val row = inflater.inflate(R.layout.item_vip_contact, vipContactsContainer, false)
            val avatar = row.findViewById<TextView>(R.id.vip_avatar)
            val nameView = row.findViewById<TextView>(R.id.vip_name)
            val phoneView = row.findViewById<TextView>(R.id.vip_phone)
            val deleteBtn = row.findViewById<ImageButton>(R.id.vip_delete_btn)

            avatar.text = contact.name.firstOrNull()?.uppercaseChar()?.toString() ?: "V"
            nameView.text = contact.name
            phoneView.text = contact.phone
            deleteBtn.setOnClickListener {
                ModeGuardPrefs.removeVipContact(this, contact.phone)
                refreshVipListUi()
                toast("Removed ${contact.name}")
            }
            vipContactsContainer.addView(row)
        }
    }

    private fun refreshPermissionBadges() {
        setPermBadge(badgePermOverlay, Settings.canDrawOverlays(this))
        setPermBadge(badgePermDnd, DndController.hasDndAccess(this))

        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        setPermBadge(badgePermNotifications, notifGranted)
        setPermBadge(badgePermPhone, hasPhonePermissions())
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        setPermBadge(badgePermBattery, pm.isIgnoringBatteryOptimizations(packageName))
    }

    private fun setPermBadge(badge: TextView, granted: Boolean) {
        badge.text = if (granted) "ALLOWED" else "GRANT"
        badge.setTextColor(
            ContextCompat.getColor(this, if (granted) R.color.mode_ring else R.color.mode_vibrate)
        )
    }

    private fun applyModeFromUi(mode: GuardMode): Boolean {
        val ok = DndController.setMode(this, mode)
        if (!ok) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Do Not Disturb Access Needed")
                .setMessage("To switch into Silent or Total Silent DND mode, please allow Do Not Disturb access for ModeGuard AOD.")
                .setPositiveButton("Open Settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return false
        }
        refreshModeUi()
        btnModeRing.postDelayed({ refreshModeUi() }, 200L)
        btnModeRing.postDelayed({ refreshModeUi() }, 500L)
        return true
    }

    private fun ensurePermissionAndStart() {
        if (!requireProAccess("Screen-Off AOD Monitor")) return

        if (!Settings.canDrawOverlays(this)) {
            toast("Allow 'Display over other apps' so AOD works outside the app.")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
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
        ModeGuardPrefs.setMonitorRunning(this, true)
        refreshServiceStatusUi()
        toast("ModeGuard AOD monitor started")
    }

    private fun requireProAccess(featureName: String): Boolean {
        if (subscriptionManager.hasAccess()) return true
        MaterialAlertDialogBuilder(this)
            .setTitle("Trial Expired")
            .setMessage("Your 3-day free trial has ended. Subscribe for ₹20/year to continue using $featureName and all ModeGuard AOD features.")
            .setPositiveButton("Subscribe (₹20/yr)") { _, _ ->
                if (!subscriptionManager.launchSubscribeFlow(this)) {
                    toast("Play Billing requires Play Console setup for '${SubscriptionManager.PRODUCT_ID_YEARLY}'.")
                }
            }
            .setNegativeButton("Later", null)
            .show()
        return false
    }

    private fun hasPhonePermissions(): Boolean {
        val phone = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val callLog = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        return phone && callLog
    }

    private fun requestPhonePermissions() {
        phonePermissionsLauncher.launch(
            arrayOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG
            )
        )
    }

    private fun handlePickedContact(uri: Uri) {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        try {
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0) ?: "VIP Contact"
                    val number = cursor.getString(1) ?: ""
                    if (ModeGuardPrefs.addVipContact(this, name, number)) {
                        refreshVipListUi()
                        toast("Added $name to VIPs")
                        if (!hasPhonePermissions()) requestPhonePermissions()
                    } else {
                        toast("Contact already added or invalid number")
                    }
                }
            }
        } catch (_: Exception) {
            showAddVipDialog()
        }
    }

    private fun showAddVipDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 28, 56, 8)
        }
        val nameInput = EditText(this).apply {
            hint = "Name (e.g., Mom, Dad, Boss)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val phoneInput = EditText(this).apply {
            hint = "Phone number"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        container.addView(nameInput)
        container.addView(phoneInput)

        MaterialAlertDialogBuilder(this)
            .setTitle("Add VIP Contact")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val name = nameInput.text.toString().trim()
                val phone = phoneInput.text.toString().trim()
                if (ModeGuardPrefs.addVipContact(this, name, phone)) {
                    refreshVipListUi()
                    toast("Added VIP contact")
                    if (!hasPhonePermissions()) requestPhonePermissions()
                } else {
                    toast("Enter a valid phone number (not already saved)")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pinHomeScreenWidget() {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, ModeGuardWidgetProvider::class.java)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            val accepted = appWidgetManager.requestPinAppWidget(provider, null, null)
            if (accepted) {
                toast("Follow the prompt to place ModeGuard AOD widget")
                return
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Add Home Screen Widget")
            .setMessage("Long-press any empty space on your home screen → Widgets → ModeGuard AOD, and drag it onto your screen.")
            .setPositiveButton("Got it", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
