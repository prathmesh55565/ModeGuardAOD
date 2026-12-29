package com.modeguard.aod

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager

enum class GuardMode {
    RING,
    VIBRATE,
    SILENT,
    TOTAL_DND
}

object DndController {

    fun hasDndAccess(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.isNotificationPolicyAccessGranted
    }

    fun getCurrentMode(context: Context): GuardMode {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val filter = nm.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }
        if (ModeGuardPrefs.isTotalSilentDnd(context) &&
            filter != NotificationManager.INTERRUPTION_FILTER_ALL
        ) {
            return GuardMode.TOTAL_DND
        }

        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> GuardMode.SILENT
            AudioManager.RINGER_MODE_VIBRATE -> GuardMode.VIBRATE
            else -> GuardMode.RING
        }
    }

    fun isQuietOrDnd(context: Context): Boolean = getCurrentMode(context) != GuardMode.RING

    fun setMode(context: Context, mode: GuardMode): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dndGranted = nm.isNotificationPolicyAccessGranted

        return try {
            when (mode) {
                GuardMode.TOTAL_DND -> {
                    if (!dndGranted) return false
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                    ModeGuardPrefs.setTotalSilentDnd(context, true)
                }
                GuardMode.SILENT -> {
                    if (!dndGranted) return false
                    if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                    ModeGuardPrefs.setTotalSilentDnd(context, false)
                }
                GuardMode.VIBRATE -> {
                    if (dndGranted && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    ModeGuardPrefs.setTotalSilentDnd(context, false)
                }
                GuardMode.RING -> {
                    if (dndGranted && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    ModeGuardPrefs.setTotalSilentDnd(context, false)
                }
            }
            ModeGuardWidgetProvider.refreshAll(context)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
