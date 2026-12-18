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

package com.android.systemui.qs.ui.composable

import android.content.Intent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.platform.LocalContext
import com.android.systemui.qs.panels.ui.compose.AviumShadeHooks
import com.android.systemui.qs.panels.ui.compose.LocalQsModularWidgetRenderers
import com.android.systemui.qs.panels.ui.compose.QsModularWidgetRenderers
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.PlatformSliderDefaults
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.gesture.gesturesDisabled
import com.android.compose.lifecycle.DisposableEffectWithLifecycle
import com.android.compose.lifecycle.LaunchedEffectWithLifecycle
import com.android.compose.modifiers.thenIf
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.internal.jank.Cuj
import com.android.internal.jank.InteractionJankMonitor
import com.android.systemui.Flags
import com.android.systemui.blur.ui.composable.blur
import com.android.systemui.brightness.ui.compose.BrightnessSliderContainer
import com.android.systemui.brightness.ui.compose.BrightnessSliderDimensions
import com.android.systemui.brightness.ui.compose.ContainerColors
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.development.ui.compose.BuildNumber
import com.android.systemui.development.ui.viewmodel.BuildNumberViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.notifications.ui.composable.SnoozableHeadsUpPlaceholder
import com.android.systemui.qs.composefragment.ui.GridAnchor
import com.android.systemui.qs.flags.QsDetailedView
import com.android.systemui.qs.panels.shared.flags.QsLayoutMode
import com.android.systemui.qs.panels.shared.model.QsShadeComponent
import com.android.systemui.qs.panels.shared.model.QsShadeComponentOrdering
import com.android.systemui.qs.panels.ui.compose.EditMode
import com.android.systemui.qs.panels.ui.compose.TileDetails
import com.android.systemui.qs.panels.ui.compose.LocalQsOverPullPx
import com.android.systemui.qs.panels.ui.compose.LocalQsPaginationConfig
import com.android.systemui.qs.panels.ui.compose.LocalQsTileBaseRowIndex
import com.android.systemui.qs.panels.ui.compose.LocalQsWaterfallProgress
import com.android.systemui.qs.panels.ui.compose.QsPaginationConfig
import com.android.systemui.qs.panels.ui.compose.TileGrid
import com.android.systemui.qs.panels.ui.compose.qsWaterfallRow
import com.android.systemui.qs.panels.ui.compose.toolbar.Toolbar
import com.android.systemui.qs.panels.ui.viewmodel.QsShadeComponentsViewModel
import com.android.systemui.qs.panels.ui.viewmodel.toolbar.ToolbarViewModel
import com.android.systemui.qs.tiles.dialog.AudioDetailsViewModel
import com.android.systemui.qs.ui.composable.QuickSettingsShade.systemGestureExclusionInShade
import com.android.systemui.qs.ui.viewmodel.QuickSettingsContainerViewModel
import com.android.systemui.qs.ui.viewmodel.QuickSettingsShadeOverlayActionsViewModel
import com.android.systemui.qs.ui.viewmodel.QuickSettingsShadeOverlayContentViewModel
import com.android.systemui.res.R
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.ui.composable.Overlay
import com.android.systemui.scene.ui.composable.OverlayPanel
import com.android.systemui.scene.ui.composable.ShadeDimens
import com.android.systemui.shade.shared.flag.DualShadeFlag
import com.android.systemui.shade.ui.composable.ChipHighlightModel
import com.android.systemui.shade.ui.composable.OverlayShadeHeader
import com.android.systemui.shade.ui.composable.QuickSettingsEditorialHeader
import com.android.systemui.shade.ui.composable.QuickSettingsOverlayHeader
import com.android.systemui.shade.ui.composable.QuickSettingsOverlayPrivacyChip
import com.android.systemui.statusbar.notification.stack.shared.model.ShadeScrimBounds
import com.android.systemui.statusbar.notification.stack.shared.model.ShadeScrimShape
import com.android.systemui.statusbar.notification.stack.ui.view.NotificationScrollView
import com.android.systemui.statusbar.notification.stack.ui.viewmodel.NotificationsPlaceholderViewModel
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.AudioStreamSliderViewModel
import com.android.systemui.volume.panel.component.volume.ui.composable.VolumeSlider
import com.android.systemui.volume.panel.component.volume.ui.composable.VolumeSliderDimensions
import dagger.Lazy
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

