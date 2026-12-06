/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.systemui.privacy

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.UserHandle
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethod
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.internal.util.PrivacyIndicatorUtils
import com.android.systemui.SysuiTestCase
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class PrivacyIndicatorSystemAppsTest : SysuiTestCase() {
    private val policyContext = mock<Context>()
    private val packageManager = mock<PackageManager>()
    private val application = ApplicationInfo()
    private val uid = UserHandle.getUid(10, 10001)

    @Before
    fun setUp() {
        whenever(policyContext.contentResolver).thenReturn(context.contentResolver)
        whenever(policyContext.packageManager).thenReturn(packageManager)
        whenever(packageManager.getApplicationInfoAsUser("test.app", 0, 10)).thenReturn(application)
        Settings.System.putStringForUser(
            context.contentResolver,
            PrivacyIndicatorUtils.SHOW_SYSTEM_APPS,
            null,
            UserHandle.USER_CURRENT,
        )
    }

    @Test
    fun absentSetting_hidesSystemAppsButKeepsThirdPartyApps() {
        assertThat(PrivacyIndicatorUtils.showSystemApps(policyContext)).isFalse()
        application.flags = ApplicationInfo.FLAG_SYSTEM
        assertThat(isVisible()).isFalse()
        application.flags = 0
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun updatedSystemApp_isHiddenWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        assertThat(isVisible()).isFalse()
    }

    @Test
    fun changingSetting_updatesPolicyWithoutRestart() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        assertThat(isVisible()).isFalse()
        setEnabled(true)
        assertThat(isVisible()).isTrue()
        setEnabled(false)
        assertThat(isVisible()).isFalse()
    }

    @Test
    fun removedPackage_doesNotSuppressRemainingAccess() {
        whenever(packageManager.getApplicationInfoAsUser("test.app", 0, 10))
            .thenThrow(PackageManager.NameNotFoundException())
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun systemTelecomApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        whenever(packageManager.getApplicationInfoAsUser("com.android.server.telecom", 0, 10))
            .thenReturn(application)
        assertThat(
                PrivacyIndicatorUtils.shouldShowApplication(
                    policyContext,
                    "com.android.server.telecom",
                    uid,
                )
            )
            .isTrue()
    }

    @Test
    fun systemDialerApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubActivityMatch { intent ->
            intent.`package` == "test.app" && intent.action == Intent.ACTION_DIAL
        }
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun systemInCallServiceApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        val uiMetadata =
            Bundle().apply { putBoolean(TelecomManager.METADATA_IN_CALL_SERVICE_UI, true) }
        stubServiceMatch(
            permission = Manifest.permission.BIND_INCALL_SERVICE,
            metaData = uiMetadata,
        ) { intent ->
            intent.`package` == "test.app" && intent.action == InCallService.SERVICE_INTERFACE
        }
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun nonUiInCallServiceSystemApp_remainsHiddenWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubServiceMatch(permission = Manifest.permission.BIND_INCALL_SERVICE) { intent ->
            intent.`package` == "test.app" && intent.action == InCallService.SERVICE_INTERFACE
        }
        assertThat(isVisible()).isFalse()
    }

    @Test
    fun systemCameraApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubActivityMatch { intent ->
            intent.`package` == "test.app" && intent.action == MediaStore.ACTION_IMAGE_CAPTURE
        }
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun unexportedCameraActivity_remainsHiddenWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubActivityMatch(exported = false) { intent ->
            intent.`package` == "test.app" && intent.action == MediaStore.ACTION_IMAGE_CAPTURE
        }
        assertThat(isVisible()).isFalse()
    }

    @Test
    fun systemInputMethodApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubServiceMatch(permission = Manifest.permission.BIND_INPUT_METHOD) { intent ->
            intent.`package` == "test.app" && intent.action == InputMethod.SERVICE_INTERFACE
        }
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun serviceWithoutBindInputMethodPermission_remainsHiddenWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubServiceMatch { intent ->
            intent.`package` == "test.app" && intent.action == InputMethod.SERVICE_INTERFACE
        }
        assertThat(isVisible()).isFalse()
    }

    @Test
    fun systemBrowserApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubActivityMatch(handleAllWebDataUri = true) { intent ->
            intent.`package` == "test.app" &&
                intent.action == Intent.ACTION_VIEW &&
                intent.hasCategory(Intent.CATEGORY_BROWSABLE) &&
                intent.scheme == "http"
        }
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun systemBrowserCategoryApp_staysVisibleWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubActivityMatch { intent ->
            intent.`package` == "test.app" &&
                intent.action == Intent.ACTION_MAIN &&
                intent.hasCategory(Intent.CATEGORY_APP_BROWSER)
        }
        assertThat(isVisible()).isTrue()
    }

    @Test
    fun systemAppWithWebDeepLinkOnly_remainsHiddenWhenDisabled() {
        application.flags = ApplicationInfo.FLAG_SYSTEM
        stubActivityMatch(handleAllWebDataUri = false) { intent ->
            intent.`package` == "test.app" &&
                intent.action == Intent.ACTION_VIEW &&
                intent.hasCategory(Intent.CATEGORY_BROWSABLE)
        }
        assertThat(isVisible()).isFalse()
    }

    private fun stubActivityMatch(
        exported: Boolean = true,
        handleAllWebDataUri: Boolean = false,
        predicate: (Intent) -> Boolean,
    ) {
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply { this.exported = exported }
                handleAllWebDataURI = handleAllWebDataUri
            }
        whenever(packageManager.queryIntentActivitiesAsUser(argThat(predicate), any<Int>(), eq(10)))
            .thenReturn(listOf(resolveInfo))
    }

    private fun stubServiceMatch(
        exported: Boolean = true,
        permission: String? = null,
        metaData: Bundle? = null,
        predicate: (Intent) -> Boolean,
    ) {
        val resolveInfo =
            ResolveInfo().apply {
                serviceInfo =
                    ServiceInfo().apply {
                        this.exported = exported
                        this.permission = permission
                        this.metaData = metaData
                    }
            }
        whenever(packageManager.queryIntentServicesAsUser(argThat(predicate), any<Int>(), eq(10)))
            .thenReturn(listOf(resolveInfo))
    }

    private fun isVisible() =
        PrivacyIndicatorUtils.shouldShowApplication(policyContext, "test.app", uid)

    private fun setEnabled(enabled: Boolean) {
        Settings.System.putIntForUser(
            context.contentResolver,
            PrivacyIndicatorUtils.SHOW_SYSTEM_APPS,
            if (enabled) 1 else 0,
            UserHandle.USER_CURRENT,
        )
    }
}
