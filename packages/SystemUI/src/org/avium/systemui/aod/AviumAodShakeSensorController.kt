/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.systemui.aod

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.Handler
import android.os.SystemClock
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.util.sensors.AsyncSensorManager
import javax.inject.Inject
import kotlin.math.abs

@SysUISingleton
class AviumAodShakeSensorController @Inject constructor(
    private val sensorManager: AsyncSensorManager,
    @Main private val mainHandler: Handler,
    @Background private val bgHandler: Handler,
) {
    companion object {
        private const val SHAKE_COOLDOWN_MS = 200L
        private const val SHAKE_DELTA_THRESHOLD = 0.45f
        private const val ACCEL_BATCH_LATENCY_US = 500_000
    }

    private val significantMotionSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val fallbackAccelerometer: Sensor? =
        if (significantMotionSensor == null) {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, /* wakeUp= */ true)
                ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } else {
            null
        }

    @Volatile
    private var listening = false
    private var lastShakeElapsed = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastZ = 0f
    private var haveLastSample = false
    private var onShake: (() -> Unit)? = null

    private val triggerListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            mainHandler.post {
                if (!listening) return@post
                val now = SystemClock.elapsedRealtime()
                if (now - lastShakeElapsed >= SHAKE_COOLDOWN_MS) {
                    lastShakeElapsed = now
                    onShake?.invoke()
                }
                val sensor = significantMotionSensor
                if (listening && sensor != null) {
                    sensorManager.requestTriggerSensor(this, sensor)
                }
            }
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            event ?: return
            if (!listening) return
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            if (!haveLastSample) {
                lastX = x
                lastY = y
                lastZ = z
                haveLastSample = true
                return
            }

            val delta = abs(x - lastX) + abs(y - lastY) + abs(z - lastZ)
            lastX = x
            lastY = y
            lastZ = z

            if (delta >= SHAKE_DELTA_THRESHOLD) {
                mainHandler.post {
                    if (!listening) return@post
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastShakeElapsed >= SHAKE_COOLDOWN_MS) {
                        lastShakeElapsed = now
                        onShake?.invoke()
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun setOnShakeListener(listener: (() -> Unit)?) {
        onShake = listener
    }

    fun setListening(enabled: Boolean) {
        if (enabled == listening) return
        if (enabled) {
            val triggerSensor = significantMotionSensor
            if (triggerSensor != null) {
                listening = true
                sensorManager.requestTriggerSensor(triggerListener, triggerSensor)
                return
            }
            val accel = fallbackAccelerometer ?: return
            bgHandler.post { resetSamples() }
            listening = true
            sensorManager.registerListener(
                sensorListener,
                accel,
                SensorManager.SENSOR_DELAY_NORMAL,
                ACCEL_BATCH_LATENCY_US,
                bgHandler,
            )
        } else {
            listening = false
            val triggerSensor = significantMotionSensor
            if (triggerSensor != null) {
                sensorManager.cancelTriggerSensor(triggerListener, triggerSensor)
            } else {
                sensorManager.unregisterListener(sensorListener)
                bgHandler.post { resetSamples() }
            }
        }
    }

    private fun resetSamples() {
        haveLastSample = false
    }
}
