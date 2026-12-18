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

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.systemui.qs.panels.ui.viewmodel.TileGridViewModel
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first

/**
 * Provides the live raw over-pull distance in pixels (>= 0f) captured seamlessly by
 * QuickSettingsShade's vertical overscroll delegate once finger drag passes 100%.
 */
val LocalQsOverPullPx = compositionLocalOf<(() -> Float)?> { null }

/**
 * Provides the live unified target for every row in the full-bleed QuickSettingsShade:
 * - `0f`: hidden (before trigger threshold on pull-down, or dismissed)
 * - `0f..1f`: gentle upward pull-to-dismiss compression (when pushing up from open)
 * - `1f`: revealed rest position (latched once pull-down crosses threshold ~0.26)
 * - `> 1f`: continuous seamless downward stretch (`1f + excessProgress`) with zero boundary
 *   between normal continued pull and overscroll!
 */
val LocalQsWaterfallProgress = compositionLocalOf<(() -> Float)?> { null }

/**
 * Adaptive height-driven pagination configuration shared between the full-bleed QuickSettings
 * tile grid and Edit Mode so both paginate at the device's exact vertical capacity.
 */
data class QsPaginationConfig(
    val maxRowsPerPage: Int,
    val editMaxRowsPerPage: Int,
    val isQsClosedIdle: () -> Boolean,
)

val LocalQsPaginationConfig = compositionLocalOf<QsPaginationConfig?> { null }

/** Base waterfall row index for the first tile row (shifts down when Media is rendered above). */
val LocalQsTileBaseRowIndex = compositionLocalOf { 2 }

/**
 * ColorOS 17-inspired independent per-row real-time spring physics:
 * Uses a continuous `withFrameNanos` damped harmonic oscillator (never cancelled by high-frequency
 * touch updates!) that parks at 0% CPU via `snapshotFlow.first` once settled.
 */
