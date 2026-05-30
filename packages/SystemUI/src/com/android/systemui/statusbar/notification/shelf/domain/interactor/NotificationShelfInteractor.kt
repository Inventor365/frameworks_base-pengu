/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.systemui.statusbar.notification.shelf.domain.interactor

import android.os.PowerManager
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.deviceentry.data.repository.DeviceEntryFaceAuthRepository
import com.android.systemui.keyguard.data.repository.KeyguardRepository
import com.android.systemui.keyguard.domain.interactor.KeyguardClockInteractor
import com.android.systemui.keyguard.shared.model.ClockSize
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.shade.domain.interactor.ShadeModeInteractor
import com.android.systemui.shade.shared.model.ShadeMode
import com.android.systemui.statusbar.LockscreenShadeTransitionController
import com.android.systemui.statusbar.NotificationShelf
import com.android.systemui.util.settings.SettingsProxyExt.observerFlow
import com.android.systemui.util.settings.SystemSettings
import dagger.Lazy
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Interactor for the [NotificationShelf] */
@SysUISingleton
class NotificationShelfInteractor
@Inject
constructor(
    private val keyguardRepository: KeyguardRepository,
    private val deviceEntryFaceAuthRepository: DeviceEntryFaceAuthRepository,
    private val powerInteractor: PowerInteractor,
    private val shadeModeInteractor: ShadeModeInteractor,
    private val keyguardTransitionController: LockscreenShadeTransitionController,
    private val keyguardClockInteractor: Lazy<KeyguardClockInteractor>,
    private val systemSettings: SystemSettings,
) {
    /** Is the shelf showing on the keyguard? */
    val isShowingOnKeyguard: Flow<Boolean>
        get() = keyguardRepository.isKeyguardShowing

    /** Is the system in a state where the shelf is just a static display of notification icons? */
    val isShelfStatic: Flow<Boolean>
        get() =
            combine(
                keyguardRepository.isKeyguardShowing,
                deviceEntryFaceAuthRepository.isBypassEnabled,
            ) { isKeyguardShowing, isBypassEnabled ->
                isKeyguardShowing && isBypassEnabled
            }

    /** Should the shelf be aligned to the end in the current configuration? */
    val isAlignedToEnd: Flow<Boolean>
        get() =
            shadeModeInteractor.shadeMode.map { shadeMode ->
                when (shadeMode) {
                    ShadeMode.Split -> true
                    else -> false
                }
            }

    /** Whether the user asked for centered lockscreen notification icons. */
    private val isCenterAlignmentEnabled: Flow<Boolean>
        get() =
            systemSettings
                .observerFlow(UserHandle.USER_ALL, Settings.System.NOTIFICATION_ICONS_CENTER_ALIGNED)
                .onStart { emit(Unit) }
                .map {
                    systemSettings.getIntForUser(
                        Settings.System.NOTIFICATION_ICONS_CENTER_ALIGNED,
                        0,
                        UserHandle.USER_CURRENT,
                    ) == 1
                }

    /**
     * Should the short lockscreen shelf be centered? It is, under the centered large clock of a
     * full width shade, or whenever the user turned on centered notification icons.
     */
    val isCentered: Flow<Boolean>
        get() =
            combine(
                shadeModeInteractor.isFullWidthShade,
                keyguardClockInteractor.get().clockSize,
                isCenterAlignmentEnabled,
            ) { isFullWidthShade, clockSize, centerAligned ->
                centerAligned || (isFullWidthShade && clockSize == ClockSize.LARGE)
            }

    /** Transition keyguard to the locked shade, triggered by the shelf. */
    fun goToLockedShadeFromShelf() {
        powerInteractor.wakeUpIfDozing("SHADE_CLICK", PowerManager.WAKE_REASON_GESTURE)
        keyguardTransitionController.goToLockedShade(null)
    }
}
