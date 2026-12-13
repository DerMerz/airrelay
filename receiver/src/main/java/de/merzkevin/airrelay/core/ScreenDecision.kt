/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

/** State of the local receiver server. */
enum class ServerStatus {
    /** Server is being started (or restarted after a network change). */
    STARTING,
    /** Listening and announced over dns-sd. */
    RUNNING,
    /** No Wi-Fi or Ethernet address, nothing to announce on. */
    NO_NETWORK,
    /** The listening socket could not be bound on any port that was tried. */
    PORT_IN_USE,
    /** Native initialisation failed (keys, dns-sd records, audio engine). */
    START_FAILED,
}

/**
 * Whether this device may use the receiver: the coarse form of [Access]
 * ([accessFor], Amazon subscription with a 7 day trial). [LicenseGate.current] decides,
 * [screenFor] shows.
 */
enum class Entitlement { UNLOCKED, LOCKED }

/** What the single activity shows. */
enum class Screen {
    STARTING,
    /** Waiting screen: receiver name, how-to, IP. */
    WAITING,
    /** Mirroring has started but no picture is on screen yet. */
    CONNECTING,
    /** Full-screen picture. */
    MIRRORING,
    /** Sound only (music from an iPhone), waiting layout with an audio hint. */
    AUDIO,
    NO_NETWORK,
    PORT_IN_USE,
    START_FAILED,
    LOCKED,
}

/**
 * The one place that decides what is on screen. Pure: no Android, no clock, no storage.
 *
 * Precedence: entitlement, then server health, then the session.
 * A running mirror session wins over audio, because mirroring carries its own sound.
 */
fun screenFor(
    server: ServerStatus,
    mirroring: Boolean,
    firstFrameShown: Boolean,
    audioSession: Boolean,
    entitlement: Entitlement,
): Screen {
    if (entitlement == Entitlement.LOCKED) return Screen.LOCKED
    return when (server) {
        ServerStatus.STARTING -> Screen.STARTING
        ServerStatus.NO_NETWORK -> Screen.NO_NETWORK
        ServerStatus.PORT_IN_USE -> Screen.PORT_IN_USE
        ServerStatus.START_FAILED -> Screen.START_FAILED
        ServerStatus.RUNNING -> when {
            mirroring && firstFrameShown -> Screen.MIRRORING
            mirroring -> Screen.CONNECTING
            audioSession -> Screen.AUDIO
            else -> Screen.WAITING
        }
    }
}

/** Screens that show the video surface instead of the waiting layout. */
fun Screen.showsVideo(): Boolean = this == Screen.CONNECTING || this == Screen.MIRRORING

/** Screens that report a problem and offer a way out. */
fun Screen.isError(): Boolean =
    this == Screen.NO_NETWORK || this == Screen.PORT_IN_USE || this == Screen.START_FAILED

/**
 * The one place the receiver asks "may a sender start?". Written by the subscription code
 * (billing/Subscriptions) on the main thread, read from UxPlay threads.
 * Starts closed: until the stored or fresh status is known, nobody is admitted.
 */
object LicenseGate {
    @Volatile var access: Access = Access.CHECKING

    /** Set once at start ([TestPackage.isTestPackage]); false (store behaviour) until then. */
    @Volatile var testPackage: Boolean = false

    /** Free transfers used ([TrialCounter]). Starts closed: until the stored counter is read,
     *  there is no free transfer. */
    @Volatile var trialUsed: Int = FreeTrialRules.FREE_TRANSFERS

    /** elapsedRealtime at the start of the running free transfer, -1 if none runs. */
    @Volatile var freeSinceMs: Long = -1

    /** Why the lock screen shows after a free transfer ([TrialDecision.TIME_UP] or
     *  [TrialDecision.USED_UP]); null otherwise. The next free transfer clears it. */
    @Volatile var trialLock: TrialDecision? = null

    /** Subscription, or the test package. */
    fun subscribed(): Boolean = TestPackage.entitlement(testPackage, access) == Entitlement.UNLOCKED

    /** What the screen shows: unlocked for subscribers and during a free transfer. Without a
     *  subscription and between free transfers it is the lock screen with the offer (as in 0.1.7)
     *  and the counter of free transfers left, so the subscription can be taken at any time
     *  (Prüfer N5). Whether a sender may start is [admitsSender], after
     *  [FreeTrialSession.onSenderAsks]. */
    fun current(): Entitlement = when {
        subscribed() -> Entitlement.UNLOCKED
        freeSinceMs >= 0 -> Entitlement.UNLOCKED
        else -> Entitlement.LOCKED
    }

    /** The trial decision right now ([trialDecision]); [nowMs] on the clock of [freeSinceMs]. */
    fun trial(nowMs: Long): TrialDecision =
        trialDecision(subscribed(), trialUsed, if (freeSinceMs >= 0) nowMs - freeSinceMs else null)

    /** The decision at a sender's first SETUP: a subscription ([Access.UNLOCKED], in the test
     *  package every sender) or a running free transfer lets it in. A free transfer is started
     *  before this is asked and counted once picture or sound arrives
     *  ([FreeTrialSession.onMediaArrived]). */
    fun admitsSender(): Boolean = subscribed() || freeSinceMs >= 0
}
