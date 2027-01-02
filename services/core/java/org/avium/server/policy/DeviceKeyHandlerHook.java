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

package org.avium.server.policy;

import android.annotation.NonNull;
import android.content.Context;
import android.content.res.Resources;
import android.text.TextUtils;
import android.util.Log;
import android.util.Slog;
import android.view.KeyEvent;

import com.android.internal.os.DeviceKeyHandler;

import dalvik.system.PathClassLoader;

import org.avium.internal.loshalshim.LosHalShimFrameworkHooks;

import java.io.File;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads and dispatches events to device-specific {@link DeviceKeyHandler} implementations
 * configured via {@code org.avium.loshalshim.res} arrays
 * ({@code config_deviceKeyHandlerLibs} and {@code config_deviceKeyHandlerClasses}).
 *
 * <p>KeyHandler APKs inherit {@code parentLoader} (typically {@code system_server}'s
 * {@code SYSTEMSERVERCLASSPATH}, which already includes {@code service-avium-loshalshim} and its
 * embedded {@code lineageos.*} / {@code org.lineageos.internal.*} compatibility bridge). When
 * {@code parentLoader} does not expose {@code lineageos.providers.LineageSettings}, this hook
 * transparently chains {@code /apex/com.avium.loshalshim/javalib/org.lineageos.platform.jar}
 * so device KeyHandler APKs load cleanly without {@link NoClassDefFoundError}.
 *
 * @hide
 */
public final class DeviceKeyHandlerHook {

    private static final String TAG = "DeviceKeyHandlerHook";
    private static final String CONFIG_KEY_HANDLER_LIBS = "config_deviceKeyHandlerLibs";
    private static final String CONFIG_KEY_HANDLER_CLASSES = "config_deviceKeyHandlerClasses";
    private static final String LINEAGE_COMPAT_PROBE_CLASS =
            "lineageos.providers.LineageSettings";
    private static final String LOS_COMPAT_LIB_PATH =
            "/apex/com.avium.loshalshim/javalib/org.lineageos.platform.jar";

    private final List<DeviceKeyHandler> mDeviceKeyHandlers = new ArrayList<>();

    /**
     * Loads configured device key handlers using the given context and parent class loader.
     */
    public void init(
            @NonNull Context context, @NonNull ClassLoader parentLoader, boolean debugInput) {
        final Resources res = context.getResources();
        final String[] deviceKeyHandlerLibs =
                LosHalShimFrameworkHooks.getStringArray(res, CONFIG_KEY_HANDLER_LIBS);
        final String[] deviceKeyHandlerClasses =
                LosHalShimFrameworkHooks.getStringArray(res, CONFIG_KEY_HANDLER_CLASSES);
        if (deviceKeyHandlerLibs == null || deviceKeyHandlerClasses == null) {
            return;
        }

        if (deviceKeyHandlerLibs.length != deviceKeyHandlerClasses.length) {
            Slog.w(TAG, "Mismatched device key handler config arrays: libs="
                    + deviceKeyHandlerLibs.length + ", classes=" + deviceKeyHandlerClasses.length);
        }

        final boolean appendCompatLib = !hasLineageCompatOnLoader(parentLoader)
                && new File(LOS_COMPAT_LIB_PATH).isFile();

        final int count = Math.min(deviceKeyHandlerLibs.length, deviceKeyHandlerClasses.length);
        for (int i = 0; i < count; i++) {
            final String libPath = deviceKeyHandlerLibs[i];
            final String className = deviceKeyHandlerClasses[i];
            if (TextUtils.isEmpty(libPath) || TextUtils.isEmpty(className)) {
                continue;
            }
            if (!new File(libPath).exists()) {
                Slog.d(TAG, "Skipping missing device key handler lib: " + libPath);
                continue;
            }
            try {
                final String dexPath = appendCompatLib
                        ? libPath + File.pathSeparator + LOS_COMPAT_LIB_PATH
                        : libPath;
                final PathClassLoader loader = new PathClassLoader(dexPath, parentLoader);
                final Class<?> klass = loader.loadClass(className);
                final Constructor<?> constructor = klass.getConstructor(Context.class);
                mDeviceKeyHandlers.add((DeviceKeyHandler) constructor.newInstance(context));
            } catch (Exception e) {
                Slog.w(TAG, "Could not instantiate device key handler "
                        + libPath + " from class " + className, e);
            }
        }
        if (debugInput) {
            Slog.d(TAG, mDeviceKeyHandlers.size() + " device key handlers loaded");
        }
    }

    private static boolean hasLineageCompatOnLoader(@NonNull ClassLoader loader) {
        try {
            Class.forName(LINEAGE_COMPAT_PROBE_CLASS, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Dispatches a key event to all loaded {@link DeviceKeyHandler} instances.
     *
     * @return {@code true} if a handler consumed the event, {@code false} otherwise.
     */
    public boolean dispatchKeyEvent(@NonNull KeyEvent event, boolean debugInput) {
        KeyEvent current = event;
        for (int i = 0, n = mDeviceKeyHandlers.size(); i < n; i++) {
            final DeviceKeyHandler handler = mDeviceKeyHandlers.get(i);
            try {
                if (debugInput) {
                    Log.d(TAG, "Dispatching key event " + current + " to handler " + handler);
                }
                current = handler.handleKeyEvent(current);
                if (current == null) {
                    return true;
                }
            } catch (Exception e) {
                Slog.w(TAG, "Could not dispatch event to device key handler " + handler, e);
            }
        }
        return false;
    }
}
