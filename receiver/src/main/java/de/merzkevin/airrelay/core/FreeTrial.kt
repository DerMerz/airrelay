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
     * transfer nobody asked for. The time counts from the time-up and is never extended
     * (Nachprüfung 10.12., Befund 3): an iPhone that keeps retrying is held for these 5 minutes at
     * most, then its next request starts the next free transfer. The button on the TV
     * ([FreeTrialSession.continueFree]) starts it at once. Kept in memory only: nothing stored,
     * older builds are not affected.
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
 * said for the asking sender, [quietMs] how long ago the last free transfer ran out of time, null
 * if no such end is pending (a held request does not move that time). Only a due free start is ever held: a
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
    fun contains(key: String): Boolean
    /**
     * Written to disk before it returns (commit), false if that failed. Like
     * SharedPreferences.commit(), the values are taken into memory FIRST and stay there when the
     * write to disk fails: every reader then sees what is not stored. Write through
     * [commitOrUndo], never through this directly.
     */
    fun putAll(ints: Map<String, Int> = emptyMap(), longs: Map<String, Long> = emptyMap(), booleans: Map<String, Boolean> = emptyMap()): Boolean
    /** Removes [keys], with the same commit semantics as [putAll]. */
    fun remove(keys: Set<String>): Boolean
}

/**
 * Writes like [KeyValueStore.putAll]; when the write to disk fails, the previous values are put
 * back (and keys that were missing removed again), so nothing reads a value that is not stored
 * (Nachprüfung 10.12. II, Befund 1: SharedPreferences kept a failed count in memory, one transfer
 * and three failed counts read 4, the next count stored 5, and the viewer got two free transfers
 * instead of three). The undo may fail on disk as well: in memory it always lands, and the file
 * still holds the previous values, so memory and disk agree again.
 */
