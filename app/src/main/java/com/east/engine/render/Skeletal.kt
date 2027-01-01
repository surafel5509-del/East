package com.east.engine.render

import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.quatSlerp
import kotlin.math.max

/**
 * Samples a [SkeletalData] skeleton at a clip-local time and produces the
 * per-joint skinning matrices (world * inverseBind) consumed by the GPU
 * skinning vertex shader. Pure Kotlin — unit-testable without GL.
 *
 * Sampling: each channel overrides one joint's local translation/rotation/
 * scale (starting from the rest pose), linearly interpolating vectors and
 * slerping quaternions between keyframes (STEP channels hold). World
 * matrices are composed parent-first; times wrap at the clip duration.
 */
class AnimationPlayer(val data: SkeletalData) {

    /** Joint evaluation order (parents strictly before children). */
    private val order: IntArray = run {
        val depth = IntArray(data.jointCount) { -1 }
        fun dep(j: Int): Int {
            if (depth[j] >= 0) return depth[j]
            val p = data.parents[j]
            depth[j] = if (p < 0 || p >= data.jointCount) 0 else dep(p) + 1
            return depth[j]
        }
        (0 until data.jointCount).sortedBy { dep(it) }.toIntArray()
    }

    private val localsPos = Array(data.jointCount) { Vec3(0f, 0f, 0f) }
    private val localsRot = Array(data.jointCount) { floatArrayOf(0f, 0f, 0f, 1f) }
    private val localsScl = Array(data.jointCount) { Vec3(1f, 1f, 1f) }
    private val world = Array(data.jointCount) { Mat4.identity() }

    /** Skin matrices for [clip] at time [t] (seconds). Null clip = rest pose. */
    fun sample(clip: AnimationClipData?, t: Float): List<FloatArray> {
        for (j in 0 until data.jointCount) {
            localsPos[j] = data.restPos[j]
            localsRot[j] = data.restRot[j]
            localsScl[j] = data.restScale[j]
        }
        if (clip != null && clip.channels.isNotEmpty()) {
            val tt = if (clip.duration > 0f) {
                var w = t % clip.duration
                if (w < 0f) w += clip.duration
                w
            } else 0f
            for (ch in clip.channels) {
                if (ch.joint !in 0 until data.jointCount) continue
                val stride = when (ch.path) { "rotation" -> 4; else -> 3 }
                if (ch.times.isEmpty() || ch.values.size < stride) continue
                val seg = segment(ch.times, tt)
                val v0 = seg.first; val v1 = seg.third
                val isLerp = !ch.step && seg.second > 0f
                when (ch.path) {
                    "translation" -> {
                        val a = vecAt(ch.values, v0, 3); val b = vecAt(ch.values, v1, 3)
                        localsPos[ch.joint] = if (isLerp) lerpV(a, b, seg.second) else a
                    }
                    "scale" -> {
                        val a = vecAt(ch.values, v0, 3); val b = vecAt(ch.values, v1, 3)
                        localsScl[ch.joint] = if (isLerp) lerpV(a, b, seg.second) else a
                    }
                    "rotation" -> {
                        val a = quatAt(ch.values, v0); val b = quatAt(ch.values, v1)
                        localsRot[ch.joint] = if (isLerp) quatSlerp(a, b, seg.second) else a
                    }
                }
            }
        }
        for (j in order) {
            val local = Mat4.fromQuatTRS(localsPos[j], localsRot[j], localsScl[j])
            val p = data.parents[j]
            world[j] = if (p in 0 until data.jointCount) Mat4.multiply(world[p], local) else local
        }
        return (0 until data.jointCount).map { j -> Mat4.multiply(world[j], data.inverseBind[j]) }
    }

    /** CPU skinning for one vertex — used by tests and as a reference for the GPU path. */
    fun applySkin(p: Vec3, jointIndices: IntArray, offset: Int, weights: FloatArray, mats: List<FloatArray>): Vec3 {
        var x = 0f; var y = 0f; var z = 0f; var wSum = 0f
        for (k in 0 until 4) {
            val j = jointIndices[offset + k]
            val w = weights[offset + k]
            if (w <= 0f || j !in mats.indices) continue
            val m = mats[j]
            x += w * (m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12])
            y += w * (m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13])
            z += w * (m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14])
            wSum += w
        }
        if (wSum <= 1e-9f) return p
        return Vec3(x / wSum, y / wSum, z / wSum)
    }

    /** Returns (indexA, lerpFactor, indexB): factor 0 when before first/at key/holding. */
    private fun segment(times: FloatArray, t: Float): Triple<Int, Float, Int> {
        if (t <= times[0]) return Triple(0, 0f, 0)
        for (i in 0 until times.size - 1) {
            if (t < times[i + 1]) {
                val span = times[i + 1] - times[i]
                val f = if (span > 1e-9f) ((t - times[i]) / span).coerceIn(0f, 1f) else 0f
                return Triple(i, f, i + 1)
            }
        }
        val last = times.size - 1
        return Triple(last, 0f, last)
    }

    private fun vecAt(values: FloatArray, key: Int, stride: Int): Vec3 {
        val o = minOf(key * stride, values.size - stride)
        return Vec3(values[o], values[o + 1], values[o + 2])
    }

    private fun quatAt(values: FloatArray, key: Int): FloatArray {
        val o = minOf(key * 4, values.size - 4)
        return floatArrayOf(values[o], values[o + 1], values[o + 2], values[o + 3])
    }

    private fun lerpV(a: Vec3, b: Vec3, t: Float): Vec3 = Vec3(
        a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t
    )
}
