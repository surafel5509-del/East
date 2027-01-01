package com.east.engine

import com.east.engine.engine.Runtime
import com.east.engine.math.Vec3
import com.east.engine.model.*
import com.east.engine.physics.PhysicsWorld
import com.east.engine.render.MeshFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class V2Test {

    @Test fun terrainSculptAndSample() {
        val tm = TerrainDef(width = 9, height = 9, cellSize = 1f)
        tm.ensureHeights()
        assertEquals(0f, tm.heightAtLocal(0f, 0f), 1e-6f)
        val changed = tm.sculpt(4, 4, 2, 0.5f)
        assertTrue(changed > 0)
        assertTrue("centre raised", tm.heightAt(4, 4) > 0.3f)
        assertTrue("bilinear centre > 0", tm.heightAtLocal(0f, 0f) > 0.2f)
        val v = tm.version
        tm.flatten()
        assertEquals(0f, tm.heightAt(4, 4), 1e-6f)
        assertTrue(tm.version > v)
        tm.randomHills(3, 2f)
        assertTrue(tm.heights.max() > 0.5f)
    }

    @Test fun ballRestsOnTerrain() {
        val scene = Scene("t")
        val tm = TerrainDef(width = 8, height = 8, cellSize = 1f)
        tm.ensureHeights()
        for (i in tm.heights.indices) tm.heights[i] = 1f
        val ground = GameObject(name = "Terrain", terrain = tm)
        val ball = GameObject(name = "Ball", transform = TransformDef(Vec3(0f, 3f, 0f)),
            physics = PhysicsDef(collider = ColliderType.SPHERE, size = Vec3(0.45f, 0.45f, 0.45f), restitution = 0f))
        scene.objects.addAll(listOf(ground, ball))
        val world = PhysicsWorld(scene, -18f)
        repeat(360) { world.step(1f / 120f, false) }
        assertTrue("ball y=${ball.transform.position.y} expect ~1.45", ball.transform.position.y in 1.3f..1.6f)
    }

    @Test fun jointKeepsDistance() {
        val scene = Scene("t")
        val a = GameObject(name = "A", transform = TransformDef(Vec3(0f, 2f, 0f)),
            physics = PhysicsDef(useGravity = false, size = Vec3(0.3f, 0.3f, 0.3f), velocity = Vec3(-2f, 0f, 0f)))
        val b = GameObject(name = "B", transform = TransformDef(Vec3(2f, 2f, 0f)),
            physics = PhysicsDef(useGravity = false, size = Vec3(0.3f, 0.3f, 0.3f), velocity = Vec3(2f, 0f, 0f)))
        scene.objects.addAll(listOf(a, b))
        scene.joints.add(JointDef(aId = a.id, bId = b.id, restLength = 2f, stiffness = 0.9f))
        val world = PhysicsWorld(scene, 0f)
        repeat(240) { world.step(1f / 120f, false) }
        val d = (b.transform.position - a.transform.position).length()
        assertTrue("distance=$d expect ~2", d in 1.6f..2.45f)
    }

    @Test fun visualScriptStarterGraph() {
        val vs = VNodeTypes.starterGraph()
        val eng = VisualScriptEngine(vs)
        val startActions = eng.trigger("EV_START", VContext())
        assertTrue("print on start: $startActions", startActions.any { it.kind == "print" })
        val upd = eng.trigger("EV_UPDATE", VContext(axisH = 1f, axisV = 0f))
        val tr = upd.firstOrNull { it.kind == "translate" }
        assertTrue("translate on update: $upd", tr != null)
        assertEquals(3f, tr!!.nums[0], 1e-4f)
    }

    @Test fun visualScriptLogicChain() {
        val vs = VisualScriptDef()
        val upd = VNode(type = "EV_UPDATE").also { vs.nodes.add(it) }
        val c2 = VNode(type = "CONST_NUM").also { it.params["v"] = "2"; vs.nodes.add(it) }
        val c3 = VNode(type = "CONST_NUM").also { it.params["v"] = "3"; vs.nodes.add(it) }
        val add = VNode(type = "ADD").also { vs.nodes.add(it) }
        val mul = VNode(type = "MUL").also { it.params["b"] = "2"; vs.nodes.add(it) }
        val tr = VNode(type = "TRANSLATE").also { it.params["y"] = "0"; it.params["z"] = "0"; vs.nodes.add(it) }
        vs.links.addAll(listOf(
            VLink(upd.id, "then", tr.id, "in"),
            VLink(c2.id, "out", add.id, "a"),
            VLink(c3.id, "out", add.id, "b"),
            VLink(add.id, "out", mul.id, "a"),
            VLink(mul.id, "out", tr.id, "x")
        ))
        val actions = VisualScriptEngine(vs).trigger("EV_UPDATE", VContext())
        val t = actions.first { it.kind == "translate" }
        assertEquals(10f, t.nums[0], 1e-4f) // (2+3)*2
    }

    @Test fun visualScriptRunsInRuntime() {
        val scene = Scene("t")
        val vs = VNodeTypes.starterGraph()
        val obj = GameObject(name = "Mover", transform = TransformDef(Vec3(0f, 0f, 0f)), visualScript = vs)
        scene.objects.add(obj)
        val project = Project("t"); project.scenes.add(scene); project.activeScene = 0
        val logs = mutableListOf<String>()
        val rt = Runtime(project, onLog = { _, m -> logs.add(m) })
        rt.start()
        rt.axisH = 1f
        repeat(30) { rt.step(1f / 60f) }
        assertTrue("mover x=${obj.transform.position.x} expect > 1", obj.transform.position.x > 1f)
        assertTrue("start print logged: $logs", logs.any { it.contains("visual script") })
        rt.stop(restore = false)
    }

    @Test fun characterControllerMovesAndJumps() {
        val scene = Scene("t")
        val ground = GameObject(name = "Ground", transform = TransformDef(Vec3(0f, -0.1f, 0f)),
            physics = PhysicsDef(bodyType = BodyType.STATIC, size = Vec3(20f, 0.1f, 20f), useGravity = false))
        val bot = GameObject(name = "Bot", transform = TransformDef(Vec3(0f, 1f, 0f)),
            physics = PhysicsDef(collider = ColliderType.CAPSULE, size = Vec3(0.35f, 0.8f, 0.35f)),
            character = CharacterDef(speed = 5f, jumpPower = 9f))
        scene.objects.addAll(listOf(ground, bot))
        val project = Project("t"); project.scenes.add(scene)
        val rt = Runtime(project)
        rt.start()
        rt.axisH = 1f
        repeat(40) { rt.step(1f / 60f) }
        assertTrue("bot x=${bot.transform.position.x} expect > 2", bot.transform.position.x > 2f)
        val groundY = bot.transform.position.y
        rt.axisH = 0f; rt.keysCsv = "Space"
        var maxY = groundY
        repeat(30) { rt.step(1f / 60f); maxY = maxOf(maxY, bot.transform.position.y) }
        assertTrue("jumped: groundY=$groundY maxY=$maxY", maxY > groundY + 0.5f)
        rt.stop(restore = false)
    }

    @Test fun terrainMeshGeneratesGrid() {
        val tm = TerrainDef(width = 5, height = 4, cellSize = 1f)
        tm.sculpt(2, 2, 1, 1f)
        val mesh = MeshFactory.terrainMesh(5, 4, 1f, tm.heights)
        assertEquals(20, mesh.vertexCount)
        assertEquals(72, mesh.indices!!.size)
    }

    @Test fun glbImport() {
        val json = """{"asset":{"version":"2.0"},"buffers":[{"byteLength":42}],""" +
            """"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":6}],""" +
            """"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5123,"count":3,"type":"SCALAR"}],""" +
            """"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}]}"""
        val posBytes = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN).apply {
            floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f).forEach { putFloat(it) }; flip()
        }
        val idxBytes = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); putShort(1); putShort(2); flip()
        }
        val bin = ByteArray(44)
        System.arraycopy(posBytes.array(), 0, bin, 0, 36)
        System.arraycopy(idxBytes.array(), 0, bin, 36, 6)
        fun chunk(type: Int, payload: ByteArray): ByteArray {
            val paddedLen = (payload.size + 3) / 4 * 4
            val out = ByteBuffer.allocate(8 + paddedLen).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(paddedLen); out.putInt(type); out.put(payload)
            return out.array()
        }
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        val total = 12 + 8 + (jsonBytes.size + 3) / 4 * 4 + 8 + (bin.size + 3) / 4 * 4
        val glb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        glb.putInt(0x46546C67); glb.putInt(total); glb.putInt(2)
        glb.put(chunk(0x4E4F534A, jsonBytes))
        glb.put(chunk(0x004E4942, bin))
        val mesh = MeshFactory.parseGlb(glb.array())
        assertEquals(3, mesh.vertexCount)
        assertEquals(3, mesh.indices!!.size)
        assertEquals(1f, mesh.positions[3], 1e-6f)
    }

    @Test fun v2SerializationRoundTrip() {
        val p = Templates.emptyProject("v2")
        val back = Project.fromJson(p.toJson())
        assertTrue(back.scenes[0].objects.any { it.terrain != null })
        assertTrue(back.scenes[0].joints.isNotEmpty())
        val hills = back.scenes[0].objects.first { it.terrain != null }.terrain!!
        assertEquals(16, hills.width)
        assertTrue(hills.heights.size == 256)
    }
}
