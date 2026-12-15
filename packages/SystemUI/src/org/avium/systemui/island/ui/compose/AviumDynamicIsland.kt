/*
 * Copyright (C) 2026 The AviumUI Project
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

package org.avium.systemui.island.ui.compose

import android.graphics.Rect
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader as AndroidShader
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.internal.R as InternalR
import com.android.systemui.media.remedia.ui.compose.Media
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.avium.systemui.island.domain.AviumIslandInteractor
import org.avium.systemui.island.model.CutoutGeometry
import org.avium.systemui.island.model.IslandAnchorEdge
import org.avium.systemui.island.model.IslandChipMode
import org.avium.systemui.island.model.IslandItem
import org.avium.systemui.island.model.IslandLaunchOrigin
import org.avium.systemui.island.model.IslandTemplateStyle
import org.avium.systemui.island.model.IslandUiState
import org.avium.systemui.island.ui.window.AviumIslandStatusBarClearance

private val IslandBlack = Color(0xFF050507)

private fun buildContentBlurEffect(blurPx: Float): ComposeRenderEffect? {
    val q = (blurPx * 2f).roundToInt() / 2f
    if (q < 0.6f) return null
    return AndroidRenderEffect.createBlurEffect(q, q, AndroidShader.TileMode.DECAL)
        .asComposeRenderEffect()
}

/**
 * Optical focus-in / defocus-out curve for island content (icons, album art, waveforms, lyrics):
 * - On expansion (0 -> 1): uses a critically damped trailing spring (stiffness=145f) so the blur
 *   stays unmistakably visible even after alpha rises, focusing cleanly to 0dp right as the
 *   capsule/droplet spring settles (~220ms).
 * - On contraction (1 -> 0): immediately clamps via min(clamped, focusProgress) and pulls
 *   focusProgress down fast (stiffness=820f) so content blurs out synchronously with shrinking
 *   and reaches 0 before any mid-switch swap!
 * - At rest (clamped == 1f & focusProgress >= 0.96f): returns 0f so RenderEffect is null (0 GPU cost).
 */
@Composable
private fun rememberOpticalFocusBlurPx(
    rawReveal: Float,
    maxBlurPx: Float,
    focusStiffness: Float = 420f,
): Float {
    val clamped = rawReveal.coerceIn(0f, 1f)
    var prevReveal by remember { mutableStateOf(clamped) }
    val isDefocusing = clamped < prevReveal - 0.004f || clamped < 0.05f
    SideEffect { prevReveal = clamped }
    val focusProgress by
        animateFloatAsState(
            targetValue = clamped,
            animationSpec =
                if (isDefocusing) {
                    spring(dampingRatio = 1.0f, stiffness = 900f)
                } else {
                    spring(dampingRatio = 1.0f, stiffness = focusStiffness)
                },
            label = "opticalFocus",
        )
    val effectiveFocus = min(clamped, focusProgress)
    val clearFrac = (effectiveFocus / 0.92f).coerceIn(0f, 1f)
    return (1f - clearFrac) * maxBlurPx
}
private val IslandCompactRim = Color(0x2BFFFFFF)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AviumDynamicIslandOverlay(
    interactor: AviumIslandInteractor,
    cutoutGeometry: CutoutGeometry,
    onTouchableBoundsChanged: (List<Rect>) -> Unit,
) {
    val state by interactor.uiState.collectAsState()
    val spectrumLevels by interactor.audioSpectrumLevels.collectAsState()

    // Non-rotating physical-space orientation transition choreography:
    // Because AviumIslandWindowRootView carries PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY
    // (excluded from DisplayContent's rotating screenshot & seamlessly counter-rotated by
    // AsyncRotationController), the island NEVER rotates with the underlying app!
    // Phase 1 (activeRotationExiting = true, 220ms): synchronously counter-rotate the outgoing
    // orientation by (oldRot - newRot) around its camera center and translate it directly onto the
    // new physical camera punch-hole so it stays 100% pinned at the exact same physical pixels on
    // the glass while contracting cleanly into the camera dot!
    // Phase 2 (after 220ms): switch key(committedCutout.anchorEdge, committedCutout.displayRotation)
    // to mount fresh at rotationZ = 0° and bloom elastically straight out of the physical camera hole!
    var committedCutout by remember { mutableStateOf(cutoutGeometry) }
    var isOrientationExiting by remember { mutableStateOf(false) }

    val isPendingRotation =
        cutoutGeometry.displayRotation != committedCutout.displayRotation ||
            cutoutGeometry.anchorEdge != committedCutout.anchorEdge
    val activeRotationExiting =
        isOrientationExiting || (isPendingRotation && state.isVisible)

    LaunchedEffect(cutoutGeometry.displayRotation, cutoutGeometry.anchorEdge) {
        if (cutoutGeometry.displayRotation != committedCutout.displayRotation ||
            cutoutGeometry.anchorEdge != committedCutout.anchorEdge
        ) {
            if (state.isVisible) {
                isOrientationExiting = true
                delay(285L)
            }
            committedCutout = cutoutGeometry
            isOrientationExiting = false
        }
    }
    if (!activeRotationExiting &&
        cutoutGeometry.displayRotation == committedCutout.displayRotation &&
        cutoutGeometry.anchorEdge == committedCutout.anchorEdge
    ) {
        committedCutout = cutoutGeometry
    }

    Box(
        modifier =
            Modifier.fillMaxSize().graphicsLayer {
                clip = false
                if (activeRotationExiting) {
                    val deltaDeg =
                        when ((committedCutout.displayRotation - cutoutGeometry.displayRotation + 4) % 4) {
                            1 -> 90f
                            2 -> 180f
                            3 -> -90f
                            else -> 0f
                        }
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    transformOrigin =
                        TransformOrigin(
                            committedCutout.centerX / w,
                            committedCutout.centerY / h,
                        )
                    translationX = cutoutGeometry.centerX - committedCutout.centerX
                    translationY = cutoutGeometry.centerY - committedCutout.centerY
                    rotationZ = deltaDeg
                } else {
                    transformOrigin = TransformOrigin.Center
                    translationX = 0f
                    translationY = 0f
                    rotationZ = 0f
                }
            }
    ) {
        key(committedCutout.anchorEdge, committedCutout.displayRotation) {
            val rawWantLyric =
                !committedCutout.isVertical && state.hasActiveLyricMode && !activeRotationExiting
            var lastLyricState by remember { mutableStateOf<IslandUiState?>(null) }
            var lyricLayerMounted by remember { mutableStateOf(false) }

            var wasExpanded by remember { mutableStateOf(state.isExpanded) }
            var wasNormalCompactVisible by remember {
                mutableStateOf(!rawWantLyric && state.isVisible && !state.isExpanded)
            }
            var isCollapsingExpandedToLyric by remember { mutableStateOf(false) }
            var isContractingCompactToLyric by remember { mutableStateOf(false) }
            var isContractingLyricToExpand by remember { mutableStateOf(false) }
            var delayLyricBloomDuringCollapse by remember { mutableStateOf(false) }
            var seedNormalFromHandoff by remember { mutableStateOf(false) }
            var seedLyricFromHandoff by remember { mutableStateOf(false) }

            if (!state.isVisible) {
                seedNormalFromHandoff = false
                seedLyricFromHandoff = false
            }

            if (state.isExpanded) {
                if (!wasExpanded && lyricLayerMounted && !isContractingLyricToExpand) {
                    // Lyric Mode -> Expanded Card: contract lyric capsule & droplets into the
                    // exact 1:1 handoff circle FIRST (170ms), then continuously bloom expanded card!
                    isContractingLyricToExpand = true
                    seedNormalFromHandoff = true
                }
                wasExpanded = true
                wasNormalCompactVisible = false
                isCollapsingExpandedToLyric = false
                isContractingCompactToLyric = false
                delayLyricBloomDuringCollapse = false
            } else if (wasExpanded && rawWantLyric) {
                // Expanded Card -> Lyric Mode: contract solid opaque card straight into the exact
                // 1:1 handoff circle (195ms), then continuously bloom Lyric Mode from that same circle!
                wasExpanded = false
                wasNormalCompactVisible = false
                isCollapsingExpandedToLyric = true
                isContractingCompactToLyric = false
                isContractingLyricToExpand = false
                delayLyricBloomDuringCollapse = true
                seedLyricFromHandoff = true
            } else if (wasNormalCompactVisible && rawWantLyric) {
                // Normal Compact Capsule -> Lyric Mode: contract into exact 1:1 handoff circle (175ms),
                // then continuously bloom Lyric Mode from that exact same circle!
                wasNormalCompactVisible = false
                isContractingCompactToLyric = true
                isContractingLyricToExpand = false
                delayLyricBloomDuringCollapse = true
                seedLyricFromHandoff = true
            } else if (!rawWantLyric) {
                wasExpanded = false
                isCollapsingExpandedToLyric = false
                isContractingCompactToLyric = false
                isContractingLyricToExpand = false
                delayLyricBloomDuringCollapse = false
                wasNormalCompactVisible =
                    state.isVisible && !state.isDismissingExpanded && !lyricLayerMounted
            } else {
                isContractingLyricToExpand = false
            }

            LaunchedEffect(isCollapsingExpandedToLyric) {
                if (isCollapsingExpandedToLyric) {
                    delay(195L)
                    delayLyricBloomDuringCollapse = false
                    isCollapsingExpandedToLyric = false
                }
            }

            LaunchedEffect(isContractingCompactToLyric) {
                if (isContractingCompactToLyric) {
                    delay(175L)
                    delayLyricBloomDuringCollapse = false
                    isContractingCompactToLyric = false
                }
            }

            LaunchedEffect(isContractingLyricToExpand) {
                if (isContractingLyricToExpand) {
                    delay(170L)
                    lyricLayerMounted = false
                    isContractingLyricToExpand = false
                }
            }

            val wantLyricMode = rawWantLyric && !delayLyricBloomDuringCollapse
            val keepLyricOpaqueOnExit =
                state.isVisible && !activeRotationExiting && !state.isDismissingExpanded
            if (wantLyricMode) {
                lastLyricState = state
                lyricLayerMounted = true
                seedNormalFromHandoff = false
            } else if (lyricLayerMounted && keepLyricOpaqueOnExit) {
                seedNormalFromHandoff = true
            }
            LaunchedEffect(wantLyricMode, keepLyricOpaqueOnExit) {
                if (!wantLyricMode && lyricLayerMounted && !isContractingLyricToExpand) {
                    delay(if (keepLyricOpaqueOnExit) 175L else 520L)
                    lyricLayerMounted = false
                }
            }

            if (lyricLayerMounted) {
                val lyricRenderState = if (wantLyricMode) state else (lastLyricState ?: state)
                AviumLyricBigCapsuleOverlayContent(
                    interactor = interactor,
                    state = lyricRenderState,
                    spectrumLevels = spectrumLevels,
                    cutoutGeometry = committedCutout,
                    isExiting = !wantLyricMode,
                    keepOpaqueOnExit = keepLyricOpaqueOnExit,
                    seedFromHandoffCircle = seedLyricFromHandoff,
                    onTouchableBoundsChanged = { rects ->
                        if (wantLyricMode) {
                            onTouchableBoundsChanged(rects)
                        } else if (!state.isExpanded && !isCollapsingExpandedToLyric) {
                            onTouchableBoundsChanged(emptyList())
                        }
                    },
                )
            }
            val showNormalOverlay =
                !isContractingLyricToExpand &&
                    (isCollapsingExpandedToLyric ||
                        isContractingCompactToLyric ||
                        (!wantLyricMode && (!lyricLayerMounted || state.isExpanded)))
            if (showNormalOverlay) {
                AviumDynamicIslandOverlayContent(
                    interactor = interactor,
                    state = state,
                    spectrumLevels = spectrumLevels,
                    cutoutGeometry = committedCutout,
                    isOrientationExiting = activeRotationExiting,
                    isExitingToLyric = isContractingCompactToLyric,
                    isCollapsingToLyric = isCollapsingExpandedToLyric,
                    seedFromHandoffCircle = seedNormalFromHandoff,
                    onTouchableBoundsChanged = { rects ->
                        if (!wantLyricMode && !isContractingCompactToLyric && !isCollapsingExpandedToLyric) {
                            onTouchableBoundsChanged(rects)
                        }
                    },
                )
            }
        }
    }
}

