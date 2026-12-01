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
 * The store build script (tools/build_release.sh play|amazon) refuses a debug or foreign
 * signature, a missing key, an unknown store, an App Tester file or a missing Amazon key in
 * the Amazon APK, and every build that does not come from a clean commit tagged
 * v<versionName> on origin, with every submodule at the commit that tag records. The certificate it expects is fixed in the script, nothing in the
 * environment replaces it. Its own checks (tools/test_build_release.sh: a throwaway git
 * repository with a local origin, stand-ins for Gradle and the signing tools, no network) run
 * with every unit test run, so packaging stops when one of them breaks. The number of checks
 * and the names of the ones that hold the store rules are pinned so the list cannot shrink.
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
        assertTrue("tools/test_build_release.sh did not finish", p.waitFor(180, TimeUnit.SECONDS))
        assertEquals(out, 0, p.exitValue())
        assertTrue(out, out.contains("all checks passed"))
        assertEquals(out, CHECKS, out.lines().count { it.startsWith("ok   ") })
        for (name in listOf("APK with debug certificate", "AAB with debug certificate", "AAB with a foreign key",
                "everything in order: APK and bundle built without debug fallback",
                "play: certificate from the environment ignored",
                "amazon: App Tester file in the APK", "amazon: Amazon key missing in the APK",
                "amazon: Amazon key missing in the source", "amazon: everything in order",
                "play: changed file refused", "play: untracked file refused", "play: commit after the tag refused",
                "amazon: changed file refused", "amazon: commit after the tag refused",
                "play: tag only local, not on origin refused", "play: tag on origin at another commit refused",
                "no switch skips the source check",
                "play: initialised submodule at another commit (+) refused",
                "play: uninitialised submodule at another commit (-) refused",
                "amazon: uninitialised submodule at another commit (-) refused",
                "play: submodule not checked out refused",
                "play: patched file changed beyond its patch refused",
                "play: untracked file in the submodule refused",
                "play: untracked file in third_party outside a submodule refused",
                "play: uninitialised submodule (-) at its commit, only the patched file changed")) {
            assertTrue("check '$name' is gone", out.contains("ok   $name"))
        }
    }

    private companion object {
        const val CHECKS = 52
    }
}
