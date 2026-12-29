/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.applist;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.content.ContentProvider;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInfoList;
import android.content.pm.ParceledListSlice;
import android.content.pm.ResolveInfo;
import android.os.Process;
import android.os.UserHandle;
import android.util.ArraySet;

import com.android.server.LocalServices;
import com.android.server.pm.pkg.AndroidPackage;
import com.android.server.pm.pkg.PackageStateInternal;
import com.android.server.pm.pkg.SharedUserApi;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Thin static hook invoked by PackageManager/ActivityManager components for
 * installed app-list access control and LineageOS infrastructure hiding.
 *
 * @hide
 */
public final class AppListAccessHook {

    private static final String LINEAGE_PREFIX = "org.lineageos.";
    private static final String LINEAGE_PLATFORM_PREFIX = "lineageos.";
    private static final String LOS_HAL_SHIM_APEX = "com.avium.loshalshim";
    private static final String LOS_HAL_SHIM_APEX_PREFIX = "com.avium.loshalshim.";
    private static final String LOS_HAL_SHIM_PKG = "org.avium.loshalshim";
    private static final String LOS_HAL_SHIM_PKG_PREFIX = "org.avium.loshalshim.";
    private static final String LINEAGE_SETTINGS_AUTHORITY = "lineagesettings";

    /** LineageOS/LosHalShim infrastructure packages hidden from third-party apps when enabled. */
    private static final Set<String> HIDDEN_LINEAGE_INFRA_PACKAGES = Set.of(
            "lineageos.platform",
            "org.lineageos.lineagesettings",
            "org.lineageos.lineageparts",
            "org.lineageos.setupwizard",
            "org.lineageos.flipflap",
            "org.lineageos.profiles",
            "org.lineageos.settings",
            "org.lineageos.settings.resources",
            "org.lineageos.settingsconfig",
            "org.lineageos.euicc",
            "org.lineageos.backgrounds",
            "org.lineageos.tvcustomizer",
            "org.lineageos.tv.launcher",
            "android.overlay.lineage",
            LOS_HAL_SHIM_APEX,
            LOS_HAL_SHIM_PKG,
            "org.avium.loshalshim.settings"
    );

    /** LineageOS user-facing apps that must always remain visible. */
    private static final Set<String> VISIBLE_LINEAGE_USER_APPS = Set.of(
            "org.lineageos.aperture",
            "org.lineageos.twelve",
            "org.lineageos.glimpse",
            "org.lineageos.recorder",
            "org.lineageos.jelly",
            "org.lineageos.etar",
            "org.lineageos.camelot"
    );

    private static volatile AppListAccessInternal sInternal;

    private AppListAccessHook() {}

    @Nullable
    private static AppListAccessInternal getInternal() {
        AppListAccessInternal internal = sInternal;
        if (internal == null) {
            internal = LocalServices.getService(AppListAccessInternal.class);
            if (internal != null) {
                sInternal = internal;
            }
        }
        return internal;
    }

    public static boolean isLineageHideEnabled() {
        final AppListAccessInternal internal = getInternal();
        return internal == null || internal.isLineageHideEnabled();
    }

