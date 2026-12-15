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
import android.util.Log
import android.view.View
import android.view.WindowManager
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.avium.systemui.island.domain.AviumIslandInteractor

@SysUISingleton
class AviumIslandCoreStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val mainScope: CoroutineScope,
    private val windowManager: WindowManager,
    private val interactor: AviumIslandInteractor,
    private val rootView: AviumIslandWindowRootView,
) : CoreStartable {

    override fun start() {
        Log.i(TAG, "Starting AviumUI Dynamic Island")
        interactor.attachLaunchTransitionHost(rootView)
        interactor.start()
        rootView.visibility = View.GONE
        rootView.launchOverlayRoot.visibility = View.GONE
        attachWindowIfNeeded()

        mainScope.launch {
            interactor.uiState
                .map { it.isEnabled && (it.primary != null || it.isLaunchingActivity) }
                .distinctUntilChanged()
                .collectLatest { shouldShow ->
                    if (shouldShow) {
                        attachWindowIfNeeded()
                        if (rootView.visibility != View.VISIBLE) {
                            rootView.visibility = View.VISIBLE
                        }
                        if (rootView.launchOverlayRoot.visibility != View.VISIBLE) {
                            rootView.launchOverlayRoot.visibility = View.VISIBLE
                        }
                    } else {
                        AviumIslandStatusBarClearance.updateReservedSpan(0, 0)
                        // Allow collapse-into-cutout spring or launch leash cleanup (500ms) to finish cleanly
                        delay(650L)
                        if (rootView.isAttachedToWindow) {
                            rootView.visibility = View.GONE
                        }
                        if (rootView.launchOverlayRoot.isAttachedToWindow) {
                            rootView.launchOverlayRoot.visibility = View.GONE
                        }
                    }
                }
        }
    }

    private fun attachWindowIfNeeded() {
        if (!rootView.launchOverlayRoot.isAttachedToWindow) {
            try {
                windowManager.addView(
                    rootView.launchOverlayRoot,
                    AviumIslandWindowRootView.createLaunchOverlayLayoutParams(context),
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to attach AviumDynamicIslandLaunch window", t)
            }
        }
        if (!rootView.isAttachedToWindow) {
            try {
                windowManager.addView(
                    rootView,
                    AviumIslandWindowRootView.createWindowLayoutParams(context),
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to attach AviumDynamicIsland window", t)
            }
        }
    }

    companion object {
        private const val TAG = "AviumIslandStartable"
    }
}
