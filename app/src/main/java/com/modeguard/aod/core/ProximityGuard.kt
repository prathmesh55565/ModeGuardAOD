package com.modeguard.aod.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

object ProximityGuard {

    /**
     * Checks once (within ~110ms) whether the proximity sensor is covered (e.g. in a pocket).
     * Always falls back to callback(false) if the device has no proximity sensor or times out.
     */
    fun isCoveredAsync(context: Context, onResult: (Boolean) -> Unit) {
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
                try {
                    sm.unregisterListener(listener)
                } catch (_: Exception) {
                }
                onResult(false)
            }
        }

        listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (completed.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeoutRunnable)
                    try {
                        sm.unregisterListener(this)
                    } catch (_: Exception) {
                    }
                    val distance = event.values.firstOrNull() ?: sensor.maximumRange
                    val covered = distance < sensor.maximumRange && distance < 5f
                    onResult(covered)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        try {
            val registered = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST)
            if (!registered) {
                if (completed.compareAndSet(false, true)) onResult(false)
                return
            }
            handler.postDelayed(timeoutRunnable, 110L)
        } catch (_: Exception) {
            if (completed.compareAndSet(false, true)) onResult(false)
        }
    }
}
