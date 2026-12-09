/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The free trial as the receiver runs it (T-AIRRELAY-GRATISPROBE, Prüfer N3, N6, N7): what the
 * service does when a sender asks, while it runs, and when it goes, on a fake clock and timer.
 * The receiver service only forwards to [FreeTrialSession] (GuardsExistTest pins the calls).
 */
class FreeTrialSessionTest {

    private var now = 1_000_000L
    private val due = ArrayList<Pair<Long, () -> Unit>>()
    private var changed = 0
    private var warned = 0
    private var timeUps = 0

    private val timer = FreeTrialSession.Timer { delayMs, run -> due += (now + delayMs) to run }
    private val actions = object : FreeTrialSession.Actions {
        override fun changed() { changed++ }
        override fun warn() { warned++ }
        override fun timeUp() { timeUps++ }
    }

    /** Moves the clock forward, running every tick that falls due on the way, in order. */
    private fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
            due.remove(next)
            now = next.first
            next.second()
        }
        now = end
    }

    private fun session(store: KeyValueStore) = FreeTrialSession(TrialCounter(store), { now }, timer, actions).also { it.load() }

    private val saved = arrayOf<Any?>(LicenseGate.access, LicenseGate.testPackage, LicenseGate.trialUsed, LicenseGate.freeSinceMs, LicenseGate.trialLock)

    @Before fun noSubscription() {
        LicenseGate.access = Access.OFFER
        LicenseGate.testPackage = false
        LicenseGate.trialUsed = FreeTrialRules.FREE_TRANSFERS
        LicenseGate.freeSinceMs = -1
        LicenseGate.trialLock = null
    }

    @After fun restore() {
        LicenseGate.access = saved[0] as Access
        LicenseGate.testPackage = saved[1] as Boolean
        LicenseGate.trialUsed = saved[2] as Int
        LicenseGate.freeSinceMs = saved[3] as Long
        LicenseGate.trialLock = saved[4] as TrialDecision?
    }

    private val min = 60_000L

    @Test
    fun threeFreeTransfersThenTheFourthIsRefused() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        assertEquals(0, LicenseGate.trialUsed)
        for (i in 1..3) {
            assertEquals("between transfers: lock screen with the offer (N5)", Entitlement.LOCKED, LicenseGate.current())
            assertFalse(LicenseGate.admitsSender())
            t.onSenderAsks()
            assertTrue("free transfer $i lets the sender in", LicenseGate.admitsSender())
            assertEquals(Entitlement.UNLOCKED, LicenseGate.current())
            assertEquals(i, LicenseGate.trialUsed)
            assertEquals(i, disk.ints[UsagePrefs.KEY_TRIAL_USED])
            advance(3 * min)
            t.onLastSenderGone()
            assertFalse(LicenseGate.admitsSender())
            assertEquals(null, LicenseGate.trialLock)
        }
        t.onSenderAsks()
        assertFalse("the fourth sender is refused", LicenseGate.admitsSender())
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        assertEquals(3, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(0, timeUps)
    }

    @Test
    fun aFreeTransferWarnsAfterFourteenMinutesAndEndsAfterFifteen() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onSenderAsks()
        advance(14 * min - 1)
        assertEquals(0, warned)
        advance(FreeTrialRules.TICK_MS)
        assertTrue("warned within a tick after 14 minutes", warned > 0)
        assertEquals(0, timeUps)
        advance(min - FreeTrialRules.TICK_MS - 1)
        assertEquals(0, timeUps)
        assertTrue(LicenseGate.admitsSender())
        advance(FreeTrialRules.TICK_MS)
        assertEquals("the transfer is stopped once", 1, timeUps)
        assertEquals(TrialDecision.TIME_UP, LicenseGate.trialLock)
        assertFalse(LicenseGate.admitsSender())
        assertEquals(Entitlement.LOCKED, LicenseGate.current())
        assertTrue("no tick left after the end", due.isEmpty())
        advance(60 * min)
        assertEquals(1, timeUps)
    }

    @Test
    fun theNextFreeTransferClearsTheLockReason() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onSenderAsks()
        advance(15 * min + FreeTrialRules.TICK_MS)
        assertEquals(TrialDecision.TIME_UP, LicenseGate.trialLock)
        t.onLastSenderGone()
        t.onSenderAsks()
        assertTrue(LicenseGate.admitsSender())
        assertEquals(null, LicenseGate.trialLock)
        assertEquals(2, LicenseGate.trialUsed)
    }

    @Test
    fun aSubscriptionBeatsTheTrialAndCountsNothing() {
        for (sub in listOf({ LicenseGate.access = Access.UNLOCKED }, { LicenseGate.testPackage = true })) {
            noSubscription()
            sub()
            val disk = FreeTrialTest.MemoryStore()
            val t = session(disk)
            t.onSenderAsks()
            assertTrue(LicenseGate.admitsSender())
            assertEquals(null, disk.ints[UsagePrefs.KEY_TRIAL_USED])
            assertTrue("no timer for a subscriber", due.isEmpty())
            assertEquals(-1L, LicenseGate.freeSinceMs)
        }
    }

    /** Prüfer N7: a subscriber whose status is still being checked must not lose a free transfer. */
    @Test
    fun aSubscriptionConfirmedDuringAFreeTransferGivesItBack() {
        LicenseGate.access = Access.CHECKING
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        LicenseGate.access = Access.UNLOCKED
        advance(FreeTrialRules.TICK_MS)
        assertEquals(0, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(0, LicenseGate.trialUsed)
        assertEquals(-1L, LicenseGate.freeSinceMs)
        assertTrue(LicenseGate.admitsSender())
        assertEquals(0, timeUps)
        // and also when the sender is gone before the next tick
        LicenseGate.access = Access.CHECKING
        t.onSenderAsks()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        LicenseGate.access = Access.UNLOCKED
        t.onLastSenderGone()
        assertEquals(0, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    @Test
    fun aTransferThatEndsWithoutSubscriptionStaysCounted() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        t.onLastSenderGone()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(1, LicenseGate.trialUsed)
    }

    @Test
    fun theCounterSurvivesARestart() {
        val disk = FreeTrialTest.MemoryStore()
        // each noSubscription() is a new process: LicenseGate starts closed, the counter is on disk
        session(disk).onSenderAsks()
        noSubscription()
        session(disk).onSenderAsks()
        noSubscription()
        val t = session(disk)
        assertEquals(2, LicenseGate.trialUsed)
        t.onSenderAsks()
        t.onLastSenderGone()
        noSubscription()
        session(disk).onSenderAsks()
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        assertFalse(LicenseGate.admitsSender())
    }

    @Test
    fun aSecondConnectionDuringAFreeTransferIsNotCounted() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        advance(5 * min)
        t.onSenderAsks() // mirroring to video: a second connection while the first is open
        assertTrue(LicenseGate.admitsSender())
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        advance(10 * min + FreeTrialRules.TICK_MS)
        assertEquals("the limit runs from the first connection", 1, timeUps)
    }

    /**
     * Prüfer N6: the iPhone switches and comes back at once. The end of the old transfer must be
     * done before the new sender is asked, so the new one is counted and limited again.
     */
    @Test
    fun aSenderThatComesBackAtOnceStartsANewCountedTransfer() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        advance(10 * min)
        t.onLastSenderGone()
        t.onSenderAsks() // nothing of the timer ran in between
        assertEquals("counted", 2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals("its 15 minutes start now", now, LicenseGate.freeSinceMs)
        advance(15 * min - FreeTrialRules.TICK_MS - 1)
        assertEquals("the old transfer's ticks do nothing", 0, timeUps)
        advance(2 * FreeTrialRules.TICK_MS)
        assertEquals(1, timeUps)
    }

    /** The other order on two UxPlay threads: the new sender was let in by the running
     *  transfer before the old end arrived. It keeps that transfer and its limit. */
    @Test
    fun aSenderThatCameInBeforeTheOldEndKeepsTheRunningTransfer() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        advance(10 * min)
        t.onSenderAsks()
        t.onLastSenderGone { false }
        assertTrue(LicenseGate.admitsSender())
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        advance(5 * min + FreeTrialRules.TICK_MS)
        assertEquals("still limited to 15 minutes from the first start", 1, timeUps)
    }

    @Test
    fun aFailedWriteStartsNothing() {
        val t = session(FreeTrialTest.MemoryStore(failWrites = true))
        t.onSenderAsks()
        assertFalse(LicenseGate.admitsSender())
        assertTrue(due.isEmpty())
        assertEquals(0, changed)
    }

    @Test
    fun anEndWithoutRunningTransferChangesNothing() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onLastSenderGone()
        assertEquals(0, changed)
        t.tick(42)
        assertEquals(0, timeUps)
    }

    @Test
    fun refundNeverGoesBelowZero() {
        val disk = FreeTrialTest.MemoryStore()
        val c = TrialCounter(disk)
        assertTrue(c.refundOne())
        assertEquals(0, c.used)
    }
}
