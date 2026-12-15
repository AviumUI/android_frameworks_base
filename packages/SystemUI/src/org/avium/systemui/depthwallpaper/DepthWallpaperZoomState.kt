/*
 * Copyright (C) 2025-2026 The AviumUI Project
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

package org.avium.systemui.depthwallpaper

import android.app.WallpaperManager
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Shares the live lockscreen wallpaper zoomOut value reported by [ImageWallpaper] so
 * [OccludingMaskLayout] applies the exact same center-pivot zoom transform as WindowManager.
 */
object DepthWallpaperZoomState {
    @Volatile
    var zoomOut: Float = 0f
        private set

    private val listeners = CopyOnWriteArraySet<(Float) -> Unit>()

    @JvmStatic
    fun isLockscreenEngine(wallpaperFlags: Int): Boolean {
        return (wallpaperFlags and WallpaperManager.FLAG_LOCK) != 0
    }

    @JvmStatic
    fun onLockWallpaperZoomChanged(zoom: Float) {
        val clamped = zoom.coerceIn(0f, 1f)
        if (clamped == zoomOut) return
        zoomOut = clamped
        for (listener in listeners) {
            listener(clamped)
        }
    }

    fun addListener(listener: (Float) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Float) -> Unit) {
        listeners.remove(listener)
    }
}
