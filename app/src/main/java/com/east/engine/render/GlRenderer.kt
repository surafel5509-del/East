package com.east.engine.render

import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.clamp
import com.east.engine.math.lerp
import com.east.engine.math.parseColor
import com.east.engine.model.AssetDef
import com.east.engine.model.GameObject
import com.east.engine.model.LightType
import com.east.engine.model.MaterialDef
import com.east.engine.model.MeshShape
import com.east.engine.model.Project
import com.east.engine.model.SkeletalDef
import com.east.engine.model.Scene
import com.east.engine.model.ShaderKind
import java.util.Base64
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * EAST 3D renderer: OpenGL ES 3.0 forward renderer.
 * PBR (GGX) materials, directional PCF shadow map, up to 4 point lights,
 * gradient sky + sun glow, exponential fog, ACES tone mapping, frustum culling,
 * particles, editor grid/gizmo/collider debug lines. Quality presets scale
 * shadow resolution and pixel ratio (handled by the host view).
 */
class GlRenderer(
    val getProject: () -> Project,
    val getSelectedId: () -> String?,
    val isPlaying: () -> Boolean,
    val onError: (String) -> Unit = {}
) : GLSurfaceView.Renderer {

    // Orbit camera (mutated by touch controller).
    var orbitTarget = Vec3(0f, 1f, 0f)
    var orbitYawDeg = 38f
    var orbitPitchDeg = 28f
    var orbitDist = 14f

    var drawCalls = 0; var triangles = 0; var culled = 0
    var lastError: String = ""
    var viewProj: FloatArray = Mat4.identity()
    var camEye = Vec3()
    var camTargetView = Vec3()
    var aspect = 1.6f
    var viewportW = 1; var viewportH = 1
    var currentFov = 60f
    private var timeSec = 0f
    private var lastFrameMs = System.currentTimeMillis()

    private var progMain = 0; private var progDepth = 0; private var progLine = 0; private var progPoints = 0; private var progSky = 0; private var progUnlit = 0
    private var progSkin = 0; private var progDepthSkin = 0; private var progBillboard = 0
    private class ParticleBuffers(val vao: Int, val posBuf: Int, val colBuf: Int, val sizeBuf: Int)
    private val particleGL = HashMap<String, ParticleBuffers>()
    private val boneLocs = IntArray(MAX_BONES) { -1 }
    private val boneLocsDepth = IntArray(MAX_BONES) { -1 }
    private val skeletalCache = HashMap<String, Triple<SkeletalData, List<AnimationClipData>, AnimationPlayer>>()
    private val skeletalFailed = HashSet<String>()
    private var shadowFbo = 0; private var shadowTex = 0; private var shadowSize = 0
    private val meshCache = HashMap<String, IntArray>() // vao,vboP,vboN,vboU,ebo,count
    private val meshRadius = HashMap<String, Float>()
    private val texCache = HashMap<String, Int>()
    private val parseFailed = HashSet<String>()
    private val customProgs = HashMap<Int, Int>()
    private val customFailed = HashSet<Int>()
    private val terrainKeyByObj = HashMap<String, String>()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val now = System.currentTimeMillis()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(0.05f, 0.09f, 0.14f, 1f)
        progMain = compileProgram(VERT_MAIN, FRAG_MAIN)
        progDepth = compileProgram(VERT_DEPTH, FRAG_DEPTH)
        progLine = compileProgram(VERT_LINE, FRAG_COLOR)
        progPoints = compileProgram(VERT_POINTS, FRAG_COLOR)
        progSky = compileProgram(VERT_SKY, FRAG_SKY)
        progUnlit = compileProgram(VERT_MAIN, FRAG_UNLIT)
        progSkin = compileProgram(VERT_SKIN, FRAG_MAIN)
        progDepthSkin = compileProgram(VERT_SKIN_DEPTH, FRAG_DEPTH)
        progBillboard = compileProgram(VERT_BILLBOARD, FRAG_BILLBOARD)
        if (progSkin != 0) for (i in 0 until MAX_BONES) boneLocs[i] = GLES30.glGetUniformLocation(progSkin, "uBones[$i]")
        if (progDepthSkin != 0) for (i in 0 until MAX_BONES) boneLocsDepth[i] = GLES30.glGetUniformLocation(progDepthSkin, "uBones[$i]")
        if (now == 0L) timeSec = 0f
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width; viewportH = height
        aspect = if (height > 0) width.toFloat() / height else 1f
        GLES30.glViewport(0, 0, width, height)
    }

    fun cameraEye(): Vec3 {
        val yaw = orbitYawDeg * PI.toFloat() / 180f
        val pitch = (orbitPitchDeg.coerceIn(-85f, 85f)) * PI.toFloat() / 180f
        return Vec3(
            orbitTarget.x + orbitDist * cos(pitch) * sin(yaw),
            orbitTarget.y + orbitDist * sin(pitch),
            orbitTarget.z + orbitDist * cos(pitch) * cos(yaw)
        )
    }

    fun projectToScreen(world: Vec3, wPx: Float, hPx: Float): Pair<Float, Float>? {
        val clip = Mat4.transformPoint(viewProj, world)
        // transformPoint divides by w; NDC in [-1,1]
        if (clip.x < -1.2f || clip.x > 1.2f || clip.y < -1.2f || clip.y > 1.2f) return null
        return ((clip.x * 0.5f + 0.5f) * wPx) to ((1f - (clip.y * 0.5f + 0.5f)) * hPx)
    }

    private fun qualityShadowSize(): Int = when (getProject().settings.quality) {
        "low" -> 0; "high" -> 2048; else -> 1024
    }

    private fun ensureShadow(size: Int) {
        if (size == shadowSize && shadowFbo != 0) return
        if (shadowFbo != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0); shadowFbo = 0 }
        if (shadowTex != 0) { GLES30.glDeleteTextures(1, intArrayOf(shadowTex), 0); shadowTex = 0 }
        shadowSize = size
        if (size <= 0) return
        val tex = IntArray(1); GLES30.glGenTextures(1, tex, 0); shadowTex = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT32F, size, size, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_FLOAT, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val fbo = IntArray(1); GLES30.glGenFramebuffers(1, fbo, 0); shadowFbo = fbo[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadowTex, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0); GLES30.glReadBuffer(GLES30.GL_NONE)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) { lastError = "Shadow FBO incomplete: $status"; onError(lastError) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES30.glCreateShader(type)
        GLES30.glShaderSource(sh, src)
        GLES30.glCompileShader(sh)
        val ok = IntArray(1); GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(sh)
            lastError = "Shader compile error: $log"
            onError(lastError)
            GLES30.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    private fun compileProgram(vs: String, fs: String): Int {
        val v = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val f = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        if (v == 0 || f == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f)
        GLES30.glBindAttribLocation(p, 0, "aPos")
        GLES30.glBindAttribLocation(p, 1, "aNormal")
        GLES30.glBindAttribLocation(p, 2, "aUv")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { lastError = "Program link error: " + GLES30.glGetProgramInfoLog(p); onError(lastError); return 0 }
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
        return p
    }

    private fun uni(prog: Int, name: String): Int = GLES30.glGetUniformLocation(prog, name)
    private fun setMat(prog: Int, name: String, m: FloatArray) { val l = uni(prog, name); if (l >= 0) GLES30.glUniformMatrix4fv(l, 1, false, m, 0) }
    private fun set3(prog: Int, name: String, v: Vec3) { val l = uni(prog, name); if (l >= 0) GLES30.glUniform3f(l, v.x, v.y, v.z) }
    private fun set3a(prog: Int, name: String, r: Float, g: Float, b: Float) { val l = uni(prog, name); if (l >= 0) GLES30.glUniform3f(l, r, g, b) }
    private fun set1(prog: Int, name: String, v: Float) { val l = uni(prog, name); if (l >= 0) GLES30.glUniform1f(l, v) }
    private fun set1i(prog: Int, name: String, v: Int) { val l = uni(prog, name); if (l >= 0) GLES30.glUniform1i(l, v) }

    private fun uploadMesh(key: String, data: MeshData) {
        val ids = IntArray(8)
        GLES30.glGenVertexArrays(1, ids, 0)
        GLES30.glBindVertexArray(ids[0])
        fun vbo(dataArr: FloatArray): Int {
            val b = IntArray(1); GLES30.glGenBuffers(1, b, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
            val buf = java.nio.ByteBuffer.allocateDirect(dataArr.size * 4).order(java.nio.ByteOrder.nativeOrder())
            buf.asFloatBuffer().put(dataArr); buf.position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, dataArr.size * 4, buf, GLES30.GL_STATIC_DRAW)
            return b[0]
        }
        ids[1] = vbo(data.positions); ids[2] = vbo(data.normals); ids[3] = vbo(data.uvs)
        if (data.indices != null && data.indices.isNotEmpty()) {
            val e = IntArray(1); GLES30.glGenBuffers(1, e, 0); ids[4] = e[0]
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, e[0])
            val buf = java.nio.ByteBuffer.allocateDirect(data.indices.size * 4).order(java.nio.ByteOrder.nativeOrder())
            buf.asIntBuffer().put(data.indices); buf.position(0)
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, data.indices.size * 4, buf, GLES30.GL_STATIC_DRAW)
        } else ids[4] = 0
        ids[5] = if (data.indices != null) data.indices.size else data.vertexCount
        // attributes: location 0 pos, 1 normal, 2 uv (bound at link time)
        for ((loc, bufId) in listOf(0 to ids[1], 1 to ids[2], 2 to ids[3])) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufId)
            GLES30.glEnableVertexAttribArray(loc)
            GLES30.glVertexAttribPointer(loc, 3, GLES30.GL_FLOAT, false, 0, 0)
        }
        // Skinning attributes: location 3 joints (vec4 float), 4 weights (vec4 float).
        if (data.isSkinned) {
            val jf = FloatArray(data.jointIndices!!.size) { data.jointIndices[it].toFloat() }
            ids[6] = vbo(jf); ids[7] = vbo(data.jointWeights!!)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[6]); GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 0, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[7]); GLES30.glEnableVertexAttribArray(4)
            GLES30.glVertexAttribPointer(4, 4, GLES30.GL_FLOAT, false, 0, 0)
        }
        GLES30.glBindVertexArray(0)
        meshCache[key] = ids
        meshRadius[key] = data.boundsRadius()
    }

    private fun assetBytes(a: AssetDef): ByteArray? {
        a.dataUrl?.let { url ->
            return try { Base64.getDecoder().decode(url.substringAfter(",")) } catch (e: Exception) { null }
        }
        return a.text?.toByteArray(Charsets.UTF_8)
    }

    private fun externalResolver(project: Project): (String) -> ByteArray? = { name ->
        project.assets.firstOrNull { it.name == name || it.name.endsWith("/" + name) }?.let { assetBytes(it) }
    }

    private fun meshFor(obj: GameObject, project: Project, lod: Boolean = false): Pair<String, MeshData?> {
        val mesh = obj.mesh ?: return "" to null
        val baseKey = when (mesh.shape) {
            MeshShape.BOX -> "box"; MeshShape.SPHERE -> "sphere"; MeshShape.PLANE -> "plane"
            MeshShape.CYLINDER -> "cylinder"; MeshShape.CONE -> "cone"; MeshShape.CAPSULE -> "capsule"
            MeshShape.CUSTOM -> "custom:" + (mesh.meshAssetId ?: "none")
        }
        val shapeKey = if (lod && mesh.shape != MeshShape.CUSTOM) baseKey + ":lod" else baseKey
        if (meshCache.containsKey(shapeKey)) return shapeKey to null
        val data: MeshData = when (mesh.shape) {
            MeshShape.BOX -> MeshFactory.box()
            MeshShape.SPHERE -> if (lod) MeshFactory.sphere(12, 8) else MeshFactory.sphere()
            MeshShape.PLANE -> MeshFactory.planeXZ()
            MeshShape.CYLINDER -> if (lod) MeshFactory.cylinder(10) else MeshFactory.cylinder()
            MeshShape.CONE -> if (lod) MeshFactory.cone(10) else MeshFactory.cone()
            MeshShape.CAPSULE -> MeshFactory.capsule()
            MeshShape.CUSTOM -> {
                val asset = project.assets.firstOrNull { it.id == mesh.meshAssetId }
                if (asset == null) { if (parseFailed.add(shapeKey)) onError("Custom mesh asset not found for ${obj.name}"); return shapeKey to null }
                try {
                    when {
                        asset.name.endsWith(".obj", true) -> MeshFactory.parseObj(asset.text ?: throw IllegalArgumentException("asset has no text"))
                        asset.name.endsWith(".glb", true) -> {
                            val bytes = assetBytes(asset) ?: throw IllegalArgumentException("GLB asset has no binary data")
                            MeshFactory.parseGlb(bytes, externalResolver(project))
                        }
                        else -> MeshFactory.parseGltf(asset.text ?: throw IllegalArgumentException("asset has no text"), externalResolver(project))
                    }
                } catch (e: Exception) {
                    if (parseFailed.add(shapeKey)) onError("Mesh import failed (${asset.name}): ${e.message}")
                    return shapeKey to null
                }
            }
        }
        uploadMesh(shapeKey, data)
        return shapeKey to data
    }

    private fun terrainMeshFor(obj: GameObject): String? {
        val tm = obj.terrain ?: return null
        tm.ensureHeights()
        val key = "terrain:" + obj.id + ":" + tm.version
        terrainKeyByObj[obj.id]?.let { oldKey ->
            if (oldKey != key) {
                meshCache.remove(oldKey)?.let { ids ->
                    GLES30.glDeleteVertexArrays(1, ids, 0)
                    GLES30.glDeleteBuffers(3, intArrayOf(ids[1], ids[2], ids[3],), 0)
                    if (ids.size > 4 && ids[4] != 0) GLES30.glDeleteBuffers(1, intArrayOf(ids[4]), 0)
                    if (ids.size > 6 && ids[6] != 0) GLES30.glDeleteBuffers(1, intArrayOf(ids[6]), 0)
                    if (ids.size > 7 && ids[7] != 0) GLES30.glDeleteBuffers(1, intArrayOf(ids[7]), 0)
                }
                meshRadius.remove(oldKey)
            }
        }
        terrainKeyByObj[obj.id] = key
        if (!meshCache.containsKey(key)) {
            uploadMesh(key, MeshFactory.terrainMesh(tm.width, tm.height, tm.cellSize, tm.heights))
        }
        return key
    }

    private fun skeletalBundle(obj: GameObject, project: Project): Triple<SkeletalData, List<AnimationClipData>, AnimationPlayer>? {
        skeletalCache[obj.id]?.let { return it }
        if (skeletalFailed.contains(obj.id)) return null
        return try {
            val bundle = MeshFactory.resolveSkeletal(obj, project)
            if (bundle == null || bundle.first.jointCount == 0 || bundle.first.jointCount > MAX_BONES) {
                if (bundle != null && bundle.first.jointCount > MAX_BONES) onError("Skeletal: ${obj.name} has ${bundle.first.jointCount} joints (max $MAX_BONES supported)")
                skeletalFailed.add(obj.id); null
            } else {
                val entry = Triple(bundle.first, bundle.second, AnimationPlayer(bundle.first))
                skeletalCache[obj.id] = entry
                entry
            }
        } catch (e: Exception) {
            if (skeletalFailed.add(obj.id)) onError("Skeletal ${obj.name}: ${e.message}")
            null
        }
    }

    private fun skinMeshKey(obj: GameObject, data: SkeletalData): String {
        val sk = obj.skeletal!!
        val key = "skin:" + (sk.rig.ifEmpty { obj.mesh?.meshAssetId ?: "none" }) + ":" + data.jointCount
        if (!meshCache.containsKey(key)) uploadMesh(key, data.mesh)
        return key
    }

    /** Skin matrices for [sk], honoring the runtime crossfade (fromClip → clip). */
    private fun skinMats(bundle: Triple<SkeletalData, List<AnimationClipData>, AnimationPlayer>, sk: SkeletalDef): List<FloatArray> {
        val player = bundle.third
        val clip = bundle.second.firstOrNull { it.name == sk.clip } ?: bundle.second.firstOrNull()
        val fromClip = if (sk.fromClip.isNotEmpty()) bundle.second.firstOrNull { it.name == sk.fromClip } else null
        val w = if (sk.blendTotal > 0f) (1f - (sk.blendLeft / sk.blendTotal)).coerceIn(0f, 1f) else 1f
        return if (fromClip != null && w < 1f) player.sampleBlended(clip, sk.time, sk.loop, fromClip, sk.fromTime, w)
        else player.sample(clip, sk.time, sk.loop)
    }

    private fun uploadBones(prog: Int, mats: List<FloatArray>, locs: IntArray) {
        val n = minOf(MAX_BONES, mats.size)
        for (i in 0 until n) {
            val loc = locs[i]
            if (loc >= 0) GLES30.glUniformMatrix4fv(loc, 1, false, mats[i], 0)
        }
    }

    private fun customProgram(source: String): Int {
        if (source.isBlank()) return 0
        val hash = source.hashCode()
        customProgs[hash]?.let { return it }
        if (customFailed.contains(hash)) return 0
        val frag = FRAG_CUSTOM.replace("__EAST_USER_CODE__", source)
        val prog = compileProgram(VERT_MAIN, frag)
        if (prog == 0) {
            customFailed.add(hash)
            onError("Custom shader failed to compile — falling back to PBR. " + lastError)
            return 0
        }
        customProgs[hash] = prog
        return prog
    }

    private fun textureFor(assetId: String?, project: Project): Int {
        if (assetId == null) return 0
        texCache[assetId]?.let { return it }
        val asset: AssetDef = project.assets.firstOrNull { it.id == assetId } ?: return 0
        val dataUrl = asset.dataUrl ?: return 0
        return try {
            val b64 = dataUrl.substringAfter(",")
            val bytes = Base64.getDecoder().decode(b64)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return 0
            val tex = IntArray(1); GLES30.glGenTextures(1, tex, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            try { // anisotropic filtering (GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE)
                val maxAniso = IntArray(1); GLES30.glGetIntegerv(0x84FE, maxAniso, 0)
                GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, 0x84FE, minOf(8, maxOf(1, maxAniso[0])).toFloat())
            } catch (e: Exception) { /* extension unsupported: trilinear only */ }
            android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            bmp.recycle()
            texCache[assetId] = tex[0]
            tex[0]
        } catch (e: Exception) { onError("Texture load failed (${asset.name}): ${e.message}"); 0 }
    }

    private fun frustumPlanes(m: FloatArray): List<FloatArray> {
        fun row(r: Int) = floatArrayOf(m[r], m[4 + r], m[8 + r], m[12 + r])
        val r0 = row(0); val r1 = row(1); val r2 = row(2); val r3 = row(3)
        val planes = listOf(
            floatArrayOf(r3[0] + r0[0], r3[1] + r0[1], r3[2] + r0[2], r3[3] + r0[3]),
            floatArrayOf(r3[0] - r0[0], r3[1] - r0[1], r3[2] - r0[2], r3[3] - r0[3]),
            floatArrayOf(r3[0] + r1[0], r3[1] + r1[1], r3[2] + r1[2], r3[3] + r1[3]),
            floatArrayOf(r3[0] - r1[0], r3[1] - r1[1], r3[2] - r1[2], r3[3] - r1[3]),
            floatArrayOf(r3[0] + r2[0], r3[1] + r2[1], r3[2] + r2[2], r3[3] + r2[3]),
            floatArrayOf(r3[0] - r2[0], r3[1] - r2[1], r3[2] - r2[2], r3[3] - r2[3])
        )
        return planes.map { p ->
            val l = sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]); if (l > 0f) floatArrayOf(p[0] / l, p[1] / l, p[2] / l, p[3] / l) else p
        }
    }

    private fun sphereOutside(planes: List<FloatArray>, c: Vec3, r: Float): Boolean =
        planes.any { p -> p[0] * c.x + p[1] * c.y + p[2] * c.z + p[3] < -r }

    // Line buffer scratch (rebuilt each frame for grid/gizmo/debug — small counts).
    private fun drawLines(prog: Int, vp: FloatArray, verts: FloatArray, color: FloatArray, lineWidthScale: Float = 1f) {
        if (prog == 0 || verts.isEmpty()) return
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0)
        val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        val buf = java.nio.ByteBuffer.allocateDirect(verts.size * 4).order(java.nio.ByteOrder.nativeOrder())
        buf.asFloatBuffer().put(verts); buf.position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glUseProgram(prog)
        setMat(prog, "uMVP", vp)
        set3a(prog, "uColor", color[0], color[1], color[2])
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, verts.size / 3)
        drawCalls++; triangles += verts.size / 6
        GLES30.glBindVertexArray(0)
        GLES30.glDeleteVertexArrays(1, vao, 0); GLES30.glDeleteBuffers(1, vbo, 0)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.currentTimeMillis()
        val dtMs = (now - lastFrameMs).coerceIn(0L, 100L)
        lastFrameMs = now
        timeSec += dtMs / 1000f

        val project = getProject()
        val scene: Scene = project.active
        val settings = scene.settings
        drawCalls = 0; triangles = 0; culled = 0

        // Camera.
        camEye = cameraEye(); camTargetView = orbitTarget.copyMutable()
        val camDef = scene.objects.firstOrNull { it.camera?.isMain == true }?.camera
        val fov = camDef?.fov ?: 60f
        val proj = Mat4.perspective(fov, aspect, camDef?.near ?: 0.1f, camDef?.far ?: 200f)
        val view = Mat4.lookAt(camEye, orbitTarget, Vec3.UP)
        val vp = Mat4.multiply(proj, view)
        viewProj = vp
        val planes = frustumPlanes(vp)

        // Lights.
        var sunDir = Vec3(0.4f, -0.8f, 0.3f).normalized() // direction light travels
        var sunColor = Vec3(1f, 0.95f, 0.85f); var sunIntensity = 2.4f; var sunShadow = true; var sunFound = false
        val pointPos = mutableListOf<Vec3>(); val pointCol = mutableListOf<Vec3>(); val pointRange = mutableListOf<Float>()
        val spotDirs = mutableListOf<Vec3>(); val spotCoses = mutableListOf<Float>()
        for (o in scene.objects) {
            val l = o.light ?: continue
            if (!o.active) continue
            val w = scene.worldOf(o)
            if (l.type == LightType.DIRECTIONAL && !sunFound) {
                sunFound = true; sunShadow = l.castShadow; sunIntensity = l.intensity
                val c = parseColor(l.color); sunColor = Vec3(c[0], c[1], c[2])
                // Direction from euler: forward of -Z rotated… approximate sun direction by object rotation.
                val yaw = w.rotation.y * PI.toFloat() / 180f; val pitch = w.rotation.x * PI.toFloat() / 180f
                sunDir = Vec3(-sin(yaw) * cos(pitch), -sin(pitch), -cos(yaw) * cos(pitch) + 0.0f).normalized()
                if (sunDir.length() < 0.1f) sunDir = Vec3(0.4f, -0.8f, 0.3f)
                // Ensure downward-ish.
                if (sunDir.y > -0.15f) sunDir = Vec3(sunDir.x, -0.7f, sunDir.z).normalized()
            } else if ((l.type == LightType.POINT || l.type == LightType.SPOT) && pointPos.size < 4) {
                val c = parseColor(l.color)
                val k = (l.intensity * 0.35f).coerceIn(0f, 20f)
                pointPos.add(w.position); pointCol.add(Vec3(c[0] * k, c[1] * k, c[2] * k)); pointRange.add(l.range)
                if (l.type == LightType.SPOT) {
                    val yaw = w.rotation.y * PI.toFloat() / 180f; val pitch = w.rotation.x * PI.toFloat() / 180f
                    val dirv = Vec3(-sin(yaw) * cos(pitch), -sin(pitch), -cos(yaw) * cos(pitch))
                    spotDirs.add(if (dirv.length() > 0.01f) dirv.normalized() else Vec3(0f, -1f, 0f))
                    spotCoses.add(cos((l.angle * 0.5f) * PI.toFloat() / 180f))
                } else { spotDirs.add(Vec3(0f, -1f, 0f)); spotCoses.add(-2f) }
            }
        }

        // Sky.
        GLES30.glClearColor(0.04f, 0.07f, 0.12f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        drawSky(scene, vp, sunDir, sunColor)

        // Shadow pass.
        val shadowSizeReq = if (sunShadow) qualityShadowSize() else 0
        ensureShadow(shadowSizeReq)
        var lightVP = Mat4.identity()
        if (shadowSizeReq > 0 && shadowFbo != 0 && progDepth != 0) {
            val center = orbitTarget
            val lightEye = center - sunDir * 32f
            val lp = Mat4.ortho(-22f, 22f, -22f, 22f, 1f, 80f)
            val lv = Mat4.lookAt(lightEye, center, Vec3.UP)
            lightVP = Mat4.multiply(lp, lv)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
            GLES30.glViewport(0, 0, shadowSizeReq, shadowSizeReq)
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glUseProgram(progDepth)
            for (o in scene.objects) {
                if (!o.active) continue
                if (o.mesh == null && o.skeletal == null) continue
                val bundle = if (o.skeletal != null) skeletalBundle(o, project) else null
                val key: String = if (bundle != null) skinMeshKey(o, bundle.first) else meshFor(o, project).first
                val ids = meshCache[key] ?: continue
                val w = scene.worldOf(o)
                val model = Mat4.fromTRS(w.position, w.rotation, w.scale)
                val mvp = Mat4.multiply(lightVP, model)
                if (bundle != null && progDepthSkin != 0) {
                    GLES30.glUseProgram(progDepthSkin)
                    setMat(progDepthSkin, "uMVP", mvp)
                    uploadBones(progDepthSkin, skinMats(bundle, o.skeletal!!), boneLocsDepth)
                } else {
                    GLES30.glUseProgram(progDepth)
                    setMat(progDepth, "uMVP", mvp)
                }
                drawMeshArrays(ids)
            }
            GLES30.glUseProgram(0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewportW, viewportH)
        }

        // Opaque meshes.
        val fogColor = parseColor(settings.skyBottom)
        val skyTop = parseColor(settings.skyTop)
        for (o in scene.objects) {
            if (!o.active) continue
            if (o.mesh == null && o.terrain == null && o.skeletal == null) continue
            val w = scene.worldOf(o)
            val camDist = (w.position - camEye).length()
            val lod = o.mesh?.let { it.lodEnabled && camDist > it.lodDistance } ?: false
            val skBundle = if (o.skeletal != null) skeletalBundle(o, project) else null
            val key: String = if (skBundle != null) skinMeshKey(o, skBundle.first) else if (o.terrain != null && o.mesh == null) {
                val horizon = camDist > 60f
                terrainMeshFor(o) ?: continue
            } else meshFor(o, project, lod).first
            val ids = meshCache[key] ?: continue
            val radius = (meshRadius[key] ?: 1f) * maxOf(w.scale.x, maxOf(w.scale.y, w.scale.z))
            if (sphereOutside(planes, w.position, radius)) { culled++; continue }
            val model = Mat4.fromTRS(w.position, w.rotation, w.scale)
            val mat = o.mesh?.material ?: o.terrain?.material ?: MaterialDef("#4fc3a1")
            val texId = textureFor(mat.textureAssetId, project)
            val useProg = if (skBundle != null && progSkin != 0) progSkin else when (mat.shader) {
                ShaderKind.UNLIT -> progUnlit
                ShaderKind.CUSTOM -> { val cp = customProgram(mat.customFragment); if (cp != 0) cp else progMain }
                else -> progMain
            }
            val pbrMaps = useProg == progMain || useProg == progSkin
            val norTex = if (pbrMaps) textureFor(mat.normalAssetId, project) else 0
            val rghTex = if (pbrMaps) textureFor(mat.roughnessAssetId, project) else 0
            val metTex = if (pbrMaps) textureFor(mat.metallicAssetId, project) else 0
            if (skBundle != null && progSkin != 0) {
                uploadBones(progSkin, skinMats(skBundle, o.skeletal!!), boneLocs)
            }
            if (useProg == 0) continue
            GLES30.glUseProgram(useProg)
            val mvp = Mat4.multiply(vp, model)
            setMat(useProg, "uModel", model); setMat(useProg, "uView", view); setMat(useProg, "uProj", proj)
            setMat(useProg, "uMVP", mvp); setMat(useProg, "uLightVP", lightVP)
            // normal matrix (upper 3x3 of model)
            val nm = FloatArray(9)
            nm[0] = model[0]; nm[1] = model[4]; nm[2] = model[8]
            nm[3] = model[1]; nm[4] = model[5]; nm[5] = model[9]
            nm[6] = model[2]; nm[7] = model[6]; nm[8] = model[10]
            val nloc = uni(useProg, "uNormalMat")
            if (nloc >= 0) GLES30.glUniformMatrix3fv(nloc, 1, false, nm, 0)
            val alb = parseColor(mat.color)
            val emi = parseColor(mat.emission)
            set3a(useProg, "uAlbedo", alb[0], alb[1], alb[2])
            set3a(useProg, "uEmission", emi[0] * mat.emissionIntensity, emi[1] * mat.emissionIntensity, emi[2] * mat.emissionIntensity)
            set1(useProg, "uMetallic", mat.metallic); set1(useProg, "uRoughness", mat.roughness.coerceIn(0.03f, 1f))
            set1(useProg, "uUseTexture", if (texId != 0) 1f else 0f)
            set1(useProg, "uUseNormal", if (norTex != 0) 1f else 0f)
            set1(useProg, "uUseRough", if (rghTex != 0) 1f else 0f)
            set1(useProg, "uUseMetal", if (metTex != 0) 1f else 0f)
            set1(useProg, "uTime", timeSec)
            set3(useProg, "uCamPos", camEye)
            set3(useProg, "uSunDir", sunDir); set3(useProg, "uSunColor", sunColor); set1(useProg, "uSunIntensity", sunIntensity)
            set1(useProg, "uAmbient", settings.ambient)
            set1(useProg, "uFogDensity", settings.fogDensity)
            set3a(useProg, "uFogColor", fogColor[0], fogColor[1], fogColor[2])
            set3a(useProg, "uSkyColor", skyTop[0], skyTop[1], skyTop[2])
            set1i(useProg, "uPointCount", pointPos.size)
            for (i in 0..3) {
                if (i < pointPos.size) {
                    set3(useProg, "uPointPos[$i]", pointPos[i]); set3(useProg, "uPointColor[$i]", pointCol[i]); set1(useProg, "uPointRange[$i]", pointRange[i])
                    if (i < spotDirs.size) { set3(useProg, "uSpotDir[$i]", spotDirs[i]); set1(useProg, "uSpotCos[$i]", spotCoses[i]) }
                } else { set1(useProg, "uSpotCos[$i]", -2f) }
            }
            set1(useProg, "uEnvIntensity", mat.envIntensity)
            // textures
            if (texId != 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId); set1i(useProg, "uTexture", 0) }
            if (norTex != 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, norTex); set1i(useProg, "uNormalTex", 2) }
            if (rghTex != 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE3); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rghTex); set1i(useProg, "uRoughTex", 3) }
            if (metTex != 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE4); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metTex); set1i(useProg, "uMetalTex", 4) }
            set1(useProg, "uShadowsOn", if (shadowTex != 0 && shadowSizeReq > 0) 1f else 0f)
            if (shadowTex != 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex); set1i(useProg, "uShadowMap", 1) }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            if (mat.shader == ShaderKind.WIREFRAME) {
                // Edges as lines from the same mesh data is expensive to rebuild; draw triangles with unlit magenta-ish albedo is wrong.
                // Practical GLES approach: draw filled with line program triangles outline via wireframe index pairs stored lazily.
                drawWireframe(key, ids, mvp, alb)
            } else {
                drawMeshArrays(ids)
                drawCalls++; triangles += ids[5] / 3
            }
        }

        // Grid.
        if (settings.showGrid) {
            val verts = mutableListOf<Float>()
            val extent = 15f
            var i = -15
            while (i <= 15) {
                verts.addAll(listOf(i.toFloat(), 0.01f, -extent, i.toFloat(), 0.01f, extent))
                verts.addAll(listOf(-extent, 0.01f, i.toFloat(), extent, 0.01f, i.toFloat()))
                i++
            }
            drawLines(progLine, vp, verts.toFloatArray(), floatArrayOf(0.25f, 0.38f, 0.5f))
        }

        // Collider debug.
        if (settings.showColliders) {
            val verts = mutableListOf<Float>()
            for (o in scene.objects) {
                val p = o.physics ?: continue
                if (!o.active) continue
                val w = scene.worldOf(o)
                val hx = p.size.x * w.scale.x; val hy = p.size.y * w.scale.y; val hz = p.size.z * w.scale.z
                val c = listOf(
                    Vec3(-hx, -hy, -hz), Vec3(hx, -hy, -hz), Vec3(hx, hy, -hz), Vec3(-hx, hy, -hz),
                    Vec3(-hx, -hy, hz), Vec3(hx, -hy, hz), Vec3(hx, hy, hz), Vec3(-hx, hy, hz)
                ).map { it + w.position }
                val edges = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 4 to 5, 5 to 6, 6 to 7, 7 to 4, 0 to 4, 1 to 5, 2 to 6, 3 to 7)
                for ((a, b) in edges) verts.addAll(listOf(c[a].x, c[a].y, c[a].z, c[b].x, c[b].y, c[b].z))
            }
            drawLines(progLine, vp, verts.toFloatArray(), floatArrayOf(0.4f, 1f, 0.5f))
        }

        // Selected gizmo (edit mode).
        val selId = getSelectedId()
        if (!isPlaying() && selId != null) {
            val sel = scene.find(selId)
            if (sel != null) {
                val w = scene.worldOf(sel)
                val o = w.position; val len = 1.7f
                drawLines(progLine, vp, floatArrayOf(o.x, o.y, o.z, o.x + len, o.y, o.z), floatArrayOf(1f, 0.3f, 0.25f))
                drawLines(progLine, vp, floatArrayOf(o.x, o.y, o.z, o.x, o.y + len, o.z), floatArrayOf(0.3f, 1f, 0.4f))
                drawLines(progLine, vp, floatArrayOf(o.x, o.y, o.z, o.x, o.y, o.z + len), floatArrayOf(0.3f, 0.5f, 1f))
                // selection box
                val hx = 0.8f * maxOf(w.scale.x, 0.2f); val hy = 0.8f * maxOf(w.scale.y, 0.2f); val hz = 0.8f * maxOf(w.scale.z, 0.2f)
                val cs = listOf(
                    Vec3(-hx, -hy, -hz), Vec3(hx, -hy, -hz), Vec3(hx, hy, -hz), Vec3(-hx, hy, -hz),
                    Vec3(-hx, -hy, hz), Vec3(hx, -hy, hz), Vec3(hx, hy, hz), Vec3(-hx, hy, hz)
                ).map { it + o }
                val verts = mutableListOf<Float>()
                for ((a, b) in listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 4 to 5, 5 to 6, 6 to 7, 7 to 4, 0 to 4, 1 to 5, 2 to 6, 3 to 7))
                    verts.addAll(listOf(cs[a].x, cs[a].y, cs[a].z, cs[b].x, cs[b].y, cs[b].z))
                drawLines(progLine, vp, verts.toFloatArray(), floatArrayOf(1f, 0.85f, 0.3f))
            }
        }

        drawParticles(scene, vp)
        GLES30.glBindVertexArray(0)
    }

    private fun drawWireframe(key: String, ids: IntArray, mvp: FloatArray, alb: FloatArray) {
        // Rebuild edge lines from cached mesh CPU data is not retained; approximate by
        // drawing the mesh's bounding-box edges in the material color.
        val r = meshRadius[key] ?: 0.5f
        val verts = mutableListOf<Float>()
        val cs = listOf(
            Vec3(-r, -r, -r), Vec3(r, -r, -r), Vec3(r, r, -r), Vec3(-r, r, -r),
            Vec3(-r, -r, r), Vec3(r, -r, r), Vec3(r, r, r), Vec3(-r, r, r)
        )
        // transform corners by model through MVP inverse is unavailable; draw in local space with line prog using MVP directly:
        // line program expects world verts + VP. Caller passed MVP; so use identity VP trick: pass MVP as vp and local verts.
        for ((a, b) in listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 4 to 5, 5 to 6, 6 to 7, 7 to 4, 0 to 4, 1 to 5, 2 to 6, 3 to 7))
            verts.addAll(listOf(cs[a].x, cs[a].y, cs[a].z, cs[b].x, cs[b].y, cs[b].z))
        drawLines(progLine, mvp, verts.toFloatArray(), alb)
        drawCalls++
    }

    private fun drawMeshArrays(ids: IntArray) {
        GLES30.glBindVertexArray(ids[0])
        if (ids[4] != 0) GLES30.glDrawElements(GLES30.GL_TRIANGLES, ids[5], GLES30.GL_UNSIGNED_INT, 0)
        else GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, ids[5])
        GLES30.glBindVertexArray(0)
    }

    private fun drawSky(scene: Scene, vp: FloatArray, sunDir: Vec3, sunColor: Vec3) {
        if (progSky == 0) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUseProgram(progSky)
        setMat(progSky, "uVP", vp)
        val top = parseColor(scene.settings.skyTop); val bot = parseColor(scene.settings.skyBottom)
        set3a(progSky, "uTop", top[0], top[1], top[2]); set3a(progSky, "uBottom", bot[0], bot[1], bot[2])
        set3(progSky, "uCamPos", camEye); set3(progSky, "uSunDir", -sunDir); set3(progSky, "uSunColor", sunColor)
        // fullscreen triangle
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0)
        val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0]); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        val verts = floatArrayOf(-1f, -1f, 0f, 3f, -1f, 0f, -1f, 3f, 0f)
        val buf = java.nio.ByteBuffer.allocateDirect(verts.size * 4).order(java.nio.ByteOrder.nativeOrder())
        buf.asFloatBuffer().put(verts); buf.position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glDeleteVertexArrays(1, vao, 0); GLES30.glDeleteBuffers(1, vbo, 0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glEnable(GLES30.GL_CULL_FACE)
        drawCalls++
    }

    private fun particleBuffersFor(id: String): ParticleBuffers {
        particleGL[id]?.let { return it }
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glBindVertexArray(vao[0])
        fun buf(data: FloatArray, usage: Int): Int {
            val b = IntArray(1); GLES30.glGenBuffers(1, b, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
            val bb = java.nio.ByteBuffer.allocateDirect(data.size * 4).order(java.nio.ByteOrder.nativeOrder())
            bb.asFloatBuffer().put(data); bb.position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, bb, usage)
            return b[0]
        }
        val quad = buf(floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        val posBuf = buf(FloatArray(3), GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, 0); GLES30.glVertexAttribDivisor(1, 1)
        val colBuf = buf(FloatArray(4), GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 0, 0); GLES30.glVertexAttribDivisor(2, 1)
        val sizeBuf = buf(FloatArray(1), GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 0, 0); GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glBindVertexArray(0)
        val entry = ParticleBuffers(vao[0], posBuf, colBuf, sizeBuf)
        particleGL[id] = entry
        return entry
    }

    private fun uploadInstanced(bufId: Int, data: FloatArray) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufId)
        val bb = java.nio.ByteBuffer.allocateDirect(maxOf(4, data.size * 4)).order(java.nio.ByteOrder.nativeOrder())
        bb.asFloatBuffer().put(data); bb.position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, bb, GLES30.GL_STREAM_DRAW)
    }

    /** GPU-instanced camera-facing billboard particles (soft round sprites, per-particle fade). */
    private fun drawParticles(scene: Scene, vp: FloatArray) {
        if (progBillboard == 0) { drawParticlesPoints(scene, vp); return }
        val pools = poolsProvider()
        val playing = isPlaying()
        val fwdRaw = orbitTarget - camEye
        val fwd = if (fwdRaw.length() > 1e-6f) fwdRaw.normalized() else Vec3(0f, 0f, -1f)
        var right = fwd.cross(Vec3.UP)
        if (right.length() < 1e-4f) right = Vec3(1f, 0f, 0f) else right = right.normalized()
        val camUp = right.cross(fwd).normalized()
        GLES30.glUseProgram(progBillboard)
        setMat(progBillboard, "uVP", vp)
        set3(progBillboard, "uCamRight", right)
        set3(progBillboard, "uCamUp", camUp)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        for (o in scene.objects) {
            val def = o.particles ?: continue
            if (!o.active) continue
            val col = parseColor(def.color)
            val pool = pools[o.id]
            val posArr = FloatArray(def.count * 3)
            val colArr = FloatArray(def.count * 4)
            val sizeArr = FloatArray(def.count)
            var alive = 0
            if (playing && pool != null) {
                for (i in 0 until def.count) {
                    val life = pool.lifes[i]
                    if (life <= 0f) continue
                    val frac = (pool.ages[i] / life).coerceIn(0f, 1f)
                    if (pool.ages[i] >= life) continue
                    posArr[alive * 3] = pool.positions[i * 3]
                    posArr[alive * 3 + 1] = pool.positions[i * 3 + 1]
                    posArr[alive * 3 + 2] = pool.positions[i * 3 + 2]
                    val a = (1f - frac) * minOf(1f, frac * 6f)
                    colArr[alive * 4] = col[0]; colArr[alive * 4 + 1] = col[1]; colArr[alive * 4 + 2] = col[2]; colArr[alive * 4 + 3] = a
                    sizeArr[alive] = def.size * 2f * (0.35f + 0.65f * frac)
                    alive++
                }
            } else if (!playing) {
                val w = scene.worldOf(o)
                for (i in 0 until def.count) {
                    val seed = (i * 2654435761L and 0xffffffffL)
                    val ang = ((seed % 628) / 100f)
                    val phase = ((timeSec / def.lifetime) + (seed % 100) / 100f) % 1f
                    val spd = def.spread * (0.3f + ((seed shr 8) % 70) / 100f)
                    posArr[alive * 3] = w.position.x + cos(ang) * spd * phase
                    posArr[alive * 3 + 1] = w.position.y + (2f * phase + 0.5f * def.gravity * phase * phase * def.lifetime)
                    posArr[alive * 3 + 2] = w.position.z + sin(ang) * spd * phase
                    val a = (1f - phase) * minOf(1f, phase * 6f)
                    colArr[alive * 4] = col[0]; colArr[alive * 4 + 1] = col[1]; colArr[alive * 4 + 2] = col[2]; colArr[alive * 4 + 3] = a
                    sizeArr[alive] = def.size * 2f * (0.35f + 0.65f * phase)
                    alive++
                }
            } else continue
            if (alive == 0) continue
            val pb = particleBuffersFor(o.id)
            GLES30.glBindVertexArray(pb.vao)
            uploadInstanced(pb.posBuf, posArr.copyOf(alive * 3))
            uploadInstanced(pb.colBuf, colArr.copyOf(alive * 4))
            uploadInstanced(pb.sizeBuf, sizeArr.copyOf(alive))
            GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLES, 0, 6, alive)
            drawCalls++
        }
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawParticlesPoints(scene: Scene, vp: FloatArray) {
        if (progPoints == 0) return
        // Runtime pools are accessed through a static hook set by the host activity.
        val pools = poolsProvider()
        for (o in scene.objects) {
            val def = o.particles ?: continue
            if (!o.active) continue
            val col = parseColor(def.color)
            val playing = isPlaying()
            val pool = pools[o.id]
            val verts = FloatArray(def.count * 3)
            if (playing && pool != null) {
                System.arraycopy(pool.positions, 0, verts, 0, minOf(verts.size, pool.positions.size))
            } else if (!playing) {
                // Deterministic editor preview.
                val w = scene.worldOf(o)
                for (i in 0 until def.count) {
                    val seed = (i * 2654435761L and 0xffffffffL)
                    val ang = ((seed % 628) / 100f)
                    val phase = ((timeSec / def.lifetime) + (seed % 100) / 100f) % 1f
                    val spd = def.spread * (0.3f + ((seed shr 8) % 70) / 100f)
                    verts[i * 3] = w.position.x + cos(ang) * spd * phase
                    verts[i * 3 + 1] = w.position.y + (2f * phase + 0.5f * def.gravity * phase * phase * def.lifetime)
                    verts[i * 3 + 2] = w.position.z + sin(ang) * spd * phase
                }
            } else continue
            // Upload + draw points.
            val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0)
            val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0)
            GLES30.glBindVertexArray(vao[0]); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            val buf = java.nio.ByteBuffer.allocateDirect(verts.size * 4).order(java.nio.ByteOrder.nativeOrder())
            buf.asFloatBuffer().put(verts); buf.position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES30.GL_DYNAMIC_DRAW)
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
            GLES30.glUseProgram(progPoints)
            setMat(progPoints, "uMVP", vp)
            set3a(progPoints, "uColor", col[0], col[1], col[2])
            val ps = (def.size * (viewportH.coerceAtLeast(1).toFloat()) * 0.06f).coerceIn(2f, 64f)
            set1(progPoints, "uPointSize", ps)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, def.count)
            drawCalls++
            GLES30.glBindVertexArray(0)
            GLES30.glDeleteVertexArrays(1, vao, 0); GLES30.glDeleteBuffers(1, vbo, 0)
        }
    }

    companion object {
        /** Host sets this to (runtime?.particlePools ?: emptyMap()). */
        var poolsProvider: () -> Map<String, com.east.engine.engine.ParticlePool> = { emptyMap() }

        const val VERT_MAIN = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNormal;
layout(location=2) in vec2 aUv;
uniform mat4 uModel; uniform mat4 uMVP;
out vec3 vWorld; out vec3 vNormal; out vec2 vUv; out vec4 vLightPos;
uniform mat4 uLightVP;
void main(){
  vec4 wp = uModel * vec4(aPos,1.0);
  vWorld = wp.xyz;
  vNormal = normalize(mat3(uModel) * aNormal);
  vUv = aUv;
  vLightPos = uLightVP * wp;
  gl_Position = uMVP * vec4(aPos,1.0);
}
"""
        const val FRAG_MAIN = """#version 300 es
precision highp float;
in vec3 vWorld; in vec3 vNormal; in vec2 vUv; in vec4 vLightPos;
uniform vec3 uAlbedo; uniform vec3 uEmission; uniform float uMetallic; uniform float uRoughness;
uniform vec3 uCamPos; uniform vec3 uSunDir; uniform vec3 uSunColor; uniform float uSunIntensity;
uniform float uAmbient; uniform float uFogDensity; uniform vec3 uFogColor; uniform vec3 uSkyColor;
uniform vec3 uPointPos[4]; uniform vec3 uPointColor[4]; uniform float uPointRange[4]; uniform int uPointCount;
uniform vec3 uSpotDir[4]; uniform float uSpotCos[4]; uniform float uEnvIntensity;
uniform sampler2D uTexture; uniform float uUseTexture;
uniform sampler2D uNormalTex; uniform sampler2D uRoughTex; uniform sampler2D uMetalTex;
uniform float uUseNormal; uniform float uUseRough; uniform float uUseMetal;
uniform sampler2D uShadowMap; uniform float uShadowsOn;
out vec4 fragColor;
float shadowFactor(vec4 lp){
  if(uShadowsOn < 0.5) return 1.0;
  vec3 p = lp.xyz / lp.w;
  p = p * 0.5 + 0.5;
  if(p.z > 1.0) return 1.0;
  float bias = 0.0015;
  float s = 0.0;
  vec2 texel = 1.0 / vec2(textureSize(uShadowMap,0));
  for(int x=-1;x<=1;x++) for(int y=-1;y<=1;y++){
    float d = texture(uShadowMap, p.xy + vec2(x,y)*texel).r;
    s += (p.z - bias > d) ? 0.0 : 1.0;
  }
  return s / 9.0;
}
vec3 brdf(vec3 L, vec3 N, vec3 V, vec3 albedo, float metallic, float roughness, vec3 radiance){
  vec3 H = normalize(L + V);
  float NdotL = max(dot(N,L), 0.0);
  float NdotV = max(dot(N,V), 0.0);
  float NdotH = max(dot(N,H), 0.0);
  float HdotV = max(dot(H,V), 0.0);
  vec3 F0 = mix(vec3(0.04), albedo, metallic);
  float alpha = roughness*roughness;
  float alpha2 = alpha*alpha;
  float denom = NdotH*NdotH*(alpha2-1.0)+1.0;
  float D = alpha2 / (3.14159 * denom*denom);
  float k = roughness*roughness/2.0;
  float G = (NdotL/(NdotL*(1.0-k)+k)) * (NdotV/(NdotV*(1.0-k)+k));
  vec3 F = F0 + (1.0-F0)*pow(1.0-HdotV, 5.0);
  vec3 kD = (vec3(1.0)-F)*(1.0-metallic);
  vec3 spec = (D*G*F) / max(4.0*NdotV*NdotL, 0.001);
  return (kD*albedo/3.14159 + spec) * radiance * NdotL;
}
vec3 aces(vec3 x){ return clamp((x*(2.51*x+0.03))/(x*(2.43*x+0.59)+0.14), 0.0, 1.0); }
vec3 perturbNormal(vec3 N, vec3 pos, vec2 uv, vec3 mapN){
  vec3 q0 = dFdx(pos); vec3 q1 = dFdy(pos);
  vec2 st0 = dFdx(uv); vec2 st1 = dFdy(uv);
  vec3 S = normalize(q0 * st1.t - q1 * st0.t);
  vec3 T = normalize(-q0 * st1.s + q1 * st0.s);
  vec3 Nt = normalize(N);
  vec3 tangent = normalize(T - Nt * dot(Nt, T));
  vec3 bitan = normalize(cross(Nt, tangent));
  return normalize(tangent * mapN.x + bitan * mapN.y + Nt * mapN.z);
}
void main(){
  vec3 albedo = uAlbedo;
  if(uUseTexture > 0.5){ vec4 t = texture(uTexture, vUv); albedo *= t.rgb; }
  vec3 N = normalize(vNormal);
  if(uUseNormal > 0.5){ vec3 mapN = texture(uNormalTex, vUv).rgb * 2.0 - 1.0; N = perturbNormal(N, vWorld, vUv, mapN); }
  float roughnessF = uRoughness; if(uUseRough > 0.5) roughnessF *= texture(uRoughTex, vUv).g;
  float metallicF = uMetallic; if(uUseMetal > 0.5) metallicF *= texture(uMetalTex, vUv).b;
  vec3 V = normalize(uCamPos - vWorld);
  vec3 col = albedo * mix(uFogColor, uSkyColor, N.y*0.5+0.5) * uAmbient * 0.55;
  vec3 L = normalize(-uSunDir);
  float sh = shadowFactor(vLightPos);
  col += brdf(L, N, V, albedo, metallicF, roughnessF, uSunColor * uSunIntensity * sh);
  for(int i=0;i<4;i++){
    if(i >= uPointCount) break;
    vec3 toP = uPointPos[i] - vWorld;
    float dist = length(toP);
    float att = pow(clamp(1.0 - dist/uPointRange[i], 0.0, 1.0), 2.0);
    if(uSpotCos[i] > -1.5){
      float ca = dot(normalize(vWorld - uPointPos[i]), uSpotDir[i]);
      att *= smoothstep(uSpotCos[i], uSpotCos[i] + 0.08, ca);
    }
    col += brdf(normalize(toP), N, V, albedo, metallicF, roughnessF, uPointColor[i] * att * 6.0);
  }
  vec3 refl = reflect(-V, N);
  vec3 skyRef = mix(uFogColor, uSkyColor, clamp(refl.y*0.5+0.5, 0.0, 1.0));
  float fres = pow(1.0 - max(dot(N,V),0.0), 5.0);
  col += skyRef * uEnvIntensity * mix(vec3(0.08), albedo, metallicF) * (0.25 + 0.75*fres) * (1.0 - roughnessF*0.55) * 2.0;
  col += uEmission * albedo + uEmission;
  float distC = length(uCamPos - vWorld);
  float fogF = 1.0 - exp(-uFogDensity*uFogDensity*distC*distC*30.0);
  col = mix(col, uFogColor, clamp(fogF,0.0,1.0));
  col = aces(col * 1.15);
  col = pow(col, vec3(0.4545));
  fragColor = vec4(col, 1.0);
}
"""
        const val MAX_BONES = 64
        const val FRAG_CUSTOM = """#version 300 es
precision highp float;
in vec3 vWorld; in vec3 vNormal; in vec2 vUv; in vec4 vLightPos;
uniform vec3 uAlbedo; uniform vec3 uEmission; uniform float uMetallic; uniform float uRoughness;
uniform vec3 uCamPos; uniform vec3 uSunDir; uniform vec3 uSunColor; uniform float uSunIntensity;
uniform float uAmbient; uniform float uFogDensity; uniform vec3 uFogColor; uniform vec3 uSkyColor;
uniform vec3 uPointPos[4]; uniform vec3 uPointColor[4]; uniform float uPointRange[4]; uniform int uPointCount;
uniform vec3 uSpotDir[4]; uniform float uSpotCos[4]; uniform float uEnvIntensity;
uniform sampler2D uTexture; uniform float uUseTexture; uniform float uTime;
out vec4 fragColor;
vec3 aces(vec3 x){ return clamp((x*(2.51*x+0.03))/(x*(2.43*x+0.59)+0.14), 0.0, 1.0); }
void main(){
  vec3 albedo = uAlbedo;
  if(uUseTexture > 0.5){ albedo *= texture(uTexture, vUv).rgb; }
  vec3 N = normalize(vNormal);
  vec3 V = normalize(uCamPos - vWorld);
  vec2 uv = vUv;
  vec3 worldPos = vWorld;
  vec3 col = albedo * (0.25 + uAmbient * 0.45);
  // ---- Your GLSL: set `col` (linear HDR). Vars: albedo, N, V, uv, worldPos, uTime, uSunDir, uSunColor ----
  __EAST_USER_CODE__
  float distC = length(uCamPos - vWorld);
  float fogF = 1.0 - exp(-uFogDensity*uFogDensity*distC*distC*30.0);
  col = mix(col, uFogColor, clamp(fogF,0.0,1.0));
  col = aces(col * 1.15);
  col = pow(col, vec3(0.4545));
  fragColor = vec4(col, 1.0);
}
"""
        const val FRAG_UNLIT = """#version 300 es
precision highp float;
in vec3 vWorld; in vec3 vNormal; in vec2 vUv; in vec4 vLightPos;
uniform vec3 uAlbedo; uniform sampler2D uTexture; uniform float uUseTexture;
out vec4 fragColor;
void main(){
  vec3 c = uAlbedo;
  if(uUseTexture > 0.5) c *= texture(uTexture, vUv).rgb;
  fragColor = vec4(pow(c, vec3(0.4545)), 1.0);
}
"""
        const val VERT_BILLBOARD = """#version 300 es
layout(location=0) in vec2 aCorner;
layout(location=1) in vec3 iPos;
layout(location=2) in vec4 iCol;
layout(location=3) in float iSize;
uniform mat4 uVP; uniform vec3 uCamRight; uniform vec3 uCamUp;
out vec2 vUv; out vec4 vCol;
void main(){
  vec3 wp = iPos + (uCamRight * aCorner.x + uCamUp * aCorner.y) * iSize;
  vUv = aCorner + 0.5;
  vCol = iCol;
  gl_Position = uVP * vec4(wp, 1.0);
}
"""
        const val FRAG_BILLBOARD = """#version 300 es
precision highp float;
in vec2 vUv; in vec4 vCol;
out vec4 fragColor;
void main(){
  float d = length(vUv - vec2(0.5)) * 2.0;
  float a = vCol.a * smoothstep(1.0, 0.15, d);
  if(a < 0.004) discard;
  fragColor = vec4(vCol.rgb, a);
}
"""
        const val VERT_SKIN = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNormal;
layout(location=2) in vec2 aUv;
layout(location=3) in vec4 aJoint;
layout(location=4) in vec4 aWeight;
uniform mat4 uModel; uniform mat4 uMVP; uniform mat4 uLightVP;
uniform mat4 uBones[64];
out vec3 vWorld; out vec3 vNormal; out vec2 vUv; out vec4 vLightPos;
void main(){
  vec4 skP = vec4(0.0);
  vec3 skN = vec3(0.0);
  for(int i=0;i<4;i++){
    int j = int(aJoint[i] + 0.5);
    float w = aWeight[i];
    if(w > 0.001 && j >= 0 && j < 64){
      skP += w * (uBones[j] * vec4(aPos, 1.0));
      skN += w * (mat3(uBones[j]) * aNormal);
    }
  }
  vec4 wp = uModel * skP;
  vWorld = wp.xyz;
  vNormal = skN == vec3(0.0) ? vec3(0.0, 1.0, 0.0) : normalize(mat3(uModel) * skN);
  vUv = aUv;
  vLightPos = uLightVP * wp;
  gl_Position = uMVP * skP;
}
"""
        const val VERT_SKIN_DEPTH = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=3) in vec4 aJoint;
