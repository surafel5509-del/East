package com.east.engine

import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.rayFromCamera
import com.east.engine.math.rayHitAabb
import com.east.engine.math.rayHitSphere
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MathTest {
    @Test fun vecOps() {
        val a = Vec3(1f, 2f, 3f); val b = Vec3(4f, 5f, 6f)
        assertEquals(32f, a.dot(b), 1e-5f)
        assertEquals(Vec3(-3f, 6f, -3f), a.cross(b))
        assertEquals(2f, Vec3(2f, 0f, 0f).length(), 1e-5f)
        assertEquals(Vec3(0f, 1f, 0f), Vec3(0f, 5f, 0f).normalized())
    }

    @Test fun matIdentityMultiply() {
        val m = Mat4.perspective(60f, 16f / 9f, 0.1f, 100f)
        val id = Mat4.multiply(Mat4.identity(), m)
        for (i in 0..15) assertEquals(m[i], id[i], 1e-6f)
    }

    @Test fun trsTranslation() {
        val m = Mat4.fromTRS(Vec3(10f, 0f, 0f), Vec3(0f, 90f, 0f), Vec3(1f, 1f, 1f))
        val p = Mat4.transformPoint(m, Vec3(1f, 0f, 0f))
        assertEquals(10f, p.x, 1e-4f)
        assertEquals(0f, p.y, 1e-4f)
        assertEquals(-1f, p.z, 1e-4f) // yaw +90 rotates +X toward -Z in our convention
    }

    @Test fun rayHits() {
        val ray = rayFromCamera(Vec3(0f, 0f, 5f), Vec3(0f, 0f, 0f), Vec3.UP, 60f, 1f, 0f, 0f)
        assertTrue(rayHitSphere(ray, Vec3(0f, 0f, 0f), 1f) in 3.9f..4.1f)
        assertEquals(-1f, rayHitSphere(ray, Vec3(5f, 0f, 0f), 1f), 0.001f)
        assertTrue(rayHitAabb(ray, Vec3(-1f, -1f, -1f), Vec3(1f, 1f, 1f)) in 3.9f..4.1f)
        assertEquals(-1f, rayHitAabb(ray, Vec3(5f, 5f, 5f), Vec3(6f, 6f, 6f)), 0.001f)
    }
}
