/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.autostart;

import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.content.Intent;
import android.content.pm.ApplicationInfo;

import com.android.server.LocalServices;

/**
 * Thin static hook invoked by {@code BroadcastSkipPolicy} so autostart enforcement logic
 * remains isolated from AOSP ActivityManager code.
 *
 * @hide
 */
public final class AutostartBroadcastHook {

    private static volatile AutostartManagerInternal sInternal;

    private AutostartBroadcastHook() {}

    @Nullable
    public static String getSkipReason(
            @Nullable Intent intent,
            @Nullable String packageName,
            int uid,
            @UserIdInt int userId,
            @Nullable ApplicationInfo appInfo) {
        if (intent == null || packageName == null) {
            return null;
        }
        final String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return null;
        }
        AutostartManagerInternal internal = sInternal;
        if (internal == null) {
            internal = LocalServices.getService(AutostartManagerInternal.class);
            if (internal == null) {
                return null;
            }
            sInternal = internal;
        }
        if (internal.shouldBlockBootBroadcast(action, packageName, uid, userId, appInfo)) {
            return "Avium autostart blocked: skipping " + action + " for " + packageName
                    + " (uid=" + uid + ", u" + userId + ")";
        }
        return null;
    }
}
