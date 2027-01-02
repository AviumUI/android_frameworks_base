/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.clipboard;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;

import java.util.function.BooleanSupplier;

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

    /**
     * Returns {@code true} when a clipboard write from {@code callingPackage} was blocked
     * because an approval prompt is currently pending for the user.
     */
    public abstract boolean isWritePendingApproval(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId);

    /**
     * Stashes a pending clipboard write commit action to be replayed if the user approves
     * clipboard write access for {@code callingPackage}.
     */
    public abstract void stashPendingWrite(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId,
            @NonNull BooleanSupplier commitAction);
}
