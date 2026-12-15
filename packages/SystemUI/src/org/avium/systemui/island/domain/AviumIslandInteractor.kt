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

package org.avium.systemui.island.domain

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.StatusBarManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.audiofx.Visualizer
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.AttributeSet
import android.util.Log
import android.util.LruCache
import android.view.Display
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import com.android.internal.R as InternalR
import com.android.internal.widget.NotificationRowIconView
import com.android.internal.widget.NotificationRowIconView.ICON_TYPE_BRIDGED_ICON
import com.android.internal.widget.NotificationRowIconView.ICON_TYPE_LAUNCHER_ICON
import com.android.internal.widget.NotificationRowIconView.ICON_TYPE_SMALL_ICON
import com.android.systemui.animation.ActivityTransitionAnimator
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.media.controls.domain.pipeline.MediaDataManager
import com.android.systemui.media.controls.shared.model.MediaData
import com.android.systemui.media.controls.ui.controller.MediaHierarchyManager
import com.android.systemui.media.controls.ui.view.MediaHost
import com.android.systemui.media.controls.ui.view.MediaHostState
import com.android.systemui.media.dagger.MediaModule
import com.android.systemui.media.remedia.shared.flag.MediaControlsInComposeFlag
import com.android.systemui.media.remedia.ui.viewmodel.MediaViewModel
import com.android.systemui.notifications.content.icon.AppIconProvider
import com.android.systemui.notifications.content.icon.BridgedIconProvider
import com.android.systemui.notifications.content.icon.NotificationIconStyleProvider
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R as SysUiR
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shared.system.ActivityManagerWrapper
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.chips.screenrecord.domain.interactor.ScreenRecordChipInteractor
import com.android.systemui.statusbar.chips.screenrecord.domain.model.ScreenRecordChipModel
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.CommonNotifCollection
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Named
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.avium.systemui.island.data.AviumIslandSettingsRepository
import org.avium.systemui.island.model.IslandActionData
import org.avium.systemui.island.model.IslandChipMode
import org.avium.systemui.island.model.IslandItem
import org.avium.systemui.island.model.IslandLaunchOrigin
import org.avium.systemui.island.model.IslandMetricData
import org.avium.systemui.island.model.IslandPointData
import org.avium.systemui.island.model.IslandProgressData
import org.avium.systemui.island.model.IslandSegmentData
import org.avium.systemui.island.model.IslandTemplateStyle
import org.avium.systemui.island.model.IslandUiState
import org.json.JSONObject

interface IslandLaunchTransitionHost {
    fun createLaunchTransitionController(
        origin: IslandLaunchOrigin,
        onWillAnimate: (Boolean) -> Unit,
        onAnimationStart: () -> Unit,
        onAnimationFinishedOrCancelled: () -> Unit,
    ): ActivityTransitionAnimator.Controller?

    fun forceEndLaunchMorph()
}

