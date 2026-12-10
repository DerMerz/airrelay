/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Breaking-change detection. Asks "does the code still promise what installed builds and
 * existing devices rely on", not "does the code work".
 *
 * The contract is built from the real sources (manifest, Gradle file, Kotlin sources and
 * the identity function), never from a hand-kept list, and compared line by line with
 * the frozen copy in contract/compat-contract.txt.
 *
 * What survives an update of this app:
 *  - stored data: exactly one file, the cached subscription status
 *    (filesDir/entitlement.txt, EntitlementCache). Its keys, value kinds and raw status
 *    values come from the real encoder, not from a list; old files are pinned by the
 *    hand-written fixtures in EntitlementCacheTest. Any other persistence API that appears
 *    in src/main shows up here and fails the test until it is frozen on purpose.
 *  - the subscription SKUs: a renamed SKU loses every existing subscriber.
 *  - the AirPlay identity (device id and the pairing key UxPlay derives from it): a change
 *    makes every iPhone list the TV as a new device.
 *  - applicationId, launcher/boot components, notification channel id, dns-sd types.
 *
 * Refreeze only on purpose: AIRRELAY_FREEZE_CONTRACT=1 ./gradlew :receiver:testDebugUnitTest
 * and commit the diff of compat-contract.txt with the change that caused it.
 */
class CompatContractTest {