layout(location=4) in vec4 aWeight;
uniform mat4 uMVP;
uniform mat4 uBones[64];
void main(){
  vec4 skP = vec4(0.0);
  for(int i=0;i<4;i++){
    int j = int(aJoint[i] + 0.5);
    float w = aWeight[i];
    if(w > 0.001 && j >= 0 && j < 64) skP += w * (uBones[j] * vec4(aPos, 1.0));
  }
  gl_Position = uMVP * skP;
}
"""
        const val VERT_DEPTH = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uMVP;
void main(){ gl_Position = uMVP * vec4(aPos,1.0); }
"""
        const val FRAG_DEPTH = """#version 300 es
precision highp float;
out vec4 fragColor;
void main(){ fragColor = vec4(1.0); }
"""
        const val VERT_LINE = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uMVP;
void main(){ gl_Position = uMVP * vec4(aPos,1.0); }
"""
        const val FRAG_COLOR = """#version 300 es
precision highp float;
uniform vec3 uColor; uniform float uPointSize;
out vec4 fragColor;
void main(){ fragColor = vec4(uColor, 1.0); }
"""
        const val VERT_POINTS = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uMVP; uniform float uPointSize;
void main(){ gl_Position = uMVP * vec4(aPos,1.0); gl_PointSize = uPointSize; }
"""
        const val VERT_SKY = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uVP; uniform vec3 uCamPos;
out vec3 vDir;
void main(){
  vec4 p = vec4(aPos.xy, 0.999, 1.0);
  // Reconstruct view direction from inverse VP is costly; use clip position as direction proxy
  // refined in fragment via camera basis computed from VP rows is overkill — pass NDC.
  vDir = aPos;
  gl_Position = p;
}
"""
        const val FRAG_SKY = """#version 300 es
precision highp float;
in vec3 vDir;
uniform vec3 uTop; uniform vec3 uBottom; uniform vec3 uSunDir; uniform vec3 uSunColor;
out vec4 fragColor;
void main(){
  float h = clamp(vDir.y * 0.5 + 0.5, 0.0, 1.0);
  vec3 c = mix(uBottom, uTop, pow(h, 0.8));
  fragColor = vec4(pow(c, vec3(0.4545)), 1.0);
}
"""
    }
}
