package com.east.engine.model

import com.east.engine.math.Vec3

/**
 * EAST scene graph + component model.
 * Objects carry optional component bags (like the editor inspector shows).
 * Serializes to plain JSON (.east.json) — see [Project.toJson] / [Project.fromJson].
 */

enum class MeshShape { BOX, SPHERE, PLANE, CYLINDER, CONE, CAPSULE, CUSTOM }
enum class LightType { DIRECTIONAL, POINT, SPOT }
enum class BodyType { DYNAMIC, STATIC, KINEMATIC }
enum class ColliderType { BOX, SPHERE, CAPSULE, CIRCLE }
enum class ShaderKind { PBR, UNLIT, WIREFRAME, CUSTOM }

data class TransformDef(
    var position: Vec3 = Vec3(),
    var rotation: Vec3 = Vec3(), // euler degrees
    var scale: Vec3 = Vec3(1f, 1f, 1f)
)

data class MaterialDef(
    var color: String = "#8fb8dd",
    var metallic: Float = 0.1f,
    var roughness: Float = 0.65f,
    var emission: String = "#000000",
    var emissionIntensity: Float = 0f,
    var textureAssetId: String? = null,
    var shader: ShaderKind = ShaderKind.PBR,
    var envIntensity: Float = 0.6f,
    var customFragment: String = "",
    var normalAssetId: String? = null,     // tangent-space normal map (PBR)
    var roughnessAssetId: String? = null,  // G channel multiplies roughness
    var metallicAssetId: String? = null    // B channel multiplies metallic
)

data class SpriteDef(
    var color: String = "#2f7fe0",
    var pattern: String = "rect", // rect|circle|hero|enemy|coin|tile
    var textureAssetId: String? = null,
    var frameCount: Int = 4,
    var flipX: Boolean = false,
    var frameSpeed: Float = 6f
)

data class MeshDef(
    var shape: MeshShape = MeshShape.BOX,
    var material: MaterialDef = MaterialDef(),
    var meshAssetId: String? = null,
    var lodEnabled: Boolean = false,
    var lodDistance: Float = 25f
)

/** Sculptable heightfield terrain (centred at object origin, XZ plane). */
class TerrainDef(
    var width: Int = 24,
    var height: Int = 24,
    var cellSize: Float = 1f,
    val heights: MutableList<Float> = mutableListOf(),
    var material: MaterialDef = MaterialDef("#5d8a4e", roughness = 0.95f),
    var version: Int = 0
) {
    fun ensureHeights() { val need = width * height; while (heights.size < need) heights.add(0f); if (heights.size > need) heights.subList(need, heights.size).clear() }
    fun heightAt(ix: Int, iz: Int): Float { ensureHeights(); if (ix !in 0 until width || iz !in 0 until height) return 0f; return heights[iz * width + ix] }
    fun setHeight(ix: Int, iz: Int, v: Float) { ensureHeights(); if (ix in 0 until width && iz in 0 until height) heights[iz * width + ix] = v }
    /** Bilinear height at LOCAL coords (x right, z toward viewer), centred grid spans ±(w*cell/2). */
    fun heightAtLocal(x: Float, z: Float): Float {
        ensureHeights()
        val gx = (x / cellSize + width / 2f).coerceIn(0f, (width - 1).toFloat())
        val gz = (z / cellSize + height / 2f).coerceIn(0f, (height - 1).toFloat())
        val x0 = gx.toInt(); val z0 = gz.toInt()
        val x1 = minOf(x0 + 1, width - 1); val z1 = minOf(z0 + 1, height - 1)
        val fx = gx - x0; val fz = gz - z0
        val h00 = heightAt(x0, z0); val h10 = heightAt(x1, z0); val h01 = heightAt(x0, z1); val h11 = heightAt(x1, z1)
        return (h00 * (1 - fx) + h10 * fx) * (1 - fz) + (h01 * (1 - fx) + h11 * fx) * fz
    }
    /** Raise/lower around a cell with smooth falloff. Returns cells changed. */
    fun sculpt(cx: Int, cz: Int, radius: Int, delta: Float): Int {
        ensureHeights(); var changed = 0
        for (iz in (cz - radius)..(cz + radius)) for (ix in (cx - radius)..(cx + radius)) {
            if (ix !in 0 until width || iz !in 0 until height) continue
            val d = kotlin.math.sqrt(((ix - cx) * (ix - cx) + (iz - cz) * (iz - cz)).toFloat())
            if (d > radius + 0.001f) continue
            val fall = (1f - d / (radius + 1f)).coerceIn(0f, 1f)
            val idx = iz * width + ix
            heights[idx] = (heights[idx] + delta * fall).coerceIn(-2f, 8f)
            changed++
        }
        if (changed > 0) version++
        return changed
    }
    fun flatten() { ensureHeights(); for (i in heights.indices) heights[i] = 0f; version++ }
    fun randomHills(seed: Int = 42, maxH: Float = 2.5f) {
        ensureHeights(); val rnd = kotlin.random.Random(seed)
        for (iz in 0 until height) for (ix in 0 until width) {
            val dx = ix - width / 2f; val dz = iz - height / 2f
            val dist = kotlin.math.sqrt(dx * dx + dz * dz)
            val edge = (1f - (dist / (maxOf(width, height) / 2f)).coerceIn(0f, 1f))
            heights[iz * width + ix] = (rnd.nextFloat() * maxH * edge)
        }
        version++
    }
}

