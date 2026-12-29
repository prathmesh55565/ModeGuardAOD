package com.modeguard.aod

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.ContextCompat

class ModeGuardWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_SET_RING -> applyMode(context, GuardMode.RING)
            ACTION_SET_VIBRATE -> applyMode(context, GuardMode.VIBRATE)
            ACTION_SET_SILENT -> applyMode(context, GuardMode.SILENT)
            ACTION_TOGGLE_TOTAL_DND -> {
                if (!ModeGuardPrefs.hasAccess(context)) {
                    openMainActivity(context, "Subscribe (₹20/yr) to use Total Silent DND")
                    return
                }
                val current = DndController.getCurrentMode(context)
                val target = if (current == GuardMode.TOTAL_DND) GuardMode.RING else GuardMode.TOTAL_DND
                applyMode(context, target)
            }
        }
    }

    private fun applyMode(context: Context, mode: GuardMode) {
        val ok = DndController.setMode(context, mode)
        if (!ok) {
            openMainActivity(context, "Grant Do Not Disturb access for Silent / Total DND")
        }
        refreshAll(context)
    }

    private fun openMainActivity(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        context.startActivity(intent)
    }

    companion object {
        const val ACTION_SET_RING = "com.modeguard.aod.widget.SET_RING"
        const val ACTION_SET_VIBRATE = "com.modeguard.aod.widget.SET_VIBRATE"
        const val ACTION_SET_SILENT = "com.modeguard.aod.widget.SET_SILENT"
        const val ACTION_TOGGLE_TOTAL_DND = "com.modeguard.aod.widget.TOGGLE_TOTAL_DND"

        fun refreshAll(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val component = ComponentName(appCtx, ModeGuardWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            val views = buildViews(appCtx)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_modeguard)
            val mode = DndController.getCurrentMode(context)
            val hasAccess = ModeGuardPrefs.hasAccess(context)
            val vipEnabled = ModeGuardPrefs.isVipEnabled(context)
            val vipBypassTotal = ModeGuardPrefs.isVipBypassTotalSilent(context)

            val (title, colorRes, subtitle) = when (mode) {
                GuardMode.RING -> Triple("RING", R.color.mode_ring, "Normal ringer active")
                GuardMode.VIBRATE -> Triple("VIBRATE", R.color.mode_vibrate, "Vibrate only")
                GuardMode.SILENT -> Triple("SILENT", R.color.mode_silent, "Calls & alerts muted")
                GuardMode.TOTAL_DND -> Triple(
                    "TOTAL DND",
                    R.color.mode_dnd,
                    if (vipBypassTotal) "All muted • VIP allowed" else "Total silent (VIP muted)"
                )
            }

            val accentColor = ContextCompat.getColor(context, colorRes)
            val inactiveColor = ContextCompat.getColor(context, R.color.text_secondary)
            val proGold = ContextCompat.getColor(context, R.color.pro_gold)
            val mutedColor = ContextCompat.getColor(context, R.color.text_muted)

            views.setTextViewText(R.id.widget_mode_title, title)
            views.setTextColor(R.id.widget_mode_title, accentColor)
            views.setInt(R.id.widget_mode_dot, "setColorFilter", accentColor)
            views.setTextViewText(R.id.widget_subtitle, subtitle)

            val vipText = when {
                !hasAccess -> "PRO LOCK"
                mode == GuardMode.TOTAL_DND && !vipBypassTotal -> "ALL MUTED"
                vipEnabled -> "VIP ON"
                else -> "VIP OFF"
            }
            val vipColor = when {
                !hasAccess -> mutedColor
                mode == GuardMode.TOTAL_DND && !vipBypassTotal -> ContextCompat.getColor(context, R.color.mode_dnd)
                vipEnabled -> proGold
                else -> mutedColor
            }
            views.setTextViewText(R.id.widget_vip_badge, vipText)
            views.setTextColor(R.id.widget_vip_badge, vipColor)

            // Button active states
            styleButton(
                views,
                R.id.widget_btn_ring,
                R.id.widget_icon_ring,
                R.id.widget_label_ring,
                mode == GuardMode.RING,
                ContextCompat.getColor(context, R.color.mode_ring),
                inactiveColor
            )
            styleButton(
                views,
                R.id.widget_btn_vibrate,
                R.id.widget_icon_vibrate,
                R.id.widget_label_vibrate,
                mode == GuardMode.VIBRATE,
                ContextCompat.getColor(context, R.color.mode_vibrate),
                inactiveColor
            )
            styleButton(
                views,
                R.id.widget_btn_silent,
                R.id.widget_icon_silent,
                R.id.widget_label_silent,
                mode == GuardMode.SILENT,
                ContextCompat.getColor(context, R.color.mode_silent),
                inactiveColor
            )
            styleButton(
                views,
                R.id.widget_btn_dnd,
                R.id.widget_icon_dnd,
                R.id.widget_label_dnd,
                mode == GuardMode.TOTAL_DND,
                ContextCompat.getColor(context, R.color.mode_dnd),
                inactiveColor
            )

            // Click actions
            val openAppIntent = PendingIntent.getActivity(
                context,
                100,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_header, openAppIntent)

            views.setOnClickPendingIntent(R.id.widget_btn_ring, broadcastIntent(context, ACTION_SET_RING, 101))
            views.setOnClickPendingIntent(R.id.widget_btn_vibrate, broadcastIntent(context, ACTION_SET_VIBRATE, 102))
            views.setOnClickPendingIntent(R.id.widget_btn_silent, broadcastIntent(context, ACTION_SET_SILENT, 103))
            views.setOnClickPendingIntent(R.id.widget_btn_dnd, broadcastIntent(context, ACTION_TOGGLE_TOTAL_DND, 104))

            return views
        }

        private fun styleButton(
            views: RemoteViews,
            containerId: Int,
            iconId: Int,
            labelId: Int,
            isActive: Boolean,
            activeColor: Int,
            inactiveColor: Int
        ) {
            views.setInt(
                containerId,
                "setBackgroundResource",
                if (isActive) R.drawable.bg_widget_btn_active else R.drawable.bg_widget_btn
            )
            val tint = if (isActive) activeColor else inactiveColor
            views.setInt(iconId, "setColorFilter", tint)
            views.setTextColor(labelId, tint)
        }

        private fun broadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, ModeGuardWidgetProvider::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
