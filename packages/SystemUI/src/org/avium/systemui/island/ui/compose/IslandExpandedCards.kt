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

package org.avium.systemui.island.ui.compose

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.internal.logging.InstanceId
import com.android.systemui.media.remedia.shared.flag.MediaControlsInComposeFlag
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.media.remedia.ui.compose.MediaUiBehavior
import com.android.systemui.media.remedia.ui.viewmodel.MediaCarouselVisibility
import com.android.systemui.media.remedia.ui.viewmodel.MediaViewModel
import kotlin.math.abs
import org.avium.systemui.island.domain.AviumIslandInteractor
import org.avium.systemui.island.domain.flushTextViewPreDraw
import org.avium.systemui.island.model.IslandChipMode
import org.avium.systemui.island.model.IslandItem

/**
 * Directly mounts SystemUI's native Android 17 Media Player ([Media] in Compose remedia mode, or
 * [MediaHost] in legacy View mode) inside the expanded island container with screen-concentric
 * rounded corners.
 */
@Composable
fun ExpandedNativeMediaContent(
    item: IslandItem,
    interactor: AviumIslandInteractor,
    outerCornerRadiusDp: Dp,
    extraStartPadPx: Int = 0,
    extraEndPadPx: Int = 0,
) {
    val cornerShape = RoundedCornerShape(outerCornerRadiusDp)
    val density = LocalDensity.current
    val startPadDp = with(density) { extraStartPadPx.toDp() }
    val endPadDp = with(density) { extraEndPadPx.toDp() }

    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height(Media.DEFAULT_HEIGHT)
                .padding(start = startPadDp, end = endPadDp)
    ) {
        if (MediaControlsInComposeFlag.isEnabled) {
            key(item.mediaInstanceId) {
                val scopedFactory =
                    remember(interactor.mediaViewModelFactory, item.mediaInstanceId) {
                        object : MediaViewModel.Factory {
                            override fun create(
                                context: Context,
                                carouselVisibility: MediaCarouselVisibility,
                                showOnlySession: InstanceId?,
                            ): MediaViewModel =
                                interactor.mediaViewModelFactory.create(
                                    context,
                                    carouselVisibility,
                                    showOnlySession ?: item.mediaInstanceId,
                                )
                        }
                    }
                Media(
                    viewModelFactory = scopedFactory,
                    presentationStyle = MediaPresentationStyle.Default,
                    behavior =
                        MediaUiBehavior(
                            carouselVisibility = MediaCarouselVisibility.WhenNotEmpty,
                            isCarouselDismissible = false,
                            isCarouselScrollingEnabled = false,
                        ),
                    onDismissed = {},
                    modifier =
                        Modifier.fillMaxWidth().height(Media.DEFAULT_HEIGHT).clip(cornerShape),
                    location = Media.Location.STATUS_BAR_POPUP,
                    expansion = { 1f },
                    canShowMediaSettings = { false },
                    cornerShape = cornerShape,
                )
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(Media.DEFAULT_HEIGHT).clip(cornerShape),
                factory = { _ ->
                    val hostView = interactor.popupMediaHost.hostView
                    (hostView.parent as? ViewGroup)?.removeView(hostView)
                    hostView.apply {
                        layoutParams =
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT,
                            )
                    }
                },
                onReset = {},
            )
        }
    }
}

/**
 * Directly mounts Android 17's authentic expanded notification [android.widget.RemoteViews]
 * (`createBigContentView() ?: createContentView()`), rendering the exact same UI, icons,
 * segmented [com.android.internal.widget.NotificationProgressBar], [android.app.Notification.MetricStyle],
 * [android.app.Notification.CallStyle], and Material You action pills shown in the notification
 * shade and heads-up popup.
 */
