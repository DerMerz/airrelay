/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import android.graphics.Paint
import android.graphics.Typeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The counter of free transfers ("3 free transfers left") fits on one line of the waiting and
 * lock screen of a 1080p TV (960x540 dp, font scale capped at 1.0, FontScale) in every language,
 * also beside the "Continue for free" button after a time-up. Measured by the Android text
 * engine (Robolectric, native graphics: Minikin with the device fonts, CJK and Devanagari
 * included) in the font each view really uses, plus 15 % (counter alone) or 5 % (with the
 * button). java.awt is not on the classpath of Android unit tests (Mac-Lauf 13.12.2026: the
 * former AWT measurement did not compile with the Android SDK). ScreenFitTest checks the
 * laid-out activity; this one checks every plural form and count against the column.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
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

    /** The counter has no font of its own: the theme's TextView, sans-serif. */
    private val counterPaint = paint("sans-serif")
    /** The button is a TvButton: sans-serif-medium (pinned in fontsAreTheOnesOfTheViews). */
    private val buttonPaint = paint("sans-serif-medium")

    private fun paint(family: String) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(family, Typeface.NORMAL)
        textSize = 100f
    }

    private fun widthDp(text: String, sizeSp: Int, paint: Paint = counterPaint): Double {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = String(Character.toChars(cp))
            assertTrue("no glyph for '$ch' in \"$text\"", Character.isWhitespace(cp) || paint.hasGlyph(ch))
            i += Character.charCount(cp)
        }
        val w = paint.measureText(text).toDouble()
        assertTrue("nothing measured for \"$text\"", text.isBlank() || w > 0.0)
        return w / 100.0 * sizeSp
    }

    private fun styleBlock(name: String): String {
        val themes = File(StringRes.moduleDir, "src/main/res/values/themes.xml").readText()
        return themes.substringAfter("<style name=\"$name\"").substringBefore("</style>")
    }

    /** The measurement uses the fonts the views really have; a new font must change this test. */
    @Test
    fun fontsAreTheOnesOfTheViews() {
        val counter = view("trial_counter")
        assertFalse("trial_counter got its own font", counter.contains("fontFamily") || counter.contains("style="))
        assertFalse("the theme's TextView got a font", styleBlock("TextNoHyphens").contains("fontFamily"))
        assertTrue("trial_continue is no TvButton", view("trial_continue").contains("style=\"@style/TvButton\""))
        assertTrue("TvButton changed its font", styleBlock("TvButton").contains("<item name=\"android:fontFamily\">sans-serif-medium</item>"))
        // medium really is a different (wider) face than regular, so the two paints are not one
        assertTrue(buttonPaint.measureText("Continuer gratuitement") > counterPaint.measureText("Continuer gratuitement"))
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
            val buttonText = widthDp(t.getValue("trial_continue"), buttonSp, buttonPaint)
            for (form in forms) {
                for (n in 1..3) {
                    val text = form.replace("%d", n.toString())
                    val counterText = widthDp(text, counterSp)
                    val alone = aloneDp(counterText, counterPad)
                    // the button only shows while free transfers are left after a time-up
                    val withButton = withButtonDp(counterText, buttonText, counterPad, buttonPad)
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
        assertTrue(aloneDp(widthDp(long, 16), 32) > columnDp())
    }

    /**
     * Counter-check of the row with the button: a counter that fits alone, beside a button text
     * that is too long, is caught. Without the button's text in the sum it would pass.
     */
    @Test
    fun aTooLongButtonIsCaught() {
        val counter = widthDp("3 free transfers left", 16)
        assertTrue("the counter alone must fit for this check", aloneDp(counter, 32) <= columnDp())
        val button = widthDp("Continue watching for free on this television right now", 16, buttonPaint)
        assertTrue(withButtonDp(counter, button, 32, 52) > columnDp())
    }

    /**
     * The safety factor scales the measured text widths only, never the paddings and margins,
     * which are exact dp (Befund 2, 13.12.2026). Fixed numbers, so a change of the formula
     * cannot pass unnoticed.
     */
    @Test
    fun theSafetyFactorScalesTextsNotPaddings() {
        assertEquals(377.0, aloneDp(300.0, 32), 1e-9)
        assertEquals(32.0, aloneDp(0.0, 32), 1e-9)
        assertEquals(399.0, withButtonDp(200.0, 100.0, 32, 52), 1e-9)
        assertEquals(84.0, withButtonDp(0.0, 0.0, 32, 52), 1e-9)
    }

    companion object {
        const val TV_WIDTH_DP = 960
        /** On the counter alone. */
        const val SAFETY = 1.15
        /** On counter and button in one row. */
        const val SAFETY_WITH_BUTTON = 1.05

        /** Counter alone: its text width plus 15 %, its paddings exact. */
        fun aloneDp(counterText: Double, counterPad: Int): Double = counterText * SAFETY + counterPad

        /** Counter and button in one row: both text widths plus 5 %, paddings and margin exact. */
        fun withButtonDp(counterText: Double, buttonText: Double, counterPad: Int, buttonPad: Int): Double =
            (counterText + buttonText) * SAFETY_WITH_BUTTON + counterPad + buttonPad
    }
}
