/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.content.Context
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Region
import android.view.MotionEvent

/** Optional hook for edge-swipe + hold side-panel gestures inside EdgeBackGestureHandler. */
interface EdgeBackGestureHook {
    interface Host {
        val context: Context
        val displayId: Int
        val isUsingThreeButtonNav: Boolean
        val isGesturalNavEnabled: Boolean
        val isLeftEdge: Boolean
        val displayWidth: Int
        val displayHeight: Int
        val edgeWidthLeft: Int
        val edgeWidthRight: Int
        val insetsLeft: Int
        val insetsRight: Int
        val downPoint: PointF
        val endPoint: PointF
        val excludeRegion: Region
        val pipExcludedBounds: Rect

        fun isWithinTouchRegion(x: Int, y: Int): Boolean
        fun setSidebarHoldReady(ready: Boolean)
        fun showSidebarOrbAt(isLeft: Boolean, y: Float)
        fun pilferPointers()
        fun cancelBackGesture()
        fun refreshEnabledState()
    }

    interface Session {
        fun onAttach() {}
        fun onDetach() {}
        fun onEnabledChanged(enabled: Boolean) {}
        fun onUserChanged() {}
        fun shouldEnableExtraEdgeMonitoring(): Boolean = false
        fun isThreeButtonVisualOnly(): Boolean = false
        fun onActionDown(ev: MotionEvent, allowBackGesture: Boolean): Boolean = false
        fun onMotionEvent(ev: MotionEvent, action: Int): Int = ACTION_PASS
        fun shouldSuppressLongPressTimeout(): Boolean = false
        fun onBackCancelled() {}
        fun onLongSwipeTriggered() {}
    }

    fun createSession(host: Host): Session

    companion object {
        const val ACTION_PASS = 0
        const val ACTION_CONSUME = 1
        const val ACTION_CANCEL_BACK = 2
    }
}
