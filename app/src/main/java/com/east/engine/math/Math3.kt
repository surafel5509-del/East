package com.east.engine.math

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** EAST core math (pure Kotlin, JVM-testable). Mat4 is column-major, OpenGL convention. */
data class Vec3(var x: Float = 0f, var y: Float = 0f, var z: Float = 0f) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3): Vec3 = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 { val l = length(); return if (l > 1e-9f) this * (1f / l) else Vec3(0f, 1f, 0f) }
    fun copyMutable() = Vec3(x, y, z)
    companion object { val ZERO = Vec3(); val ONE = Vec3(1f, 1f, 1f); val UP = Vec3(0f, 1f, 0f) }
}

fun clamp(v: Float, lo: Float, hi: Float): Float = v.coerceIn(lo, hi)
fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
fun deg2rad(d: Float): Float = (d * PI / 180f).toFloat()

object Mat4 {
    fun identity(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f
    )

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(16)
        for (c in 0..3) for (r in 0..3) {
            var s = 0f
            for (k in 0..3) s += a[k * 4 + r] * b[c * 4 + k]
            o[c * 4 + r] = s
        }
        return o
    }

    fun perspective(fovyDeg: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1f / tan(deg2rad(fovyDeg) / 2f)
        val o = FloatArray(16)
        o[0] = f / aspect; o[5] = f
        o[10] = (far + near) / (near - far); o[11] = -1f
        o[14] = (2f * far * near) / (near - far)
        return o
    }

    fun ortho(l: Float, r: Float, b: Float, t: Float, n: Float, f: Float): FloatArray {
        val o = identity()
        o[0] = 2f / (r - l); o[5] = 2f / (t - b); o[10] = -2f / (f - n)
        o[12] = -(r + l) / (r - l); o[13] = -(t + b) / (t - b); o[14] = -(f + n) / (f - n)
        return o
    }

    fun lookAt(eye: Vec3, target: Vec3, up: Vec3): FloatArray {
        val z = (eye - target).normalized()
        val x = up.cross(z).normalized()
        val y = z.cross(x)
        val o = identity()
        o[0] = x.x; o[1] = y.x; o[2] = z.x
        o[4] = x.y; o[5] = y.y; o[6] = z.y
        o[8] = x.z; o[9] = y.z; o[10] = z.z
        o[12] = -x.dot(eye); o[13] = -y.dot(eye); o[14] = -z.dot(eye)
        return o
    }

    private fun rotX(aRad: Float): FloatArray {
        val o = identity(); val c = cos(aRad); val s = sin(aRad)
        o[5] = c; o[6] = s; o[9] = -s; o[10] = c; return o
    }
    private fun rotY(aRad: Float): FloatArray {
        val o = identity(); val c = cos(aRad); val s = sin(aRad)
        o[0] = c; o[2] = -s; o[8] = s; o[10] = c; return o
    }
    private fun rotZ(aRad: Float): FloatArray {
        val o = identity(); val c = cos(aRad); val s = sin(aRad)
        o[0] = c; o[1] = s; o[4] = -s; o[5] = c; return o
    }

    /** Euler degrees (Y then X then Z), scale, translate: T * Ry*Rx*Rz * S */
    fun fromTRS(p: Vec3, rotDeg: Vec3, s: Vec3): FloatArray {
        var r = rotY(deg2rad(rotDeg.y))
        r = multiply(r, rotX(deg2rad(rotDeg.x)))
        r = multiply(r, rotZ(deg2rad(rotDeg.z)))
        val sc = identity(); sc[0] = s.x; sc[5] = s.y; sc[10] = s.z
        val m = multiply(r, sc)
        m[12] = p.x; m[13] = p.y; m[14] = p.z
        return m
    }

    /** General 4x4 inverse (Gauss-Jordan). Returns identity for singular matrices. */
    fun invert(m: FloatArray): FloatArray {
        val a = Array(4) { r -> FloatArray(8) { c -> if (c < 4) m[c * 4 + r] else if (c - 4 == r) 1f else 0f } }
        for (col in 0..3) {
            var piv = col
            for (r in col + 1..3) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
            if (abs(a[piv][col]) < 1e-12f) return identity()
            if (piv != col) { val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp }
            val d = a[col][col]
            for (c in 0..7) a[col][c] /= d
            for (r in 0..3) {
                if (r == col) continue
                val f = a[r][col]
                if (f != 0f) for (c in 0..7) a[r][c] -= f * a[col][c]
            }
        }
        val o = FloatArray(16)
        for (r in 0..3) for (c in 0..3) o[c * 4 + r] = a[r][c + 4]
        return o
    }

    /** Quaternion (x,y,z,w) to rotation matrix, column-major. */
    fun quatToMat(q: FloatArray): FloatArray {
        val len = sqrt(q[0]*q[0] + q[1]*q[1] + q[2]*q[2] + q[3]*q[3])
        val x = if (len > 1e-9f) q[0]/len else 0f; val y = if (len > 1e-9f) q[1]/len else 0f
        val z = if (len > 1e-9f) q[2]/len else 0f; val w = if (len > 1e-9f) q[3]/len else 0f
        val xx = x*x; val yy = y*y; val zz = z*z; val xy = x*y; val xz = x*z; val yz = y*z; val wx = w*x; val wy = w*y; val wz = w*z
        return floatArrayOf(
            1f-2f*(yy+zz), 2f*(xy+wz), 2f*(xz-wy), 0f,
            2f*(xy-wz), 1f-2f*(xx+zz), 2f*(yz+wx), 0f,
            2f*(xz+wy), 2f*(yz-wx), 1f-2f*(xx+yy), 0f,
            0f, 0f, 0f, 1f
        )
    }

    /** T * R(quat) * S — the glTF node transform composition. */
    fun fromQuatTRS(p: Vec3, q: FloatArray, s: Vec3): FloatArray {
        val r = quatToMat(q)
        val o = FloatArray(16)
        o[0]=r[0]*s.x; o[1]=r[1]*s.x; o[2]=r[2]*s.x; o[3]=0f
        o[4]=r[4]*s.y; o[5]=r[5]*s.y; o[6]=r[6]*s.y; o[7]=0f
        o[8]=r[8]*s.z; o[9]=r[9]*s.z; o[10]=r[10]*s.z; o[11]=0f
        o[12]=p.x; o[13]=p.y; o[14]=p.z; o[15]=1f
        return o
    }

    fun transformPoint(m: FloatArray, p: Vec3): Vec3 {
        val w = (m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]).let { if (abs(it) < 1e-9f) 1f else it }
        return Vec3(
            (m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]) / w,
            (m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]) / w,
            (m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14]) / w
        )
    }
}

