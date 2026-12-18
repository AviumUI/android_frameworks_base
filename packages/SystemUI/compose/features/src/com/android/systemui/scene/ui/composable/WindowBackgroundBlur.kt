/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.scene.ui.composable

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.android.compose.animation.scene.ContentKey
import com.android.compose.animation.scene.SceneTransitionLayoutState
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.snapshot.ObserveReads
import com.android.systemui.Flags.lockscreenBlurThrottling
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.ui.viewmodel.SceneTransitionBlurViewModel
import com.android.systemui.shared.system.BlurUtils.isLockscreenBlurEnabled
import com.android.systemui.shared.system.BlurUtils.isLockscreenBlurForNotificationsEnabled
import com.android.systemui.window.shared.model.BlurEffect
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first

/** Controls the background blur effect for the shade/lockscreen window */
@Composable
fun WindowBackgroundBlur(
    viewModel: SceneTransitionBlurViewModel,
    layoutState: SceneTransitionLayoutState,
) {
    val brightnessMirrorBlurProgress by
        animateFloatAsState(
            targetValue = if (viewModel.isBrightnessMirrorShowing) 0f else 1f,
            animationSpec =
                spring(stiffness = Spring.StiffnessLow, dampingRatio = Spring.DampingRatioNoBouncy),
        )

    val chasingRadius = remember { mutableFloatStateOf(0f) }
    val chasingScale = remember { mutableFloatStateOf(1f) }
    val cachedMaxRadius = remember { floatArrayOf(0f) }
    val isQsBlurChasing = remember { mutableStateOf(false) }
    val blurMidHideCaught = remember { booleanArrayOf(false) }
    val lastBlurTransitionRef = remember { arrayOfNulls<TransitionState.Transition>(1) }

    fun isDualShadeOverlay(key: ContentKey?): Boolean =
        key == Overlays.QuickSettingsShade || key == Overlays.NotificationsShade

    fun readQsBlurTarget(): Pair<Boolean, BlurEffect> {
        val ts = layoutState.transitionState
        val dualShadeInvolved =
            ts.isTransitioningFromOrTo(Overlays.QuickSettingsShade) ||
                ts.isTransitioningFromOrTo(Overlays.NotificationsShade) ||
                Overlays.QuickSettingsShade in ts.currentOverlays ||
                Overlays.NotificationsShade in ts.currentOverlays
        val rawBlur =
            viewModel.calculateBackgroundBlur(
                transitionState = ts,
                aodBlurRadius = viewModel.aodBlurRadius,
            ) ?: BlurEffect(0f, 1f)

        // Maintain stable maxRadius across open/close/cancel without near-zero division noise.
        if (
            ts is TransitionState.Idle &&
                (Overlays.QuickSettingsShade in ts.currentOverlays ||
                    Overlays.NotificationsShade in ts.currentOverlays)
        ) {
            if (rawBlur.radius > 1f) cachedMaxRadius[0] = rawBlur.radius
        } else if (ts is TransitionState.Transition) {
            if (isDualShadeOverlay(ts.fromContent) && isDualShadeOverlay(ts.toContent)) {
                if (rawBlur.radius > 1f) cachedMaxRadius[0] = rawBlur.radius
            } else if (isDualShadeOverlay(ts.toContent) && ts.progress > 0.05f && rawBlur.radius > 1f) {
                cachedMaxRadius[0] = rawBlur.radius / ts.progress
            } else if (isDualShadeOverlay(ts.fromContent) && ts.progress < 0.95f && rawBlur.radius > 1f) {
                cachedMaxRadius[0] = rawBlur.radius / (1f - ts.progress)
            }
        }

        val shapedBlur =
            when {
                ts is TransitionState.Idle -> {
                    lastBlurTransitionRef[0] = null
                    blurMidHideCaught[0] = false
                    rawBlur
                }
                ts is TransitionState.Transition &&
                    isDualShadeOverlay(ts.fromContent) &&
                    isDualShadeOverlay(ts.toContent) -> {
                    // Direct switch between NotificationsShade and QuickSettingsShade: keep full
                    // frosted blur rock-steady with zero dip.
                    lastBlurTransitionRef[0] = ts
                    blurMidHideCaught[0] = false
                    val maxRadius =
                        if (cachedMaxRadius[0] > 1f) cachedMaxRadius[0] else rawBlur.radius
                    BlurEffect(radius = maxRadius, scale = rawBlur.scale)
                }
                ts is TransitionState.Transition && isDualShadeOverlay(ts.toContent) -> {
                    if (lastBlurTransitionRef[0] !== ts) {
                        val prev = lastBlurTransitionRef[0]
                        blurMidHideCaught[0] =
                            prev != null &&
                                (prev.fromContent == ts.toContent ||
                                    prev.toContent == ts.toContent)
                        lastBlurTransitionRef[0] = ts
                    }
                    val committedToOpen =
                        (ts as? TransitionState.Transition.ShowOrHideOverlay)?.isEffectivelyShown
                            ?: true
                    val p = ts.progress.coerceIn(0f, 1f)
                    val maxRadius =
                        when {
                            cachedMaxRadius[0] > 1f -> cachedMaxRadius[0]
                            p > 0.005f -> rawBlur.radius / p
                            else -> rawBlur.radius
                        }
                    if (!ts.isUserInputOngoing) {
                        if (committedToOpen) {
                            BlurEffect(radius = maxRadius, scale = rawBlur.scale)
                        } else {
                            BlurEffect(radius = viewModel.aodBlurRadius, scale = 1f)
                        }
                    } else if (blurMidHideCaught[0]) {
                        // Mid-hide catch: smoothly reverse blur velocity back up toward maxRadius
                        // right away instead of dipping toward 0% at low drag progress.
                        BlurEffect(radius = maxRadius, scale = rawBlur.scale)
                    } else {
                        // Smooth continuous blur ramp driven by a slower critically-damped spring.
                        val frac = (p / 0.55f).coerceIn(0f, 1f)
                        BlurEffect(
                            radius = (maxRadius * frac).coerceAtMost(maxRadius),
                            scale = rawBlur.scale,
                        )
                    }
                }
                ts is TransitionState.Transition && isDualShadeOverlay(ts.fromContent) -> {
                    lastBlurTransitionRef[0] = ts
                    blurMidHideCaught[0] = false
                    val stillShown =
                        (ts as? TransitionState.Transition.ShowOrHideOverlay)?.isEffectivelyShown
                            ?: false
                    val p = ts.progress.coerceIn(0f, 1f)
                    val maxRadius =
                        if (cachedMaxRadius[0] > 1f) cachedMaxRadius[0]
                        else rawBlur.radius
                    if (!ts.isUserInputOngoing) {
                        if (stillShown) {
                            BlurEffect(radius = maxRadius, scale = rawBlur.scale)
                        } else {
                            // Blur clears smoothly & more slowly after foreground fades out.
                            BlurEffect(radius = viewModel.aodBlurRadius, scale = 1f)
                        }
                    } else if (p <= 0.02f) {
                        // Over-pulling downward while already open: keep full blur steady.
                        BlurEffect(radius = maxRadius, scale = rawBlur.scale)
                    } else {
                        // Independent slower clear curve while dragging up.
                        val frac = (1f - p / 0.65f).coerceIn(0f, 1f)
                        BlurEffect(
                            radius = (maxRadius * frac).coerceAtMost(maxRadius),
                            scale = rawBlur.scale,
                        )
                    }
                }
                else -> {
                    if (ts is TransitionState.Transition) {
                        lastBlurTransitionRef[0] = ts
                    }
                    blurMidHideCaught[0] = false
                    rawBlur
                }
            }
        return dualShadeInvolved to shapedBlur
    }

    // Live 120Hz critically-damped slower chase spring (k=52, zeta=0.98) decoupled from button
    // visibility: noticeably slower & silkier BOTH when blurring in AND when clearing out!
    LaunchedEffect(viewModel, layoutState) {
        var rPos = chasingRadius.floatValue
        var rVel = 0f
        var sPos = chasingScale.floatValue
        var sVel = 0f
        var lastNanos = 0L
        val kIn = 72f
        val cIn = 2f * 0.98f * sqrt(kIn)
        // Calibrated directly against OPPO ColorOS 17 33ms strip:
        // ~44% at 167ms (buttons already gone), ~22% at 250ms, ~2.5% by 440ms (zero snap!).
        val kOut = 125f
        val cOut = 2f * 0.96f * sqrt(kOut)

        while (true) {
            val (qsInvolved, targetBlur) = readQsBlurTarget()
            if (!qsInvolved && rPos <= 0.5f) {
                // Exhaustive idle branch: whenever QS is not involved and our tail has cleared
                // (even if NotificationsShade / Lockscreen / Bouncer has non-zero blur!), hand off
                // to stock blur calculation and park at 0% CPU until QS becomes involved again.
                isQsBlurChasing.value = false
                rPos = 0f
                rVel = 0f
                sPos = 1f
                sVel = 0f
                chasingRadius.floatValue = 0f
                chasingScale.floatValue = 1f
                lastNanos = 0L
                snapshotFlow { readQsBlurTarget().first }.first { it }
                continue
            } else {
                isQsBlurChasing.value = true
                val settled =
                    abs(targetBlur.radius - rPos) <= 0.25f &&
                        abs(rVel) <= 0.5f &&
                        abs(targetBlur.scale - sPos) <= 0.0005f &&
                        abs(sVel) <= 0.001f
                if (settled) {
                    if (!qsInvolved) {
                        // Settled after QS left (e.g. switched directly to another blurred overlay):
                        // hand control back to stock blur and park until QS is involved again.
                        isQsBlurChasing.value = false
                        rPos = 0f
                        rVel = 0f
                        sPos = 1f
                        sVel = 0f
                        chasingRadius.floatValue = 0f
                        chasingScale.floatValue = 1f
                        lastNanos = 0L
                        snapshotFlow { readQsBlurTarget().first }.first { it }
                        continue
                    }
                    rPos = targetBlur.radius
                    rVel = 0f
                    sPos = targetBlur.scale
                    sVel = 0f
                    chasingRadius.floatValue = rPos
                    chasingScale.floatValue = sPos
                    lastNanos = 0L
                    snapshotFlow { readQsBlurTarget() }.first { (nextQs, b) ->
                        !nextQs ||
                            abs(b.radius - rPos) > 0.25f ||
                            abs(b.scale - sPos) > 0.0005f
                    }
                    continue
                }

                withFrameNanos { frameNanos ->
                    val (_, liveTarget) = readQsBlurTarget()
                    val dt =
                        if (lastNanos == 0L) 1f / 120f
                        else ((frameNanos - lastNanos) * 1e-9f).coerceIn(0.001f, 0.032f)
                    lastNanos = frameNanos

                    val isClearing = liveTarget.radius < rPos
                    val k = if (isClearing) kOut else kIn
                    val c = if (isClearing) cOut else cIn
                    val subDt = dt * 0.5f
                    repeat(2) {
                        val rAcc = (liveTarget.radius - rPos) * k - rVel * c
                        rVel += rAcc * subDt
                        rPos += rVel * subDt

                        val sAcc = (liveTarget.scale - sPos) * k - sVel * c
                        sVel += sAcc * subDt
                        sPos += sVel * subDt
                    }
                    chasingRadius.floatValue = rPos.coerceAtLeast(0f)
                    chasingScale.floatValue = sPos
                }
            }
        }
    }

    ObserveReads {
        val transitionState = layoutState.transitionState
        val dualShadeInvolved =
            transitionState.isTransitioningFromOrTo(Overlays.QuickSettingsShade) ||
                transitionState.isTransitioningFromOrTo(Overlays.NotificationsShade) ||
                Overlays.QuickSettingsShade in transitionState.currentOverlays ||
                Overlays.NotificationsShade in transitionState.currentOverlays

        val baseBlurEffect =
            if (dualShadeInvolved || isQsBlurChasing.value) {
                BlurEffect(
                    radius = chasingRadius.floatValue.coerceAtLeast(0f),
                    scale = chasingScale.floatValue,
                )
            } else {
                viewModel.calculateBackgroundBlur(
                    transitionState = transitionState,
                    aodBlurRadius = viewModel.aodBlurRadius,
                ) ?: BlurEffect(0f, 1f)
            }

        // animate blur radius from max -> 0 and scale from zoomed out for shade expansion -> 1
        // when brightness mirror is showing.
        val finalBlurRadius = baseBlurEffect.radius * brightnessMirrorBlurProgress
        val finalScale = 1f + (baseBlurEffect.scale - 1f) * brightnessMirrorBlurProgress

        viewModel.requestWindowBackgroundBlur(
            transitionState = transitionState,
            blurEffect = BlurEffect(finalBlurRadius, finalScale),
        )
    }

    if (
        (isLockscreenBlurEnabled() || isLockscreenBlurForNotificationsEnabled()) &&
            lockscreenBlurThrottling()
    ) {
        val shouldThrottleBlur by remember {
            derivedStateOf { viewModel.shouldThrottleBlur(layoutState.transitionState) }
        }
        ObserveReads { viewModel.requestBlurThrottling(shouldThrottleBlur) }
    }
}
