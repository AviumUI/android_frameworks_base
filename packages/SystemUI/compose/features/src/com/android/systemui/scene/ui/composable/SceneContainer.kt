/*
 * Copyright (C) 2023 The Android Open Source Project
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

@file:OptIn(ExperimentalMaterial3Api::class)

package com.android.systemui.scene.ui.composable

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAny
import androidx.core.content.res.ResourcesCompat
import com.android.compose.animation.scene.Back
import com.android.compose.animation.scene.ContentKey
import com.android.compose.animation.scene.DynamicSizeEdgeDetector
import com.android.compose.animation.scene.OverlayKey
import com.android.compose.animation.scene.PassthroughSwipeDetector
import com.android.compose.animation.scene.SceneKey
import com.android.compose.animation.scene.SceneTransitionLayout
import com.android.compose.animation.scene.SwipeDetector
import com.android.compose.animation.scene.SwipeSourceDetector
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.animation.scene.observableTransitionState
import com.android.compose.animation.scene.rememberMutableSceneTransitionLayoutState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import com.android.compose.gesture.effect.ContentOverscrollEffect
import com.android.compose.gesture.effect.ContentOverscrollEffectOptions
import com.android.compose.gesture.effect.ContentOverscrollFactory
import com.android.compose.gesture.effect.RawDistance
import com.android.compose.gesture.effect.VisualDistance
import com.android.compose.gesture.effect.rememberOffsetOverscrollEffectFactory
import com.android.compose.snapshot.ObserveReads
import com.android.internal.annotations.VisibleForTesting
import com.android.systemui.DejankUtils
import com.android.systemui.Flags
import com.android.systemui.Flags.blackScreenOnSceneContainerStartFix
import com.android.systemui.lifecycle.rememberActivated
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.res.R
import com.android.systemui.scene.shared.flag.DepthControllerCleanupFlag
import com.android.systemui.qs.panels.ui.compose.LocalQsOverPullPx
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.window.shared.model.BlurEffect
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.android.systemui.scene.shared.model.SceneDataSourceDelegator
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.scene.ui.view.SceneJankMonitor
import com.android.systemui.scene.ui.view.SceneTransitionLatencyMonitor
import com.android.systemui.scene.ui.viewmodel.SceneContainerSwipeDetector
import com.android.systemui.scene.ui.viewmodel.SceneContainerViewModel
import com.android.systemui.statusbar.notification.stack.ui.viewbinder.SharedNotificationContainerBinderNotifier
import kotlinx.coroutines.CoroutineScope

/**
 * Renders a container of a collection of "scenes" that the user can switch between using certain
 * user actions (for instance, swiping up and down) or that can be switched automatically based on
 * application business logic in response to certain events (for example, the device unlocking).
 *
 * It's possible for the application to host several such scene containers, the configuration system
 * allows configuring each container with its own set of scenes. Scenes can be present in multiple
 * containers.
 *
 * @param viewModel The UI state holder for this container.
 * @param sceneByKey Mapping of [Scene] by [SceneKey], ordered by z-order such that the last scene
 *   is rendered on top of all other scenes. It's critical that this map contains exactly and only
 *   the scenes on this container. In other words: (a) there should be no scene in this map that is
 *   not in the configuration for this container and (b) all scenes in the configuration must have
 *   entries in this map.
 * @param overlayByKey Mapping of [Overlay] by [OverlayKey], ordered by z-order such that the last
 *   overlay is rendered on top of all other overlays. It's critical that this map contains exactly
 *   and only the overlays on this container. In other words: (a) there should be no overlay in this
 *   map that is not in the configuration for this container and (b) all overlays in the
 *   configuration must have entries in this map.
 * @param modifier A modifier.
 */
