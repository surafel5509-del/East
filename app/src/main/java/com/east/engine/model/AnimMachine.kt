package com.east.engine.model

/**
 * Animation state machine (model). A set of named states (each playing one
 * clip at its own speed), transitions guarded by exit-time and/or float
 * parameters, and crossfade blending between states. Evaluated every frame
 * by the Runtime; driven by Lua `Anim.*` and visual-script ANIM_* nodes.
 * Pure Kotlin — unit-tested without Android/GL.
 */
data class AnimStateDef(
    var name: String = "",
    var clip: String = "",
    var speed: Float = 1f,
    var loop: Boolean = true
)

data class AnimTransitionDef(
    var from: String = "",
    var to: String = "",
    var duration: Float = 0.25f,       // crossfade seconds
    var hasExitTime: Boolean = false,
    var exitTime: Float = 0.85f,       // 0..1 of the source clip (values >1 allowed)
    var hasCondition: Boolean = false,
    var param: String = "",
    var op: String = ">",
    var value: Float = 0f
)

class AnimMachineDef {
    val states = mutableListOf<AnimStateDef>()
    val transitions = mutableListOf<AnimTransitionDef>()
    val params = mutableMapOf<String, Float>()
    var entryState: String = ""

    fun state(name: String): AnimStateDef? = states.firstOrNull { it.name == name }
    fun transition(from: String, to: String): AnimTransitionDef? =
        transitions.firstOrNull { it.from == from && it.to == to }
}

/** Returned by [AnimMachineEvaluator.update] on the frame a switch happens. */
class AnimTransition(val from: String, val to: String, val duration: Float)

/**
 * Stateful evaluator: tracks the current state clock, float parameters and
 * pending manual requests, and decides when transitions fire.
 * [update] advances time by dt (seconds, already speed-scaled by caller via
 * state speed inside) and returns the transition that fired, if any.
 */
class AnimMachineEvaluator(val def: AnimMachineDef) {
    var current: String = when {
        def.entryState.isNotEmpty() && def.state(def.entryState) != null -> def.entryState
        def.states.isNotEmpty() -> def.states[0].name
        else -> ""
    }
        private set
    /** Seconds spent in [current] (scaled by the state's speed). */
    var stateTime: Float = 0f
        private set
    var paused: Boolean = false
    private var pendingManual: String = ""

    fun param(name: String): Float = def.params[name] ?: 0f
    fun setParam(name: String, v: Float) { def.params[name] = v }

    fun currentState(): AnimStateDef? = def.state(current)

    /** Manual state request (Lua Anim.Play / ANIM_PLAY node): fires on next update. */
    fun requestPlay(stateName: String) {
        if (def.state(stateName) != null && stateName != current) pendingManual = stateName
    }

    /**
     * Advance the machine. [durations] maps clip name → seconds (for exit
     * times). Returns the transition that fired this step, or null.
     */
    fun update(dt: Float, durations: Map<String, Float>): AnimTransition? {
        if (paused || current.isEmpty()) return null
        val st = def.state(current) ?: return null
        stateTime += dt * st.speed

        // Manual request wins; use the declared transition's duration if one exists.
        if (pendingManual.isNotEmpty()) {
            val to = pendingManual; pendingManual = ""
            val declared = def.transition(current, to)
            val dur = declared?.duration ?: 0.2f
            val from = current
            current = to; stateTime = 0f
            return AnimTransition(from, to, dur)
        }

        val clipDur = durations[st.clip] ?: 0f
        for (tr in def.transitions) {
            if (tr.from != current) continue
            val toDef = def.state(tr.to) ?: continue
            if (tr.to == current) continue
            var ok = true
            if (tr.hasExitTime) {
                ok = ok && clipDur > 0f && (stateTime / clipDur) >= tr.exitTime
            }
            if (ok && tr.hasCondition) {
                val v = param(tr.param)
                ok = when (tr.op) {
                    ">" -> v > tr.value
                    "<" -> v < tr.value
                    ">=" -> v >= tr.value
                    "<=" -> v <= tr.value
                    "==" -> v == tr.value
                    "!=" -> v != tr.value
                    else -> v > tr.value
                }
            }
            if (ok) {
                val from = current
                current = tr.to; stateTime = 0f
                return AnimTransition(from, tr.to, tr.duration)
            }
        }
        return null
    }

    fun reset() {
        current = when {
            def.entryState.isNotEmpty() && def.state(def.entryState) != null -> def.entryState
            def.states.isNotEmpty() -> def.states[0].name
            else -> ""
        }
        stateTime = 0f
        pendingManual = ""
    }
}
