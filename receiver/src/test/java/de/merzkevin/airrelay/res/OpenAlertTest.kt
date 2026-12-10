/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import de.merzkevin.airrelay.MainActivity
import de.merzkevin.airrelay.R
import de.merzkevin.airrelay.core.RefusalAlert
import de.merzkevin.airrelay.openAlertNotification
import de.merzkevin.airrelay.refusalAlertText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Nachprüfung 10.12. II, Befund 2: the "open the app" alert shows its whole text, not only the
 * first line. trial_not_started is two sentences (161 characters in German, a line break in
 * Japanese); the second one says what to do. Every alert text in all 12 languages goes into
 * BigTextStyle unchanged, and the collapsed line carries the same text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenAlertTest {

    @Test
    fun everyAlertShowsItsWholeText() {
        var checked = 0
        for (lang in listOf("en") + StringRes.LOCALES) {
            RuntimeEnvironment.setQualifiers("+$lang")
            val c = RuntimeEnvironment.getApplication()
            val open = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val texts = RefusalAlert.values().map { refusalAlertText(c, it) } + c.getString(R.string.alert_mirroring)
            for (text in texts) {
                val n = openAlertNotification(c, "open_request", text, open, 60_000L)
                assertEquals("$lang: not in BigTextStyle: $text", Notification.BigTextStyle::class.java.name,
                    n.extras.getString(Notification.EXTRA_TEMPLATE))
                assertEquals("$lang: the expanded text is cut", text, n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
                assertEquals("$lang: the collapsed line differs", text, n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                assertEquals(c.getString(R.string.app_name), n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertEquals("open_request", n.channelId)
                assertTrue("$lang: the alert no longer opens the app", n.fullScreenIntent === open && n.contentIntent === open)
                checked++
            }
        }
        assertEquals(12 * (RefusalAlert.values().size + 1), checked)
    }
}
