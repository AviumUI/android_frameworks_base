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
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.FixedDistance
import com.android.compose.animation.scene.TransitionBuilder
import com.android.compose.animation.scene.reveal.ContainerRevealHaptics
import com.android.compose.animation.scene.reveal.verticalContainerReveal
import com.android.mechanics.behavior.VerticalExpandContainerSpec
import com.android.systemui.qs.ui.composable.QuickSettingsShade
import com.android.systemui.shade.ui.composable.OverlayScrim
import kotlin.time.Duration.Companion.milliseconds

fun TransitionBuilder.toQuickSettingsShadeTransition(
    durationScale: Double = 1.0,
    shadeExpansionMotion: VerticalExpandContainerSpec,
    revealHaptics: ContainerRevealHaptics,
) {
    if (shadeExpansionMotion.isFloating) {
        spec =
            tween(durationMillis = (DefaultDuration * durationScale).inWholeMilliseconds.toInt())

        verticalContainerReveal(
            container = QuickSettingsShade.Elements.Panel,
            motionSpec = shadeExpansionMotion,
            haptics = revealHaptics,
            useMechanics = true,
        )

        fractionRange(end = .5f) { fade(OverlayScrim.Elements.Scrim) }
        fractionRange(start = .1f, end = 0.2f) { fade(QuickSettingsShade.Elements.StatusBar) }
        fractionRange(start = .15f, end = 0.25f) { fade(QuickSettingsShade.Elements.Header) }
        fractionRange(start = .2f, end = 0.33f) { fade(QuickSettingsShade.Elements.Toolbar) }
        return
    }

    // Full-bleed ColorOS-inspired M3E spring choreography:
    // - 300dp ergonomic swipe distance so slow pull & gentle swipe-up track finger 1:1
    // - Under-damped spring (0.80 / 340) gives fast flicks an organic accordion overshoot &
    //   velocity-proportional dismiss/rebound on varying upward swipe forces
    // - Per-row staggered waterfall, scale bloom, opacity & elastic over-pull are driven at 120fps
    //   in QsWaterfallMotion.kt directly from transition progress
    distance = FixedDistance(300.dp)
    // Guarantee at least 280ms mount window on fast upward flicks so every row's live 120Hz
    // exit glide & fade-out finishes cleanly to alpha=0f before STL unmounts the overlay!
    minHideDurationMillis = 440L
    // Fixed 360ms settle window keeps QuickSettingsShadeOverlay mounted until every row's
    // live 120Hz exit spring (~200ms) has 100% finished fading to alpha=0f on swipe/flick
    // release, while WindowBackgroundBlur continues clearing smoothly on its slower spring.
    spec =
        tween(
            durationMillis = (360 * durationScale).toInt().coerceAtLeast(180),
            easing = FastOutSlowInEasing,
        )

    // OverlayScrim opacity and WindowRootViewBlur both run on independent slower chase springs
    // decoupled from button visibility (see OverlayScrim.kt and WindowBackgroundBlur.kt).
}

private val DefaultDuration = 300.milliseconds

fun TransitionBuilder.toQuickSettingsShadeTransition(durationScale: Double = 1.0) {
    spec =
        tween(
            durationMillis = (DefaultFadeDuration * durationScale).inWholeMilliseconds.toInt(),
            easing = FastOutSlowInEasing,
        )
}

private val DefaultFadeDuration = 440.milliseconds
