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
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.font.FontRenderContext
import java.util.Locale

/**
 * Text measurement without the Android SDK (T-AIRRELAY-SPRACHEN). German and English are laid
 * out on the real screens by ScreenFitTest (Robolectric, 1920x1080 and 1280x720 = 960x540 dp,
 * font scales up to 2.0). Here every other language is set with a real font into the box its
 * view has on that canvas ([BOXES], text size in sp and usable width in dp, read from
 * activity_main.xml) and wrapped like a TextView does. A language may need no more lines than
 * the longer of German and English at the same font scale up to [STRICT_UP_TO]: then it fits
 * wherever those two fit.
 * A single-line view ([SINGLE_LINE]) must stay on one line at font scale 1.0 in every language.
 * Texts that only appear in system notifications or scroll (licences) are not measured.
 */
class TextWidthTest {

    @Test
    fun noLanguageNeedsMoreLinesThanGermanOrEnglish() {
        val rows = measure()
        val over = rows.filter { (it.scale <= STRICT_UP_TO && it.lines > it.refLines) || (it.key in SINGLE_LINE && it.scale == 1.0f && it.lines > 1) }
        val widest = rows.filter { it.scale == 1.0f }.groupBy { it.locale }.map { (loc, r) ->
            val w = r.maxBy { it.widthDp / it.boxDp }
            "$loc widest ${w.key} %.0f of %.0f dp".format(Locale.ROOT, w.widthDp, w.boxDp)
        }
        println(widest.joinToString("\n"))
        println("font scale 2.0, more lines than de/en (ScreenFitTest decides): " +
            rows.count { it.scale == 2.0f && it.lines > it.refLines })
        if (over.isNotEmpty()) {
            fail(over.joinToString("\n") { "${it.locale} ${it.key} x${it.scale}: ${it.lines} lines, de/en ${it.refLines} \"${it.text}\"" })
        }
    }

    @Test
    fun everyLanguageAndScaleIsMeasured() {
        val rows = measure()
        assertEquals(StringRes.LOCALES.filter { it != "de" }.toSet(), rows.map { it.locale }.toSet())
        assertEquals(SCALES.toSet(), rows.map { it.scale }.toSet())
        assertTrue(rows.size >= (StringRes.LOCALES.size - 1) * SCALES.size * 40)
    }

    @Test
    fun anOverlongButtonTextIsCaught() {
        val en = StringRes.load("main", "")
        val de = StringRes.load("main", "de")
        val rows = rowsFor("xx", "retry", "Bitte versuchen Sie es jetzt gleich noch einmal von ganz vorn", en, de)
        assertTrue(rows.any { it.lines > it.refLines })
    }

    @Test
    fun japaneseWrapsWithoutSpaces() {
        assertTrue(lines("サブスクリプションを復元しました。ミラーリングを利用できます。", 24f, 200f) > 1)
    }

    data class Row(val locale: String, val key: String, val scale: Float, val text: String,
                   val lines: Int, val refLines: Int, val widthDp: Double, val boxDp: Double)

    class Box(val sp: Float, val widthDp: Float, val allCaps: Boolean = false, val letterSpacing: Float = 0f)

