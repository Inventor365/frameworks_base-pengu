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

package com.android.systemui.notifications.ui.composable

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import com.android.systemui.blur.ui.composable.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.lifecycle.DisposableEffectWithLifecycle
import com.android.compose.lifecycle.LaunchedEffectWithLifecycle
import com.android.compose.modifiers.thenIf
import com.android.internal.jank.InteractionJankMonitor
import com.android.systemui.penguin.isPullingOverlay
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.notifications.intelligence.rules.shared.NmContextualDisplayLaunch
import com.android.systemui.notifications.intelligence.rules.ui.viewmodel.NotificationRulesParentViewModel
import com.android.systemui.notifications.ui.viewmodel.NotificationsShadeOverlayActionsViewModel
import com.android.systemui.notifications.ui.viewmodel.NotificationsShadeOverlayContentViewModel
import com.android.systemui.penguin.CosFeature
import com.android.systemui.penguin.CosShadeSwitch
import com.android.systemui.penguin.panelSwitchAlpha
import com.android.systemui.penguin.LockscreenPlayer
import com.android.systemui.penguin.rememberCardDeckPanelBottom
import com.android.systemui.penguin.rememberCosFeature
import com.android.systemui.penguin.rememberShadeMedia
import com.android.systemui.penguin.slideSwitchAlpha
import com.android.systemui.qs.shared.style.LocalGlassBlurAlpha
import com.android.systemui.res.R
import com.android.systemui.scene.session.ui.composable.SaveableSession
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.ui.composable.LocalSceneContainerPreloadedResources
import com.android.systemui.scene.ui.composable.Overlay
import com.android.systemui.shade.ui.composable.LocalCosSwitchMotion
import com.android.systemui.shade.ui.composable.isLandscapeSplitShade
import com.android.systemui.shade.ui.composable.isTabletPanelSwitch
import com.android.systemui.shade.ui.composable.OverlayShade
import com.android.systemui.shade.ui.composable.CosNotificationsHeader
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout
import com.android.systemui.statusbar.notification.stack.ui.view.NotificationScrollView
import com.android.systemui.statusbar.notification.stack.ui.viewmodel.SharedNotificationContainerViewModel.Companion.SIDEWAYS_STACK_WIDTH
import dagger.Lazy
import java.util.Optional
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow

