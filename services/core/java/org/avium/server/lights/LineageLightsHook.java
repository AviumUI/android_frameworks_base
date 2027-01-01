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

package org.avium.server.lights;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.UserHandle;
import android.provider.Settings;

import com.android.internal.annotations.GuardedBy;
import com.android.server.lights.LogicalLight;

import org.avium.internal.loshalshim.LosHalShimFrameworkHooks;

/**
 * Minimal-invasion lights hook providing legacy LineageOS RGB battery and notification LED
 * policies backed by {@code config_deviceLightCapabilities} in {@code org.avium.loshalshim.res}.
 *
 * <p>When {@code config_deviceLightCapabilities} is {@code 0} (no LEDs), this hook skips observer
 * registration and acts as a safe no-op. When battery or RGB/brightness capabilities are not
 * declared, callers fall back seamlessly to stock AOSP LED handling.
 *
 * @hide
 */
public final class LineageLightsHook {

    /** LineageOS LED capability bitmask values matching {@code config_deviceLightCapabilities}. */
    public static final int LIGHTS_RGB_NOTIFICATION_LED = 1;
    public static final int LIGHTS_RGB_BATTERY_LED = 2;
    public static final int LIGHTS_MULTIPLE_NOTIFICATION_LED = 4;
    public static final int LIGHTS_PULSATING_LED = 8;
    public static final int LIGHTS_SEGMENTED_BATTERY_LED = 16;
    public static final int LIGHTS_ADJUSTABLE_NOTIFICATION_LED_BRIGHTNESS = 32;
    public static final int LIGHTS_BATTERY_LED = 64;
    public static final int LIGHTS_ADJUSTABLE_BATTERY_LED_BRIGHTNESS = 128;

    private static final int BATTERY_LED_CAPABILITY_MASK =
            LIGHTS_BATTERY_LED | LIGHTS_RGB_BATTERY_LED | LIGHTS_SEGMENTED_BATTERY_LED;

    private static final int MAX_LED_BRIGHTNESS = 255;
    private static final int SETTING_UNSET = Integer.MIN_VALUE;

    /** LosHalShimRes configuration resource name. */
    private static final String CONFIG_DEVICE_LIGHT_CAPABILITIES =
            "config_deviceLightCapabilities";

    /** System settings keys for battery LED customization. */
    private static final String SETTING_BATTERY_LIGHT_ENABLED = "battery_light_enabled";
    private static final String SETTING_BATTERY_LIGHT_PULSE = "battery_light_pulse";
    private static final String SETTING_BATTERY_LIGHT_FULL_CHARGE_DISABLED =
            "battery_light_full_charge_disabled";
    private static final String SETTING_BATTERY_LIGHT_LOW_COLOR = "battery_light_low_color";
    private static final String SETTING_BATTERY_LIGHT_MEDIUM_COLOR = "battery_light_medium_color";
    private static final String SETTING_BATTERY_LIGHT_FULL_COLOR = "battery_light_full_color";
    private static final String SETTING_BATTERY_LIGHT_REALLY_FULL_COLOR =
            "battery_light_really_full_color";
    private static final String SETTING_BATTERY_LIGHT_BRIGHTNESS_LEVEL =
            "battery_light_brightness_level";

    /** System settings keys for notification LED customization. */
    private static final String SETTING_NOTIFICATION_LIGHT_DEFAULT_COLOR =
            "notification_light_pulse_default_color";
    private static final String SETTING_NOTIFICATION_LIGHT_DEFAULT_LED_ON =
            "notification_light_pulse_default_led_on";
    private static final String SETTING_NOTIFICATION_LIGHT_DEFAULT_LED_OFF =
            "notification_light_pulse_default_led_off";
    private static final String SETTING_NOTIFICATION_LIGHT_BRIGHTNESS_LEVEL =
            "notification_light_brightness_level";
    private static final String SETTING_NOTIFICATION_LIGHT_SCREEN_ON_ENABLE =
            "notification_light_screen_on_enable";
    private static final String SETTING_NOTIFICATION_LIGHT_ZEN_MODE =
            "notification_light_zen_mode";

    private static volatile LineageLightsHook sInstance;

    private final Object mLock = new Object();

    @Nullable
    private Context mContext;
    @Nullable
    private PowerManager mPowerManager;
    @Nullable
    private ContentObserver mSettingsObserver;

