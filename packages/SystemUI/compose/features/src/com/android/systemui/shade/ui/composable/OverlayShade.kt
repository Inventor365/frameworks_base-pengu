/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.shade.ui.composable

import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import android.annotation.SuppressLint
import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.overscroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.LowestZIndexContentPicker
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.modifiers.thenIf
import com.android.mechanics.behavior.VerticalExpandContainerSpec
import com.android.mechanics.behavior.verticalExpandContainerBackground
import com.android.mechanics.compose.modifier.motionDriver
import com.android.systemui.penguin.CosFeature
import com.android.systemui.penguin.CosShadeSwitch
import com.android.systemui.penguin.LocalLunarisSwitchArc
import com.android.systemui.penguin.LunarisSwitchArc
import com.android.systemui.penguin.rememberCosFeature
import com.android.systemui.qs.shared.style.glassBlurRegion
import com.android.systemui.qs.ui.composable.TileRevealFlag
import com.android.systemui.res.R
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.ui.composable.LocalSceneContainerPreloadedResources
import com.android.systemui.shade.ui.ShadeColors.shadePanel
import com.android.systemui.shade.ui.ShadeColors.shadePanelScrimBehind
import com.android.systemui.shade.ui.composable.OverlayShade.Colors
import com.android.systemui.shade.ui.composable.OverlayShade.Dimensions
import com.android.systemui.shade.ui.composable.OverlayShade.rememberShadeExpansionMotion
import kotlin.math.min
import kotlinx.coroutines.flow.onCompletion

