/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay

import android.content.Context
import de.merzkevin.airrelay.core.RefusalAlert

/**
 * The text of the full-screen alert after an iPhone was turned away (Nachprüfung 10.12., Befund 2):
 * "needs a subscription" only when no free transfer is left. RefusalAlertTextTest reads it in
 * every language.
 */
fun refusalAlertText(c: Context, alert: RefusalAlert): String = when (alert) {
    RefusalAlert.SUBSCRIPTION -> c.getString(R.string.alert_refused)
    RefusalAlert.CONTINUE_ON_TV -> c.getString(R.string.alert_trial_continue, c.getString(R.string.trial_continue))
    RefusalAlert.TIME_UP -> c.getString(R.string.trial_time_up)
    RefusalAlert.NOT_STARTED -> c.getString(R.string.trial_not_started)
}
