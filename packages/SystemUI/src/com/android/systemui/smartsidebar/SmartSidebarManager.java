/*
 * Copyright (C) 2026 The AviumUI Project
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

package com.android.systemui.smartsidebar;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.ActivityTaskManager;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.TaskStackListener;
import android.app.WindowConfiguration;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.util.Log;

import com.android.internal.logging.InstanceId;
import com.android.systemui.CoreStartable;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dump.DumpManager;
import com.android.wm.shell.shared.split.SplitScreenConstants;
import com.android.wm.shell.splitscreen.SplitScreen;

import org.avium.smartsidebar.ISmartSidebar;
import org.avium.smartsidebar.ISmartSidebarHost;
import org.avium.smartsidebar.SmartSidebarConfig;
import org.avium.smartsidebar.SmartSidebarContract;

import java.io.PrintWriter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.inject.Inject;

/**
 * SystemUI side bridge to the smart sidebar application.
 *
 * <p>Responsibilities:
 * <ul>
 *     <li>bind / unbind the {@code org.avium.smartsidebar.SidebarService};</li>
 *     <li>push the environment (allowed, foreground package, recents, user) to it;</li>
 *     <li>receive {@link #openFromGesture(boolean, float)} from the edge short-swipe + hold
 *     gesture and forward it;</li>
 *     <li>perform the operations that only SystemUI can do (split screen).</li>
 * </ul>
 *
 * <p>Threading: public methods may be called from any thread, everything is posted to the main
 * thread and all Binder calls to the sidebar app are executed on a dedicated single thread so that
 * SystemUI is never blocked on the app.
 */
@SysUISingleton
public class SmartSidebarManager implements CoreStartable {

    private static final String TAG = "SmartSidebar";
    private static final boolean DEBUG = Log.isLoggable(TAG, Log.DEBUG);

    /** Safety net against rapid duplicate triggers. */
    private static final long OPEN_DEBOUNCE_MS = 800;

    /** Delay before we try to re-bind a sidebar service that went away. */
    private static final long REBIND_DELAY_MS = 3000;

    private static final int MAX_RECENT_PACKAGES = 12;

