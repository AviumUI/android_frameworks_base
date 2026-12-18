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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.approachLayout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.modifiers.clickableWithoutFocus
import com.android.compose.modifiers.surfaceShadow
import com.android.compose.modifiers.thenIf
import com.android.mechanics.behavior.VerticalExpandContainerSpec
import com.android.mechanics.behavior.verticalExpandContainerBackground
import com.android.mechanics.compose.modifier.motionDriver
import com.android.mechanics.compose.modifier.rememberMotionDriverState
import com.android.systemui.qs.ui.composable.TileRevealFlag
import com.android.systemui.res.R
import com.android.systemui.scene.ui.composable.OverlayPanel.Colors
import com.android.systemui.scene.ui.composable.OverlayPanel.rememberPanelExpansionMotion
import com.android.systemui.shade.ui.ShadeColors.shadePanel
import com.android.systemui.shade.ui.composable.OverlayScrim
import com.android.systemui.shared.Flags.enableSurfaceShadow
import kotlin.math.ceil
import kotlin.math.min

/** Renders a lightweight, vertically-expandable UI container, as an overlay. */
@Composable
fun ContentScope.OverlayPanel(
    panelElement: ElementKey,
    // TODO(b/519611921): Remove once unified_shade_dimensions is enabled by default.
    alignmentOnWideScreens: Alignment.Horizontal,
    // TODO(b/519611921): Remove once unified_shade_dimensions is enabled by default.
    statusBarHeightPx: Int,
    dimensions: ShadeContainerDimensions?,
    enableTransparency: Boolean,
    addShadow: Boolean,
    onScrimClicked: () -> Unit,
    modifier: Modifier = Modifier,
    isFullBleed: Boolean = false,
    chasingScrimAlphaTarget: (() -> Float)? = null,
    onBackgroundPlaced: (bounds: Rect, topRadius: Float, bottomRadius: Float) -> Unit = { _, _, _ ->
    },
    header: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val panelAlignment =
        when (dimensions?.horizontalAlignment ?: alignmentOnWideScreens) {
            Alignment.Start -> Alignment.TopStart
            Alignment.End -> Alignment.TopEnd
            else -> Alignment.TopCenter
        }
    val isFullWidth = ShadeDimens.IsFullWidth
    val panelSpec =
        if (isFullBleed) {
            remember { VerticalExpandContainerSpec(isFloating = false, radius = 0.dp) }
        } else {
            rememberPanelExpansionMotion(isFullWidth = isFullWidth)
        }

    val panelMargins =
        dimensions?.let { Modifier.padding(it.margins) }
            ?: Modifier.panelContainerPadding(
                isFullWidth,
                alignmentOnWideScreens,
                statusBarHeightPx,
            )

    Box(modifier) {
        OverlayScrim(
            showBackgroundColor = if (isFullBleed) true else enableTransparency,
            backgroundColor =
                if (isFullBleed) Colors.fullBleedBackground(enableTransparency) else null,
            chasingAlphaTarget = if (isFullBleed) chasingScrimAlphaTarget else null,
            onClicked = onScrimClicked,
        )

        Box(
            modifier = Modifier.fillMaxSize().thenIf(!isFullBleed) { panelMargins },
            contentAlignment = panelAlignment,
        ) {
            VerticalExpandContainer(
                panelElement = panelElement,
                panelSpec = panelSpec,
                panelWidth = dimensions?.width ?: dimensionResource(R.dimen.overlay_panel_width),
                enableTransparency = enableTransparency,
                addShadow = addShadow && !isFullBleed,
                isFullBleed = isFullBleed,
                onEmptySpaceClicked = onScrimClicked,
                onBackgroundPlaced = onBackgroundPlaced,
                header = header.takeIf { isFullWidth },
                content = content,
            )
        }

        if (!isFullWidth) {
            header()
        }
    }
}

/**
 * A container that is vertically expandable.
 *
 * This component applies a vertical overscroll effect and utilizes performance optimizations during
 * expansion/reveal animations.
 */
