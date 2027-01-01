package com.east.engine.physics

import com.east.engine.math.Ray
import com.east.engine.math.Vec3
import com.east.engine.math.rayHitAabb
import com.east.engine.math.rayHitSphere
import com.east.engine.model.BodyType
import com.east.engine.model.ColliderType
import com.east.engine.model.GameObject
import com.east.engine.model.Scene
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * EAST physics. Two solvers share one impulse core:
 *  - 2D: rigid bodies (circle/AABB) vs bodies + solid tilemap tiles, in the XY plane.
 *  - 3D: spheres/AABBs with gravity, restitution + friction impulses, trigger events.
 * Kinematic bodies are moved by navigation/scripts and act as infinite-mass colliders.
 * Integration is semi-implicit Euler at up to 120 Hz substeps (called by Runtime).
 */
data class CollisionEvent(val selfId: String, val otherId: String, val otherName: String, val trigger: Boolean)

class PhysicsWorld(val scene: Scene, var gravity: Float = -18f) {
    val grounded = HashSet<String>()
    val events = mutableListOf<CollisionEvent>()
    private val activeContacts = HashSet<String>()

    private fun invMass(o: GameObject): Float {
        val p = o.physics ?: return 0f
        return if (p.bodyType == BodyType.DYNAMIC && p.mass > 0f) 1f / p.mass else 0f
    }

    fun step(dt: Float, is2D: Boolean) {
        events.clear()
        val bodies = scene.objects.filter { it.active && it.physics != null }
        // Integrate dynamic bodies.
        for (o in bodies) {
            val p = o.physics!!
            if (p.bodyType != BodyType.DYNAMIC) continue
            if (p.useGravity) p.velocity.y += gravity * p.gravityScale * dt
            o.transform.position += p.velocity * dt
        }
        grounded.clear()
        if (is2D) step2D(bodies, dt) else step3D(bodies, dt)
        enforceJoints()
        // Kinematic/dynamic transforms already written back (objects are the state).
    }

    /* ---------------- 2D solver ---------------- */
    private data class StaticBox(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float, val name: String, val id: String)

    private fun tileStatics(): List<StaticBox> {
        val out = mutableListOf<StaticBox>()
        val tmObj = scene.objects.firstOrNull { it.tilemap != null && it.active } ?: return out
        val tm = tmObj.tilemap!!
        val ox = tmObj.transform.position.x; val oy = tmObj.transform.position.y
        for (ty in 0 until tm.height) for (tx in 0 until tm.width) {
            if (tm.get(tx, ty) == 0) continue
            val s = tm.tileSize
            out.add(StaticBox(ox + tx * s, oy + ty * s, ox + (tx + 1) * s, oy + (ty + 1) * s, "Tilemap", tmObj.id + ":tile:$tx,$ty"))
        }
        return out
    }

    private fun step2D(bodies: List<GameObject>, dt: Float) {
        val dynamics = bodies.filter { it.physics!!.bodyType == BodyType.DYNAMIC }
        val statics = bodies.filter { it.physics!!.bodyType != BodyType.DYNAMIC }
        val tiles = tileStatics()
        // body vs tile
        for (o in dynamics) {
            val p = o.physics!!
            for (t in tiles) {
                val res = collide2DWithBox(o, t.minX, t.minY, t.maxX, t.maxY) ?: continue
                resolve2D(o, null, res.first, res.second, p.restitution, p.friction, 0f)
                fireOnce(o.id + "|" + t.id, CollisionEvent(o.id, t.id, t.name, false))
                if (res.first.y > 0.6f) grounded.add(o.id)
            }
        }
        // body vs body
        for (i in bodies.indices) for (j in i + 1 until bodies.size) {
            val a = bodies[i]; val b = bodies[j]
            if (a.physics!!.bodyType != BodyType.DYNAMIC && b.physics!!.bodyType != BodyType.DYNAMIC) continue
            val res = collide2DObjects(a, b) ?: continue
            val trigger = a.physics!!.isTrigger || b.physics!!.isTrigger
            if (!trigger) resolve2D(a, b, res.first, res.second, max(a.physics!!.restitution, b.physics!!.restitution), (a.physics!!.friction + b.physics!!.friction) / 2f, 0f)
            fireOnce(pairKey(a.id, b.id), CollisionEvent(a.id, b.id, b.name, trigger))
            fireOnce(pairKey(a.id, b.id), CollisionEvent(b.id, a.id, a.name, trigger))
            if (res.first.y > 0.6f && b.physics!!.bodyType != BodyType.DYNAMIC) grounded.add(a.id)
            if (res.first.y < -0.6f && a.physics!!.bodyType != BodyType.DYNAMIC) grounded.add(b.id)
        }
    }

