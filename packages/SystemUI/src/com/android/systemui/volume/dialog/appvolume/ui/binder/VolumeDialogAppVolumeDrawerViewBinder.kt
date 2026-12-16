/*
 * Copyright (C) 2025 AviumOS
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

package com.android.systemui.volume.dialog.appvolume.ui.binder

import android.view.View
import android.view.animation.PathInterpolator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.app.tracing.coroutines.launchTraced
import com.android.compose.theme.PlatformTheme
import com.android.systemui.common.shared.model.Icon as SysUiIcon
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.haptics.slider.SliderHapticFeedbackFilter
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.res.R
import com.android.systemui.volume.dialog.appvolume.domain.VolumeDialogAppVolumeModel
import com.android.systemui.volume.dialog.appvolume.ui.viewmodel.VolumeDialogAppVolumeButtonViewModel
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.sliders.ui.compose.SliderTrack
import com.android.systemui.volume.dialog.ui.binder.ViewBinder
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import com.android.systemui.volume.haptics.ui.VolumeHapticsConfigsProvider
import com.android.systemui.volume.ui.compose.slider.AccessibilityParams
import com.android.systemui.volume.ui.compose.slider.Haptics
import com.android.systemui.volume.ui.compose.slider.Slider
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

private const val DRAWER_EXPAND_STIFFNESS = 700f
private const val DRAWER_EXPAND_DAMPING = 0.76f
private const val DRAWER_COLLAPSE_STIFFNESS = 850f
private const val DRAWER_COLLAPSE_DAMPING = 0.92f
private const val DRAWER_MIN_VISIBLE_CHANGE = 0.005f

private const val OVERSCROLL_RATIO = 3f
private const val OVERSCROLL_SPRING_STIFFNESS = 800f
private const val OVERSCROLL_SPRING_DAMPING = 0.6f
private const val CARD_STAGGER_DELAY_MS = 26L

/** Binds the inline expandable per-app volume slider drawer beside the main volume bar. */
@VolumeDialogScope
class VolumeDialogAppVolumeDrawerViewBinder
@Inject
constructor(
    private val viewModel: VolumeDialogAppVolumeButtonViewModel,
    private val dialogViewModel: VolumeDialogViewModel,
    private val hapticsViewModelFactory: SliderHapticsViewModel.Factory,
) : ViewBinder {
    override fun CoroutineScope.bind(view: View) {
        val drawerContainer: ComposeView =
            view.findViewById(R.id.volume_dialog_app_volumes_container) ?: return

        drawerContainer.clipChildren = false
        drawerContainer.clipToPadding = false
        drawerContainer.clipToOutline = false

        launchTraced("VDAVDVB#addTouchableBounds") {
            dialogViewModel.addTouchableBounds(drawerContainer)
        }

        val keepRendered = MutableStateFlow(false)
        val animateCardEntrance = MutableStateFlow(false)
        val progressHolder = FloatValueHolder(0f)
        val drawerSpring =
            SpringAnimation(progressHolder)
                .setSpring(
                    SpringForce()
                        .setStiffness(DRAWER_EXPAND_STIFFNESS)
                        .setDampingRatio(DRAWER_EXPAND_DAMPING)
                )
                .setMinimumVisibleChange(DRAWER_MIN_VISIBLE_CHANGE)
                .addUpdateListener { _, value, _ ->
                    drawerContainer.applyDrawerProgress(value)
                }

        launchTraced("VDAVDVB#visibilitySpring") {
            var isFirstEmission = true
            combine(viewModel.isExpanded, viewModel.appVolumes) { isExpanded, items ->
                    isExpanded && items.isNotEmpty()
                }
                .distinctUntilChanged()
                .collectLatest { shouldShow ->
                    val first = isFirstEmission
                    isFirstEmission = false
                    if (first) {
                        drawerSpring.cancel()
                        animateCardEntrance.value = false
                        keepRendered.value = shouldShow
                        drawerContainer.visibility = if (shouldShow) View.VISIBLE else View.GONE
                        val initialProgress = if (shouldShow) 1f else 0f
                        progressHolder.value = initialProgress
                        drawerContainer.applyDrawerProgress(initialProgress)
                        return@collectLatest
                    }

                    if (shouldShow) {
                        animateCardEntrance.value = true
                        keepRendered.value = true
                        drawerContainer.visibility = View.VISIBLE
                        drawerSpring.spring
                            .setStiffness(DRAWER_EXPAND_STIFFNESS)
                            .setDampingRatio(DRAWER_EXPAND_DAMPING)
                        drawerSpring.animateToAndAwait(1f)
                    } else {
                        drawerSpring.spring
                            .setStiffness(DRAWER_COLLAPSE_STIFFNESS)
                            .setDampingRatio(DRAWER_COLLAPSE_DAMPING)
                        drawerSpring.animateToAndAwait(0f)
                        drawerContainer.visibility = View.GONE
                        keepRendered.value = false
                        animateCardEntrance.value = false
                    }
                }
        }

        drawerContainer.setContent {
            PlatformTheme {
                AppVolumeDrawerContent(
                    viewModel = viewModel,
                    keepRendered = keepRendered,
                    animateCardEntrance = animateCardEntrance,
                    hapticsViewModelFactory = hapticsViewModelFactory,
                )
            }
        }
    }
}

