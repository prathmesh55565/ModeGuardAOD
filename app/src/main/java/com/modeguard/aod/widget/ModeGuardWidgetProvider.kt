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
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.ui.MainActivity

class ModeGuardWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val views = buildViews(context)
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val appCtx = context.applicationContext
        when (intent.action) {
            ACTION_SET_RING -> applyModeWithVerify(appCtx, GuardMode.RING)
            ACTION_SET_VIBRATE -> applyModeWithVerify(appCtx, GuardMode.VIBRATE)
            ACTION_SET_SILENT -> applyModeWithVerify(appCtx, GuardMode.SILENT)
            ACTION_TOGGLE_TOTAL_DND -> {
                if (!AppPrefs.hasAccess(appCtx)) {
                    openMainActivity(appCtx, "Continue with Pro to use Total DND")
                    return
                }
                val current = DndController.getCurrentMode(appCtx)
                val target = if (current == GuardMode.TOTAL_DND) GuardMode.RING else GuardMode.TOTAL_DND
                applyModeWithVerify(appCtx, target)
            }
            ACTION_REFRESH -> refreshAll(appCtx)
        }
    }

    private fun applyModeWithVerify(appCtx: Context, mode: GuardMode) {
        val pendingResult = goAsync()
        var finished = false
        fun finishOnce() {
            if (!finished) {
                finished = true
                try { pendingResult.finish() } catch (_: Exception) {}
            }
        }

        // Paint quick feedback only for valid permitted transitions, then always reconcile with true OS state.
        val started = DndController.setModeVerified(
            context = appCtx,
            mode = mode,
            onSettled = { actualMode, matched ->
                refreshAll(appCtx)
                if (!matched) {
                    val msg = if ((mode == GuardMode.RING || mode == GuardMode.VIBRATE) &&
                        DndController.isSystemDndActive(appCtx)
                    ) {
                        "System DND stayed on — check DND schedule or alert slider"
                    } else {
                        "Couldn't switch mode — stays on ${actualMode.name.replace('_', ' ')}"
                    }
                    Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                }
                finishOnce()
            },
            onCancelled = { finishOnce() },
            callerSource = "widget"
        )

        if (!started) {
            refreshAll(appCtx)
            openMainActivity(appCtx, "Allow Do Not Disturb access in Setup")
            finishOnce()
            return
        }

        // Safety cap so goAsync() always releases cleanly after single atomic apply + verify.
        mainHandler.postDelayed({
            refreshAll(appCtx)
            finishOnce()
        }, 1_500L)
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
        private var pendingRefresh: Runnable? = null

        fun refreshAll(context: Context, overrideMode: GuardMode? = null) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, ModeGuardWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(appCtx, overrideMode)
            ids.forEach { manager.updateAppWidget(it, views) }
        }

        fun refreshAllDelayed(context: Context, delayMs: Long = 350L) {
            val appCtx = context.applicationContext
            pendingRefresh?.let { mainHandler.removeCallbacks(it) }
            val task = Runnable {
                pendingRefresh = null
                refreshAll(appCtx)
            }
            pendingRefresh = task
            mainHandler.postDelayed(task, delayMs)
        }

        private fun buildViews(context: Context, overrideMode: GuardMode? = null): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_modeguard)
            val mode = overrideMode ?: DndController.getCurrentMode(context)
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
