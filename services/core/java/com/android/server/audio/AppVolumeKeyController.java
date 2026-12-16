/*
 * Copyright (C) 2025 AviumOS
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

package com.android.server.audio;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.media.AppVolume;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioSystem;
import android.os.Binder;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;

import com.android.internal.annotations.GuardedBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * Coordinates hardware volume key routing to individual application volumes when the
 * inline expanded per-app volume UI mode is enabled.
 */
final class AppVolumeKeyController {
    private static final float APP_VOLUME_KEY_STEP = 0.05f;
    private static final int APP_VOLUME_UI_STYLE_EXPANDED = 1;

    private final Context mContext;
    private final SettingsAdapter mSettings;
    private final PlaybackActivityMonitor mPlaybackMonitor;
    private final Object mLock = new Object();

    // null = default behavior, "" = explicitly media volume, non-empty = specific app package.
    @GuardedBy("mLock")
    private String mSelectedAppPackage = null;
    @GuardedBy("mLock")
    private String mLastKeyAdjustedAppPackage = null;

    private volatile boolean mShowAppVolume = false;
    private volatile int mAppVolumeUiStyle = 0;
    private volatile boolean mKeyControlActiveApp = false;

    AppVolumeKeyController(
            @NonNull Context context,
            @NonNull SettingsAdapter settings,
            @NonNull PlaybackActivityMonitor playbackMonitor) {
        mContext = context;
        mSettings = settings;
        mPlaybackMonitor = playbackMonitor;
    }

