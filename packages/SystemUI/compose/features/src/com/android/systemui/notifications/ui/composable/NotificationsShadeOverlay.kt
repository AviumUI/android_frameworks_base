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

package com.android.systemui.notifications.ui.composable

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.compose.lifecycle.DisposableEffectWithLifecycle
import com.android.compose.lifecycle.LaunchedEffectWithLifecycle
import com.android.compose.modifiers.animateContentSizeNoClip
import com.android.compose.modifiers.thenIf
import com.android.compose.ui.graphics.ContainerState
import com.android.compose.ui.graphics.container
import com.android.compose.ui.graphics.drawInContainer
import com.android.internal.jank.InteractionJankMonitor
import com.android.systemui.Flags
import com.android.systemui.blur.ui.composable.blur
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.headline.shared.StatusBarHeadline
import com.android.systemui.keyguard.ui.composable.elements.LockscreenElements
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.notifications.intelligence.rules.shared.NotificationRulesUi
import com.android.systemui.notifications.intelligence.rules.ui.viewmodel.NotificationRulesParentViewModel
import com.android.systemui.notifications.ui.viewmodel.NotificationsShadeOverlayActionsViewModel
import com.android.systemui.notifications.ui.viewmodel.NotificationsShadeOverlayContentViewModel
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenMovableParentKeys
import com.android.systemui.res.R
import com.android.systemui.scene.session.ui.composable.SaveableSession
import com.android.systemui.qs.panels.ui.compose.AviumShadeHooks
import com.android.systemui.qs.panels.ui.compose.LocalQsOverPullPx
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.scene.ui.composable.Overlay
import com.android.systemui.scene.ui.composable.OverlayPanel
import com.android.systemui.scene.ui.composable.ShadeDimens
import com.android.systemui.shade.shared.flag.DualShadeFlag
import com.android.systemui.shade.ui.composable.ChipHighlightModel
import com.android.systemui.shade.ui.composable.NotificationsEditorialHeader
import com.android.systemui.shade.ui.composable.NotificationsEditorialHeaderContent
import com.android.systemui.shade.ui.composable.OverlayShadeHeader
import com.android.systemui.statusbar.notification.shared.EmptyShadeInCompose
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout
import com.android.systemui.statusbar.notification.stack.ui.view.NotificationScrollView
import dagger.Lazy
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

