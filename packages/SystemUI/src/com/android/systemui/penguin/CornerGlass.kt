/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.CopyOnWriteArrayList

/** A shade glass that blurs what lies behind it itself, in place of the shade window's blur. */
open class OwnBackdropGlass {
    var active: Boolean by mutableStateOf(false)
        private set

    private val listeners = CopyOnWriteArrayList<Runnable>()

    fun addListener(listener: Runnable) {
        listeners += listener
    }

    private var holders = 0

    /** Marks a shade drawing this glass, until [release]; both shades may during a switch. */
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

/**
 * Whether a shade shows as a large-screen corner panel, which blurs only the screen corner behind
 * it, fading out, instead of the whole shade window.
 */
object CornerGlass : OwnBackdropGlass()

/**
 * Whether the COS shade glass covers the screen. It fades out late as the shade closes, so a window
 * blur under it would show through in the window's own Liquid Glass tone and pop off at the end.
 */
object CosShadeBackdrop : OwnBackdropGlass()