/**
 * Pure Left Lyric Big Capsule Overlay:
 * - Hero Mode ("歌词 · 球 · 球"): Big black capsule spans from left margin (covering clock) across
 *   and concentrically wrapping the camera right edge, with up to 2 circular activity droplets on
 *   the right. Tap lyric capsule to peek left clock for 3s; long-press to open music card.
 * - Split Mode ("歌词 · 胶囊 · 球"): Left lyric capsule shortens gracefully while center capsule
 *   centers on the physical punch-hole with left wing strictly capped at <=50% of the left span
 *   (50/50 split max cap, auto-marquee if overflowing), and strictly at most 1 circular droplet
 *   on the right. Tap any droplet or swipe left/right to switch fluidly.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AviumLyricBigCapsuleOverlayContent(
    interactor: AviumIslandInteractor,
    state: IslandUiState,
    spectrumLevels: FloatArray,
    cutoutGeometry: CutoutGeometry,
    isExiting: Boolean,
    keepOpaqueOnExit: Boolean = false,
    seedFromHandoffCircle: Boolean = false,
    onTouchableBoundsChanged: (List<Rect>) -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val dp = { v: Float -> with(density) { v.dp.toPx() } }

    // 2-stage entrance: 0 -> Circle (stage 1) -> Elongated Lyric Pill (stage 2)
    // When arriving from an active handoff (already a 35.5dp circle), start at stage 1 directly!
    var lyricStage by remember { mutableIntStateOf(if (seedFromHandoffCircle) 1 else 0) }
    LaunchedEffect(Unit) {
        if (lyricStage == 0) {
            withFrameNanos { }
            lyricStage = 1
            delay(95L)
            lyricStage = 2
        } else {
            withFrameNanos { }
            lyricStage = 2
        }
    }
    val entered = lyricStage >= 2



    val terminalSbBounds by AviumIslandStatusBarClearance.terminalBounds.collectAsState()
    val terminalGapPx = dp(10f)
    val fallbackRightLimitPx = cutoutGeometry.screenWidthPx - dp(58f)
    val rightSafeLimitPx =
        if (terminalSbBounds.batteryLeftPx > cutoutGeometry.centerX + dp(48f)) {
            max(terminalSbBounds.batteryLeftPx - terminalGapPx, cutoutGeometry.screenWidthPx - dp(72f))
        } else {
            fallbackRightLimitPx
        }

    val pillHeightPx =
        ceil(
            max(
                if (cutoutGeometry.hasCenterTopCutout) cutoutGeometry.holeRect.height() + dp(13.5f)
                else 0f,
                dp(35.5f),
            )
        )
    val pillTopPx = (cutoutGeometry.centerY - pillHeightPx * 0.5f).coerceAtLeast(dp(3.5f))
    val holeWidthPx =
        if (cutoutGeometry.hasCenterTopCutout) ceil(cutoutGeometry.holeRect.width()) else ceil(dp(8f))
    val holeLeftPx =
        if (cutoutGeometry.hasCenterTopCutout) cutoutGeometry.holeRect.left
        else cutoutGeometry.centerX - holeWidthPx * 0.5f
    val holeRightPx =
        if (cutoutGeometry.hasCenterTopCutout) cutoutGeometry.holeRect.right
        else cutoutGeometry.centerX + holeWidthPx * 0.5f

    val leftMarginPx = dp(10f)
    val pillGapPx = dp(5.5f)
    val dropletGapPx = dp(5.0f)
    val dropletSizePx = pillHeightPx
    val leftHalfSpanPx = (holeLeftPx - leftMarginPx).coerceAtLeast(dp(80f))
    // Strict 50/50 cap: Center capsule left wing can be short, NEVER > 50% of (leftHalfSpan - gap)
    val maxCenterLeftWingPx = floor((leftHalfSpanPx - pillGapPx) * 0.5f).coerceAtLeast(dp(38f))

    val targetCenter = state.lyricCenterItem
    val targetD1 = state.lyricDroplet1
    val targetD2 = if (targetCenter == null) state.lyricDroplet2 else null

    // 2-phase Liquid Contract-then-Swap-then-Bloom choreography for Lyric Mode:
    // Matches the main Dynamic Island's signature animation so swapping center capsules
    // or cycling droplets NEVER snaps icons abruptly!
    var committedCenter by remember { mutableStateOf(targetCenter) }
    var committedD1 by remember { mutableStateOf(targetD1) }
    var committedD2 by remember { mutableStateOf(targetD2) }

    val isCenterSwapping =
        entered &&
            !isExiting &&
            committedCenter != null &&
            targetCenter != null &&
            committedCenter!!.key != targetCenter.key

    // Fix C: If an incoming droplet item was ALREADY visibly sitting in the adjacent droplet
    // slot (e.g. Hero <-> Split promotion/demotion or D1 departing while D2 slides into D1),
    // glide it smoothly in place instead of shrinking and re-popping!
    val isD1Swapping =
        entered &&
            !isExiting &&
            !isCenterSwapping &&
            committedD1 != null &&
            targetD1 != null &&
            committedD1!!.key != targetD1.key &&
            targetD1.key != committedD2?.key &&
            targetD1.key != committedCenter?.key

    val isD2Swapping =
        entered &&
            !isExiting &&
            !isCenterSwapping &&
            committedD2 != null &&
            targetD2 != null &&
            committedD2!!.key != targetD2.key &&
            targetD2.key != committedD1?.key

    if (!entered || isExiting) {
        // Keep last committed items during exit shrink
    } else if (!isCenterSwapping) {
        committedCenter = targetCenter
        if (!isD1Swapping) {
            committedD1 = targetD1
        }
        if (!isD2Swapping) {
            committedD2 = targetD2
        }
    }

    LaunchedEffect(targetCenter?.key, isCenterSwapping, entered, isExiting) {
        if (isCenterSwapping) {
            delay(175L)
            if (entered && !isExiting) {
                committedCenter = state.lyricCenterItem
                committedD1 = state.lyricDroplet1
                committedD2 = if (state.lyricCenterItem == null) state.lyricDroplet2 else null
            }
        }
    }

    LaunchedEffect(targetD1?.key, isD1Swapping, entered, isExiting) {
        if (isD1Swapping) {
            delay(165L)
            if (entered && !isExiting && !isCenterSwapping) {
                committedD1 = state.lyricDroplet1
            }
        }
    }

    LaunchedEffect(targetD2?.key, isD2Swapping, entered, isExiting) {
        if (isD2Swapping) {
            delay(165L)
            if (entered && !isExiting && !isCenterSwapping) {
                committedD2 = if (state.lyricCenterItem == null) state.lyricDroplet2 else null
            }
        }
    }

    val centerItem = if (isCenterSwapping) committedCenter else targetCenter
    val isSplitMode = centerItem != null
    val droplet1Item = if (isCenterSwapping || isD1Swapping) committedD1 else targetD1
    val droplet2Item =
        if (isSplitMode) null
        else if (isCenterSwapping || isD2Swapping) committedD2
        else targetD2

    var lastCenterItem by remember { mutableStateOf<IslandItem?>(null) }
    if (centerItem != null) lastCenterItem = centerItem
    var lastDroplet1 by remember { mutableStateOf<IslandItem?>(null) }
    if (droplet1Item != null) lastDroplet1 = droplet1Item
    var lastDroplet2 by remember { mutableStateOf<IslandItem?>(null) }
    if (droplet2Item != null) lastDroplet2 = droplet2Item

    val textMeasurer = rememberTextMeasurer()
    val centerMeasure =
        if (centerItem != null) {
            measureCompactRightContentSync(
                item = centerItem,
                hasTrailingDroplet = droplet1Item != null,
                cutout = cutoutGeometry,
                leftSafeLimitPx = holeLeftPx - maxCenterLeftWingPx,
                rightSafeLimitPx = rightSafeLimitPx,
                density = density,
                textMeasurer = textMeasurer,
            )
        } else {
            null
        }
    val centerGlyphBitmap =
        remember(centerItem?.largeBitmap, centerItem?.smallIcon, centerItem?.style) {
            val ci = centerItem ?: return@remember null
            if (ci.style == IslandTemplateStyle.MEDIA || ci.style == IslandTemplateStyle.CALL) {
                ci.largeBitmap ?: drawableToBitmapCached(ci.smallIcon, 96)
            } else {
                drawableToBitmapCached(ci.smallIcon, 96)
            }
        }
    val centerGlyphMetrics =
        remember(centerGlyphBitmap) {
            IslandOpticalRules.analyzeGlyphOpticalMetrics(centerGlyphBitmap)
        }
    val centerSpec =
        if (centerItem != null && centerMeasure != null) {
            IslandOpticalRules.computeSymmetricCapsule(
                item = centerItem,
                cutout = cutoutGeometry,
                density = density.density,
                fontScale = density.fontScale,
                rawRightContentWidthPx = centerMeasure.widthPx,
                effectiveTextSp = centerMeasure.fontSizeSp.value,
                glyphMetrics = centerGlyphMetrics,
                leftSafeLimitPx = holeLeftPx - maxCenterLeftWingPx,
                rightSafeLimitPx = rightSafeLimitPx,
                reserveTrailingDroplet = droplet1Item != null,
                allowSmartLeftSwap = false,
            )
        } else {
            null
        }
    var lastCenterSpec by remember { mutableStateOf<IslandOpticalRules.SymmetricCapsuleSpec?>(null) }
    if (centerSpec != null) lastCenterSpec = centerSpec
    var lastCenterMeasure by remember { mutableStateOf<SyncRightMeasureResult?>(null) }
    if (centerMeasure != null) lastCenterMeasure = centerMeasure

    val heroRightPx = holeRightPx + dp(10f)
    val isPeekingClock = state.isPeekingClock && !isSplitMode

    // 2-stage 1->0 exit (or peek clock): Lyric Pill -> 1:1 Circle (stage 1) -> 0px inside lens (stage 2)
    val isShrinkingLyricToZero = (isExiting && !keepOpaqueOnExit) || isPeekingClock
    var lyricZeroExitStage by remember { mutableIntStateOf(if (isShrinkingLyricToZero) 2 else 0) }
    if (!isShrinkingLyricToZero) {
        lyricZeroExitStage = 0
    } else if (lyricZeroExitStage == 0) {
        lyricZeroExitStage = 1
    }

    val handoffCirclePx = max(holeWidthPx, pillHeightPx)
    val physicalHoleW = 0f
    val physicalHoleH = 0f
    val lensMaskDiameterPx =
        if (cutoutGeometry.hasCenterTopCutout) min(holeWidthPx, cutoutGeometry.holeRect.height())
        else dp(20f)

    val targetLyricLeftPx: Float
    val targetLyricTopPx: Float
    val targetLyricWidthPx: Float
    val targetLyricHeightPx: Float
    val targetCenterLeftPx: Float
    val targetCenterWidthPx: Float
    val targetD1LeftPx: Float
    val showD1: Boolean
    val targetD2LeftPx: Float
    val showD2: Boolean

    if (!entered || isExiting) {
        val useCircle =
            (lyricStage == 1 && !isExiting) ||
                (isExiting && keepOpaqueOnExit) ||
                (isExiting && !keepOpaqueOnExit && lyricZeroExitStage == 1)
        val seedW = if (useCircle) handoffCirclePx else physicalHoleW
        val seedH = if (useCircle) handoffCirclePx else physicalHoleH
        targetLyricLeftPx = cutoutGeometry.centerX - seedW * 0.5f
        targetLyricTopPx = cutoutGeometry.centerY - seedH * 0.5f
        targetLyricWidthPx = seedW
        targetLyricHeightPx = seedH
        val centerExitW = if (useCircle) handoffCirclePx else physicalHoleW
        targetCenterLeftPx = cutoutGeometry.centerX - centerExitW * 0.5f
        targetCenterWidthPx = centerExitW
        targetD1LeftPx = cutoutGeometry.centerX - dropletSizePx * 0.5f
        showD1 = false
        targetD2LeftPx = cutoutGeometry.centerX - dropletSizePx * 0.5f
        showD2 = false
    } else if (!isSplitMode) {
        // Hero Mode: "歌词 · 球 · 球"
        if (isPeekingClock) {
            val peekSize = if (lyricZeroExitStage == 1) handoffCirclePx else physicalHoleW
            targetLyricLeftPx = cutoutGeometry.centerX - peekSize * 0.5f
            targetLyricTopPx = cutoutGeometry.centerY - peekSize * 0.5f
            targetLyricWidthPx = peekSize
            targetLyricHeightPx = peekSize
        } else {
            targetLyricLeftPx = leftMarginPx
            targetLyricTopPx = pillTopPx
            targetLyricWidthPx = (heroRightPx - leftMarginPx).coerceAtLeast(dp(110f))
            targetLyricHeightPx = pillHeightPx
        }
        val heroSeedCenterW = if (isPeekingClock) physicalHoleW else handoffCirclePx
        targetCenterLeftPx = cutoutGeometry.centerX - heroSeedCenterW * 0.5f
        targetCenterWidthPx = heroSeedCenterW

        targetD1LeftPx = heroRightPx + pillGapPx
        showD1 =
            !isD1Swapping &&
                droplet1Item != null &&
                (targetD1LeftPx + dropletSizePx <= rightSafeLimitPx + dp(6f))
        targetD2LeftPx = targetD1LeftPx + dropletSizePx + dropletGapPx
        showD2 =
            !isD2Swapping &&
                droplet1Item != null &&
                droplet2Item != null &&
                (targetD2LeftPx + dropletSizePx <= rightSafeLimitPx + dp(6f))
    } else if (isCenterSwapping) {
        // Phase 1 of Split Switch: contract center capsule cleanly into pure-black 1:1 punch-hole circle
        val cSpec = centerSpec!!
        targetCenterLeftPx = cutoutGeometry.centerX - handoffCirclePx * 0.5f
        targetCenterWidthPx = handoffCirclePx

        targetLyricLeftPx = leftMarginPx
        targetLyricTopPx = pillTopPx
        targetLyricWidthPx = (cSpec.pillLeftPx - leftMarginPx - pillGapPx).coerceAtLeast(dp(64f))
        targetLyricHeightPx = pillHeightPx

        targetD1LeftPx = cutoutGeometry.centerX - dropletSizePx * 0.5f
        showD1 = false
        targetD2LeftPx = targetD1LeftPx
        showD2 = false
    } else {
        // Split Mode: "歌词 · 胶囊 · 球" (center left wing strictly <= 50% leftHalfSpan!)
        val cSpec = centerSpec!!
        targetCenterLeftPx = cSpec.pillLeftPx
        targetCenterWidthPx = cSpec.pillWidthPx

        targetLyricLeftPx = leftMarginPx
        targetLyricTopPx = pillTopPx
        targetLyricWidthPx = (targetCenterLeftPx - leftMarginPx - pillGapPx).coerceAtLeast(dp(64f))
        targetLyricHeightPx = pillHeightPx

        targetD1LeftPx = targetCenterLeftPx + targetCenterWidthPx + pillGapPx
        showD1 =
            !isD1Swapping &&
                droplet1Item != null &&
                (targetD1LeftPx + dropletSizePx <= rightSafeLimitPx + dp(6f))
        targetD2LeftPx = targetD1LeftPx
        showD2 = false
    }

    val layoutSpring =
        if (isExiting && keepOpaqueOnExit) {
            spring<Float>(dampingRatio = 0.94f, stiffness = 820f)
        } else if (isExiting || isPeekingClock) {
            spring<Float>(dampingRatio = 1.0f, stiffness = 720f)
        } else {
            spring<Float>(dampingRatio = 0.78f, stiffness = 400f)
        }
    val centerSpring =
        if (isExiting || isCenterSwapping || !isSplitMode) {
            spring<Float>(dampingRatio = 1.0f, stiffness = 780f)
        } else {
            spring<Float>(dampingRatio = 0.72f, stiffness = 360f)
        }

    val animLyricLeftPx by animateFloatAsState(targetLyricLeftPx, layoutSpring, label = "lyricX")
    val animLyricTopPx by animateFloatAsState(targetLyricTopPx, layoutSpring, label = "lyricY")
    val animLyricWidthPx by animateFloatAsState(targetLyricWidthPx, layoutSpring, label = "lyricW")
    val animLyricHeightPx by animateFloatAsState(targetLyricHeightPx, layoutSpring, label = "lyricH")

    val animCenterLeftPx by animateFloatAsState(targetCenterLeftPx, centerSpring, label = "lyricCenterX")
    val animCenterWidthPx by animateFloatAsState(targetCenterWidthPx, centerSpring, label = "lyricCenterW")

    val latestLyricW by rememberUpdatedState(animLyricWidthPx)
    val latestLyricH by rememberUpdatedState(animLyricHeightPx)
    val latestCenterW by rememberUpdatedState(animCenterWidthPx)
    val latestLyricCircle by rememberUpdatedState(handoffCirclePx)
    LaunchedEffect(isShrinkingLyricToZero) {
        if (isShrinkingLyricToZero && lyricZeroExitStage == 1) {
            val startMs = SystemClock.uptimeMillis()
            withTimeoutOrNull(420L) {
                snapshotFlow {
                    val threshold = latestLyricCircle * 1.18f
                    max(latestLyricW, latestLyricH) <= threshold && latestCenterW <= threshold
                }.first { it }
            }
            val elapsed = SystemClock.uptimeMillis() - startMs
            if (elapsed < 95L) {
                delay(95L - elapsed)
            }
            lyricZeroExitStage = 2
        } else if (!isShrinkingLyricToZero) {
            lyricZeroExitStage = 0
        }
    }

    // StatusBar Clearance: hides left clock & overlapped status icons cleanly; restores clock during 3s peek!
    val clearancePadPx = dp(6f)
    val reservedLeftPx: Int
    val reservedRightPx: Int
    if (!entered || isExiting) {
        reservedLeftPx = 0
        reservedRightPx = 0
    } else if (isPeekingClock) {
        if (showD1) {
            val rightEdge = if (showD2) targetD2LeftPx + dropletSizePx else targetD1LeftPx + dropletSizePx
            reservedLeftPx = (holeLeftPx - clearancePadPx).roundToInt().coerceAtLeast(0)
            reservedRightPx =
                (rightEdge + clearancePadPx).roundToInt().coerceAtMost(cutoutGeometry.screenWidthPx.roundToInt())
        } else {
            reservedLeftPx = 0
            reservedRightPx = 0
        }
    } else {
        reservedLeftPx = (leftMarginPx - clearancePadPx).roundToInt().coerceAtLeast(0)
        val rightmostEdge =
            when {
                showD2 -> targetD2LeftPx + dropletSizePx
                showD1 -> targetD1LeftPx + dropletSizePx
                isSplitMode -> targetCenterLeftPx + targetCenterWidthPx
                else -> heroRightPx
            }
        reservedRightPx =
            (rightmostEdge + clearancePadPx).roundToInt().coerceAtMost(cutoutGeometry.screenWidthPx.roundToInt())
    }
    LaunchedEffect(reservedLeftPx, reservedRightPx) {
        AviumIslandStatusBarClearance.updateReservedSpan(reservedLeftPx, reservedRightPx)
    }
    DisposableEffect(Unit) {
        onDispose {
            AviumIslandStatusBarClearance.updateReservedSpan(0, 0)
        }
    }

    // Touchable bounds for all visible lyric-mode pills
    val touchPadPx = dp(4f)
    LaunchedEffect(
        entered,
        isPeekingClock,
        isSplitMode,
        targetLyricLeftPx,
        targetLyricWidthPx,
        targetCenterLeftPx,
        targetCenterWidthPx,
        showD1,
        targetD1LeftPx,
        showD2,
        targetD2LeftPx,
        pillTopPx,
        pillHeightPx,
    ) {
        val rects = ArrayList<Rect>(4)
        if (entered) {
            if (!isPeekingClock) {
                rects.add(
                    Rect(
                        (targetLyricLeftPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (pillTopPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (targetLyricLeftPx + targetLyricWidthPx + touchPadPx).roundToInt(),
                        (pillTopPx + pillHeightPx + touchPadPx).roundToInt(),
                    )
                )
            }
            if (isSplitMode) {
                rects.add(
                    Rect(
                        (targetCenterLeftPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (pillTopPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (targetCenterLeftPx + targetCenterWidthPx + touchPadPx).roundToInt(),
                        (pillTopPx + pillHeightPx + touchPadPx).roundToInt(),
                    )
                )
            }
            if (showD1) {
                rects.add(
                    Rect(
                        (targetD1LeftPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (pillTopPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (targetD1LeftPx + dropletSizePx + touchPadPx).roundToInt(),
                        (pillTopPx + pillHeightPx + touchPadPx).roundToInt(),
                    )
                )
            }
            if (showD2) {
                rects.add(
                    Rect(
                        (targetD2LeftPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (pillTopPx - touchPadPx).roundToInt().coerceAtLeast(0),
                        (targetD2LeftPx + dropletSizePx + touchPadPx).roundToInt(),
                        (pillTopPx + pillHeightPx + touchPadPx).roundToInt(),
                    )
                )
            }
        }
        onTouchableBoundsChanged(rects)
    }

    val swipeThresholdPx = dp(24f)
    val pillHeightDp = with(density) { pillHeightPx.toDp() }
    val pillShape = RoundedCornerShape(pillHeightDp / 2)
    val lyricText = state.activeLyricText.orEmpty()
    val lyricStartPadDp = if (isSplitMode) 11.dp else 13.dp
    val lyricEndPadDp =
        if (isSplitMode) 11.dp
        else with(density) { ((heroRightPx - holeLeftPx) + dp(8f)).toDp() }

    // Live expansion progress of Lyric Capsule & Split Center Capsule (drives content blur/alpha + droplet budding!)
    val fullHeroLyricW = (heroRightPx - leftMarginPx).coerceAtLeast(dp(110f))
    val fullActiveLyricW =
        if (isSplitMode && centerSpec != null) {
            (centerSpec.pillLeftPx - leftMarginPx - pillGapPx).coerceAtLeast(dp(64f))
        } else {
            fullHeroLyricW
        }
    val lyricExpandProgress =
        ((animLyricWidthPx - handoffCirclePx) / max(1f, fullActiveLyricW - handoffCirclePx))
            .coerceIn(0f, 1f)
    // Track whether the lyric capsule has already completed its initial 0->1 open so that
    // resizing between Hero (~205dp) and Split (~106dp) stays 100% sharp (zero blur flash),
    // while 0->1 entrance and 1->0 / Lyric->Normal exit blur across the FULL capsule stretch!
    var lyricOpenedOnce by remember { mutableStateOf(false) }
    if (!entered || isExiting || isPeekingClock) {
        lyricOpenedOnce = false
    } else if (lyricExpandProgress >= 0.85f) {
        lyricOpenedOnce = true
    }
    val lyricTextRevealProgress =
        if (lyricOpenedOnce && entered && !isExiting && !isPeekingClock) 1f
        else lyricExpandProgress
    val centerFullW = (centerSpec ?: lastCenterSpec)?.pillWidthPx ?: handoffCirclePx
    val centerExpandProgress =
        ((animCenterWidthPx - handoffCirclePx) / max(1f, centerFullW - handoffCirclePx))
            .coerceIn(0f, 1f)

    // Cascading liquid split:
    // 1. Lyric (or Split Center) finishes ~72% of its elongation -> Droplet #1 splits out from its right end!
    // 2. Droplet #1 finishes ~65% of its split -> Droplet #2 splits out from BEHIND Droplet #1!
    // 3. Surviving droplets that were genuinely visible on the previous frame (prevVisibleDropletKeys)
    //    glide smoothly in place without retracting; any retracting/exiting droplet MUST wait for
    //    the full cascade again so droplets NEVER pop out early in mid-air during song switches!
    // Stores (item, lastRank, lastTargetLeftPx) so exiting droplets retain their exact rank (1 vs 2)
    // and resting position throughout retraction instead of falling back to the camera punch-hole!
    var dropletPool by remember {
        mutableStateOf<Map<String, Triple<IslandItem, Int, Float>>>(emptyMap())
    }
    var prevVisibleDropletKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var d1Budded by remember { mutableStateOf(false) }
    var d2Budded by remember { mutableStateOf(false) }
    var d1LiveLeftPx by remember { mutableStateOf(cutoutGeometry.centerX - dropletSizePx * 0.5f) }

    val hostRightEdgePx =
        if (isSplitMode) (animCenterLeftPx + animCenterWidthPx)
        else (animLyricLeftPx + animLyricWidthPx)
    val capsuleRightAnchorX =
        (hostRightEdgePx - dropletSizePx).coerceAtLeast(cutoutGeometry.centerX - dropletSizePx * 0.5f)

    val hostExpandForBud = if (isSplitMode) centerExpandProgress else lyricExpandProgress
    val canBudD1 = entered && !isExiting && !isCenterSwapping && showD1 && droplet1Item != null
    if (!canBudD1) {
        d1Budded = false
    } else if (
        hostExpandForBud >= 0.72f ||
            droplet1Item!!.key in prevVisibleDropletKeys ||
            isPeekingClock
    ) {
        d1Budded = true
    }

    // If D2 is the SAME surviving item already visible on screen (e.g. Split D1 -> Hero D2),
    // keep it visible so D1 smoothly pushes it into Hero D2 without shrinking or re-splitting!
    // If D2 is newly arriving or changed content, wait for D1 (>= 65% travel) and split out from BEHIND D1.
    val d2AlreadyVisible = droplet2Item != null && droplet2Item.key in prevVisibleDropletKeys
    val d1TravelFrac =
        ((d1LiveLeftPx - capsuleRightAnchorX) / max(1f, targetD1LeftPx - capsuleRightAnchorX))
            .coerceIn(0f, 1f)
    val canBudD2 =
        entered &&
            !isExiting &&
            !isCenterSwapping &&
            showD2 &&
            droplet2Item != null &&
            (d1Budded || d2AlreadyVisible)
    if (!canBudD2) {
        d2Budded = false
    } else if (d2AlreadyVisible || d1TravelFrac >= 0.65f) {
        d2Budded = true
    }

    // Identity-keyed droplet pool so surviving droplets glide smoothly between Slot #1 and Slot #2
    val activeDropletSpecs = LinkedHashMap<String, Triple<IslandItem, Float, Int>>(2)
    if (d2Budded && droplet2Item != null) {
        activeDropletSpecs[droplet2Item.key] = Triple(droplet2Item, targetD2LeftPx, 2)
    }
    if (d1Budded && droplet1Item != null) {
        activeDropletSpecs[droplet1Item.key] = Triple(droplet1Item, targetD1LeftPx, 1)
    }
    val mergedPool =
        LinkedHashMap<String, Triple<IslandItem, Int, Float>>(
            dropletPool.size + activeDropletSpecs.size
        )
    mergedPool.putAll(dropletPool)
    for ((k, spec) in activeDropletSpecs) {
        mergedPool[k] = Triple(spec.first, spec.third, spec.second)
    }
    if (mergedPool != dropletPool) {
        dropletPool = mergedPool
    }
    val activeDropletKeySet = if (isExiting) emptySet() else activeDropletSpecs.keys.toSet()
    SideEffect {
        if (prevVisibleDropletKeys != activeDropletKeySet) {
            prevVisibleDropletKeys = activeDropletKeySet
        }
    }
    LaunchedEffect(activeDropletKeySet, isExiting) {
        if (dropletPool.keys.any { it !in activeDropletKeySet }) {
            delay(230L)
            dropletPool = dropletPool.filterKeys { it in activeDropletKeySet }
        }
    }

    val hasActiveRank1 = !isExiting && activeDropletSpecs.values.any { it.third == 1 }
    val hasAnyRank1InPool = dropletPool.values.any { it.second == 1 }
    if (!hasAnyRank1InPool) {
        d1LiveLeftPx = capsuleRightAnchorX
    }
    // D2 ALWAYS anchors to D1's live position whenever D1 exists (entering, swapping, or exiting!),
    // or to the active Capsule's right edge when no D1 exists — NEVER jumping straight to the camera!
    val d2AnchorX =
        if (hasAnyRank1InPool) d1LiveLeftPx.coerceAtLeast(capsuleRightAnchorX)
        else capsuleRightAnchorX

    // Always draw exiting droplets first (z=0), D2 second (z=1), and D1 LAST on top (z=2)
    // so D2 emerges/retracts cleanly BEHIND D1, and place key(slotKey) OUTERMOST so removing
    // an exited droplet from dropletPool NEVER destroys/remounts a surviving droplet!
    val sortedPoolEntries =
        dropletPool.entries.sortedWith(
            compareBy<Map.Entry<String, Triple<IslandItem, Int, Float>>>(
                { entry ->
                    val spec = activeDropletSpecs[entry.key]
                    when {
                        spec == null || isExiting -> if (entry.value.second == 2) 0 else 1
                        spec.third == 2 -> 2
                        else -> 3
                    }
                },
                { it.key },
            )
        )

    Box(modifier = Modifier.fillMaxSize()) {
        // 1 & 2. Identity-keyed Right Circular Droplets:
        // - D1 always buds from & retracts into the active Capsule's right edge (capsuleRightAnchorX)
        // - D2 always buds from & retracts into D1's live position (or the Capsule when D1 absent)
        for ((slotKey, pooledEntry) in sortedPoolEntries) {
            key(slotKey) {
                val activeSpec = activeDropletSpecs[slotKey]
                val renderItem = activeSpec?.first ?: pooledEntry.first
                val isSlotVisible = activeSpec != null && !isExiting
                val slotRank = activeSpec?.third ?: pooledEntry.second
                val slotTargetLeftPx = activeSpec?.second ?: pooledEntry.third
                val slotAnchorX = if (slotRank == 2) d2AnchorX else capsuleRightAnchorX
                val hiddenForLaunch = renderItem.key == state.launchingItemKey
                if (!hiddenForLaunch) {
                    AnimatedLyricModeDroplet(
                        item = renderItem,
                        visible = isSlotVisible,
                        budOriginLeftPx = slotAnchorX,
                        retractTargetLeftPx = slotAnchorX,
                        targetLeftPx = slotTargetLeftPx,
                        topPx = pillTopPx,
                        sizePx = dropletSizePx,
                        retractStiffness = if (slotRank == 2) 1280f else 1120f,
                        swipeThresholdPx = swipeThresholdPx,
                        onPositionUpdate = { liveX ->
                            if (slotRank == 1 && (isSlotVisible || !hasActiveRank1)) {
                                d1LiveLeftPx = liveX
                            }
                        },
                        onTap = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            interactor.promoteLyricActivityToCenter(renderItem.key)
                        },
                        onLongPress = { currentLeftPx ->
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            interactor.launchContentIntent(
                                renderItem,
                                IslandLaunchOrigin(
                                    leftPx = currentLeftPx.roundToInt(),
                                    topPx = pillTopPx.roundToInt(),
                                    rightPx = (currentLeftPx + dropletSizePx).roundToInt(),
                                    bottomPx = (pillTopPx + dropletSizePx).roundToInt(),
                                    cornerRadiusPx = dropletSizePx * 0.5f,
                                    backgroundColorArgb = IslandBlack.toArgb(),
                                ),
                            )
                        },
                        onSwipeLeft = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            interactor.onLyricModeSwipeLeft()
                        },
                        onSwipeRight = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            interactor.onLyricModeSwipeRight()
                        },
                    )
                }
            }
        }

        // 3. Center Main Capsule (100% solid opaque black; widens out of punch-hole in Split Mode
        // and narrows cleanly back behind the solid Hero Lyric Capsule in Hero Mode — ZERO alpha fade!)
        val renderCenter = centerItem ?: lastCenterItem
        val renderCenterSpec = centerSpec ?: lastCenterSpec
        val renderCenterMeasure = centerMeasure ?: lastCenterMeasure
        val centerHiddenForLaunch =
            renderCenter != null && renderCenter.key == state.launchingItemKey
        val showCenterShell =
            (isSplitMode ||
                (isExiting && animCenterWidthPx > 3.5f) ||
                (!isExiting && !isPeekingClock && entered && animCenterWidthPx > handoffCirclePx + 3.5f)) &&
                renderCenter != null &&
                !centerHiddenForLaunch &&
                renderCenterSpec != null &&
                renderCenterMeasure != null
        if (showCenterShell) {
            val liveCenterHeightPx = min(animCenterWidthPx, pillHeightPx)
            val liveCenterTopPx = cutoutGeometry.centerY - liveCenterHeightPx * 0.5f
            val cwDp = with(density) { animCenterWidthPx.coerceAtLeast(1f).toDp() }
            val chDp = with(density) { liveCenterHeightPx.coerceAtLeast(1f).toDp() }
            val liveCenterShape = RoundedCornerShape(chDp / 2)
            val centerInteraction = remember { MutableInteractionSource() }
            val centerPressed by centerInteraction.collectIsPressedAsState()
            val centerPressScale by
                animateFloatAsState(
                    targetValue = if (centerPressed) 1.045f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f),
                    label = "lyricCenterPress",
                )
            Box(
                modifier =
                    Modifier.offset {
                            IntOffset(animCenterLeftPx.roundToInt(), liveCenterTopPx.roundToInt())
                        }
                        .width(cwDp)
                        .height(chDp)
                        .graphicsLayer {
                            scaleX = centerPressScale
                            scaleY = centerPressScale
                        }
                        .shadow(if (animCenterWidthPx > lensMaskDiameterPx) 6.dp else 0.dp, liveCenterShape, clip = false)
                        .clip(liveCenterShape)
                        .background(IslandBlack)
                        .then(
                            if (animCenterWidthPx > lensMaskDiameterPx) {
                                Modifier.border(0.85.dp, IslandCompactRim, liveCenterShape)
                            } else {
                                Modifier
                            }
                        )
                        .pointerInput(swipeThresholdPx) {
                            var accum = 0f
                            var fired = false
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    accum = 0f
                                    fired = false
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    accum += dragAmount
                                    if (!fired && abs(accum) > swipeThresholdPx) {
                                        fired = true
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        if (accum < 0f) interactor.onLyricModeSwipeLeft()
                                        else interactor.onLyricModeSwipeRight()
                                    }
                                },
                            )
                        }
                        .combinedClickable(
                            interactionSource = centerInteraction,
                            indication = null,
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                interactor.focusAndExpandItem(renderCenter.key)
                            },
                            onLongClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                interactor.launchContentIntent(
                                    renderCenter,
                                    IslandLaunchOrigin(
                                        leftPx = animCenterLeftPx.roundToInt(),
                                        topPx = pillTopPx.roundToInt(),
                                        rightPx = (animCenterLeftPx + animCenterWidthPx).roundToInt(),
                                        bottomPx = (pillTopPx + pillHeightPx).roundToInt(),
                                        cornerRadiusPx = pillHeightPx * 0.5f,
                                        backgroundColorArgb = IslandBlack.toArgb(),
                                    ),
                                )
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                val centerContentReveal = centerExpandProgress
                val centerContentAlpha = ((centerContentReveal - 0.06f) / 0.60f).coerceIn(0f, 1f)
                val centerContentBlurPx =
                    rememberOpticalFocusBlurPx(centerContentReveal, dp(8.5f), focusStiffness = 420f)
                if (centerContentAlpha > 0.01f) {
                    ClosingCenterGapCompactLayer(
                        item = renderCenter,
                        spec = renderCenterSpec,
                        fontSizeSp = renderCenterMeasure.fontSizeSp,
                        useTabularTextNums = renderCenterMeasure.useTabularTextNums,
                        spectrumLevels = spectrumLevels,
                        liveContainerLeftPx = animCenterLeftPx,
                        liveContainerWidthPx = animCenterWidthPx,
                        liveContainerHeightPx = pillHeightPx,
                        cutoutCenterXPx = cutoutGeometry.centerX,
                        alpha = centerContentAlpha,
                        blurPx = centerContentBlurPx,
                    )
                }
            }
        }

        // 4. Left Pure Lyric Big Capsule (100% solid opaque black, continuous width/height morph, ZERO alpha fade!)
        val showLyricShell =
            !((isExiting && !keepOpaqueOnExit) || isPeekingClock) ||
                animLyricWidthPx > 3.5f ||
                animLyricHeightPx > 3.5f
        if (showLyricShell) {
            val lwDp = with(density) { animLyricWidthPx.coerceAtLeast(1f).toDp() }
            val lhDp = with(density) { animLyricHeightPx.coerceAtLeast(1f).toDp() }
            val liveLyricShape = RoundedCornerShape(lhDp / 2)
            val lyricInteraction = remember { MutableInteractionSource() }
            val lyricPressed by lyricInteraction.collectIsPressedAsState()
            val lyricPressScale by
                animateFloatAsState(
                    targetValue = if (lyricPressed) 1.03f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f),
                    label = "lyricPress",
                )
            Box(
                modifier =
                    Modifier.offset {
                            IntOffset(animLyricLeftPx.roundToInt(), animLyricTopPx.roundToInt())
                        }
                        .width(lwDp)
                        .height(lhDp)
                        .graphicsLayer {
                            scaleX = lyricPressScale
                            scaleY = lyricPressScale
                        }
                        .shadow(
                            if (animLyricWidthPx > lensMaskDiameterPx || animLyricHeightPx > lensMaskDiameterPx) 6.dp else 0.dp,
                            liveLyricShape,
                            clip = false,
                        )
                        .clip(liveLyricShape)
                        .background(IslandBlack)
                        .then(
                            if (animLyricWidthPx > lensMaskDiameterPx || animLyricHeightPx > lensMaskDiameterPx) {
                                Modifier.border(0.85.dp, IslandCompactRim, liveLyricShape)
                            } else {
                                Modifier
                            }
                        )
                        .pointerInput(swipeThresholdPx) {
                            var accum = 0f
                            var fired = false
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    accum = 0f
                                    fired = false
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    accum += dragAmount
                                    if (!fired && abs(accum) > swipeThresholdPx) {
                                        fired = true
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        if (accum < 0f) interactor.onLyricModeSwipeLeft()
                                        else interactor.onLyricModeSwipeRight()
                                    }
                                },
                            )
                        }
                        .combinedClickable(
                            interactionSource = lyricInteraction,
                            indication = null,
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                interactor.onLyricCapsuleTap()
                            },
                            onLongClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                interactor.onLyricCapsuleLongPress()
                            },
                        )
                        .padding(start = lyricStartPadDp, end = lyricEndPadDp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val lyricContentReveal = lyricTextRevealProgress
                val lyricContentAlpha = ((lyricContentReveal - 0.06f) / 0.60f).coerceIn(0f, 1f)
                val lyricContentBlurPx =
                    rememberOpticalFocusBlurPx(lyricContentReveal, dp(8.5f), focusStiffness = 420f)
                if (lyricContentAlpha > 0.01f) {
                    AnimatedContent(
                        targetState = lyricText,
                        modifier =
                            Modifier.graphicsLayer {
                                alpha = lyricContentAlpha
                                renderEffect = buildContentBlurEffect(lyricContentBlurPx)
                            },
                        transitionSpec = {
                            slideInVertically(animationSpec = tween(240)) { it }
                                .togetherWith(slideOutVertically(animationSpec = tween(200)) { -it })
                        },
                        label = "lyricLineAnim",
                    ) { line ->
                        MarqueeIslandText(
                            text = line,
                            color = Color.White,
                            fontSize = 13.6.sp,
                            fontWeight = FontWeight.Medium,
                            tabularNums = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedLyricModeDroplet(
    item: IslandItem,
    visible: Boolean,
    budOriginLeftPx: Float,
    retractTargetLeftPx: Float,
    targetLeftPx: Float,
    topPx: Float,
    sizePx: Float,
    retractStiffness: Float,
    swipeThresholdPx: Float,
    onPositionUpdate: (Float) -> Unit,
    onTap: () -> Unit,
    onLongPress: (currentLeftPx: Float) -> Unit,
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
) {
    val density = LocalDensity.current
    var mounted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        mounted = true
    }
    val effectiveVisible = mounted && visible
    val posSpring =
        if (!effectiveVisible) {
            spring<Float>(dampingRatio = 1.0f, stiffness = retractStiffness)
        } else {
            spring<Float>(dampingRatio = 0.70f, stiffness = 380f)
        }
    val desiredLeftPx =
        when {
            !mounted -> budOriginLeftPx
            effectiveVisible -> targetLeftPx
            else -> retractTargetLeftPx
        }
    val animLeftPx by
        animateFloatAsState(
            targetValue = desiredLeftPx,
            animationSpec = posSpring,
            label = "keyedDropX",
        )
    val animScale by
        animateFloatAsState(
            targetValue = if (effectiveVisible) 1f else 0f,
            animationSpec = posSpring,
            label = "keyedDropS",
        )
    SideEffect { onPositionUpdate(animLeftPx) }

    val contentReveal = animScale.coerceIn(0f, 1f)
    val contentAlpha = ((contentReveal - 0.06f) / 0.58f).coerceIn(0f, 1f)
    val contentBlurPx =
        rememberOpticalFocusBlurPx(contentReveal, with(density) { 8.5.dp.toPx() }, focusStiffness = 480f)

    if (effectiveVisible || animScale > 0.04f) {
        LyricModeDroplet(
            item = item,
            leftPx = animLeftPx,
            topPx = topPx,
            sizePx = sizePx,
            scale = animScale,
            contentAlpha = contentAlpha,
            contentBlurPx = contentBlurPx,
            swipeThresholdPx = swipeThresholdPx,
            onTap = onTap,
            onLongPress = { onLongPress(animLeftPx) },
            onSwipeLeft = onSwipeLeft,
            onSwipeRight = onSwipeRight,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricModeDroplet(
    item: IslandItem,
    leftPx: Float,
    topPx: Float,
    sizePx: Float,
    scale: Float,
    contentAlpha: Float,
    contentBlurPx: Float,
    swipeThresholdPx: Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
) {
    val density = LocalDensity.current
    val sizeDp = with(density) { sizePx.toDp() }
    val ringFrac = item.progressData?.takeIf { !it.indeterminate && it.max > 0 }?.fraction
    val hasFullArt =
        (item.style == IslandTemplateStyle.MEDIA || item.style == IslandTemplateStyle.CALL) &&
            item.largeBitmap != null
    val badgeDp =
        with(density) {
            if (ringFrac != null || hasFullArt) {
                (sizePx - 7.6.dp.toPx()).coerceAtLeast(22.dp.toPx()).toDp()
            } else {
                (sizePx * 0.61f).coerceAtLeast(20.dp.toPx()).toDp()
            }
        }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by
        animateFloatAsState(
            targetValue = if (pressed) 1.08f else 1f,
            animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f),
            label = "lyricDropPress",
        )

    Box(
        modifier =
            Modifier.offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                .size(sizeDp)
                .graphicsLayer {
                    scaleX = scale * pressScale
                    scaleY = scale * pressScale
                }
                .shadow(if (scale > 0.55f) 6.dp else 0.dp, CircleShape, clip = false)
                .clip(CircleShape)
                .background(IslandBlack)
                .then(
                    if (scale > 0.55f) Modifier.border(0.8.dp, IslandCompactRim, CircleShape)
                    else Modifier
                )
                .pointerInput(swipeThresholdPx) {
                    var accum = 0f
                    var fired = false
                    detectHorizontalDragGestures(
                        onDragStart = {
                            accum = 0f
                            fired = false
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            accum += dragAmount
                            if (!fired && abs(accum) > swipeThresholdPx) {
                                fired = true
                                if (accum < 0f) onSwipeLeft() else onSwipeRight()
                            }
                        },
                    )
                }
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onTap,
                    onLongClick = onLongPress,
                ),
        contentAlignment = Alignment.Center,
    ) {
        if (contentAlpha > 0.01f) {
            Box(
                modifier =
                    Modifier.graphicsLayer {
                        alpha = contentAlpha
                        renderEffect = buildContentBlurEffect(contentBlurPx)
                    },
                contentAlignment = Alignment.Center,
            ) {
                DrawableOrBitmapBadge(
                    bitmap =
                        if (item.style == IslandTemplateStyle.MEDIA || item.style == IslandTemplateStyle.CALL) {
                            item.largeBitmap
                        } else {
                            null
                        },
                    drawable = item.smallIcon,
                    accentColor = Color(item.accentColorArgb),
                    style = item.style,
                    size = badgeDp,
                    cornerRadius = badgeDp / 2,
                    progressRingFraction = ringFrac,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AviumDynamicIslandOverlayContent(
    interactor: AviumIslandInteractor,
    state: IslandUiState,
    spectrumLevels: FloatArray,
    cutoutGeometry: CutoutGeometry,
    isOrientationExiting: Boolean,
    isExitingToLyric: Boolean = false,
    isCollapsingToLyric: Boolean = false,
    seedFromHandoffCircle: Boolean = false,
    onTouchableBoundsChanged: (List<Rect>) -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val isVertical = cutoutGeometry.isVertical

    // 2-stage entrance (Portrait & Landscape):
    // Stage 0: 0x0 inside physical camera lens -> Stage 1: 1:1 target-thickness circle (95ms)
    // -> Stage 2: elongated full compact capsule (or expanded card)!
    // When entering from Lyric handoff (already a 1:1 circle), skip Stage 0 and go straight 1 -> 2!
    var entranceStage by remember {
        mutableIntStateOf(if (seedFromHandoffCircle && state.isVisible) 1 else 0)
    }
    var isDirectCutoutToCardExpand by remember { mutableStateOf(false) }
    if (!state.isVisible || isOrientationExiting) {
        entranceStage = 0
        isDirectCutoutToCardExpand = false
    } else if (entranceStage < 2 && state.isExpanded) {
        isDirectCutoutToCardExpand = true
    } else if (!state.isExpanded) {
        isDirectCutoutToCardExpand = false
    }
    LaunchedEffect(state.isVisible, isOrientationExiting, seedFromHandoffCircle) {
        if (state.isVisible && !isOrientationExiting) {
            if (seedFromHandoffCircle || state.isExpanded) {
                entranceStage = 1
                withFrameNanos { }
                entranceStage = 2
            } else {
                entranceStage = 0
                withFrameNanos { }
                entranceStage = 1
                delay(95L)
                entranceStage = 2
            }
        } else {
            entranceStage = 0
            isDirectCutoutToCardExpand = false
        }
    }
    val enteredFromCutout = entranceStage >= 2

    // 2-stage 1->0 exit (Portrait & Landscape):
    // Stage 1 (130ms): contract horizontally (or vertically in landscape) to 1:1 target-thickness circle
    // Stage 2: shrink 1:1 circle uniformly down to 0x0 strictly inside the physical camera lens!
    val isShrinkingNormalToZero =
        (!state.isVisible || state.isDismissingExpanded || isOrientationExiting) &&
            !isCollapsingToLyric &&
            !isExitingToLyric
    var zeroExitStage by remember { mutableIntStateOf(if (isShrinkingNormalToZero) 2 else 0) }
    if (!isShrinkingNormalToZero) {
        zeroExitStage = 0
    } else if (zeroExitStage == 0) {
        zeroExitStage = 1
    }

    // iOS 2-phase Liquid Contract-then-Swap-then-Expand choreography:
    // Automatically triggers on ANY compact primary-key transition (entering/leaving a host app,
    // new island taking over, old primary disappearing, tapping circular droplet, or swiping):
    // Phase 1 (isSwitchContracting == true): keep displaying outgoing primary & secondary while
    // contracting into a 1:1 circle over the camera punch-hole;
    // Phase 2 (after 175ms): swap to incoming primary & secondary and bloom cleanly out!
    var committedGeneration by remember { mutableIntStateOf(state.switchGeneration) }
    var committedPrimary by remember { mutableStateOf(state.primary) }
    var committedSecondary by remember { mutableStateOf(state.secondary) }

    val targetPrimary = state.primary
    val targetSecondary = state.secondary
    val isSeamlessScreenRecordHandoff =
        committedPrimary?.style == IslandTemplateStyle.SCREEN_RECORD &&
            targetPrimary?.style == IslandTemplateStyle.SCREEN_RECORD

    val needsKeySwitchContract =
        state.isVisible &&
            !state.isExpanded &&
            !state.isDismissingExpanded &&
            enteredFromCutout &&
            committedPrimary != null &&
            targetPrimary != null &&
            committedPrimary!!.key != targetPrimary.key &&
            !isSeamlessScreenRecordHandoff

    val isSwitchContracting =
        !state.isExpanded &&
            !state.isDismissingExpanded &&
            state.isVisible &&
            (needsKeySwitchContract || state.switchGeneration != committedGeneration || isExitingToLyric)

    val needsSecondarySwap =
        state.isVisible &&
            !state.isExpanded &&
            !state.isDismissingExpanded &&
            !isSwitchContracting &&
            enteredFromCutout &&
            committedSecondary != null &&
            targetSecondary != null &&
            committedSecondary!!.key != targetSecondary.key

    if (!state.isVisible || state.isDismissingExpanded) {
        committedPrimary = null
        committedSecondary = null
        committedGeneration = state.switchGeneration
    } else if (!isSwitchContracting) {
        if (targetPrimary != null) {
            committedPrimary = targetPrimary
        }
        if (!needsSecondarySwap) {
            committedSecondary = targetSecondary
        }
        committedGeneration = state.switchGeneration
    }

    LaunchedEffect(
        targetPrimary?.key,
        state.switchGeneration,
        state.isVisible,
        state.isExpanded,
        state.isDismissingExpanded,
    ) {
        if (isSwitchContracting) {
            delay(175L)
            if (state.isVisible && !state.isDismissingExpanded) {
                committedPrimary = state.primary
                committedSecondary = state.secondary
                committedGeneration = state.switchGeneration
            }
        }
    }

    LaunchedEffect(
        targetSecondary?.key,
        needsSecondarySwap,
        state.isVisible,
        state.isExpanded,
        state.isDismissingExpanded,
    ) {
        if (needsSecondarySwap) {
            delay(175L)
            if (state.isVisible && !state.isDismissingExpanded && !isSwitchContracting) {
                committedSecondary = state.secondary
            }
        }
    }

    var lastPrimary by remember { mutableStateOf<IslandItem?>(null) }
    val displayPrimary =
        if (isSwitchContracting) (committedPrimary ?: state.primary) else state.primary
    if (displayPrimary != null) {
        lastPrimary = displayPrimary
    }
    val activeItem = displayPrimary ?: lastPrimary

    if (activeItem == null) {
        LaunchedEffect(Unit) {
            onTouchableBoundsChanged(emptyList())
            AviumIslandStatusBarClearance.updateReservedSpan(0, 0)
        }
        return
    }

    val sysUiContext = LocalContext.current
    val uiModeKey = sysUiContext.resources.configuration.uiMode

    val displaySecondary =
        if (isSwitchContracting || needsSecondarySwap) committedSecondary else state.secondary
    var lastSecondary by remember { mutableStateOf<IslandItem?>(null) }
    if (displaySecondary != null) {
        lastSecondary = displaySecondary
    }
    val activeSecondary = displaySecondary ?: lastSecondary

    val hasTrailingDroplet =
        state.isVisible && !state.isExpanded && !state.isDismissingExpanded && (displaySecondary != null)

    val terminalSbBounds by AviumIslandStatusBarClearance.terminalBounds.collectAsState()
    val terminalGapPx = with(density) { 10.dp.toPx() }
    val nativeMediaHeightPx = with(density) { Media.DEFAULT_HEIGHT.roundToPx() }
    // Derived directly from live measured Clock right edge & Battery left edge (fallback 58.dp only before first StatusBar layout pass)
    val leftSafeLimitPx =
        if (terminalSbBounds.clockRightPx > 0 &&
            terminalSbBounds.clockRightPx < cutoutGeometry.centerX - with(density) { 48.dp.toPx() }
        ) {
            terminalSbBounds.clockRightPx + terminalGapPx
        } else {
            with(density) { 58.dp.toPx() }
        }
    val rightSafeLimitPx =
        if (terminalSbBounds.batteryLeftPx > cutoutGeometry.centerX + with(density) { 48.dp.toPx() }) {
            terminalSbBounds.batteryLeftPx - terminalGapPx
        } else {
            cutoutGeometry.screenWidthPx - with(density) { 58.dp.toPx() }
        }

    val textMeasurer = rememberTextMeasurer()
    val syncRightMeasure =
        measureCompactRightContentSync(
            item = activeItem,
            hasTrailingDroplet = hasTrailingDroplet,
            cutout = cutoutGeometry,
            leftSafeLimitPx = leftSafeLimitPx,
            rightSafeLimitPx = rightSafeLimitPx,
            density = density,
            textMeasurer = textMeasurer,
        )

    val leadingGlyphBitmap =
        remember(activeItem.largeBitmap, activeItem.smallIcon, activeItem.style) {
            if (activeItem.style == IslandTemplateStyle.MEDIA ||
                activeItem.style == IslandTemplateStyle.CALL
            ) {
                activeItem.largeBitmap ?: drawableToBitmapCached(activeItem.smallIcon, 96)
            } else {
                drawableToBitmapCached(activeItem.smallIcon, 96)
            }
        }
    val glyphMetrics =
        remember(leadingGlyphBitmap) {
            IslandOpticalRules.analyzeGlyphOpticalMetrics(leadingGlyphBitmap)
        }

    // 1. Symmetric & horizontally stretchable compact capsule solver
    //    (iOS rule: detached 1:1 circular secondary capsule is ALWAYS fixed on the right/trailing side)
    val liveCompactSpec =
        IslandOpticalRules.computeSymmetricCapsule(
            item = activeItem,
            cutout = cutoutGeometry,
            density = density.density,
            fontScale = density.fontScale,
            rawRightContentWidthPx = syncRightMeasure.widthPx,
            effectiveTextSp = syncRightMeasure.fontSizeSp.value,
            glyphMetrics = glyphMetrics,
            leftSafeLimitPx = leftSafeLimitPx,
            rightSafeLimitPx = rightSafeLimitPx,
            reserveTrailingDroplet = hasTrailingDroplet,
        )

    val liveVerticalSpec =
        if (isVertical) {
            val verticalLineCount =
                when (activeItem.chipMode) {
                    IslandChipMode.TEXT -> splitVerticalChipLines(activeItem.chipText ?: "").size.coerceAtLeast(1)
                    IslandChipMode.CHRONOMETER_UP,
                    IslandChipMode.CHRONOMETER_DOWN -> 3 // "00" / ":" / "15"
                    else -> 1
                }
            IslandOpticalRules.computeVerticalCapsule(
                item = activeItem,
                cutout = cutoutGeometry,
                density = density.density,
                fontScale = density.fontScale,
                verticalLineCount = verticalLineCount,
                glyphMetrics = glyphMetrics,
                reserveTrailingDroplet = hasTrailingDroplet,
            )
        } else {
            null
        }

    var latchedCompactSpec by remember { mutableStateOf(liveCompactSpec) }
    var latchedVerticalSpec by remember { mutableStateOf(liveVerticalSpec) }
    var latchedCompactFontSizeSp by remember { mutableStateOf(syncRightMeasure.fontSizeSp) }
    var latchedUseTabularNums by remember { mutableStateOf(syncRightMeasure.useTabularTextNums) }
    if (state.isVisible) {
        latchedCompactSpec = liveCompactSpec
        if (liveVerticalSpec != null) {
            latchedVerticalSpec = liveVerticalSpec
        }
        latchedCompactFontSizeSp = syncRightMeasure.fontSizeSp
        latchedUseTabularNums = syncRightMeasure.useTabularTextNums
    }

    val activeCompactLeftPx = if (isVertical && liveVerticalSpec != null) liveVerticalSpec.pillLeftPx else liveCompactSpec.pillLeftPx
    val activeCompactTopPx = if (isVertical && liveVerticalSpec != null) liveVerticalSpec.pillTopPx else liveCompactSpec.pillTopPx
    val activeCompactWidthPx = if (isVertical && liveVerticalSpec != null) liveVerticalSpec.pillWidthPx else liveCompactSpec.pillWidthPx
    val activeCompactHeightPx = if (isVertical && liveVerticalSpec != null) liveVerticalSpec.pillHeightPx else liveCompactSpec.pillHeightPx
    val activeCompactThicknessPx = if (isVertical && liveVerticalSpec != null) liveVerticalSpec.pillWidthPx else liveCompactSpec.pillHeightPx

    val latchedCompactWidthPx =
        if (isVertical && latchedVerticalSpec != null) latchedVerticalSpec!!.pillWidthPx
        else latchedCompactSpec.pillWidthPx
    val latchedCompactHeightPx =
        if (isVertical && latchedVerticalSpec != null) latchedVerticalSpec!!.pillHeightPx
        else latchedCompactSpec.pillHeightPx

    // 2. Screen-concentric expanded card solver (R_expanded = R_screen - uniformInset)
    val expandedGeo =
        IslandOpticalRules.computeConcentricExpandedGeometry(
            cutout = cutoutGeometry,
            density = density.density,
        )
    val expandedCornerDp = with(density) { expandedGeo.cornerRadiusPx.toDp() }
    val fixedExpandedWidthPx = expandedGeo.widthPx.roundToInt().coerceAtLeast(200)

    val notifInternalTopMarginPx =
        remember(uiModeKey, density.density) {
            runCatching {
                    sysUiContext.resources.getDimensionPixelSize(
                        InternalR.dimen.notification_margin
                    )
                }
                .getOrDefault(with(density) { 16.dp.roundToPx() })
        }
    val extraCutoutTopPadPx =
        if (!isVertical && cutoutGeometry.hasCenterTopCutout) {
            ((cutoutGeometry.holeRect.bottom + with(density) { 5.dp.toPx() }) -
                    (expandedGeo.topPx + notifInternalTopMarginPx))
                .roundToInt()
                .coerceAtLeast(0)
        } else {
            0
        }
    val extraCutoutStartPadPx =
        if (cutoutGeometry.anchorEdge == IslandAnchorEdge.LEFT && cutoutGeometry.hasCenterTopCutout) {
            ((cutoutGeometry.holeRect.right + with(density) { 6.dp.toPx() }) - expandedGeo.leftPx)
                .roundToInt()
                .coerceAtLeast(0)
        } else {
            0
        }
    val extraCutoutEndPadPx =
        if (cutoutGeometry.anchorEdge == IslandAnchorEdge.RIGHT && cutoutGeometry.hasCenterTopCutout) {
            ((expandedGeo.leftPx + expandedGeo.widthPx) -
                    (cutoutGeometry.holeRect.left - with(density) { 6.dp.toPx() }))
                .roundToInt()
                .coerceAtLeast(0)
        } else {
            0
        }

    val nativeContentWidthPx =
        (fixedExpandedWidthPx - extraCutoutStartPadPx - extraCutoutEndPadPx).coerceAtLeast(160)
    val nativeNotifEntry =
        remember(
            activeItem.key,
            activeItem.revisionToken,
            activeItem.style,
            nativeContentWidthPx,
            extraCutoutTopPadPx,
            uiModeKey,
        ) {
            if (activeItem.style != IslandTemplateStyle.MEDIA && activeItem.sbn != null) {
                interactor.obtainNativeExpandedView(
                    item = activeItem,
                    hostContext = sysUiContext,
                    targetWidthPx = nativeContentWidthPx,
                    extraTopPadPx = extraCutoutTopPadPx,
                )
            } else {
                null
            }
        }

    val fallbackExpandedHeightPx = with(density) { 104.dp.roundToPx() }
    val effectiveRawExpandedHeightPx =
        when {
            activeItem.style == IslandTemplateStyle.MEDIA -> nativeMediaHeightPx
            nativeNotifEntry != null -> nativeNotifEntry.measuredTotalHeightPx
            else -> fallbackExpandedHeightPx
        }
    val fixedExpandedHeightPx =
        effectiveRawExpandedHeightPx.coerceAtLeast((activeCompactThicknessPx * 1.45f).roundToInt())

    val expandedTargetTopPx =
        if (isVertical) {
            val screenH =
                if (cutoutGeometry.screenHeightPx > 0f) cutoutGeometry.screenHeightPx
                else with(density) { 380.dp.toPx() }
            val marginPx = expandedGeo.topPx
            (cutoutGeometry.centerY - fixedExpandedHeightPx * 0.5f)
                .coerceIn(marginPx, (screenH - fixedExpandedHeightPx - marginPx).coerceAtLeast(marginPx))
        } else {
            expandedGeo.topPx
        }

    val holeWidthPx =
        if (cutoutGeometry.hasCenterTopCutout) cutoutGeometry.holeRect.width() else 0f
    val holeHeightPx =
        if (cutoutGeometry.hasCenterTopCutout) cutoutGeometry.holeRect.height()
        else activeCompactThicknessPx

    val handoffSizePx = max(max(holeWidthPx, holeHeightPx), activeCompactThicknessPx)
    val dormantW = 0f
    val dormantH = 0f
    val lensMaskDiameterPx =
        if (cutoutGeometry.hasCenterTopCutout) min(holeWidthPx, holeHeightPx)
        else with(density) { 20.dp.toPx() }

    val targetLeftPx: Float
    val targetTopPx: Float
    val targetWidthPx: Float
    val targetHeightPx: Float
    val targetCornerPx: Float

    val seedCutoutOnEntrance =
        state.isVisible &&
            entranceStage < 2 &&
            !state.isDismissingExpanded &&
            !isCollapsingToLyric &&
            !isOrientationExiting

    val isHoldingCircleStage =
        isCollapsingToLyric ||
            isSwitchContracting ||
            (seedCutoutOnEntrance && entranceStage == 1) ||
            (isShrinkingNormalToZero && zeroExitStage == 1)

    when {
        isHoldingCircleStage -> {
            // Exact 1:1 pure-black circle of target pill thickness (35.5dp):
            // - Phase 1 of 0->1 entrance (before elongating)
            // - Phase 1 of 1->0 exit (before shrinking to 0)
            // - Midpoint of ANY active switch/handoff (contracts to circle ONLY, never shrinks to 0!)
            targetLeftPx = cutoutGeometry.centerX - handoffSizePx * 0.5f
            targetTopPx = cutoutGeometry.centerY - handoffSizePx * 0.5f
            targetWidthPx = handoffSizePx
            targetHeightPx = handoffSizePx
            targetCornerPx = handoffSizePx * 0.5f
        }

        (seedCutoutOnEntrance && entranceStage == 0) || (isShrinkingNormalToZero && zeroExitStage >= 2) -> {
            // 0x0 strictly inside the physical black camera lens (ZERO protrusion or residual halo!)
            targetLeftPx = cutoutGeometry.centerX - dormantW * 0.5f
            targetTopPx = cutoutGeometry.centerY - dormantH * 0.5f
            targetWidthPx = dormantW
            targetHeightPx = dormantH
            targetCornerPx = 0f
        }

        state.isExpanded -> {
            targetLeftPx = expandedGeo.leftPx
            targetTopPx = expandedTargetTopPx
            targetWidthPx = expandedGeo.widthPx
            targetHeightPx = fixedExpandedHeightPx.toFloat()
            targetCornerPx = expandedGeo.cornerRadiusPx
        }

        else -> {
            targetLeftPx = activeCompactLeftPx
            targetTopPx = activeCompactTopPx
            targetWidthPx = activeCompactWidthPx
            targetHeightPx = activeCompactHeightPx
            targetCornerPx = activeCompactThicknessPx * 0.5f
        }
    }

    // Only switch to critically-damped height adjustments AFTER the expand spring has fully
    // settled (~500ms), never mid-overshoot when animWidthPx first crosses fixedExpandedWidthPx.
    var isExpandedSettled by remember { mutableStateOf(false) }
    LaunchedEffect(state.isExpanded, state.isDismissingExpanded, activeItem.key) {
        isExpandedSettled = false
        if (state.isExpanded && !state.isDismissingExpanded) {
            delay(500L)
            isExpandedSettled = true
        }
    }

    val morphSpring =
        when {
            isShrinkingNormalToZero && zeroExitStage >= 2 -> spring<Float>(dampingRatio = 1.0f, stiffness = 780f)
            isShrinkingNormalToZero -> spring<Float>(dampingRatio = 0.96f, stiffness = 760f)
            seedCutoutOnEntrance && entranceStage == 1 -> spring<Float>(dampingRatio = 0.86f, stiffness = 700f)
            isCollapsingToLyric -> spring<Float>(dampingRatio = 0.94f, stiffness = 700f)
            state.isExpanded && isExpandedSettled -> spring<Float>(dampingRatio = 1.0f, stiffness = 520f)
            state.isExpanded -> spring<Float>(dampingRatio = 0.70f, stiffness = 340f)
            isSwitchContracting -> spring<Float>(dampingRatio = 0.94f, stiffness = 820f)
            else -> spring<Float>(dampingRatio = 0.74f, stiffness = 360f)
        }

    val animLeftPx by animateFloatAsState(targetLeftPx, morphSpring, label = "islandLeft")
    val animTopPx by animateFloatAsState(targetTopPx, morphSpring, label = "islandTop")
    val animWidthPx by animateFloatAsState(targetWidthPx, morphSpring, label = "islandWidth")
    val animHeightPx by animateFloatAsState(targetHeightPx, morphSpring, label = "islandHeight")
    val animCornerPx by animateFloatAsState(targetCornerPx, morphSpring, label = "islandCorner")

    val latestAnimW by rememberUpdatedState(animWidthPx)
    val latestAnimH by rememberUpdatedState(animHeightPx)
    val latestHandoffSize by rememberUpdatedState(handoffSizePx)
    val latestDismissingExpanded by rememberUpdatedState(state.isDismissingExpanded)
    LaunchedEffect(isShrinkingNormalToZero) {
        if (isShrinkingNormalToZero && zeroExitStage == 1) {
            val minHoldMs = if (latestDismissingExpanded) 110L else 95L
            val startMs = SystemClock.uptimeMillis()
            withTimeoutOrNull(420L) {
                snapshotFlow {
                    max(latestAnimW, latestAnimH) <= latestHandoffSize * 1.18f
                }.first { it }
            }
            val elapsed = SystemClock.uptimeMillis() - startMs
            if (elapsed < minHoldMs) {
                delay(minHoldMs - elapsed)
            }
            zeroExitStage = 2
        } else if (!isShrinkingNormalToZero) {
            zeroExitStage = 0
        }
    }

    val isDormantAndTucked =
        (!state.isVisible || state.isDismissingExpanded || isOrientationExiting) &&
            !isCollapsingToLyric &&
            !isExitingToLyric &&
            animWidthPx <= 3.5f &&
            animHeightPx <= 3.5f

    val nativeNotifSurfaceColor =
        remember(uiModeKey) {
            Color(sysUiContext.getColor(InternalR.color.materialColorSurfaceContainer))
        }
    val nativeNotifRimColor =
        remember(uiModeKey) {
            Color(sysUiContext.getColor(InternalR.color.materialColorOutlineVariant))
                .copy(alpha = 0.34f)
        }

    val hasColorizedNativeBg =
        nativeNotifEntry != null &&
            nativeNotifEntry.colorizedBgArgb != android.graphics.Color.TRANSPARENT
    val expandedNativeBgColor =
        if (hasColorizedNativeBg) Color(nativeNotifEntry!!.colorizedBgArgb)
        else nativeNotifSurfaceColor
    val expandedNativeRimColor =
        if (hasColorizedNativeBg) Color(0x38FFFFFF) else nativeNotifRimColor

    // Live geometric morph progress between Compact Pill (0f) and Expanded Card (1f)
    val expandMorphProgress =
        if (isVertical) {
            ((animWidthPx - activeCompactThicknessPx) /
                max(1f, fixedExpandedWidthPx.toFloat() - activeCompactThicknessPx))
                .coerceIn(0f, 1f)
        } else {
            ((animHeightPx - activeCompactThicknessPx) /
                max(1f, fixedExpandedHeightPx.toFloat() - activeCompactThicknessPx))
                .coerceIn(0f, 1f)
        }

    // Smoothly transition container background from pure IslandBlack -> expanded card surface
    // in lockstep with the shell expansion (and back to pure IslandBlack when collapsing!)
    val useExpandedNativeSurface =
        activeItem.style != IslandTemplateStyle.MEDIA && nativeNotifEntry != null
    val bgMorphBlend = ((expandMorphProgress - 0.06f) / 0.72f).coerceIn(0f, 1f)
    val containerBgColor =
        if (useExpandedNativeSurface) {
            lerpColor(IslandBlack, expandedNativeBgColor, bgMorphBlend)
        } else {
            IslandBlack
        }
    val containerRimColor =
        if (useExpandedNativeSurface) {
            lerpColor(IslandCompactRim, expandedNativeRimColor, bgMorphBlend)
        } else {
            IslandCompactRim
        }



    // Detached 1:1 Circular Secondary Capsule (preserves exact physical bezel position across rotation):
    // - Portrait (TOP): fixed on the RIGHT side of the horizontal capsule.
    // - Left Landscape (LEFT, 90° CCW): fixed directly ABOVE the vertical capsule (Portrait Right -> Top!).
    // - Right Landscape (RIGHT, 270° CW): fixed directly BELOW the vertical capsule (Portrait Right -> Bottom!).
    val liveCompactSpanPx = if (isVertical) animHeightPx else animWidthPx
    val targetCompactSpanPx = if (isVertical) activeCompactHeightPx else activeCompactWidthPx
    val compactExpandFrac =
        ((liveCompactSpanPx - handoffSizePx) / max(1f, targetCompactSpanPx - handoffSizePx))
            .coerceIn(0f, 1f)

    val canShowDropletBase =
        hasTrailingDroplet &&
            state.isVisible &&
            !state.isExpanded &&
            !isSwitchContracting &&
            !needsSecondarySwap &&
            !seedCutoutOnEntrance &&
            !isCollapsingToLyric &&
            !isShrinkingNormalToZero
    var dropletBudded by remember { mutableStateOf(false) }
    if (!canShowDropletBase) {
        dropletBudded = false
    } else if (compactExpandFrac >= 0.72f) {
        dropletBudded = true
    }
    val showDroplet = canShowDropletBase && dropletBudded

    val dropletSizePx = activeCompactThicknessPx
    val dropletGapPx = with(density) { (if (isVertical) 5.0.dp else 4.0.dp).toPx() }
    val restingDropletLeftPx =
        if (isVertical) {
            activeCompactLeftPx
        } else {
            (liveCompactSpec.pillLeftPx + liveCompactSpec.pillWidthPx + dropletGapPx)
                .coerceAtMost(rightSafeLimitPx - dropletSizePx)
        }
    val restingDropletTopPx =
        if (isVertical) {
            val screenH =
                if (cutoutGeometry.screenHeightPx > 0f) cutoutGeometry.screenHeightPx
                else with(density) { 380.dp.toPx() }
            if (cutoutGeometry.anchorEdge == IslandAnchorEdge.LEFT) {
                (activeCompactTopPx - dropletGapPx - dropletSizePx)
                    .coerceAtLeast(with(density) { 12.dp.toPx() })
            } else {
                (activeCompactTopPx + activeCompactHeightPx + dropletGapPx)
                    .coerceAtMost((screenH - dropletSizePx - with(density) { 12.dp.toPx() }).coerceAtLeast(0f))
            }
        } else {
            liveCompactSpec.pillTopPx
        }

    // Budding origin sits right inside the capsule's leading edge (Portrait right, Left-Land top, Right-Land bottom!)
    val budDropLeftPx =
        if (isVertical) {
            animLeftPx
        } else {
            (animLeftPx + animWidthPx - dropletSizePx)
                .coerceAtLeast(cutoutGeometry.centerX - dropletSizePx * 0.5f)
        }
    val budDropTopPx =
        if (isVertical) {
            if (cutoutGeometry.anchorEdge == IslandAnchorEdge.LEFT) {
                animTopPx.coerceAtMost(cutoutGeometry.centerY - dropletSizePx * 0.5f)
            } else {
                (animTopPx + animHeightPx - dropletSizePx)
                    .coerceAtLeast(cutoutGeometry.centerY - dropletSizePx * 0.5f)
            }
        } else {
            animTopPx
        }

    val primaryHiddenForLaunch =
        state.isLaunchingExpanded ||
            (activeItem.key == state.launchingItemKey)
    val secondaryHiddenForLaunch =
        state.isLaunchingExpanded ||
            (activeSecondary != null && activeSecondary.key == state.launchingItemKey)

    val clearancePadPx = with(density) { 6.dp.toPx() }
    val reservedSbLeftPx: Int
    val reservedSbRightPx: Int
    if (!isVertical &&
        state.isVisible &&
        !state.isDismissingExpanded &&
        !primaryHiddenForLaunch &&
        !isOrientationExiting
    ) {
        if (state.isExpanded) {
            reservedSbLeftPx = expandedGeo.leftPx.roundToInt().coerceAtLeast(0)
            reservedSbRightPx =
                (expandedGeo.leftPx + expandedGeo.widthPx)
                    .roundToInt()
                    .coerceAtMost(cutoutGeometry.screenWidthPx.roundToInt())
        } else {
            reservedSbLeftPx =
                (liveCompactSpec.pillLeftPx - clearancePadPx).roundToInt().coerceAtLeast(0)
            val rightmostIslandPx =
                if (hasTrailingDroplet && !secondaryHiddenForLaunch) {
                    restingDropletLeftPx + dropletSizePx
                } else {
                    liveCompactSpec.pillLeftPx + liveCompactSpec.pillWidthPx
                }
            reservedSbRightPx =
                (rightmostIslandPx + clearancePadPx)
                    .roundToInt()
                    .coerceAtMost(cutoutGeometry.screenWidthPx.roundToInt())
        }
    } else {
        reservedSbLeftPx = 0
        reservedSbRightPx = 0
    }

    LaunchedEffect(reservedSbLeftPx, reservedSbRightPx) {
        AviumIslandStatusBarClearance.updateReservedSpan(reservedSbLeftPx, reservedSbRightPx)
    }
    DisposableEffect(Unit) {
        onDispose {
            AviumIslandStatusBarClearance.updateReservedSpan(0, 0)
        }
    }
    val dropletTargetLeftPx =
        when {
            showDroplet -> restingDropletLeftPx
            isShrinkingNormalToZero && zeroExitStage >= 2 -> cutoutGeometry.centerX - dropletSizePx * 0.5f
            else -> budDropLeftPx
        }
    val dropletTargetTopPx =
        when {
            showDroplet -> restingDropletTopPx
            isShrinkingNormalToZero && zeroExitStage >= 2 -> cutoutGeometry.centerY - dropletSizePx * 0.5f
            else -> budDropTopPx
        }

    // Faster retraction into the shrinking capsule (stiffness 1150f > capsule's 760f)!
    val dropletPosSpring =
        if (!showDroplet || isSwitchContracting || needsSecondarySwap || isShrinkingNormalToZero) {
            spring<Float>(dampingRatio = 1.0f, stiffness = 1150f)
        } else {
            spring<Float>(dampingRatio = 0.70f, stiffness = 380f)
        }
    val animDropletLeftPx by
        animateFloatAsState(dropletTargetLeftPx, dropletPosSpring, label = "dropX")
    val animDropletTopPx by
        animateFloatAsState(dropletTargetTopPx, dropletPosSpring, label = "dropY")
    val animDropletScale by
        animateFloatAsState(
            targetValue = if (showDroplet) 1f else 0f,
            animationSpec = dropletPosSpring,
            label = "dropScale",
        )
    val showNormalDropletBox =
        (showDroplet || animDropletScale > 0.04f) &&
            activeSecondary != null &&
            !secondaryHiddenForLaunch

    LaunchedEffect(
        cutoutGeometry,
        state.isVisible,
        state.isExpanded,
        state.isDismissingExpanded,
        primaryHiddenForLaunch,
        secondaryHiddenForLaunch,
        isOrientationExiting,
        hasTrailingDroplet,
        activeCompactLeftPx.roundToInt(),
        activeCompactTopPx.roundToInt(),
        activeCompactWidthPx.roundToInt(),
        activeCompactHeightPx.roundToInt(),
        restingDropletLeftPx.roundToInt(),
        restingDropletTopPx.roundToInt(),
        expandedTargetTopPx.roundToInt(),
        fixedExpandedHeightPx,
    ) {
        if (state.isDismissingExpanded || state.isLaunchingExpanded || isOrientationExiting) {
            onTouchableBoundsChanged(emptyList())
        } else if (!state.isVisible) {
            onTouchableBoundsChanged(emptyList())
        } else if (state.isExpanded) {
            onTouchableBoundsChanged(
                listOf(
                    Rect(
                        expandedGeo.leftPx.roundToInt(),
                        expandedTargetTopPx.roundToInt(),
                        (expandedGeo.leftPx + expandedGeo.widthPx).roundToInt(),
                        (expandedTargetTopPx + fixedExpandedHeightPx).roundToInt(),
                    )
                )
            )
        } else {
            val rects = ArrayList<Rect>(2)
            if (!primaryHiddenForLaunch) {
                rects.add(
                    Rect(
                        activeCompactLeftPx.roundToInt(),
                        activeCompactTopPx.roundToInt(),
                        (activeCompactLeftPx + activeCompactWidthPx).roundToInt(),
                        (activeCompactTopPx + activeCompactHeightPx).roundToInt(),
                    )
                )
            }
            if (hasTrailingDroplet && !secondaryHiddenForLaunch) {
                rects.add(
                    Rect(
                        restingDropletLeftPx.roundToInt(),
                        restingDropletTopPx.roundToInt(),
                        (restingDropletLeftPx + dropletSizePx).roundToInt(),
                        (restingDropletTopPx + dropletSizePx).roundToInt(),
                    )
                )
            }
            onTouchableBoundsChanged(rects)
        }
    }

    val horizontalSwipeThresholdPx = with(density) { 18.dp.toPx() }

    Box(modifier = Modifier.fillMaxSize()) {
        // Detached 1:1 Circular Secondary Capsule (renders behind/beside main pill so merge-into-center looks seamless)
        if (showNormalDropletBox) {
            val dropSizeDp = with(density) { dropletSizePx.toDp() }
            val dropRingFrac =
                activeSecondary.progressData
                    ?.takeIf { !it.indeterminate && it.max > 0 }
                    ?.fraction
            val secHasFullArt =
                (activeSecondary.style == IslandTemplateStyle.MEDIA ||
                    activeSecondary.style == IslandTemplateStyle.CALL) &&
                    activeSecondary.largeBitmap != null
            val dropBadgeDp =
                with(density) {
                    if (dropRingFrac != null || secHasFullArt) {
                        (dropletSizePx - 7.6.dp.toPx()).coerceAtLeast(22.dp.toPx()).toDp()
                    } else {
                        (dropletSizePx * 0.61f).coerceAtLeast(20.dp.toPx()).toDp()
                    }
                }
            val dropInteraction = remember { MutableInteractionSource() }
            val dropPressed by dropInteraction.collectIsPressedAsState()
            val dropPressScale by
                animateFloatAsState(
                    targetValue = if (dropPressed) 1.08f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f),
                    label = "dropPressScale",
                )

            Box(
                modifier =
                    Modifier.offset {
                            IntOffset(
                                animDropletLeftPx.roundToInt(),
                                animDropletTopPx.roundToInt(),
                            )
                        }
                        .size(dropSizeDp)
                        .graphicsLayer {
                            scaleX = animDropletScale * dropPressScale
                            scaleY = animDropletScale * dropPressScale
                        }
                        .shadow(if (animDropletScale > 0.55f) 6.dp else 0.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(IslandBlack)
                        .then(
                            if (animDropletScale > 0.55f) Modifier.border(0.8.dp, IslandCompactRim, CircleShape)
                            else Modifier
                        )
                        .pointerInput(horizontalSwipeThresholdPx, cutoutGeometry.anchorEdge) {
                            var accum = 0f
                            var fired = false
                            if (isVertical) {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        accum = 0f
                                        fired = false
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        accum += dragAmount
                                        if (!fired && abs(accum) > horizontalSwipeThresholdPx) {
                                            fired = true
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            val swipeDir =
                                                if (cutoutGeometry.anchorEdge == IslandAnchorEdge.LEFT) {
                                                    if (accum > 0f) 1 else -1
                                                } else {
                                                    if (accum < 0f) 1 else -1
                                                }
                                            interactor.onCompactHorizontalSwipe(swipeDir)
                                        }
                                    },
                                )
                            } else {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        accum = 0f
                                        fired = false
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        accum += dragAmount
                                        if (!fired && abs(accum) > horizontalSwipeThresholdPx) {
                                            fired = true
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            interactor.onCompactHorizontalSwipe(if (accum < 0f) 1 else -1)
                                        }
                                    },
                                )
                            }
                        }
                        .combinedClickable(
                            interactionSource = dropInteraction,
                            indication = null,
                            onClick = {
                                // Tap circular droplet -> morphs circular capsule into elongated main capsule!
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                interactor.switchSecondaryToPrimary()
                            },
                            onLongClick = {
                                // Long-press -> open that activity's host app!
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                interactor.launchContentIntent(
                                    activeSecondary,
                                    IslandLaunchOrigin(
                                        leftPx = animDropletLeftPx.roundToInt(),
                                        topPx = animDropletTopPx.roundToInt(),
                                        rightPx = (animDropletLeftPx + dropletSizePx).roundToInt(),
                                        bottomPx = (animDropletTopPx + dropletSizePx).roundToInt(),
                                        cornerRadiusPx = dropletSizePx * 0.5f,
                                        backgroundColorArgb = IslandBlack.toArgb(),
                                    ),
                                )
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                val dropReveal = animDropletScale.coerceIn(0f, 1f)
                val dropContentAlpha = ((dropReveal - 0.06f) / 0.58f).coerceIn(0f, 1f)
                val dropContentBlurPx =
                    rememberOpticalFocusBlurPx(dropReveal, with(density) { 8.5.dp.toPx() }, focusStiffness = 480f)
                if (dropContentAlpha > 0.01f) {
                    Box(
                        modifier =
                            Modifier.graphicsLayer {
                                alpha = dropContentAlpha
                                renderEffect = buildContentBlurEffect(dropContentBlurPx)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        DrawableOrBitmapBadge(
                            bitmap =
                                if (activeSecondary.style == IslandTemplateStyle.MEDIA ||
                                    activeSecondary.style == IslandTemplateStyle.CALL
                                ) {
                                    activeSecondary.largeBitmap
                                } else {
                                    null
                                },
                            drawable = activeSecondary.smallIcon,
                            accentColor = Color(activeSecondary.accentColorArgb),
                            style = activeSecondary.style,
                            size = dropBadgeDp,
                            cornerRadius = dropBadgeDp / 2,
                            progressRingFraction = dropRingFrac,
                        )
                    }
                }
            }
        }

        // Main Morphing Dynamic Island Container
        if (!isDormantAndTucked && !primaryHiddenForLaunch) {
            val wDp = with(density) { animWidthPx.coerceAtLeast(1f).toDp() }
            val hDp = with(density) { animHeightPx.coerceAtLeast(1f).toDp() }
            val cornerDp = with(density) { animCornerPx.coerceAtLeast(0f).toDp() }
            val shape = RoundedCornerShape(cornerDp)

            // Smooth two-way blur + alpha crossfade between Compact Pill and Expanded Card:
            // - Expanding (0 -> 1): compact pill content blurs & fades out across [0.00..0.44],
            //   while expanded card content gently scales (0.90 -> 1.0) & blurs in across [0.16..0.92].
            // - Collapsing (1 -> 0): expanded card blurs & fades out back to black, then compact pill
            //   content blurs & fades smoothly back in as the shell settles!
            val compactExpandFade = (1f - (expandMorphProgress / 0.44f)).coerceIn(0f, 1f)
            val compactContentReveal =
                if (isDirectCutoutToCardExpand ||
                    state.isDismissingExpanded ||
                    isCollapsingToLyric
                ) {
                    0f
                } else {
                    min(compactExpandFrac, compactExpandFade)
                }
            val compactContentAlpha = ((compactContentReveal - 0.06f) / 0.60f).coerceIn(0f, 1f)
            val compactContentBlurPx =
                rememberOpticalFocusBlurPx(compactContentReveal, with(density) { 8.5.dp.toPx() }, focusStiffness = 420f)
            val showCompactContent = compactContentAlpha > 0.01f

            val expandedRevealRaw = ((expandMorphProgress - 0.16f) / 0.76f).coerceIn(0f, 1f)
            val expandedContentAlpha = ((expandMorphProgress - 0.16f) / 0.54f).coerceIn(0f, 1f)
            val expandedContentBlurPx =
                rememberOpticalFocusBlurPx(expandedRevealRaw, with(density) { 9.5.dp.toPx() }, focusStiffness = 400f)
            val showExpandedContent =
                !isOrientationExiting &&
                    expandedContentAlpha > 0.01f &&
                    (state.isExpanded ||
                        state.isDismissingExpanded ||
                        isCollapsingToLyric ||
                        expandMorphProgress > 0.16f)

            val collapseSwipeThresholdPx = with(density) { 24.dp.toPx() }

            val pillInteraction = remember { MutableInteractionSource() }
            val pillPressed by pillInteraction.collectIsPressedAsState()
            val pillPressScale by
                animateFloatAsState(
                    targetValue = if (pillPressed && !state.isExpanded) 1.045f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f),
                    label = "pillPressScale",
                )

            LaunchedEffect(
                state.isExpanded,
                state.isLaunchingActivity,
                expandedGeo.leftPx.roundToInt(),
                expandedTargetTopPx.roundToInt(),
                expandedGeo.widthPx.roundToInt(),
                fixedExpandedHeightPx,
                expandedCornerDp,
                containerBgColor,
            ) {
                if (state.isExpanded && !state.isLaunchingActivity) {
                    val expCornerPx = with(density) { expandedCornerDp.toPx() }
                    interactor.updateExpandedCardOrigin(
                        IslandLaunchOrigin(
                            leftPx = expandedGeo.leftPx.roundToInt(),
                            topPx = expandedTargetTopPx.roundToInt(),
                            rightPx = (expandedGeo.leftPx + expandedGeo.widthPx).roundToInt(),
                            bottomPx = (expandedTargetTopPx + fixedExpandedHeightPx).roundToInt(),
                            cornerRadiusPx = expCornerPx,
                            backgroundColorArgb = containerBgColor.toArgb(),
                        )
                    )
                } else if (!state.isExpanded) {
                    interactor.updateExpandedCardOrigin(null)
                }
            }

            Box(
                modifier =
                    Modifier.offset {
                            IntOffset(animLeftPx.roundToInt(), animTopPx.roundToInt())
                        }
                        .width(wDp)
                        .height(hDp)
                        .graphicsLayer {
                            scaleX = pillPressScale
                            scaleY = pillPressScale
                        }
                        .shadow(
                            when {
                                animWidthPx <= lensMaskDiameterPx && animHeightPx <= lensMaskDiameterPx -> 0.dp
                                state.isExpanded -> 18.dp
                                else -> 6.dp
                            },
                            shape,
                            clip = false,
                        )
                        .clip(shape)
                        .background(containerBgColor)
                        .then(
                            if (animWidthPx > lensMaskDiameterPx || animHeightPx > lensMaskDiameterPx) {
                                Modifier.border(0.85.dp, containerRimColor, shape)
                            } else {
                                Modifier
                            }
                        )
                        .then(
                            if (!state.isExpanded) {
                                val canSwipeActivities = state.totalCount > 1
                                Modifier.then(
                                        if (canSwipeActivities) {
                                            Modifier.pointerInput(
                                                horizontalSwipeThresholdPx,
                                                cutoutGeometry.anchorEdge,
                                            ) {
                                                var accum = 0f
                                                var fired = false
                                                if (isVertical) {
                                                    detectVerticalDragGestures(
                                                        onDragStart = {
                                                            accum = 0f
                                                            fired = false
                                                        },
                                                        onVerticalDrag = { change, dragAmount ->
                                                            change.consume()
                                                            accum += dragAmount
                                                            if (!fired &&
                                                                abs(accum) >
                                                                    horizontalSwipeThresholdPx
                                                            ) {
                                                                fired = true
                                                                view.performHapticFeedback(
                                                                    HapticFeedbackConstants.CLOCK_TICK
                                                                )
                                                                val swipeDir =
                                                                    if (cutoutGeometry.anchorEdge ==
                                                                        IslandAnchorEdge.LEFT
                                                                    ) {
                                                                        if (accum > 0f) 1 else -1
                                                                    } else {
                                                                        if (accum < 0f) 1 else -1
                                                                    }
                                                                interactor.onCompactHorizontalSwipe(
                                                                    swipeDir
                                                                )
                                                            }
                                                        },
                                                    )
                                                } else {
                                                    detectHorizontalDragGestures(
                                                        onDragStart = {
                                                            accum = 0f
                                                            fired = false
                                                        },
                                                        onHorizontalDrag = { change, dragAmount ->
                                                            change.consume()
                                                            accum += dragAmount
                                                            if (!fired &&
                                                                abs(accum) >
                                                                    horizontalSwipeThresholdPx
                                                            ) {
                                                                fired = true
                                                                view.performHapticFeedback(
                                                                    HapticFeedbackConstants.CLOCK_TICK
                                                                )
                                                                interactor.onCompactHorizontalSwipe(
                                                                    if (accum < 0f) 1 else -1
                                                                )
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .combinedClickable(
                                        interactionSource = pillInteraction,
                                        indication = null,
                                        onClick = {
                                            view.performHapticFeedback(
                                                HapticFeedbackConstants.CONTEXT_CLICK
                                            )
                                            interactor.expandIsland(autoCollapseMs = 0L)
                                        },
                                        onLongClick = {
                                            view.performHapticFeedback(
                                                HapticFeedbackConstants.LONG_PRESS
                                            )
                                            interactor.launchContentIntent(
                                                activeItem,
                                                IslandLaunchOrigin(
                                                    leftPx = animLeftPx.roundToInt(),
                                                    topPx = animTopPx.roundToInt(),
                                                    rightPx = (animLeftPx + animWidthPx).roundToInt(),
                                                    bottomPx = (animTopPx + animHeightPx).roundToInt(),
                                                    cornerRadiusPx = animCornerPx.coerceAtLeast(2f),
                                                    backgroundColorArgb = IslandBlack.toArgb(),
                                                ),
                                            )
                                        },
                                    )
                            } else {
                                Modifier.pointerInput(collapseSwipeThresholdPx, cutoutGeometry.anchorEdge) {
                                    awaitEachGesture {
                                        val down =
                                            awaitFirstDown(
                                                requireUnconsumed = false,
                                                pass = PointerEventPass.Initial,
                                            )
                                        interactor.onUserInteractedInsideExpanded()
                                        val startPos = down.position
                                        do {
                                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                                            val cur =
                                                ev.changes.firstOrNull { it.id == down.id }
                                                    ?: break
                                            val dx = cur.position.x - startPos.x
                                            val dy = cur.position.y - startPos.y
                                            val shouldCollapse =
                                                when (cutoutGeometry.anchorEdge) {
                                                    IslandAnchorEdge.LEFT ->
                                                        dx < -collapseSwipeThresholdPx && abs(dx) > abs(dy) * 1.35f
                                                    IslandAnchorEdge.RIGHT ->
                                                        dx > collapseSwipeThresholdPx && abs(dx) > abs(dy) * 1.35f
                                                    IslandAnchorEdge.TOP ->
                                                        dy < -collapseSwipeThresholdPx && abs(dy) > abs(dx) * 1.35f
                                                }
                                            if (shouldCollapse) {
                                                cur.consume()
                                                interactor.collapseIsland()
                                                break
                                            }
                                        } while (ev.changes.any { it.pressed })
                                    }
                                }
                            }
                        ),
            ) {
                // 1. Compact Pill Layer (content reveals smoothly from blur+transparent to sharp with pill stretch!)
                if (showCompactContent) {
                    if (isVertical && latchedVerticalSpec != null) {
                        VerticalClosingCenterGapCompactLayer(
                            item = activeItem,
                            spec = latchedVerticalSpec!!,
                            spectrumLevels = spectrumLevels,
                            liveContainerTopPx = animTopPx,
                            liveContainerWidthPx = animWidthPx,
                            liveContainerHeightPx = animHeightPx,
                            cutoutCenterYPx = cutoutGeometry.centerY,
                            alpha = compactContentAlpha,
                            blurPx = compactContentBlurPx,
                        )
                    } else {
                        ClosingCenterGapCompactLayer(
                            item = activeItem,
                            spec = latchedCompactSpec,
                            fontSizeSp = latchedCompactFontSizeSp,
                            useTabularTextNums = latchedUseTabularNums,
                            spectrumLevels = spectrumLevels,
                            liveContainerLeftPx = animLeftPx,
                            liveContainerWidthPx = animWidthPx,
                            liveContainerHeightPx = animHeightPx,
                            cutoutCenterXPx = cutoutGeometry.centerX,
                            alpha = compactContentAlpha,
                            blurPx = compactContentBlurPx,
                        )
                    }
                }

                // 2. Expanded Layer (gentle uniform scale 0.90 -> 1.0 + creamy blur & alpha focus-in;
                //    NO squishing into pill aspect ratio!)
                if (showExpandedContent) {
                    val baseUniformScale = 0.90f + 0.10f * expandMorphProgress
                    val overshootX =
                        (animWidthPx / max(1f, fixedExpandedWidthPx.toFloat())).coerceAtLeast(1f)
                    val overshootY =
                        (animHeightPx / max(1f, fixedExpandedHeightPx.toFloat())).coerceAtLeast(1f)
                    val expScaleX = baseUniformScale * overshootX
                    val expScaleY = baseUniformScale * overshootY
                    val expAlignment =
                        when (cutoutGeometry.anchorEdge) {
                            IslandAnchorEdge.LEFT -> Alignment.CenterStart
                            IslandAnchorEdge.RIGHT -> Alignment.CenterEnd
                            IslandAnchorEdge.TOP -> Alignment.TopCenter
                        }
                    val expOrigin =
                        when (cutoutGeometry.anchorEdge) {
                            IslandAnchorEdge.LEFT -> TransformOrigin(0f, 0.5f)
                            IslandAnchorEdge.RIGHT -> TransformOrigin(1f, 0.5f)
                            IslandAnchorEdge.TOP -> TransformOrigin(0.5f, 0f)
                        }

                    Box(
                        modifier =
                            Modifier.fixedLayoutSize(
                                    widthPx = fixedExpandedWidthPx,
                                    heightPx = fixedExpandedHeightPx,
                                    alignment = expAlignment,
                                )
                                .graphicsLayer {
                                    scaleX = expScaleX
                                    scaleY = expScaleY
                                    transformOrigin = expOrigin
                                    alpha = expandedContentAlpha
                                    renderEffect = buildContentBlurEffect(expandedContentBlurPx)
                                }
                    ) {
                        if (activeItem.style == IslandTemplateStyle.MEDIA) {
                            ExpandedNativeMediaContent(
                                item = activeItem,
                                interactor = interactor,
                                outerCornerRadiusDp = expandedCornerDp,
                                extraStartPadPx = extraCutoutStartPadPx,
                                extraEndPadPx = extraCutoutEndPadPx,
                            )
                        } else {
                            ExpandedNativeNotificationContent(
                                item = activeItem,
                                interactor = interactor,
                                nativeEntry = nativeNotifEntry,
                                extraTopPadPx = extraCutoutTopPadPx,
                                extraStartPadPx = extraCutoutStartPadPx,
                                extraEndPadPx = extraCutoutEndPadPx,
                                isInteractive = state.isExpanded,
                                onFallbackClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    interactor.launchContentIntent(
                                        activeItem,
                                        IslandLaunchOrigin(
                                            leftPx = animLeftPx.roundToInt(),
                                            topPx = animTopPx.roundToInt(),
                                            rightPx = (animLeftPx + animWidthPx).roundToInt(),
                                            bottomPx = (animTopPx + animHeightPx).roundToInt(),
                                            cornerRadiusPx = animCornerPx.coerceAtLeast(2f),
                                            backgroundColorArgb = containerBgColor.toArgb(),
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.fixedLayoutSize(
    widthPx: Int,
    heightPx: Int,
    alignment: Alignment = Alignment.Center,
): Modifier =
    this.layout { measurable, constraints ->
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        val boxW =
            if (constraints.hasBoundedWidth) constraints.maxWidth.coerceAtLeast(1) else w
        val boxH =
            if (constraints.hasBoundedHeight) constraints.maxHeight.coerceAtLeast(1) else h
        val pos =
            alignment.align(
                size = IntSize(w, h),
                space = IntSize(boxW, boxH),
                layoutDirection = layoutDirection,
            )
        layout(boxW, boxH) {
            placeable.place(pos)
        }
    }

private fun Modifier.rigidWingPlacement(
    wingWidthPx: Int,
    wingHeightPx: Int,
    alignToRightRim: Boolean,
): Modifier =
    this.layout { measurable, constraints ->
        val w = wingWidthPx.coerceAtLeast(1)
        val h = wingHeightPx.coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        val clipW = if (constraints.hasBoundedWidth) constraints.maxWidth else w
        val clipH = if (constraints.hasBoundedHeight) constraints.maxHeight else h
        val x = if (alignToRightRim) (clipW - w) else 0
        val y = (clipH - h) / 2
        layout(clipW, clipH) {
            placeable.place(x, y)
        }
    }

private fun Modifier.rigidVerticalWingPlacement(
    wingWidthPx: Int,
    wingHeightPx: Int,
    alignToBottomRim: Boolean,
): Modifier =
    this.layout { measurable, constraints ->
        val w = wingWidthPx.coerceAtLeast(1)
        val h = wingHeightPx.coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        val clipW = if (constraints.hasBoundedWidth) constraints.maxWidth else w
        val clipH = if (constraints.hasBoundedHeight) constraints.maxHeight else h
        val x = (clipW - w) / 2
        val y = if (alignToBottomRim) (clipH - h) else 0
        layout(clipW, clipH) {
            placeable.place(x, y)
        }
    }

/**
 * Landscape Vertical Dynamic Island Compact Layer anchored on the LEFT/RIGHT physical camera:
 * - Top wing (above camera): 100% upright app/activity icon badge.
 * - Bottom wing (below camera): 100% upright smart vertical stacked text or 6-bar equalizer.
 * When contracting into the physical camera cutout, only the center gap closes inward vertically
 * without squashing the icon or vertical characters!
 */
