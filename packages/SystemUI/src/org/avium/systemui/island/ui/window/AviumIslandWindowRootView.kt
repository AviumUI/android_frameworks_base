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

package org.avium.systemui.island.ui.window

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RenderNode
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.android.compose.theme.PlatformTheme
import com.android.internal.R as InternalR
import com.android.internal.policy.SystemBarUtils
import com.android.systemui.animation.ActivityTransitionAnimator
import com.android.systemui.animation.TransitionAnimator
import com.android.systemui.compose.ComposeInitializer
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.initOnBackPressedDispatcherOwner
import com.android.systemui.res.R as SysUiR
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.scene.ui.view.WindowRootView
import com.android.systemui.shade.ShadeViewController
import com.android.systemui.shade.display.domain.interactor.ShadeExpansionTargetDisplayInteractor
import com.android.systemui.statusbar.phone.CentralSurfaces
import dagger.Lazy
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.avium.systemui.island.domain.AviumIslandInteractor
import org.avium.systemui.island.domain.IslandLaunchTransitionHost
import org.avium.systemui.island.model.CutoutGeometry
import org.avium.systemui.island.model.IslandAnchorEdge
import org.avium.systemui.island.model.IslandLaunchOrigin
import org.avium.systemui.island.ui.compose.AviumDynamicIslandOverlay

