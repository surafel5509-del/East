package com.east.engine.render

import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.quatAxisAngle
import com.east.engine.math.quatMul
import com.east.engine.model.AssetDef
import com.east.engine.model.GameObject
import com.east.engine.model.Project
import com.east.engine.model.Json
import com.east.engine.model.asMap
import com.east.engine.model.asString
import com.east.engine.model.asList
import com.east.engine.model.asBool
import com.east.engine.model.asFloat
import com.east.engine.model.asInt
import java.util.Base64
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One animation channel: a joint's translation/rotation/scale keyframes. */
class AnimChannelData(val joint: Int, val path: String, val times: FloatArray, val values: FloatArray, val step: Boolean, val cubic: Boolean = false)

/** A named glTF animation clip (or a procedurally generated one). */
class AnimationClipData(val name: String, val duration: Float, val channels: List<AnimChannelData>)

/** Skinned mesh + skeleton: rest pose per joint, hierarchy, and inverse bind matrices. */
class SkeletalData(
    val mesh: MeshData,
    val jointNames: List<String>,
    val inverseBind: List<FloatArray>,
    val parents: List<Int>,          // parent joint index in skin order, -1 for roots
    val restPos: List<Vec3>,
    val restRot: List<FloatArray>,   // quaternions xyzw
    val restScale: List<Vec3>
) {
    val jointCount: Int get() = jointNames.size
}

