/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [LicenseGate] with the free trial (Prüfer N3, N5) and the line above the offer ([lockLine],
 * Prüfer N7), over the full cross product, against tables written by hand.
 */
class LicenseGateTest {

    private val saved = arrayOf<Any?>(LicenseGate.access, LicenseGate.testPackage, LicenseGate.trialUsed, LicenseGate.freeSinceMs, LicenseGate.trialLock)

    @After fun restore() {
        LicenseGate.access = saved[0] as Access
        LicenseGate.testPackage = saved[1] as Boolean
        LicenseGate.trialUsed = saved[2] as Int
        LicenseGate.freeSinceMs = saved[3] as Long
        LicenseGate.trialLock = saved[4] as TrialDecision?
    }

    /** Subscribed means: the test package, or Amazon's answer UNLOCKED. Nothing else. */
    private val subscribedAccess = setOf(Access.UNLOCKED)

    @Test
    fun gateOverTheFullCrossProduct() {
        var cases = 0
        val wrong = ArrayList<String>()
        for (pkg in listOf(false, true)) for (a in Access.values()) for (used in 0..4) for (running in listOf(false, true))
            for (lock in listOf(null, TrialDecision.TIME_UP, TrialDecision.USED_UP)) {
                cases++
                LicenseGate.testPackage = pkg
                LicenseGate.access = a
                LicenseGate.trialUsed = used
                LicenseGate.freeSinceMs = if (running) 5_000L else -1L
                LicenseGate.trialLock = lock
                val subscribed = pkg || a in subscribedAccess
                // the screen: open for subscribers and during a free transfer; otherwise the
                // lock screen with the offer, also while free transfers are left (N5)
                val screen = if (subscribed || running) Entitlement.UNLOCKED else Entitlement.LOCKED
                // a sender: a subscriber, or a free transfer that runs (started before the gate is asked)
                val admits = subscribed || running
                val where = "pkg=$pkg $a used=$used running=$running lock=$lock"
                if (LicenseGate.subscribed() != subscribed) wrong += "$where subscribed ${LicenseGate.subscribed()}"
                if (LicenseGate.current() != screen) wrong += "$where current ${LicenseGate.current()}"
                if (LicenseGate.admitsSender() != admits) wrong += "$where admits ${LicenseGate.admitsSender()}"
                val trial = LicenseGate.trial(5_000L + 60_000L)
                val wantTrial = when {
                    subscribed -> TrialDecision.SUBSCRIBED
                    running -> TrialDecision.FREE_RUNNING
                    used < 3 -> TrialDecision.START_FREE
                    else -> TrialDecision.USED_UP
                }
                if (trial != wantTrial) wrong += "$where trial $trial"
            }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
        assertEquals("the cross product has shrunk or grown", 2 * 9 * 5 * 2 * 3, cases)
    }

    /** Access -> line with no trial lock, after TIME_UP, after USED_UP. */
    private val lockTable: Map<Access, List<LockLine>> = mapOf(
        Access.UNLOCKED to listOf(LockLine.NONE, LockLine.NONE, LockLine.NONE),
        Access.OFFER to listOf(LockLine.NONE, LockLine.TIME_UP, LockLine.USED_UP),
        Access.OFFER_AFTER_ATTEMPT to listOf(LockLine.REFUSED, LockLine.TIME_UP, LockLine.USED_UP),
        Access.CHECKING to listOf(LockLine.NONE, LockLine.NONE, LockLine.NONE),
        Access.CHECKING_AFTER_ATTEMPT to listOf(LockLine.REFUSED, LockLine.REFUSED, LockLine.REFUSED),
        Access.UNREACHABLE to listOf(LockLine.NONE, LockLine.TIME_UP, LockLine.USED_UP),
        Access.UNREACHABLE_AFTER_ATTEMPT to listOf(LockLine.REFUSED, LockLine.TIME_UP, LockLine.USED_UP),
        Access.CONFIRMATION_OVERDUE to listOf(LockLine.NONE, LockLine.NONE, LockLine.NONE),
        Access.CONFIRMATION_OVERDUE_AFTER_ATTEMPT to listOf(LockLine.REFUSED, LockLine.REFUSED, LockLine.REFUSED),
    )

    @Test
    fun lockLineOverTheFullCrossProduct() {
        assertEquals("every access state has a row", Access.values().toSet(), lockTable.keys)
        var cases = 0
        for ((a, row) in lockTable) for ((i, lock) in listOf(null, TrialDecision.TIME_UP, TrialDecision.USED_UP).withIndex()) {
            cases++
            assertEquals("$a $lock", row[i], lockLine(a, lock))
        }
        assertEquals(9 * 3, cases)
    }
}
