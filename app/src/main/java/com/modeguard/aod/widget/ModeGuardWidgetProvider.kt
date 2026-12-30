package com.modeguard.aod.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.modeguard.aod.R
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.ModeFailureReason
import com.modeguard.aod.core.ModeSnapshot
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ModeGuardWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val snapshot = RingerModeController.refreshSnapshot(context, source = "widget_update")
        val views = buildViews(context, snapshot)
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val appCtx = context.applicationContext
        when (intent.action) {
            ACTION_SET_RING -> applyModeFromWidget(appCtx, GuardMode.RING)
            ACTION_SET_VIBRATE -> applyModeFromWidget(appCtx, GuardMode.VIBRATE)
            ACTION_SET_SILENT -> applyModeFromWidget(appCtx, GuardMode.SILENT)
            ACTION_TOGGLE_TOTAL_DND -> {
                if (!AppPrefs.hasAccess(appCtx)) {
                    openMainActivity(appCtx, "Continue with Pro to use Total DND")
                    return
                }
                val current = RingerModeController.refreshSnapshot(appCtx, source = "widget_tap").mode
                val target = if (current == GuardMode.TOTAL_DND) GuardMode.RING else GuardMode.TOTAL_DND
                applyModeFromWidget(appCtx, target)
            }
            ACTION_REFRESH -> refreshAll(appCtx)
        }
    }

    private fun applyModeFromWidget(appCtx: Context, mode: GuardMode) {
        if (RingerModeController.needsDndAccessNow(appCtx, mode)) {
            refreshAll(appCtx)
            openMainActivity(appCtx, "Allow Do Not Disturb access in Setup")
            return
        }

        val pendingResult = goAsync()
        var finished = false
        val safetyRunnable = Runnable {
            if (!finished) {
                finished = true
                refreshFromSnapshot(appCtx, RingerModeController.currentSnapshot)
                try { pendingResult.finish() } catch (_: Exception) {}
            }
        }
        fun finishOnce() {
            mainHandler.removeCallbacks(safetyRunnable)
            if (!finished) {
                finished = true
                try { pendingResult.finish() } catch (_: Exception) {}
            }
        }

        // Safety cap so goAsync() always releases cleanly.
        mainHandler.postDelayed(safetyRunnable, 2_000L)

        widgetScope.launch {
            try {
                val result = RingerModeController.applyMode(appCtx, mode, source = "widget")
                refreshFromSnapshot(appCtx, RingerModeController.currentSnapshot)
                if (!result.verified && result.reason != ModeFailureReason.CANCELLED) {
                    val msg = when (result.reason) {
                        ModeFailureReason.DND_ACCESS_DENIED ->
                            "Allow Do Not Disturb access in Setup"
                        ModeFailureReason.OEM_FORCED_VIBRATE ->
                            "Phone forced Vibrate instead of Silent — check DND policy or alert slider"
                        ModeFailureReason.DND_FILTER_STUCK ->
                            "System DND stayed on — check DND schedule or alert slider"
                        else ->
                            "Couldn't switch mode — stays on ${result.appliedMode.name.replace('_', ' ')}"
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                        if (result.reason == ModeFailureReason.DND_ACCESS_DENIED) {
                            openMainActivity(appCtx, msg)
                        }
                    }
                }
            } finally {
                finishOnce()
            }
        }
    }

    private fun openMainActivity(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        context.startActivity(
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        )
    }

    companion object {
        const val ACTION_SET_RING = "com.modeguard.aod.widget.SET_RING"
        const val ACTION_SET_VIBRATE = "com.modeguard.aod.widget.SET_VIBRATE"
        const val ACTION_SET_SILENT = "com.modeguard.aod.widget.SET_SILENT"
        const val ACTION_TOGGLE_TOTAL_DND = "com.modeguard.aod.widget.TOGGLE_TOTAL_DND"
        const val ACTION_REFRESH = "com.modeguard.aod.widget.REFRESH"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun refreshAll(context: Context) {
            val appCtx = context.applicationContext
            val snapshot = RingerModeController.refreshSnapshot(appCtx, source = "widget_refresh")
            refreshFromSnapshot(appCtx, snapshot)
        }

        fun refreshFromSnapshot(context: Context, snapshot: ModeSnapshot) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, ModeGuardWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(appCtx, snapshot)
            ids.forEach { manager.updateAppWidget(it, views) }
        }

        private fun buildViews(context: Context, snapshot: ModeSnapshot): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_modeguard)
            val mode = snapshot.mode
            val hasAccess = AppPrefs.hasAccess(context)
            val vipEnabled = AppPrefs.isVipEnabled(context)
            val vipBypass = AppPrefs.isVipBypassTotalSilent(context)

            val (title, colorRes) = when (mode) {
                GuardMode.RING -> "RING" to R.color.mode_ring
                GuardMode.VIBRATE -> "VIBRATE" to R.color.mode_vibrate
                GuardMode.SILENT -> "SILENT" to R.color.mode_silent
                GuardMode.TOTAL_DND -> "TOTAL DND" to R.color.mode_dnd
            }

            val accent = ContextCompat.getColor(context, colorRes)
            val primaryInk = ContextCompat.getColor(context, R.color.ag_ink_primary)
            val secondaryInk = ContextCompat.getColor(context, R.color.ag_ink_secondary)
            val mutedInk = ContextCompat.getColor(context, R.color.ag_ink_tertiary)

            views.setTextViewText(R.id.widget_mode_title, title)
            views.setTextColor(R.id.widget_mode_title, primaryInk)
            views.setInt(R.id.widget_mode_dot, "setColorFilter", accent)

            val (vipText, vipColor) = when {
                !hasAccess -> "PAUSED" to mutedInk
                mode == GuardMode.TOTAL_DND && !vipBypass -> "ALL MUTED" to secondaryInk
                vipEnabled -> "VIP ON" to secondaryInk
                else -> "VIP OFF" to mutedInk
            }
            views.setTextViewText(R.id.widget_vip_badge, vipText)
            views.setTextColor(R.id.widget_vip_badge, vipColor)

            styleTrigger(views, R.id.widget_btn_ring, R.id.widget_icon_ring, mode == GuardMode.RING, ContextCompat.getColor(context, R.color.mode_ring), secondaryInk)
            styleTrigger(views, R.id.widget_btn_vibrate, R.id.widget_icon_vibrate, mode == GuardMode.VIBRATE, ContextCompat.getColor(context, R.color.mode_vibrate), secondaryInk)
            styleTrigger(views, R.id.widget_btn_silent, R.id.widget_icon_silent, mode == GuardMode.SILENT, ContextCompat.getColor(context, R.color.mode_silent), secondaryInk)
            styleTrigger(views, R.id.widget_btn_dnd, R.id.widget_icon_dnd, mode == GuardMode.TOTAL_DND, ContextCompat.getColor(context, R.color.mode_dnd), secondaryInk)

            views.setOnClickPendingIntent(
                R.id.widget_header,
                PendingIntent.getActivity(
                    context, 100,
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            views.setOnClickPendingIntent(R.id.widget_btn_ring, broadcastIntent(context, ACTION_SET_RING, 101))
            views.setOnClickPendingIntent(R.id.widget_btn_vibrate, broadcastIntent(context, ACTION_SET_VIBRATE, 102))
            views.setOnClickPendingIntent(R.id.widget_btn_silent, broadcastIntent(context, ACTION_SET_SILENT, 103))
            views.setOnClickPendingIntent(R.id.widget_btn_dnd, broadcastIntent(context, ACTION_TOGGLE_TOTAL_DND, 104))

            return views
        }

        private fun styleTrigger(
            views: RemoteViews, containerId: Int, iconId: Int,
            active: Boolean, activeColor: Int, inactiveColor: Int
        ) {
            views.setInt(
                containerId,
                "setBackgroundResource",
                if (active) R.drawable.bg_widget_btn_active else R.drawable.bg_widget_btn
            )
            views.setInt(iconId, "setColorFilter", if (active) activeColor else inactiveColor)
        }

        private fun broadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, ModeGuardWidgetProvider::class.java).apply {
                this.action = action
                component = ComponentName(context, ModeGuardWidgetProvider::class.java)
                data = Uri.parse("modeguard://widget/$action")
            }
            return PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