@Composable
fun ContentScope.VerticalExpandContainer(
    panelElement: ElementKey,
    panelSpec: VerticalExpandContainerSpec,
    panelWidth: Dp,
    enableTransparency: Boolean,
    addShadow: Boolean,
    isFullBleed: Boolean = false,
    onEmptySpaceClicked: (() -> Unit)? = null,
    onBackgroundPlaced: (bounds: Rect, topRadius: Float, bottomRadius: Float) -> Unit = { _, _, _ ->
    },
    header: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val panelCornerRadiusPx = with(LocalDensity.current) { panelSpec.radius.toPx() }
    val panelBackgroundColor =
        if (isFullBleed) {
            Color.Transparent
        } else {
            Colors.panelBackground(enableTransparency)
        }
    var panelTopPx by remember { mutableFloatStateOf(0f) }

    Panel(
        backgroundColor = panelBackgroundColor,
        spec = panelSpec,
        isFullBleed = isFullBleed,
        onEmptySpaceClicked = onEmptySpaceClicked,
        modifier =
            Modifier.overscroll(verticalOverscrollEffect)
                .element(panelElement)
                .thenIf(!panelSpec.isFloating && !isFullBleed) {
                    Modifier.drawBehind {
                        val bleedHeight = ceil(panelTopPx).coerceAtLeast(0f)
                        if (bleedHeight > 0f && size.height > 0f) {
                            drawRect(
                                color = panelBackgroundColor,
                                topLeft = Offset(0f, -bleedHeight),
                                size = Size(size.width, bleedHeight),
                            )
                        }
                    }
                }
                .thenIf(addShadow) {
                    if (enableSurfaceShadow()) {
                        Modifier.surfaceShadow(shape = RoundedCornerShape(panelSpec.radius))
                    } else {
                        Modifier.shadow(
                            elevation = 6.dp,
                            shape = RoundedCornerShape(panelSpec.radius),
                        )
                    }
                }
                .then(
                    if (TileRevealFlag.isEnabledInDualShade) {
                        var containerHeight by remember { mutableFloatStateOf(Float.NaN) }
                        Modifier.onSizeChanged { containerHeight = it.height.toFloat() }
                            .motionDriver(
                                state = rememberMotionDriverState(input = { containerHeight }),
                                label = "VerticalExpandContainer",
                            )
                    } else Modifier
                )
                .then(if (isFullBleed) Modifier.fillMaxSize() else Modifier.width(panelWidth))
                // TODO(440566878): Investigate if this can be optimized by replacing with
                // onLayoutRectChanged.
                .onPlaced { coordinates ->
                    val rawBounds = coordinates.boundsInWindow()
                    panelTopPx = coordinates.boundsInWindow(clipBounds = false).top
                    val bounds =
                        if (!panelSpec.isFloating && rawBounds.top > 0f) {
                            rawBounds.copy(top = 0f)
                        } else {
                            rawBounds
                        }
                    val isTopRounded = panelSpec.isFloating
                    val bottomRadius: Float =
                        min(
                            panelCornerRadiusPx,
                            if (isTopRounded) bounds.height / 2 else bounds.height,
                        )
                    val topRadius = if (isTopRounded) bottomRadius else 0f
                    onBackgroundPlaced(bounds, topRadius, bottomRadius)
                },
        header = header,
        content = {
            Box(
                Modifier
                    // Prevent this element from resizing during the container reveal animation.
                    // The parent clips the content, so remeasuring the children (especially text)
                    // on every frame is unnecessary and can cause performance issues (jank).
                    .approachLayout(
                        isMeasurementApproachInProgress = { layoutState.isTransitioning() }
                    ) { measurable, constraints ->
                        if (layoutState.currentTransition == null) {
                            return@approachLayout measurable.measure(constraints).run {
                                layout(width, height) { place(0, 0) }
                            }
                        }

                        // Make sure that this layout node has the same size as at rest.
                        val widthAtRest = lookaheadSize.width
                        val fixedWidthConstraints =
                            constraints.copy(minWidth = widthAtRest, maxWidth = widthAtRest)
                        measurable.measure(fixedWidthConstraints).run {
                            layout(width, height) { place(IntOffset.Zero) }
                        }
                    }
            ) {
                content()
            }
        },
    )
}

