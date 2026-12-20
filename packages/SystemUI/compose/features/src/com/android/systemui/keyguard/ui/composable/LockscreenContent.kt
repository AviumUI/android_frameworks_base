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

package com.android.systemui.keyguard.ui.composable

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.snapshot.ObserveReads
import com.android.internal.jank.Cuj
import com.android.internal.jank.Cuj.CujType
import com.android.internal.jank.InteractionJankMonitor
import com.android.systemui.common.ui.compose.RecompositionScope
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.keyguard.domain.interactor.KeyguardClockInteractor
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.keyguard.shared.transition.KeyguardTransitionAnimationCallback
import com.android.systemui.keyguard.ui.composable.elements.LockscreenElements
import com.android.systemui.keyguard.ui.composable.modifier.nonAuthUI
import com.android.systemui.keyguard.ui.viewmodel.LockscreenBehindScrimViewModel
import com.android.systemui.keyguard.ui.viewmodel.LockscreenContentViewModel
import com.android.systemui.keyguard.ui.viewmodel.LockscreenFrontScrimViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementContext
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.qs.panels.ui.compose.AviumShadeHooks
import com.android.systemui.scene.shared.model.Overlays
import kotlin.math.min
import kotlinx.coroutines.flow.first
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import org.avium.systemui.lockscreen.CustomLockscreenClockManager
import org.avium.systemui.lockscreen.CustomLockscreenRepository
import platform.test.motion.compose.values.MotionTestValueKey
import platform.test.motion.compose.values.motionTestValues

/**
 * Renders the content of the lockscreen.
 *
 * This is separate from the [LockscreenScene] because it's meant to support usage of this UI from
 * outside the scene container framework.
 */