@Composable
fun Modifier.qsWaterfallRow(
    rowIndex: Int,
    progressProvider: (() -> Float)?,
    minScale: Float = 0.80f,
): Modifier {
    if (progressProvider == null) return this

    // Uniform sweeping travel (110dp) + per-row uniform center scale (0.80 -> 1.00 on tiles,
    // full-width Header/Media/Sliders stay ~0.94..0.96 -> 1.00 so screen edges never look narrowed!).
    val entryTravelDp = 110f
    val stretchDp = remember(rowIndex) { 26f + rowIndex * 18f + rowIndex * rowIndex * 1.4f }
    // Top-to-bottom whip-wave stagger measured from ColorOS 17 at 33ms resolution:
    // Expand unrolls like cracking a whip (14ms/row); collapse zips up top-first (8ms/row).
    val enterDelayNanos = remember(rowIndex) { rowIndex.coerceAtMost(8) * 14_000_000L }
    val exitDelayNanos = remember(rowIndex) { rowIndex.coerceAtMost(8) * 8_000_000L }

    fun targetYAndAlpha(raw: Float): Pair<Float, Float> {
        if (raw <= 0.001f) {
            return -entryTravelDp to 0f
        }
        if (raw >= 1f) {
            val over = raw - 1f
            val resistanceScale = 1.35f
            val damped = resistanceScale * (1f - exp(-over / resistanceScale))
            return (damped * stretchDp) to 1f
        }
        val liftFraction = (1f - raw).coerceIn(0f, 1f)
        return (-liftFraction * (110f + rowIndex * 14f)) to 1f
    }

    val initialPair = remember(rowIndex) { targetYAndAlpha(progressProvider()) }
    val yDpPos = remember(rowIndex) { mutableFloatStateOf(initialPair.first) }
    val alphaPos = remember(rowIndex) { mutableFloatStateOf(initialPair.second) }
    val scalePos = remember(rowIndex) { mutableFloatStateOf(if (initialPair.second > 0.5f) 1f else minScale) }

    // Underdamped whip-out spring (k=310..260, zeta=0.69): whips briskly through 0dp with a
    // crisp ~5.5dp elastic settle on expand, and sweeps in ONE unbroken arc straight to finger
    // stretch on fast pull-down (zero two-stage brake at 0dp!).
    val whipDownStiffness = remember(rowIndex) { (310f - rowIndex * 8f).coerceAtLeast(250f) }
    // Pure top-fast / bottom-slow plush recoil (no dead pause delay): every row starts gliding
    // upward immediately on release, with top rows settling briskly (~310ms) and lower rows
    // smoothly trailing (~560ms) so inter-row spacing closes cleanly with zero collision.
    val recoilStiffness =
        remember(rowIndex) {
            when (rowIndex) {
                0 -> 215f
                1 -> 185f
                2 -> 158f
                3 -> 135f
                4 -> 115f
                5 -> 98f
                6 -> 84f
                7 -> 74f
                else -> 66f
            }
        }
    val dismissYStiffness = remember(rowIndex) { (230f - rowIndex * 10f).coerceAtLeast(165f) }

    val scaleInStiffness = remember(rowIndex) { (300f - rowIndex * 8f).coerceAtLeast(240f) }
    val scaleOutStiffness = remember(rowIndex) { (245f - rowIndex * 8f).coerceAtLeast(185f) }

    val alphaInStiffness = remember(rowIndex) { (320f - rowIndex * 10f).coerceAtLeast(240f) }
    val alphaOutStiffness = remember(rowIndex) { (285f - rowIndex * 10f).coerceAtLeast(215f) }

    LaunchedEffect(
        progressProvider,
        stretchDp,
        minScale,
        enterDelayNanos,
        exitDelayNanos,
        whipDownStiffness,
        recoilStiffness,
        dismissYStiffness,
    ) {
        var y = yDpPos.floatValue
        var yVel = 0f
        var a = alphaPos.floatValue
        var aVel = 0f
        var s = scalePos.floatValue
        var sVel = 0f
        var lastNanos = 0L
        var prevVisible = a > 0.5f
        var launchAfterNanos = 0L

        while (true) {
            val rawTarget = progressProvider()
            if (rawTarget < -0.5f) {
                y = -entryTravelDp
                yVel = 0f
                a = 0f
                aVel = 0f
                s = minScale
                sVel = 0f
                prevVisible = false
                launchAfterNanos = 0L
                if (yDpPos.floatValue != y) yDpPos.floatValue = y
                if (alphaPos.floatValue != 0f) alphaPos.floatValue = 0f
                if (scalePos.floatValue != minScale) scalePos.floatValue = minScale
                lastNanos = 0L
                snapshotFlow { progressProvider() }.first { it >= -0.5f }
                continue
            }

            val (tY, tA) = targetYAndAlpha(rawTarget)
            val tS = if (tA > 0.5f) 1f else minScale
            val ySettled = abs(tY - y) <= 0.08f && abs(yVel) <= 0.25f
            val aSettled = abs(tA - a) <= 0.001f && abs(aVel) <= 0.005f
            val sSettled = abs(tS - s) <= 0.0008f && abs(sVel) <= 0.004f
            if (ySettled && aSettled && sSettled && launchAfterNanos == 0L) {
                if (y != tY) {
                    y = tY
                    yDpPos.floatValue = y
                }
                if (a != tA) {
                    a = tA
                    alphaPos.floatValue = a
                }
                if (s != tS) {
                    s = tS
                    scalePos.floatValue = s
                }
                yVel = 0f
                aVel = 0f
                sVel = 0f
                prevVisible = tA > 0.5f
                lastNanos = 0L
                snapshotFlow { progressProvider() }.first { nextRaw ->
                    if (nextRaw < -0.5f) {
                        true
                    } else {
                        val (nY, nA) = targetYAndAlpha(nextRaw)
                        val nS = if (nA > 0.5f) 1f else minScale
                        abs(nY - y) > 0.08f || abs(nA - a) > 0.001f || abs(nS - s) > 0.0008f
                    }
                }
                continue
            }

            withFrameNanos { frameNanos ->
                val frameRaw = progressProvider()
                if (frameRaw < -0.5f) {
                    y = -entryTravelDp
                    yVel = 0f
                    a = 0f
                    aVel = 0f
                    s = minScale
                    sVel = 0f
                    prevVisible = false
                        launchAfterNanos = 0L
                    yDpPos.floatValue = y
                    alphaPos.floatValue = 0f
                    scalePos.floatValue = minScale
                    lastNanos = 0L
                    return@withFrameNanos
                }

                val (liveY, liveA) = targetYAndAlpha(frameRaw)
                val nowVisible = liveA > 0.5f
                if (nowVisible != prevVisible) {
                    prevVisible = nowVisible
                    // Preserve ColorOS whip-wave stagger on fresh open/close, but skip mid-air
                    // hold when reversing tiles that are already in flight so interruption feels
                    // instantaneous with zero freeze.
                    val isMidAirInterrupt =
                        (nowVisible && a > 0.02f) || (!nowVisible && a < 0.98f)
                    val delayNs =
                        if (isMidAirInterrupt) 0L
                        else if (nowVisible) enterDelayNanos
                        else exitDelayNanos
                    launchAfterNanos = if (delayNs > 0L) frameNanos + delayNs else 0L
                }

                val dt =
                    if (lastNanos == 0L) {
                        1f / 120f
                    } else {
                        ((frameNanos - lastNanos) * 1e-9f).coerceIn(0.001f, 0.032f)
                    }
                lastNanos = frameNanos

                if (launchAfterNanos > 0L) {
                    if (frameNanos < launchAfterNanos) {
                        // Waiting for this row's whip-wave turn: keep crisp hold until launch
                        return@withFrameNanos
                    } else {
                        launchAfterNanos = 0L
                    }
                }

                val liveS = if (nowVisible) 1f else minScale
                val isDismissing = !nowVisible
                val isMovingUp = liveY < y
                val ky =
                    when {
                        isDismissing -> dismissYStiffness
                        isMovingUp -> recoilStiffness
                        else -> whipDownStiffness
                    }
                val zetaY =
                    when {
                        isDismissing -> 0.92f
                        isMovingUp -> 0.85f
                        else -> 0.69f
                    }
                val cy = 2f * zetaY * sqrt(ky)

                val ks = if (isDismissing) scaleOutStiffness else scaleInStiffness
                val zetaS = if (isDismissing) 0.94f else 0.76f
                val cs = 2f * zetaS * sqrt(ks)

                val ka = if (liveA < a) alphaOutStiffness else alphaInStiffness
                val ca = 2f * 0.98f * sqrt(ka)

                val subDt = dt * 0.5f
                repeat(2) {
                    val yAcc = (liveY - y) * ky - yVel * cy
                    yVel += yAcc * subDt
                    y += yVel * subDt

                    val sAcc = (liveS - s) * ks - sVel * cs
                    sVel += sAcc * subDt
                    s += sVel * subDt

                    val aAcc = (liveA - a) * ka - aVel * ca
                    aVel += aAcc * subDt
                    a += aVel * subDt
                }
                yDpPos.floatValue = y
                scalePos.floatValue = s.coerceIn(minScale * 0.92f, 1.04f)
                alphaPos.floatValue = a.coerceIn(0f, 1f)
            }
        }
    }

    return this.graphicsLayer {
        transformOrigin = TransformOrigin.Center
        // Synchronous draw-phase guard: if closed/idle or freshly starting below 72dp before
        // LaunchedEffect ticks its next frame, NEVER render a stale frame at the old position!
        val rawNow = progressProvider()
        if (rawNow < -0.5f) {
            scaleX = minScale
            scaleY = minScale
            translationY = -entryTravelDp.dp.toPx()
            alpha = 0f
        } else {
            val sc = scalePos.floatValue
            scaleX = sc
            scaleY = sc
            translationY = yDpPos.floatValue.dp.toPx()
            val rawA = ((alphaPos.floatValue - 0.05f) / 0.95f).coerceIn(0f, 1f)
            alpha = rawA * rawA * (3f - 2f * rawA)
        }
    }
}

/**
 * Displays a grid of tiles with an optional reveal animation.
 *
 * @param enableRevealEffect If `true`, the tiles will animate using the reveal animation.
 */
@Composable
fun ContentScope.TileGrid(
    viewModel: TileGridViewModel,
    modifier: Modifier = Modifier,
    listening: () -> Boolean = { true },
    enableRevealEffect: Boolean = false,
) {
    val tiles = viewModel.tileViewModels
    with(viewModel.gridLayout) {
        TileGrid(
            tiles = tiles,
            modifier = modifier,
            listening = listening,
            enableRevealEffect = enableRevealEffect,
        )
    }
}


class QsModularWidgetRenderers(
    val renderWidget: @Composable (id: String, colSpan: Int, rowSpan: Int, modifier: Modifier) -> Unit,
)

val LocalQsModularWidgetRenderers = compositionLocalOf<QsModularWidgetRenderers?> { null }


