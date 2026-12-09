/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.app;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.SystemService;
import android.annotation.UserIdInt;
import android.content.Context;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.util.Slog;

import org.avium.content.ContextExt;

import java.util.Collections;
import java.util.List;

/** @hide */
@SystemService(ContextExt.AUTOSTART_MANAGER_SERVICE)
public class AutostartManager {

    private static final String TAG = "AutostartManager";

    private final Context mContext;
    private IAutostartService mService;

    public AutostartManager(@NonNull Context context, @Nullable IAutostartService service) {
        mContext = context;
        mService = service;
    }

    public boolean isAutostartBlocked(@NonNull String packageName) {
        return isAutostartBlocked(packageName, UserHandle.myUserId());
    }

    public boolean isAutostartBlocked(@NonNull String packageName, @UserIdInt int userId) {
        final IAutostartService service = getService();
        if (service == null) {
            Slog.e(TAG, "Failed to query autostart state: service is null");
            return false;
        }
        try {
            return service.isAutostartBlocked(packageName, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setAutostartBlocked(@NonNull String packageName, boolean blocked) {
        return setAutostartBlocked(packageName, blocked, UserHandle.myUserId());
    }

    public boolean setAutostartBlocked(
            @NonNull String packageName, boolean blocked, @UserIdInt int userId) {
        final IAutostartService service = getService();
        if (service == null) {
            Slog.e(TAG, "Failed to update autostart state: service is null");
            return false;
        }
        try {
            return service.setAutostartBlocked(packageName, blocked, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isPackageProtected(@NonNull String packageName) {
        return isPackageProtected(packageName, UserHandle.myUserId());
    }

    public boolean isPackageProtected(@NonNull String packageName, @UserIdInt int userId) {
        final IAutostartService service = getService();
        if (service == null) {
            Slog.e(TAG, "Failed to query protected state: service is null");
            return true;
        }
        try {
            return service.isPackageProtected(packageName, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public List<String> getBlockedPackages() {
        return getBlockedPackages(UserHandle.myUserId());
    }

    @NonNull
    public List<String> getBlockedPackages(@UserIdInt int userId) {
        final IAutostartService service = getService();
        if (service == null) {
            Slog.e(TAG, "Failed to query blocked packages: service is null");
            return Collections.emptyList();
        }
        try {
            final List<String> packages = service.getBlockedPackages(userId);
            return packages != null ? packages : Collections.emptyList();
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @Nullable
    private IAutostartService getService() {
        if (mService == null) {
            final IBinder binder = ServiceManager.getService(ContextExt.AUTOSTART_MANAGER_SERVICE);
            mService = IAutostartService.Stub.asInterface(binder);
        }
        return mService;
    }
}
