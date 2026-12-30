package com.modeguard.aod.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.modeguard.aod.R
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService
import com.modeguard.aod.widget.ModeGuardWidgetProvider

class HomeFragment : Fragment(), RefreshableTab {

    private lateinit var planBadge: TextView
    private lateinit var permWarning: View
    private lateinit var permWarningText: TextView

    private lateinit var heroDot: ImageView
    private lateinit var heroIcon: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView

    private lateinit var btnRing: LinearLayout
    private lateinit var btnVibrate: LinearLayout
    private lateinit var btnSilent: LinearLayout
    private lateinit var btnDnd: LinearLayout
    private lateinit var iconRing: ImageView
    private lateinit var iconVibrate: ImageView
    private lateinit var iconSilent: ImageView
    private lateinit var iconDnd: ImageView
    private lateinit var labelRing: TextView
    private lateinit var labelVibrate: TextView
    private lateinit var labelSilent: TextView
    private lateinit var labelDnd: TextView

    private lateinit var switchMasterMonitor: MaterialSwitch
    private lateinit var monitorStatus: TextView
    private lateinit var vipSummaryText: TextView

    private var suppressSwitch = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = requireActivity() as MainActivity

        planBadge = view.findViewById(R.id.home_plan_badge)
        permWarning = view.findViewById(R.id.home_perm_warning)
        permWarningText = view.findViewById(R.id.home_perm_warning_text)

        heroDot = view.findViewById(R.id.hero_mode_dot)
        heroIcon = view.findViewById(R.id.hero_mode_icon)
        heroTitle = view.findViewById(R.id.hero_mode_title)
        heroSubtitle = view.findViewById(R.id.hero_mode_subtitle)

        btnRing = view.findViewById(R.id.btn_mode_ring)
        btnVibrate = view.findViewById(R.id.btn_mode_vibrate)
        btnSilent = view.findViewById(R.id.btn_mode_silent)
        btnDnd = view.findViewById(R.id.btn_mode_dnd)
        iconRing = view.findViewById(R.id.icon_mode_ring)
        iconVibrate = view.findViewById(R.id.icon_mode_vibrate)
        iconSilent = view.findViewById(R.id.icon_mode_silent)
        iconDnd = view.findViewById(R.id.icon_mode_dnd)
        labelRing = view.findViewById(R.id.label_mode_ring)
        labelVibrate = view.findViewById(R.id.label_mode_vibrate)
        labelSilent = view.findViewById(R.id.label_mode_silent)
        labelDnd = view.findViewById(R.id.label_mode_dnd)

        switchMasterMonitor = view.findViewById(R.id.switch_master_monitor)
        monitorStatus = view.findViewById(R.id.home_monitor_status)
        vipSummaryText = view.findViewById(R.id.home_vip_summary_text)

        btnRing.setOnClickListener { host.applyMode(GuardMode.RING) }
        btnVibrate.setOnClickListener { host.applyMode(GuardMode.VIBRATE) }
        btnSilent.setOnClickListener { host.applyMode(GuardMode.SILENT) }
        btnDnd.setOnClickListener {
            if (host.requireProAccess("Total Silent DND")) host.applyMode(GuardMode.TOTAL_DND)
        }

        permWarning.setOnClickListener { host.switchToTab(R.id.nav_setup) }
        view.findViewById<View>(R.id.home_vip_summary_card).setOnClickListener {
            host.switchToTab(R.id.nav_vip)
        }

        switchMasterMonitor.setOnCheckedChangeListener { _, checked ->
            if (suppressSwitch) return@setOnCheckedChangeListener
            val ok = host.setMonitorEnabled(checked)
            if (!ok) {
                suppressSwitch = true
                switchMasterMonitor.isChecked = false
                suppressSwitch = false
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_preview_aod).setOnClickListener {
            startActivity(Intent(requireContext(), AodModeOverlayActivity::class.java))
        }
        view.findViewById<MaterialButton>(R.id.btn_pin_widget).setOnClickListener {
            pinWidget(host)
        }

        refreshUi()
    }

