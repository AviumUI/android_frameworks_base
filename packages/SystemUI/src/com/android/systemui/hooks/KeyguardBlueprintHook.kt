/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import com.android.systemui.keyguard.shared.model.KeyguardSection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Optional hook for custom lockscreen blueprints, dynamic section swaps, and notification state. */
interface KeyguardBlueprintHook {
    val invalidationVersion: StateFlow<Long>
        get() = EMPTY_VERSION

    fun transformSections(
        blueprintId: String,
        defaultSections: List<KeyguardSection>,
    ): List<KeyguardSection> = defaultSections

    fun sectionsToRebuildOnInvalidation(
        sections: List<KeyguardSection>,
    ): List<KeyguardSection> = emptyList()

    fun onNotificationStateChanged(hasVisibleNotifications: Boolean) {}

    companion object {
        private val EMPTY_VERSION: StateFlow<Long> = MutableStateFlow(0L)
    }
}
