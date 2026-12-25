/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

/** Optional hook controlling lockscreen scrim dim behavior. */
interface ScrimPolicyHook {
    fun shouldDisableKeyguardBehindDim(): Boolean = false
}
