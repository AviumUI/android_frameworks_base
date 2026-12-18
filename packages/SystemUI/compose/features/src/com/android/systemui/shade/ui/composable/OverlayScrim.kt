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

package com.android.systemui.shade.ui.composable

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.LowestZIndexContentPicker
import com.android.compose.modifiers.clickableWithoutFocus
import com.android.compose.modifiers.thenIf
import com.android.systemui.shade.ui.ShadeColors
import com.android.systemui.shade.ui.composable.OverlayScrim.Colors
import com.android.systemui.shade.ui.composable.OverlayScrim.Elements
import platform.test.motion.compose.values.MotionTestValueKey
import platform.test.motion.compose.values.motionTestValues
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first

/** Renders a semi-transparent full-screen background scrim for an overlay. */
@Composable
fun ContentScope.OverlayScrim(
    // When false, this scrim only acts as an invisible click-target.
    showBackgroundColor: Boolean,
    onClicked: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundColor: Color? = null,
    chasingAlphaTarget: (() -> Float)? = null,
) {
    val scrimBackgroundColor = backgroundColor ?: Colors.ScrimBackground
    val chasingAlpha =
        remember(chasingAlphaTarget) { mutableFloatStateOf(chasingAlphaTarget?.invoke() ?: 1f) }
    if (chasingAlphaTarget != null) {
        LaunchedEffect(chasingAlphaTarget) {
            var pos = chasingAlpha.floatValue
            var vel = 0f
            var lastNanos = 0L
            val kIn = 72f
            val cIn = 2f * 0.98f * sqrt(kIn)
            val kOut = 135f
            val cOut = 2f * 0.96f * sqrt(kOut)

            while (true) {
                val targetNow = chasingAlphaTarget().coerceIn(0f, 1f)
                if (abs(targetNow - pos) <= 0.001f && abs(vel) <= 0.001f) {
                    if (pos != targetNow) {
                        pos = targetNow
                        chasingAlpha.floatValue = pos
                    }
                    vel = 0f
                    lastNanos = 0L
                    snapshotFlow { chasingAlphaTarget().coerceIn(0f, 1f) }.first {
                        abs(it - pos) > 0.001f
                    }
                    continue
                }

                withFrameNanos { frameNanos ->
                    val target = chasingAlphaTarget().coerceIn(0f, 1f)
                    val dt =
                        if (lastNanos == 0L) 1f / 120f
                        else ((frameNanos - lastNanos) * 1e-9f).coerceIn(0.001f, 0.032f)
                    lastNanos = frameNanos

                    val isClearing = target < pos
                    val k = if (isClearing) kOut else kIn
                    val c = if (isClearing) cOut else cIn
                    val subDt = dt * 0.5f
                    repeat(2) {
                        val accel = (target - pos) * k - vel * c
                        vel += accel * subDt
                        pos += vel * subDt
                    }
                    chasingAlpha.floatValue = pos.coerceIn(0f, 1f)
                }
            }
        }
    }
    Spacer(
        modifier =
            modifier
                .element(Elements.Scrim)
                .motionTestValues {
                    Elements.Scrim.currentAlpha()?.let { alpha ->
                        alpha exportAs OverlayScrimMotionTestKeys.scrimAlpha
                    }
                }
                .fillMaxSize()
                .thenIf(chasingAlphaTarget != null) {
                    Modifier.graphicsLayer { alpha = chasingAlpha.floatValue }
                }
                .thenIf(showBackgroundColor) { Modifier.background(scrimBackgroundColor) }
                .clickableWithoutFocus(
                    onClick = onClicked,
                    interactionSource = null,
                    indication = null,
                )
                .semantics { hideFromAccessibility() }
    )
}

@VisibleForTesting
object OverlayScrimMotionTestKeys {
    val scrimAlpha = MotionTestValueKey<Float>("scrim_alpha")
}

object OverlayScrim {
    object Elements {
        val Scrim = ElementKey("OverlayScrim", contentPicker = LowestZIndexContentPicker)
    }

    object Colors {
        val ScrimBackground: Color
            @Composable
            @ReadOnlyComposable
            get() = Color(ShadeColors.shadePanelScrimBehind(LocalContext.current))
    }
}