@SysUISingleton
class QuickSettingsShadeOverlay
@Inject
constructor(
    private val actionsViewModelFactory: QuickSettingsShadeOverlayActionsViewModel.Factory,
    private val contentViewModelFactory: QuickSettingsShadeOverlayContentViewModel.Factory,
    private val quickSettingsContainerViewModelFactory: QuickSettingsContainerViewModel.Factory,
    private val notificationStackScrollView: Lazy<NotificationScrollView>,
    private val notificationsPlaceholderViewModelFactory: NotificationsPlaceholderViewModel.Factory,
) : Overlay {

    override val key = Overlays.QuickSettingsShade

    private val actionsViewModel: QuickSettingsShadeOverlayActionsViewModel by lazy {
        actionsViewModelFactory.create()
    }

    override val userActions: Flow<Map<UserAction, UserActionResult>> = actionsViewModel.actions

    override val alwaysCompose: Boolean = DualShadeFlag.isEnabled

    override suspend fun activate(): Nothing {
        actionsViewModel.activate()
    }

    @Composable
    override fun ContentScope.Content(modifier: Modifier) {
        val coroutineScope = rememberCoroutineScope()
        val contentViewModel =
            rememberViewModel("QuickSettingsShadeOverlayContent", key = coroutineScope) {
                contentViewModelFactory.create(coroutineScope)
            }
        val useBrightnessMirrorInOverlay = useBrightnessMirrorInOverlay()
        val quickSettingsContainerViewModel =
            rememberViewModel("QuickSettingsShadeOverlayContainer") {
                quickSettingsContainerViewModelFactory.create(
                    supportsBrightnessMirroring = useBrightnessMirrorInOverlay
                )
            }
        val hunPlaceholderViewModel =
            rememberViewModel("QuickSettingsShadeOverlayPlaceholder") {
                notificationsPlaceholderViewModelFactory.create(Overlays.QuickSettingsShade)
            }

        val showBrightnessMirror =
            quickSettingsContainerViewModel.brightnessSliderViewModel.showMirror
        val contentAlphaFromBrightnessMirror by
            animateFloatAsState(if (showBrightnessMirror) 0f else 1f)

        val targetBlurRadiusPx: Float by
            remember(layoutState) {
                derivedStateOf {
                    contentViewModel.calculateTargetBlurRadius(layoutState.transitionState)
                }
            }
        val animatedBlurRadiusPx: Float by
            animateFloatAsState(targetValue = targetBlurRadiusPx, label = "NSOverlay-blurRadius")

        // Set the bounds to null when the QuickSettings overlay disappears.
        DisposableEffectWithLifecycle(Unit) {
            onDispose {
                contentViewModel.onPanelShapeInWindowChanged(null)
                contentViewModel.onShadeOverlayBoundsChanged(null)
            }
        }

        DisposableEffectWithLifecycle(contentViewModel.isDualShade) {
            // If Dual Shade got disabled while this overlay was shown, the overlay should be
            // replaced. This can happen when the device is folded.
            contentViewModel.replaceOverlayIfStale()

            onDispose {}
        }

        val shadeDimensions =
            if (Flags.unifiedShadeDimensions()) ShadeDimens.QuickSettings else null
        val isFullBleed = ShadeDimens.IsFullWidth
        val scrimMidHideCaught = remember { booleanArrayOf(false) }
        val lastScrimTransitionRef = remember { arrayOfNulls<TransitionState.Transition>(1) }
        val chasingScrimAlphaTarget: (() -> Float)? =
            if (isFullBleed) {
                remember(layoutState) {
                    {
                        when (val ts = layoutState.transitionState) {
                            is TransitionState.Idle -> {
                                lastScrimTransitionRef[0] = null
                                scrimMidHideCaught[0] = false
                                if (Overlays.QuickSettingsShade in ts.currentOverlays) 1f else 0f
                            }
                            is TransitionState.Transition ->
                                when {
                                    (ts.fromContent == Overlays.NotificationsShade &&
                                        ts.toContent == Overlays.QuickSettingsShade) ||
                                        (ts.fromContent == Overlays.QuickSettingsShade &&
                                            ts.toContent == Overlays.NotificationsShade) -> {
                                        lastScrimTransitionRef[0] = ts
                                        scrimMidHideCaught[0] = false
                                        1f
                                    }
                                    ts.toContent == Overlays.QuickSettingsShade -> {
                                        if (lastScrimTransitionRef[0] !== ts) {
                                            val prev = lastScrimTransitionRef[0]
                                            scrimMidHideCaught[0] =
                                                prev != null &&
                                                    (prev.fromContent == Overlays.QuickSettingsShade ||
                                                        prev.toContent == Overlays.QuickSettingsShade)
                                            lastScrimTransitionRef[0] = ts
                                        }
                                        val committedToOpen =
                                            (ts as? TransitionState.Transition.ShowOrHideOverlay)
                                                ?.isEffectivelyShown ?: true
                                        if (!ts.isUserInputOngoing) {
                                            if (committedToOpen) 1f else 0f
                                        } else if (scrimMidHideCaught[0]) {
                                            // Mid-hide catch: immediately reverse scrim smoothly
                                            // back toward full opacity alongside the caught tiles.
                                            1f
                                        } else {
                                            // Completely independent of button show/hide threshold:
                                            // smooth continuous ramp driven by slower chase spring.
                                            (ts.progress / 0.55f).coerceIn(0f, 1f)
                                        }
                                    }
                                    ts.fromContent == Overlays.QuickSettingsShade -> {
                                        lastScrimTransitionRef[0] = ts
                                        scrimMidHideCaught[0] = false
                                        val stillShown =
                                            (ts as? TransitionState.Transition.ShowOrHideOverlay)
                                                ?.isEffectivelyShown ?: false
                                        if (!ts.isUserInputOngoing) {
                                            if (stillShown) 1f else 0f
                                        } else if (ts.progress <= 0.02f) {
                                            1f
                                        } else {
                                            // Clears smoothly & more slowly after buttons vanish at 72dp.
                                            (1f - ts.progress / 0.65f).coerceIn(0f, 1f)
                                        }
                                    }
                                    Overlays.QuickSettingsShade in ts.currentOverlays -> {
                                        lastScrimTransitionRef[0] = ts
                                        1f
                                    }
                                    else -> {
                                        lastScrimTransitionRef[0] = ts
                                        scrimMidHideCaught[0] = false
                                        0f
                                    }
                                }
                        }
                    }
                }
            } else {
                null
            }

        Box(
            modifier =
                modifier
                    .graphicsLayer { alpha = contentAlphaFromBrightnessMirror }
                    .blur("QS-Overlay") { animatedBlurRadiusPx }
                    .thenIf(showBrightnessMirror) { Modifier.gesturesDisabled() }
        ) {
            OverlayPanel(
                panelElement = QuickSettingsShade.Elements.Panel,
                alignmentOnWideScreens = Alignment.End,
                statusBarHeightPx = contentViewModel.statusBarHeightPx,
                dimensions = shadeDimensions,
                enableTransparency = contentViewModel.isTransparencyEnabled,
                addShadow = contentViewModel.addShadow,
                isFullBleed = isFullBleed,
                chasingScrimAlphaTarget = chasingScrimAlphaTarget,
                onScrimClicked = {
                    if (quickSettingsContainerViewModel.editModeViewModel.isEditing) {
                        quickSettingsContainerViewModel.editModeViewModel.stopEditing()
                    } else {
                        contentViewModel.onScrimClicked()
                    }
                },
                onBackgroundPlaced = { bounds, topRadius, bottomRadius ->
                    contentViewModel.onShadeOverlayBoundsChanged(bounds)
                    contentViewModel.onPanelShapeInWindowChanged(
                        ShadeScrimShape(
                            bounds = ShadeScrimBounds(bounds),
                            topRadius = topRadius.roundToInt(),
                            bottomRadius = bottomRadius.roundToInt(),
                        )
                    )
                },
                header = {
                    if (contentViewModel.showHeader && !isFullBleed) {
                        val headerViewModel = quickSettingsContainerViewModel.shadeHeaderViewModel
                        OverlayShadeHeader(
                            viewModel = headerViewModel,
                            notificationsHighlight = headerViewModel.inactiveChipHighlight,
                            quickSettingsHighlight = ChipHighlightModel.Strong,
                            showClock = true,
                            modifier = Modifier.element(QuickSettingsShade.Elements.StatusBar),
                        )
                    }
                },
            ) {
                QuickSettingsContainer(
                    contentViewModel = contentViewModel,
                    containerViewModel = quickSettingsContainerViewModel,
                    modifier = if (isFullBleed) Modifier.fillMaxSize() else Modifier,
                )
            }
            SnoozableHeadsUpPlaceholder(
                tag = "QSShadeOverlay",
                stackScrollView = notificationStackScrollView.get(),
                viewModel = hunPlaceholderViewModel,
            )
        }
    }
}

/** The possible states of the `ShadeBody`. */
private sealed interface ShadeBodyState {
    data object Editing : ShadeBodyState

    data object TileDetails : ShadeBodyState

    data object Default : ShadeBodyState
}

@Composable
@ReadOnlyComposable
private fun useBrightnessMirrorInOverlay(): Boolean {
    // The `config_useBrightnessMirrorInOverlay` config is true by default. If false, the Quick
    // Settings shade overlay will remain visible during brightness adjustments.
    return LocalResources.current.getBoolean(R.bool.config_useBrightnessMirrorInOverlay)
}