/** Renders a lightweight shade UI container, as an overlay. */
@Composable
fun ContentScope.OverlayShade(
    panelElement: ElementKey,
    alignmentOnWideScreens: Alignment.Horizontal,
    statusBarHeightPx: Int,
    enableTransparency: Boolean,
    onScrimClicked: () -> Unit,
    modifier: Modifier = Modifier,
    /** Tone of a COS panel when the shade does not blur, over the solid backdrop. */
    solidTone: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Transparent,
    onBackgroundPlaced: (bounds: Rect, topCornerRadius: Float, bottomCornerRadius: Float) -> Unit =
        { _, _, _ ->
        },
    header: @Composable () -> Unit,
    wide: Boolean = false,
    cosPanel: Boolean = false,
    /** Width of the floating panel, instead of [Dimensions.PanelWidth]. */
    panelWidth: Dp? = null,
    /** Blur only the screen corner behind the panel on large screens, not the whole screen. */
    cornerGlass: Boolean = panelWidth != null,
    content: @Composable () -> Unit,
) {
    val isFullWidth = LocalSceneContainerPreloadedResources.current.isFullWidthShade
    val spanWide = (wide || isLandscapeSplitShade()) && !isFullWidth
    val panelSpec = rememberShadeExpansionMotion(isFullWidth)
    val panelCornerRadiusPx = with(LocalDensity.current) { panelSpec.radius.toPx() }
    val panelAlignment =
        when {
            isFullWidth || spanWide -> Alignment.TopCenter
            alignmentOnWideScreens == Alignment.End -> Alignment.TopEnd
            else -> Alignment.TopStart
        }

    val switchMotion = remember { CosSwitchMotion() }
    val tabletSwitch = isTabletPanelSwitch()
    LaunchedEffect(switchMotion) { switchMotion.drive() }
    val layoutDirection = LocalLayoutDirection.current
    var width by remember { mutableIntStateOf(0) }
    var windowTop by remember { mutableFloatStateOf(0f) }
    // A large-screen panel floats in its corner like a control centre: only the corner behind it
    // is blurred, fading out past it, and it has no card of its own: the tiles and the
    // notification cards sit straight on that glass.
    val cornerBackdrop = cornerGlass && !spanWide && !isFullWidth
    val bareCorner = cornerBackdrop
    var panelBounds by remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
    androidx.compose.runtime.DisposableEffect(cornerBackdrop) {
        if (cornerBackdrop) com.android.systemui.penguin.CornerGlass.acquire()
        onDispose {
            if (cornerBackdrop) com.android.systemui.penguin.CornerGlass.release()
        }
    }
    // Lunaris bows every Quick Settings row by its depth while the panels switch.
    val rootView = androidx.compose.ui.platform.LocalView.current
    val lunarisArc =
        remember(layoutState, tabletSwitch, rootView) {
            fun switch(): TransitionState.Transition.ReplaceOverlay? =
                (layoutState.currentTransition as? TransitionState.Transition.ReplaceOverlay)
                    ?.takeIf { it.key == CosShadeSwitch && !tabletSwitch }
            LunarisSwitchArc(
                progress = {
                    switch()?.let {
                        val p = it.progress.coerceIn(0f, 1f)
                        if (it.fromContent == Overlays.NotificationsShade) p else 1f - p
                    } ?: -1f
                },
                fromQs = { switch()?.fromContent == Overlays.QuickSettingsShade },
                width = { width.toFloat() },
                rootHeight = { rootView.rootView.height.toFloat() },
            )
        }
    LaunchedEffect(layoutState, contentKey, layoutDirection, tabletSwitch) {
        val side =
            (if (contentKey == Overlays.NotificationsShade) -1f else 1f) *
                (if (layoutDirection == LayoutDirection.Rtl) -1f else 1f)
        snapshotFlow {
                val transition =
                    layoutState.currentTransition as? TransitionState.Transition.ReplaceOverlay
                // A shade composed for the switch has no width on its first frame, so don't start
                // the rows from it.
                if (
                    transition == null ||
                        transition.key != CosShadeSwitch ||
                        width == 0 ||
                        tabletSwitch
                ) {
                    null
                } else {
                    val shown =
                        if (contentKey == transition.fromContent) transition.progress
                        else 1f - transition.progress
                    Pair(side * width * shown, transition.isUserInputOngoing)
                }
            }
            .onCompletion {
                switchMotion.active = false
                switchMotion.offset = 0f
                switchMotion.dragging = false
            }
            .collect { state ->
                switchMotion.active = state != null
                switchMotion.offset = state?.first ?: 0f
                switchMotion.dragging = state?.second ?: false
            }
    }
    Box(
        modifier
            .onGloballyPositioned {
                width = it.size.width
                windowTop = it.positionInWindow().y
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press) {
                            event.changes.firstOrNull()?.let {
                                switchMotion.fingerY = windowTop + it.position.y
                            }
                        }
                    }
                }
            }
    ) {
      CompositionLocalProvider(
          LocalCosSwitchMotion provides switchMotion,
          LocalLunarisSwitchArc provides lunarisArc,
      ) {
        if (cornerBackdrop) {
            val visibility = remember(layoutState, contentKey) {
                { overlayShown(this@OverlayShade) * com.android.systemui.penguin.ShadeLaunchFade.alpha }
            }
            CornerGlassBackdrop(panel = { panelBounds }, visibility = visibility)
        }
        OverlayScrim(
            // The COS backdrop behind both shades is the same glass, so neither dims it further;
            // otherwise a Quick Settings style without the COS panel darkens its shade alone.
            showBackgroundColor =
                enableTransparency &&
                    !cosPanel &&
                    !cornerBackdrop &&
                    !rememberCosFeature(CosFeature.ShadeLook),
            onClicked = onScrimClicked,
        )

        Box(
            modifier =
                Modifier.fillMaxSize()
                    .panelContainerPadding(
                        isFullWidth,
                        if (spanWide) Alignment.CenterHorizontally else alignmentOnWideScreens,
                        statusBarHeightPx,
                    ),
            contentAlignment = panelAlignment,
        ) {
            Panel(
                enableTransparency = enableTransparency,
                cosPanel = cosPanel || bareCorner,
                solidTone =
                    if (enableTransparency || bareCorner) Color.Transparent else solidTone,
                spec = panelSpec,
                modifier =
                    Modifier.overscroll(verticalOverscrollEffect)
                        .element(panelElement)
                        .thenIf(TileRevealFlag.isEnabled) {
                            Modifier.motionDriver(
                                contentScope = this@OverlayShade,
                                label = "OverlayShade",
                            )
                        }
                        .then(
                            if (spanWide) Modifier.fillMaxWidth()
                            else Modifier.width(panelWidth ?: Dimensions.PanelWidth)
                        )
                        .thenIf(isFullWidth) {
                            Modifier.fillMaxHeight().clickable(
                                interactionSource = null,
                                indication = null,
                                onClick = onScrimClicked,
                            )
                        }
                        // TODO(440566878): Investigate if this can be optimized by replacing with
                        // onLayoutRectChanged.
                        .onPlaced { coordinates ->
                            val bounds = coordinates.boundsInWindow()
                            if (cornerBackdrop) panelBounds = bounds
                            val isTopRounded = panelSpec.isFloating
                            val bottomCornerRadius: Float =
                                if (isTopRounded) {
                                    min(panelCornerRadiusPx, bounds.height / 2)
                                } else {
                                    min(panelCornerRadiusPx, bounds.height)
                                }
                            val topCornerRadius = if (isTopRounded) bottomCornerRadius else 0f
                            onBackgroundPlaced(bounds, topCornerRadius, bottomCornerRadius)
                        },
                header = header.takeIf { isFullWidth },
                content = {
                    // No approach layout: the lookahead width would misplace the content while the
                    // panel moves.
                    Box { content() }
                },
            )
        }

        if (!isFullWidth) {
            header()
        }
      }
    }
}

