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

import android.os.SystemProperties

object DepthProps {
    @Volatile private var cachedScale: Float = 1.0f
    @Volatile private var cachedTx: Float = 0f
    @Volatile private var cachedTy: Float = 0f

    init {
        refresh()
        SystemProperties.addChangeCallback { refresh() }
    }

    private fun refresh() {
        cachedScale = SystemProperties.get("persist.avium.depthwallpaper.scale", "1.0").toFloatOrNull() ?: 1.0f
        cachedTx = SystemProperties.getInt("persist.avium.depthwallpaper.tx", 0).toFloat()
        cachedTy = SystemProperties.getInt("persist.avium.depthwallpaper.ty", 0).toFloat()
    }

    fun maskScale(): Float = cachedScale
    fun maskTx(): Float = cachedTx
    fun maskTy(): Float = cachedTy
}