    public static boolean isHiddenLineageInfraPackage(@Nullable String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        if (HIDDEN_LINEAGE_INFRA_PACKAGES.contains(packageName)) {
            return true;
        }
        if (VISIBLE_LINEAGE_USER_APPS.contains(packageName)) {
            return false;
        }
        if (packageName.startsWith(LINEAGE_PREFIX)
                || packageName.startsWith(LINEAGE_PLATFORM_PREFIX)
                || packageName.startsWith(LOS_HAL_SHIM_APEX_PREFIX)
                || packageName.startsWith(LOS_HAL_SHIM_PKG_PREFIX)) {
            return true;
        }
        final String lower = packageName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".overlay.lineage") || lower.contains(".overlay.lineage.");
    }

    public static boolean isHiddenLineageFeature(@Nullable String featureName) {
        if (featureName == null || featureName.isEmpty()) {
            return false;
        }
        return featureName.startsWith(LINEAGE_PREFIX)
                || featureName.startsWith(LINEAGE_PLATFORM_PREFIX)
                || featureName.startsWith(LOS_HAL_SHIM_PKG_PREFIX)
                || featureName.startsWith(LOS_HAL_SHIM_APEX_PREFIX);
    }

    public static boolean isHiddenLineageSharedLibrary(@Nullable String libName) {
        if (libName == null || libName.isEmpty()) {
            return false;
        }
        return libName.startsWith(LINEAGE_PREFIX)
                || libName.startsWith(LINEAGE_PLATFORM_PREFIX)
                || LOS_HAL_SHIM_PKG.equals(libName)
                || LOS_HAL_SHIM_APEX.equals(libName)
                || libName.startsWith(LOS_HAL_SHIM_PKG_PREFIX)
                || libName.startsWith(LOS_HAL_SHIM_APEX_PREFIX);
    }

    public static boolean isHiddenLineageAuthority(@Nullable String authority) {
        if (authority == null || authority.isEmpty()) {
            return false;
        }
        return LINEAGE_SETTINGS_AUTHORITY.equals(
                ContentProvider.getAuthorityWithoutUserId(authority));
    }

    public static boolean isSystemOrPrivilegedOrPlatform(@Nullable PackageStateInternal ps) {
        if (ps == null) {
            return false;
        }
        if (ps.isSystem() || ps.isUpdatedSystemApp() || ps.isPrivileged()) {
            return true;
        }
        final AndroidPackage pkg = ps.getPkg();
        return pkg != null && pkg.isSignedWithPlatformKey();
    }

    public static boolean shouldHideLineageFromUid(int callingUid) {
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        if (!isLineageHideEnabled()) {
            return false;
        }
        final AppListAccessInternal internal = getInternal();
        return internal != null && internal.isThirdPartyCaller(callingUid);
    }

    public static boolean shouldHideLineageFeature(@Nullable String featureName, int callingUid) {
        return isHiddenLineageFeature(featureName) && shouldHideLineageFromUid(callingUid);
    }

    public static boolean shouldHideLineageAuthority(@Nullable String authority, int callingUid) {
        return isHiddenLineageAuthority(authority) && shouldHideLineageFromUid(callingUid);
    }

    /**
     * Fast-path AppsFilter check invoked after self/non-app caller short-circuit and BEFORE
     * the {@code targetPkgSetting.getAppId() < FIRST_APPLICATION_UID} short-circuit so
     * system-UID LineageOS packages (e.g. {@code lineageos.platform}) are also hidden.
     */
    public static boolean shouldHideLineageInfraInAppsFilter(
            int callingUid,
            @Nullable Object callingSetting,
            @Nullable PackageStateInternal targetPkgSetting) {
        if (targetPkgSetting == null) {
            return false;
        }
        if (!isHiddenLineageInfraPackage(targetPkgSetting.getPackageName())) {
            return false;
        }
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        if (!isLineageHideEnabled()) {
            return false;
        }
        if (callingSetting instanceof PackageStateInternal) {
            return !isSystemOrPrivilegedOrPlatform((PackageStateInternal) callingSetting);
        }
        if (callingSetting instanceof SharedUserApi) {
            final SharedUserApi su = (SharedUserApi) callingSetting;
            if (su.isPrivileged()) {
                return false;
            }
            final ArraySet<? extends PackageStateInternal> states = su.getPackageStates();
            if (states != null) {
                for (int i = 0; i < states.size(); i++) {
                    if (isSystemOrPrivilegedOrPlatform(states.valueAt(i))) {
                        return false;
                    }
                }
            }
            return true;
        }
        final AppListAccessInternal internal = getInternal();
        return internal != null && internal.isThirdPartyCaller(callingUid);
    }

    /**
     * Returns true ONLY for broad launcher enumeration intents (ACTION_MAIN +
     * CATEGORY_LAUNCHER / CATEGORY_LEANBACK_LAUNCHER) with no explicit component, package,
     * data, or MIME type. Never matches ACTION_VIEW, ACTION_SEND, or link/media intents.
     */
    public static boolean isBroadLauncherQuery(@Nullable Intent intent) {
        if (intent == null) {
            return false;
        }
        if (!Intent.ACTION_MAIN.equals(intent.getAction())) {
            return false;
        }
        if (intent.getComponent() != null
                || intent.getPackage() != null
                || intent.getData() != null
                || intent.getType() != null) {
            return false;
        }
        return intent.hasCategory(Intent.CATEGORY_LAUNCHER)
                || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
    }

    @NonNull
    public static PackageInfoList filterInstalledPackages(
            @NonNull PackageInfoList list,
            int callingUid,
            @UserIdInt int userId) {
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return list;
        }
        final AppListAccessInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        final ParceledListSlice<PackageInfo> filtered =
                internal.filterInstalledPackages(list, callingUid, userId);
        if (filtered == list) {
            return list;
        }
        if (filtered instanceof PackageInfoList) {
            return (PackageInfoList) filtered;
        }
        return new PackageInfoList(filtered.getList());
    }

    @NonNull
    public static ParceledListSlice<PackageInfo> filterInstalledPackages(
            @NonNull ParceledListSlice<PackageInfo> list,
            int callingUid,
            @UserIdInt int userId) {
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return list;
        }
        final AppListAccessInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.filterInstalledPackages(list, callingUid, userId);
    }

    @NonNull
    public static List<ApplicationInfo> filterInstalledApplications(
            @NonNull List<ApplicationInfo> list,
            int callingUid,
            @UserIdInt int userId) {
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return list;
        }
        final AppListAccessInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.filterInstalledApplications(list, callingUid, userId);
    }

    @NonNull
    public static List<PackageInfo> filterPackagesHoldingPermissions(
            @NonNull List<PackageInfo> list,
            int callingUid,
            @UserIdInt int userId) {
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return list;
        }
        final AppListAccessInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.filterPackagesHoldingPermissions(list, callingUid, userId);
    }

    @NonNull
    public static List<ResolveInfo> filterLauncherActivities(
            @NonNull List<ResolveInfo> list,
            int callingUid,
            @UserIdInt int userId) {
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return list;
        }
        final AppListAccessInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.filterLauncherActivities(list, callingUid, userId);
    }
}