    private fun pairKey(a: String, b: String) = if (a < b) "$a|$b" else "$b|$a"

    private fun fireOnce(key: String, ev: CollisionEvent) {
        if (activeContacts.add(key + ":" + ev.selfId)) events.add(ev)
    }

    private fun pruneContacts(bodies: List<GameObject>) {
        val alive = HashSet<String>()
        for (o in bodies) alive.add(o.id)
        activeContacts.retainAll { key -> key.split("|").take(2).all { alive.contains(it.substringBefore(":")) } }
    }

    /** Returns (normal pointing from box toward body, penetration) or null. */
    private fun collide2DWithBox(o: GameObject, minX: Float, minY: Float, maxX: Float, maxY: Float): Pair<Vec3, Float>? {
        val p = o.physics!!; val pos = o.transform.position
        val sx = p.size.x * o.transform.scale.x; val sy = p.size.y * o.transform.scale.y
        if (p.collider == ColliderType.CIRCLE || p.collider == ColliderType.SPHERE) {
            val r = max(sx, sy).let { if (it <= 0f) 0.35f else it }
            val cx = pos.x.coerceIn(minX, maxX); val cy = pos.y.coerceIn(minY, maxY)
            val dx = pos.x - cx; val dy = pos.y - cy
            val d2 = dx * dx + dy * dy
            if (d2 > r * r) return null
            if (d2 < 1e-9f) {
                // centre inside box: push along smallest exit
                val exits = listOf((pos.x - minX) to Vec3(-1f, 0f, 0f), (maxX - pos.x) to Vec3(1f, 0f, 0f), (pos.y - minY) to Vec3(0f, -1f, 0f), (maxY - pos.y) to Vec3(0f, 1f, 0f))
                val (pen, n) = exits.minByOrNull { it.first }!!
                return n to (pen + r)
            }
            val d = sqrt(d2); return Vec3(dx / d, dy / d, 0f) to (r - d)
        }
        // AABB vs AABB
        val ox = (sx + (maxX - minX) / 2f) - abs(pos.x - (minX + maxX) / 2f)
        val oy = (sy + (maxY - minY) / 2f) - abs(pos.y - (minY + maxY) / 2f)
        if (ox <= 0f || oy <= 0f) return null
        return if (ox < oy) Vec3(if (pos.x < (minX + maxX) / 2f) -1f else 1f, 0f, 0f) to ox
               else Vec3(0f, if (pos.y < (minY + maxY) / 2f) -1f else 1f, 0f) to oy
    }

    private fun collide2DObjects(a: GameObject, b: GameObject): Pair<Vec3, Float>? {
        val pa = a.physics!!; val pb = b.physics!!
        val aCircle = pa.collider == ColliderType.CIRCLE || pa.collider == ColliderType.SPHERE
        val bCircle = pb.collider == ColliderType.CIRCLE || pb.collider == ColliderType.SPHERE
        val posA = a.transform.position; val posB = b.transform.position
        if (aCircle && bCircle) {
            val ra = max(pa.size.x * a.transform.scale.x, pa.size.y * a.transform.scale.y)
            val rb = max(pb.size.x * b.transform.scale.x, pb.size.y * b.transform.scale.y)
            val dx = posB.x - posA.x; val dy = posB.y - posA.y
            val d2 = dx * dx + dy * dy; val rr = ra + rb
            if (d2 > rr * rr || d2 < 1e-12f) return null
            val d = sqrt(d2); return Vec3(dx / d, dy / d, 0f) to (rr - d)
        }
        if (aCircle) {
            val hx = pb.size.x * b.transform.scale.x; val hy = pb.size.y * b.transform.scale.y
            val res = collide2DWithBox(a, posB.x - hx, posB.y - hy, posB.x + hx, posB.y + hy) ?: return null
            return (-res.first) to res.second // normal from a toward b
        }
        if (bCircle) {
            val hx = pa.size.x * a.transform.scale.x; val hy = pa.size.y * a.transform.scale.y
            val res = collide2DWithBox(b, posA.x - hx, posA.y - hy, posA.x + hx, posA.y + hy) ?: return null
            return res.first to res.second // normal from a toward b (b pushed out of a)
        }
        val dx = posB.x - posA.x; val dy = posB.y - posA.y
        val ox = pa.size.x * a.transform.scale.x + pb.size.x * b.transform.scale.x - abs(dx)
        val oy = pa.size.y * a.transform.scale.y + pb.size.y * b.transform.scale.y - abs(dy)
        if (ox <= 0f || oy <= 0f) return null
        return if (ox < oy) Vec3(if (dx >= 0f) 1f else -1f, 0f, 0f) to ox
               else Vec3(0f, if (dy >= 0f) 1f else -1f, 0f) to oy
    }

