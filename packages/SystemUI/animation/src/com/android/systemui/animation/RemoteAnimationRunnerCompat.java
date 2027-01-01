/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.animation;

import static android.app.WindowConfiguration.ACTIVITY_TYPE_HOME;
import static android.view.WindowManager.TRANSIT_CLOSE;
import static android.view.WindowManager.TRANSIT_OLD_NONE;
import static android.view.WindowManager.TRANSIT_OPEN;
import static android.view.WindowManager.TRANSIT_TO_BACK;
import static android.view.WindowManager.TRANSIT_TO_FRONT;
import static android.window.TransitionInfo.FLAG_CONFIG_AT_END;
import static android.window.TransitionInfo.FLAG_IS_DISPLAY;
import static android.window.TransitionInfo.FLAG_IS_WALLPAPER;

import static com.android.internal.util.Preconditions.checkArgument;
import static com.android.wm.shell.shared.TransitionUtil.FLAG_IS_DESKTOP_WALLPAPER_ACTIVITY;
import static com.android.wm.shell.shared.TransitionUtil.isClosingMode;
import static com.android.wm.shell.shared.TransitionUtil.isOpeningMode;

import android.os.IBinder;
import android.os.RemoteException;
import android.util.ArrayMap;
import android.util.Log;
import android.util.SparseBooleanArray;
import android.view.IRemoteAnimationFinishedCallback;
import android.view.IRemoteAnimationRunner;
import android.view.RemoteAnimationTarget;
import android.view.SurfaceControl;
import android.view.WindowManager;
import android.view.WindowManager.TransitionOldType;
import android.window.ActivityTransitionInfo;
import android.window.IRemoteTransition;
import android.window.IRemoteTransitionFinishedCallback;
import android.window.RemoteTransitionStub;
import android.window.TransitionInfo;

import com.android.wm.shell.shared.CounterRotator;

import java.util.ArrayList;

public abstract class RemoteAnimationRunnerCompat extends IRemoteAnimationRunner.Stub {

    /**
     * Optional process-local hook allowing Launcher to preserve live mid-open surface bounds
     * across transition cancellation / return-to-home startup without a 100%-fullscreen flash.
     */
    public interface TransitionInterruptHook {
        void onBeforeMergeCancel(TransitionInfo activeOpenInfo,
                ArrayMap<SurfaceControl, SurfaceControl> activeLeashMap,
                SurfaceControl.Transaction finishTransaction);

        void onBeforeReturnToHomeStart(TransitionInfo info,
                ArrayMap<SurfaceControl, SurfaceControl> leashMap,
                SurfaceControl.Transaction startTransaction);

        default void onBeforeAppLaunchStart(TransitionInfo info,
                ArrayMap<SurfaceControl, SurfaceControl> leashMap,
                SurfaceControl.Transaction startTransaction) {}
    }

    public static volatile TransitionInterruptHook sInterruptHook;
    private static final String TAG = "RemoteAnimRunnerCompat";

    public abstract void onAnimationStart(@WindowManager.TransitionOldType int transit,
            RemoteAnimationTarget[] apps, RemoteAnimationTarget[] wallpapers,
            RemoteAnimationTarget[] nonApps, Runnable finishedCallback);

    @Override
    public final void onAnimationStart(@TransitionOldType int transit,
            RemoteAnimationTarget[] apps,
            RemoteAnimationTarget[] wallpapers,
            RemoteAnimationTarget[] nonApps,
            final IRemoteAnimationFinishedCallback finishedCallback) {

        onAnimationStart(transit, apps, wallpapers,
                nonApps, () -> {
                    try {
                        finishedCallback.onAnimationFinished();
                    } catch (RemoteException e) {
                        Log.e(TAG, "Failed to call app controlled animation finished callback", e);
                    }
                });
    }

    public IRemoteTransition toRemoteTransition() {
        return wrap(this);
    }

