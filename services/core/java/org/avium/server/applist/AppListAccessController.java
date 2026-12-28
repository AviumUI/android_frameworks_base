/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.applist;

import static org.avium.app.AppListAccessManager.MODE_ALLOW_ALL;
import static org.avium.app.AppListAccessManager.MODE_DENY;
import static org.avium.app.AppListAccessManager.MODE_FILTERED;
import static org.avium.content.ContextExt.APPLIST_ACCESS_MANAGER_SERVICE;
import static org.avium.provider.SettingsExt.Secure.AVIUM_APPLIST_LOGGING_ENABLED;
import static org.avium.provider.SettingsExt.Secure.AVIUM_APPLIST_RULES;
import static org.avium.provider.SettingsExt.Secure.AVIUM_APP_LIST_ACCESS_ENABLED;
import static org.avium.provider.SettingsExt.Secure.AVIUM_LINEAGE_HIDE_ENABLED;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.content.pm.ParceledListSlice;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Environment;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;
import android.util.SparseBooleanArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.android.server.pm.KnownPackages;
import com.android.server.pm.pkg.AndroidPackage;
import com.android.server.pm.pkg.PackageStateInternal;

import org.avium.app.IAppListAccessService;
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
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Manages per-app installed app-list visibility policies, bulk enumeration logging/attempt
 * tracking, essential system app precomputation, and LineageOS infrastructure hiding.
 *
 * @hide
 */
public class AppListAccessController extends SystemService {