@Composable
private fun ContentScope.QuickSettingsContainer(
    contentViewModel: QuickSettingsShadeOverlayContentViewModel,
    containerViewModel: QuickSettingsContainerViewModel,
    modifier: Modifier = Modifier,
) {
    val isEditing = containerViewModel.editModeViewModel.isEditing
    val tileDetails =
        if (QsDetailedView.isEnabled) {
            containerViewModel.detailsViewModel.activeTileDetails
        } else {
            null
        }

    val accessibilityTitle =
        when {
            isEditing -> stringResource(R.string.accessibility_desc_quick_settings_edit)
            (QsDetailedView.isEnabled && tileDetails != null) -> tileDetails.title
            else -> stringResource(R.string.accessibility_desc_quick_settings)
        }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffectWithLifecycle(focusRequester) {
        // Request focus on the content container without user interaction so that the user
        // can press the tab key once to enter the quick settings area. Without this line, the
        // user has to tab through unrelated views of the higher view hierarchy level.
        focusRequester.requestFocus()
    }

    var currentHeight by remember { mutableIntStateOf(0) }

    val currentTargetState =
        when {
            isEditing -> ShadeBodyState.Editing
            tileDetails != null -> ShadeBodyState.TileDetails
            else -> ShadeBodyState.Default
        }

    LaunchedEffectWithLifecycle(Unit) { contentViewModel.detectIsShadeTouchable() }

    val fadeInDelay =
        LocalResources.current.getInteger(
            R.integer.quick_settings_shade_overlay_content_transition_fade_in_delay
        )
    val fadeInDuration =
        LocalResources.current.getInteger(
            R.integer.quick_settings_shade_overlay_content_transition_fade_in_duration
        )
    val fadeOutDuration =
        LocalResources.current.getInteger(
            R.integer.quick_settings_shade_overlay_content_transition_fade_out_duration
        )

    val animatedTransitionState = remember { SeekableTransitionState(currentTargetState) }
    val contentTransition =
        rememberTransition(animatedTransitionState, "QuickSettingsContentTransition")
    LaunchedEffectWithLifecycle(currentTargetState) {
        animatedTransitionState.animateTo(currentTargetState)
    }

    val coroutineScope = rememberCoroutineScope()
    DisposableEffectWithLifecycle(Unit) {
        // Since the content is always composed, reset any pending animations when this content
        // becomes invisible. Otherwise, the animation may get paused and resumed when this overlay
        // becomes visible again.
        onDispose {
            coroutineScope.launch { animatedTransitionState.snapTo(ShadeBodyState.Default) }
        }
    }

    val transitionJankMonitor = remember(animatedTransitionState) { TransitionJankMonitor() }
    val view = LocalView.current
    LaunchedEffectWithLifecycle(
        view,
        contentTransition.currentState,
        contentTransition.targetState,
        contentTransition.isRunning,
    ) {
        transitionJankMonitor.track(
            view = view,
            currentState = contentTransition.currentState,
            targetState = contentTransition.targetState,
            isRunning = contentTransition.isRunning,
        )
    }

    val density = LocalDensity.current
    val statusBarTopDp =
        maxOf(
            with(density) { contentViewModel.statusBarHeightPx.toDp() },
            with(density) { WindowInsets.statusBars.getTop(density).toDp() },
            with(density) { WindowInsets.displayCutout.getTop(density).toDp() },
        )
    val navBarBottomDp =
        maxOf(
            with(density) { WindowInsets.navigationBars.getBottom(density).toDp() },
            24.dp,
        )
    val isQsClosedIdle =
        remember(layoutState) {
            {
                val ts = layoutState.transitionState
                ts is TransitionState.Idle && Overlays.QuickSettingsShade !in ts.currentOverlays
            }
        }
    val tileHeight = dimensionResource(R.dimen.common_tile_default_tile_height)
    val tileVerticalMargin = dimensionResource(R.dimen.qs_tile_margin_vertical)
    val verticalPadding = QuickSettingsShade.Dimensions.VerticalPadding
    val brightnessTrackHeight = QuickSettingsShade.Dimensions.brightnessSliderDimensions.trackHeight
    val volumeTrackHeight = QuickSettingsShade.Dimensions.VolumeSliderDimensions.trackHeight
    val volumeExtraPadding = QuickSettingsShade.Dimensions.VolumeSliderExtraPadding
    val configScreenHeightDp = LocalConfiguration.current.screenHeightDp.dp

    BoxWithConstraints(modifier = modifier) {
        val isFullBleed = ShadeDimens.IsFullWidth
        val paginationConfig: QsPaginationConfig? =
            if (isFullBleed) {
                val containerHeightDp =
                    if (maxHeight != Dp.Infinity && maxHeight > 0.dp) {
                        maxHeight
                    } else {
                        configScreenHeightDp
                    }
                // Editorial header + separator. Media, Brightness, and Volume are now first-class
                // 2D modular tiles inside the grid, so the grid receives the full vertical span.
                val editorialHeaderReserve = 84.dp + verticalPadding
                // Reserve comfortable bottom margin for PagerDots + nav bar + thumb close zone.
                val pagerAndBottomReserve = 64.dp + navBarBottomDp + verticalPadding
                val rowPitch = tileHeight + tileVerticalMargin
                val availableGridHeightDp =
                    (containerHeightDp -
                            statusBarTopDp -
                            editorialHeaderReserve -
                            pagerAndBottomReserve)
                        .coerceAtLeast(tileHeight * 2 + tileVerticalMargin)
                val deviceMaxRows =
                    ((availableGridHeightDp + tileVerticalMargin) / rowPitch)
                        .toInt()
                        .coerceIn(3, 7)
                val liveMaxRows = deviceMaxRows
                remember(liveMaxRows, deviceMaxRows, isQsClosedIdle) {
                    QsPaginationConfig(
                        maxRowsPerPage = liveMaxRows,
                        editMaxRowsPerPage = deviceMaxRows,
                        isQsClosedIdle = isQsClosedIdle,
                    )
                }
            } else {
                null
            }

        CompositionLocalProvider(LocalQsPaginationConfig provides paginationConfig) {
            contentTransition.AnimatedContent(
                modifier =
                    Modifier.thenIf(isFullBleed) { Modifier.fillMaxSize() }
                        .focusRequester(focusRequester)
                        .focusable()
                        .onLayoutRectChanged { currentHeight = it.height }
                        .semantics { paneTitle = accessibilityTitle }
                        .sysuiResTag("quick_settings_container"),
                transitionSpec = {
                    fadeIn(tween(fadeInDuration, delayMillis = fadeInDelay)) togetherWith
                        fadeOut(tween(fadeOutDuration))
                },
            ) { state ->
                when (state) {
                    ShadeBodyState.Editing -> {
                        val showScrollbar =
                            booleanResource(R.bool.config_enableScrollbarInDualShadeQSEditMode)
                        val horizontalPadding = QuickSettingsShade.Dimensions.HorizontalPadding
                        val editExitSwipeThresholdPx = with(density) { 36.dp.toPx() }
                        val editExitSlidePx = with(density) { 40.dp.toPx() }
                        val editExitAlpha =
                            remember(layoutState) {
                                {
                                    when (val ts = layoutState.transitionState) {
                                        is TransitionState.Transition ->
                                            if (ts.fromContent == Overlays.QuickSettingsShade) {
                                                (1f - ts.progress * 1.45f).coerceIn(0f, 1f)
                                            } else {
                                                1f
                                            }
                                        is TransitionState.Idle ->
                                            if (Overlays.QuickSettingsShade in ts.currentOverlays) 1f
                                            else 0f
                                    }
                                }
                            }

                        Box(
                            modifier =
                                Modifier.fillMaxSize().graphicsLayer {
                                    val a = editExitAlpha()
                                    alpha = a
                                    val s = 0.94f + 0.06f * a
                                    scaleX = s
                                    scaleY = s
                                    translationY = -editExitSlidePx * (1f - a)
                                }
                        ) {
                            // If the scrollbar is enabled, the horizontal padding will be
                            // set in the scrollable content instead of in the container so
                            // that to position the scrollbar at the edge.
                            EditMode(
                                viewModel = containerViewModel.editModeViewModel,
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .thenIf(isFullBleed) {
                                            Modifier.padding(top = statusBarTopDp)
                                        }
                                        .padding(
                                            top =
                                                if (isFullBleed) 0.dp
                                                else QuickSettingsShade.Dimensions.VerticalPadding,
                                            bottom = QuickSettingsShade.Dimensions.VerticalPadding,
                                        )
                                        .thenIf(!showScrollbar && !isFullBleed) {
                                            Modifier.padding(horizontal = horizontalPadding)
                                        },
                            )

                            // Bottom-edge swipe-up intercepts the gesture pill and exits back to
                            // Control Center first rather than abruptly tearing down the overlay.
                            Box(
                                modifier =
                                    Modifier.align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(navBarBottomDp + 24.dp)
                                        .pointerInput(containerViewModel.editModeViewModel) {
                                            awaitEachGesture {
                                                val down =
                                                    awaitFirstDown(requireUnconsumed = false)
                                                var totalDx = 0f
                                                var totalDy = 0f
                                                var triggered = false
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change =
                                                        event.changes.firstOrNull {
                                                            it.id == down.id
                                                        } ?: event.changes.firstOrNull() ?: break
                                                    if (!change.pressed) break
                                                    val delta = change.positionChange()
                                                    totalDx += delta.x
                                                    totalDy += delta.y
                                                    if (
                                                        !triggered &&
                                                            totalDy <= -editExitSwipeThresholdPx &&
                                                            abs(totalDy) > abs(totalDx) * 1.15f
                                                    ) {
                                                        triggered = true
                                                        change.consume()
                                                        containerViewModel.editModeViewModel
                                                            .stopEditing()
                                                        break
                                                    }
                                                }
                                            }
                                        }
                            )
                        }
                    }

                    ShadeBodyState.TileDetails -> {
                        TileDetails(
                            modifier =
                                Modifier.thenIf(isFullBleed) {
                                    Modifier.padding(top = statusBarTopDp)
                                },
                            containerViewModel.detailsViewModel,
                            initialHeight = { currentHeight },
                        )
                    }

                    ShadeBodyState.Default -> {
                        QuickSettingsLayout(
                            qsContainerViewModel = containerViewModel,
                            contentViewModel = contentViewModel,
                            toolbarViewModelFactory = contentViewModel.toolbarViewModelFactory,
                            buildNumberViewModelFactory =
                                contentViewModel.buildNumberViewModelFactory,
                            isTransparencyEnabled = contentViewModel.isTransparencyEnabled,
                            volumeSliderViewModel = contentViewModel.volumeSliderViewModel,
                            audioDetailsViewModelFactory =
                                contentViewModel.audioDetailsViewModelFactory,
                            statusBarTopDp = statusBarTopDp,
                            modifier =
                                Modifier.sysuiResTag("quick_settings_panel")
                                    .thenIf(isFullBleed) { Modifier.fillMaxSize() },
                        )
                    }
                }
            }
        }
    }
}