/** Built-in character controller: axis movement + grounded jump, applied by Runtime. */
/** Skeletal animation playback on a skinned mesh (glTF skin) or the built-in procedural rig. */
data class SkeletalDef(
    var rig: String = "",          // "" = use the MeshDef CUSTOM asset; "builtin" = procedural walk rig
    var clip: String = "",         // animation/clip name; "" = first clip
    var speed: Float = 1f,
    var playing: Boolean = true,
    var loop: Boolean = true,
    var blendDuration: Float = 0.25f, // crossfade seconds when the clip changes at runtime
    var time: Float = 0f,             // runtime playhead (not serialized)
    var fromClip: String = "",        // runtime crossfade source clip (not serialized)
    var fromTime: Float = 0f,         // runtime crossfade source playhead (not serialized)
    var blendLeft: Float = 0f,        // runtime crossfade countdown (not serialized)
    var blendTotal: Float = 0f        // runtime crossfade length (not serialized)
)

data class CharacterDef(
    var speed: Float = 4f,
    var jumpPower: Float = 9f,
    var enabled: Boolean = true
)

/** Distance joint between two objects (positional constraint by PhysicsWorld). */
data class JointDef(
    var id: String = newId("joint"),
    var aId: String = "",
    var bId: String = "",
    var restLength: Float = -1f, // <0 = measure at creation
    var stiffness: Float = 0.8f
)

/* ---------------- Visual scripting ---------------- */
class VNode(
    var id: String = newId("node"),
    var type: String = "PRINT",
    var x: Float = 20f,
    var y: Float = 20f,
    val params: MutableMap<String, String> = mutableMapOf()
)
data class VLink(var fromNode: String = "", var fromPort: String = "out", var toNode: String = "", var toPort: String = "in")
class VisualScriptDef(
    val nodes: MutableList<VNode> = mutableListOf(),
    val links: MutableList<VLink> = mutableListOf()
)

data class LightDef(
    var type: LightType = LightType.DIRECTIONAL,
    var color: String = "#ffffff",
    var intensity: Float = 2.0f,
    var range: Float = 12f,
    var angle: Float = 45f,
    var castShadow: Boolean = true
)

data class CameraDef(
    var fov: Float = 60f,
    var near: Float = 0.1f,
    var far: Float = 200f,
    var orthographic: Boolean = false,
    var isMain: Boolean = true
)

data class PhysicsDef(
    var bodyType: BodyType = BodyType.DYNAMIC,
    var collider: ColliderType = ColliderType.BOX,
    var size: Vec3 = Vec3(1f, 1f, 1f), // half extents for box; radius-ish for sphere/circle
    var mass: Float = 1f,
    var useGravity: Boolean = true,
    var gravityScale: Float = 1f,
    var restitution: Float = 0.25f,
    var friction: Float = 0.6f,
    var isTrigger: Boolean = false,
    var layer: Int = 0,
    var velocity: Vec3 = Vec3()
)