    private val moduleDir: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "src/main/AndroidManifest.xml").exists() && File(it, "build.gradle.kts").exists() }
    private val frozen = File(moduleDir, "contract/compat-contract.txt")

    @Test
    fun contractIsUnchanged() {
        val current = CompatContract.build(moduleDir)
        if (System.getenv("AIRRELAY_FREEZE_CONTRACT") == "1") {
            File(moduleDir, "contract").mkdirs()
            frozen.writeText(current)
            fail("contract frozen to ${frozen.path}; this run proved nothing, run again without AIRRELAY_FREEZE_CONTRACT")
        }
        if (!frozen.exists()) {
            File(moduleDir, "contract").mkdirs()
            frozen.writeText(current)
            fail("contract file was missing and has been written to ${frozen.path}. This run proved nothing: " +
                "review it, commit it, run again.")
        }
        val want = frozen.readText().lines()
        val got = current.lines()
        if (want != got) {
            val removed = want.filterNot { it in got }
            val added = got.filterNot { it in want }
            fail(buildString {
                appendLine("Compatibility contract changed.")
                if (removed.isNotEmpty()) appendLine("BREAKING (no longer promised):\n  " + removed.joinToString("\n  "))
                if (added.isNotEmpty()) appendLine("NEW (not yet protected):\n  " + added.joinToString("\n  "))
                appendLine("Before refreezing, answer: what happens to devices that already run the old build?")
                appendLine("Refreeze on purpose with AIRRELAY_FREEZE_CONTRACT=1 and commit the diff.")
            })
        }
    }

    /**
     * The contract only grows: every line a released build promised (the txt files in contract/released,
     * copied at release, never edited) is still promised now.
     */
    @Test
    fun everyReleasedPromiseIsKept() {
        val released = File(moduleDir, "contract/released").listFiles { f -> f.extension == "txt" }.orEmpty()
        assertTrue("no released contract found", released.isNotEmpty())
        val now = CompatContract.build(moduleDir).lines().toSet()
        for (f in released) {
            val lost = f.readLines().filter { it.isNotBlank() && it !in now }
            assertTrue("${f.name}: no longer promised:\n  " + lost.joinToString("\n  "), lost.isEmpty())
        }
    }

    @Test
    fun detectorSeesARemovedOrRenamedPreferenceKey() {
        val lines = CompatContract.build(moduleDir).lines()
        for (key in UsagePrefs.KEYS) {
            assertTrue("contract misses stored key $key", lines.any { it.startsWith("stored-key: ${UsagePrefs.FILE} $key ") })
        }
        assertTrue("stored-file: shared_prefs/${UsagePrefs.FILE}.xml" in lines)
        val old = File(moduleDir, "contract/compat-contract.txt").readLines()
        val renamed = lines.map { it.replace(UsagePrefs.KEY_TRIAL_USED, "trial_used") }
        assertTrue(old.any { it !in renamed })
    }

    /**
     * Prüfer N4: the kind of a key comes from what the code really writes. A later build that
     * stores rating_later_day as int (same name) would crash on devices holding the long
     * (ClassCastException in getInt); the contract line changes with it.
     */
    @Test
    fun detectorSeesAKeyThatChangesItsKind() {
        val usage = CompatContract.recordUsage()
        assertEquals("every key is written", UsagePrefs.KEYS.toSet(), usage.written.keys)
        assertEquals("every key is read", UsagePrefs.KEYS.toSet(), usage.read.keys)
        val lines = CompatContract.usageLines(usage)
        assertTrue(lines.toString(), "stored-key: ${UsagePrefs.FILE} ${UsagePrefs.KEY_RATING_LATER_DAY} long" in lines)
        // re-enact it: the same writes, one of them as int
        val asInt = CompatContract.RecordingStore()
        asInt.putAll(ints = mapOf(UsagePrefs.KEY_RATING_LATER_DAY to 1))
        val changed = CompatContract.usageLines(CompatContract.Usage(usage.written + asInt.written, usage.read))
        assertNotEquals(lines, changed)
        assertTrue(changed.toString(), "stored-key: ${UsagePrefs.FILE} ${UsagePrefs.KEY_RATING_LATER_DAY} int" in changed)
    }

    /** What is written as one kind must be read as that kind, or getX throws on the device. */
    @Test
    fun everyStoredKeyIsReadAsTheKindItIsWritten() {
        val usage = CompatContract.recordUsage()
        for (key in UsagePrefs.KEYS) {
            assertEquals("$key: written ${usage.written[key]}, read ${usage.read[key]}", 1, usage.written[key]?.size)
            assertEquals("$key: written ${usage.written[key]}, read ${usage.read[key]}", usage.written[key], usage.read[key])
        }
    }

    @Test
    fun detectorSeesStoredPreferencesThatAppear() {
        // re-enact the failure this guards against: somebody adds a SharedPreferences key
        val tmp = copyModule()
        File(tmp, "src/main/java/X.kt").writeText(
            "class X { fun f(c: android.content.Context) = c.getSharedPreferences(\"settings\", 0) }")
        val changed = CompatContract.build(tmp)
        assertNotEquals(CompatContract.build(moduleDir), changed)
        assertTrue(changed, changed.contains("persistence: getSharedPreferences"))
        tmp.deleteRecursively()
    }

    @Test
    fun detectorSeesARenamedApplicationIdAndChannel() {
        val tmp = copyModule()
        val gradle = File(tmp, "build.gradle.kts")
        gradle.writeText(gradle.readText().replace("val appId = \"de.merzkevin.airrelay\"", "val appId = \"de.merzkevin.other\""))
        val svc = File(tmp, "src/main/java/de/merzkevin/airrelay/ReceiverService.kt")
        svc.writeText(svc.readText().replace("CHANNEL_ID = \"receiver\"", "CHANNEL_ID = \"receiver2\""))
        val changed = CompatContract.build(tmp)
        assertTrue(changed.contains("application-id: de.merzkevin.other"))
        assertTrue(changed.contains("notification-channel: receiver2"))
        tmp.deleteRecursively()
    }

    @Test
    fun detectorSeesARenamedStoredKeyAndARemovedStatusValue() {
        // the encoder is the source: a key renamed there is a different file on disk
        val lines = CompatContract.build(moduleDir).lines()
        for (key in listOf(EntitlementCache.KEY_SCHEMA, EntitlementCache.KEY_STATUS, EntitlementCache.KEY_CONFIRMED_AT)) {
            assertTrue("contract misses stored key $key", lines.any { it.startsWith("stored-key: entitlement.txt $key ") })
        }
        for (raw in listOf("active", "trial", "expired", "unknown")) {
            assertTrue("contract misses status value $raw", "stored-value: entitlement.txt status=$raw" in lines)
        }
        assertTrue("stored-file: filesDir/entitlement.txt" in lines)
    }

    @Test
    fun detectorSeesAMovedStoreFile() {
        // the August 2026 incident in another app: same file, other container
        val tmp = copyModule()
        val f = File(tmp, "src/main/java/de/merzkevin/airrelay/billing/Subscriptions.kt")
        f.writeText(f.readText().replace("EntitlementStore(app.filesDir)", "EntitlementStore(app.noBackupFilesDir)"))
        val changed = CompatContract.build(tmp)
        assertTrue(changed, changed.contains("stored-file: noBackupFilesDir/entitlement.txt"))
        assertTrue(!changed.contains("stored-file: filesDir/entitlement.txt"))
        tmp.deleteRecursively()
    }

    @Test
    fun harmlessCodeChangesDoNotTouchTheContract() {
        val tmp = copyModule()
        File(tmp, "src/main/java/Y.kt").writeText("class Y { val cache = HashMap<String, Int>() }")
        assertEquals(CompatContract.build(moduleDir), CompatContract.build(tmp))
        tmp.deleteRecursively()
    }

    private fun copyModule(): File {
        val tmp = kotlin.io.path.createTempDirectory("contract").toFile()
        File(moduleDir, "build.gradle.kts").copyTo(File(tmp, "build.gradle.kts"))
        File(moduleDir, "src/main").copyRecursively(File(tmp, "src/main"))
        return tmp
    }
}

