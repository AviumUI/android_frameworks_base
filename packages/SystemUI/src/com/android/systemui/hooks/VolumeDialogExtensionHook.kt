/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.content.Context
import android.view.View
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogCallbacksInteractor
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogVisibilityInteractor
import com.android.systemui.volume.dialog.ui.binder.ViewBinder
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import kotlinx.coroutines.CoroutineScope

/** Optional hook for per-app volume button, inline drawer, and panel routing in VolumeDialog. */
interface VolumeDialogExtensionHook {
    interface Session {
        val viewBinders: List<ViewBinder>
        fun onSystemSliderInteracted() {}
    }

    fun createSession(
        dialogScope: CoroutineScope,
        callbacksInteractor: VolumeDialogCallbacksInteractor,
        visibilityInteractor: VolumeDialogVisibilityInteractor,
        dialogViewModel: VolumeDialogViewModel,
    ): Session? = null

    fun initLegacyDialog(dialogView: View, openAppVolume: Runnable) {}
    fun shouldShowLegacyAppVolume(context: Context): Boolean = false
    fun openAppVolumePanel(context: Context, activityStarter: ActivityStarter) {}
}
