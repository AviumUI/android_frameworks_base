/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.clipboard;

import static org.avium.app.ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES;
import static org.avium.app.ClipboardAccessManager.EXTRA_OP;
import static org.avium.app.ClipboardAccessManager.EXTRA_PACKAGE_NAME;
import static org.avium.app.ClipboardAccessManager.EXTRA_TEMP_MINUTES;
import static org.avium.app.ClipboardAccessManager.EXTRA_USER_ID;
import static org.avium.app.ClipboardAccessManager.MAX_TEMP_DURATION_MINUTES;
import static org.avium.app.ClipboardAccessManager.MIN_TEMP_DURATION_MINUTES;
import static org.avium.app.ClipboardAccessManager.MODE_ALLOW_ALWAYS;
import static org.avium.app.ClipboardAccessManager.MODE_ALLOW_FOREGROUND;
import static org.avium.app.ClipboardAccessManager.MODE_ALLOW_TEMPORARY;
import static org.avium.app.ClipboardAccessManager.MODE_ASK;
import static org.avium.app.ClipboardAccessManager.MODE_DENY_ALWAYS;
import static org.avium.app.ClipboardAccessManager.MODE_DENY_ONCE;
import static org.avium.app.ClipboardAccessManager.OP_READ;
import static org.avium.app.ClipboardAccessManager.OP_WRITE;
import static org.avium.content.ContextExt.CLIPBOARD_ACCESS_MANAGER_SERVICE;
import static org.avium.provider.SettingsExt.Secure.AVIUM_CLIPBOARD_LOGGING_ENABLED;
import static org.avium.provider.SettingsExt.Secure.AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS;
import static org.avium.provider.SettingsExt.Secure.AVIUM_CLIPBOARD_RULES;
import static org.avium.provider.SettingsExt.Secure.AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.app.ActivityManager;
import android.app.ActivityManagerInternal;
import android.app.ActivityThread;
import android.app.AppOpsManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Binder;
import android.os.Environment;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;
import android.util.SparseBooleanArray;
import android.util.SparseIntArray;
import android.view.ContextThemeWrapper;
import android.widget.Toast;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.android.server.UiThread;
import com.android.server.pm.pkg.PackageStateInternal;

import org.avium.app.IClipboardAccessService;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Manages per-app clipboard read/write permissions, user-added system app management,
 * PermissionController-style prompt launching, status toast notifications with app icon,
 * and per-user clipboard access logs.
 */
public class ClipboardAccessController extends SystemService {

    private static final String TAG = "AviumClipboardController";
    private static final String PERMISSION_PACKAGE = "org.avium.permission";
    private static final String APPROVAL_ACTIVITY =
            "org.avium.permission.ui.clipboard.ClipboardApprovalActivity";
    private static final String LIVE_NOTIF_RECEIVER =
            "org.avium.permission.ui.clipboard.ClipboardLiveNotificationReceiver";
    private static final String ACTION_SHOW_REPEATED_DENY_LIVE_NOTIFICATION =
            "org.avium.permission.action.SHOW_CLIPBOARD_LIVE_NOTIFICATION";
    private static final String ACTION_CANCEL_REPEATED_DENY_LIVE_NOTIFICATION =
            "org.avium.permission.action.CANCEL_CLIPBOARD_LIVE_NOTIFICATION";
    private static final String EXTRA_APP_LABEL = "avium_app_label";
    private static final String LOG_FILE_NAME = "avium_clipboard_logs.json";

    private static final int MAX_LOG_ENTRIES = 500;
    private static final int REPEATED_DISMISS_THRESHOLD = 2;
    private static final long PROMPT_IN_FLIGHT_TTL_MS = 60_000L;
    private static final long DENY_ONCE_COOLDOWN_MS = 3_000L;
    private static final long REPEATED_DISMISS_WINDOW_MS = 120_000L;
    private static final long REPEATED_DISMISS_COOLDOWN_MS = 10 * 60_000L;
    private static final long TOAST_THROTTLE_MS = 1_500L;
    private static final long LOG_DEDUP_WINDOW_MS = 500L;
    private static final int TRANSIENT_MAP_PRUNE_THRESHOLD = 128;
    private static final long PENDING_WRITE_TTL_MS = PROMPT_IN_FLIGHT_TTL_MS;
    private static final int MAX_PENDING_WRITES = 32;

    /**
     * Core packages that must never be blocked from clipboard access to avoid deadlocking
     * SystemUI, AviumPermission itself, or system shell/framework internals.
     */
    private static final Set<String> CORE_EXEMPT_PACKAGES = Set.of(
            "android",
            "com.android.systemui",
            "com.android.shell",
            PERMISSION_PACKAGE
    );

    private static final class RuleEntry {
        int readMode = MODE_ASK;
        long readExpiryMs = 0L;
        int writeMode = MODE_ASK;
        long writeExpiryMs = 0L;

        boolean isEmpty() {
            return readMode == MODE_ASK && writeMode == MODE_ASK;
        }

        RuleEntry copy() {
            final RuleEntry c = new RuleEntry();
            c.readMode = readMode;
            c.readExpiryMs = readExpiryMs;
            c.writeMode = writeMode;
            c.writeExpiryMs = writeExpiryMs;
            return c;
        }
    }

    private static final class AccessLogEntry {
        final long timestampMs;
        final String packageName;
        final int op;
        final boolean allowed;
        final boolean isSystemApp;

        AccessLogEntry(
                long timestampMs,
                @NonNull String packageName,
                int op,
                boolean allowed,
                boolean isSystemApp) {
            this.timestampMs = timestampMs;
            this.packageName = packageName;
            this.op = op;
            this.allowed = allowed;
            this.isSystemApp = isSystemApp;
        }
    }

    private static final class DismissState {
        int count;
        long firstElapsedMs;
    }

    private static final class PendingWrite {
        final BooleanSupplier commitAction;
        final long createdElapsedMs;
        final boolean isSystemApp;

        PendingWrite(
                @NonNull BooleanSupplier commitAction,
                long createdElapsedMs,
                boolean isSystemApp) {
            this.commitAction = commitAction;
            this.createdElapsedMs = createdElapsedMs;
            this.isSystemApp = isSystemApp;
        }
    }

    private final Object mLock = new Object();
    private final Object mRulesWriteLock = new Object();

    @GuardedBy("mLock")
    private final SparseArray<ArrayMap<String, RuleEntry>> mRules = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseArray<ArraySet<String>> mManagedSystemApps = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseIntArray mTempDurationMinutes = new SparseIntArray();

    @GuardedBy("mLock")
    private final SparseBooleanArray mLoggingEnabled = new SparseBooleanArray();

    @GuardedBy("mLock")
    private final SparseArray<String> mDefaultImePackages = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseArray<ArrayDeque<AccessLogEntry>> mLogs = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseBooleanArray mLogsLoaded = new SparseBooleanArray();

    @GuardedBy("mLock")
    private final ArrayMap<String, Long> mActivePrompts = new ArrayMap<>();

    @GuardedBy("mLock")
    private final ArrayMap<String, Long> mDenyCooldowns = new ArrayMap<>();

    @GuardedBy("mLock")
    private final ArrayMap<String, DismissState> mDismissStates = new ArrayMap<>();

    @GuardedBy("mLock")
    private final ArrayMap<String, Long> mLastToastTime = new ArrayMap<>();

    @GuardedBy("mLock")
    private final ArrayMap<String, Long> mLastLogTime = new ArrayMap<>();

    @GuardedBy("mLock")
    private final ArrayMap<String, PendingWrite> mPendingWrites = new ArrayMap<>();

    @GuardedBy("mLock")
    private final SparseBooleanArray mDirtyLogPersist = new SparseBooleanArray();

