/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Intent

/** Optional hook allowing notification activity launches to open as bubbles or pop-up windows. */
interface NotificationLaunchHook {
    fun maybeHandleAsBubble(
        packageName: String,
        intent: PendingIntent,
        fillInIntent: Intent?,
        keyguardShowing: Boolean,
        collapseShade: Runnable,
    ): Boolean = false

    fun customizeActivityOptions(
        packageName: String,
        options: ActivityOptions,
        keyguardShowing: Boolean,
    ): Boolean = false
}
