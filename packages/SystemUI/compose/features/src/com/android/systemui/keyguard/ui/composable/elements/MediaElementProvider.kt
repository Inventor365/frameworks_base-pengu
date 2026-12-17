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

import com.android.systemui.penguin.DepthSubject
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.android.compose.animation.scene.ElementContentScope
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.ui.viewmodel.KeyguardMediaViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.penguin.LockscreenPlayer
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.plugins.keyguard.ui.composable.elements.BaseLockscreenElement.ElementSource
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElement
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementProvider
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenScope
import com.android.systemui.shade.ShadeDisplayAware
import java.util.Optional
import javax.inject.Inject
import kotlin.collections.List

@SysUISingleton
class MediaElementProvider
@Inject
constructor(
    @param:ShadeDisplayAware private val context: Context,
    private val mediaViewModelFactory: KeyguardMediaViewModel.Factory,
    player: Optional<LockscreenPlayer>,
) : LockscreenElementProvider {
    private val player = player.orElse(null)

    override val elements: List<LockscreenElement> by lazy { listOf(MediaCarouselElement()) }

    private inner class MediaCarouselElement : LockscreenElement {
        override val key = LockscreenElementKeys.MediaCarousel
        override val context = this@MediaElementProvider.context
        override val source = ElementSource.STANDARD

        @Composable
        override fun LockscreenScope<ElementContentScope>.LockscreenElement() {
            val viewModel =
                rememberViewModel("MediaCarouselElement") { mediaViewModelFactory.create() }

            player?.ObserveSettings()
            val visible = viewModel.isMediaVisible && !viewModel.isDozing
            SideEffect { player?.setMediaVisible(visible) }
            DisposableEffect(Unit) {
                onDispose { DepthSubject.get()?.setMediaCardBounds(null) }
            }
            LaunchedEffect(visible) { if (!visible) DepthSubject.get()?.setMediaCardBounds(null) }
            AnimatedVisibility(
                visible,
                // The Penguin player fits the clock to the card: the card takes its full height at
                // once and fades in while the clock eases out of its way, instead of the clock
                // trailing a growing card.
                enter =
                    if (player != null) fadeIn(tween(CARD_FADE_IN_MS))
                    else expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut(),
                // Keep the depth wallpaper subject from drawing over the card
                modifier =
                    Modifier.onGloballyPositioned { coords ->
                        val b = coords.boundsInWindow()
                        DepthSubject.get()
                            ?.setMediaCardBounds(
                                if (b.isEmpty) null
                                else
                                    android.graphics.Rect(
                                        b.left.toInt(),
                                        b.top.toInt(),
                                        b.right.toInt(),
                                        b.bottom.toInt(),
                                    )
                            )
                    },
            ) {
                if (player?.isEnabled == true) {
                    player.Card(
                        viewModelFactory = viewModel.mediaViewModelFactory,
                        behavior = viewModel.mediaUiBehavior,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Media(
                        viewModelFactory = viewModel.mediaViewModelFactory,
                        presentationStyle = MediaPresentationStyle.Default,
                        behavior = viewModel.mediaUiBehavior,
                        onDismissed = viewModel::onSwipeToDismiss,
                        modifier = Modifier.fillMaxWidth(),
                        location = Media.Location.LOCKSCREEN,
                    )
                }
            }
        }
    }
}

private const val CARD_FADE_IN_MS = 200
