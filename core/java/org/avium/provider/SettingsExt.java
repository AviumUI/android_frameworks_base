/*
 * Copyright (C) 2023-2024 The Nameless-AOSP Project
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.provider;

/** @hide */
public class SettingsExt {

    private SettingsExt() {}

    public static class System {
        /**
         * Block shake sensors config
         * @hide
         */
        public static final String SHAKE_SENSORS_BLACKLIST_CONFIG = "shake_sensors_blacklist_config";
    }

    public static class Secure {
        /**
         * Per-user JSON map of autostart-blocked packages and their APK signing digests.
         * @hide
         */
        public static final String AVIUM_AUTOSTART_BLOCKED_PACKAGES =
                "avium_autostart_blocked_packages";
    }
}
