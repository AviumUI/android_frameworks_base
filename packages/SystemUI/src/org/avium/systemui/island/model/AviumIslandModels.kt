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

package org.avium.systemui.island.model

import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import android.view.Surface
import com.android.internal.logging.InstanceId

enum class IslandAnchorEdge {
    TOP,
    LEFT,
    RIGHT,
}

data class CutoutGeometry(
    val hasCenterTopCutout: Boolean,
    val centerX: Float,
    val centerY: Float,
    val holeRect: RectF,
    val statusBarHeightPx: Float,
    val screenWidthPx: Float,
    val screenHeightPx: Float = 0f,
    val screenCornerRadiusPx: Float = 0f,
    val anchorEdge: IslandAnchorEdge = IslandAnchorEdge.TOP,
    val displayRotation: Int = Surface.ROTATION_0,
) {
    val isVertical: Boolean
        get() = anchorEdge == IslandAnchorEdge.LEFT || anchorEdge == IslandAnchorEdge.RIGHT
}

enum class IslandChipMode {
    TEXT,
    CHRONOMETER_UP,
    CHRONOMETER_DOWN,
    WAVEFORM,
    PROGRESS_RING,
    LOADING_INDICATOR,
    SMALL_ICON,
    ICON_ONLY,
}

data class IslandSegmentData(
    val weight: Float,
    val colorArgb: Int,
)

data class IslandPointData(
    val fraction: Float,
    val colorArgb: Int,
)

data class IslandProgressData(
    val progress: Int,
    val max: Int,
    val indeterminate: Boolean,
    val styledByProgress: Boolean,
    val segments: List<IslandSegmentData>,
    val points: List<IslandPointData>,
    val trackerBitmap: Bitmap?,
    val startBitmap: Bitmap?,
    val endBitmap: Bitmap?,
) {
    val fraction: Float
        get() = if (max > 0) (progress.toFloat() / max.toFloat()).coerceIn(0f, 1f) else 0f
}

data class IslandMetricData(
    val label: String,
    val formattedText: String?,
    val unit: String?,
    val isChronometer: Boolean,
    val chronometerBaseElapsedMs: Long,
    val isCountDown: Boolean,
    val accentColorArgb: Int,
    val isCritical: Boolean,
)

data class IslandActionData(
    val title: String,
    val icon: Drawable?,
    val intent: PendingIntent?,
    val runnable: Runnable?,
    val isPrimary: Boolean,
    val isDestructive: Boolean,
    val isPositiveAnswer: Boolean,
    val iconOnly: Boolean,
)

enum class IslandTemplateStyle {
    BASE,
    BIG_TEXT,
    PROGRESS,
    METRIC_SINGLE,
    METRIC_MULTI,
    CALL,
    MEDIA,
    SCREEN_RECORD,
}

data class IslandItem(
    val key: String,
    val packageName: String,
    val priority: Int,
    val style: IslandTemplateStyle,
    val accentColorArgb: Int,
    val appName: String,
    val title: String,
    val subtitle: String?,
    val subText: String?,
    val smallIcon: Drawable?,
    val largeBitmap: Bitmap?,
    val verificationText: String?,
    // Compact pill right-wing summary
    val chipMode: IslandChipMode,
    val chipText: String?,
    val chronometerBaseElapsedMs: Long = 0L,
    val chronometerCountDown: Boolean = false,
    // Style payloads
    val progressData: IslandProgressData? = null,
    val metrics: List<IslandMetricData> = emptyList(),
    // Media playback specific
    val mediaInstanceId: InstanceId? = null,
    val isPlaying: Boolean = false,
    val mediaPositionMs: Long = 0L,
    val mediaDurationMs: Long = 0L,
    val deviceName: String? = null,
    val onSeekToMs: ((Long) -> Unit)? = null,
    // Interactions & Native RemoteViews source
    val sbn: StatusBarNotification? = null,
    val revisionToken: Long = 0L,
    val contentIntent: PendingIntent? = null,
    val actions: List<IslandActionData> = emptyList(),
    val updatedAtElapsedMs: Long = 0L,
)

data class IslandLaunchOrigin(
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
    val cornerRadiusPx: Float,
    val backgroundColorArgb: Int = 0xFF000000.toInt(),
)

data class IslandUiState(
    val isEnabled: Boolean = true,
    val isSuppressedBySystem: Boolean = false,
    val isExpanded: Boolean = false,
    val isDismissingExpanded: Boolean = false,
    val launchingItemKey: String? = null,
    val isLaunchingExpanded: Boolean = false,
    val switchGeneration: Int = 0,
    val totalCount: Int = 0,
    val primary: IslandItem? = null,
    val secondary: IslandItem? = null,
    // Pure Left Lyric Big Capsule mode ("歌词 · 球 · 球" / "歌词 · 胶囊 · 球")
    val activeLyricText: String? = null,
    val activeLyricMediaKey: String? = null,
    val lyricCenterItem: IslandItem? = null,
    val lyricDroplet1: IslandItem? = null,
    val lyricDroplet2: IslandItem? = null,
    val isPeekingClock: Boolean = false,
) {
    val isLaunchingActivity: Boolean
        get() = launchingItemKey != null || isLaunchingExpanded

    val isVisible: Boolean
        get() = isEnabled && !isSuppressedBySystem && primary != null

    val hasActiveLyricMode: Boolean
        get() =
            isEnabled &&
                !isSuppressedBySystem &&
                !isExpanded &&
                !isDismissingExpanded &&
                !isLaunchingExpanded &&
                !activeLyricText.isNullOrBlank()
}
