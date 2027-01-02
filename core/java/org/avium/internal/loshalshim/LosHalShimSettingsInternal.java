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

package org.avium.internal.loshalshim;

import android.annotation.NonNull;
import android.annotation.Nullable;

/**
 * Internal {@link com.android.server.LocalServices} bridge allowing framework hooks in
 * {@code services.jar} to read and observe private per-user settings stored inside the
 * {@code com.avium.loshalshim} APEX without exposing custom keys in
 * {@link android.provider.Settings}.
 *
 * @hide
 */
public interface LosHalShimSettingsInternal {

    /**
     * Listener invoked whenever a setting in the LosHalShim private settings store changes.
     */
    interface Listener {
        /**
         * Called after {@code key} has been updated for {@code userId}.
         */
        void onSettingChanged(@NonNull String key, int userId);
    }

    /**
     * Returns the stored string value for {@code key} and {@code userId}, or {@code null} if
     * unset.
     */
    @Nullable
    String getString(@NonNull String key, int userId);

    /**
     * Returns the stored integer value for {@code key} and {@code userId}, or {@code def} if
     * unset or not parseable as an integer.
     */
    int getInt(@NonNull String key, int def, int userId);

    /**
     * Returns the stored float value for {@code key} and {@code userId}, or {@code def} if
     * unset or not parseable as a float.
     */
    float getFloat(@NonNull String key, float def, int userId);

    /**
     * Registers a listener for private store updates.
     */
    void registerListener(@NonNull Listener listener);

    /**
     * Unregisters a previously registered listener.
     */
    void unregisterListener(@NonNull Listener listener);
}
