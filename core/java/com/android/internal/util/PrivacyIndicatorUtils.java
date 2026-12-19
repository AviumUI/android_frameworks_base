/*
 * Copyright (C) 2020 The Android Open Source Project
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

package com.android.internal.util;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.telecom.InCallService;
import android.telecom.TelecomManager;
import android.util.LruCache;
import android.view.inputmethod.InputMethod;

import java.util.List;

/**
 * Shared policy for the SystemUI privacy indicators and their usage dialog.
 * @hide
 */
public final class PrivacyIndicatorUtils {
    public static final String SHOW_SYSTEM_APPS = "privacy_indicator_show_system_apps";

    private static final String TELECOM_PACKAGE_NAME = "com.android.server.telecom";
    private static final int MATCH_DIRECT_BOOT_FLAGS =
            PackageManager.MATCH_DIRECT_BOOT_AWARE
                    | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
    private static final int BROWSER_MATCH_FLAGS =
            PackageManager.MATCH_ALL
                    | PackageManager.MATCH_DEFAULT_ONLY
                    | MATCH_DIRECT_BOOT_FLAGS;
    private static final int INCALL_SERVICE_MATCH_FLAGS =
            PackageManager.GET_META_DATA | MATCH_DIRECT_BOOT_FLAGS;
    private static final long ALWAYS_SHOWN_CACHE_TTL_MS = 30_000L;
    private static final int ALWAYS_SHOWN_CACHE_MAX_SIZE = 128;

    private static final class CacheEntry {
        final boolean value;
        final long expiresAtElapsedMs;

        CacheEntry(boolean value, long expiresAtElapsedMs) {
            this.value = value;
            this.expiresAtElapsedMs = expiresAtElapsedMs;
        }
    }

    private static final LruCache<String, CacheEntry> sAlwaysShownCache =
            new LruCache<>(ALWAYS_SHOWN_CACHE_MAX_SIZE);

    private PrivacyIndicatorUtils() {}

    public static boolean showSystemApps(Context context) {
        try {
            return Settings.System.getIntForUser(context.getContentResolver(), SHOW_SYSTEM_APPS,
                    0, UserHandle.USER_CURRENT) == 1;
        } catch (SecurityException e) {
            return Settings.System.getIntForUser(context.getContentResolver(), SHOW_SYSTEM_APPS,
                    0, context.getUserId()) == 1;
        }
    }

    public static boolean shouldShowApplication(Context context, String packageName, int uid) {
        return shouldShowApplication(context, packageName, uid, showSystemApps(context));
    }

    public static boolean shouldShowApplication(
            Context context, String packageName, int uid, boolean showSystemApps) {
        if (showSystemApps || packageName == null) {
            return true;
        }
        final PackageManager pm = context.getPackageManager();
        if (pm == null) {
            return true;
        }
        final int userId = UserHandle.getUserId(uid);
        try {
            final ApplicationInfo info = pm.getApplicationInfoAsUser(packageName, 0, userId);
            if (info == null || (info.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
                return true;
            }
            return isAlwaysShownSystemAppCached(pm, packageName, userId);
        } catch (PackageManager.NameNotFoundException e) {
            // Keep access visible if a package disappears while its app op is being processed.
            return true;
        }
    }

    private static boolean isAlwaysShownSystemAppCached(
            PackageManager pm, String packageName, int userId) {
        final String key = userId + ":" + packageName;
        final long now = SystemClock.elapsedRealtime();
        final CacheEntry cached = sAlwaysShownCache.get(key);
        if (cached != null && now < cached.expiresAtElapsedMs) {
            return cached.value;
        }
        final boolean result = isAlwaysShownSystemApp(pm, packageName, userId);
        sAlwaysShownCache.put(key, new CacheEntry(result, now + ALWAYS_SHOWN_CACHE_TTL_MS));
        return result;
    }

    private static boolean isAlwaysShownSystemApp(
            PackageManager pm, String packageName, int userId) {
        return isPhoneApp(pm, packageName, userId)
                || isCameraApp(pm, packageName, userId)
                || isInputMethodApp(pm, packageName, userId)
                || isBrowserApp(pm, packageName, userId);
    }

    private static boolean isPhoneApp(PackageManager pm, String packageName, int userId) {
        if (TELECOM_PACKAGE_NAME.equals(packageName)) {
            return true;
        }
        return hasActivity(pm,
                new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", "", null))
                        .setPackage(packageName),
                userId)
                || hasActivity(pm,
                        new Intent(Intent.ACTION_DIAL).setPackage(packageName),
                        userId)
                || hasUiInCallService(pm, packageName, userId);
    }

    private static boolean isCameraApp(PackageManager pm, String packageName, int userId) {
        return hasActivity(pm,
                new Intent(MediaStore.ACTION_IMAGE_CAPTURE).setPackage(packageName),
                userId)
                || hasActivity(pm,
                        new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                                .setPackage(packageName),
                        userId)
                || hasActivity(pm,
                        new Intent(MediaStore.ACTION_VIDEO_CAPTURE).setPackage(packageName),
                        userId)
                || hasActivity(pm,
                        new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA)
                                .setPackage(packageName),
                        userId);
    }