@SysUISingleton
class AviumIslandWindowRootView
@Inject
constructor(
    @Application applicationContext: Context,
    private val interactor: AviumIslandInteractor,
    private val windowRootView: Provider<WindowRootView>,
    private val centralSurfaces: Lazy<CentralSurfaces>,
    private val shadeViewController: Lazy<ShadeViewController>,
    private val shadeExpansionTargetDisplayInteractor: Lazy<ShadeExpansionTargetDisplayInteractor>,
) : FrameLayout(applicationContext), IslandLaunchTransitionHost {

    private enum class ShadeForwardState {
        IDLE,
        PENDING,
        FORWARDING,
        LOCKED_TO_ISLAND,
    }

    private val touchSlop = ViewConfiguration.get(applicationContext).scaledTouchSlop.toFloat()
    private val shadeInvocationSplitRatio: Float =
        runCatching {
                applicationContext.resources.getFloat(SysUiR.dimen.config_invocationGestureSplitRatio)
            }
            .getOrDefault(0.5f)
    private var shadeForwardState = ShadeForwardState.IDLE
    private var shadeDownX = 0f
    private var shadeDownY = 0f
    private val cachedShadeEvents = ArrayList<MotionEvent>(8)

    private val currentTouchableRegion = Region()
    private var cutoutGeometryState by mutableStateOf(computeCutoutGeometry())
    private var contentInitialized = false
    private var lastCaptureEnabledLayerId: Int = -1
    private val launchCookieSeq = AtomicInteger(0)
    private val rootLocationOnScreen = IntArray(2)
    private val islandLocationOnScreen = IntArray(2)

    private val composeView =
        ComposeView(context).apply {
            clipChildren = false
            clipToPadding = false
            fitsSystemWindows = false
            layoutParams =
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT,
                )
        }

    /**
     * Dedicated below-status-bar overlay window (TYPE_APPLICATION_OVERLAY, Z=11 < TYPE_STATUS_BAR
     * Z=15, > APPLICATION_LAYER Z=2) that hosts [launchShellView] and receives the reparented
     * opening app window leash during island-to-app launch transitions. Keeping the expanding app
     * below the status bar prevents the status bar from being covered during the 500ms animation
     * and abruptly flashing back in at animation end.
     */
    val launchOverlayRoot: FrameLayout =
        FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            fitsSystemWindows = false
            visibility = View.GONE
            layoutParams =
                ViewGroup.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT,
                )
        }

    /**
     * Frame-synchronized morphing backdrop rendered inside [launchOverlayRoot] right underneath
     * [TransitionAnimator]'s overlay layer and the reparented opening app leash.
     * Bridges the Dynamic Island pill/card seamlessly into the expanding app window and morphs
     * its corner radius smoothly into the physical display corner radius.
     */
    private val launchShellView =
        LaunchMorphShellView(context).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            layoutParams =
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT,
                )
        }

    private val internalInsetsListener =
        ViewTreeObserver.OnComputeInternalInsetsListener { info ->
            ensureVisibleInScreenCapture()
            info.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            info.touchableRegion.set(currentTouchableRegion)
        }

    private fun ensureVisibleInScreenCapture() {
        val sc = viewRootImpl?.surfaceControl ?: return
        if (!sc.isValid) {
            lastCaptureEnabledLayerId = -1
            return
        }
        val layerId = sc.layerId
        if (layerId > 0 && layerId != lastCaptureEnabledLayerId) {
            SurfaceControl.Transaction().setSkipScreenshot(sc, false).apply()
            lastCaptureEnabledLayerId = layerId
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        ensureVisibleInScreenCapture()
        super.dispatchDraw(canvas)
    }

    init {
        clipChildren = false
        clipToPadding = false
        fitsSystemWindows = false
        layoutParams =
            ViewGroup.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
        addView(composeView)
        launchOverlayRoot.addView(launchShellView)
    }

    private fun captureOriginHardwareBitmap(origin: IslandLaunchOrigin): Bitmap? {
        val w = (origin.rightPx - origin.leftPx).coerceAtLeast(1)
        val h = (origin.bottomPx - origin.topPx).coerceAtLeast(1)
        if (w <= 1 || h <= 1 || !isAttachedToWindow || composeView.width <= 0 || composeView.height <= 0) {
            return null
        }
        return try {
            getLocationOnScreen(islandLocationOnScreen)
            val localLeft = origin.leftPx - islandLocationOnScreen[0]
            val localTop = origin.topPx - islandLocationOnScreen[1]
            val node = RenderNode("AviumIslandLaunchSnap")
            node.setPosition(0, 0, w, h)
            val rc = node.beginRecording(w, h)
            try {
                rc.translate(-localLeft.toFloat(), -localTop.toFloat())
                composeView.draw(rc)
            } finally {
                node.endRecording()
            }
            val bmp = HardwareRenderer.createHardwareBitmap(node, w, h)
            node.discardDisplayList()
            bmp
        } catch (t: Throwable) {
            Log.w("AviumIslandRoot", "Failed to capture island origin hardware snapshot", t)
            null
        }
    }

    override fun createLaunchTransitionController(
        origin: IslandLaunchOrigin,
        onWillAnimate: (Boolean) -> Unit,
        onAnimationStart: () -> Unit,
        onAnimationFinishedOrCancelled: () -> Unit,
    ): ActivityTransitionAnimator.Controller? {
        val hostRoot: ViewGroup =
            if (launchOverlayRoot.isAttachedToWindow && launchOverlayRoot.viewRootImpl != null) {
                launchOverlayRoot
            } else if (isAttachedToWindow && viewRootImpl != null) {
                this@AviumIslandWindowRootView
            } else {
                return null
            }
        var pendingSnapshot: Bitmap? = captureOriginHardwareBitmap(origin)
        val cookie =
            if (ActivityTransitionAnimator.shellMigrationEnabled()) {
                ActivityTransitionAnimator.TransitionCookie(
                    "avium_island_launch_${launchCookieSeq.incrementAndGet()}"
                )
            } else {
                null
            }
        return object : ActivityTransitionAnimator.Controller {
            override var transitionContainer: ViewGroup = hostRoot

            override val isLaunching: Boolean = true

            override val isBelowAnimatingWindow: Boolean = false

            override val transitionCookie: ActivityTransitionAnimator.TransitionCookie? = cookie

            override fun createAnimatorState(): TransitionAnimator.State =
                TransitionAnimator.State(
                    top = origin.topPx,
                    bottom = origin.bottomPx,
                    left = origin.leftPx,
                    right = origin.rightPx,
                    topCornerRadius = origin.cornerRadiusPx,
                    bottomCornerRadius = origin.cornerRadiusPx,
                )

            override fun onIntentStarted(willAnimate: Boolean) {
                if (!willAnimate) {
                    pendingSnapshot?.recycle()
                    pendingSnapshot = null
                }
                onWillAnimate(willAnimate)
            }

            override fun onTransitionAnimationStart(isExpandingFullyAbove: Boolean) {
                if (hostRoot.visibility != View.VISIBLE) {
                    hostRoot.visibility = View.VISIBLE
                }
                hostRoot.getLocationOnScreen(rootLocationOnScreen)
                val snap = pendingSnapshot
                pendingSnapshot = null
                launchShellView.startMorph(
                    origin = origin,
                    snapshot = snap,
                    rootOffsetX = rootLocationOnScreen[0],
                    rootOffsetY = rootLocationOnScreen[1],
                )
                onAnimationStart()
            }

            override fun onTransitionAnimationProgress(
                state: TransitionAnimator.State,
                progress: Float,
                linearProgress: Float,
            ) {
                hostRoot.getLocationOnScreen(rootLocationOnScreen)
                launchShellView.updateMorph(
                    state = state,
                    linearProgress = linearProgress,
                    rootOffsetX = rootLocationOnScreen[0],
                    rootOffsetY = rootLocationOnScreen[1],
                )
            }

            override fun onTransitionAnimationEnd(isExpandingFullyAbove: Boolean) {
                pendingSnapshot?.recycle()
                pendingSnapshot = null
                launchShellView.endMorph()
                onAnimationFinishedOrCancelled()
            }

            override fun onTransitionAnimationCancelled(newKeyguardOccludedState: Boolean?) {
                pendingSnapshot?.recycle()
                pendingSnapshot = null
                launchShellView.endMorph()
                onAnimationFinishedOrCancelled()
            }
        }
    }

    override fun forceEndLaunchMorph() {
        post { launchShellView.endMorph() }
    }

    private class LaunchMorphShellView(context: Context) : View(context) {
        private val shellDrawable = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
        private val rimDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(AndroidColor.TRANSPARENT)
        }
        private val radii = FloatArray(8)
        private val curRectF = RectF()
        private val dstRectF = RectF()
        private val clipPath = Path()
        private val snapshotPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimStrokePx = (0.85f * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        private var baseBgColor: Int = AndroidColor.BLACK
        private var snapshotBitmap: Bitmap? = null
        private var originWidthPx: Int = 0
        private var originHeightPx: Int = 0
        private var active: Boolean = false

        fun startMorph(
            origin: IslandLaunchOrigin,
            snapshot: Bitmap?,
            rootOffsetX: Int,
            rootOffsetY: Int,
        ) {
            recycleSnapshot()
            snapshotBitmap = snapshot
            originWidthPx = (origin.rightPx - origin.leftPx).coerceAtLeast(1)
            originHeightPx = (origin.bottomPx - origin.topPx).coerceAtLeast(1)
            baseBgColor = origin.backgroundColorArgb
            shellDrawable.setColor(baseBgColor)
            rimDrawable.setStroke(rimStrokePx, AndroidColor.argb(46, 255, 255, 255))
            applyBoundsAndRadii(
                left = origin.leftPx - rootOffsetX,
                top = origin.topPx - rootOffsetY,
                right = origin.rightPx - rootOffsetX,
                bottom = origin.bottomPx - rootOffsetY,
                topRadius = origin.cornerRadiusPx,
                bottomRadius = origin.cornerRadiusPx,
            )
            active = true
            visibility = VISIBLE
            invalidate()
        }

        fun updateMorph(
            state: TransitionAnimator.State,
            linearProgress: Float,
            rootOffsetX: Int,
            rootOffsetY: Int,
        ) {
            if (!state.visible) {
                if (visibility == VISIBLE) {
                    visibility = INVISIBLE
                }
                return
            }
            val rimAlpha =
                ((1f - (linearProgress / 0.24f).coerceIn(0f, 1f)) * 46f).roundToInt().coerceIn(0, 46)
            rimDrawable.setStroke(rimStrokePx, AndroidColor.argb(rimAlpha, 255, 255, 255))
            applyBoundsAndRadii(
                left = state.left - rootOffsetX,
                top = state.top - rootOffsetY,
                right = state.right - rootOffsetX,
                bottom = state.bottom - rootOffsetY,
                topRadius = state.topCornerRadius,
                bottomRadius = state.bottomCornerRadius,
            )
            active = true
            if (visibility != VISIBLE) {
                visibility = VISIBLE
            }
            invalidate()
        }

        fun endMorph() {
            active = false
            visibility = GONE
            recycleSnapshot()
        }

        private fun recycleSnapshot() {
            val prev = snapshotBitmap
            snapshotBitmap = null
            if (prev != null && !prev.isRecycled) {
                prev.recycle()
            }
        }

        private fun applyBoundsAndRadii(
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            topRadius: Float,
            bottomRadius: Float,
        ) {
            shellDrawable.setBounds(left, top, right, bottom)
            rimDrawable.setBounds(left, top, right, bottom)
            curRectF.set(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
            val tr = topRadius.coerceAtLeast(0f)
            val br = bottomRadius.coerceAtLeast(0f)
            radii[0] = tr
            radii[1] = tr
            radii[2] = tr
            radii[3] = tr
            radii[4] = br
            radii[5] = br
            radii[6] = br
            radii[7] = br
            shellDrawable.cornerRadii = radii
            rimDrawable.cornerRadii = radii
        }

        override fun onDraw(canvas: Canvas) {
            if (!active) return
            shellDrawable.draw(canvas)
            val bmp = snapshotBitmap
            if (bmp != null && !bmp.isRecycled && originWidthPx > 0 && originHeightPx > 0) {
                val widthRatio = curRectF.width() / originWidthPx.toFloat()
                val heightRatio = curRectF.height() / originHeightPx.toFloat()
                val scale = min(widthRatio, heightRatio)
                val dstW = originWidthPx * scale
                val dstH = originHeightPx * scale
                val cx = curRectF.centerX()
                val cy = curRectF.centerY()
                dstRectF.set(cx - dstW * 0.5f, cy - dstH * 0.5f, cx + dstW * 0.5f, cy + dstH * 0.5f)
                clipPath.reset()
                clipPath.addRoundRect(curRectF, radii, Path.Direction.CW)
                val save = canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawBitmap(bmp, null, dstRectF, snapshotPaint)
                canvas.restoreToCount(save)
            }
            rimDrawable.draw(canvas)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ComposeInitializer.onAttachedToWindow(this)
        findViewTreeLifecycleOwner()?.let { owner ->
            initOnBackPressedDispatcherOwner(owner.lifecycle, force = true)
        }
        if (!contentInitialized) {
            contentInitialized = true
            composeView.setContent {
                PlatformTheme(isDarkTheme = true) {
                    AviumDynamicIslandOverlay(
                        interactor = interactor,
                        cutoutGeometry = cutoutGeometryState,
                        onTouchableBoundsChanged = ::updateTouchableRegion,
                    )
                }
            }
        }
        viewTreeObserver.addOnComputeInternalInsetsListener(internalInsetsListener)
        cutoutGeometryState = computeCutoutGeometry()
        post { ensureVisibleInScreenCapture() }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            ensureVisibleInScreenCapture()
            post { ensureVisibleInScreenCapture() }
        } else {
            lastCaptureEnabledLayerId = -1
        }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val updated = computeCutoutGeometry(insets)
        if (updated != cutoutGeometryState) {
            cutoutGeometryState = updated
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onDetachedFromWindow() {
        shadeForwardState = ShadeForwardState.IDLE
        clearCachedShadeEvents()
        viewTreeObserver.removeOnComputeInternalInsetsListener(internalInsetsListener)
        ComposeInitializer.onDetachedFromWindow(this)
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        val updated = computeCutoutGeometry(rootWindowInsets)
        if (updated.displayRotation != cutoutGeometryState.displayRotation ||
            updated.anchorEdge != cutoutGeometryState.anchorEdge
        ) {
            interactor.onDisplayRotationChanged()
        }
        interactor.clearNativeViewCache()
        cutoutGeometryState = updated
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev == null) return false
        if (ev.action == MotionEvent.ACTION_OUTSIDE) {
            if (interactor.uiState.value.isExpanded) {
                interactor.collapseIsland()
            }
            return false
        }

        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            clearCachedShadeEvents()
            val state = interactor.uiState.value
            val canForwardToShade =
                !cutoutGeometryState.isVertical &&
                    !state.isExpanded &&
                    !state.isLaunchingActivity &&
                    runCatching { centralSurfaces.get().commandQueuePanelsEnabled }.getOrDefault(true)
            if (canForwardToShade) {
                shadeForwardState = ShadeForwardState.PENDING
                shadeDownX = ev.x
                shadeDownY = ev.y
                cachedShadeEvents.add(MotionEvent.obtain(ev))
            } else {
                shadeForwardState = ShadeForwardState.IDLE
            }
            return super.dispatchTouchEvent(ev)
        }

        if (shadeForwardState == ShadeForwardState.FORWARDING) {
            dispatchMotionEventToShade(ev)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                shadeForwardState = ShadeForwardState.IDLE
                clearCachedShadeEvents()
            }
            return true
        }

        if (shadeForwardState == ShadeForwardState.PENDING) {
            when (action) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - shadeDownX
                    val dy = ev.y - shadeDownY
                    val absDx = abs(dx)
                    if (dy > touchSlop && dy > absDx * 1.15f) {
                        shadeForwardState = ShadeForwardState.FORWARDING
                        val cancelEv = MotionEvent.obtain(ev)
                        cancelEv.action = MotionEvent.ACTION_CANCEL
                        try {
                            super.dispatchTouchEvent(cancelEv)
                        } finally {
                            cancelEv.recycle()
                        }
                        notifyShadeExpansionIntent(shadeDownX)
                        for (cached in cachedShadeEvents) {
                            dispatchMotionEventToShade(cached)
                        }
                        clearCachedShadeEvents()
                        dispatchMotionEventToShade(ev)
                        return true
                    } else if ((absDx > touchSlop && absDx >= abs(dy)) || dy < -touchSlop) {
                        shadeForwardState = ShadeForwardState.LOCKED_TO_ISLAND
                        clearCachedShadeEvents()
                    } else if (cachedShadeEvents.size < 32) {
                        cachedShadeEvents.add(MotionEvent.obtain(ev))
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    shadeForwardState = ShadeForwardState.IDLE
                    clearCachedShadeEvents()
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            shadeForwardState = ShadeForwardState.IDLE
            clearCachedShadeEvents()
        }

        return super.dispatchTouchEvent(ev)
    }

    private fun notifyShadeExpansionIntent(downX: Float) {
        runCatching {
            val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
            val sbWidth = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            shadeExpansionTargetDisplayInteractor.get().setExpansionIntentFromStatusBarEvent(
                eventX = downX,
                displayId = context.displayId,
                statusBarWidth = sbWidth,
                shadeInvocationSplitRatio = shadeInvocationSplitRatio,
                isRtl = isRtl,
            )
        }
    }

    private fun dispatchMotionEventToShade(ev: MotionEvent) {
        val copy = MotionEvent.obtain(ev)
        try {
            if (SceneContainerFlag.isEnabled) {
                windowRootView.get().dispatchTouchEvent(copy)
            } else {
                val svc = shadeViewController.get()
                if (copy.actionMasked == MotionEvent.ACTION_DOWN) {
                    svc.handleExternalInterceptTouch(copy)
                }
                svc.handleExternalTouch(copy)
            }
        } catch (t: Throwable) {
            Log.w("AviumIslandRoot", "Failed forwarding downward swipe to shade", t)
        } finally {
            copy.recycle()
        }
    }

    private fun clearCachedShadeEvents() {
        for (ev in cachedShadeEvents) {
            ev.recycle()
        }
        cachedShadeEvents.clear()
    }

    private fun updateTouchableRegion(rects: List<Rect>) {
        val next = Region()
        for (r in rects) {
            if (!r.isEmpty) {
                next.op(r, Region.Op.UNION)
            }
        }
        if (next != currentTouchableRegion) {
            currentTouchableRegion.set(next)
            viewRootImpl?.setTouchableRegion(currentTouchableRegion)
            requestLayout()
        }
    }

    private fun resolveScreenCornerRadiusPx(
        insets: WindowInsets?,
        density: Float,
    ): Float {
        val fromInsets =
            (insets ?: rootWindowInsets)
                ?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                ?.radius
                ?.takeIf { it > 0 }
                ?.toFloat()
        if (fromInsets != null) return fromInsets

        val fromDisplay =
            context.display
                ?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                ?.radius
                ?.takeIf { it > 0 }
                ?.toFloat()
        if (fromDisplay != null) return fromDisplay

        val topRes =
            runCatching { context.resources.getDimension(InternalR.dimen.rounded_corner_radius_top) }
                .getOrDefault(0f)
        if (topRes > 0f) return topRes

        val baseRes =
            runCatching { context.resources.getDimension(InternalR.dimen.rounded_corner_radius) }
                .getOrDefault(0f)
        if (baseRes > 0f) return baseRes

        return 28f * density
    }

    private fun computeCutoutGeometry(insets: WindowInsets? = null): CutoutGeometry {
        val dm = context.resources.displayMetrics
        val density = dm.density
        val display = context.display
        val bounds =
            context.getSystemService(WindowManager::class.java)
                ?.currentWindowMetrics
                ?.bounds
        val rawW = (bounds?.width() ?: dm.widthPixels).toFloat()
        val rawH = (bounds?.height() ?: dm.heightPixels).toFloat()
        val rotation = display?.rotation ?: Surface.ROTATION_0
        val isLeftLand = rotation == Surface.ROTATION_90
        val isRightLand = rotation == Surface.ROTATION_270
        val isLand = isLeftLand || isRightLand
        val screenWidth = if (isLand) max(rawW, rawH) else min(rawW, rawH)
        val screenHeight = if (isLand) min(rawW, rawH) else max(rawW, rawH)
        val sbHeight = SystemBarUtils.getStatusBarHeight(context).toFloat()
        val screenCornerRadiusPx = resolveScreenCornerRadiusPx(insets, density)

        val insetsCutout = insets?.displayCutout
        val insetsCutoutMatchesRotation =
            insetsCutout != null &&
                when {
                    isLeftLand -> !insetsCutout.boundingRectLeft.isEmpty
                    isRightLand -> !insetsCutout.boundingRectRight.isEmpty
                    else -> !insetsCutout.boundingRectTop.isEmpty
                }
        val cutout = if (insetsCutoutMatchesRotation) insetsCutout else (display?.cutout ?: insetsCutout)

        if (cutout != null) {
            val pathRect =
                cutout.cutoutPath?.let { p ->
                    RectF().also { p.computeBounds(it, true) }.takeIf { !it.isEmpty }
                }

            // 1. Left Landscape (ROTATION_90): physical camera punch-hole is on the LEFT edge
            if (isLeftLand) {
                if (pathRect != null &&
                    pathRect.width() <= screenWidth * 0.25f &&
                    pathRect.right <= screenWidth * 0.25f &&
                    abs(pathRect.centerY() - screenHeight * 0.5f) <= screenHeight * 0.22f
                ) {
                    return CutoutGeometry(
                        hasCenterTopCutout = true,
                        centerX = pathRect.centerX(),
                        centerY = pathRect.centerY(),
                        holeRect = pathRect,
                        statusBarHeightPx = sbHeight,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        anchorEdge = IslandAnchorEdge.LEFT,
                        displayRotation = rotation,
                    )
                }
                val leftRect = cutout.boundingRectLeft
                if (!leftRect.isEmpty && leftRect.height() <= screenHeight * 0.45f) {
                    val holeSize = leftRect.height().toFloat().coerceIn(18f * density, 28f * density)
                    val cx =
                        if (leftRect.width() > holeSize * 1.15f) leftRect.right - holeSize * 0.5f
                        else leftRect.exactCenterX()
                    val cy = leftRect.exactCenterY()
                    val normalized =
                        RectF(
                            cx - holeSize * 0.5f,
                            cy - holeSize * 0.5f,
                            cx + holeSize * 0.5f,
                            cy + holeSize * 0.5f,
                        )
                    return CutoutGeometry(
                        hasCenterTopCutout = true,
                        centerX = cx,
                        centerY = cy,
                        holeRect = normalized,
                        statusBarHeightPx = sbHeight,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        anchorEdge = IslandAnchorEdge.LEFT,
                        displayRotation = rotation,
                    )
                }
            }

            // 2. Right Landscape (ROTATION_270): physical camera punch-hole is on the RIGHT edge
            if (isRightLand) {
                if (pathRect != null &&
                    pathRect.width() <= screenWidth * 0.25f &&
                    pathRect.left >= screenWidth * 0.75f &&
                    abs(pathRect.centerY() - screenHeight * 0.5f) <= screenHeight * 0.22f
                ) {
                    return CutoutGeometry(
                        hasCenterTopCutout = true,
                        centerX = pathRect.centerX(),
                        centerY = pathRect.centerY(),
                        holeRect = pathRect,
                        statusBarHeightPx = sbHeight,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        anchorEdge = IslandAnchorEdge.RIGHT,
                        displayRotation = rotation,
                    )
                }
                val rightRect = cutout.boundingRectRight
                if (!rightRect.isEmpty && rightRect.height() <= screenHeight * 0.45f) {
                    val holeSize = rightRect.height().toFloat().coerceIn(18f * density, 28f * density)
                    val cx =
                        if (rightRect.width() > holeSize * 1.15f) rightRect.left + holeSize * 0.5f
                        else rightRect.exactCenterX()
                    val cy = rightRect.exactCenterY()
                    val normalized =
                        RectF(
                            cx - holeSize * 0.5f,
                            cy - holeSize * 0.5f,
                            cx + holeSize * 0.5f,
                            cy + holeSize * 0.5f,
                        )
                    return CutoutGeometry(
                        hasCenterTopCutout = true,
                        centerX = cx,
                        centerY = cy,
                        holeRect = normalized,
                        statusBarHeightPx = sbHeight,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        anchorEdge = IslandAnchorEdge.RIGHT,
                        displayRotation = rotation,
                    )
                }
            }

            // 3. Portrait (ROTATION_0): physical camera punch-hole at TOP center
            if (!isLeftLand && !isRightLand) {
                if (pathRect != null &&
                    pathRect.width() <= screenWidth * 0.45f &&
                    pathRect.bottom <= max(sbHeight * 1.6f, 64f * density) &&
                    abs(pathRect.centerX() - screenWidth / 2f) <= screenWidth * 0.14f
                ) {
                    return CutoutGeometry(
                        hasCenterTopCutout = true,
                        centerX = pathRect.centerX(),
                        centerY = pathRect.centerY(),
                        holeRect = pathRect,
                        statusBarHeightPx = sbHeight,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        anchorEdge = IslandAnchorEdge.TOP,
                        displayRotation = rotation,
                    )
                }

                val topRect = cutout.boundingRectTop
                if (!topRect.isEmpty &&
                    topRect.width() <= screenWidth * 0.45f &&
                    abs(topRect.exactCenterX() - screenWidth / 2f) <= screenWidth * 0.14f
                ) {
                    val approxFullBar = topRect.height() >= sbHeight * 0.85f
                    val holeH = if (approxFullBar) topRect.width().toFloat() else topRect.height().toFloat()
                    val cy = if (approxFullBar) sbHeight * 0.54f else topRect.exactCenterY()
                    val cx = topRect.exactCenterX()
                    val normalized =
                        RectF(
                            cx - topRect.width() / 2f,
                            cy - holeH / 2f,
                            cx + topRect.width() / 2f,
                            cy + holeH / 2f,
                        )
                    return CutoutGeometry(
                        hasCenterTopCutout = true,
                        centerX = cx,
                        centerY = cy,
                        holeRect = normalized,
                        statusBarHeightPx = sbHeight,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        anchorEdge = IslandAnchorEdge.TOP,
                        displayRotation = rotation,
                    )
                }
            }
        }

        // Fallback when display reports no bounding cutout (e.g. under-display camera)
        if (isLeftLand || isRightLand) {
            val edge = if (isLeftLand) IslandAnchorEdge.LEFT else IslandAnchorEdge.RIGHT
            val cx = if (isLeftLand) 22.4f * density else (screenWidth - 22.4f * density)
            val cy = screenHeight * 0.5f
            val holeSize = 22f * density
            return CutoutGeometry(
                hasCenterTopCutout = false,
                centerX = cx,
                centerY = cy,
                holeRect = RectF(cx - holeSize * 0.5f, cy - holeSize * 0.5f, cx + holeSize * 0.5f, cy + holeSize * 0.5f),
                statusBarHeightPx = sbHeight,
                screenWidthPx = screenWidth,
                screenHeightPx = screenHeight,
                screenCornerRadiusPx = screenCornerRadiusPx,
                anchorEdge = edge,
                displayRotation = rotation,
            )
        }

        val cx = screenWidth / 2f
        val cy = max(sbHeight * 0.5f, 18f * density)
        return CutoutGeometry(
            hasCenterTopCutout = false,
            centerX = cx,
            centerY = cy,
            holeRect = RectF(cx, cy, cx, cy),
            statusBarHeightPx = sbHeight,
            screenWidthPx = screenWidth,
            screenHeightPx = screenHeight,
            screenCornerRadiusPx = screenCornerRadiusPx,
            anchorEdge = IslandAnchorEdge.TOP,
            displayRotation = rotation,
        )
    }

    companion object {
        fun createWindowLayoutParams(context: Context): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                privateFlags =
                    privateFlags or
                        WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        WindowManager.LayoutParams.PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY or
                        WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION or
                        WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS
                title = "AviumDynamicIsland"
            }
        }

        fun createLaunchOverlayLayoutParams(context: Context): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                privateFlags =
                    privateFlags or
                        WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION or
                        WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS
                title = "AviumDynamicIslandLaunch"
            }
        }
    }
}

