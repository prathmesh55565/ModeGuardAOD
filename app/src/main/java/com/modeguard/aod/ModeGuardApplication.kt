package com.modeguard.aod

import android.app.Application
import com.modeguard.aod.core.EntitlementRepository
import com.modeguard.aod.core.ObservabilityManager
import com.modeguard.aod.core.RemoteConfigManager
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.service.ScreenMonitorService
import com.modeguard.aod.service.SyncWorker
import com.modeguard.aod.widget.ModeGuardWidgetProvider

class ModeGuardApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        RingerModeController.setSnapshotListener { appCtx, snapshot ->
            ModeGuardWidgetProvider.refreshFromSnapshot(appCtx, snapshot)
            ScreenMonitorService.syncNotification(snapshot)
        }
        RingerModeController.ensureInitialized(this)

        val eval = EntitlementRepository.evaluateLocal(this)
        ObservabilityManager.initialize(
            context = this,
            planStatus = eval.effectiveStatus.wireValue,
            serviceRunning = ScreenMonitorService.isRunning
        )
        RemoteConfigManager.initializeAndFetch(this)
        SyncWorker.schedulePeriodic(this)
    }
}
