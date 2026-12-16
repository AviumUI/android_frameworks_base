/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.server.autostart;

import static org.avium.content.ContextExt.AUTOSTART_MANAGER_SERVICE;
import static org.avium.provider.SettingsExt.Secure.AVIUM_AUTOSTART_BLOCKED_PACKAGES;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.app.ActivityManager;
import android.app.admin.DevicePolicyManager;
import android.app.admin.DevicePolicyManagerInternal;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.content.pm.Signature;
import android.content.pm.SigningDetails;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.PackageUtils;
import android.util.Slog;
import android.util.SparseArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.os.BackgroundThread;
import com.android.internal.pm.parsing.pkg.AndroidPackageInternal;
import com.android.internal.util.ArrayUtils;
import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.android.server.pm.KnownPackages;
import com.android.server.pm.pkg.PackageStateInternal;

import org.avium.app.IAutostartService;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Manages per-user boot broadcast autostart blocking rules configured by AviumPermission,
 * while strictly exempting system core services and critical packages so device boot and
 * essential system capabilities can never be broken.
 */
public class AutostartController extends SystemService {

    private static final String TAG = "AviumAutostartController";
    private static final String WILDCARD_SIGNER = "*";

    /**
     * Explicit belt-and-suspenders allowlist of core OS and Avium system packages that must
     * never be blocked from receiving boot broadcasts regardless of settings or partition flags.
     */
    private static final Set<String> CORE_PROTECTED_PACKAGES = Set.of(
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.phone",
            "com.android.providers.settings",
            "com.android.providers.telephony",
            "com.android.providers.media",
            "com.android.providers.media.module",
            "com.android.providers.contacts",
            "com.android.providers.downloads",
            "com.android.launcher3",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.android.networkstack",
            "com.android.networkstack.tethering",
            "com.android.bluetooth",
            "com.android.nfc",
            "com.android.se",
            "com.android.keychain",
            "com.android.inputmethod.latin",
            "com.android.shell",
            "org.avium.permission",
            "org.avium.systemuiex",
            "org.exthm.featuresettings",
            "org.avium.lockscreenedit",
            "org.avium.aviumdepthwallpaper",
            "org.avium.setup"
    );

    private static final int[] PROTECTED_KNOWN_PACKAGES = new int[] {
            KnownPackages.PACKAGE_SYSTEM,
            KnownPackages.PACKAGE_SETUP_WIZARD,
            KnownPackages.PACKAGE_INSTALLER,
            KnownPackages.PACKAGE_UNINSTALLER,
            KnownPackages.PACKAGE_VERIFIER,
            KnownPackages.PACKAGE_PERMISSION_CONTROLLER,
            KnownPackages.PACKAGE_CONFIGURATOR,
            KnownPackages.PACKAGE_OVERLAY_CONFIG_SIGNATURE,
            KnownPackages.PACKAGE_WIFI,
            KnownPackages.PACKAGE_RECENTS,
    };

    private final Object mLock = new Object();
    private final Object mWriteLock = new Object();

    @GuardedBy("mLock")
    private final SparseArray<ArrayMap<String, String>> mBlockedPackages = new SparseArray<>();

    @GuardedBy("mLock")
    private final SparseArray<ArraySet<String>> mProtectedUserPackages = new SparseArray<>();

    private final Handler mHandler;
    private final ContentObserver mBlockedSettingsObserver;
    private final ContentObserver mProtectedSettingsObserver;
    private final LocalService mLocalService = new LocalService();
    private final BinderService mBinderService = new BinderService();

    private volatile boolean mSystemReady = false;
    private volatile PackageManagerInternal mPackageManagerInternal;
    private volatile DevicePolicyManagerInternal mDevicePolicyManagerInternal;

    private final BroadcastReceiver mPackageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            if (DevicePolicyManager.ACTION_DEVICE_POLICY_MANAGER_STATE_CHANGED.equals(
                    intent.getAction())) {
                reloadProtectedUserPackagesForUser(UserHandle.USER_ALL);
                return;
            }
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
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