@Composable
fun SceneContainer(
    viewModel: SceneContainerViewModel,
    sceneByKey: Map<SceneKey, Scene>,
    overlayByKey: Map<OverlayKey, Overlay>,
    initialSceneKey: SceneKey,
    transitionsBuilder: SceneContainerTransitionsBuilder,
    dataSourceDelegator: SceneDataSourceDelegator,
    sharedNotificationContainerBinderNotifier: SharedNotificationContainerBinderNotifier,
    sceneJankMonitorFactory: SceneJankMonitor.Factory,
    sceneTransitionLatencyMonitor: SceneTransitionLatencyMonitor,
    onTransitionStart:
        (transition: TransitionState.Transition, animationScope: CoroutineScope) -> Unit,
    onSnap: (idle: TransitionState.Idle) -> Unit,
    modifier: Modifier = Modifier,
    swipeVelocityThreshold: Dp = SceneContainerDefaults.SwipeVelocityThreshold,
    @VisibleForTesting implicitTestTags: Boolean = false,
) {
    WithSceneContainerPreloadedResources(
        viewModel = viewModel.preloadedResourcesViewModel,
        sharedNotificationContainerBinderNotifier = sharedNotificationContainerBinderNotifier,
    ) {
        InternalSceneContainer(
            viewModel = viewModel,
            sceneByKey = sceneByKey,
            overlayByKey = overlayByKey,
            initialSceneKey = initialSceneKey,
            transitionsBuilder = transitionsBuilder,
            dataSourceDelegator = dataSourceDelegator,
            sceneJankMonitorFactory = sceneJankMonitorFactory,
            sceneTransitionLatencyMonitor = sceneTransitionLatencyMonitor,
            onTransitionStart = onTransitionStart,
            onSnap = onSnap,
            modifier = modifier,
            swipeVelocityThreshold = swipeVelocityThreshold,
            implicitTestTags = implicitTestTags,
        )
    }
}