data class ScriptDef(var source: String = "", var enabled: Boolean = true)
data class AnimationDef(var clip: String = "spin", var speed: Float = 1f, var playing: Boolean = true) // spin|bob|pulse|walk
data class AudioDef(
    var freq: Float = 440f,
    var volume: Float = 0.5f,
    var spatial: Boolean = true,
    var autoPlay: Boolean = true,
    var wave: String = "sine" // sine|square|noise
)
data class NavDef(var waypoints: MutableList<Vec3> = mutableListOf(), var speed: Float = 2f, var loop: Boolean = true)
data class UiDef(
    var kind: String = "label", // label|button|panel
    var text: String = "",
    var fontSize: Int = 16,
    var color: String = "#ffffff",
    var bg: String = "#00000000"
)
data class ParticleDef(
    var count: Int = 60,
    var color: String = "#ffd75e",
    var size: Float = 0.1f,
    var lifetime: Float = 1.4f,
    var gravity: Float = -3f,
    var spread: Float = 2f,
    var emitting: Boolean = true
)
data class TilemapDef(
    var width: Int = 32,
    var height: Int = 16,
    var tileSize: Float = 1f,
    var tiles: MutableList<Int> = mutableListOf(),
    var palette: MutableList<String> = mutableListOf("#00000000", "#5b8c5a", "#7a5a34", "#8899aa"),
    var textureAssetId: String? = null,
    var tilePx: Int = 32
) {
    /** Columns in the source sheet image for a tile size in pixels. */
    fun sheetCols(bmpWidth: Int): Int = maxOf(1, bmpWidth / maxOf(1, tilePx))
    fun sheetRows(bmpHeight: Int): Int = maxOf(1, bmpHeight / maxOf(1, tilePx))
    fun sheetTileCount(bmpWidth: Int, bmpHeight: Int): Int = sheetCols(bmpWidth) * sheetRows(bmpHeight)
    fun ensureTiles() { if (tiles.size < width * height) tiles.addAll(List(width * height - tiles.size) { 0 }) }
    fun get(x: Int, y: Int): Int = if (x in 0 until width && y in 0 until height) tiles.getOrElse(y * width + x) { 0 } else 0
    fun set(x: Int, y: Int, v: Int) { ensureTiles(); if (x in 0 until width && y in 0 until height) tiles[y * width + x] = v }
}

class GameObject(
    var id: String = newId("obj"),
    var name: String = "Object",
    var parentId: String? = null,
    var active: Boolean = true,
    var transform: TransformDef = TransformDef(),
    var sprite: SpriteDef? = null,
    var mesh: MeshDef? = null,
    var light: LightDef? = null,
    var camera: CameraDef? = null,
    var physics: PhysicsDef? = null,
    var script: ScriptDef? = null,
    var animation: AnimationDef? = null,
    var audio: AudioDef? = null,
    var nav: NavDef? = null,
    var ui: UiDef? = null,
    var particles: ParticleDef? = null,
    var tilemap: TilemapDef? = null,
    var terrain: TerrainDef? = null,
    var character: CharacterDef? = null,
    var visualScript: VisualScriptDef? = null,
    var skeletal: SkeletalDef? = null,
    var animMachine: AnimMachineDef? = null
) {
    fun deepCopy(): GameObject {
        val c = GameObject(id, name, parentId, active,
            TransformDef(transform.position.copyMutable(), transform.rotation.copyMutable(), transform.scale.copyMutable()))
        c.sprite = sprite?.copy()
        mesh?.let { c.mesh = it.copy(material = it.material.copy()) }
        c.light = light?.copy(); c.camera = camera?.copy()
        physics?.let { c.physics = it.copy(size = it.size.copyMutable(), velocity = it.velocity.copyMutable()) }
        c.script = script?.copy(); c.animation = animation?.copy(); c.audio = audio?.copy()
        nav?.let { c.nav = it.copy(waypoints = it.waypoints.map { w -> w.copyMutable() }.toMutableList()) }
        c.ui = ui?.copy(); c.particles = particles?.copy()
        c.tilemap = tilemap?.let { TilemapDef(it.width, it.height, it.tileSize, it.tiles.toMutableList(), it.palette.toMutableList(), it.textureAssetId, it.tilePx) }
        skeletal?.let { c.skeletal = it.copy(time = 0f, fromClip = "", fromTime = 0f, blendLeft = 0f, blendTotal = 0f) }
        animMachine?.let { m ->
            val nm = AnimMachineDef()
            m.states.forEach { nm.states.add(it.copy()) }
            m.transitions.forEach { nm.transitions.add(it.copy()) }
            nm.params.putAll(m.params); nm.entryState = m.entryState
            c.animMachine = nm
        }
        terrain?.let { val t = TerrainDef(it.width, it.height, it.cellSize, it.heights.toMutableList(), it.material.copy(), it.version); c.terrain = t }
        c.character = character?.copy()
        visualScript?.let { vs ->
            val nv = VisualScriptDef()
            vs.nodes.forEach { n -> nv.nodes.add(VNode(n.id, n.type, n.x, n.y, n.params.toMutableMap())) }
            vs.links.forEach { l -> nv.links.add(VLink(l.fromNode, l.fromPort, l.toNode, l.toPort)) }
            c.visualScript = nv
        }
        return c
    }
    fun hasVisibleGeometry(): Boolean = mesh != null || sprite != null || tilemap != null || particles != null || terrain != null || skeletal != null
}

data class SceneSettings(
    var gravity: Float = -18f,
    var skyTop: String = "#1b3a5c",
    var skyBottom: String = "#7fb2d9",
    var fogDensity: Float = 0.012f,
    var ambient: Float = 0.55f,
    var showGrid: Boolean = true,
    var showColliders: Boolean = false
)

