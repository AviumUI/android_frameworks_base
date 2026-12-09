/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.autostart;

import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.content.pm.ApplicationInfo;

/**
 * Local in-process interface for lock-safe autostart policy checks inside {@code system_server}.
 *
 * @hide
 */
public abstract class AutostartManagerInternal {

    /**
     * Returns {@code true} if delivery of the given boot broadcast should be skipped for
     * {@code packageName} in {@code userId}. Implementations must be fast, lock-safe (no IPC),
     * and fail-open (return {@code false}) on any protected package or unexpected error.
     */
    public abstract boolean shouldBlockBootBroadcast(
            @Nullable String action,
            @Nullable String packageName,
            int uid,
            @UserIdInt int userId,
            @Nullable ApplicationInfo appInfo);

    /**
     * Returns {@code true} if {@code packageName} is a system, core, or critical active package
     * that must never be blocked from receiving boot broadcasts.
     */
    public abstract boolean isPackageProtected(
            @Nullable String packageName,
            int uid,
            @UserIdInt int userId,
            @Nullable ApplicationInfo appInfo);
}
