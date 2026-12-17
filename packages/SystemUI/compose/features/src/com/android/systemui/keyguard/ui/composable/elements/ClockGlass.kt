/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP (glass shader and wallpaper blur)
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.composable.elements

import android.app.ActivityManager
import android.database.ContentObserver
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.android.systemui.keyguard.ui.view.CLOCK_GLASS_CLOCK_ONLY_SETTING
import com.android.systemui.keyguard.ui.view.CLOCK_GLASS_SETTING
import com.android.systemui.keyguard.ui.view.ClockGlassMaterial
import com.android.systemui.keyguard.ui.view.ClockGlassWallpaper

/**
 * Secure setting: fill the lock screen clock with the blurred lock wallpaper, like glass, instead
 * of its colour. Set from the clock colour page of the wallpaper & style picker.
 */
/**
 * Draws this clock as glass over the lock wallpaper while [enabled] and not [dozing]: the clock's
 * own drawing is only the shape, filled with the blurred wallpaper behind it, refracted at the
 * edges and lit along its rim. A wallpaper with no picture to sample (live or built-in) gives
 * the glass its thumbnail or colours instead.
 */
@Composable
fun Modifier.clockGlass(dozing: Boolean): Modifier {
    if (!rememberSecureFlag(CLOCK_GLASS_SETTING)) return this
    return glyphGlass(dozing)
}

/**
 * The clock glass on the date and weather beside or under the clock, unless the glass is set to
 * the time only.
 */
@Composable
fun Modifier.dateWeatherGlass(dozing: Boolean): Modifier {
    if (!rememberSecureFlag(CLOCK_GLASS_SETTING)) return this
    if (rememberSecureFlag(CLOCK_GLASS_CLOCK_ONLY_SETTING)) return this
    return glyphGlass(dozing)
}

@Composable
private fun Modifier.glyphGlass(dozing: Boolean): Modifier {
    val material = rememberClockGlassMaterial() ?: return this
    if (dozing) return this
    val shader = remember(material) { material.newShader() }
    // Lunaris shapes the glass from a softened copy of the digits.
    val soften = with(LocalDensity.current) { GLYPH_SOFTEN.toPx() }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    var scale by remember { mutableStateOf(1f) }
    return onGloballyPositioned {
            val bounds = it.findRootCoordinates().localBoundingBoxOf(it, clipBounds = false)
            origin = bounds.topLeft
            scale = if (it.size.width > 0) bounds.width / it.size.width else 1f
        }
        .graphicsLayer {
            if (origin == Offset.Unspecified || size.width <= 0f || size.height <= 0f) {
                return@graphicsLayer
            }
            // Layer pixels to wallpaper pixels: the layer may be drawn scaled (the fit scale of
            // the large clock), and the wallpaper picture is the screen at a smaller size.
            val k = material.scale
            shader.setFloatUniform("mapX", k * scale, 0f, k * origin.x)
            shader.setFloatUniform("mapY", 0f, k * scale, k * origin.y)
            shader.setFloatUniform("mapW", 0f, 0f, 1f)
            shader.setFloatUniform("glyphSize", size.width, size.height)
            shader.setFloatUniform("glyphOrigin", 0f, 0f)
            // Lunaris' drop shadow: 3 px up and 10 px wide on the screen, whatever the clock scale.
            shader.setFloatUniform("shadowOffset", 0f, -3f / scale)
            shader.setFloatUniform("shadowRadius", 10f / scale, 10f / scale)
            renderEffect =
                RenderEffect.createChainEffect(
                        RenderEffect.createRuntimeShaderEffect(shader, "glyph"),
                        RenderEffect.createBlurEffect(soften, soften, Shader.TileMode.DECAL),
                    )
                    .asComposeRenderEffect()
        }
}

@Composable
private fun rememberSecureFlag(key: String): Boolean {
    val resolver = LocalContext.current.contentResolver
    val read = {
        Settings.Secure.getIntForUser(resolver, key, 0, ActivityManager.getCurrentUser()) != 0
    }
    var enabled by remember(key) { mutableStateOf(read()) }
    DisposableEffect(resolver, key) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    enabled = read()
                }
            }
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(key),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

@Composable
private fun rememberClockGlassMaterial(): ClockGlassMaterial? {
    val context = LocalContext.current
    var material by remember { mutableStateOf(ClockGlassWallpaper.current(context)) }
    DisposableEffect(context) {
        val listener = Runnable { material = ClockGlassWallpaper.current(context) }
        ClockGlassWallpaper.listen(context, listener)
        listener.run()
        onDispose { ClockGlassWallpaper.unlisten(listener) }
    }
    return material
}

/** Lunaris' glyph blur (36, 3.6 px on a ~3x screen). */
private val GLYPH_SOFTEN = 1.2.dp
