/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.clocks.glass

/** Percent controls use 100 = 1; optical strengths and widths use 1000 = 1. */
data class ClockGlassStyle(
    val blurRadius: Int = 120,
    val glyphBlur: Int = 36,
    val tintOpacity: Int = 20,
    val refraction: Int = 94,
    val refractionWidth: Int = 30,
    val chromaticAberration: Int = 14,
    val contrast: Int = 147,
    val rimStrength: Int = 260,
    val rimRotation: Int = 141,
    val softRimStrength: Int = 105,
    val softRimWidth: Int = 85,
    val softRimTint: Int = 49,
    val shadowStrength: Int = 35,
    val blackBorder: Boolean = false,
    val blackBorderStrength: Int = 50,
    val separateRefraction: Boolean = false,
    val clockRefraction: Int = 60,
    val clockRefractionWidth: Int = 60,
    val clockRimStrength: Int = 180,
    val rimWidth: Int = 92,
) {
    fun normalized() = copy(
        blurRadius = blurRadius.coerceIn(0, 240), glyphBlur = glyphBlur.coerceIn(0, 1200), tintOpacity = tintOpacity.coerceIn(0, 100),
        refraction = refraction.coerceIn(0, 400), refractionWidth = refractionWidth.coerceIn(10, 200),
        chromaticAberration = chromaticAberration.coerceIn(0, 50), contrast = contrast.coerceIn(100, 200),
        rimStrength = rimStrength.coerceIn(0, 500), rimRotation = rimRotation.coerceIn(0, 360),
        softRimStrength = softRimStrength.coerceIn(0, 300), softRimWidth = softRimWidth.coerceIn(25, 300),
        softRimTint = softRimTint.coerceIn(0, 100), shadowStrength = shadowStrength.coerceIn(0, 200),
        blackBorderStrength = blackBorderStrength.coerceIn(0, 100),
        clockRefraction = clockRefraction.coerceIn(0, 200),
        clockRefractionWidth = clockRefractionWidth.coerceIn(10, 200),
        clockRimStrength = clockRimStrength.coerceIn(0, 400), rimWidth = rimWidth.coerceIn(-100, 300),
    )

    companion object {
        val DATE_DEFAULT = ClockGlassStyle(glyphBlur = 0, tintOpacity = 50, refraction = 60, refractionWidth = 60,
            rimStrength = 100, clockRimStrength = 100, rimWidth = 50, shadowStrength = 0)
    }
}
