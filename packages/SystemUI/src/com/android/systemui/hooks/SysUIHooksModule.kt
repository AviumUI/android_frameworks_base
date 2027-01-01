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

package com.android.systemui.hooks

import com.android.systemui.statusbar.chips.ui.viewmodel.OngoingActivityChipViewModel
import dagger.BindsOptionalOf
import dagger.Module
import dagger.multibindings.Multibinds

/** Declares optional SPI hook bindings and empty multibindings for stock SystemUI builds. */
@Module
abstract class SysUIHooksModule {
    @BindsOptionalOf
    abstract fun optionalAodPolicyHook(): AodPolicyHook

    @BindsOptionalOf
    abstract fun optionalKeyguardBlueprintHook(): KeyguardBlueprintHook

    @BindsOptionalOf
    abstract fun optionalLockscreenContentHook(): LockscreenContentHook

    @BindsOptionalOf
    abstract fun optionalNotificationLaunchHook(): NotificationLaunchHook

    @BindsOptionalOf
    abstract fun optionalIslandPolicyHook(): IslandPolicyHook

    @Multibinds
    @ExtraOngoingChips
    abstract fun extraOngoingChips(): Set<OngoingActivityChipViewModel>
}
