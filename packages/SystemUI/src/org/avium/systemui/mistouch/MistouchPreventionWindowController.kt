/*
 * Copyright (C) 2025-2026 The AviumUI Project
 * Copyright (C) 2025 The AxionAOSP Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.avium.systemui.mistouch

import android.content.Context
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.View
import android.view.WindowManager
import com.android.keyguard.KeyguardUpdateMonitor
import com.android.keyguard.KeyguardUpdateMonitorCallback
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.statusbar.phone.BiometricUnlockController
import com.android.systemui.statusbar.policy.KeyguardStateController
import javax.inject.Inject
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@SysUISingleton
class MistouchPreventionWindowController @Inject constructor(
    private val context: Context,
    private val keyguardStateController: KeyguardStateController,
    private val keyguardUpdateMonitor: KeyguardUpdateMonitor,
    private val biometricUnlockController: BiometricUnlockController,
    private val statusBarStateController: StatusBarStateController,
    private val wakefulnessLifecycle: WakefulnessLifecycle,
) : CoreStartable, MistouchInteractor.MistouchEvents {

    companion object {
        private const val TAG = "MistouchPrevention"
        private const val POCKET_SENSOR = Sensor.TYPE_PROXIMITY
        private const val SENSOR_DELAY = SensorManager.SENSOR_DELAY_UI
        private const val PROXIMITY_NEAR_CAP_CM = 5.0f
        private const val BRIGHT_ENVIRONMENT_LUX = 200.0f
        private const val GRAVITY_THRESHOLD = -0.75f
        private const val MIN_INCLINATION = 75
        private const val MAX_INCLINATION = 105
        private const val DISABLE_COOLDOWN_MS = 5000L
        private const val SHOW_DEBOUNCE_MS = 150L
        private const val AUTO_SLEEP_DELAY_MS = 3000L
        private const val KEY_MISTOUCH_PREVENTION = "nt_mistouch_prevention_enable"
        private const val KEY_MISTOUCH_AUTO_SLEEP = "nt_mistouch_auto_sleep_enable"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val proximitySensor =
        sensorManager?.getDefaultSensor(POCKET_SENSOR, true)
            ?: sensorManager?.getDefaultSensor(POCKET_SENSOR)
    private val lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    // Only fall back to accelerometer when the device lacks a proximity sensor so holding
    // the phone upside-down in open air never triggers false positives.
    private val fallbackAccelSensor =
        if (proximitySensor == null) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } else {
            null
        }
    private val proximityNearThreshold =
        proximitySensor?.let { min(it.maximumRange, PROXIMITY_NEAR_CAP_CM) } ?: 1.0f

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val telecomManager = context.getSystemService(TelecomManager::class.java)
    private val audioManager = context.getSystemService(AudioManager::class.java)

    private var preventionView: MistouchPreventionView? = null
    private var registered = false
    private var windowAdded = false
    private var disableCooldownUntilElapsed = 0L
    private var isProxNear = false
    private var isAccelInPocket = false
    private var isBrightEnvironment = false
    private var mistouchWindowVisible = false

    private val mistouchPreventionEnabled: Boolean
        get() = Settings.Secure.getIntForUser(
            context.contentResolver,
            KEY_MISTOUCH_PREVENTION,
            1,
            UserHandle.USER_CURRENT,
        ) == 1

    private val autoSleepEnabled: Boolean
        get() = Settings.Secure.getIntForUser(
            context.contentResolver,
            KEY_MISTOUCH_AUTO_SLEEP,
            1,
            UserHandle.USER_CURRENT,
        ) == 1

    private val keyguardShowing: Boolean
        get() = keyguardStateController.isShowing

    private val keyguardOccluded: Boolean
        get() = keyguardStateController.isOccluded

    private val dozing: Boolean
        get() = statusBarStateController.isDozing

    private val isCallActive: Boolean
        get() {
            val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
            if (mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_IN_COMMUNICATION
                || mode == AudioManager.MODE_RINGTONE
            ) {
                return true
            }
            return try {
                telecomManager?.isInCall == true
            } catch (_: SecurityException) {
                false
            }
        }

    private val showWindowRunnable = Runnable {
        if (!registered || !mistouchPreventionEnabled || !keyguardShowing || keyguardOccluded
            || dozing || isCallActive
        ) {
            return@Runnable
        }
        if (shouldShowOverlay()) {
            showWindow()
        }
    }

    private val autoSleepRunnable = Runnable {
        if (!mistouchWindowVisible || !autoSleepEnabled || !keyguardShowing || keyguardOccluded
            || dozing || isCallActive
        ) {
            return@Runnable
        }
        try {
            powerManager?.goToSleep(
                SystemClock.uptimeMillis(),
                PowerManager.GO_TO_SLEEP_REASON_TIMEOUT,
                0,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to auto-sleep during mistouch prevention", e)
        }
    }

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (!mistouchPreventionEnabled) {
                disable()
                return
            }
            if (!autoSleepEnabled) {
                mainHandler.removeCallbacks(autoSleepRunnable)
            }
            if (keyguardShowing && !keyguardOccluded && !dozing) {
                enable()
            }
        }
    }

    private val volumeKeyCallback = object : MistouchPreventionView.VolumeKeyCallback {
        override fun onVolumeUpPressed() {
            disableWithCooldown()
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            event ?: return
            when (event.sensor.type) {
                POCKET_SENSOR -> {
                    val value = event.values[0]
                    isProxNear = value >= 0f && value < proximityNearThreshold
                    updateState()
                }
                Sensor.TYPE_LIGHT -> {
                    isBrightEnvironment = event.values[0] > BRIGHT_ENVIRONMENT_LUX
                    updateState()
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    val x = event.values[0]
                    val y = event.values[1]
                    val z = event.values[2]
                    val magnitude = sqrt((x * x + y * y + z * z).toDouble())
                    if (magnitude < 1e-3) return

                    val normY = (y / magnitude).toFloat()
                    val normZ = (z / magnitude).coerceIn(-1.0, 1.0)
                    val inclination = Math.toDegrees(acos(normZ)).roundToInt()

                    val isGravityInPocket = normY < GRAVITY_THRESHOLD
                    val isInclinationInPocket = inclination in MIN_INCLINATION..MAX_INCLINATION
                    isAccelInPocket = isGravityInPocket && isInclinationInPocket
                    updateState()
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun shouldShowOverlay(): Boolean {
        if (isBrightEnvironment) return false
        return if (proximitySensor != null) isProxNear else isAccelInPocket
    }

    private fun updateState() {
        if (!registered || !mistouchPreventionEnabled || !keyguardShowing || keyguardOccluded
            || dozing || isCallActive
        ) {
            hideWindow()
            return
        }
        if (shouldShowOverlay()) {
            if (!mistouchWindowVisible && !mainHandler.hasCallbacks(showWindowRunnable)) {
                mainHandler.postDelayed(showWindowRunnable, SHOW_DEBOUNCE_MS)
            }
        } else {
            mainHandler.removeCallbacks(showWindowRunnable)
            hideWindow()
        }
    }

    private val keyguardCallback = object : KeyguardUpdateMonitorCallback() {
        override fun onUserSwitching(userId: Int) {
            disable()
        }

        override fun onUserSwitchComplete(userId: Int) {
            if (mistouchPreventionEnabled && keyguardShowing && !dozing) {
                enable()
            }
        }

        override fun onKeyguardVisibilityChanged(showing: Boolean) {
            handleKeyguardShowingChanged(showing)
        }

        override fun onStartedWakingUp() {
            handleStartedWakingUp()
        }

        override fun onStartedGoingToSleep(why: Int) {
            handleScreenTurnedOff()
        }
    }

    private val wakefulnessObserver = object : WakefulnessLifecycle.Observer {
        override fun onStartedGoingToSleep() {
            handleScreenTurnedOff()
        }

        override fun onFinishedGoingToSleep() {}

        override fun onStartedWakingUp() {
            handleStartedWakingUp()
        }

        override fun onFinishedWakingUp() {}
    }

    private val statusBarStateListener = object : StatusBarStateController.StateListener {
        override fun onDozingChanged(isDozing: Boolean) {
            handleDozingChanged(isDozing)
        }
    }

    override fun start() {
        if (proximitySensor == null && fallbackAccelSensor == null) return

        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(KEY_MISTOUCH_PREVENTION),
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(KEY_MISTOUCH_AUTO_SLEEP),
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )

        keyguardUpdateMonitor.registerCallback(keyguardCallback)
        wakefulnessLifecycle.addObserver(wakefulnessObserver)
        statusBarStateController.addCallback(statusBarStateListener)
        MistouchInteractor.get().addListener(this)
    }

    private fun isInDisableCooldown(): Boolean {
        return SystemClock.elapsedRealtime() < disableCooldownUntilElapsed
    }

    private fun enable() {
        if (proximitySensor == null && fallbackAccelSensor == null) return
        if (!mistouchPreventionEnabled || registered || dozing || keyguardOccluded || isCallActive) {
            return
        }
        if (isInDisableCooldown()) return

        isProxNear = false
        isAccelInPocket = false
        isBrightEnvironment = false
        proximitySensor?.let { sensorManager?.registerListener(sensorListener, it, SENSOR_DELAY) }
        lightSensor?.let { sensorManager?.registerListener(sensorListener, it, SENSOR_DELAY) }
        fallbackAccelSensor?.let { sensorManager?.registerListener(sensorListener, it, SENSOR_DELAY) }
        registered = true
    }

    private fun disable() {
        mainHandler.removeCallbacks(showWindowRunnable)
        mainHandler.removeCallbacks(autoSleepRunnable)
        isProxNear = false
        isAccelInPocket = false
        isBrightEnvironment = false

        removeViewFromWindow()

        if (registered) {
            sensorManager?.unregisterListener(sensorListener)
            registered = false
        }
    }

    private fun disableWithCooldown() {
        disableCooldownUntilElapsed = SystemClock.elapsedRealtime() + DISABLE_COOLDOWN_MS
        disable()
    }

    private fun getOrCreateView(): MistouchPreventionView {
        return preventionView ?: MistouchPreventionView(context).also { preventionView = it }
    }

    private fun createLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_DISPLAY_OVERLAY,
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            privateFlags =
                privateFlags or
                    WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS or
                    WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION or
                    WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "MistouchPrevention"
        }
    }

    private fun showWindow() {
        val view = getOrCreateView()
        view.addCallback(volumeKeyCallback)
        if (!windowAdded) {
            try {
                windowManager?.addView(view, createLayoutParams())
                windowAdded = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to attach mistouch overlay window", e)
                return
            }
        }
        view.visibility = View.VISIBLE
        view.requestFocus()
        notifyMistouchVisibilityChanged(true)

        mainHandler.removeCallbacks(autoSleepRunnable)
        if (autoSleepEnabled) {
            mainHandler.postDelayed(autoSleepRunnable, AUTO_SLEEP_DELAY_MS)
        }
    }

    private fun hideWindow() {
        mainHandler.removeCallbacks(autoSleepRunnable)
        removeViewFromWindow()
    }

    private fun removeViewFromWindow() {
        val view = preventionView
        view?.removeCallback(volumeKeyCallback)
        if (windowAdded && view != null) {
            try {
                windowManager?.removeViewImmediate(view)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove mistouch overlay window", e)
            }
            windowAdded = false
        }
        notifyMistouchVisibilityChanged(false)
    }

    private fun notifyMistouchVisibilityChanged(visible: Boolean) {
        if (mistouchWindowVisible == visible) return
        mistouchWindowVisible = visible
        MistouchInteractor.get().handleMistouchVisibilityChanged(visible)
    }

    override fun onDoubleTapPowerGesture() {
        disableWithCooldown()
    }

    override fun onAffordanceLongClick() {
        disableWithCooldown()
    }

    override fun onEmergencyButtonClick() {
        disableWithCooldown()
    }

    private fun handleDozingChanged(isDozing: Boolean) {
        // Avoid running sensors continuously during AOD/Doze; only monitor while interactive.
        if (isDozing) {
            disable()
        } else if (keyguardShowing && !keyguardOccluded) {
            enable()
        }
    }

    private fun handleKeyguardShowingChanged(showing: Boolean) {
        val occluded = keyguardOccluded

        if (occluded) {
            // Never trigger over occluded lockscreen apps (Camera, Alarm, Navigation, Call).
            disable()
        } else if (showing && !dozing) {
            enable()
        } else {
            disable()
        }
    }

    private fun handleStartedWakingUp() {
        val isWakeAndUnlock = biometricUnlockController.isWakeAndUnlock
        if (keyguardShowing && !keyguardOccluded && !dozing && !isWakeAndUnlock) {
            enable()
        }
    }

    private fun handleScreenTurnedOff() {
        disable()
    }
}
