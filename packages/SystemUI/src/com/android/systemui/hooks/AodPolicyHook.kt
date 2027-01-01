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

import com.android.systemui.doze.DozeMachine

/** Optional Dagger SPI for overriding Always-On Display (AOD) policy and doze parts. */
interface AodPolicyHook {
    /** Callback invoked when dynamic AOD policy state changes. */
    fun interface Callback {
        fun onAodPolicyChanged()
    }

    fun isAodAllowed(baseAlwaysOn: Boolean): Boolean = baseAlwaysOn

    fun shouldShowAodForBaseConfig(baseAlwaysOn: Boolean): Boolean = baseAlwaysOn

    fun addCallback(callback: Callback) {}

    fun removeCallback(callback: Callback) {}

    fun createDozePart(): DozeMachine.Part
}
