/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.statusbar.notification.stack.ui.view

import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet.PARENT_ID
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.flags.DisableSceneContainer
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.stack.ui.viewmodel.SharedNotificationContainerViewModel.HorizontalPosition
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
@DisableSceneContainer
class SharedNotificationContainerTest : SysuiTestCase() {

    @Test
    fun updateConstraintsWhileNsslDetached_reappliesLatestConstraintsWhenReadded() {
        val container = SharedNotificationContainer(context, null)
        val nssl =
            View(context).apply {
                id = R.id.notification_stack_scroller
                alpha = 0.75f
            }
        container.addNotificationStackScrollLayout(nssl)

        // Start in landscape split-shade: NSSL starts at the 50% guideline.
        container.updateConstraints(
            horizontalPosition = HorizontalPosition.MiddleToEdge(),
            marginStart = 0,
            marginTop = 10,
            marginEnd = 16,
            marginBottom = 20,
            nsslAlpha = 1f,
        )
        val staleSplitShadeParams = nssl.layoutParams as ConstraintLayout.LayoutParams
        assertThat(staleSplitShadeParams.startToStart).isEqualTo(R.id.nssl_guideline)

        // Temporarily detach NSSL (e.g., hosted in the custom lockscreen drawer).
        container.removeView(nssl)

        // Rotate back to portrait while NSSL is detached.
        container.updateConstraints(
            horizontalPosition = HorizontalPosition.EdgeToEdge,
            marginStart = 12,
            marginTop = 24,
            marginEnd = 12,
            marginBottom = 32,
            nsslAlpha = 1f,
        )

        // Re-add NSSL with the stale split-shade LayoutParams and a live alpha value.
        nssl.alpha = 0.4f
        container.addView(nssl, staleSplitShadeParams)

        val updatedParams = nssl.layoutParams as ConstraintLayout.LayoutParams
        assertThat(updatedParams.startToStart).isEqualTo(PARENT_ID)
        assertThat(updatedParams.endToEnd).isEqualTo(PARENT_ID)
        assertThat(updatedParams.marginStart).isEqualTo(12)
        assertThat(updatedParams.topMargin).isEqualTo(24)
        assertThat(updatedParams.marginEnd).isEqualTo(12)
        assertThat(updatedParams.bottomMargin).isEqualTo(32)
        assertThat(nssl.alpha).isEqualTo(0.4f)
    }
}
