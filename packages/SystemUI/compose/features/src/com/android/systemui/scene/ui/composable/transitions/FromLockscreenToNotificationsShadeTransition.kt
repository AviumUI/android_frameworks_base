/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.systemui.scene.ui.composable.transitions

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.FixedDistance
import com.android.compose.animation.scene.TransitionBuilder
import com.android.compose.animation.scene.reveal.ContainerRevealHaptics
import com.android.mechanics.behavior.VerticalExpandContainerSpec
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.qs.panels.ui.compose.AviumShadeHooks

fun TransitionBuilder.lockscreenToNotificationsShadeTransition(
    durationScale: Double = 1.0,
    useSharedElementTransitions: Boolean,
    shadeExpansionMotion: VerticalExpandContainerSpec,
    revealHaptics: ContainerRevealHaptics,
    hideLockscreenContents: Boolean,
    isClosingToLockscreen: Boolean = false,
) {
    if (AviumShadeHooks.provider != null && !shadeExpansionMotion.isFloating) {
        toNotificationsShadeTransition(
            durationScale = durationScale,
            enableSharedElements = false,
            shadeExpansionMotion = shadeExpansionMotion,
            revealHaptics = revealHaptics,
        )
        if (isClosingToLockscreen) {
            // Inside reversed { ... }: 460dp swipe distance + LinearEasing keep forward p=0.70
            // strictly AFTER Shade cards finish exiting (both on Back key and fast upward flicks),
            // while FastOutSlowInEasing inside fractionRange drives a velvety bloom over [0.70, 0.98].
            distance = FixedDistance(460.dp)
            minHideDurationMillis = 480L
            spec =
                tween(
                    durationMillis = (480 * durationScale).toInt().coerceAtLeast(240),
                    easing = LinearEasing,
                )
            if (hideLockscreenContents) {
                fractionRange(start = 0.02f, end = 0.30f, easing = FastOutSlowInEasing) {
                    fade(LockscreenElementKeys.Root)
                    scaleDraw(LockscreenElementKeys.Root, scaleX = 0.94f, scaleY = 0.94f)
                    translate(LockscreenElementKeys.Root, y = (-22).dp)
                }
                fractionRange(start = 0.04f, end = 0.28f, easing = FastOutSlowInEasing) {
                    fade(LockscreenElementKeys.StatusBar)
                }
                fade(LockscreenElementKeys.BehindScrim)
            } else {
                fractionRange(start = 0.04f, end = 0.28f, easing = FastOutSlowInEasing) {
                    fade(LockscreenElementKeys.StatusBar)
                }
            }
        } else {
            spec =
                tween(
                    durationMillis = (360 * durationScale).toInt().coerceAtLeast(200),
                    easing = FastOutSlowInEasing,
                )
            if (hideLockscreenContents) {
                fractionRange(start = 0.00f, end = 0.24f, easing = FastOutSlowInEasing) {
                    fade(LockscreenElementKeys.Root)
                }
                fractionRange(start = 0.00f, end = 0.28f, easing = FastOutSlowInEasing) {
                    scaleDraw(LockscreenElementKeys.Root, scaleX = 0.94f, scaleY = 0.94f)
                    translate(LockscreenElementKeys.Root, y = (-22).dp)
                }
                fractionRange(start = 0.06f, end = 0.26f, easing = FastOutSlowInEasing) {
                    fade(LockscreenElementKeys.StatusBar)
                }
                fade(LockscreenElementKeys.BehindScrim)
            } else {
                fractionRange(start = 0.06f, end = 0.26f, easing = FastOutSlowInEasing) {
                    fade(LockscreenElementKeys.StatusBar)
                }
            }
        }
        return
    }

    if (hideLockscreenContents) {
        lockscreenFadeOutTransition(durationScale = durationScale)
    } else {
        fractionRange(end = 0.05f) { fade(LockscreenElementKeys.StatusBar) }
    }
    toNotificationsShadeTransition(
        durationScale = durationScale,
        enableSharedElements = useSharedElementTransitions,
        shadeExpansionMotion = shadeExpansionMotion,
        revealHaptics = revealHaptics,
    )
}
