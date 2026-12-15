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
package com.android.systemui.scene.ui.composable.transitions

import com.android.compose.animation.scene.TransitionBuilder
import com.android.compose.animation.scene.UserActionDistance

fun TransitionBuilder.lockscreenToQuickSettingsSceneTransition(
    durationScale: Double = 1.0,
    transitionDistancePx: Float? = null,
) {
    // Without a distance the swipe spans the whole panel, so it had to go most of the way down.
    transitionDistancePx?.let { distance = UserActionDistance { _, _, _ -> it } }
    lockscreenFadeOutTransition(durationScale = durationScale)
    toQuickSettingsSceneTransition(durationScale = durationScale)
}
