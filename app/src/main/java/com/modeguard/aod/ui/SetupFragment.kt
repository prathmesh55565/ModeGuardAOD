package com.modeguard.aod.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.modeguard.aod.R
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.EntitlementRepository
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.OEMProfileResolver
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SetupFragment : Fragment(), RefreshableTab {

    private lateinit var themeSystem: TextView
    private lateinit var themeDark: TextView
    private lateinit var themeLight: TextView

    private lateinit var previewWidgetDot: ImageView
    private lateinit var previewWidgetMode: TextView
    private lateinit var previewWidgetVip: TextView

    private lateinit var iconOverlay: ImageView
    private lateinit var iconDnd: ImageView
    private lateinit var iconNotif: ImageView
    private lateinit var iconPhone: ImageView
    private lateinit var iconBattery: ImageView

    private lateinit var planStatus: TextView
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshUi() }

    private val phoneLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshUi() }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_setup, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = requireActivity() as MainActivity

        themeSystem = view.findViewById(R.id.theme_system)
        themeDark = view.findViewById(R.id.theme_dark)
        themeLight = view.findViewById(R.id.theme_light)

        previewWidgetDot = view.findViewById(R.id.preview_widget_dot)
        previewWidgetMode = view.findViewById(R.id.preview_widget_mode)
        previewWidgetVip = view.findViewById(R.id.preview_widget_vip)

        iconOverlay = view.findViewById(R.id.icon_perm_overlay)
        iconDnd = view.findViewById(R.id.icon_perm_dnd)
        iconNotif = view.findViewById(R.id.icon_perm_notifications)
        iconPhone = view.findViewById(R.id.icon_perm_phone)
        iconBattery = view.findViewById(R.id.icon_perm_battery)

        planStatus = view.findViewById(R.id.setup_plan_status)

        themeSystem.setOnClickListener { host.applyThemeSelection("system") }
        themeDark.setOnClickListener { host.applyThemeSelection("dark") }
        themeLight.setOnClickListener { host.applyThemeSelection("light") }

        view.findViewById<View>(R.id.btn_pin_widget).setOnClickListener { pinWidget(host) }

        view.findViewById<View>(R.id.row_perm_overlay).setOnClickListener {
            if (!PermissionHelper.hasOverlay(host)) {
                startActivity(PermissionHelper.overlaySettingsIntent(host))
            } else {
                host.toast("Display Overlay is ready")
            }
        }
        view.findViewById<View>(R.id.row_perm_dnd).setOnClickListener {
            if (!PermissionHelper.hasDnd(host)) {
                startActivity(PermissionHelper.dndSettingsIntent())
            } else {
                host.toast("Do Not Disturb access is ready")
            }
        }
        view.findViewById<View>(R.id.row_perm_notifications).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.hasNotifications(host)
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                host.toast("Notifications are enabled")
            }
        }
        view.findViewById<View>(R.id.row_perm_phone).setOnClickListener {
            if (!PermissionHelper.hasPhone(host)) {
                phoneLauncher.launch(
                    arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)
                )
            } else {
                host.toast("Phone & Call Log access is ready")
            }
        }
        view.findViewById<View>(R.id.row_perm_battery).setOnClickListener {
            if (!PermissionHelper.hasUnrestrictedBattery(host)) {
                try {
                    startActivity(OEMProfileResolver.resolveBestIntent(host))
                } catch (_: Exception) {
                    startActivity(PermissionHelper.fallbackBatteryListIntent())
                }
            } else {
                host.toast("Battery is already unrestricted")
            }
        }

        view.findViewById<View>(R.id.btn_restore_purchase).setOnClickListener {
            host.restorePurchases()
        }
        view.findViewById<View>(R.id.btn_export_delete).setOnClickListener {
            showDataOptionsDialog(host)
        }
        view.findViewById<View>(R.id.btn_privacy_footer).setOnClickListener {
            MaterialAlertDialogBuilder(host)
                .setTitle("Privacy Policy")
                .setMessage("ModeGuard AOD checks caller numbers on-device only to ring through for your priority contacts and never sells or shares call data.\n\nv2.1.0 by Anti Gravity Labs")
                .setPositiveButton("Close", null)
                .show()
        }

        refreshUi()
    }

    override fun onDestroyView() {
        uiScope.cancel()
        super.onDestroyView()
    }

    override fun refreshUi() {
        val ctx = context ?: return
        val host = activity as? MainActivity ?: return

        val selectedTheme = MainActivity.normalizeThemeKey(AppPrefs.getThemeMode(ctx))
        styleThemeTab(themeSystem, selectedTheme == "system")
        styleThemeTab(themeDark, selectedTheme == "dark")
        styleThemeTab(themeLight, selectedTheme == "light")

        // Live matte 4x2 widget preview synced with AppPrefs/DndController
        val mode = DndController.getCurrentMode(ctx)
        val (modeText, colorRes) = when (mode) {
            GuardMode.RING -> "RING" to R.color.mode_ring
            GuardMode.VIBRATE -> "VIBRATE" to R.color.mode_vibrate
            GuardMode.SILENT -> "SILENT" to R.color.mode_silent
            GuardMode.TOTAL_DND -> "TOTAL DND" to R.color.mode_dnd
        }
        previewWidgetMode.text = modeText
        previewWidgetDot.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, colorRes))
        previewWidgetVip.text = if (AppPrefs.isVipEnabled(ctx)) "VIP ON" else "VIP OFF"

        val status = PermissionHelper.checkAll(ctx)
        setRowIcon(iconOverlay, status.overlay)
        setRowIcon(iconDnd, status.dnd)
        setRowIcon(iconNotif, status.notifications)
        setRowIcon(iconPhone, status.phone)
        setRowIcon(iconBattery, status.unrestrictedBattery)

        planStatus.text = host.planStatusLabel()
    }

    private fun styleThemeTab(tab: TextView, active: Boolean) {
        val ctx = requireContext()
        if (active) {
            tab.setBackgroundResource(R.drawable.ag_segment_active)
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.ag_ink_primary))
        } else {
            tab.background = null
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.ag_ink_secondary))
        }
    }

    private fun setRowIcon(icon: ImageView, granted: Boolean) {
        val ctx = requireContext()
        if (granted) {
            icon.setImageResource(R.drawable.ic_check)
            icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.mode_ring))
        } else {
            icon.setImageResource(R.drawable.ic_chevron_right)
            icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ag_ink_tertiary))
        }
    }

    private fun pinWidget(host: MainActivity) {
        val mgr = AppWidgetManager.getInstance(host)
        val provider = ComponentName(host, ModeGuardWidgetProvider::class.java)
        if (mgr.isRequestPinAppWidgetSupported && mgr.requestPinAppWidget(provider, null, null)) {
            host.toast("Confirm to add the widget")
            return
        }
        MaterialAlertDialogBuilder(host)
            .setTitle("Add Home Widget")
            .setMessage("Touch and hold your home screen, tap Widgets, then add ModeGuard AOD.")
            .setPositiveButton("Got it", null)
            .show()
    }

    private fun showDataOptionsDialog(host: MainActivity) {
        val options = arrayOf("Export Settings", "Delete All Data")
        MaterialAlertDialogBuilder(host)
            .setTitle("Your Data")
            .setItems(options) { _, which ->
                if (which == 0) {
                    val exportJson = AppPrefs.buildSettingsJson(host).toString(2)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "ModeGuard AOD Settings")
                        putExtra(Intent.EXTRA_TEXT, exportJson)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Export settings"))
                } else {
                    confirmDeleteData(host)
                }
            }
            .show()
    }

    private fun confirmDeleteData(host: MainActivity) {
        MaterialAlertDialogBuilder(host)
            .setTitle("Delete All Data?")
            .setMessage("This permanently removes your saved priority contacts, preferences, and account record.")
            .setPositiveButton("Delete") { _, _ ->
                uiScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        EntitlementRepository.deleteUserData(host)
                    }
                    if (res.isSuccess) {
                        host.toast("All data deleted")
                        refreshUi()
                    } else {
                        host.toast("Could not delete data right now")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
