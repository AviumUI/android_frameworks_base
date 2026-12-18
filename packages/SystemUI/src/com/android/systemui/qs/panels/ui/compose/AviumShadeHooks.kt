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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.android.compose.animation.scene.ContentScope
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.haptics.msdl.qs.TileHapticsViewModel
import com.android.systemui.media.remedia.ui.viewmodel.MediaViewModel
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EditAction
import com.android.systemui.qs.panels.ui.compose.selection.MutableSelectionState
import com.android.systemui.qs.panels.ui.viewmodel.DetailsViewModel
import com.android.systemui.qs.panels.ui.viewmodel.IconTilesViewModel
import com.android.systemui.qs.panels.ui.viewmodel.TextFeedbackContentViewModel
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.AudioStreamSliderViewModel

/**
 * Minimal SPI hook between SystemUI-core and the standalone `AviumShade` module
 * (Control Center + Notification Shade). Keeps heavy custom UI/motion/edit code
 * completely outside `SystemUI-core` for fast incremental builds and clean AOSP upgrades.
 */
interface AviumShadeProvider {
    @Composable
    fun ContentScope.RenderModularMediaTile(
        colSpan: Int,
        rowSpan: Int,
        mediaViewModelFactory: MediaViewModel.Factory,
        onDismissed: () -> Unit,
        onOpenMusicApp: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun ContentScope.RenderModularBrightnessTile(
        colSpan: Int,
        rowSpan: Int,
        viewModel: BrightnessSliderViewModel,
        isIdle: () -> Boolean,
        modifier: Modifier,
    )

    @Composable
    fun ContentScope.RenderModularVolumeTile(
        colSpan: Int,
        rowSpan: Int,
        viewModel: AudioStreamSliderViewModel?,
        isIdle: () -> Boolean,
        onOpenDetails: () -> Unit,
        modifier: Modifier,
    )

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
}
