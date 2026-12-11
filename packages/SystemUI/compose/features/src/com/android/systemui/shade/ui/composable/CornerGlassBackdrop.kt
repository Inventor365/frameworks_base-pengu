/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shade.ui.composable

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.penguin.rememberShadeBlur
import com.android.systemui.qs.shared.style.LiquidGlassTune
import com.android.systemui.statusbar.BlurUtils

/**
 * The backdrop of the large-screen corner panel: the screen corner behind the panel is blurred
 * and dimmed, fading out past the panel's start and bottom edges, instead of the whole screen.
 *
 * The blur is a stack of nested regions anchored at the top end corner, each a little more
 * transparent, so together they cover the panel fully and thin out linearly beyond it.
 *
 * @param panel the panel's bounds in the window.
 * @param visibility how far the shade is shown, from 0 to 1.
 */
@Composable
internal fun CornerGlassBackdrop(panel: () -> Rect, visibility: () -> Float) {
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    val blurOn = rememberShadeBlur()
    val blurUtils = BlurUtils.instance
    val intensity = (blurUtils?.blurPercentage ?: 100) / 100f
    val radius =
        if (blurOn) ((blurUtils?.shadeBlurRadius ?: 90f) * intensity).toInt().coerceAtLeast(1)
        else 0
    // Without blur the dim carries the panel's contrast alone. It follows the Liquid Glass dim
    // setting like the other shade dims.
    LiquidGlassTune.generation.value
    val dim =
        when {
            !blurOn -> if (dark) 0.6f else 0.4f
            dark -> 0.22f
            else -> 0.1f
        } * LiquidGlassTune.qsDimScale()
    // Every region is composited over the corner each frame, so a few, eased, keep the fade
    // smooth without the cost of many.
    val ringCount =
        LiquidGlassTune.f("corner_rings", DEFAULT_RINGS).toInt().coerceIn(0, MAX_RINGS)
    val fadeSideways = LiquidGlassTune.f("corner_fade_x", FADE_SIDEWAYS)
    val fadeDown = LiquidGlassTune.f("corner_fade_y", FADE_DOWN)
    val rings = remember(view) { arrayOfNulls<BackgroundBlurDrawable>(MAX_RINGS) }
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(view) { onDispose { rings.forEach { it?.setVisible(false, false) } } }

    Spacer(
        Modifier.fillMaxSize()
            .onGloballyPositioned { placed[0] = it }
            .drawBehind {
                val coordinates = placed[0]
                val alpha = visibility().coerceIn(0f, 1f)
                val bounds = panel()
                if (
                    coordinates == null ||
                        !coordinates.isAttached ||
                        bounds.isEmpty ||
                        alpha < 0.01f
                ) {
                    hide(rings)
                    return@drawBehind
                }
                val local =
                    Rect(
                        coordinates.windowToLocal(bounds.topLeft),
                        coordinates.windowToLocal(bounds.bottomRight),
                    )
                val pad = EDGE_PAD.toPx()
                // The glass grows from the top corner on the panel's side.
                val anchorLeft = local.center.x < size.width / 2f
                // Reach of the glass from that corner, fully covering the panel at the
                // inner edge and gone at the outer edge.
                val innerX = (if (anchorLeft) local.right else size.width - local.left) + pad
                val innerY = local.bottom + pad
                val outerX = (innerX + local.width * fadeSideways).coerceAtMost(size.width)
                val outerY = (innerY + size.height * fadeDown).coerceAtMost(size.height)

                drawDim(
                    anchorLeft,
                    innerX,
                    innerY,
                    outerX,
                    outerY,
                    Color.Black.copy(alpha = (dim * alpha).coerceIn(0f, 1f)),
                )

                if (radius <= 0 || ringCount == 0) {
                    hide(rings)
                    return@drawBehind
                }
                val root = view.viewRootImpl ?: return@drawBehind
                for (k in ringCount until MAX_RINGS) {
                    rings[k]?.let { blur ->
                        blur.setVisible(false, false)
                        drawIntoCanvas { blur.draw(it.nativeCanvas) }
                    }
                }
                for (k in 0 until ringCount) {
                    val t = if (ringCount > 1) k / (ringCount - 1f) else 1f
                    val reachX = outerX + (innerX - outerX) * t
                    val reachY = outerY + (innerY - outerY) * t
                    // Ring k lies inside rings 0..k-1, so its alpha is what takes the coverage
                    // from ring k-1's to ring k's along an eased ramp, which hides the ring edges.
                    val before = 1f - coverage(k - 1, ringCount)
                    val ringAlpha =
                        alpha * if (before <= 0f) 1f else 1f - (1f - coverage(k, ringCount)) / before
                    val blur =
                        rings[k]
                            ?: root.createBackgroundBlurDrawable().also {
                                it.setXfermode(null)
                                rings[k] = it
                            }
                    val corner = minOf(reachX, reachY) * CORNER_FRACTION
                    blur.setVisible(true, false)
                    blur.setColor(0)
                    blur.setBlurRadius(radius)
                    blur.setCornerRadius(
                        0f,
                        0f,
                        if (anchorLeft) 0f else corner,
                        if (anchorLeft) corner else 0f,
                    )
                    blur.setAlpha((ringAlpha * 255).toInt().coerceIn(1, 255))
                    if (anchorLeft) {
                        blur.setBounds(0, 0, reachX.toInt(), reachY.toInt())
                    } else {
                        blur.setBounds(
                            (size.width - reachX).toInt(),
                            0,
                            size.width.toInt(),
                            reachY.toInt(),
                        )
                    }
                    drawIntoCanvas { blur.draw(it.nativeCanvas) }
                }
            }
    )
}

