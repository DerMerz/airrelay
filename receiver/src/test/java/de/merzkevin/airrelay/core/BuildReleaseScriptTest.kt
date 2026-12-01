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
 * v<versionName> on github.com/DerMerz/airrelay (whatever origin points at), nothing unreadable in the
 * tree, no git hook run during the checks, with every submodule at the commit that tag records, nothing hidden by
 * index flags or ignore rules, and OpenSSL built anew from the tarball with the pinned SHA-256. The
 * certificate it expects is fixed in the script, nothing in the
 * environment replaces it. Its own checks (tools/test_build_release.sh: a throwaway git
 * repository with a local origin, stand-ins for Gradle and the signing tools, no network) run
 * with every unit test run, so packaging stops when one of them breaks. The number of checks
 * and the names of the ones that hold the store rules are pinned so the list cannot shrink.
 *
 * The checks run once per test class, started with the git settings tools/build_release.sh exports
 * for its own git calls (and more of the same kind): Gradle runs as a child of that script, so this
 * is the environment the tests see in every store build. With them left in place the cases with a
 * hook, an fsmonitor or a replace ref proved nothing (13 failed setup checks in the Play build of
 * v0.1.6, 01.12.2026); tools/test_build_release.sh clears them before its first git call.
 */
class BuildReleaseScriptTest {
    @Test
    fun theChecksHoldWhenTheCallerExportsGitSettings() {
        val out = run.output
        val cleared = out.lines().firstOrNull { it.startsWith(CLEARED) }
        assertTrue("tools/test_build_release.sh does not report the git environment it cleared:\n$out", cleared != null)
        val names = cleared!!.removePrefix(CLEARED).trim().split(" ").toSet()
        for (name in CALLER_GIT_ENV.keys) {
            assertTrue("$name was set for the checks but is not among the cleared ones: $cleared", name in names)
        }
        assertEquals(out, emptyList<String>(), out.lines().filter { it.startsWith("FAIL test setup") })
        assertEquals(out, 0, run.exitCode)
    }

