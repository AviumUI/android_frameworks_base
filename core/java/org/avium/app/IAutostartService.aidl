/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.app;

/** @hide */
interface IAutostartService {

    /** Returns whether boot broadcasts are currently blocked for {@code packageName} in {@code userId}. */
    boolean isAutostartBlocked(in String packageName, in int userId);

    /**
     * Updates whether boot broadcasts are blocked for {@code packageName} in {@code userId}.
     * Returns {@code false} if the package is protected/core or cannot be updated.
     */
    boolean setAutostartBlocked(in String packageName, in boolean blocked, in int userId);

    /**
     * Returns {@code true} if {@code packageName} is a system/core/critical package that
     * must always be exempted from autostart blocking to keep the system bootable and usable.
     */
    boolean isPackageProtected(in String packageName, in int userId);

    /** Returns the list of currently blocked package names for {@code userId}. */
    List<String> getBlockedPackages(in int userId);
}