private fun View.applyDrawerProgress(progress: Float) {
    val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
    val fallbackSlidePx = resources.displayMetrics.density * 48f
    val slideDistance = if (width > 0) width * 0.32f else fallbackSlidePx
    val startTranslationX = if (isRtl) -slideDistance else slideDistance

    pivotX = if (isRtl) 0f else width.toFloat()
    pivotY = height * 0.5f
    translationX = lerp(startTranslationX, 0f, progress)
    scaleX = lerp(0.88f, 1f, progress)
    scaleY = lerp(0.94f, 1f, progress)
    alpha = (progress * 1.4f).coerceIn(0f, 1f)
}

private suspend fun SpringAnimation.animateToAndAwait(finalPosition: Float) {
    suspendCancellableCoroutine { continuation ->
        val endListener =
            object : DynamicAnimation.OnAnimationEndListener {
                override fun onAnimationEnd(
                    animation: DynamicAnimation<*>?,
                    canceled: Boolean,
                    value: Float,
                    velocity: Float,
                ) {
                    removeEndListener(this)
                    if (continuation.isActive) {
                        continuation.resume(Unit)
                    }
                }
            }
        addEndListener(endListener)
        animateToFinalPosition(finalPosition)
        continuation.invokeOnCancellation {
            removeEndListener(endListener)
            cancel()
        }
    }
}

