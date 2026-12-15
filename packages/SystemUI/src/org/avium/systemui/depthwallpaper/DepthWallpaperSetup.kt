/*
 * Copyright (C) 2025-2026 The AviumUI Project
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

package org.avium.systemui.depthwallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.FileObserver
import android.util.Log
import android.view.Display
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.math.roundToInt

object DepthWallpaperSetup {
    private const val TAG = "DepthWallpaperSetup"
    private const val WALLPAPER_DIR = "/data/system/avium"
    private const val WALLPAPER_FILE = "wallpaper"
    private const val MASK_FILE = "mask"
    private const val WALLPAPER_PATH = "$WALLPAPER_DIR/$WALLPAPER_FILE"

    @Volatile private var lastAppliedMTime: Long = 0
    @Volatile private var lastAppliedSize: Long = -1
    @Volatile private var applying = false
    @Volatile private var pendingMTime: Long = 0
    @Volatile private var pendingForce = false
    @Volatile private var fileObserver: FileObserver? = null
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DepthWallpaperSetup").apply { isDaemon = true }
    }

    fun startWatching(context: Context) {
        if (fileObserver != null) return
        val appContext = context.applicationContext ?: context
        val dir = File(WALLPAPER_DIR)
        if (!dir.isDirectory) return
        synchronized(this) {
            if (fileObserver != null) return
            val observer = object : FileObserver(dir, CLOSE_WRITE or MOVED_TO) {
                override fun onEvent(event: Int, path: String?) {
                    when (path) {
                        WALLPAPER_FILE -> {
                            Log.d(TAG, "Detected depth wallpaper update; applying immediately.")
                            applyIfNeeded(appContext, force = true)
                            notifyListeners()
                        }
                        MASK_FILE -> {
                            Log.d(TAG, "Detected depth mask update; notifying views.")
                            notifyListeners()
                            applyIfNeeded(appContext)
                        }
                    }
                }
            }
            try {
                observer.startWatching()
                fileObserver = observer
            } catch (e: Exception) {
                Log.w(TAG, "Failed to watch $WALLPAPER_DIR", e)
            }
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (listener in listeners) {
            try {
                listener()
            } catch (e: Exception) {
                Log.w(TAG, "Depth wallpaper listener error", e)
            }
        }
    }

    fun onSettingsChanged(context: Context) {
        startWatching(context)
        if (!DepthWallpaperSwitch.isEnabled(context)) {
            synchronized(this) {
                lastAppliedMTime = 0
                lastAppliedSize = -1
            }
            return
        }
        applyIfNeeded(context)
        notifyListeners()
    }

    @JvmOverloads
    fun applyIfNeeded(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext ?: context
        startWatching(appContext)
        if (!DepthWallpaperSwitch.isEnabled(appContext)) {
            synchronized(this) {
                lastAppliedMTime = 0
                lastAppliedSize = -1
            }
            return
        }

        val file = File(WALLPAPER_PATH)
        if (!file.exists() || !file.canRead()) {
            Log.w(TAG, "Wallpaper file not found at $WALLPAPER_PATH")
            return
        }
        val mtime = file.lastModified()
        val fileSize = file.length()
        if (mtime == 0L || fileSize <= 0L) {
            return
        }
        if (!force && mtime == lastAppliedMTime && fileSize == lastAppliedSize) {
            return
        }
        synchronized(this) {
            if (applying) {
                pendingMTime = maxOf(pendingMTime, mtime)
                pendingForce = pendingForce || force
                return
            }
            if (!force && mtime == lastAppliedMTime && fileSize == lastAppliedSize) return
            applying = true
        }
        executor.execute {
            var changedDuringApply = false
            try {
                Log.d(TAG, "Start setting lockscreen wallpaper async...")

                val wm = WallpaperManager.getInstance(appContext)
                // Application Context.getDisplay() throws UnsupportedOperationException on API 30+.
                val display = runCatching { context.display }.getOrNull()
                    ?: appContext.getSystemService(DisplayManager::class.java)
                        ?.getDisplay(Display.DEFAULT_DISPLAY)
                val size = Point()
                if (display == null) {
                    Log.w(TAG, "No display available; delaying wallpaper setup")
                    return@execute
                }
                display.getRealSize(size)
                val width = size.x
                val height = size.y
                if (width <= 0 || height <= 0) {
                    Log.w(TAG, "Invalid display size ${width}x${height}")
                    return@execute
                }
                wm.suggestDesiredDimensions(width, height)

                val startMTime = file.lastModified()
                val startSize = file.length()
                if (startSize <= 0L) {
                    Log.w(TAG, "Wallpaper file is empty; skipping")
                    return@execute
                }

                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                FileInputStream(file).use { stream ->
                    BitmapFactory.decodeStream(stream, null, boundsOpts)
                }
                val cropRect =
                    computeCenterCropRect(boundsOpts.outWidth, boundsOpts.outHeight, width, height)

                FileInputStream(file).use { stream ->
                    wm.setStream(stream, cropRect, true, WallpaperManager.FLAG_LOCK)
                }
                val endMTime = file.lastModified()
                val endSize = file.length()
                if (endMTime != startMTime || endSize != startSize) {
                    changedDuringApply = true
                } else {
                    lastAppliedMTime = endMTime.takeIf { it >= mtime } ?: mtime
                    lastAppliedSize = endSize
                }
                Log.d(TAG, "Async: Lockscreen wallpaper set successfully.")
            } catch (e: Exception) {
                Log.e(TAG, "Async: Failed to set wallpaper", e)
            } finally {
                val retryForce: Boolean
                val retryMTime: Long
                synchronized(this) {
                    applying = false
                    retryForce = pendingForce || changedDuringApply
                    retryMTime = pendingMTime
                    pendingForce = false
                    pendingMTime = 0
                }
                if (retryForce || retryMTime > lastAppliedMTime) {
                    applyIfNeeded(appContext, force = retryForce)
                }
            }
        }
    }

    internal fun computeCenterCropRect(rawW: Int, rawH: Int, screenW: Int, screenH: Int): Rect? {
        if (rawW <= 0 || rawH <= 0 || screenW <= 0 || screenH <= 0) return null
        val scale = maxOf(screenW.toFloat() / rawW, screenH.toFloat() / rawH)
        val cropW = (screenW / scale).roundToInt().coerceIn(1, rawW)
        val cropH = (screenH / scale).roundToInt().coerceIn(1, rawH)
        val left = ((rawW - cropW) / 2).coerceIn(0, rawW - cropW)
        val top = ((rawH - cropH) / 2).coerceIn(0, rawH - cropH)
        return Rect(left, top, left + cropW, top + cropH)
    }
}