    /** Impulse resolution. Normal points from A(static/b) toward dynamic body for tiles;
     *  for body pairs it points from A toward B. [n] is A->B direction. */
    private fun resolve2D(a: GameObject, b: GameObject?, n: Vec3, pen: Float, restitution: Float, friction: Float, unused: Float) {
        val pa = a.physics!!
        if (b == null) {
            // a is dynamic, hit static tile; n points from tile toward a.
            a.transform.position += n * pen
            val vn = pa.velocity.dot(n)
            if (vn < 0f) {
                val j = -(1f + restitution) * vn
                pa.velocity += n * j
                // friction: damp tangential velocity
                val tangent = Vec3(-n.y, n.x, 0f)
                val vt = pa.velocity.dot(tangent)
                pa.velocity -= tangent * (vt * friction.coerceIn(0f, 1f))
            }
            return
        }
        val pb = b.physics!!
        val ima = invMass(a); val imb = invMass(b); val imSum = ima + imb
        if (imSum <= 0f) return
        a.transform.position -= n * (pen * (ima / imSum))
        b.transform.position += n * (pen * (imb / imSum))
        val rel = pb.velocity - pa.velocity
        val vn = rel.dot(n)
        if (vn < 0f) {
            val j = -(1f + restitution) * vn / imSum
            pa.velocity -= n * (j * ima); pb.velocity += n * (j * imb)
            val tangent = Vec3(-n.y, n.x, 0f)
            val vt = rel.dot(tangent)
            val jt = -vt / imSum
            val maxF = j * friction
            val clamped = jt.coerceIn(-maxF, maxF)
            pa.velocity -= tangent * (clamped * ima); pb.velocity += tangent * (clamped * imb)
        }
    }

    /* ---------------- 3D solver ---------------- */
    fun boundsOf(o: GameObject): Pair<Vec3, Vec3> {
        val p = o.physics; val pos = o.transform.position; val s = o.transform.scale
        if (p == null || p.collider == ColliderType.SPHERE || p.collider == ColliderType.CIRCLE) {
            val r = 0.5f * max(s.x, max(s.y, s.z))
            return (pos - Vec3(r, r, r)) to (pos + Vec3(r, r, r))
        }
        val half = Vec3(p.size.x * s.x, p.size.y * s.y, p.size.z * s.z)
        return (pos - half) to (pos + half)
    }

