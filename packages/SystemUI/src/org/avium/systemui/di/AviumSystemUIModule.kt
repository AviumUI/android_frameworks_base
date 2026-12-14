/*
 *
 * Copyright (C) 2026 The AviumUI Project
 *
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package org.avium.systemui.di

import android.content.Context
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.qs.shared.model.TileCategory
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.qs.tiles.DataSwitchTile
import com.android.systemui.qs.tiles.base.shared.model.QSTileConfig
import com.android.systemui.qs.tiles.base.shared.model.QSTileUIConfig
import com.android.systemui.res.R
import com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import org.avium.systemui.aod.di.AviumAodModule
import org.avium.systemui.bubbles.AviumBubbleLaunchController
import org.avium.systemui.chips.di.AviumChipsModule
import org.avium.systemui.keyguard.AviumMusicLockscreenController
import org.avium.systemui.lockscreen.di.AviumLockscreenModule
import org.avium.systemui.mistouch.di.MistouchModule

@Module(includes = [
    AviumAodModule::class,
    AviumChipsModule::class,
    AviumLockscreenModule::class,
    MistouchModule::class
])
abstract class AviumSystemUIModule {

    @Binds
    @IntoMap
    @StringKey(DataSwitchTile.TILE_SPEC)
    abstract fun bindDataSwitchTile(dataSwitchTile: DataSwitchTile): QSTileImpl<*>

    @Binds
    @IntoMap
    @ClassKey(AviumBubbleLaunchController::class)
    abstract fun bindAviumBubbleLaunchController(
        controller: AviumBubbleLaunchController
    ): CoreStartable

    companion object {
        @Provides
        @IntoMap
        @StringKey(DataSwitchTile.TILE_SPEC)
        fun provideDataSwitchTileConfig(uiEventLogger: QsEventLogger): QSTileConfig =
            QSTileConfig(
                tileSpec = TileSpec.create(DataSwitchTile.TILE_SPEC),
                uiConfig =
                    QSTileUIConfig.Resource(
                        iconRes = R.drawable.ic_qs_data_switch_0,
                        labelRes = R.string.qs_data_switch_label,
                    ),
                instanceId = uiEventLogger.getNewInstanceId(),
                category = TileCategory.CONNECTIVITY,
            )

        @Provides
        @SysUISingleton
        fun provideAviumMusicLockscreenController(
            context: Context,
            statusBarKeyguardViewManagerProvider: Lazy<StatusBarKeyguardViewManager>
        ): AviumMusicLockscreenController {
            return AviumMusicLockscreenController(context, statusBarKeyguardViewManagerProvider)
        }
    }
}