    @GuardedBy("mLock")
    @Nullable
    private Runnable mBatteryLightsCallback;
    @GuardedBy("mLock")
    @Nullable
    private Handler mBatteryCallbackHandler;
    @GuardedBy("mLock")
    @Nullable
    private Runnable mNotificationLightsCallback;

    private volatile boolean mSystemReady;
    private volatile int mCapabilities;

    // Stock AOSP resource defaults loaded during systemReady().
    private volatile int mStockBatteryLowColor;
    private volatile int mStockBatteryMediumColor;
    private volatile int mStockBatteryFullColor;
    private volatile int mStockBatteryLedOn = 125;
    private volatile int mStockBatteryLedOff = 2875;
    private volatile int mBatteryNearlyFullLevel = 90;
    private volatile int mLowBatteryWarningLevel = 20;

    private volatile int mStockNotificationColor = 0xFFFFFFFF;
    private volatile int mStockNotificationLedOn = 500;
    private volatile int mStockNotificationLedOff = 2000;

    // Cached user settings (updated via ContentObserver and reloadSettings()).
    private volatile boolean mBatteryLightEnabled = true;
    private volatile boolean mBatteryLightPulse = true;
    private volatile boolean mBatteryLightFullChargeDisabled;
    private volatile int mBatteryLowColor;
    private volatile int mBatteryMediumColor;
    private volatile int mBatteryFullColor;
    private volatile int mBatteryReallyFullColor;
    private volatile int mBatteryBrightnessLevel = MAX_LED_BRIGHTNESS;

    private volatile boolean mHasCustomNotificationColor;
    private volatile int mNotificationDefaultColor = 0xFFFFFFFF;
    private volatile boolean mHasCustomNotificationLedOn;
    private volatile int mNotificationDefaultLedOn = 500;
    private volatile boolean mHasCustomNotificationLedOff;
    private volatile int mNotificationDefaultLedOff = 2000;
    private volatile int mNotificationBrightnessLevel = MAX_LED_BRIGHTNESS;
    private volatile boolean mNotificationLightScreenOnEnable;
    private volatile boolean mNotificationLightZenMode;
    private volatile boolean mZenSuppressed;

    private LineageLightsHook() {
    }

    /**
     * Returns the shared {@link LineageLightsHook} singleton used by {@code BatteryService}
     * and {@code NotificationAttentionHelper}.
     */
    @NonNull
    public static LineageLightsHook getInstance() {
        LineageLightsHook instance = sInstance;
        if (instance == null) {
            synchronized (LineageLightsHook.class) {
                instance = sInstance;
                if (instance == null) {
                    instance = new LineageLightsHook();
                    sInstance = instance;
                }
            }
        }
        return instance;
    }

    /**
     * Initializes LED capabilities, stock defaults, and a single lightweight
     * {@link ContentObserver}. Safe to invoke multiple times; subsequent calls are no-ops.
     */
    public void systemReady(@NonNull Context context, @Nullable Handler handler) {
        final boolean shouldLoad;
        synchronized (mLock) {
            if (mSystemReady) {
                return;
            }
            mContext = context;
            mPowerManager = context.getSystemService(PowerManager.class);

            final Resources res = context.getResources();
            mCapabilities = LosHalShimFrameworkHooks.getInteger(
                    res, CONFIG_DEVICE_LIGHT_CAPABILITIES, 0);

            mStockBatteryLowColor = res.getInteger(
                    com.android.internal.R.integer.config_notificationsBatteryLowARGB);
            mStockBatteryMediumColor = res.getInteger(
                    com.android.internal.R.integer.config_notificationsBatteryMediumARGB);
            mStockBatteryFullColor = res.getInteger(
                    com.android.internal.R.integer.config_notificationsBatteryFullARGB);
            mStockBatteryLedOn = res.getInteger(
                    com.android.internal.R.integer.config_notificationsBatteryLedOn);
            mStockBatteryLedOff = res.getInteger(
                    com.android.internal.R.integer.config_notificationsBatteryLedOff);
            mBatteryNearlyFullLevel = res.getInteger(
                    com.android.internal.R.integer.config_notificationsBatteryNearlyFullLevel);
            mLowBatteryWarningLevel = res.getInteger(
                    com.android.internal.R.integer.config_lowBatteryWarningLevel);

            mStockNotificationColor = res.getColor(
                    com.android.internal.R.color.config_defaultNotificationColor, null);
            mStockNotificationLedOn = res.getInteger(
                    com.android.internal.R.integer.config_defaultNotificationLedOn);
            mStockNotificationLedOff = res.getInteger(
                    com.android.internal.R.integer.config_defaultNotificationLedOff);

            mBatteryLowColor = mStockBatteryLowColor;
            mBatteryMediumColor = mStockBatteryMediumColor;
            mBatteryFullColor = mStockBatteryFullColor;
            mBatteryReallyFullColor = mStockBatteryFullColor;
            mNotificationDefaultColor = mStockNotificationColor;
            mNotificationDefaultLedOn = mStockNotificationLedOn;
            mNotificationDefaultLedOff = mStockNotificationLedOff;

            shouldLoad = mCapabilities != 0;
            if (shouldLoad) {
                mSettingsObserver = new ContentObserver(handler) {
                    @Override
                    public void onChange(boolean selfChange, @Nullable Uri uri) {
                        handleSettingsChanged(uri);
                    }
                };
                registerObserversLocked(context.getContentResolver(), mSettingsObserver);
            }
            mSystemReady = true;
        }

        if (shouldLoad) {
            reloadSettings();
        }
    }