/**
 * Bidirectional live status-bar geometry & smooth icon-avoidance bridge:
 * 1. Receives exact live pixel bounds of the Left Clock (`clockRightPx`) and Right Battery
 *    (`batteryLeftPx`) from `StatusBarRoot` / `PhoneStatusBarView` — zero hardcoded ratios.
 * 2. Publishes the Dynamic Island's live occupied horizontal span `[leftPx, rightPx]` so any
 *    individual status-bar icon whose bounds intersect `[leftPx, rightPx]` smoothly fades out
 *    (`170ms`) and fades back in (`250ms` after a `45ms` retraction clearance lead) in place.
 */
object AviumIslandStatusBarClearance {

    data class TerminalBounds(
        val clockRightPx: Int = 0,
        val batteryLeftPx: Int = 0,
    )

    data class ReservedSpan(
        val leftPx: Int = 0,
        val rightPx: Int = 0,
    )

    fun interface Listener {
        fun onReservedSpanChanged(leftPx: Int, rightPx: Int)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    private val _terminalBounds = MutableStateFlow(TerminalBounds())
    val terminalBounds: StateFlow<TerminalBounds> = _terminalBounds.asStateFlow()

    private val _reservedSpan = MutableStateFlow(ReservedSpan())
    val reservedSpan: StateFlow<ReservedSpan> = _reservedSpan.asStateFlow()

    @JvmStatic
    fun getReservedLeftPx(): Int = _reservedSpan.value.leftPx

    @JvmStatic
    fun getReservedRightPx(): Int = _reservedSpan.value.rightPx

    @JvmStatic
    fun updateClockRightPx(rightPx: Int) {
        if (rightPx <= 0) return
        val cur = _terminalBounds.value
        if (cur.clockRightPx != rightPx) {
            _terminalBounds.value = cur.copy(clockRightPx = rightPx)
        }
    }

    @JvmStatic
    fun updateBatteryLeftPx(leftPx: Int) {
        if (leftPx <= 0) return
        val cur = _terminalBounds.value
        if (cur.batteryLeftPx != leftPx) {
            _terminalBounds.value = cur.copy(batteryLeftPx = leftPx)
        }
    }

    @JvmStatic
    fun updateReservedSpan(leftPx: Int, rightPx: Int) {
        val cleanLeft = if (rightPx > leftPx) leftPx.coerceAtLeast(0) else 0
        val cleanRight = if (rightPx > leftPx) rightPx.coerceAtLeast(0) else 0
        val cur = _reservedSpan.value
        if (cleanLeft == cur.leftPx && cleanRight == cur.rightPx) return
        _reservedSpan.value = ReservedSpan(cleanLeft, cleanRight)
        for (listener in listeners) {
            listener.onReservedSpanChanged(cleanLeft, cleanRight)
        }
    }

    @JvmStatic
    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }
}

