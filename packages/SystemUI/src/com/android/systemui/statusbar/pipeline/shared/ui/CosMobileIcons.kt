/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.shared.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue

/**
 * ColorOS 17 style network type label ("4G", "5G++"), shared by the Compose icons and the
 * view-based status bar icon. The signal bars stay stock.
 */

/**
 * The ColorOS label for a RAT drawable as (base, raised suffix), from its resource name so that
 * overlays and the _updated, _default and _6rx variants all map, or null when there is no text
 * form. The top 5G tier Qualcomm reports as UWB is "5G++", as ColorOS shows it.
 */
fun cosNetworkTypeParts(context: Context, resId: Int): Pair<String, String>? {
    val name =
        try {
            context.resources.getResourceEntryName(resId)
        } catch (e: Resources.NotFoundException) {
            return null
        }
    val key =
        name.removePrefix("ic_")
            .removeSuffix("_updated")
            .removeSuffix("_default")
            .removeSuffix("_mobiledata")
            .removeSuffix("_6rx")
    return when (key) {
        "5g_uwb", "5g_plus_plus" -> "5G" to "++"
        "5g_plus" -> "5G" to "+"
        "5g_a" -> "5G" to "A"
        "5g_e" -> "5G" to "E"
        "5g" -> "5G" to ""
        "4g_lte_plus", "4g_plus" -> "4G" to "+"
        "4g_lte", "4g" -> "4G" to ""
        "lte_plus" -> "LTE" to "+"
        "lte" -> "LTE" to ""
        "3g" -> "3G" to ""
        "h_plus" -> "H" to "+"
        "h" -> "H" to ""
        "e" -> "E" to ""
        "g" -> "G" to ""
        "1x" -> "1X" to ""
        else -> null
    }
}

/** Height of the ColorOS icon band the label and bars share, centred in their views. */
const val COS_ICON_BAND_SP = 12.5f
const val COS_LABEL_FONT_SP = 6.5f
const val COS_SUPERSCRIPT_SCALE = 0.8f
const val COS_SUPERSCRIPT_SHIFT = 0.06f

private fun Context.sp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

/**
 * Network type label for the view-based status bar icon. As tall as the type view, with the
 * label at the top of the centred icon band, like ColorOS.
 */
class CosNetworkTypeDrawable(
    private val context: Context,
    private val base: String,
    private val sup: String,
    private val heightSp: Float,
) : Drawable() {
    private var tint: ColorStateList? = null
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = context.sp(COS_LABEL_FONT_SP)
            letterSpacing = -0.02f
        }
    private val supPaint =
        Paint(paint).apply { textSize = context.sp(COS_LABEL_FONT_SP * COS_SUPERSCRIPT_SCALE) }
    private val bounds = Rect()

    override fun getIntrinsicHeight(): Int = Math.round(context.sp(heightSp))

    override fun getIntrinsicWidth(): Int =
        Math.round(
            paint.measureText(base) + (if (sup.isEmpty()) 0f else supPaint.measureText(sup)) +
                context.sp(1.5f)
        )

    override fun draw(canvas: Canvas) {
        val color = tint?.getColorForState(state, tint!!.defaultColor) ?: 0xFFFFFFFF.toInt()
        paint.color = color
        supPaint.color = color
        val box = getBounds()
        val scale = box.height() / intrinsicHeight.toFloat()
        canvas.save()
        canvas.translate(box.left.toFloat(), box.top.toFloat())
        canvas.scale(scale, scale)
        paint.getTextBounds(base, 0, base.length, bounds)
        val bandTop = (intrinsicHeight - context.sp(COS_ICON_BAND_SP)) / 2f
        val baseline = bandTop + bounds.height()
        canvas.drawText(base, 0f, baseline, paint)
        if (sup.isNotEmpty()) {
            canvas.drawText(
                sup,
                paint.measureText(base),
                baseline - paint.textSize * COS_SUPERSCRIPT_SHIFT,
                supPaint,
            )
        }
        canvas.restore()
    }

    override fun setTintList(tint: ColorStateList?) {
        this.tint = tint
        invalidateSelf()
    }

    override fun isStateful(): Boolean = tint?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        invalidateSelf()
        return tint?.isStateful == true
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
