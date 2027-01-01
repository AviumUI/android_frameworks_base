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

package com.android.systemui.qs.panels.ui.compose

import android.content.Context
import android.graphics.RenderEffect
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.OverlayKey
import com.android.compose.animation.scene.SceneTransitionLayoutState
import com.android.compose.gesture.effect.ContentOverscrollFactory
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.haptics.msdl.qs.TileHapticsViewModel
import com.android.systemui.media.remedia.ui.viewmodel.MediaViewModel
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EditAction
import com.android.systemui.qs.panels.ui.compose.selection.MutableSelectionState
import com.android.systemui.qs.panels.ui.viewmodel.DetailsViewModel
import com.android.systemui.qs.panels.ui.viewmodel.IconTilesViewModel
import com.android.systemui.qs.panels.ui.viewmodel.TextFeedbackContentViewModel
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.panels.ui.viewmodel.toolbar.ToolbarViewModel
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.scene.ui.viewmodel.SceneTransitionBlurViewModel
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.AudioStreamSliderViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Per-frame animation sample computed by `AviumShade` for a smoothly appearing notification card.
 * Reused in-place by the host view to avoid per-frame allocations during 60/120fps draw loops.
 */
class AviumNotificationAppearState {
    @JvmField var translationY: Float = 0f
    @JvmField var scale: Float = 1f
    @JvmField var pivotYFraction: Float = 0.5f
    @JvmField var backgroundAlpha: Float = 1f
    @JvmField var contentAlpha: Float = 1f

    fun reset() {
        translationY = 0f
        scale = 1f
        pivotYFraction = 0.5f
        backgroundAlpha = 1f
        contentAlpha = 1f
    }
}

/**
 * Minimal SPI for notification card appearance & motion policies implemented in `AviumShade`.
 * All motion curves, timings, scaling, opacity choreography, and translucent styling rules live
 * in `packages/modules/AviumShade` so iterating on notification UX never recompiles SystemUI-core.
 */
interface AviumNotificationPolicy {
    fun shouldForceOpaqueBackground(
        isPinned: Boolean,
        mustStayOnScreen: Boolean,
        isDozing: Boolean,
    ): Boolean

    fun shouldUseInShadeAddForHeadsUp(
        isShadeExpanded: Boolean,
        isPinnedAndClosed: Boolean,
        isRowPinned: Boolean,
    ): Boolean

    fun shouldUseSmoothAddAppearAnimation(
        isHeadsUpAppear: Boolean,
        isHeadsUpCycling: Boolean,
        usingAnimatedBackground: Boolean,
    ): Boolean

    fun computeAppearDelayMs(baseDelayMs: Long): Long

    fun computeAppearDurationMs(baseDurationMs: Long): Long

    fun computeAppearTravelPx(actualHeightPx: Int, density: Float): Float

    fun evaluateAppearFrame(
        rawFraction: Float,
        travelPx: Float,
        outState: AviumNotificationAppearState,
    )

    fun shouldSkipSiblingOverlapClippingWhileAppearing(): Boolean

    fun shouldDisableNotificationShelf(
        isShadeExpanded: Boolean,
        isOnKeyguardOrLockscreen: Boolean,
        isDozing: Boolean,
        isPulsing: Boolean,
    ): Boolean = false

    fun shouldSuppressHeadsUpInQuickSettings(): Boolean = false

    fun isLockscreenCompactModeSupported(): Boolean = true

    fun shouldUseLockscreenBloomMotion(
        isOnLockscreen: Boolean,
        isCompactDeckExpanded: Boolean,
    ): Boolean = isOnLockscreen
}

/**
 * Per-frame visual overlay transform computed by `AviumShade` for a notification stack child
 * during staggered shade expand/collapse & over-pull waterfall choreography.
 * Reused in-place by `NotificationStackScrollLayout` to guarantee zero per-frame allocations.
 */