    /**
     * Registers a callback invoked when battery LED settings or Zen state change.
     */
    public void setBatteryLightsCallback(
            @Nullable Runnable callback, @Nullable Handler callbackHandler) {
        synchronized (mLock) {
            mBatteryLightsCallback = callback;
            mBatteryCallbackHandler = callbackHandler;
        }
    }

    /**
     * Registers a callback invoked when notification LED settings change.
     */
    public void setNotificationLightsCallback(@Nullable Runnable callback) {
        synchronized (mLock) {
            mNotificationLightsCallback = callback;
        }
    }

    /**
     * Synchronizes the active low-battery warning threshold from {@code BatteryService}.
     */
    public void setLowBatteryWarningLevel(int lowBatteryWarningLevel) {
        if (lowBatteryWarningLevel > 0) {
            mLowBatteryWarningLevel = lowBatteryWarningLevel;
        }
    }

    /**
     * Returns the raw capability bitmask from {@code config_deviceLightCapabilities}.
     */
    public int getCapabilities() {
        return mCapabilities;
    }

    /**
     * Returns {@code true} if the device declares battery LED support via
     * {@code LIGHTS_BATTERY_LED}, {@code LIGHTS_RGB_BATTERY_LED}, or
     * {@code LIGHTS_SEGMENTED_BATTERY_LED}.
     */
    public boolean isBatteryLedSupported() {
        return (mCapabilities & BATTERY_LED_CAPABILITY_MASK) != 0;
    }

    /**
     * Returns {@code true} if the device supports RGB battery LED colors.
     */
    public boolean isRgbBatteryLedSupported() {
        return (mCapabilities & LIGHTS_RGB_BATTERY_LED) != 0;
    }

    /**
     * Returns {@code true} if the device supports adjustable battery LED brightness.
     */
    public boolean isAdjustableBatteryBrightnessSupported() {
        return (mCapabilities & LIGHTS_ADJUSTABLE_BATTERY_LED_BRIGHTNESS) != 0;
    }

    /**
     * Returns {@code true} if the device supports RGB notification LED colors.
     */
    public boolean isRgbNotificationLedSupported() {
        return (mCapabilities & LIGHTS_RGB_NOTIFICATION_LED) != 0;
    }

    /**
     * Returns {@code true} if the device supports pulsating LEDs.
     */
    public boolean isPulsatingLedSupported() {
        return (mCapabilities & LIGHTS_PULSATING_LED) != 0;
    }

    /**
     * Returns {@code true} if the device supports adjustable notification LED brightness.
     */
    public boolean isAdjustableNotificationBrightnessSupported() {
        return (mCapabilities & LIGHTS_ADJUSTABLE_NOTIFICATION_LED_BRIGHTNESS) != 0;
    }

    /**
     * Returns {@code true} if notification LEDs are configured to remain active while the screen
     * is on.
     */
    public boolean isScreenOnLightEnabled() {
        return mCapabilities != 0 && mNotificationLightScreenOnEnable;
    }

    /**
     * Returns {@code true} if notification LEDs are configured to bypass Zen / DND suppression.
     */
    public boolean isNotificationLightInZenModeEnabled() {
        return mCapabilities != 0 && mNotificationLightZenMode;
    }

