/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

/**
 * T-AIRRELAY-BEWERTUNG: subscribers are asked once for a rating, after successful transfers on
 * at least five different days. "Later" asks again after seven days, after the third "Later"
 * never again; "No thanks" and "Yes" end it for good.
 */
object RatingRules {
    const val MIN_SUCCESS_DAYS = 5
    const val LATER_WAIT_DAYS = 7
    const val MAX_LATER = 3
}

enum class RatingDecision {
    /** Answered "Yes" or "No thanks", or "Later" three times: never again. */
    NEVER,
    /** Only subscribers are asked. */
    NOT_SUBSCRIBED,
    /** Fewer than [RatingRules.MIN_SUCCESS_DAYS] days with a successful transfer. */
    TOO_FEW_DAYS,
    /** "Later" was answered less than [RatingRules.LATER_WAIT_DAYS] days ago. */
    WAIT_AFTER_LATER,
    /** Show the dialog now. */
    ASK,
}

enum class RatingAnswer { YES, LATER, NO_THANKS }

/** What is stored about the rating request. Defaults are what a device of an older build has. */
data class RatingState(
    val successDays: Int = 0,
    /** Local epoch day of the last counted success, -1 for none. */
    val lastSuccessDay: Long = -1,
    val laterCount: Int = 0,
    /** Local epoch day of the last "Later", -1 for none. */
    val laterDay: Long = -1,
    val done: Boolean = false,
)

/** The one place that decides about the rating dialog. Pure: no Android, no clock, no storage. */
fun ratingDecision(subscribed: Boolean, successDays: Int, laterCount: Int, daysSinceLater: Long, done: Boolean): RatingDecision = when {
    done || laterCount >= RatingRules.MAX_LATER -> RatingDecision.NEVER
    !subscribed -> RatingDecision.NOT_SUBSCRIBED
    successDays < RatingRules.MIN_SUCCESS_DAYS -> RatingDecision.TOO_FEW_DAYS
    laterCount > 0 && daysSinceLater < RatingRules.LATER_WAIT_DAYS -> RatingDecision.WAIT_AFTER_LATER
    else -> RatingDecision.ASK
}

fun RatingState.decision(subscribed: Boolean, today: Long): RatingDecision =
    ratingDecision(subscribed, successDays, laterCount, if (laterDay < 0) Long.MAX_VALUE else today - laterDay, done)

/** A successful transfer today; a day counts once. */
fun RatingState.withSuccess(today: Long): RatingState =
    if (today == lastSuccessDay) this else copy(successDays = successDays + 1, lastSuccessDay = today)

fun RatingState.withAnswer(answer: RatingAnswer, today: Long): RatingState = when (answer) {
    RatingAnswer.YES, RatingAnswer.NO_THANKS -> copy(done = true)
    RatingAnswer.LATER -> copy(laterCount = laterCount + 1, laterDay = today)
}

/** Local calendar day number of a wall clock time. */
fun localEpochDay(wallMs: Long, zoneOffsetMs: Int): Long = Math.floorDiv(wallMs + zoneOffsetMs, 86_400_000L)

/** Store page of the app, tried in this order: the store app, then its web page. */
object RatingLinks {
    fun forStore(flavor: String, applicationId: String): List<String> = if (flavor == "play") {
        listOf("market://details?id=$applicationId", "https://play.google.com/store/apps/details?id=$applicationId")
    } else {
        listOf("amzn://apps/android?p=$applicationId", "https://www.amazon.com/gp/mas/dl/android?p=$applicationId")
    }
}

/** The rating state on top of [KeyValueStore]; keys in [UsagePrefs]. */
class RatingStore(private val store: KeyValueStore) {
    fun load() = RatingState(
        successDays = store.getInt(UsagePrefs.KEY_RATING_SUCCESS_DAYS, 0),
        lastSuccessDay = store.getLong(UsagePrefs.KEY_RATING_LAST_SUCCESS_DAY, -1),
        laterCount = store.getInt(UsagePrefs.KEY_RATING_LATER_COUNT, 0),
        laterDay = store.getLong(UsagePrefs.KEY_RATING_LATER_DAY, -1),
        done = store.getBoolean(UsagePrefs.KEY_RATING_DONE, false),
    )

    fun save(s: RatingState): Boolean = store.commitOrUndo(
        ints = mapOf(UsagePrefs.KEY_RATING_SUCCESS_DAYS to s.successDays, UsagePrefs.KEY_RATING_LATER_COUNT to s.laterCount),
        longs = mapOf(UsagePrefs.KEY_RATING_LAST_SUCCESS_DAY to s.lastSuccessDay, UsagePrefs.KEY_RATING_LATER_DAY to s.laterDay),
        booleans = mapOf(UsagePrefs.KEY_RATING_DONE to s.done),
    )
}
