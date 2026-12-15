/*
 * Copyright (C) 2026 The AviumUI Project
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

package org.avium.systemui.island.domain

import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.statusbar.chips.ui.model.MultipleOngoingActivityChipsModel
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel
import com.android.systemui.statusbar.chips.ui.viewmodel.OngoingActivityChipsRefiner
import javax.inject.Inject
import org.avium.systemui.island.data.AviumIslandSettingsRepository

/**
 * Suppresses AOSP's left-side status bar ongoing activity chips whenever AviumUI's centered
 * Dynamic Island is enabled, avoiding duplicate pills without modifying StatusBarRoot.kt.
 */
@SysUISingleton
class AviumIslandChipsRefiner
@Inject
constructor(
    private val settingsRepository: AviumIslandSettingsRepository,
) : OngoingActivityChipsRefiner {

    override fun transform(
        input: MultipleOngoingActivityChipsModel
    ): MultipleOngoingActivityChipsModel {
        if (!settingsRepository.isEnabled.value) {
            return input
        }
        if (input.active.isEmpty() && input.overflow.isEmpty()) {
            return input
        }
        val movedToInactive =
            buildList {
                addAll(input.inactive)
                for (chip in input.active) {
                    add(OngoingActivityChipModel.Inactive(transitionManager = chip.transitionManager))
                }
                for (chip in input.overflow) {
                    add(OngoingActivityChipModel.Inactive(transitionManager = chip.transitionManager))
                }
            }
        return MultipleOngoingActivityChipsModel(
            active = emptyList(),
            overflow = emptyList(),
            inactive = movedToInactive,
        )
    }
}
