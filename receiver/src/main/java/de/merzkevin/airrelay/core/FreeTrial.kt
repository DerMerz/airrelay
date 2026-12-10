/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

/**
 * T-AIRRELAY-GRATISPROBE: without a subscription the receiver can be tried. Three free
 * transfers, each up to 15 minutes, with a warning shortly before the end. After that, and
 * once all three are used, the lock screen with the 7 day offer. A subscription beats the
 * trial: subscribers never touch the counter.
 */
object FreeTrialRules {
    const val FREE_TRANSFERS = 3
    const val MAX_TRANSFER_MS = 15L * 60 * 1000
    const val WARN_BEFORE_END_MS = 60L * 1000
    /** How often a running free transfer is looked at. */
    const val TICK_MS = 5_000L
    /**
     * After the 15 minutes ran out, a sender that asks again within this time is held at the lock
     * screen instead of starting the next free transfer (Prüfer 10.12., Befund 3): the iPhone
     * reconnects by itself after the receiver ended the transfer, and that must not use up a free
     * transfer nobody asked for. Every held request starts the time again, so only a real pause
     * (the viewer stopped and comes back later) or the button on the TV ([FreeTrialSession.continueFree])
     * starts the next one. Kept in memory only: nothing stored, older builds are not affected.
     */
    const val RECONNECT_QUIET_MS = 5L * 60 * 1000
}

enum class TrialDecision {
    /** Subscription (or the test package): no trial involved, nothing counted. */
    SUBSCRIBED,
    /** A new transfer may start as a free one; the counter goes up by one before it starts. */
    START_FREE,
    /** A free transfer runs. */
    FREE_RUNNING,
    /** A free transfer runs and ends in less than [FreeTrialRules.WARN_BEFORE_END_MS]: warning on screen. */
    WARN,
    /** The 15 minutes are over: the transfer stops, lock screen with the offer. */
    TIME_UP,
    /** All free transfers are used: the sender is refused, lock screen with the offer. */
    USED_UP,
}

/**
 * The one place that decides about the free trial. Pure: no Android, no clock, no storage.
 *
 * [used] is the stored counter (free transfers started so far, the running one included).
 * [runningMs] is how long the current free transfer runs, null if none runs (a sender asks
 * to start).
 */
fun trialDecision(subscribed: Boolean, used: Int, runningMs: Long?): TrialDecision {
    if (subscribed) {
        return TrialDecision.SUBSCRIBED
    }
    if (runningMs == null) {
        return if (used < FreeTrialRules.FREE_TRANSFERS) TrialDecision.START_FREE else TrialDecision.USED_UP
    }
    return when {
        runningMs >= FreeTrialRules.MAX_TRANSFER_MS -> TrialDecision.TIME_UP
        runningMs >= FreeTrialRules.MAX_TRANSFER_MS - FreeTrialRules.WARN_BEFORE_END_MS -> TrialDecision.WARN
        else -> TrialDecision.FREE_RUNNING
    }
}

/**
 * Whether a sender that asks is held back (Befund 3). Pure. [decision] is what [trialDecision]
 * said for the asking sender, [quietMs] how long ago the last free transfer ran out of time or the
 * last held request came, null if no such end is pending. Only a due free start is ever held: a
 * subscriber, a running transfer and "all used" are decided as before.
 */
fun reconnectHeld(decision: TrialDecision, quietMs: Long?): Boolean =
    decision == TrialDecision.START_FREE && quietMs != null && quietMs >= 0 && quietMs < FreeTrialRules.RECONNECT_QUIET_MS

/** Free transfers still to come, for the counter on screen (0..3). */
fun freeTransfersLeft(used: Int): Int = (FreeTrialRules.FREE_TRANSFERS - used).coerceIn(0, FreeTrialRules.FREE_TRANSFERS)

/** Small key/value storage the app keeps outside the subscription cache (SharedPreferences). */
interface KeyValueStore {
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getBoolean(key: String, default: Boolean): Boolean
    /** Written to disk before it returns (commit), false if that failed. */
    fun putAll(ints: Map<String, Int> = emptyMap(), longs: Map<String, Long> = emptyMap(), booleans: Map<String, Boolean> = emptyMap()): Boolean
}

