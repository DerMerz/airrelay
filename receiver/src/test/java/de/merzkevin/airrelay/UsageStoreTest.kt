/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay

import android.content.Context
import de.merzkevin.airrelay.core.TrialCounter
import de.merzkevin.airrelay.core.UsagePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The trial counter in real SharedPreferences: read back by a new store, as after a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UsageStoreTest {

    @Test
    fun counterSurvivesANewStoreInstance() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(0, TrialCounter(UsageStore(app)).used)
        assertTrue(TrialCounter(UsageStore(app)).countOne())
        assertEquals(1, TrialCounter(UsageStore(app)).used)
        val raw = app.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE)
        assertEquals(1, raw.getInt(UsagePrefs.KEY_TRIAL_USED, -1))
        // given back (subscription confirmed during the transfer): still an int on disk
        assertTrue(TrialCounter(UsageStore(app)).refundOne())
        assertEquals(0, TrialCounter(UsageStore(app)).used)
        assertEquals(0, raw.getInt(UsagePrefs.KEY_TRIAL_USED, -1))
    }
}
