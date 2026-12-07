/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.res

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** One text resource: a string or one quantity of a plural. Key "name" or "name#quantity". */
data class TextRes(val key: String, val raw: String, val translatable: Boolean)

/** Reads the string resources of the module straight from disk (no Android needed). */
object StringRes {

    /** The locales AirRelay ships, besides the default (English). Fire OS on Fire TV, see PRUEFBERICHT. */
    val LOCALES = listOf("de", "fr", "es", "it", "pt-rBR", "pt", "ja", "hi", "nl", "pl", "sv")

    /** Source sets that carry their own texts. */
    val SOURCE_SETS = listOf("main", "play")

    val BRANDS = listOf("AirPlay", "AirRelay", "iPhone", "iPad", "Fire TV", "Amazon", "Google Play", "Apple", "GNU")

    private val PLACEHOLDER = Regex("%(\\d+\\$)?[sdf]|%%")

    val moduleDir: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "src/main/AndroidManifest.xml").exists() && File(it, "build.gradle.kts").exists() }

    fun resDir(sourceSet: String, moduleRoot: File = moduleDir) = File(moduleRoot, "src/$sourceSet/res")

    fun localeDirs(sourceSet: String, moduleRoot: File = moduleDir): List<String> =
        resDir(sourceSet, moduleRoot).listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && hasTexts(it) }
            .map { it.name.removePrefix("values-") }
            .sorted()

    private fun hasTexts(dir: File) = dir.listFiles().orEmpty().any { it.name.startsWith("strings") && it.extension == "xml" }

    /** All texts of one values folder ("" = default), merged over its strings*.xml files. */
    fun load(sourceSet: String, locale: String, moduleRoot: File = moduleDir): Map<String, TextRes> {
        val dir = File(resDir(sourceSet, moduleRoot), if (locale.isEmpty()) "values" else "values-$locale")
        val out = LinkedHashMap<String, TextRes>()
        val files = dir.listFiles().orEmpty().filter { it.name.startsWith("strings") && it.extension == "xml" }.sortedBy { it.name }
        for (f in files) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
            val nodes = doc.documentElement.childNodes
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as? Element ?: continue
                val name = e.getAttribute("name")
                val translatable = e.getAttribute("translatable") != "false"
                when (e.tagName) {
                    "string" -> out[name] = TextRes(name, e.textContent, translatable)
                    "plurals" -> {
                        val items = e.getElementsByTagName("item")
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            val key = "$name#${item.getAttribute("quantity")}"
                            out[key] = TextRes(key, item.textContent, translatable)
                        }
                    }
                }
            }
        }
        return out
    }

    fun placeholders(raw: String): List<String> = PLACEHOLDER.findAll(raw).map { it.value }.sorted().toList()

    /** The text as Android shows it: escapes resolved. */
    fun display(raw: String): String = raw.trim()
        .replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"").replace("\\@", "@").replace("\\?", "?")

    /** Raw apostrophes or quotes that aapt2 would reject or silently drop. */
    fun escapeProblems(raw: String): List<String> {
        val problems = ArrayList<String>()
        raw.forEachIndexed { i, c ->
            val escaped = i > 0 && raw[i - 1] == '\\'
            if (c == '\'' && !escaped) problems += "unescaped apostrophe at $i"
            if (c == '"' && !escaped) problems += "unescaped quote at $i"
        }
        return problems
    }

    /** Plural key without quantity ("trial_remaining#one" -> "trial_remaining"). */
    fun base(key: String) = key.substringBefore('#')
}