/**
 * The stored keys besides entitlement.txt (one SharedPreferences file). Frozen in
 * contract/compat-contract.txt: keys are only ever added, never renamed or removed.
 * A missing key reads as its default, which is what devices of older builds have:
 * existing installations start with three free transfers and no rating history.
 */
object UsagePrefs {
    const val FILE = "airrelay_usage"
    const val KEY_TRIAL_USED = "trial_transfers_used"

    /** T-AIRRELAY-BEWERTUNG ([RatingStore]). */
    const val KEY_RATING_SUCCESS_DAYS = "rating_success_days"
    const val KEY_RATING_LAST_SUCCESS_DAY = "rating_last_success_day"
    const val KEY_RATING_LATER_COUNT = "rating_later_count"
    const val KEY_RATING_LATER_DAY = "rating_later_day"
    const val KEY_RATING_DONE = "rating_done"

    /** Every key, in the order of the contract. The kind of each is not listed here: the
     *  contract records what [TrialCounter] and [RatingStore] really write and read (Prüfer N4). */
    val KEYS: List<String> = listOf(
        KEY_TRIAL_USED,
        KEY_RATING_SUCCESS_DAYS,
        KEY_RATING_LAST_SUCCESS_DAY,
        KEY_RATING_LATER_COUNT,
        KEY_RATING_LATER_DAY,
        KEY_RATING_DONE,
    )
}

/** The trial counter on top of [KeyValueStore]. Survives a restart because the store does. */
class TrialCounter(private val store: KeyValueStore) {
    val used: Int get() = store.getInt(UsagePrefs.KEY_TRIAL_USED, 0).coerceAtLeast(0)

    /** Counts one free transfer; false if it could not be stored (then it must not start). */
    fun countOne(): Boolean = store.putAll(ints = mapOf(UsagePrefs.KEY_TRIAL_USED to used + 1))

    /** Gives one back: the subscription was confirmed while the transfer ran (a subscriber whose
     *  status was still being checked must not lose a free transfer). Never below 0. */
    fun refundOne(): Boolean = store.putAll(ints = mapOf(UsagePrefs.KEY_TRIAL_USED to (used - 1).coerceAtLeast(0)))
}

/**
 * The line above the offer on the lock screen. Pure: the trial reasons only speak for a device
 * without a known subscription ([Access.OFFER], [Access.UNREACHABLE]). A subscriber whose status
 * is being checked or waits for its confirmation gets the text of that state instead of "all
 * free transfers used" (Prüfer N7).
 */
enum class LockLine { NONE, REFUSED, TIME_UP, USED_UP }

fun lockLine(access: Access, trialLock: TrialDecision?): LockLine {
    val trialSpeaks = when (access) {
        Access.OFFER, Access.OFFER_AFTER_ATTEMPT, Access.UNREACHABLE, Access.UNREACHABLE_AFTER_ATTEMPT -> true
        else -> false
    }
    return when {
        trialSpeaks && trialLock == TrialDecision.TIME_UP -> LockLine.TIME_UP
        trialSpeaks && trialLock == TrialDecision.USED_UP -> LockLine.USED_UP
        access.afterAttempt() -> LockLine.REFUSED
        else -> LockLine.NONE
    }
}

/**
 * Runs the free trial between the receiver service and [LicenseGate]. No Android in here:
 * clock and timer come from outside, so every step is tested on the JVM (FreeTrialSessionTest).
 *
 * Threads: [onSenderAsks] and [onLastSenderGone] come from UxPlay threads, [tick] from the
 * timer. Every change of the trial fields happens under one lock, and each free transfer has a
 * number ([generation]): a tick or an end that belongs to an earlier transfer does nothing.
 */
