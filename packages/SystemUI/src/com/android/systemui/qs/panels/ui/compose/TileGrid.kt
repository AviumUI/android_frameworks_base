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

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import com.android.compose.animation.scene.ContentScope
import com.android.systemui.qs.panels.ui.viewmodel.TileGridViewModel

/**
 * Provides the live raw over-pull distance in pixels (>= 0f) captured seamlessly by
 * QuickSettingsShade's vertical overscroll delegate once finger drag passes 100%.
 */
val LocalQsOverPullPx = compositionLocalOf<(() -> Float)?> { null }

/**
 * Provides the live unified target for every row in the full-bleed QuickSettingsShade.
 */
val LocalQsWaterfallProgress = compositionLocalOf<(() -> Float)?> { null }

/**
 * Adaptive height-driven pagination configuration shared between the full-bleed QuickSettings
 * tile grid and Edit Mode so both paginate at the device's exact vertical capacity.
 */
data class QsPaginationConfig(
    val maxRowsPerPage: Int,
    val editMaxRowsPerPage: Int,
    val isQsClosedIdle: () -> Boolean,
)

val LocalQsPaginationConfig = compositionLocalOf<QsPaginationConfig?> { null }

/** Base waterfall row index for the first tile row (shifts down when Media is rendered above). */
val LocalQsTileBaseRowIndex = compositionLocalOf { 2 }

/** Delegates per-row spring waterfall physics to the standalone `AviumShade` module. */
@Composable
fun Modifier.qsWaterfallRow(
    rowIndex: Int,
    progressProvider: (() -> Float)?,
    minScale: Float = 0.80f,
): Modifier {
    if (progressProvider == null) return this
    return AviumShadeHooks.provider?.run {
        applyWaterfallRow(rowIndex, progressProvider, minScale)
    } ?: this
}

/**
 * Displays a grid of tiles with an optional reveal animation.
 *
 * @param viewModel The [TileGridViewModel] that provides the grid layout and tiles.
 * @param modifier The [Modifier] to be applied to the grid.
 * @param listening A lambda that returns whether the grid is currently listening for updates.
 * @param enableRevealEffect Whether to enable the reveal animation for tiles in the grid.
 */
@Composable
fun ContentScope.TileGrid(
    viewModel: TileGridViewModel,
    modifier: Modifier = Modifier,
    listening: () -> Boolean = { true },
    enableRevealEffect: Boolean = false,
) {
    val gridLayout = viewModel.gridLayout
    val tiles = viewModel.tileViewModels

    with(gridLayout) {
        TileGrid(
            tiles = tiles,
            modifier = modifier,
            listening = listening,
            enableRevealEffect = enableRevealEffect,
        )
    }
}

class QsModularWidgetRenderers(
    val renderWidget: @Composable (id: String, colSpan: Int, rowSpan: Int, modifier: Modifier) -> Unit,
)

val LocalQsModularWidgetRenderers = compositionLocalOf<QsModularWidgetRenderers?> { null }
