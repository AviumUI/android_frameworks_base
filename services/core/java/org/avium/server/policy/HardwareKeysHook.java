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

package org.avium.server.policy;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.hardware.display.BrightnessInfo;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.view.Display;
import android.view.KeyEvent;

import com.android.internal.annotations.GuardedBy;
import com.android.server.LocalServices;
import com.android.server.lights.LightsManager;
import com.android.server.lights.LogicalLight;

import org.avium.internal.loshalshim.LosHalShimFrameworkHooks;
import org.avium.internal.loshalshim.LosHalShimSettingsInternal;

/**
 * Minimal-invasion policy hook providing legacy LineageOS hardware key wake overrides,
 * single-stage camera key capability lookup, and capacitive button / keyboard backlight
 * management backed by {@code org.avium.loshalshim.res} configurations.
 *
 * <p>Settings are resolved primarily from {@link LosHalShimSettingsInternal} (private
 * {@code lineageos.providers.LineageSettings} store inside {@code com.avium.loshalshim}) with
 * seamless fallback to {@link Settings.Secure} and {@link Settings.System}.
 *
 * <p>On modern devices where {@code config_deviceHardwareKeys} contains only volume keys and
 * button/keyboard brightness control is disabled (the defaults), this hook is a zero-overhead
 * no-op unless the user explicitly configures a supported wake-key override.
 *
 * @hide
 */
public final class HardwareKeysHook {

    private static final String TAG = "HardwareKeysHook";

    /** Hardware key capability bitmask values matching LineageOS / LosHalShimRes. */
    public static final int KEY_MASK_HOME = 0x01;
    public static final int KEY_MASK_BACK = 0x02;
    public static final int KEY_MASK_MENU = 0x04;
    public static final int KEY_MASK_ASSIST = 0x08;
    public static final int KEY_MASK_APP_SWITCH = 0x10;
    public static final int KEY_MASK_CAMERA = 0x20;
    public static final int KEY_MASK_VOLUME = 0x40;

    /** Backlight control modes matching {@code config_deviceSupports*BrightnessControl}. */
    public static final int BRIGHTNESS_CONTROL_NONE = 0;
    public static final int BRIGHTNESS_CONTROL_ON_OFF = 1;
    public static final int BRIGHTNESS_CONTROL_VARIABLE = 2;

    /** Sentinel setting value indicating that button/keyboard brightness tracks screen brightness. */
    public static final float BRIGHTNESS_FOLLOW_SCREEN = -1.0f;

    /** Default auto-off timeout in milliseconds for button/keyboard backlights. */
    public static final int DEFAULT_BUTTON_BACKLIGHT_TIMEOUT_MS = 5000;

    /** LosHalShimRes configuration resource names. */
    private static final String CONFIG_DEVICE_HARDWARE_KEYS = "config_deviceHardwareKeys";
    private static final String CONFIG_DEVICE_HARDWARE_WAKE_KEYS =
            "config_deviceHardwareWakeKeys";
    private static final String CONFIG_SINGLE_STAGE_CAMERA_KEY = "config_singleStageCameraKey";
    private static final String CONFIG_SUPPORTS_BUTTON_BRIGHTNESS =
            "config_deviceSupportsButtonBrightnessControl";
    private static final String CONFIG_DEFAULT_BUTTON_BRIGHTNESS =
            "config_buttonBrightnessSettingDefaultFloat";
    private static final String CONFIG_SUPPORTS_KEYBOARD_BRIGHTNESS =
            "config_deviceSupportsKeyboardBrightnessControl";
    private static final String CONFIG_DEFAULT_KEYBOARD_BRIGHTNESS =
            "config_keyboardBrightnessSettingDefaultFloat";

    /** Prefix used by LineageSettings.Secure/Global inside LosHalShimSettingsStore. */
    private static final String SECURE_PREFIX = "secure.";
    private static final String GLOBAL_PREFIX = "global.";

    /** Secure settings keys for button and keyboard backlight behavior. */
    private static final String SETTING_BUTTON_BACKLIGHT_TIMEOUT = "button_backlight_timeout";
    private static final String SETTING_BUTTON_BRIGHTNESS = "button_brightness";
    private static final String SETTING_KEYBOARD_BRIGHTNESS = "keyboard_brightness";
    private static final String SETTING_BUTTON_BACKLIGHT_ONLY_WHEN_PRESSED =
            "button_backlight_only_when_pressed";