@Composable
private fun InternalSceneContainer(
    viewModel: SceneContainerViewModel,
    sceneByKey: Map<SceneKey, Scene>,
    overlayByKey: Map<OverlayKey, Overlay>,
    initialSceneKey: SceneKey,
    transitionsBuilder: SceneContainerTransitionsBuilder,
    dataSourceDelegator: SceneDataSourceDelegator,
    sceneJankMonitorFactory: SceneJankMonitor.Factory,
    sceneTransitionLatencyMonitor: SceneTransitionLatencyMonitor,
    onTransitionStart:
        (transition: TransitionState.Transition, animationScope: CoroutineScope) -> Unit,
    onSnap: (idle: TransitionState.Idle) -> Unit,
    swipeVelocityThreshold: Dp,
    implicitTestTags: Boolean,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()

    val view = LocalView.current
    val sceneJankMonitor =
        rememberActivated(traceName = "sceneJankMonitor") { sceneJankMonitorFactory.create() }

    val hapticFeedback = LocalHapticFeedback.current
    val isFullWidthShade = ShadeDimens.IsFullWidth
    val shadeExpansionMotion = OverlayPanel.rememberPanelExpansionMotion(isFullWidthShade)
    val animateQsTilesViewModel =
        rememberViewModel(traceName = "SceneContainer.animateQsTilesViewModel") {
            viewModel.animateQsTilesViewModelFactory.create()
        }

    val resources = LocalResources.current
    val sceneTransitions =
        remember(
            hapticFeedback,
            shadeExpansionMotion,
            animateQsTilesViewModel,
            resources,
            viewModel.toBouncerTransitionViewModel,
        ) {
            transitionsBuilder.build(
                shadeExpansionMotion,
                viewModel.hapticsViewModel.getRevealHaptics(hapticFeedback),
                animateQsTilesViewModel,
                viewModel.toBouncerTransitionViewModel,
                resources,
            )
        }

    val state =
        rememberMutableSceneTransitionLayoutState(
            initialScene = initialSceneKey,
            canChangeScene = { toScene -> viewModel.canChangeScene(toScene) },
            canShowOverlay = { overlay -> viewModel.canShowOrReplaceOverlay(overlay) },
            canReplaceOverlay = { beingReplaced, newlyShown ->
                viewModel.canShowOrReplaceOverlay(
                    newlyShown = newlyShown,
                    beingReplaced = beingReplaced,
                )
            },
            transitions = sceneTransitions,
            onTransitionStart = { transition ->
                onTransitionStart(transition, coroutineScope)

                if (Flags.flexiglassReportExpensiveFrames()) {
                    DejankUtils.notifyRendererOfExpensiveFrame(
                        view,
                        "starting transition ${transition.fromContent.debugName} →" +
                            " ${transition.toContent.debugName}",
                    )
                }

                sceneJankMonitor.onTransitionStart(
                    view = view,
                    from = transition.fromContent,
                    to = transition.toContent,
                    cuj = transition.cuj,
                    cujTag = transition.cujTag,
                )
                sceneTransitionLatencyMonitor.onTransitionStart(transition)
            },
            onTransitionEnd = { transition ->
                sceneJankMonitor.onTransitionEnd(
                    from = transition.fromContent,
                    to = transition.toContent,
                    cuj = transition.cuj,
                )
            },
            onSnap = onSnap,
            deferTransitionProgress = true,
        )

    LaunchedEffect(Unit) { viewModel.onInitialComposition() }

    DisposableEffect(state) {
        val dataSource = SceneTransitionLayoutDataSource(state, coroutineScope)
        dataSourceDelegator.setDelegate(
            dataSource,
            supportedScenes = sceneByKey.keys,
            supportedOverlays = overlayByKey.keys,
        )
        onDispose { dataSourceDelegator.clearDelegate() }
    }

    DisposableEffect(viewModel, state) {
        viewModel.setTransitionState(state.observableTransitionState())
        onDispose { viewModel.setTransitionState(null) }
    }

    val actionableContentKey =
        viewModel.getActionableContentKey(state.currentScene, state.currentOverlays, overlayByKey)
    val userActionsByContentKey: MutableMap<ContentKey, Map<UserAction, UserActionResult>> =
        remember {
            mutableStateMapOf()
        }

    val userActionsInitializedByContentKey: MutableMap<ContentKey, Boolean> = remember {
        mutableStateMapOf()
    }

    if (
        blackScreenOnSceneContainerStartFix() &&
            state.transitionState.isIdle() &&
            userActionsInitializedByContentKey.getOrDefault(
                state.transitionState.currentScene,
                false,
            )
    ) {
        // No transition is ongoing (idle) and the [currentScene] has composed after its userActions
        // have been initialized.
        // The requirement for the scene to have initialized userActions is a workaround for
        // userActions not being available on the first frame(s).
        // TODO(b/505426111): Remove that condition when userActions are available on first frame.
        DisposableEffect(state.transitionState.currentScene) {
            viewModel.onIdleSceneEnteredComposition(state.transitionState.currentScene)
            onDispose { viewModel.onIdleSceneExitedComposition(state.transitionState.currentScene) }
        }
    }

    if (DepthControllerCleanupFlag.isEnabled) {
        WindowBackgroundBlur(viewModel.blurViewModel, state)
    } else {
        ChasingQuickSettingsWindowBlur(viewModel.blurViewModel, state)
    }

    val shadeAuthRequest by
        remember(
            viewModel.lockscreenNotificationsShadeViewModel
                .notifsHiddenByShowNotificationsOnLockscreenSetting
        ) {
            derivedStateOf {
                viewModel.lockscreenNotificationsShadeViewModel.createAuthRequest(
                    state.transitionState
                )
            }
        }

    ObserveReads {
        if (shadeAuthRequest.required) {
            viewModel.lockscreenNotificationsShadeViewModel.requestAuthToShowShade(
                onCancelSceneKey = shadeAuthRequest.onCancelSceneKey ?: Scenes.Lockscreen
            )
        }
    }

    val hasAnyEnabledBackHandler =
        LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher?.hasEnabledCallbacks() ==
            true

    val swipeSourceDetector =
        rememberSwipeSourceDetector(
            statusBarHeightPx = viewModel.statusBarHeightPx,
            useSplitEdgeGesture = viewModel.useSplitEdgeGestureDetection,
        )

    val aodOrDozing = viewModel.isAodOrDozing
    val isGestureNavigation = viewModel.isGestureNavigation
    LaunchedEffect(
        actionableContentKey,
        aodOrDozing,
        state.currentScene,
        hasAnyEnabledBackHandler,
        isGestureNavigation,
    ) {
        try {
            val actionableContent: ActionableContent =
                checkNotNull(
                    overlayByKey[actionableContentKey] ?: sceneByKey[actionableContentKey]
                ) {
                    "invalid ContentKey: $actionableContentKey"
                }
            viewModel.filteredUserActions(actionableContent.userActions).collect { userActions ->
                userActionsByContentKey[actionableContentKey] =
                    viewModel.resolveSceneFamilies(userActions)
                viewModel.updateNavigationBarVisibility(
                    windowInsetsController = view.windowInsetsController,
                    hasBackAction = userActions.containsKey(Back),
                    sceneKey = state.currentScene,
                    aodOrDozing = aodOrDozing,
                    hasAnyEnabledBackHandler = hasAnyEnabledBackHandler,
                    isGestureNavigation = isGestureNavigation,
                )
            }
        } finally {
            userActionsByContentKey[actionableContentKey] = emptyMap()
        }
    }

    // Use the unified OffsetOverscrollEffect for both scenes and overlays so that
    // layout-driven elements (including NotificationStackScrollLayout) move in lockstep
    // with the Compose overlay panel instead of mismatching GPU stretch distortion.
    val offsetOverscrollEffectFactory = rememberOffsetOverscrollEffectFactory()
    val overlayEffectFactory = offsetOverscrollEffectFactory
    val qsOverPullHolder = remember { QsOverPullHolder() }
    val qsOverPullPxProvider =
        remember(qsOverPullHolder) { { qsOverPullHolder.currentOverPullPx } }
    val qsOverPullEffectFactory =
        remember(qsOverPullHolder) { QsOverPullEffectFactory(qsOverPullHolder) }

    // Guarantee over-pull never leaks across gestures: reset whenever Idle or finger lifted.
    LaunchedEffect(state, qsOverPullHolder) {
        snapshotFlow {
            val ts = state.transitionState
            ts is TransitionState.Idle ||
                (ts is TransitionState.Transition && !ts.isUserInputOngoing)
        }.collect { shouldReset ->
            if (shouldReset) {
                qsOverPullHolder.resetAll()
            }
        }
    }

    SceneFrameworkTracing.Trace(state)

    Box(
        modifier =
            modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(false)
                    if (state.transitionState is TransitionState.Idle) {
                        qsOverPullHolder.resetAll()
                    }
                    viewModel.onSceneContainerUserInputStarted()
                }
            }
    ) {
        SceneRevealScrim(
            viewModel = viewModel.lightRevealScrim,
            wallpaperViewModel = viewModel.wallpaperViewModel,
            modifier = Modifier.fillMaxSize(),
        )

        SceneTransitionLayout(
            state = state,
            modifier = Modifier.fillMaxSize(),
            swipeSourceDetector = swipeSourceDetector,
            swipeDetector =
                remember {
                    object : SwipeDetector {
                        val delegate =
                            PassthroughSwipeDetector(velocityThreshold = swipeVelocityThreshold)
                        override val velocityThreshold: Dp
                            get() = delegate.velocityThreshold

                        override fun detectSwipe(change: PointerInputChange): Boolean {
                            // Ignore mouse-initiated swipe gestures as they are not expected in
                            // the desktop environment.
                            if (
                                resources.getBoolean(
                                    R.bool.config_ignoreMouseSwipeInSceneContainer
                                ) &&
                                    change.type == PointerType.Mouse &&
                                    !(Flags.nesteddraggableTouchpadPanDrags() &&
                                        isPanChange(change))
                            ) {
                                return false
                            }
                            return delegate.detectSwipe(change)
                        }
                    }
                },
            implicitTestTags = implicitTestTags,
            debugName = "SceneContainer",
        ) {
            sceneByKey.forEach { (sceneKey, scene) ->
                scene(
                    key = sceneKey,
                    userActions = userActionsByContentKey.getOrDefault(sceneKey, emptyMap()),
                    effectFactory = offsetOverscrollEffectFactory,
                    alwaysCompose = scene.alwaysCompose,
                ) {
                    // Activate the scene.
                    LaunchedEffect(scene) { scene.activate() }

                    if (blackScreenOnSceneContainerStartFix()) {
                        LaunchedEffect(scene) {
                            scene.userActionsInitialized.collect { value ->
                                userActionsInitializedByContentKey[sceneKey] = value
                            }
                        }
                    }

                    // Render the scene.
                    with(scene) {
                        this@scene.Content(
                            modifier = Modifier.element(sceneKey.rootElementKey).fillMaxSize()
                        )
                    }
                }
            }
            overlayByKey.forEach { (overlayKey, overlay) ->
                overlay(
                    key = overlayKey,
                    userActions = userActionsByContentKey.getOrDefault(overlayKey, emptyMap()),
                    effectFactory =
                        if (overlayKey == Overlays.QuickSettingsShade) {
                            qsOverPullEffectFactory
                        } else {
                            overlayEffectFactory
                        },
                    alwaysCompose = overlay.alwaysCompose,
                    // The bouncer overlay is special and not rendered here, so avoid adding
                    // the fullscreen clickable which modals typically introduce. This avoids
                    // issues with accessibility touch exploration while on the bouncer.
                    isModal = overlayKey != Overlays.Bouncer,
                ) {
                    // Activate the overlay.
                    LaunchedEffect(overlay) { overlay.activate() }

                    if (overlayKey == Overlays.Bouncer) {
                        // The bouncer overlay is special because it needs to be rendered above the
                        // notifications which, themselves, are rendered above the scene container.
                        //
                        // There is a separate, external, bouncer scene container whose only job is
                        // to render the bouncer overlay. We still want to have the overlay here in
                        // this scene container because we still need it to manage transitions in
                        // and out of that overlay - but we delegate the actual showing and
                        // transition animations out to that dedicated bouncer scene container.
                        return@overlay
                    }

                    // Render the overlay.
                    if (overlayKey == Overlays.QuickSettingsShade) {
                        CompositionLocalProvider(
                            LocalQsOverPullPx provides qsOverPullPxProvider
                        ) {
                            with(overlay) { this@overlay.Content(Modifier) }
                        }
                    } else {
                        with(overlay) { this@overlay.Content(Modifier) }
                    }
                }
            }
        }
    }
}