    override fun refreshUi() {
        val ctx = context ?: return
        val host = activity as? MainActivity ?: return

        // Plan badge
        when {
            host.subscriptionManager.isSubscribed() -> {
                planBadge.text = "PRO"
                planBadge.setTextColor(ContextCompat.getColor(ctx, R.color.mode_ring))
            }
            host.subscriptionManager.isTrialActive() -> {
                planBadge.text = "${host.subscriptionManager.remainingTrialDays()}D TRIAL"
                planBadge.setTextColor(ContextCompat.getColor(ctx, R.color.pro_gold))
            }
            else -> {
                planBadge.text = "EXPIRED"
                planBadge.setTextColor(ContextCompat.getColor(ctx, R.color.mode_silent))
            }
        }

        // Actionable warning banner (only visible when something is missing)
        val perms = PermissionHelper.checkAll(ctx)
        if (perms.missingCount > 0) {
            permWarning.visibility = View.VISIBLE
            permWarningText.text = "${perms.missingCount} permission${if (perms.missingCount == 1) "" else "s"} missing for full reliability"
        } else {
            permWarning.visibility = View.GONE
        }

        // Hero mode card
        val mode = DndController.getCurrentMode(ctx)
        val vipBypass = AppPrefs.isVipBypassTotalSilent(ctx)
        val (title, subtitle, iconRes, colorRes) = when (mode) {
            GuardMode.RING -> Quad("RING", "Normal sound & vibration", R.drawable.ic_ring, R.color.mode_ring)
            GuardMode.VIBRATE -> Quad("VIBRATE", "Vibrate only", R.drawable.ic_vibrate, R.color.mode_vibrate)
            GuardMode.SILENT -> Quad("SILENT", "Muted • VIP ringtone ready", R.drawable.ic_silent, R.color.mode_silent)
            GuardMode.TOTAL_DND -> Quad(
                "TOTAL DND",
                if (vipBypass) "All silenced • VIP allowed" else "Total silence — even VIP muted",
                R.drawable.ic_dnd,
                R.color.mode_dnd
            )
        }
        val accent = ContextCompat.getColor(ctx, colorRes)
        heroDot.imageTintList = ColorStateList.valueOf(accent)
        heroIcon.setImageResource(iconRes)
        heroIcon.imageTintList = ColorStateList.valueOf(accent)
        heroTitle.text = title
        heroTitle.setTextColor(accent)
        heroSubtitle.text = subtitle

        styleChip(btnRing, iconRing, labelRing, mode == GuardMode.RING, R.color.mode_ring)
        styleChip(btnVibrate, iconVibrate, labelVibrate, mode == GuardMode.VIBRATE, R.color.mode_vibrate)
        styleChip(btnSilent, iconSilent, labelSilent, mode == GuardMode.SILENT, R.color.mode_silent)
        styleChip(btnDnd, iconDnd, labelDnd, mode == GuardMode.TOTAL_DND, R.color.mode_dnd)

        // Master monitor switch synced with live service state
        val desired = AppPrefs.isMonitorDesired(ctx)
        val running = ScreenMonitorService.isRunning
        suppressSwitch = true
        switchMasterMonitor.isChecked = desired && running
        suppressSwitch = false

        monitorStatus.text = when {
            running && desired -> "Active • triggers on every screen-off"
            desired && !running -> "Paused — toggle off & on to restart"
            else -> "Inactive — toggle on to enable"
        }
        monitorStatus.setTextColor(
            ContextCompat.getColor(ctx, if (running && desired) R.color.mode_ring else R.color.text_secondary)
        )

        // VIP summary
        val vipCount = AppPrefs.getVipContacts(ctx).size
        val dndRule = if (vipBypass) "VIP allowed in Total DND" else "Total DND mutes VIP"
        vipSummaryText.text = "$vipCount VIP contact${if (vipCount == 1) "" else "s"} • $dndRule"
    }

    private fun styleChip(
        box: LinearLayout, icon: ImageView, label: TextView, active: Boolean, colorRes: Int
    ) {
        val ctx = requireContext()
        box.setBackgroundResource(if (active) R.drawable.bg_widget_btn_active else R.drawable.bg_mode_chip)
        val color = ContextCompat.getColor(ctx, if (active) colorRes else R.color.text_secondary)
        icon.imageTintList = ColorStateList.valueOf(color)
        label.setTextColor(color)
    }

    private fun pinWidget(host: MainActivity) {
        val mgr = AppWidgetManager.getInstance(host)
        val provider = ComponentName(host, ModeGuardWidgetProvider::class.java)
        if (mgr.isRequestPinAppWidgetSupported && mgr.requestPinAppWidget(provider, null, null)) {
            host.toast("Confirm prompt to place ModeGuard widget")
            return
        }
        MaterialAlertDialogBuilder(host)
            .setTitle("Add Home Widget")
            .setMessage("Long-press your home screen → Widgets → ModeGuard AOD.")
            .setPositiveButton("Got it", null)
            .show()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
