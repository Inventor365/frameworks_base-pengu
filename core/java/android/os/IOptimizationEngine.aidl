/*
 * Copyright (C) 2026 The LunarisAOSP Project
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package android.os;

import android.os.Bundle;

/**
 * App compilation controls for Penguin Laboratory (shown through Settings).
 *
 * Every call needs android.permission.MANAGE_DEVICE_OPTIMIZATION.
 *
 * {@hide}
 */
interface IOptimizationEngine {
    /** State plus up to 50 app rows starting at {@code offset}. */
    Bundle getSnapshot(int offset);

    /** Rereads the installed apps, their ART state and recent usage, asynchronously. */
    void refreshApps();

    /** Compiles the apps used recently, choosing the compiler filter from how much each is used. */
    long startAdaptive();

    /** Compiles the given apps with one compiler filter. */
    long startPerApp(in String[] packages, String filter);

    /** Stops the running compilation after the current app. */
    void cancel();
}
