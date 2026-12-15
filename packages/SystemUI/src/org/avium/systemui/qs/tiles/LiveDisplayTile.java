/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.systemui.qs.tiles;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.widget.Button;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.State;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;

import org.avium.loshalshim.hardware.LiveDisplayConfig;
import org.avium.loshalshim.hardware.LiveDisplayManager;

import java.util.ArrayList;
import java.util.List;

import javax.inject.Inject;

public class LiveDisplayTile extends QSTileImpl<State> {
    public static final String TILE_SPEC = "livedisplay";

    private final LiveDisplayManager mLiveDisplay;

    @Inject
    public LiveDisplayTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mLiveDisplay = LiveDisplayManager.getInstance(mContext);
    }

    @Override
    public boolean isAvailable() {
        try {
        LiveDisplayConfig config = mLiveDisplay.getConfig();
        return config != null && config.isAvailable()
                && config.hasFeature(LiveDisplayManager.MODE_AUTO);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public State newTileState() {
        return new State();
    }

    private List<Integer> getSupportedModes() {
        List<Integer> modes = new ArrayList<>();
        LiveDisplayConfig config = mLiveDisplay.getConfig();
        modes.add(LiveDisplayManager.MODE_OFF);
        if (config != null) {
            if (config.hasFeature(LiveDisplayManager.MODE_AUTO)) {
                modes.add(LiveDisplayManager.MODE_AUTO);
            }
            if (config.hasFeature(LiveDisplayManager.MODE_DAY)) {
                modes.add(LiveDisplayManager.MODE_DAY);
            }
            if (config.hasFeature(LiveDisplayManager.MODE_NIGHT)) {
                modes.add(LiveDisplayManager.MODE_NIGHT);
            }
            if (config.hasFeature(LiveDisplayManager.MODE_OUTDOOR)) {
                modes.add(LiveDisplayManager.MODE_OUTDOOR);
            }
        }
        return modes;
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        try {
        List<Integer> modes = getSupportedModes();
        if (modes.isEmpty()) return;
        int current = mLiveDisplay.getMode();
        int idx = modes.indexOf(current);
        int next = modes.get((idx + 1) % modes.size());
        mLiveDisplay.setMode(next);
        refreshState();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent()
                .setClassName("com.android.settings", "com.android.settings.SubSettings")
                .putExtra(":settings:show_fragment",
                        "org.avium.settings.loshalshim.LosLiveDisplayFragment");
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_los_livedisplay_label);
    }

    private CharSequence getModeSummary(int mode) {
        switch (mode) {
            case LiveDisplayManager.MODE_AUTO:
                return mContext.getString(R.string.qs_los_livedisplay_auto);
            case LiveDisplayManager.MODE_DAY:
                return mContext.getString(R.string.qs_los_livedisplay_day);
            case LiveDisplayManager.MODE_NIGHT:
                return mContext.getString(R.string.qs_los_livedisplay_night);
            case LiveDisplayManager.MODE_OUTDOOR:
                return mContext.getString(R.string.qs_los_livedisplay_outdoor);
            default:
                return mContext.getString(R.string.qs_los_livedisplay_off);
        }
    }

    @Override
    protected void handleUpdateState(State state, Object arg) {
        try {
        int mode = isAvailable() ? mLiveDisplay.getMode() : LiveDisplayManager.MODE_OFF;
        state.label = getTileLabel();
        state.secondaryLabel = getModeSummary(mode);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_livedisplay);
        state.state = (mode == LiveDisplayManager.MODE_OFF)
                ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE;
        state.expandedAccessibilityClassName = Button.class.getName();
        } catch (Throwable ignored) {
            state.state = Tile.STATE_UNAVAILABLE;
        }
    }

    @Override
    public void handleSetListening(boolean listening) {
        if (listening) {
            refreshState();
        }
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
