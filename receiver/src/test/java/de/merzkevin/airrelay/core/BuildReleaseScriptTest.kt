/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The store build script (tools/build_release.sh play) refuses a debug or foreign signature,
 * a missing key and an unknown store. Its own checks (tools/test_build_release.sh, stand-ins
 * for Gradle and the signing tools, no network) run with every unit test run, so packaging
 * stops when one of them breaks. The number of checks is pinned so the list cannot shrink.
 */
class BuildReleaseScriptTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "tools/build_release.sh").exists() && File(it, "settings.gradle.kts").exists() }

    @Test
    fun theStoreBuildScriptRefusesEveryWrongSignature() {
        val p = ProcessBuilder("bash", "tools/test_build_release.sh")
            .directory(root)
            .redirectErrorStream(true)
            .start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue("tools/test_build_release.sh did not finish", p.waitFor(60, TimeUnit.SECONDS))
        assertEquals(out, 0, p.exitValue())
        assertTrue(out, out.contains("all checks passed"))
        assertEquals(out, CHECKS, out.lines().count { it.startsWith("ok   ") })
        for (name in listOf("APK with debug certificate", "AAB with debug certificate", "AAB with a foreign key",
                "everything in order: APK and bundle built without debug fallback")) {
            assertTrue("check '$name' is gone", out.contains("ok   $name"))
        }
    }

    private companion object {
        const val CHECKS = 13
    }
}
