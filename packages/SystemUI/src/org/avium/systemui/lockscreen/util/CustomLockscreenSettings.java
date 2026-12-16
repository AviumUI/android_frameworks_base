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

package org.avium.systemui.lockscreen.util;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Per-user lockscreen configuration, committed as a single Settings Provider value. */
public final class CustomLockscreenSettings {
    public static final String CONFIG = "avium_custom_lockscreen_config";
    private static final String TAG = "AVIUM_LOCKSCREEN";

    private static final Object sLock = new Object();
    private static final ExecutorService sBgExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CustomLockscreenSettings");
        t.setDaemon(true);
        return t;
    });

    private static volatile ContentResolver sResolver;
    private static volatile int sUserId = UserHandle.USER_SYSTEM;
    private static volatile String sRawConfig;
    private static volatile JSONObject sConfig = new JSONObject();

    private CustomLockscreenSettings() {}

    /** Initialize before constructing SystemUI's dependency graph. */
    public static void initialize(Context context) {
        final ContentResolver resolver = context.getApplicationContext() != null
                ? context.getApplicationContext().getContentResolver()
                : context.getContentResolver();
        final int currentUser = ActivityManager.getCurrentUser();
        synchronized (sLock) {
            sResolver = resolver;
            sUserId = currentUser;
            sRawConfig = null;
            sConfig = new JSONObject();
        }
        // Populate cache immediately from Settings, moving legacy write migration off main thread.
        refreshInternal(currentUser, /* migrateAsync= */ true);
    }

    /** Switch users without reusing the previous user's cached appearance. */
    public static void setUserId(int userId) {
        synchronized (sLock) {
            sUserId = userId;
            sRawConfig = null;
            sConfig = new JSONObject();
        }
        refreshInternal(userId, /* migrateAsync= */ true);
    }

    /** Refreshes the cached configuration from Settings Provider. Call from a background thread. */
    public static String refresh() {
        return refreshInternal(sUserId, /* migrateAsync= */ false);
    }

    /** Invalidates the cached snapshot and reloads from Settings Provider. */
    public static void invalidateCache() {
        synchronized (sLock) {
            sRawConfig = null;
        }
        refresh();
    }

    /** Returns the last raw JSON string loaded into the cache. */
    public static String getRawConfig() {
        return sRawConfig;
    }

    /** Clears theme_zip_path in Settings after a WebView theme zip has been imported. */
    public static void clearThemeZipPath() {
        final ContentResolver resolver = sResolver;
        if (resolver == null) {
            return;
        }
        final int userId = sUserId;
        sBgExecutor.execute(() -> {
            synchronized (sLock) {
                String raw = Settings.Secure.getStringForUser(resolver, CONFIG, userId);
                if (raw == null || raw.isEmpty()) {
                    return;
                }
                try {
                    JSONObject obj = new JSONObject(raw);
                    if (!obj.has("theme_zip_path") || obj.optString("theme_zip_path").isEmpty()) {
                        return;
                    }
                    obj.remove("theme_zip_path");
                    String updated = obj.toString();
                    Settings.Secure.putStringForUser(resolver, CONFIG, updated, userId);
                    if (sUserId == userId) {
                        sRawConfig = updated;
                        sConfig = obj;
                    }
                } catch (JSONException e) {
                    Log.e(TAG, "Unable to clear theme_zip_path", e);
                }
            }
        });
    }

    private static String refreshInternal(int userId, boolean migrateAsync) {
        final ContentResolver resolver = sResolver;
        if (resolver == null) {
            return null;
        }
        String raw = Settings.Secure.getStringForUser(resolver, CONFIG, userId);
        if (raw == null && userId == UserHandle.USER_SYSTEM) {
            JSONObject legacy = buildLegacyConfig();
            String legacyStr = legacy.toString();
            synchronized (sLock) {
                if (sUserId == userId) {
                    sRawConfig = legacyStr;
                    sConfig = legacy;
                }
            }
            Runnable persistLegacy = () -> {
                if (Settings.Secure.getStringForUser(resolver, CONFIG, userId) == null) {
                    Settings.Secure.putStringForUser(resolver, CONFIG, legacyStr, userId);
                }
            };
            if (migrateAsync) {
                sBgExecutor.execute(persistLegacy);
            } else {
                persistLegacy.run();
            }
            return legacyStr;
        }

        synchronized (sLock) {
            if (sUserId != userId) {
                return sRawConfig;
            }
            if (!Objects.equals(raw, sRawConfig)) {
                try {
                    sConfig = raw == null ? new JSONObject() : new JSONObject(raw);
                } catch (JSONException e) {
                    Log.e(TAG, "Invalid lockscreen configuration", e);
                    sConfig = new JSONObject();
                }
                sRawConfig = raw;
            }
            return sRawConfig;
        }
    }

    private static JSONObject buildLegacyConfig() {
        JSONObject legacy = new JSONObject();
        try {
            legacy.put(
                    "enabled",
                    SystemProperties.getBoolean(
                            "persist.avium.customlockscreen.enable", false));
            legacy.put(
                    "type", SystemProperties.getInt("persist.avium.customlockscreen.type", 1));
            for (String name :
                    new String[] {
                        "color",
                        "hour.color",
                        "minute.color",
                        "weekday.color",
                        "month.color",
                        "day.color",
                        "dot.color"
                    }) {
                legacy.put(
                        name.replace('.', '_'),
                        SystemProperties.get("persist.avium.customlockscreen." + name, ""));
            }
            legacy.put(
                    "show_lunar",
                    SystemProperties.getBoolean(
                            "persist.avium.customlockscreen.show_lunar", true));
        } catch (JSONException e) {
            Log.e(TAG, "Unable to migrate lockscreen configuration", e);
        }
        return legacy;
    }

    private static JSONObject config() {
        if (sResolver == null) {
            throw new IllegalStateException("CustomLockscreenSettings has not been initialized");
        }
        return sConfig;
    }

    public static String getThemeZipPath() {
        return config().optString("theme_zip_path");
    }

    public static String getThemeName() {
        return config().optString("theme_name", "custom");
    }

    public static boolean isEnabled() {
        return config().optBoolean("enabled", false);
    }

    public static int getClockType() {
        return config().optInt("type", 1);
    }

    public static String getClockColor() {
        return color("color", "white");
    }

    private static String color(String key, String fallback) {
        String value = config().optString(key, "");
        return value.isEmpty() ? fallback : value;
    }

    public static String getHourColor() {
        return color("hour_color", getClockColor());
    }

    public static String getMinuteColor() {
        return color("minute_color", getClockColor());
    }

    public static String getWeekdayColor() {
        return color("weekday_color", getDayColor());
    }

    public static String getMonthColor() {
        return color("month_color", getDayColor());
    }

    public static String getDayColor() {
        return color("day_color", "white");
    }

    public static String getDotColor() {
        return color("dot_color", "white");
    }

    /** Returns whether individual time colors were saved. */
    public static boolean hasSeparateHourMinuteColors() {
        JSONObject cfg = config();
        return !cfg.optString("hour_color").isEmpty()
                || !cfg.optString("minute_color").isEmpty();
    }

    /** Returns whether lunar dates should be shown in the current locale. */
    public static boolean shouldShowLunar() {
        return config().optBoolean("show_lunar", true)
                && Locale.getDefault().getLanguage().equals(Locale.CHINESE.getLanguage());
    }
}
