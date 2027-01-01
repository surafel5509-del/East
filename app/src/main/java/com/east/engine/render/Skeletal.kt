package com.east.engine.render

import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.quatSlerp

/**
 * A sampled skeleton pose: per-joint local translation / quaternion / scale.
 * Poses are the unit of blending — crossfades blend poses (lerp + slerp),
 * never matrices, so proportions stay sane mid-transition.
 */
class Pose(val pos: Array<Vec3>, val rot: Array<FloatArray>, val scl: Array<Vec3>)

/**
 * Samples a [SkeletalData] skeleton and produces per-joint skinning matrices
 * (world * inverseBind) for the GPU skinning shader. Pure Kotlin —
 * unit-testable without GL.
 *
 * Sampling: each channel overrides one joint's local TRS (starting from the
 * rest pose) with LINEAR/STEP keyframe interpolation (quaternion slerp for
 * rotations) or CUBICSPLINE Hermite interpolation for translation/scale
 * (rotation tangents are approximated by slerp — glTF cubic rotation uses
 * spherical tangents which this engine intentionally approximates).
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

    private val world = Array(data.jointCount) { Mat4.identity() }

    /** Sample [clip] at time [t] into a fresh [Pose]. [wrap]=true loops the clip; false clamps at the ends. */
    fun samplePose(clip: AnimationClipData?, t: Float, wrap: Boolean = true): Pose {
        val pos = Array(data.jointCount) { data.restPos[it] }
        val rot = Array(data.jointCount) { data.restRot[it] }
        val scl = Array(data.jointCount) { data.restScale[it] }
        if (clip != null && clip.channels.isNotEmpty()) {
            var tt = t
            if (clip.duration > 0f) {
                tt = if (wrap) {
                    var w = t % clip.duration
                    if (w < 0f) w += clip.duration
                    w
                } else t.coerceIn(0f, clip.duration)
            } else tt = 0f
            for (ch in clip.channels) {
                if (ch.joint !in 0 until data.jointCount) continue
                applyChannel(ch, tt, pos, rot, scl)
            }
        }
        return Pose(pos, rot, scl)
    }

    private fun applyChannel(ch: AnimChannelData, t: Float, pos: Array<Vec3>, rot: Array<FloatArray>, scl: Array<Vec3>) {
        val stride = if (ch.path == "rotation") 4 else 3
        if (ch.times.isEmpty()) return
        val seg = segment(ch.times, t)
        val i0 = seg.first; val f = seg.second; val i1 = seg.third
        val dtKey = if (i1 > i0) ch.times[i1] - ch.times[i0] else 0f
        val isLerp = !ch.step && !ch.cubic && f > 0f
        when (ch.path) {
            "translation", "scale" -> {
                val target = if (ch.path == "translation") pos else scl
                target[ch.joint] = when {
                    ch.cubic && f > 0f -> hermite(ch, i0, i1, f, dtKey, stride)
                    isLerp -> lerpV(vecAt(ch.values, i0, stride, ch.cubic), vecAt(ch.values, i1, stride, ch.cubic), f)
                    else -> vecAt(ch.values, i0, stride, ch.cubic)
                }
            }
            "rotation" -> {
                val a = quatAt(ch.values, i0, ch.cubic); val b = quatAt(ch.values, i1, ch.cubic)
                rot[ch.joint] = if (!ch.step && f > 0f) quatSlerp(a, b, f) else a
            }
        }
    }

    /** Cubic Hermite between key i0 (out-tangent) and i1 (in-tangent). */
    private fun hermite(ch: AnimChannelData, i0: Int, i1: Int, t: Float, dt: Float, stride: Int): Vec3 {
        val v0 = vecAt(ch.values, i0, stride, true)
        val v1 = vecAt(ch.values, i1, stride, true)
        val out0 = vecAt(ch.values, i0, stride, true, part = 2)
        val in1 = vecAt(ch.values, i1, stride, true, part = 0)
        val t2 = t * t; val t3 = t2 * t
        val h00 = 2f * t3 - 3f * t2 + 1f
        val h10 = t3 - 2f * t2 + t
        val h01 = -2f * t3 + 3f * t2
        val h11 = t3 - t2
        return Vec3(
            h00 * v0.x + h10 * dt * out0.x + h01 * v1.x + h11 * dt * in1.x,
            h00 * v0.y + h10 * dt * out0.y + h01 * v1.y + h11 * dt * in1.y,
            h00 * v0.z + h10 * dt * out0.z + h01 * v1.z + h11 * dt * in1.z
        )
    }

    /** Blend two poses: w=0 → [a], w=1 → [b]. Rotations slerp, vectors lerp. */
    fun blendPoses(a: Pose, b: Pose, w: Float): Pose {
        val ww = w.coerceIn(0f, 1f)
        val n = data.jointCount
        val pos = Array(n) { lerpV(a.pos[it], b.pos[it], ww) }
        val scl = Array(n) { lerpV(a.scl[it], b.scl[it], ww) }
        val rot = Array(n) { quatSlerp(a.rot[it], b.rot[it], ww) }
        return Pose(pos, rot, scl)
    }

    /** Compose a pose into skinning matrices (world * inverseBind per joint). */
    fun poseToSkin(pose: Pose): List<FloatArray> {
        for (j in order) {
            val local = Mat4.fromQuatTRS(pose.pos[j], pose.rot[j], pose.scl[j])
            val p = data.parents[j]
            world[j] = if (p in 0 until data.jointCount) Mat4.multiply(world[p], local) else local
        }
        return (0 until data.jointCount).map { j -> Mat4.multiply(world[j], data.inverseBind[j]) }
    }


    /** Convenience: skin matrices for a single clip (used by tests). */
    fun sample(clip: AnimationClipData?, t: Float, wrap: Boolean = true): List<FloatArray> =
        poseToSkin(samplePose(clip, t, wrap))

    /** Crossfade: skin matrices blending [fromClip] at [fromT] into [clip] at [t] by [w] (0..1). */
    fun sampleBlended(clip: AnimationClipData?, t: Float, wrap: Boolean, fromClip: AnimationClipData?, fromT: Float, w: Float): List<FloatArray> {
        if (fromClip == null || w >= 1f) return sample(clip, t, wrap)
        if (w <= 0f) return sample(fromClip, fromT, true)
        val a = samplePose(fromClip, fromT, true)
        val b = samplePose(clip, t, wrap)
        return poseToSkin(blendPoses(a, b, w))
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

    /**
     * Vector at keyframe [key]. For CUBICSPLINE data, [part] selects
     * 0=in-tangent, 1=value, 2=out-tangent within the key's 3*stride block.
     */
    private fun vecAt(values: FloatArray, key: Int, stride: Int, cubic: Boolean, part: Int = 1): Vec3 {
        val block = if (cubic) key * stride * 3 + part * stride else key * stride
        val o = block.coerceIn(0, maxOf(0, values.size - stride))
        return Vec3(values[o], values[o + 1], values[o + 2])
    }

    private fun quatAt(values: FloatArray, key: Int, cubic: Boolean): FloatArray {
        val block = if (cubic) key * 12 + 4 else key * 4
        val o = block.coerceIn(0, maxOf(0, values.size - 4))
        return floatArrayOf(values[o], values[o + 1], values[o + 2], values[o + 3])
    }

    private fun lerpV(a: Vec3, b: Vec3, t: Float): Vec3 = Vec3(
        a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t
    )
}