/** Column containing Brightness and QS tiles. */
@Composable
private fun ContentScope.QuickSettingsLayout(
    qsContainerViewModel: QuickSettingsContainerViewModel,
    contentViewModel: QuickSettingsShadeOverlayContentViewModel,
    toolbarViewModelFactory: ToolbarViewModel.Factory,
    buildNumberViewModelFactory: BuildNumberViewModel.Factory,
    isTransparencyEnabled: Boolean,
    volumeSliderViewModel: AudioStreamSliderViewModel?,
    audioDetailsViewModelFactory: AudioDetailsViewModel.Factory,
    statusBarTopDp: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val isFullBleed = ShadeDimens.IsFullWidth
    val fullBleedScrollState = rememberScrollState()
    val overPullPxProvider = LocalQsOverPullPx.current
    val swipeDistancePx = with(LocalDensity.current) { 300.dp.toPx() }
    val isQsClosedIdle by
        remember(layoutState) {
            derivedStateOf {
                val ts = layoutState.transitionState
                ts is TransitionState.Idle && Overlays.QuickSettingsShade !in ts.currentOverlays
            }
        }
    if (isFullBleed) {
        LaunchedEffect(isQsClosedIdle) {
            if (isQsClosedIdle) {
                fullBleedScrollState.scrollTo(0)
            }
        }
    }

    val revealLatched = remember { booleanArrayOf(false) }
    val midHideCaught = remember { booleanArrayOf(false) }
    val lastTransitionRef = remember { arrayOfNulls<TransitionState.Transition>(1) }
    val waterfallProgress: (() -> Float)? =
        if (isFullBleed) {
            remember(layoutState, overPullPxProvider, swipeDistancePx) {
                {
                    val overPullPx = overPullPxProvider?.invoke()?.coerceAtLeast(0f) ?: 0f
                    val overP = if (swipeDistancePx > 0f) overPullPx / swipeDistancePx else 0f
                    when (val ts = layoutState.transitionState) {
                        is TransitionState.Idle -> {
                            lastTransitionRef[0] = null
                            midHideCaught[0] = false
                            val isOpen = Overlays.QuickSettingsShade in ts.currentOverlays
                            revealLatched[0] = isOpen
                            // Return -1f sentinel when fully closed & idle so every row's spring
                            // immediately resets to exact pos=0f, vel=0f before the next swipe!
                            if (isOpen) 1f + overP * 0.85f else -1f
                        }
                        is TransitionState.Transition -> {
                            when {
                                ts.toContent == Overlays.QuickSettingsShade -> {
                                    val p = ts.progress
                                    if (lastTransitionRef[0] !== ts) {
                                        val prev = lastTransitionRef[0]
                                        val wasMidHide =
                                            prev != null &&
                                                (prev.fromContent == Overlays.QuickSettingsShade ||
                                                    (prev.toContent == Overlays.QuickSettingsShade &&
                                                        revealLatched[0]))
                                        lastTransitionRef[0] = ts
                                        midHideCaught[0] = wasMidHide
                                        // Track whether this pull-down crossed 72dp or caught mid-hide!
                                        revealLatched[0] = wasMidHide || p >= 0.24f
                                    }
                                    if (!ts.isUserInputOngoing) {
                                        val committedToOpen =
                                            (ts as? TransitionState.Transition.ShowOrHideOverlay)
                                                ?.isEffectivelyShown ?: true
                                        if (!committedToOpen) {
                                            // Cancelled before commit: complete full exit animation if
                                            // cards had appeared, else stay hard-locked hidden (-1f).
                                            val wasShown = revealLatched[0]
                                            if (wasShown) 0f else -1f
                                        } else {
                                            // Committed to open: settle cleanly to rest (1f) and
                                            // immediately accept follow-up downward over-pull!
                                            revealLatched[0] = true
                                            1f + overP * 0.85f
                                        }
                                    } else if (midHideCaught[0]) {
                                        // Mid-hide interruption: skip 72dp dead-zone and -1f snap
                                        // so receding tiles smoothly reverse back open on pixel 1!
                                        revealLatched[0] = true
                                        1f + ((p + overP).coerceAtLeast(0f) * 0.55f)
                                    } else {
                                        // Measured OPPO ColorOS 17 symmetric 72dp threshold (72/300 = 0.24f):
                                        // Pulling down past 72dp reveals buttons; dragging back up above
                                        // 72dp smoothly hides them; before crossing 72dp on a fresh swipe,
                                        // return -1f to hard-lock hidden synchronously on frame 1!
                                        if (p >= 0.24f) {
                                            revealLatched[0] = true
                                            val continuousStretch =
                                                ((p + overP) - 0.24f).coerceAtLeast(0f) * 0.65f
                                            1f + continuousStretch
                                        } else if (revealLatched[0]) {
                                            // Dragged back up above 72dp after revealing: smooth exit!
                                            0f
                                        } else {
                                            // Fresh pull-down below 72dp: synchronous hard-lock at initial pos!
                                            -1f
                                        }
                                    }
                                }
                                ts.fromContent == Overlays.QuickSettingsShade -> {
                                    lastTransitionRef[0] = ts
                                    midHideCaught[0] = false
                                    val p = ts.progress
                                    if (ts.isUserInputOngoing && overP > 0.001f && p <= 0.02f) {
                                        // Dragging DOWN on an already-open QuickSettingsShade:
                                        // deliver the exact same progressive rubber-band over-pull
                                        // & widening inter-row gaps as the initial pull-down!
                                        revealLatched[0] = true
                                        1f + overP * 0.85f
                                    } else if (!ts.isUserInputOngoing) {
                                        val stillShown =
                                            (ts as? TransitionState.Transition.ShowOrHideOverlay)
                                                ?.isEffectivelyShown ?: false
                                        revealLatched[0] = stillShown
                                        // On release: immediately target 0f (dismiss) or 1f (cancel)
                                        // so every row finishes its full exit animation before STL
                                        // unmounts the overlay!
                                        if (stillShown) 1f + overP * 0.85f else 0f
                                    } else {
                                        // Symmetric 72dp upward hide threshold (0.24f of 300dp):
                                        // Below 72dp: subtle upward thumb compression, buttons stay visible.
                                        // Crossing 72dp: trigger full hide animation to 0f immediately!
                                        if (p >= 0.24f) {
                                            revealLatched[0] = false
                                            0f
                                        } else {
                                            revealLatched[0] = true
                                            1f - (p / 0.24f) * 0.12f
                                        }
                                    }
                                }
                                Overlays.QuickSettingsShade in ts.currentOverlays -> {
                                    lastTransitionRef[0] = ts
                                    1f + overP * 0.85f
                                }
                                else -> {
                                    lastTransitionRef[0] = ts
                                    revealLatched[0] = false
                                    0f
                                }
                            }
                        }
                    }
                }
            }
        } else {
            null
        }

    CompositionLocalProvider(LocalQsWaterfallProgress provides waterfallProgress) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .thenIf(isFullBleed) {
                    Modifier.fillMaxSize()
                        .verticalScroll(fullBleedScrollState, overscrollEffect = null)
                        .padding(top = statusBarTopDp)
                }
                .padding(horizontal = QuickSettingsShade.Dimensions.HorizontalPadding),
    ) {
        val toolbarViewModel =
            rememberViewModel("QuickSettingsLayout") { toolbarViewModelFactory.create() }

        if (isFullBleed) {
            QuickSettingsOverlayPrivacyChip(
                qsContainerViewModel.shadeHeaderViewModel,
                modifier =
                    Modifier.zIndex(1f)
                        .qsWaterfallRow(rowIndex = 0, progressProvider = waterfallProgress, minScale = 0.96f),
            )
            QuickSettingsEditorialHeader(
                viewModel = qsContainerViewModel.shadeHeaderViewModel,
                headerElement = QuickSettingsShade.Elements.Header,
                statusBarElement = QuickSettingsShade.Elements.StatusBar,
                actions = {
                    Toolbar(
                        modifier =
                            Modifier.sysuiResTag("quick_settings_toolbar")
                                .element(QuickSettingsShade.Elements.Toolbar),
                        viewModel = toolbarViewModel,
                        isFullyVisible = { layoutState.isIdle(contentKey) },
                        compactHeaderStyle = true,
                    )
                },
                modifier = Modifier.zIndex(1f).qsWaterfallRow(rowIndex = 0, progressProvider = waterfallProgress, minScale = 0.96f),
            )
            VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
        } else {
            VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
            QuickSettingsOverlayPrivacyChip(
                qsContainerViewModel.shadeHeaderViewModel,
                modifier = Modifier.padding(bottom = QuickSettingsShade.Dimensions.ShortPadding),
            )
            Toolbar(
                modifier =
                    Modifier.sysuiResTag("quick_settings_toolbar")
                        .element(QuickSettingsShade.Elements.Toolbar)
                        .fillMaxWidth()
                        .requiredHeight(QuickSettingsShade.Dimensions.ToolbarHeight),
                viewModel = toolbarViewModel,
                isFullyVisible = { layoutState.isIdle(contentKey) },
            )
            VerticalSeparator(QuickSettingsShade.Dimensions.ToolbarBottomPadding)
        }

        val shadeProvider = AviumShadeHooks.provider
        if (isFullBleed && shadeProvider != null) {
            val context = LocalContext.current
            val modularRenderers =
                remember(
                    shadeProvider,
                    qsContainerViewModel,
                    contentViewModel,
                    volumeSliderViewModel,
                    audioDetailsViewModelFactory,
                ) {
                    QsModularWidgetRenderers { widgetId, colSpan, rowSpan, slotModifier ->
                        with(shadeProvider) {
                            when (widgetId) {
                                "media" ->
                                    RenderModularMediaTile(
                                        colSpan = colSpan,
                                        rowSpan = rowSpan,
                                        mediaViewModelFactory =
                                            qsContainerViewModel.mediaViewModelFactory,
                                        onDismissed = qsContainerViewModel::onMediaSwipeToDismiss,
                                        onOpenMusicApp = {
                                            try {
                                                val musicIntent =
                                                    Intent.makeMainSelectorActivity(
                                                            Intent.ACTION_MAIN,
                                                            Intent.CATEGORY_APP_MUSIC,
                                                        )
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(musicIntent)
                                                contentViewModel.shadeInteractor
                                                    .collapseQuickSettingsShade(
                                                        loggingReason = "avium media idle tile clicked"
                                                    )
                                            } catch (_: Throwable) {
                                                // No default music app installed.
                                            }
                                        },
                                        modifier =
                                            slotModifier.element(QuickSettingsShade.Elements.Media),
                                    )
                                "brightness" ->
                                    RenderModularBrightnessTile(
                                        colSpan = colSpan,
                                        rowSpan = rowSpan,
                                        viewModel = qsContainerViewModel.brightnessSliderViewModel,
                                        isIdle = {
                                            layoutState.transitionState is TransitionState.Idle
                                        },
                                        modifier = slotModifier,
                                    )
                                "volume" ->
                                    RenderModularVolumeTile(
                                        colSpan = colSpan,
                                        rowSpan = rowSpan,
                                        viewModel = volumeSliderViewModel,
                                        isIdle = {
                                            layoutState.transitionState is TransitionState.Idle
                                        },
                                        onOpenDetails = {
                                            qsContainerViewModel.detailsViewModel
                                                .onVolumeSettingsButtonClicked(
                                                    audioDetailsViewModelFactory.create()
                                                )
                                        },
                                        modifier = slotModifier,
                                    )
                            }
                        }
                    }
                }

            CompositionLocalProvider(
                LocalQsTileBaseRowIndex provides 1,
                LocalQsModularWidgetRenderers provides modularRenderers,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().element(QuickSettingsShade.Elements.Tiles)
                ) {
                    GridAnchor()
                    TileGrid(
                        viewModel = qsContainerViewModel.tileGridViewModel,
                        modifier = Modifier.fillMaxWidth(),
                        enableRevealEffect = false,
                    )
                }
            }
            return@Column
        }

        // Create the QsShadeComponentsViewModel only if layout mode is enabled
        val shadeComponentsViewModel =
            if (QsLayoutMode.isEnabled) {
                rememberViewModel("QuickSettingsLayout") {
                    qsContainerViewModel.shadeComponentsViewModelFactory.create(isDualShade = true)
                }
            } else {
                null
            }

        val orderedComponents =
            shadeComponentsViewModel?.qsShadeComponents?.elements
                ?: listOf(
                    QsShadeComponent.MEDIA,
                    QsShadeComponent.BRIGHTNESS,
                    QsShadeComponent.TILES_GRID,
                )
        val tileRowsReserve = (LocalQsPaginationConfig.current?.maxRowsPerPage ?: 4) + 1
        var nextWaterfallRow = 1
        var mediaRowIndex = 1
        var slidersRowIndex = 1
        var tileBaseRowIndex = 2
        for (component in orderedComponents) {
            when (component) {
                QsShadeComponent.MEDIA ->
                    if (qsContainerViewModel.showMedia) {
                        mediaRowIndex = nextWaterfallRow
                        nextWaterfallRow += 1
                    }
                QsShadeComponent.BRIGHTNESS -> {
                    slidersRowIndex = nextWaterfallRow
                    nextWaterfallRow += 1
                }
                QsShadeComponent.TILES_GRID -> {
                    tileBaseRowIndex = nextWaterfallRow
                    nextWaterfallRow += tileRowsReserve
                }
            }
        }

        CompositionLocalProvider(LocalQsTileBaseRowIndex provides tileBaseRowIndex) {
        QuickSettingsLayoutContent(
            buildNumberViewModelFactory = buildNumberViewModelFactory,
            showMedia = qsContainerViewModel.showMedia,
            shadeComponentsViewModel = shadeComponentsViewModel,
            media = {
                Box(
                    modifier =
                        Modifier.fillMaxWidth()
                            .zIndex(1f)
                            .qsWaterfallRow(
                                rowIndex = mediaRowIndex,
                                progressProvider = waterfallProgress,
                                minScale = 0.94f,
                            )
                            .element(QuickSettingsShade.Elements.Media)
                ) {
                    Media(
                        viewModelFactory = qsContainerViewModel.mediaViewModelFactory,
                        presentationStyle = MediaPresentationStyle.Compact,
                        behavior = QuickSettingsContainerViewModel.mediaUiBehavior,
                        onDismissed = qsContainerViewModel::onMediaSwipeToDismiss,
                        modifier = Modifier,
                        location = Media.Location.QS,
                    )
                }
            },
            sliders = {
                Column(
                    modifier =
                        Modifier.fillMaxWidth()
                            .zIndex(1f)
                            .qsWaterfallRow(
                                rowIndex = slidersRowIndex,
                                progressProvider = waterfallProgress,
                                minScale = 0.94f,
                            )
                            .element(QuickSettingsShade.Elements.Sliders)
                ) {
                if (qsContainerViewModel.isBrightnessSliderVisible) {
                    Box(
                        Modifier.systemGestureExclusionInShade(
                            enabled = { layoutState.transitionState is TransitionState.Idle }
                        )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            BrightnessSliderContainer(
                                viewModel = qsContainerViewModel.brightnessSliderViewModel,
                                containerColors =
                                    ContainerColors(
                                        idleColor = Color.Transparent,
                                        mirrorColor =
                                            OverlayPanel.Colors.panelBackground(
                                                isTransparencyEnabled
                                            ),
                                    ),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                dimensions =
                                    QuickSettingsShade.Dimensions.brightnessSliderDimensions,
                            )
                            if (contentViewModel.isNightLightButtonVisible) {
                                Spacer(Modifier.width(8.dp))
                                NightLightButton(viewModel = contentViewModel)
                            }
                        }
                    }
                }

                if (volumeSliderViewModel != null) {
                    val volumeSliderState by
                        volumeSliderViewModel.slider.collectAsStateWithLifecycle()

                    VerticalSeparator(QuickSettingsShade.Dimensions.VolumeSliderExtraPadding)
                    Box(
                        Modifier.systemGestureExclusionInShade(
                            enabled = { layoutState.transitionState is TransitionState.Idle }
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VolumeSlider(
                                modifier = Modifier.weight(1f),
                                showLabel = false,
                                state = volumeSliderState,
                                onValueChange = { newValue: Float ->
                                    volumeSliderViewModel.onValueChanged(
                                        volumeSliderState,
                                        newValue,
                                    )
                                },
                                onValueChangeFinished = {
                                    volumeSliderViewModel.onValueChangeFinished()
                                },
                                onIconTapped = {
                                    volumeSliderViewModel.toggleMuted(volumeSliderState)
                                },
                                sliderColors = PlatformSliderDefaults.defaultPlatformSliderColors(),
                                hapticsViewModelFactory =
                                    volumeSliderViewModel.getSliderHapticsViewModelFactory(),
                                dimensions = QuickSettingsShade.Dimensions.VolumeSliderDimensions,
                            )
                            Spacer(Modifier.width(8.dp))
                            IconButton(
                                modifier =
                                    Modifier.size(
                                        QuickSettingsShade.Dimensions.VolumeSliderDimensions
                                            .trackHeight
                                    ),
                                colors =
                                    IconButtonDefaults.iconButtonColors(
                                        containerColor =
                                            LocalAndroidColorScheme.current.surfaceEffect1,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                    ),
                                onClick = {
                                    qsContainerViewModel.detailsViewModel
                                        .onVolumeSettingsButtonClicked(
                                            audioDetailsViewModelFactory.create()
                                        )
                                },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_tuner),
                                    contentDescription = stringResource(R.string.volume_settings),
                                    modifier =
                                        Modifier.size(
                                            QuickSettingsShade.Dimensions.VolumeSliderDimensions
                                                .iconSize
                                        ),
                                )
                            }
                        }
                    }
                }
                }
            },
            tiles = {
                Column(
                    modifier = Modifier.fillMaxWidth().element(QuickSettingsShade.Elements.Tiles)
                ) {
                    GridAnchor()
                    TileGrid(
                        viewModel = qsContainerViewModel.tileGridViewModel,
                        modifier = Modifier.fillMaxWidth(),
                        enableRevealEffect =
                            if (ShadeDimens.IsFullWidth) false else TileRevealFlag.isEnabledInDualShade,
                    )
                }
            },
        )
        }
    }
    }
}

