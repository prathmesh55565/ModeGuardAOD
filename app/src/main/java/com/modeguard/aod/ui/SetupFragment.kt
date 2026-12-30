package com.modeguard.aod.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.modeguard.aod.R
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService

class SetupFragment : Fragment(), RefreshableTab {

    private lateinit var planTitle: TextView
    private lateinit var planSubtitle: TextView
    private lateinit var btnSubscribe: MaterialButton
    private lateinit var switchPocketMode: MaterialSwitch
    private lateinit var oemTip: TextView
    private lateinit var badgeOverlay: TextView
    private lateinit var badgeNotif: TextView
    private lateinit var badgeDnd: TextView
    private lateinit var badgePhone: TextView
    private lateinit var badgeBattery: TextView
    private lateinit var diagText: TextView

    private var suppress = false

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshUi() }

    private val phoneLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshUi() }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_setup, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = requireActivity() as MainActivity

        planTitle = view.findViewById(R.id.setup_plan_title)
        planSubtitle = view.findViewById(R.id.setup_plan_subtitle)
        btnSubscribe = view.findViewById(R.id.btn_subscribe)
        switchPocketMode = view.findViewById(R.id.switch_pocket_mode)
        oemTip = view.findViewById(R.id.setup_oem_tip)
        badgeOverlay = view.findViewById(R.id.badge_perm_overlay)
        badgeNotif = view.findViewById(R.id.badge_perm_notifications)
        badgeDnd = view.findViewById(R.id.badge_perm_dnd)
        badgePhone = view.findViewById(R.id.badge_perm_phone)
        badgeBattery = view.findViewById(R.id.badge_perm_battery)
        diagText = view.findViewById(R.id.setup_diag_text)

        oemTip.text = PermissionHelper.oemBatteryTip()

        btnSubscribe.setOnClickListener { host.launchSubscribe() }

        switchPocketMode.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            AppPrefs.setPocketModeEnabled(host, checked)
            host.toast(if (checked) "Pocket mode enabled" else "Pocket mode disabled")
        }

        view.findViewById<MaterialButton>(R.id.btn_open_app_info).setOnClickListener {
            startActivity(PermissionHelper.appDetailsIntent(host))
        }

        view.findViewById<View>(R.id.row_perm_overlay).setOnClickListener {
            if (!PermissionHelper.hasOverlay(host)) {
                startActivity(PermissionHelper.overlaySettingsIntent(host))
            } else {
                host.toast("Already allowed")
            }
        }
        view.findViewById<View>(R.id.row_perm_notifications).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.hasNotifications(host)
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                host.toast("Already allowed")
            }
        }
        view.findViewById<View>(R.id.row_perm_dnd).setOnClickListener {
            if (!PermissionHelper.hasDnd(host)) {
                startActivity(PermissionHelper.dndSettingsIntent())
            } else {
                host.toast("Already allowed")
            }
        }
        view.findViewById<View>(R.id.row_perm_phone).setOnClickListener {
            if (!PermissionHelper.hasPhone(host)) {
                phoneLauncher.launch(
                    arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)
                )
            } else {
                host.toast("Already allowed")
            }
        }
        view.findViewById<View>(R.id.row_perm_battery).setOnClickListener {
            if (!PermissionHelper.hasUnrestrictedBattery(host)) {
                try {
                    startActivity(PermissionHelper.batterySettingsIntent(host))
                } catch (_: Exception) {
                    startActivity(PermissionHelper.fallbackBatteryListIntent())
                }
            } else {
                host.toast("Already unrestricted")
            }
        }

        refreshUi()
    }

    override fun refreshUi() {
        val ctx = context ?: return
        val host = activity as? MainActivity ?: return

        // Plan
        when {
            host.subscriptionManager.isSubscribed() -> {
                planTitle.text = "ModeGuard Pro Active"
                planSubtitle.text = "All features unlocked for the year."
                btnSubscribe.visibility = View.GONE
            }
            host.subscriptionManager.isTrialActive() -> {
                val days = host.subscriptionManager.remainingTrialDays()
                planTitle.text = "3-Day Free Trial • ${days}d left"
                planSubtitle.text = "Full access during trial, then ₹20/year."
                btnSubscribe.visibility = View.VISIBLE
            }
            else -> {
                planTitle.text = "Trial Expired"
                planSubtitle.text = "Subscribe for ₹20/year to unlock AOD & VIP alerts."
                btnSubscribe.visibility = View.VISIBLE
            }
        }

        // Pocket mode
        suppress = true
        switchPocketMode.isChecked = AppPrefs.isPocketModeEnabled(ctx)
        suppress = false

        // Permissions
        val status = PermissionHelper.checkAll(ctx)
        setBadge(badgeOverlay, status.overlay)
        setBadge(badgeNotif, status.notifications)
        setBadge(badgeDnd, status.dnd)
        setBadge(badgePhone, status.phone)
        setBadge(badgeBattery, status.unrestrictedBattery)

        // Diagnostics
        val lastMs = AppPrefs.getLastTriggerTimeMs(ctx)
        val lastTime = if (lastMs > 0L) {
            DateUtils.getRelativeTimeSpanString(lastMs).toString()
        } else {
            "—"
        }
        val pkgInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val versionName = pkgInfo.versionName ?: "2.0.0"
        val serviceState = if (ScreenMonitorService.isRunning) "Running" else "Stopped"
        val desired = if (AppPrefs.isMonitorDesired(ctx)) "On" else "Off"

        diagText.text = buildString {
            appendLine("Version: v$versionName • Android ${Build.VERSION.RELEASE} (${Build.MANUFACTURER})")
            appendLine("Monitor: $serviceState (toggle: $desired)")
            append("Last AOD event: ${AppPrefs.getLastTriggerResult(ctx)} ($lastTime)")
        }
    }

    private fun setBadge(view: TextView, granted: Boolean) {
        val ctx = requireContext()
        view.text = getString(if (granted) R.string.status_allowed else R.string.status_grant)
        view.setTextColor(
            ContextCompat.getColor(ctx, if (granted) R.color.mode_ring else R.color.mode_vibrate)
        )
    }
}