class Scene(var name: String = "Scene1", val objects: MutableList<GameObject> = mutableListOf(), var settings: SceneSettings = SceneSettings(), val joints: MutableList<JointDef> = mutableListOf()) {
    fun find(id: String): GameObject? = objects.firstOrNull { it.id == id }
    fun findByName(name: String): GameObject? = objects.firstOrNull { it.name == name }
    fun childrenOf(id: String): List<GameObject> = objects.filter { it.parentId == id }
    fun roots(): List<GameObject> = objects.filter { it.parentId == null || find(it.parentId!!) == null }

    /** World transform composed through parents (translation + euler sum, scale product). */
    fun worldOf(obj: GameObject): TransformDef {
        var p = obj.transform.position.copyMutable()
        var r = obj.transform.rotation.copyMutable()
        var s = obj.transform.scale.copyMutable()
        val seen = HashSet<String>()
        var cur = obj.parentId?.let { find(it) }
        while (cur != null && seen.add(cur.id)) {
            p += cur.transform.position; r += cur.transform.rotation
            s = Vec3(s.x * cur.transform.scale.x, s.y * cur.transform.scale.y, s.z * cur.transform.scale.z)
            cur = cur.parentId?.let { find(it) }
        }
        return TransformDef(p, r, s)
    }

    fun deleteWithChildren(id: String) {
        val kill = HashSet<String>(listOf(id))
        var grew = true
        while (grew) {
            grew = false
            for (o in objects) if (o.parentId != null && kill.contains(o.parentId) && !kill.contains(o.id)) { kill.add(o.id); grew = true }
        }
        objects.removeAll { kill.contains(it.id) }
    }

    fun duplicate(id: String): GameObject? {
        val src = find(id) ?: return null
        val subtree = mutableListOf<GameObject>()
        fun walk(o: GameObject) { subtree.add(o); childrenOf(o.id).forEach(::walk) }
        walk(src)
        val idMap = HashMap<String, String>()
        val clones = subtree.map { o ->
            val c = o.deepCopy()
            idMap[o.id] = newId("obj")
            c.id = idMap.getValue(o.id)
            if (o === src) { c.name = o.name + " Copy"; c.transform.position += Vec3(0.6f, 0f, 0f) }
            c
        }
        clones.forEach { c -> c.parentId = c.parentId?.let { idMap[it] ?: it } }
        // Root of the clone keeps the original parent.
        clones.firstOrNull()?.parentId = src.parentId
        objects.addAll(clones)
        return clones.firstOrNull()
    }
}

data class ProjectSettings(
    var appName: String = "My East Game",
    var packageId: String = "com.example.eastgame",
    var versionName: String = "1.0",
    var versionCode: Int = 1,
    var orientation: String = "landscape", // landscape|portrait|sensor
    var quality: String = "medium",        // low|medium|high
    var splashColor: String = "#0d1622"
)

data class PrefabDef(var id: String = newId("prefab"), var name: String = "", var objectJson: String = "")

data class AssetDef(
    var id: String = newId("asset"),
    var name: String = "",
    var kind: String = "texture", // texture|script|mesh|material|audio
    var dataUrl: String? = null,  // base64 data URL for textures
    var text: String? = null      // script source / OBJ text
)

class Project(
    var name: String = "My East Game",
    val scenes: MutableList<Scene> = mutableListOf(),
    var activeScene: Int = 0,
    var settings: ProjectSettings = ProjectSettings(),
    val prefabs: MutableList<PrefabDef> = mutableListOf(),
    val assets: MutableList<AssetDef> = mutableListOf()
) {
    val active: Scene get() = scenes.getOrElse(activeScene) { scenes.first() }
    fun toJson(): String = Json.write(toMap())
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "format" to "east-project", "version" to 1, "name" to name,
        "activeScene" to activeScene,
        "settings" to settingsToMap(settings),
        "scenes" to scenes.map { sceneToMap(it) },
        "prefabs" to prefabs.map { linkedMapOf<String, Any?>("id" to it.id, "name" to it.name, "objectJson" to it.objectJson) },
        "assets" to assets.map {
            linkedMapOf<String, Any?>("id" to it.id, "name" to it.name, "kind" to it.kind, "dataUrl" to it.dataUrl, "text" to it.text)
        }
    )
    companion object {
        fun fromJson(text: String): Project {
            val root = Json.parse(text).asMap()
            if (root["format"].asString() != "east-project") throw IllegalArgumentException("Not an EAST project file")
            val p = Project(root["name"].asString("My East Game"))
            p.activeScene = root["activeScene"].asInt(0)
            root["settings"].asMap().let { s ->
                if (s.isNotEmpty()) p.settings = settingsFromMap(s)
            }
            root["scenes"].asList().forEach { p.scenes.add(sceneFromMap(it.asMap())) }
            if (p.scenes.isEmpty()) throw IllegalArgumentException("Project has no scenes")
            root["prefabs"].asList().forEach {
                val m = it.asMap(); p.prefabs.add(PrefabDef(m["id"].asString(newId("prefab")), m["name"].asString("Prefab"), m["objectJson"].asString()))
            }
            root["assets"].asList().forEach {
                val m = it.asMap()
                p.assets.add(AssetDef(m["id"].asString(newId("asset")), m["name"].asString("asset"), m["kind"].asString("texture"),
                    m["dataUrl"] as? String, m["text"] as? String))
            }
            return p
        }
    }
}