class LockscreenContent(
    private val viewModelFactory: LockscreenContentViewModel.Factory,
    private val lockscreenFrontScrimViewModelFactory: LockscreenFrontScrimViewModel.Factory,
    private val lockscreenBehindScrimViewModelFactory: LockscreenBehindScrimViewModel.Factory,
    private val lockscreenElements: LockscreenElements,
    private val clockInteractor: KeyguardClockInteractor,
    private val interactionJankMonitor: InteractionJankMonitor,
    private val customLockscreenRepository: CustomLockscreenRepository? = null,
    private val customLockscreenClockManager: CustomLockscreenClockManager? = null,
    private val activeNotificationsInteractor: ActiveNotificationsInteractor? = null,
) {
    @Composable
    fun ContentScope.Content(modifier: Modifier = Modifier) {
        val view = LocalView.current

        val viewModel =
            rememberViewModel("LockscreenContent-viewModel") {
                viewModelFactory.create(
                    keyguardTransitionAnimationCallback =
                        KeyguardTransitionAnimationCallbackImpl(
                            view,
                            interactionJankMonitor,
                            clockInteractor,
                        )
                )
            }

        val lockscreenFrontScrimViewModel =
            rememberViewModel("LockscreenContent-frontScrimViewModel") {
                lockscreenFrontScrimViewModelFactory.create()
            }
        val lockscreenBehindScrimViewModel =
            rememberViewModel("LockscreenContent-behindScrimViewModel") {
                lockscreenBehindScrimViewModelFactory.create()
            }

        // Alpha for the animation when transitioning from Shade scene to Lockscreen Scene and
        // ending user input, at which point the content fades in, visually completing the
        // transition.
        val contentAlphaAnimatable = remember { Animatable(1f) }
        ObserveReads {
            // Pipe the content alpha animation progress to the view model, so NSSL can fade-in the
            // stack in tandem.
            viewModel.setContentAlphaForLockscreenFadeIn(contentAlphaAnimatable.value)
        }

        RecompositionScope {
            // The `contentAlphaAnimatable` must animate from 0 -> 1 at the end of each
            // transition/end of user's gestures, iff the transition matched `shouldContentFadeIn`.
            //
            // Keep track of the last transition that required this fade-in, in order to trigger an
            // animation every time.
            var revealContentAfterTransition by remember {
                mutableStateOf<TransitionState.Transition?>(
                    value = null,
                    policy = referentialEqualityPolicy(),
                )
            }

            // Reading from layoutState.currentTransition will cause the surrounding Compose logic
            // to recompose each time a transition starts or ends. By nesting it inside a
            // ScopedRecompose, we isolate the recomposition to only the code that's inside this
            // lambda, preventing the larger compose logic from recomposing due to this state having
            // changed.
            layoutState.currentTransition
                ?.takeIf { currentTransition -> viewModel.shouldContentFadeIn(currentTransition) }
                ?.also { revealContentAfterTransition = it }

            LaunchedEffect(contentAlphaAnimatable, revealContentAfterTransition) {
                // When initially composed, either outside a transition or without the
                // shouldContentFadeIn, there's nothing to animate.
                val transitionToAwaitEnd = revealContentAfterTransition ?: return@LaunchedEffect

                // In all other cases, start transparent (the content won't be visible at the
                // beginning of such a transition)
                contentAlphaAnimatable.snapTo(0f)

                // Wait until the transition ended, was interrupted, or the user ended the gesture.
                snapshotFlow {
                        (transitionToAwaitEnd != layoutState.currentTransition) ||
                            !transitionToAwaitEnd.isUserInputOngoing
                    }
                    .first { it }

                // now fade the content in.
                contentAlphaAnimatable.animateTo(1f, tween())
            }
        }

        // Ensure clock events are connected. This is a no-op if they are already registered.
        clockInteractor.clockEventController.registerListeners()

        DisposableEffect(view) {
            val handle = clockInteractor.clockEventController.bind(view)
            onDispose { handle.dispose() }
        }

        LockscreenBehindScrim(
            lockscreenBehindScrimViewModel,
            Modifier.element(LockscreenElementKeys.BehindScrim),
        )
        if (customLockscreenRepository != null && customLockscreenClockManager != null) {
            val customLockscreenEnabled: Boolean by
                customLockscreenRepository.isEnabled.collectAsStateWithLifecycle()
            val customLockscreenVersion: Long by
                customLockscreenRepository.settingsVersion.collectAsStateWithLifecycle()
            val hasNotifications: Boolean by
                if (activeNotificationsInteractor != null) {
                    activeNotificationsInteractor.areAnyNotificationsPresent
                        .collectAsStateWithLifecycle(
                            initialValue =
                                activeNotificationsInteractor.areAnyNotificationsPresentValue
                        )
                } else {
                    remember { mutableStateOf(false) }
                }
            var customClockContainer by remember { mutableStateOf<FrameLayout?>(null) }
            LaunchedEffect(customLockscreenEnabled, customLockscreenVersion, hasNotifications) {
                if (customLockscreenEnabled) {
                    customLockscreenClockManager.onNotificationStateChanged(hasNotifications)
                    customClockContainer?.let { container ->
                        container.post {
                            customLockscreenRepository.setCustomClockBottomPx(
                                measureUpperCustomClockBottomPx(container)
                            )
                        }
                    }
                } else {
                    customLockscreenRepository.setCustomClockBottomPx(0)
                }
            }
            if (customLockscreenEnabled) {
                DisposableEffect(Unit) {
                    onDispose {
                        customClockContainer = null
                        customLockscreenRepository.setCustomClockBottomPx(0)
                        customLockscreenClockManager.onDestroy()
                    }
                }
                key(customLockscreenVersion) {
                    AndroidView(
                        factory = { ctx ->
                            customLockscreenClockManager.reload()
                            val clockView = customLockscreenClockManager.view
                            customLockscreenClockManager.onNotificationStateChanged(
                                hasNotifications
                            )
                            FrameLayout(ctx).apply {
                                if (clockView != null) {
                                    (clockView.parent as? ViewGroup)?.removeView(clockView)
                                    addView(
                                        clockView,
                                        FrameLayout.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        ),
                                    )
                                }
                                val updateClockBounds = {
                                    customLockscreenRepository.setCustomClockBottomPx(
                                        measureUpperCustomClockBottomPx(this)
                                    )
                                }
                                val layoutListener =
                                    ViewTreeObserver.OnGlobalLayoutListener { updateClockBounds() }
                                addOnAttachStateChangeListener(
                                    object : View.OnAttachStateChangeListener {
                                        override fun onViewAttachedToWindow(v: View) {
                                            v.viewTreeObserver.addOnGlobalLayoutListener(
                                                layoutListener
                                            )
                                            v.post { updateClockBounds() }
                                        }

                                        override fun onViewDetachedFromWindow(v: View) {
                                            if (v.viewTreeObserver.isAlive) {
                                                v.viewTreeObserver.removeOnGlobalLayoutListener(
                                                    layoutListener
                                                )
                                            }
                                        }
                                    }
                                )
                                customClockContainer = this
                            }
                        },
                        modifier =
                            Modifier.fillMaxSize().graphicsLayer {
                                val transitions = layoutState.currentTransitions
                                val hideForDualShadeSwitch =
                                    AviumShadeHooks.provider != null &&
                                        transitions.isNotEmpty() &&
                                        ((transitions.any {
                                            it.fromContent == Overlays.NotificationsShade ||
                                                it.fromContent == Overlays.QuickSettingsShade
                                        } &&
                                            transitions.any {
                                                it.toContent == Overlays.NotificationsShade ||
                                                    it.toContent == Overlays.QuickSettingsShade
                                            }) ||
                                            (Overlays.QuickSettingsShade in
                                                layoutState.currentOverlays &&
                                                transitions.any {
                                                    it.fromContent == Overlays.NotificationsShade
                                                }) ||
                                            (Overlays.NotificationsShade in
                                                layoutState.currentOverlays &&
                                                transitions.any {
                                                    it.fromContent == Overlays.QuickSettingsShade
                                                }))
                                val rootAlpha =
                                    if (hideForDualShadeSwitch) {
                                        0f
                                    } else {
                                        LockscreenElementKeys.Root.currentAlpha() ?: 1f
                                    }
                                val rootScale = LockscreenElementKeys.Root.currentScale()
                                alpha = min(viewModel.alpha, contentAlphaAnimatable.value) * rootAlpha
                                if (rootScale != null) {
                                    scaleX = rootScale.scaleX
                                    scaleY = rootScale.scaleY
                                }
                            },
                    )
                }
            }
        }
        with(lockscreenElements) {
            LockscreenElement(
                LockscreenElementKeys.Root,
                modifier
                    .sysuiResTag("keyguard_root_view")
                    .graphicsLayer {
                        val transitions = layoutState.currentTransitions
                        val hideForDualShadeSwitch =
                            AviumShadeHooks.provider != null &&
                                transitions.isNotEmpty() &&
                                ((transitions.any {
                                    it.fromContent == Overlays.NotificationsShade ||
                                        it.fromContent == Overlays.QuickSettingsShade
                                } &&
                                    transitions.any {
                                        it.toContent == Overlays.NotificationsShade ||
                                            it.toContent == Overlays.QuickSettingsShade
                                    }) ||
                                    (Overlays.QuickSettingsShade in layoutState.currentOverlays &&
                                        transitions.any {
                                            it.fromContent == Overlays.NotificationsShade
                                        }) ||
                                    (Overlays.NotificationsShade in layoutState.currentOverlays &&
                                        transitions.any {
                                            it.fromContent == Overlays.QuickSettingsShade
                                        }))
                        alpha =
                            if (hideForDualShadeSwitch) {
                                0f
                            } else {
                                min(viewModel.alpha, contentAlphaAnimatable.value)
                            }
                    }
                    .motionTestValues {
                        LockscreenElementKeys.Root.currentAlpha()?.let { alpha ->
                            alpha exportAs LockscreenContentMotionTestKeys.Alpha
                        }
                    }
                    .focusable(),
                LockscreenElementContext(nonAuthUI = Modifier.nonAuthUI(viewModel)),
            )
        }
        LockscreenFrontScrim(lockscreenFrontScrimViewModel)
    }

    @VisibleForTesting
    object LockscreenContentMotionTestKeys {
        val Alpha = MotionTestValueKey<Float>("lockscreenContentAlpha")
    }
}