@SysUISingleton
class AviumIslandInteractor
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    @Main private val mainHandler: Handler,
    private val settingsRepository: AviumIslandSettingsRepository,
    private val notifCollection: CommonNotifCollection,
    private val mediaDataManager: MediaDataManager,
    private val screenRecordChipInteractor: ScreenRecordChipInteractor,
    private val shadeInteractor: ShadeInteractor,
    private val statusBarStateController: StatusBarStateController,
    private val commandQueue: CommandQueue,
    private val activityStarter: ActivityStarter,
    private val appIconProvider: AppIconProvider,
    private val iconStyleProvider: NotificationIconStyleProvider,
    private val bridgedIconProvider: BridgedIconProvider,
    val mediaViewModelFactory: MediaViewModel.Factory,
    @param:Named(MediaModule.POPUP) val popupMediaHost: MediaHost,
) {
    data class NativeNotifViewEntry(
        var view: View,
        var remoteViews: RemoteViews,
        var boundRevision: Long,
        var uiModeMask: Int,
        var lastMeasuredWidthPx: Int,
        var lastExtraTopPadPx: Int,
        var measuredTotalHeightPx: Int,
        var colorizedBgArgb: Int = Color.TRANSPARENT,
    )

    private val nativeViewCache = LruCache<String, NativeNotifViewEntry>(8)
    private var notifRevisionCounter = 0L
    private val notifItems = MutableStateFlow<Map<String, IslandItem>>(emptyMap())
    private val mediaItems = MutableStateFlow<Map<String, IslandItem>>(emptyMap())
    private val screenRecordItem = MutableStateFlow<IslandItem?>(null)

    private data class ActiveMediaLyric(
        val mediaKey: String,
        val packageName: String,
        val lyricText: String,
    )

    private data class LrcLine(
        val timeMs: Long,
        val text: String,
    )

    private data class ParsedLyricInfo(
        val rawLyricPayload: String?,
        val songName: String?,
        val artist: String?,
    )

    private var cachedLrcKey: String? = null
    private var cachedLrcHash: Int = 0
    private var cachedLrcLines: List<LrcLine> = emptyList()
    private var cachedIsTimedLrc: Boolean = false

    private val isExpanded = MutableStateFlow(false)
    private val launchTransitionState = MutableStateFlow<Pair<String?, Boolean>>(null to false)
    private val switchGeneration = MutableStateFlow(0)
    private val mruOrder = MutableStateFlow<List<String>>(emptyList())
    private val closingExpandedItem = MutableStateFlow<IslandItem?>(null)
    private var launchTransitionHost: IslandLaunchTransitionHost? = null
    private var launchSafetyTimeoutJob: Job? = null
    @Volatile private var latestExpandedCardOrigin: IslandLaunchOrigin? = null
    private val topForegroundPkg = MutableStateFlow<String?>(null)
    private val isKeyguardOrDozing = MutableStateFlow(false)
    private val isStatusBarHidden = MutableStateFlow(false)
    private val activeMediaLyric = MutableStateFlow<ActiveMediaLyric?>(null)
    private val lyricCenterKey = MutableStateFlow<String?>(null)
    private val isPeekingClock = MutableStateFlow(false)

    private val _uiState = MutableStateFlow(IslandUiState())
    val uiState: StateFlow<IslandUiState> = _uiState.asStateFlow()

    private val _audioSpectrumLevels = MutableStateFlow(FloatArray(6))
    val audioSpectrumLevels: StateFlow<FloatArray> = _audioSpectrumLevels.asStateFlow()

    private var started = false
    private var autoCollapseJob: Job? = null
    private var pendingSwitchExpandJob: Job? = null
    private var closingExpandedJob: Job? = null
    private var peekClockJob: Job? = null
    private var lyricAutoReturnJob: Job? = null
    private var mediaProgressPollJob: Job? = null

    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val vizExecutor =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "AviumIslandAudioViz").apply { isDaemon = true }
        }
    private var activeVisualizer: Visualizer? = null
    @Volatile private var activeBoundSessionId: Int = -1
    @Volatile private var candidateSessionIds: List<Int> = emptyList()
    @Volatile private var boundSessionStartElapsedMs: Long = 0L
    @Volatile private var monitoredMediaUid: Int = -1
    private var playbackCallbackRegistered = false
    @Volatile private var lastNonZeroFftElapsedMs: Long = 0L
    private var runningSpectrumPeak: Float = 48f
    private val bandRollingMean = FloatArray(6)
    private val bandRollingPeak = FloatArray(6) { 32f }
    private var needsSpectrumWarmSeed: Boolean = true
    private var warmupFrameCount: Int = 0
    private var ripplePhaseRad: Float = 0f

    private val audioPlaybackCallback =
        object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                val uid = monitoredMediaUid
                if (uid <= 0) return
                val sessions = findActiveSessionIdsForUid(uid, configs)
                vizExecutor.execute { updateCandidateSessionsOnVizThread(sessions) }
            }
        }
    private var activeMediaKey: String? = null
    private var activeMediaData: MediaData? = null
    private var activeMediaController: MediaController? = null
    private var activeMediaToken: MediaSession.Token? = null
    private var mediaPausedSinceElapsedMs: Long = 0L

    private val knownNotifKeys = HashSet<String>()
    private val appIconAccentCache = LruCache<String, Int>(64)

    private val mediaControllerCallback =
        object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                refreshActiveMediaSnapshot()
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                refreshActiveMediaSnapshot()
            }

            override fun onExtrasChanged(extras: Bundle?) {
                refreshActiveMediaSnapshot()
            }
        }

    fun start() {
        if (started) return
        started = true

        if (!MediaControlsInComposeFlag.isEnabled) {
            with(popupMediaHost) {
                expansion = MediaHostState.EXPANDED
                expandedMatchesParentHeight = true
                showsOnlyActiveMedia = false
                falsingProtectionNeeded = false
                disableScrolling = true
                init(MediaHierarchyManager.LOCATION_STATUS_BAR_POPUP)
            }
        }

        // 1. Track StatusBar / Keyguard / Doze state
        updateKeyguardOrDozeState()
        statusBarStateController.addCallback(
            object : StatusBarStateController.StateListener {
                override fun onStateChanged(newState: Int) {
                    updateKeyguardOrDozeState()
                }

                override fun onDozingChanged(isDozing: Boolean) {
                    updateKeyguardOrDozeState()
                }
            }
        )

        // 1b. Track system StatusBar window visibility independently (immersive / fullscreen apps)
        commandQueue.addCallback(
            object : CommandQueue.Callbacks {
                override fun setWindowState(displayId: Int, window: Int, state: Int) {
                    if (displayId != Display.DEFAULT_DISPLAY) return
                    if (window != StatusBarManager.WINDOW_STATUS_BAR) return
                    val hidden = state != StatusBarManager.WINDOW_STATE_SHOWING
                    mainHandler.post { onStatusBarHiddenChanged(hidden) }
                }
            }
        )

        // 2. Track foreground app package (hide host app's own island when inside that app)
        TaskStackChangeListeners.getInstance().registerTaskStackListener(
            object : TaskStackChangeListener {
                override fun onTaskMovedToFront(taskId: Int) {
                    updateTopPackage()
                }

                override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
                    val pkg = taskInfo.topActivity?.packageName
                    if (!pkg.isNullOrBlank()) {
                        onForegroundPackageChanged(pkg)
                    } else {
                        updateTopPackage()
                    }
                }

                override fun onTaskStackChanged() {
                    updateTopPackage()
                }
            }
        )
        updateTopPackage()

        // 3. Observe Promoted & Call notifications directly in-process
        notifCollection.addCollectionListener(
            object : NotifCollectionListener {
                override fun onEntryAdded(entry: NotificationEntry) {
                    handleNotifEntryUpdated(entry, isNew = true)
                }

                override fun onEntryUpdated(entry: NotificationEntry) {
                    val isFirstPromotion = !knownNotifKeys.contains(entry.key)
                    handleNotifEntryUpdated(entry, isNew = isFirstPromotion)
                }

                override fun onEntryRemoved(entry: NotificationEntry, reason: Int) {
                    removeNotifEntry(entry.key)
                }

                override fun onEntryCleanUp(entry: NotificationEntry) {
                    removeNotifEntry(entry.key)
                }
            }
        )

        // Seed any already-active notifications at boot/restart
        for (entry in notifCollection.allNotifs) {
            handleNotifEntryUpdated(entry, isNew = false)
        }

        // 4. Observe MediaDataManager for Music on Island
        mediaDataManager.addListener(
            object : MediaDataManager.Listener {
                override fun onMediaDataLoaded(
                    key: String,
                    oldKey: String?,
                    data: MediaData,
                    immediately: Boolean,
                ) {
                    mainHandler.post { handleMediaLoaded(key, oldKey, data) }
                }

                override fun onMediaDataRemoved(key: String, userInitiated: Boolean) {
                    mainHandler.post { handleMediaRemoved(key) }
                }
            }
        )

        // 5. Observe ScreenRecord state
        scope.launch {
            screenRecordChipInteractor.screenRecordState.collect { model ->
                val prevRec = screenRecordItem.value
                val mapped = mapScreenRecordModel(model)
                if (mapped == null && prevRec != null) {
                    triggerDismissIfExpanded("sys:screen_record")
                    removeFromMru("sys:screen_record")
                    if (lyricCenterKey.value == "sys:screen_record") {
                        cancelLyricAutoReturn()
                        lyricCenterKey.value = null
                    }
                } else if (mapped != null && prevRec == null) {
                    promoteToMruFront("sys:screen_record")
                }
                screenRecordItem.value = mapped
                if (mapped != null && prevRec == null) {
                    promoteNewActivityInLyricMode("sys:screen_record")
                }
            }
        }

        // 5b. React immediately when the Status Bar Lyrics main switch or per-app switches change
        scope.launch {
            var initialized = false
            combine(
                settingsRepository.isLyricEnabled,
                settingsRepository.disabledLyricPackages,
            ) { lyricOn, disabledPkgs ->
                Pair(lyricOn, disabledPkgs)
            }.collect { (lyricOn, disabledPkgs) ->
                if (!initialized) {
                    initialized = true
                    return@collect
                }
                val activePkg = activeMediaData?.packageName
                if (!lyricOn || (!activePkg.isNullOrBlank() && activePkg in disabledPkgs)) {
                    activeMediaLyric.value = null
                    cancelLyricAutoReturn()
                    lyricCenterKey.value = null
                    cancelPeekClock()
                }
                refreshActiveMediaSnapshot()
                val playing = activeMediaData?.isPlaying == true ||
                    activeMediaController?.playbackState?.state == PlaybackState.STATE_PLAYING
                if (activeMediaData != null) {
                    ensureMediaProgressPolling(playing)
                }
            }
        }

        // 6. Combine all sources into unified IslandUiState (Primary + Secondary droplet)
        scope.launch {
            combine(
                combine(
                    settingsRepository.isEnabled,
                    settingsRepository.isMusicEnabled,
                    settingsRepository.isLyricEnabled,
                    settingsRepository.hideInHostApp,
                ) { en, musicEn, lyricEn, hideHost ->
                    SettingsTuple(en, musicEn, lyricEn, hideHost)
                },
                combine(
                    notifItems,
                    mediaItems,
                    screenRecordItem,
                ) { notifs, media, rec -> Triple(notifs, media, rec) },
                combine(
                    shadeInteractor.anyExpansion,
                    isKeyguardOrDozing,
                    topForegroundPkg,
                    isStatusBarHidden,
                ) { shadeExp, kgOrDoze, fgPkg, sbHidden ->
                    SysStateTuple(shadeExp, kgOrDoze, fgPkg, sbHidden)
                },
                combine(
                    isExpanded,
                    mruOrder,
                    switchGeneration,
                    closingExpandedItem,
                    launchTransitionState,
                ) { exp, order, gen, closing, launchPair ->
                    FocusUiTuple(exp, order, gen, closing, launchPair.first, launchPair.second)
                },
                combine(
                    activeMediaLyric,
                    lyricCenterKey,
                    isPeekingClock,
                ) { lyric, centerKey, peeking ->
                    Triple(lyric, centerKey, peeking)
                },
            ) { settings, sources, sysState, uiFocus, lyricTuple ->
                val enabled = settings.enabled
                val musicEnabled = settings.musicEnabled
                val lyricEnabled = settings.lyricEnabled
                val hideInHost = settings.hideInHost
                val (notifs, media, rec) = sources
                val shadeExp = sysState.shadeExp
                val kgOrDoze = sysState.kgOrDoze
                val fgPkg = sysState.fgPkg
                val sbHidden = sysState.sbHidden
                val expanded = uiFocus.expanded
                val orderList = uiFocus.mruOrder
                val generation = uiFocus.switchGeneration
                val closingItem = uiFocus.closingExpandedItem
                val launchingKey = uiFocus.launchingItemKey
                val launchingExpanded = uiFocus.launchingExpanded
                val (activeLyric, requestedCenterKey, peekingClockFlag) = lyricTuple

                val suppressed = kgOrDoze || shadeExp > 0.12f || sbHidden
                if (suppressed && expanded) {
                    isExpanded.value = false
                }

                // When an expanded card disappears, shrink THAT card cleanly into the camera
                // cutout instead of jumping directly to the next activity's expanded card.
                if (closingItem != null && !suppressed) {
                    return@combine IslandUiState(
                        isEnabled = enabled,
                        isSuppressedBySystem = false,
                        isExpanded = false,
                        isDismissingExpanded = true,
                        launchingItemKey = launchingKey,
                        isLaunchingExpanded = launchingExpanded,
                        switchGeneration = generation,
                        totalCount = 1,
                        primary = closingItem,
                        secondary = null,
                    )
                }

                val hasNativeScreenRecordNotif =
                    notifs.values.any { it.style == IslandTemplateStyle.SCREEN_RECORD }
                val baseCandidates = ArrayList<IslandItem>(notifs.size + media.size + 1)
                if (rec != null && !hasNativeScreenRecordNotif) baseCandidates.add(rec)
                for (item in notifs.values) {
                    if (hideInHost &&
                        item.packageName == fgPkg &&
                        item.style != IslandTemplateStyle.SCREEN_RECORD
                    ) {
                        continue
                    }
                    baseCandidates.add(item)
                }
                if (musicEnabled) {
                    for (m in media.values) {
                        if (hideInHost && m.packageName == fgPkg) continue
                        baseCandidates.add(m)
                    }
                }

                // Strict MRU stack order: newly added or user-selected item is ALWAYS #0 (main
                // capsule), and the previously active #0 slides to #1 (right circular droplet).
                val orderIdx = HashMap<String, Int>(orderList.size * 2)
                for (i in orderList.indices) {
                    orderIdx[orderList[i]] = i
                }
                baseCandidates.sortWith(
                    compareBy<IslandItem> { orderIdx[it.key] ?: Int.MAX_VALUE }
                        .thenByDescending { it.updatedAtElapsedMs }
                        .thenByDescending { it.priority }
                        .thenBy { it.key }
                )

                val primary = baseCandidates.getOrNull(0)
                val secondary = baseCandidates.getOrNull(1)
                val effectiveExpanded = expanded && primary != null && !suppressed

                // Lyric Big Capsule mode ("歌词 · 球 · 球" / "歌词 · 胶囊 · 球"):
                // Active when lyrics are enabled, playing media provides non-blank lyrics,
                // and the player is not hidden inside its own foreground host app.
                val lyricMediaItem =
                    if (musicEnabled && lyricEnabled && activeLyric != null &&
                        settingsRepository.isLyricEnabledForPackage(activeLyric.packageName) &&
                        !(hideInHost && activeLyric.packageName == fgPkg)
                    ) {
                        media.values.firstOrNull { it.key == activeLyric.mediaKey && it.isPlaying }
                    } else {
                        null
                    }
                val resolvedLyricText = if (lyricMediaItem != null) activeLyric?.lyricText else null
                val resolvedLyricMediaKey = lyricMediaItem?.key
                val lyricQueue =
                    if (resolvedLyricMediaKey != null) {
                        baseCandidates
                    } else {
                        emptyList()
                    }
                val resolvedLyricCenter =
                    if (resolvedLyricMediaKey != null && requestedCenterKey != null) {
                        lyricQueue.firstOrNull { it.key == requestedCenterKey }
                    } else {
                        null
                    }
                val lyricRemaining =
                    if (resolvedLyricCenter != null) {
                        lyricQueue.filter { it.key != resolvedLyricCenter.key }
                    } else {
                        lyricQueue
                    }
                val lyricD1 = lyricRemaining.getOrNull(0)
                // STRICTLY at most 1 droplet in split mode ("歌词 · 胶囊 · 球"), up to 2 in hero mode ("歌词 · 球 · 球")
                val lyricD2 = if (resolvedLyricCenter == null) lyricRemaining.getOrNull(1) else null
                val resolvedPeekingClock =
                    resolvedLyricText != null && resolvedLyricCenter == null && peekingClockFlag

                IslandUiState(
                    isEnabled = enabled,
                    isSuppressedBySystem = suppressed,
                    isExpanded = effectiveExpanded,
                    isDismissingExpanded = false,
                    launchingItemKey = launchingKey,
                    isLaunchingExpanded = launchingExpanded,
                    switchGeneration = generation,
                    totalCount = baseCandidates.size,
                    primary = primary,
                    secondary = secondary,
                    activeLyricText = resolvedLyricText,
                    activeLyricMediaKey = resolvedLyricMediaKey,
                    lyricCenterItem = resolvedLyricCenter,
                    lyricDroplet1 = lyricD1,
                    lyricDroplet2 = lyricD2,
                    isPeekingClock = resolvedPeekingClock,
                )
            }.collect { state ->
                _uiState.value = state
            }
        }

        // 7. Per-app audio session FFT capture strictly for the active island music package!
        scope.launch {
            _uiState
                .map { st ->
                    when {
                        !st.isVisible || st.isExpanded -> null
                        st.hasActiveLyricMode ->
                            st.lyricCenterItem
                                ?.takeIf { it.style == IslandTemplateStyle.MEDIA && it.isPlaying }
                                ?.packageName
                        else ->
                            st.primary
                                ?.takeIf { it.style == IslandTemplateStyle.MEDIA && it.isPlaying }
                                ?.packageName
                    }
                }
                .distinctUntilChanged()
                .collect { activeMediaPkg ->
                    updateMonitoredMediaPackage(activeMediaPkg)
                }
        }
    }

    fun shouldSuppressHeadsUp(entry: NotificationEntry): Boolean {
        if (!settingsRepository.isEnabled.value) return false
        if (_uiState.value.isSuppressedBySystem) return false
        val n = entry.sbn.notification ?: return false
        return isEligibleIslandNotification(entry.sbn, n)
    }

    fun expandIsland(autoCollapseMs: Long = 0L) {
        pendingSwitchExpandJob?.cancel()
        autoCollapseJob?.cancel()
        cancelLyricAutoReturn()
        closingExpandedJob?.cancel()
        closingExpandedItem.value = null
        isExpanded.value = true
        if (autoCollapseMs > 0L) {
            autoCollapseJob =
                scope.launch {
                    delay(autoCollapseMs)
                    isExpanded.value = false
                }
        }
    }

    fun collapseIsland() {
        pendingSwitchExpandJob?.cancel()
        autoCollapseJob?.cancel()
        isExpanded.value = false
    }

    private fun promoteToMruFront(key: String) {
        val cur = mruOrder.value
        if (cur.firstOrNull() == key) return
        val next = ArrayList<String>(cur.size + 1)
        next.add(key)
        for (k in cur) {
            if (k != key) next.add(k)
        }
        mruOrder.value = next
    }

    private fun removeFromMru(key: String) {
        val cur = mruOrder.value
        if (!cur.contains(key)) return
        mruOrder.value = cur.filterNot { it == key }
    }

    private fun dismissExpandedItemToCutout(dyingItem: IslandItem, evictCacheKey: String? = null) {
        pendingSwitchExpandJob?.cancel()
        autoCollapseJob?.cancel()
        closingExpandedJob?.cancel()
        isExpanded.value = false
        closingExpandedItem.value = dyingItem
        closingExpandedJob =
            scope.launch {
                delay(320L)
                if (closingExpandedItem.value?.key == dyingItem.key) {
                    closingExpandedItem.value = null
                }
                if (evictCacheKey != null && !notifItems.value.containsKey(evictCacheKey)) {
                    nativeViewCache.remove(evictCacheKey)
                }
            }
    }

    private fun triggerDismissIfExpanded(disappearingKey: String, evictCacheKey: String? = null): Boolean {
        val cur = _uiState.value
        val curPrimary = cur.primary
        if (cur.isExpanded && curPrimary != null && curPrimary.key == disappearingKey) {
            dismissExpandedItemToCutout(curPrimary, evictCacheKey = evictCacheKey)
            return true
        }
        return false
    }

    fun toggleExpanded() {
        if (_uiState.value.isExpanded) {
            collapseIsland()
        } else {
            expandIsland(autoCollapseMs = 0L)
        }
    }

    /**
     * iOS-style circular-to-elongated capsule switch: morphs the detached circular secondary
     * activity into the primary elongated capsule (without opening the large expanded card) and
     * rotates the displaced primary activity into the circular droplet slot.
     */
    fun switchSecondaryToPrimary() {
        val sec = _uiState.value.secondary ?: return
        pendingSwitchExpandJob?.cancel()
        autoCollapseJob?.cancel()
        isExpanded.value = false
        promoteToMruFront(sec.key)
        switchGeneration.value = switchGeneration.value + 1
    }

    /**
     * Horizontal swipe across the compact island when 2+ activities are active:
     * cycles forward/backward through all active items, morphing the incoming circular
     * activity into the elongated main capsule. Single-capsule swipe is a no-op.
     */
    fun onCompactHorizontalSwipe(direction: Int) {
        val curState = _uiState.value
        if (curState.isExpanded) return
        pendingSwitchExpandJob?.cancel()
        val activeList = buildCurrentBaseCandidates()
        if (activeList.size <= 1) return
        val visibleKeys = activeList.map { it.key }
        val hiddenKeys = mruOrder.value.filterNot { it in visibleKeys }
        val rotated =
            if (direction >= 0) {
                visibleKeys.drop(1) + visibleKeys.first()
            } else {
                listOf(visibleKeys.last()) + visibleKeys.dropLast(1)
            }
        mruOrder.value = rotated + hiddenKeys
        switchGeneration.value = switchGeneration.value + 1
    }

    fun focusAndExpandSecondary() {
        val sec = _uiState.value.secondary ?: return
        transitionToNewFocusedItem(
            targetKey = sec.key,
            shouldAutoExpand = true,
            autoCollapseMs = 0L,
        )
    }

    fun focusAndExpandItem(targetKey: String) {
        cancelPeekClock()
        promoteToMruFront(targetKey)
        expandIsland(autoCollapseMs = 0L)
    }

    private fun cancelPeekClock() {
        peekClockJob?.cancel()
        peekClockJob = null
        if (isPeekingClock.value) {
            isPeekingClock.value = false
        }
    }

    private fun cancelLyricAutoReturn() {
        lyricAutoReturnJob?.cancel()
        lyricAutoReturnJob = null
    }

    /**
     * When a brand-new live notification (or screen recording) arrives during Lyric Mode:
     * - If in Hero Mode ("歌词·球·球"): immediately switch to Split Mode ("歌词·胶囊·球") showing
     *   the new activity in the center capsule, and automatically return to Hero Mode after 5s if
     *   the user performs no interaction.
     * - If already in Split Mode ("歌词·胶囊·球"): switch the center capsule to the newest activity
     *   (and reset the 5s timer if we were already in an auto-return preview window).
     */
    private fun promoteNewActivityInLyricMode(targetKey: String) {
        cancelPeekClock()
        val curState = _uiState.value
        if (!curState.hasActiveLyricMode || curState.isExpanded || curState.isSuppressedBySystem) {
            cancelLyricAutoReturn()
            return
        }
        if (targetKey == curState.activeLyricMediaKey) {
            return
        }
        val shouldAutoReturnToHero =
            lyricCenterKey.value == null || lyricAutoReturnJob?.isActive == true
        cancelLyricAutoReturn()
        lyricCenterKey.value = targetKey
        if (shouldAutoReturnToHero) {
            lyricAutoReturnJob =
                scope.launch {
                    delay(5000L)
                    if (lyricCenterKey.value == targetKey && !_uiState.value.isExpanded) {
                        lyricCenterKey.value = null
                    }
                    lyricAutoReturnJob = null
                }
        }
    }

    fun promoteLyricActivityToCenter(itemKey: String) {
        cancelPeekClock()
        cancelLyricAutoReturn()
        if (lyricCenterKey.value == itemKey) {
            lyricCenterKey.value = null
        } else {
            promoteToMruFront(itemKey)
            lyricCenterKey.value = itemKey
        }
    }

    fun onLyricCapsuleTap() {
        cancelLyricAutoReturn()
        if (lyricCenterKey.value != null) {
            // Split mode -> collapse center back to right droplet and restore Big Lyric Capsule
            cancelPeekClock()
            lyricCenterKey.value = null
            return
        }
        // Hero mode -> temporarily peek left Clock for 3s
        peekClockJob?.cancel()
        isPeekingClock.value = true
        peekClockJob =
            scope.launch {
                delay(3000L)
                isPeekingClock.value = false
            }
    }

    fun onLyricCapsuleLongPress() {
        cancelLyricAutoReturn()
        val mediaKey = _uiState.value.activeLyricMediaKey ?: return
        focusAndExpandItem(mediaKey)
    }

    fun onLyricModeSwipeLeft() {
        cancelPeekClock()
        cancelLyricAutoReturn()
        if (_uiState.value.activeLyricMediaKey == null) return
        val lyricQueue = buildCurrentBaseCandidates()
        if (lyricQueue.isEmpty()) return
        val curCenter = lyricCenterKey.value
        if (curCenter == null || lyricQueue.none { it.key == curCenter }) {
            // Hero ("歌词·球·球") -> pull droplet #1 into Center ("歌词·胶囊·球")
            lyricCenterKey.value = lyricQueue.first().key
            return
        }
        if (lyricQueue.size <= 1) return
        // Rotate lyricQueue left so next droplet becomes Center
        val visibleKeys = lyricQueue.map { it.key }
        val rotated = visibleKeys.drop(1) + visibleKeys.first()
        val otherKeys = mruOrder.value.filterNot { it in visibleKeys }
        mruOrder.value = rotated + otherKeys
        lyricCenterKey.value = rotated.first()
    }

    fun onLyricModeSwipeRight() {
        cancelPeekClock()
        cancelLyricAutoReturn()
        val mediaKey = _uiState.value.activeLyricMediaKey ?: return
        val curCenter = lyricCenterKey.value
        if (curCenter != null) {
            // Split ("歌词·胶囊·球") -> push center back to right droplet & restore Big Lyric Capsule ("歌词·球·球")
            lyricCenterKey.value = null
            return
        }
        val lyricQueue = buildCurrentBaseCandidates()
        if (lyricQueue.size <= 1) return
        // Rotate lyricQueue right so queued 3rd+ activity surfaces as droplet #1
        val visibleKeys = lyricQueue.map { it.key }
        val rotated = listOf(visibleKeys.last()) + visibleKeys.dropLast(1)
        val otherKeys = mruOrder.value.filterNot { it in visibleKeys }
        mruOrder.value = rotated + otherKeys
    }

    private fun transitionToNewFocusedItem(
        targetKey: String,
        shouldAutoExpand: Boolean,
        autoCollapseMs: Long,
    ) {
        pendingSwitchExpandJob?.cancel()
        val curState = _uiState.value
        val curPrimaryKey = curState.primary?.key

        // 1. Currently EXPANDED on another item -> shrink back to capsule FIRST, then switch & expand!
        if (curState.isExpanded && curPrimaryKey != null && curPrimaryKey != targetKey) {
            autoCollapseJob?.cancel()
            isExpanded.value = false
            pendingSwitchExpandJob =
                scope.launch {
                    delay(275L)
                    promoteToMruFront(targetKey)
                    if (shouldAutoExpand && !_uiState.value.isSuppressedBySystem) {
                        expandIsland(autoCollapseMs = autoCollapseMs)
                    } else if (_uiState.value.hasActiveLyricMode) {
                        promoteNewActivityInLyricMode(targetKey)
                    } else {
                        switchGeneration.value = switchGeneration.value + 1
                    }
                }
            return
        }

        // 2. Currently COMPACT on another item and auto-expanding -> close center gap to lens first,
        // then expand the new item cleanly at its exact pre-measured height!
        if (curState.isVisible &&
            !curState.isExpanded &&
            curPrimaryKey != null &&
            curPrimaryKey != targetKey &&
            shouldAutoExpand
        ) {
            autoCollapseJob?.cancel()
            promoteToMruFront(targetKey)
            switchGeneration.value = switchGeneration.value + 1
            pendingSwitchExpandJob =
                scope.launch {
                    delay(165L)
                    if (!_uiState.value.isSuppressedBySystem) {
                        expandIsland(autoCollapseMs = autoCollapseMs)
                    }
                }
            return
        }

        // 3. Dormant (0 -> 1 appearance, enters from physical camera cutout) or same item
        val changedKey = curPrimaryKey != null && curPrimaryKey != targetKey
        val isSeamlessScreenRecordHandoff =
            curState.primary?.style == IslandTemplateStyle.SCREEN_RECORD &&
                notifItems.value[targetKey]?.style == IslandTemplateStyle.SCREEN_RECORD
        promoteToMruFront(targetKey)
        if (changedKey && curState.isVisible && !isSeamlessScreenRecordHandoff) {
            switchGeneration.value = switchGeneration.value + 1
        }
        if (shouldAutoExpand && !_uiState.value.isSuppressedBySystem) {
            expandIsland(autoCollapseMs = autoCollapseMs)
        } else if (curState.hasActiveLyricMode) {
            promoteNewActivityInLyricMode(targetKey)
        }
    }

    private fun buildCurrentBaseCandidates(): List<IslandItem> {
        val hideInHost = settingsRepository.hideInHostApp.value
        val musicEnabled = settingsRepository.isMusicEnabled.value
        val fgPkg = topForegroundPkg.value
        val hasNativeScreenRecordNotif =
            notifItems.value.values.any { it.style == IslandTemplateStyle.SCREEN_RECORD }
        val out = ArrayList<IslandItem>()
        if (!hasNativeScreenRecordNotif) {
            screenRecordItem.value?.let { out.add(it) }
        }
        for (item in notifItems.value.values) {
            if (hideInHost &&
                item.packageName == fgPkg &&
                item.style != IslandTemplateStyle.SCREEN_RECORD
            ) {
                continue
            }
            out.add(item)
        }
        if (musicEnabled) {
            for (m in mediaItems.value.values) {
                if (hideInHost && m.packageName == fgPkg) continue
                out.add(m)
            }
        }
        val orderList = mruOrder.value
        val orderIdx = HashMap<String, Int>(orderList.size * 2)
        for (i in orderList.indices) {
            orderIdx[orderList[i]] = i
        }
        out.sortWith(
            compareBy<IslandItem> { orderIdx[it.key] ?: Int.MAX_VALUE }
                .thenByDescending { it.updatedAtElapsedMs }
                .thenByDescending { it.priority }
                .thenBy { it.key }
        )
        return out
    }

    fun onUserInteractedInsideExpanded() {
        // Cancel any pending 3.5s auto-peek collapse once the user actively touches the expanded card
        autoCollapseJob?.cancel()
        cancelLyricAutoReturn()
    }

    fun attachLaunchTransitionHost(host: IslandLaunchTransitionHost) {
        launchTransitionHost = host
    }

    fun updateExpandedCardOrigin(origin: IslandLaunchOrigin?) {
        latestExpandedCardOrigin = origin
    }

    fun launchContentIntent(item: IslandItem, origin: IslandLaunchOrigin? = null) {
        cancelLyricAutoReturn()
        val pi = item.contentIntent ?: return
        launchPendingIntentWithAnimation(
            pi = pi,
            origin = origin,
            itemKey = item.key,
            fromExpanded = _uiState.value.isExpanded,
        )
    }

    private fun launchPendingIntentWithAnimation(
        pi: PendingIntent,
        origin: IslandLaunchOrigin?,
        itemKey: String?,
        fromExpanded: Boolean,
    ): Boolean {
        val resolvedOrigin =
            origin ?: if (_uiState.value.isExpanded) latestExpandedCardOrigin else null
        try {
            if (pi.isActivity) {
                val controller =
                    resolvedOrigin?.let { orig ->
                        launchTransitionHost?.createLaunchTransitionController(
                            origin = orig,
                            onWillAnimate = { willAnimate ->
                                if (!willAnimate) {
                                    launchSafetyTimeoutJob?.cancel()
                                    launchTransitionState.value = null to false
                                    collapseIsland()
                                }
                            },
                            onAnimationStart = {
                                launchTransitionState.value = itemKey to fromExpanded
                            },
                            onAnimationFinishedOrCancelled = {
                                launchSafetyTimeoutJob?.cancel()
                                collapseIsland()
                                launchTransitionState.value = null to false
                            },
                        )
                    }
                if (controller != null) {
                    autoCollapseJob?.cancel()
                    pendingSwitchExpandJob?.cancel()
                    launchSafetyTimeoutJob?.cancel()
                    launchSafetyTimeoutJob =
                        scope.launch {
                            delay(1400L)
                            val curLaunch = launchTransitionState.value
                            if (curLaunch.first != null || curLaunch.second) {
                                launchTransitionHost?.forceEndLaunchMorph()
                                collapseIsland()
                                launchTransitionState.value = null to false
                            }
                        }
                    activityStarter.startPendingIntentMaybeDismissingKeyguard(
                        /* intent = */ pi,
                        /* dismissShade = */ false,
                        /* intentSentUiThreadCallback = */ null,
                        /* animationController = */ controller,
                        /* fillInIntent = */ null,
                        /* extraOptions = */ null,
                        /* customMessage = */ null,
                    )
                    return true
                }
                collapseIsland()
                activityStarter.postStartActivityDismissingKeyguard(pi)
                return true
            } else {
                collapseIsland()
                val opts = ActivityOptions.makeBasic().apply {
                    pendingIntentBackgroundActivityStartMode =
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                pi.send(context, 0, null, null, null, null, opts.toBundle())
                return true
            }
        } catch (t: Throwable) {
            launchSafetyTimeoutJob?.cancel()
            launchTransitionState.value = null to false
            collapseIsland()
            return try {
                val opts = ActivityOptions.makeBasic().apply {
                    pendingIntentBackgroundActivityStartMode =
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                pi.send(context, 0, null, null, null, null, opts.toBundle())
                true
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to launch island contentIntent", e)
                false
            }
        }
    }

    fun triggerAction(action: IslandActionData) {
        onUserInteractedInsideExpanded()
        action.runnable?.let {
            try {
                it.run()
            } catch (t: Throwable) {
                Log.w(TAG, "Media action runnable failed", t)
            }
            return
        }
        val pi = action.intent ?: return
        try {
            val opts = ActivityOptions.makeBasic().apply {
                pendingIntentBackgroundActivityStartMode =
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            pi.send(context, 0, null, null, null, null, opts.toBundle())
            if (action.isDestructive || pi.isActivity) {
                collapseIsland()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Action PendingIntent failed", t)
        }
    }

    private fun onStatusBarHiddenChanged(hidden: Boolean) {
        if (hidden) {
            // Never remember expanded state across status-bar hide; always bloom back as compact pill
            pendingSwitchExpandJob?.cancel()
            autoCollapseJob?.cancel()
            isExpanded.value = false
        }
        if (isStatusBarHidden.value != hidden) {
            isStatusBarHidden.value = hidden
        }
    }

    fun onDisplayRotationChanged() {
        // Never carry expanded state across screen rotation
        pendingSwitchExpandJob?.cancel()
        autoCollapseJob?.cancel()
        isExpanded.value = false
    }

    private fun updateKeyguardOrDozeState() {
        val state = statusBarStateController.state
        isKeyguardOrDozing.value =
            state != StatusBarState.SHADE || statusBarStateController.isDozing
    }

    private fun updateTopPackage() {
        val pkg = ActivityManagerWrapper.getInstance().runningTask?.topActivity?.packageName
        onForegroundPackageChanged(pkg)
    }

    private fun onForegroundPackageChanged(pkg: String?) {
        val prev = topForegroundPkg.value
        if (pkg == prev) return
        if (settingsRepository.hideInHostApp.value && !pkg.isNullOrBlank()) {
            val cur = _uiState.value
            val curPrimary = cur.primary
            if (cur.isExpanded && curPrimary != null && curPrimary.packageName == pkg) {
                dismissExpandedItemToCutout(curPrimary)
            }
        }
        topForegroundPkg.value = pkg
    }

    private fun isScreenRecordOngoingNotification(
        sbn: StatusBarNotification,
        n: Notification,
    ): Boolean {
        if (sbn.packageName != "com.android.systemui") return false
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
        if ((n.flags and Notification.FLAG_ONGOING_EVENT) == 0) return false
        return n.channelId == "screen_record"
    }

    private fun isEligibleIslandNotification(
        sbn: StatusBarNotification,
        n: Notification,
    ): Boolean {
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
        if ((n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0) return true
        if (n.isStyle(Notification.CallStyle::class.java)) return true
        if (isScreenRecordOngoingNotification(sbn, n)) return true
        return false
    }

    private fun handleNotifEntryUpdated(entry: NotificationEntry, isNew: Boolean) {
        val sbn = entry.sbn
        val n = sbn.notification
        if (n == null || !isEligibleIslandNotification(sbn, n)) {
            if (knownNotifKeys.remove(entry.key)) {
                val deferredEvict = triggerDismissIfExpanded(entry.key, evictCacheKey = entry.key)
                notifItems.value = notifItems.value - entry.key
                removeFromMru(entry.key)
                if (lyricCenterKey.value == entry.key) {
                    cancelLyricAutoReturn()
                    lyricCenterKey.value = null
                }
                if (!deferredEvict) {
                    nativeViewCache.remove(entry.key)
                }
            }
            return
        }

        val wasKnown = !knownNotifKeys.add(entry.key)
        val prevItem = notifItems.value[entry.key]
        val rev = ++notifRevisionCounter
        val mapped = mapNotificationToIslandItem(sbn, n, prevItem?.updatedAtElapsedMs, rev)
        notifItems.value = notifItems.value + (entry.key to mapped)

        if (isNew || !wasKnown) {
            if (mapped.style == IslandTemplateStyle.SCREEN_RECORD) {
                removeFromMru("sys:screen_record")
            }
            val hiddenInHost =
                settingsRepository.hideInHostApp.value &&
                    sbn.packageName == topForegroundPkg.value &&
                    mapped.style != IslandTemplateStyle.SCREEN_RECORD
            if (hiddenInHost) {
                promoteToMruFront(entry.key)
            } else {
                transitionToNewFocusedItem(
                    targetKey = entry.key,
                    shouldAutoExpand = settingsRepository.isAutoExpandEnabled.value,
                    autoCollapseMs = 3400L,
                )
            }
        }
    }

    private fun removeNotifEntry(key: String) {
        knownNotifKeys.remove(key)
        val deferredEvict = triggerDismissIfExpanded(key, evictCacheKey = key)
        if (!deferredEvict) {
            nativeViewCache.remove(key)
        }
        if (notifItems.value.containsKey(key)) {
            notifItems.value = notifItems.value - key
        }
        removeFromMru(key)
        if (lyricCenterKey.value == key) {
            cancelLyricAutoReturn()
            lyricCenterKey.value = null
        }
        if (!deferredEvict && notifItems.value.isEmpty() && mediaItems.value.isEmpty()) {
            collapseIsland()
        }
    }

    private fun mapNotificationToIslandItem(
        sbn: StatusBarNotification,
        n: Notification,
        existingTimestampMs: Long?,
        revisionToken: Long,
    ): IslandItem {
        val pkgContext = createPackageContextSafe(sbn.packageName)
        val appLabel = loadAppLabel(sbn.packageName)
        val ex = n.extras

        val title =
            ex.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.takeIf { it.isNotBlank() }
                ?: ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }
                ?: appLabel
        val text =
            ex.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() }
                ?: ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        val subText = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.takeIf { it.isNotBlank() }

        val smallDrawable = n.smallIcon?.loadDrawable(pkgContext)?.mutate()
        var largeBitmap = iconToBitmap(n.getLargeIcon(), pkgContext, 128)
        val isScreenRecord = isScreenRecordOngoingNotification(sbn, n)
        val accent =
            when {
                isScreenRecord -> 0xFFFF453A.toInt()
                n.color != 0 -> ensureVibrantOnDark(n.color)
                else -> extractAppIconAccentColor(sbn.packageName)
            }

        val recoveredBuilder =
            try {
                Notification.Builder.recoverBuilder(pkgContext, n)
            } catch (_: Throwable) {
                null
            }
        val styleObj = recoveredBuilder?.style

        var templateStyle = if (isScreenRecord) IslandTemplateStyle.SCREEN_RECORD else IslandTemplateStyle.BASE
        var priority = if (isScreenRecord) 96 else 80
        var progressData: IslandProgressData? = null
        var metricList: List<IslandMetricData> = emptyList()
        var verificationText: String? = null
        val actionList = ArrayList<IslandActionData>()

        when (styleObj) {
            is Notification.CallStyle -> {
                templateStyle = IslandTemplateStyle.CALL
                priority = 100
                val callPerson = ex.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
                val callerName = callPerson?.name?.toString()?.takeIf { it.isNotBlank() } ?: title
                if (callPerson?.icon != null) {
                    iconToBitmap(callPerson.icon, pkgContext, 128)?.let { largeBitmap = it }
                }
                verificationText = ex.getCharSequence(Notification.EXTRA_VERIFICATION_TEXT)?.toString()

                val callType = ex.getInt(Notification.EXTRA_CALL_TYPE, Notification.CallStyle.CALL_TYPE_ONGOING)
                val answerPi = ex.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)
                val declinePi = ex.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
                val hangUpPi = ex.getParcelable(Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)

                if (callType == Notification.CallStyle.CALL_TYPE_INCOMING ||
                    callType == Notification.CallStyle.CALL_TYPE_SCREENING
                ) {
                    val rej = declinePi ?: hangUpPi
                    if (rej != null) {
                        actionList.add(
                            IslandActionData(
                                title = "挂断",
                                icon = null,
                                intent = rej,
                                runnable = null,
                                isPrimary = true,
                                isDestructive = true,
                                isPositiveAnswer = false,
                                iconOnly = false,
                            )
                        )
                    }
                    if (answerPi != null) {
                        actionList.add(
                            IslandActionData(
                                title = "接听",
                                icon = null,
                                intent = answerPi,
                                runnable = null,
                                isPrimary = true,
                                isDestructive = false,
                                isPositiveAnswer = true,
                                iconOnly = false,
                            )
                        )
                    }
                } else if (hangUpPi != null) {
                    actionList.add(
                        IslandActionData(
                            title = "挂断",
                            icon = null,
                            intent = hangUpPi,
                            runnable = null,
                            isPrimary = true,
                            isDestructive = true,
                            isPositiveAnswer = false,
                            iconOnly = false,
                        )
                    )
                }
                appendStandardActions(n, pkgContext, actionList, skipDuplicates = true)

                return buildFinalNotifItem(
                    sbn = sbn,
                    revisionToken = revisionToken,
                    key = sbn.key,
                    packageName = sbn.packageName,
                    priority = priority,
                    style = templateStyle,
                    accent = 0xFF30D158.toInt(),
                    appName = appLabel,
                    title = callerName,
                    subtitle = text,
                    subText = subText,
                    smallDrawable = smallDrawable,
                    largeBitmap = largeBitmap,
                    verificationText = verificationText,
                    n = n,
                    progressData = null,
                    metrics = emptyList(),
                    actions = actionList,
                    updatedAtElapsedMs = existingTimestampMs ?: SystemClock.elapsedRealtime(),
                )
            }

            is Notification.ProgressStyle -> {
                templateStyle = IslandTemplateStyle.PROGRESS
                priority = 85
                val rawSegs = styleObj.progressSegments
                val totalMax = max(1, styleObj.progressMax)
                val segments =
                    if (rawSegs.isEmpty()) {
                        listOf(IslandSegmentData(1f, accent))
                    } else {
                        rawSegs.map { seg ->
                            val c =
                                if (seg.color != 0 && seg.color != Notification.COLOR_DEFAULT) {
                                    ensureVibrantOnDark(seg.color)
                                } else {
                                    semanticToColor(seg.semanticStyle, accent)
                                }
                            IslandSegmentData(weight = max(1, seg.length).toFloat(), colorArgb = c)
                        }
                    }
                val points =
                    styleObj.progressPoints.map { pt ->
                        val c =
                            if (pt.color != 0 && pt.color != Notification.COLOR_DEFAULT) {
                                pt.color
                            } else {
                                semanticToColor(pt.semanticStyle, Color.WHITE)
                            }
                        IslandPointData(
                            fraction = (pt.position.toFloat() / totalMax.toFloat()).coerceIn(0f, 1f),
                            colorArgb = c,
                        )
                    }
                progressData =
                    IslandProgressData(
                        progress = styleObj.progress,
                        max = totalMax,
                        indeterminate = styleObj.isProgressIndeterminate,
                        styledByProgress = styleObj.isStyledByProgress,
                        segments = segments,
                        points = points,
                        trackerBitmap = iconToBitmap(styleObj.progressTrackerIcon, pkgContext, 72),
                        startBitmap = iconToBitmap(styleObj.progressStartIcon, pkgContext, 56),
                        endBitmap = iconToBitmap(styleObj.progressEndIcon, pkgContext, 56),
                    )
            }

            is Notification.MetricStyle -> {
                val rawMetrics = styleObj.metrics
                val critMetric = styleObj.criticalMetric
                templateStyle =
                    if (rawMetrics.size <= 1) IslandTemplateStyle.METRIC_SINGLE
                    else IslandTemplateStyle.METRIC_MULTI
                priority = 84
                metricList =
                    rawMetrics.map { m ->
                        mapSingleMetric(m, isCritical = (m == critMetric), defaultAccent = accent)
                    }
            }

            is Notification.BigTextStyle -> {
                templateStyle = IslandTemplateStyle.BIG_TEXT
                priority = 78
            }
        }

        // Fallback check for classic Builder.setProgress (OldProgress)
        if (progressData == null) {
            val pMax = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
            val pVal = ex.getInt(Notification.EXTRA_PROGRESS, 0)
            val pIndet = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
            if (pIndet || pMax > 0) {
                progressData =
                    IslandProgressData(
                        progress = pVal,
                        max = max(1, pMax),
                        indeterminate = pIndet,
                        styledByProgress = true,
                        segments = listOf(IslandSegmentData(1f, accent)),
                        points = emptyList(),
                        trackerBitmap = null,
                        startBitmap = null,
                        endBitmap = null,
                    )
            }
        }

        appendStandardActions(n, pkgContext, actionList, skipDuplicates = false)

        return buildFinalNotifItem(
            sbn = sbn,
            revisionToken = revisionToken,
            key = sbn.key,
            packageName = sbn.packageName,
            priority = priority,
            style = templateStyle,
            accent = accent,
            appName = appLabel,
            title = title,
            subtitle = text,
            subText = subText,
            smallDrawable = smallDrawable,
            largeBitmap = largeBitmap,
            verificationText = verificationText,
            n = n,
            progressData = progressData,
            metrics = metricList,
            actions = actionList,
            updatedAtElapsedMs = existingTimestampMs ?: SystemClock.elapsedRealtime(),
        )
    }

    private fun buildFinalNotifItem(
        sbn: StatusBarNotification,
        revisionToken: Long,
        key: String,
        packageName: String,
        priority: Int,
        style: IslandTemplateStyle,
        accent: Int,
        appName: String,
        title: String,
        subtitle: String?,
        subText: String?,
        smallDrawable: Drawable?,
        largeBitmap: Bitmap?,
        verificationText: String?,
        n: Notification,
        progressData: IslandProgressData?,
        metrics: List<IslandMetricData>,
        actions: List<IslandActionData>,
        updatedAtElapsedMs: Long,
    ): IslandItem {
        val ex = n.extras
        var chipMode = IslandChipMode.ICON_ONLY
        var chipText: String? = null
        var chronoBaseElapsed = 0L
        var chronoDown = false

        val hasShortCrit = ex.containsKey(Notification.EXTRA_SHORT_CRITICAL_TEXT)
        val shortCrit = ex.getString(Notification.EXTRA_SHORT_CRITICAL_TEXT)
        val critMetric = metrics.firstOrNull { it.isCritical } ?: metrics.firstOrNull()

        if (hasShortCrit && !shortCrit.isNullOrBlank()) {
            chipMode = IslandChipMode.TEXT
            chipText = shortCrit
        } else if (critMetric != null) {
            if (critMetric.isChronometer) {
                chipMode =
                    if (critMetric.isCountDown) IslandChipMode.CHRONOMETER_DOWN
                    else IslandChipMode.CHRONOMETER_UP
                chronoBaseElapsed = critMetric.chronometerBaseElapsedMs
                chronoDown = critMetric.isCountDown
            } else if (!critMetric.formattedText.isNullOrBlank()) {
                chipMode = IslandChipMode.TEXT
                chipText = critMetric.formattedText
            } else if (progressData != null && progressData.indeterminate) {
                chipMode = IslandChipMode.LOADING_INDICATOR
            } else if (progressData != null && !progressData.indeterminate && progressData.max > 0) {
                chipMode = IslandChipMode.PROGRESS_RING
            }
        } else if (ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) && n.`when` > 0L) {
            chronoDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
            chronoBaseElapsed =
                n.`when` + SystemClock.elapsedRealtime() - System.currentTimeMillis()
            chipMode =
                if (chronoDown) IslandChipMode.CHRONOMETER_DOWN else IslandChipMode.CHRONOMETER_UP
        } else if (progressData != null && progressData.indeterminate) {
            chipMode = IslandChipMode.LOADING_INDICATOR
        } else if (progressData != null && !progressData.indeterminate && progressData.max > 0) {
            chipMode = IslandChipMode.PROGRESS_RING
        }

        if (chipMode == IslandChipMode.ICON_ONLY &&
            style == IslandTemplateStyle.CALL &&
            largeBitmap != null &&
            smallDrawable != null
        ) {
            chipMode = IslandChipMode.SMALL_ICON
        }

        return IslandItem(
            key = key,
            packageName = packageName,
            priority = priority,
            style = style,
            accentColorArgb = accent,
            appName = appName,
            title = title,
            subtitle = subtitle,
            subText = subText,
            smallIcon = smallDrawable,
            largeBitmap = largeBitmap,
            verificationText = verificationText,
            chipMode = chipMode,
            chipText = chipText,
            chronometerBaseElapsedMs = chronoBaseElapsed,
            chronometerCountDown = chronoDown,
            progressData = progressData,
            metrics = metrics,
            sbn = sbn,
            revisionToken = revisionToken,
            contentIntent = n.contentIntent,
            actions = actions,
            updatedAtElapsedMs = updatedAtElapsedMs,
        )
    }

    fun clearNativeViewCache() {
        nativeViewCache.evictAll()
    }

    fun resolveMaxPromotedNotifHeightPx(hostContext: Context): Int {
        return runCatching {
                hostContext.resources.getDimensionPixelSize(
                    SysUiR.dimen.notification_max_height_for_promoted_ongoing
                )
            }
            .getOrElse {
                runCatching {
                        hostContext.resources.getDimensionPixelSize(
                            SysUiR.dimen.notification_max_height
                        )
                    }
                    .getOrDefault((340f * hostContext.resources.displayMetrics.density).roundToInt())
            }
    }

    /**
     * Inflates or updates in-place (via [RemoteViews.reapply]) the authentic Android 17 expanded
     * notification [RemoteViews] (`createBigContentView() ?: createContentView()`), identical to
     * what SystemUI renders in the notification shade and heads-up popup.
     */
    fun obtainNativeExpandedView(
        item: IslandItem,
        hostContext: Context,
        targetWidthPx: Int,
        extraTopPadPx: Int,
    ): NativeNotifViewEntry? {
        val sbn = item.sbn ?: return null
        val n = sbn.notification ?: return null
        val safeWidthPx = targetWidthPx.coerceAtLeast(160)
        val maxNotifHeightPx = resolveMaxPromotedNotifHeightPx(hostContext)
        val curUiMode =
            hostContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

        val cached = nativeViewCache.get(item.key)
        if (cached != null &&
            cached.boundRevision == item.revisionToken &&
            cached.uiModeMask == curUiMode
        ) {
            if (cached.lastMeasuredWidthPx != safeWidthPx ||
                cached.lastExtraTopPadPx != extraTopPadPx
            ) {
                measureInflatedNotifView(hostContext, cached.view, safeWidthPx, maxNotifHeightPx)
                cached.lastMeasuredWidthPx = safeWidthPx
                cached.lastExtraTopPadPx = extraTopPadPx
                cached.measuredTotalHeightPx = cached.view.measuredHeight + extraTopPadPx
            }
            return cached
        }

        return try {
            val pkgContext =
                runCatching { sbn.getPackageContext(hostContext) }.getOrDefault(hostContext)
            val builder = Notification.Builder.recoverBuilder(hostContext, n)
            @Suppress("DEPRECATION")
            val rv = builder.createBigContentView() ?: builder.createContentView() ?: return null

            val iconFactory = createNotifIconInflaterFactory(sbn)
            rv.visitRemoteViews { it.layoutInflaterFactory = iconFactory }
            val clickHandler = createRemoteViewsInteractionHandler()

            val canReapply =
                cached != null &&
                    cached.uiModeMask == curUiMode &&
                    cached.remoteViews.`package` != null &&
                    rv.`package` == cached.remoteViews.`package` &&
                    rv.layoutId == cached.remoteViews.layoutId &&
                    !cached.remoteViews.hasFlags(RemoteViews.FLAG_REAPPLY_DISALLOWED)

            if (canReapply && cached != null) {
                rv.reapply(pkgContext, cached.view, clickHandler)
                val colorizedBg = extractAndStripColorizedBackground(cached.view)
                polishInflatedNotificationView(cached.view, item)
                measureInflatedNotifView(hostContext, cached.view, safeWidthPx, maxNotifHeightPx)
                cached.remoteViews = rv
                cached.boundRevision = item.revisionToken
                cached.lastMeasuredWidthPx = safeWidthPx
                cached.lastExtraTopPadPx = extraTopPadPx
                cached.measuredTotalHeightPx = cached.view.measuredHeight + extraTopPadPx
                cached.colorizedBgArgb = colorizedBg
                cached
            } else {
                val tempParent = FrameLayout(hostContext)
                val freshView = rv.apply(pkgContext, tempParent, clickHandler)
                val colorizedBg = extractAndStripColorizedBackground(freshView)
                polishInflatedNotificationView(freshView, item)
                measureInflatedNotifView(hostContext, freshView, safeWidthPx, maxNotifHeightPx)
                val entry =
                    NativeNotifViewEntry(
                        view = freshView,
                        remoteViews = rv,
                        boundRevision = item.revisionToken,
                        uiModeMask = curUiMode,
                        lastMeasuredWidthPx = safeWidthPx,
                        lastExtraTopPadPx = extraTopPadPx,
                        measuredTotalHeightPx = freshView.measuredHeight + extraTopPadPx,
                        colorizedBgArgb = colorizedBg,
                    )
                nativeViewCache.put(item.key, entry)
                entry
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to inflate native notification RemoteViews for ${item.key}", t)
            null
        }
    }

    private fun measureInflatedNotifView(
        hostContext: Context,
        view: View,
        targetWidthPx: Int,
        maxNotifHeightPx: Int,
    ) {
        val wSpec = View.MeasureSpec.makeMeasureSpec(targetWidthPx, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(maxNotifHeightPx, View.MeasureSpec.AT_MOST)
        if (view.parent == null) {
            val sandbox = FrameLayout(hostContext)
            sandbox.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            view.measure(wSpec, hSpec)
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            if (view.isLayoutRequested) {
                view.measure(wSpec, hSpec)
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            }
            flushTextViewPreDraw(view)
            sandbox.removeView(view)
        } else {
            view.measure(wSpec, hSpec)
            val l = view.left
            val t = view.top
            view.layout(l, t, l + view.measuredWidth, t + view.measuredHeight)
            if (view.isLayoutRequested) {
                view.measure(wSpec, hSpec)
                view.layout(l, t, l + view.measuredWidth, t + view.measuredHeight)
            }
            flushTextViewPreDraw(view)
        }
    }

    /**
     * Mirrors SystemUI's [com.android.systemui.statusbar.notification.row.wrapper.NotificationViewWrapper.onReinflated]:
     * extracts the background color from colorized notifications (such as Screen Recording's
     * `GM2_red_700` card) and clears the inner View background so the entire rounded island
     * container — including the top camera-cutout padding — paints seamlessly in that color.
     */
    private fun extractAndStripColorizedBackground(view: View): Int {
        val rootBg = (view.background as? ColorDrawable)?.color ?: Color.TRANSPARENT
        if (rootBg != Color.TRANSPARENT) {
            view.background = null
            return rootBg
        }
        val contentView = view.findViewById<View>(InternalR.id.status_bar_latest_event_content)
        val contentBg = (contentView?.background as? ColorDrawable)?.color ?: Color.TRANSPARENT
        if (contentBg != Color.TRANSPARENT) {
            contentView?.background = null
            view.findViewById<View>(InternalR.id.notification_header)?.let { hdr ->
                if ((hdr.background as? ColorDrawable)?.color == contentBg) {
                    hdr.background = null
                }
            }
            return contentBg
        }
        return Color.TRANSPARENT
    }

    private fun polishInflatedNotificationView(
        view: View,
        item: IslandItem,
    ) {
        view.findViewById<View>(InternalR.id.expand_button)?.visibility = View.GONE
        view.findViewById<View>(InternalR.id.close_button)?.visibility = View.GONE
        view.isClickable = true
        view.setOnClickListener {
            launchContentIntent(item)
        }
    }

    private fun createRemoteViewsInteractionHandler(): RemoteViews.InteractionHandler =
        RemoteViews.InteractionHandler { clickedView, pendingIntent, response ->
            onUserInteractedInsideExpanded()
            val launchOptions = response.getLaunchOptions(clickedView)
            if (pendingIntent.isActivity) {
                if (launchPendingIntentWithAnimation(
                        pi = pendingIntent,
                        origin = latestExpandedCardOrigin,
                        itemKey = _uiState.value.primary?.key,
                        fromExpanded = true,
                    )
                ) {
                    true
                } else {
                    RemoteViews.startPendingIntent(clickedView, pendingIntent, launchOptions)
                }
            } else {
                RemoteViews.startPendingIntent(clickedView, pendingIntent, launchOptions)
            }
        }

    private fun createNotifIconInflaterFactory(
        sbn: StatusBarNotification,
    ): LayoutInflater.Factory2 =
        object : LayoutInflater.Factory2 {
            override fun onCreateView(
                parent: View?,
                name: String,
                viewContext: Context,
                attrs: AttributeSet,
            ): View? {
                if (name != NotificationRowIconView::class.java.name) return null
                return NotificationRowIconView(viewContext, attrs).also { iconView ->
                    iconView.setIconProvider(
                        object : NotificationRowIconView.NotificationIconProvider {
                            override fun getIconType(): Int {
                                var iconType =
                                    if (iconStyleProvider.shouldShowAppIcon(sbn, viewContext)) {
                                        ICON_TYPE_LAUNCHER_ICON
                                    } else {
                                        ICON_TYPE_SMALL_ICON
                                    }
                                if (android.app.Flags.bridgedNotifications() &&
                                    sbn.notification.bridgedNotificationMetadata != null
                                ) {
                                    iconType = ICON_TYPE_BRIDGED_ICON
                                }
                                return iconType
                            }

                            override fun getBridgedIcon(): Drawable? {
                                val meta =
                                    sbn.notification.bridgedNotificationMetadata ?: return null
                                return bridgedIconProvider.getBridgedIcon(viewContext, meta)
                            }

                            override fun getLauncherIcon(transparent: Boolean): Drawable {
                                if (android.app.Flags.bridgedNotifications() && transparent) {
                                    return appIconProvider.getOrFetchTransparentAppIcon(
                                        packageName = sbn.packageName,
                                        userHandle = viewContext.user,
                                        instanceKey = "AVIUM_ISLAND",
                                    )
                                }
                                return appIconProvider.getOrFetchAppIcon(
                                    packageName = sbn.packageName,
                                    userHandle = viewContext.user,
                                    instanceKey = "AVIUM_ISLAND",
                                )
                            }
                        }
                    )
                }
            }

            override fun onCreateView(
                name: String,
                viewContext: Context,
                attrs: AttributeSet,
            ): View? = onCreateView(null, name, viewContext, attrs)
        }

    private fun mapSingleMetric(
        m: Notification.Metric,
        isCritical: Boolean,
        defaultAccent: Int,
    ): IslandMetricData {
        val color = semanticToColor(m.semanticStyle, defaultAccent)
        val label = m.label.toString()
        val v = m.value

        return when (v) {
            is Notification.Metric.FixedText ->
                IslandMetricData(
                    label = label,
                    formattedText = v.value.toString(),
                    unit = v.unit?.toString(),
                    isChronometer = false,
                    chronometerBaseElapsedMs = 0L,
                    isCountDown = false,
                    accentColorArgb = color,
                    isCritical = isCritical,
                )

            is Notification.Metric.FixedInt ->
                IslandMetricData(
                    label = label,
                    formattedText = v.value.toString(),
                    unit = v.unit?.toString(),
                    isChronometer = false,
                    chronometerBaseElapsedMs = 0L,
                    isCountDown = false,
                    accentColorArgb = color,
                    isCritical = isCritical,
                )

            is Notification.Metric.FixedFloat -> {
                val fmt =
                    String.format(
                        Locale.US,
                        "%.${v.maxFractionDigits.coerceIn(0, 3)}f",
                        v.value,
                    )
                IslandMetricData(
                    label = label,
                    formattedText = fmt,
                    unit = v.unit?.toString(),
                    isChronometer = false,
                    chronometerBaseElapsedMs = 0L,
                    isCountDown = false,
                    accentColorArgb = color,
                    isCritical = isCritical,
                )
            }

            is Notification.Metric.FixedTime ->
                IslandMetricData(
                    label = label,
                    formattedText = DateTimeFormatter.ofPattern("HH:mm").format(v.value),
                    unit = null,
                    isChronometer = false,
                    chronometerBaseElapsedMs = 0L,
                    isCountDown = false,
                    accentColorArgb = color,
                    isCritical = isCritical,
                )

            is Notification.Metric.FixedDate ->
                IslandMetricData(
                    label = label,
                    formattedText = DateTimeFormatter.ofPattern("MM/dd").format(v.value),
                    unit = null,
                    isChronometer = false,
                    chronometerBaseElapsedMs = 0L,
                    isCountDown = false,
                    accentColorArgb = color,
                    isCritical = isCritical,
                )

            is Notification.Metric.TimeDifference -> {
                val paused: Duration? = v.pausedDuration
                if (paused != null) {
                    val secs = max(0L, paused.seconds)
                    val mm = secs / 60L
                    val ss = secs % 60L
                    IslandMetricData(
                        label = label,
                        formattedText = String.format(Locale.US, "%02d:%02d", mm, ss),
                        unit = null,
                        isChronometer = false,
                        chronometerBaseElapsedMs = 0L,
                        isCountDown = v.isTimer,
                        accentColorArgb = color,
                        isCritical = isCritical,
                    )
                } else {
                    val zeroElapsed =
                        v.zeroElapsedRealtime
                            ?: v.zeroTime?.let { inst: Instant ->
                                inst.toEpochMilli() + SystemClock.elapsedRealtime() -
                                    System.currentTimeMillis()
                            }
                            ?: SystemClock.elapsedRealtime()
                    IslandMetricData(
                        label = label,
                        formattedText = null,
                        unit = null,
                        isChronometer = true,
                        chronometerBaseElapsedMs = zeroElapsed,
                        isCountDown = v.isTimer,
                        accentColorArgb = color,
                        isCritical = isCritical,
                    )
                }
            }

            else ->
                IslandMetricData(
                    label = label,
                    formattedText = v.toString(),
                    unit = null,
                    isChronometer = false,
                    chronometerBaseElapsedMs = 0L,
                    isCountDown = false,
                    accentColorArgb = color,
                    isCritical = isCritical,
                )
        }
    }

    private fun appendStandardActions(
        n: Notification,
        pkgContext: Context,
        out: MutableList<IslandActionData>,
        skipDuplicates: Boolean,
    ) {
        val rawActions = n.actions ?: return
        for (act in rawActions) {
            if (out.size >= 3) break
            val title = act.title?.toString() ?: ""
            if (skipDuplicates && out.any { it.intent == act.actionIntent }) continue
            val iconDrawable = act.getIcon()?.loadDrawable(pkgContext)?.mutate()
            val isPrimary = act.emphasisHint == Notification.Action.EMPHASIS_PRIMARY
            val iconOnly =
                act.styleHint == Notification.Action.STYLE_ICON_ONLY && iconDrawable != null
            out.add(
                IslandActionData(
                    title = title,
                    icon = iconDrawable,
                    intent = act.actionIntent,
                    runnable = null,
                    isPrimary = isPrimary,
                    isDestructive = false,
                    isPositiveAnswer = false,
                    iconOnly = iconOnly,
                )
            )
        }
    }

    // ======================== MUSIC / MEDIA ON ISLAND ========================

    private fun handleMediaLoaded(key: String, oldKey: String?, data: MediaData) {
        if (oldKey != null && oldKey != key) {
            mediaItems.value = mediaItems.value - oldKey
        }
        val playing = data.isPlaying == true
        if ((!data.active && !playing) || (data.resumption && !playing)) {
            handleMediaRemoved(key)
            return
        }

        val prevMedia = mediaItems.value[key]
        val isBrandNewMedia = prevMedia == null
        val becamePlaying = playing && (prevMedia == null || !prevMedia.isPlaying)
        activeMediaKey = key
        activeMediaData = data
        bindMediaControllerIfChanged(data.token)
        if (playing) {
            mediaPausedSinceElapsedMs = 0L
            maybeProbeNextCandidateSessionOnSilence()
        } else if (mediaPausedSinceElapsedMs == 0L) {
            mediaPausedSinceElapsedMs = SystemClock.elapsedRealtime()
        }
        refreshActiveMediaSnapshot()
        if (isBrandNewMedia || becamePlaying) {
            val mediaKey = "media:$key"
            val hiddenInHost =
                settingsRepository.hideInHostApp.value && data.packageName == topForegroundPkg.value
            if (hiddenInHost) {
                promoteToMruFront(mediaKey)
            } else {
                transitionToNewFocusedItem(
                    targetKey = mediaKey,
                    shouldAutoExpand = false,
                    autoCollapseMs = 0L,
                )
            }
        }
        ensureMediaProgressPolling(playing)
    }

    private fun handleMediaRemoved(key: String) {
        triggerDismissIfExpanded("media:$key")
        mediaItems.value = mediaItems.value - key
        removeFromMru("media:$key")
        if (activeMediaLyric.value?.mediaKey == "media:$key") {
            activeMediaLyric.value = null
            cancelLyricAutoReturn()
            lyricCenterKey.value = null
            cancelPeekClock()
        }
        if (activeMediaKey == key) {
            activeMediaKey = null
            activeMediaData = null
            unbindMediaController()
            mediaProgressPollJob?.cancel()
        }
    }

    private fun bindMediaControllerIfChanged(token: MediaSession.Token?) {
        if (token == activeMediaToken) return
        unbindMediaController()
        activeMediaToken = token
        if (token != null) {
            try {
                val mc = MediaController(context, token)
                mc.registerCallback(mediaControllerCallback, mainHandler)
                activeMediaController = mc
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to bind MediaController", t)
            }
        }
    }

    private fun unbindMediaController() {
        try {
            activeMediaController?.unregisterCallback(mediaControllerCallback)
        } catch (_: Throwable) {}
        activeMediaController = null
        activeMediaToken = null
    }

    private fun ensureMediaProgressPolling(playing: Boolean) {
        mediaProgressPollJob?.cancel()
        mediaProgressPollJob =
            scope.launch {
                while (activeMediaData != null) {
                    val delayMs =
                        when {
                            playing && settingsRepository.isLyricEnabledForPackage(activeMediaData?.packageName) && cachedIsTimedLrc && cachedLrcLines.isNotEmpty() -> 250L
                            playing || _uiState.value.isExpanded -> 1000L
                            else -> 5000L
                        }
                    delay(delayMs)
                    val pausedSince = mediaPausedSinceElapsedMs
                    if (pausedSince > 0L &&
                        !_uiState.value.isExpanded &&
                        SystemClock.elapsedRealtime() - pausedSince > 60_000L
                    ) {
                        // Gracefully hide paused media from the island after 60s of inactivity
                        activeMediaKey?.let { k -> mediaItems.value = mediaItems.value - k }
                        break
                    }
                    refreshActiveMediaSnapshot()
                }
            }
    }

    private val lrcTimestampRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val lrcInlineTagRegex = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")

    private fun parseLyricInfo(meta: MediaMetadata?, extras: Bundle?): ParsedLyricInfo? {
        fun readMetaKey(key: String): String? {
            if (meta == null) return null
            return runCatching { meta.getString(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: runCatching { meta.getText(key)?.toString() }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        }

        fun readVivoExtrasLyric(): String? {
            val lrc =
                extras?.getString("vivomusicmix.extra.key.lyric")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return null
            // Ignore explicit "no lyric" placeholders emitted by OriginOS lyric providers (e.g. Qishui)
            val stripped = lrcTimestampRegex.replace(lrc, "").trim()
            if (stripped.isEmpty() || stripped == "暂无歌词") return null
            // If both MediaMetadata and extras expose media_id, guard against stale extras during track switch
            val metaMediaId = readMetaKey(MediaMetadata.METADATA_KEY_MEDIA_ID)
            val extraMediaId =
                (extras.getString("vivomusicmix.extra.key.meidia_id")
                    ?: extras.getString("vivomusicmix.extra.key.media_id"))
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (metaMediaId != null && extraMediaId != null && metaMediaId != extraMediaId) {
                return null
            }
            return lrc
        }

        val raw =
            readMetaKey("lyricInfo")
                ?: readMetaKey("android.media.metadata.LYRIC")
                ?: readMetaKey("ucar.media.metadata.LYRICS_WHOLE")
                ?: readVivoExtrasLyric()
                ?: return null
        if (raw.startsWith("{")) {
            return runCatching {
                val obj = JSONObject(raw)
                val noLyric = obj.optBoolean("noLyric", false)
                fun JSONObject.optNonNullString(key: String): String? {
                    if (isNull(key)) return null
                    return optString(key, "").trim().takeIf {
                        it.isNotEmpty() && !it.equals("null", ignoreCase = true)
                    }
                }
                val lyric =
                    if (noLyric) {
                        null
                    } else {
                        obj.optNonNullString("lyric")
                            ?: obj.optNonNullString("text")
                            ?: obj.optNonNullString("lrc")
                    }
                val songName =
                    obj.optNonNullString("songName")
                        ?: obj.optNonNullString("title")
                val artist = obj.optNonNullString("artist")
                ParsedLyricInfo(rawLyricPayload = lyric, songName = songName, artist = artist)
            }.getOrNull()
        }
        return ParsedLyricInfo(rawLyricPayload = raw, songName = null, artist = null)
    }

    private fun parseLrcTimeline(rawPayload: String): Pair<Boolean, List<LrcLine>> {
        val linesOut = ArrayList<LrcLine>()
        var sawTimedOrJson = false
        for (rawLine in rawPayload.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            // 1. NetEase Cloud Music JSON credit line: {"t":0,"c":[{"tx":"作词: "},{"tx":"...","li":"http..."}]}
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                sawTimedOrJson = true
                runCatching {
                    val obj = JSONObject(trimmed)
                    val tMs = obj.optLong("t", -1L)
                    val arr = obj.optJSONArray("c")
                    if (tMs >= 0L && arr != null) {
                        val sb = StringBuilder()
                        for (i in 0 until arr.length()) {
                            val tx = arr.optJSONObject(i)?.optString("tx").orEmpty()
                            if (tx.isNotEmpty()) sb.append(tx)
                        }
                        val clean = sb.toString().trim()
                        if (clean.isNotEmpty()) {
                            linesOut.add(LrcLine(tMs, clean))
                        }
                    }
                }
                continue
            }
            // 2. Standard LRC timestamped line(s): [mm:ss.xx][mm:ss.xx]lyric text
            val matches = lrcTimestampRegex.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                sawTimedOrJson = true
                val cleanText =
                    lrcInlineTagRegex
                        .replace(lrcTimestampRegex.replace(trimmed, ""), "")
                        .replace('\u3000', ' ')
                        .trim()
                if (cleanText.isNotEmpty()) {
                    for (m in matches) {
                        val minVal = m.groupValues[1].toLongOrNull() ?: continue
                        val secVal = m.groupValues[2].toLongOrNull() ?: continue
                        val fracStr = m.groupValues[3]
                        val fracMs =
                            when (fracStr.length) {
                                1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                                2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                                3 -> (fracStr.toLongOrNull() ?: 0L)
                                else -> 0L
                            }
                        linesOut.add(LrcLine(minVal * 60_000L + secVal * 1000L + fracMs, cleanText))
                    }
                }
            }
        }
        if (sawTimedOrJson) {
            linesOut.sortBy { it.timeMs }
            return true to linesOut
        }
        return false to emptyList()
    }

    private fun resolveActiveLyricLine(
        mediaKey: String,
        parsed: ParsedLyricInfo?,
        posMs: Long,
        fallbackTitle: String?,
    ): String? {
        val payload = parsed?.rawLyricPayload?.trim()
        if (payload.isNullOrEmpty()) {
            cachedLrcKey = null
            cachedLrcHash = 0
            cachedLrcLines = emptyList()
            cachedIsTimedLrc = false
            return null
        }
        val payloadHash = payload.hashCode()
        if (cachedLrcKey != mediaKey || cachedLrcHash != payloadHash) {
            val (isTimed, lines) = parseLrcTimeline(payload)
            cachedLrcKey = mediaKey
            cachedLrcHash = payloadHash
            cachedIsTimedLrc = isTimed
            cachedLrcLines = lines
        }
        if (cachedIsTimedLrc) {
            val lines = cachedLrcLines
            if (lines.isEmpty()) return null
            // Look slightly ahead (+160ms) so the line enters right on the vocal beat
            val syncMs = posMs + 160L
            var chosen: LrcLine? = null
            for (ln in lines) {
                if (ln.timeMs <= syncMs) {
                    chosen = ln
                } else {
                    break
                }
            }
            return chosen?.text ?: fallbackTitle?.takeIf { it.isNotBlank() } ?: lines.first().text
        }
        // Single-line plain lyric (e.g. LiveNotificationTester or line-by-line providers)
        if (payload.startsWith("{")) return null
        return payload.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    }

    private fun refreshActiveMediaSnapshot() {
        val key = activeMediaKey ?: return
        val data = activeMediaData ?: return
        val pkgContext = createPackageContextSafe(data.packageName)

        val mc = activeMediaController
        val pbState = mc?.playbackState
        val meta = mc?.metadata
        val parsedLyric = parseLyricInfo(meta, mc?.extras)

        val playing =
            pbState?.let {
                it.state == PlaybackState.STATE_PLAYING ||
                    it.state == PlaybackState.STATE_BUFFERING
            } ?: (data.isPlaying == true)

        if (playing) {
            mediaPausedSinceElapsedMs = 0L
        } else if (mediaPausedSinceElapsedMs == 0L) {
            mediaPausedSinceElapsedMs = SystemClock.elapsedRealtime()
        }

        val durationMs =
            max(0L, meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
        val rawPos = pbState?.position ?: 0L
        val posMs =
            if (playing && pbState != null && pbState.lastPositionUpdateTime > 0L) {
                val delta = SystemClock.elapsedRealtime() - pbState.lastPositionUpdateTime
                val speed = if (pbState.playbackSpeed > 0f) pbState.playbackSpeed else 1f
                (rawPos + (delta * speed).toLong()).coerceIn(0L, if (durationMs > 0L) durationMs else Long.MAX_VALUE)
            } else {
                rawPos.coerceAtLeast(0L)
            }

        val songTitle =
            parsedLyric?.songName
                ?: data.song?.toString()?.takeIf { it.isNotBlank() }
                ?: meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: data.app
                ?: "正在播放"
        val artistName =
            parsedLyric?.artist
                ?: data.artist?.toString()?.takeIf { it.isNotBlank() }
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: data.app

        val lyricEnabled = settingsRepository.isLyricEnabledForPackage(data.packageName)
        val wasTimedLrc = cachedIsTimedLrc
        val resolvedLine =
            if (playing && lyricEnabled) {
                resolveActiveLyricLine("media:$key", parsedLyric, posMs, songTitle)
            } else {
                null
            }
        if (playing && lyricEnabled && !wasTimedLrc && cachedIsTimedLrc && cachedLrcLines.isNotEmpty()) {
            // Upgrade polling cadence to 250ms immediately once full LRC timeline arrives!
            ensureMediaProgressPolling(true)
        }

        val nextActiveLyric =
            if (playing && lyricEnabled && !resolvedLine.isNullOrBlank()) {
                ActiveMediaLyric(
                    mediaKey = "media:$key",
                    packageName = data.packageName,
                    lyricText = resolvedLine,
                )
            } else {
                null
            }
        if (activeMediaLyric.value != nextActiveLyric) {
            activeMediaLyric.value = nextActiveLyric
            if (nextActiveLyric == null) {
                lyricCenterKey.value = null
                cancelPeekClock()
            }
        }

        val artBitmap =
            iconToBitmap(data.artwork, pkgContext, 160)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val accent = extractDominantVibrantColor(artBitmap)
        val appIconDrawable = data.appIcon?.loadDrawable(pkgContext)?.mutate()

        val actions = ArrayList<IslandActionData>(3)
        val sem = data.semanticActions
        if (sem != null) {
            sem.prevOrCustom?.let { a ->
                actions.add(
                    IslandActionData(
                        title = a.contentDescription?.toString() ?: "上一曲",
                        icon = a.icon?.constantState?.newDrawable()?.mutate() ?: a.icon,
                        intent = null,
                        runnable = a.action ?: Runnable { mc?.transportControls?.skipToPrevious() },
                        isPrimary = false,
                        isDestructive = false,
                        isPositiveAnswer = false,
                        iconOnly = true,
                    )
                )
            }
            sem.playOrPause?.let { a ->
                actions.add(
                    IslandActionData(
                        title = a.contentDescription?.toString() ?: if (playing) "暂停" else "播放",
                        icon = a.icon?.constantState?.newDrawable()?.mutate() ?: a.icon,
                        intent = null,
                        runnable =
                            a.action
                                ?: Runnable {
                                    if (playing) mc?.transportControls?.pause()
                                    else mc?.transportControls?.play()
                                },
                        isPrimary = true,
                        isDestructive = false,
                        isPositiveAnswer = false,
                        iconOnly = true,
                    )
                )
            }
            sem.nextOrCustom?.let { a ->
                actions.add(
                    IslandActionData(
                        title = a.contentDescription?.toString() ?: "下一曲",
                        icon = a.icon?.constantState?.newDrawable()?.mutate() ?: a.icon,
                        intent = null,
                        runnable = a.action ?: Runnable { mc?.transportControls?.skipToNext() },
                        isPrimary = false,
                        isDestructive = false,
                        isPositiveAnswer = false,
                        iconOnly = true,
                    )
                )
            }
        } else {
            for (na in data.actions.take(3)) {
                actions.add(
                    IslandActionData(
                        title = na.contentDescription?.toString() ?: "",
                        icon = na.icon,
                        intent = na.actionIntent,
                        runnable = null,
                        isPrimary = false,
                        isDestructive = false,
                        isPositiveAnswer = false,
                        iconOnly = true,
                    )
                )
            }
        }

        val mediaItem =
            IslandItem(
                key = "media:$key",
                packageName = data.packageName,
                priority = if (playing) 72 else 45,
                style = IslandTemplateStyle.MEDIA,
                accentColorArgb = accent,
                appName = data.app ?: loadAppLabel(data.packageName),
                title = songTitle,
                subtitle = artistName,
                subText = data.device?.name?.toString(),
                smallIcon = appIconDrawable,
                largeBitmap = artBitmap,
                verificationText = null,
                chipMode = IslandChipMode.WAVEFORM,
                chipText = null,
                mediaInstanceId = data.instanceId,
                isPlaying = playing,
                mediaPositionMs = posMs,
                mediaDurationMs = durationMs,
                deviceName = data.device?.name?.toString(),
                onSeekToMs =
                    if (mc != null && durationMs > 0L) { targetMs ->
                        onUserInteractedInsideExpanded()
                        mc.transportControls.seekTo(targetMs.coerceIn(0L, durationMs))
                    } else {
                        null
                    },
                contentIntent = data.clickIntent ?: mc?.sessionActivity,
                actions = actions,
                updatedAtElapsedMs = mediaItems.value[key]?.updatedAtElapsedMs ?: SystemClock.elapsedRealtime(),
            )
        mediaItems.value = mediaItems.value + (key to mediaItem)
    }

    private fun mapScreenRecordModel(model: ScreenRecordChipModel): IslandItem? {
        return when (model) {
            is ScreenRecordChipModel.DoingNothing -> null
            is ScreenRecordChipModel.Starting -> {
                val secs = max(1L, (model.millisUntilStarted + 500L) / 1000L)
                IslandItem(
                    key = "sys:screen_record",
                    packageName = "com.android.systemui",
                    priority = 96,
                    style = IslandTemplateStyle.SCREEN_RECORD,
                    accentColorArgb = 0xFFFF453A.toInt(),
                    appName = "屏幕录制",
                    title = "屏幕录制即将开始",
                    subtitle = "${secs} 秒后开始录制屏幕",
                    subText = null,
                    smallIcon = null,
                    largeBitmap = null,
                    verificationText = null,
                    chipMode = IslandChipMode.TEXT,
                    chipText = "${secs}s",
                    updatedAtElapsedMs = SystemClock.elapsedRealtime(),
                )
            }

            is ScreenRecordChipModel.Recording -> {
                val prev = screenRecordItem.value
                val startElapsed =
                    if (prev?.style == IslandTemplateStyle.SCREEN_RECORD && prev.chronometerBaseElapsedMs > 0L) {
                        prev.chronometerBaseElapsedMs
                    } else {
                        SystemClock.elapsedRealtime()
                    }
                IslandItem(
                    key = "sys:screen_record",
                    packageName = model.hostPackage ?: "com.android.systemui",
                    priority = 96,
                    style = IslandTemplateStyle.SCREEN_RECORD,
                    accentColorArgb = 0xFFFF453A.toInt(),
                    appName = "屏幕录制",
                    title = "正在录制屏幕",
                    subtitle = "点击状态栏或下拉控制中心可停止录制",
                    subText = null,
                    smallIcon = null,
                    largeBitmap = null,
                    verificationText = null,
                    chipMode = IslandChipMode.CHRONOMETER_UP,
                    chipText = null,
                    chronometerBaseElapsedMs = startElapsed,
                    chronometerCountDown = false,
                    updatedAtElapsedMs = startElapsed,
                )
            }
        }
    }

    // ======================== PER-APP REAL-TIME AUDIO SPECTRUM (FFT) ========================

    private fun updateMonitoredMediaPackage(mediaPkg: String?) {
        val am = audioManager
        if (mediaPkg.isNullOrBlank() || am == null) {
            monitoredMediaUid = -1
            if (playbackCallbackRegistered && am != null) {
                runCatching { am.unregisterAudioPlaybackCallback(audioPlaybackCallback) }
                playbackCallbackRegistered = false
            }
            _audioSpectrumLevels.value = FloatArray(6)
            vizExecutor.execute { updateCandidateSessionsOnVizThread(emptyList()) }
            return
        }

        val targetUid = resolvePackageUidSafe(mediaPkg)
        monitoredMediaUid = targetUid
        if (targetUid <= 0) {
            _audioSpectrumLevels.value = FloatArray(6)
            vizExecutor.execute { updateCandidateSessionsOnVizThread(emptyList()) }
            return
        }

        if (!playbackCallbackRegistered) {
            runCatching { am.registerAudioPlaybackCallback(audioPlaybackCallback, mainHandler) }
            playbackCallbackRegistered = true
        }

        val curConfigs = runCatching { am.activePlaybackConfigurations }.getOrDefault(emptyList())
        val targetSessions = findActiveSessionIdsForUid(targetUid, curConfigs)
        vizExecutor.execute { updateCandidateSessionsOnVizThread(targetSessions) }
    }

    private fun resolvePackageUidSafe(pkg: String): Int {
        return try {
            context.packageManager.getPackageUid(pkg, PackageManager.PackageInfoFlags.of(0))
        } catch (_: Throwable) {
            -1
        }
    }

    /**
     * Strictly locates the active (`PLAYER_STATE_STARTED`) `audioSessionId > 0` belonging ONLY to
     * [targetUid] (the music app displayed on the island). NEVER falls back to session `0` (global
     * phone mix), guaranteeing notifications, games, and other apps never move the island waveform.
     */
    private fun findActiveSessionIdsForUid(
        targetUid: Int,
        configs: List<AudioPlaybackConfiguration>,
    ): List<Int> {
        val mediaSessions = LinkedHashSet<Int>()
        val otherStartedSessions = LinkedHashSet<Int>()
        for (cfg in configs) {
            if (cfg.clientUid != targetUid) continue
            val sid = cfg.sessionId
            if (sid <= 0) continue
            if (cfg.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED) {
                val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_UNKNOWN
                if (usage == AudioAttributes.USAGE_MEDIA ||
                    usage == AudioAttributes.USAGE_UNKNOWN ||
                    usage == AudioAttributes.USAGE_GAME
                ) {
                    mediaSessions.add(sid)
                } else {
                    otherStartedSessions.add(sid)
                }
            }
        }
        return if (mediaSessions.isNotEmpty()) {
            mediaSessions.toList()
        } else {
            otherStartedSessions.toList()
        }
    }

    private fun updateCandidateSessionsOnVizThread(sessions: List<Int>) {
        candidateSessionIds = sessions
        if (sessions.isEmpty()) {
            bindVisualizerToSession(-1)
            return
        }
        // Keep current bound session if it is still STARTED (e.g. Qishui Music pre-buffers the
        // next song in a second silent STARTED AudioTrack; do not jump onto the silent track).
        if (activeVisualizer != null && activeBoundSessionId in sessions) {
            return
        }
        bindVisualizerToSession(sessions.first())
    }

    private fun maybeProbeNextCandidateSessionOnSilence() {
        val candidates = candidateSessionIds
        if (candidates.size <= 1) return
        val cur = activeBoundSessionId
        if (cur <= 0) return
        val now = SystemClock.elapsedRealtime()
        val lastActive = max(boundSessionStartElapsedMs, lastNonZeroFftElapsedMs)
        if (now - lastActive < 650L) return
        val idx = candidates.indexOf(cur)
        val nextSid = candidates[(idx + 1) % candidates.size]
        if (nextSid != cur) {
            vizExecutor.execute {
                val latest = candidateSessionIds
                if (latest.size > 1 && activeBoundSessionId == cur && nextSid in latest) {
                    bindVisualizerToSession(nextSid)
                }
            }
        }
    }

    private fun releaseActiveVisualizerOnVizThread() {
        activeVisualizer?.let { viz ->
            runCatching { viz.enabled = false }
            runCatching { viz.setDataCaptureListener(null, 0, false, false) }
            runCatching { viz.release() }
        }
        activeVisualizer = null
        activeBoundSessionId = -1
    }

    private fun bindVisualizerToSession(sessionId: Int) {
        if (sessionId <= 0) {
            releaseActiveVisualizerOnVizThread()
            _audioSpectrumLevels.value = FloatArray(6)
            return
        }

        if (sessionId == activeBoundSessionId && activeVisualizer != null) {
            return
        }

        releaseActiveVisualizerOnVizThread()

        try {
            val viz = Visualizer(sessionId)
            viz.enabled = false
            val sizeRange = Visualizer.getCaptureSizeRange()
            val capSize = 512.coerceIn(sizeRange[0], sizeRange[1])
            viz.captureSize = capSize
            runCatching { viz.scalingMode = Visualizer.SCALING_MODE_NORMALIZED }

            // Reset & mark warm-seed so Packet #1 seeds rolling baselines instead of flashing 100%!
            needsSpectrumWarmSeed = true
            warmupFrameCount = 0
            ripplePhaseRad = 0f
            runningSpectrumPeak = 52f
            for (i in 0 until 6) {
                bandRollingMean[i] = 0f
                bandRollingPeak[i] = 36f
            }

            val captureRateMilliHz =
                (Visualizer.getMaxCaptureRate() * 3 / 4).coerceIn(14_000, 30_000)

            viz.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int,
                    ) {
                        if (waveform == null || waveform.size < 16) return
                        if (SystemClock.elapsedRealtime() - lastNonZeroFftElapsedMs <= 360L) return
                        processPcmWaveformFallback(waveform)
                    }

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int,
                    ) {
                        if (fft == null || fft.size < 32) return
                        processFftSpectrum(fft)
                    }
                },
                captureRateMilliHz,
                /* waveform = */ true,
                /* fft = */ true,
            )
            viz.enabled = true
            activeVisualizer = viz
            activeBoundSessionId = sessionId
            boundSessionStartElapsedMs = SystemClock.elapsedRealtime()
            lastNonZeroFftElapsedMs = 0L
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to attach Visualizer to app sessionId=$sessionId", t)
            releaseActiveVisualizerOnVizThread()
            _audioSpectrumLevels.value = FloatArray(6)
        }
    }

    /**
     * Apple iOS `SBUISystemAperture` inspired 6-bar fluid equalizer algorithm:
     * 1. 6 octave-spaced musical frequency bands (Bass -> Brilliance) with pink-noise tilt.
     * 2. Logarithmic dB mapping (`-24 dB .. 0 dB` relative to adaptive track reference) + gentle
     *    transient beat lift so bars pulse naturally without harsh full-height spikes or pegging.
     * 3. 3-tap spatial neighbor coupling (`[0.22, 0.56, 0.22]`) + subtle audio-proportional
     *    staggered phase wave so adjacent bars move as a cohesive liquid ribbon rather than
     *    isolated needles (`• | • • • •`).
     * 4. Soft capsule arch envelope `[0.64, 0.84, 0.94, 0.92, 0.80, 0.60]`.
     */
    private fun processFftSpectrum(fft: ByteArray) {
        val halfBins = fft.size / 2
        if (halfBins < 16) return

        val bandStarts = intArrayOf(1, 3, 7, 15, 30, 59)
        val bandEnds =
            intArrayOf(
                2,
                6,
                14,
                min(29, halfBins - 1),
                min(58, halfBins - 1),
                min(105, halfBins - 1),
            )
        val tiltGains = floatArrayOf(1.00f, 1.08f, 1.18f, 1.32f, 1.50f, 1.72f)
        val archContour = floatArrayOf(0.74f, 0.94f, 1.00f, 0.98f, 0.90f, 0.70f)

        val bandRms = FloatArray(6)
        var framePeak = 0f

        for (b in 0 until 6) {
            val s = bandStarts[b].coerceAtMost(halfBins - 1)
            val e = max(s, bandEnds[b].coerceAtMost(halfBins - 1))
            var sumSq = 0f
            var count = 0
            for (k in s..e) {
                val re = fft[2 * k].toInt().toFloat()
                val im = fft[2 * k + 1].toInt().toFloat()
                sumSq += re * re + im * im
                count++
            }
            val rms = (if (count > 0) sqrt(sumSq / count) else 0f) * tiltGains[b]
            val gated = if (rms < 3.4f) 0f else (rms - 3.4f)
            bandRms[b] = gated
            if (gated > framePeak) framePeak = gated
        }

        if (framePeak > 0.05f) {
            lastNonZeroFftElapsedMs = SystemClock.elapsedRealtime()
        } else {
            _audioSpectrumLevels.value = FloatArray(6)
            maybeProbeNextCandidateSessionOnSilence()
            return
        }

        // Cold-start seed on Packet #1 so baselines match the track immediately (zero initial flash!)
        if (needsSpectrumWarmSeed) {
            needsSpectrumWarmSeed = false
            runningSpectrumPeak = max(framePeak * 1.22f, 44f)
            for (b in 0 until 6) {
                bandRollingMean[b] = bandRms[b]
                bandRollingPeak[b] = max(bandRms[b] * 1.30f, 26f)
            }
        }

        warmupFrameCount = (warmupFrameCount + 1).coerceAtMost(10)
        val warmupFade = (warmupFrameCount / 4f).coerceIn(0.32f, 1f)
        ripplePhaseRad = (ripplePhaseRad + 0.42f) % (6.2831855f)

        runningSpectrumPeak =
            if (framePeak > runningSpectrumPeak) {
                runningSpectrumPeak + (framePeak - runningSpectrumPeak) * 0.45f
            } else {
                (runningSpectrumPeak * 0.991f).coerceAtLeast(32f)
            }

        val overallGate = (framePeak / (runningSpectrumPeak * 0.45f).coerceAtLeast(18f)).coerceIn(0f, 1f)
        val livingFloor = 0.07f * overallGate

        val rawBand = FloatArray(6)
        for (b in 0 until 6) {
            val g = bandRms[b]
            bandRollingMean[b] = bandRollingMean[b] * 0.82f + g * 0.18f
            bandRollingPeak[b] =
                if (g > bandRollingPeak[b]) g
                else (bandRollingPeak[b] * 0.989f).coerceAtLeast(20f)

            // Per-band adaptive reference (65% own band peak + 35% global peak) so mid & treble
            // bars dance just as vividly as bass bars, with norm^1.85 downward expansion keeping
            // steady accompaniment low (~15-30%) and beat transients punching up to ~95%!
            val bandRef =
                ((bandRollingPeak[b] * 0.65f + runningSpectrumPeak * 0.35f) * 1.08f)
                    .coerceAtLeast(24f)
            val norm = (g / bandRef).coerceIn(0f, 1f)
            val sustained = norm.pow(1.75f)

            val fluxDelta = (g - bandRollingMean[b] * 0.86f).coerceAtLeast(0f)
            val flux =
                (fluxDelta / (bandRollingPeak[b] * 0.40f).coerceAtLeast(9f)).coerceIn(0f, 1f)

            rawBand[b] = ((livingFloor + sustained * 0.48f + flux * 0.68f) * 1.12f).coerceIn(0f, 1f)
        }

        // Light 3-tap coupling [0.08, 0.84, 0.08] preserves vivid bar-to-bar crests & valleys
        // while keeping adjacent bars organically connected like iOS Dynamic Island.
        val out = FloatArray(6)
        for (b in 0 until 6) {
            val left = rawBand[(b - 1).coerceAtLeast(0)]
            val self = rawBand[b]
            val right = rawBand[(b + 1).coerceAtMost(5)]
            val coupled = left * 0.08f + self * 0.84f + right * 0.08f
            val waveMod = 1.0f + 0.14f * sin(ripplePhaseRad - b * 1.45f)
            out[b] = (coupled * waveMod * archContour[b] * warmupFade).coerceIn(0f, 0.98f)
        }
        _audioSpectrumLevels.value = out
    }

    private fun processPcmWaveformFallback(waveform: ByteArray) {
        val archContour = floatArrayOf(0.64f, 0.84f, 0.94f, 0.92f, 0.80f, 0.60f)
        val segLen = max(1, waveform.size / 6)
        val out = FloatArray(6)
        for (b in 0 until 6) {
            val start = b * segLen
            val end = min(waveform.size, start + segLen)
            var sumSq = 0f
            var count = 0
            for (i in start until end) {
                val centered = (waveform[i].toInt() and 0xFF) - 128
                val d = abs(centered)
                val gated = if (d <= 4) 0f else (d - 4).toFloat()
                sumSq += gated * gated
                count++
            }
            val rms = if (count > 0) sqrt(sumSq / count) else 0f
            val norm = (rms / 68f).coerceIn(0f, 1f)
            out[b] = (norm.pow(1.35f) * archContour[b]).coerceIn(0f, 0.88f)
        }
        if (out.any { it > 0.02f }) {
            lastNonZeroFftElapsedMs = SystemClock.elapsedRealtime()
        } else {
            maybeProbeNextCandidateSessionOnSilence()
        }
        _audioSpectrumLevels.value = out
    }

    // ======================== COLOR & ICON HELPERS ========================

    private fun createPackageContextSafe(pkg: String): Context {
        return try {
            context.createPackageContext(pkg, 0)
        } catch (_: Throwable) {
            context
        }
    }

    private fun loadAppLabel(pkg: String): String {
        return try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            pm.getApplicationLabel(ai).toString()
        } catch (_: Throwable) {
            pkg
        }
    }

    private fun iconToBitmap(icon: Icon?, pkgContext: Context, maxPx: Int): Bitmap? {
        if (icon == null) return null
        return try {
            val d = icon.loadDrawable(pkgContext) ?: return null
            if (d is BitmapDrawable && d.bitmap != null) {
                return d.bitmap
            }
            val w = d.intrinsicWidth.takeIf { it > 0 } ?: maxPx
            val h = d.intrinsicHeight.takeIf { it > 0 } ?: maxPx
            val scale = (maxPx.toFloat() / max(w, h).toFloat()).coerceAtMost(1f)
            val bw = max(1, (w * scale).roundToInt())
            val bh = max(1, (h * scale).roundToInt())
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            d.setBounds(0, 0, bw, bh)
            d.draw(canvas)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun semanticToColor(semanticStyle: Int, fallback: Int): Int {
        return when (semanticStyle) {
            Notification.SEMANTIC_STYLE_SAFE -> 0xFF30D158.toInt()
            Notification.SEMANTIC_STYLE_CAUTION -> 0xFFFFD60A.toInt()
            Notification.SEMANTIC_STYLE_DANGER -> 0xFFFF453A.toInt()
            Notification.SEMANTIC_STYLE_INFO -> 0xFF38BDF8.toInt()
            else -> fallback
        }
    }

    private fun ensureVibrantOnDark(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (hsv[1] > 0.10f) {
            hsv[1] = hsv[1].coerceIn(0.62f, 0.94f)
        }
        hsv[2] = hsv[2].coerceAtLeast(0.88f)
        return Color.HSVToColor(hsv)
    }

    private fun extractAppIconAccentColor(
        packageName: String,
        fallbackColor: Int = 0xFF38BDF8.toInt(),
    ): Int {
        appIconAccentCache.get(packageName)?.let { return it }
        val resolved =
            try {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val size = 48
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(bmp)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(canvas)

                    val buckets = 24
                    val wSum = FloatArray(buckets)
                    val rSum = FloatArray(buckets)
                    val gSum = FloatArray(buckets)
                    val bSum = FloatArray(buckets)
                    val hsv = FloatArray(3)
                    val step = 3 // 16x16 sample grid across 48x48 icon
                    var y = 1
                    while (y < size) {
                        var x = 1
                        while (x < size) {
                            val px = bmp.getPixel(x, y)
                            if (Color.alpha(px) >= 180) {
                                Color.colorToHSV(px, hsv)
                                val sat = hsv[1]
                                val value = hsv[2]
                                if (sat >= 0.18f && value >= 0.15f) {
                                    val bIdx = ((hsv[0] / 15f).toInt()).coerceIn(0, buckets - 1)
                                    val w = 0.4f + sat * 1.6f
                                    wSum[bIdx] += w
                                    rSum[bIdx] += Color.red(px) * w
                                    gSum[bIdx] += Color.green(px) * w
                                    bSum[bIdx] += Color.blue(px) * w
                                }
                            }
                            x += step
                        }
                        y += step
                    }

                    var bestBucket = -1
                    var bestWeight = 1.0f
                    for (i in 0 until buckets) {
                        if (wSum[i] > bestWeight) {
                            bestWeight = wSum[i]
                            bestBucket = i
                        }
                    }

                    if (bestBucket >= 0) {
                        val avgR = (rSum[bestBucket] / wSum[bestBucket]).roundToInt().coerceIn(0, 255)
                        val avgG = (gSum[bestBucket] / wSum[bestBucket]).roundToInt().coerceIn(0, 255)
                        val avgB = (bSum[bestBucket] / wSum[bestBucket]).roundToInt().coerceIn(0, 255)
                        ensureVibrantOnDark(Color.rgb(avgR, avgG, avgB))
                    } else {
                        ensureVibrantOnDark(fallbackColor)
                    }
                } finally {
                    bmp.recycle()
                }
            } catch (_: Throwable) {
                ensureVibrantOnDark(fallbackColor)
            }
        appIconAccentCache.put(packageName, resolved)
        return resolved
    }

    private fun extractDominantVibrantColor(bitmap: Bitmap?): Int {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
            return 0xFFA78BFA.toInt()
        }
        return try {
            var bestColor = 0xFFA78BFA.toInt()
            var bestScore = -1f
            val hsv = FloatArray(3)
            val stepX = max(1, bitmap.width / 6)
            val stepY = max(1, bitmap.height / 6)
            var y = stepY / 2
            while (y < bitmap.height) {
                var x = stepX / 2
                while (x < bitmap.width) {
                    val px = bitmap.getPixel(x, y)
                    if (Color.alpha(px) > 180) {
                        Color.colorToHSV(px, hsv)
                        val score = hsv[1] * 2.2f + hsv[2]
                        if (hsv[2] > 0.22f && score > bestScore) {
                            bestScore = score
                            bestColor = px
                        }
                    }
                    x += stepX
                }
                y += stepY
            }
            ensureVibrantOnDark(bestColor)
        } catch (_: Throwable) {
            0xFFA78BFA.toInt()
        }
    }

    private data class SettingsTuple(
        val enabled: Boolean,
        val musicEnabled: Boolean,
        val lyricEnabled: Boolean,
        val hideInHost: Boolean,
    )

    private data class SysStateTuple(
        val shadeExp: Float,
        val kgOrDoze: Boolean,
        val fgPkg: String?,
        val sbHidden: Boolean,
    )

    private data class FocusUiTuple(
        val expanded: Boolean,
        val mruOrder: List<String>,
        val switchGeneration: Int,
        val closingExpandedItem: IslandItem?,
        val launchingItemKey: String?,
        val launchingExpanded: Boolean,
    )

    companion object {
        private const val TAG = "AviumIslandInteractor"
    }
}

/**
 * Forces newly inflated single-line [TextView] children (notably [com.android.internal.widget.EmphasizedNotificationButton]
 * recreated inside [android.widget.RemoteViews.reapply]) to run `bringTextIntoView()` immediately
 * after `layout()` assigns their final width. Because Jetpack Compose lays out `AndroidView`
 * inside `AndroidComposeView.dispatchDraw()` — AFTER `ViewRootImpl.dispatchOnPreDraw()` has
 * already fired — skipping this causes single-line centered buttons to flash left-aligned for 1
 * frame on every in-place notification update.
 */
internal fun flushTextViewPreDraw(root: View) {
    if (root is TextView) {
        if (root.width > 0 && root.height > 0 && root.layout != null) {
            runCatching { root.onPreDraw() }
        }
    }
    if (root is ViewGroup) {
        for (i in 0 until root.childCount) {
            flushTextViewPreDraw(root.getChildAt(i))
        }
    }
}