@Composable
private fun VerticalClosingCenterGapCompactLayer(
    item: IslandItem,
    spec: IslandOpticalRules.VerticalCapsuleSpec,
    spectrumLevels: FloatArray,
    liveContainerTopPx: Float,
    liveContainerWidthPx: Float,
    liveContainerHeightPx: Float,
    cutoutCenterYPx: Float,
    alpha: Float,
    blurPx: Float = 0f,
) {
    val density = LocalDensity.current
    val fullW = spec.pillWidthPx.coerceAtLeast(1f)
    val fullH = spec.pillHeightPx.coerceAtLeast(1f)
    val rawScaleW = liveContainerWidthPx / fullW
    val rawScaleH = liveContainerHeightPx / fullH
    val isExpandingToCard = liveContainerWidthPx > fullW + 4f
    val uniformScale =
        if (rawScaleW > 1f && rawScaleH > 1f) {
            min(rawScaleW, rawScaleH).coerceAtMost(1.06f)
        } else {
            min(1f, max(rawScaleW, rawScaleH)).coerceAtLeast(0.45f)
        }

    val pillWPx = fullW.roundToInt().coerceAtLeast(1)
    val effectiveContainerHPx =
        if (isExpandingToCard) min(liveContainerHeightPx, fullH * 1.18f) else liveContainerHeightPx
    val spanHPx = (effectiveContainerHPx / uniformScale).roundToInt().coerceAtLeast(2)
    val splitCenterYPx =
        ((cutoutCenterYPx - liveContainerTopPx) / uniformScale)
            .roundToInt()
            .coerceIn(1, spanHPx - 1)
    val botHalfHPx = (spanHPx - splitCenterYPx).coerceAtLeast(1)

    val fixedTopWingPx = spec.topWingHeightPx.roundToInt().coerceAtLeast(1)
    val fixedBotWingPx = spec.bottomWingHeightPx.roundToInt().coerceAtLeast(1)

    val accent = Color(item.accentColorArgb)
    val ringFrac =
        if (item.chipMode == IslandChipMode.PROGRESS_RING) null
        else item.progressData?.takeIf { !it.indeterminate && it.max > 0 }?.fraction
    val iconInsetDp = with(density) { spec.iconOuterInsetPx.toDp() }
    val contentInsetDp = with(density) { spec.contentOuterInsetPx.toDp() }
    val cutoutGapDp = with(density) { spec.cutoutInnerGapPx.toDp() }
    val badgeSizeDp = with(density) { spec.badgeSizePx.toDp() }
    val innerCornerDp = with(density) { spec.badgeInnerCornerPx.toDp() }
    val nudgeXDp = with(density) { spec.iconNudgeXPx.toDp() }
    val nudgeYDp = with(density) { spec.iconNudgeYPx.toDp() }

    val iconWing: @Composable (wingHeightPx: Int, alignToBottomRim: Boolean) -> Unit = { wingHeightPx, alignToBottomRim ->
        Box(
            modifier =
                Modifier.rigidVerticalWingPlacement(
                        wingWidthPx = pillWPx,
                        wingHeightPx = wingHeightPx,
                        alignToBottomRim = alignToBottomRim,
                    )
                    .then(
                        if (alignToBottomRim) Modifier.padding(bottom = iconInsetDp)
                        else Modifier.padding(top = iconInsetDp)
                    ),
            contentAlignment = if (alignToBottomRim) Alignment.BottomCenter else Alignment.TopCenter,
        ) {
            DrawableOrBitmapBadge(
                bitmap =
                    if (item.style == IslandTemplateStyle.MEDIA ||
                        item.style == IslandTemplateStyle.CALL
                    ) {
                        item.largeBitmap
                    } else {
                        null
                    },
                drawable = item.smallIcon,
                accentColor = accent,
                style = item.style,
                size = badgeSizeDp,
                cornerRadius = innerCornerDp,
                progressRingFraction = ringFrac,
                modifier = Modifier.offset(x = nudgeXDp, y = if (alignToBottomRim) -nudgeYDp else nudgeYDp),
            )
        }
    }

    val contentWing: @Composable (wingHeightPx: Int, alignToBottomRim: Boolean) -> Unit = { wingHeightPx, alignToBottomRim ->
        Box(
            modifier =
                Modifier.rigidVerticalWingPlacement(
                        wingWidthPx = pillWPx,
                        wingHeightPx = wingHeightPx,
                        alignToBottomRim = alignToBottomRim,
                    )
                    .then(
                        if (alignToBottomRim) Modifier.padding(top = cutoutGapDp, bottom = contentInsetDp)
                        else Modifier.padding(top = contentInsetDp, bottom = cutoutGapDp)
                    ),
            contentAlignment = if (alignToBottomRim) Alignment.BottomCenter else Alignment.TopCenter,
        ) {
            when (item.chipMode) {
                IslandChipMode.WAVEFORM ->
                    MusicWaveformBars(
                        isPlaying = item.isPlaying,
                        spectrumLevels = spectrumLevels,
                        accentColor = accent,
                        barCount = 6,
                        barWidth = 2.0.dp,
                        maxBarHeight = 14.5.dp,
                    )

                IslandChipMode.CHRONOMETER_DOWN,
                IslandChipMode.CHRONOMETER_UP ->
                    VerticalLiveChronometerText(
                        baseElapsedRealtimeMs = item.chronometerBaseElapsedMs,
                        isCountDown = item.chipMode == IslandChipMode.CHRONOMETER_DOWN,
                        color = accent,
                    )

                IslandChipMode.TEXT ->
                    VerticalCompactChipText(
                        text = item.chipText ?: "",
                        color = Color.White,
                    )

                IslandChipMode.LOADING_INDICATOR ->
                    IslandM3ELoadingIndicator(
                        accentColor = accent,
                        size = 23.dp,
                    )

                IslandChipMode.PROGRESS_RING ->
                    IslandM3ECircularProgress(
                        fraction = item.progressData?.fraction ?: 0f,
                        accentColor = accent,
                        size = 22.dp,
                        strokeWidth = 2.4.dp,
                    )

                IslandChipMode.SMALL_ICON ->
                    DrawableOrBitmapBadge(
                        bitmap = null,
                        drawable = item.smallIcon,
                        accentColor = accent,
                        style = item.style,
                        size = 20.dp,
                        cornerRadius = 10.dp,
                    )

                IslandChipMode.ICON_ONLY -> Unit

                else -> Unit
            }
        }
    }

    Box(
        modifier =
            Modifier.fixedLayoutSize(
                    widthPx = pillWPx,
                    heightPx = spanHPx,
                    alignment =
                        if (isExpandingToCard) {
                            if (spec.isContentOnTop) Alignment.CenterStart else Alignment.CenterEnd
                        } else {
                            Alignment.Center
                        },
                )
                .graphicsLayer {
                    scaleX = uniformScale
                    scaleY = uniformScale
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    this.alpha = alpha
                    renderEffect = buildContentBlurEffect(blurPx)
                }
    ) {
        Layout(
            content = {
                // Top wing (above camera): Text/Waveform on LEFT landscape; Icon on RIGHT landscape
                Box(modifier = Modifier.clipToBounds()) {
                    if (spec.isContentOnTop) {
                        contentWing(fixedTopWingPx, false)
                    } else {
                        iconWing(fixedTopWingPx, false)
                    }
                }
                // Bottom wing (below camera): Icon on LEFT landscape; Text/Waveform on RIGHT landscape
                Box(modifier = Modifier.clipToBounds()) {
                    if (spec.isContentOnTop) {
                        iconWing(fixedBotWingPx, true)
                    } else {
                        contentWing(fixedBotWingPx, true)
                    }
                }
            }
        ) { measurables, _ ->
            val topClip = measurables[0].measure(Constraints.fixed(pillWPx, splitCenterYPx))
            val botClip = measurables[1].measure(Constraints.fixed(pillWPx, botHalfHPx))
            layout(pillWPx, spanHPx) {
                topClip.place(0, 0)
                botClip.place(0, splitCenterYPx)
            }
        }
    }
}

