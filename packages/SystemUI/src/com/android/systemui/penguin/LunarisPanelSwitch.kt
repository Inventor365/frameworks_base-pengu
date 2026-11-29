/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import androidx.compose.runtime.getValue
import android.content.res.Resources
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.modifier.ModifierLocalModifierNode
import androidx.compose.ui.modifier.modifierLocalMapOf
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.unit.Constraints
import com.android.systemui.qs.LunarisQsMotion
import kotlin.math.abs

/*
 * Lunaris' Quick Settings <-> notifications panel switch (LunarisQsPanelSwipeController,
 * LunarisQsMotion), taken 1:1 onto the dual shade's overlay switch:
 *  - progress p runs from the notifications (0) to Quick Settings (1);
 *  - each panel slides a full width and fades with smoothstep(p);
 *  - every row also bows sideways by its depth on screen, W * 0.22 * depth * 4p(1 - p);
 *  - on release the switch settles in 180-420 ms, carrying the finger's speed into the curve.
 */

/** Alpha of a panel at [progress] of the switch it is [leaving] or switching to. */
fun lunarisSwitchAlpha(leaving: Boolean, progress: Float): Float =
    LunarisQsMotion.panelSwipeAlpha(progress).let { if (leaving) 1f - it else it }

/** Lunaris' smoothstep fade as a transition easing. */
val LunarisSwitchEasing = Easing { LunarisQsMotion.panelSwipeAlpha(it) }

/**
 * Lunaris' release of a panel switch (LunarisQsPanelSwipeController.settle) as an animation spec:
 * the duration comes from the distance left and the release velocity, and the curve starts at the
 * finger's speed. [fullDistance] is the width of a whole switch, in the animated unit.
 */
class LunarisSettleSpec(
    private val fullDistance: () -> Float = {
        Resources.getSystem().displayMetrics.widthPixels.toFloat()
    }
) : FiniteAnimationSpec<Float> {
    @Suppress("UNCHECKED_CAST")
    override fun <V : AnimationVector> vectorize(
        converter: TwoWayConverter<Float, V>
    ): VectorizedFiniteAnimationSpec<V> = Settle(fullDistance) as VectorizedFiniteAnimationSpec<V>

    override fun equals(other: Any?): Boolean = other is LunarisSettleSpec

    override fun hashCode(): Int = LunarisSettleSpec::class.hashCode()
}

private class Settle(private val fullDistance: () -> Float) :
    VectorizedFiniteAnimationSpec<AnimationVector1D> {

    private fun durationMs(from: Float, to: Float, velocity: Float): Long {
        val distance = to - from
        if (distance == 0f) return 0L
        val width = fullDistance().takeIf { it > 0f } ?: abs(distance)
        // Lunaris works in panel widths: distance as a fraction, velocity in widths per second.
        return LunarisQsMotion.settleDuration(distance / width, velocity / width)
    }

    private fun slope(from: Float, to: Float, velocity: Float, durationMs: Long): Float {
        val distance = to - from
        return if (distance == 0f || durationMs == 0L) 0f
        else velocity * durationMs / (1000f * distance)
    }

    private fun value(playTimeNanos: Long, from: Float, to: Float, velocity: Float): Float {
        val duration = durationMs(from, to, velocity)
        if (duration == 0L) return to
        val fraction = (playTimeNanos / 1_000_000f / duration).coerceIn(0f, 1f)
        val eased =
            LunarisQsMotion.settleInterpolation(fraction, slope(from, to, velocity, duration))
        return from + (to - from) * eased
    }

    override fun getValueFromNanos(
        playTimeNanos: Long,
        initialValue: AnimationVector1D,
        targetValue: AnimationVector1D,
        initialVelocity: AnimationVector1D,
    ): AnimationVector1D =
        AnimationVector1D(
            value(playTimeNanos, initialValue.value, targetValue.value, initialVelocity.value)
        )

    override fun getVelocityFromNanos(
        playTimeNanos: Long,
        initialValue: AnimationVector1D,
        targetValue: AnimationVector1D,
        initialVelocity: AnimationVector1D,
    ): AnimationVector1D {
        val from = initialValue.value
        val to = targetValue.value
        val v = initialVelocity.value
        val duration = durationMs(from, to, v)
        if (duration == 0L || playTimeNanos >= duration * 1_000_000L) return AnimationVector1D(0f)
        val step = 1_000_000L // 1 ms
        val a = value((playTimeNanos - step).coerceAtLeast(0L), from, to, v)
        val b = value(playTimeNanos + step, from, to, v)
        val dt = ((playTimeNanos + step) - (playTimeNanos - step).coerceAtLeast(0L)) / 1e9f
        return AnimationVector1D((b - a) / dt)
    }

    override fun getDurationNanos(
        initialValue: AnimationVector1D,
        targetValue: AnimationVector1D,
        initialVelocity: AnimationVector1D,
    ): Long = durationMs(initialValue.value, targetValue.value, initialVelocity.value) * 1_000_000L
}

