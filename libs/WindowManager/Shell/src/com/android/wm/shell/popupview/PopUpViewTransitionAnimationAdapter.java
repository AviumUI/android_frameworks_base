/*
 * Copyright (C) 2024 The Nameless-AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.wm.shell.popupview;

import static android.view.WindowManager.TRANSIT_CHANGE;
import static android.window.TransitionInfo.FLAG_LAUNCH_POP_UP_VIEW_FROM_RECENTS;

import static org.rising.DebugConstants.DEBUG_POP_UP;

import android.app.ActivityManager.RunningTaskInfo;
import android.app.WindowConfiguration;
import android.graphics.Point;
import android.graphics.Rect;
import android.util.Slog;
import android.view.SurfaceControl;
import android.view.animation.Animation;
import android.view.animation.Transformation;
import android.window.TransitionInfo.Change;
import android.window.TransitionInfo.Root;

class PopUpViewTransitionAnimationAdapter {

    private static final String TAG = "PopUpViewTransitionAnimationAdapter";

    final Point mContentRelOffset = new Point();
    final Rect mRect = new Rect();
    final Transformation mTransformation = new Transformation();
    final float[] mMatrix = new float[9];
    final float[] mVecs = new float[4];

    final Animation mAnimation;
    final Change mChange;
    final SurfaceControl mLeash;

    private boolean mHasSnapshot;

    PopUpViewTransitionAnimationAdapter(Animation animation, Change change) {
        this(animation, change, change.getLeash());
    }

    PopUpViewTransitionAnimationAdapter(Animation animation, Change change,
            SurfaceControl leash) {
        this(animation, change, leash, false);
    }

    PopUpViewTransitionAnimationAdapter(Animation animation, Change change,
            SurfaceControl leash, boolean hasSnapshot) {
        mAnimation = animation;
        mChange = change;
        mLeash = leash;
        mHasSnapshot = hasSnapshot;
    }

    void prepareForFirstFrame(SurfaceControl.Transaction t) {
        if (DEBUG_POP_UP) {
            Slog.d(TAG, "prepareForFirstFrame");
        }
        if (!mHasSnapshot && mChange.getSnapshot() != null) {
            t.reparent(mChange.getSnapshot(), null);
        }
        t.show(mLeash);
        mAnimation.getTransformation(0L, mTransformation);
        onAnimationUpdateInner(t, 0L);
    }

    void onAnimationUpdate(SurfaceControl.Transaction t, long currentPlayTime) {
        final long min = Math.min(currentPlayTime, mAnimation.getDuration());
        mAnimation.getTransformation(min, mTransformation);
        onAnimationUpdateInner(t, min);
    }

    void onAnimationUpdateInner(SurfaceControl.Transaction t, long currentPlayTime) {
        t.setMatrix(mLeash, mTransformation.getMatrix(), mMatrix);
        t.setAlpha(mLeash, mTransformation.getAlpha());
        if (DEBUG_POP_UP) {
            Slog.d(TAG, "onAnimationUpdateInner, currentPlayTime=" + currentPlayTime +
                    ", mChange.mPopUpView=" + mChange.mPopUpView +
                    ", mMatrix=" + mTransformation.getMatrix() +
                    ", getAlpha()=" + mTransformation.getAlpha());
        }
        final long duration = mAnimation.getDuration();
        final float interpolation;
        if (duration > 0) {
            final long startTime = mAnimation.getStartTime() >= 0L ? mAnimation.getStartTime() : 0L;
            final float rawProgress = Math.max(0.0f, Math.min(1.0f,
                    (float) (currentPlayTime - startTime - mAnimation.getStartOffset()) / duration));
            interpolation = mAnimation.getInterpolator() != null
                    ? mAnimation.getInterpolator().getInterpolation(rawProgress)
                    : rawProgress;
        } else {
            interpolation = 1.0f;
        }
        final float cornerRadius = mChange.hasFlags(FLAG_LAUNCH_POP_UP_VIEW_FROM_RECENTS)
                ? mChange.mPopUpView.mEndCornerRadius
                : mChange.mPopUpView.mStartCornerRadius
                        + (mChange.mPopUpView.mEndCornerRadius
                                - mChange.mPopUpView.mStartCornerRadius) * interpolation;
        t.setCornerRadius(mLeash, Math.max(0.0f, cornerRadius));
        if (mChange.mPopUpView.mWindowCrop != null && !mChange.mPopUpView.mWindowCrop.isEmpty()) {
            t.setWindowCrop(mLeash, mChange.mPopUpView.mWindowCrop);
        }
    }

    void onAnimationEnd(SurfaceControl.Transaction t) {
        final RunningTaskInfo task = mChange.getTaskInfo();
        if (mChange.getMode() == TRANSIT_CHANGE && task != null
                && !WindowConfiguration.isPopUpWindowMode(task.getWindowingMode())) {
            // The WM finish transaction has the final transform and crop after rotation.
            return;
        }
        onAnimationUpdate(t, mAnimation.getDuration());
    }

    long getDurationHint() {
        return mAnimation.computeDurationHint();
    }

    static class SnapshotAdapter extends PopUpViewTransitionAnimationAdapter {

        SnapshotAdapter(Animation animation, Change change, SurfaceControl leash) {
            super(animation, change, leash, true);
        }

        @Override
        void onAnimationUpdateInner(SurfaceControl.Transaction t, long currentPlayTime) {
            mTransformation.getMatrix().postTranslate(0.0f, 0.0f);
            t.setMatrix(mLeash, mTransformation.getMatrix(), mMatrix);
            t.setAlpha(mLeash, mTransformation.getAlpha());
        }

        @Override
        void onAnimationEnd(SurfaceControl.Transaction t) {
            super.onAnimationEnd(t);
            if (mLeash.isValid()) {
                t.remove(mLeash);
            }
        }
    }

    static class BoundsChangeAdapter extends PopUpViewTransitionAnimationAdapter {

        BoundsChangeAdapter(Animation animation, Change change, Root root) {
            super(animation, change, change.getLeash());
            change.getStartAbsBounds();
            final Rect endAbsBounds = change.getEndAbsBounds();
            if (change.getParent() != null) {
                mContentRelOffset.set(change.getEndRelOffset());
                return;
            }
            final Point offset = root.getOffset();
            mContentRelOffset.set(endAbsBounds.left - offset.x, endAbsBounds.top - offset.y);
        }

        @Override
        void onAnimationUpdateInner(SurfaceControl.Transaction t, long currentPlayTime) {
            mTransformation.getMatrix().postTranslate(mContentRelOffset.x, mContentRelOffset.y);
            t.setMatrix(mLeash, mTransformation.getMatrix(), mMatrix);
            t.setAlpha(mLeash, mTransformation.getAlpha());
            mVecs[0] = 1.0f;
            mVecs[1] = 0.0f;
            mVecs[2] = 0.0f;
            mVecs[3] = 1.0f;
            mTransformation.getMatrix().mapVectors(mVecs);
            mVecs[0] = Math.abs(mVecs[0]) > 1e-4f ? (1.0f / mVecs[0]) : 1.0f;
            mVecs[3] = Math.abs(mVecs[3]) > 1e-4f ? (1.0f / mVecs[3]) : 1.0f;

            final Rect clipRect = mTransformation.getClipRect();
            mRect.left = (int) (clipRect.left * mVecs[0] + 0.5f);
            mRect.right = (int) (clipRect.right * mVecs[0] + 0.5f);
            mRect.top = (int) (clipRect.top * mVecs[3] + 0.5f);
            mRect.bottom = (int) (clipRect.bottom * mVecs[3] + 0.5f);
            t.setCrop(mLeash, mRect);

            if (mChange.mPopUpView != null) {
                final long duration = mAnimation.getDuration();
                final float rawProgress = duration > 0
                        ? Math.max(0.0f, Math.min(1.0f, (float) currentPlayTime / duration))
                        : 1.0f;
                final float interp = mAnimation.getInterpolator() != null
                        ? mAnimation.getInterpolator().getInterpolation(rawProgress)
                        : rawProgress;
                final float cornerRadius = mChange.mPopUpView.mStartCornerRadius
                        + (mChange.mPopUpView.mEndCornerRadius
                                - mChange.mPopUpView.mStartCornerRadius) * interp;
                t.setCornerRadius(mLeash, Math.max(0.0f, cornerRadius));
            }
        }
    }
}