    /**
     * Returns whether the display is currently interactive, or {@code false} if unavailable.
     */
    public boolean isScreenOn() {
        final PowerManager pm = mPowerManager;
        return pm != null && pm.isInteractive();
    }

    /**
     * Returns whether Zen / Do Not Disturb mode is currently active (cached, zero-IPC).
     */
    public boolean isZenSuppressed() {
        return mZenSuppressed;
    }

    /**
     * Applies LineageOS battery LED policy to {@code batteryLight}.
     *
     * @return {@code true} if this hook handled the battery light update, or {@code false} to
     *         fall back to stock AOSP {@code BatteryService.Led.updateLightsLocked()}.
     */
    public boolean updateBatteryLight(
            @Nullable LogicalLight batteryLight,
            int level,
            int status,
            boolean screenOn,
            boolean isZenSuppressed) {
        if (batteryLight == null || !mSystemReady || !isBatteryLedSupported()) {
            return false;
        }

        if (!mBatteryLightEnabled || (isZenSuppressed && !mNotificationLightZenMode)) {
            batteryLight.turnOff();
            return true;
        }

        final int brightness = isAdjustableBatteryBrightnessSupported()
                ? mBatteryBrightnessLevel
                : MAX_LED_BRIGHTNESS;
        if (brightness <= 0) {
            batteryLight.turnOff();
            return true;
        }

        final boolean isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING;
        final boolean isFull = status == BatteryManager.BATTERY_STATUS_FULL;

        if (level < mLowBatteryWarningLevel) {
            final int color = resolveBatteryColor(
                    mBatteryLowColor, mStockBatteryLowColor, brightness);
            if (isCharging) {
                batteryLight.setColor(color);
            } else if (!mBatteryLightPulse) {
                batteryLight.turnOff();
            } else if (isPulsatingLedSupported()) {
                batteryLight.setFlashing(
                        color, LogicalLight.LIGHT_FLASH_TIMED,
                        mStockBatteryLedOn, mStockBatteryLedOff);
            } else {
                batteryLight.setColor(color);
            }
            return true;
        }

        if (isCharging || isFull) {
            if ((isFull || level >= 100) && mBatteryLightFullChargeDisabled) {
                batteryLight.turnOff();
            } else if (isFull || level >= 100) {
                final int color = resolveBatteryColor(
                        mBatteryReallyFullColor, mStockBatteryFullColor, brightness);
                batteryLight.setColor(color);
            } else if (level >= mBatteryNearlyFullLevel) {
                final int color = resolveBatteryColor(
                        mBatteryFullColor, mStockBatteryFullColor, brightness);
                batteryLight.setColor(color);
            } else {
                final int color = resolveBatteryColor(
                        mBatteryMediumColor, mStockBatteryMediumColor, brightness);
                batteryLight.setColor(color);
            }
            return true;
        }

        batteryLight.turnOff();
        return true;
    }

    /**
     * Applies LineageOS RGB notification LED policy (default RGB color, pulse timings, screen-on
     * gating, and brightness scaling) to {@code notificationLight}.
     *
     * @return {@code true} if this hook handled the notification light update, or {@code false}
     *         to fall back to stock AOSP behavior.
     */
    public boolean applyNotificationLedPolicy(
            @Nullable LogicalLight notificationLight,
            int color,
            int onMs,
            int offMs,
            boolean screenOn) {
        if (notificationLight == null || !mSystemReady || mCapabilities == 0) {
            return false;
        }

        final boolean hasCustomPolicy = isRgbNotificationLedSupported()
                || isAdjustableNotificationBrightnessSupported()
                || mHasCustomNotificationColor
                || mHasCustomNotificationLedOn
                || mHasCustomNotificationLedOff
                || mNotificationLightScreenOnEnable;
        if (!hasCustomPolicy) {
            return false;
        }

        if (screenOn && !mNotificationLightScreenOnEnable) {
            notificationLight.turnOff();
            return true;
        }

        int effectiveColor = color;
        if (isRgbNotificationLedSupported()) {
            if (mHasCustomNotificationColor
                    && (effectiveColor == 0 || effectiveColor == mStockNotificationColor)) {
                effectiveColor = mNotificationDefaultColor;
            } else if (effectiveColor == 0) {
                effectiveColor = mNotificationDefaultColor;
            }
        }

        int effectiveOnMs = onMs;
        if (mHasCustomNotificationLedOn
                && (effectiveOnMs <= 0 || effectiveOnMs == mStockNotificationLedOn)) {
            effectiveOnMs = mNotificationDefaultLedOn;
        }

        int effectiveOffMs = offMs;
        if (mHasCustomNotificationLedOff
                && (effectiveOffMs <= 0 || effectiveOffMs == mStockNotificationLedOff)) {
            effectiveOffMs = mNotificationDefaultLedOff;
        }

        if (isAdjustableNotificationBrightnessSupported()) {
            final int brightness = mNotificationBrightnessLevel;
            if (brightness <= 0) {
                notificationLight.turnOff();
                return true;
            }
            effectiveColor = scaleColorBrightness(effectiveColor, brightness);
        }

        if (isPulsatingLedSupported() && effectiveOnMs > 0 && effectiveOffMs > 0) {
            notificationLight.setFlashing(
                    effectiveColor, LogicalLight.LIGHT_FLASH_TIMED, effectiveOnMs, effectiveOffMs);
        } else {
            notificationLight.setColor(effectiveColor);
        }
        return true;
    }