private var idCounter = 1
@Synchronized fun newId(prefix: String): String =
    prefix + "_" + System.currentTimeMillis().toString(36) + "_" + (idCounter++).toString(36) + "_" + (Math.random() * 1e6).toInt().toString(36)

fun defaultMaterial(color: String = "#8fb8dd") = MaterialDef(color = color)
fun defaultPhysics(o: PhysicsDef.() -> Unit = {}): PhysicsDef = PhysicsDef().apply(o)

/* ---------- Map (JSON) codecs ---------- */
fun vecToMap(v: Vec3): Map<String, Any?> = linkedMapOf("x" to v.x.toDouble(), "y" to v.y.toDouble(), "z" to v.z.toDouble())
fun vecFromMap(m: Map<String, Any?>): Vec3 = Vec3(m["x"].asFloat(), m["y"].asFloat(), m["z"].asFloat())

fun materialToMap(m: MaterialDef): Map<String, Any?> = linkedMapOf(
    "color" to m.color, "metallic" to m.metallic.toDouble(), "roughness" to m.roughness.toDouble(),
    "emission" to m.emission, "emissionIntensity" to m.emissionIntensity.toDouble(),
    "textureAssetId" to m.textureAssetId, "shader" to m.shader.name,
    "envIntensity" to m.envIntensity.toDouble(), "customFragment" to m.customFragment,
    "normalAssetId" to m.normalAssetId, "roughnessAssetId" to m.roughnessAssetId, "metallicAssetId" to m.metallicAssetId
)
fun materialFromMap(m: Map<String, Any?>) = MaterialDef(
    color = m["color"].asString("#8fb8dd"), metallic = m["metallic"].asFloat(0.1f), roughness = m["roughness"].asFloat(0.65f),
    emission = m["emission"].asString("#000000"), emissionIntensity = m["emissionIntensity"].asFloat(),
    textureAssetId = m["textureAssetId"] as? String,
    shader = runCatching { ShaderKind.valueOf(m["shader"].asString("PBR")) }.getOrDefault(ShaderKind.PBR),
    envIntensity = m["envIntensity"].asFloat(0.6f),
    customFragment = m["customFragment"].asString(),
    normalAssetId = (m["normalAssetId"] as? String)?.ifEmpty { null },
    roughnessAssetId = (m["roughnessAssetId"] as? String)?.ifEmpty { null },
    metallicAssetId = (m["metallicAssetId"] as? String)?.ifEmpty { null }
)

