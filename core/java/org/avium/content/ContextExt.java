/*
 * Copyright (C) 2023-2024 The Nameless-AOSP Project
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: (Apache-2.0 OR MIT)
 */

package org.avium.content;

/** @hide */
public class ContextExt {

    private ContextExt() {}

    /**
     * Use with {@link #getSystemService} to retrieve a
     * {@link org.avium.hardware.SensorBlockManager} for managing sensor block state.
     *
     * @hide
     * @see #getSystemService
     * @see org.avium.hardware.SensorBlockManager
     */
    public static final String SENSOR_BLOCK_MANAGER_SERVICE = "sensor_block";

    /**
     * Use with {@link #getSystemService} to retrieve an
     * {@link org.avium.app.AutostartManager} for managing per-app boot autostart rules.
     *
     * @hide
     * @see #getSystemService
     * @see org.avium.app.AutostartManager
     */
    public static final String AUTOSTART_MANAGER_SERVICE = "avium_autostart";

    /**
     * Use with {@link #getSystemService} to retrieve a
     * {@link org.avium.app.ClipboardAccessManager} for managing per-app clipboard
     * read/write permissions and access logs.
     *
     * @hide
     * @see #getSystemService
     * @see org.avium.app.ClipboardAccessManager
     */
    public static final String CLIPBOARD_ACCESS_MANAGER_SERVICE = "avium_clipboard_access";
}
