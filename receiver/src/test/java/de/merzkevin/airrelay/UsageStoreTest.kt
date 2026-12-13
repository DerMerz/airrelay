/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay

import android.content.Context
import de.merzkevin.airrelay.core.FreeTrialRules
import de.merzkevin.airrelay.core.RatingState
import de.merzkevin.airrelay.core.RatingStore
import de.merzkevin.airrelay.core.TrialCounter
import de.merzkevin.airrelay.core.UsagePrefs
import de.merzkevin.airrelay.core.freeTransfersLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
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

    /** A damaged counter (another type under the key, or out of range) reads as 0 or clamped, and the next count repairs it. */
    @Test
    fun aDamagedCounterReadsAsZeroAndIsRepaired() {
        val app = RuntimeEnvironment.getApplication()
        val raw = app.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE)
        assertTrue(raw.edit().putString(UsagePrefs.KEY_TRIAL_USED, "kaputt").commit())
        assertEquals(0, TrialCounter(UsageStore(app)).used)
        assertTrue(TrialCounter(UsageStore(app)).countOne())
        assertEquals(1, raw.getInt(UsagePrefs.KEY_TRIAL_USED, -1))
        assertTrue(raw.edit().putInt(UsagePrefs.KEY_TRIAL_USED, -7).commit())
        assertEquals(0, TrialCounter(UsageStore(app)).used)
        assertTrue(raw.edit().putInt(UsagePrefs.KEY_TRIAL_USED, 99).commit())
        assertEquals(FreeTrialRules.FREE_TRANSFERS, TrialCounter(UsageStore(app)).used)
    }

    /** Runs [block] while the SharedPreferences folder cannot be written (a full or broken disk). */
    private fun <T> withReadOnlyPrefs(block: () -> T): T {
        val app = RuntimeEnvironment.getApplication()
        val dir = File(app.dataDir, "shared_prefs")
        assertTrue("the prefs file is where this test expects it: $dir", File(dir, UsagePrefs.FILE + ".xml").isFile)
        assertTrue(dir.setWritable(false, false))
        try {
            return block()
        } finally {
            dir.setWritable(true, false)
        }
    }

    /**
     * Nachprüfung 10.12. II, Befund 1, on the real SharedPreferences: their commit() keeps a value
     * in memory when the disk write fails. One transfer and three counts that could not be
     * stored must still read 1 (before the fix: 4, and the next count stored 5, two free
     * transfers instead of three).
     */
    @Test
    fun countsThatCouldNotBeStoredDoNotEatFreeTransfers() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(TrialCounter(UsageStore(app)).countOne())
        withReadOnlyPrefs {
            repeat(3) {
                assertFalse("the disk write fails", TrialCounter(UsageStore(app)).countOne())
                assertEquals("failed count ${it + 1}: still one used", 1, TrialCounter(UsageStore(app)).used)
            }
            assertFalse(TrialCounter(UsageStore(app)).refundOne())
            assertEquals("a failed give-back gives nothing back either", 1, TrialCounter(UsageStore(app)).used)
        }
        assertEquals(2, freeTransfersLeft(TrialCounter(UsageStore(app)).used))
        assertTrue(TrialCounter(UsageStore(app)).countOne())
        val raw = app.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE)
        assertEquals("the next count stores 2", 2, raw.getInt(UsagePrefs.KEY_TRIAL_USED, -1))
        assertEquals(1, freeTransfersLeft(TrialCounter(UsageStore(app)).used))
    }

    /** The rating state on the same disk: a save that could not be stored changes nothing. */
    @Test
    fun aRatingSaveThatCouldNotBeStoredChangesNothing() {
        val app = RuntimeEnvironment.getApplication()
        val stored = RatingState(successDays = 2, lastSuccessDay = 10)
        assertTrue(RatingStore(UsageStore(app)).save(stored))
        withReadOnlyPrefs {
            assertFalse(RatingStore(UsageStore(app)).save(stored.copy(successDays = 3, laterCount = 1, laterDay = 11, done = true)))
            assertEquals(stored, RatingStore(UsageStore(app)).load())
        }
        assertEquals(stored, RatingStore(UsageStore(app)).load())
    }
}
