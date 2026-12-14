/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.clipboard;

import android.annotation.Nullable;
import android.annotation.UserIdInt;

/**
 * Local in-process interface invoked by {@link ClipboardAccessHook} inside {@code system_server}.
 *
 * @hide
 */
public abstract class ClipboardAccessInternal {

    /**
     * Evaluates clipboard read/write access for {@code callingPackage} in {@code userId},
     * logs the access when {@code shouldNoteOp} is true, displays status toast for managed apps,
     * and launches the AviumPermission approval dialog if undecided.
     */
    public abstract boolean checkClipboardAccess(
            int appOp,
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId,
            boolean shouldNoteOp,
            boolean isFocused);

    /**
     * Returns {@code true} when Avium clipboard management already displays a status toast
     * for this package so AOSP's duplicate clipboard paste toast should be suppressed.
     */
    public abstract boolean shouldSuppressAospNotification(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId);
}