    public AutostartController(@NonNull Context context) {
        super(context);
        mHandler = BackgroundThread.getHandler();
        mBlockedSettingsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Collection<Uri> uris, int flags, int userId) {
                reloadBlockedPackagesForUser(userId);
            }
        };
        mProtectedSettingsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Collection<Uri> uris, int flags, int userId) {
                reloadProtectedUserPackagesForUser(userId);
            }
        };
    }

    @Override
    public void onStart() {
        publishLocalService(AutostartManagerInternal.class, mLocalService);
        publishBinderService(AUTOSTART_MANAGER_SERVICE, mBinderService);
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_SYSTEM_SERVICES_READY) {
            mPackageManagerInternal = LocalServices.getService(PackageManagerInternal.class);
            mDevicePolicyManagerInternal =
                    LocalServices.getService(DevicePolicyManagerInternal.class);
            observeSettings();
            registerPackageReceiver();
            mSystemReady = true;
            // Synchronously preload User 0 outside AMS lock before boot broadcasts dispatch.
            loadUserStateSafe(UserHandle.USER_SYSTEM);
        }
    }

    @Override
    public void onUserStarting(@NonNull TargetUser user) {
        if (!mSystemReady) {
            return;
        }
        loadUserStateSafe(user.getUserIdentifier());
    }

    @Override
    public void onUserUnlocking(@NonNull TargetUser user) {
        if (!mSystemReady) {
            return;
        }
        loadUserStateSafe(user.getUserIdentifier());
    }

    @Override
    public void onUserStopped(@NonNull TargetUser user) {
        final int userId = user.getUserIdentifier();
        synchronized (mLock) {
            mBlockedPackages.remove(userId);
            mProtectedUserPackages.remove(userId);
        }
    }

    private void observeSettings() {
        final ContentResolver resolver = getContext().getContentResolver();
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(AVIUM_AUTOSTART_BLOCKED_PACKAGES),
                false,
                mBlockedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_NOTIFICATION_LISTENERS),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.AUTOFILL_SERVICE),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.VOICE_INTERACTION_SERVICE),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ALWAYS_ON_VPN_APP),
                false,
                mProtectedSettingsObserver,
                UserHandle.USER_ALL);
        try {
            final RoleManager rm = getContext().getSystemService(RoleManager.class);
            if (rm != null) {
                rm.addOnRoleHoldersChangedListenerAsUser(
                        BackgroundThread.getExecutor(),
                        (roleName, user) -> {
                            if (RoleManager.ROLE_DIALER.equals(roleName)
                                    || RoleManager.ROLE_SMS.equals(roleName)) {
                                reloadProtectedUserPackagesForUser(user.getIdentifier());
                            }
                        },
                        UserHandle.ALL);
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to observe role holder changes for autostart protection", e);
        }
    }

    private void registerPackageReceiver() {
        final IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addDataScheme("package");
        getContext().registerReceiverAsUser(mPackageReceiver, UserHandle.ALL, filter, null, mHandler);

        final IntentFilter dpmFilter = new IntentFilter();
        dpmFilter.addAction(DevicePolicyManager.ACTION_DEVICE_POLICY_MANAGER_STATE_CHANGED);
        getContext().registerReceiverAsUser(
                mPackageReceiver, UserHandle.ALL, dpmFilter, null, mHandler);
    }

    private void loadUserStateSafe(@UserIdInt int userId) {
        if (userId < 0) {
            return;
        }
        try {
            loadBlockedPackagesForUser(userId);
            loadProtectedUserPackagesForUser(userId);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to preload autostart state for user " + userId, e);
        }
    }

    private void reloadBlockedPackagesForUser(int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] cachedUsers = snapshotCachedBlockedUsers();
            for (int uid : cachedUsers) {
                loadBlockedPackagesForUser(uid);
            }
            return;
        }
        final int resolved = resolveUserId(userId);
        if (resolved >= 0) {
            loadBlockedPackagesForUser(resolved);
        }
    }

    private void reloadProtectedUserPackagesForUser(int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] cachedUsers = snapshotCachedProtectedUsers();
            for (int uid : cachedUsers) {
                loadProtectedUserPackagesForUser(uid);
            }
            return;
        }
        final int resolved = resolveUserId(userId);
        if (resolved >= 0) {
            loadProtectedUserPackagesForUser(resolved);
        }
    }

    private int[] snapshotCachedBlockedUsers() {
        synchronized (mLock) {
            final int size = mBlockedPackages.size();
            final int[] users = new int[size];
            for (int i = 0; i < size; i++) {
                users[i] = mBlockedPackages.keyAt(i);
            }
            return users;
        }
    }

    private int[] snapshotCachedProtectedUsers() {
        synchronized (mLock) {
            final int size = mProtectedUserPackages.size();
            final int[] users = new int[size];
            for (int i = 0; i < size; i++) {
                users[i] = mProtectedUserPackages.keyAt(i);
            }
            return users;
        }
    }

    private void loadBlockedPackagesForUser(@UserIdInt int userId) {
        synchronized (mWriteLock) {
            final long token = Binder.clearCallingIdentity();
            final String encoded;
            try {
                encoded = Settings.Secure.getStringForUser(
                        getContext().getContentResolver(),
                        AVIUM_AUTOSTART_BLOCKED_PACKAGES,
                        userId);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
            final ArrayMap<String, String> parsed = parseBlockedPackages(encoded);
            synchronized (mLock) {
                mBlockedPackages.put(userId, parsed);
            }
        }
    }

    private void loadProtectedUserPackagesForUser(@UserIdInt int userId) {
        final long token = Binder.clearCallingIdentity();
        try {
            final ContentResolver resolver = getContext().getContentResolver();
            final ArraySet<String> pkgs = new ArraySet<>();
            addComponentPackages(pkgs, Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.DEFAULT_INPUT_METHOD, userId));
            addComponentPackages(pkgs, Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.ENABLED_INPUT_METHODS, userId));
            addComponentPackages(pkgs, Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, userId));
            addComponentPackages(pkgs, Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.ENABLED_NOTIFICATION_LISTENERS, userId));
            addComponentPackages(pkgs, Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.AUTOFILL_SERVICE, userId));
            addComponentPackages(pkgs, Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.VOICE_INTERACTION_SERVICE, userId));
            final String alwaysOnVpn = Settings.Secure.getStringForUser(
                    resolver, Settings.Secure.ALWAYS_ON_VPN_APP, userId);
            if (!TextUtils.isEmpty(alwaysOnVpn)) {
                final String trimmedVpn = alwaysOnVpn.trim();
                if (!trimmedVpn.isEmpty()) {
                    pkgs.add(trimmedVpn);
                }
            }
            addRoleProtectedPackages(pkgs, userId);
            addDevicePolicyProtectedPackages(pkgs, userId);
            synchronized (mLock) {
                mProtectedUserPackages.put(userId, pkgs);
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void addRoleProtectedPackages(@NonNull ArraySet<String> out, @UserIdInt int userId) {
        final RoleManager rm = getContext().getSystemService(RoleManager.class);
        if (rm == null) {
            return;
        }
        final UserHandle userHandle = UserHandle.of(userId);
        final String[] roles = new String[] {
                RoleManager.ROLE_DIALER,
                RoleManager.ROLE_SMS,
        };
        for (String role : roles) {
            try {
                final List<String> holders = rm.getRoleHoldersAsUser(role, userHandle);
                if (holders != null) {
                    for (String pkg : holders) {
                        if (!TextUtils.isEmpty(pkg)) {
                            out.add(pkg);
                        }
                    }
                }
            } catch (RuntimeException e) {
                Slog.w(TAG, "Unable to query role " + role + " for user " + userId, e);
            }
        }
    }

    private void addDevicePolicyProtectedPackages(
            @NonNull ArraySet<String> out, @UserIdInt int userId) {
        final DevicePolicyManagerInternal dpmi = getDevicePolicyManagerInternal();
        if (dpmi == null) {
            return;
        }
        try {
            final ComponentName deviceOwner = dpmi.getDeviceOwnerComponent(false);
            if (deviceOwner != null && !TextUtils.isEmpty(deviceOwner.getPackageName())) {
                out.add(deviceOwner.getPackageName());
            }
            final ComponentName profileOwner = dpmi.getProfileOwnerAsUser(userId);
            if (profileOwner != null && !TextUtils.isEmpty(profileOwner.getPackageName())) {
                out.add(profileOwner.getPackageName());
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to query device/profile owner for user " + userId, e);
        }
    }

    private static void addComponentPackages(@NonNull ArraySet<String> out, @Nullable String raw) {
        if (TextUtils.isEmpty(raw)) {
            return;
        }
        final String[] entries = raw.split(":");
        for (String entry : entries) {
            if (TextUtils.isEmpty(entry)) {
                continue;
            }
            final int subtypeSep = entry.indexOf(';');
            final String componentSpec = subtypeSep >= 0 ? entry.substring(0, subtypeSep) : entry;
            final ComponentName cn = ComponentName.unflattenFromString(componentSpec.trim());
            if (cn != null && !TextUtils.isEmpty(cn.getPackageName())) {
                out.add(cn.getPackageName());
            }
        }
    }

    @VisibleForTesting
    @NonNull
    static ArrayMap<String, String> parseBlockedPackages(@Nullable String encoded) {
        final ArrayMap<String, String> result = new ArrayMap<>();
        if (TextUtils.isEmpty(encoded)) {
            return result;
        }
        final String trimmed = encoded.trim();
        if (trimmed.isEmpty()) {
            return result;
        }
        try {
            if (trimmed.startsWith("{")) {
                final JSONObject json = new JSONObject(trimmed);
                final Iterator<String> keys = json.keys();
                while (keys.hasNext()) {
                    final String packageName = keys.next();
                    final String signer = json.optString(packageName);
                    if (!TextUtils.isEmpty(packageName) && !TextUtils.isEmpty(signer)) {
                        result.put(packageName, signer);
                    }
                }
            } else if (trimmed.startsWith("[")) {
                final JSONArray legacy = new JSONArray(trimmed);
                for (int i = 0; i < legacy.length(); i++) {
                    final String packageName = legacy.optString(i);
                    if (!TextUtils.isEmpty(packageName)) {
                        result.put(packageName, WILDCARD_SIGNER);
                    }
                }
            }
        } catch (JSONException e) {
            Slog.w(TAG, "Ignoring malformed autostart blocked packages config", e);
        }
        return result;
    }

    @NonNull
    private static String encodeBlockedPackages(@NonNull Map<String, String> map) {
        final JSONObject json = new JSONObject();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            final String pkg = entry.getKey();
            final String signer = entry.getValue();
            if (!TextUtils.isEmpty(pkg) && !TextUtils.isEmpty(signer)) {
                try {
                    json.put(pkg, signer);
                } catch (JSONException ignored) {
                }
            }
        }
        return json.toString();
    }

    private void handlePackageRemoved(@NonNull String packageName, int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] users = snapshotCachedBlockedUsers();
            for (int uid : users) {
                removeBlockedEntryForUser(packageName, uid);
            }
        } else if (userId >= 0) {
            removeBlockedEntryForUser(packageName, userId);
        }
    }

    private void removeBlockedEntryForUser(@NonNull String packageName, @UserIdInt int userId) {
        synchronized (mWriteLock) {
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserLoaded(userId);
                final ArrayMap<String, String> snapshot;
                synchronized (mLock) {
                    final ArrayMap<String, String> existing = mBlockedPackages.get(userId);
                    if (existing == null || !existing.containsKey(packageName)) {
                        return;
                    }
                    snapshot = new ArrayMap<>(existing);
                }
                snapshot.remove(packageName);
                final String encoded = encodeBlockedPackages(snapshot);
                final boolean saved = Settings.Secure.putStringForUser(
                        getContext().getContentResolver(),
                        AVIUM_AUTOSTART_BLOCKED_PACKAGES,
                        encoded,
                        userId);
                if (saved) {
                    synchronized (mLock) {
                        mBlockedPackages.put(userId, snapshot);
                    }
                }
            } catch (RuntimeException e) {
                Slog.w(TAG, "Failed to prune removed package " + packageName
                        + " from autostart blocklist for user " + userId, e);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }

    private static boolean isBootBroadcastAction(@Nullable String action) {
        return Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action);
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
    private DevicePolicyManagerInternal getDevicePolicyManagerInternal() {
        DevicePolicyManagerInternal dpmi = mDevicePolicyManagerInternal;
        if (dpmi == null) {
            dpmi = LocalServices.getService(DevicePolicyManagerInternal.class);
            mDevicePolicyManagerInternal = dpmi;
        }
        return dpmi;
    }

    private int resolveUserId(int userId) {
        if (userId == UserHandle.USER_CURRENT || userId == UserHandle.USER_CURRENT_OR_SELF) {
            return ActivityManager.getCurrentUser();
        }
        return userId;
    }

    /**
     * Lock-safe, purely in-memory check determining whether {@code packageName} is a system,
     * core, or critical user-chosen package that must always be allowed to auto-start at boot.
     */
    boolean isPackageProtectedInternal(
            @Nullable String packageName,
            int uid,
            @UserIdInt int userId,
            @Nullable ApplicationInfo appInfo) {
        if (TextUtils.isEmpty(packageName)) {
            return true;
        }
        if (uid >= 0 && UserHandle.getAppId(uid) < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        if (CORE_PROTECTED_PACKAGES.contains(packageName)) {
            return true;
        }
        if (appInfo != null && isApplicationInfoProtected(appInfo)) {
            return true;
        }

        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            // Fail open before PMS local service is available.
            return true;
        }

        final PackageStateInternal ps = pmi.getPackageStateInternal(packageName);
        if (ps == null) {
            // Fail open for unknown/in-flight packages.
            return true;
        }
        if (isPackageStateProtected(ps)) {
            return true;
        }

        if (userId >= 0) {
            if (isKnownSystemPackage(pmi, packageName, userId)) {
                return true;
            }
            final ComponentName defaultHome = pmi.getDefaultHomeActivity(userId);
            if (defaultHome != null && packageName.equals(defaultHome.getPackageName())) {
                return true;
            }
            if (isProtectedByUserSettings(packageName, userId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isApplicationInfoProtected(@NonNull ApplicationInfo appInfo) {
        return appInfo.isSystemApp()
                || appInfo.isUpdatedSystemApp()
                || appInfo.isPrivilegedApp()
                || (appInfo.flags & ApplicationInfo.FLAG_PERSISTENT) != 0
                || appInfo.isResourceOverlay()
                || appInfo.isSignedWithPlatformKey();
    }

    private static boolean isPackageStateProtected(@NonNull PackageStateInternal ps) {
        if (ps.isSystem()
                || ps.isUpdatedSystemApp()
                || ps.isPrivileged()
                || ps.isPersistent()
                || ps.isRequiredForSystemUser()
                || ps.isApex()
                || ps.isApkInUpdatedApex()
                || ps.isSystemExt()
                || ps.isVendor()
                || ps.isOem()
                || ps.isProduct()
                || ps.isOdm()) {
            return true;
        }
        final AndroidPackageInternal pkg = ps.getPkg();
        if (pkg != null) {
            if (pkg.isSignedWithPlatformKey()
                    || pkg.isCoreApp()
                    || pkg.isResourceOverlay()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isKnownSystemPackage(
            @NonNull PackageManagerInternal pmi, @NonNull String packageName, @UserIdInt int userId) {
        for (int knownPkg : PROTECTED_KNOWN_PACKAGES) {
            final String[] names = pmi.getKnownPackageNames(knownPkg, userId);
            if (ArrayUtils.contains(names, packageName)) {
                return true;
            }
        }
        return false;
    }

    private boolean isProtectedByUserSettings(@NonNull String packageName, @UserIdInt int userId) {
        synchronized (mLock) {
            final ArraySet<String> pkgs = mProtectedUserPackages.get(userId);
            return pkgs != null && pkgs.contains(packageName);
        }
    }

    @Nullable
    private String computeCurrentSignerDigest(@NonNull String packageName) {
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return null;
        }
        final PackageStateInternal ps = pmi.getPackageStateInternal(packageName);
        if (ps == null) {
            return null;
        }
        final SigningDetails details = ps.getSigningDetails();
        if (details == null) {
            return null;
        }
        final Signature[] signatures = details.getSignatures();
        if (signatures == null || signatures.length == 0) {
            return null;
        }
        return PackageUtils.computeSignaturesSha256Digest(signatures);
    }

    boolean shouldBlockBootBroadcastInternal(
            @Nullable String action,
            @Nullable String packageName,
            int uid,
            @UserIdInt int userId,
            @Nullable ApplicationInfo appInfo) {
        if (!mSystemReady || !isBootBroadcastAction(action) || TextUtils.isEmpty(packageName)) {
            return false;
        }
        if (userId < 0) {
            return false;
        }
        final String storedSigner;
        synchronized (mLock) {
            final ArrayMap<String, String> userBlocked = mBlockedPackages.get(userId);
            if (userBlocked == null || userBlocked.isEmpty()) {
                return false;
            }
            storedSigner = userBlocked.get(packageName);
        }
        if (TextUtils.isEmpty(storedSigner)) {
            return false;
        }
        try {
            if (isPackageProtectedInternal(packageName, uid, userId, appInfo)) {
                return false;
            }
            if (WILDCARD_SIGNER.equals(storedSigner)) {
                return true;
            }
            final String actualSigner = computeCurrentSignerDigest(packageName);
            return !TextUtils.isEmpty(actualSigner) && storedSigner.equals(actualSigner);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Error evaluating autostart policy for " + packageName
                    + " (u" + userId + "), failing open", e);
            return false;
        }
    }

    private void enforceCrossUserIfNeeded(int targetUserId, @NonNull String message) {
        final int callingUserId = UserHandle.getCallingUserId();
        if (targetUserId == callingUserId) {
            return;
        }
        final Context context = getContext();
        if (context.checkCallingOrSelfPermission(Manifest.permission.INTERACT_ACROSS_USERS_FULL)
                != PackageManager.PERMISSION_GRANTED
                && context.checkCallingOrSelfPermission(Manifest.permission.INTERACT_ACROSS_USERS)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(message + ": requires INTERACT_ACROSS_USERS for user "
                    + targetUserId);
        }
    }

    private void enforceManagePermission(int targetUserId) {
        getContext().enforceCallingOrSelfPermission(
                Manifest.permission.WRITE_SECURE_SETTINGS,
                "Managing autostart rules requires WRITE_SECURE_SETTINGS");
        enforceCrossUserIfNeeded(targetUserId, "Managing autostart rules across users");
    }

    private void enforceQueryPermission(int targetUserId) {
        final Context context = getContext();
        if (Binder.getCallingUid() != Process.SYSTEM_UID
                && context.checkCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                != PackageManager.PERMISSION_GRANTED
                && context.checkCallingOrSelfPermission(Manifest.permission.MANAGE_APP_OPS_MODES)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(
                    "Querying autostart rules requires WRITE_SECURE_SETTINGS or MANAGE_APP_OPS_MODES");
        }
        enforceCrossUserIfNeeded(targetUserId, "Querying autostart rules across users");
    }

    private int resolveUidForPackage(@NonNull String packageName, @UserIdInt int userId) {
        final PackageManagerInternal pmi = getPackageManagerInternal();
        if (pmi == null) {
            return -1;
        }
        return pmi.getPackageUid(packageName, 0L, userId);
    }

    private boolean isAutostartBlockedForBinder(@Nullable String packageName, int userId) {
        final int resolvedUserId = resolveUserId(userId);
        enforceQueryPermission(resolvedUserId);
        if (TextUtils.isEmpty(packageName) || resolvedUserId < 0) {
            return false;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            ensureUserLoaded(resolvedUserId);
            final int uid = resolveUidForPackage(packageName, resolvedUserId);
            return shouldBlockBootBroadcastInternal(
                    Intent.ACTION_BOOT_COMPLETED, packageName, uid, resolvedUserId, null);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private boolean setAutostartBlockedForBinder(
            @Nullable String packageName, boolean blocked, int userId) {
        final int resolvedUserId = resolveUserId(userId);
        enforceManagePermission(resolvedUserId);
        if (TextUtils.isEmpty(packageName) || resolvedUserId < 0) {
            return false;
        }
        synchronized (mWriteLock) {
            final long token = Binder.clearCallingIdentity();
            try {
                ensureUserLoaded(resolvedUserId);
                final int uid = resolveUidForPackage(packageName, resolvedUserId);
                if (blocked) {
                    if (uid < 0) {
                        return false;
                    }
                    if (isPackageProtectedInternal(packageName, uid, resolvedUserId, null)) {
                        Slog.i(TAG, "Refusing to block autostart for protected package "
                                + packageName + " (u" + resolvedUserId + ")");
                        return false;
                    }
                }
                final String signer = blocked ? computeCurrentSignerDigest(packageName) : null;
                if (blocked && TextUtils.isEmpty(signer)) {
                    Slog.w(TAG, "Cannot compute signer digest for " + packageName);
                    return false;
                }
                final ArrayMap<String, String> snapshot;
                synchronized (mLock) {
                    final ArrayMap<String, String> existing = mBlockedPackages.get(resolvedUserId);
                    snapshot = existing != null ? new ArrayMap<>(existing) : new ArrayMap<>();
                }
                if (blocked) {
                    snapshot.put(packageName, signer);
                } else {
                    snapshot.remove(packageName);
                }
                final String encoded = encodeBlockedPackages(snapshot);
                final boolean saved = Settings.Secure.putStringForUser(
                        getContext().getContentResolver(),
                        AVIUM_AUTOSTART_BLOCKED_PACKAGES,
                        encoded,
                        resolvedUserId);
                if (saved) {
                    synchronized (mLock) {
                        mBlockedPackages.put(resolvedUserId, snapshot);
                    }
                }
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }

    private boolean isPackageProtectedForBinder(@Nullable String packageName, int userId) {
        final int resolvedUserId = resolveUserId(userId);
        enforceQueryPermission(resolvedUserId);
        if (TextUtils.isEmpty(packageName) || resolvedUserId < 0) {
            return true;
        }
        final long token = Binder.clearCallingIdentity();
        try {
            ensureUserLoaded(resolvedUserId);
            final int uid = resolveUidForPackage(packageName, resolvedUserId);
            return isPackageProtectedInternal(packageName, uid, resolvedUserId, null);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    @NonNull
    private List<String> getBlockedPackagesForBinder(int userId) {
        final int resolvedUserId = resolveUserId(userId);
        enforceQueryPermission(resolvedUserId);
        if (resolvedUserId < 0) {
            return Collections.emptyList();
        }
        final long token = Binder.clearCallingIdentity();
        try {
            ensureUserLoaded(resolvedUserId);
            final ArrayMap<String, String> snapshot;
            synchronized (mLock) {
                final ArrayMap<String, String> existing = mBlockedPackages.get(resolvedUserId);
                if (existing == null || existing.isEmpty()) {
                    return Collections.emptyList();
                }
                snapshot = new ArrayMap<>(existing);
            }
            final List<String> result = new ArrayList<>(snapshot.size());
            for (int i = 0; i < snapshot.size(); i++) {
                final String pkg = snapshot.keyAt(i);
                final int uid = resolveUidForPackage(pkg, resolvedUserId);
                if (uid >= 0 && shouldBlockBootBroadcastInternal(
                        Intent.ACTION_BOOT_COMPLETED, pkg, uid, resolvedUserId, null)) {
                    result.add(pkg);
                }
            }
            return result;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void ensureUserLoaded(@UserIdInt int userId) {
        boolean needBlocked;
        boolean needProtected;
        synchronized (mLock) {
            needBlocked = mBlockedPackages.get(userId) == null;
            needProtected = mProtectedUserPackages.get(userId) == null;
        }
        if (needBlocked) {
            loadBlockedPackagesForUser(userId);
        }
        if (needProtected) {
            loadProtectedUserPackagesForUser(userId);
        }
    }

    private final class LocalService extends AutostartManagerInternal {
        @Override
        public boolean shouldBlockBootBroadcast(
                @Nullable String action,
                @Nullable String packageName,
                int uid,
                @UserIdInt int userId,
                @Nullable ApplicationInfo appInfo) {
            return shouldBlockBootBroadcastInternal(action, packageName, uid, userId, appInfo);
        }

        @Override
        public boolean isPackageProtected(
                @Nullable String packageName,
                int uid,
                @UserIdInt int userId,
                @Nullable ApplicationInfo appInfo) {
            return isPackageProtectedInternal(packageName, uid, userId, appInfo);
        }
    }

    private final class BinderService extends IAutostartService.Stub {
        @Override
        public boolean isAutostartBlocked(String packageName, int userId) {
            return isAutostartBlockedForBinder(packageName, userId);
        }

        @Override
        public boolean setAutostartBlocked(String packageName, boolean blocked, int userId) {
            return setAutostartBlockedForBinder(packageName, blocked, userId);
        }

        @Override
        public boolean isPackageProtected(String packageName, int userId) {
            return isPackageProtectedForBinder(packageName, userId);
        }

        @Override
        public List<String> getBlockedPackages(int userId) {
            return getBlockedPackagesForBinder(userId);
        }
    }
}