    private static boolean isInputMethodApp(PackageManager pm, String packageName, int userId) {
        final List<ResolveInfo> resolved = pm.queryIntentServicesAsUser(
                new Intent(InputMethod.SERVICE_INTERFACE).setPackage(packageName),
                MATCH_DIRECT_BOOT_FLAGS,
                userId);
        if (resolved == null) {
            return false;
        }
        for (int i = 0; i < resolved.size(); i++) {
            final ResolveInfo info = resolved.get(i);
            if (info != null && info.serviceInfo != null && info.serviceInfo.exported
                    && Manifest.permission.BIND_INPUT_METHOD.equals(info.serviceInfo.permission)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBrowserApp(PackageManager pm, String packageName, int userId) {
        return hasAllWebDataUriActivity(pm,
                new Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .setPackage(packageName),
                userId)
                || hasAllWebDataUriActivity(pm,
                        new Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null))
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                                .setPackage(packageName),
                        userId)
                || hasActivity(pm,
                        new Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_APP_BROWSER)
                                .setPackage(packageName),
                        userId);
    }

    private static boolean hasActivity(PackageManager pm, Intent intent, int userId) {
        final List<ResolveInfo> resolved = pm.queryIntentActivitiesAsUser(
                intent, MATCH_DIRECT_BOOT_FLAGS, userId);
        if (resolved == null) {
            return false;
        }
        for (int i = 0; i < resolved.size(); i++) {
            final ResolveInfo info = resolved.get(i);
            if (info != null && info.activityInfo != null && info.activityInfo.exported) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasUiInCallService(PackageManager pm, String packageName, int userId) {
        final List<ResolveInfo> resolved = pm.queryIntentServicesAsUser(
                new Intent(InCallService.SERVICE_INTERFACE).setPackage(packageName),
                INCALL_SERVICE_MATCH_FLAGS,
                userId);
        if (resolved == null) {
            return false;
        }
        for (int i = 0; i < resolved.size(); i++) {
            final ResolveInfo info = resolved.get(i);
            if (info != null && info.serviceInfo != null && info.serviceInfo.exported
                    && Manifest.permission.BIND_INCALL_SERVICE.equals(info.serviceInfo.permission)
                    && info.serviceInfo.metaData != null
                    && info.serviceInfo.metaData.getBoolean(
                            TelecomManager.METADATA_IN_CALL_SERVICE_UI)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAllWebDataUriActivity(
            PackageManager pm, Intent intent, int userId) {
        final List<ResolveInfo> resolved = pm.queryIntentActivitiesAsUser(
                intent, BROWSER_MATCH_FLAGS, userId);
        if (resolved == null) {
            return false;
        }
        for (int i = 0; i < resolved.size(); i++) {
            final ResolveInfo info = resolved.get(i);
            if (info != null && info.activityInfo != null && info.activityInfo.exported
                    && info.handleAllWebDataURI) {
                return true;
            }
        }
        return false;
    }
}