@SysUISingleton
class NotificationsShadeOverlay
@Inject
constructor(
    private val actionsViewModelFactory: NotificationsShadeOverlayActionsViewModel.Factory,
    private val contentViewModelFactory: NotificationsShadeOverlayContentViewModel.Factory,
    private val notificationRulesParentViewModelFactory: NotificationRulesParentViewModel.Factory,
    private val shadeSession: SaveableSession,
    private val stackScrollView: Lazy<NotificationScrollView>,
    private val jankMonitor: InteractionJankMonitor,
    private val lockscreenElements: LockscreenElements,
) : Overlay {
    override val key = Overlays.NotificationsShade

    private val actionsViewModel: NotificationsShadeOverlayActionsViewModel by lazy {
        actionsViewModelFactory.create()
    }

    override val userActions: Flow<Map<UserAction, UserActionResult>> = actionsViewModel.actions

    override val alwaysCompose: Boolean = DualShadeFlag.isEnabled

    override suspend fun activate(): Nothing {
        actionsViewModel.activate()
    }

    @Composable
    override fun ContentScope.Content(modifier: Modifier) {
        val isFullWidth = ShadeDimens.IsFullWidth
        val shadeDimensions =
            if (Flags.unifiedShadeDimensions()) ShadeDimens.Notifications else null
        val notificationStackPadding =
            shadeDimensions?.contentPaddingHorizontal
                ?: dimensionResource(id = R.dimen.notification_side_paddings_dual)

        val viewModel =
            rememberViewModel("NotificationsShadeOverlay-viewModel") {
                contentViewModelFactory.create()
            }
        val placeholderViewModel =
            rememberViewModel("NotificationsShadeOverlay-notifPlaceholderViewModel") {
                viewModel.notificationsPlaceholderViewModelFactory.create(key)
            }
        val notificationRulesParentViewModel =
            if (NotificationRulesUi.isEnabled) {
                rememberViewModel("NotificationsShadeOverlay-notifRulesParentViewModel") {
                    notificationRulesParentViewModelFactory.create()
                }
            } else {
                null
            }

        DisposableEffectWithLifecycle(viewModel.isDualShade) {
            // If Dual Shade got disabled while this overlay was shown, the overlay should be
            // replaced. This can happen when the device is folded.
            viewModel.replaceOverlayIfStale()

            onDispose {}
        }

        DisposableEffectWithLifecycle(Unit) {
            onDispose { viewModel.onShadeOverlayBoundsChanged(null) }
        }

        LaunchedEffectWithLifecycle(Unit) { viewModel.detectIsShadeTouchable() }

        val targetBlurRadiusPx: Float by
            remember(layoutState) {
                derivedStateOf { viewModel.calculateTargetBlurRadius(layoutState.transitionState) }
            }
        val animatedBlurRadiusPx: Float by
            animateFloatAsState(targetValue = targetBlurRadiusPx, label = "NSOverlay-blurRadius")

        val isLockscreenToNotificationShadeTransition by
            remember(layoutState) {
                derivedStateOf {
                    layoutState.isTransitioning(
                        from = LockscreenMovableParentKeys.Lockscreen,
                        to = LockscreenMovableParentKeys.NotificationsShade,
                    )
                }
            }
        val shadeContainerState = remember { ContainerState() }
        val shadeProvider = AviumShadeHooks.provider
        val config = androidx.compose.ui.platform.LocalConfiguration.current
        val isCompactLandscape =
            shadeProvider?.isCompactLandscapeControlCenter(
                config.screenWidthDp,
                config.screenHeightDp,
            ) == true
        val isFullBleed = isFullWidth || isCompactLandscape
        val useAviumNotificationUi = isFullBleed && shadeProvider != null
        LockscreenElementKeys.keepSmallClockOnLockscreenDuringShadeTransition =
            useAviumNotificationUi
        val chasingScrimAlphaTarget =
            if (isFullBleed) {
                shadeProvider?.rememberChasingScrimAlphaTarget(
                    layoutState = layoutState,
                    overlayKey = Overlays.NotificationsShade,
                )
            } else {
                null
            }
        val density = LocalDensity.current
        val overPullPxProvider = LocalQsOverPullPx.current
        val swipeDistancePx = with(density) { 300.dp.toPx() }
        val notifWaterfallProgress: (() -> Float)? =
            if (useAviumNotificationUi && shadeProvider != null) {
                shadeProvider.rememberOverlayWaterfallProgress(
                    layoutState = layoutState,
                    overlayKey = Overlays.NotificationsShade,
                    overPullPxProvider = overPullPxProvider,
                    swipeDistancePx = swipeDistancePx,
                )
            } else {
                null
            }
        val lockscreenPreviewTarget: (() -> Float)? =
            if (useAviumNotificationUi && shadeProvider != null) {
                shadeProvider.rememberLockscreenPreviewTarget(layoutState = layoutState)
            } else {
                null
            }
        val bypassStackProvider: () -> Boolean =
            remember(layoutState, viewModel) {
                {
                    if (!viewModel.isDualShade) {
                        true
                    } else {
                        val transitions = layoutState.currentTransitions
                        if (transitions.isEmpty()) {
                            val ts = layoutState.transitionState
                            Overlays.NotificationsShade !in ts.currentOverlays &&
                                Overlays.QuickSettingsShade !in ts.currentOverlays &&
                                (ts.currentScene == Scenes.Lockscreen ||
                                    ts.currentScene == Scenes.Shade ||
                                    ts.currentScene == Scenes.QuickSettings)
                        } else {
                            val hasDualShadeOverlay =
                                transitions.any {
                                    it.fromContent == Overlays.NotificationsShade ||
                                        it.toContent == Overlays.NotificationsShade ||
                                        it.fromContent == Overlays.QuickSettingsShade ||
                                        it.toContent == Overlays.QuickSettingsShade
                                }
                            if (hasDualShadeOverlay) {
                                false
                            } else {
                                val ts = layoutState.transitionState as? TransitionState.Transition
                                ts != null &&
                                    (ts.fromContent == Scenes.Lockscreen ||
                                        ts.toContent == Scenes.Lockscreen ||
                                        ts.fromContent == Scenes.Shade ||
                                        ts.toContent == Scenes.Shade)
                            }
                        }
                    }
                }
            }
        val statusBarTopDp =
            maxOf(
                with(density) { viewModel.statusBarHeightPx.toDp() },
                with(density) { WindowInsets.statusBars.getTop(density).toDp() },
                with(density) { WindowInsets.displayCutout.getTop(density).toDp() },
            )
        val navBarBottomDp =
            maxOf(
                with(density) { WindowInsets.navigationBars.getBottom(density).toDp() },
                24.dp,
            )
        val statusBarTopPx = with(density) { statusBarTopDp.toPx() }
        val navBarBottomPx = with(density) { navBarBottomDp.toPx() }
        var measuredHeaderBottomPx by remember(statusBarTopPx) {
            mutableFloatStateOf(statusBarTopPx + with(density) { 108.dp.toPx() })
        }
        var viewportHeightPx by remember { mutableFloatStateOf(0f) }
        val headerSpacerDp = with(density) { measuredHeaderBottomPx.toDp() } + 8.dp

        OverlayPanel(
            panelElement = NotificationsShade.Elements.Panel,
            alignmentOnWideScreens = viewModel.alignmentOnWideScreens,
            statusBarHeightPx = viewModel.statusBarHeightPx,
            dimensions = shadeDimensions,
            enableTransparency = viewModel.isTransparencyEnabled,
            addShadow = viewModel.addShadow && !isFullBleed,
            isFullBleed = isFullBleed,
            chasingScrimAlphaTarget = chasingScrimAlphaTarget,
            modifier =
                modifier
                    .blur("shade-Overlay") { animatedBlurRadiusPx }
                    .container(shadeContainerState),
            onScrimClicked = viewModel::onScrimClicked,
            onBackgroundPlaced = { bounds, _, _ -> viewModel.onShadeOverlayBoundsChanged(bounds) },
            header = {
                if (viewModel.showHeader && !useAviumNotificationUi) {
                    val headerViewModel =
                        rememberViewModel("NotificationsShadeOverlayHeader") {
                            viewModel.shadeHeaderViewModelFactory.create()
                        }
                    OverlayShadeHeader(
                        viewModel = headerViewModel,
                        notificationsHighlight = ChipHighlightModel.Strong,
                        quickSettingsHighlight = headerViewModel.inactiveChipHighlight,
                        showClock = !isFullWidth,
                        modifier = Modifier.element(NotificationsShade.Elements.StatusBar),
                    )
                }
            },
        ) {
            val focusRequester = remember { FocusRequester() }

            LaunchedEffectWithLifecycle(focusRequester) {
                // Request focus on the content's column without user interaction so that the user
                // can press the tab key once to enter the notification area. Without this line, the
                // user has to tab through unrelated views of the higher view hierarchy level.
                focusRequester.requestFocus()
            }

            val accessibilityTitle = stringResource(R.string.accessibility_desc_notification_shade)

            val stackScrollView = stackScrollView.get()
            val nsslView = stackScrollView as? NotificationStackScrollLayout
            val stackBaseRowIndex = if (viewModel.showMedia) 2 else 1
            if (
                useAviumNotificationUi &&
                    shadeProvider != null &&
                    nsslView != null &&
                    notifWaterfallProgress != null
            ) {
                val suppressQsHun =
                    shadeProvider.notificationPolicy.shouldSuppressHeadsUpInQuickSettings()
                val hunPreRevealFadeProvider: () -> Float =
                    remember(layoutState, suppressQsHun) {
                        {
                            val ts = layoutState.transitionState
                            if (
                                suppressQsHun &&
                                    Overlays.QuickSettingsShade in layoutState.currentOverlays &&
                                    ts is TransitionState.Idle
                            ) {
                                0f
                            } else if (
                                ts is TransitionState.Transition &&
                                    (ts.toContent == Overlays.NotificationsShade ||
                                        (suppressQsHun &&
                                            ts.toContent == Overlays.QuickSettingsShade))
                            ) {
                                val p = ts.progress.coerceIn(0f, 1f)
                                if (p >= 0.20f) 0f else (1f - p / 0.20f).coerceIn(0f, 1f)
                            } else {
                                1f
                            }
                        }
                    }
                val wfController = shadeProvider.notificationWaterfallController
                DisposableEffect(
                    wfController,
                    nsslView,
                    notifWaterfallProgress,
                    bypassStackProvider,
                    hunPreRevealFadeProvider,
                    lockscreenPreviewTarget,
                    stackBaseRowIndex,
                ) {
                    wfController.setIdleOpenProvider(nsslView) {
                        layoutState.currentTransitions.isEmpty() &&
                            Overlays.NotificationsShade in layoutState.currentOverlays
                    }
                    wfController.setExitSettledCallback(
                        nsslView,
                        Runnable { nsslView.syncAviumRawExpandFractionIfIdle() },
                    )
                    wfController.setLockscreenPreviewTargetProvider(
                        nsslView,
                        lockscreenPreviewTarget,
                    )
                    wfController.setLockscreenLayoutRestoreCallback(
                        nsslView,
                        Runnable { nsslView.restoreAviumLockscreenStackLayout() },
                    )
                    wfController.bindStackView(
                        stackView = nsslView,
                        progressProvider = notifWaterfallProgress,
                        bypassProvider = bypassStackProvider,
                        hunPreRevealFadeProvider = hunPreRevealFadeProvider,
                        baseRowIndex = stackBaseRowIndex,
                    )
                    onDispose {
                        wfController.unbindStackView(nsslView)
                        nsslView.syncAviumRawExpandFractionIfIdle()
                    }
                }
                LaunchedEffect(
                    wfController,
                    nsslView,
                    notifWaterfallProgress,
                    bypassStackProvider,
                    hunPreRevealFadeProvider,
                    lockscreenPreviewTarget,
                    placeholderViewModel,
                ) {
                    var lastUnpinnedTransition: TransitionState.Transition? = null
                    snapshotFlow {
                        // Observe currentTransitions & lockscreenPreviewTarget so parallel overlay
                        // switches and Lockscreen <-> DualShade drags wake NSSL immediately.
                        layoutState.currentTransitions.size
                        val lsPreview = lockscreenPreviewTarget?.invoke() ?: Float.NaN
                        val rawP = notifWaterfallProgress()
                        val byp = bypassStackProvider()
                        val hunF = hunPreRevealFadeProvider()
                        Triple(
                            rawP,
                            byp,
                            (hunF.toRawBits().toLong() shl 32) xor
                                (lsPreview.toRawBits().toLong() and 0xffffffffL),
                        )
                    }.collect { (rawProgress, bypassed, _) ->
                        val shadeTransition =
                            layoutState.currentTransitions.lastOrNull {
                                it.fromContent == Overlays.NotificationsShade ||
                                    it.toContent == Overlays.NotificationsShade ||
                                    (suppressQsHun && it.toContent == Overlays.QuickSettingsShade)
                            }
                        val qsRevealLatched =
                            suppressQsHun &&
                                shadeTransition != null &&
                                shadeTransition.toContent == Overlays.QuickSettingsShade &&
                                shadeTransition.progress >= 0.24f
                        val notifRevealLatched =
                            !bypassed &&
                                rawProgress >= 0.5f &&
                                shadeTransition != null &&
                                shadeTransition.toContent == Overlays.NotificationsShade
                        if (
                            (notifRevealLatched || qsRevealLatched) &&
                                lastUnpinnedTransition !== shadeTransition
                        ) {
                            lastUnpinnedTransition = shadeTransition
                            placeholderViewModel.unpinHeadsUpForShadeReveal()
                        } else if (shadeTransition == null) {
                            lastUnpinnedTransition = null
                        }
                        wfController.notifyProgressChanged(nsslView)
                    }
                }
            }
            val aviumHeaderViewModel =
                if (useAviumNotificationUi) {
                    rememberViewModel("NotificationsShadeOverlayEditorialHeader") {
                        viewModel.shadeHeaderViewModelFactory.create()
                    }
                } else {
                    null
                }
            if (useAviumNotificationUi && shadeProvider != null && nsslView != null) {
                val wfController = shadeProvider.notificationWaterfallController
                LaunchedEffect(
                    wfController,
                    nsslView,
                    statusBarTopPx,
                    measuredHeaderBottomPx,
                    navBarBottomPx,
                ) {
                    wfController.updateEdgeFadeMetrics(
                        stackView = nsslView,
                        statusBarTopPx = statusBarTopPx,
                        headerBottomPx = measuredHeaderBottomPx,
                        navBarBottomPx = navBarBottomPx,
                    )
                }
            }
            if (useAviumNotificationUi && shadeProvider != null && aviumHeaderViewModel != null) {
                val isForegroundChromeActive by
                    remember(layoutState) {
                        derivedStateOf {
                            val transitions = layoutState.currentTransitions
                            if (transitions.isEmpty()) {
                                Overlays.NotificationsShade in layoutState.currentOverlays
                            } else {
                                Overlays.NotificationsShade in layoutState.currentOverlays ||
                                    transitions.any {
                                        it.fromContent == Overlays.NotificationsShade ||
                                            it.toContent == Overlays.NotificationsShade
                                    }
                            }
                        }
                    }
                DisposableEffect(
                    shadeProvider,
                    isForegroundChromeActive,
                    aviumHeaderViewModel,
                    notifWaterfallProgress,
                    statusBarTopDp,
                    navBarBottomDp,
                    notificationStackPadding,
                    stackScrollView,
                ) {
                    if (isForegroundChromeActive) {
                        shadeProvider.setNotificationForegroundChrome {
                            val headerWaterfallModifier =
                                if (notifWaterfallProgress != null) {
                                    with(shadeProvider) {
                                        Modifier.applyWaterfallRow(
                                            rowIndex = 0,
                                            progressProvider = notifWaterfallProgress,
                                            minScale = 0.96f,
                                        )
                                    }
                                } else {
                                    Modifier
                                }
                            NotificationsEditorialHeaderContent(
                                viewModel = aviumHeaderViewModel,
                                contentKey = contentKey,
                                layoutState = layoutState,
                                onClockClicked = viewModel::onClockClicked,
                                modifier =
                                    Modifier.align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .onGloballyPositioned { coords ->
                                            val b = coords.boundsInWindow().bottom
                                            if (b > statusBarTopPx + 10f) {
                                                measuredHeaderBottomPx = b
                                            }
                                        }
                                        .then(headerWaterfallModifier)
                                        .padding(
                                            top = statusBarTopDp,
                                            start = notificationStackPadding,
                                            end = notificationStackPadding,
                                        ),
                            )

                            val clearAllWaterfallModifier =
                                if (notifWaterfallProgress != null) {
                                    with(shadeProvider) {
                                        Modifier.applyClearAllFadeScale(
                                            progressProvider = notifWaterfallProgress,
                                        )
                                    }
                                } else {
                                    Modifier
                                }
                            shadeProvider.RenderNotificationShadeClearAllButton(
                                onClearAll = { hideSilentSection ->
                                    (stackScrollView as? NotificationStackScrollLayout)
                                        ?.clearAllNotifications(hideSilentSection)
                                },
                                modifier =
                                    Modifier.align(Alignment.BottomCenter)
                                        .padding(bottom = navBarBottomDp + 18.dp)
                                        .then(clearAllWaterfallModifier),
                            )
                        }
                    } else {
                        shadeProvider.setNotificationForegroundChrome(null)
                    }
                    onDispose { shadeProvider.setNotificationForegroundChrome(null) }
                }
            }
            val composeEdgeFadeEffect =
                remember(
                    useAviumNotificationUi,
                    shadeProvider,
                    statusBarTopPx,
                    measuredHeaderBottomPx,
                    navBarBottomPx,
                    viewportHeightPx,
                    density.density,
                ) {
                    if (useAviumNotificationUi && shadeProvider != null && viewportHeightPx > 0f) {
                        shadeProvider
                            .createNotificationEdgeFadeRenderEffect(
                                statusBarTopPx = statusBarTopPx,
                                headerBottomPx = measuredHeaderBottomPx,
                                navBarBottomPx = navBarBottomPx,
                                viewportHeightPx = viewportHeightPx,
                                density = density.density,
                            )
                            ?.asComposeRenderEffect()
                    } else {
                        null
                    }
                }
            Box(
                modifier =
                    Modifier.thenIf(isFullBleed) { Modifier.fillMaxSize() }
                        .onSizeChanged { viewportHeightPx = it.height.toFloat() }
            ) {
            Column(
                modifier =
                    Modifier.thenIf(isFullBleed) { Modifier.fillMaxSize() }
                        .focusRequester(focusRequester)
                        .focusable()
                        .semantics { paneTitle = accessibilityTitle }
                        .sysuiResTag("notifications_container")
            ) {
                if (!useAviumNotificationUi && isFullWidth) {
                    Box(
                        Modifier.padding(
                            start = notificationStackPadding + 16.dp,
                            end = notificationStackPadding,
                            top = 4.dp,
                        )
                    ) {
                        with(lockscreenElements) {
                            LockscreenElement(
                                LockscreenElementKeys.Clock.Small,
                                Modifier.height(88.dp)
                                    .doNotClipByShadeIf(
                                        isLockscreenToNotificationShadeTransition,
                                        shadeContainerState,
                                    ),
                            )
                        }
                        // Render an empty click handler above the clock, to ensure the clock's
                        // Android view doesn't intercept clicks.
                        Spacer(
                            Modifier.matchParentSize().clickable(role = Role.Button) {
                                viewModel.onClockClicked()
                            }
                        )
                    }
                }

                ScrollingNotificationPanel(
                    tag = "NotifShadeOverlay",
                    shadeSession = shadeSession,
                    stackScrollView = stackScrollView,
                    viewModel = placeholderViewModel,
                    jankMonitor = jankMonitor,
                    stackTopPadding = {
                        if (useAviumNotificationUi) 0
                        else (shadeDimensions?.contentPaddingTop ?: notificationStackPadding).roundToPx()
                    },
                    stackBottomPadding = {
                        if (useAviumNotificationUi) 0
                        else (shadeDimensions?.contentPaddingBottom ?: notificationStackPadding).roundToPx()
                    },
                    shouldDrawScrimBackground = false,
                    useVerticalOverscrollEffect = !useAviumNotificationUi,
                    modifier =
                        if (useAviumNotificationUi) {
                            Modifier.fillMaxSize().graphicsLayer {
                                val raw = notifWaterfallProgress?.invoke() ?: -1f
                                renderEffect =
                                    if (
                                        viewModel.showMedia &&
                                            raw >= -0.5f &&
                                            !bypassStackProvider()
                                    ) {
                                        composeEdgeFadeEffect
                                    } else {
                                        null
                                    }
                            }
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    scrollableContent = {
                        if (useAviumNotificationUi) {
                            Spacer(Modifier.height(headerSpacerDp))
                        }
                        if (viewModel.showMedia) {
                            val mediaWaterfallModifier =
                                if (
                                    useAviumNotificationUi &&
                                        shadeProvider != null &&
                                        notifWaterfallProgress != null
                                ) {
                                    with(shadeProvider) {
                                        Modifier.applyWaterfallRow(
                                            rowIndex = 1,
                                            progressProvider = notifWaterfallProgress,
                                            minScale = 0.80f,
                                        )
                                    }
                                } else {
                                    Modifier
                                }
                            val mediaModifier =
                                Modifier.then(mediaWaterfallModifier)
                                    .padding(bottom = notificationStackPadding)
                                    .padding(
                                        horizontal =
                                            shadeDimensions?.contentPaddingHorizontal
                                                ?: notificationStackPadding
                                    )
                                    .doNotClipByShadeIf(
                                        isLockscreenToNotificationShadeTransition,
                                        shadeContainerState,
                                    )
                            if (StatusBarHeadline.isEnabled) {
                                Media(
                                    viewModelFactory = viewModel.mediaViewModelFactory,
                                    presentationStyle = MediaPresentationStyle.Default,
                                    behavior = viewModel.mediaUiBehavior,
                                    onDismissed = viewModel::onMediaSwipeToDismiss,
                                    modifier = mediaModifier,
                                    location = Media.Location.SHADE,
                                )
                            } else {
                                Element(
                                    key = LockscreenElementKeys.MediaCarousel,
                                    modifier = mediaModifier,
                                ) {
                                    Media(
                                        viewModelFactory = viewModel.mediaViewModelFactory,
                                        presentationStyle = MediaPresentationStyle.Default,
                                        behavior = viewModel.mediaUiBehavior,
                                        onDismissed = viewModel::onMediaSwipeToDismiss,
                                        location = Media.Location.SHADE,
                                    )
                                }
                            }
                        }

                        // Empty shade is placed in scrollable content here so that the NSSL
                        // (which contains the footer) is positioned below it when empty.
                        if (EmptyShadeInCompose.isEnabled) {
                            val emptyWaterfallModifier =
                                if (
                                    useAviumNotificationUi &&
                                        shadeProvider != null &&
                                        notifWaterfallProgress != null
                                ) {
                                    with(shadeProvider) {
                                        Modifier.applyWaterfallRow(
                                            rowIndex = 1,
                                            progressProvider = notifWaterfallProgress,
                                            minScale = 0.80f,
                                        )
                                    }
                                } else {
                                    Modifier
                                }
                            AnimatedEmptyNotificationShade(
                                viewModel = placeholderViewModel,
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .then(emptyWaterfallModifier)
                                        .animateContentSizeNoClip(),
                            )
                        }

                        StackPlaceholder(
                            tag = "NotifShadeOverlay",
                            viewModel = placeholderViewModel,
                            stackScrollView = stackScrollView,
                        )
                        if (useAviumNotificationUi) {
                            Spacer(Modifier.height(navBarBottomDp + 94.dp))
                        }
                    },
                    fixedContent = {
                        HeadsUpPlaceholder(
                            tag = "NotifShadeOverlay",
                            stackScrollView = stackScrollView,
                            viewModel = placeholderViewModel,
                            modifier =
                                Modifier.padding(
                                    top =
                                        if (useAviumNotificationUi) {
                                            headerSpacerDp
                                        } else {
                                            shadeDimensions?.contentPaddingTop
                                                ?: notificationStackPadding
                                        }
                                ),
                        )

                        if (NotificationRulesUi.isEnabled) {
                            NotificationRulesEntryPoint(
                                notificationRulesParentViewModel = notificationRulesParentViewModel,
                                modifier =
                                    Modifier.fillMaxWidth().align(alignment = Alignment.BottomStart),
                            )
                        }
                    },
                )
            }

            if (useAviumNotificationUi) {
                // Keep the top-right status bar edge (TopEdgeEndHalf) above verticalScroll so
                // dragging down from Top-Right to switch to Control Center ALWAYS reaches
                // SceneTransitionLayout directly, even when the notification list is scrolled down.
                Box(
                    modifier =
                        Modifier.align(Alignment.TopEnd)
                            .fillMaxWidth(0.5f)
                            .height(statusBarTopDp)
                            .pointerInput(Unit) {}
                )
            }

            // Header and bottom clear-all button are hosted above NSSL via
            // shadeProvider.setNotificationForegroundChrome so scrolling notifications pass
            // physically underneath them with progressive gradient blur & fade-out.
            }
        }
    }

    private fun Modifier.doNotClipByShadeIf(
        condition: Boolean,
        shadeState: ContainerState,
    ): Modifier {
        return this.thenIf(condition) { Modifier.drawInContainer(shadeState) }
    }
}

object NotificationsShade {
    object Elements {
        val Panel = ElementKey("NotificationsShadeOverlayPanel")
        val StatusBar = ElementKey("NotificationsShadeOverlayStatusBar")
    }
}
