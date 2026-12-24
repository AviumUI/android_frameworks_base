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

package com.android.systemui.scene.ui.composable.transitions

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.FixedDistance
import com.android.compose.animation.scene.TransitionBuilder
import com.android.compose.animation.scene.reveal.ContainerRevealHaptics
import com.android.compose.animation.scene.reveal.verticalContainerReveal
import com.android.mechanics.behavior.VerticalExpandContainerSpec
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.notifications.ui.composable.Notifications
import com.android.systemui.notifications.ui.composable.NotificationsShade
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.qs.panels.ui.compose.AviumShadeHooks
import com.android.systemui.shade.ui.composable.OverlayScrim
import kotlin.time.Duration.Companion.milliseconds

fun TransitionBuilder.toNotificationsShadeTransition(
    durationScale: Double = 1.0,
    enableSharedElements: Boolean,
    shadeExpansionMotion: VerticalExpandContainerSpec,
    revealHaptics: ContainerRevealHaptics,
) {
    if (shadeExpansionMotion.isFloating) {
        spec = tween(durationMillis = (DefaultDuration * durationScale).inWholeMilliseconds.toInt())

        sharedElement(LockscreenElementKeys.Clock.Small, enabled = enableSharedElements)
        sharedElement(LockscreenElementKeys.MediaCarousel, enabled = enableSharedElements)
        sharedElement(Notifications.Elements.StackPlaceholder, enabled = enableSharedElements)
        sharedElement(Notifications.Elements.HeadsUpPlaceholder, enabled = enableSharedElements)

        verticalContainerReveal(
            NotificationsShade.Elements.Panel,
            shadeExpansionMotion,
            revealHaptics,
        )

        fractionRange(start = .1f, end = 0.2f) { fade(NotificationsShade.Elements.StatusBar) }
        fractionRange(start = .25f, end = 0.33f) { fade(LockscreenElementKeys.Clock.Small) }
        fractionRange(start = .33f, end = 0.5f) {
            fade(Notifications.Elements.StackPlaceholder)
            fade(Notifications.Elements.EmptyShadeContent)
        }
        fractionRange(end = .5f) { fade(OverlayScrim.Elements.Scrim) }
        return
    }

    // Full-bleed frosted glass choreography matching QuickSettingsShade:
    // - 300dp swipe distance and 440ms min hide window so slower window blur & scrim chase
    //   springs clear smoothly without snapping on fast upward flicks.
    // - No floating rounded panel verticalContainerReveal clip or competing OverlayScrim fade.
    distance = FixedDistance(300.dp)
    minHideDurationMillis = 420L
    spec =
        tween(
            durationMillis = (340 * durationScale).toInt().coerceAtLeast(180),
            easing = FastOutSlowInEasing,
        )

    sharedElement(LockscreenElementKeys.Clock.Small, enabled = enableSharedElements)
    sharedElement(LockscreenElementKeys.MediaCarousel, enabled = enableSharedElements)
    sharedElement(Notifications.Elements.StackPlaceholder, enabled = enableSharedElements)
    sharedElement(Notifications.Elements.HeadsUpPlaceholder, enabled = enableSharedElements)

    // When AviumShade is present, per-row 120Hz waterfall physics owns opacity, scale, and
    // staggered vertical glide for the full-bleed Notification Shade (matching Control Center).
    if (AviumShadeHooks.provider == null) {
        fractionRange(start = .1f, end = 0.28f) { fade(NotificationsShade.Elements.StatusBar) }
        fractionRange(start = .18f, end = 0.42f) { fade(LockscreenElementKeys.Clock.Small) }
        fractionRange(start = .20f, end = 0.50f) {
            fade(LockscreenElementKeys.MediaCarousel)
            fade(Media.Elements.MediaCarousel)
            fade(Notifications.Elements.StackPlaceholder)
            fade(Notifications.Elements.EmptyShadeContent)
        }
    }
}

private val DefaultDuration = 300.milliseconds

fun TransitionBuilder.toNotificationsShadeTransition(durationScale: Double = 1.0) {
    spec =
        tween(
            durationMillis = (DefaultFadeDuration * durationScale).inWholeMilliseconds.toInt(),
            easing = FastOutSlowInEasing,
        )
    sharedElement(Notifications.Elements.StackPlaceholder, enabled = true)
    if (AviumShadeHooks.provider == null) {
        fade(NotificationsShade.Elements.StatusBar)
        fade(LockscreenElementKeys.Clock.Small)
        fade(Notifications.Elements.StackPlaceholder)
        fade(Notifications.Elements.EmptyShadeContent)
        fade(LockscreenElementKeys.MediaCarousel)
        fade(Media.Elements.MediaCarousel)
    }
}

private val DefaultFadeDuration = 440.milliseconds