@Composable
private fun ClosingCenterGapCompactLayer(
    item: IslandItem,
    spec: IslandOpticalRules.SymmetricCapsuleSpec,
    fontSizeSp: TextUnit,
    useTabularTextNums: Boolean,
    spectrumLevels: FloatArray,
    liveContainerLeftPx: Float,
    liveContainerWidthPx: Float,
    liveContainerHeightPx: Float,
    cutoutCenterXPx: Float,
    alpha: Float,
    blurPx: Float = 0f,
) {
    val fullW = spec.pillWidthPx.coerceAtLeast(1f)
    val fullH = spec.pillHeightPx.coerceAtLeast(1f)

    // Single continuous scale & single persistent composition tree across rest, overshoot,
    // center-gap switch, cutout entrance, and card morph:
    // - Never recreates MusicWaveformBars (eliminating the initial 1-frame flash on bounce).
    // - Never clamps CompactRightWing below its full wingWidthPx (eliminating the "改至 B12"
    //   rightward jump during pop-out!).
    val rawScaleW = liveContainerWidthPx / fullW
    val rawScaleH = liveContainerHeightPx / fullH
    val isExpandingToCard = liveContainerHeightPx > fullH + 4f
    val uniformScale =
        if (rawScaleW > 1f && rawScaleH > 1f) {
            min(rawScaleW, rawScaleH).coerceAtMost(1.06f)
        } else {
            min(1f, max(rawScaleW, rawScaleH)).coerceAtLeast(0.45f)
        }

    val effectiveContainerWPx =
        if (isExpandingToCard) min(liveContainerWidthPx, fullW * 1.18f) else liveContainerWidthPx
    val spanWPx = (effectiveContainerWPx / uniformScale).roundToInt().coerceAtLeast(2)
    val pillHPx = fullH.roundToInt().coerceAtLeast(1)
    val splitCenterPx =
        if (isExpandingToCard) {
            (spanWPx / 2).coerceIn(1, spanWPx - 1)
        } else {
            ((cutoutCenterXPx - liveContainerLeftPx) / uniformScale)
                .roundToInt()
                .coerceIn(1, spanWPx - 1)
        }
    val rightHalfWPx = (spanWPx - splitCenterPx).coerceAtLeast(1)

    val fixedLeftWingPx = spec.leftWingWidthPx.roundToInt().coerceAtLeast(1)
    val fixedRightWingPx = spec.rightWingWidthPx.roundToInt().coerceAtLeast(1)

    Box(
        modifier =
            Modifier.fixedLayoutSize(
                    widthPx = spanWPx,
                    heightPx = pillHPx,
                    alignment = if (isExpandingToCard) Alignment.TopCenter else Alignment.Center,
                )
                .graphicsLayer {
                    scaleX = uniformScale
                    scaleY = uniformScale
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    this.alpha = alpha
                    renderEffect = buildContentBlurEffect(blurPx)
                }
    ) {
        Layout(
            content = {
                Box(modifier = Modifier.clipToBounds()) {
                    if (!spec.isTextPlacedOnLeft) {
                        CompactIconWing(
                            item = item,
                            spec = spec,
                            fixedWingWidthPx = fixedLeftWingPx,
                            fixedPillHeightPx = pillHPx,
                            alignToRightRim = false,
                        )
                    } else {
                        CompactContentWing(
                            item = item,
                            spec = spec,
                            fixedWingWidthPx = fixedLeftWingPx,
                            fixedPillHeightPx = pillHPx,
                            alignToRightRim = false,
                            fontSizeSp = fontSizeSp,
                            useTabularTextNums = useTabularTextNums,
                            spectrumLevels = spectrumLevels,
                        )
                    }
                }
                Box(modifier = Modifier.clipToBounds()) {
                    if (!spec.isTextPlacedOnLeft) {
                        CompactContentWing(
                            item = item,
                            spec = spec,
                            fixedWingWidthPx = fixedRightWingPx,
                            fixedPillHeightPx = pillHPx,
                            alignToRightRim = true,
                            fontSizeSp = fontSizeSp,
                            useTabularTextNums = useTabularTextNums,
                            spectrumLevels = spectrumLevels,
                        )
                    } else {
                        CompactIconWing(
                            item = item,
                            spec = spec,
                            fixedWingWidthPx = fixedRightWingPx,
                            fixedPillHeightPx = pillHPx,
                            alignToRightRim = true,
                        )
                    }
                }
            }
        ) { measurables, _ ->
            val leftClip = measurables[0].measure(Constraints.fixed(splitCenterPx, pillHPx))
            val rightClip = measurables[1].measure(Constraints.fixed(rightHalfWPx, pillHPx))
            layout(spanWPx, pillHPx) {
                leftClip.place(0, 0)
                rightClip.place(splitCenterPx, 0)
            }
        }
    }
}

