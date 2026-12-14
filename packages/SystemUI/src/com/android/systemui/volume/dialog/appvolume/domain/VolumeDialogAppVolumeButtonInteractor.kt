/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume.dialog.appvolume.domain

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.res.R
import com.android.systemui.volume.Events
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialog
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogCallbacksInteractor
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogVisibilityInteractor
import com.android.systemui.volume.dialog.domain.model.VolumeDialogEventModel
import com.android.systemui.volume.domain.interactor.VolumePanelNavigationInteractor
import com.android.systemui.volume.ui.navigation.VolumeNavigator
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** Model representing a single application's audio volume state in the inline drawer. */
data class VolumeDialogAppVolumeModel(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val volume: Float,
    val isMuted: Boolean,
    val isActive: Boolean,
)

/** Exposes per-app volume button and inline drawer state for the Volume Dialog. */
@VolumeDialogScope
class VolumeDialogAppVolumeButtonInteractor
@Inject
constructor(
    @Application private val context: Context,
    @VolumeDialog private val coroutineScope: CoroutineScope,
    private val volumeNavigator: VolumeNavigator,
    private val volumePanelNavigationInteractor: VolumePanelNavigationInteractor,
    private val visibilityInteractor: VolumeDialogVisibilityInteractor,
    private val callbacksInteractor: VolumeDialogCallbacksInteractor,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val packageManager = context.packageManager

    private data class AppMetadata(val label: String, val icon: Drawable?)

    private val metadataCache = HashMap<String, AppMetadata>()
    private val lastUserEditMs = HashMap<String, Long>()

    private val _appVolumes = MutableStateFlow<List<VolumeDialogAppVolumeModel>>(emptyList())
    val appVolumes: StateFlow<List<VolumeDialogAppVolumeModel>> = _appVolumes.asStateFlow()

    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    private val _isExpanded = MutableStateFlow(false)
    val isExpanded: StateFlow<Boolean> = _isExpanded.asStateFlow()

    private val _selectedAppPackage = MutableStateFlow<String?>(null)
    val selectedAppPackage: StateFlow<String?> = _selectedAppPackage.asStateFlow()

    private val _showPercentage = MutableStateFlow(false)
    val showPercentage: StateFlow<Boolean> = _showPercentage.asStateFlow()

    init {
        val initialItems = loadAppVolumes(respectUserEditGrace = false)
        val enabled = isShowAppVolumeEnabled()
        val inlineStyle = isInlineExpandStyle()
        val initialKeyApp = if (enabled && inlineStyle) audioManager.getVolumeControlApp() else null

        _appVolumes.value = initialItems
        _isVisible.value = enabled && initialItems.isNotEmpty()
        _showPercentage.value = isShowPercentageEnabled()

        if (enabled && inlineStyle && initialItems.isNotEmpty()) {
            if (!initialKeyApp.isNullOrEmpty() &&
                initialItems.any { it.packageName == initialKeyApp }
            ) {
                _isExpanded.value = true
                _selectedAppPackage.value = initialKeyApp
            } else {
                _isExpanded.value = isDefaultExpanded()
                _selectedAppPackage.value =
                    if (isKeyControlActiveApp()) {
                        initialItems.firstOrNull { it.isActive }?.packageName
                    } else {
                        null
                    }
            }
        }

        // Observe system settings and audio playback state for the lifetime of this dialog.
        coroutineScope.launch {
            val handler = Handler(Looper.getMainLooper())
            val observer =
                object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) {
                        refreshState(respectUserEditGrace = true)
                    }
                }
            val playbackCallback =
                object : AudioManager.AudioPlaybackCallback() {
                    override fun onPlaybackConfigChanged(
                        configs: MutableList<AudioPlaybackConfiguration>?
                    ) {
                        refreshState(respectUserEditGrace = true)
                    }
                }
            val cr = context.contentResolver
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SHOW_APP_VOLUME),
                false,
                observer,
                UserHandle.USER_CURRENT,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_UI_STYLE),
                false,
                observer,
                UserHandle.USER_CURRENT,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_DEFAULT_EXPANDED),
                false,
                observer,
                UserHandle.USER_CURRENT,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_KEY_CONTROL_ACTIVE_APP),
                false,
                observer,
                UserHandle.USER_CURRENT,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(APP_VOLUME_SHOW_PERCENTAGE),
                false,
                observer,
                UserHandle.USER_CURRENT,
            )
            audioManager.registerAudioPlaybackCallback(playbackCallback, handler)
            try {
                awaitCancellation()
            } finally {
                cr.unregisterContentObserver(observer)
                audioManager.unregisterAudioPlaybackCallback(playbackCallback)
            }
        }

        // Sync slider values and selected app highlight whenever a hardware volume key fires.
        callbacksInteractor.event
            .filterIsInstance<VolumeDialogEventModel.ShowRequested>()
            .onEach { event ->
                if (event.reason == Events.SHOW_REASON_VOLUME_CHANGED) {
                    onVolumeKeyEvent()
                }
            }
            .launchIn(coroutineScope)
    }

    fun onButtonClicked() {
        if (!isInlineExpandStyle()) {
            volumeNavigator.openVolumePanel(
                volumePanelNavigationInteractor.getAppVolumePanelRoute()
            )
            visibilityInteractor.dismissDialog(Events.DISMISS_REASON_SETTINGS_CLICKED)
            return
        }

        val nextExpanded = !_isExpanded.value
        if (nextExpanded) {
            refreshState(respectUserEditGrace = false)
            if (_appVolumes.value.isNotEmpty()) {
                _isExpanded.value = true
                if (_selectedAppPackage.value == null && isKeyControlActiveApp()) {
                    _selectedAppPackage.value =
                        _appVolumes.value.firstOrNull { it.isActive }?.packageName
                }
            }
        } else {
            _isExpanded.value = false
            _selectedAppPackage.value = null
            audioManager.setVolumeControlApp(null)
        }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onAppSelected(packageName: String) {
        if (!isInlineExpandStyle()) return
        if (_selectedAppPackage.value != packageName) {
            _selectedAppPackage.value = packageName
            audioManager.setVolumeControlApp(packageName)
        }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onAppVolumeChanged(packageName: String, volume: Float) {
        if (!isInlineExpandStyle()) return
        val clamped = volume.coerceIn(0f, 1f)
        lastUserEditMs[packageName] = SystemClock.uptimeMillis()

        if (_selectedAppPackage.value != packageName) {
            _selectedAppPackage.value = packageName
            audioManager.setVolumeControlApp(packageName)
        }

        val current = _appVolumes.value.firstOrNull { it.packageName == packageName }
        val shouldUnmute = current?.isMuted == true && clamped > 0.001f
        if (shouldUnmute) {
            audioManager.setAppMute(packageName, false)
        }
        audioManager.setAppVolume(packageName, clamped)

        _appVolumes.value =
            _appVolumes.value.map { item ->
                if (item.packageName == packageName) {
                    item.copy(
                        volume = clamped,
                        isMuted = if (shouldUnmute) false else item.isMuted,
                    )
                } else {
                    item
                }
            }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onAppMuteToggled(packageName: String) {
        if (!isInlineExpandStyle()) return
        lastUserEditMs[packageName] = SystemClock.uptimeMillis()

        if (_selectedAppPackage.value != packageName) {
            _selectedAppPackage.value = packageName
            audioManager.setVolumeControlApp(packageName)
        }

        val current = _appVolumes.value.firstOrNull { it.packageName == packageName } ?: return
        val nextMuted = !current.isMuted
        audioManager.setAppMute(packageName, nextMuted)

        _appVolumes.value =
            _appVolumes.value.map { item ->
                if (item.packageName == packageName) {
                    item.copy(isMuted = nextMuted)
                } else {
                    item
                }
            }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onSystemSliderInteracted() {
        if (!isInlineExpandStyle()) return
        if (_selectedAppPackage.value != null) {
            _selectedAppPackage.value = null
        }
        // Empty string tells AudioService to route hardware volume keys back to Media
        // for the remainder of this Volume Dialog session.
        audioManager.setVolumeControlApp("")
    }

    private fun onVolumeKeyEvent() {
        val enabled = isShowAppVolumeEnabled()
        val inlineStyle = isInlineExpandStyle()
        if (!enabled || !inlineStyle) {
            refreshState(respectUserEditGrace = true)
            return
        }

        val controlledApp = audioManager.getVolumeControlApp()
        if (!controlledApp.isNullOrEmpty()) {
            lastUserEditMs.remove(controlledApp)
        }
        val items = loadAppVolumes(respectUserEditGrace = false)
        _appVolumes.value = items
        _isVisible.value = items.isNotEmpty()

        if (items.isEmpty()) {
            _isExpanded.value = false
            _selectedAppPackage.value = null
            return
        }

        if (!controlledApp.isNullOrEmpty() && items.any { it.packageName == controlledApp }) {
            _selectedAppPackage.value = controlledApp
            _isExpanded.value = true
        } else if (controlledApp == null) {
            _selectedAppPackage.value = null
        }
    }

    private fun refreshState(respectUserEditGrace: Boolean) {
        _showPercentage.value = isShowPercentageEnabled()
        val enabled = isShowAppVolumeEnabled()
        val inlineStyle = isInlineExpandStyle()
        if (!enabled) {
            _appVolumes.value = emptyList()
            _isVisible.value = false
            _isExpanded.value = false
            _selectedAppPackage.value = null
            return
        }

        val items = loadAppVolumes(respectUserEditGrace)
        _appVolumes.value = items
        _isVisible.value = items.isNotEmpty()

        if (!inlineStyle || items.isEmpty()) {
            _isExpanded.value = false
            _selectedAppPackage.value = null
            return
        }

        val selected = _selectedAppPackage.value
        if (selected != null && items.none { it.packageName == selected }) {
            _selectedAppPackage.value = null
        }
    }

    private fun loadAppVolumes(respectUserEditGrace: Boolean): List<VolumeDialogAppVolumeModel> {
        val now = SystemClock.uptimeMillis()
        val existingByPkg = _appVolumes.value.associateBy { it.packageName }

        class Acc(
            var volume: Float,
            var isMuted: Boolean,
            var isActive: Boolean,
            var hasActiveVolume: Boolean,
        )

        val merged = LinkedHashMap<String, Acc>()
        for (appVol in audioManager.listAppVolumes()) {
            val pkg = appVol.packageName
            if (pkg.isNullOrEmpty()) continue
            val existing = merged[pkg]
            val clampedVol = appVol.volume.coerceIn(0f, 1f)
            if (existing == null) {
                merged[pkg] =
                    Acc(
                        volume = clampedVol,
                        isMuted = appVol.isMuted,
                        isActive = appVol.isActive,
                        hasActiveVolume = appVol.isActive,
                    )
            } else {
                existing.isActive = existing.isActive || appVol.isActive
                existing.isMuted = existing.isMuted && appVol.isMuted
                if (appVol.isActive && !existing.hasActiveVolume) {
                    existing.volume = clampedVol
                    existing.hasActiveVolume = true
                }
            }
        }

        val result = ArrayList<VolumeDialogAppVolumeModel>(merged.size)
        for ((pkg, acc) in merged) {
            if (!acc.isActive && !acc.isMuted && acc.volume >= 0.99f) {
                continue
            }
            val meta = resolveMetadata(pkg)
            val prev = existingByPkg[pkg]
            val editTs = lastUserEditMs[pkg]
            val keepOptimistic =
                respectUserEditGrace && prev != null && editTs != null &&
                    (now - editTs) < USER_EDIT_GRACE_MS
            result.add(
                VolumeDialogAppVolumeModel(
                    packageName = pkg,
                    label = meta.label,
                    icon = meta.icon,
                    volume = if (keepOptimistic) prev!!.volume else acc.volume,
                    isMuted = if (keepOptimistic) prev!!.isMuted else acc.isMuted,
                    isActive = acc.isActive,
                )
            )
        }

        result.sortWith(
            compareByDescending<VolumeDialogAppVolumeModel> { it.isActive }
                .thenBy { it.label.lowercase(Locale.getDefault()) }
                .thenBy { it.packageName }
        )
        return result
    }

    private fun resolveMetadata(packageName: String): AppMetadata {
        return metadataCache.getOrPut(packageName) {
            try {
                val appInfo = packageManager.getApplicationInfo(packageName, 0)
                val label = packageManager.getApplicationLabel(appInfo).toString()
                val icon = packageManager.getApplicationIcon(appInfo)
                AppMetadata(label = label, icon = icon)
            } catch (_: PackageManager.NameNotFoundException) {
                AppMetadata(
                    label = packageName,
                    icon = context.getDrawable(R.drawable.ic_app_volume),
                )
            }
        }
    }

    private fun isShowAppVolumeEnabled(): Boolean =
        Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.SHOW_APP_VOLUME,
            0,
            UserHandle.USER_CURRENT,
        ) == 1

    private fun isInlineExpandStyle(): Boolean =
        Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.APP_VOLUME_UI_STYLE,
            0,
            UserHandle.USER_CURRENT,
        ) == APP_VOLUME_UI_STYLE_EXPANDED

    private fun isDefaultExpanded(): Boolean =
        Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.APP_VOLUME_DEFAULT_EXPANDED,
            0,
            UserHandle.USER_CURRENT,
        ) == 1

    private fun isKeyControlActiveApp(): Boolean =
        Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.APP_VOLUME_KEY_CONTROL_ACTIVE_APP,
            0,
            UserHandle.USER_CURRENT,
        ) == 1

    private fun isShowPercentageEnabled(): Boolean =
        Settings.System.getIntForUser(
            context.contentResolver,
            APP_VOLUME_SHOW_PERCENTAGE,
            0,
            UserHandle.USER_CURRENT,
        ) == 1

    companion object {
        private const val APP_VOLUME_UI_STYLE_EXPANDED = 1
        private const val APP_VOLUME_SHOW_PERCENTAGE = "app_volume_show_percentage"
        private const val USER_EDIT_GRACE_MS = 400L
    }
}