/** How far [scope]'s overlay is shown, with the glass leading the panel in and out. */
private fun overlayShown(scope: ContentScope): Float {
    val state = scope.layoutState
    val key = scope.contentKey
    val transition = state.currentTransition
    val shown =
        when {
            transition?.toContent == key -> transition!!.progress
            transition?.fromContent == key -> 1f - transition!!.progress
            state.transitionState.currentOverlays.any { it == key } -> 1f
            else -> 0f
        }
    return androidx.compose.animation.core.LinearOutSlowInEasing.transform(
        (shown / CORNER_GLASS_LEAD).coerceIn(0f, 1f)
    )
}

private const val CORNER_GLASS_LEAD = 0.35f

@Composable
private fun ContentScope.Panel(
    enableTransparency: Boolean,
    cosPanel: Boolean = false,
    solidTone: Color = Color.Transparent,
    spec: VerticalExpandContainerSpec,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)?,
    content: @Composable () -> Unit,
) {
    // Lunaris' panel switch: the shade background stays where it is and only fades, while the
    // panel's content slides and fades over it, so no panel edge crosses the screen and rows
    // bowing past the panel are not cut.
    val switchMotion = LocalCosSwitchMotion.current
    val switching = switchMotion?.active == true
    var panelWidth by remember { mutableIntStateOf(0) }
    val switchAlpha =
        if (switching && panelWidth > 0) {
            val moved = (kotlin.math.abs(switchMotion!!.offset) / panelWidth).coerceIn(0f, 1f)
            1f - com.android.systemui.qs.LunarisQsMotion.panelSwipeAlpha(moved)
        } else {
            1f
        }
    val color = if (cosPanel) solidTone else Colors.panelBackground(enableTransparency)
    val background =
        if (color.alpha == 0f) Modifier
        else
            Modifier.verticalExpandContainerBackground(
                color.copy(alpha = color.alpha * switchAlpha),
                spec,
            )
    // A full-width panel fills the screen with square corners, which the screen's own corners
    // hide only at full size: scaled while it reveals or switches, it showed as a box. Round it
    // like the screen so it shrinks into a card instead.
    val context = LocalContext.current
    val screenCorner =
        remember(context, spec.isFloating) {
            if (spec.isFloating) 0f
            else
                com.android.internal.policy.ScreenDecorationsUtils.getWindowCornerRadius(context)
        }
    Box(
        modifier =
            modifier
                .disableSwipesWhenScrolling()
                .onSizeChanged { panelWidth = it.width }
                .thenIf(screenCorner > 0f) {
                    Modifier.clip(
                        androidx.compose.foundation.shape.RoundedCornerShape(screenCorner)
                    )
                }
                .then(background)
    ) {
        Column(
            Modifier.offset {
                    val motion = switchMotion
                    androidx.compose.ui.unit.IntOffset(
                        if (motion != null && motion.active) Math.round(motion.offset) else 0,
                        0,
                    )
                }
                .graphicsLayer {
                    // Alpha per draw call, not through an offscreen buffer the size of the
                    // panel: that buffer cut rows bowing past the panel's content.
                    compositingStrategy =
                        androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    val motion = switchMotion
                    alpha =
                        if (motion != null && motion.active && size.width > 0f) {
                            val moved =
                                (kotlin.math.abs(motion.offset) / size.width).coerceIn(0f, 1f)
                            1f - com.android.systemui.qs.LunarisQsMotion.panelSwipeAlpha(moved)
                        } else {
                            1f
                        }
                }
        ) {
            header?.invoke()
            content()
        }
    }
}