@Composable
private fun ContentScope.QuickSettingsLayoutContent(
    buildNumberViewModelFactory: BuildNumberViewModel.Factory,
    showMedia: Boolean,
    shadeComponentsViewModel: QsShadeComponentsViewModel?,
    media: @Composable ColumnScope.() -> Unit,
    sliders: @Composable ColumnScope.() -> Unit,
    tiles: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val buildNumberViewModel =
        rememberViewModel("QuickSettingsShadeOverlay.BuildNumber") {
            buildNumberViewModelFactory.create()
        }

    if (shadeComponentsViewModel != null) {
        QuickSettingsLayoutWithAdaptiveScrolling(
            buildNumberViewModel = buildNumberViewModel,
            ordering = shadeComponentsViewModel.qsShadeComponents,
            showMedia = showMedia,
            media = media,
            sliders = sliders,
            tiles = tiles,
            modifier = modifier,
        )
    } else {
        LegacyQuickSettingsLayoutContent(
            buildNumberViewModel = buildNumberViewModel,
            showMedia = showMedia,
            media = media,
            sliders = sliders,
            tiles = tiles,
            modifier = modifier,
        )
    }
}

@Composable
private fun ContentScope.QuickSettingsLayoutWithAdaptiveScrolling(
    buildNumberViewModel: BuildNumberViewModel,
    ordering: QsShadeComponentOrdering,
    showMedia: Boolean,
    media: @Composable ColumnScope.() -> Unit,
    sliders: @Composable ColumnScope.() -> Unit,
    tiles: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val elements = ordering.elements

    // We limit the tiles grid height if it's not the last element to avoid pushing the following
    // components out of view.
    val limitTilesGridHeight = elements.last() != QsShadeComponent.TILES_GRID

    val scrollState = rememberScrollState()

    LaunchedEffectWithLifecycle(Unit) { scrollState.scrollTo(0) }

    // Make the column scrollable if the tiles grid's height is unlimited.
    val scrollModifier =
        if (limitTilesGridHeight || ShadeDimens.IsFullWidth) {
            modifier
        } else {
            modifier.verticalScroll(scrollState, overscrollEffect = null)
        }

    val footerBarContent: @Composable ColumnScope.() -> Unit = {
        VerticalSeparator(QuickSettingsShade.Dimensions.ShortPadding)
        BuildNumber(
            viewModel = buildNumberViewModel,
            modifier =
                Modifier.align(Alignment.Start)
                    .padding(start = QuickSettingsShade.Dimensions.HorizontalPadding),
        )
    }

    OrderedQuickSettingsLayoutContent(
        ordering = ordering,
        showMedia = showMedia,
        media = media,
        sliders = sliders,
        tiles = {
            if (limitTilesGridHeight) {
                FadingHorizontalDivider(visible = scrollState.canScrollBackward)

                // Important: Only one vertical scroll should be applied at once.
                // We apply it to the grid when its height is limited, otherwise we
                // apply it to the quick settings container.
                Column(
                    Modifier.weight(1f, fill = false)
                        .verticalScroll(scrollState, overscrollEffect = null)
                ) {
                    tiles()
                }

                FadingHorizontalDivider(visible = scrollState.canScrollForward)
            } else {
                tiles()
            }
        },
        footerBar =
            if (!ShadeDimens.IsFullWidth && buildNumberViewModel.buildNumber != null) {
                footerBarContent
            } else {
                null
            },
        bottomContentPadding = QuickSettingsShade.Dimensions.VerticalPadding,
        modifier = scrollModifier,
    )
}

