/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

/** Fixed receiver settings. There is no settings screen; these are the product decisions. */
object ReceiverConfig {
    /** Usual AirPlay port. If it is taken (another receiver app), the OS picks a free one;
     *  senders read the port from dns-sd, so any port works. */
    val PORTS_TO_TRY = listOf(7000, 0)

    /**
     * Frame rate announced to the sender (maxFPS / refreshRate). Chosen from a decode
     * measurement on the Fire TV Stick Lite, see README ("Measurements").
     */
    const val MAX_FPS = 60

    /** ALAC is decoded in software (FFmpeg) if a sender uses it anyway; announced are
     *  AAC-LC and AAC-ELD only, as in the upstream defaults. */
    const val ADVERTISE_ALAC = false

    /** Upper bound of the keyframe group kept for decoder restarts. */
    const val GOP_MAX_BYTES = 4 * 1024 * 1024

    /** Live frames the decoder may fall behind before it is restarted at a keyframe. */
    const val MAX_PENDING_FRAMES = 60

    /** How long "press Back again to stop" stays armed. */
    const val STOP_HINT_MS = 3000L

    /**
     * File name of the playfair helper program in nativeLibraryDir: an executable named like
     * a library so that it is packaged and extracted (CMakeLists.txt, OUTPUT_NAME). playfair
     * is GPL-3.0 only and runs there as a separate process, not inside the app.
     */
    const val PLAYFAIR_HELPER = "libairrelay_playfair.so"
}

/**
 * Result of one start attempt. [ip] null means no usable network; [nativeReady] false
 * means the native server could not be created; [boundPort] null means no port could be
 * bound.
 */
fun startOutcome(ip: String?, nativeReady: Boolean, boundPort: Int?): ServerStatus = when {
    ip == null -> ServerStatus.NO_NETWORK
    !nativeReady -> ServerStatus.START_FAILED
    boundPort == null -> ServerStatus.PORT_IN_USE
    else -> ServerStatus.RUNNING
}

/**
 * Android 10 (API 29, Fire OS 8) and newer ignore activity starts from the background, so
 * the service also posts a full-screen notification there. Fire OS 7 (API 28) keeps the
 * plain start, unchanged.
 */
fun needsFullScreenAlert(sdkInt: Int): Boolean = sdkInt >= 29

/** The runtime permission behind every notification from Android 13 (API 33) on. */
const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

/**
 * Whether the app asks for [POST_NOTIFICATIONS] (Nachprüfung 10.12. II, Befund 3). From Android
 * 13 on, a notification without it is dropped, so on Google TV the "open the app" alert of a
 * refused iPhone never appeared. Asked only where the build declares it (the Play build; Fire OS
 * is Android 11 at most, and the Amazon build stays as it was), only when it is not granted, and
 * only on a fresh start of the screen ([freshStart]), never again on a recreation or a resume
 * (the system dialog pauses the activity; asking on resume would ask in a loop). After two
 * refusals the system itself no longer shows the dialog.
 */
fun asksForNotifications(sdkInt: Int, declared: Boolean, granted: Boolean, freshStart: Boolean): Boolean =
    sdkInt >= 33 && declared && !granted && freshStart
