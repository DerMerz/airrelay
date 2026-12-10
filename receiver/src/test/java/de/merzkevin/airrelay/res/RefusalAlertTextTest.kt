/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import de.merzkevin.airrelay.R
import de.merzkevin.airrelay.core.Access
import de.merzkevin.airrelay.core.FreeTrialRules
import de.merzkevin.airrelay.core.RefusalAlert
import de.merzkevin.airrelay.core.TrialDecision
import de.merzkevin.airrelay.core.refusalAlert
import de.merzkevin.airrelay.refusalAlertText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Nachprüfung 10.12., Befund 2: the full-screen alert (Fire OS 8) after a turned-away iPhone reads
 * "needs a subscription" only when no free transfer is left, in all 12 languages; the held iPhone
 * after 15 minutes is told to confirm the button on the TV, with the button's own words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefusalAlertTextTest {

    /** The word for "subscription" in each language's alert_refused (the table is checked below). */
    private val subscriptionWord = mapOf("en" to "subscription", "de" to "Abo", "fr" to "abonnement",
        "es" to "suscripción", "it" to "abbonamento", "pt-rBR" to "assinatura", "pt" to "subscrição",
        "ja" to "サブスクリプション", "hi" to "सब्सक्रिप्शन", "nl" to "abonnement", "pl" to "subskrypcj",
        "sv" to "prenumeration")

    @Test
    fun noAlertAsksForASubscriptionWhileFreeTransfersAreLeft() {
        assertEquals(listOf("en") + StringRes.LOCALES, subscriptionWord.keys.toList())
        var checked = 0
        for ((lang, word) in subscriptionWord) {
            RuntimeEnvironment.setQualifiers("+$lang")
            val c = RuntimeEnvironment.getApplication()
            val refused = c.getString(R.string.alert_refused)
            assertTrue("$lang: the table word is in alert_refused", refused.contains(word, ignoreCase = true))
            assertEquals(lang, refused, refusalAlertText(c, RefusalAlert.SUBSCRIPTION))
            for (a in RefusalAlert.values().filter { it != RefusalAlert.SUBSCRIPTION }) {
                val t = refusalAlertText(c, a)
                assertFalse("$lang $a names the subscription: $t", t.contains(word, ignoreCase = true))
                assertNotEquals("$lang $a", refused, t)
                assertFalse("$lang $a has a placeholder left: $t", t.contains("%"))
                checked++
            }
            val button = c.getString(R.string.trial_continue)
            assertTrue("$lang: the alert names the button on the TV", refusalAlertText(c, RefusalAlert.CONTINUE_ON_TV).contains(button))
            assertEquals(lang, c.getString(R.string.trial_time_up), refusalAlertText(c, RefusalAlert.TIME_UP))
            assertEquals(lang, c.getString(R.string.trial_not_started), refusalAlertText(c, RefusalAlert.NOT_STARTED))
        }
        assertEquals(12 * 3, checked)
        // the held iPhone of the finding: 15 minutes over, one free transfer used, offer on screen
        RuntimeEnvironment.setQualifiers("+de")
        val c = RuntimeEnvironment.getApplication()
        val held = refusalAlertText(c, refusalAlert(Access.OFFER_AFTER_ATTEMPT, TrialDecision.TIME_UP, 1))
        assertEquals("Die 15 Gratis-Minuten sind um. Bestätige am Fernseher „Gratis weiterspiegeln“.", held)
        // no free transfer left: the sentence of 0.1.7
        assertEquals("Ein iPhone oder iPad möchte spiegeln. Dafür brauchst du ein Abo.",
            refusalAlertText(c, refusalAlert(Access.OFFER_AFTER_ATTEMPT, TrialDecision.USED_UP, FreeTrialRules.FREE_TRANSFERS)))
    }
}
