package com.east.engine

import com.east.engine.math.Vec3
import com.east.engine.model.AssetDef
import com.east.engine.model.GameObject
import com.east.engine.model.MaterialDef
import com.east.engine.model.MeshDef
import com.east.engine.model.MeshShape
import com.east.engine.model.Project
import com.east.engine.model.ProjectZip
import com.east.engine.model.Templates
import com.east.engine.model.TransformDef
import com.east.engine.render.MeshFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class V5Test {

    private fun dataUrl(mime: String, bytes: ByteArray): String =
        "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes)

    private fun decode(url: String): ByteArray = Base64.getDecoder().decode(url.substringAfter(","))

    @Test fun zipRoundTrip() {
        val p = Project("ziptest")
        p.scenes.add(Templates.template3D())
        val texBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val glbBytes = byteArrayOf(0x67, 0x6c, 0x54, 0x46, 20, 0, 0, 0, 2, 0, 0, 0)
        p.assets.add(AssetDef(name = "hero.png", kind = "texture", dataUrl = dataUrl("image/png", texBytes)))
        p.assets.add(AssetDef(name = "ai.lua", kind = "script", text = "-- ünïcode ✓\nfunction Update(dt) end\n"))
        p.assets.add(AssetDef(name = "bot.glb", kind = "mesh", dataUrl = dataUrl("application/octet-stream", glbBytes)))
        p.assets.add(AssetDef(name = "crate.obj", kind = "mesh", text = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n"))

        val zip = ProjectZip.export(p)
        assertEquals('P'.code.toByte(), zip[0])
        assertEquals('K'.code.toByte(), zip[1])

        val res = ProjectZip.import(zip)
        assertEquals("ziptest", res.project.name)
        assertEquals(4, res.restoredAssets)
        assertEquals(p.scenes[0].objects.size, res.project.scenes[0].objects.size)
        assertTrue(res.project.scenes[0].objects.any { it.skeletal != null })

        val tex = res.project.assets.first { it.name == "hero.png" }
        assertTrue(decode(tex.dataUrl!!).contentEquals(texBytes))
        val lua = res.project.assets.first { it.name == "ai.lua" }
        assertEquals("-- ünïcode ✓\nfunction Update(dt) end\n", lua.text)
        val glb = res.project.assets.first { it.name == "bot.glb" }
        assertTrue(decode(glb.dataUrl!!).contentEquals(glbBytes))
        val obj = res.project.assets.first { it.name == "crate.obj" }
        assertTrue(obj.text!!.contains("v 1 0 0"))
    }

    @Test fun zipRejectsGarbage() {
        var threw = false
        try { ProjectZip.import("not a zip at all".toByteArray()) } catch (e: Exception) { threw = true }
        assertTrue(threw)
    }

    private fun buildSceneGltf(): String {
        val buf = ByteBuffer.allocate(48 + 24 + 12 + 36).order(ByteOrder.LITTLE_ENDIAN)
        // mesh0 positions (quad)
        listOf(0f, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 0f, 0f, 1f, 0f).forEach { buf.putFloat(it) }
        // mesh0 normals: quantized shorts (0,0,32767) x4
        repeat(4) { buf.putShort(0); buf.putShort(0); buf.putShort(32767) }
        // mesh0 indices ushort
        listOf(0, 1, 2, 0, 2, 3).forEach { buf.putShort(it.toShort()) }
        // mesh1 positions (triangle, non-indexed)
        listOf(0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f).forEach { buf.putFloat(it) }
        val b64 = Base64.getEncoder().encodeToString(buf.array())
        val s45 = (Math.sqrt(2.0) / 2.0).toFloat()
        return """{"asset":{"version":"2.0"},"scene":0,
          "buffers":[{"uri":"data:application/octet-stream;base64,$b64","byteLength":120}],
          "bufferViews":[
            {"buffer":0,"byteOffset":0,"byteLength":48},
            {"buffer":0,"byteOffset":48,"byteLength":24},
            {"buffer":0,"byteOffset":72,"byteLength":12},
            {"buffer":0,"byteOffset":84,"byteLength":36}],
          "accessors":[
            {"bufferView":0,"componentType":5126,"count":4,"type":"VEC3"},
            {"bufferView":1,"componentType":5122,"count":4,"type":"VEC3","normalized":true},
            {"bufferView":2,"componentType":5123,"count":6,"type":"SCALAR"},
            {"bufferView":3,"componentType":5126,"count":3,"type":"VEC3"}],
          "meshes":[
            {"primitives":[{"attributes":{"POSITION":0,"NORMAL":1},"indices":2}]},
            {"primitives":[{"attributes":{"POSITION":3}}]}],
          "nodes":[
            {"mesh":0,"translation":[10,0,0]},
            {"mesh":1,"translation":[0,5,0],"rotation":[0,0,$s45,$s45],"scale":[2,2,2]}],
          "scenes":[{"nodes":[0,1]}]}"""
    }

    @Test fun gltfSceneImportTransformsAndMerges() {
        val mesh = MeshFactory.parseGltf(buildSceneGltf())
        assertEquals(7, mesh.vertexCount)
        assertEquals(9, mesh.indices!!.size)
        fun vert(i: Int) = Vec3(mesh.positions[i * 3], mesh.positions[i * 3 + 1], mesh.positions[i * 3 + 2])
        // mesh0 translated +10x
        assertEquals(10f, vert(0).x, 1e-4f)
        assertEquals(11f, vert(1).x, 1e-4f)
        // mesh1 vertex (2,0,0): scale2 -> (4,0,0), Rz90 -> (0,4,0), +T(0,5,0) -> (0,9,0)
        val v5 = vert(5)
        assertTrue("v5=$v5", kotlin.math.abs(v5.x) < 1e-3f && kotlin.math.abs(v5.y - 9f) < 1e-3f)
        // quantized normals decode to ~(0,0,1)
        assertEquals(0f, mesh.normals[0], 1e-3f)
        assertEquals(0f, mesh.normals[1], 1e-3f)
        assertEquals(1f, mesh.normals[2], 0.01f)
    }

    @Test fun gltfNoSceneFallback() {
        // No scenes/nodes: meshes placed at origin (old single-mesh behaviour preserved).
        val buf = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
        listOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f).forEach { buf.putFloat(it) }
        val b64 = Base64.getEncoder().encodeToString(buf.array())
        val json = """{"asset":{"version":"2.0"},
          "buffers":[{"uri":"data:application/octet-stream;base64,$b64","byteLength":36}],
          "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36}],
          "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"}],
          "meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}]}"""
        val mesh = MeshFactory.parseGltf(json)
        assertEquals(3, mesh.vertexCount)
        assertEquals(1f, mesh.positions[3], 1e-6f)
    }

    @Test fun materialMapsJsonRoundTrip() {
        val p = Project("tex")
        val mat = MaterialDef("#ffffff", normalAssetId = "n1", roughnessAssetId = "r1", metallicAssetId = "m1")
        p.scenes.add(com.east.engine.model.Scene("s").also {
            it.objects.add(GameObject(name = "M", transform = TransformDef(Vec3()), mesh = MeshDef(MeshShape.BOX, mat)))
        })
        val back = Project.fromJson(p.toJson())
        val m2 = back.scenes[0].objects.first().mesh!!.material
        assertEquals("n1", m2.normalAssetId)
        assertEquals("r1", m2.roughnessAssetId)
        assertEquals("m1", m2.metallicAssetId)
    }
}
