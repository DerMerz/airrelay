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

    private val times = linkedMapOf<String, Long?>("START" to null, "5m" to 5 * MIN, "14m30" to 14 * MIN + 30_000L, "16m" to 16 * MIN)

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
    }

    /** Stand-in for SharedPreferences, also used by the rating tests. */
    class MemoryStore(private val failWrites: Boolean = false) : KeyValueStore {
        val ints = HashMap<String, Int>()
        val longs = HashMap<String, Long>()
        val booleans = HashMap<String, Boolean>()
        override fun getInt(key: String, default: Int) = ints[key] ?: default
        override fun getLong(key: String, default: Long) = longs[key] ?: default
        override fun getBoolean(key: String, default: Boolean) = booleans[key] ?: default
        override fun putAll(ints: Map<String, Int>, longs: Map<String, Long>, booleans: Map<String, Boolean>): Boolean {
            if (failWrites) {
                return false
            }
            this.ints += ints
            this.longs += longs
            this.booleans += booleans
            return true
        }
    }

    companion object {
        const val MIN = 60_000L
        /** 2 subscription states x 5 counter values x 4 times. */
        const val CASES = 2 * 5 * 4
    }
}
