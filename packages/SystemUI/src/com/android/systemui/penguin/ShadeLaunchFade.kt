/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import androidx.compose.runtime.mutableFloatStateOf
import java.util.concurrent.CopyOnWriteArrayList

/**
 * How much of the shade's glass shows while an app launches from the shade. Window blur regions
 * ignore view alpha, so without this the shade's glass stays on screen for a frame or two after
 * the launch, over the app, until the shade window goes away.
 */
object ShadeLaunchFade {
    private val state = mutableFloatStateOf(1f)
    private val listeners = CopyOnWriteArrayList<Runnable>()

    /** 1 normally, 0 from an app launch from the shade until the shade has gone. */
    @JvmStatic
    val alpha: Float
        get() = state.floatValue

    fun set(value: Float) {
        if (state.floatValue == value) return
        state.floatValue = value
        listeners.forEach { it.run() }
    }

    @JvmStatic
    fun addListener(listener: Runnable) {
        listeners += listener
    }

    @JvmStatic
    fun removeListener(listener: Runnable) {
        listeners -= listener
    }
}