fun objectToMap(o: GameObject): Map<String, Any?> {
    val m = linkedMapOf<String, Any?>(
        "id" to o.id, "name" to o.name, "parentId" to o.parentId, "active" to o.active,
        "transform" to linkedMapOf("position" to vecToMap(o.transform.position), "rotation" to vecToMap(o.transform.rotation), "scale" to vecToMap(o.transform.scale))
    )
    o.sprite?.let { m["sprite"] = linkedMapOf("color" to it.color, "pattern" to it.pattern, "textureAssetId" to it.textureAssetId, "frameCount" to it.frameCount, "flipX" to it.flipX, "frameSpeed" to it.frameSpeed.toDouble()) }
    o.mesh?.let { m["mesh"] = linkedMapOf("shape" to it.shape.name, "material" to materialToMap(it.material), "meshAssetId" to it.meshAssetId) }
    o.light?.let { m["light"] = linkedMapOf("type" to it.type.name, "color" to it.color, "intensity" to it.intensity.toDouble(), "range" to it.range.toDouble(), "angle" to it.angle.toDouble(), "castShadow" to it.castShadow) }
    o.camera?.let { m["camera"] = linkedMapOf("fov" to it.fov.toDouble(), "near" to it.near.toDouble(), "far" to it.far.toDouble(), "orthographic" to it.orthographic, "isMain" to it.isMain) }
    o.physics?.let { m["physics"] = linkedMapOf("bodyType" to it.bodyType.name, "collider" to it.collider.name, "size" to vecToMap(it.size), "mass" to it.mass.toDouble(), "useGravity" to it.useGravity, "gravityScale" to it.gravityScale.toDouble(), "restitution" to it.restitution.toDouble(), "friction" to it.friction.toDouble(), "isTrigger" to it.isTrigger, "layer" to it.layer, "velocity" to vecToMap(it.velocity)) }
    o.script?.let { m["script"] = linkedMapOf("source" to it.source, "enabled" to it.enabled) }
    o.animation?.let { m["animation"] = linkedMapOf("clip" to it.clip, "speed" to it.speed.toDouble(), "playing" to it.playing) }
    o.audio?.let { m["audio"] = linkedMapOf("freq" to it.freq.toDouble(), "volume" to it.volume.toDouble(), "spatial" to it.spatial, "autoPlay" to it.autoPlay, "wave" to it.wave) }
    o.nav?.let { m["nav"] = linkedMapOf("waypoints" to it.waypoints.map { w -> vecToMap(w) }, "speed" to it.speed.toDouble(), "loop" to it.loop) }
    o.ui?.let { m["ui"] = linkedMapOf("kind" to it.kind, "text" to it.text, "fontSize" to it.fontSize, "color" to it.color, "bg" to it.bg) }
    o.particles?.let { m["particles"] = linkedMapOf("count" to it.count, "color" to it.color, "size" to it.size.toDouble(), "lifetime" to it.lifetime.toDouble(), "gravity" to it.gravity.toDouble(), "spread" to it.spread.toDouble(), "emitting" to it.emitting) }
    o.tilemap?.let { m["tilemap"] = linkedMapOf("width" to it.width, "height" to it.height, "tileSize" to it.tileSize.toDouble(), "tiles" to it.tiles.map { t -> t.toDouble() }, "palette" to it.palette, "tilePx" to it.tilePx, "textureAssetId" to (it.textureAssetId ?: "")) }
    o.terrain?.let { m["terrain"] = linkedMapOf("width" to it.width, "height" to it.height, "cellSize" to it.cellSize.toDouble(), "heights" to it.heights.map { h -> h.toDouble() }, "material" to materialToMap(it.material), "version" to it.version) }
    o.skeletal?.let { m["skeletal"] = linkedMapOf("rig" to it.rig, "clip" to it.clip, "speed" to it.speed.toDouble(), "playing" to it.playing, "loop" to it.loop, "blendDuration" to it.blendDuration.toDouble()) }
    o.animMachine?.let { am ->
        m["animMachine"] = linkedMapOf(
            "entry" to am.entryState,
            "states" to am.states.map { linkedMapOf("name" to it.name, "clip" to it.clip, "speed" to it.speed.toDouble(), "loop" to it.loop) },
            "transitions" to am.transitions.map { linkedMapOf("from" to it.from, "to" to it.to, "duration" to it.duration.toDouble(), "hasExitTime" to it.hasExitTime, "exitTime" to it.exitTime.toDouble(), "hasCondition" to it.hasCondition, "param" to it.param, "op" to it.op, "value" to it.value.toDouble()) },
            "params" to am.params.mapValues { it.value.toDouble() }
        )
    }
    o.character?.let { m["character"] = linkedMapOf("speed" to it.speed.toDouble(), "jumpPower" to it.jumpPower.toDouble(), "enabled" to it.enabled) }
    o.visualScript?.let { vs -> m["visualScript"] = linkedMapOf(
        "nodes" to vs.nodes.map { n -> linkedMapOf<String, Any?>("id" to n.id, "type" to n.type, "x" to n.x.toDouble(), "y" to n.y.toDouble(), "params" to n.params) },
        "links" to vs.links.map { l -> linkedMapOf<String, Any?>("fromNode" to l.fromNode, "fromPort" to l.fromPort, "toNode" to l.toNode, "toPort" to l.toPort) }
    ) }
    return m
}

