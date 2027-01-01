package com.east.engine.lua

import com.east.engine.math.Vec3

/**
 * One sandboxed Lua 5.4 state per scripted object (native, via JNI — see cpp/lua_bridge.cpp).
 *
 * Flow per frame (driven by Runtime):
 *   setInput(...) -> update(dt, transform6) -> drain logs / tones / velocity & force adds /
 *   named moves / scene loads -> applyCollision(name) when physics reports a new contact.
 * transform6 is [pos.x,pos.y,pos.z, rot.x,rot.y,rot.z] in/out.
 */
class LuaRuntime(val objectName: String) {

    private var handle: Long = 0
    var lastError: String = ""
        private set
    var loaded: Boolean = false

    // Input snapshot copied into the VM before each Update.
    var axisH: Float = 0f
    var axisV: Float = 0f
    var grounded: Boolean = false
    var rayHit: Boolean = false
    var rayDist: Float = 100f
    var rayName: String = ""
    var keysCsv: String = ""
    var namesCsv: String = ""
    var objectsCsv: String = ""

    init {
        if (!libLoaded) { handle = 0; loaded = false }
        else { handle = nativeCreate(objectName); loaded = handle != 0L }
    }

    fun load(source: String): Boolean {
        if (!loaded) { lastError = "Lua VM failed to start"; return false }
        val ok = nativeLoad(handle, STORAGE_PREAMBLE + source)
        if (!ok) lastError = nativeGetError(handle)
        return ok
    }

    fun start(): Boolean {
        if (!loaded) return false
        val ok = nativeCallStart(handle)
        if (!ok) lastError = nativeGetError(handle)
        return ok
    }

    /** Returns transform6 mutated by Lua. */
    fun update(dt: Float, position: Vec3, rotation: Vec3): Boolean {
        if (!loaded) return false
        val tr = floatArrayOf(position.x, position.y, position.z, rotation.x, rotation.y, rotation.z)
        val ok = nativeCallUpdate(handle, dt, tr, axisH, axisV, grounded, rayHit, rayDist, rayName, keysCsv, namesCsv, objectsCsv)
        position.x = tr[0]; position.y = tr[1]; position.z = tr[2]
        rotation.x = tr[3]; rotation.y = tr[4]; rotation.z = tr[5]
        if (!ok) lastError = nativeGetError(handle)
        return ok
    }

    fun collision(otherName: String): Boolean {
        if (!loaded) return false
        val ok = nativeCallCollision(handle, otherName)
        if (!ok) lastError = nativeGetError(handle)
        return ok
    }

    fun drainLogs(): List<String> {
        if (!loaded) return emptyList()
        val s = nativeGetLogs(handle)
        return if (s.isEmpty()) emptyList() else s.split("\n").filter { it.isNotEmpty() }
    }

    fun drainTones(): List<Pair<Float, Float>> {
        if (!loaded) return emptyList()
        val a = nativeGetTones(handle)
        val out = mutableListOf<Pair<Float, Float>>()
        var i = 0
        while (i + 1 < a.size) { out.add(a[i] to a[i + 1]); i += 2 }
        return out
    }

    fun drainVelAdds(): List<Vec3> = drainTriples { nativeGetVelAdds(handle) }
    fun drainForceAdds(): List<Vec3> = drainTriples { nativeGetForceAdds(handle) }

    private fun drainTriples(src: () -> FloatArray): List<Vec3> {
        if (!loaded) return emptyList()
        val a = src()
        val out = mutableListOf<Vec3>()
        var i = 0
        while (i + 2 < a.size) { out.add(Vec3(a[i], a[i + 1], a[i + 2])); i += 3 }
        return out
    }

    /** Lines "name|dx|dy|dz" queued by Object.Translate(name,...). */
    fun drainNamedMoves(): List<Pair<String, Vec3>> {
        if (!loaded) return emptyList()
        val s = nativeGetNamedMoves(handle)
        if (s.isEmpty()) return emptyList()
        return s.split("\n").filter { it.isNotBlank() }.mapNotNull { line ->
            val p = line.split("|")
            if (p.size != 4) null else p[0] to Vec3(p[1].toFloatOrNull() ?: 0f, p[2].toFloatOrNull() ?: 0f, p[3].toFloatOrNull() ?: 0f)
        }
    }

    fun drainAnimCmds(): List<String> {
        if (!loaded) return emptyList()
        val s = nativeGetAnimCmds(handle)
        return if (s.isEmpty()) emptyList() else s.split("\n").filter { it.isNotBlank() }
    }

    fun drainSceneLoads(): List<String> {
        if (!loaded) return emptyList()
        val s = nativeGetSceneLoads(handle)
        return if (s.isEmpty()) emptyList() else s.split("\n").filter { it.isNotBlank() }
    }

    fun close() {
        if (loaded) { nativeDestroy(handle); loaded = false; handle = 0 }
    }

    private external fun nativeCreate(name: String): Long
    private external fun nativeLoad(handle: Long, source: String): Boolean
    private external fun nativeCallStart(handle: Long): Boolean
    private external fun nativeCallUpdate(
        handle: Long, dt: Float, transform6: FloatArray, axisH: Float, axisV: Float,
        grounded: Boolean, rayHit: Boolean, rayDist: Float, rayName: String, keysCsv: String, namesCsv: String, objectsCsv: String
    ): Boolean
    private external fun nativeCallCollision(handle: Long, otherName: String): Boolean
    private external fun nativeGetLogs(handle: Long): String
    private external fun nativeGetError(handle: Long): String
    private external fun nativeGetTones(handle: Long): FloatArray
    private external fun nativeGetVelAdds(handle: Long): FloatArray
    private external fun nativeGetForceAdds(handle: Long): FloatArray
    private external fun nativeGetNamedMoves(handle: Long): String
    private external fun nativeGetSceneLoads(handle: Long): String
    private external fun nativeDestroy(handle: Long)
    private external fun nativeGetAnimCmds(handle: Long): String

    companion object {
        var libLoaded: Boolean = false
        init { try { System.loadLibrary("eastlua"); libLoaded = true } catch (_: Throwable) { libLoaded = false } }

        /** Injected before every user script: the Storage table over the bridge's global map. */
        const val STORAGE_PREAMBLE = """
Storage = Storage or {}
function Storage.Set(k, v) east_storage_set(tostring(k), tostring(v)) end
function Storage.Get(k) return east_storage_get(tostring(k)) end
function Storage.GetOr(k, d) local v = east_storage_get(tostring(k)); if v == nil then return tostring(d) end return v end
function Storage.Has(k) return east_storage_get(tostring(k)) ~= nil end
function Storage.Delete(k) east_storage_set(tostring(k), nil) end
function Storage.Keys() return east_storage_keys() end
"""

        /** Global persistent storage behind the Lua Storage API (bridge-side map). */
        @JvmStatic external fun nativeStorageSet(key: String, value: String)
        /** All entries as "hexKey hexValue" lines (UTF-8 hex, safe for any content). */
        @JvmStatic external fun nativeStorageDump(): String
    }
}
