package com.east.engine.engine

import com.east.engine.audio.AudioEngine
import com.east.engine.lua.LuaRuntime
import com.east.engine.lua.StorageStore
import com.east.engine.lua.eastLoadStorage
import com.east.engine.lua.eastSaveStorage
import com.east.engine.render.MeshFactory
import java.io.File
import com.east.engine.math.Vec3
import com.east.engine.model.AnimMachineEvaluator
import com.east.engine.model.GameObject
import com.east.engine.model.Project
import com.east.engine.model.Scene
import com.east.engine.model.VAction
import com.east.engine.model.VContext
import com.east.engine.model.VisualScriptEngine
import com.east.engine.model.objectFromMap
import com.east.engine.model.objectToMap
import com.east.engine.physics.PhysicsWorld
import com.east.engine.physics.findPath
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/** CPU particle pool for one emitter object (shared by the 2D canvas and 3D GL renderers). */
class ParticlePool(val count: Int) {
    val positions = FloatArray(count * 3)
    val velocities = FloatArray(count * 3)
    val ages = FloatArray(count)
    val lifes = FloatArray(count)
    fun respawn(i: Int, ox: Float, oy: Float, oz: Float, spread: Float, lifetime: Float, is2D: Boolean) {
        val ang = Random.nextFloat() * 2f * Math.PI.toFloat()
        val spd = spread * (0.25f + Random.nextFloat() * 0.75f)
        positions[i * 3] = ox; positions[i * 3 + 1] = oy; positions[i * 3 + 2] = oz
        if (is2D) {
            velocities[i * 3] = kotlin.math.cos(ang) * spd * 0.6f
            velocities[i * 3 + 1] = abs(kotlin.math.sin(ang)) * spd + 1.5f
            velocities[i * 3 + 2] = 0f
        } else {
            velocities[i * 3] = kotlin.math.cos(ang) * spd
            velocities[i * 3 + 1] = 2f + Random.nextFloat() * 3f
            velocities[i * 3 + 2] = kotlin.math.sin(ang) * spd
        }
        ages[i] = 0f
        lifes[i] = lifetime * (0.6f + Random.nextFloat() * 0.7f)
    }
}

/**
 * Play-mode coordinator used by both the Editor and the standalone Player:
 * Lua Update -> navigation -> animation -> physics substeps -> collision events -> Lua,
 * plus particles and spatial audio. Editor snapshots the scene on Play and restores on Stop.
 */
