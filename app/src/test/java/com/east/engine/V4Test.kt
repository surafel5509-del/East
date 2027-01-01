package com.east.engine

import com.east.engine.engine.Runtime
import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.model.AnimMachineDef
import com.east.engine.model.AnimMachineEvaluator
import com.east.engine.model.AnimStateDef
import com.east.engine.model.AnimTransitionDef
import com.east.engine.model.GameObject
import com.east.engine.model.Project
import com.east.engine.model.SkeletalDef
import com.east.engine.model.VLink
import com.east.engine.model.VNode
import com.east.engine.model.VisualScriptDef
import com.east.engine.render.AnimationPlayer
import com.east.engine.render.AnimChannelData
import com.east.engine.render.AnimationClipData
import com.east.engine.render.MeshData
import com.east.engine.render.SkeletalData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V4Test {

    private fun oneJointData(): SkeletalData = SkeletalData(
        mesh = MeshData(FloatArray(3), FloatArray(3), FloatArray(2), null),
        jointNames = listOf("j"),
        inverseBind = listOf(Mat4.identity()),
        parents = listOf(-1),
        restPos = listOf(Vec3(0f, 0f, 0f)),
        restRot = listOf(floatArrayOf(0f, 0f, 0f, 1f)),
        restScale = listOf(Vec3(1f, 1f, 1f))
    )

    private fun constClip(name: String, path: String, v: FloatArray): AnimationClipData {
        val stride = if (path == "rotation") 4 else 3
        val values = FloatArray(stride * 2)
        System.arraycopy(v, 0, values, 0, stride)
        System.arraycopy(v, 0, values, stride, stride)
        return AnimationClipData(name, 1f, listOf(AnimChannelData(0, path, floatArrayOf(0f, 1f), values, false)))
    }

    @Test fun poseBlending() {
        val player = AnimationPlayer(oneJointData())
        val a = constClip("a", "translation", floatArrayOf(0f, 0f, 0f))
        val b = constClip("b", "translation", floatArrayOf(2f, 0f, 0f))
        val mats = player.sampleBlended(b, 0f, true, a, 0f, 0.25f)
        assertEquals(0.5f, mats[0][12], 1e-4f)
        // Rotation slerp midpoint: identity -> Rz90 at w=0.5 gives sin45 in m[1].
        val s45 = (Math.sqrt(2.0) / 2.0).toFloat()
        val ra = constClip("ra", "rotation", floatArrayOf(0f, 0f, 0f, 1f))
        val rb = constClip("rb", "rotation", floatArrayOf(0f, 0f, s45, s45))
        val rm = player.sampleBlended(rb, 0f, true, ra, 0f, 0.5f)
        assertEquals(s45, rm[0][1], 1e-3f)
    }

    @Test fun cubicHermiteTranslation() {
        val player = AnimationPlayer(oneJointData())
        // keys: k0 val(0,0,0) out(2,0,0); k1 in(0,0,0) val(2,0,0) out(0,0,0)
        val values = floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 2f, 0f, 0f,
            0f, 0f, 0f, 2f, 0f, 0f, 0f, 0f, 0f
        )
        val clip = AnimationClipData("c", 1f, listOf(
            AnimChannelData(0, "translation", floatArrayOf(0f, 1f), values, false, true)))
        val mats = player.sample(clip, 0.5f)
        // h00*0 + h10(0.5)*1*2 + h01(0.5)*2 = 0.125*2 + 0.5*2 = 1.25
        assertEquals(1.25f, mats[0][12], 1e-4f)
        val end = player.sample(clip, 1f, wrap = false)
        assertEquals(2f, end[0][12], 1e-4f)
    }

    private fun twoStateMachine(): AnimMachineDef {
        val am = AnimMachineDef()
        am.states.add(AnimStateDef("Idle", "idle", 1f, true))
        am.states.add(AnimStateDef("Run", "run", 1f, true))
        am.entryState = "Idle"
        return am
    }

    @Test fun machineConditionTransition() {
        val am = twoStateMachine()
        am.transitions.add(AnimTransitionDef("Idle", "Run", 0.3f, false, 0.85f, true, "speed", ">", 0.5f))
        val ev = AnimMachineEvaluator(am)
        assertEquals("Idle", ev.current)
        assertTrue(ev.update(0.1f, mapOf("idle" to 1f)) == null)
        ev.setParam("speed", 1f)
        val tr = ev.update(0.016f, mapOf("idle" to 1f))
        assertTrue(tr != null)
        assertEquals("Run", tr!!.to)
        assertEquals(0.3f, tr.duration, 1e-6f)
        assertEquals("Run", ev.current)
        assertEquals(0f, ev.stateTime, 1e-6f)
    }

    @Test fun machineExitTimeTransition() {
        val am = twoStateMachine()
        am.transitions.add(AnimTransitionDef("Idle", "Run", 0.2f, true, 0.5f, false, "", ">", 0f))
        val ev = AnimMachineEvaluator(am)
        val durs = mapOf("idle" to 2f, "run" to 1f)
        assertTrue(ev.update(0.9f, durs) == null)         // 0.45 < 0.5
        val tr = ev.update(0.2f, durs)                     // 0.55 >= 0.5
        assertTrue(tr != null && tr.to == "Run")
    }

    @Test fun machineManualPlayUsesDeclaredDuration() {
        val am = twoStateMachine()
        am.transitions.add(AnimTransitionDef("Idle", "Run", 0.7f))
        val ev = AnimMachineEvaluator(am)
        ev.requestPlay("Run")
        val tr = ev.update(0.016f, emptyMap())
        assertTrue(tr != null)
        assertEquals(0.7f, tr!!.duration, 1e-6f)
    }

    private fun walkerWithMachine(): Pair<Project, GameObject> {
        val proj = Project("v4")
        val walker = GameObject(name = "Walker", skeletal = SkeletalDef(rig = "builtin", clip = "Walk"))
        val am = AnimMachineDef()
        am.states.add(AnimStateDef("Idle", "Walk", 0.2f, true))
        am.states.add(AnimStateDef("Run", "Walk", 1f, true))
        am.entryState = "Idle"
        am.transitions.add(AnimTransitionDef("Idle", "Run", 0.3f, false, 0.85f, true, "go", ">", 0.5f))
        am.params["go"] = 0f
        walker.animMachine = am
        proj.scenes.add(com.east.engine.model.Scene("s").also { it.objects.add(walker) })
        return proj to walker
    }

    @Test fun runtimeMachineDrivesSkeletal() {
        val (proj, walker) = walkerWithMachine()
        val rt = Runtime(proj)
        rt.start()
        assertEquals(0.2f, walker.skeletal!!.speed, 1e-6f)
        repeat(5) { rt.step(1f / 60f) }
        rt.setAnimParam(walker, "go", 1f)
        repeat(2) { rt.step(1f / 60f) }
        assertEquals("machine switched to Run speed", 1f, walker.skeletal!!.speed, 1e-6f)
        assertEquals("crossfading from previous clip", "Walk", walker.skeletal!!.fromClip)
        assertEquals(0.3f, walker.skeletal!!.blendTotal, 1e-6f)
        rt.stop(restore = false)
    }

    @Test fun visualScriptAnimParamDrivesMachine() {
        val (proj, walker) = walkerWithMachine()
        val vs = VisualScriptDef()
        val start = VNode(type = "EV_START").also { vs.nodes.add(it) }
        val setP = VNode(type = "ANIM_SET_PARAM").also {
            it.params["name"] = "go"; it.params["v"] = "1"; vs.nodes.add(it)
        }
        vs.links.add(VLink(start.id, "then", setP.id, "in"))
        walker.visualScript = vs
        val rt = Runtime(proj)
        rt.start()
        repeat(3) { rt.step(1f / 60f) }
        assertEquals(1f, walker.skeletal!!.speed, 1e-6f)
        rt.stop(restore = false)
    }

    @Test fun clipSwitchCrossfadeFields() {
        val proj = Project("v4")
        val obj = GameObject(name = "A", skeletal = SkeletalDef(rig = "builtin", clip = "Walk", blendDuration = 0.4f))
        proj.scenes.add(com.east.engine.model.Scene("s").also { it.objects.add(obj) })
        val rt = Runtime(proj)
        rt.start()
        rt.playAnim(obj, "Other")
        assertEquals("Other", obj.skeletal!!.clip)
        assertEquals("Walk", obj.skeletal!!.fromClip)
        assertEquals(0.4f, obj.skeletal!!.blendLeft, 1e-6f)
        repeat(40) { rt.step(1f / 60f) }
        assertEquals("", obj.skeletal!!.fromClip)
        rt.stop(restore = false)
    }

    @Test fun machineJsonRoundTrip() {
        val (proj, walker) = walkerWithMachine()
        walker.skeletal!!.blendDuration = 0.4f
        val back = Project.fromJson(proj.toJson())
        val w2 = back.scenes[0].objects.first { it.name == "Walker" }
        assertTrue(w2.animMachine != null)
        val am = w2.animMachine!!
        assertEquals(2, am.states.size)
        assertEquals("Idle", am.entryState)
        assertEquals(1, am.transitions.size)
        assertEquals("go", am.transitions[0].param)
        assertEquals(0f, am.params["go"]!!, 1e-6f)
        assertEquals(0.4f, w2.skeletal!!.blendDuration, 1e-6f)
    }
}