/** Quaternion helpers (x,y,z,w) used by skeletal animation. */
fun quatAxisAngle(x: Float, y: Float, z: Float, rad: Float): FloatArray {
    val h = rad * 0.5f; val s = sin(h)
    return floatArrayOf(x * s, y * s, z * s, cos(h))
}

/** Hamilton product a*b (applies b first, then a). */
fun quatMul(a: FloatArray, b: FloatArray): FloatArray {
    val ax = a[0]; val ay = a[1]; val az = a[2]; val aw = a[3]
    val bx = b[0]; val by = b[1]; val bz = b[2]; val bw = b[3]
    return floatArrayOf(
        aw * bx + ax * bw + ay * bz - az * by,
        aw * by - ax * bz + ay * bw + az * bx,
        aw * bz + ax * by - ay * bx + az * bw,
        aw * bw - ax * bx - ay * by - az * bz
    )
}

fun quatSlerp(a: FloatArray, b: FloatArray, t: Float): FloatArray {
    var dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
    var bb = b
    if (dot < 0f) { dot = -dot; bb = floatArrayOf(-b[0], -b[1], -b[2], -b[3]) }
    if (dot > 0.9995f) {
        val o = FloatArray(4) { a[it] + t * (bb[it] - a[it]) }
        val l = sqrt(o[0]*o[0] + o[1]*o[1] + o[2]*o[2] + o[3]*o[3])
        return if (l > 1e-9f) FloatArray(4) { o[it] / l } else a.copyOf()
    }
    val theta = acos(dot.coerceIn(-1f, 1f)); val st = sin(theta)
    val wa = sin((1f - t) * theta) / st; val wb = sin(t * theta) / st
    return floatArrayOf(a[0]*wa + bb[0]*wb, a[1]*wa + bb[1]*wb, a[2]*wa + bb[2]*wb, a[3]*wa + bb[3]*wb)
}

data class Ray(val origin: Vec3, val dir: Vec3)

fun rayFromCamera(eye: Vec3, target: Vec3, up: Vec3, fovyDeg: Float, aspect: Float, ndcX: Float, ndcY: Float): Ray {
    val fwd = (target - eye).normalized()
    val right = fwd.cross(up).normalized()
    val trueUp = right.cross(fwd)
    val t = tan(deg2rad(fovyDeg) / 2f)
    val dir = (fwd + right * (ndcX * t * aspect) + trueUp * (ndcY * t)).normalized()
    return Ray(eye.copyMutable(), dir)
}

fun rayHitSphere(r: Ray, c: Vec3, radius: Float): Float {
    val oc = c - r.origin
    val tc = oc.dot(r.dir)
    if (tc < 0f) return -1f
    val d2 = oc.dot(oc) - tc * tc
    val r2 = radius * radius
    if (d2 > r2) return -1f
    return tc - sqrt((r2 - d2).coerceAtLeast(0f))
}

fun rayHitAabb(r: Ray, min: Vec3, max: Vec3): Float {
    var tmin = 0f; var tmax = Float.POSITIVE_INFINITY
    val o = floatArrayOf(r.origin.x, r.origin.y, r.origin.z)
    val d = floatArrayOf(r.dir.x, r.dir.y, r.dir.z)
    val lo = floatArrayOf(min.x, min.y, min.z)
    val hi = floatArrayOf(max.x, max.y, max.z)
    for (i in 0..2) {
        if (abs(d[i]) < 1e-9f) { if (o[i] < lo[i] || o[i] > hi[i]) return -1f; continue }
        var t1 = (lo[i] - o[i]) / d[i]; var t2 = (hi[i] - o[i]) / d[i]
        if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
        if (t1 > tmin) tmin = t1
        if (t2 < tmax) tmax = t2
        if (tmin > tmax) return -1f
    }
    return tmin
}

/** Parse "#rrggbb" or "#aarrggbb" to float RGBA 0..1. */
fun parseColor(hex: String): FloatArray {
    val s = hex.removePrefix("#")
    fun byteAt(i: Int) = (s.substring(i, i + 2).toIntOrNull(16) ?: 0) / 255f
    return try {
        when (s.length) {
            6 -> floatArrayOf(byteAt(0), byteAt(2), byteAt(4), 1f)
            8 -> floatArrayOf(byteAt(2), byteAt(4), byteAt(6), byteAt(0))
            else -> floatArrayOf(1f, 1f, 1f, 1f)
        }
    } catch (e: Exception) { floatArrayOf(1f, 1f, 1f, 1f) }
}
