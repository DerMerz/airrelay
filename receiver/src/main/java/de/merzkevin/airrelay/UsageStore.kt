/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay

import android.content.Context
import de.merzkevin.airrelay.core.KeyValueStore
import de.merzkevin.airrelay.core.UsagePrefs

/**
 * [KeyValueStore] in SharedPreferences ([UsagePrefs.FILE]); every write is a synchronous commit.
 * A failed commit stays in memory (SharedPreferencesImpl.commitToMemory runs before the disk
 * write), which is why the callers write through commitOrUndo (UsageStoreTest).
 */
class UsageStore(context: Context) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE)

    override fun getInt(key: String, default: Int): Int = orDefault(default) { prefs.getInt(key, default) }

    override fun getLong(key: String, default: Long): Long = orDefault(default) { prefs.getLong(key, default) }

    override fun getBoolean(key: String, default: Boolean): Boolean = orDefault(default) { prefs.getBoolean(key, default) }

    /** A value of another type under the key (damaged file) reads as missing. */
    private inline fun <T> orDefault(default: T, read: () -> T): T = try {
        read()
    } catch (e: ClassCastException) {
        default
    }

    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun putAll(ints: Map<String, Int>, longs: Map<String, Long>, booleans: Map<String, Boolean>): Boolean {
        val e = prefs.edit()
        ints.forEach { (k, v) -> e.putInt(k, v) }
        longs.forEach { (k, v) -> e.putLong(k, v) }
        booleans.forEach { (k, v) -> e.putBoolean(k, v) }
        return e.commit()
    }

    override fun remove(keys: Set<String>): Boolean {
        val e = prefs.edit()
        keys.forEach { e.remove(it) }
        return e.commit()
    }
}