    private fun step3D(bodies: List<GameObject>, dt: Float) {
        for (i in bodies.indices) for (j in i + 1 until bodies.size) {
            val a = bodies[i]; val b = bodies[j]
            val pa = a.physics!!; val pb = b.physics!!
            if (pa.bodyType != BodyType.DYNAMIC && pb.bodyType != BodyType.DYNAMIC) continue
            val (minA, maxA) = boundsOf(a); val (minB, maxB) = boundsOf(b)
            val overlap = Vec3(
                min(maxA.x, maxB.x) - max(minA.x, minB.x),
                min(maxA.y, maxB.y) - max(minA.y, minB.y),
                min(maxA.z, maxB.z) - max(minA.z, minB.z)
            )
            if (overlap.x <= 0f || overlap.y <= 0f || overlap.z <= 0f) continue
            val trigger = pa.isTrigger || pb.isTrigger
            // Choose min axis as normal (from A to B).
            val axis = when { overlap.x <= overlap.y && overlap.x <= overlap.z -> 0; overlap.y <= overlap.z -> 1; else -> 2 }
            val sign = if (axis == 0) (if (b.transform.position.x >= a.transform.position.x) 1f else -1f)
                       else if (axis == 1) (if (b.transform.position.y >= a.transform.position.y) 1f else -1f)
                       else (if (b.transform.position.z >= a.transform.position.z) 1f else -1f)
            val n = Vec3(if (axis == 0) sign else 0f, if (axis == 1) sign else 0f, if (axis == 2) sign else 0f)
            val pen = floatArrayOf(overlap.x, overlap.y, overlap.z)[axis]
            fireOnce(pairKey(a.id, b.id), CollisionEvent(a.id, b.id, b.name, trigger))
            fireOnce(pairKey(a.id, b.id), CollisionEvent(b.id, a.id, a.name, trigger))
            if (!trigger) {
                val ima = invMass(a); val imb = invMass(b); val sum = ima + imb
                if (sum > 0f) {
                    a.transform.position -= n * (pen * ima / sum)
                    b.transform.position += n * (pen * imb / sum)
                    val rel = pb.velocity - pa.velocity
                    val vn = rel.dot(n)
                    if (vn < 0f) {
                        val rest = max(pa.restitution, pb.restitution)
                        val jimp = -(1f + rest) * vn / sum
                        pa.velocity -= n * (jimp * ima); pb.velocity += n * (jimp * imb)
                        // Coulomb-ish friction on tangent
                        val tangentVel = rel - n * vn
                        val mu = (pa.friction + pb.friction) / 2f
                        pa.velocity += tangentVel * (mu * ima / sum * 0.5f)
                        pb.velocity -= tangentVel * (mu * imb / sum * 0.5f)
                    }
                }
            }
            if (axis == 1 && sign < 0f && pb.bodyType != BodyType.DYNAMIC) grounded.add(a.id)
            if (axis == 1 && sign > 0f && pa.bodyType != BodyType.DYNAMIC) grounded.add(b.id)
        }
        pruneContacts(bodies)
        terrainGround(bodies, dt)
    }


    /** Heightfield collision: dynamic bodies rest/bounce on sculpted terrain surfaces. */
    private fun terrainGround(bodies: List<GameObject>, dt: Float) {
        for (tObj in scene.objects) {
            val tm = tObj.terrain ?: continue
            if (!tObj.active) continue
            val w = scene.worldOf(tObj)
            val halfW = tm.width * tm.cellSize / 2f
            val halfH = tm.height * tm.cellSize / 2f
            for (o in bodies) {
                val p = o.physics ?: continue
                if (p.bodyType != BodyType.DYNAMIC || p.isTrigger) continue
                val lx = o.transform.position.x - w.position.x
                val lz = o.transform.position.z - w.position.z
                if (kotlin.math.abs(lx) > halfW || kotlin.math.abs(lz) > halfH) continue
                val (mn, mx) = boundsOf(o)
                val halfY = (mx.y - mn.y) / 2f
                val gy = w.position.y + tm.heightAtLocal(lx, lz)
                val groundY = gy + halfY
                if (o.transform.position.y < groundY) {
                    o.transform.position.y = groundY
                    if (p.velocity.y < 0f) {
                        p.velocity.y = -p.velocity.y * p.restitution
                        if (kotlin.math.abs(p.velocity.y) < 0.5f) p.velocity.y = 0f
                    }
                    val damp = (1f - (p.friction * 6f * dt)).coerceIn(0.05f, 1f)
                    if (p.velocity.y == 0f) { p.velocity.x *= damp; p.velocity.z *= damp }
                    grounded.add(o.id)
                    fireOnce(pairKey(o.id, tObj.id), CollisionEvent(o.id, tObj.id, tObj.name, false))
                }
            }
        }
    }

    /** Distance joints: positional projection + radial velocity removal, split by inverse mass. */
    fun enforceJoints() {
        for (j in scene.joints) {
            val a = scene.find(j.aId) ?: continue
            val b = scene.find(j.bId) ?: continue
            if (!a.active || !b.active || a.physics == null || b.physics == null) continue
            val ima = invMass(a); val imb = invMass(b); val sum = ima + imb
            if (sum <= 0f) continue
            val delta = b.transform.position - a.transform.position
            val dist = delta.length()
            if (dist < 1e-6f) continue
            if (j.restLength < 0f) { j.restLength = dist; continue }
            val dir = delta * (1f / dist)
            val err = (dist - j.restLength)
            val corr = dir * (err * j.stiffness)
            a.transform.position += corr * (ima / sum)
            b.transform.position -= corr * (imb / sum)
            val pa = a.physics!!; val pb = b.physics!!
            val rel = (pb.velocity - pa.velocity).dot(dir)
            val imp = rel * j.stiffness
            pa.velocity += dir * (imp * ima / sum)
            pb.velocity -= dir * (imp * imb / sum)
        }
    }

