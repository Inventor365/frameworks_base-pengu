/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import android.app.Notification
import android.content.Context
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.people.NotificationHelper
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.NotificationLockscreenUserManager.REDACTION_TYPE_NONE
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.interruption.KeyguardNotificationVisibilityProvider
import com.android.systemui.statusbar.policy.SensitiveNotificationProtectionController
import javax.inject.Inject

/** Main-thread presentation for a notification pulse accepted by Doze. */
@SysUISingleton
class NowBarAmbientPulseController
@Inject
constructor(
    private val context: Context,
    private val lockscreenUsers: NotificationLockscreenUserManager,
    private val visibility: KeyguardNotificationVisibilityProvider,
    private val sensitiveNotifications: SensitiveNotificationProtectionController,
) {
    private var entry: NotificationEntry? = null
    private var userId = UserHandle.USER_NULL
    private var pulseId = 0L

    init {
        visibility.addOnStateChangedListener { refreshPrivacy() }
        lockscreenUsers.addNotificationStateChangedListener { refreshPrivacy() }
        sensitiveNotifications.registerSensitiveStateListener { refreshPrivacy() }
    }

    fun start(notification: NotificationEntry?): Boolean {
        val user = lockscreenUsers.currentUserId
        if (
            !SceneContainerFlag.isEnabled ||
                Settings.System.getIntForUser(context.contentResolver, "ls_now_bar", 1, user) ==
                    0 ||
                Settings.System.getIntForUser(
                    context.contentResolver,
                    "ls_now_bar_ambient_pulse",
                    0,
                    user,
                ) == 0 ||
                notification == null ||
                !canShow(notification)
        ) {
            return false
        }
        userId = user
        show(notification)
        return true
    }

    fun update(notification: NotificationEntry) {
        if (entry != null && userId == lockscreenUsers.currentUserId && canShow(notification)) {
            show(notification)
        }
    }

    fun finish() {
        entry = null
        NowBarStack.activeAmbientPulse.value = null
    }

    private fun show(notification: NotificationEntry) {
        entry = notification
        val private = !canShowSender(notification)
        NowBarStack.activeAmbientPulse.value =
            NowBarStack.AmbientPulse(
                ++pulseId,
                notification.sbn.notification.smallIcon,
                if (private) null else sender(notification),
                if (private) null else text(notification),
            )
    }

    private fun canShow(notification: NotificationEntry): Boolean {
        val notificationUser = notification.sbn.userId
        return (notificationUser == UserHandle.USER_ALL ||
            lockscreenUsers.isCurrentProfile(notificationUser)) &&
            !visibility.shouldHideNotificationOnKeyguard(notification)
    }

    private fun refreshPrivacy() {
        val notification = entry ?: return
        val pulse = NowBarStack.activeAmbientPulse.value ?: return
        if (userId != lockscreenUsers.currentUserId || !canShow(notification)) {
            finish()
        } else if ((pulse.sender != null || pulse.text != null) && !canShowSender(notification)) {
            NowBarStack.activeAmbientPulse.value = pulse.copy(sender = null, text = null)
        }
    }

    private fun canShowSender(notification: NotificationEntry): Boolean =
        lockscreenUsers.getRedactionType(notification) == REDACTION_TYPE_NONE &&
            !notification.isSensitive.value &&
            !sensitiveNotifications.shouldProtectNotification(notification)

    /** Sender of the newest message, else the notification's title (e.g. the mail sender). */
    private fun sender(notification: NotificationEntry): String? {
        val n = notification.sbn.notification
        return NotificationHelper.getMessagingStyleMessages(n)?.firstOrNull()?.senderPerson?.name.line()
            ?: n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).line()
            ?: n.extras.getCharSequence(Notification.EXTRA_TITLE).line()
    }

    /** Text of the newest message, else the notification's text. */
    private fun text(notification: NotificationEntry): String? {
        val n = notification.sbn.notification
        return NotificationHelper.getMessagingStyleMessages(n)?.firstOrNull()?.text.line()
            ?: n.extras.getCharSequence(Notification.EXTRA_TEXT).line()
            ?: n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).line()
    }

    private fun CharSequence?.line(): String? =
        this?.toString()?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
}
