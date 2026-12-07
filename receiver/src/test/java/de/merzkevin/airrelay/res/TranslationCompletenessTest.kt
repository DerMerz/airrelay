/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Every shipped language is complete (T-AIRRELAY-SPRACHEN): for the main set and the Play
 * flavour, every translatable key of the default texts exists in every locale, no locale has
 * keys the default does not know, placeholders are the same, plural quantities follow CLDR,
 * brand names stay as they are, and nothing would break aapt2 (raw apostrophes).
 * Lint has MissingTranslation as error as well; this test runs without the Android SDK.
 */
class TranslationCompletenessTest {

    @Test
    fun everyLocaleOfEverySourceSetIsComplete() {
        val problems = check(StringRes.moduleDir)
        if (problems.isNotEmpty()) fail(problems.joinToString("\n"))
    }

    @Test
    fun theShippedLocalesArePinned() {
        assertEquals(StringRes.LOCALES.sorted(), StringRes.localeDirs("main"))
        assertEquals(StringRes.LOCALES.sorted(), StringRes.localeDirs("play"))
    }

    @Test
    fun aRemovedTranslationIsCaught() {
        val tmp = copyRes()
        val f = File(tmp, "src/main/res/values-pl/strings.xml")
        f.writeText(f.readText().replace(Regex("<string name=\"retry\">[^<]*</string>"), ""))
        assertTrue(check(tmp).any { it.contains("main values-pl: missing retry") })
        tmp.deleteRecursively()
    }

    @Test
    fun aLostPlaceholderIsCaught() {
        val tmp = copyRes()
        val f = File(tmp, "src/main/res/values-ja/strings.xml")
        f.writeText(f.readText().replace(Regex("(<string name=\"step_choose\">[^<]*)%1\\\$s"), "$1"))
        assertTrue(check(tmp).any { it.contains("main values-ja: placeholders of step_choose") })
        tmp.deleteRecursively()
    }

    @Test
    fun aMissingPluralQuantityIsCaught() {
        val tmp = copyRes()
        File(tmp, "src/main/res/values/strings_probe.xml").writeText("<resources><plurals name=\"probe\">" +
            "<item quantity=\"one\">%d item</item><item quantity=\"other\">%d items</item></plurals></resources>")
        File(tmp, "src/main/res/values-pl/strings_probe.xml").writeText("<resources><plurals name=\"probe\">" +
            "<item quantity=\"one\">%d rzecz</item><item quantity=\"many\">%d rzeczy</item><item quantity=\"other\">%d rzeczy</item></plurals></resources>")
        assertTrue(check(tmp).any { it.contains("main values-pl: plural probe lacks few") })
        tmp.deleteRecursively()
    }

    @Test
    fun aTranslatedBrandIsCaught() {
        val tmp = copyRes()
        val f = File(tmp, "src/main/res/values-fr/strings.xml")
        f.writeText(f.readText().replace("iPhone", "téléphone"))
        assertTrue(check(tmp).any { it.contains("main values-fr: brand iPhone") })
        tmp.deleteRecursively()
    }

    private fun copyRes(): File {
        val tmp = kotlin.io.path.createTempDirectory("res").toFile()
        for (s in StringRes.SOURCE_SETS) {
            StringRes.resDir(s).copyRecursively(File(tmp, "src/$s/res"))
        }
        return tmp
    }

    companion object {
        /** Plural quantities Android (CLDR) asks for, per language. */
        val QUANTITIES = mapOf(
            "" to setOf("one", "other"),
            "de" to setOf("one", "other"),
            "fr" to setOf("one", "many", "other"),
            "es" to setOf("one", "many", "other"),
            "it" to setOf("one", "many", "other"),
            "pt-rBR" to setOf("one", "many", "other"),
            "pt" to setOf("one", "many", "other"),
            "ja" to setOf("other"),
            "hi" to setOf("one", "other"),
            "nl" to setOf("one", "other"),
            "pl" to setOf("one", "few", "many", "other"),
            "sv" to setOf("one", "other"),
        )

        /** Polish declines device names ("na iPhonie lub iPadzie"); the brand stays recognisable. */
        private val INFLECTED_STEMS = mapOf("iPhone" to "iPhon", "iPad" to "iPad")

        fun check(moduleRoot: File): List<String> {
            val problems = ArrayList<String>()
            for (set in StringRes.SOURCE_SETS) {
                val def = StringRes.load(set, "", moduleRoot)
                val defStrings = def.values.filter { it.translatable && '#' !in it.key }.associateBy { it.key }
                val defPlurals = def.values.filter { it.translatable && '#' in it.key }.groupBy { StringRes.base(it.key) }
                for (r in def.values) {
                    StringRes.escapeProblems(r.raw).forEach { problems += "$set values: ${r.key} $it" }
                }
                for (loc in StringRes.LOCALES) {
                    val tag = "$set values-$loc"
                    val tr = StringRes.load(set, loc, moduleRoot)
                    val trStrings = tr.values.filter { '#' !in it.key }.associateBy { it.key }
                    val trPlurals = tr.values.filter { '#' in it.key }.groupBy { StringRes.base(it.key) }
                    for ((key, d) in defStrings) {
                        val t = trStrings[key]
                        if (t == null) {
                            problems += "$tag: missing $key"
                            continue
                        }
                        compare(tag, key, d.raw, t.raw, problems)
                    }
                    (trStrings.keys - defStrings.keys).forEach { problems += "$tag: unknown key $it" }
                    for ((name, items) in defPlurals) {
                        val tItems = trPlurals[name]
                        if (tItems == null) {
                            problems += "$tag: missing plural $name"
                            continue
                        }
                        val have = tItems.map { it.key.substringAfter('#') }.toSet()
                        val want = QUANTITIES[loc] ?: setOf("other")
                        (want - have).forEach { problems += "$tag: plural $name lacks $it" }
                        val ref = items.first { it.key.endsWith("#other") }.raw
                        for (t in tItems) compare(tag, t.key, ref, t.raw, problems)
                    }
                    (trPlurals.keys - defPlurals.keys).forEach { problems += "$tag: unknown plural $it" }
                    for (t in tr.values) {
                        StringRes.escapeProblems(t.raw).forEach { problems += "$tag: ${t.key} $it" }
                        if (t.raw.isBlank()) problems += "$tag: ${t.key} is empty"
                    }
                }
            }
            return problems
        }

        private fun compare(tag: String, key: String, def: String, tr: String, problems: MutableList<String>) {
            val dp = StringRes.placeholders(def)
            val tp = StringRes.placeholders(tr)
            if (dp != tp) problems += "$tag: placeholders of $key differ: $dp vs $tp"
            for (b in StringRes.BRANDS) {
                val stem = INFLECTED_STEMS[b] ?: b
                if (def.contains(b) && !tr.contains(stem)) problems += "$tag: brand $b missing in $key"
            }
        }
    }
}
