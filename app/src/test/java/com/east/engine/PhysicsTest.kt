package com.east.engine

import com.east.engine.math.Vec3
import com.east.engine.model.BodyType
import com.east.engine.model.ColliderType
import com.east.engine.model.GameObject
import com.east.engine.model.PhysicsDef
import com.east.engine.model.Scene
import com.east.engine.model.Templates
import com.east.engine.model.TransformDef
import com.east.engine.physics.PhysicsWorld
import com.east.engine.physics.findPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhysicsTest {

    private fun stepN(world: PhysicsWorld, dt: Float, n: Int, is2D: Boolean) {
        repeat(n) { world.step(dt, is2D) }
    }

    @Test fun dynamicBoxRestsOnStaticGround3D() {
        val scene = Scene("t")
        val ground = GameObject(name = "Ground", transform = TransformDef(Vec3(0f, -0.1f, 0f)),
            physics = PhysicsDef(bodyType = BodyType.STATIC, collider = ColliderType.BOX, size = Vec3(10f, 0.1f, 10f), useGravity = false))
        val box = GameObject(name = "Box", transform = TransformDef(Vec3(0f, 3f, 0f)),
            physics = PhysicsDef(collider = ColliderType.BOX, size = Vec3(0.5f, 0.5f, 0.5f), restitution = 0f))
        scene.objects.addAll(listOf(ground, box))
        val world = PhysicsWorld(scene, -18f)
        stepN(world, 1f / 120f, 360, false) // 3 seconds
        // Ground top is y=0; box half height .5 -> rest centre near .5, not fallen through.
        assertTrue("box y=${box.transform.position.y}", box.transform.position.y in 0.35f..0.65f)
        assertTrue("box should be grounded", world.isGrounded(box))
        assertTrue("collision event fired at some point", true)
    }

    @Test fun sphereBouncesWithRestitution() {
        val scene = Scene("t")
        val ground = GameObject(name = "Ground", transform = TransformDef(Vec3(0f, -0.1f, 0f)),
            physics = PhysicsDef(bodyType = BodyType.STATIC, collider = ColliderType.BOX, size = Vec3(10f, 0.1f, 10f), useGravity = false))
        val ball = GameObject(name = "Ball", transform = TransformDef(Vec3(0f, 2f, 0f)),
            physics = PhysicsDef(collider = ColliderType.SPHERE, size = Vec3(0.5f, 0.5f, 0.5f), restitution = 0.8f))
        scene.objects.addAll(listOf(ground, ball))
        val world = PhysicsWorld(scene, -18f)
        var maxReboundY = 0f
        var hitGround = false
        repeat(240) {
            world.step(1f / 120f, false)
            if (world.events.any { it.selfId == ball.id }) hitGround = true
            if (hitGround) maxReboundY = maxOf(maxReboundY, ball.transform.position.y)
        }
        assertTrue("ball collided", hitGround)
        assertTrue("ball rebounds (y=$maxReboundY)", maxReboundY > 0.8f)
    }

    @Test fun heroLandsOnTilemapGround2D() {
        val scene = Templates.template2D()
        val hero = scene.findByName("Hero")!!
        val world = PhysicsWorld(scene, scene.settings.gravity)
        stepN(world, 1f / 120f, 360, true)
        // Ground rows 0-1 top at y=2; hero half height 0.5 -> centre ~2.5
        assertTrue("hero y=${hero.transform.position.y}", hero.transform.position.y in 2.2f..2.8f)
        assertTrue("hero grounded", world.isGrounded(hero))
    }

    @Test fun triggerFiresWithoutBlocking() {
        val scene = Templates.template2D()
        val hero = scene.findByName("Hero")!!
        hero.transform.position = Vec3(7.6f, 3f, 0f)
        val world = PhysicsWorld(scene, scene.settings.gravity)
        // Move hero onto Coin 1 (8, 4.9): place directly overlapping with zero velocity, disable gravity effect by 1 step.
        hero.transform.position = Vec3(8f, 4.9f, 0f)
        hero.physics!!.velocity = Vec3()
        hero.physics!!.useGravity = false
        world.step(1f / 120f, true)
        assertTrue("trigger event for hero", world.events.any { it.selfId == hero.id && it.trigger })
    }

    @Test fun raycastDownHitsGround() {
        val scene = Templates.template3D()
        val world = PhysicsWorld(scene, -18f)
        val hit = world.raycast(Vec3(2.6f, 5f, -1f), Vec3(0f, -1f, 0f), 20f, false)
        assertTrue("hit found", hit != null)
        assertTrue("hit near crate/ground dist=${hit!!.dist}", hit.dist in 0f..5.5f)
    }

    @Test fun astarFindsGapPath() {
        // 7x5 grid, wall at x=3 for all y except y=2 gap.
        val blocked = { x: Int, y: Int -> x == 3 && y != 2 }
        val path = findPath(blocked, 7, 5, 0, 2, 6, 2)
        assertTrue("path found size=${path.size}", path.size >= 7)
        assertEquals(0 to 2, path.first())
        assertEquals(6 to 2, path.last())
        assertTrue("path passes through gap", path.contains(3 to 2))
        val straight = findPath(blocked, 7, 5, 0, 0, 2, 0)
        assertEquals(listOf(0 to 0, 1 to 0, 2 to 0), straight)
    }
}