private class KeyguardTransitionAnimationCallbackImpl(
    private val view: View,
    private val interactionJankMonitor: InteractionJankMonitor,
    private val clockInteractor: KeyguardClockInteractor,
) : KeyguardTransitionAnimationCallback {

    override fun onAnimationStarted(from: KeyguardState, to: KeyguardState) {
        cujOrNull(from, to)?.let { cuj ->
            val builder =
                InteractionJankMonitor.Configuration.Builder.withView(cuj, view)
                    .setTag(clockInteractor.renderedClockId)
            interactionJankMonitor.begin(builder)
        }
    }

    override fun onAnimationEnded(from: KeyguardState, to: KeyguardState) {
        cujOrNull(from, to)?.let { cuj -> interactionJankMonitor.end(cuj) }
    }

    override fun onAnimationCanceled(from: KeyguardState, to: KeyguardState) {
        cujOrNull(from, to)?.let { cuj -> interactionJankMonitor.cancel(cuj) }
    }

    @CujType
    private fun cujOrNull(from: KeyguardState, to: KeyguardState): Int? {
        return when {
            from == KeyguardState.AOD -> Cuj.CUJ_KEYGUARD_TRANSITION_AOD_TO_LOCKSCREEN
            to == KeyguardState.AOD -> Cuj.CUJ_KEYGUARD_TRANSITION_LOCKSCREEN_TO_AOD
            to == KeyguardState.DOZING -> Cuj.CUJ_KEYGUARD_TRANSITION_LOCKSCREEN_TO_DOZING
            else -> null
        }
    }
}

private fun measureUpperCustomClockBottomPx(root: ViewGroup): Int {
    val containerHeight = root.height
    if (containerHeight <= 0) return 0
    val maxLeafHeight = (containerHeight * 0.6f).toInt()
    val maxUpperTop = (containerHeight * 0.55f).toInt()
    val maxUpperBottom = (containerHeight * 0.72f).toInt()
    var maxBottom = 0

    fun walk(view: View, offsetY: Float) {
        if (view.visibility != View.VISIBLE) return
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                walk(child, offsetY + child.top + child.translationY)
            }
            return
        }
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0 || height >= maxLeafHeight) return
        val top = offsetY.toInt()
        val bottom = (offsetY + height).toInt()
        if (top < maxUpperTop && bottom <= maxUpperBottom && bottom > maxBottom) {
            maxBottom = bottom
        }
    }

    for (i in 0 until root.childCount) {
        val child = root.getChildAt(i)
        walk(child, child.top + child.translationY)
    }
    return maxBottom
}
