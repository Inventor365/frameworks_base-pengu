/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import android.graphics.drawable.Icon
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The lock screen stack's alpha while folding into the now bar. */
object NowBarStack {
    val alpha = MutableStateFlow(1f)

    data class AmbientPulse(
        val id: Long,
        val icon: Icon?,
        val sender: String?,
        val text: String? = null,
    )

    internal val activeAmbientPulse = MutableStateFlow<AmbientPulse?>(null)
    val ambientPulse = activeAmbientPulse.asStateFlow()

    /** Keys of the notifications in the lock screen pill, in stack order. */
    val pillKeys = MutableStateFlow<List<String>>(emptyList())

    /** Whether the now bar shows the pill's notifications, so the pill itself is hidden. */
    @JvmStatic
    @Volatile
    var foldsPill = false
        private set

    private val pillListeners = CopyOnWriteArrayList<Runnable>()

    /** Called on the main thread. */
    @JvmStatic
    fun updateFoldsPill(folds: Boolean) {
        if (foldsPill == folds) return
        foldsPill = folds
        pillListeners.forEach(Runnable::run)
    }

    @JvmStatic
    fun setPillKeys(keys: List<String>) {
        if (pillKeys.value != keys) pillKeys.value = keys
    }

    /** Runs [listener] on the main thread each time [foldsPill] changes. */
    @JvmStatic
    fun addPillListener(listener: Runnable) {
        pillListeners.add(listener)
    }
}
