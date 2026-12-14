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

package org.avium.systemui.bubbles

import android.Manifest
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.os.UserHandle
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.wm.shell.bubbles.Bubbles
import java.util.Optional
import javax.inject.Inject

/**
 * Bridges {@code org.avium.LAUNCH_BUBBLE} requests from privileged system components
 * (such as AviumSystemUIEX) onto the native AOSP {@link Bubbles} app-bubble API.
 */
@SysUISingleton
class AviumBubbleLaunchController @Inject constructor(
    private val context: Context,
    private val bubblesOptional: Optional<Bubbles>,
) : CoreStartable {

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (ACTION_LAUNCH_BUBBLE != intent.action) return
            val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)
            if (packageName.isNullOrBlank()) {
                Log.w(TAG, "Ignoring LAUNCH_BUBBLE broadcast without package_name")
                return
            }
            val bubbles = bubblesOptional.orElse(null) ?: run {
                Log.w(TAG, "Bubbles unavailable; cannot launch $packageName as bubble")
                return
            }

            val rawUserId = intent.getIntExtra(Intent.EXTRA_USER_HANDLE, UserHandle.USER_CURRENT)
            val userHandle = if (rawUserId == UserHandle.USER_CURRENT || rawUserId < 0) {
                UserHandle.of(ActivityManager.getCurrentUser())
            } else {
                UserHandle.of(rawUserId)
            }

            val launcherApps = context.getSystemService(LauncherApps::class.java)
            val activityInfo = launcherApps?.getActivityList(packageName, userHandle)?.firstOrNull()
            val launchIntent = if (activityInfo != null) {
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    `package` = packageName
                    component = activityInfo.componentName
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
            } else {
                // Fallback for hidden/private profiles where LauncherApps may filter results
                runCatching {
                    context.createContextAsUser(userHandle, 0)
                        .packageManager
                        .getLaunchIntentForPackage(packageName)
                }.getOrNull()?.apply {
                    `package` = packageName
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
            }
            if (launchIntent == null) {
                Log.w(TAG, "No launcher activity for $packageName (user=${userHandle.identifier})")
                return
            }
            bubbles.showAppBubble(launchIntent, userHandle)
        }
    }

    override fun start() {
        if (registered || bubblesOptional.isEmpty) return
        context.registerReceiverForAllUsers(
            receiver,
            IntentFilter(ACTION_LAUNCH_BUBBLE),
            Manifest.permission.MANAGE_ACTIVITY_TASKS,
            null,
            Context.RECEIVER_EXPORTED,
        )
        registered = true
    }

    companion object {
        private const val TAG = "AviumBubbleLaunch"
        private const val ACTION_LAUNCH_BUBBLE = "org.avium.LAUNCH_BUBBLE"
        private const val EXTRA_PACKAGE_NAME = "package_name"
    }
}