/** Tablets switch between their side-by-side COS panels by fading instead of sliding. */
@Composable
fun isTabletPanelSwitch(): Boolean =
    !LocalSceneContainerPreloadedResources.current.isFullWidthShade &&
        LocalConfiguration.current.smallestScreenWidthDp >= 600

@Composable
fun isLandscapeSplitShade(): Boolean {
    val configuration = LocalConfiguration.current
    return !LocalSceneContainerPreloadedResources.current.isFullWidthShade &&
        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        configuration.smallestScreenWidthDp < 600
}

@Composable
@ReadOnlyComposable
@SuppressLint("ConfigurationScreenWidthHeight")
private fun getHalfScreenWidth() = LocalConfiguration.current.screenWidthDp.dp / 2

@Composable
private fun Modifier.panelContainerPadding(
    isFullWidthPanel: Boolean,
    alignment: Alignment.Horizontal,
    statusBarHeightPx: Int,
): Modifier {
    if (isFullWidthPanel) {
        return this
    }
    // On wide screens, the shade panel width is limited to half the screen width.
    val halfScreenWidth = getHalfScreenWidth()
    val (startPadding, endPadding) =
        when (alignment) {
            Alignment.Start -> Dimensions.PanelPaddingHorizontal to halfScreenWidth
            Alignment.End -> halfScreenWidth to Dimensions.PanelPaddingHorizontal
            else -> Dimensions.PanelPaddingHorizontal to Dimensions.PanelPaddingHorizontal
        }
    val paddings = PaddingValues(start = startPadding, end = endPadding)
    val layoutDirection = LocalLayoutDirection.current
    return windowInsetsPadding(
        WindowInsets.safeDrawing
            .union(WindowInsets(top = statusBarHeightPx))
            .union(
                WindowInsets(
                    left = paddings.calculateLeftPadding(layoutDirection),
                    right = paddings.calculateRightPadding(layoutDirection),
                )
            )
    )
}

object OverlayShade {
    object Elements {
        val Scrim = ElementKey("OverlayShadeScrim", contentPicker = LowestZIndexContentPicker)
    }

    object Colors {
        val ScrimBackground: Color
            @Composable
            @ReadOnlyComposable
            get() = Color(shadePanelScrimBehind(LocalContext.current))

        @Composable
        @ReadOnlyComposable
        fun panelBackground(transparencyEnabled: Boolean): Color {
            return Color(
                shadePanel(
                    context = LocalContext.current,
                    blurSupported = transparencyEnabled,
                    withScrim = false,
                )
            )
        }
    }

    object Dimensions {
        val PanelCornerRadius: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(R.dimen.overlay_shade_panel_shape_radius)

        val PanelPaddingHorizontal: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(R.dimen.shade_panel_margin_horizontal)

        val PanelWidth: Dp
            @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.shade_panel_width)
    }

    @Composable
    fun rememberShadeExpansionMotion(isFullWidth: Boolean): VerticalExpandContainerSpec {
        val radius = if (isFullWidth) 0.dp else Dimensions.PanelCornerRadius
        return remember(radius, isFullWidth) {
            VerticalExpandContainerSpec(isFloating = !isFullWidth, radius = radius)
        }
    }
}