    private final Handler mHandler;
    private final ContentObserver mSettingsObserver;
    private final LocalService mLocalService = new LocalService();
    private final BinderService mBinderService = new BinderService();

    private volatile boolean mSystemReady = false;
    private volatile PackageManagerInternal mPackageManagerInternal;
    private volatile ActivityManagerInternal mActivityManagerInternal;

    private final BroadcastReceiver mPackageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                return;
            }
            final Uri data = intent.getData();
            if (data == null) {
                return;
            }
            final String packageName = data.getSchemeSpecificPart();
            if (TextUtils.isEmpty(packageName)) {
                return;
            }
            final int uid = intent.getIntExtra(Intent.EXTRA_UID, -1);
            final int userId = uid >= 0 ? UserHandle.getUserId(uid) : UserHandle.USER_ALL;
            handlePackageRemoved(packageName, userId);
        }
    };

    public ClipboardAccessController(@NonNull Context context) {
        super(context);
        mHandler = BackgroundThread.getHandler();
        mSettingsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Collection<Uri> uris, int flags, int userId) {
                reloadUserSettings(userId);
            }
        };
    }

    @Override
    public void onStart() {
        publishLocalService(ClipboardAccessInternal.class, mLocalService);
        publishBinderService(CLIPBOARD_ACCESS_MANAGER_SERVICE, mBinderService);
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_SYSTEM_SERVICES_READY) {
            mPackageManagerInternal = LocalServices.getService(PackageManagerInternal.class);
            mActivityManagerInternal = LocalServices.getService(ActivityManagerInternal.class);
            observeSettings();
            registerPackageReceiver();
            mSystemReady = true;
            loadUserSettingsSafe(UserHandle.USER_SYSTEM);
        }
    }

    @Override
    public void onUserStarting(@NonNull TargetUser user) {
        if (!mSystemReady) {
            return;
        }
        loadUserSettingsSafe(user.getUserIdentifier());
    }

    @Override
    public void onUserUnlocking(@NonNull TargetUser user) {
        if (!mSystemReady) {
            return;
        }
        final int userId = user.getUserIdentifier();
        loadUserSettingsSafe(userId);
        mHandler.post(() -> loadLogsFromDiskSafe(userId));
    }

    @Override
    public void onUserStopped(@NonNull TargetUser user) {
        final int userId = user.getUserIdentifier();
        synchronized (mLock) {
            mRules.remove(userId);
            mManagedSystemApps.remove(userId);
            mTempDurationMinutes.delete(userId);
            mLoggingEnabled.delete(userId);
            mDefaultImePackages.remove(userId);
            mLogs.remove(userId);
            mLogsLoaded.delete(userId);
            mDirtyLogPersist.delete(userId);
            removeTransientStateByPrefixLocked(userId + ":");
        }
    }

    @GuardedBy("mLock")
    private void removeTransientStateByPrefixLocked(@NonNull String prefix) {
        removeKeysWithPrefix(mActivePrompts, prefix);
        removeKeysWithPrefix(mDenyCooldowns, prefix);
        removeKeysWithPrefix(mDismissStates, prefix);
        removeKeysWithPrefix(mLastToastTime, prefix);
        removeKeysWithPrefix(mLastLogTime, prefix);
        removeKeysWithPrefix(mPendingWrites, prefix);
    }

    private static void removeKeysWithPrefix(
            @NonNull ArrayMap<String, ?> map, @NonNull String prefix) {
        for (int i = map.size() - 1; i >= 0; i--) {
            final String key = map.keyAt(i);
            if (key != null && key.startsWith(prefix)) {
                map.removeAt(i);
            }
        }
    }

    private void observeSettings() {
        final ContentResolver resolver = getContext().getContentResolver();
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_CLIPBOARD_RULES),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_CLIPBOARD_LOGGING_ENABLED),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false, mSettingsObserver, UserHandle.USER_ALL);
    }

    private void registerPackageReceiver() {
        final IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addDataScheme("package");
        getContext().registerReceiverAsUser(mPackageReceiver, UserHandle.ALL, filter, null, mHandler);
    }

    private void loadUserSettingsSafe(@UserIdInt int userId) {
        if (userId < 0) {
            return;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            final ContentResolver resolver = getContext().getContentResolver();
            final ArrayMap<String, RuleEntry> rules = parseRules(
                    Settings.Secure.getStringForUser(resolver, AVIUM_CLIPBOARD_RULES, userId));
            final ArraySet<String> managedSys = parseManagedSystemApps(
                    Settings.Secure.getStringForUser(
                            resolver, AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS, userId));
            final int tempMin = clampTempDuration(
                    Settings.Secure.getIntForUser(
                            resolver,
                            AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES,
                            DEFAULT_TEMP_DURATION_MINUTES,
                            userId));
            final boolean logging = Settings.Secure.getIntForUser(
                    resolver, AVIUM_CLIPBOARD_LOGGING_ENABLED, 1, userId) != 0;
            final String defaultIme = extractPackageName(
                    Settings.Secure.getStringForUser(
                            resolver, Settings.Secure.DEFAULT_INPUT_METHOD, userId));

            synchronized (mLock) {
                mRules.put(userId, rules);
                mManagedSystemApps.put(userId, managedSys);
                mTempDurationMinutes.put(userId, tempMin);
                mLoggingEnabled.put(userId, logging);
                mDefaultImePackages.put(userId, defaultIme);
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to load clipboard settings for user " + userId, e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void reloadUserSettings(int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] users;
            synchronized (mLock) {
                final int size = mRules.size();
                users = new int[size];
                for (int i = 0; i < size; i++) {
                    users[i] = mRules.keyAt(i);
                }
            }
            for (int u : users) {
                loadUserSettingsSafe(u);
            }
            return;
        }
        final int resolved = resolveUserId(userId);
        if (resolved >= 0) {
            loadUserSettingsSafe(resolved);
        }
    }

    private void ensureUserSettingsLoaded(@UserIdInt int userId) {
        final boolean loaded;
        synchronized (mLock) {
            loaded = mRules.get(userId) != null;
        }
        if (!loaded) {
            loadUserSettingsSafe(userId);
        }
    }

    private boolean isUserCeAvailable(@UserIdInt int userId) {
        if (userId < 0) {
            return false;
        }
        final UserManager um = getContext().getSystemService(UserManager.class);
        return um == null || um.isUserUnlockingOrUnlocked(userId);
    }

    private void loadLogsFromDiskSafe(@UserIdInt int userId) {
        if (!isUserCeAvailable(userId)) {
            return;
        }
        synchronized (mLock) {
            if (mLogsLoaded.get(userId, false)) {
                return;
            }
        }
        final File file = getLogFile(userId);
        final File parent = file.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            return;
        }
        final ArrayDeque<AccessLogEntry> loaded = new ArrayDeque<>();
        if (file.exists()) {
            try {
                final byte[] bytes = new AtomicFile(file).readFully();
                final JSONArray arr = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length() && loaded.size() < MAX_LOG_ENTRIES; i++) {
                    final JSONObject obj = arr.optJSONObject(i);
                    if (obj == null) {
                        continue;
                    }
                    final String pkg = obj.optString("p");
                    final int op = obj.optInt("o", 0);
                    final long ts = obj.optLong("t", 0L);
                    if (TextUtils.isEmpty(pkg) || (op != OP_READ && op != OP_WRITE) || ts <= 0L) {
                        continue;
                    }
                    loaded.addLast(new AccessLogEntry(
                            ts, pkg, op, obj.optBoolean("a", true), obj.optBoolean("s", false)));
                }
            } catch (IOException | JSONException | RuntimeException e) {
                Slog.w(TAG, "Unable to read clipboard logs for user " + userId, e);
            }
        }
        synchronized (mLock) {
            if (mLogsLoaded.get(userId, false)) {
                return;
            }
            final ArrayDeque<AccessLogEntry> existing = mLogs.get(userId);
            if (existing != null && !existing.isEmpty()) {
                // Keep newer in-memory entries ahead of older disk entries.
                for (AccessLogEntry entry : loaded) {
                    if (existing.size() >= MAX_LOG_ENTRIES) {
                        break;
                    }
                    existing.addLast(entry);
                }
            } else {
                mLogs.put(userId, loaded);
            }
            mLogsLoaded.put(userId, true);
        }
    }

    private void scheduleLogPersist(@UserIdInt int userId) {
        synchronized (mLock) {
            if (mDirtyLogPersist.get(userId, false)) {
                return;
            }
            mDirtyLogPersist.put(userId, true);
        }
        mHandler.postDelayed(() -> persistLogsToDisk(userId), 2_000L);
    }

    private void persistLogsToDisk(@UserIdInt int userId) {
        if (!isUserCeAvailable(userId)) {
            synchronized (mLock) {
                mDirtyLogPersist.delete(userId);
            }
            return;
        }
        loadLogsFromDiskSafe(userId);
        final String payload;
        synchronized (mLock) {
            mDirtyLogPersist.delete(userId);
            final ArrayDeque<AccessLogEntry> entries = mLogs.get(userId);
            payload = encodeLogs(entries);
        }
        final File file = getLogFile(userId);
        final File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        final AtomicFile atomicFile = new AtomicFile(file);
        FileOutputStream fos = null;
        try {
            fos = atomicFile.startWrite();
            fos.write(payload.getBytes(StandardCharsets.UTF_8));
            atomicFile.finishWrite(fos);
        } catch (IOException e) {
            if (fos != null) {
                atomicFile.failWrite(fos);
            }
            Slog.w(TAG, "Unable to persist clipboard logs for user " + userId, e);
        }
    }

    @NonNull
    private static File getLogFile(@UserIdInt int userId) {
        return new File(Environment.getDataSystemCeDirectory(userId), LOG_FILE_NAME);
    }

    @NonNull
    private static String encodeLogs(@Nullable ArrayDeque<AccessLogEntry> entries) {
        final JSONArray arr = new JSONArray();
        if (entries != null) {
            for (AccessLogEntry e : entries) {
                final JSONObject obj = new JSONObject();
                try {
                    obj.put("t", e.timestampMs);
                    obj.put("p", e.packageName);
                    obj.put("o", e.op);
                    obj.put("a", e.allowed);
                    obj.put("s", e.isSystemApp);
                    arr.put(obj);
                } catch (JSONException ignored) {
                }
            }
        }
        return arr.toString();
    }

    @NonNull
    private static ArrayMap<String, RuleEntry> parseRules(@Nullable String raw) {
        final ArrayMap<String, RuleEntry> map = new ArrayMap<>();
        if (TextUtils.isEmpty(raw)) {
            return map;
        }
        try {
            final JSONObject root = new JSONObject(raw);
            final Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                final String pkg = keys.next();
                final JSONObject obj = root.optJSONObject(pkg);
                if (TextUtils.isEmpty(pkg) || obj == null) {
                    continue;
                }
                final RuleEntry entry = new RuleEntry();
                entry.readMode = sanitizePersistedMode(obj.optInt("r", MODE_ASK));
                entry.readExpiryMs = Math.max(0L, obj.optLong("rExp", 0L));
                entry.writeMode = sanitizePersistedMode(obj.optInt("w", MODE_ASK));
                entry.writeExpiryMs = Math.max(0L, obj.optLong("wExp", 0L));
                if (!entry.isEmpty()) {
                    map.put(pkg, entry);
                }
            }
        } catch (JSONException e) {
            Slog.w(TAG, "Ignoring malformed clipboard rules JSON", e);
        }
        return map;
    }

    @NonNull
    private static String encodeRules(@NonNull ArrayMap<String, RuleEntry> map) {
        final JSONObject root = new JSONObject();
        for (int i = 0; i < map.size(); i++) {
            final String pkg = map.keyAt(i);
            final RuleEntry entry = map.valueAt(i);
            if (TextUtils.isEmpty(pkg) || entry == null || entry.isEmpty()) {
                continue;
            }
            final JSONObject obj = new JSONObject();
            try {
                obj.put("r", entry.readMode);
                if (entry.readMode == MODE_ALLOW_TEMPORARY && entry.readExpiryMs > 0L) {
                    obj.put("rExp", entry.readExpiryMs);
                }
                obj.put("w", entry.writeMode);
                if (entry.writeMode == MODE_ALLOW_TEMPORARY && entry.writeExpiryMs > 0L) {
                    obj.put("wExp", entry.writeExpiryMs);
                }
                root.put(pkg, obj);
            } catch (JSONException ignored) {
            }
        }
        return root.toString();
    }

    @NonNull
    private static ArraySet<String> parseManagedSystemApps(@Nullable String raw) {
        final ArraySet<String> set = new ArraySet<>();
        if (TextUtils.isEmpty(raw)) {
            return set;
        }
        try {
            final JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                final String pkg = arr.optString(i);
                if (!TextUtils.isEmpty(pkg)) {
                    set.add(pkg);
                }
            }
        } catch (JSONException e) {
            Slog.w(TAG, "Ignoring malformed managed system apps JSON", e);
        }
        return set;
    }

    @NonNull
    private static String encodeManagedSystemApps(@NonNull ArraySet<String> set) {
        final JSONArray arr = new JSONArray();
        for (int i = 0; i < set.size(); i++) {
            final String pkg = set.valueAt(i);
            if (!TextUtils.isEmpty(pkg)) {
                arr.put(pkg);
            }
        }
        return arr.toString();
    }

    private static int sanitizePersistedMode(int mode) {
        switch (mode) {
            case MODE_ALLOW_ALWAYS:
            case MODE_ALLOW_FOREGROUND:
            case MODE_ALLOW_TEMPORARY:
            case MODE_DENY_ALWAYS:
                return mode;
            default:
                return MODE_ASK;
        }
    }

    private static int clampTempDuration(int minutes) {
        if (minutes < MIN_TEMP_DURATION_MINUTES) {
            return MIN_TEMP_DURATION_MINUTES;
        }
        if (minutes > MAX_TEMP_DURATION_MINUTES) {
            return MAX_TEMP_DURATION_MINUTES;
        }
        return minutes;
    }

    @Nullable
    private static String extractPackageName(@Nullable String componentStr) {
        if (TextUtils.isEmpty(componentStr)) {
            return null;
        }
        final ComponentName cn = ComponentName.unflattenFromString(componentStr.trim());
        return cn != null ? cn.getPackageName() : null;
    }

    @Nullable
    private PackageManagerInternal getPackageManagerInternal() {
        PackageManagerInternal pmi = mPackageManagerInternal;
        if (pmi == null) {
            pmi = LocalServices.getService(PackageManagerInternal.class);
            mPackageManagerInternal = pmi;
        }
        return pmi;
    }

    @Nullable
    private ActivityManagerInternal getActivityManagerInternal() {
        ActivityManagerInternal ami = mActivityManagerInternal;
        if (ami == null) {
            ami = LocalServices.getService(ActivityManagerInternal.class);
            mActivityManagerInternal = ami;
        }
        return ami;
    }

    private int resolveUserId(int userId) {
        if (userId == UserHandle.USER_CURRENT || userId == UserHandle.USER_CURRENT_OR_SELF) {
            return ActivityManager.getCurrentUser();
        }
        return userId;
    }

    private boolean isSystemPackage(@NonNull String packageName, int uid) {
        if (uid >= 0 && UserHandle.getAppId(uid) < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return true;
        }
        final PackageStateInternal ps = pmi.getPackageStateInternal(packageName);
        if (ps == null) {
            return false;
        }
        return ps.isSystem() || ps.isUpdatedSystemApp() || ps.isPrivileged();
    }

    private boolean isCoreExemptInternal(
            @Nullable String packageName, int uid, @UserIdInt int userId) {
        if (TextUtils.isEmpty(packageName)) {
            return true;
        }
        if (uid >= 0 && UserHandle.getAppId(uid) < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        if (CORE_EXEMPT_PACKAGES.contains(packageName)) {
            return true;
        }
        synchronized (mLock) {
            final String defaultIme = mDefaultImePackages.get(userId);
            if (packageName.equals(defaultIme)) {
                return true;
            }
        }
        return false;
    }

    private boolean isManagedPackage(
            @NonNull String packageName, int uid, @UserIdInt int userId, boolean isSystemApp) {
        if (isCoreExemptInternal(packageName, uid, userId)) {
            return false;
        }
        if (!isSystemApp) {
            return true;
        }
        synchronized (mLock) {
            final ArraySet<String> managed = mManagedSystemApps.get(userId);
            return managed != null && managed.contains(packageName);
        }
    }

    private boolean isUidForeground(int uid, boolean isFocused) {
        if (isFocused) {
            return true;
        }
        final ActivityManagerInternal ami = getActivityManagerInternal();
        if (ami == null) {
            return false;
        }
        try {
            return ami.getUidProcessState(uid) <= ActivityManager.PROCESS_STATE_TOP;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean checkClipboardAccessInternal(
            int appOp,
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId,
            boolean shouldNoteOp,
            boolean isFocused) {
        if (!mSystemReady || TextUtils.isEmpty(callingPackage) || userId < 0) {
            return true;
        }
        final int op;
        if (appOp == AppOpsManager.OP_READ_CLIPBOARD) {
            op = OP_READ;
        } else if (appOp == AppOpsManager.OP_WRITE_CLIPBOARD) {
            op = OP_WRITE;
        } else {
            return true;
        }

        ensureUserSettingsLoaded(userId);
        final boolean isSystemApp = isSystemPackage(callingPackage, uid);
        final boolean managed = isManagedPackage(callingPackage, uid, userId, isSystemApp);

        if (!managed) {
            // Unmanaged system apps and core-exempt packages are allowed by default,
            // but still logged when logging is enabled so "Show all system apps" displays them.
            if (shouldNoteOp) {
                recordAccessLog(userId, callingPackage, op, true, isSystemApp);
            }
            return true;
        }

        final long nowMs = System.currentTimeMillis();
        final long nowElapsed = SystemClock.elapsedRealtime();
        final int mode;
        boolean expiredTemp = false;
        synchronized (mLock) {
            final ArrayMap<String, RuleEntry> userRules = mRules.get(userId);
            final RuleEntry entry = userRules != null ? userRules.get(callingPackage) : null;
            int rawMode = MODE_ASK;
            long expiry = 0L;
            if (entry != null) {
                rawMode = op == OP_READ ? entry.readMode : entry.writeMode;
                expiry = op == OP_READ ? entry.readExpiryMs : entry.writeExpiryMs;
            }
            if (rawMode == MODE_ALLOW_TEMPORARY && expiry > 0L && nowMs > expiry) {
                if (op == OP_READ) {
                    entry.readMode = MODE_ASK;
                    entry.readExpiryMs = 0L;
                } else {
                    entry.writeMode = MODE_ASK;
                    entry.writeExpiryMs = 0L;
                }
                if (entry.isEmpty() && userRules != null) {
                    userRules.remove(callingPackage);
                }
                expiredTemp = true;
                mode = MODE_ASK;
            } else {
                mode = rawMode;
            }
        }
        if (expiredTemp) {
            mHandler.post(() -> persistRulesForUser(userId));
        }

        final boolean allowed;
        boolean shouldPrompt = false;
        switch (mode) {
            case MODE_ALLOW_ALWAYS:
                allowed = true;
                break;
            case MODE_ALLOW_FOREGROUND:
                allowed = isUidForeground(uid, isFocused);
                break;
            case MODE_ALLOW_TEMPORARY:
                allowed = true;
                break;
            case MODE_DENY_ALWAYS:
                allowed = false;
                break;
            case MODE_ASK:
            default:
                if (!shouldNoteOp) {
                    // Metadata probes (hasPrimaryClip / getPrimaryClipDescription) on undecided
                    // apps pass unless recently denied, so EditText Paste action stays visible
                    // and actual getPrimaryClip() triggers the permission dialog cleanly.
                    return !isInDenyCooldown(userId, callingPackage, op, nowElapsed);
                }
                allowed = false;
                shouldPrompt = true;
                break;
        }

        if (shouldNoteOp) {
            recordAccessLog(userId, callingPackage, op, allowed, isSystemApp);
            final boolean promptShown = shouldPrompt
                    && maybeLaunchApprovalPrompt(userId, callingPackage, op, nowElapsed);
            if (!promptShown) {
                showStatusToastThrottled(userId, callingPackage, op, allowed, nowElapsed);
            }
        }
        return allowed;
    }

    private boolean shouldSuppressAospNotificationInternal(
            @Nullable String callingPackage, int uid, @UserIdInt int userId) {
        if (!mSystemReady || TextUtils.isEmpty(callingPackage) || userId < 0) {
            return false;
        }
        final boolean isSystemApp = isSystemPackage(callingPackage, uid);
        return isManagedPackage(callingPackage, uid, userId, isSystemApp);
    }

    private boolean isWritePendingApprovalInternal(
            @Nullable String callingPackage, int uid, @UserIdInt int userId) {
        if (!mSystemReady || TextUtils.isEmpty(callingPackage) || userId < 0) {
            return false;
        }
        ensureUserSettingsLoaded(userId);
        final boolean isSystemApp = isSystemPackage(callingPackage, uid);
        if (!isManagedPackage(callingPackage, uid, userId, isSystemApp)) {
            return false;
        }
        final long nowMs = System.currentTimeMillis();
        final long nowElapsed = SystemClock.elapsedRealtime();
        final String key = opKey(userId, callingPackage, OP_WRITE);
        synchronized (mLock) {
            final Long cooldownUntil = mDenyCooldowns.get(key);
            if (cooldownUntil != null && nowElapsed < cooldownUntil) {
                return false;
            }
            final Long activeSince = mActivePrompts.get(key);
            if (activeSince == null || (nowElapsed - activeSince) >= PROMPT_IN_FLIGHT_TTL_MS) {
                return false;
            }
            final ArrayMap<String, RuleEntry> userRules = mRules.get(userId);
            final RuleEntry entry = userRules != null ? userRules.get(callingPackage) : null;
            int rawMode = MODE_ASK;
            long expiry = 0L;
            if (entry != null) {
                rawMode = entry.writeMode;
                expiry = entry.writeExpiryMs;
            }
            if (rawMode == MODE_ALLOW_TEMPORARY && expiry > 0L && nowMs > expiry) {
                return true;
            }
            return rawMode == MODE_ASK;
        }
    }

    private void stashPendingWriteInternal(
            @Nullable String callingPackage,
            int uid,
            @UserIdInt int userId,
            @NonNull BooleanSupplier commitAction) {
        if (!mSystemReady || TextUtils.isEmpty(callingPackage) || userId < 0
                || commitAction == null) {
            return;
        }
        final boolean isSystemApp = isSystemPackage(callingPackage, uid);
        final String key = opKey(userId, callingPackage, OP_WRITE);
        final long nowElapsed = SystemClock.elapsedRealtime();
        synchronized (mLock) {
            if (!mActivePrompts.containsKey(key)) {
                return;
            }
            pruneTransientMapsLocked(nowElapsed);
            if (!mPendingWrites.containsKey(key) && mPendingWrites.size() >= MAX_PENDING_WRITES) {
                int oldestIndex = -1;
                long oldestTime = Long.MAX_VALUE;
                for (int i = 0; i < mPendingWrites.size(); i++) {
                    final long created = mPendingWrites.valueAt(i).createdElapsedMs;
                    if (created < oldestTime) {
                        oldestTime = created;
                        oldestIndex = i;
                    }
                }
                if (oldestIndex >= 0) {
                    mPendingWrites.removeAt(oldestIndex);
                }
            }
            mPendingWrites.put(key, new PendingWrite(commitAction, nowElapsed, isSystemApp));
        }
    }

    private static String opKey(@UserIdInt int userId, @NonNull String pkg, int op) {
        return userId + ":" + pkg + ":" + op;
    }

    private boolean isInDenyCooldown(
            @UserIdInt int userId, @NonNull String pkg, int op, long nowElapsed) {
        final String key = opKey(userId, pkg, op);
        synchronized (mLock) {
            final Long until = mDenyCooldowns.get(key);
            if (until == null) {
                return false;
            }
            if (nowElapsed >= until) {
                mDenyCooldowns.remove(key);
                return false;
            }
            return true;
        }
    }

    @GuardedBy("mLock")
    private void pruneTransientMapsLocked(long nowElapsed) {
        if (mActivePrompts.size() > TRANSIENT_MAP_PRUNE_THRESHOLD) {
            for (int i = mActivePrompts.size() - 1; i >= 0; i--) {
                if ((nowElapsed - mActivePrompts.valueAt(i)) >= PROMPT_IN_FLIGHT_TTL_MS) {
                    mActivePrompts.removeAt(i);
                }
            }
        }
        if (mDenyCooldowns.size() > TRANSIENT_MAP_PRUNE_THRESHOLD) {
            for (int i = mDenyCooldowns.size() - 1; i >= 0; i--) {
                if (nowElapsed >= mDenyCooldowns.valueAt(i)) {
                    mDenyCooldowns.removeAt(i);
                }
            }
        }
        if (mDismissStates.size() > TRANSIENT_MAP_PRUNE_THRESHOLD) {
            for (int i = mDismissStates.size() - 1; i >= 0; i--) {
                if ((nowElapsed - mDismissStates.valueAt(i).firstElapsedMs)
                        > REPEATED_DISMISS_WINDOW_MS) {
                    mDismissStates.removeAt(i);
                }
            }
        }
        if (mLastToastTime.size() > TRANSIENT_MAP_PRUNE_THRESHOLD) {
            for (int i = mLastToastTime.size() - 1; i >= 0; i--) {
                if ((nowElapsed - mLastToastTime.valueAt(i)) >= TOAST_THROTTLE_MS) {
                    mLastToastTime.removeAt(i);
                }
            }
        }
        if (mLastLogTime.size() > TRANSIENT_MAP_PRUNE_THRESHOLD) {
            for (int i = mLastLogTime.size() - 1; i >= 0; i--) {
                if ((nowElapsed - mLastLogTime.valueAt(i)) >= LOG_DEDUP_WINDOW_MS) {
                    mLastLogTime.removeAt(i);
                }
            }
        }
        if (!mPendingWrites.isEmpty()) {
            for (int i = mPendingWrites.size() - 1; i >= 0; i--) {
                if ((nowElapsed - mPendingWrites.valueAt(i).createdElapsedMs)
                        > PENDING_WRITE_TTL_MS) {
                    mPendingWrites.removeAt(i);
                }
            }
        }
    }

    @GuardedBy("mLock")
    private boolean recordUnansweredPromptLocked(@NonNull String key, long nowElapsed) {
        DismissState state = mDismissStates.get(key);
        if (state == null || (nowElapsed - state.firstElapsedMs) > REPEATED_DISMISS_WINDOW_MS) {
            state = new DismissState();
            state.count = 1;
            state.firstElapsedMs = nowElapsed;
            mDismissStates.put(key, state);
            mDenyCooldowns.put(key, nowElapsed + DENY_ONCE_COOLDOWN_MS);
            pruneTransientMapsLocked(nowElapsed);
            return false;
        }
        state.count++;
        if (state.count >= REPEATED_DISMISS_THRESHOLD) {
            mDismissStates.remove(key);
            mDenyCooldowns.put(key, nowElapsed + REPEATED_DISMISS_COOLDOWN_MS);
            pruneTransientMapsLocked(nowElapsed);
            return true;
        }
        mDenyCooldowns.put(key, nowElapsed + DENY_ONCE_COOLDOWN_MS);
        pruneTransientMapsLocked(nowElapsed);
        return false;
    }

    private void sendLiveNotificationBroadcast(
            @UserIdInt int userId,
            @NonNull String pkg,
            int op,
            int tempMinutes,
            boolean show) {
        mHandler.post(() -> {
            final long token = Binder.clearCallingIdentity();
            try {
                int notifUserId = userId;
                final UserManager um = getContext().getSystemService(UserManager.class);
                if (um != null) {
                    final UserHandle parent = um.getProfileParent(UserHandle.of(userId));
                    if (parent != null) {
                        notifUserId = parent.getIdentifier();
                    }
                }
                final Intent intent = new Intent(show
                        ? ACTION_SHOW_REPEATED_DENY_LIVE_NOTIFICATION
                        : ACTION_CANCEL_REPEATED_DENY_LIVE_NOTIFICATION);
                intent.setComponent(new ComponentName(PERMISSION_PACKAGE, LIVE_NOTIF_RECEIVER));
                intent.addFlags(Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND
                        | Intent.FLAG_RECEIVER_FOREGROUND);
                intent.putExtra(EXTRA_PACKAGE_NAME, pkg);
                intent.putExtra(EXTRA_USER_ID, userId);
                intent.putExtra(EXTRA_OP, op);
                if (show) {
                    intent.putExtra(EXTRA_TEMP_MINUTES, tempMinutes);
                }
                getContext().sendBroadcastAsUser(
                        intent,
                        UserHandle.of(notifUserId),
                        Manifest.permission.WRITE_SECURE_SETTINGS);
            } catch (RuntimeException e) {
                Slog.w(TAG, "Unable to send clipboard live notification broadcast for " + pkg, e);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        });
    }

    private boolean maybeLaunchApprovalPrompt(
            @UserIdInt int userId, @NonNull String pkg, int op, long nowElapsed) {
        final String key = opKey(userId, pkg, op);
        final int tempMinutes;
        boolean expiredUnanswered = false;
        boolean escalateToLiveNotification = false;
        synchronized (mLock) {
            final Long cooldownUntil = mDenyCooldowns.get(key);
            if (cooldownUntil != null && nowElapsed < cooldownUntil) {
                return false;
            }
            tempMinutes = mTempDurationMinutes.get(userId, DEFAULT_TEMP_DURATION_MINUTES);
            final Long activeSince = mActivePrompts.get(key);
            if (activeSince != null) {
                if ((nowElapsed - activeSince) < PROMPT_IN_FLIGHT_TTL_MS) {
                    return true;
                }
                // Previous prompt expired without a choice; count as unanswered and honor
                // the cooldown set by recordUnansweredPromptLocked instead of stacking a prompt.
                mActivePrompts.remove(key);
                mPendingWrites.remove(key);
                escalateToLiveNotification = recordUnansweredPromptLocked(key, nowElapsed);
                expiredUnanswered = true;
            } else {
                mActivePrompts.put(key, nowElapsed);
                pruneTransientMapsLocked(nowElapsed);
            }
        }
        if (expiredUnanswered) {
            if (escalateToLiveNotification) {
                sendLiveNotificationBroadcast(userId, pkg, op, tempMinutes, true);
            }
            return false;
        }

        mHandler.post(() -> {
            final long token = Binder.clearCallingIdentity();
            try {
                String appLabel = null;
                try {
                    final Context userContext =
                            getContext().createContextAsUser(UserHandle.of(userId), 0);
                    final PackageManager pm = userContext.getPackageManager();
                    final ApplicationInfo appInfo = pm.getApplicationInfo(pkg, 0);
                    final CharSequence label = pm.getApplicationLabel(appInfo);
                    if (!TextUtils.isEmpty(label)) {
                        appLabel = label.toString();
                    }
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                }
                final Intent intent = new Intent();
                intent.setComponent(new ComponentName(PERMISSION_PACKAGE, APPROVAL_ACTIVITY));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                intent.putExtra(EXTRA_PACKAGE_NAME, pkg);
                intent.putExtra(EXTRA_USER_ID, userId);
                intent.putExtra(EXTRA_OP, op);
                intent.putExtra(EXTRA_TEMP_MINUTES, tempMinutes);
                if (!TextUtils.isEmpty(appLabel)) {
                    intent.putExtra(EXTRA_APP_LABEL, appLabel);
                }
                try {
                    getContext().startActivityAsUser(intent, UserHandle.of(userId));
                } catch (RuntimeException firstError) {
                    int fallbackUserId = userId;
                    final UserManager um = getContext().getSystemService(UserManager.class);
                    if (um != null) {
                        final UserHandle parent = um.getProfileParent(UserHandle.of(userId));
                        if (parent != null) {
                            fallbackUserId = parent.getIdentifier();
                        }
                    }
                    if (fallbackUserId != userId) {
                        getContext().startActivityAsUser(intent, UserHandle.of(fallbackUserId));
                    } else {
                        throw firstError;
                    }
                }
            } catch (RuntimeException e) {
                Slog.w(TAG, "Unable to launch clipboard approval prompt for " + pkg, e);
                synchronized (mLock) {
                    mActivePrompts.remove(key);
                    mPendingWrites.remove(key);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        });
        return true;
    }

    private void recordAccessLog(
            @UserIdInt int userId,
            @NonNull String packageName,
            int op,
            boolean allowed,
            boolean isSystemApp) {
        final long nowElapsed = SystemClock.elapsedRealtime();
        final String dedupKey = userId + ":" + packageName + ":" + op + ":" + (allowed ? 1 : 0);
        synchronized (mLock) {
            if (!mLoggingEnabled.get(userId, true)) {
                return;
            }
            final Long prev = mLastLogTime.get(dedupKey);
            if (prev != null && (nowElapsed - prev) < LOG_DEDUP_WINDOW_MS) {
                return;
            }
            mLastLogTime.put(dedupKey, nowElapsed);
            pruneTransientMapsLocked(nowElapsed);

            ArrayDeque<AccessLogEntry> deque = mLogs.get(userId);
            if (deque == null) {
                deque = new ArrayDeque<>();
                mLogs.put(userId, deque);
            }
            deque.addFirst(new AccessLogEntry(
                    System.currentTimeMillis(), packageName, op, allowed, isSystemApp));
            while (deque.size() > MAX_LOG_ENTRIES) {
                deque.removeLast();
            }
        }
        scheduleLogPersist(userId);
    }

    private void showStatusToastThrottled(
            @UserIdInt int userId,
            @NonNull String packageName,
            int op,
            boolean allowed,
            long nowElapsed) {
        final String key = userId + ":" + packageName + ":" + op + ":" + (allowed ? 1 : 0);
        synchronized (mLock) {
            final Long last = mLastToastTime.get(key);
            if (last != null && (nowElapsed - last) < TOAST_THROTTLE_MS) {
                return;
            }
            mLastToastTime.put(key, nowElapsed);
            pruneTransientMapsLocked(nowElapsed);
        }

        mHandler.post(() -> {
            final long token = Binder.clearCallingIdentity();
            try {
                final Context userContext =
                        getContext().createContextAsUser(UserHandle.of(userId), 0);
                final PackageManager pm = userContext.getPackageManager();
                final ApplicationInfo appInfo = pm.getApplicationInfo(packageName, 0);
                final CharSequence label = pm.getApplicationLabel(appInfo);
                final String appName = TextUtils.isEmpty(label) ? packageName : label.toString();
                final Drawable rawIcon = pm.getApplicationIcon(appInfo);
                final Drawable icon = rawIcon != null
                        ? pm.getUserBadgedIcon(rawIcon, UserHandle.of(userId))
                        : null;
                final String message = formatStatusToastMessage(pm, appName, op, allowed);
                UiThread.getHandler().post(() -> {
                    try {
                        final Context baseUiContext = ActivityThread.currentActivityThread() != null
                                ? ActivityThread.currentActivityThread().getSystemUiContext()
                                : getContext();
                        final Context toastContext = new ContextThemeWrapper(
                                baseUiContext,
                                com.android.internal.R.style.Theme_DeviceDefault_DayNight);
                        final Toast toast = icon != null
                                ? Toast.makeCustomToastWithIcon(
                                        toastContext, UiThread.get().getLooper(), message,
                                        Toast.LENGTH_SHORT, icon)
                                : Toast.makeText(
                                        toastContext, UiThread.get().getLooper(), message,
                                        Toast.LENGTH_SHORT);
                        toast.show();
                    } catch (RuntimeException e) {
                        Slog.w(TAG, "Unable to display clipboard status toast for "
                                + packageName, e);
                    }
                });
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                Slog.w(TAG, "Unable to show clipboard status toast for " + packageName, e);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        });
    }

    @NonNull
    private static String formatStatusToastMessage(
            @NonNull PackageManager pm,
            @NonNull String appName,
            int op,
            boolean allowed) {
        final String resName;
        if (op == OP_READ) {
            resName = allowed ? "clipboard_toast_read_allowed" : "clipboard_toast_read_denied";
        } else {
            resName = allowed ? "clipboard_toast_write_allowed" : "clipboard_toast_write_denied";
        }
        try {
            final Resources res = pm.getResourcesForApplication(PERMISSION_PACKAGE);
            final int id = res.getIdentifier(resName, "string", PERMISSION_PACKAGE);
            if (id != 0) {
                return res.getString(id, appName);
            }
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
        }
        final boolean isZh = "zh".equals(Locale.getDefault().getLanguage());
        if (isZh) {
            final String state = allowed ? "已允许" : "已拒绝";
            final String action = op == OP_READ ? "读取了剪贴板" : "写入了剪贴板";
            return state + " " + appName + " " + action;
        }
        final String state = allowed ? "Allowed" : "Denied";
        final String action = op == OP_READ ? "reading clipboard" : "writing clipboard";
        return state + " " + appName + " " + action;
    }

    private void persistRulesForUser(@UserIdInt int userId) {
        synchronized (mRulesWriteLock) {
            final String encoded;
            synchronized (mLock) {
                final ArrayMap<String, RuleEntry> map = mRules.get(userId);
                encoded = map != null ? encodeRules(map) : "{}";
            }
            final long token = Binder.clearCallingIdentity();
            try {
                Settings.Secure.putStringForUser(
                        getContext().getContentResolver(), AVIUM_CLIPBOARD_RULES, encoded, userId);
            } catch (RuntimeException e) {
                Slog.w(TAG, "Unable to persist clipboard rules for user " + userId, e);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }

    private void handlePackageRemoved(@NonNull String packageName, int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] users;
            synchronized (mLock) {
                final int size = mRules.size();
                users = new int[size];
                for (int i = 0; i < size; i++) {
                    users[i] = mRules.keyAt(i);
                }
            }
            for (int u : users) {
                pruneRemovedPackage(packageName, u);
            }
        } else if (userId >= 0) {
            pruneRemovedPackage(packageName, userId);
        }
    }

    private void pruneRemovedPackage(@NonNull String packageName, @UserIdInt int userId) {
        ensureUserSettingsLoaded(userId);
        synchronized (mRulesWriteLock) {
            boolean rulesChanged = false;
            boolean sysChanged = false;
            String encodedRules = null;
            String encodedSys = null;
            synchronized (mLock) {
                removeTransientStateByPrefixLocked(userId + ":" + packageName + ":");
                final ArrayMap<String, RuleEntry> userRules = mRules.get(userId);
                if (userRules != null && userRules.remove(packageName) != null) {
                    rulesChanged = true;
                    encodedRules = encodeRules(userRules);
                }
                final ArraySet<String> managedSys = mManagedSystemApps.get(userId);
                if (managedSys != null && managedSys.remove(packageName)) {
                    sysChanged = true;
                    encodedSys = encodeManagedSystemApps(managedSys);
                }
            }
            if (!rulesChanged && !sysChanged) {
                return;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                final ContentResolver resolver = getContext().getContentResolver();
                if (rulesChanged) {
                    Settings.Secure.putStringForUser(
                            resolver, AVIUM_CLIPBOARD_RULES, encodedRules, userId);
                }
                if (sysChanged) {
                    Settings.Secure.putStringForUser(
                            resolver, AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS, encodedSys, userId);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }

    private void enforceCrossUserIfNeeded(int targetUserId, @NonNull String msg) {
        final int callingUserId = UserHandle.getCallingUserId();
        if (targetUserId == callingUserId) {
            return;
        }
        final Context context = getContext();
        if (context.checkCallingOrSelfPermission(Manifest.permission.INTERACT_ACROSS_USERS_FULL)
                != PackageManager.PERMISSION_GRANTED
                && context.checkCallingOrSelfPermission(Manifest.permission.INTERACT_ACROSS_USERS)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(msg + ": requires INTERACT_ACROSS_USERS for user "
                    + targetUserId);
        }
    }

    private void enforceManagePermission(int targetUserId) {
        getContext().enforceCallingOrSelfPermission(
                Manifest.permission.WRITE_SECURE_SETTINGS,
                "Managing clipboard permissions requires WRITE_SECURE_SETTINGS");
        enforceCrossUserIfNeeded(targetUserId, "Managing clipboard permissions across users");
    }

    private void enforceQueryPermission(int targetUserId) {
        final int callingUid = Binder.getCallingUid();
        if (callingUid != Process.SYSTEM_UID && callingUid != Process.ROOT_UID) {
            getContext().enforceCallingOrSelfPermission(
                    Manifest.permission.WRITE_SECURE_SETTINGS,
                    "Querying clipboard permissions requires WRITE_SECURE_SETTINGS");
        }
        enforceCrossUserIfNeeded(targetUserId, "Querying clipboard permissions across users");
    }

    private final class LocalService extends ClipboardAccessInternal {
        @Override
        public boolean checkClipboardAccess(
                int appOp,
                @Nullable String callingPackage,
                int uid,
                @UserIdInt int userId,
                boolean shouldNoteOp,
                boolean isFocused) {
            return checkClipboardAccessInternal(
                    appOp, callingPackage, uid, userId, shouldNoteOp, isFocused);
        }

        @Override
        public boolean shouldSuppressAospNotification(
                @Nullable String callingPackage, int uid, @UserIdInt int userId) {
            return shouldSuppressAospNotificationInternal(callingPackage, uid, userId);
        }

        @Override
        public boolean isWritePendingApproval(
                @Nullable String callingPackage, int uid, @UserIdInt int userId) {
            return isWritePendingApprovalInternal(callingPackage, uid, userId);
        }

        @Override
        public void stashPendingWrite(
                @Nullable String callingPackage,
                int uid,
                @UserIdInt int userId,
                @NonNull BooleanSupplier commitAction) {
            stashPendingWriteInternal(callingPackage, uid, userId, commitAction);
        }
    }

    private final class BinderService extends IClipboardAccessService.Stub {

        @Override
        public int getPolicy(String packageName, int op, int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0
                    || (op != OP_READ && op != OP_WRITE)) {
                return MODE_ASK;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                final long nowMs = System.currentTimeMillis();
                synchronized (mLock) {
                    final ArrayMap<String, RuleEntry> userRules = mRules.get(resolved);
                    final RuleEntry entry = userRules != null ? userRules.get(packageName) : null;
                    if (entry == null) {
                        return MODE_ASK;
                    }
                    final int mode = op == OP_READ ? entry.readMode : entry.writeMode;
                    final long exp = op == OP_READ ? entry.readExpiryMs : entry.writeExpiryMs;
                    if (mode == MODE_ALLOW_TEMPORARY && exp > 0L && nowMs > exp) {
                        return MODE_ASK;
                    }
                    return mode;
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public long getTemporaryExpiry(String packageName, int op, int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0
                    || (op != OP_READ && op != OP_WRITE)) {
                return 0L;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                final long nowMs = System.currentTimeMillis();
                synchronized (mLock) {
                    final ArrayMap<String, RuleEntry> userRules = mRules.get(resolved);
                    final RuleEntry entry = userRules != null ? userRules.get(packageName) : null;
                    if (entry == null) {
                        return 0L;
                    }
                    final int mode = op == OP_READ ? entry.readMode : entry.writeMode;
                    final long exp = op == OP_READ ? entry.readExpiryMs : entry.writeExpiryMs;
                    return (mode == MODE_ALLOW_TEMPORARY && exp > nowMs) ? exp : 0L;
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setPolicy(
                String packageName, int op, int mode, long durationMinutes, int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0
                    || (op != OP_READ && op != OP_WRITE)) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                if (isCoreExemptInternal(packageName, -1, resolved)) {
                    return false;
                }
                final String key = opKey(resolved, packageName, op);
                final long nowElapsed = SystemClock.elapsedRealtime();

                if (mode == MODE_DENY_ONCE) {
                    // Do not persist permanent deny; set short cooldown and revert policy to ASK.
                    synchronized (mRulesWriteLock) {
                        final String encoded;
                        synchronized (mLock) {
                            mActivePrompts.remove(key);
                            mDismissStates.remove(key);
                            mDenyCooldowns.put(key, nowElapsed + DENY_ONCE_COOLDOWN_MS);
                            if (op == OP_WRITE) {
                                mPendingWrites.remove(key);
                            }
                            final ArrayMap<String, RuleEntry> userRules = mRules.get(resolved);
                            final RuleEntry existing =
                                    userRules != null ? userRules.get(packageName) : null;
                            if (existing != null) {
                                if (op == OP_READ) {
                                    existing.readMode = MODE_ASK;
                                    existing.readExpiryMs = 0L;
                                } else {
                                    existing.writeMode = MODE_ASK;
                                    existing.writeExpiryMs = 0L;
                                }
                                if (existing.isEmpty()) {
                                    userRules.remove(packageName);
                                }
                                encoded = encodeRules(userRules);
                            } else {
                                encoded = null;
                            }
                        }
                        if (encoded != null) {
                            Settings.Secure.putStringForUser(
                                    getContext().getContentResolver(),
                                    AVIUM_CLIPBOARD_RULES,
                                    encoded,
                                    resolved);
                        }
                    }
                    return true;
                }

                final int sanitized = sanitizePersistedMode(mode);
                final long expiryMs;
                if (sanitized == MODE_ALLOW_TEMPORARY) {
                    final int defaultMin;
                    synchronized (mLock) {
                        defaultMin = mTempDurationMinutes.get(
                                resolved, DEFAULT_TEMP_DURATION_MINUTES);
                    }
                    final int minutes = durationMinutes > 0L
                            ? clampTempDuration((int) Math.min(durationMinutes, MAX_TEMP_DURATION_MINUTES))
                            : defaultMin;
                    expiryMs = System.currentTimeMillis() + minutes * 60_000L;
                } else {
                    expiryMs = 0L;
                }

                final boolean saved;
                PendingWrite pendingWrite = null;
                synchronized (mRulesWriteLock) {
                    final ArrayMap<String, RuleEntry> nextMap;
                    synchronized (mLock) {
                        mActivePrompts.remove(key);
                        mDenyCooldowns.remove(key);
                        mDismissStates.remove(key);
                        if (op == OP_WRITE) {
                            pendingWrite = mPendingWrites.remove(key);
                        }
                        final ArrayMap<String, RuleEntry> current = mRules.get(resolved);
                        nextMap = new ArrayMap<>();
                        if (current != null) {
                            for (int i = 0; i < current.size(); i++) {
                                nextMap.put(current.keyAt(i), current.valueAt(i).copy());
                            }
                        }
                        RuleEntry entry = nextMap.get(packageName);
                        if (entry == null) {
                            entry = new RuleEntry();
                        }
                        if (op == OP_READ) {
                            entry.readMode = sanitized;
                            entry.readExpiryMs = expiryMs;
                        } else {
                            entry.writeMode = sanitized;
                            entry.writeExpiryMs = expiryMs;
                        }
                        if (entry.isEmpty()) {
                            nextMap.remove(packageName);
                        } else {
                            nextMap.put(packageName, entry);
                        }
                    }
                    final String encoded = encodeRules(nextMap);
                    saved = Settings.Secure.putStringForUser(
                            getContext().getContentResolver(),
                            AVIUM_CLIPBOARD_RULES,
                            encoded,
                            resolved);
                    if (saved) {
                        synchronized (mLock) {
                            mRules.put(resolved, nextMap);
                        }
                    }
                }
                if (saved) {
                    sendLiveNotificationBroadcast(resolved, packageName, op, 0, false);
                    if (op == OP_WRITE
                            && (sanitized == MODE_ALLOW_ALWAYS
                                    || sanitized == MODE_ALLOW_FOREGROUND
                                    || sanitized == MODE_ALLOW_TEMPORARY)
                            && pendingWrite != null
                            && (nowElapsed - pendingWrite.createdElapsedMs)
                                    <= PENDING_WRITE_TTL_MS) {
                        final PendingWrite writeToCommit = pendingWrite;
                        mHandler.post(() -> {
                            if (writeToCommit.commitAction.getAsBoolean()) {
                                recordAccessLog(
                                        resolved,
                                        packageName,
                                        OP_WRITE,
                                        true,
                                        writeToCommit.isSystemApp);
                            }
                        });
                    }
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public void reportPromptDismissed(String packageName, int op, int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0
                    || (op != OP_READ && op != OP_WRITE)) {
                return;
            }
            final String key = opKey(resolved, packageName, op);
            final long nowElapsed = SystemClock.elapsedRealtime();
            final boolean escalate;
            final int tempMinutes;
            synchronized (mLock) {
                mActivePrompts.remove(key);
                if (op == OP_WRITE) {
                    mPendingWrites.remove(key);
                }
                escalate = recordUnansweredPromptLocked(key, nowElapsed);
                tempMinutes = mTempDurationMinutes.get(resolved, DEFAULT_TEMP_DURATION_MINUTES);
            }
            if (escalate) {
                sendLiveNotificationBroadcast(resolved, packageName, op, tempMinutes, true);
            }
        }

        @Override
        public String getAllRulesJson(int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (resolved < 0) {
                return "{}";
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                final long nowMs = System.currentTimeMillis();
                final ArrayMap<String, RuleEntry> snapshot = new ArrayMap<>();
                synchronized (mLock) {
                    final ArrayMap<String, RuleEntry> current = mRules.get(resolved);
                    if (current != null) {
                        for (int i = 0; i < current.size(); i++) {
                            final RuleEntry copy = current.valueAt(i).copy();
                            if (copy.readMode == MODE_ALLOW_TEMPORARY
                                    && copy.readExpiryMs > 0L && nowMs > copy.readExpiryMs) {
                                copy.readMode = MODE_ASK;
                                copy.readExpiryMs = 0L;
                            }
                            if (copy.writeMode == MODE_ALLOW_TEMPORARY
                                    && copy.writeExpiryMs > 0L && nowMs > copy.writeExpiryMs) {
                                copy.writeMode = MODE_ASK;
                                copy.writeExpiryMs = 0L;
                            }
                            if (!copy.isEmpty()) {
                                snapshot.put(current.keyAt(i), copy);
                            }
                        }
                    }
                }
                return encodeRules(snapshot);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean isSystemAppManaged(String packageName, int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                synchronized (mLock) {
                    final ArraySet<String> set = mManagedSystemApps.get(resolved);
                    return set != null && set.contains(packageName);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setSystemAppManaged(String packageName, boolean managed, int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                if (managed && isCoreExemptInternal(packageName, -1, resolved)) {
                    return false;
                }
                final ArraySet<String> nextSet;
                synchronized (mLock) {
                    final ArraySet<String> current = mManagedSystemApps.get(resolved);
                    nextSet = current != null ? new ArraySet<>(current) : new ArraySet<>();
                    if (managed) {
                        nextSet.add(packageName);
                    } else {
                        nextSet.remove(packageName);
                    }
                }
                final boolean saved = Settings.Secure.putStringForUser(
                        getContext().getContentResolver(),
                        AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS,
                        encodeManagedSystemApps(nextSet),
                        resolved);
                if (saved) {
                    synchronized (mLock) {
                        mManagedSystemApps.put(resolved, nextSet);
                    }
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public List<String> getManagedSystemApps(int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (resolved < 0) {
                return Collections.emptyList();
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                synchronized (mLock) {
                    final ArraySet<String> set = mManagedSystemApps.get(resolved);
                    return set != null ? new ArrayList<>(set) : Collections.emptyList();
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean isCoreExemptPackage(String packageName, int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0) {
                return true;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                return isCoreExemptInternal(packageName, -1, resolved);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public int getTemporaryDurationMinutes(int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (resolved < 0) {
                return DEFAULT_TEMP_DURATION_MINUTES;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                synchronized (mLock) {
                    return mTempDurationMinutes.get(resolved, DEFAULT_TEMP_DURATION_MINUTES);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setTemporaryDurationMinutes(int minutes, int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (resolved < 0) {
                return false;
            }
            final int clamped = clampTempDuration(minutes);
            final long token = Binder.clearCallingIdentity();
            try {
                final boolean saved = Settings.Secure.putIntForUser(
                        getContext().getContentResolver(),
                        AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES,
                        clamped,
                        resolved);
                if (saved) {
                    synchronized (mLock) {
                        mTempDurationMinutes.put(resolved, clamped);
                    }
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean isLoggingEnabled(int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (resolved < 0) {
                return true;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                synchronized (mLock) {
                    return mLoggingEnabled.get(resolved, true);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setLoggingEnabled(boolean enabled, int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (resolved < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                final boolean saved = Settings.Secure.putIntForUser(
                        getContext().getContentResolver(),
                        AVIUM_CLIPBOARD_LOGGING_ENABLED,
                        enabled ? 1 : 0,
                        resolved);
                if (saved) {
                    synchronized (mLock) {
                        mLoggingEnabled.put(resolved, enabled);
                    }
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public String getAccessLogsJson(int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (resolved < 0) {
                return "[]";
            }
            final long token = Binder.clearCallingIdentity();
            try {
                loadLogsFromDiskSafe(resolved);
                synchronized (mLock) {
                    return encodeLogs(mLogs.get(resolved));
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean clearAccessLogs(int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (resolved < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                synchronized (mLock) {
                    mLogs.put(resolved, new ArrayDeque<>());
                    mLogsLoaded.put(resolved, true);
                    mDirtyLogPersist.delete(resolved);
                }
                mHandler.post(() -> persistLogsToDisk(resolved));
                return true;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }
}
