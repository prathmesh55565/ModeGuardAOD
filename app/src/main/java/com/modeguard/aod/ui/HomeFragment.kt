package com.modeguard.aod.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.media.AudioManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.materialswitch.MaterialSwitch
import com.modeguard.aod.R
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.ModeSnapshot
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService
import kotlinx.coroutines.launch

class HomeFragment : Fragment(), RefreshableTab {

    private lateinit var recoveryPill: View
    private lateinit var recoveryDot: ImageView
    private lateinit var recoveryText: TextView

    private lateinit var heroCircle: LinearLayout
    private lateinit var heroIcon: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView

    private lateinit var btnRing: TextView
    private lateinit var btnVibrate: TextView
    private lateinit var btnSilent: TextView
    private lateinit var btnDnd: TextView

    private lateinit var cueSubtitle: TextView
    private lateinit var switchMasterCue: MaterialSwitch

    private var suppressSwitch = false
    private var recoveryAction: (() -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = requireActivity() as MainActivity

        val homeScroll = view.findViewById<View>(R.id.home_scroll)
        val baseBottomPad = homeScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(homeScroll) { v, insets ->
            val navBottom = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            ).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }
        ViewCompat.requestApplyInsets(homeScroll)

        recoveryPill = view.findViewById(R.id.home_recovery_pill)
        recoveryDot = view.findViewById(R.id.home_recovery_dot)
        recoveryText = view.findViewById(R.id.home_recovery_text)

        heroCircle = view.findViewById(R.id.hero_circle)
        heroIcon = view.findViewById(R.id.hero_mode_icon)
        heroTitle = view.findViewById(R.id.hero_mode_title)
        heroSubtitle = view.findViewById(R.id.hero_mode_subtitle)

        btnRing = view.findViewById(R.id.btn_mode_ring)
        btnVibrate = view.findViewById(R.id.btn_mode_vibrate)
        btnSilent = view.findViewById(R.id.btn_mode_silent)
        btnDnd = view.findViewById(R.id.btn_mode_dnd)

        cueSubtitle = view.findViewById(R.id.home_cue_subtitle)
        switchMasterCue = view.findViewById(R.id.switch_master_cue)

        view.findViewById<ImageButton>(R.id.btn_account).setOnClickListener {
            host.openAccountSheet()
        }

        recoveryPill.setOnClickListener { recoveryAction?.invoke() }

        btnRing.setOnClickListener { host.applyMode(GuardMode.RING, "home") }
        btnVibrate.setOnClickListener { host.applyMode(GuardMode.VIBRATE, "home") }
        btnSilent.setOnClickListener { host.applyMode(GuardMode.SILENT, "home") }
        btnDnd.setOnClickListener {
            if (host.requireProAccess("Total DND")) host.applyMode(GuardMode.TOTAL_DND, "home")
        }

        view.findViewById<TextView>(R.id.btn_preview_aod).setOnClickListener {
            startActivity(Intent(requireContext(), AodModeOverlayActivity::class.java))
        }

        switchMasterCue.setOnCheckedChangeListener { _, checked ->
            if (suppressSwitch) return@setOnCheckedChangeListener
            val ok = host.setMonitorEnabled(checked)
            if (!ok) {
                suppressSwitch = true
                switchMasterCue.isChecked = false
                suppressSwitch = false
            }
        }