fun objectFromMap(m: Map<String, Any?>): GameObject {
    val o = GameObject(
        id = m["id"].asString(newId("obj")), name = m["name"].asString("Object"),
        parentId = m["parentId"] as? String, active = m["active"].asBool(true)
    )
    m["transform"].asMap().let { t ->
        if (t.isNotEmpty()) o.transform = TransformDef(
            vecFromMap(t["position"].asMap()), vecFromMap(t["rotation"].asMap()),
            vecFromMap(t["scale"].asMap()).let { if (it.x == 0f && it.y == 0f && it.z == 0f) Vec3(1f, 1f, 1f) else it }
        )
    }
    m["sprite"].asMap().let { if (it.isNotEmpty()) o.sprite = SpriteDef(it["color"].asString(), it["pattern"].asString("rect"), it["textureAssetId"] as? String, it["frameCount"].asInt(4), it["flipX"].asBool(), it["frameSpeed"].asFloat(6f)) }
    m["mesh"].asMap().let { if (it.isNotEmpty()) o.mesh = MeshDef(runCatching { MeshShape.valueOf(it["shape"].asString("BOX")) }.getOrDefault(MeshShape.BOX), materialFromMap(it["material"].asMap()), it["meshAssetId"] as? String, it["lodEnabled"].asBool(), it["lodDistance"].asFloat(25f)) }
    m["light"].asMap().let { if (it.isNotEmpty()) o.light = LightDef(runCatching { LightType.valueOf(it["type"].asString("DIRECTIONAL")) }.getOrDefault(LightType.DIRECTIONAL), it["color"].asString(), it["intensity"].asFloat(2f), it["range"].asFloat(12f), it["angle"].asFloat(45f), it["castShadow"].asBool(true)) }
    m["camera"].asMap().let { if (it.isNotEmpty()) o.camera = CameraDef(it["fov"].asFloat(60f), it["near"].asFloat(0.1f), it["far"].asFloat(200f), it["orthographic"].asBool(), it["isMain"].asBool(true)) }
    m["physics"].asMap().let { if (it.isNotEmpty()) o.physics = PhysicsDef(
        bodyType = runCatching { BodyType.valueOf(it["bodyType"].asString("DYNAMIC")) }.getOrDefault(BodyType.DYNAMIC),
        collider = runCatching { ColliderType.valueOf(it["collider"].asString("BOX")) }.getOrDefault(ColliderType.BOX),
        size = vecFromMap(it["size"].asMap()).let { v -> if (v.x == 0f && v.y == 0f && v.z == 0f) Vec3(0.5f, 0.5f, 0.5f) else v },
        mass = it["mass"].asFloat(1f), useGravity = it["useGravity"].asBool(true), gravityScale = it["gravityScale"].asFloat(1f),
        restitution = it["restitution"].asFloat(0.25f), friction = it["friction"].asFloat(0.6f),
        isTrigger = it["isTrigger"].asBool(), layer = it["layer"].asInt(),
        velocity = vecFromMap(it["velocity"].asMap())
    ) }
    m["script"].asMap().let { if (it.isNotEmpty()) o.script = ScriptDef(it["source"].asString(), it["enabled"].asBool(true)) }
    m["animation"].asMap().let { if (it.isNotEmpty()) o.animation = AnimationDef(it["clip"].asString("spin"), it["speed"].asFloat(1f), it["playing"].asBool(true)) }
    m["audio"].asMap().let { if (it.isNotEmpty()) o.audio = AudioDef(it["freq"].asFloat(440f), it["volume"].asFloat(0.5f), it["spatial"].asBool(true), it["autoPlay"].asBool(true), it["wave"].asString("sine")) }
    m["nav"].asMap().let { if (it.isNotEmpty()) o.nav = NavDef(it["waypoints"].asList().map { w -> vecFromMap(w.asMap()) }.toMutableList(), it["speed"].asFloat(2f), it["loop"].asBool(true)) }
    m["ui"].asMap().let { if (it.isNotEmpty()) o.ui = UiDef(it["kind"].asString("label"), it["text"].asString(), it["fontSize"].asInt(16), it["color"].asString(), it["bg"].asString("#00000000")) }
    m["particles"].asMap().let { if (it.isNotEmpty()) o.particles = ParticleDef(it["count"].asInt(60), it["color"].asString(), it["size"].asFloat(0.1f), it["lifetime"].asFloat(1.4f), it["gravity"].asFloat(-3f), it["spread"].asFloat(2f), it["emitting"].asBool(true)) }
    m["tilemap"].asMap().let { if (it.isNotEmpty()) o.tilemap = TilemapDef(it["width"].asInt(32), it["height"].asInt(16), it["tileSize"].asFloat(1f),
        it["tiles"].asList().map { t -> t.asInt() }.toMutableList(), it["palette"].asList().map { c -> c.asString() }.toMutableList().also { if (it.isEmpty()) it.add("#00000000") },
        textureAssetId = it["textureAssetId"].asString("").ifEmpty { null }, tilePx = maxOf(1, it["tilePx"].asInt(32))) }
    m["terrain"].asMap().let { if (it.isNotEmpty()) { val t = TerrainDef(it["width"].asInt(24), it["height"].asInt(24), it["cellSize"].asFloat(1f),
        it["heights"].asList().map { h -> h.asFloat() }.toMutableList(), materialFromMap(it["material"].asMap()), it["version"].asInt(0)); t.ensureHeights(); o.terrain = t } }
    m["character"].asMap().let { if (it.isNotEmpty()) o.character = CharacterDef(it["speed"].asFloat(4f), it["jumpPower"].asFloat(9f), it["enabled"].asBool(true)) }
    m["skeletal"].asMap().let { if (it.isNotEmpty()) o.skeletal = SkeletalDef(it["rig"].asString(""), it["clip"].asString(""), it["speed"].asFloat(1f), it["playing"].asBool(true), it["loop"].asBool(true), it["blendDuration"].asFloat(0.25f)) }
    m["animMachine"].asMap().let { if (it.isNotEmpty()) {
        val am = AnimMachineDef()
        am.entryState = it["entry"].asString("")
        it["states"].asList().forEach { st -> st.asMap().let { sm -> am.states.add(AnimStateDef(sm["name"].asString(), sm["clip"].asString(), sm["speed"].asFloat(1f), sm["loop"].asBool(true))) } }
        it["transitions"].asList().forEach { tr -> tr.asMap().let { tm -> am.transitions.add(AnimTransitionDef(tm["from"].asString(), tm["to"].asString(), tm["duration"].asFloat(0.25f), tm["hasExitTime"].asBool(false), tm["exitTime"].asFloat(0.85f), tm["hasCondition"].asBool(false), tm["param"].asString(""), tm["op"].asString(">"), tm["value"].asFloat(0f))) } }
        it["params"].asMap().forEach { (k, v) -> am.params[k] = v.asFloat() }
        if (am.entryState.isEmpty()) am.entryState = am.states.firstOrNull()?.name ?: ""
        o.animMachine = am
    } }
    m["visualScript"].asMap().let { if (it.isNotEmpty()) {
        val vs = VisualScriptDef()
        it["nodes"].asList().forEach { n ->
            val nm = n.asMap(); val node = VNode(nm["id"].asString(newId("node")), nm["type"].asString("PRINT"), nm["x"].asFloat(20f), nm["y"].asFloat(20f))
            nm["params"].asMap().forEach { (k, v) -> node.params[k] = v.asString() }
            vs.nodes.add(node)
        }
        it["links"].asList().forEach { l -> val lm = l.asMap(); vs.links.add(VLink(lm["fromNode"].asString(), lm["fromPort"].asString("out"), lm["toNode"].asString(), lm["toPort"].asString("in"))) }
        o.visualScript = vs
    } }
    return o
}