private class QsOverPullHolder {
    private val _overPullPx = mutableFloatStateOf(0f)
    val currentOverPullPx: Float
        get() = _overPullPx.floatValue

    val effects = mutableListOf<QsOverPullEffect>()

    fun updateFromEffects() {
        var maxDist = 0f
        for (i in effects.indices) {
            val d = effects[i].rawDistance.value
            if (d > maxDist) maxDist = d
        }
        _overPullPx.floatValue = maxDist
    }

    fun resetAll() {
        for (i in effects.indices) {
            effects[i].resetInternal()
        }
        if (_overPullPx.floatValue != 0f) {
            _overPullPx.floatValue = 0f
        }
    }
}

private class QsOverPullEffect(
    private val options: ContentOverscrollEffectOptions,
    private val holder: QsOverPullHolder,
) : ContentOverscrollEffect {
    private val rawPxState = mutableFloatStateOf(0f)

    override val debugLabel: String?
        get() = options.debugLabel

    override val rawDistance: RawDistance
        get() = RawDistance(rawPxState.floatValue)

    override val visualDistance: VisualDistance
        get() = VisualDistance(rawPxState.floatValue)

    override val isInProgress: Boolean
        get() = rawPxState.floatValue > 0.001f

    // No-op layout node: keeps isAttached = true so STL dispatches seamless vertical
    // over-pull deltas without uniformly shifting the entire panel.
    override val node: DelegatableNode = object : Modifier.Node() {}

    fun resetInternal() {
        if (rawPxState.floatValue != 0f) {
            rawPxState.floatValue = 0f
        }
    }

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        val dy = delta.y
        val currentRaw = rawPxState.floatValue

        // Pre-scroll: if currently stretched downward (raw > 0) and user drags back UP (dy < 0),
        // smoothly unwind the over-pull 1:1 before passing remaining upward delta to STL.
        val consumedPre =
            if (dy < 0f && currentRaw > 0.001f) {
                val next = currentRaw + dy
                if (next <= 0f) {
                    rawPxState.floatValue = 0f
                    holder.updateFromEffects()
                    Offset(0f, -currentRaw)
                } else {
                    rawPxState.floatValue = next
                    holder.updateFromEffects()
                    Offset(0f, dy)
                }
            } else {
                Offset.Zero
            }

        val leftForScroll = delta - consumedPre
        val consumedScroll = performScroll(leftForScroll)
        val unconsumed = leftForScroll - consumedScroll

        // Post-scroll: accumulate positive downward UserInput deltas into over-pull tension.
        val consumedPost =
            if (source == NestedScrollSource.UserInput && unconsumed.y > 0.001f) {
                rawPxState.floatValue = (rawPxState.floatValue + unconsumed.y).coerceAtLeast(0f)
                holder.updateFromEffects()
                Offset(0f, unconsumed.y)
            } else {
                Offset.Zero
            }

        return consumedPre + consumedScroll + consumedPost
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        val hadOverPull = rawPxState.floatValue > 0.001f
        // Immediately release over-pull target to 0f on finger lift: each row's live 120Hz
        // spring recoils smoothly and directly to rest (1f) with zero double-spring lag
        // and zero possibility of stale over-pull leaking to the next gesture.
        rawPxState.floatValue = 0f
        holder.updateFromEffects()
        if (hadOverPull && options.alwaysConsumeFullFling) {
            performFling(Velocity.Zero)
        } else {
            performFling(velocity)
        }
    }
}

