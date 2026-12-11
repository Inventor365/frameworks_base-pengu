/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether a shade shows as a large-screen corner panel, which blurs only the screen corner behind
 * it, fading out, instead of the whole shade window.
 */
object CornerGlass {
    var active: Boolean by mutableStateOf(false)
        private set

    private val listeners = CopyOnWriteArrayList<Runnable>()

    fun addListener(listener: Runnable) {
        listeners += listener
    }

    private var holders = 0

    /** Marks a shade drawing the corner glass, until [release]; both shades may during a switch. */
    fun acquire() {
        holders++
        update()
    }

    fun release() {
        holders = (holders - 1).coerceAtLeast(0)
        update()
    }

    private fun update() {
        val on = holders > 0
        if (active == on) return
        active = on
        listeners.forEach { it.run() }
    }
}