fun KeyValueStore.commitOrUndo(
    ints: Map<String, Int> = emptyMap(),
    longs: Map<String, Long> = emptyMap(),
    booleans: Map<String, Boolean> = emptyMap(),
): Boolean {
    val missing = (ints.keys + longs.keys + booleans.keys).filterNot { contains(it) }.toSet()
    val oldInts = ints.keys.filter { contains(it) }.associateWith { getInt(it, 0) }
    val oldLongs = longs.keys.filter { contains(it) }.associateWith { getLong(it, 0L) }
    val oldBooleans = booleans.keys.filter { contains(it) }.associateWith { getBoolean(it, false) }
    if (putAll(ints, longs, booleans)) {
        return true
    }
    putAll(oldInts, oldLongs, oldBooleans)
    if (missing.isNotEmpty()) {
        remove(missing)
    }
    return false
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

/**
 * The trial counter on top of [KeyValueStore]. Survives a restart because the store does.
 * A missing or unreadable value counts as 0 used; values outside 0..3 are clamped.
 */
class TrialCounter(private val store: KeyValueStore) {
    val used: Int get() = readUsed().coerceIn(0, FreeTrialRules.FREE_TRANSFERS)

    private fun readUsed(): Int = try {
        store.getInt(UsagePrefs.KEY_TRIAL_USED, 0)
    } catch (e: RuntimeException) {
        0
    }

    /** Counts one free transfer; false if it could not be stored (then it must not start). */
    fun countOne(): Boolean = store.commitOrUndo(ints = mapOf(UsagePrefs.KEY_TRIAL_USED to used + 1))

    /** Gives one back: the subscription was confirmed while the transfer ran (a subscriber whose
     *  status was still being checked must not lose a free transfer). Never below 0. */
    fun refundOne(): Boolean = store.commitOrUndo(ints = mapOf(UsagePrefs.KEY_TRIAL_USED to (used - 1).coerceAtLeast(0)))
}

/**
 * The line above the offer on the lock screen. Pure: the trial reasons only speak for a device
 * without a known subscription ([Access.OFFER], [Access.UNREACHABLE]). A subscriber whose status
 * is being checked or waits for its confirmation gets the text of that state instead of "all
 * free transfers used" (Prüfer N7).
 *
 * While free transfers are left ([trialUsed] below [FreeTrialRules.FREE_TRANSFERS]) no line says
 * that mirroring needs a subscription (Nachprüfung 10.12., Befund 2): a refused iPhone then reads
 * [LockLine.NOT_STARTED] (the free transfer could not start now: held after a time-up while the
 * subscription is checked, or the counter could not be stored), and "all free transfers used"
 * only shows when none is left.
 */
enum class LockLine { NONE, REFUSED, TIME_UP, USED_UP, NOT_STARTED }

private fun Access.trialSpeaks(): Boolean = when (this) {
    Access.OFFER, Access.OFFER_AFTER_ATTEMPT, Access.UNREACHABLE, Access.UNREACHABLE_AFTER_ATTEMPT -> true
    else -> false
}

fun lockLine(access: Access, trialLock: TrialDecision?, trialUsed: Int): LockLine {
    val speaks = access.trialSpeaks()
    val left = freeTransfersLeft(trialUsed) > 0
    return when {
        speaks && trialLock == TrialDecision.TIME_UP -> LockLine.TIME_UP
        speaks && trialLock == TrialDecision.USED_UP && !left -> LockLine.USED_UP
        access.afterAttempt() && left -> LockLine.NOT_STARTED
        access.afterAttempt() -> LockLine.REFUSED
        else -> LockLine.NONE
    }
}

/**
 * The text of the full-screen alert that brings the app back when a sender was refused or the
 * 15 minutes ran out while the app was in the background (Fire OS 8). Pure. It must fit the
 * reason (Nachprüfung 10.12., Befund 2): "this needs a subscription" only when no free transfer
 * is left. After a time-up with free transfers left it asks to confirm the next free transfer
 * on the TV, exactly when the lock screen shows that button ([lockLine] says [LockLine.TIME_UP]).
 */
enum class RefusalAlert {
    /** No free transfer left: "this needs a subscription" (the text of 0.1.7). */
    SUBSCRIPTION,
    /** Time-up with free transfers left, button on the lock screen: confirm it on the TV. */
    CONTINUE_ON_TV,
    /** Time-up with free transfers left while the subscription is checked (no button): the time-up line. */
    TIME_UP,
    /** Free transfers left, none could start now ([LockLine.NOT_STARTED]). */
    NOT_STARTED,
}

fun refusalAlert(access: Access, trialLock: TrialDecision?, trialUsed: Int): RefusalAlert = when {
    freeTransfersLeft(trialUsed) == 0 -> RefusalAlert.SUBSCRIPTION
    trialLock == TrialDecision.TIME_UP && access.trialSpeaks() -> RefusalAlert.CONTINUE_ON_TV
    trialLock == TrialDecision.TIME_UP -> RefusalAlert.TIME_UP
    else -> RefusalAlert.NOT_STARTED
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
        /** The free transfer could not be counted ([onMediaArrived]): end it, show the lock screen. */
        fun countFailed()
        /** The last sender is gone and with it a free transfer of a non-subscriber, counted or
         *  not: nothing may play on (an HLS player that is still buffering or playing). */
        fun freeEnded()
    }

    private val lock = Any()
    private var generation = 0
    /** Whether the running free transfer is counted yet ([onMediaArrived]). */
    private var counted = false
    /** Clock of the last time-up, -1 if none pending: see [FreeTrialRules.RECONNECT_QUIET_MS].
     *  Set only by a time-up, never by a held request, so the hold is 5 minutes at most. */
    private var timeUpAtMs = -1L

    /** At start: the stored counter opens the gate for the free transfers left. */
    fun load() {
        synchronized(lock) { LicenseGate.trialUsed = counter.used }
    }

    /**
     * A sender's first SETUP, before the gate is asked ([LicenseGate.admitsSender]). Starts a
     * free transfer if one is due, with its 15 minutes running from now, but does not count it
     * yet: it is counted by [onMediaArrived], when picture or sound really arrives. A connection
     * that breaks off before that uses nothing. A transfer that runs already goes on (a second
     * connection of the same iPhone, e.g. mirroring to video). Shortly after a time-up the
     * request is held instead ([reconnectHeld]): the gate stays closed, and the lock screen keeps
     * its "15 minutes are over" line.
     */
    fun onSenderAsks() {
        val started: Int
        synchronized(lock) {
            val now = clock()
            val d = LicenseGate.trial(now)
            if (reconnectHeld(d, if (timeUpAtMs >= 0) now - timeUpAtMs else null)) {
                return
            }
            when (d) {
                TrialDecision.START_FREE -> {
                    timeUpAtMs = -1
                    counted = false
                    LicenseGate.trialLock = null
                    LicenseGate.freeSinceMs = now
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
     * THE place where a free transfer is counted: the first picture is on screen (mirroring:
     * VideoRenderer's first rendered frame; HLS video: the player is ready) or the sound of a
     * sound-only transfer starts. Any thread. Counts once per free transfer; a subscriber is
     * never counted. If the count cannot be stored the transfer ends at once
     * ([Actions.countFailed]): a free transfer that is not stored must not run.
     */
    fun onMediaArrived() {
        val stored = synchronized(lock) {
            if (LicenseGate.freeSinceMs < 0 || counted || LicenseGate.subscribed()) {
                return
            }
            if (counter.countOne()) {
                counted = true
                LicenseGate.trialUsed = counter.used
                true
            } else {
                end(null, null)
                false
            }
        }
        actions.changed()
        if (!stored) {
            actions.countFailed()
        }
    }

    /**
     * The last sender is gone. The free transfer ends here and now, on the caller's thread and
     * under the lock: a sender that comes back at once finds no running transfer, so its
     * transfer is counted and limited to 15 minutes again (Prüfer N6). [stillGone] is asked
     * under the lock: a sender that connected in the meantime (another UxPlay thread) and was
     * let in by the running transfer keeps it, with the limit it already has. Without a
     * subscription the playback stops with it ([Actions.freeEnded]): an HLS player that outlives
     * its sender would run uncounted and without a limit (Prüfbericht 84e2400, Befund 1 und 2).
     */
    fun onLastSenderGone(stillGone: () -> Boolean = { true }) {
        if (end(null, null, stillGone)) {
            actions.changed()
            if (!LicenseGate.subscribed()) {
                actions.freeEnded()
            }
        }
    }

    /**
     * The viewer asked for the next free transfer on the TV (the button under the time-up line):
     * the hold ends at once and the lock reason goes, so the sender's next request starts and
     * counts a free transfer. Does nothing when no time-up is pending.
     */
    fun continueFree() {
        synchronized(lock) {
            if (timeUpAtMs < 0 && LicenseGate.trialLock != TrialDecision.TIME_UP) {
                return
            }
            timeUpAtMs = -1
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
                timeUpAtMs = clock()
            }
            if (counted && LicenseGate.subscribed() && counter.refundOne()) {
                LicenseGate.trialUsed = counter.used
            }
            counted = false
        }
        return true
    }
}