private data class QsOverPullEffectFactory(
    private val holder: QsOverPullHolder,
) : ContentOverscrollFactory {
    override fun createContentOverscrollEffect(
        options: ContentOverscrollEffectOptions
    ): ContentOverscrollEffect {
        val tracker = QsOverPullEffect(options = options, holder = holder)
        holder.effects.add(tracker)
        return tracker
    }
}

/**
 * Decouples window background blur from instantaneous finger progress when QuickSettingsShade is
 * active or transitioning, driving blur with an independent critically-damped chase spring
 * (`stiffness = 135f, dampingRatio = 0.96f`) so the glass smoothly catches up to finger motion.
 */
@Composable
private fun ChasingQuickSettingsWindowBlur(
    blurViewModel: com.android.systemui.scene.ui.viewmodel.SceneTransitionBlurViewModel,
    state: com.android.compose.animation.scene.SceneTransitionLayoutState,
) {
    val chasingRadius = remember { mutableFloatStateOf(0f) }
    val chasingScale = remember { mutableFloatStateOf(1f) }
    val isQsBlurChasing = remember { androidx.compose.runtime.mutableStateOf(false) }

    fun readTarget(): Pair<Boolean, BlurEffect?> {
        val ts = state.transitionState
        val qsInvolved =
            ts.isTransitioningFromOrTo(Overlays.QuickSettingsShade) ||
                Overlays.QuickSettingsShade in ts.currentOverlays
        val rawBlur = blurViewModel.computeLegacyBackgroundBlur(ts)
        val shapedBlur =
            if (
                rawBlur != null &&
                    ts is com.android.compose.animation.scene.content.state.TransitionState.Transition &&
                    ts.toContent == Overlays.QuickSettingsShade
            ) {
                val p = ts.progress.coerceIn(0f, 1f)
                val maxRadius = if (p > 0.001f) rawBlur.radius / p else rawBlur.radius
                val shapedFraction = if (p >= 0.26f) 1f else (p / 0.30f).coerceIn(0f, 0.85f)
                BlurEffect(
                    radius = (maxRadius * shapedFraction).coerceAtMost(maxRadius),
                    scale = rawBlur.scale,
                )
            } else {
                rawBlur
            }
        return qsInvolved to shapedBlur
    }

    LaunchedEffect(blurViewModel, state) {
        var rPos = chasingRadius.floatValue
        var rVel = 0f
        var sPos = chasingScale.floatValue
        var sVel = 0f
        var lastNanos = 0L
        val k = 135f
        val c = 2f * 0.96f * sqrt(k)

        while (true) {
            val (qsInvolved, targetBlur) = readTarget()
            if (targetBlur == null) {
                lastNanos = 0L
                snapshotFlow { readTarget() }.first { it.second != null }
                continue
            }

            if (!qsInvolved && rPos <= 0.5f && targetBlur.radius <= 0.5f) {
                isQsBlurChasing.value = false
                rPos = targetBlur.radius
                rVel = 0f
                sPos = targetBlur.scale
                sVel = 0f
                chasingRadius.floatValue = rPos
                chasingScale.floatValue = sPos
                lastNanos = 0L
                snapshotFlow { readTarget() }.first { (qs, b) ->
                    qs || (b != null && abs(b.radius - rPos) > 0.5f)
                }
                continue
            }

            if (qsInvolved || rPos > 0.5f) {
                isQsBlurChasing.value = true
                val settled =
                    abs(targetBlur.radius - rPos) <= 0.25f &&
                        abs(rVel) <= 0.5f &&
                        abs(targetBlur.scale - sPos) <= 0.0005f &&
                        abs(sVel) <= 0.001f
                if (settled) {
                    rPos = targetBlur.radius
                    rVel = 0f
                    sPos = targetBlur.scale
                    sVel = 0f
                    chasingRadius.floatValue = rPos
                    chasingScale.floatValue = sPos
                    if (!qsInvolved && rPos <= 0.5f) {
                        isQsBlurChasing.value = false
                    }
                    lastNanos = 0L
                    snapshotFlow { readTarget() }.first { (_, b) ->
                        b != null &&
                            (abs(b.radius - rPos) > 0.25f || abs(b.scale - sPos) > 0.0005f)
                    }
                    continue
                }

                withFrameNanos { frameNanos ->
                    val (_, liveTarget) = readTarget()
                    val tRadius = liveTarget?.radius ?: rPos
                    val tScale = liveTarget?.scale ?: sPos
                    val dt =
                        if (lastNanos == 0L) 1f / 120f
                        else ((frameNanos - lastNanos) * 1e-9f).coerceIn(0.001f, 0.032f)
                    lastNanos = frameNanos

                    val subDt = dt * 0.5f
                    repeat(2) {
                        val rAcc = (tRadius - rPos) * k - rVel * c
                        rVel += rAcc * subDt
                        rPos += rVel * subDt

                        val sAcc = (tScale - sPos) * k - sVel * c
                        sVel += sAcc * subDt
                        sPos += sVel * subDt
                    }
                    chasingRadius.floatValue = rPos.coerceAtLeast(0f)
                    chasingScale.floatValue = sPos
                }
            }
        }
    }

    ObserveReads {
        val ts = state.transitionState
        val qsInvolved =
            ts.isTransitioningFromOrTo(Overlays.QuickSettingsShade) ||
                Overlays.QuickSettingsShade in ts.currentOverlays
        if (qsInvolved || isQsBlurChasing.value) {
            blurViewModel.requestWindowBackgroundBlur(
                transitionState = ts,
                blurEffect =
                    BlurEffect(
                        chasingRadius.floatValue.coerceAtLeast(0f),
                        chasingScale.floatValue,
                    ),
            )
        } else {
            blurViewModel.requestWindowBackgroundBlur(ts)
        }
    }
}

