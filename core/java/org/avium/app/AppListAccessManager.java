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

import org.avium.content.ContextExt;

/** @hide */
@SystemService(ContextExt.APPLIST_ACCESS_MANAGER_SERVICE)
public class AppListAccessManager {

    /** Default mode: keeps self, user-installed apps, and essential system apps. */
    public static final int MODE_FILTERED = 0;

    /** Allows full installed app-list visibility (LineageOS infra hiding still applies). */
    public static final int MODE_ALLOW_ALL = 1;

    /** Returns only the caller's own package for bulk app-list enumeration APIs. */
    public static final int MODE_DENY = 2;

    private final Context mContext;
    private IAppListAccessService mService;

    public AppListAccessManager(
            @NonNull Context context, @Nullable IAppListAccessService service) {
        mContext = context;
        mService = service;
    }

    public int getPolicy(@NonNull String packageName) {
        return getPolicy(packageName, UserHandle.myUserId());
    }

    public int getPolicy(@NonNull String packageName, @UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return MODE_FILTERED;
        }
        try {
            return service.getPolicy(packageName, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setPolicy(@NonNull String packageName, int mode) {
        return setPolicy(packageName, mode, UserHandle.myUserId());
    }

    public boolean setPolicy(@NonNull String packageName, int mode, @UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setPolicy(packageName, mode, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public String getAllRulesJson() {
        return getAllRulesJson(UserHandle.myUserId());
    }

    @NonNull
    public String getAllRulesJson(@UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return "{}";
        }
        try {
            final String json = service.getAllRulesJson(userId);
            return json != null ? json : "{}";
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isCoreExemptPackage(@NonNull String packageName) {
        return isCoreExemptPackage(packageName, UserHandle.myUserId());
    }

    public boolean isCoreExemptPackage(@NonNull String packageName, @UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return true;
        }
        try {
            return service.isCoreExemptPackage(packageName, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isLoggingEnabled() {
        return isLoggingEnabled(UserHandle.myUserId());
    }

    public boolean isLoggingEnabled(@UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return true;
        }
        try {
            return service.isLoggingEnabled(userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setLoggingEnabled(boolean enabled) {
        return setLoggingEnabled(enabled, UserHandle.myUserId());
    }

    public boolean setLoggingEnabled(boolean enabled, @UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setLoggingEnabled(enabled, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public String getAccessLogsJson() {
        return getAccessLogsJson(UserHandle.myUserId());
    }

    @NonNull
    public String getAccessLogsJson(@UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return "[]";
        }
        try {
            final String json = service.getAccessLogsJson(userId);
            return json != null ? json : "[]";
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public String getAttemptedPackagesJson() {
        return getAttemptedPackagesJson(UserHandle.myUserId());
    }

    @NonNull
    public String getAttemptedPackagesJson(@UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return "[]";
        }
        try {
            final String json = service.getAttemptedPackagesJson(userId);
            return json != null ? json : "[]";
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean clearAccessLogs() {
        return clearAccessLogs(UserHandle.myUserId());
    }

    public boolean clearAccessLogs(@UserIdInt int userId) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.clearAccessLogs(userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isLineageHideEnabled() {
        final IAppListAccessService service = getService();
        if (service == null) {
            return true;
        }
        try {
            return service.isLineageHideEnabled();
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setLineageHideEnabled(boolean enabled) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setLineageHideEnabled(enabled);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isEnabled() {
        final IAppListAccessService service = getService();
        if (service == null) {
            return true;
        }
        try {
            return service.isEnabled();
        } catch (RemoteException e) {
            return true;
        }
    }

    public boolean setEnabled(boolean enabled) {
        final IAppListAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setEnabled(enabled);
        } catch (RemoteException e) {
            return false;
        }
    }

    @Nullable
    private IAppListAccessService getService() {
        if (mService == null) {
            final IBinder binder = ServiceManager.getService(
                    ContextExt.APPLIST_ACCESS_MANAGER_SERVICE);
            mService = IAppListAccessService.Stub.asInterface(binder);
        }
        return mService;
    }
}
