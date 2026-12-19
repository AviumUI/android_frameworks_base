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

package org.avium.systemui.lockscreen

import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.view.isVisible
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import com.android.systemui.dagger.SysUISingleton
import org.avium.systemui.lockscreen.util.CustomLockscreenSettings
import javax.inject.Inject

private const val TAG = "AVIUM_LOCKSCREEN"

@SysUISingleton
class NativeLockscreenViewHider @Inject constructor(private val context: Context) {

    private data class HiddenState(
        val visibility: Int,
        val width: Int,
        val height: Int,
        val layoutListener: View.OnLayoutChangeListener,
        val preDrawListener: ViewTreeObserver.OnPreDrawListener,
        val observerRef: WeakReference<ViewTreeObserver>,
    )

    private val hiddenViews = IdentityHashMap<View, HiddenState>()

    fun hideNativeViews(entryView: View) {
        if (!CustomLockscreenSettings.isEnabled()) {
            Log.d(TAG, "Custom lockscreen is disabled, native views will remain visible.")
            return
        }
        entryView.postDelayed({
            if (!CustomLockscreenSettings.isEnabled() || !entryView.isAttachedToWindow) {
                return@postDelayed
            }
            val rootView = entryView.rootView as? ViewGroup ?: return@postDelayed
            val rootId = context.resources.getIdentifier("keyguard_root_view", "id", "com.android.systemui")
            if (rootView.id != rootId) {
                 Log.w(TAG, "Could not find keyguard_root_view.")
            }

            Log.d(TAG, "Hiding native lockscreen clock views...")
            listOf(
                "bc_smartspace_view",
                "date_smartspace_view",
                "date_smartspace_view_large",
                "weather_smartspace_view",
                "weather_smartspace_view_large",
                "lockscreen_clock_view",
                "lockscreen_clock_view_large",
                "keyguard_slice_view"
            ).map { resourceName ->
                val resourceId = context.resources.getIdentifier(resourceName, "id", "com.android.systemui")
                if (resourceId != 0) {
                    rootView.findViewById<View?>(resourceId)
                } else {
                    Log.w(TAG, "Resource not found for name: $resourceName")
                    null
                }
            }.forEach { view ->
                view?.hideView()
            }
        }, 100)
    }

    fun restoreNativeViews(entryView: View) {
        // Restore tracked instances even if the clock has already been detached/reparented.
        hiddenViews.keys.toList().forEach { it.restoreView() }
    }

    private fun View?.hideView() {
        if (this == null) return

        if (hiddenViews.containsKey(this)) return

        val originalParams = layoutParams
        val originalVisibility = visibility
        val originalWidth = originalParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT
        val originalHeight = originalParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT

        fun makeInvisible() {
            if (isVisible) {
                visibility = View.INVISIBLE
            }
        }

        fun makeSizeZero() {
            val params = layoutParams
            if (params != null && (params.height != 0 || params.width != 0)) {
                params.height = 0
                params.width = 0
                layoutParams = params
            }
        }

        makeSizeZero()
        makeInvisible()

        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            makeSizeZero()
            makeInvisible()
        }
        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            makeSizeZero()
            makeInvisible()
            true
        }
        addOnLayoutChangeListener(layoutListener)
        val observer = viewTreeObserver?.takeIf { it.isAlive }
        observer?.addOnPreDrawListener(preDrawListener)
        hiddenViews[this] = HiddenState(
            originalVisibility,
            originalWidth,
            originalHeight,
            layoutListener,
            preDrawListener,
            WeakReference(observer),
        )
        Log.d(TAG, "View ${this.id} hidden.")
    }

    private fun View?.restoreView() {
        if (this == null) return
        val state = hiddenViews.remove(this) ?: return
        removeOnLayoutChangeListener(state.layoutListener)
        val storedObserver = state.observerRef.get()
        if (storedObserver != null && storedObserver.isAlive) {
            storedObserver.removeOnPreDrawListener(state.preDrawListener)
        }
        val currentObserver = viewTreeObserver
        if (currentObserver != null && currentObserver.isAlive && currentObserver !== storedObserver) {
            currentObserver.removeOnPreDrawListener(state.preDrawListener)
        }
        layoutParams = layoutParams?.also {
            it.width = state.width
            it.height = state.height
        }
        visibility = state.visibility
    }
}
