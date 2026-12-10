/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * T-AIRRELAY-BEWERTUNG. The full cross product of [ratingDecision] is compared with the
 * hand-written table rating-table.txt; the number of cases is pinned, and wrong rules must be
 * caught by the table (counter-check). The answers are played through as a user would.
 */
class RatingPromptTest {

    private data class Case(val subscribed: Boolean, val days: Int, val later: Int, val since: Long, val done: Boolean)

    private fun table(): Map<Case, RatingDecision> =
        javaClass.getResourceAsStream("rating-table.txt")!!.bufferedReader().readLines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val p = line.split(Regex("\\s+"))
                Case(p[0] == "yes", p[1].toInt(), p[2].toInt(), p[3].toLong(), p[4] == "yes") to RatingDecision.valueOf(p[5])
            }

    private fun crossProduct(): List<Case> =
        listOf(false, true).flatMap { s -> listOf(4, 5).flatMap { d -> (0..3).flatMap { l -> listOf(6L, 7L).flatMap { t ->
            listOf(false, true).map { done -> Case(s, d, l, t, done) } } } } }

    private fun mismatches(rule: (Boolean, Int, Int, Long, Boolean) -> RatingDecision): List<String> {
        val want = table()
        return crossProduct().mapNotNull { c ->
            val got = rule(c.subscribed, c.days, c.later, c.since, c.done)
            if (got != want[c]) "$c: want ${want[c]}, got $got" else null
        }
    }

    @Test
    fun tableCoversTheFullCrossProduct() {
        assertEquals(CASES, crossProduct().size)
        assertEquals(CASES, table().size)
        assertEquals(crossProduct().toSet(), table().keys)
    }

    @Test
    fun decisionMatchesTheTable() {
        val wrong = mismatches(::ratingDecision)
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun wrongRulesAreCaughtByTheTable() {
        // non-subscribers asked as well
        assertFalse(mismatches { _, d, l, t, done -> ratingDecision(true, d, l, t, done) }.isEmpty())
        // four days are enough
        assertFalse(mismatches { s, d, l, t, done -> ratingDecision(s, d + 1, l, t, done) }.isEmpty())
        // "Later" waits only six days
        assertFalse(mismatches { s, d, l, t, done -> ratingDecision(s, d, l, t + 1, done) }.isEmpty())
        // "Later" forever
        assertFalse(mismatches { s, d, l, t, done -> ratingDecision(s, d, minOf(l, 2), t, done) }.isEmpty())
        // "No thanks" forgotten
        assertFalse(mismatches { s, d, l, t, _ -> ratingDecision(s, d, l, t, false) }.isEmpty())
    }

    @Test
    fun aDayCountsOnceAndAnAnswerIsKept() {
        var s = RatingState()
        for (day in listOf(100L, 100L, 101L, 103L, 103L, 110L)) {
            s = s.withSuccess(day)
        }
        assertEquals(4, s.successDays)
        assertEquals(RatingDecision.TOO_FEW_DAYS, s.decision(true, 110))
        s = s.withSuccess(111)
        assertEquals(RatingDecision.ASK, s.decision(true, 111))
        assertEquals(RatingDecision.NOT_SUBSCRIBED, s.decision(false, 111))
    }

    @Test
    fun laterThreeTimesThenNever() {
        var s = RatingState(successDays = 5, lastSuccessDay = 200)
        var today = 200L
        for (round in 1..3) {
            assertEquals("round $round", RatingDecision.ASK, s.decision(true, today))
            s = s.withAnswer(RatingAnswer.LATER, today)
            val expected = if (round < 3) RatingDecision.WAIT_AFTER_LATER else RatingDecision.NEVER
            assertEquals("round $round", expected, s.decision(true, today + 6))
            today += 7
        }
        assertEquals(RatingDecision.NEVER, s.decision(true, today))
        assertEquals(RatingDecision.NEVER, s.decision(true, today + 1000))
    }

    @Test
    fun yesAndNoThanksEndIt() {
        val s = RatingState(successDays = 9, lastSuccessDay = 300)
        assertEquals(RatingDecision.NEVER, s.withAnswer(RatingAnswer.NO_THANKS, 300).decision(true, 900))
        assertEquals(RatingDecision.NEVER, s.withAnswer(RatingAnswer.YES, 300).decision(true, 900))
    }

    @Test
    fun storedStateSurvivesARestartAndOldDevicesStartEmpty() {
        val disk = FreeTrialTest.MemoryStore()
        assertEquals(RatingState(), RatingStore(disk).load())
        val s = RatingState(successDays = 3, lastSuccessDay = 42, laterCount = 1, laterDay = 40, done = false)
        assertTrue(RatingStore(disk).save(s))
        assertEquals(s, RatingStore(disk).load())
        val keys = disk.ints.keys + disk.longs.keys + disk.booleans.keys
        assertEquals(UsagePrefs.KEYS.toSet() - UsagePrefs.KEY_TRIAL_USED, keys)
    }

    @Test
    fun localDayFollowsTheTimeZone() {
        val ms = 1_796_000_000_000L
        assertEquals(localEpochDay(ms, 0) , Math.floorDiv(ms, 86_400_000L))
        assertEquals(localEpochDay(ms - 3_600_000L, 3_600_000), localEpochDay(ms, 0))
    }

    @Test
    fun storeLinks() {
        assertEquals(listOf("amzn://apps/android?p=de.merzkevin.airrelay",
            "https://www.amazon.com/gp/mas/dl/android?p=de.merzkevin.airrelay"), RatingLinks.forStore("amazon", "de.merzkevin.airrelay"))
        assertEquals("market://details?id=x", RatingLinks.forStore("play", "x").first())
    }

    @Test
    fun theDebugTriggerExistsOnlyInTheDebugBuild() {
        val module = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "src/main/AndroidManifest.xml").exists() && File(it, "build.gradle.kts").exists() }
        val debug = File(module, "src/debug/java/de/merzkevin/airrelay/DebugHooks.kt").readText()
        assertTrue(debug.contains("\"debug_rating\""))
        // every source set a release build is made of, our own source only, read file by file
        // (Nachprüfung 10.12., Befund 1: src/main as one string, third_party and the .git folders
        // of the submodules included, ran out of the 512 MB of the test JVM)
        val seen = ArrayList<String>()
        val found = ArrayList<String>()
        for (set in listOf("main", "release", "amazon", "play")) {
            for (f in ownSources(File(module, "src/$set"))) {
                seen += f.relativeTo(module).invariantSeparatorsPath
                if (f.readText().contains("debug_rating")) found += f.relativeTo(module).invariantSeparatorsPath
            }
        }
        // the scan is not empty: the screen, the service, a layout and the texts were read
        for (must in listOf("src/main/java/de/merzkevin/airrelay/MainActivity.kt",
                "src/main/java/de/merzkevin/airrelay/ReceiverService.kt", "src/main/AndroidManifest.xml",
                "src/main/res/layout/activity_main.xml", "src/main/res/values/strings.xml")) {
            assertTrue("$must was not read", must in seen)
        }
        assertTrue("only ${seen.size} files read", seen.size > 100)
        assertTrue("no file of third_party or .git is read", seen.none { "third_party" in it || "/.git/" in it })
        assertEquals("the debug trigger is in a release source", emptyList<String>(), found)
    }

    /** Kotlin, Java, XML and our own C/C++ under [dir], without third_party and .git. */
    private fun ownSources(dir: File): Sequence<File> =
        dir.walkTopDown()
            .onEnter { it.name != "third_party" && it.name != ".git" }
            .filter { it.isFile && it.extension in setOf("kt", "java", "xml", "c", "cpp", "h") }

    companion object {
        /** 2 subscription states x 2 day counts x 4 "Later" counts x 2 waiting times x 2 done. */
        const val CASES = 2 * 2 * 4 * 2 * 2
    }
}
