/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.gms;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInfoList;
import android.content.pm.ParceledListSlice;

import java.util.List;

/**
 * Local in-process interface invoked by {@link GmsManagerHook} inside {@code system_server}.
 * Implemented by {@code ink.kaleidoscope.server.GmsManagerService} in {@code services.avium}.
 *
 * @hide
 */
public abstract class GmsManagerInternal {

    /** Neither GMS APEX nor legacy GMS is present. */
    public static final int MODE_NONE = 0;
    /** Only v1 GMS APEX stub(s) are installed; no active GMS payload. */
    public static final int MODE_STUB = 1;
    /** Active org.avium.gms.core APEX payload, org.avium.gms.apps absent or stub. */
    public static final int MODE_APEX_CORE_ONLY = 2;
    /** Active org.avium.gms.core and org.avium.gms.apps APEX payloads. */
    public static final int MODE_APEX_FULL = 3;
    /** Traditional built-in GMS APKs on /product or /system_ext (non-APEX). */
    public static final int MODE_LEGACY = 4;

    /** Returns the currently detected GMS deployment mode. */
    public abstract int getDeploymentMode();

    /** Returns true if {@code packageName} should be hidden for {@code userId}. */
    public abstract boolean shouldHide(@UserIdInt int userId, @Nullable String packageName);

    /** Filters GMS packages from {@code getInstalledPackages} results for {@code userId}. */
    @NonNull
    public abstract PackageInfoList recreatePackageList(
            @UserIdInt int userId, @NonNull PackageInfoList list);

    /** Filters GMS packages from {@link ParceledListSlice} package results for {@code userId}. */
    @NonNull
    public abstract ParceledListSlice<PackageInfo> recreatePackageList(
            @UserIdInt int userId, @NonNull ParceledListSlice<PackageInfo> list);

    /** Filters GMS packages from {@code getInstalledApplications} results for {@code userId}. */
    @NonNull
    public abstract List<ApplicationInfo> recreateApplicationList(
            @UserIdInt int userId, @NonNull List<ApplicationInfo> list);
}