@Composable
private fun ContentScope.Panel(
    backgroundColor: Color,
    spec: VerticalExpandContainerSpec,
    isFullBleed: Boolean = false,
    onEmptySpaceClicked: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)?,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            modifier
                .disableSwipesWhenScrolling()
                .thenIf(!isFullBleed) {
                    Modifier.verticalExpandContainerBackground(backgroundColor, spec)
                }
                .then(
                    if (isFullBleed && onEmptySpaceClicked != null) {
                        Modifier.clickableWithoutFocus(
                            onClick = onEmptySpaceClicked,
                            interactionSource = null,
                            indication = null,
                        )
                    } else {
                        Modifier.consumePanelTaps()
                    }
                )
    ) {
        Column(
            modifier =
                if (isFullBleed) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                }
        ) {
            header?.invoke()
            content()
        }
    }
}

private fun Modifier.consumePanelTaps(): Modifier = this.pointerInput(Unit) { detectTapGestures() }

@Composable
@Deprecated(
    "Remove once unified_shade_dimensions is enabled by default",
    ReplaceWith("ShadeDimens.Notifications.margins"),
)
private fun Modifier.panelContainerPadding(
    isFullWidthPanel: Boolean,
    alignment: Alignment.Horizontal,
    statusBarHeightPx: Int,
): Modifier {
    if (isFullWidthPanel) {
        return this
    }
    val panelMarginHorizontal = dimensionResource(R.dimen.overlay_panel_margin_horizontal)
    val panelMarginFromMiddle = dimensionResource(R.dimen.overlay_panel_margin_from_middle)
    val halfScreenWidth = LocalConfiguration.current.screenWidthDp.dp / 2
    val (startPadding, endPadding) =
        when (alignment) {
            // On wide screens, the overlay panel width is limited to half the screen width (minus
            // margins).
            Alignment.Start -> panelMarginHorizontal to halfScreenWidth + panelMarginFromMiddle
            Alignment.End -> halfScreenWidth + panelMarginFromMiddle to panelMarginHorizontal
            else -> panelMarginHorizontal to panelMarginHorizontal
        }
    val paddings = PaddingValues(start = startPadding, end = endPadding)
    val layoutDirection = LocalLayoutDirection.current
    return windowInsetsPadding(
        WindowInsets.safeDrawing
            .union(WindowInsets(top = statusBarHeightPx))
            .union(
                WindowInsets(
                    left = paddings.calculateLeftPadding(layoutDirection),
                    right = paddings.calculateRightPadding(layoutDirection),
                )
            )
    )
}

object OverlayPanel {
    object Colors {
        @Composable
        @ReadOnlyComposable
        fun panelBackground(transparencyEnabled: Boolean): Color {
            return Color(
                shadePanel(
                    context = LocalContext.current,
                    blurSupported = transparencyEnabled,
                    withScrim = false,
                )
            )
        }

        @Composable
        @ReadOnlyComposable
        fun fullBleedBackground(transparencyEnabled: Boolean): Color {
            val base = panelBackground(transparencyEnabled)
            return if (transparencyEnabled) {
                base.copy(alpha = (base.alpha * 0.78f).coerceIn(0.42f, 0.78f))
            } else {
                base
            }
        }
    }

    object Dimensions {
        val PanelCornerRadius: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(R.dimen.overlay_panel_shape_radius)
    }

    @Composable
    fun rememberPanelExpansionMotion(isFullWidth: Boolean): VerticalExpandContainerSpec {
        val radius = Dimensions.PanelCornerRadius
        return remember(radius, isFullWidth) {
            VerticalExpandContainerSpec(isFloating = !isFullWidth, radius = radius)
        }
    }
}
