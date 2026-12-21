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

package org.avium.systemui.island.data

import android.app.Notification
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

@SysUISingleton
class AviumIslandSettingsRepository
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainHandler: Handler,
) {
    private val _isEnabled = MutableStateFlow(readInt(KEY_ENABLED, 1) == 1)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _isDisplayEligible = MutableStateFlow(true)
    val isDisplayEligible: StateFlow<Boolean> = _isDisplayEligible.asStateFlow()

    val isEffectivelyEnabled: Flow<Boolean> =
        combine(_isEnabled, _isDisplayEligible) { enabled, eligible -> enabled && eligible }
            .distinctUntilChanged()

    fun updateDisplayEligibility(eligible: Boolean) {
        _isDisplayEligible.value = eligible
    }

    private val _isMusicEnabled = MutableStateFlow(readInt(KEY_MUSIC_ENABLED, 1) == 1)
    val isMusicEnabled: StateFlow<Boolean> = _isMusicEnabled.asStateFlow()

    private val _isLyricEnabled = MutableStateFlow(readInt(KEY_LYRIC_ENABLED, 1) == 1)
    val isLyricEnabled: StateFlow<Boolean> = _isLyricEnabled.asStateFlow()

    private val _disabledLyricPackages = MutableStateFlow(readStringSet(KEY_LYRIC_DISABLED_PACKAGES))
    val disabledLyricPackages: StateFlow<Set<String>> = _disabledLyricPackages.asStateFlow()

    fun isLyricEnabledForPackage(packageName: String?): Boolean {
        if (!_isLyricEnabled.value) return false
        if (packageName.isNullOrBlank()) return true
        return packageName !in _disabledLyricPackages.value
    }

    private val _isAutoExpandEnabled = MutableStateFlow(readInt(KEY_AUTO_EXPAND, 0) == 1)
    val isAutoExpandEnabled: StateFlow<Boolean> = _isAutoExpandEnabled.asStateFlow()

    private val _hideInHostApp = MutableStateFlow(readInt(KEY_HIDE_IN_HOST_APP, 1) == 1)
    val hideInHostApp: StateFlow<Boolean> = _hideInHostApp.asStateFlow()

    @Volatile private var runtimeSuppressedBySystem: Boolean = false
    @Volatile private var runtimeTopForegroundPackage: String? = null

    fun updateRuntimeVisibility(
        isSuppressedBySystem: Boolean,
        topForegroundPackage: String?,
    ) {
        runtimeSuppressedBySystem = isSuppressedBySystem
        runtimeTopForegroundPackage = topForegroundPackage
    }

    fun shouldSuppressHeadsUp(sbn: StatusBarNotification): Boolean {
        if (!_isEnabled.value || !_isDisplayEligible.value) return false
        if (runtimeSuppressedBySystem) return false
        val n = sbn.notification ?: return false
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
        val isIslandNotif =
            (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 ||
                n.isStyle(Notification.CallStyle::class.java)
        if (!isIslandNotif) return false
        val isScreenRecord =
            sbn.packageName == "com.android.systemui" &&
                (n.flags and Notification.FLAG_ONGOING_EVENT) != 0 &&
                n.channelId == "screen_record"
        if (_hideInHostApp.value && !isScreenRecord && sbn.packageName == runtimeTopForegroundPackage) {
            return false
        }
        return true
    }

    private val observer =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                refresh()
            }
        }

    init {
        val cr = context.contentResolver
        for (key in ALL_KEYS) {
            cr.registerContentObserver(
                Settings.Secure.getUriFor(key),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(key),
                false,
                observer,
                UserHandle.USER_ALL,
            )
        }
    }

    fun refresh() {
        _isEnabled.value = readInt(KEY_ENABLED, 1) == 1
        _isMusicEnabled.value = readInt(KEY_MUSIC_ENABLED, 1) == 1
        _isLyricEnabled.value = readInt(KEY_LYRIC_ENABLED, 1) == 1
        _disabledLyricPackages.value = readStringSet(KEY_LYRIC_DISABLED_PACKAGES)
        _isAutoExpandEnabled.value = readInt(KEY_AUTO_EXPAND, 0) == 1
        _hideInHostApp.value = readInt(KEY_HIDE_IN_HOST_APP, 1) == 1
    }

    private fun readInt(key: String, defaultValue: Int): Int {
        val cr = context.contentResolver
        val secVal = Settings.Secure.getIntForUser(cr, key, Int.MIN_VALUE, UserHandle.USER_CURRENT)
        if (secVal != Int.MIN_VALUE) return secVal
        return Settings.System.getIntForUser(cr, key, defaultValue, UserHandle.USER_CURRENT)
    }

    private fun readStringSet(key: String): Set<String> {
        val cr = context.contentResolver
        val raw = Settings.Secure.getStringForUser(cr, key, UserHandle.USER_CURRENT)
            ?: Settings.System.getStringForUser(cr, key, UserHandle.USER_CURRENT)
            ?: return emptySet()
        if (raw.isBlank()) return emptySet()
        val result = LinkedHashSet<String>()
        for (part in raw.split(',')) {
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) result.add(trimmed)
        }
        return result
    }

    companion object {
        const val KEY_ENABLED = "avium_dynamic_island_enabled"
        const val KEY_MUSIC_ENABLED = "avium_dynamic_island_music_enabled"
        const val KEY_LYRIC_ENABLED = "avium_dynamic_island_lyric_enabled"
        const val KEY_LYRIC_DISABLED_PACKAGES = "avium_dynamic_island_lyric_disabled_packages"
        const val KEY_AUTO_EXPAND = "avium_dynamic_island_auto_expand"
        const val KEY_HIDE_IN_HOST_APP = "avium_dynamic_island_hide_in_host_app"

        private val ALL_KEYS =
            listOf(
                KEY_ENABLED,
                KEY_MUSIC_ENABLED,
                KEY_LYRIC_ENABLED,
                KEY_LYRIC_DISABLED_PACKAGES,
                KEY_AUTO_EXPAND,
                KEY_HIDE_IN_HOST_APP,
            )
    }
}