class AviumNotificationWaterfallTransform {
    @JvmField var translationYPx: Float = 0f
    @JvmField var scale: Float = 1f
    @JvmField var alpha: Float = 1f
    @JvmField var skipDraw: Boolean = false

    fun reset() {
        translationYPx = 0f
        scale = 1f
        alpha = 1f
        skipDraw = false
    }
}

/**
 * Thin SPI controller bridging `NotificationsShadeOverlay` and `NotificationStackScrollLayout`
 * into the standalone 120Hz per-card waterfall spring engine inside `packages/modules/AviumShade`.
 */
interface AviumNotificationWaterfallController {
    fun bindStackView(
        stackView: ViewGroup,
        progressProvider: () -> Float,
        bypassProvider: () -> Boolean,
        hunPreRevealFadeProvider: () -> Float,
        baseRowIndex: Int,
    )

    fun unbindStackView(stackView: ViewGroup)

    fun notifyProgressChanged(stackView: ViewGroup)

    fun prepareFrameForDraw(stackView: ViewGroup)

    fun getChildTransform(
        stackView: ViewGroup,
        child: View,
        isPinnedOrTrackedHun: Boolean,
        isDrawingAppearAnimation: Boolean,
        isLaunching: Boolean,
        childActualHeight: Int,
        outTransform: AviumNotificationWaterfallTransform,
    ): Boolean

    fun updateEdgeFadeMetrics(
        stackView: ViewGroup,
        statusBarTopPx: Float,
        headerBottomPx: Float,
        navBarBottomPx: Float,
    )

    fun getEdgeFadeRenderEffect(stackView: ViewGroup): RenderEffect?

    /**
     * Populates a regional edge-fade plan so the center sharp clear zone can be drawn directly
     * onto the main canvas with zero offscreen copies while only intruded top/bottom strips use
     * tightly cropped hardware RenderNodes.
     */
    fun populateEdgeFadeRenderPlan(
        stackView: ViewGroup,
        outPlan: AviumEdgeFadeRenderPlan,
    ): Boolean = false

    fun setIdleOpenProvider(stackView: ViewGroup, provider: () -> Boolean) {}

    fun setExitSettledCallback(stackView: ViewGroup, callback: Runnable?) {}

    fun setLockscreenPreviewTargetProvider(stackView: ViewGroup, provider: (() -> Float)?) {}

    fun setLockscreenLayoutRestoreCallback(stackView: ViewGroup, callback: Runnable?) {}

    fun shouldKeepStackExpanded(stackView: ViewGroup): Boolean = false

    fun shouldFreezeStackLayout(stackView: ViewGroup): Boolean = false

    fun setLockscreenCompactExpanded(stackView: ViewGroup, expanded: Boolean) {}
}

/**
 * Reusable zero-allocation draw plan for regional progressive edge blur in
 * `NotificationStackScrollLayout`. Integer pixel boundaries (`clearTopPx`, `clearBottomPx`)
 * guarantee mutually exclusive pixel coverage with zero 1px seam between direct sharp draw
 * and localized top/bottom blurred bands.
 */
class AviumEdgeFadeRenderPlan {
    @JvmField var clearTopPx: Int = 0
    @JvmField var clearBottomPx: Int = 0
    @JvmField var topEffect: RenderEffect? = null
    @JvmField var topBandHeight: Int = 0
    @JvmField var bottomEffect: RenderEffect? = null
    @JvmField var bottomBandTop: Int = 0
    @JvmField var bottomBandHeight: Int = 0
    @JvmField var bandScale: Float = 1.0f

    fun reset() {
        clearTopPx = 0
        clearBottomPx = 0
        topEffect = null
        topBandHeight = 0
        bottomEffect = null
        bottomBandTop = 0
        bottomBandHeight = 0
        bandScale = 1.0f
    }
}

/** Bridge handle exposing QuickSettings over-pull tracking implemented in `AviumShade`. */
interface AviumQsOverPullController {
    val overPullPxProvider: () -> Float
    val effectFactory: ContentOverscrollFactory