@Composable
private fun CompactIconWing(
    item: IslandItem,
    spec: IslandOpticalRules.SymmetricCapsuleSpec,
    fixedWingWidthPx: Int,
    fixedPillHeightPx: Int,
    alignToRightRim: Boolean,
) {
    val density = LocalDensity.current
    val accent = Color(item.accentColorArgb)
    val ringFrac =
        if (item.chipMode == IslandChipMode.PROGRESS_RING) null
        else item.progressData?.takeIf { !it.indeterminate && it.max > 0 }?.fraction

    val outerInsetDp = with(density) { spec.leftOuterInsetPx.toDp() }
    val badgeSizeDp = with(density) { spec.leftBadgeSizePx.toDp() }
    val innerCornerDp = with(density) { spec.leftInnerCornerPx.toDp() }
    val nudgeXDp = with(density) { (if (alignToRightRim) -spec.iconNudgeXPx else spec.iconNudgeXPx).toDp() }
    val nudgeYDp = with(density) { spec.iconNudgeYPx.toDp() }

    Box(
        modifier =
            Modifier.rigidWingPlacement(
                    wingWidthPx = fixedWingWidthPx,
                    wingHeightPx = fixedPillHeightPx,
                    alignToRightRim = alignToRightRim,
                )
                .then(
                    if (alignToRightRim) Modifier.padding(end = outerInsetDp)
                    else Modifier.padding(start = outerInsetDp)
                ),
        contentAlignment = if (alignToRightRim) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        DrawableOrBitmapBadge(
            bitmap =
                if (item.style == IslandTemplateStyle.MEDIA ||
                    item.style == IslandTemplateStyle.CALL
                ) {
                    item.largeBitmap
                } else {
                    null
                },
            drawable = item.smallIcon,
            accentColor = accent,
            style = item.style,
            size = badgeSizeDp,
            cornerRadius = innerCornerDp,
            progressRingFraction = ringFrac,
            modifier = Modifier.offset(x = nudgeXDp, y = nudgeYDp),
        )
    }
}