class Runtime(
    val project: Project,
    val audio: AudioEngine = AudioEngine(),
    val onLog: (level: String, msg: String) -> Unit = { _, _ -> },
    val onSceneLoad: (String) -> Unit = {},
    val storageFile: File? = null
) {
    /** Lua Storage backing store (mirrors the bridge map to [storageFile]). */
    val storage: StorageStore = StorageStore()
    private val skeletalDurations = HashMap<String, Float>()
    private val skeletalClipDurations = HashMap<String, Map<String, Float>>()
    val animEvaluators = HashMap<String, AnimMachineEvaluator>()
    private val luaErrSeen = HashMap<String, String>()
    private fun logLuaError(objId: String, objName: String, msg: String) {
        if (luaErrSeen[objId] == msg) return
        luaErrSeen[objId] = msg
        onLog("error", "[$objName] $msg")
    }
    var playing = false; var paused = false
    var time = 0f
    var axisH = 0f; var axisV = 0f
    var keysCsv = ""
    var cameraPos: () -> Vec3 = { Vec3(0f, 5f, 10f) }
    var is2DScene: () -> Boolean = { false }

    var physics = PhysicsWorld(project.active, project.active.settings.gravity)
    val luaStates = HashMap<String, LuaRuntime>()
    val vsEngines = HashMap<String, VisualScriptEngine>()
    val particlePools = HashMap<String, ParticlePool>()
    private val navIndex = HashMap<String, Int>()
    private val animBase = HashMap<String, Vec3>()
    private val animBaseScale = HashMap<String, Vec3>()
    private var snapshot: List<GameObject> = emptyList()
    private var startedLua = false
    var physicsStepCount = 0

    val scene: Scene get() = project.active

    fun is2D(): Boolean {
        if (is2DSceneOverride != null) return is2DSceneOverride!!
        return is2DScene()
    }
    var is2DSceneOverride: Boolean? = null

    fun detect2D(s: Scene = scene): Boolean {
        if (s.objects.any { it.tilemap != null || it.sprite != null }) return true
        val cam = s.objects.firstOrNull { it.camera?.isMain == true }
        return cam?.camera?.orthographic == true
    }

    fun start() {
        if (playing) return
        is2DSceneOverride = detect2D()
        snapshot = scene.objects.map { objectFromMap(objectToMap(it)) }
        physics = PhysicsWorld(scene, scene.settings.gravity)
        // Persistent storage: load file -> bridge map before any script runs.
        if (storageFile != null) {
            val loaded = eastLoadStorage(storageFile)
            storage.map.clear(); storage.map.putAll(loaded.map)
        }
        // Resolve skeletal clip durations (also surfaces import errors early).
        skeletalDurations.clear()
        for (o in scene.objects) {
            val sk = o.skeletal ?: continue
            try {
                val bundle = MeshFactory.resolveSkeletal(o, project)
                if (bundle == null) { onLog("error", "[${o.name}] Skeletal: no skinned mesh asset (set Mesh to a .glb/.gltf with a skin, or use the built-in rig)"); continue }
                val clip = bundle.second.firstOrNull { it.name == sk.clip } ?: bundle.second.firstOrNull()
                if (clip == null) { onLog("error", "[${o.name}] Skeletal: asset has no animation clips"); continue }
                if (sk.clip.isEmpty()) sk.clip = clip.name
                skeletalDurations[o.id] = clip.duration
                skeletalClipDurations[o.id] = bundle.second.associate { it.name to it.duration }
                sk.time = 0f
            } catch (e: Exception) {
                onLog("error", "[${o.name}] Skeletal import failed: ${e.message}")
            }
        }
        // Animation state machines (entry state drives the Skeletal clip).
        animEvaluators.clear()
        for (o in scene.objects) {
            val am = o.animMachine ?: continue
            val ev = AnimMachineEvaluator(am)
            animEvaluators[o.id] = ev
            val sk = o.skeletal
            if (sk == null) {
                onLog("error", "[${o.name}] AnimMachine requires a Skeletal Animation component")
            } else {
                ev.currentState()?.let { st ->
                    sk.clip = st.clip; sk.speed = st.speed; sk.loop = st.loop; sk.time = 0f
                    sk.fromClip = ""; sk.blendLeft = 0f; sk.blendTotal = 0f
                }
            }
        }
        luaStates.clear(); vsEngines.clear(); particlePools.clear(); navIndex.clear(); animBase.clear(); animBaseScale.clear(); luaErrSeen.clear()
        startedLua = false
        time = 0f; paused = false; playing = true
        // Lua states for scripted objects.
        for (o in scene.objects) {
            o.script?.let { script ->
                if (!script.enabled) return@let
                if (script.source.isBlank()) return@let
                val rt = LuaRuntime(o.name)
                if (!rt.loaded) { onLog("error", "Lua VM failed for ${o.name}"); return@let }
                if (!rt.load(script.source)) onLog("error", "[${o.name}] ${rt.lastError}")
                luaStates[o.id] = rt
                animBase[o.id] = o.transform.position.copyMutable()
                animBaseScale[o.id] = o.transform.scale.copyMutable()
            }
            o.visualScript?.let { vs ->
                if (vs.nodes.isNotEmpty()) vsEngines[o.id] = VisualScriptEngine(vs)
            }
            o.particles?.let { def ->
                val pool = ParticlePool(def.count)
                for (i in 0 until def.count) { pool.respawn(i, o.transform.position.x, o.transform.position.y, o.transform.position.z, def.spread, def.lifetime, is2D()); pool.ages[i] = Random.nextFloat() * def.lifetime }
                particlePools[o.id] = pool
            }
            o.audio?.let { def -> if (def.autoPlay) audio.startLoop(o.id, def.freq, def.wave, def.volume) }
        }
        for ((_, rt) in luaStates) if (!rt.start()) onLog("error", "[${rt.objectName}] ${rt.lastError}")
        for (o in scene.objects.toList()) {
            val eng = vsEngines[o.id] ?: continue
            applyVActions(o, eng.trigger("EV_START", vContext(o, twoD = is2D())), dt = 0.016f)
        }
        startedLua = true
        onLog("info", "▶ Play started (${if (is2D()) "2D" else "3D"} scene '${scene.name}')")
    }

    fun stop(restore: Boolean = true) {
        if (!playing) return
        playing = false
        eastSaveStorage(storageFile, storage)
        skeletalDurations.clear(); skeletalClipDurations.clear(); animEvaluators.clear()
        luaStates.values.forEach { it.close() }
        luaStates.clear(); vsEngines.clear()
        audio.stopAll()
        if (restore) {
            scene.objects.clear()
            scene.objects.addAll(snapshot)
        }
        snapshot = emptyList()
        onLog("info", "■ Play stopped")
    }

    fun step(rawDt: Float) {
        if (!playing || paused) return
        val dt = rawDt.coerceIn(0.001f, 0.05f)
        time += dt
        val sc = scene
        val twoD = is2D()
        val namesCsv = sc.objects.filter { it.active }.joinToString(",") { it.name }

        // 1) Navigation steering (kinematic waypoint patrol).
        stepNavigation(dt, twoD)

        // 2) Animation clips.
        stepAnimation(dt)

        // 2b) Built-in character controllers (axis movement + grounded jump).
        stepCharacter(dt, twoD)
        stepSkeletal(dt)

        // 3) Lua Update per scripted object.
        val objectsCsvNow = if (luaStates.isNotEmpty()) buildObjectsCsv(sc) else ""
        for (o in sc.objects.toList()) {
            val rt = luaStates[o.id] ?: continue
            if (!o.active) continue
            val p = o.physics
            val halfY = if (p != null) p.size.y * o.transform.scale.y else 0.5f
            val hit = physics.raycast(o.transform.position + Vec3(0f, halfY + 0.05f, 0f), Vec3(0f, -1f, 0f), 2.5f, twoD)
            rt.axisH = axisH; rt.axisV = axisV
            rt.grounded = physics.isGrounded(o)
            rt.rayHit = hit != null; rt.rayDist = hit?.dist ?: 100f; rt.rayName = hit?.obj?.name ?: ""
            rt.keysCsv = keysCsv; rt.namesCsv = namesCsv
            rt.objectsCsv = objectsCsvNow
            if (!rt.update(dt, o.transform.position, o.transform.rotation)) {
                // A runtime error disables this script (prevents per-frame error spam).
                onLog("error", "[${o.name}] Lua error (script disabled): ${rt.lastError}")
                luaStates.remove(o.id); rt.close(); continue
            }
            rt.drainLogs().forEach { onLog("lua", "[${o.name}] $it") }
            val velAdds = rt.drainVelAdds()
            val forceAdds = rt.drainForceAdds()
            if (velAdds.isNotEmpty() || forceAdds.isNotEmpty()) {
                val phys = o.physics
                for (v in velAdds) { if (phys != null) phys.velocity += v else o.transform.position += v * dt }
                for (f in forceAdds) { if (phys != null) phys.velocity += f * (dt / maxOf(phys.mass, 0.01f)) }
            }
            rt.drainTones().forEach { (freq, dur) -> audio.playTone(freq, dur, 0.5f) }
            rt.drainNamedMoves().forEach { (name, delta) -> sc.findByName(name)?.let { it.transform.position += delta } }
            rt.drainSceneLoads().forEach { onSceneLoad(it) }
        }

        // 3a) Lua Anim commands (Anim.Play/SetFloat/SetSpeed/Pause/Resume).
        for ((oid, lrt) in luaStates) {
            val obj = sc.find(oid) ?: continue
            for (cmd in lrt.drainAnimCmds()) applyAnimCmd(obj, cmd)
        }

        // 3b) Visual scripting Update events.
        for (o in sc.objects.toList()) {
            val eng = vsEngines[o.id] ?: continue
            if (!o.active) continue
            applyVActions(o, eng.trigger("EV_UPDATE", vContext(o, twoD)), dt)
        }

        // 4) Physics substeps (max 120 Hz).
        val steps = maxOf(1, kotlin.math.ceil(dt / (1f / 120f)).toInt())
        val sub = dt / steps
        repeat(steps) {
            physicsStepCount++
            physics.step(sub, twoD)
        }

        // 5) Collision events -> Lua + game conventions (coins).
        for (ev in physics.events) {
            val self = sc.find(ev.selfId) ?: continue
            val rt = luaStates[ev.selfId]
            if (rt != null) {
                if (!rt.collision(ev.otherName)) logLuaError(self.id, self.name, rt.lastError)
                rt.drainLogs().forEach { onLog("lua", "[${self.name}] $it") }
            }
            vsEngines[ev.selfId]?.let { eng ->
                applyVActions(self, eng.trigger("EV_COLLISION", vContext(self, twoD, ev.otherName)), dt)
            }
            if (ev.trigger) {
                val other = sc.find(ev.otherId)
                if (other != null && other.name.startsWith("Coin") && (self.name == "Hero" || self.name == "Player")) {
                    other.active = false
                    audio.playTone(1250f, 0.18f, 0.5f)
                    onLog("info", "Collected ${other.name}")
                }
            }
        }

        // 6) Particles.
        for (o in sc.objects) {
            val def = o.particles ?: continue
            val pool = particlePools[o.id] ?: continue
            for (i in 0 until pool.count) {
                pool.ages[i] += dt
                if (pool.ages[i] >= pool.lifes[i]) {
                    if (def.emitting) pool.respawn(i, o.transform.position.x, o.transform.position.y, o.transform.position.z, def.spread, def.lifetime, twoD)
                    else { pool.positions[i * 3 + 1] = -999f; continue }
                }
                pool.velocities[i * 3 + 1] += def.gravity * dt
                pool.positions[i * 3] += pool.velocities[i * 3] * dt
                pool.positions[i * 3 + 1] += pool.velocities[i * 3 + 1] * dt
                pool.positions[i * 3 + 2] += pool.velocities[i * 3 + 2] * dt
            }
        }

        // 7) Spatial audio gains.
        val cam = cameraPos()
        for (o in sc.objects) {
            val def = o.audio ?: continue
            if (!def.autoPlay) continue
            val gain = if (def.spatial) {
                val d = (o.transform.position - cam).length()
                (def.volume / (1f + d * 0.12f)).coerceIn(0f, 1f)
            } else def.volume
            audio.setLoopGain(o.id, gain)
        }
    }


    private fun vContext(o: GameObject, twoD: Boolean, otherName: String = ""): VContext = VContext(
        axisH = axisH, axisV = axisV,
        grounded = physics.isGrounded(o),
        keys = if (keysCsv.isBlank()) emptySet() else keysCsv.split(",").toSet(),
        time = time,
        pos = o.transform.position.copyMutable(),
        otherName = otherName
    )

    fun applyVActions(o: GameObject, actions: List<VAction>, dt: Float) {
        for (a in actions) {
            when (a.kind) {
                "print" -> onLog("lua", "[${o.name}] ${a.text}")
                "translate" -> if (a.nums.size >= 3) o.transform.position += Vec3(a.nums[0], a.nums[1], a.nums[2])
                "rotateY" -> if (a.nums.isNotEmpty()) o.transform.rotation.y += a.nums[0]
                "addVel" -> {
                    if (a.nums.size >= 3) {
                        val v = Vec3(a.nums[0], a.nums[1], a.nums[2])
                        val phys = o.physics
                        if (phys != null) phys.velocity += v else o.transform.position += v * dt
                    }
                }
                "setVel" -> {
                    if (a.nums.size >= 3) {
                        val v = Vec3(a.nums[0], a.nums[1], a.nums[2])
                        val phys = o.physics
                        if (phys != null) phys.velocity = v else o.transform.position += v * dt
                    }
                }
                "tone" -> if (a.nums.size >= 2) audio.playTone(a.nums[0], a.nums[1], 0.5f)
                "setActive" -> if (a.nums.isNotEmpty()) o.active = a.nums[0] != 0f
                "loadScene" -> onSceneLoad(a.text)
                "animPlay" -> playAnim(o, a.text)
                "animParam" -> if (a.nums.isNotEmpty()) setAnimParam(o, a.text, a.nums[0])
                "animSpeed" -> if (a.nums.isNotEmpty()) setAnimSpeed(o, a.nums[0])
            }
        }
    }

    private fun stepCharacter(dt: Float, twoD: Boolean) {
        for (o in scene.objects) {
            val ch = o.character ?: continue
            if (!ch.enabled || !o.active) continue
            val phys = o.physics
            val groundedNow = physics.isGrounded(o)
            val jump = keysCsv.split(",").contains("Space") && groundedNow
            if (phys != null) {
                if (twoD) {
                    phys.velocity.x = axisH * ch.speed
                } else {
                    phys.velocity.x = axisH * ch.speed
                    phys.velocity.z = -axisV * ch.speed
                }
                if (jump) phys.velocity.y = ch.jumpPower
            } else {
                // No physics body: direct translation (jump needs a Physics component for gravity).
                if (twoD) o.transform.position.x += axisH * ch.speed * dt
                else { o.transform.position.x += axisH * ch.speed * dt; o.transform.position.z += -axisV * ch.speed * dt }
            }
        }
    }


    /** Play a clip (no machine) or request a state (with machine), crossfading when configured. */
    fun playAnim(o: GameObject, stateOrClip: String) {
        val sk = o.skeletal ?: return
        val ev = animEvaluators[o.id]
        if (ev != null) { ev.requestPlay(stateOrClip); return }
        if (stateOrClip.isEmpty() || stateOrClip == sk.clip) return
        switchClipWithBlend(sk, stateOrClip, sk.blendDuration)
    }

    private fun switchClipWithBlend(sk: com.east.engine.model.SkeletalDef, newClip: String, dur: Float) {
        if (sk.clip.isNotEmpty() && sk.clip != newClip) {
            sk.fromClip = sk.clip; sk.fromTime = sk.time
        } else sk.fromClip = ""
        sk.clip = newClip; sk.time = 0f
        if (dur > 0f && sk.fromClip.isNotEmpty()) { sk.blendTotal = dur; sk.blendLeft = dur }
        else { sk.blendTotal = 0f; sk.blendLeft = 0f; sk.fromClip = "" }
    }

    fun setAnimParam(o: GameObject, name: String, value: Float) {
        val ev = animEvaluators[o.id]
        if (ev != null) ev.setParam(name, value) else o.animMachine?.params?.set(name, value)
    }

    fun setAnimSpeed(o: GameObject, v: Float) {
        val ev = animEvaluators[o.id]
        if (ev != null) ev.currentState()?.speed = v
        else o.skeletal?.speed = v
    }

    fun setAnimPlaying(o: GameObject, playing: Boolean) {
        val ev = animEvaluators[o.id]
        if (ev != null) ev.paused = !playing
        else o.skeletal?.playing = playing
    }

    fun applyAnimCmd(o: GameObject, cmd: String) {
        when {
            cmd.startsWith("play:") -> playAnim(o, cmd.substring(5))
            cmd.startsWith("param:") -> {
                val rest = cmd.substring(6); val i = rest.lastIndexOf(':')
                if (i > 0) setAnimParam(o, rest.substring(0, i), rest.substring(i + 1).toFloatOrNull() ?: 0f)
            }
            cmd.startsWith("speed:") -> setAnimSpeed(o, cmd.substring(6).toFloatOrNull() ?: 1f)
            cmd == "pause" -> setAnimPlaying(o, false)
            cmd == "resume" -> setAnimPlaying(o, true)
        }
    }

    /** Advance skeletal playback: state-machine evaluation (when present) or free-running clips, plus crossfade countdown. */
    private fun stepSkeletal(dt: Float) {
        for (o in scene.objects) {
            val sk = o.skeletal ?: continue
            if (!o.active) continue
            val ev = animEvaluators[o.id]
            if (ev != null) {
                if (sk.playing && !ev.paused) {
                    val prevClip = sk.clip; val prevTime = sk.time
                    val tr = ev.update(dt, skeletalClipDurations[o.id] ?: emptyMap())
                    val st = ev.currentState()
                    if (tr != null && st != null) {
                        sk.fromClip = prevClip; sk.fromTime = prevTime
                        sk.clip = st.clip; sk.time = 0f
                        if (tr.duration > 0f && prevClip.isNotEmpty()) { sk.blendTotal = tr.duration; sk.blendLeft = tr.duration }
                        else { sk.blendTotal = 0f; sk.blendLeft = 0f; sk.fromClip = "" }
                    } else {
                        sk.time = ev.stateTime
                    }
                    if (st != null) { sk.speed = st.speed; sk.loop = st.loop }
                    val dur = skeletalClipDurations[o.id]?.get(sk.clip) ?: 0f
                    if (!sk.loop && dur > 0f && sk.time > dur) sk.time = dur
                }
            } else if (sk.playing) {
                sk.time += dt * sk.speed
                val dur = skeletalDurations[o.id] ?: 0f
                if (dur > 0f) {
                    if (sk.loop) sk.time %= dur
                    else if (sk.time > dur) sk.time = dur
                }
                if (sk.time < 0f) sk.time = 0f
            }
            if (sk.blendLeft > 0f) {
                sk.blendLeft -= dt
                if (sk.blendLeft <= 0f) { sk.blendLeft = 0f; sk.fromClip = ""; sk.blendTotal = 0f }
            }
        }
    }

    /** "name:x,y,z;..." snapshot for Lua Object.GetPosition (built once per frame). */
    private fun buildObjectsCsv(sc: Scene): String {
        fun san(n: String): String = n.replace(',', '_').replace(';', '_').replace(':', '_')
        return sc.objects.joinToString(";") { o ->
            val p = o.transform.position
            "${san(o.name)}:${p.x},${p.y},${p.z}"
        }
    }

    private fun stepNavigation(dt: Float, twoD: Boolean) {
        val sc = scene
        for (o in sc.objects) {
            val nav = o.nav ?: continue
            if (!o.active || nav.waypoints.isEmpty()) continue
            var idx = navIndex.getOrPut(o.id) { 0 }
            if (idx >= nav.waypoints.size) idx = 0
            var target = nav.waypoints[idx]
            // In 2D tilemap scenes, route through A* when a straight line is blocked.
            if (twoD) {
                val tmObj = sc.objects.firstOrNull { it.tilemap != null }
                val tm = tmObj?.tilemap
                if (tm != null && tmObj != null) {
                    val ox = tmObj.transform.position.x; val oy = tmObj.transform.position.y
                    val sx = ((o.transform.position.x - ox) / tm.tileSize).toInt(); val sy = ((o.transform.position.y - oy) / tm.tileSize).toInt()
                    val gx = ((target.x - ox) / tm.tileSize).toInt(); val gy = ((target.y - oy) / tm.tileSize).toInt()
                    val path = findPath({ x, y -> tm.get(x, y) != 0 && tm.get(x, y) != 2 }, tm.width, tm.height, sx, sy, gx, gy)
                    if (path.size > 1) {
                        val next = path[1]
                        target = Vec3(ox + (next.first + 0.5f) * tm.tileSize, oy + (next.second + 0.5f) * tm.tileSize, o.transform.position.z)
                    }
                }
            }
            val to = target - o.transform.position
            if (twoD) to.z = 0f
            val dist = to.length()
            val arrive = if (twoD) 0.4f else 0.5f
            if (dist < arrive) {
                idx++
                if (idx >= nav.waypoints.size) idx = if (nav.loop) 0 else nav.waypoints.size - 1
                navIndex[o.id] = idx
                continue
            }
            val dir = to * (1f / dist)
            o.transform.position += dir * (nav.speed * dt)
            if (!twoD) o.transform.rotation.y = Math.toDegrees(kotlin.math.atan2(dir.x.toDouble(), dir.z.toDouble())).toFloat()
            // Kinematic physics objects should not accumulate fall velocity.
            o.physics?.velocity = Vec3()
        }
    }

    private fun stepAnimation(dt: Float) {
        for (o in scene.objects) {
            val anim = o.animation ?: continue
            if (!anim.playing || !o.active) continue
            // Objects driven by Lua navigation keep their own transform; clips add on top
            // for spin/bob/pulse, and walk adds a bob unless the object also has nav.
            when (anim.clip) {
                "spin" -> o.transform.rotation.y += anim.speed * dt
                "bob" -> {
                    val base = animBase.getOrPut(o.id) { o.transform.position.copyMutable() }
                    o.transform.position.y = base.y + kotlin.math.sin(time * anim.speed * 2f) * 0.15f
                }
                "pulse" -> {
                    val base = animBaseScale.getOrPut(o.id) { o.transform.scale.copyMutable() }
                    val k = 1f + kotlin.math.sin(time * anim.speed * 2f) * 0.12f
                    o.transform.scale = Vec3(base.x * k, base.y * k, base.z * k)
                }
                "walk" -> {
                    val base = animBase.getOrPut(o.id) { o.transform.position.copyMutable() }
                    o.transform.position.y = base.y + abs(kotlin.math.sin(time * anim.speed * 4f)) * 0.08f
                }
            }
        }
    }

    fun poolFor(id: String): ParticlePool? = particlePools[id]
    fun drawCallEstimate(): Int {
        var n = 0
        for (o in scene.objects) { if (!o.active) continue; if (o.mesh != null) n++; if (o.sprite != null) n++; if (o.tilemap != null) n += 1; if (o.particles != null) n++ }
        return n
    }
    fun bodyCount(): Int = scene.objects.count { it.physics != null && it.active }
}
