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

        /**
         * Per-user JSON map of app-list access control policies.
         * @hide
         */
        public static final String AVIUM_APPLIST_RULES =
                "avium_applist_rules";

        /**
         * Per-user flag (1/0) controlling whether bulk app-list read attempts are logged.
         * @hide
         */
        public static final String AVIUM_APPLIST_LOGGING_ENABLED =
                "avium_applist_logging_enabled";

        /**
         * System-user flag (1/0) controlling whether installed app-list access control is
         * enabled for third-party apps.
         * @hide
         */
        public static final String AVIUM_APP_LIST_ACCESS_ENABLED =
                "avium_app_list_access_enabled";

        /**
         * System-user flag (1/0) controlling whether LineageOS infrastructure is hidden
         * from third-party apps.
         * @hide
         */
        public static final String AVIUM_LINEAGE_HIDE_ENABLED =
                "avium_lineage_hide_enabled";
    }
}
