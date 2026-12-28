/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.wm;

import static android.Manifest.permission.MANAGE_ACTIVITY_TASKS;
import static android.app.ActivityManager.INTENT_SENDER_ACTIVITY;
import static android.app.ActivityOptions.ANIM_OPEN_CROSS_PROFILE_APPS;
import static android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED;
import static android.app.PendingIntent.FLAG_CANCEL_CURRENT;
import static android.app.PendingIntent.FLAG_IMMUTABLE;
import static android.app.PendingIntent.FLAG_ONE_SHOT;
import static android.app.admin.DevicePolicyManager.EXTRA_RESTRICTION;
import static android.app.admin.DevicePolicyManager.POLICY_SUSPEND_PACKAGES;
import static android.content.Context.KEYGUARD_SERVICE;
import static android.content.Intent.ACTION_MAIN;
import static android.content.Intent.CATEGORY_HOME;
import static android.content.Intent.CATEGORY_SECONDARY_HOME;
import static android.content.Intent.EXTRA_INTENT;
import static android.content.Intent.EXTRA_PACKAGE_NAME;
import static android.content.Intent.EXTRA_TASK_ID;
import static android.content.Intent.EXTRA_USER_ID;
import static android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
import static android.content.Intent.FLAG_ACTIVITY_NEW_TASK;
import static android.content.Intent.FLAG_ACTIVITY_TASK_ON_HOME;
import static android.content.pm.ApplicationInfo.FLAG_SUSPENDED;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.content.pm.PackageManager.RESTRICTION_CONFIRM_WITH_SPEEDBUMP;
import static android.view.Display.DEFAULT_DISPLAY;

import static com.android.server.pm.PackageManagerService.PLATFORM_PACKAGE_NAME;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.TaskInfo;
import android.app.admin.DevicePolicyManagerInternal;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.content.pm.ResolveInfo;
import android.content.pm.SuspendDialogInfo;
import android.content.pm.UserInfo;
import android.content.pm.UserPackage;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.Trace;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.ArraySet;
import android.util.Pair;
import android.util.Slog;
import android.util.SparseArray;
import android.view.Display;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.app.BlockedAppActivity;
import com.android.internal.app.HarmfulAppWarningActivity;
import com.android.internal.app.LockedAppActivity;
import com.android.internal.app.SuspendedAppActivity;
import com.android.internal.app.UnlaunchableAppActivity;
import com.android.server.LocalServices;
import com.android.server.am.ActivityManagerService;
import com.android.server.wm.ActivityInterceptorCallback.ActivityInterceptResult;
import com.android.window.flags.Flags;

/**
 * A class that contains activity intercepting logic for {@link ActivityStarter#execute()}
 * It's initialized via setStates and interception occurs via the intercept method.
 *
 * Note that this class is instantiated when {@link ActivityManagerService} gets created so there
 * is no guarantee that other system services are already present.
 */
class ActivityStartInterceptor {
    private static final String TAG = "ActivityStartInterceptor";

    private final ActivityTaskManagerService mService;
    private final ActivityTaskSupervisor mSupervisor;
    private final Context mServiceContext;

    // UserManager cannot be final as it's not ready when this class is instantiated during boot
    private UserManager mUserManager;

    /*
     * Per-intent states loaded from ActivityStarter than shouldn't be changed by any
     * interception routines.
     */
    private int mRealCallingPid;
    private int mRealCallingUid;
    private int mUserId;
    private int mStartFlags;
    private String mCallingPackage;
    private @Nullable String mCallingFeatureId;
    private int mSourceDisplayId;
    private int mRequestCode;
    private int mOriginalCallerUid;
    private boolean mFromResolver;

    /*
     * Per-intent states that were load from ActivityStarter and are subject to modifications
     * by the interception routines. After calling {@link #intercept} the caller should assign
     * these values back to {@link ActivityStarter#startActivityLocked}'s local variables if
     * {@link #intercept} returns true.
     */
    Intent mIntent;
    int mCallingPid;
    int mCallingUid;
    ResolveInfo mRInfo;
    ActivityInfo mAInfo;
    String mResolvedType;
    Task mInTask;
    TaskFragment mInTaskFragment;
    ActivityOptions mActivityOptions;
    boolean mAbort;

    /*
     * Note that this is just a hint of what the launch display area will be as it is
     * based only on the information at the early pre-interception stage of starting the
     * intent. The real launch display area calculated later may be different from this one.
     */
    TaskDisplayArea mPresumableLaunchDisplayArea;

    /**
     * Whether the component is specified originally in the given Intent.
     */
    boolean mComponentSpecified;

    ActivityStartInterceptor(
            ActivityTaskManagerService service, ActivityTaskSupervisor supervisor) {
        this(service, supervisor, service.mContext);
    }

    @VisibleForTesting
    ActivityStartInterceptor(ActivityTaskManagerService service, ActivityTaskSupervisor supervisor,
            Context context) {
        mService = service;
        mSupervisor = supervisor;
        mServiceContext = context;
    }

    /**
     * Effectively initialize the class before intercepting the start intent. The values set in this
     * method should not be changed during intercept.
     */
    @VisibleForTesting
    void setStates(int userId, int realCallingPid, int realCallingUid, int startFlags,
            String callingPackage, @Nullable String callingFeatureId, boolean fromResolver) {
        setStates(userId, realCallingPid, realCallingUid, startFlags, callingPackage,
                callingFeatureId, Display.INVALID_DISPLAY, -1, realCallingUid, fromResolver);
    }

    void setStates(int userId, int realCallingPid, int realCallingUid, int startFlags,
            String callingPackage, @Nullable String callingFeatureId, int sourceDisplayId,
            int requestCode, int originalCallerUid) {
        setStates(userId, realCallingPid, realCallingUid, startFlags, callingPackage,
                callingFeatureId, sourceDisplayId, requestCode, originalCallerUid, false);
    }

    void setStates(int userId, int realCallingPid, int realCallingUid, int startFlags,
            String callingPackage, @Nullable String callingFeatureId, int sourceDisplayId,
            int requestCode, int originalCallerUid, boolean fromResolver) {
        mRealCallingPid = realCallingPid;
        mRealCallingUid = realCallingUid;
        mUserId = userId;
        mStartFlags = startFlags;
        mCallingPackage = callingPackage;
        mCallingFeatureId = callingFeatureId;
        mSourceDisplayId = sourceDisplayId;
        mRequestCode = requestCode;
        mOriginalCallerUid = originalCallerUid;
        mFromResolver = fromResolver;
    }

    private IntentSender createIntentSenderForOriginalIntent(int callingUid, int flags) {
        return createIntentSenderForOriginalIntent(callingUid, flags, Display.INVALID_DISPLAY);
    }

    private IntentSender createIntentSenderForOriginalIntent(int callingUid, int flags,
            int displayId) {
        ActivityOptions activityOptions = deferCrossProfileAppsAnimationIfNecessary();
        activityOptions.setPendingIntentCreatorBackgroundActivityStartMode(
                MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        final TaskFragment taskFragment = getLaunchTaskFragment();
        // If the original intent is going to be embedded, try to forward the embedding TaskFragment
        // and its task id to embed back the original intent.
        if (taskFragment != null) {
            activityOptions.setLaunchTaskFragmentToken(taskFragment.getFragmentToken());
        }
        if (displayId != Display.INVALID_DISPLAY) {
            activityOptions.setLaunchDisplayId(displayId);
        }
        final IIntentSender target = mService.getIntentSenderLocked(
                INTENT_SENDER_ACTIVITY, mCallingPackage, mCallingFeatureId, callingUid, mUserId,
                null /*token*/, null /*resultCode*/, 0 /*requestCode*/,
                new Intent[] { mIntent }, new String[] { mResolvedType },
                flags, activityOptions.toBundle());
        return new IntentSender(target);
    }

    /**
     * A helper function to obtain the targeted {@link TaskFragment} during
     * {@link #intercept(Intent, ResolveInfo, ActivityInfo, String, Task, TaskFragment, int, int,
     * ActivityOptions, TaskDisplayArea)} if any.
     */
    @Nullable
    private TaskFragment getLaunchTaskFragment() {
        if (mInTaskFragment != null) {
            return mInTaskFragment;
        }
        if (mActivityOptions == null) {
            return null;
        }
        final IBinder taskFragToken = mActivityOptions.getLaunchTaskFragmentToken();
        if (taskFragToken == null) {
            return null;
        }
        return TaskFragment.fromTaskFragmentToken(taskFragToken, mService);
    }

    /**
     * Intercept the launch intent based on various signals. If an interception happened the
     * internal variables get assigned and need to be read explicitly by the caller.
     *
     * @return true if an interception occurred
     */
    boolean intercept(Intent intent, ResolveInfo rInfo, ActivityInfo aInfo, String resolvedType,
            Task inTask, TaskFragment inTaskFragment, int callingPid, int callingUid,
            ActivityOptions activityOptions, TaskDisplayArea presumableLaunchDisplayArea,
            boolean componentSpecified) {
        Trace.traceBegin(Trace.TRACE_TAG_WINDOW_MANAGER, "ActivityStartInterceptor#intercept");
        try {
            return interceptInternal(intent, rInfo, aInfo, resolvedType, inTask, inTaskFragment,
                    callingPid, callingUid, activityOptions, presumableLaunchDisplayArea,
                    componentSpecified);
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_WINDOW_MANAGER);
        }
    }