@Composable
fun Modifier.aviumIslandClearanceFade(): Modifier {
    val span by AviumIslandStatusBarClearance.reservedSpan.collectAsState()
    var iconLeftPx by remember { mutableIntStateOf(0) }
    var iconRightPx by remember { mutableIntStateOf(0) }

    val isOccluded =
        span.rightPx > span.leftPx &&
            iconRightPx > iconLeftPx &&
            iconRightPx > span.leftPx &&
            iconLeftPx < span.rightPx

    val animatedAlpha by
        animateFloatAsState(
            targetValue = if (isOccluded) 0f else 1f,
            animationSpec =
                if (isOccluded) {
                    tween(durationMillis = 170, easing = FastOutSlowInEasing)
                } else {
                    tween(durationMillis = 250, delayMillis = 45, easing = FastOutSlowInEasing)
                },
            label = "islandClearanceIconAlpha",
        )

    return this
        .onGloballyPositioned { coordinates ->
            if (coordinates.isAttached) {
                val bounds = coordinates.boundsInWindow()
                val l = bounds.left.toInt()
                val r = bounds.right.toInt()
                if (iconLeftPx != l) iconLeftPx = l
                if (iconRightPx != r) iconRightPx = r
            }
        }
        .graphicsLayer {
            alpha = animatedAlpha
        }
}