@SysUISingleton
class NotificationsShadeOverlay
@Inject
constructor(
    private val actionsViewModelFactory: NotificationsShadeOverlayActionsViewModel.Factory,
    private val contentViewModelFactory: NotificationsShadeOverlayContentViewModel.Factory,
    private val notificationRulesParentViewModelFactory: NotificationRulesParentViewModel.Factory,
    private val shadeSession: SaveableSession,
    private val stackScrollView: Lazy<NotificationScrollView>,
    private val jankMonitor: InteractionJankMonitor,
    private val lockscreenPlayer: Optional<LockscreenPlayer>,
) : Overlay {
    override val key = Overlays.NotificationsShade

    private val actionsViewModel: NotificationsShadeOverlayActionsViewModel by lazy {
        actionsViewModelFactory.create()
    }

    override val userActions: Flow<Map<UserAction, UserActionResult>> = actionsViewModel.actions

    // Composed only while shown, or beside COS Quick Settings so switching to it is instant.
    override val alwaysCompose: Boolean = true

    override suspend fun activate(): Nothing {
        actionsViewModel.activate()
    }

    @Composable
    override fun ContentScope.Content(modifier: Modifier) {
        val cosShade = rememberCosFeature(CosFeature.Shade)
        val quickSettingsShown by
            remember(layoutState) {
                derivedStateOf {
                    Overlays.QuickSettingsShade in layoutState.currentOverlays &&
                        !layoutState.isPullingOverlay(Overlays.QuickSettingsShade)
                }
            }
        if (!isAlwaysComposedContentVisible() && !(cosShade && quickSettingsShown)) return
        val notificationStackPadding =
            dimensionResource(id = R.dimen.notification_side_paddings_dual)

        val viewModel =
            rememberViewModel("NotificationsShadeOverlay-viewModel") {
                contentViewModelFactory.create()
            }
        val placeholderViewModel =
            rememberViewModel("NotificationsShadeOverlay-notifPlaceholderViewModel") {
                viewModel.notificationsPlaceholderViewModelFactory.create(
                    Overlays.NotificationsShade
                )
            }
        val notificationRulesParentViewModel =
            if (NmContextualDisplayLaunch.isEnabled) {
                rememberViewModel("NotificationsShadeOverlay-notifRulesParentViewModel") {
                    notificationRulesParentViewModelFactory.create()
                }
            } else {
                null
            }

        DisposableEffectWithLifecycle(Unit) {
            onDispose { viewModel.onShadeOverlayBoundsChanged(null) }
        }

        val isFullWidth = LocalSceneContainerPreloadedResources.current.isFullWidthShade

        val targetBlurRadiusPx: Float by
            remember(layoutState) {
                derivedStateOf { viewModel.calculateTargetBlurRadius(layoutState.transitionState) }
            }
        val animatedBlurRadiusPx: Float by
            animateFloatAsState(targetValue = targetBlurRadiusPx, label = "NSOverlay-blurRadius")

        OverlayShade(
            panelElement = NotificationsShade.Elements.Panel,
            alignmentOnWideScreens = viewModel.alignmentOnWideScreens,
            statusBarHeightPx = viewModel.statusBarHeightPx,
            enableTransparency = viewModel.isTransparencyEnabled,
            cosPanel = rememberCosFeature(CosFeature.ShadeLook),
            // With the Penguin Quick Settings style (1) on a large screen, the notifications blur
            // only the corner behind them, like the Quick Settings panel.
            cornerGlass = secureIntSetting("qs_panel_style", 0) == 1,
            // Without shade blur, the notifications sit on the AOSP dual tone over the panel.
            solidTone =
                androidx.compose.ui.graphics.Color(
                    com.android.systemui.shade.ui.ShadeColors.notificationScrim(
                        androidx.compose.ui.platform.LocalContext.current,
                        blurSupported = false,
                    )
                ),
            modifier = modifier.blur("shade-Overlay") { animatedBlurRadiusPx },
            onScrimClicked = viewModel::onScrimClicked,
            onBackgroundPlaced = { bounds, _, _ -> viewModel.onShadeOverlayBoundsChanged(bounds) },
            header = {
                if (viewModel.showHeader) {
                    val headerViewModel =
                        rememberViewModel("NotificationsShadeOverlayHeader") {
                            viewModel.shadeHeaderViewModelFactory.create()
                        }
                    // Penguin: the date, a large clock and the status icons as on ColorOS, in
                    // place of the clock and status icon chips.
                    CosNotificationsHeader(
                        viewModel = headerViewModel,
                        compact = !isFullWidth,
                        modifier = Modifier.element(NotificationsShade.Elements.StatusBar),
                    )
                }
            },
        ) {
            val focusRequester = remember { FocusRequester() }

            LaunchedEffectWithLifecycle(focusRequester) {
                // Request focus on the content's column without user interaction so that the user
                // can press the tab key once to enter the notification area. Without this line, the
                // user has to tab through unrelated views of the higher view hierarchy level.
                focusRequester.requestFocus()
            }

            val accessibilityTitle = stringResource(R.string.accessibility_desc_notification_shade)

            Column(
                modifier =
                    Modifier.focusRequester(focusRequester).focusable().semantics {
                        paneTitle = accessibilityTitle
                    }
            ) {
                val stackScrollView = stackScrollView.get()
                if (rememberCosFeature(CosFeature.Shade)) {
                    // The cards cascade in and out with the shade, following the finger.
                    LaunchedEffect(layoutState, stackScrollView) {
                        snapshotFlow {
                                val transition = layoutState.currentTransition
                                when {
                                    transition == null || transition.key == CosShadeSwitch -> 1f
                                    transition.toContent == Overlays.NotificationsShade ->
                                        transition.progress
                                    transition.fromContent == Overlays.NotificationsShade ->
                                        1f - transition.progress
                                    else -> 1f
                                }.coerceIn(0f, 1f)
                            }
                            .collect { stackScrollView.revealWithShade(it) }
                    }
                    DisposableEffect(stackScrollView) {
                        onDispose { stackScrollView.revealWithShade(1f) }
                    }
                }
                val switchMotion = LocalCosSwitchMotion.current
                if (switchMotion != null) {
                    LaunchedEffect(switchMotion, stackScrollView) {
                        snapshotFlow { if (switchMotion.active) switchMotion.offset else 0f }
                            .collect { stackScrollView.moveWithCosSwitch(it) }
                    }
                    DisposableEffect(stackScrollView) {
                        onDispose { stackScrollView.moveWithCosSwitch(0f) }
                    }
                }
                // The stack is outside the panel element, so it applies the panel's switch fade
                // itself.
                val tabletSwitch = isTabletPanelSwitch()
                LaunchedEffect(layoutState, stackScrollView, tabletSwitch) {
                    snapshotFlow {
                            val transition =
                                layoutState.currentTransition
                                    as? TransitionState.Transition.ReplaceOverlay
                            if (transition?.key != CosShadeSwitch) {
                                1f
                            } else {
                                val leaving = transition.fromContent == Overlays.NotificationsShade
                                if (tabletSwitch) {
                                    panelSwitchAlpha(leaving, transition.progress)
                                } else {
                                    slideSwitchAlpha(leaving, transition.progress)
                                }
                            }
                        }
                        .collect { stackScrollView.fadeWithCosSwitch(it) }
                }
                DisposableEffect(stackScrollView) {
                    onDispose { stackScrollView.fadeWithCosSwitch(1f) }
                }
                // Lunaris bows every card by its depth while the panels slide past each other.
                LaunchedEffect(layoutState, stackScrollView, tabletSwitch) {
                    snapshotFlow {
                            val transition =
                                layoutState.currentTransition
                                    as? TransitionState.Transition.ReplaceOverlay
                            if (tabletSwitch || transition?.key != CosShadeSwitch) {
                                -1f to false
                            } else {
                                val fromNotifications =
                                    transition.fromContent == Overlays.NotificationsShade
                                val progress = transition.progress.coerceIn(0f, 1f)
                                (if (fromNotifications) progress else 1f - progress) to
                                    !fromNotifications
                            }
                        }
                        .collect { (progress, fromQs) ->
                            stackScrollView.bowWithCosSwitch(progress, fromQs)
                        }
                }
                DisposableEffect(stackScrollView) {
                    onDispose { stackScrollView.bowWithCosSwitch(-1f, false) }
                }
                val sideways = isLandscapeSplitShade()
                // Penguin: the cards that do not fit pile up above the bottom, as on ColorOS.
                val deckBottom = rememberCardDeckPanelBottom()
                val screenCentred = Modifier.screenCentredColumn()
                ScrollingNotificationPanel(
                    tag = "NotifShadeOverlay",
                    shadeSession = shadeSession,
                    stackScrollView = stackScrollView,
                    viewModel = placeholderViewModel,
                    notificationRulesParentViewModel = notificationRulesParentViewModel,
                    jankMonitor = jankMonitor,
                    shouldPunchHoleBehindScrim = false,
                    isTransparencyEnabled = viewModel.isTransparencyEnabled,
                    stackTopPadding = notificationStackPadding,
                    stackBottomPadding = { notificationStackPadding + deckBottom },
                    aboveNotifications = { modifier ->
                        // Penguin: the media player above the notifications, as on Lunaris.
                        if (viewModel.showMedia && rememberShadeMedia()) {
                            // The card's window blur is not part of its layer: it fades with the
                            // panel itself, or a closing shade leaves its glass behind.
                            val mediaGlass =
                                remember(layoutState, tabletSwitch) {
                                    {
                                        val transition = layoutState.currentTransition
                                        when {
                                            transition == null -> 1f
                                            transition.key == CosShadeSwitch -> {
                                                val leaving =
                                                    transition.fromContent ==
                                                        Overlays.NotificationsShade
                                                if (tabletSwitch) {
                                                    panelSwitchAlpha(leaving, transition.progress)
                                                } else {
                                                    slideSwitchAlpha(leaving, transition.progress)
                                                }
                                            }
                                            transition.toContent == Overlays.NotificationsShade ->
                                                transition.progress / MEDIA_GLASS_FADE
                                            transition.fromContent == Overlays.NotificationsShade ->
                                                (1f - transition.progress) / MEDIA_GLASS_FADE
                                            else -> 1f
                                        }.coerceIn(0f, 1f)
                                    }
                                }
                            Element(
                                key = Media.Elements.MediaCarousel,
                                modifier = modifier.padding(horizontal = notificationStackPadding),
                            ) {
                                // The same card as the lock screen's player, where it is on.
                                val player = lockscreenPlayer.orElse(null)
                                if (player?.isEnabled == true) {
                                    CompositionLocalProvider(LocalGlassBlurAlpha provides mediaGlass) {
                                        player.ShadeCard(
                                            viewModelFactory = viewModel.mediaViewModelFactory,
                                            behavior = viewModel.mediaUiBehavior,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                } else {
                                    Media(
                                        viewModelFactory = viewModel.mediaViewModelFactory,
                                        presentationStyle = MediaPresentationStyle.Default,
                                        behavior = viewModel.mediaUiBehavior,
                                        onDismissed = viewModel::onMediaSwipeToDismiss,
                                        location = Media.Location.SHADE,
                                    )
                                }
                            }
                        }
                    },
                    shouldDrawScrimBackground = false,
                    modifier =
                        Modifier.fillMaxWidth()
                            .thenIf(sideways) { screenCentred }
                            .focusProperties {
                                // The `ScrollingNotificationPanel` is a compose placeholder.
                                // Therefore, focus on the view that actually shows notifications.
                                onEnter = { stackScrollView.asView().requestFocus() }
                            },
                )
            }
        }
    }
}

/** Lays the stack out like the notification view, offset by half the cutout padding difference. */
@Composable
private fun Modifier.screenCentredColumn(): Modifier {
    val screenWidth = LocalWindowInfo.current.containerSize.width
    val insets = WindowInsets.safeDrawing
    val panelPadding = OverlayShade.Dimensions.PanelPaddingHorizontal
    return layout { measurable, constraints ->
        val pad = panelPadding.roundToPx()
        val left = maxOf(insets.getLeft(this, layoutDirection), pad)
        val right = maxOf(insets.getRight(this, layoutDirection), pad)
        val width =
            (screenWidth * SIDEWAYS_STACK_WIDTH).roundToInt().coerceIn(
                constraints.minWidth,
                constraints.maxWidth,
            )
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        val x =
            ((constraints.maxWidth - width - left + right) / 2).coerceIn(
                0,
                constraints.maxWidth - width,
            )
        layout(constraints.maxWidth, placeable.height) { placeable.place(x, 0) }
    }
}

/** The share of the shade's pull over which the panel, and the media card's glass, fade. */
private const val MEDIA_GLASS_FADE = 0.3f

object NotificationsShade {
    object Elements {
        val Panel = ElementKey("NotificationsShadeOverlayPanel")
        val StatusBar = ElementKey("NotificationsShadeOverlayStatusBar")
    }
}

@Composable
private fun secureIntSetting(key: String, default: Int): Int {
    val resolver = LocalContext.current.contentResolver
    var value by remember(key) { mutableStateOf(Settings.Secure.getInt(resolver, key, default)) }
    DisposableEffect(resolver, key) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    value = Settings.Secure.getInt(resolver, key, default)
                }
            }
        resolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return value
}

private fun NotificationScrollView.fadeWithCosSwitch(alpha: Float) {
    (asView() as? NotificationStackScrollLayout)?.setCosSwitchAlpha(alpha)
}

private fun NotificationScrollView.bowWithCosSwitch(progress: Float, fromQs: Boolean) {
    val view = asView()
    (view as? NotificationStackScrollLayout)?.setCosSwitchArc(progress, fromQs, view.width)
}

private fun NotificationScrollView.revealWithShade(reveal: Float) {
    (asView() as? NotificationStackScrollLayout)?.setShadeReveal(reveal)
}

private fun NotificationScrollView.moveWithCosSwitch(x: Float) {
    val view = asView()
    if (view is NotificationStackScrollLayout) view.setCosSwitchTranslation(x)
    else view.translationX = x
}
