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
@SystemService(ContextExt.CLIPBOARD_ACCESS_MANAGER_SERVICE)
public class ClipboardAccessManager {

    private static final String TAG = "ClipboardAccessManager";

    public static final int OP_READ = 1;
    public static final int OP_WRITE = 2;

    public static final int MODE_ASK = 0;
    public static final int MODE_ALLOW_ALWAYS = 1;
    public static final int MODE_ALLOW_FOREGROUND = 2;
    public static final int MODE_ALLOW_TEMPORARY = 3;
    public static final int MODE_DENY_ONCE = 4;
    public static final int MODE_DENY_ALWAYS = 5;

    public static final int DEFAULT_TEMP_DURATION_MINUTES = 30;
    public static final int MIN_TEMP_DURATION_MINUTES = 1;
    public static final int MAX_TEMP_DURATION_MINUTES = 24 * 60;

    public static final String EXTRA_PACKAGE_NAME = "org.avium.clipboard.extra.PACKAGE_NAME";
    public static final String EXTRA_USER_ID = "org.avium.clipboard.extra.USER_ID";
    public static final String EXTRA_OP = "org.avium.clipboard.extra.OP";
    public static final String EXTRA_TEMP_MINUTES = "org.avium.clipboard.extra.TEMP_MINUTES";

    private final Context mContext;
    private IClipboardAccessService mService;

    public ClipboardAccessManager(
            @NonNull Context context, @Nullable IClipboardAccessService service) {
        mContext = context;
        mService = service;
    }

    public int getPolicy(@NonNull String packageName, int op) {
        return getPolicy(packageName, op, UserHandle.myUserId());
    }

    public int getPolicy(@NonNull String packageName, int op, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return MODE_ASK;
        }
        try {
            return service.getPolicy(packageName, op, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public long getTemporaryExpiry(@NonNull String packageName, int op) {
        return getTemporaryExpiry(packageName, op, UserHandle.myUserId());
    }

    public long getTemporaryExpiry(@NonNull String packageName, int op, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return 0L;
        }
        try {
            return service.getTemporaryExpiry(packageName, op, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setPolicy(
            @NonNull String packageName, int op, int mode, long durationMinutes) {
        return setPolicy(packageName, op, mode, durationMinutes, UserHandle.myUserId());
    }

    public boolean setPolicy(
            @NonNull String packageName,
            int op,
            int mode,
            long durationMinutes,
            @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            Slog.e(TAG, "Failed to update clipboard policy: service is null");
            return false;
        }
        try {
            return service.setPolicy(packageName, op, mode, durationMinutes, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public void reportPromptDismissed(@NonNull String packageName, int op, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return;
        }
        try {
            service.reportPromptDismissed(packageName, op, userId);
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
        final IClipboardAccessService service = getService();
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

    public boolean isSystemAppManaged(@NonNull String packageName) {
        return isSystemAppManaged(packageName, UserHandle.myUserId());
    }

    public boolean isSystemAppManaged(@NonNull String packageName, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.isSystemAppManaged(packageName, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setSystemAppManaged(@NonNull String packageName, boolean managed) {
        return setSystemAppManaged(packageName, managed, UserHandle.myUserId());
    }

    public boolean setSystemAppManaged(
            @NonNull String packageName, boolean managed, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setSystemAppManaged(packageName, managed, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public List<String> getManagedSystemApps() {
        return getManagedSystemApps(UserHandle.myUserId());
    }

    @NonNull
    public List<String> getManagedSystemApps(@UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return Collections.emptyList();
        }
        try {
            final List<String> list = service.getManagedSystemApps(userId);
            return list != null ? list : Collections.emptyList();
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isCoreExemptPackage(@NonNull String packageName) {
        return isCoreExemptPackage(packageName, UserHandle.myUserId());
    }

    public boolean isCoreExemptPackage(@NonNull String packageName, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return true;
        }
        try {
            return service.isCoreExemptPackage(packageName, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public int getTemporaryDurationMinutes() {
        return getTemporaryDurationMinutes(UserHandle.myUserId());
    }

    public int getTemporaryDurationMinutes(@UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return DEFAULT_TEMP_DURATION_MINUTES;
        }
        try {
            return service.getTemporaryDurationMinutes(userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean setTemporaryDurationMinutes(int minutes) {
        return setTemporaryDurationMinutes(minutes, UserHandle.myUserId());
    }

    public boolean setTemporaryDurationMinutes(int minutes, @UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setTemporaryDurationMinutes(minutes, userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public boolean isLoggingEnabled() {
        return isLoggingEnabled(UserHandle.myUserId());
    }

    public boolean isLoggingEnabled(@UserIdInt int userId) {
        final IClipboardAccessService service = getService();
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
        final IClipboardAccessService service = getService();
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
        final IClipboardAccessService service = getService();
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

    public boolean clearAccessLogs() {
        return clearAccessLogs(UserHandle.myUserId());
    }

    public boolean clearAccessLogs(@UserIdInt int userId) {
        final IClipboardAccessService service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.clearAccessLogs(userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @Nullable
    private IClipboardAccessService getService() {
        if (mService == null) {
            final IBinder binder = ServiceManager.getService(
                    ContextExt.CLIPBOARD_ACCESS_MANAGER_SERVICE);
            mService = IClipboardAccessService.Stub.asInterface(binder);
        }
        return mService;
    }
}