    void registerSettingsObserver(@NonNull ContentResolver cr, @NonNull ContentObserver observer) {
        cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SHOW_APP_VOLUME),
                false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_UI_STYLE),
                false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_KEY_CONTROL_ACTIVE_APP),
                false, observer, UserHandle.USER_ALL);
    }

    void refreshSettings(@NonNull ContentResolver cr) {
        mShowAppVolume = mSettings.getSystemIntForUser(cr,
                Settings.System.SHOW_APP_VOLUME, 0, UserHandle.USER_CURRENT) == 1;
        mAppVolumeUiStyle = mSettings.getSystemIntForUser(cr,
                Settings.System.APP_VOLUME_UI_STYLE, 0, UserHandle.USER_CURRENT);
        mKeyControlActiveApp = mSettings.getSystemIntForUser(cr,
                Settings.System.APP_VOLUME_KEY_CONTROL_ACTIVE_APP, 0,
                UserHandle.USER_CURRENT) == 1;
        if (!isEnabled()) {
            resetSession();
        }
    }

    void setVolumeControlApp(@Nullable String packageName) {
        synchronized (mLock) {
            mSelectedAppPackage = packageName;
            if (TextUtils.isEmpty(packageName)) {
                mLastKeyAdjustedAppPackage = null;
            } else {
                mLastKeyAdjustedAppPackage = packageName;
            }
        }
    }

    @Nullable
    String getVolumeControlApp() {
        if (!isEnabled()) {
            return null;
        }
        synchronized (mLock) {
            if ("".equals(mSelectedAppPackage)) {
                return null;
            }
            if (!TextUtils.isEmpty(mSelectedAppPackage)) {
                return mSelectedAppPackage;
            }
            return mLastKeyAdjustedAppPackage;
        }
    }

    void onVolumeControllerHidden() {
        resetSession();
    }

    boolean maybeAdjustAppVolumeForKey(
            int streamTypeAlias,
            int direction,
            int flags,
            int uid,
            int pid,
            @NonNull AudioService.VolumeController volumeController) {
        if ((flags & AudioManager.FLAG_FROM_KEY) == 0
                || direction == AudioManager.ADJUST_SAME
                || streamTypeAlias != AudioSystem.STREAM_MUSIC
                || !isEnabled()) {
            return false;
        }
        if (uid != Process.SYSTEM_UID
                && mContext.checkPermission(Manifest.permission.MODIFY_AUDIO_ROUTING, pid, uid)
                        != PackageManager.PERMISSION_GRANTED) {
            return false;
        }

        final String selectedPkg;
        synchronized (mLock) {
            selectedPkg = mSelectedAppPackage;
        }
        // Empty string indicates the user explicitly selected system media volume for this session.
        if ("".equals(selectedPkg)) {
            return false;
        }

        final ArrayList<AppVolume> volumes = new ArrayList<>();
        if (AudioSystem.listAppVolumes(volumes) != AudioManager.SUCCESS || volumes.isEmpty()) {
            return false;
        }

        final String targetPkg;
        if (selectedPkg != null) {
            targetPkg = selectedPkg;
        } else if (mKeyControlActiveApp) {
            targetPkg = resolveActiveAppPackage(volumes);
        } else {
            return false;
        }
        if (TextUtils.isEmpty(targetPkg)) {
            return false;
        }

        AppVolume targetVolume = null;
        for (AppVolume volume : volumes) {
            if (volume != null && targetPkg.equals(volume.getPackageName())) {
                if (targetVolume == null || (!targetVolume.isActive() && volume.isActive())) {
                    targetVolume = volume;
                }
            }
        }
        if (targetVolume == null) {
            synchronized (mLock) {
                if (targetPkg.equals(mSelectedAppPackage)) {
                    mSelectedAppPackage = null;
                }
                if (targetPkg.equals(mLastKeyAdjustedAppPackage)) {
                    mLastKeyAdjustedAppPackage = null;
                }
            }
            return false;
        }

        final float currentVol = Math.max(0.0f, Math.min(1.0f, targetVolume.getVolume()));
        final boolean isMuted = targetVolume.isMuted();
        switch (direction) {
            case AudioManager.ADJUST_RAISE: {
                if (isMuted) {
                    AudioSystem.setAppMute(targetPkg, false);
                }
                float nextVol = Math.min(1.0f,
                        Math.round((currentVol + APP_VOLUME_KEY_STEP) * 20f) / 20f);
                if (nextVol <= currentVol && currentVol < 1.0f) {
                    nextVol = Math.min(1.0f, currentVol + APP_VOLUME_KEY_STEP);
                }
                AudioSystem.setAppVolume(targetPkg, nextVol);
                break;
            }
            case AudioManager.ADJUST_LOWER: {
                float nextVol = Math.max(0.0f,
                        Math.round((currentVol - APP_VOLUME_KEY_STEP) * 20f) / 20f);
                if (nextVol >= currentVol && currentVol > 0.0f) {
                    nextVol = Math.max(0.0f, currentVol - APP_VOLUME_KEY_STEP);
                }
                AudioSystem.setAppVolume(targetPkg, nextVol);
                break;
            }
            case AudioManager.ADJUST_MUTE:
                AudioSystem.setAppMute(targetPkg, true);
                break;
            case AudioManager.ADJUST_UNMUTE:
                AudioSystem.setAppMute(targetPkg, false);
                break;
            case AudioManager.ADJUST_TOGGLE_MUTE:
                AudioSystem.setAppMute(targetPkg, !isMuted);
                break;
            default:
                return false;
        }

        synchronized (mLock) {
            mLastKeyAdjustedAppPackage = targetPkg;
        }
        final int uiFlags = flags & (AudioManager.FLAG_SHOW_UI | AudioManager.FLAG_FROM_KEY);
        volumeController.postVolumeChanged(AudioSystem.STREAM_MUSIC, uiFlags);
        return true;
    }

    private boolean isEnabled() {
        return mShowAppVolume && mAppVolumeUiStyle == APP_VOLUME_UI_STYLE_EXPANDED;
    }

    private void resetSession() {
        synchronized (mLock) {
            mSelectedAppPackage = null;
            mLastKeyAdjustedAppPackage = null;
        }
    }

    @Nullable
    private String resolveActiveAppPackage(@NonNull ArrayList<AppVolume> volumes) {
        final HashSet<String> activePackages = new HashSet<>();
        String firstActivePackage = null;
        for (AppVolume volume : volumes) {
            if (volume != null && volume.isActive()
                    && !TextUtils.isEmpty(volume.getPackageName())) {
                if (firstActivePackage == null) {
                    firstActivePackage = volume.getPackageName();
                }
                activePackages.add(volume.getPackageName());
            }
        }
        if (activePackages.isEmpty()) {
            return null;
        }
        if (activePackages.size() == 1) {
            return firstActivePackage;
        }
        final List<AudioPlaybackConfiguration> configs =
                mPlaybackMonitor.getActivePlaybackConfigurations(true);
        if (configs != null && !configs.isEmpty()) {
            final PackageManager pm = mContext.getPackageManager();
            for (int pass = 0; pass < 2; pass++) {
                for (int i = configs.size() - 1; i >= 0; i--) {
                    final AudioPlaybackConfiguration cfg = configs.get(i);
                    if (cfg == null
                            || cfg.getPlayerState()
                                    != AudioPlaybackConfiguration.PLAYER_STATE_STARTED) {
                        continue;
                    }
                    if (pass == 0) {
                        final int usage = cfg.getAudioAttributes().getUsage();
                        if (usage != AudioAttributes.USAGE_MEDIA
                                && usage != AudioAttributes.USAGE_GAME) {
                            continue;
                        }
                    }
                    final String[] pkgs;
                    final long ident = Binder.clearCallingIdentity();
                    try {
                        pkgs = pm.getPackagesForUid(cfg.getClientUid());
                    } finally {
                        Binder.restoreCallingIdentity(ident);
                    }
                    if (pkgs != null) {
                        for (String pkg : pkgs) {
                            if (activePackages.contains(pkg)) {
                                return pkg;
                            }
                        }
                    }
                }
            }
        }
        return firstActivePackage;
    }
}