private fun DrawScope.hide(rings: Array<BackgroundBlurDrawable?>) {
    rings.forEach { blur ->
        blur ?: return@forEach
        blur.setVisible(false, false)
        drawIntoCanvas { blur.draw(it.nativeCanvas) }
    }
}

/** An elliptical dim from the top end corner, full up to the inner reach, gone at the outer. */
private fun DrawScope.drawDim(
    anchorLeft: Boolean,
    innerX: Float,
    innerY: Float,
    outerX: Float,
    outerY: Float,
    color: Color,
) {
    if (color.alpha <= 0f || outerY <= 0f) return
    val cornerX = if (anchorLeft) 0f else size.width
    val stretch = outerX / outerY
    val inner = ((innerX / outerX + innerY / outerY) / 2f).coerceIn(0f, 0.99f)
    withTransform({ scale(stretch, 1f, pivot = Offset(cornerX, 0f)) }) {
        val left = if (anchorLeft) 0f else cornerX - outerY
        drawRect(
            brush =
                Brush.radialGradient(
                    0f to color,
                    inner to color,
                    1f to Color.Transparent,
                    center = Offset(cornerX, 0f),
                    radius = outerY,
                ),
            topLeft = Offset(left, 0f),
            size = androidx.compose.ui.geometry.Size(outerY, outerY),
        )
    }
}

/** The glass coverage past ring [k], easing in from the outer edge to full at the inner one. */
private fun coverage(k: Int, rings: Int): Float {
    if (k < 0) return 0f
    val t = ((k + 1f) / rings).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private const val DEFAULT_RINGS = 8f
private const val MAX_RINGS = 32
private val EDGE_PAD = 24.dp
/** How far past the panel's start edge the glass fades out, in panel widths. */
private const val FADE_SIDEWAYS = 0.7f
/** How far past the panel's bottom the glass fades out, in screen heights. */
private const val FADE_DOWN = 0.22f
/** Rounding of each region's bottom start corner, as a fraction of its shorter side. */
private const val CORNER_FRACTION = 0.6f
