/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.File

/**
 * The counter of free transfers ("3 free transfers left") fits on one line of the waiting and
 * lock screen of a 1080p TV (960x540 dp, font scale capped at 1.0, FontScale) in every language,
 * also beside the "Continue for free" button after a time-up. Measured on the JVM with the
 * system sans-serif font (wider than Roboto) plus 15 % (counter alone) or 5 % (with the button).
 * ScreenFitTest checks the real rendering in Robolectric; this one runs without an Android SDK.
 */
class TrialTextWidthTest {

    private val layout = File(StringRes.moduleDir, "src/main/res/layout/activity_main.xml").readText()

    /** Width of the text column beside the hero picture, from the layout itself. */
    private fun columnDp(): Int {
        val hero = layout.substringAfter("android:id=\"@+id/hero_image\"").substringBefore("/>")
        val heroWidth = Regex("layout_width=\"(\\d+)dp\"").find(hero)!!.groupValues[1].toInt()
        val heroMargin = Regex("layout_marginStart=\"(\\d+)dp\"").find(hero)!!.groupValues[1].toInt()
        val root = layout.substringAfter("<!-- waiting layout").substringAfter("-->").substringBefore(">")
        val start = Regex("paddingStart=\"(\\d+)dp\"").find(root)!!.groupValues[1].toInt()
        val end = Regex("paddingEnd=\"(\\d+)dp\"").find(root)!!.groupValues[1].toInt()
        return TV_WIDTH_DP - start - end - heroWidth - heroMargin
    }

    private fun view(id: String): String = layout.substringAfter("android:id=\"@+id/$id\"").substringBefore("/>")

    private fun intAttr(view: String, name: String): Int = Regex("$name=\"(\\d+)(dp|sp)\"").find(view)!!.groupValues[1].toInt()

    private val font = Font(Font.SANS_SERIF, Font.PLAIN, 100)
    private val frc = FontRenderContext(null, true, true)

    private fun widthDp(text: String, sizeSp: Int): Double {
        assertEquals("no font for \"$text\"", -1, font.canDisplayUpTo(text))
        return font.getStringBounds(text, frc).width / 100.0 * sizeSp * SAFETY
    }

    private fun texts(locale: String): Map<String, String> =
        StringRes.load("main", locale).mapValues { StringRes.display(it.value.raw) }

    @Test
    fun theCounterFitsOnOneLineInEveryLanguage() {
        val column = columnDp()
        assertEquals("the layout changed: 960 - 72 - 56 - 300 - 32", 500, column)
        val counter = view("trial_counter")
        val button = view("trial_continue")
        val counterSp = intAttr(counter, "android:textSize")
        val counterPad = intAttr(counter, "android:paddingStart") + intAttr(counter, "android:paddingEnd")
        val buttonSp = intAttr(button, "android:textSize")
        val buttonPad = intAttr(button, "android:paddingStart") + intAttr(button, "android:paddingEnd") + intAttr(button, "android:layout_marginStart")
        val locales = listOf("") + StringRes.LOCALES
        var checked = 0
        val tooWide = ArrayList<String>()
        for (locale in locales) {
            val t = texts(locale)
            val forms = t.filterKeys { StringRes.base(it) == "trial_remaining" }.values
            assertTrue("$locale: no counter text", forms.isNotEmpty())
            val buttonDp = widthDp(t.getValue("trial_continue"), buttonSp) + buttonPad
            for (form in forms) {
                for (n in 1..3) {
                    val text = form.replace("%d", n.toString())
                    val alone = widthDp(text, counterSp) + counterPad
                    // the button only shows while free transfers are left after a time-up
                    val withButton = (alone + buttonDp) / SAFETY * SAFETY_WITH_BUTTON
                    if (alone > column || withButton > column) {
                        tooWide += "$locale \"$text\": ${alone.toInt()} dp, with button ${withButton.toInt()} dp > $column dp"
                    }
                    checked++
                }
            }
        }
        assertTrue(tooWide.joinToString("\n"), tooWide.isEmpty())
        assertTrue("$checked texts", checked >= 12 * 2 * 3)
    }

    /** Too long a text must wrap, never end in "…": no view of the trial cuts its text. */
    @Test
    fun noTrialTextIsCutWithAnEllipsis() {
        for (id in listOf("trial_counter", "trial_continue", "trial_warning")) {
            val v = view(id)
            assertFalse("$id cuts its text", v.contains("ellipsize"))
            assertFalse("$id is limited to one line", v.contains("maxLines") || v.contains("singleLine"))
        }
        for (locale in listOf("") + StringRes.LOCALES) {
            for ((k, v) in texts(locale)) {
                if (k.startsWith("trial_")) {
                    assertFalse("$locale $k ends in an ellipsis", v.trimEnd().endsWith("…") || v.trimEnd().endsWith("..."))
                }
            }
        }
    }

    /** Counter-check: a text that is too long is caught. */
    @Test
    fun aTooLongCounterIsCaught() {
        val long = "Il vous reste encore %d diffusions gratuites sur ce téléviseur".replace("%d", "3")
        assertTrue(widthDp(long, 16) + 32 > columnDp())
    }

    companion object {
        const val TV_WIDTH_DP = 960
        /** On the counter alone. */
        const val SAFETY = 1.15
        /** On counter and button in one row (measured 2026-12-13 with Inter: at most 464 dp of 500). */
        const val SAFETY_WITH_BUTTON = 1.05
    }
}
