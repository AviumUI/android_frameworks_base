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
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.volume.Events
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialog
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogCallbacksInteractor
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogVisibilityInteractor
import com.android.systemui.volume.dialog.domain.model.VolumeDialogEventModel
import com.android.systemui.volume.domain.interactor.VolumePanelNavigationInteractor
import com.android.systemui.volume.ui.navigation.VolumeNavigator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    @Background private val bgHandler: Handler,
    private val userTracker: UserTracker,
    private val volumeNavigator: VolumeNavigator,
    private val volumePanelNavigationInteractor: VolumePanelNavigationInteractor,
    private val visibilityInteractor: VolumeDialogVisibilityInteractor,
    private val callbacksInteractor: VolumeDialogCallbacksInteractor,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val packageManager = context.packageManager

    private data class AppMetadata(val label: String, val icon: Drawable?)

    private data class SettingsSnapshot(
        val showAppVolume: Boolean = false,
        val inlineExpandStyle: Boolean = false,
        val defaultExpanded: Boolean = false,
        val keyControlActiveApp: Boolean = false,
        val showPercentage: Boolean = false,
    )

    private data class PendingVolumeUpdate(
        val volume: Float,
        val unmute: Boolean,
    )

    private val metadataCache = ConcurrentHashMap<String, AppMetadata>()
    private val lastUserEditMs = ConcurrentHashMap<String, Long>()
    private val pendingVolumeUpdates = ConcurrentHashMap<String, PendingVolumeUpdate>()
    private val volumeUpdateTrigger = Channel<Unit>(Channel.CONFLATED)

    private val stateMutex = Mutex()
    @Volatile private var cachedSettings = SettingsSnapshot()
    @Volatile private var settingsInitialized = false
    @Volatile private var routedToSystemMedia = false
    @Volatile private var expandRequestGen = 0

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
        // Drain conflated per-app slider volume updates off the main thread.
        coroutineScope.launch(backgroundDispatcher) {
            for (ignored in volumeUpdateTrigger) {
                val keys = pendingVolumeUpdates.keys.toList()
                for (pkg in keys) {
                    val update = pendingVolumeUpdates.remove(pkg) ?: continue
                    if (update.unmute) {
                        audioManager.setAppMute(pkg, false)
                    }
                    audioManager.setAppVolume(pkg, update.volume)
                }
            }
        }

        // Load initial state and observe settings + playback changes on the background dispatcher.
        coroutineScope.launch(backgroundDispatcher) {
            stateMutex.withLock {
                val settings = getOrLoadSettings(forceReload = true)
                _showPercentage.value = settings.showPercentage

                val initialItems =
                    if (settings.showAppVolume) {
                        loadAppVolumes(respectUserEditGrace = false)
                    } else {
                        emptyList()
                    }
                val initialKeyApp =
                    if (settings.showAppVolume && settings.inlineExpandStyle) {
                        audioManager.getVolumeControlApp()
                    } else {
                        null
                    }

                _appVolumes.value = initialItems
                _isVisible.value = settings.showAppVolume && initialItems.isNotEmpty()

                if (settings.showAppVolume && settings.inlineExpandStyle && initialItems.isNotEmpty()) {
                    if (!initialKeyApp.isNullOrEmpty() &&
                        initialItems.any { it.packageName == initialKeyApp }
                    ) {
                        _isExpanded.value = true
                        _selectedAppPackage.value = initialKeyApp
                        routedToSystemMedia = false
                    } else {
                        _isExpanded.value = settings.defaultExpanded
                        _selectedAppPackage.value =
                            if (settings.keyControlActiveApp) {
                                initialItems.firstOrNull { it.isActive }?.packageName
                            } else {
                                null
                            }
                    }
                }
            }

            val observer =
                object : ContentObserver(bgHandler) {
                    override fun onChange(selfChange: Boolean) {
                        coroutineScope.launch(backgroundDispatcher) {
                            refreshStateOnBg(
                                respectUserEditGrace = true,
                                reloadSettings = true,
                            )
                        }
                    }
                }
            val playbackCallback =
                object : AudioManager.AudioPlaybackCallback() {
                    override fun onPlaybackConfigChanged(
                        configs: MutableList<AudioPlaybackConfiguration>?
                    ) {
                        coroutineScope.launch(backgroundDispatcher) {
                            refreshStateOnBg(
                                respectUserEditGrace = true,
                                reloadSettings = false,
                            )
                        }
                    }
                }
            val cr = context.contentResolver
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SHOW_APP_VOLUME),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_UI_STYLE),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_DEFAULT_EXPANDED),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_KEY_CONTROL_ACTIVE_APP),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(Settings.System.APP_VOLUME_SHOW_PERCENTAGE),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            audioManager.registerAudioPlaybackCallback(playbackCallback, bgHandler)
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
        val settings = cachedSettings
        if (!settings.inlineExpandStyle) {
            volumeNavigator.openVolumePanel(
                volumePanelNavigationInteractor.getAppVolumePanelRoute()
            )
            visibilityInteractor.dismissDialog(Events.DISMISS_REASON_SETTINGS_CLICKED)
            return
        }

        val nextExpanded = !_isExpanded.value
        val reqGen = ++expandRequestGen
        if (nextExpanded) {
            val currentItems = _appVolumes.value
            if (currentItems.isNotEmpty()) {
                _isExpanded.value = true
                if (_selectedAppPackage.value == null && settings.keyControlActiveApp) {
                    _selectedAppPackage.value =
                        currentItems.firstOrNull { it.isActive }?.packageName
                }
            }
            coroutineScope.launch(backgroundDispatcher) {
                refreshStateOnBg(
                    respectUserEditGrace = false,
                    reloadSettings = false,
                    expandRequestGenToMatch = reqGen,
                )
            }
        } else {
            _isExpanded.value = false
            _selectedAppPackage.value = null
            routedToSystemMedia = false
            setVolumeControlAppAsync(null)
        }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onAppSelected(packageName: String) {
        if (!cachedSettings.inlineExpandStyle) return
        if (_selectedAppPackage.value != packageName) {
            _selectedAppPackage.value = packageName
            routedToSystemMedia = false
            setVolumeControlAppAsync(packageName)
        }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onAppVolumeChanged(packageName: String, volume: Float) {
        if (!cachedSettings.inlineExpandStyle) return
        val clamped = volume.coerceIn(0f, 1f)
        lastUserEditMs[packageName] = SystemClock.uptimeMillis()

        if (_selectedAppPackage.value != packageName) {
            _selectedAppPackage.value = packageName
            routedToSystemMedia = false
            setVolumeControlAppAsync(packageName)
        }

        val current = _appVolumes.value.firstOrNull { it.packageName == packageName }
        val shouldUnmute = current?.isMuted == true && clamped > 0.001f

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

        pendingVolumeUpdates.compute(packageName) { _, prev ->
            PendingVolumeUpdate(
                volume = clamped,
                unmute = (prev?.unmute == true) || shouldUnmute,
            )
        }
        volumeUpdateTrigger.trySend(Unit)
        visibilityInteractor.resetDismissTimeout()
    }

    fun onAppMuteToggled(packageName: String) {
        if (!cachedSettings.inlineExpandStyle) return
        lastUserEditMs[packageName] = SystemClock.uptimeMillis()

        val selectionChanged = _selectedAppPackage.value != packageName
        if (selectionChanged) {
            _selectedAppPackage.value = packageName
            routedToSystemMedia = false
        }

        val current = _appVolumes.value.firstOrNull { it.packageName == packageName } ?: return
        val nextMuted = !current.isMuted

        _appVolumes.value =
            _appVolumes.value.map { item ->
                if (item.packageName == packageName) {
                    item.copy(isMuted = nextMuted)
                } else {
                    item
                }
            }

        coroutineScope.launch(backgroundDispatcher) {
            if (selectionChanged) {
                audioManager.setVolumeControlApp(packageName)
            }
            audioManager.setAppMute(packageName, nextMuted)
        }
        visibilityInteractor.resetDismissTimeout()
    }

    fun onSystemSliderInteracted() {
        val settings = cachedSettings
        if (!settings.inlineExpandStyle) return
        val hadSelectedApp = _selectedAppPackage.value != null
        if (!hadSelectedApp && (routedToSystemMedia || !settings.keyControlActiveApp)) {
            return
        }
        _selectedAppPackage.value = null
        routedToSystemMedia = true
        // Empty string tells AudioService to route hardware volume keys back to Media
        // for the remainder of this Volume Dialog session.
        setVolumeControlAppAsync("")
    }

    private fun setVolumeControlAppAsync(packageName: String?) {
        coroutineScope.launch(backgroundDispatcher) {
            audioManager.setVolumeControlApp(packageName)
        }
    }

    private fun getOrLoadSettings(forceReload: Boolean): SettingsSnapshot {
        if (forceReload || !settingsInitialized) {
            val fresh = readSettingsSnapshot()
            cachedSettings = fresh
            settingsInitialized = true
            return fresh
        }
        return cachedSettings
    }

    private fun onVolumeKeyEvent() {
        coroutineScope.launch(backgroundDispatcher) {
            stateMutex.withLock {
                val settings = getOrLoadSettings(forceReload = false)
                if (!settings.showAppVolume || !settings.inlineExpandStyle) {
                    refreshStateLocked(respectUserEditGrace = true, reloadSettings = false)
                    return@withLock
                }

                val controlledApp = audioManager.getVolumeControlApp()
                if (!controlledApp.isNullOrEmpty()) {
                    lastUserEditMs.remove(controlledApp)
                    routedToSystemMedia = false
                }
                val items = loadAppVolumes(respectUserEditGrace = false)
                _appVolumes.value = items
                _isVisible.value = items.isNotEmpty()

                if (items.isEmpty()) {
                    _isExpanded.value = false
                    _selectedAppPackage.value = null
                    return@withLock
                }

                if (!controlledApp.isNullOrEmpty() && items.any { it.packageName == controlledApp }) {
                    _selectedAppPackage.value = controlledApp
                    _isExpanded.value = true
                } else if (controlledApp == null) {
                    _selectedAppPackage.value = null
                }
            }
        }
    }

    private suspend fun refreshStateOnBg(
        respectUserEditGrace: Boolean,
        reloadSettings: Boolean,
        expandRequestGenToMatch: Int? = null,
    ) {
        stateMutex.withLock {
            refreshStateLocked(
                respectUserEditGrace = respectUserEditGrace,
                reloadSettings = reloadSettings,
                expandRequestGenToMatch = expandRequestGenToMatch,
            )
        }
    }

    private fun refreshStateLocked(
        respectUserEditGrace: Boolean,
        reloadSettings: Boolean,
        expandRequestGenToMatch: Int? = null,
    ) {
        val settings = getOrLoadSettings(forceReload = reloadSettings)
        _showPercentage.value = settings.showPercentage
        if (!settings.showAppVolume) {
            _appVolumes.value = emptyList()
            _isVisible.value = false
            _isExpanded.value = false
            _selectedAppPackage.value = null
            return
        }

        val items = loadAppVolumes(respectUserEditGrace)
        _appVolumes.value = items
        _isVisible.value = items.isNotEmpty()

        if (!settings.inlineExpandStyle || items.isEmpty()) {
            _isExpanded.value = false
            _selectedAppPackage.value = null
            return
        }

        if (expandRequestGenToMatch != null && expandRequestGenToMatch == expandRequestGen) {
            _isExpanded.value = true
            if (_selectedAppPackage.value == null && settings.keyControlActiveApp) {
                _selectedAppPackage.value = items.firstOrNull { it.isActive }?.packageName
            }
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
        val currentUserId = userTracker.userId
        val cacheKey = "$currentUserId:$packageName"
        metadataCache[cacheKey]?.let { return it }

        val candidateUsers = LinkedHashSet<Int>()
        candidateUsers.add(currentUserId)
        for (profile in userTracker.userProfiles) {
            candidateUsers.add(profile.id)
        }
        candidateUsers.add(UserHandle.USER_SYSTEM)

        for (userId in candidateUsers) {
            try {
                val appInfo = packageManager.getApplicationInfoAsUser(packageName, 0, userId)
                val label = packageManager.getApplicationLabel(appInfo).toString()
                val icon = packageManager.getApplicationIcon(appInfo)
                val meta = AppMetadata(label = label, icon = icon)
                metadataCache[cacheKey] = meta
                return meta
            } catch (_: PackageManager.NameNotFoundException) {
                // Fall through to check other profiles / user 0.
            }
        }

        val fallback =
            AppMetadata(
                label = packageName,
                icon = context.getDrawable(R.drawable.ic_app_volume),
            )
        metadataCache[cacheKey] = fallback
        return fallback
    }

    private fun readSettingsSnapshot(): SettingsSnapshot {
        val cr = context.contentResolver
        fun readInt(key: String): Int =
            try {
                Settings.System.getIntForUser(cr, key, 0, UserHandle.USER_CURRENT)
            } catch (_: SecurityException) {
                Settings.System.getIntForUser(cr, key, 0, userTracker.userId)
            }
        return SettingsSnapshot(
            showAppVolume = readInt(Settings.System.SHOW_APP_VOLUME) == 1,
            inlineExpandStyle =
                readInt(Settings.System.APP_VOLUME_UI_STYLE) == APP_VOLUME_UI_STYLE_EXPANDED,
            defaultExpanded = readInt(Settings.System.APP_VOLUME_DEFAULT_EXPANDED) == 1,
            keyControlActiveApp =
                readInt(Settings.System.APP_VOLUME_KEY_CONTROL_ACTIVE_APP) == 1,
            showPercentage = readInt(Settings.System.APP_VOLUME_SHOW_PERCENTAGE) == 1,
        )
    }

    companion object {
        private const val APP_VOLUME_UI_STYLE_EXPANDED = 1
        private const val USER_EDIT_GRACE_MS = 400L
    }
}