/** Interleaved-ready geometry: parallel arrays + index list (null index = triangle strip of 3s). */
class MeshData(
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val indices: IntArray?,
    /** Per-vertex skinning (4 influences/vertex) — non-null only for skinned meshes. */
    val jointIndices: IntArray? = null,
    val jointWeights: FloatArray? = null
) {
    val isSkinned: Boolean get() = jointIndices != null && jointWeights != null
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

    fun cylinder(segments: Int = 24): MeshData = lathe(listOf(
        0f to -0.5f, 0.5f to -0.5f, 0.5f to 0.5f, 0f to 0.5f
    ), segments)

    fun cone(segments: Int = 24): MeshData = lathe(listOf(
        0f to -0.5f, 0.5f to -0.5f, 0f to 0.5f
    ), segments)

    /** Heightfield terrain grid (centred), smooth normals from finite differences. */
    fun terrainMesh(width: Int, height: Int, cellSize: Float, heights: List<Float>): MeshData {
        fun h(ix: Int, iz: Int): Float {
            val x = ix.coerceIn(0, width - 1); val z = iz.coerceIn(0, height - 1)
            return heights.getOrElse(z * width + x) { 0f }
        }
        val pos = ArrayList<Float>(); val nor = ArrayList<Float>(); val uvA = ArrayList<Float>()
        for (iz in 0 until height) for (ix in 0 until width) {
            val x = (ix - width / 2f) * cellSize; val z = (iz - height / 2f) * cellSize
            val y = h(ix, iz)
            pos.addAll(listOf(x, y, z))
            val dx = (h(ix + 1, iz) - h(ix - 1, iz)) / (2f * cellSize)
            val dz = (h(ix, iz + 1) - h(ix, iz - 1)) / (2f * cellSize)
            val n = Vec3(-dx, 1f, -dz).normalized()
            nor.addAll(listOf(n.x, n.y, n.z))
            uvA.addAll(listOf(ix / 4f, iz / 4f))
        }
        val idx = ArrayList<Int>()
        for (iz in 0 until height - 1) for (ix in 0 until width - 1) {
            val a = iz * width + ix; val b = a + 1; val c = a + width; val d = c + 1
            idx.addAll(listOf(a, c, b, b, c, d))
        }
        return MeshData(pos.toFloatArray(), nor.toFloatArray(), uvA.toFloatArray(), idx.toIntArray())
    }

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
    @Volatile var glbBinary: ByteArray? = null
    @Volatile var resolveExternalBuffer: ((String) -> ByteArray?)? = null

    fun parseGltf(text: String, resolveExternal: ((String) -> ByteArray?)? = null): MeshData {
        val prevResolver = resolveExternalBuffer
        resolveExternalBuffer = resolveExternal
        try { return parseGltfRoot(text) } finally { resolveExternalBuffer = prevResolver }
    }

    /** Binary glTF (.glb): 12-byte header + JSON chunk + BIN chunk. */
    fun parseGlb(bytes: ByteArray, resolveExternal: ((String) -> ByteArray?)? = null): MeshData {
        if (bytes.size < 20) throw IllegalArgumentException("GLB: file too small")
        val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val magic = view.getInt(0)
        if (magic != 0x46546C67) throw IllegalArgumentException("GLB: bad magic (expected 'glTF')")
        var off = 12
        var jsonText: String? = null
        var bin: ByteArray? = null
        while (off + 8 <= bytes.size) {
            val len = view.getInt(off); val type = view.getInt(off + 4)
            if (len < 0 || off + 8 + len > bytes.size) break
            val chunk = bytes.copyOfRange(off + 8, off + 8 + len)
            when (type) {
                0x4E4F534A -> jsonText = String(chunk, Charsets.UTF_8) // JSON
                0x004E4942 -> bin = chunk // BIN 
            }
            off += 8 + len
        }
        val json = jsonText ?: throw IllegalArgumentException("GLB: no JSON chunk")
        val prevBin = glbBinary; val prevResolver = resolveExternalBuffer
        glbBinary = bin; resolveExternalBuffer = resolveExternal
        try { return parseGltfRoot(json) } finally { glbBinary = prevBin; resolveExternalBuffer = prevResolver }
    }

    private fun parseGltfRoot(text: String): MeshData {
        val root = Json.parse(text).asMap()
        val buffers = root["buffers"].asList()
        if (buffers.isEmpty()) throw IllegalArgumentException("glTF: no buffers (external .bin not supported in this build)")
        fun bufferBytes(i: Int): ByteArray {
            val uri = buffers[i].asMap()["uri"].asString()
            if (uri.startsWith("data:")) {
                val comma = uri.indexOf(',')
                return Base64.getDecoder().decode(uri.substring(comma + 1))
            }
            // GLB binary chunk (buffer index 0 supplied by parseGlb) or external .bin asset.
            glbBinary?.let { return it }
            val name = uri.substringAfterLast('/')
            val external = resolveExternalBuffer?.invoke(name) ?: throw IllegalArgumentException("glTF: external buffer '$uri' not imported — import the .bin file as an asset first")
            return external
        }
        val bufferViews = root["bufferViews"].asList()
        val accessors = root["accessors"].asList()
        fun compSize(comp: Int) = when (comp) { 5126 -> 4; 5125 -> 4; 5123 -> 2; 5122 -> 2; 5121 -> 1; 5120 -> 1; else -> 4 }
        fun compCount(type: String) = when (type) {
            "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4
            "MAT2" -> 4; "MAT3" -> 9; "MAT4" -> 16; else -> 3
        }
        fun readRaw(idx: Int, normalize: Boolean): FloatArray {
            val acc = accessors[idx].asMap()
            val bvIdx = acc["bufferView"].asInt(-1)
            if (bvIdx < 0) throw IllegalArgumentException("glTF: sparse accessors unsupported")
            val bv = bufferViews[bvIdx].asMap()
            val bytes = bufferBytes(bv["buffer"].asInt())
            val comp = acc["componentType"].asInt(5126)
            val comps = compCount(acc["type"].asString())
            val count = acc["count"].asInt()
            val base = bv["byteOffset"].asInt(0) + acc["byteOffset"].asInt(0)
            val stride = bv["byteStride"].asInt(comps * compSize(comp))
            val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(count * comps)
            for (i in 0 until count) for (c in 0 until comps) {
                val at = base + i * stride + c * compSize(comp)
                var v = when (comp) {
                    5126 -> view.getFloat(at)
                    5125 -> view.getInt(at).toLong().and(0xFFFFFFFFL).toFloat()
                    5123 -> (view.getShort(at).toInt() and 0xFFFF).toFloat()
                    5122 -> view.getShort(at).toInt().toFloat()
                    5121 -> (view.get(at).toInt() and 0xFF).toFloat()
                    5120 -> view.get(at).toInt().toFloat()
                    else -> view.getFloat(at)
                }
                if (normalize) {
                    v = when (comp) {
                        5121 -> v / 255f
                        5123 -> v / 65535f
                        5120 -> (v / 127f).coerceIn(-1f, 1f)
                        5122 -> (v / 32767f).coerceIn(-1f, 1f)
                        else -> v
                    }
                }
                out[i * comps + c] = v
            }
            return out
        }
        fun accessorFloats(idx: Int): FloatArray = readRaw(idx, accessors[idx].asMap()["normalized"].asBool(false))
        fun accessorInts(idx: Int): IntArray {
            val raw = readRaw(idx, false)
            return IntArray(raw.size) { raw[it].toInt() }
        }

        // ---- Scene walk: accumulate node transforms, collect (mesh, matrix). ----
        val nodes = root["nodes"].asList()
        val meshes = root["meshes"].asList()
        if (meshes.isEmpty()) throw IllegalArgumentException("glTF: no meshes")
        fun nodeMatrix(nIdx: Int): FloatArray {
            val n = nodes.getOrNull(nIdx)?.asMap() ?: return Mat4.identity()
            n["matrix"]?.let { mAny ->
                val m = mAny.asList().map { it.asFloat() }
                if (m.size == 16) return m.toFloatArray()
            }
            val t = n["translation"].asList().map { it.asFloat() }
            val pos = if (t.size >= 3) Vec3(t[0], t[1], t[2]) else Vec3(0f, 0f, 0f)
            val r = n["rotation"].asList().map { it.asFloat() }
            val quat = if (r.size >= 4) floatArrayOf(r[0], r[1], r[2], r[3]) else floatArrayOf(0f, 0f, 0f, 1f)
            val sc = n["scale"].asList().map { it.asFloat() }
            val scl = if (sc.size >= 3) Vec3(sc[0], sc[1], sc[2]) else Vec3(1f, 1f, 1f)
            return Mat4.fromQuatTRS(pos, quat, scl)
        }
        val placements = mutableListOf<Pair<Int, FloatArray>>()
        fun walk(nIdx: Int, parent: FloatArray, depth: Int) {
            if (depth > 64) return
            val n = nodes.getOrNull(nIdx)?.asMap() ?: return
            val world = Mat4.multiply(parent, nodeMatrix(nIdx))
            if (n.containsKey("mesh")) placements.add(n["mesh"].asInt(0) to world)
            for (cAny in n["children"].asList()) walk(cAny.asInt(), world, depth + 1)
        }
        val scenes = root["scenes"].asList()
        val sceneIdx = root["scene"].asInt(0)
        val roots = scenes.getOrNull(sceneIdx)?.asMap()?.get("nodes").asList()
        if (roots.isNotEmpty() && nodes.isNotEmpty()) {
            for (r in roots) walk(r.asInt(), Mat4.identity(), 0)
        }
        if (placements.isEmpty()) {
            // No usable scene graph: place every mesh at the origin.
            for (i in meshes.indices) placements.add(i to Mat4.identity())
        }

        // ---- Merge all triangle primitives with their world transforms. ----
        val posOut = mutableListOf<Float>()
        val norOut = mutableListOf<Float>()
        val uvOut = mutableListOf<Float>()
        val idxOut = mutableListOf<Int>()
        var anyNormalMissing = false
        for ((meshIdx, mat) in placements) {
            val prims = meshes.getOrNull(meshIdx)?.asMap()?.get("primitives").asList() ?: continue
            for (primAny in prims) {
                val prim = primAny.asMap()
                if (prim["mode"].asInt(4) != 4) continue // triangles only
                val attrs = prim["attributes"].asMap()
                val posIdx = attrs["POSITION"].asInt(-1)
                if (posIdx < 0) continue
                val positions = accessorFloats(posIdx)
                val vCount = positions.size / 3
                val normals = if (attrs.containsKey("NORMAL")) accessorFloats(attrs["NORMAL"].asInt()) else null
                if (normals == null) anyNormalMissing = true
                val uvs = if (attrs.containsKey("TEXCOORD_0")) accessorFloats(attrs["TEXCOORD_0"].asInt()) else FloatArray(vCount * 2)
                val indices = prim["indices"]?.let { accessorInts(it.asInt()) } ?: IntArray(vCount) { it }
                val base = posOut.size / 3
                val m = mat
                for (v in 0 until vCount) {
                    val tp = Mat4.transformPoint(m, Vec3(positions[v * 3], positions[v * 3 + 1], positions[v * 3 + 2]))
                    posOut.addAll(listOf(tp.x, tp.y, tp.z))
                    if (normals != null) {
                        val nx = normals[v * 3]; val ny = normals[v * 3 + 1]; val nz = normals[v * 3 + 2]
                        var tx = m[0] * nx + m[4] * ny + m[8] * nz
                        var ty = m[1] * nx + m[5] * ny + m[9] * nz
                        var tz = m[2] * nx + m[6] * ny + m[10] * nz
                        val l = sqrt(tx * tx + ty * ty + tz * tz)
                        if (l > 1e-9f) { tx /= l; ty /= l; tz /= l }
                        norOut.addAll(listOf(tx, ty, tz))
                    } else norOut.addAll(listOf(0f, 1f, 0f))
                    uvOut.addAll(listOf(uvs.getOrElse(v * 2) { 0f }, uvs.getOrElse(v * 2 + 1) { 0f }))
                }
                for (ix in indices) idxOut.add(base + ix)
            }
        }
        if (posOut.isEmpty()) throw IllegalArgumentException("glTF: no triangle primitives with POSITION found")
        val posArr = posOut.toFloatArray()
        val idxArr = idxOut.toIntArray()
        val norArr = if (anyNormalMissing) computeNormals(posArr, idxArr) else norOut.toFloatArray()
        return MeshData(posArr, norArr, uvOut.toFloatArray(), idxArr)
    }

    /* ---------------- Skeletal import (glTF skins + animations) ---------------- */

    private fun assetBytes(a: AssetDef): ByteArray? {
        a.dataUrl?.let { url ->
            return try { Base64.getDecoder().decode(url.substringAfter(",")) } catch (e: Exception) { null }
        }
        return a.text?.toByteArray(Charsets.UTF_8)
    }

    fun parseSkeletal(text: String, resolveExternal: ((String) -> ByteArray?)? = null): Pair<SkeletalData, List<AnimationClipData>> =
        parseSkeletalRoot(text, null, resolveExternal)

    fun parseSkeletalGlb(bytes: ByteArray, resolveExternal: ((String) -> ByteArray?)? = null): Pair<SkeletalData, List<AnimationClipData>> {
        if (bytes.size < 20) throw IllegalArgumentException("GLB: file too small")
        val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (view.getInt(0) != 0x46546C67) throw IllegalArgumentException("GLB: bad magic (expected 'glTF')")
        var off = 12; var jsonText: String? = null; var bin: ByteArray? = null
        while (off + 8 <= bytes.size) {
            val len = view.getInt(off); val type = view.getInt(off + 4)
            if (len < 0 || off + 8 + len > bytes.size) break
            val chunk = bytes.copyOfRange(off + 8, off + 8 + len)
            when (type) { 0x4E4F534A -> jsonText = String(chunk, Charsets.UTF_8); 0x004E4942 -> bin = chunk }
            off += 8 + len
        }
        return parseSkeletalRoot(jsonText ?: throw IllegalArgumentException("GLB: no JSON chunk"), bin, resolveExternal)
    }

    private fun parseSkeletalRoot(text: String, glbBin: ByteArray?, resolveExternal: ((String) -> ByteArray?)?): Pair<SkeletalData, List<AnimationClipData>> {
        val root = Json.parse(text).asMap()
        val buffers = root["buffers"].asList()
        fun bufferBytes(i: Int): ByteArray {
            val uri = buffers[i].asMap()["uri"].asString()
            if (uri.startsWith("data:")) return Base64.getDecoder().decode(uri.substring(uri.indexOf(',') + 1))
            glbBin?.let { return it }
            val name = uri.substringAfterLast('/')
            return resolveExternal?.invoke(name) ?: throw IllegalArgumentException("glTF: external buffer '$uri' not imported — import the .bin file as an asset first")
        }
        val bufferViews = root["bufferViews"].asList()
        val accessors = root["accessors"].asList()
        fun compSize(comp: Int) = when (comp) { 5126 -> 4; 5125 -> 4; 5123 -> 2; 5122 -> 2; 5121 -> 1; 5120 -> 1; else -> 4 }
        fun compCount(type: String) = when (type) {
            "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4
            "MAT2" -> 4; "MAT3" -> 9; "MAT4" -> 16; else -> 3
        }
        fun readRaw(idx: Int): Pair<FloatArray, Int> { // floats + componentType
            val acc = accessors[idx].asMap()
            val bvIdx = acc["bufferView"].asInt(-1)
            if (bvIdx < 0) throw IllegalArgumentException("glTF: sparse accessors unsupported")
            val bv = bufferViews[bvIdx].asMap()
            val bytes = bufferBytes(bv["buffer"].asInt())
            val comp = acc["componentType"].asInt(5126)
            val comps = compCount(acc["type"].asString())
            val count = acc["count"].asInt()
            val base = bv["byteOffset"].asInt(0) + acc["byteOffset"].asInt(0)
            val stride = bv["byteStride"].asInt(comps * compSize(comp))
            val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(count * comps)
            for (i in 0 until count) for (c in 0 until comps) {
                val at = base + i * stride + c * compSize(comp)
                out[i * comps + c] = when (comp) {
                    5126 -> view.getFloat(at)
                    5125 -> view.getInt(at).toLong().and(0xFFFFFFFFL).toFloat()
                    5123 -> (view.getShort(at).toInt() and 0xFFFF).toFloat()
                    5122 -> view.getShort(at).toInt().toFloat()
                    5121 -> (view.get(at).toInt() and 0xFF).toFloat()
                    5120 -> view.get(at).toInt().toFloat()
                    else -> view.getFloat(at)
                }
            }
            return out to comp
        }
        fun floats(idx: Int): FloatArray = readRaw(idx).first
        fun weights(idx: Int): FloatArray {
            val (raw, comp) = readRaw(idx)
            val norm = when (comp) { 5121 -> 255f; 5123 -> 65535f; 5120 -> 127f; 5122 -> 32767f; else -> 1f }
            return if (norm == 1f) raw else FloatArray(raw.size) { raw[it] / norm }
        }
        fun intsOf(idx: Int): IntArray {
            val (raw, _) = readRaw(idx)
            return IntArray(raw.size) { raw[it].toInt() }
        }

        val nodes = root["nodes"].asList()
        val skins = root["skins"].asList()
        if (skins.isEmpty()) throw IllegalArgumentException("glTF: asset has no skin — this mesh is not skinned")
        // Pick the skin used by some node, else skin 0; use that node's mesh if present.
        var skinIdx = 0; var meshIdx = 0
        for (nAny in nodes) {
            val n = nAny.asMap()
            if (n.containsKey("skin")) { skinIdx = n["skin"].asInt(0); if (n.containsKey("mesh")) meshIdx = n["mesh"].asInt(0); break }
        }
        val skin = skins[skinIdx].asMap()
        val jointNodes = skin["joints"].asList().map { it.asInt() }
        if (jointNodes.isEmpty()) throw IllegalArgumentException("glTF: skin has no joints")
        val invBindRaw = floats(skin["inverseBindMatrices"].asInt(0))
        val inverseBind = jointNodes.indices.map { j -> invBindRaw.copyOfRange(j * 16, j * 16 + 16) }
        val jointByNode = HashMap<Int, Int>()
        jointNodes.forEachIndexed { ji, ni -> jointByNode[ni] = ji }
        // Parent of each node (from children lists).
        val nodeParent = IntArray(nodes.size) { -1 }
        nodes.forEachIndexed { i, nAny -> nAny.asMap()["children"].asList().forEach { c -> if (c.asInt() in nodes.indices) nodeParent[c.asInt()] = i } }

        fun nodeTRS(n: Map<String, Any?>): Triple<Vec3, FloatArray, Vec3> {
            // Returns position, quaternion xyzw, scale.
            val mAny = n["matrix"]
            if (mAny != null) {
                val m = mAny.asList().map { it.asFloat() }
                if (m.size == 16) {
                    val sx = sqrt(m[0]*m[0] + m[1]*m[1] + m[2]*m[2])
                    val sy = sqrt(m[4]*m[4] + m[5]*m[5] + m[6]*m[6])
                    val sz = sqrt(m[8]*m[8] + m[9]*m[9] + m[10]*m[10])
                    val r = floatArrayOf(
                        m[0]/(sx+1e-9f), m[1]/(sx+1e-9f), m[2]/(sx+1e-9f), 0f,
                        m[4]/(sy+1e-9f), m[5]/(sy+1e-9f), m[6]/(sy+1e-9f), 0f,
                        m[8]/(sz+1e-9f), m[9]/(sz+1e-9f), m[10]/(sz+1e-9f), 0f,
                        0f, 0f, 0f, 1f)
                    return Triple(Vec3(m[12], m[13], m[14]), matToQuat(r), Vec3(sx, sy, sz))
                }
            }
            val t = n["translation"].asList().map { it.asFloat() }
            val pos = if (t.size >= 3) Vec3(t[0], t[1], t[2]) else Vec3(0f, 0f, 0f)
            val rot = n["rotation"].asList().map { it.asFloat() }
            val quat = if (rot.size >= 4) floatArrayOf(rot[0], rot[1], rot[2], rot[3]) else floatArrayOf(0f, 0f, 0f, 1f)
            val sc = n["scale"].asList().map { it.asFloat() }
            val scl = if (sc.size >= 3) Vec3(sc[0], sc[1], sc[2]) else Vec3(1f, 1f, 1f)
            return Triple(pos, quat, scl)
        }

        val parents = MutableList(jointNodes.size) { -1 }
        val restPos = mutableListOf<Vec3>(); val restRot = mutableListOf<FloatArray>(); val restScale = mutableListOf<Vec3>()
        val jointNames = mutableListOf<String>()
        jointNodes.forEachIndexed { ji, ni ->
            val n = nodes.getOrNull(ni)?.asMap() ?: throw IllegalArgumentException("glTF: skin joint node $ni missing")
            val (p, q, s) = nodeTRS(n)
            restPos.add(p); restRot.add(q); restScale.add(s)
            jointNames.add(n["name"].asString().ifEmpty { "joint$ji" })
            var par = nodeParent[ni]
            var guard = 0
            while (par >= 0 && guard++ < 256) {
                val found = jointByNode[par]
                if (found != null) { parents[ji] = found; break }
                par = nodeParent[par]
            }
        }

        // Mesh primitive with JOINTS_0.
        val meshes = root["meshes"].asList()
        val prims = meshes.getOrNull(meshIdx)?.asMap()?.get("primitives").asList()
        val prim = prims.firstOrNull { it.asMap()["attributes"].asMap().containsKey("JOINTS_0") }?.asMap()
            ?: prims.firstOrNull()?.asMap()
            ?: throw IllegalArgumentException("glTF: mesh has no primitives")
        val attrs = prim["attributes"].asMap()
        if (!attrs.containsKey("JOINTS_0")) throw IllegalArgumentException("glTF: mesh primitive has no JOINTS_0 attribute (not skinned)")
        val positions = floats(attrs["POSITION"].asInt())
        var normals = if (attrs.containsKey("NORMAL")) floats(attrs["NORMAL"].asInt()) else FloatArray(positions.size)
        val indices = prim["indices"]?.let { intsOf(it.asInt()) }
        if (!attrs.containsKey("NORMAL")) normals = computeNormals(positions, indices)
        val uvs = if (attrs.containsKey("TEXCOORD_0")) floats(attrs["TEXCOORD_0"].asInt()) else FloatArray(positions.size / 3 * 2)
        val jointIdx = intsOf(attrs["JOINTS_0"].asInt())
        val jointW = if (attrs.containsKey("WEIGHTS_0")) weights(attrs["WEIGHTS_0"].asInt()) else FloatArray(jointIdx.size) { i -> if (i % 4 == 0) 1f else 0f }
        val mesh = MeshData(positions, normals, uvs, indices, jointIdx, jointW)

        // Animations.
        val clips = mutableListOf<AnimationClipData>()
        for ((ci, animAny) in root["animations"].asList().withIndex()) {
            val anim = animAny.asMap()
            val samplers = anim["samplers"].asList()
            fun samplerData(si: Int): Triple<FloatArray, FloatArray, Pair<Boolean, Boolean>> {
                val smp = samplers.getOrNull(si)?.asMap() ?: throw IllegalArgumentException("glTF: bad sampler index")
                val times = floats(smp["input"].asInt())
                val values = floats(smp["output"].asInt())
                val interp = smp["interpolation"].asString("LINEAR")
                // CUBICSPLINE: output holds (in-tangent, value, out-tangent) per key.
                return Triple(times, values, (interp == "STEP") to (interp == "CUBICSPLINE"))
            }
            val channels = mutableListOf<AnimChannelData>()
            var duration = 0f
            for (chAny in anim["channels"].asList()) {
                val ch = chAny.asMap()
                val target = ch["target"].asMap()
                val ji = jointByNode[target["node"].asInt(-1)] ?: continue
                val path = target["path"].asString()
                if (path != "translation" && path != "rotation" && path != "scale") continue
                val (times, values, flags) = samplerData(ch["sampler"].asInt())
                if (times.isEmpty() || values.isEmpty()) continue
                duration = maxOf(duration, times.max())
                channels.add(AnimChannelData(ji, path, times, values, flags.first, flags.second))
            }
            val name = anim["name"].asString().ifEmpty { "clip$ci" }
            clips.add(AnimationClipData(name, duration, channels))
        }
        return SkeletalData(mesh, jointNames, inverseBind, parents, restPos, restRot, restScale) to clips
    }

    private fun matToQuat(m: FloatArray): FloatArray {
        // m is column-major rotation (indices 0,1,2 / 4,5,6 / 8,9,10).
        val m00 = m[0]; val m01 = m[4]; val m02 = m[8]
        val m10 = m[1]; val m11 = m[5]; val m12 = m[9]
        val m20 = m[2]; val m21 = m[6]; val m22 = m[10]
        val tr = m00 + m11 + m22
        return when {
            tr > 0f -> {
                val s = sqrt(tr + 1f) * 2f
                floatArrayOf((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
            }
            m00 > m11 && m00 > m22 -> {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                floatArrayOf(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
            }
            m11 > m22 -> {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                floatArrayOf((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
            }
            else -> {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                floatArrayOf((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
            }
        }
    }

    private fun computeNormals(positions: FloatArray, indices: IntArray?): FloatArray {
        val n = FloatArray(positions.size)
        fun tri(a: Int, b: Int, c: Int) {
            val ax = positions[a*3]; val ay = positions[a*3+1]; val az = positions[a*3+2]
            val ux = positions[b*3]-ax; val uy = positions[b*3+1]-ay; val uz = positions[b*3+2]-az
            val vx = positions[c*3]-ax; val vy = positions[c*3+1]-ay; val vz = positions[c*3+2]-az
            val nx = uy*vz-uz*vy; val ny = uz*vx-ux*vz; val nz = ux*vy-uy*vx
            for (vi in intArrayOf(a, b, c)) { n[vi*3] += nx; n[vi*3+1] += ny; n[vi*3+2] += nz }
        }
        if (indices != null) { var i = 0; while (i + 2 < indices.size) { tri(indices[i], indices[i+1], indices[i+2]); i += 3 } }
        else { var i = 0; while (i + 2 < positions.size / 3) { tri(i, i+1, i+2); i += 3 } }
        var i = 0
        while (i < n.size) {
            val l = sqrt(n[i]*n[i] + n[i+1]*n[i+1] + n[i+2]*n[i+2])
            if (l > 1e-9f) { n[i] /= l; n[i+1] /= l; n[i+2] /= l } else n[i+1] = 1f
            i += 3
        }
        return n
    }

    /** Resolve the skeletal bundle for an object: built-in rig or its CUSTOM mesh asset. */
    fun resolveSkeletal(obj: GameObject, project: Project): Pair<SkeletalData, List<AnimationClipData>>? {
        val sk = obj.skeletal ?: return null
        if (sk.rig == "builtin") return testRig()
        val asset = project.assets.firstOrNull { it.id == obj.mesh?.meshAssetId } ?: return null
        val external: (String) -> ByteArray? = { name ->
            project.assets.firstOrNull { it.name == name || it.name.endsWith("/" + name) }?.let { assetBytes(it) }
        }
        return if (asset.name.endsWith(".glb", true)) {
            parseSkeletalGlb(assetBytes(asset) ?: throw IllegalArgumentException("GLB asset has no binary data"), external)
        } else {
            parseSkeletal(asset.text ?: throw IllegalArgumentException("glTF asset has no text"), external)
        }
    }

    /**
     * Built-in low-poly humanoid rig + looping walk clip, generated procedurally so
     * skeletal animation works with zero imported assets. 13 joints, rigid segment boxes.
     */
    fun testRig(): Pair<SkeletalData, List<AnimationClipData>> {
        val names = listOf("Hips", "Spine", "Chest", "Neck", "Head", "ShoulderL", "ElbowL", "ShoulderR", "ElbowR", "HipL", "KneeL", "HipR", "KneeR")
        val parents = listOf(-1, 0, 1, 2, 3, 2, 5, 2, 7, 0, 9, 0, 11)
        val ident = floatArrayOf(0f, 0f, 0f, 1f)
        val restPos = listOf(
            Vec3(0f, 1.02f, 0f), Vec3(0f, 0.14f, 0f), Vec3(0f, 0.18f, 0f), Vec3(0f, 0.24f, 0f), Vec3(0f, 0.12f, 0f),
            Vec3(0.24f, 0.20f, 0f), Vec3(0.30f, 0f, 0f), Vec3(-0.24f, 0.20f, 0f), Vec3(-0.30f, 0f, 0f),
            Vec3(0.12f, -0.06f, 0f), Vec3(0f, -0.46f, 0f), Vec3(-0.12f, -0.06f, 0f), Vec3(0f, -0.46f, 0f)
        )
        val restRot = MutableList(13) { ident.copyOf() }
        restRot[5] = quatAxisAngle(0f, 0f, 1f, -1.15f)   // left arm hangs down-out
        restRot[7] = quatAxisAngle(0f, 0f, 1f, 1.15f)
        restRot[6] = quatAxisAngle(0f, 0f, 1f, -0.15f)
        restRot[8] = quatAxisAngle(0f, 0f, 1f, 0.15f)
        restRot[2] = quatAxisAngle(1f, 0f, 0f, 0.06f)     // slight forward lean
        val restScale = List(13) { Vec3(1f, 1f, 1f) }

        // Rest world matrices (parents precede children in this list).
        val world = MutableList(13) { Mat4.identity() }
        for (j in 0..12) {
            val local = Mat4.fromQuatTRS(restPos[j], restRot[j], restScale[j])
            world[j] = if (parents[j] < 0) local else Mat4.multiply(world[parents[j]], local)
        }
        val jPos = world.map { Vec3(it[12], it[13], it[14]) }
        val inverseBind = world.map { Mat4.invert(it) }

        val pos = mutableListOf<Float>(); val nor = mutableListOf<Float>(); val uv = mutableListOf<Float>()
        val idx = mutableListOf<Int>(); val jIdx = mutableListOf<Int>(); val jW = mutableListOf<Float>()

        fun addBox(center: Vec3, size: Vec3, joint: Int) {
            val hx = size.x / 2f; val hy = size.y / 2f; val hz = size.z / 2f
            // 6 faces, 4 verts each: (corner offsets, normal)
            val faces = listOf(
                Triple(listOf(Triple(-hx, -hy, hz), Triple(hx, -hy, hz), Triple(hx, hy, hz), Triple(-hx, hy, hz)), Vec3(0f, 0f, 1f), true),
                Triple(listOf(Triple(hx, -hy, -hz), Triple(-hx, -hy, -hz), Triple(-hx, hy, -hz), Triple(hx, hy, -hz)), Vec3(0f, 0f, -1f), true),
                Triple(listOf(Triple(hx, -hy, hz), Triple(hx, -hy, -hz), Triple(hx, hy, -hz), Triple(hx, hy, hz)), Vec3(1f, 0f, 0f), true),
                Triple(listOf(Triple(-hx, -hy, -hz), Triple(-hx, -hy, hz), Triple(-hx, hy, hz), Triple(-hx, hy, -hz)), Vec3(-1f, 0f, 0f), true),
                Triple(listOf(Triple(-hx, hy, hz), Triple(hx, hy, hz), Triple(hx, hy, -hz), Triple(-hx, hy, -hz)), Vec3(0f, 1f, 0f), false),
                Triple(listOf(Triple(-hx, -hy, -hz), Triple(hx, -hy, -hz), Triple(hx, -hy, hz), Triple(-hx, -hy, hz)), Vec3(0f, -1f, 0f), false)
            )
            for ((corners, nrm, _) in faces) {
                val base = pos.size / 3
                for ((cx, cy, cz) in corners) {
                    pos.addAll(listOf(center.x + cx, center.y + cy, center.z + cz))
                    nor.addAll(listOf(nrm.x, nrm.y, nrm.z)); uv.addAll(listOf(0f, 0f))
                    jIdx.addAll(listOf(joint, 0, 0, 0)); jW.addAll(listOf(1f, 0f, 0f, 0f))
                }
                idx.addAll(listOf(base, base + 1, base + 2, base, base + 2, base + 3))
            }
        }

        fun seg(a: Vec3, b: Vec3, w: Float, t: Float, joint: Int) {
            // Oriented box from a to b (built from a mid + basis, via addBox-like local frame).
            val mid = (a + b) * 0.5f
            val dir = (b - a)
            val len = dir.length().coerceAtLeast(1e-5f)
            val d = dir.normalized()
            var side = d.cross(Vec3(0f, 0f, 1f))
            if (side.length() < 1e-4f) side = d.cross(Vec3(1f, 0f, 0f))
            val s1 = side.normalized(); val s2 = d.cross(s1).normalized()
            val hl = len / 2f; val hw = w / 2f; val ht = t / 2f
            fun corner(l: Float, u: Float, v: Float): List<Float> {
                val p = mid + d * l + s1 * u + s2 * v
                return listOf(p.x, p.y, p.z)
            }
            fun quad(c1: List<Float>, c2: List<Float>, c3: List<Float>, c4: List<Float>, nrm: Vec3) {
                val base = pos.size / 3
                for (c in listOf(c1, c2, c3, c4)) {
                    pos.addAll(c); nor.addAll(listOf(nrm.x, nrm.y, nrm.z)); uv.addAll(listOf(0f, 0f))
                    jIdx.addAll(listOf(joint, 0, 0, 0)); jW.addAll(listOf(1f, 0f, 0f, 0f))
                }
                idx.addAll(listOf(base, base + 1, base + 2, base, base + 2, base + 3))
            }
            quad(corner(-hl, -hw, ht), corner(hl, -hw, ht), corner(hl, hw, ht), corner(-hl, hw, ht), s2)
            quad(corner(hl, -hw, -ht), corner(-hl, -hw, -ht), corner(-hl, hw, -ht), corner(hl, hw, -ht), -s2)
            quad(corner(hl, -hw, ht), corner(hl, -hw, -ht), corner(hl, hw, -ht), corner(hl, hw, ht), d)
            quad(corner(-hl, -hw, -ht), corner(-hl, -hw, ht), corner(-hl, hw, ht), corner(-hl, hw, -ht), -d)
            quad(corner(-hl, hw, ht), corner(hl, hw, ht), corner(hl, hw, -ht), corner(-hl, hw, -ht), s1)
            quad(corner(-hl, -hw, -ht), corner(hl, -hw, -ht), corner(hl, -hw, ht), corner(-hl, -hw, ht), -s1)
        }

        seg(jPos[0] + Vec3(0f, -0.09f, 0f), jPos[0] + Vec3(0f, 0.11f, 0f), 0.36f, 0.24f, 0)          // pelvis
        seg(jPos[1] + Vec3(0f, -0.06f, 0f), jPos[2] + Vec3(0f, 0.02f, 0f), 0.38f, 0.24f, 1)          // torso
        seg(jPos[2] + Vec3(0f, -0.04f, 0f), jPos[3] + Vec3(0f, 0.04f, 0f), 0.46f, 0.26f, 2)          // chest
        seg(jPos[3] + Vec3(0f, -0.02f, 0f), jPos[4] + Vec3(0f, 0.03f, 0f), 0.15f, 0.15f, 3)          // neck
        seg(jPos[4] + Vec3(0f, -0.02f, 0f), jPos[4] + Vec3(0f, 0.28f, 0f), 0.27f, 0.27f, 4)          // head
        seg(jPos[5], jPos[6], 0.13f, 0.13f, 5); seg(jPos[6], jPos[6] + (jPos[6] - jPos[5]), 0.11f, 0.11f, 6)   // arm L
        seg(jPos[7], jPos[8], 0.13f, 0.13f, 7); seg(jPos[8], jPos[8] + (jPos[8] - jPos[7]), 0.11f, 0.11f, 8)   // arm R
        seg(jPos[9], jPos[10], 0.17f, 0.18f, 9); seg(jPos[10], jPos[10] + Vec3(0f, -0.44f, 0f), 0.13f, 0.14f, 10) // leg L
        seg(jPos[11], jPos[12], 0.17f, 0.18f, 11); seg(jPos[12], jPos[12] + Vec3(0f, -0.44f, 0f), 0.13f, 0.14f, 12) // leg R
        val ankleL = jPos[10] + Vec3(0f, -0.44f, 0f); val ankleR = jPos[12] + Vec3(0f, -0.44f, 0f)
        seg(ankleL + Vec3(0f, 0f, -0.04f), ankleL + Vec3(0f, 0f, 0.16f), 0.12f, 0.08f, 10)            // foot L
        seg(ankleR + Vec3(0f, 0f, -0.04f), ankleR + Vec3(0f, 0f, 0.16f), 0.12f, 0.08f, 12)            // foot R

        val mesh = MeshData(pos.toFloatArray(), nor.toFloatArray(), uv.toFloatArray(), idx.toIntArray(), jIdx.toIntArray(), jW.toFloatArray())
        val data = SkeletalData(mesh, names, inverseBind, parents, restPos, restRot, restScale)

        // Walk cycle: 0.8s loop, keys every 0.1s.
        val duration = 0.8f
        val times = FloatArray(9) { it * 0.1f }
        fun rotChannel(joint: Int, fn: (Float) -> FloatArray): AnimChannelData {
            val vals = FloatArray(9 * 4)
            for (i in 0..8) { val q = fn(times[i] / duration * 2f * PI.toFloat()); vals.set(i * 4, q[0]); vals[i * 4 + 1] = q[1]; vals[i * 4 + 2] = q[2]; vals[i * 4 + 3] = q[3] }
            return AnimChannelData(joint, "rotation", times.copyOf(), vals, false)
        }
        fun qx(a: Float) = quatAxisAngle(1f, 0f, 0f, a)
        fun qy(a: Float) = quatAxisAngle(0f, 1f, 0f, a)
        val shL = restRot[5]; val shR = restRot[7]
        val channels = listOf(
            rotChannel(9) { ph -> qx(-sin(ph) * 0.55f) },
            rotChannel(11) { ph -> qx(-sin(ph + PI.toFloat()) * 0.55f) },
            rotChannel(10) { ph -> qx(maxOf(0f, sin(ph - 2.0f)) * 0.85f) },
            rotChannel(12) { ph -> qx(maxOf(0f, sin(ph + PI.toFloat() - 2.0f)) * 0.85f) },
            rotChannel(5) { ph -> quatMul(qx(sin(ph + PI.toFloat()) * 0.4f), shL) },
            rotChannel(7) { ph -> quatMul(qx(sin(ph) * 0.4f), shR) },
            rotChannel(0) { ph -> qy(sin(ph) * 0.07f) },
            rotChannel(2) { ph -> quatMul(qy(-sin(ph) * 0.09f), restRot[2]) }
        )
        val bobVals = FloatArray(9 * 3)
        for (i in 0..8) {
            val ph = times[i] / duration * 2f * PI.toFloat()
            bobVals[i * 3] = 0f; bobVals[i * 3 + 1] = 1.02f + (sin(2f * ph) * 0.5f + 0.5f) * 0.045f - 0.02f; bobVals[i * 3 + 2] = 0f
        }
        val allChannels = channels + AnimChannelData(0, "translation", times.copyOf(), bobVals, false)
        return data to listOf(AnimationClipData("Walk", duration, allChannels))
    }
}