    /** Wraps a remote animation runner in a remote-transition. */
    public static RemoteTransitionStub wrap(IRemoteAnimationRunner runner) {
        return new RemoteTransitionStub() {
            final ArrayMap<IBinder, Runnable> mFinishRunnables = new ArrayMap<>();
            final ArrayMap<IBinder, Runnable> mMergeCancelRunnables = new ArrayMap<>();
            final ArrayMap<IBinder, SparseBooleanArray> mOpeningTaskIds = new ArrayMap<>();

            @Override
            public void startAnimation(IBinder token, TransitionInfo info,
                    SurfaceControl.Transaction t,
                    IRemoteTransitionFinishedCallback finishCallback) throws RemoteException {
                // When re-tapping an app icon mid-close while RecentsTransition is finishing,
                // WM Core marks the still-visible task as TRANSIT_CHANGE + FLAG_MOVED_TO_TOP.
                // Promote it to TRANSIT_TO_FRONT on OPEN transitions so AppLaunchAnimationRunner
                // reverses it seamlessly from mid-air instead of hard-cutting to 100% fullscreen.
                if (info.getType() == TRANSIT_OPEN || info.getType() == TRANSIT_TO_FRONT) {
                    for (int i = info.getChanges().size() - 1; i >= 0; --i) {
                        final TransitionInfo.Change c = info.getChanges().get(i);
                        if (c.getMode() == android.view.WindowManager.TRANSIT_CHANGE
                                && (c.getFlags() & TransitionInfo.FLAG_MOVED_TO_TOP) != 0
                                && c.getTaskInfo() != null
                                && c.getTaskInfo().getActivityType() != ACTIVITY_TYPE_HOME) {
                            c.setMode(TRANSIT_TO_FRONT);
                        }
                    }
                }
                final ArrayMap<SurfaceControl, SurfaceControl> leashMap = new ArrayMap<>();
                final RemoteAnimationTarget[] apps =
                        RemoteAnimationTargetCompat.wrapApps(info, t, leashMap);
                final RemoteAnimationTarget[] wallpapers =
                        RemoteAnimationTargetCompat.wrapNonApps(
                                info, true /* wallpapers */, t, leashMap);
                final RemoteAnimationTarget[] nonApps =
                        RemoteAnimationTargetCompat.wrapNonApps(
                                info, false /* wallpapers */, t, leashMap);

                // TODO(b/177438007): Move this set-up logic into launcher's animation impl.
                boolean isReturnToHome = false;
                TransitionInfo.Change launcherTask = null;
                TransitionInfo.Change wallpaper = null;
                int launcherLayer = 0;
                int rotateDelta = 0;
                float displayW = 0;
                float displayH = 0;
                for (int i = info.getChanges().size() - 1; i >= 0; --i) {
                    final TransitionInfo.Change change = info.getChanges().get(i);
                    // skip changes that we didn't wrap
                    if (!leashMap.containsKey(change.getLeash())) continue;
                    if (change.getTaskInfo() != null
                            && change.getTaskInfo().getActivityType() == ACTIVITY_TYPE_HOME) {
                        isReturnToHome = change.getMode() == TRANSIT_OPEN
                                || change.getMode() == TRANSIT_TO_FRONT;
                        launcherTask = change;
                        launcherLayer = info.getChanges().size() - i;
                    } else if ((change.getFlags() & FLAG_IS_WALLPAPER) != 0) {
                        wallpaper = change;
                    }
                    if (change.getParent() == null && change.getEndRotation() >= 0
                            && change.getEndRotation() != change.getStartRotation()) {
                        rotateDelta = change.getEndRotation() - change.getStartRotation();
                        displayW = change.getEndAbsBounds().width();
                        displayH = change.getEndAbsBounds().height();
                    }
                }

                // Prepare for rotation if there is one
                final CounterRotator counterLauncher = new CounterRotator();
                final CounterRotator counterWallpaper = new CounterRotator();
                if (launcherTask != null && rotateDelta != 0 && launcherTask.getParent() != null) {
                    final TransitionInfo.Change parent = info.getChange(launcherTask.getParent());
                    if (parent != null) {
                        counterLauncher.setup(t, parent.getLeash(), rotateDelta, displayW,
                                displayH);
                    } else {
                        Log.e(TAG, "Malformed: " + launcherTask + " has parent="
                                + launcherTask.getParent() + " but it's not in info.");
                    }
                    if (counterLauncher.getSurface() != null) {
                        t.setLayer(counterLauncher.getSurface(), launcherLayer);
                    }
                }

                final ArrayList<SurfaceControl> mountedClosingSnapshots = new ArrayList<>();
                if (isReturnToHome) {
                    if (counterLauncher.getSurface() != null) {
                        t.setLayer(counterLauncher.getSurface(), info.getChanges().size() * 3);
                    }
                    // Need to "boost" the closing things since that's what launcher expects.
                    for (int i = info.getChanges().size() - 1; i >= 0; --i) {
                        final TransitionInfo.Change change = info.getChanges().get(i);
                        final SurfaceControl leash = leashMap.get(change.getLeash());
                        // skip changes that we didn't wrap
                        if (leash == null) continue;
                        final int mode = info.getChanges().get(i).getMode();
                        // Only deal with independent layers
                        if (!TransitionInfo.isIndependent(change, info)) continue;
                        if (mode == TRANSIT_CLOSE || mode == TRANSIT_TO_BACK) {
                            t.setLayer(leash, info.getChanges().size() * 3 - i);
                            counterLauncher.addChild(t, leash);
                            final SurfaceControl snapshot = change.getSnapshot();
                            if (snapshot != null && snapshot.isValid()
                                    && (change.getFlags() & TransitionInfo.FLAG_TRANSLUCENT) == 0) {
                                // Hand off real closing app visibility & input before Launcher
                                // accepts clicks: hide the foreign-UID task leash and render the
                                // remaining shrink via the system-managed non-interactive snapshot.
                                t.reparent(snapshot, leash)
                                        .setLayer(snapshot, 1)
                                        .setPosition(snapshot, 0f, 0f)
                                        .setAlpha(snapshot, 1f)
                                        .show(snapshot);
                                t.hide(change.getLeash()).setAlpha(change.getLeash(), 0f);
                                mountedClosingSnapshots.add(snapshot);
                            }
                        }
                    }
                    // Make wallpaper visible immediately since launcher apparently won't do this.
                    for (int i = wallpapers.length - 1; i >= 0; --i) {
                        t.show(wallpapers[i].leash);
                        t.setAlpha(wallpapers[i].leash, 1.f);
                    }
                    resetLauncherAlphaOnDesktopExit(info, launcherTask, leashMap, t);
                    final TransitionInterruptHook hook = sInterruptHook;
                    if (hook != null) {
                        hook.onBeforeReturnToHomeStart(info, leashMap, t);
                    }
                } else {
                    if (launcherTask != null) {
                        counterLauncher.addChild(t, leashMap.get(launcherTask.getLeash()));
                    }
                    if (wallpaper != null && rotateDelta != 0 && wallpaper.getParent() != null) {
                        final TransitionInfo.Change parent = info.getChange(wallpaper.getParent());
                        if (parent != null) {
                            counterWallpaper.setup(t, parent.getLeash(), rotateDelta, displayW,
                                    displayH);
                        } else {
                            Log.e(TAG, "Malformed: " + wallpaper + " has parent="
                                    + wallpaper.getParent() + " but it's not in info.");
                        }
                        if (counterWallpaper.getSurface() != null) {
                            t.setLayer(counterWallpaper.getSurface(), -1);
                            counterWallpaper.addChild(t, leashMap.get(wallpaper.getLeash()));
                        }
                    }
                    final TransitionInterruptHook hook = sInterruptHook;
                    if (hook != null) {
                        hook.onBeforeAppLaunchStart(info, leashMap, t);
                    }
                }
                t.apply();

                final Runnable animationFinishedCallback = () -> {
                    final SurfaceControl.Transaction finishTransaction =
                            new SurfaceControl.Transaction();
                    final TransitionInterruptHook hook = sInterruptHook;
                    if (hook != null) {
                        hook.onBeforeMergeCancel(info, leashMap, finishTransaction);
                    }
                    for (int i = mountedClosingSnapshots.size() - 1; i >= 0; --i) {
                        final SurfaceControl snap = mountedClosingSnapshots.get(i);
                        if (snap != null && snap.isValid()) {
                            finishTransaction.reparent(snap, null);
                        }
                    }
                    mountedClosingSnapshots.clear();
                    counterLauncher.cleanUp(finishTransaction);
                    counterWallpaper.cleanUp(finishTransaction);
                    // Release surface references now. This is apparently to free GPU memory
                    // before GC would.
                    info.releaseAllSurfaces();
                    // Don't release here since launcher might still be using them. Instead
                    // let launcher release them (eg. via RemoteAnimationTargets)
                    leashMap.clear();
                    try {
                        finishCallback.onTransitionFinished(null /* wct */, finishTransaction);
                        finishTransaction.close();
                    } catch (RemoteException e) {
                        Log.e(TAG, "Failed to call app controlled animation finished callback", e);
                    }
                };
                final Runnable mergeCancelCallback = () -> {
                    final SurfaceControl.Transaction finishTransaction =
                            new SurfaceControl.Transaction();
                    final TransitionInterruptHook hook = sInterruptHook;
                    if (hook != null) {
                        hook.onBeforeMergeCancel(info, leashMap, finishTransaction);
                    }
                    for (int i = mountedClosingSnapshots.size() - 1; i >= 0; --i) {
                        final SurfaceControl snap = mountedClosingSnapshots.get(i);
                        if (snap != null && snap.isValid()) {
                            finishTransaction.reparent(snap, null);
                        }
                    }
                    mountedClosingSnapshots.clear();
                    counterLauncher.cleanUp(finishTransaction);
                    counterWallpaper.cleanUp(finishTransaction);
                    info.releaseAllSurfaces();
                    leashMap.clear();
                    try {
                        finishCallback.onTransitionFinished(null /* wct */, finishTransaction);
                        finishTransaction.close();
                    } catch (RemoteException e) {
                        Log.e(TAG, "Failed to call app controlled animation finished callback", e);
                    }
                };
                final SparseBooleanArray openingTaskIds = new SparseBooleanArray();
                for (int i = info.getChanges().size() - 1; i >= 0; --i) {
                    final TransitionInfo.Change change = info.getChanges().get(i);
                    if (change.getTaskInfo() != null && isOpeningMode(change.getMode())) {
                        openingTaskIds.put(change.getTaskInfo().taskId, true);
                    }
                }
                synchronized (mFinishRunnables) {
                    mFinishRunnables.put(token, animationFinishedCallback);
                    mMergeCancelRunnables.put(token, mergeCancelCallback);
                    if (openingTaskIds.size() > 0) {
                        mOpeningTaskIds.put(token, openingTaskIds);
                    }
                }
                // TODO(bc-unlcok): Pass correct transit type.
                runner.onAnimationStart(TRANSIT_OLD_NONE,
                        apps, wallpapers, nonApps, new IRemoteAnimationFinishedCallback() {
                            @Override
                            public void onAnimationFinished() {
                                synchronized (mFinishRunnables) {
                                    if (mFinishRunnables.remove(token) == null) return;
                                    mMergeCancelRunnables.remove(token);
                                    mOpeningTaskIds.remove(token);
                                }
                                animationFinishedCallback.run();
                            }

                            @Override
                            public IBinder asBinder() {
                                return null;
                            }
                        });
            }

            @Override
            public void mergeAnimation(IBinder token, TransitionInfo info,
                    SurfaceControl.Transaction t, IBinder mergeTarget,
                    IRemoteTransitionFinishedCallback finishCallback) throws RemoteException {
                final boolean shouldMerge;
                final Runnable mergeCancel;
                synchronized (mFinishRunnables) {
                    shouldMerge = mFinishRunnables.containsKey(mergeTarget)
                            && shouldMergeIntraTaskActivityTransition(
                                    info, mOpeningTaskIds.get(mergeTarget));
                    if (shouldMerge) {
                        mergeCancel = null;
                    } else {
                        // TODO: hook up merge to recents onTaskAppeared if applicable. Until then,
                        //       adapt to legacy cancel.
                        mFinishRunnables.remove(mergeTarget);
                        mergeCancel = mMergeCancelRunnables.remove(mergeTarget);
                        mOpeningTaskIds.remove(mergeTarget);
                    }
                }
                if (shouldMerge) {
                    // Absorb pure intra-task activity trampoline transitions (e.g. a
                    // RedirectActivity launching the target activity inside the task being
                    // animated) so the ongoing launch animation is not abruptly cancelled.
                    try {
                        for (int i = 0; i < info.getChanges().size(); ++i) {
                            final TransitionInfo.Change change = info.getChanges().get(i);
                            final SurfaceControl leash = change.getLeash();
                            if (leash == null) continue;
                            if (isOpeningMode(change.getMode())) {
                                t.show(leash);
                                t.setAlpha(leash, 1.f);
                            } else if (isClosingMode(change.getMode())) {
                                t.hide(leash);
                            }
                        }
                        t.apply();
                        finishCallback.onTransitionFinished(null /* wct */, null /* sct */);
                    } finally {
                        t.close();
                        info.releaseAllSurfaces();
                    }
                    return;
                }
                // Since we're not actually animating, release native memory now
                t.close();
                info.releaseAllSurfaces();
                if (mergeCancel == null) return;
                // Capture active mid-open bounds synchronously into finishTransaction BEFORE
                // WM Shell finishes the OPEN transition, eliminating the 100% fullscreen snap!
                mergeCancel.run();
                runner.onAnimationCancelled();
            }

            @Override
            public void onTransitionConsumed(IBinder transition, boolean aborted)
                    throws RemoteException {
                // Notify the remote runner that the transition has been canceled if the transition
                // was merged into another transition or aborted
                synchronized (mFinishRunnables) {
                    mFinishRunnables.remove(transition);
                    mMergeCancelRunnables.remove(transition);
                    mOpeningTaskIds.remove(transition);
                }
                runner.onAnimationCancelled();
            }
        };
    }

