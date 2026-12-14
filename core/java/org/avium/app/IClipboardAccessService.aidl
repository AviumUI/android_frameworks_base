/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.avium.app;

/** @hide */
interface IClipboardAccessService {

    /** Returns the active policy mode for (packageName, op) in userId. */
    int getPolicy(in String packageName, in int op, in int userId);

    /** Returns the epoch expiry time (ms) for a temporary allow grant, or 0 if none/expired. */
    long getTemporaryExpiry(in String packageName, in int op, in int userId);

    /**
     * Updates the policy mode for (packageName, op) in userId.
     * When mode is MODE_ALLOW_TEMPORARY and durationMinutes <= 0, uses the user's configured default.
     */
    boolean setPolicy(
            in String packageName,
            in int op,
            in int mode,
            in long durationMinutes,
            in int userId);

    /** Reports that a permission prompt dialog was dismissed without an explicit choice. */
    void reportPromptDismissed(in String packageName, in int op, in int userId);

    /** Returns a JSON object mapping packageName -> {r, rExp, w, wExp} for userId. */
    String getAllRulesJson(in int userId);

    /** Returns true if a system app is currently added to clipboard management for userId. */
    boolean isSystemAppManaged(in String packageName, in int userId);

    /** Adds or removes a system app from clipboard management for userId. */
    boolean setSystemAppManaged(in String packageName, in boolean managed, in int userId);

    /** Returns the list of user-added managed system app package names for userId. */
    List<String> getManagedSystemApps(in int userId);

    /** Returns true if the package is core-exempt and must not be restricted. */
    boolean isCoreExemptPackage(in String packageName, in int userId);

    /** Returns configured temporary allow duration in minutes (default 30). */
    int getTemporaryDurationMinutes(in int userId);

    /** Sets configured temporary allow duration in minutes (clamped to 1..1440). */
    boolean setTemporaryDurationMinutes(in int minutes, in int userId);

    /** Returns true if clipboard access logging is enabled for userId. */
    boolean isLoggingEnabled(in int userId);

    /** Enables or disables clipboard access logging for userId. */
    boolean setLoggingEnabled(in boolean enabled, in int userId);

    /** Returns a JSON array of recent clipboard access logs (newest first) for userId. */
    String getAccessLogsJson(in int userId);

    /** Clears all recorded clipboard access logs for userId. */
    boolean clearAccessLogs(in int userId);
}
