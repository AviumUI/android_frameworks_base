/*
 * Copyright (C) 2024 The Nameless-AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.wm.shell.popupview;

import static android.view.WindowManager.TRANSIT_CHANGE;

import android.content.Context;
import android.graphics.Rect;
import android.util.Slog;
import android.view.SurfaceControl;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.AnimationUtils;
import android.view.animation.ClipRectAnimation;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.view.animation.ScaleAnimation;
import android.view.animation.TranslateAnimation;
import android.window.TransitionInfo;

import com.android.wm.shell.popupview.PopUpViewTransitionAnimationAdapter;
import com.android.wm.shell.shared.TransitionUtil;

import java.util.ArrayList;
import java.util.List;

class PopUpViewTransitionAnimationSpec {

    private static final String TAG = "PopUpViewTransitionAnimationSpec";

    static final long ANIMATION_DURATION_MODE_CHANGING = 340L;
    static final long ANIMATION_DURATION_TO_BACK = 150L;

    static final long CHANGE_ANIMATION_DURATION = 360L;
    static final long CHANGE_ANIMATION_FADE_DURATION = 100L;
    static final long CHANGE_ANIMATION_FADE_OFFSET = 20L;

    static final long LAUNCH_FROM_RECENTS_ANIMATION_DURATION = 140L;
    static final float LAUNCH_FROM_RECENTS_START_SCALE_RATIO = 0.96f;

    private final LinearInterpolator mLinearInterpolator = new LinearInterpolator();

    static final Interpolator INTERPOLATOR_TO_BACK = new PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f);
    static final Interpolator INTERPOLATOR_MODE_CHANGING = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    static final Interpolator INTERPOLATOR_MODE_CHANGING_FAST = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    static final Interpolator INTERPOLATOR_SCALE_SMOOTH = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    static final Interpolator INTERPOLATOR_LAUNCH_FROM_RECENTS = new PathInterpolator(0.18f, 0.0f, 0.12f, 1.0f);

    private final Interpolator mFastOutExtraSlowInInterpolator;

    private float mTransitionAnimationScaleSetting = 1.0f;

    PopUpViewTransitionAnimationSpec(Context context) {
        mFastOutExtraSlowInInterpolator = AnimationUtils.loadInterpolator(context,
                android.R.interpolator.fast_out_extra_slow_in);
    }

    void setAnimScaleSetting(float scale) {
        mTransitionAnimationScaleSetting = scale;
    }

    Animation createFadeOutAnimation(TransitionInfo.Change change) {
        final long duration = (long) (ANIMATION_DURATION_TO_BACK * mTransitionAnimationScaleSetting);
        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(INTERPOLATOR_TO_BACK);
        final AlphaAnimation alphaAnimation = new AlphaAnimation(1.0f, 0.0f);
        alphaAnimation.setInterpolator(INTERPOLATOR_TO_BACK);
        alphaAnimation.setDuration(duration);
        animationSet.addAnimation(alphaAnimation);

        final float startScale = change.mPopUpView.mStartScale;
        final float endScale = startScale * 0.94f;
        final ScaleAnimation scaleAnimation = new ScaleAnimation(startScale, endScale, startScale, endScale);
        scaleAnimation.setInterpolator(INTERPOLATOR_TO_BACK);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        final Rect crop = change.mPopUpView.mWindowCrop;
        final float contentW = crop != null && !crop.isEmpty()
                ? crop.width() : change.mPopUpView.mAppBounds.width();
        final float contentH = crop != null && !crop.isEmpty()
                ? crop.height() : change.mPopUpView.mAppBounds.height();
        final float deltaScale = startScale - endScale;
        final float endX = change.mPopUpView.mStartPos.x + contentW * deltaScale * 0.5f;
        final float endY = change.mPopUpView.mStartPos.y + contentH * deltaScale * 0.5f;
        final TranslateAnimation translateAnimation = new TranslateAnimation(
                change.mPopUpView.mStartPos.x, endX,
                change.mPopUpView.mStartPos.y, endY);
        translateAnimation.setInterpolator(INTERPOLATOR_TO_BACK);
        translateAnimation.setDuration(duration);
        animationSet.addAnimation(translateAnimation);

        animationSet.setDuration(duration);
        animationSet.initialize(0, 0, change.mPopUpView.mAppBounds.width(), change.mPopUpView.mAppBounds.height());
        return animationSet;
    }

    List<PopUpViewTransitionAnimationAdapter> createChangeAnimationAdapters(TransitionInfo info, SurfaceControl.Transaction t) {
        final ArrayList adapters = new ArrayList();
        final Rect rect = new Rect();
        for (TransitionInfo.Change change : info.getChanges()) {
            if (change.getMode() == TRANSIT_CHANGE &&
                    !change.getStartAbsBounds().equals(change.getEndAbsBounds())) {
                rect.union(change.getStartAbsBounds());
                rect.union(change.getEndAbsBounds());
                final Animation[] animations = createChangeBoundsChangeAnimations(change, rect);
                final SurfaceControl leash = getOrCreateScreenshot(change, change, t);
                final TransitionInfo.Root root = TransitionUtil.getRootFor(change, info);
                if (leash != null) {
                    adapters.add(new PopUpViewTransitionAnimationAdapter.SnapshotAdapter(animations[0], change, leash));
                } else {
                    Slog.e(TAG, "Failed to take screenshot for change=" + change);
                }
                adapters.add(new PopUpViewTransitionAnimationAdapter.BoundsChangeAdapter(animations[1], change, root));
            }
        }
        return adapters;
    }

    Animation createLaunchFromRecentsAnimation(TransitionInfo.Change change) {
        final long duration = (long) (LAUNCH_FROM_RECENTS_ANIMATION_DURATION * mTransitionAnimationScaleSetting);
        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(INTERPOLATOR_LAUNCH_FROM_RECENTS);

        final float endScale = change.mPopUpView.mEndScale;
        final float startScale = endScale * LAUNCH_FROM_RECENTS_START_SCALE_RATIO;
        final ScaleAnimation scaleAnimation = new ScaleAnimation(startScale, endScale, startScale, endScale);
        scaleAnimation.setInterpolator(INTERPOLATOR_LAUNCH_FROM_RECENTS);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        final Rect crop = change.mPopUpView.mWindowCrop;
        final float contentW = crop != null && !crop.isEmpty()
                ? crop.width() : change.mPopUpView.mAppBounds.width();
        final float contentH = crop != null && !crop.isEmpty()
                ? crop.height() : change.mPopUpView.mAppBounds.height();
        final float deltaScale = endScale - startScale;
        final float startX = change.mPopUpView.mEndPos.x + contentW * deltaScale * 0.5f;
        final float startY = change.mPopUpView.mEndPos.y + contentH * deltaScale * 0.5f;
        final TranslateAnimation translateAnimation = new TranslateAnimation(
                startX, change.mPopUpView.mEndPos.x,
                startY, change.mPopUpView.mEndPos.y);
        translateAnimation.setInterpolator(INTERPOLATOR_LAUNCH_FROM_RECENTS);
        translateAnimation.setDuration(duration);
        animationSet.addAnimation(translateAnimation);

        animationSet.setDuration(duration);
        animationSet.initialize(0, 0, change.mPopUpView.mAppBounds.width(), change.mPopUpView.mAppBounds.height());
        return animationSet;
    }

    Animation createAnimation(TransitionInfo.Change change) {
        final long duration = (long) (ANIMATION_DURATION_MODE_CHANGING * mTransitionAnimationScaleSetting);
        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(INTERPOLATOR_MODE_CHANGING);

        final float startScale = change.mPopUpView.mStartScale;
        final float endScale = change.mPopUpView.mEndScale;

        final ScaleAnimation scaleAnimation = new ScaleAnimation(startScale, endScale, startScale, endScale);
        scaleAnimation.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        final TranslateAnimation translateAnimation = new TranslateAnimation(change.mPopUpView.mStartPos.x,
                change.mPopUpView.mEndPos.x, change.mPopUpView.mStartPos.y, change.mPopUpView.mEndPos.y);
        translateAnimation.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        translateAnimation.setDuration(duration);
        animationSet.addAnimation(translateAnimation);

        animationSet.setDuration(duration);
        animationSet.initialize(0, 0, change.mPopUpView.mAppBounds.width(), change.mPopUpView.mAppBounds.height());
        return animationSet;
    }

    private Animation[] createChangeBoundsChangeAnimations(TransitionInfo.Change change, Rect rect) {
        final long duration = (long) (CHANGE_ANIMATION_DURATION * mTransitionAnimationScaleSetting);
        final long fadeDuration = (long) (CHANGE_ANIMATION_FADE_DURATION * mTransitionAnimationScaleSetting);
        final long fadeOffset = (long) (CHANGE_ANIMATION_FADE_OFFSET * mTransitionAnimationScaleSetting);
        final Rect endAbsBounds = change.getEndAbsBounds();
        final float width = (float) change.mPopUpView.mStartDragBounds.width() / endAbsBounds.width();
        final float height = (float) change.mPopUpView.mStartDragBounds.height() / endAbsBounds.height();
        final float scaleWidth = 1.0f / width;
        final float scaleHeight = 1.0f / height;

        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        final AlphaAnimation alphaAnimation = new AlphaAnimation(1.0f, 0.0f);
        alphaAnimation.setInterpolator(mLinearInterpolator);
        alphaAnimation.setDuration(fadeDuration);
        alphaAnimation.setStartOffset(fadeOffset);
        animationSet.addAnimation(alphaAnimation);

        final ScaleAnimation scaleAnimation = new ScaleAnimation(scaleWidth, scaleWidth, scaleHeight, scaleHeight);
        scaleAnimation.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        animationSet.setDuration(duration);
        animationSet.initialize(change.mPopUpView.mStartDragBounds.width(),
                change.mPopUpView.mStartDragBounds.height(), endAbsBounds.width(), endAbsBounds.height());

        final AnimationSet animationSet2 = new AnimationSet(false);
        animationSet2.setInterpolator(INTERPOLATOR_MODE_CHANGING);

        final ScaleAnimation scaleAnimation2 = new ScaleAnimation(width, 1.0f, height, 1.0f);
        scaleAnimation2.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        scaleAnimation2.setDuration(duration);
        animationSet2.addAnimation(scaleAnimation2);

        final TranslateAnimation translateAnimation = new TranslateAnimation(
                change.mPopUpView.mStartDragBounds.left - endAbsBounds.left, 0.0f,
                change.mPopUpView.mStartDragBounds.top - endAbsBounds.top, 0.0f);
        translateAnimation.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        translateAnimation.setDuration(duration);
        animationSet2.addAnimation(translateAnimation);

        final Rect startRect = new Rect(change.mPopUpView.mStartDragBounds);
        final Rect endRect = new Rect(endAbsBounds);
        startRect.offsetTo(0, 0);
        endRect.offsetTo(0, 0);
        final ClipRectAnimation clipRectAnimation = new ClipRectAnimation(startRect, endRect);
        clipRectAnimation.setInterpolator(INTERPOLATOR_MODE_CHANGING);
        clipRectAnimation.setDuration(duration);
        animationSet2.addAnimation(clipRectAnimation);

        animationSet2.setDuration(duration);
        animationSet2.initialize(change.mPopUpView.mStartDragBounds.width(),
                change.mPopUpView.mStartDragBounds.height(), rect.width(), rect.height());

        return new Animation[]{animationSet, animationSet2};
    }

    private SurfaceControl getOrCreateScreenshot(TransitionInfo.Change change,
            TransitionInfo.Change change2, SurfaceControl.Transaction t) {
        final SurfaceControl snapshot = change.getSnapshot();
        if (snapshot != null) {
            t.reparent(snapshot, change2.getLeash());
        }
        return snapshot;
    }
}