@Composable
private fun CompactContentWing(
    item: IslandItem,
    spec: IslandOpticalRules.SymmetricCapsuleSpec,
    fixedWingWidthPx: Int,
    fixedPillHeightPx: Int,
    alignToRightRim: Boolean,
    fontSizeSp: TextUnit,
    useTabularTextNums: Boolean,
    spectrumLevels: FloatArray,
) {
    val density = LocalDensity.current
    val cutoutGapDp = with(density) { spec.rightCutoutGapPx.toDp() }
    val outerInsetDp = with(density) { spec.rightOuterInsetPx.toDp() }

    Box(
        modifier =
            Modifier.rigidWingPlacement(
                    wingWidthPx = fixedWingWidthPx,
                    wingHeightPx = fixedPillHeightPx,
                    alignToRightRim = alignToRightRim,
                )
                .then(
                    if (alignToRightRim) Modifier.padding(start = cutoutGapDp, end = outerInsetDp)
                    else Modifier.padding(start = outerInsetDp, end = cutoutGapDp)
                ),
        contentAlignment = if (alignToRightRim) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        CompactRightContentRaw(
            item = item,
            fontSizeSp = fontSizeSp,
            useTabularTextNums = useTabularTextNums,
            allowEllipsis = spec.isRightContentClamped,
            spectrumLevels = spectrumLevels,
        )
    }
}

