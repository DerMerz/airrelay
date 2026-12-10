/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Nachprüfung 10.12. II, Befund 3: when the app asks for POST_NOTIFICATIONS, over every combination. */
class NotificationAskTest {

    @Test
    fun asksOnlyFromAndroid13WhenDeclaredAndNotGranted() {
        val sdks = listOf(24, 28, 29, 30, 32, 33, 34, 35, 36)
        val asked = ArrayList<List<Any>>()
        var cases = 0
        for (sdk in sdks) for (declared in listOf(false, true)) for (granted in listOf(false, true)) for (fresh in listOf(false, true)) {
            cases++
            if (asksForNotifications(sdk, declared, granted, fresh)) asked += listOf(sdk, declared, granted, fresh)
        }
        assertEquals(sdks.size * 8, cases)
        // Fire OS (API 30 at most), a granted permission, a recreated screen and an undeclared
        // permission (the Amazon build) never ask; Android 13, 14, 15, 16 of the Play build do
        assertEquals(listOf(33, 34, 35, 36).map { listOf(it, true, false, true) }, asked)
        assertEquals("android.permission.POST_NOTIFICATIONS", POST_NOTIFICATIONS)
    }
}