    private final Context mContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "smart-sidebar-binder");
        thread.setDaemon(true);
        return thread;
    });

    private final ArrayDeque<String> mRecentPackages = new ArrayDeque<>();
    private final CopyOnWriteArraySet<Runnable> mSidebarMasterEnabledListeners =
            new CopyOnWriteArraySet<>();
    private volatile boolean mLastSidebarMasterEnabled;

    private ISmartSidebar mService;
    private boolean mBinding;
    private boolean mBound;
    private String mForegroundPackage;
    private long mLastOpenUptime;
    private boolean mStarted;
    private final Optional<SplitScreen> mSplitScreen;
    /** Task that currently owns the screen, used as the other half of a split. */
    private int mTopTaskId = ActivityTaskManager.INVALID_TASK_ID;
    private int mTopTaskUserId = UserHandle.USER_SYSTEM;

    /** Pending open request when the very first gesture arrives before the service is bound. */
    private boolean mPendingOpen;
    private boolean mPendingLeft;
    private float mPendingY;

    private final ISmartSidebarHost mHost = new ISmartSidebarHost.Stub() {
        @Override
        public void onPanelShown(boolean left) {
            if (DEBUG) Log.d(TAG, "panel shown, left=" + left);
        }

        @Override
        public void onPanelHidden() {
            if (DEBUG) Log.d(TAG, "panel hidden");
        }

        @Override
        public void onRequestSplit(ComponentName component, int side, int userId) {
            mMainHandler.post(() -> requestSplit(component, side, userId));
        }

        @Override
        public void onError(int code, String message) {
            Log.w(TAG, "error " + code + ": " + message);
        }
    };

    private final ServiceConnection mConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, android.os.IBinder binder) {
            if (DEBUG) Log.d(TAG, "sidebar service connected: " + name);
            mMainHandler.removeCallbacks(mRebindRunnable);
            mBinding = false;
            mBound = true;
            mService = ISmartSidebar.Stub.asInterface(binder);
            callService(service -> service.attachHost(mHost));
            pushEnvironment();
            if (mPendingOpen) {
                mPendingOpen = false;
                final boolean left = mPendingLeft;
                final float y = mPendingY;
                callService(service -> service.openFromGesture(left, y));
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            Log.w(TAG, "sidebar service disconnected: " + name);
            unbind();
            mPendingOpen = false;
            mMainHandler.removeCallbacks(mRebindRunnable);
            mMainHandler.postDelayed(mRebindRunnable, REBIND_DELAY_MS);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            Log.w(TAG, "sidebar service binding died: " + name);
            unbind();
            mPendingOpen = false;
            mMainHandler.removeCallbacks(mRebindRunnable);
            mMainHandler.postDelayed(mRebindRunnable, REBIND_DELAY_MS);
        }

        @Override
        public void onNullBinding(ComponentName name) {
            Log.w(TAG, "sidebar service returned null binding: " + name);
            unbind();
            mPendingOpen = false;
        }
    };

    private final TaskStackListener mTaskStackListener = new TaskStackListener() {
        @Override
        public void onTaskMovedToFront(ActivityManager.RunningTaskInfo taskInfo) {
            final ComponentName top = taskInfo.topActivity != null
                    ? taskInfo.topActivity : taskInfo.baseActivity;
            if (top == null) {
                return;
            }
            final int taskId = taskInfo.taskId;
            final int windowingMode = taskInfo.getWindowingMode();
            final int activityType = taskInfo.getActivityType();
            final int userId = taskInfo.userId;
            mMainHandler.post(() -> {
                if (windowingMode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN
                        && activityType == WindowConfiguration.ACTIVITY_TYPE_STANDARD) {
                    mTopTaskId = taskId;
                    mTopTaskUserId = userId;
                } else if (activityType == WindowConfiguration.ACTIVITY_TYPE_HOME
                        || activityType == WindowConfiguration.ACTIVITY_TYPE_RECENTS
                        || (windowingMode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN
                                && activityType != WindowConfiguration.ACTIVITY_TYPE_STANDARD)) {
                    mTopTaskId = ActivityTaskManager.INVALID_TASK_ID;
                }
                onForegroundChanged(top.getPackageName());
            });
        }

        @Override
        public void onTaskRemoved(int taskId) {
            mMainHandler.post(() -> {
                if (mTopTaskId == taskId) {
                    mTopTaskId = ActivityTaskManager.INVALID_TASK_ID;
                }
            });
        }
    };

    private final Runnable mSystemPropertiesCallback = () -> {
        final boolean enabled = isEnabled();
        if (enabled == mLastSidebarMasterEnabled) {
            return;
        }
        mLastSidebarMasterEnabled = enabled;
        mMainHandler.post(() -> {
            for (Runnable listener : mSidebarMasterEnabledListeners) {
                listener.run();
            }
        });
    };

    private final Runnable mRebindRunnable = () -> {
        if (isEnabled() && mService == null) {
            if (DEBUG) Log.d(TAG, "rebinding sidebar service");
            ensureBound();
        }
    };

    private final BroadcastReceiver mUserSwitchReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (DEBUG) Log.d(TAG, "user switched, rebinding");
            mMainHandler.post(() -> {
                mPendingOpen = false;
                mTopTaskId = ActivityTaskManager.INVALID_TASK_ID;
                mTopTaskUserId = currentUserId();
                mForegroundPackage = null;
                mRecentPackages.clear();
                unbind();
                pushEnvironment();
                if (isEnabled()) {
                    ensureBound();
                }
            });
        }
    };

    private final BroadcastReceiver mScreenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            pushEnvironment();
        }
    };

    @Inject
    public SmartSidebarManager(
            Context context,
            DumpManager dumpManager,
            Optional<SplitScreen> splitScreen) {
        mContext = context;
        mSplitScreen = splitScreen;
        dumpManager.registerCriticalDumpable(TAG, this);
    }

    @Override
    public void start() {
        if (mStarted) {
            return;
        }
        mStarted = true;
        mLastSidebarMasterEnabled = isEnabled();
        SystemProperties.addChangeCallback(mSystemPropertiesCallback);
        registerTaskStackListener();
        registerReceivers();
        if (isEnabled()) {
            mMainHandler.post(this::ensureBound);
        }
        if (DEBUG) Log.d(TAG, "SmartSidebarManager started");
    }

    // ------------------------------------------------------------------------------------
    // Called by EdgeBackGestureHandler
    // ------------------------------------------------------------------------------------

    /**
     * Opens the panel on the given side. Safe to call from any thread; the panel is opened on the
     * side the gesture started from.
     */
    public void openFromGesture(boolean left, float y) {
        if (!isEnabled()) {
            if (DEBUG) Log.d(TAG, "openFromGesture: disabled");
            return;
        }
        mMainHandler.post(() -> {
            if (!isAllowedNow() || !allowsEdge(left)) {
                if (DEBUG) Log.d(TAG, "openFromGesture: not allowed now");
                return;
            }
            final long now = SystemClock.uptimeMillis();
            if (now - mLastOpenUptime < OPEN_DEBOUNCE_MS) {
                if (DEBUG) Log.d(TAG, "openFromGesture: debounced");
                return;
            }
            mLastOpenUptime = now;
            ensureBound();
            if (mService == null) {
                mPendingOpen = true;
                mPendingLeft = left;
                mPendingY = y;
                if (DEBUG) Log.d(TAG, "openFromGesture: pending, service not bound yet");
                return;
            }
            callService(service -> service.openFromGesture(left, y));
        });
    }

    public boolean isEnabled() {
        return SmartSidebarConfig.isEnabled();
    }

    public void addSidebarMasterEnabledListener(Runnable listener) {
        if (listener != null) {
            mSidebarMasterEnabledListeners.add(listener);
        }
    }

    public void removeSidebarMasterEnabledListener(Runnable listener) {
        if (listener != null) {
            mSidebarMasterEnabledListeners.remove(listener);
        }
    }

    /** Whether the given edge is allowed to open the panel for the current user. */
    public boolean allowsEdge(boolean left) {
        final ContentResolver cr = mContext.getContentResolver();
        final int userId = currentUserId();
        return left ? SmartSidebarConfig.allowsLeftEdge(cr, userId)
                : SmartSidebarConfig.allowsRightEdge(cr, userId);
    }

    /**
     * Whether a short-swipe + hold gesture on the given edge is allowed to arm right now. Checked
     * upfront at ACTION_DOWN so disabled edges, keyguard and disabled landscape orientations never
     * vibrate or swallow a normal back gesture.
     */
    public boolean canStartGesture(boolean left) {
        return isAllowedNow() && allowsEdge(left);
    }

    // ------------------------------------------------------------------------------------
    // Environment
    // ------------------------------------------------------------------------------------

    private void onForegroundChanged(String packageName) {
        mForegroundPackage = packageName;
        mRecentPackages.remove(packageName);
        mRecentPackages.addFirst(packageName);
        while (mRecentPackages.size() > MAX_RECENT_PACKAGES) {
            mRecentPackages.removeLast();
        }
        pushEnvironment();
    }

    private void pushEnvironment() {
        if (!mStarted) {
            return;
        }
        final boolean allowed = isAllowedNow();
        final String foreground = mForegroundPackage;
        final String[] recents = mRecentPackages.toArray(new String[0]);
        final int userId = currentUserId();
        if (DEBUG) {
            Log.d(TAG, "pushEnvironment: allowed=" + allowed + " fg=" + foreground
                    + " user=" + userId);
        }
        if (mService == null) {
            return;
        }
        callService(service -> service.updateEnvironment(allowed, foreground, recents, userId));
    }

    private boolean isAllowedNow() {
        if (!isEnabled()) {
            return false;
        }
        final ContentResolver cr = mContext.getContentResolver();
        final int userId = currentUserId();
        final boolean landscape = mContext.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape && !SmartSidebarConfig.isLandscapeEnabled(cr, userId)) {
            return false;
        }
        final KeyguardManager km = mContext.getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            return false;
        }
        return true;
    }

    private int currentUserId() {
        return ActivityManager.getCurrentUser();
    }

    // ------------------------------------------------------------------------------------
    // Binding
    // ------------------------------------------------------------------------------------

    private void ensureBound() {
        if (mService != null || mBound || mBinding) {
            return;
        }
        mBinding = true;
        final Intent intent = new Intent().setComponent(SmartSidebarContract.SERVICE_SIDEBAR);
        try {
            if (DEBUG) Log.d(TAG, "binding sidebar service for user " + currentUserId());
            final boolean bound = mContext.bindServiceAsUser(intent, mConnection,
                    Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT,
                    UserHandle.of(currentUserId()));
            if (!bound) {
                Log.w(TAG, "bindServiceAsUser returned false");
                unbind();
            }
        } catch (Exception e) {
            Log.e(TAG, "Unable to bind sidebar service", e);
            mBinding = false;
            mBound = false;
            mService = null;
        }
    }

    private void unbind() {
        if (!mBound && !mBinding) {
            return;
        }
        try {
            mContext.unbindService(mConnection);
        } catch (Exception e) {
            Log.w(TAG, "unbindService failed", e);
        }
        mBound = false;
        mBinding = false;
        mService = null;
    }

    // ------------------------------------------------------------------------------------
    // Requests that only SystemUI can perform
    // ------------------------------------------------------------------------------------

    private void requestSplit(ComponentName component, int side, int requestedUserId) {
        if (component == null) {
            reportError(SmartSidebarContract.ERROR_APP_NOT_FOUND, "split: null component");
            return;
        }
        if (!mSplitScreen.isPresent()) {
            reportError(SmartSidebarContract.ERROR_SPLIT_UNSUPPORTED, "no SplitScreen");
            return;
        }
        if (mTopTaskId == ActivityTaskManager.INVALID_TASK_ID) {
            reportError(SmartSidebarContract.ERROR_SPLIT_UNSUPPORTED, "no fullscreen task");
            return;
        }

        final int userId = requestedUserId >= 0 ? requestedUserId : mTopTaskUserId;
        final int position = side == SmartSidebarContract.SPLIT_SIDE_LEFT
                ? SplitScreenConstants.SPLIT_POSITION_TOP_OR_LEFT
                : SplitScreenConstants.SPLIT_POSITION_BOTTOM_OR_RIGHT;
        final Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            final PendingIntent pendingIntent = PendingIntent.getActivityAsUser(
                    mContext, component.hashCode(), intent,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT,
                    null, UserHandle.of(userId));
            if (DEBUG) {
                Log.d(TAG, "requestSplit: " + component + " side=" + side
                        + " task=" + mTopTaskId + " user=" + userId);
            }
            mSplitScreen.get().startIntentAndTask(
                    pendingIntent,
                    userId,
                    ActivityOptions.makeBasic().toBundle(),
                    mTopTaskId,
                    null,
                    position,
                    SplitScreenConstants.SNAP_TO_2_50_50,
                    null,
                    InstanceId.fakeInstanceId(0));
        } catch (Exception e) {
            Log.e(TAG, "Unable to start split", e);
            reportError(SmartSidebarContract.ERROR_SPLIT_FAILED, String.valueOf(e));
        }
    }

    private void reportError(int code, String message) {
        Log.w(TAG, "error " + code + ": " + message);
    }

    // ------------------------------------------------------------------------------------
    // Wiring
    // ------------------------------------------------------------------------------------

    private void registerTaskStackListener() {
        try {
            ActivityTaskManager.getService().registerTaskStackListener(mTaskStackListener);
        } catch (RemoteException e) {
            Log.e(TAG, "Unable to register task stack listener", e);
        }
    }

    private void registerReceivers() {
        try {
            mContext.registerReceiver(mUserSwitchReceiver,
                    new IntentFilter(Intent.ACTION_USER_SWITCHED));
            final IntentFilter screenFilter = new IntentFilter();
            screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
            screenFilter.addAction(Intent.ACTION_SCREEN_ON);
            screenFilter.addAction(Intent.ACTION_USER_PRESENT);
            mContext.registerReceiver(mScreenStateReceiver, screenFilter);
        } catch (Exception e) {
            Log.e(TAG, "Unable to register receivers", e);
        }
    }

    private interface ServiceCall {
        void run(ISmartSidebar service) throws RemoteException;
    }

    private void callService(ServiceCall call) {
        final ISmartSidebar service = mService;
        if (service == null) {
            return;
        }
        mExecutor.execute(() -> {
            try {
                call.run(service);
            } catch (RemoteException | RuntimeException e) {
                Log.w(TAG, "Sidebar call failed", e);
            }
        });
    }

    @Override
    public void dump(PrintWriter pw, String[] args) {
        pw.println("SmartSidebarManager:");
        pw.println("  enabled=" + isEnabled());
        pw.println("  allowedNow=" + isAllowedNow());
        pw.println("  bound=" + mBound + " service=" + (mService != null));
        pw.println("  foreground=" + mForegroundPackage);
        pw.println("  recents=" + new ArrayList<>(mRecentPackages));
        pw.println("  userId=" + currentUserId());
        pw.println("  pendingOpen=" + mPendingOpen);
        pw.println("  splitAvailable=" + mSplitScreen.isPresent());
        pw.println("  topTaskId=" + mTopTaskId + " (user " + mTopTaskUserId + ")");
    }
}