    /* ---------------- Queries ---------------- */
    data class Hit(val obj: GameObject, val dist: Float, val point: Vec3)

    fun raycast(origin: Vec3, dir: Vec3, maxDist: Float = 100f, is2D: Boolean = false): Hit? {
        var best: Hit? = null
        for (o in scene.objects) {
            if (!o.active || o.physics == null) continue
            if (o.physics!!.isTrigger) continue
            if (is2D) {
                val p = o.physics!!; val pos = o.transform.position
                val r = max(p.size.x * o.transform.scale.x, p.size.y * o.transform.scale.y)
                val t = if (p.collider == ColliderType.CIRCLE || p.collider == ColliderType.SPHERE)
                    rayHitSphere(Ray(origin, dir), Vec3(pos.x, pos.y, 0f), r)
                else {
                    val hx = p.size.x * o.transform.scale.x; val hy = p.size.y * o.transform.scale.y
                    rayHitAabb(Ray(origin, dir), Vec3(pos.x - hx, pos.y - hy, -1f), Vec3(pos.x + hx, pos.y + hy, 1f))
                }
                if (t >= 0f && t <= maxDist && (best == null || t < best.dist)) best = Hit(o, t, origin + dir * t)
            } else {
                val (mn, mx) = boundsOf(o)
                val t = rayHitAabb(Ray(origin, dir), mn, mx)
                if (t >= 0f && t <= maxDist && (best == null || t < best.dist)) best = Hit(o, t, origin + dir * t)
            }
        }
        if (is2D) {
            for (t in tileStatics()) {
                val hit = rayHitAabb(Ray(origin, dir), Vec3(t.minX, t.minY, -1f), Vec3(t.maxX, t.maxY, 1f))
                if (hit >= 0f && hit <= maxDist && (best == null || hit < best.dist)) {
                    val tmObj = scene.objects.first { it.tilemap != null }
                    best = Hit(tmObj, hit, origin + dir * hit)
                }
            }
        }
        return best
    }

    fun isGrounded(obj: GameObject): Boolean = grounded.contains(obj.id)
}

/* ---------------- A* navigation over a blocked grid ---------------- */
fun findPath(blocked: (x: Int, y: Int) -> Boolean, width: Int, height: Int, sx: Int, sy: Int, gx: Int, gy: Int): List<Pair<Int, Int>> {
    if (sx == gx && sy == gy) return listOf(sx to sy)
    val open = java.util.PriorityQueue<Triple<Float, Int, Int>>(compareBy { it.first })
    val came = HashMap<Pair<Int, Int>, Pair<Int, Int>?>()
    val gScore = HashMap<Pair<Int, Int>, Float>()
    fun h(x: Int, y: Int) = abs(x - gx) + abs(y - gy)
    open.add(Triple(h(sx, sy).toFloat(), sx, sy))
    gScore[sx to sy] = 0f; came[sx to sy] = null
    val dirs = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    var guard = 0
    while (open.isNotEmpty() && guard++ < width * height * 4) {
        val (_, cx, cy) = open.poll()
        if (cx == gx && cy == gy) {
            val path = mutableListOf<Pair<Int, Int>>()
            var cur: Pair<Int, Int>? = cx to cy
            while (cur != null) { path.add(cur); cur = came[cur] }
            return path.reversed()
        }
        val g = gScore[cx to cy] ?: continue
        for ((dx, dy) in dirs) {
            val nx = cx + dx; val ny = cy + dy
            if (nx !in 0 until width || ny !in 0 until height) continue
            if (blocked(nx, ny) && !(nx == gx && ny == gy)) continue
            val ng = g + 1f
            if (ng < (gScore[nx to ny] ?: Float.POSITIVE_INFINITY)) {
                gScore[nx to ny] = ng; came[nx to ny] = cx to cy
                open.add(Triple(ng + h(nx, ny), nx, ny))
            }
        }
    }
    return emptyList()
}