    fun resetAll()
}

/**
 * Minimal SPI hook between SystemUI-core and the standalone `AviumShade` module
 * (Control Center + Notification Shade). Keeps heavy custom UI/motion/blur/edit code
 * completely outside `SystemUI-core` for fast incremental builds and clean AOSP upgrades.
 */
interface AviumShadeProvider {
    /**
     * Returns true for compact-height phone landscape displays (e.g. 853x384dp) where Control
     * Center uses full-bleed blur, single-row header, and an 8x3 modular grid while tablets and
     * unfolded foldables keep their dedicated wide-screen layout.
     */
    fun isCompactLandscapeControlCenter(screenWidthDp: Int, screenHeightDp: Int): Boolean

    fun createQsOverPullController(): AviumQsOverPullController

    @Composable
    fun rememberChasingScrimAlphaTarget(
        layoutState: SceneTransitionLayoutState,
        overlayKey: OverlayKey,
    ): () -> Float

    @Composable
    fun Modifier.applyChasingScrimAlpha(
        chasingAlphaTarget: () -> Float,
    ): Modifier

    @Composable
    fun rememberWaterfallProgress(
        layoutState: SceneTransitionLayoutState,
        overPullPxProvider: (() -> Float)?,
        swipeDistancePx: Float,
    ): () -> Float

    @Composable
    fun rememberOverlayWaterfallProgress(
        layoutState: SceneTransitionLayoutState,
        overlayKey: OverlayKey,
        overPullPxProvider: (() -> Float)?,
        swipeDistancePx: Float,
    ): () -> Float

    @Composable
    fun rememberLockscreenPreviewTarget(
        layoutState: SceneTransitionLayoutState,
    ): () -> Float = { Float.NaN }

    @Composable
    fun RenderDualShadeWindowBlur(
        viewModel: SceneTransitionBlurViewModel,
        layoutState: SceneTransitionLayoutState,
        brightnessMirrorBlurProgress: Float,
    )

    @Composable
    fun RenderLegacyChasingWindowBlur(
        blurViewModel: SceneTransitionBlurViewModel,
        state: SceneTransitionLayoutState,
    )

    @Composable
    fun rememberQsPaginationConfig(
        containerHeightDp: Dp,
        statusBarTopDp: Dp,
        navBarBottomDp: Dp,
        verticalPadding: Dp,
        tileHeight: Dp,
        tileVerticalMargin: Dp,
        isQsClosedIdle: () -> Boolean,
    ): QsPaginationConfig

    @Composable
    fun RenderEditModeExitWrapper(
        layoutState: SceneTransitionLayoutState,
        navBarBottomDp: Dp,
        onStopEditing: () -> Unit,
        content: @Composable () -> Unit,
    )

    @Composable
    fun ContentScope.rememberModularWidgetRenderers(
        mediaViewModelFactory: MediaViewModel.Factory,
        brightnessSliderViewModel: BrightnessSliderViewModel,
        volumeSliderViewModel: AudioStreamSliderViewModel?,
        mediaElementKey: ElementKey,
        onMediaDismissed: () -> Unit,
        onOpenVolumeDetails: () -> Unit,
        onCollapseQuickSettings: () -> Unit,
    ): QsModularWidgetRenderers

    @Composable
    fun RenderCompactHeaderToolbar(
        viewModel: ToolbarViewModel,
        isFullyVisible: () -> Boolean,
        modifier: Modifier,
    )

    @Composable
    fun RenderShadeSettingsButton(modifier: Modifier)

    @Composable
    fun RenderQuickSettingsHeader(
        actions: @Composable () -> Unit,
        statusRow: @Composable () -> Unit,
        modifier: Modifier,
        carrier: (@Composable () -> Unit)?,
        statusIcons: (@Composable () -> Unit)?,
    )

