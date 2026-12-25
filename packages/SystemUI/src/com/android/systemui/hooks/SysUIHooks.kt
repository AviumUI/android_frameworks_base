/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.media.session.MediaController

/**
 * Lightweight static hook registry for SystemUI views and non-Dagger code paths.
 * All hooks default to strict AOSP no-op implementations so stock SystemUI builds and runs
 * cleanly without any external extension module linked.
 */
object SysUIHooks {

    interface StatusBarNotificationIconHook {
        fun isColoredIconsEnabled(context: Context): Boolean = false
        fun isNotificationCountEnabled(context: Context): Boolean = false
        fun resolveColoredAppIcon(context: Context, pkg: String): Drawable? = null
        fun shouldSuppressNotificationTint(context: Context, pkg: String): Boolean = false
        fun getNotificationNumberTextColor(context: Context): Int = Color.WHITE
        fun getNotificationOverlayDrawable(context: Context): Drawable? = null
        fun getNotificationMaxNum(context: Context): Int = 999
        fun getNotificationOverflowText(context: Context): String = "\u221E"
        fun registerSettingsListener(context: Context, listener: Runnable) {}
        fun unregisterSettingsListener(listener: Runnable) {}
    }

    interface StatusBarLayoutHook {
        fun getFixedSpaceSystemIconSizePx(context: Context): Int = -1
        fun isFixedSpaceSystemIcon(slot: String?): Boolean = false
        fun shouldDisableOverflowDot(): Boolean = false
        fun shouldUseAdaptiveIconSpacing(): Boolean = false
        fun getStatusBarBatteryHeightSp(): Float = -1f
    }

    interface BackPanelOverlayHook {
        fun drawSidebarOrb(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            pillMinDim: Float,
            fgColor: Int,
            bgColor: Int,
            bgAlpha: Int,
            progress: Float,
        ) {}
    }

    interface DeviceEntryIconStyleHook {
        fun useCustomUdfpsIcon(): Boolean = false
        fun getCustomUdfpsDrawable(context: Context): Drawable? = null
        fun getUdfpsIconScaleFactor(context: Context): Float = 1.0f
    }

    interface WallpaperZoomHook {
        fun isLockscreenZoomTrackingEnabled(context: Context): Boolean = false
        fun onLockWallpaperZoomChanged(zoom: Float) {}
    }

    interface MediaControlHook {
        fun isSquiggleAnimationEnabled(context: Context): Boolean = true
        fun createMetadataCallback(onChanged: Runnable): MediaController.Callback? = null
    }

    interface PrivacyPolicyHook {
        fun isLocationIndicatorsEnabled(): Boolean? = null
        fun getLocationNotedDelayMs(defaultDelayMs: Long): Long = defaultDelayMs
        fun shouldHoldLocationItem(): Boolean = true
        fun isShowSystemAppsEnabled(context: Context): Boolean = false
        fun shouldShowApplication(context: Context, pkg: String, uid: Int): Boolean = true
        fun shouldHideFromAppOps(
            context: Context,
            pkg: String,
            opCode: Int,
            showSystemApps: Boolean,
        ): Boolean = false
        fun shouldAlwaysDisplayLocationOp(): Boolean = false
        fun shouldUseUnifiedPrivacyDialog(): Boolean = false
        fun shouldHideLocationSlotInQs(): Boolean = true
        fun shouldForceStopOnClose(): Boolean = false
        fun shouldEnableExpandCollapseAnimation(): Boolean? = null
        fun shouldHideFgsPackage(context: Context, pkg: String): Boolean = false
        fun registerShowSystemAppsObserver(context: Context, listener: Runnable) {}
        fun unregisterShowSystemAppsObserver(listener: Runnable) {}
    }

    interface MistouchHook {
        fun onQuickAffordanceTriggered() {}
        fun onDoubleTapPowerGesture() {}
        fun onEmergencyButtonClick() {}
    }

    private object NoOpStatusBarNotificationIconHook : StatusBarNotificationIconHook
    private object NoOpStatusBarLayoutHook : StatusBarLayoutHook
    private object NoOpBackPanelOverlayHook : BackPanelOverlayHook
    private object NoOpDeviceEntryIconStyleHook : DeviceEntryIconStyleHook
    private object NoOpWallpaperZoomHook : WallpaperZoomHook
    private object NoOpMediaControlHook : MediaControlHook
    private object NoOpPrivacyPolicyHook : PrivacyPolicyHook
    private object NoOpMistouchHook : MistouchHook

    @JvmStatic
    @Volatile
    var statusBarNotificationIcon: StatusBarNotificationIconHook = NoOpStatusBarNotificationIconHook

    @JvmStatic
    @Volatile
    var statusBarLayout: StatusBarLayoutHook = NoOpStatusBarLayoutHook

    @JvmStatic
    @Volatile
    var backPanelOverlay: BackPanelOverlayHook = NoOpBackPanelOverlayHook

    @JvmStatic
    @Volatile
    var deviceEntryIconStyle: DeviceEntryIconStyleHook = NoOpDeviceEntryIconStyleHook

    @JvmStatic
    @Volatile
    var wallpaperZoom: WallpaperZoomHook = NoOpWallpaperZoomHook

    @JvmStatic
    @Volatile
    var mediaControl: MediaControlHook = NoOpMediaControlHook

    @JvmStatic
    @Volatile
    var privacyPolicy: PrivacyPolicyHook = NoOpPrivacyPolicyHook

    @JvmStatic
    @Volatile
    var mistouch: MistouchHook = NoOpMistouchHook
}
