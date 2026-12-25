/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.view.View

/** Optional hook for status bar and navigation bar burn-in protection shifting. */
interface BurnInProtectionHook {
    fun setPhoneStatusBarView(view: View?) {}
    fun setNavigationBarView(view: View?) {}
}
