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

package org.avium.systemui.island.ui.window

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bidirectional live status-bar geometry & smooth icon-avoidance bridge:
 * 1. Receives exact live pixel bounds of the Left Clock (`clockRightPx`) and Right Battery
 *    (`batteryLeftPx`) from `StatusBarRoot` / `PhoneStatusBarView` — zero hardcoded ratios.
 * 2. Publishes the Dynamic Island's live occupied horizontal span `[leftPx, rightPx]` so any
 *    individual status-bar icon whose bounds intersect `[leftPx, rightPx]` smoothly fades out
 *    (`170ms`) and fades back in (`250ms` after a `45ms` retraction clearance lead) in place.
 */
object AviumIslandStatusBarClearance {

    data class TerminalBounds(
        val clockRightPx: Int = 0,
        val batteryLeftPx: Int = 0,
    )

    data class ReservedSpan(
        val leftPx: Int = 0,
        val rightPx: Int = 0,
    )

    data class EdgePushBounds(
        val leftClearX: Int = 0,
        val rightClearFromEndPx: Int = 0,
    )

    fun interface Listener {
        fun onReservedSpanChanged(leftPx: Int, rightPx: Int)
    }

    fun interface EdgePushListener {
        fun onEdgePushChanged(leftClearX: Int, rightClearFromEndPx: Int)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val edgePushListeners = CopyOnWriteArraySet<EdgePushListener>()

    private val _terminalBounds = MutableStateFlow(TerminalBounds())
    val terminalBounds: StateFlow<TerminalBounds> = _terminalBounds.asStateFlow()

    private val _reservedSpan = MutableStateFlow(ReservedSpan())
    val reservedSpan: StateFlow<ReservedSpan> = _reservedSpan.asStateFlow()

    private val _edgePushBounds = MutableStateFlow(EdgePushBounds())
    val edgePushBounds: StateFlow<EdgePushBounds> = _edgePushBounds.asStateFlow()

    @JvmStatic
    fun getReservedLeftPx(): Int = _reservedSpan.value.leftPx

    @JvmStatic
    fun getReservedRightPx(): Int = _reservedSpan.value.rightPx

    @JvmStatic
    fun updateClockRightPx(rightPx: Int) {
        if (rightPx <= 0) return
        val cur = _terminalBounds.value
        if (cur.clockRightPx != rightPx) {
            _terminalBounds.value = cur.copy(clockRightPx = rightPx)
        }
    }

    @JvmStatic
    fun updateBatteryLeftPx(leftPx: Int) {
        if (leftPx <= 0) return
        val cur = _terminalBounds.value
        if (cur.batteryLeftPx != leftPx) {
            _terminalBounds.value = cur.copy(batteryLeftPx = leftPx)
        }
    }

    @JvmStatic
    fun updateReservedSpan(leftPx: Int, rightPx: Int) {
        val cleanLeft = if (rightPx > leftPx) leftPx.coerceAtLeast(0) else 0
        val cleanRight = if (rightPx > leftPx) rightPx.coerceAtLeast(0) else 0
        val cur = _reservedSpan.value
        if (cleanLeft == cur.leftPx && cleanRight == cur.rightPx) return
        _reservedSpan.value = ReservedSpan(cleanLeft, cleanRight)
        for (listener in listeners) {
            listener.onReservedSpanChanged(cleanLeft, cleanRight)
        }
    }

    @JvmStatic
    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    @JvmStatic
    fun getEdgePushLeftClearX(): Int = _edgePushBounds.value.leftClearX

    @JvmStatic
    fun getEdgePushRightClearFromEndPx(): Int = _edgePushBounds.value.rightClearFromEndPx

    @JvmStatic
    fun updateEdgePushBounds(leftClearX: Int, rightClearFromEndPx: Int) {
        val cleanLeft = leftClearX.coerceAtLeast(0)
        val cleanRight = rightClearFromEndPx.coerceAtLeast(0)
        val cur = _edgePushBounds.value
        if (cleanLeft == cur.leftClearX && cleanRight == cur.rightClearFromEndPx) return
        _edgePushBounds.value = EdgePushBounds(cleanLeft, cleanRight)
        for (listener in edgePushListeners) {
            listener.onEdgePushChanged(cleanLeft, cleanRight)
        }
    }

    @JvmStatic
    fun addEdgePushListener(listener: EdgePushListener) {
        edgePushListeners.add(listener)
    }

    @JvmStatic
    fun removeEdgePushListener(listener: EdgePushListener) {
        edgePushListeners.remove(listener)
    }
}

@Composable
fun Modifier.aviumIslandClearanceFade(): Modifier {
    val span by AviumIslandStatusBarClearance.reservedSpan.collectAsState()
    var iconLeftPx by remember { mutableIntStateOf(0) }
    var iconRightPx by remember { mutableIntStateOf(0) }

    val isOccluded =
        span.rightPx > span.leftPx &&
            iconRightPx > iconLeftPx &&
            iconRightPx > span.leftPx &&
            iconLeftPx < span.rightPx

    val animatedAlpha by
        animateFloatAsState(
            targetValue = if (isOccluded) 0f else 1f,
            animationSpec =
                if (isOccluded) {
                    tween(durationMillis = 170, easing = FastOutSlowInEasing)
                } else {
                    tween(durationMillis = 250, delayMillis = 45, easing = FastOutSlowInEasing)
                },
            label = "islandClearanceIconAlpha",
        )

    return this
        .onGloballyPositioned { coordinates ->
            if (coordinates.isAttached) {
                val bounds = coordinates.boundsInWindow()
                val l = bounds.left.toInt()
                val r = bounds.right.toInt()
                if (iconLeftPx != l) iconLeftPx = l
                if (iconRightPx != r) iconRightPx = r
            }
        }
        .graphicsLayer {
            alpha = animatedAlpha
        }
}
