/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.applist;

import android.annotation.NonNull;
import android.annotation.UserIdInt;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ParceledListSlice;
import android.content.pm.ResolveInfo;

import java.util.List;

/**
 * Local in-process interface invoked by {@link AppListAccessHook} inside {@code system_server}.
 *
 * @hide
 */
public abstract class AppListAccessInternal {

    /** Returns true if LineageOS infrastructure hiding is currently enabled. */
    public abstract boolean isLineageHideEnabled();

    /** Returns true if callingUid belongs to a non-system, non-privileged third-party app. */
    public abstract boolean isThirdPartyCaller(int callingUid);

    /** Filters bulk {@code getInstalledPackages} results and records attempts. */
    @NonNull
    public abstract ParceledListSlice<PackageInfo> filterInstalledPackages(
            @NonNull ParceledListSlice<PackageInfo> list,
            int callingUid,
            @UserIdInt int userId);

    /** Filters bulk {@code getInstalledApplications} results and records attempts. */
    @NonNull
    public abstract List<ApplicationInfo> filterInstalledApplications(
            @NonNull List<ApplicationInfo> list,
            int callingUid,
            @UserIdInt int userId);

    /** Filters bulk {@code getPackagesHoldingPermissions} results and records attempts. */
    @NonNull
    public abstract List<PackageInfo> filterPackagesHoldingPermissions(
            @NonNull List<PackageInfo> list,
            int callingUid,
            @UserIdInt int userId);

    /** Filters broad launcher {@code queryIntentActivities} results and records attempts. */
    @NonNull
    public abstract List<ResolveInfo> filterLauncherActivities(
            @NonNull List<ResolveInfo> list,
            int callingUid,
            @UserIdInt int userId);
}
