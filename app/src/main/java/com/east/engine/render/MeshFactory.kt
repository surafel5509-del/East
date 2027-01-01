package com.east.engine.render

import com.east.engine.math.Vec3
import com.east.engine.model.Json
import com.east.engine.model.asMap
import com.east.engine.model.asString
import com.east.engine.model.asList
import com.east.engine.model.asInt
import java.util.Base64
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Interleaved-ready geometry: parallel arrays + index list (null index = triangle strip of 3s). */
class MeshData(
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val indices: IntArray?
) {
    val vertexCount: Int get() = positions.size / 3
    fun boundsRadius(): Float {
        var r = 0f
        var i = 0
        while (i < positions.size) {
            val d = positions[i] * positions[i] + positions[i + 1] * positions[i + 1] + positions[i + 2] * positions[i + 2]
            if (d > r) r = d
            i += 3
        }
        return sqrt(r)
    }
}

object MeshFactory {

    fun box(): MeshData {
        val faces = listOf(
            // normal, 4 corners (ccw viewed from outside)
            Quad(Vec3(0f, 0f, 1f), Vec3(-.5f, -.5f, .5f), Vec3(.5f, -.5f, .5f), Vec3(.5f, .5f, .5f), Vec3(-.5f, .5f, .5f)),
            Quad(Vec3(0f, 0f, -1f), Vec3(.5f, -.5f, -.5f), Vec3(-.5f, -.5f, -.5f), Vec3(-.5f, .5f, -.5f), Vec3(.5f, .5f, -.5f)),
            Quad(Vec3(1f, 0f, 0f), Vec3(.5f, -.5f, .5f), Vec3(.5f, -.5f, -.5f), Vec3(.5f, .5f, -.5f), Vec3(.5f, .5f, .5f)),
            Quad(Vec3(-1f, 0f, 0f), Vec3(-.5f, -.5f, -.5f), Vec3(-.5f, -.5f, .5f), Vec3(-.5f, .5f, .5f), Vec3(-.5f, .5f, -.5f)),
            Quad(Vec3(0f, 1f, 0f), Vec3(-.5f, .5f, .5f), Vec3(.5f, .5f, .5f), Vec3(.5f, .5f, -.5f), Vec3(-.5f, .5f, -.5f)),
            Quad(Vec3(0f, -1f, 0f), Vec3(-.5f, -.5f, -.5f), Vec3(.5f, -.5f, -.5f), Vec3(.5f, -.5f, .5f), Vec3(-.5f, -.5f, .5f))
        )
        val pos = mutableListOf<Float>(); val nor = mutableListOf<Float>(); val uv = mutableListOf<Float>(); val idx = mutableListOf<Int>()
        var base = 0
        for (f in faces) {
            for (v in listOf(f.a, f.b, f.c, f.d)) { pos.addAll(listOf(v.x, v.y, v.z)); nor.addAll(listOf(f.n.x, f.n.y, f.n.z)) }
            uv.addAll(listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f))
            idx.addAll(listOf(base, base + 1, base + 2, base, base + 2, base + 3))
            base += 4
        }
        return MeshData(pos.toFloatArray(), nor.toFloatArray(), uv.toFloatArray(), idx.toIntArray())
    }
    private data class Quad(val n: Vec3, val a: Vec3, val b: Vec3, val c: Vec3, val d: Vec3)

    fun planeXZ(): MeshData {
        // 2x2 grid in XZ facing +Y, size 1x1 (scaled by transform).
        val pos = listOf(-.5f, 0f, .5f, .5f, 0f, .5f, .5f, 0f, -.5f, -.5f, 0f, -.5f)
        val nor = List(4) { listOf(0f, 1f, 0f) }.flatten()
        val uv = listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        return MeshData(pos.toFloatArray(), nor.toFloatArray(), uv.toFloatArray(), intArrayOf(0, 2, 1, 0, 3, 2))
    }

    fun sphere(segments: Int = 24, rings: Int = 16): MeshData {
        val pos = mutableListOf<Float>(); val nor = mutableListOf<Float>(); val uv = mutableListOf<Float>(); val idx = mutableListOf<Int>()
        for (r in 0..rings) {
            val phi = PI * r / rings // 0..PI top..bottom
            for (s in 0..segments) {
                val theta = 2 * PI * s / segments
                val x = (0.5f * sin(phi) * cos(theta)).toFloat()
                val y = (0.5f * cos(phi)).toFloat()
                val z = (0.5f * sin(phi) * sin(theta)).toFloat()
                pos.addAll(listOf(x, y, z)); nor.addAll(listOf(x * 2f, y * 2f, z * 2f))
                uv.addAll(listOf((s.toFloat() / segments), 1f - r.toFloat() / rings))
            }
        }
        val stride = segments + 1
        for (r in 0 until rings) for (s in 0 until segments) {
            val a = r * stride + s; val b = a + 1; val c = a + stride; val d = c + 1
            idx.addAll(listOf(a, c, b, b, c, d))
        }
        fun normAt(i: Int) { val l = sqrt(nor[i * 3] * nor[i * 3] + nor[i * 3 + 1] * nor[i * 3 + 1] + nor[i * 3 + 2] * nor[i * 3 + 2]); if (l > 0f) { nor[i * 3] /= l; nor[i * 3 + 1] /= l; nor[i * 3 + 2] /= l } }
        for (i in 0 until pos.size / 3) normAt(i)
        return MeshData(pos.toFloatArray(), nor.toFloatArray(), uv.toFloatArray(), idx.toIntArray())
    }

    /** Lathe profile (radius,y) around Y. Capsule/cylinder/cone share this. */
    private fun lathe(profile: List<Pair<Float, Float>>, segments: Int = 24): MeshData {
        val pos = mutableListOf<Float>(); val nor = mutableListOf<Float>(); val uv = mutableListOf<Float>(); val idx = mutableListOf<Int>()
        for ((pi, p) in profile.withIndex()) {
            val (radius, y) = p
            // approximate normal from profile slope
            val prev = profile.getOrElse(pi - 1) { p }; val next = profile.getOrElse(pi + 1) { p }
            var nr = (next.second - prev.second); var ny = -(next.first - prev.first)
            val nl = sqrt(nr * nr + ny * ny); if (nl > 1e-6f) { nr /= nl; ny /= nl } else { nr = 1f; ny = 0f }
            for (s in 0..segments) {
                val th = 2 * PI * s / segments
                val cx = cos(th).toFloat(); val sz = sin(th).toFloat()
                pos.addAll(listOf(radius * cx, y, radius * sz))
                nor.addAll(listOf(nr * cx, ny, nr * sz))
                uv.addAll(listOf(s.toFloat() / segments, pi.toFloat() / profile.size))
            }
        }
        val stride = segments + 1
        for (r in 0 until profile.size - 1) for (s in 0 until segments) {
            val a = r * stride + s; val b = a + 1; val c = a + stride; val d = c + 1
            idx.addAll(listOf(a, c, b, b, c, d))
        }
        return MeshData(pos.toFloatArray(), nor.toFloatArray(), uv.toFloatArray(), idx.toIntArray())
    }

    fun cylinder(): MeshData = lathe(listOf(
        0f to -0.5f, 0.5f to -0.5f, 0.5f to 0.5f, 0f to 0.5f
    ))

    fun cone(): MeshData = lathe(listOf(
        0f to -0.5f, 0.5f to -0.5f, 0f to 0.5f
    ))

    fun capsule(): MeshData {
        // radius 0.25, straight section y in [-0.25, 0.25], hemispheric caps.
        val profile = mutableListOf<Pair<Float, Float>>()
        val cap = 8
        for (i in 0..cap) { // bottom cap: angle -90..0
            val a = (-PI / 2 + (PI / 2) * i / cap)
            profile.add((0.25f * cos(a)).toFloat() to (-0.25f + (0.25f * sin(a)).toFloat()))
        }
        profile.add(0.25f to 0.25f)
        for (i in 1..cap) { // top cap: 0..90
            val a = (PI / 2) * i / cap
            profile.add((0.25f * cos(a)).toFloat() to (0.25f + (0.25f * sin(a)).toFloat()))
        }
        // Fix profile ends to axis points for closure.
        profile[0] = 0f to -0.5f
        profile[profile.size - 1] = 0f to 0.5f
        return lathe(profile)
    }

    /* ---------------- OBJ import ---------------- */
    fun parseObj(text: String): MeshData {
        val positions = mutableListOf<Float>(); val normals = mutableListOf<Float>(); val uvs = mutableListOf<Float>()
        val rawPos = mutableListOf<Triple<Float, Float, Float>>()
        val rawNor = mutableListOf<Triple<Float, Float, Float>>()
        val rawUv = mutableListOf<Pair<Float, Float>>()
        fun faceVertex(token: String): IntArray { // [v, vt, vn] 0-based, -1 missing
            val parts = token.split("/")
            fun idx(s: String?, count: Int): Int { if (s.isNullOrEmpty()) return -1; var i = s.toInt(); if (i < 0) i += count + 1; return i - 1 }
            return intArrayOf(idx(parts.getOrNull(0), rawPos.size), if (parts.size > 1) idx(parts.getOrNull(1), rawUv.size) else -1, if (parts.size > 2) idx(parts.getOrNull(2), rawNor.size) else -1)
        }
        val vertexMap = HashMap<Long, Int>()
        fun emit(fv: IntArray) {
            val key = (fv[0].toLong() shl 32) or ((fv[1] + 1).toLong() shl 16) or (fv[2] + 1).toLong()
            if (vertexMap.containsKey(key)) return
            val p = rawPos.getOrElse(fv[0]) { Triple(0f, 0f, 0f) }
            positions.addAll(listOf(p.first, p.second, p.third))
            val n = if (fv[2] >= 0) rawNor.getOrElse(fv[2]) { Triple(0f, 1f, 0f) } else Triple(0f, 1f, 0f)
            normals.addAll(listOf(n.first, n.second, n.third))
            val t = if (fv[1] >= 0) rawUv.getOrElse(fv[1]) { 0f to 0f } else 0f to 0f
            uvs.addAll(listOf(t.first, t.second))
            vertexMap[key] = positions.size / 3 - 1
        }
        val indicesTmp = mutableListOf<Int>()
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            when {
                line.startsWith("v ") -> { val p = line.split(Regex("\\s+")); if (p.size >= 4) rawPos.add(Triple(p[1].toFloat(), p[2].toFloat(), p[3].toFloat())) }
                line.startsWith("vn ") -> { val p = line.split(Regex("\\s+")); if (p.size >= 4) rawNor.add(Triple(p[1].toFloat(), p[2].toFloat(), p[3].toFloat())) }
                line.startsWith("vt ") -> { val p = line.split(Regex("\\s+")); if (p.size >= 3) rawUv.add(p[1].toFloat() to p[2].toFloat()) }
                line.startsWith("f ") -> {
                    val toks = line.substring(2).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    if (toks.size < 3) continue
                    val face = toks.map { faceVertex(it) }
                    face.forEach(::emit)
                    // triangle fan
                    fun outIdx(fv: IntArray): Int {
                        val key = (fv[0].toLong() shl 32) or ((fv[1] + 1).toLong() shl 16) or (fv[2] + 1).toLong()
                        return vertexMap.getValue(key)
                    }
                    for (i in 1 until face.size - 1) { indicesTmp.add(outIdx(face[0])); indicesTmp.add(outIdx(face[i])); indicesTmp.add(outIdx(face[i + 1])) }
                }
            }
        }
        if (rawPos.isEmpty()) throw IllegalArgumentException("OBJ: no vertices found")
        // If any normals were missing, recompute flat-ish smooth normals from triangles.
        var anyZeroNormal = false
        var ni = 0
        while (ni < normals.size) { if (normals[ni] == 0f && normals[ni + 1] == 1f && normals[ni + 2] == 0f) { /* could be legit */ }; ni += 3 }
        if (rawNor.isEmpty()) {
            for (v in normals.indices) normals[v] = 0f
            var t = 0
            while (t + 2 < indicesTmp.size) {
                val ia = indicesTmp[t] * 3; val ib = indicesTmp[t + 1] * 3; val ic = indicesTmp[t + 2] * 3
                val a = Vec3(positions[ia], positions[ia + 1], positions[ia + 2])
                val b = Vec3(positions[ib], positions[ib + 1], positions[ib + 2])
                val c = Vec3(positions[ic], positions[ic + 1], positions[ic + 2])
                val n = (b - a).cross(c - a)
                for (base in listOf(ia, ib, ic)) { normals[base] += n.x; normals[base + 1] += n.y; normals[base + 2] += n.z }
                t += 3
            }
            var v = 0
            while (v < normals.size) {
                val l = sqrt(normals[v] * normals[v] + normals[v + 1] * normals[v + 1] + normals[v + 2] * normals[v + 2])
                if (l > 1e-9f) { normals[v] /= l; normals[v + 1] /= l; normals[v + 2] /= l }
                v += 3
            }
            anyZeroNormal = true
        }
        return MeshData(positions.toFloatArray(), normals.toFloatArray(), uvs.toFloatArray(), indicesTmp.toIntArray())
    }

    /* ---------------- glTF (JSON, embedded buffers) import ---------------- */
    fun parseGltf(text: String): MeshData {
        val root = Json.parse(text).asMap()
        val buffers = root["buffers"].asList()
        if (buffers.isEmpty()) throw IllegalArgumentException("glTF: no buffers (external .bin not supported in this build)")
        fun bufferBytes(i: Int): ByteArray {
            val uri = buffers[i].asMap()["uri"].asString()
            if (!uri.startsWith("data:")) throw IllegalArgumentException("glTF: external buffer '$uri' not supported — export with embedded buffers")
            val comma = uri.indexOf(',')
            val b64 = uri.substring(comma + 1)
            return Base64.getDecoder().decode(b64)
        }
        val bufferViews = root["bufferViews"].asList()
        val accessors = root["accessors"].asList()
        fun accessorFloats(idx: Int): FloatArray {
            val acc = accessors[idx].asMap()
            val bv = bufferViews[acc["bufferView"].asInt()].asMap()
            val bytes = bufferBytes(bv["buffer"].asInt())
            val offset = (bv["byteOffset"].asInt(0) + acc["byteOffset"].asInt(0))
            val count = acc["count"].asInt()
            val type = acc["type"].asString()
            val comp = acc["componentType"].asInt()
            val comps = when (type) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; else -> 3 }
            val stride = bv["byteStride"].asInt(comps * 4)
            val out = FloatArray(count * comps)
            val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) for (c in 0 until comps) {
                val at = offset + i * stride + c * (if (comp == 5126) 4 else 2)
                out[i * comps + c] = when (comp) {
                    5126 -> view.getFloat(at)
                    5123 -> ((view.getShort(at).toInt() and 0xFFFF).toFloat() / 65535f)
                    5121 -> ((view.get(at).toInt() and 0xFF).toFloat() / 255f)
                    else -> view.getFloat(at)
                }
            }
            return out
        }
        fun accessorInts(idx: Int): IntArray {
            val acc = accessors[idx].asMap()
            val bv = bufferViews[acc["bufferView"].asInt()].asMap()
            val bytes = bufferBytes(bv["buffer"].asInt())
            val offset = (bv["byteOffset"].asInt(0) + acc["byteOffset"].asInt(0))
            val count = acc["count"].asInt()
            val comp = acc["componentType"].asInt()
            val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            return IntArray(count) { i ->
                when (comp) {
                    5125 -> view.getInt(offset + i * 4)
                    5123 -> view.getShort(offset + i * 2).toInt() and 0xFFFF
                    5121 -> view.get(offset + i).toInt() and 0xFF
                    else -> i
                }
            }
        }
        val meshes = root["meshes"].asList()
        if (meshes.isEmpty()) throw IllegalArgumentException("glTF: no meshes")
        val prim = meshes[0].asMap()["primitives"].asList().firstOrNull()?.asMap()
            ?: throw IllegalArgumentException("glTF: first mesh has no primitives")
        val attrs = prim["attributes"].asMap()
        val posIdx = attrs["POSITION"].asInt(-1)
        if (posIdx < 0) throw IllegalArgumentException("glTF: no POSITION attribute")
        val positions = accessorFloats(posIdx)
        val normals = if (attrs.containsKey("NORMAL")) accessorFloats(attrs["NORMAL"].asInt()) else FloatArray(positions.size) { 0f }
        val uvs = if (attrs.containsKey("TEXCOORD_0")) accessorFloats(attrs["TEXCOORD_0"].asInt()) else FloatArray(positions.size / 3 * 2)
        val indices = prim["indices"]?.let { accessorInts(it.asInt()) }
        return MeshData(positions, normals, uvs, indices)
    }
}