    @Test
    fun theStoreBuildScriptRefusesEveryWrongSignature() {
        val out = run.output
        assertEquals(out, 0, run.exitCode)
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
                "play: uninitialised submodule (-) at its commit, only the patched file changed",
                // C2: the submodule's own index, from which the native patch step restores files
                "play: foreign change staged in the submodule, working tree as patched, refused",
                "play: patched file taken out of the submodule index (git rm --cached) refused",
                "amazon: foreign change staged in the submodule, working tree as patched, refused",
                "play: staged change undone as the refusal says (reset -q), build goes ahead",
                // C3: every submodule the tag records, not only the patched one
                "play: only the second submodule, uninitialised (-), at another commit refused",
                "play: only the second submodule not checked out refused",
                "play: only a file of the second submodule changed refused",
                "amazon: only a file of the second submodule changed refused",
                "play: only the second submodule with a staged change, working tree untouched, refused",
                "play: both submodules uninitialised (-) at their commits, only the patched file changed",
                // C4: a refusal names the next step
                "play: patched submodule differs, the refusal names the native patch step",
                "play: second submodule changed, the refusal says it has no patches and what to undo",
                // D1: changes hidden by index flags, in the repository and in a submodule
                "play: changed file in the repository hidden by skip-worktree refused",
                "play: changed file in the repository hidden by assume-unchanged refused",
                "play: changed file in the submodule hidden by skip-worktree refused",
                "play: changed file in the submodule hidden by assume-unchanged refused",
                "amazon: changed file in the submodule hidden by assume-unchanged refused",
                "play: hidden change in the second submodule refused, the refusal names update-index",
                // D1: the step the refusal names really clears both marks (one combined call does not)
                "play: the step the refusal names clears both marks in the repository",
                "play: the step the refusal names clears both marks in the submodule",
                "play: after the named step the change is visible and stops the build as uncommitted",
                // D4: files git ignores, in a submodule and in receiver/src
                "play: file in UxPlay/lib hidden by the submodule's info/exclude refused",
                "amazon: file in UxPlay/lib hidden by the submodule's info/exclude refused",
                "play: file in receiver/src hidden by info/exclude refused",
                "play: ignored build output inside the second submodule refused",
                "play: .DS_Store in receiver/src and ignored build output outside it allowed",
                // D3: OpenSSL only from the tarball with the pinned SHA-256
                "play: earlier native build with another OpenSSL is removed, not reused",
                "amazon: earlier native build with another OpenSSL is removed, not reused",
                "play: OpenSSL tarball with another SHA-256 refused after the build",
                "amazon: OpenSSL tarball with another SHA-256 refused after the build",
                "play: no OpenSSL tarball for one ABI refused",
                "play: CMakeLists.txt without the OpenSSL pin refused",
                "CMakeLists.txt pins the published SHA-256 of OpenSSL 3.4.4",
                "cmake: earlier OpenSSL build next to the pinned tarball reused",
                "cmake: earlier OpenSSL build from another tarball refused",
                "cmake: earlier OpenSSL build without its tarball refused",
                "cmake: no SHA-256 pinned refused",
                // E1: git settings that report a changed tree as clean
                "play: new file in receiver/src with status.showUntrackedFiles=no in the repository refused",
                "play: new file in receiver/src with status.showUntrackedFiles=no in ~/.gitconfig refused",
                "amazon: new file in receiver/src with status.showUntrackedFiles=no in ~/.gitconfig refused",
                "play: new file in a submodule with status.showUntrackedFiles=no in the submodule refused",
                "play: buildSrc/ hidden by core.excludesFile in ~/.gitconfig refused",
                "play: gradle.properties hidden by info/exclude outside receiver/src refused",
                "play: changed file hidden by a core.fsmonitor that reports nothing refused",
                "play: changed file in a submodule hidden by core.fsmonitor refused",
                "play: same-length edit with old mtime hidden by core.checkStat=minimal and core.trustctime=false refused",
                "play: same-length edit in a submodule hidden by core.trustctime=false refused",
                "play: changed executable bit hidden by core.fileMode=false refused",
                "play: edit in a submodule hidden by a clean filter refused",
                "amazon: filter attribute in the repository's info/attributes refused",
                "play: filter attribute from core.attributesFile in ~/.gitconfig refused",
                "play: submodule on another commit with diff.ignoreSubmodules=all and submodule.<name>.ignore=all refused",
                // E2: Finder's .DS_Store passes only as a file of exactly that name
                "play: directory .DS_Store/ with sources in receiver/src refused",
                "play: .DS_Store_x.kt in receiver/src refused",
                "play: directory .DS_Store/ with sources in a submodule refused",
                "play: .DS_Store_x.c in a submodule refused",
                "play: .DS_Store_x.c in a submodule hidden by its info/exclude refused",
                "amazon: directory .DS_Store/ with sources in receiver/src refused",
                "amazon: directory .DS_Store/ with sources in a submodule refused",
                "play: real .DS_Store in receiver/src and in both submodules allowed",
                "amazon: real .DS_Store in receiver/src and in both submodules allowed",
                // F1/F2/F3: diff drivers, conversions, a work tree elsewhere, the committed .gitignore
                "play: edit in a submodule hidden from git diff by a textconv driver refused",
                "play: staged edit in a submodule hidden from git diff --cached by a textconv driver refused",
                "play: submodule whose core.worktree points at a clean copy refused",
                "play: core.worktree of the repository pointing at a clean copy refused",
                "play: GIT_DIR and GIT_WORK_TREE pointing at a clean copy ignored, the change refused",
                "play: tree of the tagged commit swapped by git replace refused",
                "play: .claude/settings.local.json hidden by core.excludesFile allowed, the committed .gitignore names .claude/",
                "amazon: edit in a submodule hidden from git diff by a textconv driver refused",
                "amazon: staged edit in a submodule hidden from git diff --cached by a textconv driver refused",
                "amazon: submodule whose core.worktree points at a clean copy refused",
                "amazon: core.worktree of the repository pointing at a clean copy refused",
                "amazon: GIT_DIR and GIT_WORK_TREE pointing at a clean copy ignored, the change refused",
                "amazon: tree of the tagged commit swapped by git replace refused",
                "amazon: .claude/settings.local.json hidden by core.excludesFile allowed, the committed .gitignore names .claude/",
                "play: edit in a submodule with diff.external and diff.<driver>.command refused",
                "play: tree of a submodule's recorded commit swapped by git replace refused",
                "play: ident attribute in a submodule's info/attributes refused",
                "amazon: working-tree-encoding attribute in the repository's info/attributes refused",
                "play: CRLF in a submodule hidden by core.autocrlf refused",
                "amazon: CRLF in receiver/src hidden by a text eol=crlf attribute refused",
                "amazon: untracked .claude/settings.local.json allowed, the committed .gitignore names .claude/",
                // G1 to G3: unreadable directories, hooks of the repository, the tag on GitHub itself
                "play: unreadable directory in a submodule refused",
                "amazon: unreadable directory in receiver/src refused",
                "play: unreadable untracked directory at the top of the tree refused",
                "amazon: unreadable info/exclude of a submodule refused",
                "play: unreadable directory in the ignored .gradle/ allowed",
                "play: no git hook ran during the checks", "amazon: no git hook ran during the checks",
                "play: tag only on the fork origin points at refused",
                "amazon: url.insteadOf in .git/config sending the tag question to a fork refused",
                "play: url.insteadOf in the global config sending the tag question to a fork refused",
                "amazon: origin in ssh form, tag on GitHub, allowed",
                "play: unreachable GitHub refused",
                // H1 to H3: fsmonitor outside gitc, the check again before Gradle, filters before the first status, FIFOs
                "play: core.fsmonitor of a submodule that writes into the tree is never run",
                "amazon: core.fsmonitor of a submodule that writes into the tree is never run",
                "play: file changed after the first check refused by the check right before Gradle",
                "amazon: file changed after the first check refused by the check right before Gradle",
                "play: submodule file changed after the first check refused by the check right before Gradle",
                "play: HEAD moved after the tag check refused by the check right before Gradle",
                "play: clean filter that deletes its own attribute refused before git status runs it",
                "amazon: clean filter that deletes its own attribute refused before git status runs it",
                "play: clean filter in a submodule that deletes its own attribute refused before git status runs it",
                "play: FIFO in receiver/src refused", "amazon: FIFO in receiver/src refused",
                "play: FIFO in a submodule refused")) {
            assertTrue("check '$name' is gone", out.contains("ok   $name"))
        }
    }

    private class Run(val exitCode: Int, val output: String)

    private companion object {
        const val CHECKS = 199
        const val CLEARED = "git environment of the caller cleared:"

        // What tools/build_release.sh exports before Gradle (core.hooksPath, core.fsmonitor,
        // GIT_NO_REPLACE_OBJECTS), plus settings of the same kind that would hide a change from git
        // status, a GIT_DIR pointing nowhere and a -c setting passed down by a calling git.
        val CALLER_GIT_ENV = mapOf(
            "GIT_CONFIG_COUNT" to "4",
            "GIT_CONFIG_KEY_0" to "core.hooksPath", "GIT_CONFIG_VALUE_0" to "/dev/null",
            "GIT_CONFIG_KEY_1" to "core.fsmonitor", "GIT_CONFIG_VALUE_1" to "false",
            "GIT_CONFIG_KEY_2" to "status.showUntrackedFiles", "GIT_CONFIG_VALUE_2" to "all",
            "GIT_CONFIG_KEY_3" to "core.trustctime", "GIT_CONFIG_VALUE_3" to "true",
            "GIT_NO_REPLACE_OBJECTS" to "1",
            "GIT_CONFIG_PARAMETERS" to "'core.filemode'='true'",
            "GIT_DIR" to "/nonexistent/airrelay.git",
        )

        val run: Run by lazy {
            val root = generateSequence(File("").absoluteFile) { it.parentFile }
                .first { File(it, "tools/build_release.sh").exists() && File(it, "settings.gradle.kts").exists() }
            val pb = ProcessBuilder("bash", "tools/test_build_release.sh")
                .directory(root)
                .redirectErrorStream(true)
            pb.environment().putAll(CALLER_GIT_ENV)
            val p = pb.start()
            val out = p.inputStream.bufferedReader().readText()
            // 204 s on the Mac mini alone with 187 checks (01.12.2026); room for a parallel Gradle test run
            assertTrue("tools/test_build_release.sh did not finish", p.waitFor(600, TimeUnit.SECONDS))
            Run(p.exitValue(), out)
        }
    }
}