@Composable
private fun AppVolumeDrawerContent(
    viewModel: VolumeDialogAppVolumeButtonViewModel,
    keepRendered: StateFlow<Boolean>,
    animateCardEntrance: StateFlow<Boolean>,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
) {
    val shouldRender by keepRendered.collectAsStateWithLifecycle()
    val shouldAnimateEntrance by animateCardEntrance.collectAsStateWithLifecycle()
    val liveItems by viewModel.appVolumes.collectAsStateWithLifecycle()
    val selectedPackage by viewModel.selectedAppPackage.collectAsStateWithLifecycle()
    val showPercentage by viewModel.showPercentage.collectAsStateWithLifecycle()

    var cachedItems by remember { mutableStateOf(liveItems) }
    if (liveItems.isNotEmpty()) {
        cachedItems = liveItems
    }

    if (!shouldRender || cachedItems.isEmpty()) {
        return
    }

    val items = cachedItems
    val isScrollable = items.size > 4
    val rowModifier =
        if (isScrollable) {
            Modifier.fillMaxHeight()
                .widthIn(max = 264.dp)
                .horizontalScroll(rememberScrollState())
        } else {
            Modifier.fillMaxHeight()
        }

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier,
    ) {
        items.forEachIndexed { index, item ->
            key(item.packageName) {
                AppVolumeSliderColumn(
                    item = item,
                    index = index,
                    totalCount = items.size,
                    isSelected = item.packageName == selectedPackage,
                    showPercentage = showPercentage,
                    animateEntrance = shouldAnimateEntrance,
                    isScrollableContainer = isScrollable,
                    hapticsViewModelFactory = hapticsViewModelFactory,
                    onSelected = { viewModel.onAppSelected(item.packageName) },
                    onVolumeChanged = { vol -> viewModel.onAppVolumeChanged(item.packageName, vol) },
                    onMuteToggled = { viewModel.onAppMuteToggled(item.packageName) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppVolumeSliderColumn(
    item: VolumeDialogAppVolumeModel,
    index: Int,
    totalCount: Int,
    isSelected: Boolean,
    showPercentage: Boolean,
    animateEntrance: Boolean,
    isScrollableContainer: Boolean,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
    onSelected: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    onMuteToggled: () -> Unit,
) {
    val displayVolume = if (item.isMuted) 0f else item.volume
    val latestDisplayVolume = rememberUpdatedState(displayVolume)
    val percent = (displayVolume * 100f).roundToInt().coerceIn(0, 100)
    val interactionSource = remember(item.packageName) { MutableInteractionSource() }
    val cardScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    // Staggered spring fan-out starting from the card closest to the main volume bar.
    val enterProgress = remember(item.packageName) { Animatable(if (animateEntrance) 0f else 1f) }
    LaunchedEffect(item.packageName) {
        if (enterProgress.value < 1f) {
            val distanceFromMainBar = if (isRtl) index else (totalCount - 1 - index)
            if (distanceFromMainBar > 0) {
                delay(distanceFromMainBar * CARD_STAGGER_DELAY_MS)
            }
            enterProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.72f, stiffness = 620f),
            )
        }
    }

    // Track active drag & press interactions for expressive morphing and volume key binding.
    var isDragging by remember(item.packageName) { mutableStateOf(false) }
    LaunchedEffect(interactionSource, item.packageName) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> onSelected()
                is DragInteraction.Start -> {
                    isDragging = true
                    onSelected()
                }
                is DragInteraction.Stop,
                is DragInteraction.Cancel -> {
                    isDragging = false
                }
            }
        }
    }

    // AOSP-matched vertical overscroll rubber-band bounce when dragging past 0% or 100%.
    val overscrollOffsetPx = remember(item.packageName) { Animatable(0f) }
    val maxOverscrollDeviationPx =
        with(density) {
            (if (isScrollableContainer) 26.dp else 48.dp).toPx()
        }
    val offsetInterpolator = remember { PathInterpolator(0.15f, 0.00f, 0.20f, 1.00f) }
    val overscrollSpring = remember {
        spring<Float>(
            dampingRatio = OVERSCROLL_SPRING_DAMPING,
            stiffness = OVERSCROLL_SPRING_STIFFNESS,
        )
    }

    // Tactile icon spring dip on mute/unmute toggle.
    val iconScale = remember(item.packageName) { Animatable(1f) }
    var previousMuted by remember(item.packageName) { mutableStateOf(item.isMuted) }
    LaunchedEffect(item.isMuted) {
        if (previousMuted != item.isMuted) {
            previousMuted = item.isMuted
            iconScale.snapTo(0.82f)
            iconScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = 750f,
                ),
            )
        }
    }

    val activeColor by
        animateColorAsState(
            targetValue =
                if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.secondary
                },
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 800f),
            label = "appVolumeActiveColor",
        )
    val containerColor by
        animateColorAsState(
            targetValue =
                if (isSelected) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.surface
                },
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 800f),
            label = "appVolumeContainerColor",
        )
    val borderWidth by
        animateDpAsState(
            targetValue = if (isSelected) 2.dp else 0.dp,
            animationSpec = spring(dampingRatio = 0.75f, stiffness = 750f),
            label = "appVolumeBorderWidth",
        )
    val borderColor by
        animateColorAsState(
            targetValue =
                if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0f)
                },
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 800f),
            label = "appVolumeBorderColor",
        )
    val cardCornerRadius by
        animateDpAsState(
            targetValue =
                when {
                    isDragging -> 16.dp
                    isSelected -> 24.dp
                    else -> 20.dp
                },
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 700f),
            label = "appVolumeCornerRadius",
        )
    val dragScale by
        animateFloatAsState(
            targetValue = if (isDragging) 1.03f else 1f,
            animationSpec = spring(dampingRatio = 0.65f, stiffness = 700f),
            label = "appVolumeDragScale",
        )
    val iconAlpha by
        animateFloatAsState(
            targetValue = if (item.isMuted) 0.38f else 1f,
            animationSpec = spring(dampingRatio = 0.9f, stiffness = 800f),
            label = "appVolumeIconAlpha",
        )
    val percentColor by
        animateColorAsState(
            targetValue =
                if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 800f),
            label = "appVolumePercentColor",
        )

    val sliderColors =
        SliderDefaults.colors(
            thumbColor = activeColor,
            activeTrackColor = activeColor,
            activeTickColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledActiveTickColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledInactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )

    val cardSlideOffsetPx = with(density) { (if (isRtl) -20.dp else 20.dp).toPx() }

    Surface(
        shape = RoundedCornerShape(cardCornerRadius),
        color = containerColor,
        border = if (borderWidth > 0.dp) BorderStroke(borderWidth, borderColor) else null,
        modifier =
            Modifier.width(60.dp)
                .fillMaxHeight()
                .graphicsLayer {
                    val ep = enterProgress.value
                    val combinedScale = lerp(0.92f, 1f, ep) * dragScale
                    scaleX = combinedScale
                    scaleY = combinedScale
                    translationX = lerp(cardSlideOffsetPx, 0f, ep)
                    translationY = overscrollOffsetPx.value
                    alpha = ep.coerceIn(0f, 1f)
                }
                .clickable(
                    interactionSource = remember(item.packageName) { MutableInteractionSource() },
                    indication = null,
                    onClick = onSelected,
                ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxHeight().padding(horizontal = 4.dp, vertical = 10.dp),
        ) {
            AnimatedVisibility(
                visible = showPercentage,
                enter =
                    expandVertically(
                        animationSpec = spring(dampingRatio = 0.8f, stiffness = 700f)
                    ) + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "$percent%",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = percentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            Slider(
                value = displayVolume,
                valueRange = 0f..1f,
                onValueChanged = onVolumeChanged,
                onValueChangeFinished = null,
                isEnabled = true,
                isReverseDirection = true,
                isVertical = true,
                colors = sliderColors,
                interactionSource = interactionSource,
                animationSpec =
                    spring(
                        dampingRatio = 0.9f,
                        stiffness = 700f,
                    ),
                haptics =
                    Haptics.Enabled(
                        hapticsViewModelFactory = hapticsViewModelFactory,
                        hapticConfigs =
                            VolumeHapticsConfigsProvider.continuousConfigs(
                                SliderHapticFeedbackFilter()
                            ),
                        orientation = Orientation.Vertical,
                    ),
                stepDistance = 0f,
                track = { sliderState ->
                    SliderTrack(
                        sliderState = sliderState,
                        colors = sliderColors,
                        isEnabled = true,
                        isVertical = true,
                    )
                },
                thumb = { sliderState, interactions ->
                    SliderDefaults.Thumb(
                        sliderState = sliderState,
                        interactionSource = interactions,
                        enabled = true,
                        colors = sliderColors,
                        thumbSize = DpSize(52.dp, 4.dp),
                    )
                },
                accessibilityParams = AccessibilityParams(contentDescription = item.label),
                modifier =
                    Modifier.weight(1f).pointerInput(item.packageName, maxOverscrollDeviationPx) {
                        coroutineScope {
                            val currentContext = currentCoroutineContext()
                            var overscrollStartY: Float? = null
                            var activeDirection = 0f
                            var overscrollAnimJob: Job? = null

                            fun launchOverscrollAnim(block: suspend CoroutineScope.() -> Unit) {
                                overscrollAnimJob?.cancel()
                                overscrollAnimJob = cardScope.launch(block = block)
                            }

                            fun resetOverscroll(animate: Boolean) {
                                overscrollStartY = null
                                activeDirection = 0f
                                if (overscrollOffsetPx.value != 0f) {
                                    launchOverscrollAnim {
                                        if (animate) {
                                            overscrollOffsetPx.animateTo(0f, overscrollSpring)
                                        } else {
                                            overscrollOffsetPx.snapTo(0f)
                                        }
                                    }
                                }
                            }

                            try {
                                awaitPointerEventScope {
                                    while (currentContext.isActive) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.type == PointerEventType.Release ||
                                            event.type == PointerEventType.Exit ||
                                            event.changes.none { it.pressed }
                                        ) {
                                            resetOverscroll(animate = true)
                                            continue
                                        }
                                        val pointerY = event.changes.firstOrNull()?.position?.y
                                        when (event.type) {
                                            PointerEventType.Press,
                                            PointerEventType.Move -> {
                                                if (pointerY == null) continue
                                                val vol = latestDisplayVolume.value
                                                val direction =
                                                    when {
                                                        vol <= 0.001f -> 1f
                                                        vol >= 0.999f -> -1f
                                                        else -> 0f
                                                    }
                                                if (direction == 0f) {
                                                    if (overscrollStartY != null) {
                                                        resetOverscroll(animate = true)
                                                    }
                                                } else if (
                                                    overscrollStartY == null ||
                                                        activeDirection != direction
                                                ) {
                                                    overscrollStartY = pointerY
                                                    activeDirection = direction
                                                } else {
                                                    val rawOffset =
                                                        (pointerY - overscrollStartY!!) /
                                                            OVERSCROLL_RATIO
                                                    val sameSign =
                                                        (direction < 0f && rawOffset < 0f) ||
                                                            (direction > 0f && rawOffset > 0f)
                                                    val target =
                                                        if (sameSign) {
                                                            val fraction =
                                                                (abs(rawOffset) /
                                                                        maxOverscrollDeviationPx)
                                                                    .coerceIn(0f, 1f)
                                                            sign(rawOffset) *
                                                                maxOverscrollDeviationPx *
                                                                offsetInterpolator.getInterpolation(
                                                                    fraction
                                                                )
                                                        } else {
                                                            0f
                                                        }
                                                    launchOverscrollAnim {
                                                        overscrollOffsetPx.snapTo(target)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                resetOverscroll(animate = false)
                                throw e
                            }
                        }
                    },
            )

            Spacer(modifier = Modifier.height(6.dp))

            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier.size(34.dp)
                        .graphicsLayer {
                            scaleX = iconScale.value
                            scaleY = iconScale.value
                        }
                        .clip(CircleShape)
                        .clickable(onClick = onMuteToggled),
            ) {
                if (item.icon != null) {
                    Icon(
                        icon = SysUiIcon.Loaded(item.icon, contentDescription = null),
                        tint = Color.Unspecified,
                        modifier = Modifier.size(24.dp).alpha(iconAlpha),
                    )
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = item.isMuted,
                    enter =
                        scaleIn(
                            animationSpec =
                                spring(
                                    dampingRatio = 0.55f,
                                    stiffness = 750f,
                                )
                        ) + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier.size(14.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Icon(
                            icon =
                                SysUiIcon.Resource(
                                    R.drawable.ic_volume_media_mute,
                                    contentDescription = null,
                                ),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(10.dp),
                        )
                    }
                }
            }
        }
    }
}
