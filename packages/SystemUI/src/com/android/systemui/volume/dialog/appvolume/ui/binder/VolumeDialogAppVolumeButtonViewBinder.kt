/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume.dialog.appvolume.ui.binder

import android.graphics.drawable.TransitionDrawable
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import com.android.app.tracing.coroutines.launchInTraced
import com.android.app.tracing.coroutines.launchTraced
import com.android.systemui.res.R
import com.android.systemui.volume.Events
import com.android.systemui.volume.dialog.appvolume.ui.viewmodel.VolumeDialogAppVolumeButtonViewModel
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.ui.binder.ViewBinder
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.withIndex

/** Binds the app volume button view. */
@VolumeDialogScope
class VolumeDialogAppVolumeButtonViewBinder
@Inject
constructor(
    private val viewModel: VolumeDialogAppVolumeButtonViewModel,
    private val dialogViewModel: VolumeDialogViewModel,
) : ViewBinder {
    override fun CoroutineScope.bind(view: View) {
        val appVolumeButton = view.requireViewById<android.widget.ImageButton>(R.id.app_volume_icon)

        launchTraced("VDAVBVB#addTouchableBounds") {
            dialogViewModel.addTouchableBounds(appVolumeButton)
        }

        viewModel.isVisible
            .onEach { isVisible ->
                appVolumeButton.visibility =
                    if (isVisible) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
            }
            .launchInTraced("VDAVBVB#isVisible", this)

        val scaleXSpring =
            SpringAnimation(appVolumeButton, DynamicAnimation.SCALE_X, 1f).apply {
                spring.stiffness = 800f
                spring.dampingRatio = 0.55f
            }
        val scaleYSpring =
            SpringAnimation(appVolumeButton, DynamicAnimation.SCALE_Y, 1f).apply {
                spring.stiffness = 800f
                spring.dampingRatio = 0.55f
            }

        launchTraced("VDAVBVB#cancelSprings") {
            try {
                awaitCancellation()
            } finally {
                scaleXSpring.cancel()
                scaleYSpring.cancel()
            }
        }

        viewModel.isExpanded
            .withIndex()
            .onEach { (index, isExpanded) ->
                appVolumeButton.setColorFilter(
                    appVolumeButton.context.getColor(
                        if (isExpanded) {
                            com.android.internal.R.color.materialColorOnPrimary
                        } else {
                            com.android.internal.R.color.materialColorOnSurface
                        }
                    )
                )
                val transition = appVolumeButton.background as? TransitionDrawable
                if (transition != null) {
                    transition.isCrossFadeEnabled = true
                    if (index == 0) {
                        if (isExpanded) {
                            transition.startTransition(0)
                        } else {
                            transition.resetTransition()
                        }
                    } else if (isExpanded) {
                        transition.startTransition(TRANSITION_DURATION_MS)
                    } else {
                        transition.reverseTransition(TRANSITION_DURATION_MS)
                    }
                }
                if (index > 0) {
                    appVolumeButton.scaleX = 0.88f
                    appVolumeButton.scaleY = 0.88f
                    scaleXSpring.start()
                    scaleYSpring.start()
                }
            }
            .launchInTraced("VDAVBVB#isExpanded", this)

        appVolumeButton.setOnClickListener {
            viewModel.onButtonClicked()
            Events.writeEvent(Events.EVENT_SETTINGS_CLICK)
        }
    }

    companion object {
        private const val TRANSITION_DURATION_MS = 200
    }
}
