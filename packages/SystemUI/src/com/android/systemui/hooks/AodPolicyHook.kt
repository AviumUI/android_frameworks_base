/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import com.android.systemui.doze.DozeMachine

/** Optional policy hook for custom AOD scheduling, shake-to-show, and extra doze parts. */
interface AodPolicyHook {
    fun isAodAllowed(baseAlwaysOn: Boolean): Boolean = baseAlwaysOn
    fun shouldShowAodForBaseConfig(baseAlwaysOn: Boolean): Boolean = baseAlwaysOn
    fun createDozePart(): DozeMachine.Part? = null
}