    /** Canonical LineageSettings.System keys for hardware key screen-wake overrides. */
    private static final String LINEAGE_KEY_HOME_WAKE = "home_wake_screen";
    private static final String LINEAGE_KEY_BACK_WAKE = "back_wake_screen";
    private static final String LINEAGE_KEY_MENU_WAKE = "menu_wake_screen";
    private static final String LINEAGE_KEY_ASSIST_WAKE = "assist_wake_screen";
    private static final String LINEAGE_KEY_APP_SWITCH_WAKE = "app_switch_wake_screen";
    private static final String LINEAGE_KEY_CAMERA_WAKE = "camera_wake_screen";
    private static final String LINEAGE_KEY_VOLUME_WAKE = "volume_wake_screen";

    /** Legacy Settings.System keys for hardware key screen-wake overrides. */
    private static final String SETTING_KEY_HOME_WAKE = "key_home_wake_screen";
    private static final String SETTING_KEY_BACK_WAKE = "key_back_wake_screen";
    private static final String SETTING_KEY_MENU_WAKE = "key_menu_wake_screen";
    private static final String SETTING_KEY_ASSIST_WAKE = "key_assist_wake_screen";
    private static final String SETTING_KEY_APP_SWITCH_WAKE = "key_app_switch_wake_screen";
    private static final String SETTING_KEY_CAMERA_WAKE = "key_camera_wake_screen";
    private static final String SETTING_KEY_VOLUME_WAKE = "key_volume_wake_screen";

    private static final int WAKE_OVERRIDE_UNSET = -1;

    private static volatile HardwareKeysHook sInstance;

    private final Object mLock = new Object();

    @Nullable
    private Context mContext;
    @Nullable
    private Handler mHandler;
    @Nullable
    private ContentObserver mSettingsObserver;
    @Nullable
    private volatile LosHalShimSettingsInternal mShimSettings;
    @Nullable
    private LogicalLight mButtonsLight;
    @Nullable
    private LogicalLight mKeyboardLight;

    private volatile boolean mInitialized;
    private volatile boolean mSystemReady;

    private volatile int mDeviceHardwareKeys = KEY_MASK_VOLUME;
    private volatile int mDeviceHardwareWakeKeys = KEY_MASK_VOLUME;
    private volatile boolean mSingleStageCameraKey;
    private volatile int mButtonBrightnessControl = BRIGHTNESS_CONTROL_NONE;
    private volatile int mKeyboardBrightnessControl = BRIGHTNESS_CONTROL_NONE;
    private volatile float mDefaultButtonBrightness = 1.0f;
    private volatile float mDefaultKeyboardBrightness = 1.0f;

    @GuardedBy("mLock")
    private int mCurrentUserId = UserHandle.USER_SYSTEM;
    @GuardedBy("mLock")
    private boolean mInteractive = true;
    @GuardedBy("mLock")
    private boolean mButtonsActive;
    @GuardedBy("mLock")
    private boolean mKeyboardActive;
    @GuardedBy("mLock")
    private float mScreenBrightness = 1.0f;

    @GuardedBy("mLock")
    private int mButtonBacklightTimeoutMs = DEFAULT_BUTTON_BACKLIGHT_TIMEOUT_MS;
    @GuardedBy("mLock")
    private float mButtonBrightness = 1.0f;
    @GuardedBy("mLock")
    private float mKeyboardBrightness = 1.0f;
    @GuardedBy("mLock")
    private boolean mButtonBacklightOnlyWhenPressed;

    // Wake override states: -1 = unset (stock default), 0 = disabled, 1 = enabled.
    private volatile int mHomeWakeOverride = WAKE_OVERRIDE_UNSET;
    private volatile int mBackWakeOverride = WAKE_OVERRIDE_UNSET;
    private volatile int mMenuWakeOverride = WAKE_OVERRIDE_UNSET;
    private volatile int mAssistWakeOverride = WAKE_OVERRIDE_UNSET;
    private volatile int mAppSwitchWakeOverride = WAKE_OVERRIDE_UNSET;
    private volatile int mCameraWakeOverride = WAKE_OVERRIDE_UNSET;
    private volatile int mVolumeWakeOverride = WAKE_OVERRIDE_UNSET;

    private final Runnable mUpdateLightsRunnable = this::applyBacklightsOnHandler;
    private final Runnable mTimeoutRunnable = this::handleBacklightTimeoutOnHandler;
    private final Runnable mReloadSettingsRunnable = this::reloadSettings;

