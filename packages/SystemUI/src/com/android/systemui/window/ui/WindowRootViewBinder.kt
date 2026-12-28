/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.window.ui

import android.util.Log
import android.view.Choreographer
import android.view.Choreographer.FrameCallback
import com.android.app.tracing.coroutines.TrackTracer
import com.android.app.tracing.coroutines.launchTraced
import com.android.systemui.Flags
import com.android.systemui.lifecycle.WindowLifecycleState
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.lifecycle.viewModel
import com.android.systemui.scene.ui.view.WindowRootView
import com.android.systemui.statusbar.BlurUtils
import com.android.systemui.window.ui.viewmodel.WindowRootViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter

/**
 * View binder that wires up window level UI transformations like blur to the [WindowRootView]
 * instance.
 */
object WindowRootViewBinder {
    private const val TAG = "WindowRootViewBinder"
    private const val BLUR_RADIUS_STEP_PX = 4
    private const val BLUR_SCALE_EPSILON = 0.005f

    private fun quantizeBlurRadius(rawRadius: Int, maxRadius: Int): Int {
        if (rawRadius <= 0) return 0
        if (maxRadius > 0 && rawRadius >= maxRadius) return rawRadius
        val quantized =
            ((rawRadius + BLUR_RADIUS_STEP_PX / 2) / BLUR_RADIUS_STEP_PX) * BLUR_RADIUS_STEP_PX
        val clamped = if (quantized == 0) BLUR_RADIUS_STEP_PX else quantized
        return if (maxRadius > 0) clamped.coerceAtMost(maxRadius) else clamped
    }

    fun bind(
        view: WindowRootView,
        viewModelFactory: WindowRootViewModel.Factory,
        blurUtils: BlurUtils?,
        choreographer: Choreographer?,
        mainDispatcher: CoroutineDispatcher,
    ) {
        if (!Flags.bouncerUiRevamp() && !Flags.glanceableHubBlurredBackground()) return
        if (blurUtils == null || choreographer == null) return

        view.repeatWhenAttached(mainDispatcher) {
            Log.d(TAG, "Binding root view")
            view.viewModel(
                minWindowLifecycleState = WindowLifecycleState.ATTACHED,
                factory = { viewModelFactory.create() },
                traceName = "WindowRootViewBinder#bind",
            ) { viewModel ->
                try {
                    Log.d(TAG, "Launching coroutines that update window root view state")
                    launchTraced("early-wakeup") {
                        viewModel.isPersistentEarlyWakeupRequired.collect { wakeupRequired ->
                            blurUtils.setPersistentEarlyWakeup(
                                wakeupRequired,
                                view.rootView?.viewRootImpl,
                            )
                        }
                    }

                    launchTraced("WindowBlur") {
                        var wasUpdateScheduledForThisFrame = false
                        var hasAppliedOnce = false
                        var lastAppliedSurfaceLayerId = -1
                        var lastAppliedBlurRadius = 0
                        var lastAppliedBlurScale = 1.0f
                        var lastAppliedSurfaceOpaqueness = false
                        var lastScheduledBlurRadius = 0
                        var lastScheduledBlurScale = 1.0f
                        var lastScheduleSurfaceOpaqueness = false

                        // Creating the callback once and not for every coroutine invocation
                        val newFrameCallback = FrameCallback {
                            wasUpdateScheduledForThisFrame = false
                            val blurRadiusToApply = lastScheduledBlurRadius
                            val blurScaleToApply = lastScheduledBlurScale
                            val opaqueToApply = lastScheduleSurfaceOpaqueness
                            val viewRootImpl = view.rootView?.viewRootImpl
                            val surfaceControl = viewRootImpl?.surfaceControl
                            val isSurfaceValid = surfaceControl != null && surfaceControl.isValid
                            if (isSurfaceValid) {
                                hasAppliedOnce = true
                                lastAppliedSurfaceLayerId = surfaceControl.layerId
                                lastAppliedBlurRadius = blurRadiusToApply
                                lastAppliedBlurScale = blurScaleToApply
                                lastAppliedSurfaceOpaqueness = opaqueToApply
                            } else {
                                hasAppliedOnce = false
                                lastAppliedSurfaceLayerId = -1
                            }
                            blurUtils.applyBlur(
                                viewRootImpl,
                                blurRadiusToApply,
                                opaqueToApply,
                                blurScaleToApply,
                            )
                            TrackTracer.instantForGroup(
                                "windowBlur",
                                "appliedBlurRadius",
                                blurRadiusToApply,
                            )
                            viewModel.onBlurApplied(
                                blurRadiusToApply,
                                opaqueToApply,
                            )
                        }

                        combine(
                                viewModel.blurRadius,
                                viewModel.blurScale,
                                viewModel.isSurfaceOpaque,
                                ::Triple,
                            )
                            .filter { it.first >= 0 }
                            .collect { (blurRadius, blurScale, isOpaque) ->
                                val maxBlurRadiusInt = blurUtils.maxBlurRadius.toInt()
                                val newBlurRadius =
                                    quantizeBlurRadius(blurRadius.toInt(), maxBlurRadiusInt)
                                val newBlurScale = blurScale
                                // Expectation is that we schedule only one frame callback per frame
                                if (wasUpdateScheduledForThisFrame) {
                                    // Update this value so that the frame callback picks up this
                                    // value when it runs
                                    if (
                                        lastScheduledBlurRadius != newBlurRadius ||
                                            lastScheduledBlurScale != newBlurScale
                                    ) {
                                        Log.w(TAG, "Multiple blur values emitted in the same frame")
                                    }
                                    lastScheduledBlurRadius = newBlurRadius
                                    lastScheduledBlurScale = newBlurScale
                                    lastScheduleSurfaceOpaqueness = isOpaque
                                    return@collect
                                }
                                val surfaceControl = view.rootView?.viewRootImpl?.surfaceControl
                                val isSurfaceValid =
                                    surfaceControl != null && surfaceControl.isValid
                                if (!isSurfaceValid) {
                                    hasAppliedOnce = false
                                    lastAppliedSurfaceLayerId = -1
                                } else if (
                                    hasAppliedOnce &&
                                        lastAppliedSurfaceLayerId == surfaceControl.layerId &&
                                        lastAppliedBlurRadius == newBlurRadius &&
                                        lastAppliedSurfaceOpaqueness == isOpaque &&
                                        (if (newBlurScale == 1.0f) {
                                            lastAppliedBlurScale == 1.0f
                                        } else {
                                            kotlin.math.abs(lastAppliedBlurScale - newBlurScale) <
                                                BLUR_SCALE_EPSILON
                                        })
                                ) {
                                    return@collect
                                }
                                TrackTracer.instantForGroup(
                                    "windowBlur",
                                    "preparedBlurRadius",
                                    blurRadius,
                                )
                                lastScheduledBlurRadius = newBlurRadius
                                lastScheduledBlurScale = newBlurScale
                                lastScheduleSurfaceOpaqueness = isOpaque
                                wasUpdateScheduledForThisFrame = true
                                blurUtils.prepareBlur(lastScheduledBlurRadius)
                                choreographer.postFrameCallback(newFrameCallback)
                            }
                    }
                    awaitCancellation()
                } finally {
                    Log.d(TAG, "Wrapped up coroutines that update window root view state")
                }
            }
        }
    }
}
