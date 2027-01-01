package com.east.engine.lua

import com.east.engine.model.Json
import com.east.engine.model.asMap
import com.east.engine.model.asString
import java.io.File

/**
 * Persistent key/value store behind the Lua `Storage` API
 * (Storage.Set/Get/GetOr/Has/Delete/Keys). The live values sit in the Lua
 * bridge's global map; this class owns the on-disk JSON file
 * (app-private storage) that the bridge map is loaded from at Play start
 * and saved back to at Play stop.
 */
class StorageStore {
    val map = LinkedHashMap<String, String>()

    fun serialize(): String = Json.write(map)

    fun deserialize(text: String): Boolean {
        return try {
            val m = Json.parse(text).asMap()
            map.clear()
            for ((k, v) in m) map[k] = v.asString()
            true
        } catch (e: Exception) { false }
    }

    fun loadFromFile(file: File?) {
        if (file == null) return
        try {
            if (file.exists()) {
                val text = file.readText()
                if (text.isNotBlank()) deserialize(text)
            }
        } catch (e: Exception) { /* corrupt file: start empty, next save overwrites */ }
    }

    fun saveToFile(file: File?) {
        if (file == null) return
        try { file.writeText(serialize()) } catch (e: Exception) { /* read-only fs: keep in-memory only */ }
    }
}

private fun hexEncode(s: String): String {
    val bytes = s.toByteArray(Charsets.UTF_8)
    val sb = StringBuilder(bytes.size * 2)
    for (b in bytes) sb.append("%02x".format(b.toInt() and 0xFF))
    return sb.toString()
}

private fun hexDecode(s: String): String {
    val out = ByteArray(s.length / 2)
    var i = 0
    while (i < out.size) {
        val hi = Character.digit(s[i * 2], 16); val lo = Character.digit(s[i * 2 + 1], 16)
        out[i] = ((hi shl 4) or lo).toByte()
        i++
    }
    return String(out, Charsets.UTF_8)
}

/** Load [file] into the native bridge storage map (no-op without the native lib). */
fun eastLoadStorage(file: File?): StorageStore {
    val store = StorageStore()
    store.loadFromFile(file)
    if (LuaRuntime.libLoaded) {
        for ((k, v) in store.map) LuaRuntime.nativeStorageSet(k, v)
    }
    return store
}

/** Pull the native bridge storage map back into [store] and write it to [file]. */
fun eastSaveStorage(file: File?, store: StorageStore) {
    if (LuaRuntime.libLoaded) {
        try {
            val dump = LuaRuntime.nativeStorageDump()
            store.map.clear()
            for (line in dump.split("\n")) {
                if (line.isBlank()) continue
                val sp = line.indexOf(' ')
                if (sp <= 0) continue
                store.map[hexDecode(line.substring(0, sp))] = hexDecode(line.substring(sp + 1))
            }
        } catch (e: Exception) { /* keep previous in-memory values */ }
    }
    store.saveToFile(file)
}
