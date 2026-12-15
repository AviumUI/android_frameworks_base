/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.systemui.qs.tiles;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.widget.Switch;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;

import org.avium.loshalshim.powershare.PowerShareManager;

import javax.inject.Inject;

public class PowerShareTile extends QSTileImpl<BooleanState> {
    public static final String TILE_SPEC = "powershare";

    private final PowerShareManager mPowerShare;

    @Inject
    public PowerShareTile(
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
        mPowerShare = PowerShareManager.getInstance(mContext);
    }

    @Override
    public boolean isAvailable() {
        try {
        return mPowerShare.isSupported();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        try {
        mPowerShare.setEnabled(!mPowerShare.isEnabled());
        refreshState();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent()
                .setClassName("com.android.settings", "com.android.settings.SubSettings")
                .putExtra(":settings:show_fragment",
                        "org.avium.settings.loshalshim.LosPowerShareFragment");
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_los_powershare_label);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        try {
        boolean enabled = isAvailable() && mPowerShare.isEnabled();
        state.value = enabled;
        state.label = getTileLabel();
        state.icon = ResourceIcon.get(R.drawable.ic_qs_powershare);
        state.state = enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        state.expandedAccessibilityClassName = Switch.class.getName();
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
