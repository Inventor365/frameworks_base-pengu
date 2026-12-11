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
import kotlin.math.roundToInt

/**
 * The backdrop of the large-screen corner panel: the screen corner behind the panel is blurred
 * and dimmed, fading out past the panel's start and bottom edges, instead of the whole screen.
 *
 * The blur is one region whose material asks SurfaceFlinger for the corner fade: blurred and
 * dimmed fully behind the panel, easing out to nothing at the region's edges, in a single pass.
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
    val fadeSideways = LiquidGlassTune.f("corner_fade_x", FADE_SIDEWAYS)
    val fadeDown = LiquidGlassTune.f("corner_fade_y", FADE_DOWN)
    val glass = remember(view) { arrayOfNulls<BackgroundBlurDrawable>(1) }
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(view) { onDispose { glass[0]?.setVisible(false, false) } }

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
                    hide(glass)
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
                val root = view.viewRootImpl

                if (radius <= 0 || root == null) {
                    hide(glass)
                    drawDim(
                        anchorLeft,
                        innerX,
                        innerY,
                        outerX,
                        outerY,
                        Color.Black.copy(alpha = (dim * alpha).coerceIn(0f, 1f)),
                    )
                    return@drawBehind
                }
                val blur =
                    glass[0]
                        ?: root.createBackgroundBlurDrawable().also {
                            it.setXfermode(null)
                            glass[0] = it
                        }
                blur.setVisible(true, false)
                blur.setColor(0)
                blur.setBlurRadius(radius)
                blur.setCornerRadius(0f, 0f, 0f, 0f)
                blur.setAlpha((alpha * 255).toInt().coerceIn(1, 255))
                blur.setMaterial(
                    cornerFadeMaterial(!anchorLeft, innerX / outerX, innerY / outerY, dim)
                )
                if (anchorLeft) {
                    blur.setBounds(0, 0, outerX.toInt(), outerY.toInt())
                } else {
                    blur.setBounds(
                        (size.width - outerX).toInt(),
                        0,
                        size.width.toInt(),
                        outerY.toInt(),
                    )
                }
                drawIntoCanvas { blur.draw(it.nativeCanvas) }
            }
    )
}

/**
 * SurfaceFlinger's corner fade material (BlurFilter::kCornerFadeMaterial): the anchor side, the
 * fully covered share of the region on each axis and the dim, packed below 2^24 as the material
 * travels to SurfaceFlinger as a float.
 */
private fun cornerFadeMaterial(
    anchorRight: Boolean,
    innerX: Float,
    innerY: Float,
    dim: Float,
): Int {
    val fx = (innerX.coerceIn(0f, 1f) * 255).roundToInt()
    val fy = (innerY.coerceIn(0f, 1f) * 255).roundToInt()
    val d = (dim.coerceIn(0f, MAX_FADE_DIM) * 50).roundToInt()
    return CORNER_FADE_MATERIAL or (d shl 17) or ((if (anchorRight) 1 else 0) shl 16) or
        (fx shl 8) or fy
}

private fun DrawScope.hide(glass: Array<BackgroundBlurDrawable?>) {
    val blur = glass[0] ?: return
    blur.setVisible(false, false)
    drawIntoCanvas { blur.draw(it.nativeCanvas) }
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

private const val CORNER_FADE_MATERIAL = 0x400000
/** The most the dim can darken, as 5 bits in fiftieths. */
private const val MAX_FADE_DIM = 0.62f
private val EDGE_PAD = 24.dp
/** How far past the panel's start edge the glass fades out, in panel widths. */
private const val FADE_SIDEWAYS = 0.7f
/** How far past the panel's bottom the glass fades out, in screen heights. */
private const val FADE_DOWN = 0.22f
