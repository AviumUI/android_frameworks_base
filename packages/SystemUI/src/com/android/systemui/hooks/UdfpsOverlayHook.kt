/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.WindowManager
import com.android.systemui.biometrics.shared.model.UdfpsOverlayParams

/** Optional hook for vendor-specific UDFPS HBM/dimming overlays (e.g. MTK GHBM dimming). */
interface UdfpsOverlayHook {
    interface Session {
        fun shouldExcludeFromScreenMagnification(): Boolean = true

        fun onShow(
            windowManager: WindowManager,
            overlayView: View?,
            sensorBounds: Rect,
            overlayParams: UdfpsOverlayParams,
            shouldRotate: Boolean = true,
        ) {}

        fun onUpdateOverlayParams(
            windowManager: WindowManager,
            sensorBounds: Rect,
            overlayParams: UdfpsOverlayParams,
            shouldRotate: Boolean = true,
        ) {}

        fun onHide(windowManager: WindowManager) {}
        fun onFingerDown(windowManager: WindowManager) {}
        fun onFingerUp(windowManager: WindowManager) {}
    }

    fun createSession(context: Context, requestReason: Int): Session? = null
}