private val EmptySpectrumForMeasure = FloatArray(6)

@Composable
private fun CompactRightContentRaw(
    item: IslandItem,
    fontSizeSp: TextUnit,
    useTabularTextNums: Boolean,
    allowEllipsis: Boolean,
    spectrumLevels: FloatArray = EmptySpectrumForMeasure,
) {
    val accent = Color(item.accentColorArgb)
    val overflowMode = if (allowEllipsis) TextOverflow.Ellipsis else TextOverflow.Clip

    when (item.chipMode) {
        IslandChipMode.WAVEFORM ->
            MusicWaveformBars(
                isPlaying = item.isPlaying,
                spectrumLevels = spectrumLevels,
                accentColor = accent,
                barCount = 6,
                barWidth = 2.10.dp,
                maxBarHeight = 15.6.dp,
            )

        IslandChipMode.CHRONOMETER_DOWN,
        IslandChipMode.CHRONOMETER_UP ->
            LiveChronometerText(
                baseElapsedRealtimeMs = item.chronometerBaseElapsedMs,
                isCountDown = item.chipMode == IslandChipMode.CHRONOMETER_DOWN,
                color = accent,
                fontSize = fontSizeSp,
                fontWeight = FontWeight.Bold,
                overflow = overflowMode,
            )

        IslandChipMode.TEXT ->
            if (allowEllipsis) {
                MarqueeIslandText(
                    text = item.chipText ?: "",
                    color = Color.White,
                    fontSize = fontSizeSp,
                    fontWeight = FontWeight.SemiBold,
                    tabularNums = useTabularTextNums,
                )
            } else {
                IslandText(
                    text = item.chipText ?: "",
                    color = Color.White,
                    fontSize = fontSizeSp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    tabularNums = useTabularTextNums,
                )
            }

        IslandChipMode.LOADING_INDICATOR ->
            IslandM3ELoadingIndicator(
                accentColor = accent,
                size = 25.dp,
            )

        IslandChipMode.PROGRESS_RING ->
            IslandM3ECircularProgress(
                fraction = item.progressData?.fraction ?: 0f,
                accentColor = accent,
                size = 24.dp,
                strokeWidth = 2.5.dp,
            )

        IslandChipMode.SMALL_ICON ->
            DrawableOrBitmapBadge(
                bitmap = null,
                drawable = item.smallIcon,
                accentColor = accent,
                style = item.style,
                size = 21.dp,
                cornerRadius = 10.5.dp,
            )

        IslandChipMode.ICON_ONLY -> Unit

        else -> {}
    }
}