    private final LosHalShimSettingsInternal.Listener mShimSettingsListener =
            (key, userId) -> {
                if (!isRelevantSettingKey(stripScopePrefix(key))) {
                    return;
                }
                final Handler handler;
                synchronized (mLock) {
                    handler = mHandler;
                }
                if (handler != null) {
                    handler.removeCallbacks(mReloadSettingsRunnable);
                    handler.post(mReloadSettingsRunnable);
                } else {
                    reloadSettings();
                }
            };

    private HardwareKeysHook() {
    }

    /**
     * Returns the shared {@link HardwareKeysHook} singleton for coordinating policy and power
     * manager callbacks.
     */
    @NonNull
    public static HardwareKeysHook getInstance() {
        HardwareKeysHook instance = sInstance;
        if (instance == null) {
            synchronized (HardwareKeysHook.class) {
                instance = sInstance;
                if (instance == null) {
                    instance = new HardwareKeysHook();
                    sInstance = instance;
                }
            }
        }
        return instance;
    }

    /**
     * Loads hardware key and backlight capability flags from {@code org.avium.loshalshim.res}.
     * Safe to invoke multiple times; subsequent calls are no-ops.
     */
    public void init(@NonNull Context context, @NonNull Handler handler) {
        synchronized (mLock) {
            if (mInitialized) {
                return;
            }
            mContext = context;
            mHandler = handler;

            final Resources res = context.getResources();
            mDeviceHardwareKeys = LosHalShimFrameworkHooks.getInteger(
                    res, CONFIG_DEVICE_HARDWARE_KEYS, KEY_MASK_VOLUME);
            mDeviceHardwareWakeKeys = LosHalShimFrameworkHooks.getInteger(
                    res, CONFIG_DEVICE_HARDWARE_WAKE_KEYS, KEY_MASK_VOLUME);
            mSingleStageCameraKey = LosHalShimFrameworkHooks.getBoolean(
                    res, CONFIG_SINGLE_STAGE_CAMERA_KEY, false);
            mButtonBrightnessControl = LosHalShimFrameworkHooks.getInteger(
                    res, CONFIG_SUPPORTS_BUTTON_BRIGHTNESS, BRIGHTNESS_CONTROL_NONE);
            mDefaultButtonBrightness = clampSettingBrightness(
                    LosHalShimFrameworkHooks.getFloat(res, CONFIG_DEFAULT_BUTTON_BRIGHTNESS, 1.0f),
                    1.0f);
            mKeyboardBrightnessControl = LosHalShimFrameworkHooks.getInteger(
                    res, CONFIG_SUPPORTS_KEYBOARD_BRIGHTNESS, BRIGHTNESS_CONTROL_NONE);
            mDefaultKeyboardBrightness = clampSettingBrightness(
                    LosHalShimFrameworkHooks.getFloat(
                            res, CONFIG_DEFAULT_KEYBOARD_BRIGHTNESS, 1.0f),
                    1.0f);

            mButtonBrightness = mDefaultButtonBrightness;
            mKeyboardBrightness = mDefaultKeyboardBrightness;
            mInitialized = true;
        }
    }

