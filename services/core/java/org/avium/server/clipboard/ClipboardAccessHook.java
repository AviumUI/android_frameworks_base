/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.clipboard;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;

import com.android.server.LocalServices;

import java.util.function.BooleanSupplier;

/**
 * Thin static hook invoked by {@code ClipboardService} so clipboard permission control
 * and logging stay isolated from AOSP code.
 *
 * @hide
 */
public final class ClipboardAccessHook {

    private static volatile ClipboardAccessInternal sInternal;

    private ClipboardAccessHook() {}

    @Nullable
    private static ClipboardAccessInternal getInternal() {
        ClipboardAccessInternal internal = sInternal;
        if (internal == null) {
            internal = LocalServices.getService(ClipboardAccessInternal.class);
            if (internal != null) {
                sInternal = internal;
            }
        }
        return internal;
    }

    public static boolean checkAccess(
            int appOp,
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId,
            boolean shouldNoteOp,
            boolean isFocused) {
        final ClipboardAccessInternal internal = getInternal();
        if (internal == null) {
            return true;
        }
        return internal.checkClipboardAccess(
                appOp, callingPackage, uid, userId, shouldNoteOp, isFocused);
    }

    public static boolean shouldSuppressAospNotification(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId) {
        final ClipboardAccessInternal internal = getInternal();
        return internal != null
                && internal.shouldSuppressAospNotification(callingPackage, uid, userId);
    }

    public static boolean isWritePendingApproval(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId) {
        final ClipboardAccessInternal internal = getInternal();
        return internal != null
                && internal.isWritePendingApproval(callingPackage, uid, userId);
    }

    public static void stashPendingWrite(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId,
            @NonNull BooleanSupplier commitAction) {
        final ClipboardAccessInternal internal = getInternal();
        if (internal != null) {
            internal.stashPendingWrite(callingPackage, uid, userId, commitAction);
        }
    }
}
