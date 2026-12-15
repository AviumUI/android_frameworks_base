/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.policy;

import android.view.KeyEvent;

/**
 * Minimal LocalServices SPI allowing the standalone {@code com.avium.loshalshim} APEX
 * to handle off-screen vendor touchscreen gesture key events without coupling
 * {@link PhoneWindowManager} to HAL internals.
 */
public interface LosHalShimKeyHandlerInternal {
    /**
     * @return {@code true} if the off-screen gesture event was consumed and should not
     *         be queued further.
     */
    boolean handleKeyEvent(KeyEvent event);
}