    private static boolean shouldMergeIntraTaskActivityTransition(
            TransitionInfo info, SparseBooleanArray openingTaskIds) {
        if (info == null || openingTaskIds == null || openingTaskIds.size() == 0) {
            return false;
        }
        if (info.getFlags() != 0) {
            return false;
        }
        final int type = info.getType();
        if (type != TRANSIT_OPEN && type != TRANSIT_TO_FRONT
                && type != TRANSIT_CLOSE && type != TRANSIT_TO_BACK) {
            return false;
        }
        final int changeCount = info.getChanges().size();
        if (changeCount == 0) {
            return false;
        }
        for (int i = 0; i < changeCount; ++i) {
            final TransitionInfo.Change change = info.getChanges().get(i);
            if (change.getTaskInfo() != null) {
                return false;
            }
            if ((change.getFlags()
                    & (FLAG_IS_DISPLAY | FLAG_IS_WALLPAPER | FLAG_CONFIG_AT_END)) != 0) {
                return false;
            }
            final int mode = change.getMode();
            if (!isOpeningMode(mode) && !isClosingMode(mode)) {
                return false;
            }
            if (change.getStartRotation() != change.getEndRotation()) {
                return false;
            }
            final ActivityTransitionInfo activityInfo = change.getActivityTransitionInfo();
            if (activityInfo == null || !openingTaskIds.get(activityInfo.getTaskId())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reset the alpha of the Launcher leash to give the Launcher time to hide its Views before the
     * exit-desktop animation starts.
     *
     * This method should only be called if the current transition is opening Launcher, otherwise we
     * might not be exiting Desktop Mode.
     */
    private static void resetLauncherAlphaOnDesktopExit(
            TransitionInfo info,
            TransitionInfo.Change launcherChange,
            ArrayMap<SurfaceControl, SurfaceControl> leashMap,
            SurfaceControl.Transaction startTransaction
    ) {
        checkArgument(isOpeningMode(launcherChange.getMode()));
        for (int i = info.getChanges().size() - 1; i >= 0; --i) {
            final TransitionInfo.Change change = info.getChanges().get(i);
            // skip changes that we didn't wrap
            if (!leashMap.containsKey(change.getLeash())) continue;
            // Only make the update if we are closing Desktop tasks.
            if (change.getTaskInfo() != null && (change.getTaskInfo().isFreeform()
                    || change.hasFlags(FLAG_IS_DESKTOP_WALLPAPER_ACTIVITY))
                    && isClosingMode(change.getMode())) {
                startTransaction.setAlpha(leashMap.get(launcherChange.getLeash()), 0f);
                return;
            }
        }
    }
}