    companion object {
        val SCALES = listOf(1.0f, 1.15f, 1.3f, 2.0f)

        /** Up to this font scale a language may not add a line. Font scale 2.0 is measured and
         *  printed here, the verdict for it is ScreenFitTest (absolute layout, every language). */
        const val STRICT_UP_TO = 1.3f

        /** Canvas 960 dp: waiting panel 72 + 56 dp padding = 832 dp; next to the 300 dp picture
         *  the text column keeps about 500 dp; the offer box has 24 dp padding on both sides. */
        private const val COLUMN = 500f
        private const val OFFER = 784f
        private val STATUS = Box(18f, COLUMN, allCaps = true, letterSpacing = 0.12f)
        private val TITLE = Box(60f, COLUMN)
        private val BODY = Box(24f, COLUMN)
        private val STEP = Box(24f, COLUMN - 36f - 16f)
        private val HEADLINE = Box(26f, OFFER)
        private val OFFER_TEXT = Box(16f, OFFER)
        private val OPTION_TITLE = Box(18f, 300f)
        private val OPTION_DETAIL = Box(16f, 300f)
        private val TV_BUTTON = Box(20f, 380f)
        private val SMALL_BUTTON = Box(16f, 260f)

        val BOXES: Map<String, Box> = mapOf(
            "status_starting" to STATUS, "status_ready" to STATUS, "status_audio" to STATUS,
            "status_problem" to STATUS, "status_locked" to STATUS,
            "no_network_title" to TITLE, "start_failed_title" to TITLE,
            "step_control_center" to STEP, "step_mirroring" to STEP, "step_choose" to STEP,
            "audio_body" to BODY, "no_network_body" to BODY, "port_in_use_body" to BODY,
            "start_failed_body" to BODY, "locked_body" to BODY,
            "retry" to TV_BUTTON, "network_settings" to TV_BUTTON,
            "ip_address" to Box(16f, 600f), "wifi_weak" to Box(16f, 680f), "wifi_busy_24ghz" to Box(16f, 680f),
            "licenses" to SMALL_BUTTON, "restore" to SMALL_BUTTON,
            "connecting" to Box(28f, 900f), "stop_hint" to Box(22f, 900f), "video_not_playable" to Box(16f, 600f),
            "offer_headline_trial_days" to HEADLINE, "offer_headline_trial" to HEADLINE, "offer_headline" to HEADLINE,
            "checking_headline" to HEADLINE, "unreachable_headline" to HEADLINE, "overdue_headline" to HEADLINE,
            "attempt_refused" to Box(18f, OFFER),
            "term_yearly" to OPTION_TITLE, "term_monthly" to OPTION_TITLE,
            "price_trial_days_yearly" to OPTION_DETAIL, "price_trial_days_monthly" to OPTION_DETAIL,
            "price_trial_yearly" to OPTION_DETAIL, "price_trial_monthly" to OPTION_DETAIL,
            "price_yearly" to OPTION_DETAIL, "price_monthly" to OPTION_DETAIL, "price_unknown" to OPTION_DETAIL,
            "yearly_compare_percent" to Box(15f, 300f), "yearly_compare" to Box(15f, 300f),
            "trial_remaining" to Box(16f, COLUMN),
            "trial_warning" to Box(20f, 600f), "trial_time_up" to HEADLINE, "trial_used_up" to HEADLINE,
            "rating_title" to Box(26f, 560f), "rating_body" to Box(18f, 560f),
            "rating_yes" to Box(20f, 180f), "rating_later" to Box(20f, 180f), "rating_no" to Box(20f, 180f),
        )

        /** maxLines="1" in the layout. */
        val SINGLE_LINE = setOf("wifi_weak", "wifi_busy_24ghz")

        private val NOT_ON_SCREEN = setOf("notification_channel", "notification_title", "notification_text",
            "alert_channel", "alert_mirroring", "alert_refused", "licenses_intro")

        private val FRC = FontRenderContext(null, true, true)
        private val FONT_CANDIDATES = listOf("SansSerif", "Inter", "FreeSans", "IPAGothic", "Noto Sans Devanagari",
            "Kohinoor Devanagari", "Hiragino Sans", "Noto Sans CJK JP")
        private val installed by lazy {
            GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet() + "SansSerif"
        }

        private fun fontFor(text: String, size: Float): Font =
            FONT_CANDIDATES.filter { it in installed }.map { Font(it, Font.PLAIN, 1).deriveFont(size) }
                .firstOrNull { it.canDisplayUpTo(text) == -1 }
                ?: throw AssertionError("no font on this machine can show \"$text\"")

        fun width(text: String, size: Float, letterSpacing: Float = 0f): Double =
            fontFor(text, size).getStringBounds(text, FRC).width + text.length * letterSpacing * size

        /** Break points like a TextView: spaces, and between any two CJK characters. */
        private fun tokens(line: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            for (c in line) {
                val cjk = Character.UnicodeScript.of(c.code) in setOf(Character.UnicodeScript.HAN,
                    Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA) || c in "。、！？「」ー"
                sb.append(c)
                if (c == ' ' || cjk) {
                    out += sb.toString()
                    sb.clear()
                }
            }
            if (sb.isNotEmpty()) out += sb.toString()
            return out
        }

        fun lines(text: String, size: Float, boxDp: Float, letterSpacing: Float = 0f): Int = text.lines().sumOf { para ->
            var n = 1
            var current = ""
            for (t in tokens(para)) {
                val next = current + t
                if (current.isNotEmpty() && width(next.trimEnd(), size, letterSpacing) > boxDp) {
                    n++
                    current = t
                } else {
                    current = next
                }
            }
            n
        }

        fun sample(raw: String): String = StringRes.display(raw)
            .replace("%1\$s", "Wohnzimmer Fire TV").replace("%2\$s", "4,99 €")
            .replace("%1\$d", "7").replace("%2\$d", "30").replace("%d", "2").replace("%%", "%")

        fun rowsFor(locale: String, key: String, raw: String, en: Map<String, TextRes>, de: Map<String, TextRes>): List<Row> {
            val base = StringRes.base(key)
            val box = BOXES[base] ?: BODY
            val refKey = if ('#' in key) "$base#other" else key
            val refs = listOfNotNull(en[refKey], de[refKey]).map { sample(it.raw) }
            if (refs.isEmpty()) {
                return emptyList()
            }
            fun prep(s: String) = if (box.allCaps) s.uppercase(Locale.ROOT) else s
            val text = prep(sample(raw))
            return SCALES.map { scale ->
                val size = box.sp * scale
                Row(locale, key, scale, text,
                    lines(text, size, box.widthDp, box.letterSpacing),
                    refs.maxOf { lines(prep(it), size, box.widthDp, box.letterSpacing) },
                    text.lines().maxOf { width(it, size, box.letterSpacing) }, box.widthDp.toDouble())
            }
        }

        fun measure(): List<Row> {
            val rows = ArrayList<Row>()
            for (set in StringRes.SOURCE_SETS) {
                val en = StringRes.load("main", "") + StringRes.load(set, "")
                val de = StringRes.load("main", "de") + StringRes.load(set, "de")
                for (loc in StringRes.LOCALES.filter { it != "de" }) {
                    for (t in StringRes.load(set, loc).values) {
                        if (StringRes.base(t.key) in NOT_ON_SCREEN) {
                            continue
                        }
                        rows += rowsFor(loc, t.key, t.raw, en, de)
                    }
                }
            }
            return rows
        }
    }
}
