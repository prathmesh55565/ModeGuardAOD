package com.modeguard.aod.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One-shot Sensor.TYPE_PROXIMITY pocket guard with strict timeout fallback.
 * Defaults safely to false (not covered) when no sensor exists or read times out
 * so AOD never hangs or silently drops on unsupported hardware.
 */
object PocketGuard {

    fun isCoveredAsync(
        context: Context,
        timeoutMs: Long = 120L,
        onResult: (Boolean) -> Unit
    ) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        if (sm == null || sensor == null) {
            onResult(false)
            return
        }

        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        lateinit var listener: SensorEventListener

        val timeoutRunnable = Runnable {
            if (completed.compareAndSet(false, true)) {
                try { sm.unregisterListener(listener) } catch (_: Exception) {}
                ObservabilityManager.breadcrumb(context, "pocket", "Proximity timeout -> proceeding")
                onResult(false)
            }
        }

        listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (completed.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeoutRunnable)
                    try { sm.unregisterListener(this) } catch (_: Exception) {}
                    val distance = event.values.firstOrNull() ?: sensor.maximumRange
                    val covered = distance < sensor.maximumRange && distance < 5f
                    onResult(covered)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        try {
            val ok = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST)
            if (!ok) {
                if (completed.compareAndSet(false, true)) onResult(false)
                return
            }
            handler.postDelayed(timeoutRunnable, timeoutMs)
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "pocket", e)
            if (completed.compareAndSet(false, true)) onResult(false)
        }
    }
}