@Composable
fun ExpandedNativeNotificationContent(
    item: IslandItem,
    interactor: AviumIslandInteractor,
    nativeEntry: AviumIslandInteractor.NativeNotifViewEntry?,
    extraTopPadPx: Int,
    extraStartPadPx: Int = 0,
    extraEndPadPx: Int = 0,
    isInteractive: Boolean,
    onFallbackClick: () -> Unit,
) {
    if (nativeEntry == null) {
        ExpandedSystemFallbackContent(
            item = item,
            extraTopPadPx = extraTopPadPx,
            onBodyClick = onFallbackClick,
        )
        return
    }

    key(item.key) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                NativeNotificationHostFrameLayout(
                    context = ctx,
                    maxChildHeightPx = interactor.resolveMaxPromotedNotifHeightPx(ctx),
                ).apply {
                    clipChildren = false
                    clipToPadding = false
                    setPadding(extraStartPadPx, extraTopPadPx, extraEndPadPx, 0)
                    allowChildTouches = isInteractive
                    attachNotificationChild(nativeEntry.view)
                }
            },
            update = { host ->
                host.maxChildHeightPx = interactor.resolveMaxPromotedNotifHeightPx(host.context)
                host.allowChildTouches = isInteractive
                if (host.paddingLeft != extraStartPadPx ||
                    host.paddingTop != extraTopPadPx ||
                    host.paddingRight != extraEndPadPx
                ) {
                    host.setPadding(extraStartPadPx, extraTopPadPx, extraEndPadPx, 0)
                }
                host.attachNotificationChild(nativeEntry.view)
            },
        )
    }
}

/**
 * Mirrors SystemUI's [com.android.systemui.statusbar.notification.row.NotificationContentView]
 * measurement contract (`MeasureSpec.AT_MOST(notificationMaxHeight)`) while intercepting upward
 * collapse swipes cleanly so dragging upward over an action button never triggers an unintended
 * button click.
 */
private class NativeNotificationHostFrameLayout(
    context: Context,
    var maxChildHeightPx: Int,
) : FrameLayout(context) {

    var allowChildTouches: Boolean = true
    private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f

    fun attachNotificationChild(targetView: android.view.View) {
        if (childCount == 1 && getChildAt(0) === targetView) {
            return
        }
        removeAllViews()
        (targetView.parent as? ViewGroup)?.removeView(targetView)
        addView(
            targetView,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean {
        if (!allowChildTouches) return true
        when (ev?.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (dy < -touchSlopPx && abs(dy) > abs(dx) * 1.2f) {
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val ownW = MeasureSpec.getSize(widthMeasureSpec)
        val ownHMode = MeasureSpec.getMode(heightMeasureSpec)
        val ownH = MeasureSpec.getSize(heightMeasureSpec)

        var naturalTotalH = paddingTop + paddingBottom
        if (childCount > 0) {
            val child = getChildAt(0)
            val childW = (ownW - paddingLeft - paddingRight).coerceAtLeast(1)
            val childWSpec = MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY)
            val childHSpec =
                MeasureSpec.makeMeasureSpec(maxChildHeightPx.coerceAtLeast(1), MeasureSpec.AT_MOST)
            child.measure(childWSpec, childHSpec)
            naturalTotalH = child.measuredHeight + paddingTop + paddingBottom
        }

        val finalH =
            when (ownHMode) {
                MeasureSpec.EXACTLY -> ownH
                MeasureSpec.AT_MOST -> naturalTotalH.coerceAtMost(ownH)
                else -> naturalTotalH
            }
        setMeasuredDimension(ownW, finalH)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (childCount > 0) {
            flushTextViewPreDraw(getChildAt(0))
        }
    }
}

/**
 * Minimal fallback used only for synthetic system chips without a [android.service.notification.StatusBarNotification]
 * (e.g. the 3-second pre-record countdown before `RecordingService` posts its notification).
 */
@Composable
private fun ExpandedSystemFallbackContent(
    item: IslandItem,
    extraTopPadPx: Int,
    onBodyClick: () -> Unit,
) {
    val accent = Color(item.accentColorArgb)
    Column(
        modifier =
            Modifier.fillMaxSize()
                .clickable(onClick = onBodyClick)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        if (extraTopPadPx > 0) {
            Spacer(modifier = Modifier.height(10.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(12.dp).clip(CircleShape).background(accent)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                IslandText(
                    text = item.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                if (!item.subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    IslandText(
                        text = item.subtitle,
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 13.sp,
                        maxLines = 2,
                    )
                }
            }
            if (item.chipMode == IslandChipMode.CHRONOMETER_UP ||
                item.chipMode == IslandChipMode.CHRONOMETER_DOWN
            ) {
                LiveChronometerText(
                    baseElapsedRealtimeMs = item.chronometerBaseElapsedMs,
                    isCountDown = item.chipMode == IslandChipMode.CHRONOMETER_DOWN,
                    color = accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            } else if (!item.chipText.isNullOrBlank()) {
                IslandText(
                    text = item.chipText,
                    color = accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
