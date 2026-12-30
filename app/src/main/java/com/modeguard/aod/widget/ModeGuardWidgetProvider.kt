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
                    openMainActivity(appCtx, "Subscribe (₹20/yr) to use Total Silent DND")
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
        val ok = DndController.setMode(appCtx, mode)
        if (!ok) {
            openMainActivity(appCtx, "Grant Do Not Disturb access for Silent / Total DND")
            pendingResult.finish()
            return
        }

        mainHandler.postDelayed({
            try {
                refreshAll(appCtx)
            } finally {
                try { pendingResult.finish() } catch (_: Exception) {}
            }
        }, 650L)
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

        fun refreshAll(context: Context, overrideMode: GuardMode? = null) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, ModeGuardWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(appCtx, overrideMode)
            ids.forEach { manager.updateAppWidget(it, views) }
        }

        fun refreshAllDelayed(context: Context) {
            val appCtx = context.applicationContext
            mainHandler.postDelayed({ refreshAll(appCtx) }, 220L)
            mainHandler.postDelayed({ refreshAll(appCtx) }, 550L)
            mainHandler.postDelayed({ refreshAll(appCtx) }, 1000L)
        }

        private fun buildViews(context: Context, overrideMode: GuardMode? = null): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_modeguard)
            val mode = overrideMode ?: DndController.getCurrentMode(context)
            val hasAccess = AppPrefs.hasAccess(context)
            val vipEnabled = AppPrefs.isVipEnabled(context)
            val vipBypass = AppPrefs.isVipBypassTotalSilent(context)

            val (title, colorRes, subtitle) = when (mode) {
                GuardMode.RING -> Triple("RING", R.color.mode_ring, "Normal ringer active")
                GuardMode.VIBRATE -> Triple("VIBRATE", R.color.mode_vibrate, "Vibrate only")
                GuardMode.SILENT -> Triple("SILENT", R.color.mode_silent, "Calls & alerts muted")
                GuardMode.TOTAL_DND -> Triple(
                    "TOTAL DND",
                    R.color.mode_dnd,
                    if (vipBypass) "All muted • VIP allowed" else "Total silent (VIP muted)"
                )
            }

            val accent = ContextCompat.getColor(context, colorRes)
            val inactive = ContextCompat.getColor(context, R.color.text_secondary)
            val muted = ContextCompat.getColor(context, R.color.text_muted)

            views.setTextViewText(R.id.widget_mode_title, title)
            views.setTextColor(R.id.widget_mode_title, accent)
            views.setInt(R.id.widget_mode_dot, "setColorFilter", accent)
            views.setTextViewText(R.id.widget_subtitle, subtitle)

            val (vipText, vipColor) = when {
                !hasAccess -> "LOCKED" to muted
                mode == GuardMode.TOTAL_DND && !vipBypass -> "ALL MUTED" to ContextCompat.getColor(context, R.color.mode_dnd)
                vipEnabled -> "VIP ON" to ContextCompat.getColor(context, R.color.pro_gold)
                else -> "VIP OFF" to muted
            }
            views.setTextViewText(R.id.widget_vip_badge, vipText)
            views.setTextColor(R.id.widget_vip_badge, vipColor)

            styleButton(views, R.id.widget_btn_ring, R.id.widget_icon_ring, R.id.widget_label_ring, mode == GuardMode.RING, ContextCompat.getColor(context, R.color.mode_ring), inactive)
            styleButton(views, R.id.widget_btn_vibrate, R.id.widget_icon_vibrate, R.id.widget_label_vibrate, mode == GuardMode.VIBRATE, ContextCompat.getColor(context, R.color.mode_vibrate), inactive)
            styleButton(views, R.id.widget_btn_silent, R.id.widget_icon_silent, R.id.widget_label_silent, mode == GuardMode.SILENT, ContextCompat.getColor(context, R.color.mode_silent), inactive)
            styleButton(views, R.id.widget_btn_dnd, R.id.widget_icon_dnd, R.id.widget_label_dnd, mode == GuardMode.TOTAL_DND, ContextCompat.getColor(context, R.color.mode_dnd), inactive)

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

        private fun styleButton(
            views: RemoteViews, containerId: Int, iconId: Int, labelId: Int,
            active: Boolean, activeColor: Int, inactiveColor: Int
        ) {
            views.setInt(
                containerId,
                "setBackgroundResource",
                if (active) R.drawable.bg_widget_btn_active else R.drawable.bg_widget_btn
            )
            val tint = if (active) activeColor else inactiveColor
            views.setInt(iconId, "setColorFilter", tint)
            views.setTextColor(labelId, tint)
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
