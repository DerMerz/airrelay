/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Befund 2 (Prüfer 10.12.): every text names the store the build is sold in. The Play build
 * never says Amazon or a generic "App Store", the Amazon build never says Google; the rating
 * request and the offer while free transfers are left name their own store, in every language.
 * Checked on the texts as each build merges them (play over main), in all 12 languages.
 */
class StoreNameTest {

    /** The texts one build shows in one language: main, with the flavour's own texts on top. */
    private fun merged(flavor: String, locale: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (set in listOf("main", flavor)) {
            for ((k, v) in StringRes.load(set, locale)) out[k] = StringRes.display(v.raw)
        }
        return out
    }

    private val languages = listOf("") + StringRes.LOCALES

    @Test
    fun everyTextNamesTheStoreOfItsBuild() {
        var checked = 0
        for (flavor in listOf("amazon", "play")) for (loc in languages) {
            val texts = merged(flavor, loc)
            assertTrue("$flavor $loc: texts loaded", texts.size > 50)
            val problems = problems(flavor, texts)
            assertEquals("$flavor values-$loc", emptyList<String>(), problems)
            checked += texts.size
        }
        assertTrue(checked > 2 * 12 * 50)
    }

    @Test
    fun theCheckCatchesAWrongStore() {
        val good = mapOf("rating_body" to "Eine kurze Bewertung bei Google Play hilft sehr.", "offer_renewal_trial_left" to "… in Google Play kündbar.")
        assertEquals(emptyList<String>(), problems("play", good))
        for (bad in listOf("im App-Store", "im Amazon Appstore", "in the App Store", "Amazon-Konto", "アプリストアで")) {
            assertTrue(bad, problems("play", good + ("x" to bad)).isNotEmpty())
        }
        assertTrue("Google in the Amazon build", problems("amazon", mapOf("rating_body" to "Amazon Appstore", "offer_renewal_trial_left" to "Amazon", "x" to "Google Play")).isNotEmpty())
        assertTrue("rating without its store", problems("play", good + ("rating_body" to "Eine kurze Bewertung hilft sehr.")).isNotEmpty())
        assertTrue("offer without its store", problems("amazon", mapOf("rating_body" to "Amazon Appstore", "offer_renewal_trial_left" to "jederzeit kündbar")).isNotEmpty())
    }

    companion object {
        private val GENERIC_STORE = Regex("(?i)app[- ]?store|アプリストア|App Store")
        private val ANY_GOOGLE = Regex("(?i)google")
        private val ANY_AMAZON = Regex("(?i)amazon")

        fun problems(flavor: String, texts: Map<String, String>): List<String> {
            val out = ArrayList<String>()
            val own = if (flavor == "play") "Google Play" else "Amazon"
            for ((k, v) in texts) {
                if (flavor == "play") {
                    if (ANY_AMAZON.containsMatchIn(v)) out += "$k names Amazon: $v"
                    if (GENERIC_STORE.containsMatchIn(v)) out += "$k names an app store: $v"
                } else {
                    if (ANY_GOOGLE.containsMatchIn(v)) out += "$k names Google: $v"
                    val generic = GENERIC_STORE.findAll(v).filter { m -> !v.substring(maxOf(0, m.range.first - 7), m.range.first).contains("Amazon") }
                    if (generic.any()) out += "$k names a store other than the Amazon Appstore: $v"
                }
            }
            for (k in listOf("rating_body", "offer_renewal_trial_left")) {
                val v = texts[k]
                if (v == null || !v.contains(own)) out += "$k does not name $own: $v"
            }
            return out
        }
    }
}