    /**
     * Completes initialization once system services are ready by lazily acquiring logical button
     * and keyboard lights and registering lightweight settings observers.
     */
    public void systemReady() {
        final Context context;
        final Handler handler;
        final boolean shouldObserve;
        synchronized (mLock) {
            if (!mInitialized || mSystemReady) {
                return;
            }
            context = mContext;
            handler = mHandler;
            if (context == null || handler == null) {
                return;
            }

            if (hasButtonOrKeyboardBacklight()) {
                final LightsManager lightsManager = LocalServices.getService(LightsManager.class);
                if (lightsManager != null) {
                    if (hasButtonBacklight()) {
                        mButtonsLight = lightsManager.getLight(LightsManager.LIGHT_ID_BUTTONS);
                    }
                    if (hasKeyboardBacklight()) {
                        mKeyboardLight = lightsManager.getLight(LightsManager.LIGHT_ID_KEYBOARD);
                    }
                }
            }

            shouldObserve = shouldObserveSettingsLocked();
            if (shouldObserve) {
                mSettingsObserver = new ContentObserver(handler) {
                    @Override
                    public void onChange(boolean selfChange, @Nullable Uri uri) {
                        reloadSettings();
                    }
                };
                registerObserversLocked(context.getContentResolver(), mSettingsObserver);
            }
            mSystemReady = true;
        }

        if (shouldObserve) {
            if (!attachShimSettingsIfNeeded()) {
                // APEX system services start after startOtherServices(); attach right after
                // SystemServer finishes startApexServices() and enters Looper.loop().
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (attachShimSettingsIfNeeded()) {
                        reloadSettings();
                    }
                });
            }
            reloadSettings();
        }
    }

    /**
     * Updates cached user settings when the active foreground user changes.
     */
    public void onUserSwitched(int userId) {
        synchronized (mLock) {
            if (mCurrentUserId == userId) {
                return;
            }
            mCurrentUserId = userId;
        }
        if (mSystemReady && (mSettingsObserver != null || mShimSettings != null)) {
            reloadSettings();
        }
    }

    /**
     * Returns whether the device declares button backlight control support.
     */
    public boolean hasButtonBacklight() {
        return mButtonBrightnessControl > BRIGHTNESS_CONTROL_NONE;
    }

    /**
     * Returns whether the device declares hardware keyboard backlight control support.
     */
    public boolean hasKeyboardBacklight() {
        return mKeyboardBrightnessControl > BRIGHTNESS_CONTROL_NONE;
    }

    /**
     * Returns whether either button or keyboard backlight control is supported on this device.
     */
    public boolean hasButtonOrKeyboardBacklight() {
        return hasButtonBacklight() || hasKeyboardBacklight();
    }

    /**
     * Returns the configured hardware key bitmask from {@code config_deviceHardwareKeys}.
     */
    public int getDeviceHardwareKeys() {
        return mDeviceHardwareKeys;
    }

    /**
     * Returns whether the device has a single-stage camera key (without a focus half-press stage).
     */
    public boolean isSingleStageCameraKey() {
        return mSingleStageCameraKey;
    }

    /**
     * Returns {@code true} if {@code keyCode} corresponds to a capacitive/hardware navigation or
     * function key present on the device (excluding volume keys).
     */
    public boolean isHardwareButtonKey(int keyCode) {
        final int mask = keyCodeToHardwareMask(keyCode);
        return mask != 0 && mask != KEY_MASK_VOLUME && (mDeviceHardwareKeys & mask) != 0;
    }

    /**
     * Returns an explicit wake-key override for {@code keyCode} when configured by the user and
     * permitted by {@code config_deviceHardwareKeys} / {@code config_deviceHardwareWakeKeys},
     * or {@code null} to preserve stock AOSP behavior.
     */
    @Nullable
    public Boolean getWakeKeyOverride(int keyCode) {
        final int mask = keyCodeToHardwareMask(keyCode);
        if (mask == 0 || (mDeviceHardwareKeys & mask) == 0
                || (mDeviceHardwareWakeKeys & mask) == 0) {
            return null;
        }
        final int override = getWakeOverrideValue(mask);
        if (override == WAKE_OVERRIDE_UNSET) {
            return null;
        }
        return override != 0;
    }

    /**
     * Evaluates whether {@code keyCode} should wake the device, honoring user hardware wake-key
     * settings when supported and falling back to {@code defaultWake} otherwise.
     */
    public boolean isWakeKey(int keyCode, boolean defaultWake) {
        final Boolean override = getWakeKeyOverride(keyCode);
        return override != null ? override : defaultWake;
    }

    /**
     * Notifies the hook of default display interactive state transitions.
     * Turns off button/keyboard backlights and cancels pending timeouts immediately on sleep.
     */
    public void onInteractiveChanged(boolean interactive) {
        if (!mSystemReady || !hasButtonOrKeyboardBacklight()) {
            return;
        }
        final Handler handler;
        synchronized (mLock) {
            if (mInteractive == interactive) {
                return;
            }
            mInteractive = interactive;
            if (!interactive) {
                mButtonsActive = false;
                mKeyboardActive = false;
            } else {
                mButtonsActive = hasButtonBacklight() && !mButtonBacklightOnlyWhenPressed;
                mKeyboardActive = hasKeyboardBacklight();
            }
            handler = mHandler;
        }
        if (handler != null) {
            if (!interactive) {
                handler.removeCallbacks(mTimeoutRunnable);
            }
            scheduleUpdateLights(handler);
        }
    }

    /**
     * Notifies the hook of default display brightness updates for devices whose button or
     * keyboard backlight tracks the screen brightness.
     */
    public void onScreenBrightnessChanged(float brightness) {
        if (!mSystemReady || !hasButtonOrKeyboardBacklight()
                || Float.isNaN(brightness) || brightness < 0.0f) {
            return;
        }
        final float clamped = Math.min(1.0f, brightness);
        final Handler handler;
        synchronized (mLock) {
            if (Math.abs(clamped - mScreenBrightness) < 0.001f) {
                return;
            }
            mScreenBrightness = clamped;
            if (!mInteractive || (!mButtonsActive && !mKeyboardActive)) {
                return;
            }
            if (mButtonBrightness >= 0.0f && mKeyboardBrightness >= 0.0f) {
                return;
            }
            handler = mHandler;
        }
        if (handler != null) {
            scheduleUpdateLights(handler);
        }
    }

    /**
     * Notifies the hook of interactive user activity or hardware button press events.
     *
     * @param isButtonKey {@code true} if triggered by a hardware button/key event, {@code false}
     *                    for touch or other user activity.
     */
    public void onUserActivity(boolean isButtonKey) {
        if (!mSystemReady || !hasButtonOrKeyboardBacklight()) {
            return;
        }
        final Handler handler;
        synchronized (mLock) {
            if (!mInteractive) {
                return;
            }
            boolean changed = false;
            if (hasButtonBacklight() && (isButtonKey || !mButtonBacklightOnlyWhenPressed)) {
                mButtonsActive = true;
                changed = true;
            }
            if (hasKeyboardBacklight()) {
                mKeyboardActive = true;
                changed = true;
            }
            if (!changed) {
                return;
            }
            handler = mHandler;
        }
        if (handler != null) {
            scheduleUpdateLights(handler);
        }
    }

    /**
     * Creates a lightweight {@link DisplayManager.DisplayListener} that forwards default display
     * brightness updates to {@link #onScreenBrightnessChanged(float)}.
     */
    @NonNull
    public DisplayManager.DisplayListener createBrightnessDisplayListener(
            @NonNull DisplayManager displayManager) {
        return new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
            }

            @Override
            public void onDisplayRemoved(int displayId) {
            }

            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    syncInitialScreenBrightness(displayManager);
                }
            }
        };
    }

    private boolean attachShimSettingsIfNeeded() {
        if (mShimSettings != null) {
            return true;
        }
        final LosHalShimSettingsInternal service =
                LocalServices.getService(LosHalShimSettingsInternal.class);
        if (service == null) {
            return false;
        }
        final boolean shouldRegister;
        synchronized (mLock) {
            if (mShimSettings != null) {
                return true;
            }
            mShimSettings = service;
            shouldRegister = shouldObserveSettingsLocked();
        }
        if (shouldRegister) {
            service.registerListener(mShimSettingsListener);
        }
        return true;
    }

    private void syncInitialScreenBrightness(@NonNull DisplayManager displayManager) {
        final Display display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            return;
        }
        try {
            final BrightnessInfo info = display.getBrightnessInfo();
            if (info != null && !Float.isNaN(info.brightness) && info.brightness >= 0.0f) {
                onScreenBrightnessChanged(info.brightness);
            }
        } catch (SecurityException e) {
            Slog.w(TAG, "Unable to query default display brightness", e);
        }
    }

    private void scheduleUpdateLights(@NonNull Handler handler) {
        handler.removeCallbacks(mUpdateLightsRunnable);
        handler.post(mUpdateLightsRunnable);
    }

    private void applyBacklightsOnHandler() {
        final boolean interactive;
        final boolean buttonsActive;
        final boolean keyboardActive;
        final float buttonLevel;
        final float keyboardLevel;
        final int timeoutMs;
        final LogicalLight buttonsLight;
        final LogicalLight keyboardLight;
        final Handler handler;

        synchronized (mLock) {
            interactive = mInteractive;
            buttonsActive = mButtonsActive;
            keyboardActive = mKeyboardActive;
            buttonLevel = computeEffectiveBrightness(
                    mButtonBrightnessControl, mButtonBrightness, mScreenBrightness);
            keyboardLevel = computeEffectiveBrightness(
                    mKeyboardBrightnessControl, mKeyboardBrightness, mScreenBrightness);
            timeoutMs = mButtonBacklightTimeoutMs;
            buttonsLight = mButtonsLight;
            keyboardLight = mKeyboardLight;
            handler = mHandler;
        }

        if (handler != null) {
            handler.removeCallbacks(mTimeoutRunnable);
        }

        boolean anyLightOn = false;
        if (buttonsLight != null) {
            if (interactive && buttonsActive && buttonLevel > 0.0f) {
                buttonsLight.setBrightness(buttonLevel);
                anyLightOn = true;
            } else {
                buttonsLight.turnOff();
            }
        }

        if (keyboardLight != null) {
            if (interactive && keyboardActive && keyboardLevel > 0.0f) {
                keyboardLight.setBrightness(keyboardLevel);
                anyLightOn = true;
            } else {
                keyboardLight.turnOff();
            }
        }

        if (anyLightOn && timeoutMs > 0 && handler != null) {
            handler.postDelayed(mTimeoutRunnable, timeoutMs);
        }
    }

    private void handleBacklightTimeoutOnHandler() {
        final LogicalLight buttonsLight;
        final LogicalLight keyboardLight;
        synchronized (mLock) {
            mButtonsActive = false;
            mKeyboardActive = false;
            buttonsLight = mButtonsLight;
            keyboardLight = mKeyboardLight;
        }
        if (buttonsLight != null) {
            buttonsLight.turnOff();
        }
        if (keyboardLight != null) {
            keyboardLight.turnOff();
        }
    }

    @GuardedBy("mLock")
    private boolean shouldObserveSettingsLocked() {
        return hasButtonOrKeyboardBacklight()
                || (mDeviceHardwareKeys & mDeviceHardwareWakeKeys) != 0;
    }

    @GuardedBy("mLock")
    private void registerObserversLocked(
            @NonNull ContentResolver cr, @NonNull ContentObserver observer) {
        if (hasButtonBacklight()) {
            registerSecureObserver(cr, SETTING_BUTTON_BACKLIGHT_TIMEOUT, observer);
            registerSecureObserver(cr, SETTING_BUTTON_BRIGHTNESS, observer);
            registerSecureObserver(cr, SETTING_BUTTON_BACKLIGHT_ONLY_WHEN_PRESSED, observer);
        }
        if (hasKeyboardBacklight()) {
            if (!hasButtonBacklight()) {
                registerSecureObserver(cr, SETTING_BUTTON_BACKLIGHT_TIMEOUT, observer);
            }
            registerSecureObserver(cr, SETTING_KEYBOARD_BRIGHTNESS, observer);
        }

        final int wakeableMask = mDeviceHardwareKeys & mDeviceHardwareWakeKeys;
        if ((wakeableMask & KEY_MASK_HOME) != 0) {
            registerSystemObserver(cr, SETTING_KEY_HOME_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_HOME_WAKE, observer);
        }
        if ((wakeableMask & KEY_MASK_BACK) != 0) {
            registerSystemObserver(cr, SETTING_KEY_BACK_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_BACK_WAKE, observer);
        }
        if ((wakeableMask & KEY_MASK_MENU) != 0) {
            registerSystemObserver(cr, SETTING_KEY_MENU_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_MENU_WAKE, observer);
        }
        if ((wakeableMask & KEY_MASK_ASSIST) != 0) {
            registerSystemObserver(cr, SETTING_KEY_ASSIST_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_ASSIST_WAKE, observer);
        }
        if ((wakeableMask & KEY_MASK_APP_SWITCH) != 0) {
            registerSystemObserver(cr, SETTING_KEY_APP_SWITCH_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_APP_SWITCH_WAKE, observer);
        }
        if ((wakeableMask & KEY_MASK_CAMERA) != 0) {
            registerSystemObserver(cr, SETTING_KEY_CAMERA_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_CAMERA_WAKE, observer);
        }
        if ((wakeableMask & KEY_MASK_VOLUME) != 0) {
            registerSystemObserver(cr, SETTING_KEY_VOLUME_WAKE, observer);
            registerSystemObserver(cr, LINEAGE_KEY_VOLUME_WAKE, observer);
        }
    }

    private static void registerSecureObserver(
            @NonNull ContentResolver cr, @NonNull String key, @NonNull ContentObserver observer) {
        cr.registerContentObserver(
                Settings.Secure.getUriFor(key), false, observer, UserHandle.USER_ALL);
    }

    private static void registerSystemObserver(
            @NonNull ContentResolver cr, @NonNull String key, @NonNull ContentObserver observer) {
        cr.registerContentObserver(
                Settings.System.getUriFor(key), false, observer, UserHandle.USER_ALL);
    }

    private void reloadSettings() {
        attachShimSettingsIfNeeded();

        final Context context;
        final int userId;
        final Handler handler;
        synchronized (mLock) {
            context = mContext;
            userId = mCurrentUserId;
            handler = mHandler;
        }
        if (context == null) {
            return;
        }
        final ContentResolver cr = context.getContentResolver();
        final LosHalShimSettingsInternal shim = mShimSettings;

        final int wakeableMask = mDeviceHardwareKeys & mDeviceHardwareWakeKeys;
        mHomeWakeOverride = (wakeableMask & KEY_MASK_HOME) != 0
                ? readWakeSetting(cr, shim, LINEAGE_KEY_HOME_WAKE, SETTING_KEY_HOME_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;
        mBackWakeOverride = (wakeableMask & KEY_MASK_BACK) != 0
                ? readWakeSetting(cr, shim, LINEAGE_KEY_BACK_WAKE, SETTING_KEY_BACK_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;
        mMenuWakeOverride = (wakeableMask & KEY_MASK_MENU) != 0
                ? readWakeSetting(cr, shim, LINEAGE_KEY_MENU_WAKE, SETTING_KEY_MENU_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;
        mAssistWakeOverride = (wakeableMask & KEY_MASK_ASSIST) != 0
                ? readWakeSetting(
                        cr, shim, LINEAGE_KEY_ASSIST_WAKE, SETTING_KEY_ASSIST_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;
        mAppSwitchWakeOverride = (wakeableMask & KEY_MASK_APP_SWITCH) != 0
                ? readWakeSetting(
                        cr, shim, LINEAGE_KEY_APP_SWITCH_WAKE, SETTING_KEY_APP_SWITCH_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;
        mCameraWakeOverride = (wakeableMask & KEY_MASK_CAMERA) != 0
                ? readWakeSetting(
                        cr, shim, LINEAGE_KEY_CAMERA_WAKE, SETTING_KEY_CAMERA_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;
        mVolumeWakeOverride = (wakeableMask & KEY_MASK_VOLUME) != 0
                ? readWakeSetting(
                        cr, shim, LINEAGE_KEY_VOLUME_WAKE, SETTING_KEY_VOLUME_WAKE, userId)
                : WAKE_OVERRIDE_UNSET;

        if (!hasButtonOrKeyboardBacklight()) {
            return;
        }

        final int timeoutMs = Math.max(0, readSecureIntSetting(
                cr, shim, SETTING_BUTTON_BACKLIGHT_TIMEOUT,
                DEFAULT_BUTTON_BACKLIGHT_TIMEOUT_MS, userId));
        final float buttonBrightness = clampSettingBrightness(
                readSecureFloatSetting(
                        cr, shim, SETTING_BUTTON_BRIGHTNESS, mDefaultButtonBrightness, userId),
                mDefaultButtonBrightness);
        final float keyboardBrightness = clampSettingBrightness(
                readSecureFloatSetting(
                        cr, shim, SETTING_KEYBOARD_BRIGHTNESS, mDefaultKeyboardBrightness, userId),
                mDefaultKeyboardBrightness);
        final boolean onlyWhenPressed = readSecureIntSetting(
                cr, shim, SETTING_BUTTON_BACKLIGHT_ONLY_WHEN_PRESSED, 0, userId) != 0;

        synchronized (mLock) {
            mButtonBacklightTimeoutMs = timeoutMs;
            mButtonBrightness = buttonBrightness;
            mKeyboardBrightness = keyboardBrightness;
            mButtonBacklightOnlyWhenPressed = onlyWhenPressed;
        }

        if (handler != null) {
            scheduleUpdateLights(handler);
        }
    }

    private static int readWakeSetting(
            @NonNull ContentResolver cr,
            @Nullable LosHalShimSettingsInternal shim,
            @NonNull String canonicalKey,
            @NonNull String legacyKey,
            int userId) {
        if (shim != null) {
            if (shim.getString(canonicalKey, userId) != null) {
                return shim.getInt(canonicalKey, WAKE_OVERRIDE_UNSET, userId);
            }
            if (shim.getString(legacyKey, userId) != null) {
                return shim.getInt(legacyKey, WAKE_OVERRIDE_UNSET, userId);
            }
        }
        final int legacyVal = Settings.System.getIntForUser(
                cr, legacyKey, WAKE_OVERRIDE_UNSET, userId);
        if (legacyVal != WAKE_OVERRIDE_UNSET) {
            return legacyVal;
        }
        return Settings.System.getIntForUser(cr, canonicalKey, WAKE_OVERRIDE_UNSET, userId);
    }

    private static int readSecureIntSetting(
            @NonNull ContentResolver cr,
            @Nullable LosHalShimSettingsInternal shim,
            @NonNull String key,
            int def,
            int userId) {
        if (shim != null) {
            final String secureKey = SECURE_PREFIX + key;
            if (shim.getString(secureKey, userId) != null) {
                return shim.getInt(secureKey, def, userId);
            }
            if (shim.getString(key, userId) != null) {
                return shim.getInt(key, def, userId);
            }
        }
        return Settings.Secure.getIntForUser(cr, key, def, userId);
    }

    private static float readSecureFloatSetting(
            @NonNull ContentResolver cr,
            @Nullable LosHalShimSettingsInternal shim,
            @NonNull String key,
            float def,
            int userId) {
        if (shim != null) {
            final String secureKey = SECURE_PREFIX + key;
            if (shim.getString(secureKey, userId) != null) {
                return shim.getFloat(secureKey, def, userId);
            }
            if (shim.getString(key, userId) != null) {
                return shim.getFloat(key, def, userId);
            }
        }
        return Settings.Secure.getFloatForUser(cr, key, def, userId);
    }

    @NonNull
    private static String stripScopePrefix(@NonNull String key) {
        if (key.startsWith(SECURE_PREFIX)) {
            return key.substring(SECURE_PREFIX.length());
        }
        if (key.startsWith(GLOBAL_PREFIX)) {
            return key.substring(GLOBAL_PREFIX.length());
        }
        return key;
    }

    private static boolean isRelevantSettingKey(@NonNull String key) {
        return SETTING_BUTTON_BACKLIGHT_TIMEOUT.equals(key)
                || SETTING_BUTTON_BRIGHTNESS.equals(key)
                || SETTING_KEYBOARD_BRIGHTNESS.equals(key)
                || SETTING_BUTTON_BACKLIGHT_ONLY_WHEN_PRESSED.equals(key)
                || key.endsWith("_wake_screen");
    }

    private int keyCodeToHardwareMask(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_HOME:
                return KEY_MASK_HOME;
            case KeyEvent.KEYCODE_BACK:
                return KEY_MASK_BACK;
            case KeyEvent.KEYCODE_MENU:
                return KEY_MASK_MENU;
            case KeyEvent.KEYCODE_ASSIST:
            case KeyEvent.KEYCODE_SEARCH:
                return KEY_MASK_ASSIST;
            case KeyEvent.KEYCODE_APP_SWITCH:
                return KEY_MASK_APP_SWITCH;
            case KeyEvent.KEYCODE_CAMERA:
                return KEY_MASK_CAMERA;
            case KeyEvent.KEYCODE_FOCUS:
                return mSingleStageCameraKey ? 0 : KEY_MASK_CAMERA;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                return KEY_MASK_VOLUME;
            default:
                return 0;
        }
    }

    private int getWakeOverrideValue(int mask) {
        switch (mask) {
            case KEY_MASK_HOME:
                return mHomeWakeOverride;
            case KEY_MASK_BACK:
                return mBackWakeOverride;
            case KEY_MASK_MENU:
                return mMenuWakeOverride;
            case KEY_MASK_ASSIST:
                return mAssistWakeOverride;
            case KEY_MASK_APP_SWITCH:
                return mAppSwitchWakeOverride;
            case KEY_MASK_CAMERA:
                return mCameraWakeOverride;
            case KEY_MASK_VOLUME:
                return mVolumeWakeOverride;
            default:
                return WAKE_OVERRIDE_UNSET;
        }
    }

    private static float clampSettingBrightness(float value, float fallback) {
        if (Float.isNaN(value)) {
            return fallback;
        }
        if (value < 0.0f) {
            return BRIGHTNESS_FOLLOW_SCREEN;
        }
        return Math.min(1.0f, value);
    }

    private static float computeEffectiveBrightness(
            int controlMode, float settingBrightness, float screenBrightness) {
        if (controlMode <= BRIGHTNESS_CONTROL_NONE) {
            return 0.0f;
        }
        if (settingBrightness == 0.0f) {
            return 0.0f;
        }
        if (controlMode == BRIGHTNESS_CONTROL_ON_OFF) {
            return 1.0f;
        }
        if (settingBrightness < 0.0f) {
            return Math.max(0.0f, Math.min(1.0f, screenBrightness));
        }
        return Math.max(0.0f, Math.min(1.0f, settingBrightness));
    }
}