private data class SyncRightMeasureResult(
    val widthPx: Int,
    val fontSizeSp: TextUnit,
    val useTabularTextNums: Boolean,
)

private fun buildExactCompactMeasureStyle(
    fontSizeSp: TextUnit,
    fontWeight: FontWeight,
    tabularNums: Boolean,
): TextStyle =
    TextStyle(
        fontSize = fontSizeSp,
        fontWeight = fontWeight,
        letterSpacing =
            if (tabularNums) 0.sp else if (fontSizeSp.value < 11.5f) (-0.35).sp else (-0.15).sp,
        fontFeatureSettings = if (tabularNums) "tnum" else null,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle =
            LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.Both,
                mode = LineHeightStyle.Mode.Tight,
            ),
    )

/**
 * Synchronously measures the exact pixel width (and dual-capsule auto-fit font size when needed)
 * of the compact capsule's right wing on Frame 0 via [TextMeasurer] — completely eliminating the
 * 1-frame `SubcomposeLayout` fallback delay that previously made `"改至 B12"` shift rightward.
 */
private fun measureCompactRightContentSync(
    item: IslandItem,
    hasTrailingDroplet: Boolean,
    cutout: CutoutGeometry,
    leftSafeLimitPx: Float,
    rightSafeLimitPx: Float,
    density: Density,
    textMeasurer: TextMeasurer,
): SyncRightMeasureResult {
    // Keep full legible font size (14.2.sp single / 13.8.sp dual) and stretch the capsule
    // horizontally rather than shrinking text into micro-fonts!
    val baseSp = if (hasTrailingDroplet) 13.8.sp else 14.2.sp
    return when (item.chipMode) {
        IslandChipMode.WAVEFORM -> {
            val w = with(density) { (2.10.dp * 6 + 1.9.dp * 5).roundToPx() }
            SyncRightMeasureResult(w, baseSp, true)
        }

        IslandChipMode.LOADING_INDICATOR ->
            SyncRightMeasureResult(with(density) { 25.dp.roundToPx() }, baseSp, true)

        IslandChipMode.PROGRESS_RING ->
            SyncRightMeasureResult(with(density) { 24.dp.roundToPx() }, baseSp, true)

        IslandChipMode.SMALL_ICON ->
            SyncRightMeasureResult(with(density) { 21.dp.roundToPx() }, baseSp, true)

        IslandChipMode.ICON_ONLY -> SyncRightMeasureResult(0, baseSp, true)

        IslandChipMode.CHRONOMETER_DOWN,
        IslandChipMode.CHRONOMETER_UP,
        IslandChipMode.TEXT -> {
            val isChrono = item.chipMode != IslandChipMode.TEXT
            val sample =
                if (!isChrono) {
                    item.chipText.orEmpty()
                } else {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val deltaSec =
                        (if (item.chipMode == IslandChipMode.CHRONOMETER_DOWN) {
                            max(0L, item.chronometerBaseElapsedMs - nowElapsed)
                        } else {
                            max(0L, nowElapsed - item.chronometerBaseElapsedMs)
                        }) / 1000L
                    val hrs = deltaSec / 3600L
                    when {
                        hrs >= 10L -> "88:88:88"
                        hrs >= 1L -> "8:88:88"
                        else -> "88:88"
                    }
                }
            if (sample.isEmpty()) {
                return SyncRightMeasureResult(0, baseSp, true)
            }

            val weight = if (isChrono) FontWeight.Bold else FontWeight.SemiBold
            val wAtBase =
                textMeasurer
                    .measure(
                        text = AnnotatedString(sample),
                        style = buildExactCompactMeasureStyle(baseSp, weight, tabularNums = true),
                        maxLines = 1,
                        softWrap = false,
                    )
                    .size
                    .width
            SyncRightMeasureResult(wAtBase, baseSp, true)
        }

        else -> SyncRightMeasureResult(0, baseSp, true)
    }
}
