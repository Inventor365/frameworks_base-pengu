/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shade.ui.composable

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.animation.scene.OverlayKey
import com.android.compose.animation.scene.SceneTransitionLayoutState
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.systemui.penguin.CosFeature
import com.android.systemui.penguin.ShadeLaunchFade
import com.android.systemui.penguin.rememberCosFeature
import com.android.systemui.qs.shared.style.LocalGlassBlurAlpha
import com.android.systemui.qs.shared.style.glassBlurRegion
import com.android.systemui.scene.shared.model.Overlays
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private val Shades = setOf<OverlayKey>(Overlays.NotificationsShade, Overlays.QuickSettingsShade)

/** Fades all shade glass out while an app launches from the shade, see [ShadeLaunchFade]. */
@Composable
fun ShadeLaunchFadeEffect(launchingActivity: StateFlow<Boolean>) {
    val launching by launchingActivity.collectAsStateWithLifecycle()
    var suppressed by remember { mutableStateOf(false) }
    LaunchedEffect(launching) {
        if (launching) {
            suppressed = true
        } else if (suppressed) {
            delay(LAUNCH_END_HOLD_MS)
            suppressed = false
        }
    }
    val launchAlpha =
        animateFloatAsState(
            if (suppressed) 0f else 1f,
            animationSpec = tween(durationMillis = LAUNCH_FADE_MS),
            label = "shade glass launch fade",
        )
    LaunchedEffect(launchAlpha) {
        snapshotFlow { launchAlpha.value }.collect { ShadeLaunchFade.set(it) }
    }
    DisposableEffect(Unit) { onDispose { ShadeLaunchFade.set(1f) } }
}

@Composable
fun CosShadeGlass(state: SceneTransitionLayoutState) {
    if (!rememberCosFeature(CosFeature.ShadeLook)) return
    // The large-screen corner panel blurs only the corner behind it.
    if (com.android.systemui.penguin.CornerGlass.active) return
    val dark = isSystemInDarkTheme()
    // The glass region takes the launch fade itself, see glassBlurRegion.
    val visibility = remember(state) { { shadeVisibility(state) } }
    if (!com.android.systemui.penguin.rememberShadeBlur()) {
        // Shade blur off: AOSP's solid panel tone behind both shades, like Lunaris.
        val context = androidx.compose.ui.platform.LocalContext.current
        val solid =
            androidx.compose.ui.graphics.Color(
                com.android.systemui.shade.ui.ShadeColors.shadePanel(
                    context,
                    blurSupported = false,
                    withScrim = false,
                )
            )
        Spacer(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = visibility() * ShadeLaunchFade.alpha }
                .background(solid)
        )
        return
    }
    // This glass blurs the screen in place of the shade window, whose own blur would show through
    // it as the glass fades out.
    DisposableEffect(Unit) {
        com.android.systemui.penguin.CosShadeBackdrop.acquire()
        onDispose { com.android.systemui.penguin.CosShadeBackdrop.release() }
    }
    CompositionLocalProvider(LocalGlassBlurAlpha provides visibility) {
        Spacer(
            Modifier.fillMaxSize()
                .glassBlurRegion(RectangleShape, material = if (dark) 5 else 6)
        )
    }
}

private fun shadeVisibility(state: SceneTransitionLayoutState): Float {
    val transition = state.currentTransition
    if (
        transition is TransitionState.Transition.ReplaceOverlay &&
            transition.fromContent in Shades &&
            transition.toContent in Shades
    ) {
        return 1f
    }
    val shown = state.transitionState.currentOverlays.any { it in Shades }
    return when {
        transition?.toContent in Shades -> leadingBlur(transition!!.progress)
        transition?.fromContent in Shades -> leadingBlur(1f - transition!!.progress)
        shown -> 1f
        else -> 0f
    }.coerceIn(0f, 1f)
}

/** The glass comes in early in the pull and leaves late when closing. */
private fun leadingBlur(shown: Float): Float =
    LinearOutSlowInEasing.transform((shown / BLUR_LEAD).coerceIn(0f, 1f))

private const val BLUR_LEAD = 0.35f

private const val LAUNCH_FADE_MS = 250
// The shade is removed on the frame after the launch ends; wait well past that before the glass
// may come back, which only shows if the launch was cancelled and the shade stayed open.
private const val LAUNCH_END_HOLD_MS = 300L
