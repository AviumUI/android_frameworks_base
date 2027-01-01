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

package org.avium.internal.loshalshim;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.res.ApkAssets;
import android.content.res.Resources;
import android.ravenwood.annotation.RavenwoodKeepWholeClass;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Minimal-invasion framework hooks for Avium LosHalShim ({@code org.avium.loshalshim.res})
 * resource loading, transparent LineageOS RRO target aliasing, and decoupled runtime
 * configuration lookups.
 *
 * @hide
 */
@RavenwoodKeepWholeClass
public final class LosHalShimFrameworkHooks {

    /** Directory inside the LosHalShim APEX containing the LosHalShimRes APK subdirectory. */
    private static final String LOSHALSHIM_APP_DIR = "/apex/com.avium.loshalshim/app";
    private static final String LOSHALSHIM_DIR_NAME = "LosHalShimRes";
    private static final String LOSHALSHIM_DIR_PREFIX = "LosHalShimRes@";
    private static final String LOSHALSHIM_APK_NAME = "LosHalShimRes.apk";

    /** Default unversioned path to the LosHalShim framework resource APK inside the APEX. */
    public static final String LOSHALSHIM_APK_PATH =
            LOSHALSHIM_APP_DIR + "/" + LOSHALSHIM_DIR_NAME + "/" + LOSHALSHIM_APK_NAME;

    private static volatile String sResolvedApkPath;

    /** Runtime package name of the LosHalShim framework resource APK. */
    public static final String LOSHALSHIM_PACKAGE_NAME = "org.avium.loshalshim.res";

    /** Legacy LineageOS SDK overlay target package name transparently aliased to LosHalShim. */
    private static final String LEGACY_LINEAGE_TARGET_PACKAGE = "lineageos.platform";

    private LosHalShimFrameworkHooks() {
    }

    /**
     * Transparently aliases overlays declaring {@code android:targetPackage="lineageos.platform"}
     * to {@link #LOSHALSHIM_PACKAGE_NAME}.
     */
    @Nullable
    public static String resolveOverlayTargetPackage(@Nullable String targetPackage) {
        if (LEGACY_LINEAGE_TARGET_PACKAGE.equals(targetPackage)) {
            return LOSHALSHIM_PACKAGE_NAME;
        }
        return targetPackage;
    }

    /**
     * Returns {@code true} if the given target package name is the LosHalShim framework resource
     * package whose immutable RRO idmaps are created in Zygote.
     */
    public static boolean isLosHalShimTargetPackage(@Nullable String targetPackage) {
        return LOSHALSHIM_PACKAGE_NAME.equals(targetPackage);
    }

    /**
     * Resolves the mounted {@code LosHalShimRes.apk} path inside {@code /apex/com.avium.loshalshim},
     * supporting both unversioned ({@code LosHalShimRes/}) and Soong build-stamped
     * ({@code LosHalShimRes@<BUILD_ID>/}) APEX app directories.
     */
    @Nullable
    public static String resolveLosHalShimApkPath() {
        final String cached = sResolvedApkPath;
        if (cached != null && new File(cached).isFile()) {
            return cached;
        }
        final File direct = new File(LOSHALSHIM_APK_PATH);
        if (direct.isFile()) {
            sResolvedApkPath = LOSHALSHIM_APK_PATH;
            return LOSHALSHIM_APK_PATH;
        }
        final File appDir = new File(LOSHALSHIM_APP_DIR);
        final File[] entries = appDir.listFiles();
        if (entries != null) {
            for (File entry : entries) {
                if (!entry.isDirectory()) {
                    continue;
                }
                final String name = entry.getName();
                if (LOSHALSHIM_DIR_NAME.equals(name) || name.startsWith(LOSHALSHIM_DIR_PREFIX)) {
                    final File apk = new File(entry, LOSHALSHIM_APK_NAME);
                    if (apk.isFile()) {
                        final String resolved = apk.getAbsolutePath();
                        sResolvedApkPath = resolved;
                        return resolved;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Appends the mounted {@code LosHalShimRes.apk} to Zygote's system {@link ApkAssets} list.
     */
    public static void maybeLoadSystemApkAssets(@NonNull List<ApkAssets> apkAssets)
            throws IOException {
        final String apkPath = resolveLosHalShimApkPath();
        if (apkPath != null) {
            apkAssets.add(ApkAssets.loadFromPath(apkPath, ApkAssets.PROPERTY_SYSTEM));
        }
    }

    /**
     * Registers the mounted {@code LosHalShimRes.apk} as an immutable framework idmap target in
     * Zygote when the APK is present.
     */
    public static void addZygoteFrameworkTargets(@NonNull Map<String, String> targets) {
        final String apkPath = resolveLosHalShimApkPath();
        if (apkPath != null) {
            targets.put(apkPath, LOSHALSHIM_PACKAGE_NAME);
        }
    }

    /**
     * Resolves a boolean resource from {@link #LOSHALSHIM_PACKAGE_NAME} without a compile-time
     * R-class dependency, falling back to {@code defaultValue} if the resource is unavailable.
     */
    public static boolean getBoolean(
            @NonNull Resources res, @NonNull String name, boolean defaultValue) {
        final int resId = res.getIdentifier(name, "bool", LOSHALSHIM_PACKAGE_NAME);
        return resId != 0 ? res.getBoolean(resId) : defaultValue;
    }

    /**
     * Resolves an integer resource from {@link #LOSHALSHIM_PACKAGE_NAME} without a compile-time
     * R-class dependency, falling back to {@code defaultValue} if the resource is unavailable.
     */
    public static int getInteger(
            @NonNull Resources res, @NonNull String name, int defaultValue) {
        final int resId = res.getIdentifier(name, "integer", LOSHALSHIM_PACKAGE_NAME);
        if (resId == 0) {
            return defaultValue;
        }
        try {
            return res.getInteger(resId);
        } catch (Resources.NotFoundException e) {
            return defaultValue;
        }
    }

    /**
     * Resolves a float ({@code dimen}) resource from {@link #LOSHALSHIM_PACKAGE_NAME} without a
     * compile-time R-class dependency, falling back to {@code defaultValue} if unavailable.
     */
    public static float getFloat(
            @NonNull Resources res, @NonNull String name, float defaultValue) {
        final int resId = res.getIdentifier(name, "dimen", LOSHALSHIM_PACKAGE_NAME);
        if (resId == 0) {
            return defaultValue;
        }
        try {
            return res.getFloat(resId);
        } catch (Resources.NotFoundException e) {
            return defaultValue;
        }
    }

    /**
     * Resolves a string-array resource from {@link #LOSHALSHIM_PACKAGE_NAME} without a
     * compile-time R-class dependency, returning {@code null} if unavailable.
     */
    @Nullable
    public static String[] getStringArray(@NonNull Resources res, @NonNull String name) {
        final int resId = res.getIdentifier(name, "array", LOSHALSHIM_PACKAGE_NAME);
        return resId != 0 ? res.getStringArray(resId) : null;
    }
}
