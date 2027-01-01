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

package com.android.systemui.hooks

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.android.compose.animation.scene.ContentScope
import kotlinx.coroutines.flow.StateFlow

/**
 * Optional Dagger SPI for rendering custom Compose lockscreen clock overlays, spacers, and
 * lockscreen notification stack slots without coupling SystemUI-core to custom lockscreen UI.
 */
interface LockscreenContentHook {
    val isCustomLockscreenEnabled: StateFlow<Boolean>
    val customClockBottomPx: StateFlow<Int>

    @Composable
    fun ContentScope.RenderCustomLockscreenOverlay(
        contentAlphaProvider: () -> Float,
        modifier: Modifier,
    )

    @Composable
    fun RenderCustomClockSpacer(modifier: Modifier)

    @Composable
    fun ContentScope.RenderNotificationStackSlot(
        modifier: Modifier,
        notificationStackSlot: @Composable ContentScope.(Modifier) -> Unit,
    )
}
