/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.systemui.keyguard.ui.composable.elements

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAndroidRect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.animation.scene.ElementContentScope
import com.android.compose.modifiers.thenIf
import com.android.systemui.customization.clocks.R as clocksR
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.keyguard.ui.viewmodel.KeyguardClockViewModel
import com.android.systemui.penguin.DepthSubject
import com.android.systemui.penguin.LockscreenClockFace
import com.android.systemui.plugins.keyguard.VRectF
import com.android.systemui.plugins.keyguard.ui.composable.elements.BaseLockscreenElement.ElementSource
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElement
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys.Clock
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys.Smartspace
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementProvider
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenScope
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenScope.Companion.LockscreenElement
import com.android.systemui.qs.shared.style.LockscreenClockPress
import com.android.systemui.qs.shared.style.glassPressTarget
import com.android.systemui.qs.shared.style.liquidGlassEnabled
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import java.util.Optional
import javax.inject.Inject

@SysUISingleton
/** Provides default clock regions, if not overridden by the clock itself */
class ClockRegionElementProvider
@Inject
constructor(
    @param:ShadeDisplayAware private val context: Context,
    private val keyguardClockViewModel: KeyguardClockViewModel,
    clockFace: Optional<LockscreenClockFace>,
    private val keyguardInteractor: KeyguardInteractor,
) : LockscreenElementProvider {
    private val clockFace = clockFace.orElse(null)

    override val elements: List<LockscreenElement> by lazy {
        listOf(SmallClockRegionElement(), LargeClockRegionElement())
    }

    private inner class SmallClockRegionElement : LockscreenElement {
        override val key = LockscreenElementKeys.Region.Clock.Small
        override val context = this@ClockRegionElementProvider.context
        override val source = ElementSource.STANDARD

        @Composable
        override fun LockscreenScope<ElementContentScope>.LockscreenElement() {
            if (clockFace?.isEnabled == true) {
                clockFace.Placeholder(large = false, Modifier.depthClockArea())
                return
            }
            val glass = liquidGlassEnabled()
            val shouldDateWeatherBeBelowSmallClock: Boolean by
                keyguardClockViewModel.shouldDateWeatherBeBelowSmallClock
                    .collectAsStateWithLifecycle()
            val clockBounds: VRectF by
                keyguardClockViewModel.clockEventController.smallClockBounds
                    .collectAsStateWithLifecycle()

            val clockXPadding = dimensionResource(clocksR.dimen.small_clock_horizontal_padding)
            val smartspaceXPadding = dimensionResource(R.dimen.smartspace_padding_horizontal)
            val clockTopPadding = dimensionResource(R.dimen.keyguard_clock_top_margin)

            val dozing by keyguardInteractor.isDozing.collectAsStateWithLifecycle()
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = clockTopPadding),
                ) {
                    with(LocalDensity.current) {
                        LockscreenElement(
                            Clock.Small,
                            Modifier.clockGlass(dozing)
                                .thenIf(glass) { Modifier.glassPressTarget(LockscreenClockPress) }
                                .padding(horizontal = clockXPadding)
                                .widthIn(min = clockBounds.width.toDp())
                                .heightIn(
                                    min = clockBounds.height.toDp(),
                                    max = dimensionResource(clocksR.dimen.small_clock_height),
                                )
                                .depthClockArea(),
                        )
                    }

                    if (!shouldDateWeatherBeBelowSmallClock) {
                        LockscreenElement(
                            Smartspace.DWA.SmallClock.Column,
                            Modifier.dateWeatherGlass(dozing)
                                .padding(horizontal = smartspaceXPadding),
                        )
                    }
                }

                if (shouldDateWeatherBeBelowSmallClock) {
                    LockscreenElement(
                        Smartspace.DWA.SmallClock.Row,
                        Modifier.dateWeatherGlass(dozing).padding(horizontal = smartspaceXPadding),
                    )
                }

                LockscreenElement(Smartspace.Cards)
            }
        }
    }

    private inner class LargeClockRegionElement : LockscreenElement {
        override val key = LockscreenElementKeys.Region.Clock.Large
        override val context = this@ClockRegionElementProvider.context
        override val source = ElementSource.STANDARD

        @Composable
        override fun LockscreenScope<ElementContentScope>.LockscreenElement() {
            val scale = LocalLargeClockScale.current
            if (clockFace?.isEnabled == true) {
                // The face draws inside its placeholder, so the placeholder is the clock content.
                clockFace.Placeholder(
                    large = true,
                    Modifier.fillMaxSize()
                        .largeClockScale(scale)
                        .largeClockContentPart()
                        .depthClockArea(),
                )
                return
            }
            val glass = liquidGlassEnabled()
            val dozing by keyguardInteractor.isDozing.collectAsStateWithLifecycle()
            val shouldDateWeatherBeBelowLargeClock: Boolean by
                keyguardClockViewModel.shouldDateWeatherBeBelowLargeClock
                    .collectAsStateWithLifecycle()
            val clockBounds: VRectF by
                keyguardClockViewModel.clockEventController.largeClockBounds
                    .collectAsStateWithLifecycle()

            Column(
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.Top,
                modifier =
                    Modifier.fillMaxSize()
                        .largeClockScale(scale)
                        .padding(top = dimensionResource(R.dimen.keyguard_clock_top_margin)),
            ) {
                Column(
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Top,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!shouldDateWeatherBeBelowLargeClock) {
                        LockscreenElement(
                            Smartspace.DWA.LargeClock.Above,
                            Modifier.dateWeatherGlass(dozing),
                        )
                    }

                    LockscreenElement(
                        Smartspace.Cards,
                        // Always reserve space for smartspace cards, even if they're not
                        // visible. This keeps the clock position stable when smartspace
                        // enters/exits.
                        Modifier.heightIn(
                            min = dimensionResource(clocksR.dimen.enhanced_smartspace_height)
                        ),
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement =
                        Arrangement.spacedBy(
                            dimensionResource(R.dimen.smartspace_padding_vertical),
                            Alignment.CenterVertically,
                        ),
                    modifier = Modifier.fillMaxWidth().weight(1f).keepNaturalHeight(),
                ) {
                    with(LocalDensity.current) {
                        LockscreenElement(
                            Clock.Large,
                            Modifier.clockGlass(dozing)
                                .thenIf(glass) { Modifier.glassPressTarget(LockscreenClockPress) }
                                .widthIn(min = clockBounds.width.toDp())
                                .heightIn(min = clockBounds.height.toDp())
                                .largeClockContentPart()
                                .depthClockArea(),
                        )
                    }
                    if (shouldDateWeatherBeBelowLargeClock) {
                        // Keep the full row when the clock area is short, so it is not clipped
                        // and the notifications below can make room for it.
                        LockscreenElement(
                            Smartspace.DWA.LargeClock.Below,
                            Modifier.dateWeatherGlass(dozing)
                                .wrapContentHeight(Alignment.Top, unbounded = true)
                                .largeClockContentPart(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Lays the content out at its natural height: centered when it fits, from the top when it does not.
 */
/** Tells the depth wallpaper where this clock is, so its subject is drawn only over it. */
@Composable
private fun Modifier.depthClockArea(): Modifier {
    val owner = remember { Any() }
    DisposableEffect(owner) { onDispose { DepthSubject.get()?.setClockBounds(owner, null) } }
    return onGloballyPositioned {
        DepthSubject.get()?.setClockBounds(owner, it.boundsInWindow().toAndroidRect())
    }
}

private fun Modifier.keepNaturalHeight(): Modifier = layout { measurable, constraints ->
    val placeable =
        measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val height =
        if (constraints.hasBoundedHeight) constraints.maxHeight
        else placeable.height.coerceAtLeast(constraints.minHeight)
    layout(placeable.width, height) {
        placeable.place(0, ((height - placeable.height) / 2).coerceAtLeast(0))
    }
}
