package com.east.engine

import com.east.engine.engine.Runtime
import com.east.engine.lua.StorageStore
import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.quatAxisAngle
import com.east.engine.model.GameObject
import com.east.engine.model.Project
import com.east.engine.model.SkeletalDef
import com.east.engine.model.TilemapDef
import com.east.engine.model.TransformDef
import com.east.engine.render.AnimationPlayer
import com.east.engine.render.MeshFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class V3Test {

    @Test fun matInvertRoundTrip() {
        val m = Mat4.fromQuatTRS(Vec3(1f, 2f, 3f), quatAxisAngle(0.3f, 0.8f, 0.1f, 0.7f), Vec3(2f, 0.5f, 1.5f))
        val inv = Mat4.invert(m)
        val prod = Mat4.multiply(m, inv)
        val ident = Mat4.identity()
        for (i in 0..15) assertTrue("prod[$i]=${prod[i]}", kotlin.math.abs(prod[i] - ident[i]) < 1e-3f)
    }

    @Test fun rigRestPoseIsIdentity() {
        val (data, _) = MeshFactory.testRig()
        assertEquals(13, data.jointCount)
        assertEquals("Walk", MeshFactory.testRig().second[0].name)
        val player = AnimationPlayer(data)
        val mats = player.sample(null, 0f)
        val mesh = data.mesh
        val ji = mesh.jointIndices!!; val jw = mesh.jointWeights!!
        var maxErr = 0f
        for (v in 0 until mesh.vertexCount) {
            val p = Vec3(mesh.positions[v * 3], mesh.positions[v * 3 + 1], mesh.positions[v * 3 + 2])
            val skinned = player.applySkin(p, ji, v * 4, jw, mats)
            maxErr = maxOf(maxErr, (skinned - p).length())
        }
        assertTrue("rest pose must not move verts (maxErr=$maxErr)", maxErr < 0.01f)
    }

    @Test fun walkCycleSwingsLegsAndBobs() {
        val (data, clips) = MeshFactory.testRig()
        val clip = clips[0]
        val player = AnimationPlayer(data)
        val mesh = data.mesh
        val ji = mesh.jointIndices!!; val jw = mesh.jointWeights!!
        // Find a shin/foot vertex (joint 10).
        var vert = -1
        for (v in 0 until mesh.vertexCount) if (ji[v * 4] == 10) { vert = v; break }
        assertTrue(vert >= 0)
        fun skinnedAt(t: Float): Vec3 {
            val mats = player.sample(clip, t)
            val p = Vec3(mesh.positions[vert * 3], mesh.positions[vert * 3 + 1], mesh.positions[vert * 3 + 2])
            return player.applySkin(p, ji, vert * 4, jw, mats)
        }
        val a = skinnedAt(0.0f)
        val b = skinnedAt(0.2f)
        val c = skinnedAt(0.4f)
        assertTrue("shin moves forward/back: a=$a b=$b c=$c", kotlin.math.abs(b.z - a.z) > 0.03f || kotlin.math.abs(c.z - a.z) > 0.03f)
        // Hips bob: a pelvis vertex (joint 0) y changes between t=0 and mid-bob.
        var pelvis = -1
        for (v in 0 until mesh.vertexCount) if (ji[v * 4] == 0) { pelvis = v; break }
        fun pelvisAt(t: Float): Vec3 {
            val mats = player.sample(clip, t)
            val p = Vec3(mesh.positions[pelvis * 3], mesh.positions[pelvis * 3 + 1], mesh.positions[pelvis * 3 + 2])
            return player.applySkin(p, ji, pelvis * 4, jw, mats)
        }
        val y0 = pelvisAt(0.6f).y; val y1 = pelvisAt(0.7f).y
        assertTrue("hips bob ($y0 vs $y1)", kotlin.math.abs(y1 - y0) > 0.004f)
    }

    @Test fun gltfSkinAndClipParse() {
        // Two-joint skin: root at origin, mid at x=1; animation rotates mid 0->90deg about Z.
        val buf = ByteBuffer.allocate(36 + 36 + 12 + 48 + 128 + 8 + 32).order(ByteOrder.LITTLE_ENDIAN)
        // positions acc0: (0,0,0) (2,0,0) (1,1,0)
        listOf(0f, 0f, 0f, 2f, 0f, 0f, 1f, 1f, 0f).forEach { buf.putFloat(it) }
        // normals acc1
        listOf(0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f).forEach { buf.putFloat(it) }
        // joints acc2 (ubyte x4 per vert)
        byteArrayOf(0, 1, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0).forEach { buf.put(it) }
        // weights acc3
        listOf(0f, 1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f).forEach { buf.putFloat(it) }
        // inverseBind acc4 MAT4 x2: identity, translate(-1,0,0)
        val ib = FloatArray(32)
        ib[0] = 1f; ib[5] = 1f; ib[10] = 1f; ib[15] = 1f
        ib[16] = 1f; ib[21] = 1f; ib[26] = 1f; ib[31] = 1f; ib[28] = -1f
        ib.forEach { buf.putFloat(it) }
        // times acc5
        buf.putFloat(0f); buf.putFloat(1f)
        // rotations acc6: identity -> Rz90 quat (0,0,sin45,cos45)
        val s45 = (Math.sqrt(2.0) / 2.0).toFloat()
        listOf(0f, 0f, 0f, 1f, 0f, 0f, s45, s45).forEach { buf.putFloat(it) }
        val b64 = Base64.getEncoder().encodeToString(buf.array())
        val json = """{"asset":{"version":"2.0"},
          "buffers":[{"uri":"data:application/octet-stream;base64,$b64","byteLength":300}],
          "bufferViews":[
            {"buffer":0,"byteOffset":0,"byteLength":36},
            {"buffer":0,"byteOffset":36,"byteLength":36},
            {"buffer":0,"byteOffset":72,"byteLength":12},
            {"buffer":0,"byteOffset":84,"byteLength":48},
            {"buffer":0,"byteOffset":132,"byteLength":128},
            {"buffer":0,"byteOffset":260,"byteLength":8},
            {"buffer":0,"byteOffset":268,"byteLength":32}],
          "accessors":[
            {"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},
            {"bufferView":1,"componentType":5126,"count":3,"type":"VEC3"},
            {"bufferView":2,"componentType":5121,"count":3,"type":"VEC4"},
            {"bufferView":3,"componentType":5126,"count":3,"type":"VEC4"},
            {"bufferView":4,"componentType":5126,"count":2,"type":"MAT4"},
            {"bufferView":5,"componentType":5126,"count":2,"type":"SCALAR"},
            {"bufferView":6,"componentType":5126,"count":2,"type":"VEC4"}],
          "nodes":[
            {"name":"root","children":[1]},
            {"name":"mid","translation":[1,0,0],"mesh":0,"skin":0}],
          "meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"JOINTS_0":2,"WEIGHTS_0":3}}]}],
          "skins":[{"joints":[0,1],"inverseBindMatrices":4}],
          "animations":[{"name":"spin","samplers":[{"input":5,"output":6,"interpolation":"LINEAR"}],
            "channels":[{"sampler":0,"target":{"node":1,"path":"rotation"}}]}]}"""
        val (data, clips) = MeshFactory.parseSkeletal(json)
        assertEquals(listOf("root", "mid"), data.jointNames)
        assertEquals(1, clips.size)
        assertEquals("spin", clips[0].name)
        assertEquals(1f, clips[0].duration, 1e-6f)
        assertTrue(data.mesh.isSkinned)
        val player = AnimationPlayer(data)
        val mats = player.sample(clips[0], 0.5f) // Rz45
        val mesh = data.mesh
        val p1 = Vec3(mesh.positions[3], mesh.positions[4], mesh.positions[5]) // vertex 1 = (2,0,0), joint 1
        val skinned = player.applySkin(p1, mesh.jointIndices!!, 4, mesh.jointWeights!!, mats)
        // Expected: T(1,0,0)*Rz45*T(-1,0,0) applied to (2,0,0) = (1+cos45, sin45, 0)
        assertTrue("skinned=$skinned", kotlin.math.abs(skinned.x - 1.7071f) < 0.02f)
        assertTrue("skinned=$skinned", kotlin.math.abs(skinned.y - 0.7071f) < 0.02f)
    }

    @Test fun storageRoundTrip() {
        val store = StorageStore()
        store.map["score"] = "42"
        store.map["name\twith\nnewline"] = "ünïcode ✓ value"
        store.map["empty"] = ""
        val text = store.serialize()
        val back = StorageStore()
        assertTrue(back.deserialize(text))
        assertEquals(store.map, back.map)
        val file = java.io.File.createTempFile("east-storage", ".json")
        try {
            back.saveToFile(file)
            val loaded = StorageStore(); loaded.loadFromFile(file)
            assertEquals(store.map, loaded.map)
        } finally { file.delete() }
    }

    @Test fun skeletalAndTileSheetSerialization() {
        val p = Project.fromJson(com.east.engine.model.Templates.template3D().let {
            val proj = Project("v3"); proj.scenes.add(it); proj
        }.toJson())
        val walker = p.scenes[0].objects.firstOrNull { it.skeletal != null }
        assertTrue("walker survives JSON round-trip", walker != null)
        assertEquals("builtin", walker!!.skeletal!!.rig)

        val tm = TilemapDef(tilePx = 16, textureAssetId = "tex")
        assertEquals(4, tm.sheetCols(64))
        assertEquals(3, tm.sheetRows(48))
        assertEquals(12, tm.sheetTileCount(64, 48))
    }

    @Test fun runtimeAdvancesSkeletalTime() {
        val proj = Project("v3rt")
        val walker = GameObject(name = "Walker", skeletal = SkeletalDef(rig = "builtin", clip = "Walk"))
        proj.scenes.add(com.east.engine.model.Scene("s").also { it.objects.add(walker) })
        val rt = Runtime(proj)
        rt.start()
        repeat(30) { rt.step(1f / 60f) }
        assertTrue("time=${walker.skeletal!!.time} expect ~0.5", walker.skeletal!!.time > 0.3f)
        rt.stop(restore = false)
    }
}