    @Composable
    fun RenderNotificationShadeHeader(
        carrier: @Composable () -> Unit,
        statusIcons: @Composable () -> Unit,
        onClockClicked: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun RenderNotificationShadeClearAllButton(
        onClearAll: (hideSilentSection: Boolean) -> Unit,
        modifier: Modifier,
    )

    fun setNotificationForegroundChrome(content: (@Composable BoxScope.() -> Unit)?)

    @Composable
    fun RenderNotificationForegroundChrome(
        onHasContentChanged: (Boolean) -> Unit,
        modifier: Modifier,
    )

    fun createNotificationEdgeFadeRenderEffect(
        statusBarTopPx: Float,
        headerBottomPx: Float,
        navBarBottomPx: Float,
        viewportHeightPx: Float,
        density: Float,
    ): RenderEffect?

    @Composable
    fun Modifier.applyWaterfallRow(
        rowIndex: Int,
        progressProvider: (() -> Float)?,
        minScale: Float,
    ): Modifier

    @Composable
    fun Modifier.applyClearAllFadeScale(
        progressProvider: (() -> Float)?,
    ): Modifier = this

    @Composable
    fun ContentScope.RenderModular2DGrid(
        tiles: List<TileViewModel>,
        columns: Int,
        largeTilesSpan: Int,
        largeTiles: Set<TileSpec>,
        squishiness: () -> Float,
        maxRowsPerPage: Int,
        isQsClosedIdle: () -> Boolean,
        waterfallProgress: (() -> Float)?,
        listening: () -> Boolean,
        enableRevealEffect: Boolean,
        detailsViewModel: DetailsViewModel,
        iconTilesViewModel: IconTilesViewModel,
        tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
        textFeedbackViewModel: TextFeedbackContentViewModel,
        modularRenderers: QsModularWidgetRenderers,
        modifier: Modifier,
    )

    @Composable
    fun RenderModularPagedEditGrid(
        listState: EditTileListState,
        selectionState: MutableSelectionState,
        maxRowsPerPage: Int,
        onEditAction: (EditAction) -> Unit,
    )

    @Composable
    fun RenderAvailableModularWidgetsCard(
        columns: Int,
        selectionState: MutableSelectionState,
        modifier: Modifier,
    )

    fun isWidgetSpec(spec: TileSpec): Boolean

    @Composable fun rememberIsActiveWidgetSpec(spec: TileSpec?): Boolean

    fun removeWidget(context: Context, spec: TileSpec)

    fun removeRegularTile(context: Context, spec: String)

    fun resetModularLayout(context: Context)

    val notificationPolicy: AviumNotificationPolicy

    val notificationWaterfallController: AviumNotificationWaterfallController

    /**
     * Live Home Status Bar alpha [0f, 1f] driven by Avium dual-shade transitions so the status bar
     * stays visible until drag crosses the threshold, then fades smoothly instead of snapping off.
     */
    val homeStatusBarShadeAlpha: StateFlow<Float>
        get() = DEFAULT_STATUS_BAR_ALPHA

    suspend fun bindHomeStatusBarFadeAlpha(
        rootView: View,
        statusBarContents: View,
        fadeAlphaFlow: Flow<Float>,
    ) {
        fadeAlphaFlow.collect { fadeAlpha -> statusBarContents.alpha = fadeAlpha }
    }

    fun undoModularStore(context: Context) {}

    companion object {
        private val DEFAULT_STATUS_BAR_ALPHA: StateFlow<Float> = MutableStateFlow(1f)
    }
}

object AviumShadeHooks {
    private const val IMPL_CLASS = "org.avium.systemui.shade.AviumShadeProviderImpl"

    val provider: AviumShadeProvider? by lazy {
        try {
            val clazz = Class.forName(IMPL_CLASS)
            clazz.getDeclaredConstructor().newInstance() as? AviumShadeProvider
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    val notificationPolicy: AviumNotificationPolicy?
        get() = provider?.notificationPolicy

    @JvmStatic
    val notificationWaterfallController: AviumNotificationWaterfallController?
        get() = provider?.notificationWaterfallController
}
