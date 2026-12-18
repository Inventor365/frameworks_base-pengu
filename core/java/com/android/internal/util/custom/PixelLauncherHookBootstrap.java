/*
 * Copyright (C) 2026 Project PenguinOS / YukiVerse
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

package com.android.internal.util.custom;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.SystemProperties;
import android.util.Log;

import dalvik.system.PathClassLoader;

import java.io.File;
import java.lang.reflect.Method;

/**
 * In-process ROM-native launcher hook bootstrap for PixelLauncherEnhanced.
 *
 * Supports both Launcher3 (com.android.launcher3) and Pixel Launcher
 * (com.google.android.apps.nexuslauncher). If persist.sys.default_launcher is
 * explicitly configured (0 = Launcher3, 1 = Pixel Launcher), only that active
 * launcher is hooked; otherwise either launcher's main process is hooked.
 *
 * @hide
 */
public final class PixelLauncherHookBootstrap {

    private static final String TAG = "PixelLauncherHook";
    private static final String PIXEL_LAUNCHER_PACKAGE = "com.google.android.apps.nexuslauncher";
    private static final String LAUNCHER3_PACKAGE = "com.android.launcher3";
    private static final String QUICKSWITCH_PROP = "persist.sys.default_launcher";
    private static final String RUNTIME_JAR = "/system_ext/framework/ple-hook-runtime.jar";
    private static final String RUNTIME_ENTRY_CLASS =
            "com.lunaris.ple.runtime.PixelLauncherHookEntry";

    private static volatile boolean sInitialized = false;

    private PixelLauncherHookBootstrap() {
    }

    /**
     * Called from ActivityThread.handleBindApplication() before Application.onCreate().
     */
    public static void maybeInit(
            Context appContext,
            ApplicationInfo targetAppInfo,
            String processName,
            ClassLoader targetClassLoader) {
        if (sInitialized || targetAppInfo == null || targetClassLoader == null) {
            return;
        }
        final String pkg = targetAppInfo.packageName;
        if (pkg == null || !pkg.equals(processName)) {
            return;
        }
        final boolean isSupportedLauncher =
                LAUNCHER3_PACKAGE.equals(pkg) || PIXEL_LAUNCHER_PACKAGE.equals(pkg);
        if (!isSupportedLauncher) {
            return;
        }
        final int selected = SystemProperties.getInt(QUICKSWITCH_PROP, -1);
        if (selected == 1 && !PIXEL_LAUNCHER_PACKAGE.equals(pkg)) {
            return;
        }
        if (selected == 0 && !LAUNCHER3_PACKAGE.equals(pkg)) {
            return;
        }
        sInitialized = true;

        try {
            final File runtimeJar = new File(RUNTIME_JAR);
            if (!runtimeJar.isFile()) {
                Log.w(TAG, "Hook runtime jar missing: " + RUNTIME_JAR);
                return;
            }
            final PathClassLoader runtimeLoader = new PathClassLoader(
                    RUNTIME_JAR, PixelLauncherHookBootstrap.class.getClassLoader());
            final Class<?> entryClass = runtimeLoader.loadClass(RUNTIME_ENTRY_CLASS);
            final Method initMethod = entryClass.getDeclaredMethod(
                    "init",
                    Context.class,
                    ApplicationInfo.class,
                    String.class,
                    ClassLoader.class);
            initMethod.invoke(null, appContext, targetAppInfo, processName, targetClassLoader);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to initialize PixelLauncherEnhanced native hook runtime", t);
        }
    }
}