    private boolean interceptInternal(Intent intent, ResolveInfo rInfo, ActivityInfo aInfo,
            String resolvedType, Task inTask, TaskFragment inTaskFragment, int callingPid,
            int callingUid, ActivityOptions activityOptions,
            TaskDisplayArea presumableLaunchDisplayArea, boolean componentSpecified) {
        mUserManager = UserManager.get(mServiceContext);

        mIntent = intent;
        mCallingPid = callingPid;
        mCallingUid = callingUid;
        mRInfo = rInfo;
        mAInfo = aInfo;
        mResolvedType = resolvedType;
        mInTask = inTask;
        mInTaskFragment = inTaskFragment;
        mActivityOptions = activityOptions;
        mPresumableLaunchDisplayArea = presumableLaunchDisplayArea;
        mComponentSpecified = componentSpecified;
        mAbort = false;

        if (interceptQuietProfileIfNeeded()) {
            // If work profile is turned off, skip the work challenge since the profile can only
            // be unlocked when profile's user is running.
            return true;
        }
        if (interceptLockedByAppLockPackageIfNeeded()) {
            // If the app is currently locked because of App Lock, ask the user to authenticate to
            // unlock the app.
            return true;
        }
        if (interceptSuspendedPackageIfNeeded()) {
            // Skip the rest of interceptions as the package is suspended by device admin so
            // no user action can undo this.
            return true;
        }
        if (interceptLockTaskModeViolationPackageIfNeeded()) {
            return true;
        }
        if (interceptHarmfulAppIfNeeded()) {
            // If the app has a "harmful app" warning associated with it, we should ask to uninstall
            // before issuing the work challenge.
            return true;
        }
        if (interceptLockedProfileIfNeeded()) {
            return true;
        }
        if (interceptHomeIfNeeded()) {
            // Replace primary home intents directed at displays that do not support primary home
            // but support secondary home with the relevant secondary home activity. Or the home
            // intent is not in the correct format.
            return true;
        }

        if (interceptAutomatedPackageIfNeeded()) {
            // If the app is currently being automated, we should warn the user about it.
            return true;
        }

        if (interceptDistractingPackageIfNeeded()) {
            return true;
        }

        if (interceptAppLaunchApproval()) return true;

        final SparseArray<ActivityInterceptorCallback> callbacks =
                mService.getActivityInterceptorCallbacks();
        final ActivityInterceptorCallback.ActivityInterceptorInfo interceptorInfo =
                getInterceptorInfo(null /* clearOptionsAnimation */);

        for (int i = 0; i < callbacks.size(); i++) {
            final ActivityInterceptorCallback callback = callbacks.valueAt(i);
            final ActivityInterceptResult interceptResult = callback.onInterceptActivityLaunch(
                    interceptorInfo);
            if (interceptResult == null) {
                continue;
            }
            mIntent = interceptResult.getIntent();
            mActivityOptions = interceptResult.getActivityOptions();
            mCallingPid = mRealCallingPid;
            mCallingUid = mRealCallingUid;
            // When an activity launch is intercepted, Intent#prepareToLeaveProcess is not called
            // since the interception happens in the system_server. So if any activity is calling
            // a trampoline activity, the keys do not get collected. Since all the interceptors
            // are present in the system_server, add the creator token before launching the
            // intercepted intent.
            mService.mAmInternal.addCreatorToken(mIntent, mCallingPackage);
            if (interceptResult.isActivityResolved()) {
                return true;
            }
            mRInfo = mSupervisor.resolveIntent(mIntent, null, mUserId, 0,
                    mRealCallingUid, mRealCallingPid);
            mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags,
                    null /*profilerInfo*/);
            return true;
        }
        return false;
    }

    @VisibleForTesting
    static final String APPROVAL_TOKEN = "android.avium.extra.LAUNCH_APPROVAL";
    private static final String APPROVAL_ENABLED_SETTING =
            "avium_app_launch_interception_enabled";
    private static final String APPROVAL_RULES_MIRROR_SETTING =
            "avium_app_launch_rules_v2";
    private static final String APPROVAL_LOGGING_ENABLED_SETTING =
            "avium_app_launch_logging_enabled";
    private static final android.net.Uri LAUNCH_GRANT_PROVIDER_URI =
            android.net.Uri.parse("content://org.avium.permission.launchgrants");
    private static final String DECISION_ALLOW = "allow";
    private static final String DECISION_DENY = "deny";
    private static final int LAUNCH_RULE_RECORD_VERSION = 2;
    @VisibleForTesting
    static final android.util.ArrayMap<IBinder, LaunchApproval> sLaunchApprovals =
            new android.util.ArrayMap<>();
    private static final Object sApprovalCacheLock = new Object();
    private static final SparseArray<Boolean> sApprovalEnabledCache = new SparseArray<>();
    private static final SparseArray<org.json.JSONObject> sApprovalRulesCache = new SparseArray<>();
    private static final java.util.concurrent.atomic.AtomicBoolean sApprovalObserverScheduled =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile boolean sApprovalObserverRegistered;

    @VisibleForTesting
    static final class LaunchApproval {
        final int callerUid;
        final int targetUid;
        final Intent intent;
        final long expires = android.os.SystemClock.elapsedRealtime() + 60_000;
        boolean allowed;

        LaunchApproval(int callerUid, int targetUid, Intent intent) {
            this.callerUid = callerUid;
            this.targetUid = targetUid;
            this.intent = new Intent(intent);
        }
    }

    // Called with the activity-task manager lock. Only system-created, single-use capabilities
    // can authorize the deferred intent. A boolean extra supplied by an app is never trusted.
    @VisibleForTesting
    boolean consumeLaunchApproval() {
        final Bundle extras = mIntent.getBundleExtra(APPROVAL_TOKEN);
        if (extras == null) return false;
        final IBinder token = extras.getBinder("token");
        final LaunchApproval approval = sLaunchApprovals.get(token);
        mIntent.removeExtra(APPROVAL_TOKEN);
        if (approval == null) return false;
        if (approval.expires < android.os.SystemClock.elapsedRealtime()) {
            sLaunchApprovals.remove(token);
            return false;
        }
        if (!approval.allowed || approval.callerUid != mCallingUid
                || approval.targetUid != mAInfo.applicationInfo.uid
                || !approval.intent.filterEquals(mIntent)) return false;
        sLaunchApprovals.remove(token);
        return true;
    }

    @VisibleForTesting
    static org.json.JSONObject buildLaunchScope(Intent original, String resolvedType,
            ComponentName component) {
        final Intent selector = original != null ? original.getSelector() : null;
        final Intent effective = (original != null && Intent.ACTION_VIEW.equals(original.getAction())
                && original.getData() != null) || selector == null
                ? original : selector;
        final String action = effective != null && effective.getAction() != null
                ? effective.getAction() : "";
        final String selectorAction = selector != null && selector.getAction() != null
                ? selector.getAction() : "";
        final android.net.Uri data = effective != null ? effective.getData() : null;
        String scheme = "";
        String host = "";
        int port = -1;
        if (data != null && data.getScheme() != null && !data.getScheme().isEmpty()) {
            final String rawScheme = data.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!"content".equals(rawScheme) && !"file".equals(rawScheme)
                    && !"android.resource".equals(rawScheme)) {
                scheme = rawScheme;
                host = data.getHost() == null
                        ? "" : data.getHost().toLowerCase(java.util.Locale.ROOT);
                port = data.getPort();
            }
        }
        final String mimeType = resolvedType != null ? resolvedType : "";
        final String comp = component != null ? component.flattenToShortString() : "";
        final org.json.JSONObject scope = new org.json.JSONObject();
        try {
            scope.put("any", false);
            scope.put("scheme", scheme);
            scope.put("host", host);
            scope.put("port", port);
            scope.put("action", action);
            scope.put("selectorAction", selectorAction);
            scope.put("mimeType", mimeType);
            scope.put("component", comp);
        } catch (org.json.JSONException ignored) {
        }
        return scope;
    }

    private static org.json.JSONObject buildAnyLaunchScope() {
        final org.json.JSONObject scope = new org.json.JSONObject();
        try {
            scope.put("any", true);
            scope.put("scheme", "");
            scope.put("host", "");
            scope.put("port", -1);
            scope.put("action", "");
            scope.put("selectorAction", "");
            scope.put("mimeType", "");
            scope.put("component", "");
        } catch (org.json.JSONException ignored) {
        }
        return scope;
    }

    @VisibleForTesting
    static String canonicalLaunchScope(org.json.JSONObject scope) {
        if (scope == null || scope.optBoolean("any", false)) return "any";
        final String scheme = scope.optString("scheme", "").toLowerCase(java.util.Locale.ROOT);
        final String action = scope.optString("action", "");
        final String selectorAction = scope.optString("selectorAction", "");
        final String mimeType = scope.optString("mimeType", "");
        if (!scheme.isEmpty()) {
            final String host = scope.optString("host", "").toLowerCase(java.util.Locale.ROOT);
            final int port = scope.optInt("port", -1);
            return "link|" + scheme + "|" + host + "|" + port + "|" + action
                    + "|" + selectorAction + "|" + mimeType;
        }
        final String component = scope.optString("component", "");
        return "activity|" + component + "|" + action + "|" + selectorAction + "|" + mimeType;
    }

    @VisibleForTesting
    static @Nullable String resolveLaunchRuleDecision(org.json.JSONObject rules,
            String scopedKey, String anyKey) {
        if (rules == null) return null;
        if (scopedKey != null && !scopedKey.isEmpty()) {
            final String decision = rules.optString(scopedKey, "");
            if (DECISION_ALLOW.equals(decision) || DECISION_DENY.equals(decision)) {
                return decision;
            }
        }
        if (anyKey != null && !anyKey.isEmpty()) {
            final String decision = rules.optString(anyKey, "");
            if (DECISION_ALLOW.equals(decision) || DECISION_DENY.equals(decision)) {
                return decision;
            }
        }
        return null;
    }

    private void ensureApprovalSettingsObserverRegistered() {
        if (sApprovalObserverRegistered) return;
        final android.content.ContentResolver resolver = mServiceContext.getContentResolver();
        if (resolver == null) return;
        if (!sApprovalObserverScheduled.compareAndSet(false, true)) return;
        com.android.internal.os.BackgroundThread.getHandler().post(() -> {
            final long token = android.os.Binder.clearCallingIdentity();
            try {
                final android.database.ContentObserver observer =
                        new android.database.ContentObserver(
                                com.android.internal.os.BackgroundThread.getHandler()) {
                            @Override
                            public void onChange(boolean selfChange,
                                    java.util.Collection<android.net.Uri> uris,
                                    int flags, int userId) {
                                refreshApprovalSettingsForUser(resolver, userId);
                            }
                        };
                resolver.registerContentObserver(
                        android.provider.Settings.Secure.getUriFor(APPROVAL_ENABLED_SETTING),
                        false, observer, UserHandle.USER_ALL);
                resolver.registerContentObserver(
                        android.provider.Settings.Secure.getUriFor(APPROVAL_RULES_MIRROR_SETTING),
                        false, observer, UserHandle.USER_ALL);
                sApprovalObserverRegistered = true;
                refreshApprovalSettingsForUser(resolver, UserHandle.USER_ALL);
            } catch (RuntimeException e) {
                sApprovalObserverScheduled.set(false);
                Slog.w(TAG, "Unable to register app launch approval settings observer", e);
            } finally {
                android.os.Binder.restoreCallingIdentity(token);
            }
        });
    }

    static void onUserRemoved(int userId) {
        synchronized (sApprovalCacheLock) {
            sApprovalEnabledCache.remove(userId);
            sApprovalRulesCache.remove(userId);
        }
    }

    private static void refreshApprovalSettingsForUser(
            @Nullable android.content.ContentResolver resolver, int userId) {
        if (resolver == null) return;
        if (userId == UserHandle.USER_ALL || userId < 0) {
            final int[] users;
            synchronized (sApprovalCacheLock) {
                final android.util.ArraySet<Integer> userSet = new android.util.ArraySet<>();
                for (int i = 0; i < sApprovalEnabledCache.size(); i++) {
                    userSet.add(sApprovalEnabledCache.keyAt(i));
                }
                for (int i = 0; i < sApprovalRulesCache.size(); i++) {
                    userSet.add(sApprovalRulesCache.keyAt(i));
                }
                users = new int[userSet.size()];
                for (int i = 0; i < userSet.size(); i++) {
                    users[i] = userSet.valueAt(i);
                }
            }
            for (int u : users) {
                refreshApprovalSettingsForUser(resolver, u);
            }
            return;
        }
        final long token = android.os.Binder.clearCallingIdentity();
        final boolean enabled;
        org.json.JSONObject rules;
        try {
            enabled = android.provider.Settings.Secure.getIntForUser(
                    resolver, APPROVAL_ENABLED_SETTING, 1, userId) != 0;
            final String stored = android.provider.Settings.Secure.getStringForUser(
                    resolver, APPROVAL_RULES_MIRROR_SETTING, userId);
            try {
                rules = new org.json.JSONObject(
                        stored == null || stored.isEmpty() ? "{}" : stored);
            } catch (org.json.JSONException e) {
                rules = new org.json.JSONObject();
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to refresh app launch approval settings for user " + userId, e);
            return;
        } finally {
            android.os.Binder.restoreCallingIdentity(token);
        }
        synchronized (sApprovalCacheLock) {
            sApprovalEnabledCache.put(userId, enabled);
            sApprovalRulesCache.put(userId, rules);
        }
    }

    private boolean isApprovalEnabledCached(int owner) {
        ensureApprovalSettingsObserverRegistered();
        synchronized (sApprovalCacheLock) {
            final Boolean cached = sApprovalEnabledCache.get(owner);
            if (cached != null) {
                return cached;
            }
        }
        final android.content.ContentResolver resolver = mServiceContext.getContentResolver();
        if (resolver == null) return true;
        final boolean enabled;
        final long token = android.os.Binder.clearCallingIdentity();
        try {
            enabled = android.provider.Settings.Secure.getIntForUser(
                    resolver, APPROVAL_ENABLED_SETTING, 1, owner) != 0;
        } finally {
            android.os.Binder.restoreCallingIdentity(token);
        }
        synchronized (sApprovalCacheLock) {
            sApprovalEnabledCache.put(owner, enabled);
        }
        return enabled;
    }

    private org.json.JSONObject getApprovalRulesCached(int owner) {
        ensureApprovalSettingsObserverRegistered();
        synchronized (sApprovalCacheLock) {
            final org.json.JSONObject cached = sApprovalRulesCache.get(owner);
            if (cached != null) {
                return cached;
            }
        }
        final android.content.ContentResolver resolver = mServiceContext.getContentResolver();
        org.json.JSONObject rules = new org.json.JSONObject();
        if (resolver != null) {
            final long token = android.os.Binder.clearCallingIdentity();
            try {
                final String stored = android.provider.Settings.Secure.getStringForUser(
                        resolver, APPROVAL_RULES_MIRROR_SETTING, owner);
                rules = new org.json.JSONObject(
                        stored == null || stored.isEmpty() ? "{}" : stored);
            } catch (org.json.JSONException e) {
                rules = new org.json.JSONObject();
            } finally {
                android.os.Binder.restoreCallingIdentity(token);
            }
        }
        synchronized (sApprovalCacheLock) {
            sApprovalRulesCache.put(owner, rules);
        }
        return rules;
    }

    private static android.content.pm.Signature[] getPackageSigners(
            @Nullable PackageManagerInternal pmi, String packageName, int userId)
            throws android.content.pm.PackageManager.NameNotFoundException {
        final PackageManagerInternal resolvedPmi = pmi != null
                ? pmi : LocalServices.getService(PackageManagerInternal.class);
        if (resolvedPmi == null) {
            throw new android.content.pm.PackageManager.NameNotFoundException(
                    "PackageManagerInternal unavailable for " + packageName);
        }
        final com.android.server.pm.pkg.PackageStateInternal ps =
                resolvedPmi.getPackageStateInternal(packageName);
        if (ps == null || !ps.getUserStateOrDefault(userId).isInstalled()) {
            throw new android.content.pm.PackageManager.NameNotFoundException(
                    "Package not installed for user " + userId + ": " + packageName);
        }
        final android.content.pm.SigningDetails signingDetails = ps.getSigningDetails();
        if (signingDetails == null) {
            throw new android.content.pm.PackageManager.NameNotFoundException(
                    "Missing signing info for launch grant");
        }
        final android.content.pm.Signature[] signers = signingDetails.getSignatures();
        if (signers == null || signers.length == 0) {
            throw new android.content.pm.PackageManager.NameNotFoundException(
                    "Empty signers for launch grant");
        }
        return signers;
    }

    private String launchGrantKey(@Nullable PackageManagerInternal pmi, String source,
            int sourceUser, String target, int targetUser, org.json.JSONObject scope)
            throws android.content.pm.PackageManager.NameNotFoundException {
        final android.content.pm.Signature[] sourceSigners =
                getPackageSigners(pmi, source, sourceUser);
        final android.content.pm.Signature[] targetSigners =
                getPackageSigners(pmi, target, targetUser);
        // Signer identity prevents a replacement package from inheriting another app's grant.
        final String identity = mUserManager.getSerialNumberForUser(UserHandle.of(sourceUser)) + ":" + source
                + ":" + android.util.PackageUtils.computeSignaturesSha256Digest(sourceSigners)
                + ":" + mUserManager.getSerialNumberForUser(UserHandle.of(targetUser)) + ":" + target
                + ":" + android.util.PackageUtils.computeSignaturesSha256Digest(targetSigners)
                + ":" + canonicalLaunchScope(scope);
        final String digest = android.util.PackageUtils.computeSha256Digest(
                identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (digest == null) {
            throw new android.content.pm.PackageManager.NameNotFoundException(
                    "Unable to compute launch grant digest");
        }
        return digest;
    }

    private boolean launchGrantStillMatches(@Nullable PackageManagerInternal pmi, String key,
            String source, int sourceUser, String target, int targetUser,
            org.json.JSONObject scope) {
        try {
            return key.equals(launchGrantKey(pmi, source, sourceUser, target, targetUser, scope));
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private org.json.JSONObject buildLaunchRuleRecord(String key, String decision,
            String sourcePackage, int sourceUser, String targetPackage, int targetUser,
            org.json.JSONObject scope) throws org.json.JSONException {
        final org.json.JSONObject record = new org.json.JSONObject();
        record.put("version", LAUNCH_RULE_RECORD_VERSION);
        record.put("key", key);
        record.put("decision", decision);
        record.put("createdAt", System.currentTimeMillis());
        record.put("sourcePackage", sourcePackage);
        record.put("sourceUser", sourceUser);
        record.put("sourceSerial", mUserManager.getSerialNumberForUser(UserHandle.of(sourceUser)));
        record.put("targetPackage", targetPackage);
        record.put("targetUser", targetUser);
        record.put("targetSerial", mUserManager.getSerialNumberForUser(UserHandle.of(targetUser)));
        record.put("scope", scope);
        return record;
    }

    private boolean persistLaunchRulesToProvider(int owner,
            java.util.List<org.json.JSONObject> records) {
        if (records.isEmpty()) return false;
        boolean allSaved = true;
        try {
            final Context userContext = mServiceContext.createContextAsUser(
                    UserHandle.of(owner), 0);
            final var resolver = userContext.getContentResolver();
            for (int i = 0; i < records.size(); i++) {
                final Bundle extras = new Bundle();
                extras.putString("record", records.get(i).toString());
                final Bundle reply = resolver.call(
                        LAUNCH_GRANT_PROVIDER_URI, "save", null, extras);
                if (reply == null || !reply.getBoolean("success", false)) {
                    allSaved = false;
                }
            }
        } catch (Exception e) {
            Slog.w(TAG, "Could not persist app launch rules via AviumPermission provider", e);
            return false;
        }
        return allSaved;
    }

    private void logAutoLaunchDecisionAsync(
            int owner,
            String callerPackage,
            int callerUserId,
            String targetPackage,
            int targetUserId,
            String decision,
            @Nullable String action) {
        final long timestamp = System.currentTimeMillis();
        final Context serviceContext = mServiceContext;
        com.android.internal.os.BackgroundThread.getHandler().post(() -> {
            final long token = android.os.Binder.clearCallingIdentity();
            try {
                if (android.provider.Settings.Secure.getIntForUser(
                        serviceContext.getContentResolver(),
                        APPROVAL_LOGGING_ENABLED_SETTING, 1, owner) == 0) {
                    return;
                }
                final Context userContext = serviceContext.createContextAsUser(
                        UserHandle.of(owner), 0);
                final Bundle extras = new Bundle();
                extras.putString("callerPackage", callerPackage);
                extras.putInt("callerUserId", callerUserId);
                extras.putString("targetPackage", targetPackage);
                extras.putInt("targetUserId", targetUserId);
                extras.putString("decision", decision);
                extras.putString("source", "rule");
                if (action != null) {
                    extras.putString("action", action);
                }
                extras.putLong("timestamp", timestamp);
                userContext.getContentResolver().call(
                        LAUNCH_GRANT_PROVIDER_URI, "logEvent", null, extras);
            } catch (Throwable t) {
                Slog.w(TAG, "Could not log rule-matched app launch decision", t);
            } finally {
                android.os.Binder.restoreCallingIdentity(token);
            }
        });
    }

    /** System-owned consent and picker surfaces already mediate the requested operation. */
    @VisibleForTesting
    static boolean isSystemLaunchFlow(ActivityInfo target, String permissionController,
            boolean platformSigned) {
        if (target == null || target.applicationInfo == null
                || !target.applicationInfo.isSystemApp()) return false;
        final String pkg = target.packageName;
        // Use the configured controller, including modular/vendor implementations.
        if (pkg != null && pkg.equals(permissionController)) return true;
        if (isIntentResolverActivity(target)) {
            return true;
        }
        // PackageInstaller may use a module/vendor signing key instead of the platform
        // certificate. Its system-owned confirmation surface must remain directly launchable.
        if ("com.android.packageinstaller".equals(pkg)
                || "com.google.android.packageinstaller".equals(pkg)) return true;
        if (!platformSigned) return false;
        return "com.android.settings".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.android.documentsui".equals(pkg)
                || "com.google.android.documentsui".equals(pkg)
                || "com.android.providers.media.module".equals(pkg)
                || "com.google.android.providers.media.module".equals(pkg);
    }

    @VisibleForTesting
    static boolean isIntentResolverActivity(ActivityInfo target) {
        if (target == null || target.applicationInfo == null
                || !target.applicationInfo.isSystemApp()) return false;
        final String pkg = target.packageName;
        final String name = target.name;
        return "android".equals(pkg)
                        && ("com.android.internal.app.ResolverActivity".equals(name)
                                || "com.android.internal.app.ChooserActivity".equals(name))
                || "com.android.intentresolver".equals(pkg)
                        && ("com.android.intentresolver.ResolverActivity".equals(name)
                                || "com.android.intentresolver.ChooserActivity".equals(name)
                                || "com.android.intentresolver.ChooserActivityLauncher".equals(name));
    }

    @Nullable
    private static ApplicationInfo getApplicationInfoQuietly(
            android.content.pm.PackageManager pm, String packageName, int userId) {
        try {
            return pm.getApplicationInfoAsUser(packageName, 0, userId);
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /** System components may hand off web links or app-specific URI links to an ordinary app. */
    private static boolean isSupportedLink(Intent intent) {
        if (intent == null) return false;
        // A browser selector may be MAIN/APP_BROWSER while the original request is VIEW
        // with the URL. Prefer that URL, falling back to the selector for selector-only links.
        final Intent target = (Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) || intent.getSelector() == null
                ? intent : intent.getSelector();
        if (!Intent.ACTION_VIEW.equals(target.getAction()) || target.getData() == null) return false;
        final String scheme = target.getData().getScheme();
        // File/resource viewers are system document flows, not web or app-link handoffs.
        return scheme != null && !scheme.isEmpty()
                && !"content".equalsIgnoreCase(scheme)
                && !"file".equalsIgnoreCase(scheme)
                && !"android.resource".equalsIgnoreCase(scheme);
    }

    @VisibleForTesting
    static Intent createApprovalLookupIntent(Intent resolvedIntent, boolean componentSpecified) {
        return createApprovalLookupIntent(resolvedIntent, componentSpecified, null);
    }

    @VisibleForTesting
    static Intent createApprovalLookupIntent(Intent resolvedIntent, boolean componentSpecified,
            String resolvedType) {
        // An explicit outer component takes precedence over the selector. Otherwise the
        // selector is caller-supplied: its component must not be treated as a synthetic one.
        final boolean useSelector = !componentSpecified && resolvedIntent.getSelector() != null;
        final Intent lookup = new Intent(useSelector
                ? resolvedIntent.getSelector() : resolvedIntent);
        if (!componentSpecified && !useSelector) lookup.setComponent(null);
        if (resolvedType != null) lookup.setDataAndType(lookup.getData(), resolvedType);
        return lookup;
    }

    @VisibleForTesting
    static boolean hasRememberedLaunchGrant(String candidateKey, String storedKey,
            int candidateUser, int resolvedUser, String candidatePackage, String resolvedPackage) {
        return candidateKey != null && candidateKey.equals(storedKey)
                && candidateUser == resolvedUser
                && candidatePackage != null && candidatePackage.equals(resolvedPackage);
    }

    private boolean interceptAppLaunchApproval() {
        if (mIntent == null || mAInfo == null || mAInfo.applicationInfo == null
                || mCallingPackage == null) return false;
        if (consumeLaunchApproval()) return false;
        // resolveActivity() has already filled in Intent.component here. Supported URI links are
        // also eligible when the original request was implicit.
        // Platform-owned resolver selections remain a trusted system launch flow. Our
        // chooser resumes through a caller/target-bound one-shot approval token instead.
        if (mFromResolver || isIntentResolverActivity(mAInfo)) return false;
        // Only ordinary destinations participate. This also excludes system-owned consent,
        // file pickers and resolver surfaces without depending on a package-name allowlist.
        if (mAInfo.applicationInfo.isSystemApp()
                || mCallingUid == mAInfo.applicationInfo.uid) return false;
        final boolean supportedLink = isSupportedLink(mIntent);
        if (!supportedLink
                && UserHandle.getAppId(mCallingUid) < android.os.Process.FIRST_APPLICATION_UID) {
            return false;
        }
        final int sourceUser = UserHandle.getUserId(mCallingUid);
        final var pm = mServiceContext.getPackageManager();
        final ApplicationInfo callerAppInfo =
                getApplicationInfoQuietly(pm, mCallingPackage, sourceUser);
        if (callerAppInfo == null) return false;
        final boolean callerIsSystem = callerAppInfo.isSystemApp();
        final boolean callerIsOrdinary = !callerIsSystem;
        final boolean callerIsSupportedSystemLink = callerIsSystem && supportedLink;
        if (!callerIsOrdinary && !callerIsSupportedSystemLink) return false;
        final boolean callerManagesTasks = mServiceContext.checkPermission(
                MANAGE_ACTIVITY_TASKS, mCallingPid, mCallingUid)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        // TaskView may itself be started with a VIEW intent. Preserve the trusted host's
        // embedded launch rather than replacing its task with the approval activity.
        if (callerManagesTasks && mActivityOptions != null
                && (mActivityOptions.getRemoveWithTaskOranizer()
                    || mActivityOptions.getLaunchedFromBubble())) return false;
        // A system app may use the system UID or hold task-management permissions while
        // opening a browser/deep link. Those privileges must not bypass link approval.
        // Keep the exemption for other trusted task launches, including TaskView bubbles.
        if (!callerIsSupportedSystemLink
                && (UserHandle.getAppId(mCallingUid) < android.os.Process.FIRST_APPLICATION_UID
                    || callerManagesTasks)) return false;
        // Launcher and recents starts are user actions, not an app requesting another app.
        final Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        final ResolveInfo homeInfo = pm.resolveActivityAsUser(home, 0, sourceUser);
        if (homeInfo != null && homeInfo.activityInfo != null
                && mCallingPackage.equals(homeInfo.activityInfo.packageName)) return false;
        final long now = android.os.SystemClock.elapsedRealtime();
        for (int i = sLaunchApprovals.size() - 1; i >= 0; i--) {
            if (sLaunchApprovals.valueAt(i).expires < now) sLaunchApprovals.removeAt(i);
        }
        while (sLaunchApprovals.size() > 128) sLaunchApprovals.removeAt(0);
        final UserInfo parent = mUserManager.getProfileParent(sourceUser);
        final int owner = parent == null ? sourceUser : parent.id;
        if (!isApprovalEnabledCached(owner)) {
            return false;
        }
        final UserInfo sourceProfile = mUserManager.getUserInfo(sourceUser);
        final UserInfo destinationProfile = mUserManager.getUserInfo(mUserId);
        // Keep Private Space strictly isolated: do not offer cross-space choices from a private
        // profile or enumerate a private profile unless mUserId already targets it.
        final boolean sourceIsPrivate = sourceProfile != null && sourceProfile.isPrivateProfile();
        final boolean destinationIsPrivate =
                destinationProfile != null && destinationProfile.isPrivateProfile();
        final boolean hasResolvedProfileDestination = mUserId != sourceUser;
        final boolean canChooseSpace = !sourceIsPrivate && !destinationIsPrivate
                && (sourceUser == owner
                        || (sourceProfile != null && sourceProfile.isCloneProfile()))
                && (mUserId == owner
                        || (destinationProfile != null && destinationProfile.isCloneProfile()));
        final android.content.ComponentName dialogComponent = new android.content.ComponentName(
                "org.avium.permission",
                "org.avium.permission.ui.selection.AppLaunchApprovalActivity");
        final Intent dialog = new Intent().setComponent(dialogComponent)
                .addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        final ResolveInfo dialogInfo = mSupervisor.resolveIntent(dialog, null, mUserId, 0,
                android.os.Process.SYSTEM_UID, android.os.Process.myPid());
        if (dialogInfo == null || dialogInfo.activityInfo == null) return false;

        final PackageManagerInternal pmi = mService.getPackageManagerInternalLocked();
        final Intent original = new Intent(mIntent);
        final String targetPackage = mAInfo.packageName;
        final ComponentName resolvedComponent = new ComponentName(mAInfo.packageName, mAInfo.name);
        final java.util.ArrayList<String> targetPackages = new java.util.ArrayList<>();
        final java.util.ArrayList<ComponentName> targetComponents = new java.util.ArrayList<>();
        final java.util.ArrayList<ActivityInfo> targetInfos = new java.util.ArrayList<>();
        final String sourcePackage = mCallingPackage;
        final int originalCaller = mCallingUid;
        final String featureId = mCallingFeatureId;
        final String resolvedType = mResolvedType;
        final ActivityOptions deferredOptions = mActivityOptions == null
                ? ActivityOptions.makeBasic() : ActivityOptions.fromBundle(mActivityOptions.toBundle());
        deferredOptions.setPendingIntentCreatorBackgroundActivityStartMode(
                MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        final Bundle options = deferredOptions.toBundle();
        final java.util.ArrayList<IntentSender> senders = new java.util.ArrayList<>();
        final java.util.ArrayList<IBinder> tokens = new java.util.ArrayList<>();
        final java.util.ArrayList<String> keys = new java.util.ArrayList<>();
        final java.util.ArrayList<String> anyKeys = new java.util.ArrayList<>();
        final java.util.ArrayList<org.json.JSONObject> scopes = new java.util.ArrayList<>();
        final java.util.ArrayList<Integer> spaces = new java.util.ArrayList<>();
        final java.util.ArrayList<Integer> targetUsers = new java.util.ArrayList<>();
        final org.json.JSONObject anyScope = buildAnyLaunchScope();
        final org.json.JSONObject rules = getApprovalRulesCached(owner);
        for (UserInfo profile : mUserManager.getProfiles(owner)) {
            // Do not use the personal-space chooser to cross a managed-profile or private-space
            // policy boundary.
            if ((hasResolvedProfileDestination || !canChooseSpace) && profile.id != mUserId) {
                continue;
            }
            if (profile.isPrivateProfile() && profile.id != mUserId) {
                continue;
            }
            if (profile.id != mUserId && !profile.isCloneProfile() && profile.id != owner) {
                continue;
            }
            if (!mUserManager.isUserUnlocked(profile.id)
                    || mUserManager.isQuietModeEnabled(profile.getUserHandle())) continue;
            // The resolved Intent has already acquired a component. Remove only that
            // synthetic component for implicit requests; keep caller-specified restrictions.
            final Intent lookup = createApprovalLookupIntent(
                    original, mComponentSpecified, mResolvedType);
            final java.util.HashSet<android.content.ComponentName> seen = new java.util.HashSet<>();
            for (ResolveInfo resolved : pm.queryIntentActivitiesAsUser(lookup,
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY, profile.id)) {
                final ActivityInfo destination = resolved.activityInfo;
                if (destination == null || destination.applicationInfo == null
                        || !destination.exported || !destination.enabled
                        || !destination.applicationInfo.enabled
                        || destination.applicationInfo.isSystemApp()
                        || destination.applicationInfo.uid == originalCaller
                        || (destination.permission != null
                            && mServiceContext.checkPermission(destination.permission,
                                mCallingPid, originalCaller)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED)) continue;
                final android.content.ComponentName component = new android.content.ComponentName(
                        destination.packageName, destination.name);
                if (!seen.add(component)) continue;
                final String candidatePackage = destination.packageName;
                Intent candidate = new Intent(original);
                // A selector is only used for resolving the destination. The original
                // intent, including its selector and payload, is what the selected app
                // must receive. The resolved MIME type is passed separately to IntentSender.
                if (profile.id != sourceUser) candidate.prepareToLeaveUser(sourceUser);
                try {
                    final org.json.JSONObject candidateScope = buildLaunchScope(
                            original, resolvedType, component);
                    final String key = launchGrantKey(pmi, sourcePackage, sourceUser,
                            candidatePackage, profile.id, candidateScope);
                    final String anyKey = launchGrantKey(pmi, sourcePackage, sourceUser,
                            candidatePackage, profile.id, anyScope);
                    final IBinder token = new android.os.Binder();
                    // The explicit component pins the approved activity. Keep the caller's
                    // package/selector intact rather than rewriting the delivered request.
                    candidate.setComponent(component);
                    final LaunchApproval approval = new LaunchApproval(originalCaller,
                            destination.applicationInfo.uid, candidate);
                    Bundle capability = new Bundle();
                    capability.putBinder("token", token);
                    candidate.putExtra(APPROVAL_TOKEN, capability);
                    final var sender = mService.getIntentSenderLocked(INTENT_SENDER_ACTIVITY,
                            sourcePackage, featureId, originalCaller, profile.id, null, null,
                            System.identityHashCode(token), new Intent[] {candidate},
                            new String[] {resolvedType}, FLAG_ONE_SHOT | FLAG_IMMUTABLE, options);
                    if (sender == null) continue;
                    sLaunchApprovals.put(token, approval);
                    senders.add(new IntentSender(sender));
                    tokens.add(token);
                    keys.add(key);
                    anyKeys.add(anyKey);
                    scopes.add(candidateScope);
                    targetUsers.add(profile.id);
                    targetPackages.add(candidatePackage);
                    targetComponents.add(component);
                    targetInfos.add(destination);
                    spaces.add(profile.isCloneProfile() ? 1 : profile.isPrivateProfile() ? 2
                            : profile.isManagedProfile() ? 3 : 0);
                } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                    // Profile/package removal may race the chooser.
                }
            }
        }
        if (senders.isEmpty()) return false;
        final boolean[] remembered = new boolean[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            final String decision = resolveLaunchRuleDecision(rules, keys.get(i), anyKeys.get(i));
            remembered[i] = DECISION_ALLOW.equals(decision);
        }
        // Apply a remembered rule to the already-resolved target, even if matching
        // applications also exist in other profiles. Rules remain package-, profile-,
        // signer-, and scope-bound and never silently redirect to another destination.
        String resolvedDecision = null;
        for (int candidate = 0; candidate < keys.size(); candidate++) {
            if (targetUsers.get(candidate) != mUserId
                    || !targetComponents.get(candidate).equals(resolvedComponent)) continue;
            resolvedDecision = resolveLaunchRuleDecision(
                    rules, keys.get(candidate), anyKeys.get(candidate));
            if (resolvedDecision != null) break;
        }
        if (resolvedDecision == null) {
            for (int candidate = 0; candidate < anyKeys.size(); candidate++) {
                if (targetUsers.get(candidate) != mUserId
                        || !targetPackages.get(candidate).equals(mAInfo.packageName)) continue;
                // Only apply the package/profile wildcard key here; do not leak another
                // component's scoped rule onto resolvedComponent.
                resolvedDecision = resolveLaunchRuleDecision(
                        rules, null, anyKeys.get(candidate));
                if (resolvedDecision != null) break;
            }
        }
        if (DECISION_ALLOW.equals(resolvedDecision)) {
            tokens.forEach(sLaunchApprovals::remove);
            logAutoLaunchDecisionAsync(owner, sourcePackage, sourceUser,
                    targetPackage, mUserId, "auto_allow", original.getAction());
            return false;
        }
        if (DECISION_DENY.equals(resolvedDecision)) {
            tokens.forEach(sLaunchApprovals::remove);
            logAutoLaunchDecisionAsync(owner, sourcePackage, sourceUser,
                    targetPackage, mUserId, "auto_deny", original.getAction());
            mAbort = true;
            return true;
        }
        // The decision itself is one-shot, not just the eventual PendingIntent. A repeated
        // callback must not remove a token approved by the first decision before it is used.
        final java.util.concurrent.atomic.AtomicBoolean decisionReceived =
                new java.util.concurrent.atomic.AtomicBoolean();
        final android.os.RemoteCallback callback = new android.os.RemoteCallback(result -> {
            if (result == null || !decisionReceived.compareAndSet(false, true)) return;
            final int choice = result.getInt("choice", -1);
            final int action = result.getInt("action", 0);
            // Perform signer and profile-state verification outside mGlobalLock.
            final boolean[] verifiedCandidates = new boolean[tokens.size()];
            for (int i = 0; i < tokens.size(); i++) {
                final boolean needsVerification =
                        (i == choice && (action == 1 || action == 2))
                                || (action == 3 && (choice < 0 || i == choice));
                if (!needsVerification) continue;
                verifiedCandidates[i] = launchGrantStillMatches(pmi, keys.get(i), sourcePackage,
                                sourceUser, targetPackages.get(i), targetUsers.get(i),
                                scopes.get(i))
                        && mUserManager.isUserUnlocked(targetUsers.get(i))
                        && !mUserManager.isQuietModeEnabled(UserHandle.of(targetUsers.get(i)));
            }
            IntentSender approvedSender = null;
            final java.util.ArrayList<Integer> allowPersistIndices = new java.util.ArrayList<>();
            final java.util.ArrayList<Integer> denyPersistIndices = new java.util.ArrayList<>();
            synchronized (mService.mGlobalLock) {
                final long decisionNow = android.os.SystemClock.elapsedRealtime();
                for (int i = 0; i < tokens.size(); i++) {
                    final LaunchApproval approval = sLaunchApprovals.get(tokens.get(i));
                    final boolean validCandidate = approval != null
                            && !approval.allowed
                            && approval.expires >= decisionNow
                            && verifiedCandidates[i];
                    if (i == choice && (action == 1 || action == 2) && validCandidate) {
                        approval.allowed = true;
                        approvedSender = senders.get(i);
                        if (action == 2) {
                            allowPersistIndices.add(i);
                        }
                    } else {
                        if (action == 3 && validCandidate && (choice < 0 || i == choice)) {
                            denyPersistIndices.add(i);
                        }
                        sLaunchApprovals.remove(tokens.get(i));
                    }
                }
            }
            final java.util.ArrayList<org.json.JSONObject> recordsToPersist =
                    new java.util.ArrayList<>();
            for (int idx : allowPersistIndices) {
                try {
                    recordsToPersist.add(buildLaunchRuleRecord(
                            keys.get(idx), DECISION_ALLOW,
                            sourcePackage, sourceUser,
                            targetPackages.get(idx), targetUsers.get(idx),
                            scopes.get(idx)));
                } catch (org.json.JSONException e) {
                    Slog.w(TAG, "Could not build allow launch rule record", e);
                }
            }
            for (int idx : denyPersistIndices) {
                try {
                    recordsToPersist.add(buildLaunchRuleRecord(
                            keys.get(idx), DECISION_DENY,
                            sourcePackage, sourceUser,
                            targetPackages.get(idx), targetUsers.get(idx),
                            scopes.get(idx)));
                } catch (org.json.JSONException e) {
                    Slog.w(TAG, "Could not build deny launch rule record", e);
                }
            }
            final android.os.RemoteCallback response = result.getParcelable(
                    "response", android.os.RemoteCallback.class);
            final IntentSender finalSender = approvedSender;
            if (!recordsToPersist.isEmpty()) {
                com.android.internal.os.BackgroundThread.getHandler().post(() -> {
                    final boolean persisted = persistLaunchRulesToProvider(
                            owner, recordsToPersist);
                    refreshApprovalSettingsForUser(mServiceContext.getContentResolver(), owner);
                    if (response != null) {
                        final Bundle reply = new Bundle();
                        if (finalSender != null) reply.putParcelable("sender", finalSender);
                        reply.putBoolean("persisted", persisted);
                        response.sendResult(reply);
                    }
                });
            } else if (response != null) {
                final Bundle reply = new Bundle();
                if (finalSender != null) reply.putParcelable("sender", finalSender);
                reply.putBoolean("persisted", false);
                response.sendResult(reply);
            }
        }, mService.mH);
        // Defer label resolution until a dialog is actually needed (remembered allow/deny
        // returns above without loading APK labels). AviumPermission requires "labels" and
        // reads "source" (falling back to "sourcePackage"); "target" is unused.
        final String[] labels = new String[targetInfos.size()];
        for (int i = 0; i < targetInfos.size(); i++) {
            final CharSequence label = targetInfos.get(i).loadLabel(pm);
            labels[i] = label != null && label.length() > 0
                    ? label.toString() : targetPackages.get(i);
        }
        // Use the earliest candidate deadline so every displayed choice remains valid.
        // elapsedRealtime is shared with AviumPermission and does not reset on recreation.
        final org.json.JSONObject displayScope = buildLaunchScope(
                original, resolvedType, resolvedComponent);
        dialog.putExtra("expiresAtElapsedRealtime",
                sLaunchApprovals.get(tokens.get(0)).expires);
        dialog.putExtra("labels", labels);
        dialog.putExtra("sourcePackage", sourcePackage);
        dialog.putExtra("sourceUser", sourceUser);
        dialog.putExtra("targetPackage", targetPackage);
        dialog.putExtra("targetPackages", targetPackages.toArray(new String[0]));
        dialog.putExtra("spaceUserIds", targetUsers.stream().mapToInt(Integer::intValue).toArray());
        dialog.putExtra("remembered", remembered);
        dialog.putExtra("spaces", spaces.stream().mapToInt(Integer::intValue).toArray());
        dialog.putExtra("grantScope", displayScope.toString());
        dialog.putExtra("callback", callback);
        try {
            dialog.putExtra("source",
                    pm.getApplicationInfoAsUser(sourcePackage, 0, sourceUser).loadLabel(pm));
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            dialog.putExtra("source", sourcePackage);
        }
        mIntent = dialog;
        mInTask = null;
        mInTaskFragment = null;
        mActivityOptions = ActivityOptions.makeBasic();
        mRInfo = dialogInfo;
        mAInfo = dialogInfo.activityInfo;
        mResolvedType = null;
        // Match the platform's credential/harmful-app interceptors: retain attribution
        // to the real caller while the system substitutes a non-exported confirmation UI.
        mCallingUid = mRealCallingUid;
        mCallingPid = mRealCallingPid;
        return true;
    }

    /** Re-resolves a system-app URL handoff through the platform ResolverActivity. */
    @VisibleForTesting
    boolean interceptWithSystemResolver() {
        final Intent chooser = Intent.createChooser(new Intent(mIntent), null);
        chooser.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        final ResolveInfo resolver = mSupervisor.resolveIntent(chooser, null, mUserId, 0,
                mRealCallingUid, mRealCallingPid);
        if (resolver == null || resolver.activityInfo == null) return false;
        // resolveIntent alone does not populate Intent.component. ActivityRecord requires
        // the explicit resolved component, including when the chooser is an activity alias.
        final ActivityInfo chooserInfo = mSupervisor.resolveActivity(
                chooser, resolver, mStartFlags, null /* profilerInfo */);
        if (chooserInfo == null) return false;
        mIntent = chooser;
        mInTask = null;
        mInTaskFragment = null;
        mActivityOptions = ActivityOptions.makeBasic();
        mRInfo = resolver;
        mAInfo = chooserInfo;
        mResolvedType = null;
        mCallingUid = mRealCallingUid;
        mCallingPid = mRealCallingPid;
        return true;
    }

    private boolean hasCrossProfileAnimation() {
        return mActivityOptions != null
                && mActivityOptions.getAnimationType() == ANIM_OPEN_CROSS_PROFILE_APPS;
    }

    /**
     * If the activity option is the {@link ActivityOptions#ANIM_OPEN_CROSS_PROFILE_APPS} one,
     * defer the animation until the original intent is started.
     *
     * @return the activity option used to start the original intent.
     */
    private ActivityOptions deferCrossProfileAppsAnimationIfNecessary() {
        if (hasCrossProfileAnimation()) {
            mActivityOptions = null;
            return ActivityOptions.makeOpenCrossProfileAppsAnimation();
        }
        return ActivityOptions.makeBasic();
    }

    private boolean interceptQuietProfileIfNeeded() {
        // Do not intercept if the user has not turned off the profile
        if (!mUserManager.isQuietModeEnabled(UserHandle.of(mUserId))) {
            return false;
        }
        Slog.i(TAG, "Intent : " + mIntent + " intercepted for user: " + mUserId
                + " because quiet mode is enabled.");

        IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                FLAG_CANCEL_CURRENT | FLAG_ONE_SHOT);

        mIntent = UnlaunchableAppActivity.createInQuietModeDialogIntent(mUserId, target, mRInfo);
        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;

        final UserInfo parent = mUserManager.getProfileParent(mUserId);
        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, parent.id, 0,
                mRealCallingUid, mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }

    private boolean interceptSuspendedByAdminPackage() {
        DevicePolicyManagerInternal devicePolicyManager = LocalServices
                .getService(DevicePolicyManagerInternal.class);
        if (devicePolicyManager == null) {
            return false;
        }
        final UserInfo parent = mUserManager.getProfileParent(mUserId);
        if (android.app.admin.flags.Flags.policyTransparencyRefactorEnabled()) {
            // TODO(b/506093980): Consider extracting this part into a utility as it's repeated in
            //  other call sites of this intent.
            mIntent = new Intent(
                    Settings.ACTION_SHOW_SUSPENDED_PACKAGE_ADMIN_SUPPORT_DETAILS);
            mIntent.putExtra(EXTRA_USER_ID, mUserId);
            mIntent.setFlags(FLAG_ACTIVITY_NEW_TASK);
        } else {
            mIntent = devicePolicyManager.createShowAdminSupportIntent(mUserId, true);
            mIntent.putExtra(EXTRA_RESTRICTION, POLICY_SUSPEND_PACKAGES);
        }


        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;

        if (parent != null) {
            mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, parent.id, 0,
                    mRealCallingUid, mRealCallingPid);
        } else {
            mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, 0,
                    mRealCallingUid, mRealCallingPid);
        }
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }


    private boolean interceptLockedByAppLockPackageIfNeeded() {
        if (!(android.security.Flags.appLockApis() && android.security.Flags.appLockCore())) {
            return false;
        }
        if (mAInfo == null || mAInfo.applicationInfo == null) {
            return false;
        }
        final String launchingPackage = mAInfo.applicationInfo.packageName;
        if (launchingPackage == null) {
            return false;
        }
        // Do not intercept if the launching package is currently unlocked.
        if (!mService.mWindowManager.isPackageLockedByAppLockLocked(launchingPackage, mUserId)) {
            return false;
        }

        final boolean isActivityPermittedToBypass = mService.mWindowManager
                .isActivityPermittedToBypassAppLock(mIntent, mAInfo, mResolvedType, mUserId,
                        mPresumableLaunchDisplayArea.getDisplayId());

        if (isActivityPermittedToBypass && (mUserManager.isUserUnlocked(mUserId)
                || mAInfo.directBootAware)) {
            final String displayName = mAInfo.name != null ? mAInfo.name : launchingPackage;
            Slog.i(TAG, "Not intercepting " + displayName + " from an App Lock locked package "
                    + "because the activity is permitted to show without authentication.");
            return false;
        }

        final int targetFlags = mRequestCode >= 0
                ? (FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_CANCEL_CURRENT)
                : FLAG_IMMUTABLE;

        if (mRequestCode >= 0 && mIntent != null) {
            mIntent.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
        }

        final IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                targetFlags);

        // The launching package is locked. Redirect the user to LockedAppActivity for
        // authentication, which will unlock the package upon success.
        mIntent = LockedAppActivity.createLockedAppActivityIntent(launchingPackage, mUserId,
                target);

        if (mRequestCode >= 0) {
            mIntent.putExtra(LockedAppActivity.EXTRA_EXPECTS_RESULT, true);
        }

        if (mActivityOptions == null) {
            mActivityOptions = ActivityOptions.makeBasic();
        }
        mActivityOptions.setTaskOverlay(/* taskOverlay= */ true, /* canResume= */ true);
        if (mInTask != null) {
            mActivityOptions.setLaunchTaskId(mInTask.mTaskId);
            mIntent.putExtra(LockedAppActivity.EXTRA_IN_TARGET_TASK, true);
        }

        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;
        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, 0, mRealCallingUid,
                mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }

    private boolean interceptSuspendedPackageIfNeeded() {
        // Do not intercept if the package is not suspended
        if (!isPackageSuspended()) {
            return false;
        }
        final PackageManagerInternal pmi = mService.getPackageManagerInternalLocked();
        if (pmi == null) {
            return false;
        }
        final String suspendedPackage = mAInfo.applicationInfo.packageName;
        final UserPackage suspender = pmi.getSuspendingPackage(suspendedPackage, mUserId);
        if (suspender != null && PLATFORM_PACKAGE_NAME.equals(suspender.packageName)) {
            return interceptSuspendedByAdminPackage();
        }
        final SuspendDialogInfo dialogInfo = pmi.getSuspendedDialogInfo(suspendedPackage,
                suspender, mUserId);
        final Bundle crossProfileOptions = hasCrossProfileAnimation()
                ? ActivityOptions.makeOpenCrossProfileAppsAnimation().toBundle()
                : null;
        final IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                FLAG_IMMUTABLE);
        mIntent = SuspendedAppActivity.createSuspendedAppInterceptIntent(suspendedPackage,
                suspender, dialogInfo, crossProfileOptions, target, mUserId);
        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;
        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, 0,
                mRealCallingUid, mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }

    private boolean interceptLockTaskModeViolationPackageIfNeeded() {
        if (mAInfo == null || mAInfo.applicationInfo == null) {
            return false;
        }
        LockTaskController controller = mService.getLockTaskController();
        String packageName = mAInfo.applicationInfo.packageName;
        int lockTaskLaunchMode = ActivityRecord.getLockTaskLaunchMode(mAInfo, mActivityOptions);
        if (controller.isActivityAllowed(mUserId, packageName, lockTaskLaunchMode)) {
            return false;
        }
        mIntent = BlockedAppActivity.createIntent(mUserId, mAInfo.applicationInfo.packageName);
        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;
        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, 0,
                mRealCallingUid, mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }

    private boolean interceptDistractingPackageIfNeeded() {
        if (mAInfo == null || mAInfo.applicationInfo == null) {
            return false;
        }

        final String packageName = mAInfo.applicationInfo.packageName;
        if (!checkSpeedbumpRestrictions(mService, packageName, mUserId, mRealCallingUid)) {
            return false;
        }

        final String wellbeingPkg = mServiceContext.getPackageManager().getWellbeingPackageName();

        final Intent newIntent = new Intent(Intent.ACTION_WELLBEING_CONFIRM_WITH_SPEEDBUMP);
        newIntent.setPackage(wellbeingPkg);
        newIntent.putExtra(Intent.EXTRA_PACKAGE_NAME, packageName);

        final int targetFlags = mRequestCode >= 0
                ? (FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_CANCEL_CURRENT)
                : FLAG_IMMUTABLE;

        if (mRequestCode >= 0) {
            mIntent.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
        }

        // Clear split screen flag to force full screen when launched from speedbump.
        mIntent.setFlags(mIntent.getFlags() & ~Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);

        final int startSource;
        if (mService.mHomeProcess != null
                && mService.mHomeProcess.mUid == mOriginalCallerUid) {
            startSource = Intent.EXTRA_WELLBEING_SPEEDBUMP_ACTIVITY_START_SOURCE_LAUNCHER;
        } else if (mActivityOptions != null && mActivityOptions.getSourceInfo() != null) {
            final int sourceType = mActivityOptions.getSourceInfo().type;
            if (sourceType == ActivityOptions.SourceInfo.TYPE_NOTIFICATION) {
                startSource = Intent.EXTRA_WELLBEING_SPEEDBUMP_ACTIVITY_START_SOURCE_NOTIFICATION;
            } else if (sourceType == ActivityOptions.SourceInfo.TYPE_LOCKSCREEN) {
                startSource = Intent.EXTRA_WELLBEING_SPEEDBUMP_ACTIVITY_START_SOURCE_LOCK_SCREEN;
            } else {
                startSource = Intent.EXTRA_WELLBEING_SPEEDBUMP_ACTIVITY_START_SOURCE_UNKNOWN;
            }
        } else {
            startSource = Intent.EXTRA_WELLBEING_SPEEDBUMP_ACTIVITY_START_SOURCE_UNKNOWN;
        }
        newIntent.putExtra(Intent.EXTRA_WELLBEING_SPEEDBUMP_ACTIVITY_START_SOURCE, startSource);

        final IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                targetFlags);
        newIntent.putExtra(Intent.EXTRA_INTENT, target);
        if (mRequestCode >= 0) {
            newIntent.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
        } else {
            // Speedbumps run in a new task so they can be finished and removed independently.
            newIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }

        final ResolveInfo rInfo = mSupervisor.resolveIntent(newIntent, null, mUserId, 0,
                mRealCallingUid, mRealCallingPid);
        final ActivityInfo aInfo = mSupervisor.resolveActivity(newIntent, rInfo, mStartFlags,
                null /*profilerInfo*/);

        // If Digital Wellbeing cannot handle the intent, skip interception.
        if (aInfo == null) {
            return false;
        }

        mIntent = newIntent;
        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;
        mRInfo = rInfo;
        mAInfo = aInfo;
        return true;
    }

    @VisibleForTesting
    boolean hasForegroundActivitiesPackage(String packageName, PackageManagerInternal pmi) {
        return hasForegroundActivitiesPackage(mService, packageName, pmi, mUserId);
    }

    private static boolean hasForegroundActivitiesPackage(ActivityTaskManagerService service,
            String packageName, PackageManagerInternal pmi, int userId) {
        final int packageUid = pmi.getPackageUid(packageName, 0, userId);
        if (packageUid < 0) {
            return false;
        }
        if (service.mProcessMap == null) {
            return false;
        }
        final ArraySet<WindowProcessController> processes =
                service.mProcessMap.getProcesses(packageUid);
        if (processes != null) {
            for (int i = processes.size() - 1; i >= 0; i--) {
                final WindowProcessController wpc = processes.valueAt(i);
                if (wpc.hasForegroundActivities()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Checks if the given package is subject to speedbump restrictions, does not have any
     * foreground activities, and was not launched directly by the wellbeing app itself.
     */
    static boolean checkSpeedbumpRestrictions(ActivityTaskManagerService service,
            String packageName, int userId, int callingUid) {
        if (!Flags.activityStartInterceptorSpeedbumps()) {
            return false;
        }

        if (service == null || service.mContext == null) {
            return false;
        }

        final PackageManagerInternal pmi = service.getPackageManagerInternalLocked();
        if (pmi == null) {
            return false;
        }

        final int restrictions = pmi.getDistractingPackageRestrictions(packageName, userId);
        if ((restrictions & RESTRICTION_CONFIRM_WITH_SPEEDBUMP) == 0) {
            return false;
        }

        if (hasForegroundActivitiesPackage(service, packageName, pmi, userId)) {
            return false;
        }

        final PackageManager pm = service.mContext.getPackageManager();
        if (pm == null) {
            return false;
        }

        final String wellbeingPkg = pm.getWellbeingPackageName();
        if (wellbeingPkg == null) {
            return false;
        }

        // Do not intercept if the intent is launched from the wellbeing app itself,
        // otherwise it would result in an infinite interception loop.
        final int wellbeingUid = pmi.getPackageUid(wellbeingPkg, 0, userId);
        if (wellbeingUid < 0 || UserHandle.isSameApp(callingUid, wellbeingUid)) {
            return false;
        }

        return true;
    }

    private boolean interceptLockedProfileIfNeeded() {
        final Intent interceptingIntent = interceptWithConfirmCredentialsIfNeeded(mAInfo, mUserId);
        if (interceptingIntent == null) {
            return false;
        }
        mIntent = interceptingIntent;
        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;
        final TaskFragment taskFragment = getLaunchTaskFragment();
        // If we are intercepting and there was a task, convert it into an extra for the
        // ConfirmCredentials intent and unassign it, as otherwise the task will move to
        // front even if ConfirmCredentials is cancelled.
        if (mInTask != null) {
            mIntent.putExtra(EXTRA_TASK_ID, mInTask.mTaskId);
            mInTask = null;
        } else if (taskFragment != null) {
            // If the original intent is started to an embedded TaskFragment, append its parent task
            // id to extra. It is to embed back the original intent to the TaskFragment with the
            // same task.
            final Task parentTask = taskFragment.getTask();
            if (parentTask != null) {
                mIntent.putExtra(EXTRA_TASK_ID, parentTask.mTaskId);
            }
        }
        if (mActivityOptions == null) {
            mActivityOptions = ActivityOptions.makeBasic();
        }

        final UserInfo parent = mUserManager.getProfileParent(mUserId);
        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, parent.id, 0,
                mRealCallingUid, mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }

    /**
     * Creates an intent to intercept the current activity start with Confirm Credentials if needed.
     *
     * @return The intercepting intent if needed.
     */
    private Intent interceptWithConfirmCredentialsIfNeeded(ActivityInfo aInfo, int userId) {
        if (!mService.mAmInternal.shouldConfirmCredentials(userId)) {
            return null;
        }
        if ((aInfo.flags & ActivityInfo.FLAG_SHOW_WHEN_LOCKED) != 0
                && (mUserManager.isUserUnlocked(userId) || aInfo.directBootAware)) {
            return null;
        }
        final IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                FLAG_CANCEL_CURRENT | FLAG_ONE_SHOT | FLAG_IMMUTABLE);
        final KeyguardManager km = (KeyguardManager) mServiceContext
                .getSystemService(KEYGUARD_SERVICE);
        final Intent newIntent = km.createConfirmDeviceCredentialIntent(null, null, userId,
                true /* disallowBiometricsIfPolicyExists */);
        if (newIntent == null) {
            return null;
        }
        newIntent.setFlags(FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS |
                FLAG_ACTIVITY_TASK_ON_HOME);
        newIntent.putExtra(EXTRA_PACKAGE_NAME, aInfo.packageName);
        newIntent.putExtra(EXTRA_INTENT, target);
        return newIntent;
    }

    private boolean interceptHarmfulAppIfNeeded() {
        CharSequence harmfulAppWarning;
        try {
            harmfulAppWarning = mService.getPackageManager()
                    .getHarmfulAppWarning(mAInfo.packageName, mUserId);
        } catch (RemoteException | IllegalArgumentException ex) {
            return false;
        }

        if (harmfulAppWarning == null) {
            return false;
        }

        final IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                FLAG_CANCEL_CURRENT | FLAG_ONE_SHOT | FLAG_IMMUTABLE);

        mIntent = HarmfulAppWarningActivity.createHarmfulAppWarningIntent(mServiceContext,
                mAInfo.packageName, target, harmfulAppWarning);

        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;

        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, 0,
                mRealCallingUid, mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        return true;
    }

    private boolean interceptHomeIfNeeded() {
        if (mIntent == null || mPresumableLaunchDisplayArea == null
                || mService.mRootWindowContainer == null) {
            return false;
        }

        boolean intercepted = false;
        if (!ACTION_MAIN.equals(mIntent.getAction()) || (!mIntent.hasCategory(CATEGORY_HOME)
                && !mIntent.hasCategory(CATEGORY_SECONDARY_HOME))) {
            // not a home intent
            return false;
        }

        if (mComponentSpecified) {
            Slog.w(TAG, "Starting home with component specified, uid=" + mCallingUid);
            if (mService.isCallerRecents(mCallingUid)
                    || ActivityTaskManagerService.checkPermission(MANAGE_ACTIVITY_TASKS,
                    mCallingPid, mCallingUid) == PERMISSION_GRANTED) {
                // Allow home component specified from trusted callers.
                return false;
            }

            final ComponentName homeComponent = mIntent.getComponent();
            final Intent homeIntent = mService.getHomeIntent();
            final ActivityInfo aInfo = mService.mRootWindowContainer.resolveHomeActivity(
                    mUserId, homeIntent);
            if (!aInfo.getComponentName().equals(homeComponent)) {
                // Do nothing if the intent is not for the default home component.
                return false;
            }
        }

        if (!ActivityRecord.isHomeIntent(mIntent) || mComponentSpecified) {
            // This is not a standard home intent, make it so if possible.
            normalizeHomeIntent();
            intercepted = true;
        }

        intercepted |= replaceToSecondaryHomeIntentIfNeeded();
        if (intercepted) {
            mCallingPid = mRealCallingPid;
            mCallingUid = mRealCallingUid;
            mResolvedType = null;

            mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, /* flags= */ 0,
                    mRealCallingUid, mRealCallingPid);
            mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, /*profilerInfo=*/
                    null);
        }
        return intercepted;
    }

    private boolean interceptAutomatedPackageIfNeeded() {
        if (!android.companion.virtualdevice.flags.Flags.computerControlAccess()) {
            return false;
        }
        if (mAInfo == null || mAInfo.packageName == null || mPresumableLaunchDisplayArea == null) {
            return false;
        }
        Intent intent = mSupervisor.createAutomatedAppLaunchWarningIntent(
                mAInfo.packageName, mUserId, mCallingPackage,
                mPresumableLaunchDisplayArea.getDisplayId());
        if (intent == null) {
            return false;
        }

        final IntentSender target = createIntentSenderForOriginalIntent(mCallingUid,
                FLAG_CANCEL_CURRENT | FLAG_ONE_SHOT | FLAG_IMMUTABLE,
                mPresumableLaunchDisplayArea.getDisplayId());

        mIntent = intent.putExtra(EXTRA_INTENT, target);

        mCallingPid = mRealCallingPid;
        mCallingUid = mRealCallingUid;
        mResolvedType = null;

        mRInfo = mSupervisor.resolveIntent(mIntent, mResolvedType, mUserId, 0,
                mRealCallingUid, mRealCallingPid);
        mAInfo = mSupervisor.resolveActivity(mIntent, mRInfo, mStartFlags, null /*profilerInfo*/);
        mInTask = null;
        return true;
    }

    static boolean shouldInterceptStartActivityFromRecents(
            @NonNull ActivityTaskSupervisor supervisor,
            @NonNull TaskInfo taskInfo,
            @NonNull String callingPackage,
            @Nullable ActivityOptions options) {
        // TODO(b/456665032): handle other interceptions here too.
        if (!android.companion.virtualdevice.flags.Flags.computerControlAccess()) {
            return false;
        }
        final int launchDisplayId =
                options != null ? options.getLaunchDisplayId() : DEFAULT_DISPLAY;
        return supervisor.createAutomatedAppLaunchWarningIntent(
                        taskInfo.baseIntent.getComponent().getPackageName(),
                        taskInfo.userId,
                        callingPackage,
                        launchDisplayId)
                != null;
    }

    private void normalizeHomeIntent() {
        Slog.w(TAG, "The home Intent is not correctly formatted");
        if (mIntent.getCategories().size() > 1) {
            Slog.d(TAG, "Purge home intent categories");
            boolean isSecondaryHome = false;
            final Object[] categories = mIntent.getCategories().toArray();
            for (int i = categories.length - 1; i >= 0; i--) {
                final String category = (String) categories[i];
                if (CATEGORY_SECONDARY_HOME.equals(category)) {
                    isSecondaryHome = true;
                }
                mIntent.removeCategory(category);
            }
            mIntent.addCategory(isSecondaryHome ? CATEGORY_SECONDARY_HOME : CATEGORY_HOME);
        }
        if (mIntent.getType() != null || mIntent.getData() != null) {
            Slog.d(TAG, "Purge home intent data/type");
            mIntent.setType(null);
        }
        if (mComponentSpecified) {
            Slog.d(TAG, "Purge home intent component, " + mIntent.getComponent());
            mIntent.setComponent(null);
        }
        mIntent.addFlags(FLAG_ACTIVITY_NEW_TASK);
    }

    private boolean replaceToSecondaryHomeIntentIfNeeded() {
        if (!mIntent.hasCategory(Intent.CATEGORY_HOME)) {
            // Already a secondary home intent, leave it alone.
            return false;
        }
        if (mService.mRootWindowContainer.shouldPlacePrimaryHomeOnDisplay(
                mPresumableLaunchDisplayArea.getDisplayId())) {
            // Primary home can be launched to the display area.
            return false;
        }
        if (!mService.mRootWindowContainer.shouldPlaceSecondaryHomeOnDisplayArea(
                mPresumableLaunchDisplayArea)) {
            // Secondary home cannot be launched on the display area.
            return false;
        }

        // At this point we have a primary home intent for a display that does not support primary
        // home activity but it supports secondary home one. So replace it with secondary home.
        Pair<ActivityInfo, Intent> info = mService.mRootWindowContainer
                .resolveSecondaryHomeActivity(mUserId, mPresumableLaunchDisplayArea);
        mIntent = info.second;
        // The new task flag is needed because the home activity should already be in the root task
        // and should not be moved to the caller's task. Also, activities cannot change their type,
        // e.g. a standard activity cannot become a home activity.
        mIntent.addFlags(FLAG_ACTIVITY_NEW_TASK);
        return true;
    }

    private boolean isPackageSuspended() {
        return mAInfo != null && mAInfo.applicationInfo != null
                && (mAInfo.applicationInfo.flags & FLAG_SUSPENDED) != 0;
    }

    /**
     * Called when an activity is successfully launched.
     */
    void onActivityLaunched(TaskInfo taskInfo, ActivityRecord r) {
        final SparseArray<ActivityInterceptorCallback> callbacks =
                mService.getActivityInterceptorCallbacks();
        final ActivityInterceptorCallback.ActivityInterceptorInfo info = getInterceptorInfo(() -> {
            synchronized (mService.mGlobalLock) {
                r.clearOptionsAnimationForSiblings();
            }
        });
        for (int i = 0; i < callbacks.size(); i++) {
            final ActivityInterceptorCallback callback = callbacks.valueAt(i);
            callback.onActivityLaunched(taskInfo, r.info, info);
        }
    }

    private ActivityInterceptorCallback.ActivityInterceptorInfo getInterceptorInfo(
            @Nullable Runnable clearOptionsAnimation) {
        return new ActivityInterceptorCallback.ActivityInterceptorInfo.Builder(mCallingUid,
                mCallingPid, mRealCallingUid, mRealCallingPid, mUserId, mIntent, mRInfo, mAInfo)
                .setResolvedType(mResolvedType)
                .setCallingPackage(mCallingPackage)
                .setCallingFeatureId(mCallingFeatureId)
                .setCheckedOptions(mActivityOptions)
                .setClearOptionsAnimationRunnable(clearOptionsAnimation)
                .setSourceDisplayId(mSourceDisplayId)
                .build();
    }

}
