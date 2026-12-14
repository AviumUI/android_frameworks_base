/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume.dialog.appvolume.ui.viewmodel

import com.android.systemui.volume.dialog.appvolume.domain.VolumeDialogAppVolumeButtonInteractor
import com.android.systemui.volume.dialog.appvolume.domain.VolumeDialogAppVolumeModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** ViewModel for managing the app volume button and inline drawer in the volume dialog. */
class VolumeDialogAppVolumeButtonViewModel
@Inject
constructor(private val interactor: VolumeDialogAppVolumeButtonInteractor) {
    val isVisible: StateFlow<Boolean> = interactor.isVisible
    val isExpanded: StateFlow<Boolean> = interactor.isExpanded
    val appVolumes: StateFlow<List<VolumeDialogAppVolumeModel>> = interactor.appVolumes
    val selectedAppPackage: StateFlow<String?> = interactor.selectedAppPackage
    val showPercentage: StateFlow<Boolean> = interactor.showPercentage

    fun onButtonClicked() {
        interactor.onButtonClicked()
    }

    fun onAppSelected(packageName: String) {
        interactor.onAppSelected(packageName)
    }

    fun onAppVolumeChanged(packageName: String, volume: Float) {
        interactor.onAppVolumeChanged(packageName, volume)
    }

    fun onAppMuteToggled(packageName: String) {
        interactor.onAppMuteToggled(packageName)
    }
}
