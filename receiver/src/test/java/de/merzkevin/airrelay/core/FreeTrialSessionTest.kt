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
    private var countFails = 0

    private val timer = FreeTrialSession.Timer { delayMs, run -> due += (now + delayMs) to run }
    private val actions = object : FreeTrialSession.Actions {
        override fun changed() { changed++ }
        override fun warn() { warned++ }
        override fun timeUp() { timeUps++ }
        override fun countFailed() { countFails++ }
        override fun freeEnded() {
            freeEnds++
            hlsPlaying = false
        }
    }

    private var freeEnds = 0
    /** The HLS player as the service drives it: /play starts it, freeEnded stops it (hls?.stop()). */
    private var hlsPlaying = false

    /** The player's report "ready" (hlsReporter): counts only while the player still runs. */
    private fun FreeTrialSession.hlsReady() {
        if (hlsPlaying) {
            onMediaArrived()
        }
    }

    /** A sender asks and, if it is let in, its first picture arrives (the transfer really runs). */
    private fun FreeTrialSession.senderWithPicture() {
        onSenderAsks()
        onMediaArrived()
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

    /** Prüfbericht 84e2400, Befund 1: the sender leaves while the player still buffers. */
    @Test
    fun anHlsVideoThatIsNotReadyWhenTheSenderLeavesIsStopped() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        assertTrue(LicenseGate.admitsSender())
        hlsPlaying = true
        t.onLastSenderGone()
        assertFalse("an uncounted free transfer ended, the player must not run on", hlsPlaying)
        assertEquals(1, freeEnds)
        t.hlsReady()
        advance(60 * min)
        assertEquals(0, LicenseGate.trialUsed)
        assertEquals(null, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    /** Prüfbericht 84e2400, Befund 2 (since 0.1.8): a counted video outlived its sender without a limit. */
    @Test
    fun aPlayingHlsVideoStopsWithItsSender() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onSenderAsks()
        hlsPlaying = true
        t.hlsReady()
        assertEquals(1, LicenseGate.trialUsed)
        advance(3 * min)
        t.onLastSenderGone()
        assertFalse("the free transfer is over, so is its video", hlsPlaying)
        assertEquals(1, freeEnds)
        assertEquals(0, timeUps)
    }

    /** Prüfbericht 84e2400, Befund 3: the old player can no longer count the next sender's transfer. */
    @Test
    fun theOldPlayerDoesNotCountTheNextTransfer() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onSenderAsks()
        hlsPlaying = true
        t.hlsReady()
        t.onLastSenderGone()
        t.onSenderAsks()
        t.hlsReady()
        assertEquals("the next transfer waits for its own picture", 1, LicenseGate.trialUsed)
        t.onMediaArrived()
        assertEquals(2, LicenseGate.trialUsed)
    }

    /** Subscribers keep what plays when the sender goes: no stop, as before. */
    @Test
    fun aSubscriberIsNotStoppedWhenTheSenderLeaves() {
        val t = session(FreeTrialTest.MemoryStore())
        LicenseGate.access = Access.UNLOCKED
        t.onSenderAsks()
        hlsPlaying = true
        t.onLastSenderGone()
        assertTrue(hlsPlaying)
        LicenseGate.access = Access.OFFER
        t.onSenderAsks()
        t.hlsReady()
        LicenseGate.access = Access.UNLOCKED
        t.onLastSenderGone()
        assertTrue("subscribed during the free transfer: plays on", hlsPlaying)
        assertEquals(0, freeEnds)
    }

    /** A sender that came back in the meantime keeps the running transfer and its video. */
    @Test
    fun aSenderThatCameBackKeepsTheVideo() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onSenderAsks()
        hlsPlaying = true
        t.onLastSenderGone { false }
        assertTrue(hlsPlaying)
        assertEquals(0, freeEnds)
    }

    @Test
    fun threeFreeTransfersThenTheFourthIsRefused() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        assertEquals(0, LicenseGate.trialUsed)
        for (i in 1..3) {
            assertEquals("between transfers: lock screen with the offer (N5)", Entitlement.LOCKED, LicenseGate.current())
            assertFalse(LicenseGate.admitsSender())
            t.senderWithPicture()
            assertTrue("free transfer $i lets the sender in", LicenseGate.admitsSender())
            assertEquals(Entitlement.UNLOCKED, LicenseGate.current())
            assertEquals(i, LicenseGate.trialUsed)
            assertEquals(i, disk.ints[UsagePrefs.KEY_TRIAL_USED])
            advance(3 * min)
            t.onLastSenderGone()
            assertFalse(LicenseGate.admitsSender())
            assertEquals(null, LicenseGate.trialLock)
        }
        t.senderWithPicture()
        assertFalse("the fourth sender is refused", LicenseGate.admitsSender())
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        assertEquals(3, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(0, timeUps)
    }

    @Test
    fun aFreeTransferWarnsAfterFourteenMinutesAndEndsAfterFifteen() {
        val t = session(FreeTrialTest.MemoryStore())
        t.senderWithPicture()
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

    /** After a time-up the next free transfer starts on the button on the TV (Befund 3), and it clears the reason. */
    @Test
    fun theNextFreeTransferClearsTheLockReason() {
        val t = session(FreeTrialTest.MemoryStore())
        t.senderWithPicture()
        advance(15 * min + FreeTrialRules.TICK_MS)
        assertEquals(TrialDecision.TIME_UP, LicenseGate.trialLock)
        t.onLastSenderGone()
        t.continueFree()
        assertEquals(null, LicenseGate.trialLock)
        t.senderWithPicture()
        assertTrue(LicenseGate.admitsSender())
        assertEquals(null, LicenseGate.trialLock)
        assertEquals(2, LicenseGate.trialUsed)
    }

    // ---- Befund 3 (Prüfer 10.12.): the iPhone reconnects by itself after a time-up ----

    private fun timedOut(disk: FreeTrialTest.MemoryStore): FreeTrialSession {
        val t = session(disk)
        t.senderWithPicture()
        advance(15 * min + FreeTrialRules.TICK_MS)
        assertEquals(1, timeUps)
        assertEquals(TrialDecision.TIME_UP, LicenseGate.trialLock)
        assertTrue(due.isEmpty())
        return t
    }

    @Test
    fun anIPhoneThatReconnectsByItselfAfterATimeUpUsesNoFreeTransfer() {
        val disk = FreeTrialTest.MemoryStore()
        val t = timedOut(disk)
        val timeUpAt = now - FreeTrialRules.TICK_MS // the tick at 15 minutes ended it
        val changedBefore = changed
        // the iPhone asks again and again, ten seconds apart, through the whole quiet time
        var held = 0
        while (now + 10_000 < timeUpAt + FreeTrialRules.RECONNECT_QUIET_MS) {
            advance(10_000)
            t.senderWithPicture()
            held++
            assertFalse("request $held is held", LicenseGate.admitsSender())
            assertEquals("request $held counts nothing", 1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
            assertEquals(1, LicenseGate.trialUsed)
            assertEquals("the lock screen keeps its line", TrialDecision.TIME_UP, LicenseGate.trialLock)
            assertEquals(-1L, LicenseGate.freeSinceMs)
        }
        assertTrue("$held requests held", held >= 29)
        assertTrue("no timer for a held request", due.isEmpty())
        assertEquals("a held request changes nothing on screen by itself", changedBefore, changed)
        // the last moment of the 5 minutes, counted from the time-up: still held
        advance(timeUpAt + FreeTrialRules.RECONNECT_QUIET_MS - 1 - now)
        t.senderWithPicture()
        assertFalse("1 ms before the end of the quiet time: held", LicenseGate.admitsSender())
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        // Nachprüfung 10.12., Befund 3: the held requests never extend the hold. 5 minutes after
        // the time-up the next request starts the next free transfer, although the iPhone never paused
        advance(1)
        t.senderWithPicture()
        assertTrue("the hold ends 5 minutes after the time-up", LicenseGate.admitsSender())
        assertEquals(2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(null, LicenseGate.trialLock)
    }

    /** Befund 3 of the Nachprüfung: an iPhone that retries for an hour is held 5 minutes at most. */
    @Test
    fun anIPhoneThatNeverStopsRetryingIsHeldFiveMinutesAtMost() {
        for (gap in listOf(1_000L, 59_000L, FreeTrialRules.RECONNECT_QUIET_MS - 1)) {
            noSubscription()
            timeUps = 0
            due.clear()
            val disk = FreeTrialTest.MemoryStore()
            val t = timedOut(disk)
            val timeUpAt = now - FreeTrialRules.TICK_MS
            var admittedAt = -1L
            while (now < timeUpAt + 60 * min) {
                advance(gap)
                t.senderWithPicture()
                if (LicenseGate.admitsSender()) {
                    admittedAt = now
                    break
                }
            }
            assertTrue("gap $gap: admitted within the hour", admittedAt >= 0)
            assertTrue("gap $gap: held at least the quiet time", admittedAt - timeUpAt >= FreeTrialRules.RECONNECT_QUIET_MS)
            assertTrue("gap $gap: held at most one gap longer than the quiet time, got ${admittedAt - timeUpAt} ms",
                admittedAt - timeUpAt < FreeTrialRules.RECONNECT_QUIET_MS + gap)
            assertEquals("gap $gap: exactly one more free transfer", 2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        }
    }

    @Test
    fun theQuietTimeCountsFromTheEndOfTheFifteenMinutes() {
        val disk = FreeTrialTest.MemoryStore()
        val t = timedOut(disk)
        advance(FreeTrialRules.RECONNECT_QUIET_MS - FreeTrialRules.TICK_MS - 1)
        t.senderWithPicture()
        assertFalse("just inside the quiet time: held", LicenseGate.admitsSender())
        noSubscription()
        timeUps = 0
        val disk2 = FreeTrialTest.MemoryStore()
        val t2 = timedOut(disk2)
        advance(FreeTrialRules.RECONNECT_QUIET_MS)
        t2.senderWithPicture()
        assertTrue("the quiet time is over: the next free transfer starts", LicenseGate.admitsSender())
        assertEquals(2, disk2.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    @Test
    fun theButtonOnTheTvStartsTheNextFreeTransferAtOnce() {
        val disk = FreeTrialTest.MemoryStore()
        val t = timedOut(disk)
        advance(10_000)
        t.senderWithPicture()
        assertFalse(LicenseGate.admitsSender())
        val changedBefore = changed
        t.continueFree()
        assertEquals("the screen hears of it", changedBefore + 1, changed)
        assertEquals("the reason goes", null, LicenseGate.trialLock)
        assertEquals("nothing counted by the button itself", 1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        advance(3_000)
        t.senderWithPicture()
        assertTrue("the iPhone's next request starts it", LicenseGate.admitsSender())
        assertEquals(2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(now, LicenseGate.freeSinceMs)
        // and it is limited and held again like the first
        advance(15 * min + FreeTrialRules.TICK_MS)
        assertEquals(2, timeUps)
        advance(10_000)
        t.senderWithPicture()
        assertFalse(LicenseGate.admitsSender())
        assertEquals(2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    @Test
    fun theButtonDoesNothingWithoutATimeUp() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.continueFree()
        assertEquals("fresh: nothing", 0, changed)
        t.senderWithPicture()
        val c1 = changed
        t.continueFree()
        assertEquals("while a transfer runs: nothing", c1, changed)
        assertTrue(LicenseGate.admitsSender())
        advance(3 * min)
        t.onLastSenderGone()
        val c2 = changed
        t.continueFree()
        assertEquals("after a normal end: nothing", c2, changed)
        // all used: the button cannot bring a free transfer back
        noSubscription()
        val used = FreeTrialTest.MemoryStore().also { it.ints[UsagePrefs.KEY_TRIAL_USED] = FreeTrialRules.FREE_TRANSFERS }
        val t3 = session(used)
        t3.senderWithPicture()
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        val c3 = changed
        t3.continueFree()
        assertEquals(c3, changed)
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        t3.senderWithPicture()
        assertFalse(LicenseGate.admitsSender())
        assertEquals(FreeTrialRules.FREE_TRANSFERS, used.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    @Test
    fun aSubscriberIsNeverHeld() {
        val disk = FreeTrialTest.MemoryStore()
        val t = timedOut(disk)
        LicenseGate.access = Access.UNLOCKED
        advance(10_000)
        t.senderWithPicture()
        assertTrue("bought on the lock screen: the iPhone gets in at once", LicenseGate.admitsSender())
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    /** After the third free transfer ran out the reconnect is refused as before ("all used"). */
    @Test
    fun afterTheLastFreeTransferRanOutTheReconnectIsRefusedAsBefore() {
        val disk = FreeTrialTest.MemoryStore().also { it.ints[UsagePrefs.KEY_TRIAL_USED] = 2 }
        val t = session(disk)
        t.senderWithPicture()
        assertEquals(3, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        advance(15 * min + FreeTrialRules.TICK_MS)
        assertEquals(TrialDecision.TIME_UP, LicenseGate.trialLock)
        advance(10_000)
        t.senderWithPicture()
        assertFalse(LicenseGate.admitsSender())
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        assertEquals(3, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    /** The hold lives in memory only (nothing stored, older builds see nothing): a new process starts clean. */
    @Test
    fun theHoldIsNotStored() {
        val disk = FreeTrialTest.MemoryStore()
        timedOut(disk)
        val keys = disk.ints.keys.toSet()
        assertEquals("only the counter is on disk", setOf(UsagePrefs.KEY_TRIAL_USED), keys)
        assertTrue("nothing else is written", disk.longs.isEmpty() && disk.booleans.isEmpty())
        noSubscription()
        val t = session(disk)
        advance(10_000)
        t.senderWithPicture()
        assertTrue(LicenseGate.admitsSender())
        assertEquals(2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    /** [reconnectHeld] over every decision and quiet time, against a table written by hand. */
    @Test
    fun reconnectHeldMatchesTheTableForEveryCombination() {
        val q = FreeTrialRules.RECONNECT_QUIET_MS
        val quiet = listOf<Long?>(null, -1L, 0L, 1L, q - 1, q, q + 1, 24L * 60 * min)
        // only START_FREE is ever held, and only for 0 <= quiet < q
        val heldQuiet = setOf<Long?>(0L, 1L, q - 1)
        var cases = 0
        for (d in TrialDecision.values()) for (ms in quiet) {
            val expected = d == TrialDecision.START_FREE && ms in heldQuiet
            assertEquals("$d quiet=$ms", expected, reconnectHeld(d, ms))
            cases++
        }
        assertEquals(6 * 8, cases)
        assertEquals(5L * 60 * 1000, q)
    }

    @Test
    fun aSubscriptionBeatsTheTrialAndCountsNothing() {
        for (sub in listOf({ LicenseGate.access = Access.UNLOCKED }, { LicenseGate.testPackage = true })) {
            noSubscription()
            sub()
            val disk = FreeTrialTest.MemoryStore()
            val t = session(disk)
            t.senderWithPicture()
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
        t.senderWithPicture()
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
        t.senderWithPicture()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        LicenseGate.access = Access.UNLOCKED
        t.onLastSenderGone()
        assertEquals(0, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    @Test
    fun aTransferThatEndsWithoutSubscriptionStaysCounted() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.senderWithPicture()
        t.onLastSenderGone()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(1, LicenseGate.trialUsed)
    }

    @Test
    fun theCounterSurvivesARestart() {
        val disk = FreeTrialTest.MemoryStore()
        // each noSubscription() is a new process: LicenseGate starts closed, the counter is on disk
        session(disk).senderWithPicture()
        noSubscription()
        session(disk).senderWithPicture()
        noSubscription()
        val t = session(disk)
        assertEquals(2, LicenseGate.trialUsed)
        t.senderWithPicture()
        t.onLastSenderGone()
        noSubscription()
        session(disk).senderWithPicture()
        assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
        assertFalse(LicenseGate.admitsSender())
    }

    @Test
    fun aSecondConnectionDuringAFreeTransferIsNotCounted() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.senderWithPicture()
        advance(5 * min)
        t.senderWithPicture() // mirroring to video: a second connection while the first is open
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
        t.senderWithPicture()
        advance(10 * min)
        t.onLastSenderGone()
        t.senderWithPicture() // nothing of the timer ran in between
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
        t.senderWithPicture()
        advance(10 * min)
        t.senderWithPicture()
        t.onLastSenderGone { false }
        assertTrue(LicenseGate.admitsSender())
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        advance(5 * min + FreeTrialRules.TICK_MS)
        assertEquals("still limited to 15 minutes from the first start", 1, timeUps)
    }

    /** A count that cannot be stored ends the transfer at its first picture: nothing runs uncounted. */
    @Test
    fun aFailedWriteEndsTheTransferAtThePicture() {
        val disk = FreeTrialTest.MemoryStore(failWrites = true)
        val t = session(disk)
        t.onSenderAsks()
        assertTrue(LicenseGate.admitsSender())
        t.onMediaArrived()
        assertEquals("stopped once", 1, countFails)
        assertFalse(LicenseGate.admitsSender())
        assertEquals(-1L, LicenseGate.freeSinceMs)
        assertEquals(0, LicenseGate.trialUsed)
        assertFalse(disk.contains(UsagePrefs.KEY_TRIAL_USED))
        advance(20 * min)
        assertEquals("its ticks do nothing", 0, timeUps)
    }

    // ---- T-AIRRELAY-GRATISPROBE 13.12.: counted only when picture or sound arrives ----

    @Test
    fun aConnectionThatBreaksOffBeforeThePictureCountsNothing() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        repeat(5) {
            t.onSenderAsks()
            assertTrue("the sender is let in to try", LicenseGate.admitsSender())
            advance(20_000)
            t.onLastSenderGone()
        }
        assertEquals(null, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(0, LicenseGate.trialUsed)
        assertEquals(3, freeTransfersLeft(LicenseGate.trialUsed))
        assertEquals(0, countFails)
    }

    @Test
    fun thePictureCountsOncePerTransfer() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        assertEquals(null, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        val c = changed
        t.onMediaArrived()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        assertEquals(1, LicenseGate.trialUsed)
        assertEquals("the counter on screen is redrawn", c + 1, changed)
        repeat(4) { t.onMediaArrived() } // first frame after a pause, sound, HLS ready
        t.onSenderAsks() // second connection of the same iPhone
        t.onMediaArrived()
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        t.onLastSenderGone()
        t.onMediaArrived() // a late frame after the end
        assertEquals(1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    /** The 15 minutes run from the sender's start, not from the picture. */
    @Test
    fun theLimitRunsFromTheStartNotFromThePicture() {
        val t = session(FreeTrialTest.MemoryStore())
        t.onSenderAsks()
        advance(2 * min)
        t.onMediaArrived()
        advance(13 * min + FreeTrialRules.TICK_MS)
        assertEquals(1, timeUps)
    }

    /** 0..4 free transfers used (4: an out-of-range value on disk): what the next sender gets. */
    @Test
    fun zeroToFourUsedTransfers() {
        for (used in 0..4) {
            noSubscription()
            val disk = FreeTrialTest.MemoryStore().also { it.ints[UsagePrefs.KEY_TRIAL_USED] = used }
            val t = session(disk)
            assertEquals("$used used", minOf(used, 3), LicenseGate.trialUsed)
            assertEquals(maxOf(3 - used, 0), freeTransfersLeft(LicenseGate.trialUsed))
            t.senderWithPicture()
            if (used < 3) {
                assertTrue("$used used: let in", LicenseGate.admitsSender())
                assertEquals(used + 1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
                assertEquals(null, LicenseGate.trialLock)
            } else {
                assertFalse("$used used: refused", LicenseGate.admitsSender())
                assertEquals(TrialDecision.USED_UP, LicenseGate.trialLock)
                assertEquals(Entitlement.LOCKED, LicenseGate.current())
                assertEquals(used, disk.ints[UsagePrefs.KEY_TRIAL_USED])
            }
        }
    }

    /** A subscription that ends after the trial: the free transfers left before it are still there, none more. */
    @Test
    fun aSubscriptionThatEndsLeavesTheFreeTransfersThatWereLeft() {
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.senderWithPicture()
        t.onLastSenderGone()
        LicenseGate.access = Access.UNLOCKED
        repeat(5) {
            t.senderWithPicture()
            assertTrue(LicenseGate.admitsSender())
            t.onLastSenderGone()
        }
        assertEquals("subscribed transfers count nothing", 1, disk.ints[UsagePrefs.KEY_TRIAL_USED])
        LicenseGate.access = Access.OFFER
        assertEquals(Entitlement.LOCKED, LicenseGate.current())
        assertEquals(2, freeTransfersLeft(LicenseGate.trialUsed))
        t.senderWithPicture()
        assertTrue(LicenseGate.admitsSender())
        assertEquals(2, disk.ints[UsagePrefs.KEY_TRIAL_USED])
    }

    /** Free transfers running when the subscription arrives are not counted at the picture. */
    @Test
    fun aSubscriptionBeforeThePictureCountsNothing() {
        LicenseGate.access = Access.CHECKING
        val disk = FreeTrialTest.MemoryStore()
        val t = session(disk)
        t.onSenderAsks()
        LicenseGate.access = Access.UNLOCKED
        t.onMediaArrived()
        assertEquals(null, disk.ints[UsagePrefs.KEY_TRIAL_USED])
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
