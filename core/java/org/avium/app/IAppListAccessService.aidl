/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.app;

/** @hide */
interface IAppListAccessService {

    /** Returns the active app-list policy mode for packageName in userId. */
    int getPolicy(in String packageName, in int userId);

    /** Updates the app-list policy mode for packageName in userId. */
    boolean setPolicy(in String packageName, in int mode, in int userId);

    /** Returns a JSON object mapping packageName -> mode for userId. */
    String getAllRulesJson(in int userId);

    /** Returns true if packageName is core-exempt from app-list filtering. */
    boolean isCoreExemptPackage(in String packageName, in int userId);

    /** Returns true if app-list access logging is enabled for userId. */
    boolean isLoggingEnabled(in int userId);

    /** Enables or disables app-list access logging for userId. */
    boolean setLoggingEnabled(in boolean enabled, in int userId);

    /** Returns a JSON array of recent app-list access logs (newest first) for userId. */
    String getAccessLogsJson(in int userId);

    /** Returns a JSON array of packages that attempted bulk app-list reads for userId. */
    String getAttemptedPackagesJson(in int userId);

    /** Clears all recorded app-list access logs and attempt counters for userId. */
    boolean clearAccessLogs(in int userId);

    /** Returns true if LineageOS infrastructure hiding is enabled for third-party apps. */
    boolean isLineageHideEnabled();

    /** Enables or disables LineageOS infrastructure hiding for third-party apps. */
    boolean setLineageHideEnabled(in boolean enabled);

    /** Returns true if installed app-list access control is enabled for third-party apps. */
    boolean isEnabled();

    /** Enables or disables installed app-list access control for third-party apps. */
    boolean setEnabled(in boolean enabled);
}
