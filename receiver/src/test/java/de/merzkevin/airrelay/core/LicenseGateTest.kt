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

    /** Access -> line with no trial lock, after TIME_UP, after USED_UP, when NO free transfer is left. */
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

    /**
     * The same while free transfers ARE left (Nachprüfung 10.12., Befund 2): no line says that
     * mirroring needs a subscription, and "all used" is never claimed.
     */
    private val lockTableTrialLeft: Map<Access, List<LockLine>> = mapOf(
        Access.UNLOCKED to listOf(LockLine.NONE, LockLine.NONE, LockLine.NONE),
        Access.OFFER to listOf(LockLine.NONE, LockLine.TIME_UP, LockLine.NONE),
        Access.OFFER_AFTER_ATTEMPT to listOf(LockLine.NOT_STARTED, LockLine.TIME_UP, LockLine.NOT_STARTED),
        Access.CHECKING to listOf(LockLine.NONE, LockLine.NONE, LockLine.NONE),
        Access.CHECKING_AFTER_ATTEMPT to listOf(LockLine.NOT_STARTED, LockLine.NOT_STARTED, LockLine.NOT_STARTED),
        Access.UNREACHABLE to listOf(LockLine.NONE, LockLine.TIME_UP, LockLine.NONE),
        Access.UNREACHABLE_AFTER_ATTEMPT to listOf(LockLine.NOT_STARTED, LockLine.TIME_UP, LockLine.NOT_STARTED),
        Access.CONFIRMATION_OVERDUE to listOf(LockLine.NONE, LockLine.NONE, LockLine.NONE),
        Access.CONFIRMATION_OVERDUE_AFTER_ATTEMPT to listOf(LockLine.NOT_STARTED, LockLine.NOT_STARTED, LockLine.NOT_STARTED),
    )

    private val locks = listOf(null, TrialDecision.TIME_UP, TrialDecision.USED_UP)

    @Test
    fun lockLineOverTheFullCrossProduct() {
        assertEquals("every access state has a row", Access.values().toSet(), lockTable.keys)
        assertEquals("every access state has a row", Access.values().toSet(), lockTableTrialLeft.keys)
        var cases = 0
        for (used in 0..FreeTrialRules.FREE_TRANSFERS + 1) {
            val table = if (used >= FreeTrialRules.FREE_TRANSFERS) lockTable else lockTableTrialLeft
            for ((a, row) in table) for ((i, lock) in locks.withIndex()) {
                cases++
                assertEquals("$a $lock used=$used", row[i], lockLine(a, lock, used))
            }
        }
        assertEquals(5 * 9 * 3, cases)
    }

    /** Access -> alert with no trial lock, after TIME_UP, after USED_UP, while free transfers are left. */
    private val alertTableTrialLeft: Map<Access, List<RefusalAlert>> = run {
        val speaks = listOf(RefusalAlert.NOT_STARTED, RefusalAlert.CONTINUE_ON_TV, RefusalAlert.NOT_STARTED)
        val silent = listOf(RefusalAlert.NOT_STARTED, RefusalAlert.TIME_UP, RefusalAlert.NOT_STARTED)
        mapOf(
            Access.UNLOCKED to silent,
            Access.OFFER to speaks,
            Access.OFFER_AFTER_ATTEMPT to speaks,
            Access.CHECKING to silent,
            Access.CHECKING_AFTER_ATTEMPT to silent,
            Access.UNREACHABLE to speaks,
            Access.UNREACHABLE_AFTER_ATTEMPT to speaks,
            Access.CONFIRMATION_OVERDUE to silent,
            Access.CONFIRMATION_OVERDUE_AFTER_ATTEMPT to silent,
        )
    }

    /**
     * Nachprüfung 10.12., Befund 2: the full-screen alert says "this needs a subscription" only
     * when no free transfer is left, and asks to confirm on the TV exactly when the lock screen
     * has the button for the next free transfer.
     */
    @Test
    fun theAlertFitsTheReasonOverTheFullCrossProduct() {
        assertEquals(Access.values().toSet(), alertTableTrialLeft.keys)
        var cases = 0
        for (used in 0..FreeTrialRules.FREE_TRANSFERS + 1) for (a in Access.values()) for ((i, lock) in locks.withIndex()) {
            cases++
            val want = if (used >= FreeTrialRules.FREE_TRANSFERS) RefusalAlert.SUBSCRIPTION else alertTableTrialLeft.getValue(a)[i]
            val got = refusalAlert(a, lock, used)
            assertEquals("$a $lock used=$used", want, got)
            // the alert and the lock screen tell the same: confirm on the TV only beside the button
            assertEquals("$a $lock used=$used: button and alert agree",
                used < FreeTrialRules.FREE_TRANSFERS && lockLine(a, lock, used) == LockLine.TIME_UP,
                got == RefusalAlert.CONTINUE_ON_TV)
        }
        assertEquals(5 * 9 * 3, cases)
    }
}