        renderSnapshot(RingerModeController.currentSnapshot)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                RingerModeController.modeState.collect { snapshot ->
                    renderSnapshot(snapshot)
                }
            }
        }
    }

    override fun refreshUi() {
        renderSnapshot(RingerModeController.currentSnapshot)
    }

    private fun renderSnapshot(snapshot: ModeSnapshot) {
        val ctx = context ?: return
        val host = activity as? MainActivity ?: return
        if (!isAdded) return

        val mode = snapshot.mode
        val cueArmed = AppPrefs.isMonitorDesired(ctx) && ScreenMonitorService.isRunning
        val cueSuffix = if (cueArmed) "10s lock cue armed" else "lock cue paused"

        val (title, subtitle, iconRes, colorRes, tintRes) = when (mode) {
            GuardMode.RING -> Quint(
                getString(R.string.mode_ring),
                "Normal sound  •  $cueSuffix",
                R.drawable.ic_ring,
                R.color.mode_ring,
                R.color.mode_ring_tint
            )
            GuardMode.VIBRATE -> Quint(
                getString(R.string.mode_vibrate),
                "Vibrate only  •  $cueSuffix",
                R.drawable.ic_vibrate,
                R.color.mode_vibrate,
                R.color.mode_vibrate_tint
            )
            GuardMode.SILENT -> Quint(
                getString(R.string.mode_silent),
                "Calls muted  •  $cueSuffix",
                R.drawable.ic_silent,
                R.color.mode_silent,
                R.color.mode_silent_tint
            )
            GuardMode.TOTAL_DND -> Quint(
                getString(R.string.mode_total_dnd),
                if (AppPrefs.isVipBypassTotalSilent(ctx)) {
                    "All muted except priority  •  $cueSuffix"
                } else {
                    "Everything muted  •  $cueSuffix"
                },
                R.drawable.ic_dnd,
                R.color.mode_dnd,
                R.color.mode_dnd_tint
            )
        }

        val accent = ContextCompat.getColor(ctx, colorRes)
        val softTint = ContextCompat.getColor(ctx, tintRes)

        heroCircle.backgroundTintList = ColorStateList.valueOf(softTint)
        heroIcon.setImageResource(iconRes)
        heroIcon.imageTintList = ColorStateList.valueOf(accent)
        heroTitle.text = title
        heroTitle.setTextColor(accent)
        heroSubtitle.text = subtitle

        styleSegment(btnRing, mode == GuardMode.RING, R.color.mode_ring)
        styleSegment(btnVibrate, mode == GuardMode.VIBRATE, R.color.mode_vibrate)
        styleSegment(btnSilent, mode == GuardMode.SILENT, R.color.mode_silent)
        styleSegment(btnDnd, mode == GuardMode.TOTAL_DND, R.color.mode_dnd)

        suppressSwitch = true
        switchMasterCue.isChecked = cueArmed
        suppressSwitch = false
        cueSubtitle.text = getString(if (cueArmed) R.string.cue_status_ready else R.string.cue_status_off)

        updateRecoveryPill(ctx, host, snapshot)
    }

    private fun styleSegment(tab: TextView, active: Boolean, activeColorRes: Int) {
        val ctx = requireContext()
        if (active) {
            tab.setBackgroundResource(R.drawable.ag_segment_active)
            tab.setTextColor(ContextCompat.getColor(ctx, activeColorRes))
        } else {
            tab.background = null
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.ag_ink_secondary))
        }
    }

    private fun updateRecoveryPill(ctx: Context, host: MainActivity, snapshot: ModeSnapshot) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val alarmZero = AppPrefs.isVipEnabled(ctx) &&
            am.getStreamVolume(AudioManager.STREAM_ALARM) == 0 &&
            am.getStreamMaxVolume(AudioManager.STREAM_ALARM) > 0
        val missing = PermissionHelper.checkAll(ctx).missingCount

        val mode = snapshot.mode
        val systemDndStuck = (mode == GuardMode.RING || mode == GuardMode.VIBRATE) && snapshot.isDnd

        when {
            alarmZero -> {
                recoveryPill.visibility = View.VISIBLE
                recoveryDot.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.mode_silent))
                recoveryText.text = "Alarm volume is 0  ·  Fix"
                recoveryAction = {
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                    try {
                        am.setStreamVolume(
                            AudioManager.STREAM_ALARM,
                            (max * 0.6).toInt().coerceAtLeast(1),
                            0
                        )
                        host.toast("Alarm volume restored")
                    } catch (_: SecurityException) {
                        host.switchToTab(R.id.nav_setup)
                    }
                    refreshUi()
                }
            }
            missing > 0 -> {
                recoveryPill.visibility = View.VISIBLE
                recoveryDot.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.mode_vibrate))
                recoveryText.text = "$missing permission${if (missing == 1) "" else "s"} needed  ·  Review"
                recoveryAction = { host.switchToTab(R.id.nav_setup) }
            }
            systemDndStuck -> {
                recoveryPill.visibility = View.VISIBLE
                recoveryDot.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.mode_dnd))
                recoveryText.text = "System DND is still on  ·  Clear"
                recoveryAction = { host.applyMode(mode, "home_recovery") }
            }
            else -> {
                recoveryPill.visibility = View.GONE
                recoveryAction = null
            }
        }
    }

    private data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