@Composable
private fun ContentScope.LegacyQuickSettingsLayoutContent(
    buildNumberViewModel: BuildNumberViewModel,
    showMedia: Boolean,
    media: @Composable ColumnScope.() -> Unit,
    sliders: @Composable ColumnScope.() -> Unit,
    tiles: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()

    LaunchedEffectWithLifecycle(Unit) { scrollState.scrollTo(0) }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .thenIf(!ShadeDimens.IsFullWidth) {
                    Modifier.verticalScroll(scrollState, overscrollEffect = null)
                }
    ) {
        if (showMedia) {
            media()
            VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
        }

        sliders()

        VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)

        tiles()

        if (!ShadeDimens.IsFullWidth && buildNumberViewModel.buildNumber != null) {
            VerticalSeparator(QuickSettingsShade.Dimensions.ShortPadding)
            BuildNumber(
                viewModel = buildNumberViewModel,
                modifier =
                    Modifier.align(Alignment.Start)
                        .padding(start = QuickSettingsShade.Dimensions.HorizontalPadding),
            )
        }

        VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
    }
}

@Composable
private fun FadingHorizontalDivider(visible: Boolean, modifier: Modifier = Modifier) {
    // Keep the divider composed to avoid the grid jumping up and down by 1.dp
    val alpha by animateFloatAsState(if (visible) 1f else 0f)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(1.dp)
                .graphicsLayer { this.alpha = alpha }
                .background(
                    brush =
                        Brush.horizontalGradient(
                            colors =
                                listOf(
                                    Color.Transparent,
                                    MaterialTheme.colorScheme.outlineVariant,
                                    Color.Transparent,
                                )
                        )
                )
    )
}

