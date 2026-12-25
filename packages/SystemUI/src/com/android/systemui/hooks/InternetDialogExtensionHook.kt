/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import android.telephony.TelephonyManager
import android.view.View
import java.util.concurrent.Executor

/** Optional hook for custom rows/toggles inside InternetDialogDelegateLegacy (e.g. 5G NR toggle). */
interface InternetDialogExtensionHook {
    interface Session {
        fun attach(
            dialogView: View,
            telephonyManager: TelephonyManager?,
            subId: Int,
            uiExecutor: Executor,
            bgExecutor: Executor,
        ) {}

        fun bindMobileState(
            hasMobileData: Boolean,
            isMobileDataEnabled: Boolean,
            isConnected: Boolean,
            subId: Int,
            isAirplaneMode: Boolean,
        ) {}

        fun updateMobileConnectedVisual(isConnected: Boolean) {}
        fun detach() {}
    }

    fun createSession(): Session
}
