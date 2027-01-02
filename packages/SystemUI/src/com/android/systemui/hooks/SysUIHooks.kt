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

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Static SPI hook registry for lightweight callbacks from SystemUI-core that cannot easily use
 * constructor injection (e.g. WallpaperService engines, static view helpers, and Compose modifiers).
 *
 * All hooks ship with safe no-op defaults so stock SystemUI compiles and boots standalone without
 * external modules installed.
 */
object SysUIHooks {

    /** Hook for tracking lockscreen wallpaper zoom changes (e.g. depth wallpaper masks). */
    interface WallpaperZoomHook {
        fun isLockscreenZoomTrackingEnabled(context: Context): Boolean = false

        fun onLockWallpaperZoomChanged(zoom: Float) {}
    }

    /** Hook for forwarding lockscreen gesture events to mistouch-prevention logic. */
    interface MistouchHook {
        fun onQuickAffordanceTriggered() {}

        fun onDoubleTapPowerGesture() {}

        fun onEmergencyButtonClick() {}
    }

    /** Listener for reserved horizontal status-bar spans occupied by an island overlay. */
    fun interface IslandReservedSpanListener {
        fun onReservedSpanChanged(leftPx: Int, rightPx: Int)
    }

    /** Listener for edge-push offsets applied to status-bar start/end containers. */
    fun interface IslandEdgePushListener {
        fun onEdgePushChanged(leftClearX: Int, rightClearFromEndPx: Int)
    }

    /** Hook for coordinating status-bar icon clearance and edge-push geometry with an island. */
    interface IslandClearanceHook {
        fun getReservedLeftPx(): Int = 0

        fun getReservedRightPx(): Int = 0

        fun getEdgePushLeftClearX(): Int = 0

        fun getEdgePushRightClearFromEndPx(): Int = 0

        fun updateClockRightPx(rightPx: Int) {}

        fun updateBatteryLeftPx(leftPx: Int) {}

        fun addReservedSpanListener(listener: IslandReservedSpanListener) {}

        fun removeReservedSpanListener(listener: IslandReservedSpanListener) {}

        fun addEdgePushListener(listener: IslandEdgePushListener) {}

        fun removeEdgePushListener(listener: IslandEdgePushListener) {}

        @Composable
        fun applyClearanceFade(modifier: Modifier): Modifier = modifier
    }

    /** Hook bridging edge-swipe-hold gestures into the standalone SmartSidebarManager. */
    interface SmartSidebarHook {
        fun isEnabled(): Boolean = false

        fun canStartGesture(left: Boolean): Boolean = false

        fun openFromGesture(left: Boolean, y: Float) {}

        fun addMasterEnabledListener(listener: Runnable) {}

        fun removeMasterEnabledListener(listener: Runnable) {}
    }

    @JvmField
    @Volatile
    var wallpaperZoom: WallpaperZoomHook = object : WallpaperZoomHook {}

    @JvmField
    @Volatile
    var mistouch: MistouchHook = object : MistouchHook {}

    @JvmField
    @Volatile
    var islandClearance: IslandClearanceHook = object : IslandClearanceHook {}

    @JvmField
    @Volatile
    var smartSidebar: SmartSidebarHook = object : SmartSidebarHook {}
}

/** Applies optional island clearance fade to a status-bar composable element. */
@Composable
fun Modifier.islandClearanceFade(): Modifier =
    SysUIHooks.islandClearance.applyClearanceFade(this)