@Composable
private fun NightLightButton(
    viewModel: QuickSettingsShadeOverlayContentViewModel,
    modifier: Modifier = Modifier,
) {
    val isNightLightActivated = viewModel.isNightLightActivated
    IconToggleButton(
        checked = isNightLightActivated,
        onCheckedChange = { viewModel.toggleNightLight() },
        modifier =
            modifier.size(QuickSettingsShade.Dimensions.brightnessSliderDimensions.trackHeight),
        colors =
            IconButtonDefaults.iconToggleButtonColors(
                containerColor = LocalAndroidColorScheme.current.surfaceEffect1,
                contentColor = MaterialTheme.colorScheme.onSurface,
                checkedContainerColor = MaterialTheme.colorScheme.primary,
                checkedContentColor = MaterialTheme.colorScheme.onPrimary,
            ),
    ) {
        Icon(
            painter = painterResource(id = R.drawable.vd_night_light),
            contentDescription = stringResource(id = R.string.quick_settings_night_display_label),
            modifier =
                Modifier.size(QuickSettingsShade.Dimensions.brightnessSliderDimensions.iconSize),
        )
    }
}

object QuickSettingsShade {
    object Elements {
        val StatusBar = ElementKey("QuickSettingsShadeOverlayStatusBar")
        val Panel = ElementKey("QuickSettingsShadeOverlayPanel")
        val Header = ElementKey("QuickSettingsShadeOverlayHeader")
        val Toolbar = ElementKey("QuickSettingsShadeOverlayToolbar")
        val Sliders = ElementKey("QuickSettingsShadeOverlaySliders")
        val Tiles = ElementKey("QuickSettingsShadeOverlayTiles")
        val Media = ElementKey("QuickSettingsShadeOverlayMedia")
    }