fun settingsToMap(s: ProjectSettings): Map<String, Any?> = linkedMapOf(
    "appName" to s.appName, "packageId" to s.packageId, "versionName" to s.versionName, "versionCode" to s.versionCode,
    "orientation" to s.orientation, "quality" to s.quality, "splashColor" to s.splashColor
)
fun settingsFromMap(m: Map<String, Any?>) = ProjectSettings(
    m["appName"].asString(), m["packageId"].asString("com.example.eastgame"), m["versionName"].asString("1.0"),
    m["versionCode"].asInt(1), m["orientation"].asString("landscape"), m["quality"].asString("medium"), m["splashColor"].asString("#0d1622")
)

fun sceneSettingsToMap(s: SceneSettings): Map<String, Any?> = linkedMapOf(
    "gravity" to s.gravity.toDouble(), "skyTop" to s.skyTop, "skyBottom" to s.skyBottom,
    "fogDensity" to s.fogDensity.toDouble(), "ambient" to s.ambient.toDouble(),
    "showGrid" to s.showGrid, "showColliders" to s.showColliders
)
fun sceneSettingsFromMap(m: Map<String, Any?>) = SceneSettings(
    m["gravity"].asFloat(-18f), m["skyTop"].asString("#1b3a5c"), m["skyBottom"].asString("#7fb2d9"),
    m["fogDensity"].asFloat(0.012f), m["ambient"].asFloat(0.55f), m["showGrid"].asBool(true), m["showColliders"].asBool()
)

fun sceneToMap(s: Scene): Map<String, Any?> = linkedMapOf(
    "name" to s.name, "settings" to sceneSettingsToMap(s.settings), "objects" to s.objects.map { objectToMap(it) },
    "joints" to s.joints.map { linkedMapOf<String, Any?>("id" to it.id, "aId" to it.aId, "bId" to it.bId, "restLength" to it.restLength.toDouble(), "stiffness" to it.stiffness.toDouble()) }
)
fun sceneFromMap(m: Map<String, Any?>): Scene {
    val s = Scene(m["name"].asString("Scene"))
    m["settings"].asMap().let { if (it.isNotEmpty()) s.settings = sceneSettingsFromMap(it) }
    m["objects"].asList().forEach { s.objects.add(objectFromMap(it.asMap())) }
    m["joints"].asList().forEach { val jm = it.asMap(); s.joints.add(JointDef(jm["id"].asString(newId("joint")), jm["aId"].asString(), jm["bId"].asString(), jm["restLength"].asFloat(-1f), jm["stiffness"].asFloat(0.8f))) }
    return s
}
