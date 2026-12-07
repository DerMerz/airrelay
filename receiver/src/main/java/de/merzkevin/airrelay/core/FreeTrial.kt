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

    /** Key and kind, for the contract. */
    val KEYS: Map<String, String> = linkedMapOf(
        KEY_TRIAL_USED to "int",
        KEY_RATING_SUCCESS_DAYS to "int",
        KEY_RATING_LAST_SUCCESS_DAY to "long",
        KEY_RATING_LATER_COUNT to "int",
        KEY_RATING_LATER_DAY to "long",
        KEY_RATING_DONE to "boolean",
    )
}

/** The trial counter on top of [KeyValueStore]. Survives a restart because the store does. */
class TrialCounter(private val store: KeyValueStore) {
    val used: Int get() = store.getInt(UsagePrefs.KEY_TRIAL_USED, 0).coerceAtLeast(0)

    /** Counts one free transfer; false if it could not be stored (then it must not start). */
    fun countOne(): Boolean = store.putAll(ints = mapOf(UsagePrefs.KEY_TRIAL_USED to used + 1))
}