    object Dimensions {
        val brightnessSliderDimensions: BrightnessSliderDimensions
            @Composable
            @ReadOnlyComposable
            get() =
                BrightnessSliderDimensions(
                    DpSize(sliderIconSize, sliderIconSize),
                    brightnessThumbHeight,
                    brightnessThumbWidth,
                    brightnessTrackHeight,
                    brightnessVerticalPadding,
                    brightnessRoundedCorner,
                    brightnessFrameWidth,
                    brightnessFrameHeight,
                )

        val HorizontalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() =
                if (Flags.unifiedShadeDimensions()) {
                    ShadeDimens.QuickSettings.contentPaddingHorizontal
                } else {
                    dimensionResource(id = R.dimen.overlay_qs_layout_horizontal_padding)
                }

        val VerticalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_vertical_padding)

        val VolumeSliderDimensions: VolumeSliderDimensions
            @Composable
            @ReadOnlyComposable
            get() =
                VolumeSliderDimensions(
                    sliderIconSize,
                    volumeThumbHeight,
                    volumeThumbWidth,
                    volumeTrackHeight,
                    volumeVerticalPadding,
                )

        val ToolbarBottomPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.toolbar_bottom_padding)

        val VolumeSliderExtraPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_extra_padding)

        val ToolbarHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_toolbar_height)

        // This is used around the header and toolbar
        val ShortPadding = 8.dp

        private val brightnessThumbHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_thumb_height)

        private val brightnessThumbWidth: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_thumb_width)

        private val brightnessTrackHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_track_height)

        private val brightnessVerticalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_vertical_padding)

        private val brightnessRoundedCorner: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_rounded_corner)

        private val brightnessFrameWidth: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_frame_width)

        private val brightnessFrameHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_frame_height)

        private val sliderIconSize: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_icon_size)

        private val volumeVerticalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_vertical_padding)

        private val volumeThumbHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_thumb_height)

        private val volumeThumbWidth: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_thumb_width)

        private val volumeTrackHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_track_height)
    }

    /**
     * Applies system gesture exclusion to a component adding [Dimensions.Padding] to left and
     * right.
     */
    @Composable
    @ReadOnlyComposable
    fun Modifier.systemGestureExclusionInShade(enabled: () -> Boolean): Modifier {
        val density = LocalDensity.current
        val padding = Dimensions.HorizontalPadding
        return thenIf(enabled()) {
            Modifier.systemGestureExclusion { layoutCoordinates ->
                val sidePadding = with(density) { padding.toPx() }
                Rect(
                    offset = Offset(x = -sidePadding, y = 0f),
                    size =
                        Size(
                            width = layoutCoordinates.size.width.toFloat() + 2 * sidePadding,
                            height = layoutCoordinates.size.height.toFloat(),
                        ),
                )
            }
        }
    }
}

/** Monitors the transition animation for jank using [InteractionJankMonitor]. */
private class TransitionJankMonitor : RememberObserver {
    private val jankMonitor = InteractionJankMonitor.getInstance()

    /** The CUJ type of the currently running transition being tracked, or null if none. */
    @Cuj.CujType private var activeCuj: Int? = null

    override fun onRemembered() {}

    override fun onAbandoned() {
        maybeCancelCurrentMonitor()
    }

    override fun onForgotten() {
        maybeCancelCurrentMonitor()
    }

    /**
     * Tracks the transition animation states to manage the lifecycle of the jank monitor.
     *
     * It dynamically starts, ends, or cancels jank monitoring based on the animation's running
     * status and changes in target state (which may map to different CUJs).
     *
     * @param view The Android [View] required to initialize the jank monitor.
     * @param currentState The starting state of the current animation step.
     * @param targetState The target state of the animation transition.
     * @param isRunning True if the transition is currently animating.
     */
    fun track(
        view: View,
        currentState: ShadeBodyState,
        targetState: ShadeBodyState,
        isRunning: Boolean,
    ) {
        val cuj = calculateCujIfAny(currentState, targetState)

        if (isRunning) {
            // If the target state changes with a running transition, cancel the active jank
            // monitor session to start tracking the new target state transition instead.
            if (cuj != activeCuj) {
                maybeCancelCurrentMonitor()
            }

            if (cuj != null && activeCuj == null) {
                activeCuj = cuj
                jankMonitor.begin(view, cuj)
            }
        } else if (activeCuj != null) {
            jankMonitor.end(activeCuj!!)
            activeCuj = null
        }
    }

    /**
     * Cancels the active jank monitor session if one is currently being observed, and resets the
     * tracked active CUJ state.
     */
    private fun maybeCancelCurrentMonitor() {
        activeCuj?.let { cuj ->
            jankMonitor.cancel(cuj)
            activeCuj = null
        }
    }

    @Cuj.CujType
    private fun calculateCujIfAny(from: ShadeBodyState, to: ShadeBodyState): Int? {
        return when {
            from == ShadeBodyState.Default && to == ShadeBodyState.Editing -> {
                Cuj.CUJ_QS_SHADE_OVERLAY_FROM_DEFAULT_TO_EDIT
            }
            from == ShadeBodyState.Editing && to == ShadeBodyState.Default -> {
                Cuj.CUJ_QS_SHADE_OVERLAY_FROM_EDIT_TO_DEFAULT
            }
            from == ShadeBodyState.Default && to == ShadeBodyState.TileDetails -> {
                Cuj.CUJ_QS_SHADE_OVERLAY_FROM_DEFAULT_TO_TILE_DETAILS
            }
            from == ShadeBodyState.TileDetails && to == ShadeBodyState.Default -> {
                Cuj.CUJ_QS_SHADE_OVERLAY_FROM_TILE_DETAILS_TO_DEFAULT
            }
            else -> null
        }
    }
}