    private static final String TAG = "AviumAppListController";
    private static final Uri URI_APPLIST_RULES =
            Settings.Secure.getUriFor(AVIUM_APPLIST_RULES);
    private static final Uri URI_APPLIST_LOGGING =
            Settings.Secure.getUriFor(AVIUM_APPLIST_LOGGING_ENABLED);
    private static final Uri URI_APPLIST_ACCESS_ENABLED =
            Settings.Secure.getUriFor(AVIUM_APP_LIST_ACCESS_ENABLED);
    private static final Uri URI_LINEAGE_HIDE =
            Settings.Secure.getUriFor(AVIUM_LINEAGE_HIDE_ENABLED);
    private static final Uri URI_DEFAULT_IME =
            Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD);
    private static final String PERMISSION_PACKAGE = "org.avium.permission";
    private static final String LOG_FILE_NAME = "avium_applist_logs.json";

    private static final String API_GET_INSTALLED_PACKAGES = "getInstalledPackages";
    private static final String API_GET_INSTALLED_APPLICATIONS = "getInstalledApplications";
    private static final String API_GET_PACKAGES_HOLDING_PERMISSIONS =
            "getPackagesHoldingPermissions";
    private static final String API_QUERY_INTENT_ACTIVITIES = "queryIntentActivities";

    private static final int MAX_LOG_ENTRIES = 500;
    private static final long LOG_DEDUP_WINDOW_MS = 5_000L;
    private static final long LOG_PERSIST_DELAY_MS = 2_000L;

    /** Core system packages that are always exempt from app-list filtering. */
    private static final Set<String> CORE_EXEMPT_PACKAGES = Set.of(
            "android",
            "com.android.systemui",
            "com.android.shell",
            PERMISSION_PACKAGE
    );

    /**
     * Curated fallback set of essential system apps kept visible under MODE_FILTERED so basic
     * user workflows (links, media viewing, camera, file picker, WebView, dialer, SMS,
     * package installer, Lineage user media apps) remain functional even before dynamic
     * Intent resolution finishes.
     */
    private static final Set<String> CURATED_ESSENTIAL_SYSTEM_PACKAGES = Set.of(
            // LineageOS user-facing media/browser apps
            "org.lineageos.aperture",
            "org.lineageos.glimpse",
            "org.lineageos.twelve",
            "org.lineageos.jelly",
            "org.lineageos.recorder",
            "org.lineageos.etar",
            "org.lineageos.camelot",
            // File picker / DocumentsUI / MediaProvider / PhotoPicker
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.providers.media",
            "com.android.providers.media.module",
            "com.google.android.providers.media.module",
            "com.android.photopicker",
            "com.google.android.photopicker",
            // WebView / Browser
            "com.android.webview",
            "com.google.android.webview",
            "com.android.chrome",
            "com.android.htmlviewer",
            // Dialer / SMS / Contacts / Camera / Gallery
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.messaging",
            "com.google.android.apps.messaging",
            "com.android.contacts",
            "com.google.android.contacts",
            "com.android.camera2",
            "com.android.gallery3d",
            // PackageInstaller / PermissionController / Print / CaptivePortal
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.printspooler",
            "com.android.captiveportallogin"
    );

    private static final class AccessLogEntry {
        long timestampMs;
        final String packageName;
        final String api;
        int mode;
        int total;
        int returned;

        AccessLogEntry(
                long timestampMs,
                @NonNull String packageName,
                @NonNull String api,
                int mode,
                int total,
                int returned) {
            this.timestampMs = timestampMs;
            this.packageName = packageName;
            this.api = api;
            this.mode = mode;
            this.total = total;
            this.returned = returned;
        }
    }

    private static final class AttemptEntry {
        final String packageName;
        long lastTs;
        int count;
        String lastApi;

        AttemptEntry(
                @NonNull String packageName,
                long lastTs,
                int count,
                @NonNull String lastApi) {
            this.packageName = packageName;
            this.lastTs = lastTs;
            this.count = count;
            this.lastApi = lastApi;
        }
    }

    private static final class CallerResolution {
        final boolean exempt;
        @Nullable final String packageName;

        CallerResolution(boolean exempt, @Nullable String packageName) {
            this.exempt = exempt;
            this.packageName = packageName;
        }

        static final CallerResolution EXEMPT = new CallerResolution(true, null);
    }

    private final Object mLock = new Object();

    @GuardedBy("mLock")
    private final SparseArray<ArrayMap<String, Integer>> mRules = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseBooleanArray mLoggingEnabled = new SparseBooleanArray();

    @GuardedBy("mLock")
    private final SparseArray<String> mDefaultImePackages = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseArray<Set<String>> mEssentialSystemPackages = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseArray<ArrayDeque<AccessLogEntry>> mLogs = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseArray<ArrayMap<String, AttemptEntry>> mAttempts = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseBooleanArray mLogsLoaded = new SparseBooleanArray();

    @GuardedBy("mLock")
    private final SparseBooleanArray mDirtyLogPersist = new SparseBooleanArray();

    @GuardedBy("mLock")
    private final ArrayMap<String, Long> mLastLogElapsed = new ArrayMap<>();

    private final Handler mHandler;
    private final ContentObserver mSettingsObserver;
    private final LocalService mLocalService = new LocalService();
    private final BinderService mBinderService = new BinderService();

    private volatile boolean mSystemReady = false;
    private volatile boolean mEnabled = true;
    private volatile boolean mLineageHideEnabled = true;
    private volatile PackageManagerInternal mPackageManagerInternal;

    private final BroadcastReceiver mPackageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            final String action = intent.getAction();
            final Uri data = intent.getData();
            final String packageName = data != null ? data.getSchemeSpecificPart() : null;
            final int uid = intent.getIntExtra(Intent.EXTRA_UID, -1);
            final int userId = uid >= 0 ? UserHandle.getUserId(uid) : UserHandle.USER_ALL;

            if (Intent.ACTION_PACKAGE_REMOVED.equals(action)
                    && !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    && !TextUtils.isEmpty(packageName)) {
                handlePackageRemoved(packageName, userId);
            }
            scheduleEssentialPackagesRefresh(userId);
        }
    };

    public AppListAccessController(@NonNull Context context) {
        super(context);
        mHandler = BackgroundThread.getHandler();
        mSettingsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Collection<Uri> uris, int flags, int userId) {
                boolean enabledChanged = false;
                boolean lineageChanged = false;
                boolean userSettingsChanged = false;
                boolean imeChanged = false;
                if (uris == null || uris.isEmpty()) {
                    enabledChanged = true;
                    lineageChanged = true;
                    userSettingsChanged = true;
                    imeChanged = true;
                } else {
                    for (Uri uri : uris) {
                        if (URI_APPLIST_ACCESS_ENABLED.equals(uri)) {
                            enabledChanged = true;
                        } else if (URI_LINEAGE_HIDE.equals(uri)) {
                            lineageChanged = true;
                        } else if (URI_DEFAULT_IME.equals(uri)) {
                            userSettingsChanged = true;
                            imeChanged = true;
                        } else if (URI_APPLIST_RULES.equals(uri)
                                || URI_APPLIST_LOGGING.equals(uri)) {
                            userSettingsChanged = true;
                        }
                    }
                }
                if (enabledChanged) {
                    reloadAppListEnabledSettingSafe();
                }
                if (lineageChanged) {
                    reloadLineageHideSettingSafe();
                }
                if (userSettingsChanged) {
                    reloadUserSettings(userId, imeChanged);
                }
            }
        };
    }

    @Override
    public void onStart() {
        publishLocalService(AppListAccessInternal.class, mLocalService);
        publishBinderService(APPLIST_ACCESS_MANAGER_SERVICE, mBinderService);
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_SYSTEM_SERVICES_READY) {
            mPackageManagerInternal = LocalServices.getService(PackageManagerInternal.class);
            observeSettings();
            registerPackageReceiver();
            mSystemReady = true;
            reloadAppListEnabledSettingSafe();
            reloadLineageHideSettingSafe();
            loadUserSettingsSafe(UserHandle.USER_SYSTEM);
        } else if (phase == PHASE_THIRD_PARTY_APPS_CAN_START
                || phase == PHASE_BOOT_COMPLETED) {
            scheduleEssentialPackagesRefresh(UserHandle.USER_SYSTEM);
        }
    }

    @Override
    public void onUserStarting(@NonNull TargetUser user) {
        if (!mSystemReady) {
            return;
        }
        reloadAppListEnabledSettingSafe();
        loadUserSettingsSafe(user.getUserIdentifier());
    }

    @Override
    public void onUserSwitching(@Nullable TargetUser from, @NonNull TargetUser to) {
        if (!mSystemReady) {
            return;
        }
        reloadAppListEnabledSettingSafe();
        loadUserSettingsSafe(to.getUserIdentifier());
    }

    @Override
    public void onUserUnlocking(@NonNull TargetUser user) {
        if (!mSystemReady) {
            return;
        }
        final int userId = user.getUserIdentifier();
        loadUserSettingsSafe(userId);
        mHandler.post(() -> {
            loadLogsFromDiskSafe(userId);
            refreshEssentialSystemPackages(userId);
        });
    }

    @Override
    public void onUserStopped(@NonNull TargetUser user) {
        final int userId = user.getUserIdentifier();
        final String prefix = userId + ":";
        synchronized (mLock) {
            mRules.remove(userId);
            mLoggingEnabled.delete(userId);
            mDefaultImePackages.remove(userId);
            mEssentialSystemPackages.remove(userId);
            mLogs.remove(userId);
            mAttempts.remove(userId);
            mLogsLoaded.delete(userId);
            mDirtyLogPersist.delete(userId);
            for (int i = mLastLogElapsed.size() - 1; i >= 0; i--) {
                if (mLastLogElapsed.keyAt(i).startsWith(prefix)) {
                    mLastLogElapsed.removeAt(i);
                }
            }
        }
    }

    @Nullable
    private PackageManagerInternal getPackageManagerInternal() {
        PackageManagerInternal pmi = mPackageManagerInternal;
        if (pmi == null) {
            pmi = LocalServices.getService(PackageManagerInternal.class);
            if (pmi != null) {
                mPackageManagerInternal = pmi;
            }
        }
        return pmi;
    }

    private void observeSettings() {
        final ContentResolver resolver = getContext().getContentResolver();
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_APPLIST_RULES),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_APPLIST_LOGGING_ENABLED),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_APP_LIST_ACCESS_ENABLED),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_LINEAGE_HIDE_ENABLED),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false, mSettingsObserver, UserHandle.USER_ALL);
    }

    private void registerPackageReceiver() {
        final IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        getContext().registerReceiverAsUser(
                mPackageReceiver, UserHandle.ALL, filter, null, mHandler);
    }

    private void reloadAppListEnabledSettingSafe() {
        final long token = Binder.clearCallingIdentity();
        try {
            final ContentResolver resolver = getContext().getContentResolver();
            mEnabled = Settings.Secure.getIntForUser(
                    resolver, AVIUM_APP_LIST_ACCESS_ENABLED, 1, UserHandle.USER_SYSTEM) != 0;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to load app-list access enabled setting", e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void reloadLineageHideSettingSafe() {
        final long token = Binder.clearCallingIdentity();
        try {
            final ContentResolver resolver = getContext().getContentResolver();
            mLineageHideEnabled = Settings.Secure.getIntForUser(
                    resolver, AVIUM_LINEAGE_HIDE_ENABLED, 1, UserHandle.USER_SYSTEM) != 0;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to load LineageOS hiding setting", e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void reloadUserSettings(int userId, boolean refreshEssentialPackages) {
        if (userId == UserHandle.USER_ALL) {
            final int[] loadedUsers;
            synchronized (mLock) {
                loadedUsers = new int[mRules.size()];
                for (int i = 0; i < mRules.size(); i++) {
                    loadedUsers[i] = mRules.keyAt(i);
                }
            }
            for (int u : loadedUsers) {
                loadUserSettingsSafe(u);
                if (refreshEssentialPackages) {
                    scheduleEssentialPackagesRefresh(u);
                }
            }
        } else if (userId >= 0) {
            loadUserSettingsSafe(userId);
            if (refreshEssentialPackages) {
                scheduleEssentialPackagesRefresh(userId);
            }
        }
    }

    private void ensureUserSettingsLoaded(@UserIdInt int userId) {
        if (userId < 0) {
            return;
        }
        synchronized (mLock) {
            if (mRules.indexOfKey(userId) >= 0) {
                return;
            }
        }
        loadUserSettingsSafe(userId);
    }

    private void loadUserSettingsSafe(@UserIdInt int userId) {
        if (userId < 0) {
            return;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            final ContentResolver resolver = getContext().getContentResolver();
            final ArrayMap<String, Integer> rules = parseRules(
                    Settings.Secure.getStringForUser(resolver, AVIUM_APPLIST_RULES, userId));
            final boolean loggingEnabled = Settings.Secure.getIntForUser(
                    resolver, AVIUM_APPLIST_LOGGING_ENABLED, 1, userId) != 0;
            final String defaultIme = extractPackageName(
                    Settings.Secure.getStringForUser(
                            resolver, Settings.Secure.DEFAULT_INPUT_METHOD, userId));
            synchronized (mLock) {
                mRules.put(userId, rules);
                mLoggingEnabled.put(userId, loggingEnabled);
                if (defaultIme != null) {
                    mDefaultImePackages.put(userId, defaultIme);
                } else {
                    mDefaultImePackages.remove(userId);
                }
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to load app-list access settings for user " + userId, e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    @Nullable
    private static String extractPackageName(@Nullable String flattenedComponent) {
        if (TextUtils.isEmpty(flattenedComponent)) {
            return null;
        }
        final ComponentName cn = ComponentName.unflattenFromString(flattenedComponent);
        return cn != null ? cn.getPackageName() : null;
    }

    private static boolean isValidMode(int mode) {
        return mode == MODE_FILTERED || mode == MODE_ALLOW_ALL || mode == MODE_DENY;
    }

    @NonNull
    private static ArrayMap<String, Integer> parseRules(@Nullable String raw) {
        final ArrayMap<String, Integer> result = new ArrayMap<>();
        if (TextUtils.isEmpty(raw)) {
            return result;
        }
        try {
            final JSONObject root = new JSONObject(raw);
            final Iterator<String> it = root.keys();
            while (it.hasNext()) {
                final String pkg = it.next();
                if (TextUtils.isEmpty(pkg)) {
                    continue;
                }
                final int mode = root.optInt(pkg, MODE_FILTERED);
                if (mode == MODE_ALLOW_ALL || mode == MODE_DENY) {
                    result.put(pkg, mode);
                }
            }
        } catch (JSONException e) {
            Slog.w(TAG, "Malformed app-list rules JSON", e);
        }
        return result;
    }

    @NonNull
    private static String encodeRules(@Nullable ArrayMap<String, Integer> rules) {
        final JSONObject root = new JSONObject();
        if (rules != null) {
            for (int i = 0; i < rules.size(); i++) {
                final int mode = rules.valueAt(i);
                if (mode == MODE_ALLOW_ALL || mode == MODE_DENY) {
                    try {
                        root.put(rules.keyAt(i), mode);
                    } catch (JSONException ignored) {
                    }
                }
            }
        }
        return root.toString();
    }

    private void scheduleEssentialPackagesRefresh(int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] users;
            synchronized (mLock) {
                users = new int[mEssentialSystemPackages.size()];
                for (int i = 0; i < mEssentialSystemPackages.size(); i++) {
                    users[i] = mEssentialSystemPackages.keyAt(i);
                }
            }
            if (users.length == 0) {
                mHandler.post(() -> refreshEssentialSystemPackages(UserHandle.USER_SYSTEM));
            } else {
                for (int u : users) {
                    mHandler.post(() -> refreshEssentialSystemPackages(u));
                }
            }
        } else if (userId >= 0) {
            mHandler.post(() -> refreshEssentialSystemPackages(userId));
        }
    }

    private void refreshEssentialSystemPackages(@UserIdInt int userId) {
        if (!mSystemReady || userId < 0) {
            return;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            final ArraySet<String> computed = new ArraySet<>(CURATED_ESSENTIAL_SYSTEM_PACKAGES);
            final PackageManager pm = getContext().getPackageManager();
            if (pm != null) {
                final Intent[] probes = new Intent[] {
                        new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
                        new Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")),
                        new Intent(Intent.ACTION_VIEW).setType("image/*"),
                        new Intent(Intent.ACTION_VIEW).setType("video/*"),
                        new Intent(Intent.ACTION_VIEW).setType("audio/*"),
                        new Intent(Intent.ACTION_VIEW).setType("application/pdf"),
                        new Intent(MediaStore.ACTION_IMAGE_CAPTURE),
                        new Intent(MediaStore.ACTION_VIDEO_CAPTURE),
                        new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"),
                        new Intent(Intent.ACTION_GET_CONTENT).setType("*/*"),
                        new Intent(MediaStore.ACTION_PICK_IMAGES),
                        new Intent(Intent.ACTION_DIAL, Uri.parse("tel:123")),
                        new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:123")),
                        new Intent(Intent.ACTION_VIEW)
                                .setType("application/vnd.android.package-archive"),
                };
                for (Intent probe : probes) {
                    try {
                        final List<ResolveInfo> resolved = pm.queryIntentActivitiesAsUser(
                                probe, PackageManager.MATCH_SYSTEM_ONLY, userId);
                        if (resolved != null) {
                            for (int i = 0; i < resolved.size(); i++) {
                                final ActivityInfo ai = resolved.get(i).activityInfo;
                                if (ai != null && !TextUtils.isEmpty(ai.packageName)) {
                                    computed.add(ai.packageName);
                                }
                            }
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }

            final PackageManagerInternal pmi = getPackageManagerInternal();
            if (pmi != null) {
                addKnownPackages(computed, pmi, KnownPackages.PACKAGE_INSTALLER, userId);
                addKnownPackages(computed, pmi, KnownPackages.PACKAGE_BROWSER, userId);
                addKnownPackages(computed, pmi, KnownPackages.PACKAGE_DOCUMENTER, userId);
                addKnownPackages(computed, pmi, KnownPackages.PACKAGE_PERMISSION_CONTROLLER, userId);
            }

            final ContentResolver resolver = getContext().getContentResolver();
            final String webViewPkg = Settings.Global.getString(
                    resolver, Settings.Global.WEBVIEW_PROVIDER);
            if (!TextUtils.isEmpty(webViewPkg)) {
                computed.add(webViewPkg);
            }

            final String defaultIme = extractPackageName(
                    Settings.Secure.getStringForUser(
                            resolver, Settings.Secure.DEFAULT_INPUT_METHOD, userId));
            if (!TextUtils.isEmpty(defaultIme)) {
                computed.add(defaultIme);
            }

            // Never include hidden LineageOS infrastructure packages in the essential set.
            for (int i = computed.size() - 1; i >= 0; i--) {
                if (AppListAccessHook.isHiddenLineageInfraPackage(computed.valueAt(i))) {
                    computed.removeAt(i);
                }
            }

            final Set<String> snapshot = Collections.unmodifiableSet(computed);
            synchronized (mLock) {
                mEssentialSystemPackages.put(userId, snapshot);
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to refresh essential system packages for user " + userId, e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static void addKnownPackages(
            @NonNull ArraySet<String> target,
            @NonNull PackageManagerInternal pmi,
            int knownPackageId,
            @UserIdInt int userId) {
        final String[] pkgs = pmi.getKnownPackageNames(knownPackageId, userId);
        if (pkgs != null) {
            for (String p : pkgs) {
                if (!TextUtils.isEmpty(p)) {
                    target.add(p);
                }
            }
        }
    }

    @NonNull
    private Set<String> getEssentialSystemPackages(@UserIdInt int userId) {
        synchronized (mLock) {
            final Set<String> cached = mEssentialSystemPackages.get(userId);
            if (cached != null) {
                return cached;
            }
        }
        return CURATED_ESSENTIAL_SYSTEM_PACKAGES;
    }

    private boolean isThirdPartyCallerInternal(int callingUid) {
        final int effectiveUid = Process.isSdkSandboxUid(callingUid)
                ? Process.getAppUidForSdkSandboxUid(callingUid)
                : callingUid;
        final int appId = UserHandle.getAppId(effectiveUid);
        if (appId < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return false;
        }
        final List<AndroidPackage> pkgs = pmi.getPackagesForAppId(appId);
        if (pkgs == null || pkgs.isEmpty()) {
            return false;
        }
        boolean hasValidPackage = false;
        for (int i = 0; i < pkgs.size(); i++) {
            final AndroidPackage pkg = pkgs.get(i);
            if (pkg == null || pkg.isSignedWithPlatformKey()) {
                return false;
            }
            final String pkgName = pkg.getPackageName();
            if (TextUtils.isEmpty(pkgName)) {
                return false;
            }
            final PackageStateInternal ps = pmi.getPackageStateInternal(pkgName);
            if (ps == null || AppListAccessHook.isSystemOrPrivilegedOrPlatform(ps)) {
                return false;
            }
            hasValidPackage = true;
        }
        return hasValidPackage;
    }

    @NonNull
    private CallerResolution resolveCallerForAppList(int callingUid, @UserIdInt int userId) {
        final int effectiveUid = Process.isSdkSandboxUid(callingUid)
                ? Process.getAppUidForSdkSandboxUid(callingUid)
                : callingUid;
        final int appId = UserHandle.getAppId(effectiveUid);
        if (appId < Process.FIRST_APPLICATION_UID) {
            return CallerResolution.EXEMPT;
        }
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return CallerResolution.EXEMPT;
        }
        final List<AndroidPackage> pkgs = pmi.getPackagesForAppId(appId);
        if (pkgs == null || pkgs.isEmpty()) {
            return CallerResolution.EXEMPT;
        }
        String firstPkg = null;
        for (int i = 0; i < pkgs.size(); i++) {
            final AndroidPackage pkg = pkgs.get(i);
            if (pkg == null || pkg.isSignedWithPlatformKey()) {
                return CallerResolution.EXEMPT;
            }
            final String pkgName = pkg.getPackageName();
            if (TextUtils.isEmpty(pkgName)) {
                return CallerResolution.EXEMPT;
            }
            final PackageStateInternal ps = pmi.getPackageStateInternal(pkgName);
            if (ps == null
                    || AppListAccessHook.isSystemOrPrivilegedOrPlatform(ps)
                    || isRoleOrCoreExempt(pkgName, userId, pmi)) {
                return CallerResolution.EXEMPT;
            }
            if (firstPkg == null) {
                firstPkg = pkgName;
            }
        }
        return firstPkg != null
                ? new CallerResolution(false, firstPkg)
                : CallerResolution.EXEMPT;
    }

    private boolean isRoleOrCoreExempt(
            @Nullable String packageName,
            @UserIdInt int userId,
            @NonNull PackageManagerInternal pmi) {
        if (TextUtils.isEmpty(packageName)) {
            return true;
        }
        if (CORE_EXEMPT_PACKAGES.contains(packageName)) {
            return true;
        }
        final int effectiveUserId = userId >= 0 ? userId : UserHandle.USER_SYSTEM;
        synchronized (mLock) {
            final String defaultIme = mDefaultImePackages.get(effectiveUserId);
            if (packageName.equals(defaultIme)) {
                return true;
            }
        }
        final long token = Binder.clearCallingIdentity();
        try {
            final ComponentName defaultHome = pmi.getDefaultHomeActivity(effectiveUserId);
            if (defaultHome != null && packageName.equals(defaultHome.getPackageName())) {
                return true;
            }
            if (containsPackage(pmi.getKnownPackageNames(
                    KnownPackages.PACKAGE_INSTALLER, effectiveUserId), packageName)) {
                return true;
            }
            if (containsPackage(pmi.getKnownPackageNames(
                    KnownPackages.PACKAGE_PERMISSION_CONTROLLER, effectiveUserId), packageName)) {
                return true;
            }
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean containsPackage(@Nullable String[] packages, @NonNull String target) {
        if (packages == null) {
            return false;
        }
        for (String p : packages) {
            if (target.equals(p)) {
                return true;
            }
        }
        return false;
    }

    private boolean isCoreExemptPackageInternal(
            @Nullable String packageName, @UserIdInt int userId) {
        if (TextUtils.isEmpty(packageName)) {
            return true;
        }
        if (CORE_EXEMPT_PACKAGES.contains(packageName)) {
            return true;
        }
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return true;
        }
        final PackageStateInternal ps = pmi.getPackageStateInternal(packageName);
        if (ps != null) {
            if (ps.getAppId() < Process.FIRST_APPLICATION_UID
                    || AppListAccessHook.isSystemOrPrivilegedOrPlatform(ps)) {
                return true;
            }
        }
        return isRoleOrCoreExempt(packageName, userId, pmi);
    }

    private int getPolicyForCaller(@NonNull String callerPkg, @UserIdInt int userId) {
        boolean needsAsyncLoad = false;
        final int result;
        synchronized (mLock) {
            final ArrayMap<String, Integer> userRules = mRules.get(userId);
            if (userRules == null) {
                needsAsyncLoad = true;
                result = MODE_FILTERED;
            } else {
                final Integer mode = userRules.get(callerPkg);
                result = mode != null ? mode : MODE_FILTERED;
            }
        }
        if (needsAsyncLoad && userId >= 0) {
            mHandler.post(() -> loadUserSettingsSafe(userId));
        }
        return result;
    }

    private static boolean isSameCaller(
            @Nullable String entryPkg,
            int entryUid,
            @NonNull String callerPkg,
            int callingUid) {
        if (entryUid >= 0 && entryUid == callingUid) {
            return true;
        }
        return callerPkg.equals(entryPkg);
    }

    private boolean isSystemAppFlagged(
            @Nullable String pkgName, @Nullable ApplicationInfo ai) {
        if (ai != null) {
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        }
        if (TextUtils.isEmpty(pkgName)) {
            return true;
        }
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return true;
        }
        final PackageStateInternal ps = pmi.getPackageStateInternal(pkgName);
        return ps == null || ps.isSystem() || ps.isUpdatedSystemApp();
    }

    private boolean shouldKeepEntry(
            int mode,
            @Nullable String entryPkg,
            int entryUid,
            @Nullable ApplicationInfo entryAppInfo,
            @NonNull String callerPkg,
            int callingUid,
            @NonNull Set<String> essentialSystemApps) {
        if (TextUtils.isEmpty(entryPkg)) {
            return false;
        }
        if (isSameCaller(entryPkg, entryUid, callerPkg, callingUid)) {
            return true;
        }
        if (mode == MODE_DENY) {
            return false;
        }
        if (mLineageHideEnabled && AppListAccessHook.isHiddenLineageInfraPackage(entryPkg)) {
            return false;
        }
        if (mode == MODE_ALLOW_ALL) {
            return true;
        }
        // MODE_FILTERED: keep user-installed apps + precomputed essential system apps.
        if (!isSystemAppFlagged(entryPkg, entryAppInfo)) {
            return true;
        }
        return essentialSystemApps.contains(entryPkg);
    }

    @NonNull
    private ParceledListSlice<PackageInfo> filterInstalledPackagesInternal(
            @NonNull ParceledListSlice<PackageInfo> slice,
            int callingUid,
            @UserIdInt int userId) {
        if (!mEnabled) {
            return slice;
        }
        if (!mSystemReady) {
            return slice;
        }
        final int callerUserId = UserHandle.getUserId(callingUid);
        final int targetUserId = userId >= 0 ? userId : callerUserId;
        final CallerResolution caller = resolveCallerForAppList(callingUid, callerUserId);
        if (caller.exempt || caller.packageName == null) {
            return slice;
        }
        final List<PackageInfo> input = slice.getList();
        if (input == null) {
            return slice;
        }
        final int total = input.size();
        final int mode = getPolicyForCaller(caller.packageName, callerUserId);
        final Set<String> essential = mode == MODE_FILTERED
                ? getEssentialSystemPackages(targetUserId)
                : Collections.emptySet();

        final ArrayList<PackageInfo> filtered = new ArrayList<>(Math.min(total, 64));
        for (int i = 0; i < total; i++) {
            final PackageInfo pi = input.get(i);
            if (pi == null) {
                continue;
            }
            final ApplicationInfo ai = pi.applicationInfo;
            final int entryUid = ai != null ? ai.uid : -1;
            if (shouldKeepEntry(mode, pi.packageName, entryUid, ai,
                    caller.packageName, callingUid, essential)) {
                filtered.add(pi);
            }
        }
        recordAccessAttempt(callerUserId, caller.packageName,
                API_GET_INSTALLED_PACKAGES, mode, total, filtered.size());
        return new ParceledListSlice<>(filtered);
    }

    @NonNull
    private List<ApplicationInfo> filterInstalledApplicationsInternal(
            @NonNull List<ApplicationInfo> input,
            int callingUid,
            @UserIdInt int userId) {
        if (!mEnabled) {
            return input;
        }
        if (!mSystemReady) {
            return input;
        }
        final int callerUserId = UserHandle.getUserId(callingUid);
        final int targetUserId = userId >= 0 ? userId : callerUserId;
        final CallerResolution caller = resolveCallerForAppList(callingUid, callerUserId);
        if (caller.exempt || caller.packageName == null) {
            return input;
        }
        final int total = input.size();
        final int mode = getPolicyForCaller(caller.packageName, callerUserId);
        final Set<String> essential = mode == MODE_FILTERED
                ? getEssentialSystemPackages(targetUserId)
                : Collections.emptySet();

        final ArrayList<ApplicationInfo> filtered = new ArrayList<>(Math.min(total, 64));
        for (int i = 0; i < total; i++) {
            final ApplicationInfo ai = input.get(i);
            if (ai == null) {
                continue;
            }
            if (shouldKeepEntry(mode, ai.packageName, ai.uid, ai,
                    caller.packageName, callingUid, essential)) {
                filtered.add(ai);
            }
        }
        recordAccessAttempt(callerUserId, caller.packageName,
                API_GET_INSTALLED_APPLICATIONS, mode, total, filtered.size());
        return filtered;
    }

    @NonNull
    private List<PackageInfo> filterPackagesHoldingPermissionsInternal(
            @NonNull List<PackageInfo> input,
            int callingUid,
            @UserIdInt int userId) {
        if (!mEnabled) {
            return input;
        }
        if (!mSystemReady) {
            return input;
        }
        final int callerUserId = UserHandle.getUserId(callingUid);
        final int targetUserId = userId >= 0 ? userId : callerUserId;
        final CallerResolution caller = resolveCallerForAppList(callingUid, callerUserId);
        if (caller.exempt || caller.packageName == null) {
            return input;
        }
        final int total = input.size();
        final int mode = getPolicyForCaller(caller.packageName, callerUserId);
        final Set<String> essential = mode == MODE_FILTERED
                ? getEssentialSystemPackages(targetUserId)
                : Collections.emptySet();

        final ArrayList<PackageInfo> filtered = new ArrayList<>(Math.min(total, 64));
        for (int i = 0; i < total; i++) {
            final PackageInfo pi = input.get(i);
            if (pi == null) {
                continue;
            }
            final ApplicationInfo ai = pi.applicationInfo;
            final int entryUid = ai != null ? ai.uid : -1;
            if (shouldKeepEntry(mode, pi.packageName, entryUid, ai,
                    caller.packageName, callingUid, essential)) {
                filtered.add(pi);
            }
        }
        recordAccessAttempt(callerUserId, caller.packageName,
                API_GET_PACKAGES_HOLDING_PERMISSIONS, mode, total, filtered.size());
        return filtered;
    }

    @NonNull
    private List<ResolveInfo> filterLauncherActivitiesInternal(
            @NonNull List<ResolveInfo> input,
            int callingUid,
            @UserIdInt int userId) {
        if (!mEnabled) {
            return input;
        }
        if (!mSystemReady) {
            return input;
        }
        final int callerUserId = UserHandle.getUserId(callingUid);
        final int targetUserId = userId >= 0 ? userId : callerUserId;
        final CallerResolution caller = resolveCallerForAppList(callingUid, callerUserId);
        if (caller.exempt || caller.packageName == null) {
            return input;
        }
        final int total = input.size();
        final int mode = getPolicyForCaller(caller.packageName, callerUserId);
        final Set<String> essential = mode == MODE_FILTERED
                ? getEssentialSystemPackages(targetUserId)
                : Collections.emptySet();

        final ArrayList<ResolveInfo> filtered = new ArrayList<>(Math.min(total, 64));
        for (int i = 0; i < total; i++) {
            final ResolveInfo ri = input.get(i);
            if (ri == null || ri.activityInfo == null) {
                continue;
            }
            final ActivityInfo act = ri.activityInfo;
            final ApplicationInfo ai = act.applicationInfo;
            final int entryUid = ai != null ? ai.uid : -1;
            if (shouldKeepEntry(mode, act.packageName, entryUid, ai,
                    caller.packageName, callingUid, essential)) {
                filtered.add(ri);
            }
        }
        recordAccessAttempt(callerUserId, caller.packageName,
                API_QUERY_INTENT_ACTIVITIES, mode, total, filtered.size());
        return filtered;
    }

    private void recordAccessAttempt(
            @UserIdInt int userId,
            @NonNull String packageName,
            @NonNull String api,
            int mode,
            int total,
            int returned) {
        final long nowMs = System.currentTimeMillis();
        final long nowElapsed = SystemClock.elapsedRealtime();
        final String dedupKey = userId + ":" + packageName + ":" + api;
        boolean shouldSchedulePersist = false;

        synchronized (mLock) {
            if (!mLoggingEnabled.get(userId, true)) {
                return;
            }
            ArrayMap<String, AttemptEntry> userAttempts = mAttempts.get(userId);
            if (userAttempts == null) {
                userAttempts = new ArrayMap<>();
                mAttempts.put(userId, userAttempts);
            }
            final AttemptEntry existingAttempt = userAttempts.get(packageName);
            if (existingAttempt != null) {
                existingAttempt.count++;
                existingAttempt.lastTs = nowMs;
                existingAttempt.lastApi = api;
            } else {
                userAttempts.put(packageName, new AttemptEntry(packageName, nowMs, 1, api));
            }

            final Long lastElapsed = mLastLogElapsed.get(dedupKey);
            final boolean isBurstDup =
                    lastElapsed != null && (nowElapsed - lastElapsed) < LOG_DEDUP_WINDOW_MS;
            mLastLogElapsed.put(dedupKey, nowElapsed);
            if (mLastLogElapsed.size() > 256) {
                for (int i = mLastLogElapsed.size() - 1; i >= 0; i--) {
                    if ((nowElapsed - mLastLogElapsed.valueAt(i)) >= LOG_DEDUP_WINDOW_MS) {
                        mLastLogElapsed.removeAt(i);
                    }
                }
            }

            ArrayDeque<AccessLogEntry> userLogs = mLogs.get(userId);
            if (userLogs == null) {
                userLogs = new ArrayDeque<>();
                mLogs.put(userId, userLogs);
            }

            if (isBurstDup) {
                // Update the newest matching entry in-place rather than flooding the log.
                boolean updated = false;
                for (AccessLogEntry entry : userLogs) {
                    if (packageName.equals(entry.packageName) && api.equals(entry.api)) {
                        entry.timestampMs = nowMs;
                        entry.mode = mode;
                        entry.total = total;
                        entry.returned = returned;
                        updated = true;
                        break;
                    }
                }
                if (!updated) {
                    userLogs.addFirst(
                            new AccessLogEntry(nowMs, packageName, api, mode, total, returned));
                }
            } else {
                userLogs.addFirst(
                        new AccessLogEntry(nowMs, packageName, api, mode, total, returned));
            }
            while (userLogs.size() > MAX_LOG_ENTRIES) {
                userLogs.removeLast();
            }

            if (!mDirtyLogPersist.get(userId, false)) {
                mDirtyLogPersist.put(userId, true);
                shouldSchedulePersist = true;
            }
        }

        if (shouldSchedulePersist) {
            mHandler.postDelayed(() -> persistLogsToDisk(userId), LOG_PERSIST_DELAY_MS);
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

        final ArrayDeque<AccessLogEntry> diskLogs = new ArrayDeque<>();
        final ArrayMap<String, AttemptEntry> diskAttempts = new ArrayMap<>();
        final File file = getLogFile(userId);
        if (file.exists()) {
            final AtomicFile atomicFile = new AtomicFile(file);
            try {
                final byte[] bytes = atomicFile.readFully();
                final String content = new String(bytes, StandardCharsets.UTF_8).trim();
                if (!content.isEmpty()) {
                    parsePersistedState(content, diskLogs, diskAttempts);
                }
            } catch (IOException | RuntimeException e) {
                Slog.w(TAG, "Unable to read app-list logs for user " + userId, e);
            }
        }

        synchronized (mLock) {
            if (mLogsLoaded.get(userId, false)) {
                return;
            }
            ArrayDeque<AccessLogEntry> currentLogs = mLogs.get(userId);
            if (currentLogs == null) {
                currentLogs = new ArrayDeque<>();
                mLogs.put(userId, currentLogs);
            }
            for (AccessLogEntry entry : diskLogs) {
                if (currentLogs.size() >= MAX_LOG_ENTRIES) {
                    break;
                }
                currentLogs.addLast(entry);
            }

            ArrayMap<String, AttemptEntry> currentAttempts = mAttempts.get(userId);
            if (currentAttempts == null) {
                currentAttempts = new ArrayMap<>();
                mAttempts.put(userId, currentAttempts);
            }
            for (int i = 0; i < diskAttempts.size(); i++) {
                final String pkg = diskAttempts.keyAt(i);
                final AttemptEntry disk = diskAttempts.valueAt(i);
                final AttemptEntry mem = currentAttempts.get(pkg);
                if (mem == null) {
                    currentAttempts.put(pkg, disk);
                } else {
                    mem.count += disk.count;
                    if (disk.lastTs > mem.lastTs) {
                        mem.lastTs = disk.lastTs;
                        mem.lastApi = disk.lastApi;
                    }
                }
            }
            mLogsLoaded.put(userId, true);
        }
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
            payload = encodePersistedState(mLogs.get(userId), mAttempts.get(userId));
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
            Slog.w(TAG, "Unable to persist app-list logs for user " + userId, e);
        }
    }

    @NonNull
    private static File getLogFile(@UserIdInt int userId) {
        return new File(Environment.getDataSystemCeDirectory(userId), LOG_FILE_NAME);
    }

    @NonNull
    private static String encodePersistedState(
            @Nullable ArrayDeque<AccessLogEntry> logs,
            @Nullable ArrayMap<String, AttemptEntry> attempts) {
        final JSONObject root = new JSONObject();
        try {
            root.put("logs", encodeLogsArray(logs));
            final JSONArray attArr = new JSONArray();
            if (attempts != null) {
                for (int i = 0; i < attempts.size(); i++) {
                    final AttemptEntry a = attempts.valueAt(i);
                    final JSONObject o = new JSONObject();
                    o.put("pkg", a.packageName);
                    o.put("lastTs", a.lastTs);
                    o.put("count", a.count);
                    o.put("lastApi", a.lastApi);
                    attArr.put(o);
                }
            }
            root.put("attempts", attArr);
        } catch (JSONException ignored) {
        }
        return root.toString();
    }

    private static void parsePersistedState(
            @NonNull String content,
            @NonNull ArrayDeque<AccessLogEntry> outLogs,
            @NonNull ArrayMap<String, AttemptEntry> outAttempts) {
        try {
            if (content.startsWith("[")) {
                parseLogsArray(new JSONArray(content), outLogs);
                return;
            }
            final JSONObject root = new JSONObject(content);
            final JSONArray logsArr = root.optJSONArray("logs");
            if (logsArr != null) {
                parseLogsArray(logsArr, outLogs);
            }
            final JSONArray attArr = root.optJSONArray("attempts");
            if (attArr != null) {
                for (int i = 0; i < attArr.length(); i++) {
                    final JSONObject o = attArr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    final String pkg = o.optString("pkg", null);
                    if (TextUtils.isEmpty(pkg)) {
                        continue;
                    }
                    final long lastTs = o.optLong("lastTs", 0L);
                    final int count = Math.max(1, o.optInt("count", 1));
                    final String lastApi = o.optString("lastApi", API_GET_INSTALLED_PACKAGES);
                    outAttempts.put(pkg, new AttemptEntry(pkg, lastTs, count, lastApi));
                }
            }
        } catch (JSONException e) {
            Slog.w(TAG, "Malformed persisted app-list log JSON", e);
        }
    }

    private static void parseLogsArray(
            @NonNull JSONArray arr, @NonNull ArrayDeque<AccessLogEntry> outLogs) {
        final int limit = Math.min(arr.length(), MAX_LOG_ENTRIES);
        for (int i = 0; i < limit; i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            final String pkg = o.optString("pkg", null);
            if (TextUtils.isEmpty(pkg)) {
                continue;
            }
            outLogs.addLast(new AccessLogEntry(
                    o.optLong("ts", 0L),
                    pkg,
                    o.optString("api", API_GET_INSTALLED_PACKAGES),
                    o.optInt("mode", MODE_FILTERED),
                    o.optInt("total", 0),
                    o.optInt("returned", 0)));
        }
    }

    @NonNull
    private static JSONArray encodeLogsArray(@Nullable ArrayDeque<AccessLogEntry> logs) {
        final JSONArray arr = new JSONArray();
        if (logs != null) {
            for (AccessLogEntry e : logs) {
                final JSONObject obj = new JSONObject();
                try {
                    obj.put("pkg", e.packageName);
                    obj.put("ts", e.timestampMs);
                    obj.put("api", e.api);
                    obj.put("mode", e.mode);
                    obj.put("total", e.total);
                    obj.put("returned", e.returned);
                    arr.put(obj);
                } catch (JSONException ignored) {
                }
            }
        }
        return arr;
    }

    private void handlePackageRemoved(@NonNull String packageName, int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] users;
            synchronized (mLock) {
                final android.util.ArraySet<Integer> userSet = new android.util.ArraySet<>();
                for (int i = 0; i < mRules.size(); i++) {
                    userSet.add(mRules.keyAt(i));
                }
                for (int i = 0; i < mAttempts.size(); i++) {
                    userSet.add(mAttempts.keyAt(i));
                }
                users = new int[userSet.size()];
                for (int i = 0; i < userSet.size(); i++) {
                    users[i] = userSet.valueAt(i);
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
        String encodedRules = null;
        boolean shouldScheduleLogPersist = false;
        final String dedupPrefix = userId + ":" + packageName + ":";
        synchronized (mLock) {
            final ArrayMap<String, Integer> userRules = mRules.get(userId);
            if (userRules != null && userRules.remove(packageName) != null) {
                encodedRules = encodeRules(userRules);
            }
            final ArrayMap<String, AttemptEntry> userAttempts = mAttempts.get(userId);
            if (userAttempts != null && userAttempts.remove(packageName) != null) {
                if (!mDirtyLogPersist.get(userId, false)) {
                    mDirtyLogPersist.put(userId, true);
                    shouldScheduleLogPersist = true;
                }
            }
            for (int i = mLastLogElapsed.size() - 1; i >= 0; i--) {
                if (mLastLogElapsed.keyAt(i).startsWith(dedupPrefix)) {
                    mLastLogElapsed.removeAt(i);
                }
            }
        }
        if (shouldScheduleLogPersist) {
            mHandler.postDelayed(() -> persistLogsToDisk(userId), LOG_PERSIST_DELAY_MS);
        }
        if (encodedRules == null) {
            return;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            Settings.Secure.putStringForUser(
                    getContext().getContentResolver(),
                    AVIUM_APPLIST_RULES,
                    encodedRules,
                    userId);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private int resolveUserId(int userId) {
        if (userId == UserHandle.USER_CURRENT || userId == UserHandle.USER_CURRENT_OR_SELF) {
            return ActivityManager.getCurrentUser();
        }
        if (userId < 0) {
            return UserHandle.getCallingUserId();
        }
        return userId;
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
        final int callingUid = Binder.getCallingUid();
        if (callingUid != Process.SYSTEM_UID && callingUid != Process.ROOT_UID) {
            getContext().enforceCallingOrSelfPermission(
                    Manifest.permission.WRITE_SECURE_SETTINGS,
                    "Managing app-list access requires WRITE_SECURE_SETTINGS");
        }
        if (targetUserId >= 0) {
            enforceCrossUserIfNeeded(targetUserId, "Managing app-list access across users");
        }
    }

    private void enforceQueryPermission(int targetUserId) {
        final int callingUid = Binder.getCallingUid();
        if (callingUid != Process.SYSTEM_UID && callingUid != Process.ROOT_UID) {
            getContext().enforceCallingOrSelfPermission(
                    Manifest.permission.WRITE_SECURE_SETTINGS,
                    "Querying app-list access requires WRITE_SECURE_SETTINGS");
        }
        if (targetUserId >= 0) {
            enforceCrossUserIfNeeded(targetUserId, "Querying app-list access across users");
        }
    }

    private final class LocalService extends AppListAccessInternal {

        @Override
        public boolean isLineageHideEnabled() {
            return mLineageHideEnabled;
        }

        @Override
        public boolean isThirdPartyCaller(int callingUid) {
            return isThirdPartyCallerInternal(callingUid);
        }

        @NonNull
        @Override
        public ParceledListSlice<PackageInfo> filterInstalledPackages(
                @NonNull ParceledListSlice<PackageInfo> list,
                int callingUid,
                @UserIdInt int userId) {
            return filterInstalledPackagesInternal(list, callingUid, userId);
        }

        @NonNull
        @Override
        public List<ApplicationInfo> filterInstalledApplications(
                @NonNull List<ApplicationInfo> list,
                int callingUid,
                @UserIdInt int userId) {
            return filterInstalledApplicationsInternal(list, callingUid, userId);
        }

        @NonNull
        @Override
        public List<PackageInfo> filterPackagesHoldingPermissions(
                @NonNull List<PackageInfo> list,
                int callingUid,
                @UserIdInt int userId) {
            return filterPackagesHoldingPermissionsInternal(list, callingUid, userId);
        }

        @NonNull
        @Override
        public List<ResolveInfo> filterLauncherActivities(
                @NonNull List<ResolveInfo> list,
                int callingUid,
                @UserIdInt int userId) {
            return filterLauncherActivitiesInternal(list, callingUid, userId);
        }
    }

    private final class BinderService extends IAppListAccessService.Stub {

        @Override
        public int getPolicy(String packageName, int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0) {
                return MODE_FILTERED;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                if (isCoreExemptPackageInternal(packageName, resolved)) {
                    return MODE_ALLOW_ALL;
                }
                return getPolicyForCaller(packageName, resolved);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setPolicy(String packageName, int mode, int userId) {
            final int resolved = resolveUserId(userId);
            enforceManagePermission(resolved);
            if (TextUtils.isEmpty(packageName) || resolved < 0 || !isValidMode(mode)) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                if (isCoreExemptPackageInternal(packageName, resolved)) {
                    return false;
                }
                final String encoded;
                synchronized (mLock) {
                    ArrayMap<String, Integer> userRules = mRules.get(resolved);
                    if (userRules == null) {
                        userRules = new ArrayMap<>();
                        mRules.put(resolved, userRules);
                    }
                    if (mode == MODE_FILTERED) {
                        userRules.remove(packageName);
                    } else {
                        userRules.put(packageName, mode);
                    }
                    encoded = encodeRules(userRules);
                }
                return Settings.Secure.putStringForUser(
                        getContext().getContentResolver(),
                        AVIUM_APPLIST_RULES,
                        encoded,
                        resolved);
            } finally {
                Binder.restoreCallingIdentity(token);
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
                synchronized (mLock) {
                    return encodeRules(mRules.get(resolved));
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
                return isCoreExemptPackageInternal(packageName, resolved);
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
                        AVIUM_APPLIST_LOGGING_ENABLED,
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
                    return encodeLogsArray(mLogs.get(resolved)).toString();
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public String getAttemptedPackagesJson(int userId) {
            final int resolved = resolveUserId(userId);
            enforceQueryPermission(resolved);
            if (resolved < 0) {
                return "[]";
            }
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserSettingsLoaded(resolved);
                loadLogsFromDiskSafe(resolved);
                final ArrayList<AttemptEntry> sorted = new ArrayList<>();
                final ArrayMap<String, Integer> modes = new ArrayMap<>();
                synchronized (mLock) {
                    final ArrayMap<String, AttemptEntry> userAttempts = mAttempts.get(resolved);
                    if (userAttempts != null) {
                        final ArrayMap<String, Integer> userRules = mRules.get(resolved);
                        for (int i = 0; i < userAttempts.size(); i++) {
                            final AttemptEntry a = userAttempts.valueAt(i);
                            sorted.add(new AttemptEntry(
                                    a.packageName, a.lastTs, a.count, a.lastApi));
                            final Integer mode = userRules != null
                                    ? userRules.get(a.packageName) : null;
                            modes.put(a.packageName, mode != null ? mode : MODE_FILTERED);
                        }
                    }
                }
                sorted.sort(Comparator.comparingLong((AttemptEntry a) -> a.lastTs).reversed());
                final JSONArray arr = new JSONArray();
                for (int i = 0; i < sorted.size(); i++) {
                    final AttemptEntry a = sorted.get(i);
                    final JSONObject o = new JSONObject();
                    try {
                        o.put("pkg", a.packageName);
                        o.put("lastTs", a.lastTs);
                        o.put("count", a.count);
                        o.put("lastApi", a.lastApi);
                        o.put("mode", modes.getOrDefault(a.packageName, MODE_FILTERED));
                        arr.put(o);
                    } catch (JSONException ignored) {
                    }
                }
                return arr.toString();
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
                final String prefix = resolved + ":";
                synchronized (mLock) {
                    mLogs.put(resolved, new ArrayDeque<>());
                    mAttempts.put(resolved, new ArrayMap<>());
                    mLogsLoaded.put(resolved, true);
                    mDirtyLogPersist.delete(resolved);
                    for (int i = mLastLogElapsed.size() - 1; i >= 0; i--) {
                        if (mLastLogElapsed.keyAt(i).startsWith(prefix)) {
                            mLastLogElapsed.removeAt(i);
                        }
                    }
                }
                mHandler.post(() -> persistLogsToDisk(resolved));
                return true;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean isLineageHideEnabled() {
            enforceQueryPermission(-1);
            return mLineageHideEnabled;
        }

        @Override
        public boolean setLineageHideEnabled(boolean enabled) {
            enforceManagePermission(-1);
            final long token = Binder.clearCallingIdentity();
            try {
                final boolean saved = Settings.Secure.putIntForUser(
                        getContext().getContentResolver(),
                        AVIUM_LINEAGE_HIDE_ENABLED,
                        enabled ? 1 : 0,
                        UserHandle.USER_SYSTEM);
                if (saved) {
                    mLineageHideEnabled = enabled;
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean isEnabled() {
            enforceQueryPermission(-1);
            return mEnabled;
        }

        @Override
        public boolean setEnabled(boolean enabled) {
            enforceManagePermission(-1);
            final long token = Binder.clearCallingIdentity();
            try {
                final boolean saved = Settings.Secure.putIntForUser(
                        getContext().getContentResolver(),
                        AVIUM_APP_LIST_ACCESS_ENABLED,
                        enabled ? 1 : 0,
                        UserHandle.USER_SYSTEM);
                if (saved) {
                    mEnabled = enabled;
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }
}