class FreeTrialSession(
    private val counter: TrialCounter,
    /** Monotonic clock (elapsedRealtime). */
    private val clock: () -> Long,
    private val timer: Timer,
    private val actions: Actions,
) {
    fun interface Timer {
        fun schedule(delayMs: Long, run: () -> Unit)
    }

    interface Actions {
        /** Counter or lock reason changed, the warning is off: redraw. */
        fun changed()
        /** The running free transfer ends within a minute. */
        fun warn()
        /** The 15 minutes are over: end mirroring and video, show the lock screen. */
        fun timeUp()
    }

    private val lock = Any()
    private var generation = 0
    /** Clock of the last time-up or held request, -1 if none: see [FreeTrialRules.RECONNECT_QUIET_MS]. */
    private var heldSinceMs = -1L

    /** At start: the stored counter opens the gate for the free transfers left. */
    fun load() {
        synchronized(lock) { LicenseGate.trialUsed = counter.used }
    }

    /**
     * A sender's first SETUP, before the gate is asked ([LicenseGate.admitsSender]). Starts and
     * counts a free transfer if one is due; a transfer that runs already goes on uncounted
     * (a second connection of the same iPhone, e.g. mirroring to video). Shortly after a
     * time-up the request is held instead ([reconnectHeld]): nothing is counted, the gate stays
     * closed, and the lock screen keeps its "15 minutes are over" line.
     */
    fun onSenderAsks() {
        val started: Int
        synchronized(lock) {
            val now = clock()
            val d = LicenseGate.trial(now)
            if (reconnectHeld(d, if (heldSinceMs >= 0) now - heldSinceMs else null)) {
                heldSinceMs = now
                return
            }
            when (d) {
                TrialDecision.START_FREE -> {
                    if (!counter.countOne()) {
                        return
                    }
                    heldSinceMs = -1
                    LicenseGate.trialUsed = counter.used
                    LicenseGate.trialLock = null
                    LicenseGate.freeSinceMs = clock()
                    started = ++generation
                }
                TrialDecision.USED_UP -> {
                    LicenseGate.trialLock = TrialDecision.USED_UP
                    started = -1
                }
                else -> return
            }
        }
        if (started >= 0) {
            schedule(started)
        }
        actions.changed()
    }

    /**
     * The last sender is gone. The free transfer ends here and now, on the caller's thread and
     * under the lock: a sender that comes back at once finds no running transfer, so its
     * transfer is counted and limited to 15 minutes again (Prüfer N6). [stillGone] is asked
     * under the lock: a sender that connected in the meantime (another UxPlay thread) and was
     * let in by the running transfer keeps it, with the limit it already has.
     */
    fun onLastSenderGone(stillGone: () -> Boolean = { true }) {
        if (end(null, null, stillGone)) {
            actions.changed()
        }
    }

    /**
     * The viewer asked for the next free transfer on the TV (the button under the time-up line):
     * the hold ends at once and the lock reason goes, so the sender's next request starts and
     * counts a free transfer. Does nothing when no time-up is pending.
     */
    fun continueFree() {
        synchronized(lock) {
            if (heldSinceMs < 0 && LicenseGate.trialLock != TrialDecision.TIME_UP) {
                return
            }
            heldSinceMs = -1
            if (LicenseGate.trialLock == TrialDecision.TIME_UP) {
                LicenseGate.trialLock = null
            }
        }
        actions.changed()
    }

    /** Timer: looks at the free transfer number [gen]. */
    fun tick(gen: Int) {
        val d = synchronized(lock) {
            if (gen != generation || LicenseGate.freeSinceMs < 0) {
                return
            }
            LicenseGate.trial(clock())
        }
        when (d) {
            TrialDecision.SUBSCRIBED -> if (end(gen, null)) actions.changed()
            TrialDecision.TIME_UP -> if (end(gen, TrialDecision.TIME_UP)) {
                actions.changed()
                actions.timeUp()
            }
            TrialDecision.WARN -> {
                actions.warn()
                schedule(gen)
            }
            else -> schedule(gen)
        }
    }

    private fun schedule(gen: Int) = timer.schedule(FreeTrialRules.TICK_MS) { tick(gen) }

    /** Ends the running free transfer ([gen] null: whichever runs); false if none (or another) runs. */
    private fun end(gen: Int?, reason: TrialDecision?, stillGone: () -> Boolean = { true }): Boolean {
        synchronized(lock) {
            if (LicenseGate.freeSinceMs < 0 || (gen != null && gen != generation) || !stillGone()) {
                return false
            }
            generation++
            LicenseGate.freeSinceMs = -1
            if (reason != null) {
                LicenseGate.trialLock = reason
            }
            if (reason == TrialDecision.TIME_UP) {
                heldSinceMs = clock()
            }
            if (LicenseGate.subscribed() && counter.refundOne()) {
                LicenseGate.trialUsed = counter.used
            }
        }
        return true
    }
}
