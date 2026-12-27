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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.app.tracing.coroutines.launchInTraced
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
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach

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

        launchTraced("VDAVDVB#addTouchableBounds") {
            dialogViewModel.addTouchableBounds(drawerContainer)
        }

        combine(viewModel.isExpanded, viewModel.appVolumes) { isExpanded, items ->
                isExpanded && items.isNotEmpty()
            }
            .onEach { shouldShow ->
                if (shouldShow) {
                    drawerContainer.visibility = View.VISIBLE
                }
            }
            .launchInTraced("VDAVDVB#visibility", this)

        drawerContainer.setContent {
            PlatformTheme {
                AppVolumeDrawerContent(
                    viewModel = viewModel,
                    hapticsViewModelFactory = hapticsViewModelFactory,
                    onCollapseFinished = { drawerContainer.visibility = View.GONE },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppVolumeDrawerContent(
    viewModel: VolumeDialogAppVolumeButtonViewModel,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
    onCollapseFinished: () -> Unit,
) {
    val isExpanded by viewModel.isExpanded.collectAsStateWithLifecycle()
    val items by viewModel.appVolumes.collectAsStateWithLifecycle()
    val selectedPackage by viewModel.selectedAppPackage.collectAsStateWithLifecycle()
    val showPercentage by viewModel.showPercentage.collectAsStateWithLifecycle()
    val shouldShow = isExpanded && items.isNotEmpty()
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = shouldShow
    var renderedItems by remember { mutableStateOf(items) }
    if (items.isNotEmpty()) {
        renderedItems = items
    }

    LaunchedEffect(shouldShow, visibleState.isIdle, visibleState.currentState) {
        if (!shouldShow && visibleState.isIdle && !visibleState.currentState) {
            onCollapseFinished()
        }
    }

    AnimatedVisibility(
        visibleState = visibleState,
        enter =
            fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                expandHorizontally(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    expandFrom = Alignment.End,
                ),
        exit =
            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                shrinkHorizontally(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    shrinkTowards = Alignment.End,
                ),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.fillMaxHeight()
                    .widthIn(max = 264.dp)
                    .horizontalScroll(rememberScrollState()),
        ) {
            for (item in renderedItems) {
                key(item.packageName) {
                    AppVolumeSliderColumn(
                        item = item,
                        isSelected = item.packageName == selectedPackage,
                        showPercentage = showPercentage,
                        hapticsViewModelFactory = hapticsViewModelFactory,
                        onSelected = { viewModel.onAppSelected(item.packageName) },
                        onVolumeChanged = { vol -> viewModel.onAppVolumeChanged(item.packageName, vol) },
                        onMuteToggled = { viewModel.onAppMuteToggled(item.packageName) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppVolumeSliderColumn(
    item: VolumeDialogAppVolumeModel,
    isSelected: Boolean,
    showPercentage: Boolean,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
    onSelected: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    onMuteToggled: () -> Unit,
) {
    val displayVolume = if (item.isMuted) 0f else item.volume
    val percent = (displayVolume * 100f).roundToInt().coerceIn(0, 100)
    val interactionSource = remember(item.packageName) { MutableInteractionSource() }

    LaunchedEffect(interactionSource, item.packageName) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press,
                is DragInteraction.Start -> onSelected()
            }
        }
    }

    val activeColor =
        if (isSelected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondary
        }
    val sliderColors =
        SliderDefaults.colors(
            thumbColor = activeColor,
            activeTrackColor = activeColor,
            activeTickColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledActiveTickColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledInactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier =
            Modifier.width(60.dp)
                .fillMaxHeight()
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
            if (showPercentage) {
                Text(
                    text = "$percent%",
                    style =
                        (if (isSelected) {
                            MaterialTheme.typography.labelSmallEmphasized
                        } else {
                            MaterialTheme.typography.labelSmall
                        }).copy(fontFeatureSettings = "tnum"),
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )

                Spacer(modifier = Modifier.height(6.dp))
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
                modifier = Modifier.weight(1f),
            )

            Spacer(modifier = Modifier.height(6.dp))

            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier.size(34.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onMuteToggled),
            ) {
                if (item.icon != null) {
                    Icon(
                        icon = SysUiIcon.Loaded(item.icon, contentDescription = null),
                        tint = Color.Unspecified,
                        modifier =
                            Modifier.size(24.dp).alpha(if (item.isMuted) 0.4f else 1f),
                    )
                }
                if (item.isMuted) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier.align(Alignment.BottomEnd)
                                .size(14.dp)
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
