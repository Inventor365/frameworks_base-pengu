/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.animation.PathInterpolator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Notifications stack up as cards, as on ColorOS: a card covered by the one in front of it shrinks
 * and slides under it, so only its lower edge shows. In the notification shade the cards that do
 * not fit pile up at the bottom as the list scrolls; on the lock screen the cards fold into a deck
 * above the pill. Settings.Secure [KEY], on by default.
 */
object CardDeck {
    const val KEY = "notification_card_stack"

    /** Cards on the lock screen: the front one and the ones peeking under it. */
    const val CARDS = 3

    /** Scale of the cards behind on the lock screen, by place behind the front card. */
    private val LOCKSCREEN_SCALES = floatArrayOf(1f, 0.9f, 0.8f)

    /** How far each card behind on the lock screen shows below the one in front of it. */
    private val LOCKSCREEN_PEEK_DP = floatArrayOf(0f, 29f, 26f)

    /**
     * Like iOS, the cards that do not fit fold into a deck at the bottom: past the bottom line a
     * card slows down and settles a little lower than the card in front of it, so each card behind
     * shows a thinner edge than the one before ([DECK_PEEK_DP] in all, used up over
     * [DECK_DECAY_DP] of scrolling), and shrinks by up to [DECK_SCALE].
     */
    private const val DECK_PEEK_DP = 22f
    private const val DECK_DECAY_DP = 56f
    const val DECK_SCALE = 0.12f
    /** A card behind fades out as its edge gets thinner than this. */
    private const val DECK_FADE_DP = 3f

    @JvmStatic fun deckPeek(res: Resources): Float = px(res, DECK_PEEK_DP)

    @JvmStatic fun deckDecay(res: Resources): Float = px(res, DECK_DECAY_DP)

    @JvmStatic fun deckFade(res: Resources): Float = px(res, DECK_FADE_DP)

    /** In the shade, the smallest a card gets as it slides under the one in front of it. */
    const val MIN_SCALE = 0.8f

    /** In the shade, how close to the bottom a card starts slowing down and pulling in. */
    internal const val TRANSLATION_DAMPING_DP = 40f

    /** In the shade, how close to the bottom a card starts shrinking. */
    private const val SCALE_DAMPING_DP = 30f

    /**
     * In the shade, how far above the bottom of the list the cards pile up, so the cards behind
     * show clear of the navigation bar, as on ColorOS.
     */
    internal const val PANEL_BOTTOM = 50f

    /** How far before the bottom a card behind fades out. */
    private const val FADE_OUT_DP = 12f

    /** Cards taller than this count as only [LARGE_LIMIT_DP] once they stack. */
    private const val LARGE_DP = 134f
    private const val LARGE_LIMIT_DP = 98f

    /** Tint over a card as it is covered: none, half at half covered, full when covered. */
    private const val TINT_HALF_ALPHA = 0x0a
    private const val TINT_FULL_ALPHA = 0x14
    private val TINT_EASE = PathInterpolator(0f, 1f, 0.5f, 1f)

    @JvmStatic
    @Volatile
    var enabled = true
        private set

    private val enabledState = MutableStateFlow(true)
    internal val enabledFlow: StateFlow<Boolean> = enabledState

    private val listeners = CopyOnWriteArrayList<Runnable>()
    private var observing = false

    private fun px(res: Resources, dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, res.displayMetrics)

    /** Scale of the card [behind] places behind the front card of the lock screen deck. */
    @JvmStatic
    fun lockscreenScale(behind: Int): Float = LOCKSCREEN_SCALES[behind.coerceIn(0, CARDS - 1)]

    /**
     * How far the bottom of the card [behind] places behind the front card of the lock screen
     * deck shows below the front card's bottom, in pixels.
     */
    @JvmStatic
    fun lockscreenPeek(res: Resources, behind: Int): Float {
        var peek = 0f
        for (i in 1..behind.coerceIn(0, CARDS - 1)) peek += LOCKSCREEN_PEEK_DP[i]
        return px(res, peek)
    }

    @JvmStatic fun translationDamping(res: Resources): Float = px(res, TRANSLATION_DAMPING_DP)

    @JvmStatic fun scaleDamping(res: Resources): Float = px(res, SCALE_DAMPING_DP)

    @JvmStatic fun fadeOut(res: Resources): Float = px(res, FADE_OUT_DP)

    @JvmStatic fun largeHeight(res: Resources): Float = px(res, LARGE_DP)

    @JvmStatic fun largeLimitHeight(res: Resources): Float = px(res, LARGE_LIMIT_DP)

    /**
     * Colour drawn over a card that is [covered] (0 to 1) by the cards in front of it: white in
     * the dark theme, black in the light one.
     */
    @JvmStatic
    fun tint(context: Context, covered: Float): Int {
        val night =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val c = covered.coerceIn(0f, 1f)
        val alpha =
            if (c <= 0.5f) TINT_HALF_ALPHA * TINT_EASE.getInterpolation(c / 0.5f)
            else TINT_HALF_ALPHA + (TINT_FULL_ALPHA - TINT_HALF_ALPHA) * (c - 0.5f) / 0.5f
        val rgb = if (night) 0xffffff else 0x000000
        return (Math.round(alpha) shl 24) or rgb
    }

    /** Starts following the setting and runs [listener] on the main thread when it changes. */
    @JvmStatic
    fun observe(context: Context, listener: Runnable) {
        listeners.add(listener)
        synchronized(this) {
            if (observing) return
            observing = true
        }
        val resolver = context.applicationContext.contentResolver
        enabled = Settings.Secure.getInt(resolver, KEY, 1) != 0
        enabledState.value = enabled
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(KEY),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    val on = Settings.Secure.getInt(resolver, KEY, 1) != 0
                    if (on == enabled) return
                    enabled = on
                    enabledState.value = on
                    listeners.forEach(Runnable::run)
                }
            },
        )
    }
}

/** Room left under the notification panel's list for the cards stacked at its bottom. */
@Composable
fun rememberCardDeckPanelBottom(): Dp {
    val on by CardDeck.enabledFlow.collectAsState()
    return if (on) CardDeck.PANEL_BOTTOM.dp else 0.dp
}

/**
 * Whether the notification panel shows the media player above the notifications, as the lock
 * screen does. Settings.Secure [KEY], on by default.
 */
object ShadeMedia {
    const val KEY = "notification_shade_media"

    private var state: MutableStateFlow<Boolean>? = null

    @JvmStatic
    fun state(context: Context): StateFlow<Boolean> =
        synchronized(this) {
            state
                ?: run {
                    val resolver = context.applicationContext.contentResolver
                    fun read() = Settings.Secure.getInt(resolver, KEY, 1) != 0
                    MutableStateFlow(read()).also { flow ->
                        resolver.registerContentObserver(
                            Settings.Secure.getUriFor(KEY),
                            false,
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    flow.value = read()
                                }
                            },
                        )
                        state = flow
                    }
                }
        }
}

@Composable
fun rememberShadeMedia(): Boolean {
    val on by ShadeMedia.state(LocalContext.current).collectAsState()
    return on
}

/**
 * Room left after the last card of a list with no footer, so the list scrolls it out of the slow
 * zone at the bottom (see [CardDeck.translationDamping]) and it rests full size.
 */
@Composable
fun rememberCardDeckEndRoom(): Dp {
    val on by CardDeck.enabledFlow.collectAsState()
    return if (on) CardDeck.TRANSLATION_DAMPING_DP.dp else 0.dp
}