/**
 * Remember and return the [SwipeSourceDetector] to use for defining which areas of the screen can
 * be defined in the [UserAction]s for this container.
 */
@Composable
private fun rememberSwipeSourceDetector(
    statusBarHeightPx: Int,
    useSplitEdgeGesture: Boolean,
): SwipeSourceDetector {
    val layoutDirection = LocalLayoutDirection.current
    val localResources = LocalResources.current
    val ltrSplitRatio =
        ResourcesCompat.getFloat(localResources, R.dimen.config_invocationGestureSplitRatio)

    return remember(statusBarHeightPx, useSplitEdgeGesture, layoutDirection, ltrSplitRatio) {
        val dynamicSizeEdgeDetector = DynamicSizeEdgeDetector { statusBarHeightPx }
        if (useSplitEdgeGesture) {
            val resolvedSplitRatio =
                if (layoutDirection == LayoutDirection.Ltr) ltrSplitRatio else 1 - ltrSplitRatio
            SceneContainerSwipeDetector(
                dynamicSizeEdgeDetector = dynamicSizeEdgeDetector,
                invocationGestureSplitRatio = resolvedSplitRatio,
            )
        } else {
            dynamicSizeEdgeDetector
        }
    }
}

private fun isPanChange(change: PointerInputChange): Boolean {
    if (change.type != PointerType.Mouse) {
        return false
    }

    if (change.panOffset.x != 0f || change.panOffset.y != 0f) {
        return true
    }

    return change.historical.fastAny { historicalChange ->
        return historicalChange.panOffset.x != 0f || historicalChange.panOffset.y != 0f
    }
}

object SceneContainerDefaults {
    val SwipeVelocityThreshold = 250.dp
}
