package com.east.engine

import com.east.engine.model.Json
import com.east.engine.model.Project
import com.east.engine.model.Templates
import com.east.engine.render.MeshFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class SceneAndMeshTest {

    @Test fun template3DRoundTrips() {
        val p = Templates.emptyProject("RoundTrip")
        val json = p.toJson()
        val back = Project.fromJson(json)
        assertEquals("RoundTrip", back.name)
        assertEquals(p.scenes[0].objects.size, back.scenes[0].objects.size)
        val player = back.scenes[0].findByName("Player")!!
        assertTrue(player.script!!.source.contains("function Update"))
        assertEquals(1f, player.transform.scale.x, 1e-5f)
        // Serialize again -> stable size class (not exact string equality required, but should parse).
        val back2 = Project.fromJson(back.toJson())
        assertEquals(back.scenes[0].objects.map { it.name }, back2.scenes[0].objects.map { it.name })
    }

    @Test fun template2DTilemap() {
        val s = Templates.template2D()
        val tm = s.objects.first { it.tilemap != null }.tilemap!!
        assertEquals(1, tm.get(5, 1)) // ground solid row
        assertEquals(2, tm.get(5, 0)) // ground deco row
        assertEquals(1, tm.get(7, 3)) // platform
        assertEquals(0, tm.get(20, 8))
        val hero = s.findByName("Hero")!!
        assertTrue(hero.physics != null && hero.script != null)
    }

    @Test fun invalidProjectRejected() {
        try {
            Project.fromJson("""{"format":"something-else"}""")
            fail("should reject non-EAST format")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("EAST"))
        }
    }

    @Test fun jsonNestedParseAndWrite() {
        val v = Json.parse("""{"a":[1,2.5,true,null,"x\ny"],"b":{"c":-3}}""")
        val s = Json.write(v)
        val v2 = Json.parse(s) as Map<*, *>
        assertEquals(5, (v2["a"] as List<*>).size)
        assertEquals("x\ny", (v2["a"] as List<*>)[4])
    }

    @Test fun primitiveMeshes() {
        val box = MeshFactory.box()
        assertEquals(24, box.vertexCount)
        assertEquals(36, box.indices!!.size)
        val sphere = MeshFactory.sphere()
        assertTrue(sphere.boundsRadius() in 0.49f..0.51f)
        val cap = MeshFactory.capsule()
        assertTrue(cap.boundsRadius() in 0.49f..0.56f)
        assertTrue(MeshFactory.planeXZ().vertexCount == 4)
    }

    @Test fun objImportQuad() {
        val obj = """
            v 0 0 0
            v 1 0 0
            v 1 1 0
            v 0 1 0
            vn 0 0 1
            vt 0 0
            vt 1 0
            vt 1 1
            vt 0 1
            f 1/1/1 2/2/1 3/3/1 4/4/1
        """.trimIndent()
        val mesh = MeshFactory.parseObj(obj)
        assertEquals(4, mesh.vertexCount)
        assertEquals(6, mesh.indices!!.size)
        assertEquals(1f, mesh.normals[2], 1e-5f)
    }

    @Test fun gltfImportSingleTriangle() {
        // positions: 3 verts (9 floats), indices: 3 ushorts — one buffer, two views.
        val posBytes = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN).apply {
            floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f).forEach { putFloat(it) }
            flip()
        }
        val idxBytes = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); putShort(1); putShort(2); flip()
        }
        val all = ByteArray(42)
        System.arraycopy(posBytes.array(), 0, all, 0, 36)
        System.arraycopy(idxBytes.array(), 0, all, 36, 6)
        val b64 = Base64.getEncoder().encodeToString(all)
        val gltf = """{"asset":{"version":"2.0"},"buffers":[{"uri":"data:application/octet-stream;base64,$b64","byteLength":42}],""" +
            """"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":6}],""" +
            """"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5123,"count":3,"type":"SCALAR"}],""" +
            """"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}]}"""
        val mesh = MeshFactory.parseGltf(gltf)
        assertEquals(3, mesh.vertexCount)
        assertEquals(3, mesh.indices!!.size)
        assertEquals(1f, mesh.positions[3], 1e-6f)
    }
}
