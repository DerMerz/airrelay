/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay

import android.annotation.TargetApi
import android.app.Notification
import android.app.PendingIntent
import android.content.Context

/**
 * The "open the app" alert of [ReceiverService] (Android 10+, see needsFullScreenAlert). The
 * whole text is shown, not only its first line (Nachprüfung 10.12. II, Befund 2): the refusal
 * texts are up to two sentences long, and the second one says what to do. BigTextStyle carries
 * them; the collapsed line keeps the same text (OpenAlertTest).
 */
@TargetApi(29)
fun openAlertNotification(c: Context, channelId: String, text: String, open: PendingIntent, timeoutMs: Long): Notification =
    Notification.Builder(c, channelId)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(c.getString(R.string.app_name))
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setCategory(Notification.CATEGORY_CALL)
        .setFullScreenIntent(open, true)
        .setContentIntent(open)
        .setAutoCancel(true)
        .setTimeoutAfter(timeoutMs)
        .build()
