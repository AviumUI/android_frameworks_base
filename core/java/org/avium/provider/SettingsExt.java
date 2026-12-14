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

        /**
         * Per-user JSON map of clipboard read/write permission policies.
         * @hide
         */
        public static final String AVIUM_CLIPBOARD_RULES =
                "avium_clipboard_rules";

        /**
         * Per-user JSON array of system app package names explicitly managed by clipboard control.
         * @hide
         */
        public static final String AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS =
                "avium_clipboard_managed_system_apps";

        /**
         * Per-user duration in minutes for temporary clipboard allow grants (default 30).
         * @hide
         */
        public static final String AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES =
                "avium_clipboard_temp_duration_minutes";

        /**
         * Per-user flag (1/0) controlling whether clipboard access logs are recorded.
         * @hide
         */
        public static final String AVIUM_CLIPBOARD_LOGGING_ENABLED =
                "avium_clipboard_logging_enabled";
    }
}
