/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-AIRRELAY-GRATISPROBE. The full cross product subscribed x used (0..4) x time is compared
 * with the hand-written table trial-table.txt; the number of cases is pinned, and a wrong rule
 * must be caught by the table (counter-check).
 */
class FreeTrialTest {

    private val times = linkedMapOf<String, Long?>(
        "START" to null, "5m" to 5 * MIN, "14m30" to 14 * MIN + 30_000L, "16m" to 16 * MIN,
        "14m59" to 15 * MIN - 1_000L, "15m" to 15 * MIN, "15m01" to 15 * MIN + 1_000L,
    )

    private data class Case(val subscribed: Boolean, val used: Int, val time: String)

    private fun table(): Map<Case, TrialDecision> =
        javaClass.getResourceAsStream("trial-table.txt")!!.bufferedReader().readLines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val p = line.split(Regex("\\s+"))
                Case(p[0] == "yes", p[1].toInt(), p[2]) to TrialDecision.valueOf(p[3])
            }

    private fun crossProduct(): List<Case> =
        listOf(false, true).flatMap { s -> (0..4).flatMap { u -> times.keys.map { t -> Case(s, u, t) } } }

    private fun mismatches(rule: (Boolean, Int, Long?) -> TrialDecision): List<String> {
        val want = table()
        return crossProduct().mapNotNull { c ->
            val got = rule(c.subscribed, c.used, times.getValue(c.time))
            if (got != want[c]) "$c: want ${want[c]}, got $got" else null
        }
    }

    @Test
    fun tableCoversTheFullCrossProduct() {
        assertEquals(CASES, crossProduct().size)
        assertEquals(crossProduct().toSet(), table().keys)
        assertEquals(CASES, table().size)
    }

    @Test
    fun decisionMatchesTheTable() {
        val wrong = mismatches(::trialDecision)
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun wrongRulesAreCaughtByTheTable() {
        // four free transfers instead of three
        assertFalse(mismatches { s, u, t -> if (!s && t == null && u == 3) TrialDecision.START_FREE else trialDecision(s, u, t) }.isEmpty())
        // the trial beats the subscription
        assertFalse(mismatches { s, u, t ->
            val trial = trialDecision(false, u, t)
            if (s && (trial == TrialDecision.USED_UP || trial == TrialDecision.TIME_UP)) TrialDecision.SUBSCRIBED else trial
        }.isEmpty())
        // no warning
        assertFalse(mismatches { s, u, t -> trialDecision(s, u, t).let { if (it == TrialDecision.WARN) TrialDecision.FREE_RUNNING else it } }.isEmpty())
        // no time limit
        assertFalse(mismatches { s, u, t -> trialDecision(s, u, t).let { if (it == TrialDecision.TIME_UP) TrialDecision.FREE_RUNNING else it } }.isEmpty())
        // ends one second late (15:00 still runs)
        assertFalse(mismatches { s, u, t -> if (!s && t == 15 * MIN) TrialDecision.WARN else trialDecision(s, u, t) }.isEmpty())
        // ends one second early (14:59 already over)
        assertFalse(mismatches { s, u, t -> if (!s && t == 15 * MIN - 1_000L) TrialDecision.TIME_UP else trialDecision(s, u, t) }.isEmpty())
    }

    /** A missing, unreadable or out-of-range counter: missing and unreadable read 0, the rest is clamped to 0..3. */
    @Test
    fun aDamagedCounterIsReadAsZeroOrClamped() {
        assertEquals(0, TrialCounter(MemoryStore()).used)
        val broken = object : KeyValueStore by MemoryStore() {
            override fun getInt(key: String, default: Int): Int = throw ClassCastException("java.lang.String cannot be cast to java.lang.Integer")
        }
        assertEquals("unreadable: 0 used, three free transfers", 0, TrialCounter(broken).used)
        val expected = mapOf(-7 to 0, -1 to 0, 0 to 0, 2 to 2, 3 to 3, 4 to 3, 99 to 3, Int.MIN_VALUE to 0, Int.MAX_VALUE to 3)
        for ((stored, used) in expected) {
            val disk = MemoryStore().also { it.ints[UsagePrefs.KEY_TRIAL_USED] = stored }
            assertEquals("stored $stored", used, TrialCounter(disk).used)
            assertEquals("stored $stored", 3 - used, freeTransfersLeft(TrialCounter(disk).used))
        }
        val negative = MemoryStore().also { it.ints[UsagePrefs.KEY_TRIAL_USED] = -7 }
        assertTrue(TrialCounter(negative).countOne())
        assertEquals("the next count repairs it", 1, negative.disk[UsagePrefs.KEY_TRIAL_USED])
    }

    @Test
    fun boundariesOfTheWarningAndTheEnd() {
        assertEquals(TrialDecision.FREE_RUNNING, trialDecision(false, 1, 14 * MIN - 1))
        assertEquals(TrialDecision.WARN, trialDecision(false, 1, 14 * MIN))
        assertEquals(TrialDecision.WARN, trialDecision(false, 1, 15 * MIN - 1))
        assertEquals(TrialDecision.TIME_UP, trialDecision(false, 1, 15 * MIN))
    }

    @Test
    fun counterOnScreen() {
        assertEquals(listOf(3, 2, 1, 0, 0), (0..4).map(::freeTransfersLeft))
        assertEquals(3, freeTransfersLeft(-1))
    }

    @Test
    fun counterSurvivesARestartAndStartsAtThreeOnOldDevices() {
        val disk = MemoryStore()
        assertEquals("a device of an older build has no counter key: three free transfers", 0, TrialCounter(disk).used)
        assertTrue(TrialCounter(disk).countOne())
        assertTrue(TrialCounter(disk).countOne())
        // restart: a new counter over the same storage
        val afterRestart = TrialCounter(disk)
        assertEquals(2, afterRestart.used)
        assertEquals(TrialDecision.START_FREE, trialDecision(false, afterRestart.used, null))
        assertTrue(afterRestart.countOne())
        assertEquals(TrialDecision.USED_UP, trialDecision(false, TrialCounter(disk).used, null))
        assertEquals(setOf(UsagePrefs.KEY_TRIAL_USED), disk.ints.keys)
    }

    @Test
    fun aFailedWriteDoesNotCount() {
        val disk = MemoryStore(failWrites = true)
        assertFalse(TrialCounter(disk).countOne())
        assertEquals(0, TrialCounter(disk).used)
        assertFalse("a key that a failed write created is gone again", disk.contains(UsagePrefs.KEY_TRIAL_USED))
    }

    /**
     * The Prüfer's case (Nachprüfung 10.12. II, Befund 1) on a store that keeps failed writes in
     * memory as Android does: one transfer, three counts that could not be stored, then the disk
     * works again. The viewer still has two free transfers, and the next count stores 2, not 5.
     */
    @Test
    fun failedCountsDoNotEatFreeTransfers() {
        val disk = MemoryStore()
        assertTrue(TrialCounter(disk).countOne())
        disk.failWrites = true
        repeat(3) {
            assertFalse(TrialCounter(disk).countOne())
            assertEquals("count ${it + 1} failed: still one used", 1, TrialCounter(disk).used)
        }
        assertEquals(2, freeTransfersLeft(TrialCounter(disk).used))
        assertFalse("a failed give-back does not give back either", TrialCounter(disk).refundOne())
        assertEquals(1, TrialCounter(disk).used)
        disk.failWrites = false
        assertTrue(TrialCounter(disk).countOne())
        assertEquals(2, TrialCounter(disk).used)
        assertEquals(2, disk.disk[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(1, freeTransfersLeft(TrialCounter(disk).used))
    }

    /** The same for the rating state: a failed save leaves the state that is stored. */
    @Test
    fun aFailedRatingSaveLeavesTheStoredState() {
        val disk = MemoryStore()
        val store = RatingStore(disk)
        val stored = RatingState(successDays = 2, lastSuccessDay = 10, laterCount = 0, laterDay = -1, done = false)
        assertTrue(store.save(stored))
        disk.failWrites = true
        assertFalse(store.save(stored.copy(successDays = 3, lastSuccessDay = 11, laterCount = 1, laterDay = 11, done = true)))
        assertEquals(stored, store.load())
        // keys that were missing before the failed save are missing again
        val fresh = MemoryStore(failWrites = true)
        assertFalse(RatingStore(fresh).save(stored))
        assertEquals(RatingState(), RatingStore(fresh).load())
        assertTrue(UsagePrefs.KEYS.none { fresh.contains(it) })
    }

    /**
     * Stand-in for SharedPreferences, also used by the rating tests. A failed write behaves as
     * Android's does (SharedPreferencesImpl: commitToMemory, then the disk write fails, commit()
     * says false): the values are in memory all the same and every reader sees them (Nachprüfung
     * 10.12. II, Befund 1). [failWrites] can be switched on and off, as a full disk comes and goes.
     */
    class MemoryStore(var failWrites: Boolean = false) : KeyValueStore {
        val ints = HashMap<String, Int>()
        val longs = HashMap<String, Long>()
        val booleans = HashMap<String, Boolean>()
        /** What a new process would read: only what a successful commit wrote. */
        val disk = HashMap<String, Any>()
        override fun getInt(key: String, default: Int) = ints[key] ?: default
        override fun getLong(key: String, default: Long) = longs[key] ?: default
        override fun getBoolean(key: String, default: Boolean) = booleans[key] ?: default
        override fun contains(key: String) = key in ints || key in longs || key in booleans
        override fun putAll(ints: Map<String, Int>, longs: Map<String, Long>, booleans: Map<String, Boolean>): Boolean {
            this.ints += ints
            this.longs += longs
            this.booleans += booleans
            return persist()
        }
        override fun remove(keys: Set<String>): Boolean {
            ints -= keys
            longs -= keys
            booleans -= keys
            return persist()
        }
        private fun persist(): Boolean {
            if (failWrites) {
                return false
            }
            disk.clear()
            disk += ints
            disk += longs
            disk += booleans
            return true
        }
    }

    companion object {
        const val MIN = 60_000L
        /** 2 subscription states x 5 counter values x 7 times. */
        const val CASES = 2 * 5 * 7
    }
}
