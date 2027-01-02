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

import com.android.server.LocalServices;

import java.util.List;

/**
 * Minimal static hook invoked by {@code ComputerEngine} for per-user GMS package hiding.
 * Delegates to {@link GmsManagerInternal} registered by {@code services.avium} so
 * {@code services.core} has zero dependency on Avium service implementations.
 *
 * @hide
 */
public final class GmsManagerHook {

    private static volatile GmsManagerInternal sInternal;

    private GmsManagerHook() {}

    @Nullable
    private static GmsManagerInternal getInternal() {
        GmsManagerInternal internal = sInternal;
        if (internal == null) {
            internal = LocalServices.getService(GmsManagerInternal.class);
            if (internal != null) {
                sInternal = internal;
            }
        }
        return internal;
    }

    public static boolean shouldHide(@UserIdInt int userId, @Nullable String packageName) {
        if (packageName == null) {
            return false;
        }
        final GmsManagerInternal internal = getInternal();
        if (internal == null) {
            return false;
        }
        return internal.shouldHide(userId, packageName);
    }

    @NonNull
    public static PackageInfoList recreatePackageList(
            @UserIdInt int userId, @NonNull PackageInfoList list) {
        final GmsManagerInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.recreatePackageList(userId, list);
    }

    @NonNull
    public static ParceledListSlice<PackageInfo> recreatePackageList(
            @UserIdInt int userId, @NonNull ParceledListSlice<PackageInfo> list) {
        final GmsManagerInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.recreatePackageList(userId, list);
    }

    @NonNull
    public static List<ApplicationInfo> recreateApplicationList(
            @UserIdInt int userId, @NonNull List<ApplicationInfo> list) {
        final GmsManagerInternal internal = getInternal();
        if (internal == null) {
            return list;
        }
        return internal.recreateApplicationList(userId, list);
    }
}