/** Builds the contract text from a module directory. */
object CompatContract {
    private val PERSISTENCE_APIS = listOf(
        "getSharedPreferences", "PreferenceManager", "openFileOutput", "openFileInput", "filesDir",
        "noBackupFilesDir", "getExternalFilesDir", "cacheDir", "getDatabasePath", "SQLiteOpenHelper",
        "openOrCreateDatabase", "dataStore", "RoomDatabase", "AccountManager", "KeyStore",
    )

    fun build(moduleDir: File): String {
        val lines = ArrayList<String>()
        val gradle = File(moduleDir, "build.gradle.kts").readText()
        lines += "application-id: " + (Regex("val appId = \"([^\"]+)\"").find(gradle)?.groupValues?.get(1) ?: "MISSING")
        lines += "code-package: " + (Regex("namespace = \"([^\"]+)\"").find(gradle)?.groupValues?.get(1) ?: "MISSING")

        val manifest = File(moduleDir, "src/main/AndroidManifest.xml").readText()
        Regex("<(activity|service|receiver)\\s[^>]*?android:name=\"([^\"]+)\"[^>]*>(.*?)</\\1>|<(activity|service|receiver)\\s[^>]*?android:name=\"([^\"]+)\"[^>]*/>",
            RegexOption.DOT_MATCHES_ALL).findAll(manifest).forEach { m ->
            val kind = m.groupValues[1].ifEmpty { m.groupValues[4] }
            val name = m.groupValues[2].ifEmpty { m.groupValues[5] }
            val body = m.groupValues[3]
            val actions = Regex("android:name=\"(android\\.intent\\.(?:action|category)\\.[A-Z_]+)\"").findAll(body)
                .map { it.groupValues[1] }.sorted().joinToString(",")
            lines += "component: $kind $name [$actions]"
        }

        val sources = File(moduleDir, "src/main/java").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .sortedBy { it.path }.toList()
        val all = sources.joinToString("\n") { it.readText() }
        Regex("CHANNEL_ID = \"([^\"]+)\"").findAll(all).forEach { lines += "notification-channel: ${it.groupValues[1]}" }
        Regex("\"(_[a-z]+\\._tcp)\"").findAll(all).map { it.groupValues[1] }.toSortedSet()
            .forEach { lines += "dns-sd-type: $it" }
        Regex("DEVICE_NAME_SETTING = \"([^\"]+)\"").findAll(all).forEach { lines += "reads-setting: global/${it.groupValues[1]}" }

        val found = PERSISTENCE_APIS.filter { api -> Regex("\\b$api\\b").containsMatchIn(all) }
        if (found.isEmpty()) lines += "persistence: none"
        else found.sorted().forEach { lines += "persistence: $it" }

        // the stored subscription status: where, which keys of which kind, which raw values
        // call sites only ("EntitlementStore(app.filesDir)"), not the class declaration
        Regex("EntitlementStore\\(([\\w.]+)\\)").findAll(all).map { it.groupValues[1].substringAfterLast('.') }
            .toSortedSet()
            .forEach { lines += "stored-file: $it/${EntitlementCache.FILE_NAME}" }
        val sample = EntitlementCache.encode(CachedEntitlement(SubscriptionStatus.ACTIVE, 1_790_000_000_000L))
        for (line in sample.lines().filter { it.isNotBlank() }) {
            val key = line.substringBefore('=')
            val value = line.substringAfter('=')
            val kind = when {
                key == EntitlementCache.KEY_STATUS -> "enum"
                value.matches(Regex("-?\\d+")) -> "number"
                else -> "string"
            }
            lines += "stored-key: ${EntitlementCache.FILE_NAME} $key $kind"
        }
        EntitlementCache.STATUS_RAW.values.forEach { lines += "stored-value: ${EntitlementCache.FILE_NAME} status=$it" }

        lines += "iap-sku: parent ${Skus.PARENT}"
        lines += "iap-sku: term ${Skus.MONTHLY}"
        lines += "iap-sku: term ${Skus.YEARLY}"

        // identity: pinned samples of the real function
        for (id in listOf("3f2a9c01d4e5b6a7", "0123456789abcdef", "")) {
            lines += "device-id(\"$id\"): ${formatDeviceId(deviceIdFor(id))}"
        }
        lines += "receiver-name-fallback: $FALLBACK_RECEIVER_NAME"
        lines += "receiver-name-max-bytes: $MAX_NAME_BYTES"

        // SharedPreferences (since T-AIRRELAY-GRATISPROBE): every file name at a call site,
        // and the keys with the kind the real code writes them in. Keys are only ever added.
        Regex("getSharedPreferences\\(\\s*([\\w.]+|\"[^\"]*\")").findAll(all).map { it.groupValues[1] }
            .map { if (it == "UsagePrefs.FILE") UsagePrefs.FILE else it.trim('"') }
            .toSortedSet()
            .forEach { lines += "stored-file: shared_prefs/$it.xml" }
        lines += usageLines(recordUsage())
        return lines.joinToString("\n") + "\n"
    }

