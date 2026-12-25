/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.hooks

import com.android.systemui.statusbar.chips.ui.viewmodel.OngoingActivityChipViewModel
import dagger.BindsOptionalOf
import dagger.Module
import dagger.multibindings.Multibinds
import javax.inject.Qualifier

@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class ExtraOngoingChips

/**
 * Declares optional extension hook bindings for SystemUI-core.
 * Stock SystemUI resolves all hooks to Optional.empty() / empty sets with zero external deps;
 * vendor SystemUI variants (e.g. AviumSystemUI) bind concrete implementations in their subcomponent.
 */
@Module
interface SysUIHooksModule {

    @BindsOptionalOf
    fun bindAodPolicyHook(): AodPolicyHook

    @BindsOptionalOf
    fun bindKeyguardBlueprintHook(): KeyguardBlueprintHook

    @BindsOptionalOf
    fun bindUdfpsOverlayHook(): UdfpsOverlayHook

    @BindsOptionalOf
    fun bindScrimPolicyHook(): ScrimPolicyHook

    @BindsOptionalOf
    fun bindBurnInProtectionHook(): BurnInProtectionHook

    @BindsOptionalOf
    fun bindNotificationLaunchHook(): NotificationLaunchHook

    @BindsOptionalOf
    fun bindEdgeBackGestureHook(): EdgeBackGestureHook

    @BindsOptionalOf
    fun bindVolumeDialogExtensionHook(): VolumeDialogExtensionHook

    @BindsOptionalOf
    fun bindInternetDialogExtensionHook(): InternetDialogExtensionHook

    @Multibinds
    @ExtraOngoingChips
    fun bindExtraOngoingChips(): Set<@JvmSuppressWildcards OngoingActivityChipViewModel>
}