/**
 * The state of a running panel switch, for the rows that bow with it. [progress] is -1 when no
 * switch runs; otherwise it goes from the notifications (0) to Quick Settings (1). [fromQs] is
 * whether the switch started on Quick Settings, which sets the side the rows bow towards.
 */
@Stable
class LunarisSwitchArc(
    val progress: () -> Float,
    val fromQs: () -> Boolean,
    val width: () -> Float,
    val rootHeight: () -> Float,
)

val LocalLunarisSwitchArc = staticCompositionLocalOf<LunarisSwitchArc?> { null }

/**
 * Bows this row sideways with a running panel switch, by its depth on screen, as Lunaris does for
 * every notification row and Quick Settings row (LunarisQsMotion.panelRowOffset). A row inside a
 * row that already bows stays put relative to it, so nested blocks move once.
 */
fun Modifier.lunarisSwitchRow(arc: LunarisSwitchArc?): Modifier =
    if (arc == null) this else this then LunarisSwitchRowElement(arc)

private val ModifierLocalLunarisBowed = modifierLocalOf { false }

private data class LunarisSwitchRowElement(val arc: LunarisSwitchArc) :
    ModifierNodeElement<LunarisSwitchRowNode>() {
    override fun create() = LunarisSwitchRowNode(arc)

    override fun update(node: LunarisSwitchRowNode) {
        node.arc = arc
    }
}

private class LunarisSwitchRowNode(var arc: LunarisSwitchArc) :
    Modifier.Node(), LayoutModifierNode, ModifierLocalModifierNode {
    override val providedValues = modifierLocalMapOf(ModifierLocalLunarisBowed to true)

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        val nested = ModifierLocalLunarisBowed.current
        return layout(placeable.width, placeable.height) {
            if (nested) {
                placeable.place(0, 0)
                return@layout
            }
            // Placed, not drawn, at the offset: glass blur regions follow the row's position.
            val progress = arc.progress()
            val x =
                if (progress < 0f) {
                    0f
                } else {
                    val top = coordinates?.positionInRoot()?.y ?: 0f
                    val depth = top / arc.rootHeight().coerceAtLeast(1f)
                    LunarisQsMotion.panelRowOffset(progress, arc.fromQs(), depth, arc.width())
                }
            placeable.place(Math.round(x), 0)
        }
    }
}

/**
 * Lunaris' qsPanelSwipeOverflow: while the panels switch, how far rows may bow past the
 * containers that would clip them (a quarter of the panel width, past the 0.22 W bow).
 */
@androidx.compose.runtime.Composable
fun lunarisSwipeOverflow(): androidx.compose.ui.unit.Dp {
    val arc = LocalLunarisSwitchArc.current ?: return androidx.compose.ui.unit.Dp(0f)
    val swiping by
        androidx.compose.runtime.remember(arc) {
            androidx.compose.runtime.derivedStateOf { arc.progress() >= 0f }
        }
    return if (swiping) {
        with(androidx.compose.ui.platform.LocalDensity.current) { (arc.width() * 0.25f).toDp() }
    } else {
        androidx.compose.ui.unit.Dp(0f)
    }
}