    /** Calls on a [KeyValueStore]: key to the kinds (int, long, boolean) it was used with. */
    class Usage(val written: Map<String, Set<String>>, val read: Map<String, Set<String>>)

    class RecordingStore : KeyValueStore {
        val written = LinkedHashMap<String, MutableSet<String>>()
        val read = LinkedHashMap<String, MutableSet<String>>()
        private fun r(key: String, kind: String) = read.getOrPut(key) { sortedSetOf() }.add(kind)
        private fun w(key: String, kind: String) = written.getOrPut(key) { sortedSetOf() }.add(kind)
        override fun getInt(key: String, default: Int): Int = default.also { r(key, "int") }
        override fun getLong(key: String, default: Long): Long = default.also { r(key, "long") }
        override fun getBoolean(key: String, default: Boolean): Boolean = default.also { r(key, "boolean") }
        /** Nothing stored: [commitOrUndo] reads no previous value, so the record is what the app reads. */
        override fun contains(key: String): Boolean = false
        override fun remove(keys: Set<String>): Boolean = true
        override fun putAll(ints: Map<String, Int>, longs: Map<String, Long>, booleans: Map<String, Boolean>): Boolean {
            ints.keys.forEach { w(it, "int") }
            longs.keys.forEach { w(it, "long") }
            booleans.keys.forEach { w(it, "boolean") }
            return true
        }
    }

    /** Every way the app reads and writes [UsagePrefs.FILE], on the real classes. */
    fun recordUsage(): Usage {
        val r = RecordingStore()
        val counter = TrialCounter(r)
        counter.used
        counter.countOne()
        counter.refundOne()
        val rating = RatingStore(r)
        rating.load()
        rating.save(RatingState(successDays = 1, lastSuccessDay = 2, laterCount = 1, laterDay = 3, done = true))
        return Usage(r.written, r.read)
    }

    /** One line per key, in [UsagePrefs.KEYS] order, keys nobody lists at the end; the kind is
     *  what is written ("int+long" if a key is written in two kinds, which is a bug). */
    fun usageLines(u: Usage): List<String> {
        val keys = UsagePrefs.KEYS.filter { it in u.written } + u.written.keys.filter { it !in UsagePrefs.KEYS }
        return keys.map { "stored-key: ${UsagePrefs.FILE} $it ${u.written.getValue(it).joinToString("+")}" }
    }
}