    /**
     * Reloads all cached LED settings for the current foreground user. Safe to call when users
     * switch or unlock.
     */
    public void reloadSettings() {
        if (!mSystemReady || mCapabilities == 0) {
            return;
        }
        final Context context = mContext;
        if (context == null) {
            return;
        }
        final ContentResolver cr = context.getContentResolver();
        final int userId = UserHandle.USER_CURRENT;

        if (isBatteryLedSupported()) {
            mBatteryLightEnabled = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_ENABLED, 1, userId) != 0;
            mBatteryLightPulse = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_PULSE, 1, userId) != 0;
            mBatteryLightFullChargeDisabled = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_FULL_CHARGE_DISABLED, 0, userId) != 0;
            mBatteryLowColor = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_LOW_COLOR, mStockBatteryLowColor, userId);
            mBatteryMediumColor = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_MEDIUM_COLOR, mStockBatteryMediumColor, userId);
            mBatteryFullColor = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_FULL_COLOR, mStockBatteryFullColor, userId);
            mBatteryReallyFullColor = Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_REALLY_FULL_COLOR, mBatteryFullColor, userId);
            mBatteryBrightnessLevel = clampBrightnessLevel(Settings.System.getIntForUser(
                    cr, SETTING_BATTERY_LIGHT_BRIGHTNESS_LEVEL, MAX_LED_BRIGHTNESS, userId));
            mZenSuppressed = Settings.Global.getInt(
                    cr, Settings.Global.ZEN_MODE, Settings.Global.ZEN_MODE_OFF)
                    != Settings.Global.ZEN_MODE_OFF;
        }

        final int customNotifColor = Settings.System.getIntForUser(
                cr, SETTING_NOTIFICATION_LIGHT_DEFAULT_COLOR, SETTING_UNSET, userId);
        mHasCustomNotificationColor = customNotifColor != SETTING_UNSET;
        mNotificationDefaultColor = mHasCustomNotificationColor
                ? customNotifColor : mStockNotificationColor;

        final int customLedOn = Settings.System.getIntForUser(
                cr, SETTING_NOTIFICATION_LIGHT_DEFAULT_LED_ON, SETTING_UNSET, userId);
        mHasCustomNotificationLedOn = customLedOn != SETTING_UNSET && customLedOn > 0;
        mNotificationDefaultLedOn = mHasCustomNotificationLedOn
                ? customLedOn : mStockNotificationLedOn;

        final int customLedOff = Settings.System.getIntForUser(
                cr, SETTING_NOTIFICATION_LIGHT_DEFAULT_LED_OFF, SETTING_UNSET, userId);
        mHasCustomNotificationLedOff = customLedOff != SETTING_UNSET && customLedOff >= 0;
        mNotificationDefaultLedOff = mHasCustomNotificationLedOff
                ? customLedOff : mStockNotificationLedOff;

        mNotificationBrightnessLevel = clampBrightnessLevel(Settings.System.getIntForUser(
                cr, SETTING_NOTIFICATION_LIGHT_BRIGHTNESS_LEVEL, MAX_LED_BRIGHTNESS, userId));
        mNotificationLightScreenOnEnable = Settings.System.getIntForUser(
                cr, SETTING_NOTIFICATION_LIGHT_SCREEN_ON_ENABLE, 0, userId) != 0;
        mNotificationLightZenMode = Settings.System.getIntForUser(
                cr, SETTING_NOTIFICATION_LIGHT_ZEN_MODE, 0, userId) != 0;
    }

    /**
     * Scales RGB channels of {@code color} linearly by {@code brightness} in {@code [0, 255]}.
     */
    public static int scaleColorBrightness(int color, int brightness) {
        if (brightness >= MAX_LED_BRIGHTNESS) {
            return color;
        }
        if (brightness <= 0) {
            return 0;
        }
        int alpha = (color >>> 24) & 0xFF;
        final int r = (((color >>> 16) & 0xFF) * brightness) / MAX_LED_BRIGHTNESS;
        final int g = (((color >>> 8) & 0xFF) * brightness) / MAX_LED_BRIGHTNESS;
        final int b = ((color & 0xFF) * brightness) / MAX_LED_BRIGHTNESS;
        if (r == 0 && g == 0 && b == 0) {
            return 0;
        }
        if (alpha == 0) {
            alpha = 0xFF;
        }
        return (alpha << 24) | (r << 16) | (g << 8) | b;
    }

    private int resolveBatteryColor(int configuredColor, int stockColor, int brightness) {
        final int baseColor = isRgbBatteryLedSupported() ? configuredColor : stockColor;
        return scaleColorBrightness(baseColor, brightness);
    }

    private void handleSettingsChanged(@Nullable Uri uri) {
        reloadSettings();

        final Runnable batteryCallback;
        final Handler batteryHandler;
        final Runnable notificationCallback;
        synchronized (mLock) {
            batteryCallback = mBatteryLightsCallback;
            batteryHandler = mBatteryCallbackHandler;
            notificationCallback = mNotificationLightsCallback;
        }

        final String lastSegment = uri != null ? uri.getLastPathSegment() : null;
        final boolean notifyBattery = lastSegment == null
                || lastSegment.startsWith("battery_light_")
                || Settings.Global.ZEN_MODE.equals(lastSegment)
                || SETTING_NOTIFICATION_LIGHT_ZEN_MODE.equals(lastSegment);
        final boolean notifyNotification = lastSegment == null
                || lastSegment.startsWith("notification_light_");

        if (notifyBattery && batteryCallback != null) {
            if (batteryHandler != null) {
                batteryHandler.post(batteryCallback);
            } else {
                batteryCallback.run();
            }
        }
        if (notifyNotification && notificationCallback != null) {
            notificationCallback.run();
        }
    }

    @GuardedBy("mLock")
    private void registerObserversLocked(
            @NonNull ContentResolver cr, @NonNull ContentObserver observer) {
        if (isBatteryLedSupported()) {
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_ENABLED, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_PULSE, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_FULL_CHARGE_DISABLED, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_LOW_COLOR, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_MEDIUM_COLOR, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_FULL_COLOR, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_REALLY_FULL_COLOR, observer);
            registerSystemObserver(cr, SETTING_BATTERY_LIGHT_BRIGHTNESS_LEVEL, observer);
            cr.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.ZEN_MODE),
                    false, observer, UserHandle.USER_ALL);
        }
        registerSystemObserver(cr, SETTING_NOTIFICATION_LIGHT_DEFAULT_COLOR, observer);
        registerSystemObserver(cr, SETTING_NOTIFICATION_LIGHT_DEFAULT_LED_ON, observer);
        registerSystemObserver(cr, SETTING_NOTIFICATION_LIGHT_DEFAULT_LED_OFF, observer);
        registerSystemObserver(cr, SETTING_NOTIFICATION_LIGHT_BRIGHTNESS_LEVEL, observer);
        registerSystemObserver(cr, SETTING_NOTIFICATION_LIGHT_SCREEN_ON_ENABLE, observer);
        registerSystemObserver(cr, SETTING_NOTIFICATION_LIGHT_ZEN_MODE, observer);
    }

    private static void registerSystemObserver(
            @NonNull ContentResolver cr, @NonNull String key, @NonNull ContentObserver observer) {
        cr.registerContentObserver(
                Settings.System.getUriFor(key), false, observer, UserHandle.USER_ALL);
    }

    private static int clampBrightnessLevel(int level) {
        return Math.max(0, Math.min(MAX_LED_BRIGHTNESS, level));
    }
}
