package com.east.engine.model

import com.east.engine.math.Vec3

/**
 * Visual-scripting graph model + executor (pure Kotlin, JVM-tested).
 * Event nodes (Start/Update/Collision) fire execution links ("out" -> "in");
 * value nodes feed logic/action inputs by port name ("a", "b", "x", "y", "z", "text"...).
 * The executor never touches Android: it returns [VAction]s for Runtime to apply.
 */
data class VAction(val kind: String, val nums: FloatArray = floatArrayOf(), val text: String = "") {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VAction) return false
        return kind == other.kind && text == other.text && nums.contentEquals(other.nums)
    }
    override fun hashCode(): Int = 31 * kind.hashCode() + text.hashCode() + nums.contentHashCode()
}

data class VContext(
    val axisH: Float = 0f,
    val axisV: Float = 0f,
    val grounded: Boolean = false,
    val keys: Set<String> = emptySet(),
    val time: Float = 0f,
    val pos: Vec3 = Vec3(),
    val otherName: String = ""
)

data class VNodeType(
    val type: String,
    val title: String,
    /** "event" | "value" | "exec" */
    val category: String,
    /** Input port names (value category: usually a/b/x/y/z/text/cond). Exec nodes: ["in"] plus value inputs. */
    val inputs: List<String>,
    /** Output port name ("out" for value, "then" for exec/event). */
    val output: String,
    val defaultParams: Map<String, String> = emptyMap()
)

object VNodeTypes {
    val ALL: List<VNodeType> = listOf(
        VNodeType("EV_START", "▶ On Start", "event", emptyList(), "then"),
        VNodeType("EV_UPDATE", "↻ On Update", "event", emptyList(), "then"),
        VNodeType("EV_COLLISION", "💥 On Collision", "event", emptyList(), "then"),
        // value sources
        VNodeType("CONST_NUM", "Number", "value", emptyList(), "out", mapOf("v" to "5")),
        VNodeType("CONST_STR", "Text", "value", emptyList(), "out", mapOf("v" to "Hello EAST!")),
        VNodeType("CONST_BOOL", "True/False", "value", emptyList(), "out", mapOf("v" to "true")),
        VNodeType("INPUT_AXIS", "Input Axis", "value", emptyList(), "out", mapOf("axis" to "Horizontal")),
        VNodeType("KEY_PRESSED", "Key Pressed", "value", emptyList(), "out", mapOf("key" to "Space")),
        VNodeType("IS_GROUNDED", "Is Grounded", "value", emptyList(), "out"),
        VNodeType("TIME", "Time", "value", emptyList(), "out"),
        VNodeType("POS_X", "Pos X", "value", emptyList(), "out"),
        VNodeType("POS_Y", "Pos Y", "value", emptyList(), "out"),
        VNodeType("POS_Z", "Pos Z", "value", emptyList(), "out"),
        VNodeType("OTHER_NAME", "Collision Name", "value", emptyList(), "out"),
        // logic
        VNodeType("ADD", "Add", "value", listOf("a", "b"), "out"),
        VNodeType("SUB", "Subtract", "value", listOf("a", "b"), "out"),
        VNodeType("MUL", "Multiply", "value", listOf("a", "b"), "out"),
        VNodeType("DIV", "Divide", "value", listOf("a", "b"), "out"),
        VNodeType("GT", "Greater Than", "value", listOf("a", "b"), "out"),
        VNodeType("EQ", "Equals (num)", "value", listOf("a", "b"), "out"),
        VNodeType("AND", "And", "value", listOf("a", "b"), "out"),
        VNodeType("OR", "Or", "value", listOf("a", "b"), "out"),
        VNodeType("NOT", "Not", "value", listOf("a"), "out"),
        VNodeType("SELECT", "Select (cond? a : b)", "value", listOf("cond", "a", "b"), "out"),
        VNodeType("TO_STR", "To Text", "value", listOf("a"), "out"),
        // exec actions (inputs include "in" exec + value inputs)
        VNodeType("PRINT", "Print", "exec", listOf("text"), "then", mapOf("text" to "Hello from visual script!")),
        VNodeType("TRANSLATE", "Translate", "exec", listOf("x", "y", "z"), "then", mapOf("x" to "2", "y" to "0", "z" to "0")),
        VNodeType("ROTATE_Y", "Rotate Y", "exec", listOf("deg"), "then", mapOf("deg" to "90")),
        VNodeType("ADD_VEL", "Add Velocity", "exec", listOf("x", "y", "z"), "then", mapOf("x" to "0", "y" to "5", "z" to "0")),
        VNodeType("SET_VEL", "Set Velocity", "exec", listOf("x", "y", "z"), "then"),
        VNodeType("PLAY_TONE", "Play Tone", "exec", listOf("freq", "dur"), "then", mapOf("freq" to "880", "dur" to "0.4")),
        VNodeType("SET_ACTIVE", "Set Active (self)", "exec", listOf("on"), "then", mapOf("on" to "true")),
        VNodeType("LOAD_SCENE", "Load Scene", "exec", listOf("text"), "then", mapOf("text" to "Scene1")),
        VNodeType("ANIM_PLAY", "Anim Play (state/clip)", "exec", listOf("clip"), "then", mapOf("clip" to "Walk")),
        VNodeType("ANIM_SET_PARAM", "Anim Set Param", "exec", listOf("value"), "then", mapOf("name" to "move", "v" to "0")),
        VNodeType("ANIM_SPEED", "Anim Speed", "exec", listOf("value"), "then", mapOf("v" to "1"))
    )
    private val byType = ALL.associateBy { it.type }
    fun of(type: String): VNodeType = byType[type] ?: ALL.first { it.type == "PRINT" }

    /** A starter graph: print on start; move with input axes on update. */
    fun starterGraph(): VisualScriptDef {
        val vs = VisualScriptDef()
        fun n(type: String, x: Float, y: Float): VNode {
            val node = VNode(type = type, x = x, y = y)
            of(type).defaultParams.forEach { (k, v) -> node.params[k] = v }
            vs.nodes.add(node); return node
        }
        val start = n("EV_START", 20f, 20f)
        val print = n("PRINT", 220f, 20f)
        val upd = n("EV_UPDATE", 20f, 140f)
        val axH = n("INPUT_AXIS", 20f, 260f); axH.params["axis"] = "Horizontal"
        val axV = n("INPUT_AXIS", 20f, 340f); axV.params["axis"] = "Vertical"
        val mulX = n("MUL", 220f, 260f); mulX.params["b"] = "3"
        val mulZ = n("MUL", 220f, 340f); mulZ.params["a"] = "0"; mulZ.params["b"] = "-3"
        val tr = n("TRANSLATE", 460f, 200f); tr.params["x"] = "0"; tr.params["y"] = "0"; tr.params["z"] = "0"
        fun link(f: VNode, fp: String, t: VNode, tp: String) { vs.links.add(VLink(f.id, fp, t.id, tp)) }
        link(start, "then", print, "in")
        link(upd, "then", tr, "in")
        link(axH, "out", mulX, "a")
        link(mulX, "out", tr, "x")
        link(axV, "out", mulZ, "a")
        link(mulZ, "out", tr, "z")
        return vs
    }
}

class VisualScriptEngine(val def: VisualScriptDef) {

    private fun node(id: String): VNode? = def.nodes.firstOrNull { it.id == id }

    fun trigger(eventType: String, ctx: VContext): List<VAction> {
        val out = mutableListOf<VAction>()
        val events = def.nodes.filter { it.type == eventType }
        for (ev in events) {
            execFrom(ev, "then", ctx, out, HashSet())
        }
        return out
    }

    private fun execFrom(source: VNode, port: String, ctx: VContext, out: MutableList<VAction>, visited: MutableSet<String>) {
        val link = def.links.firstOrNull { it.fromNode == source.id && it.fromPort == port } ?: return
        val target = node(link.toNode) ?: return
        execNode(target, ctx, out, visited)
    }

    private fun execNode(node: VNode, ctx: VContext, out: MutableList<VAction>, visited: MutableSet<String>) {
        if (out.size > 200) return
        if (!visited.add(node.id + "@exec")) return // cycle guard
        when (node.type) {
            "PRINT" -> out.add(VAction("print", text = inputStr(node, "text", ctx, HashSet())))
            "TRANSLATE" -> out.add(VAction("translate", nums = floatArrayOf(
                inputFloat(node, "x", ctx, HashSet()), inputFloat(node, "y", ctx, HashSet()), inputFloat(node, "z", ctx, HashSet()))))
            "ROTATE_Y" -> out.add(VAction("rotateY", nums = floatArrayOf(inputFloat(node, "deg", ctx, HashSet()))))
            "ADD_VEL" -> out.add(VAction("addVel", nums = floatArrayOf(
                inputFloat(node, "x", ctx, HashSet()), inputFloat(node, "y", ctx, HashSet()), inputFloat(node, "z", ctx, HashSet()))))
            "SET_VEL" -> out.add(VAction("setVel", nums = floatArrayOf(
                inputFloat(node, "x", ctx, HashSet()), inputFloat(node, "y", ctx, HashSet()), inputFloat(node, "z", ctx, HashSet()))))
            "PLAY_TONE" -> out.add(VAction("tone", nums = floatArrayOf(
                inputFloat(node, "freq", ctx, HashSet()), inputFloat(node, "dur", ctx, HashSet()))))
            "SET_ACTIVE" -> out.add(VAction("setActive", nums = floatArrayOf(if (inputBool(node, "on", ctx, HashSet())) 1f else 0f)))
            "LOAD_SCENE" -> out.add(VAction("loadScene", text = inputStr(node, "text", ctx, HashSet())))
            "ANIM_PLAY" -> out.add(VAction("animPlay", text = inputStr(node, "clip", ctx, HashSet())))
            "ANIM_SET_PARAM" -> out.add(VAction("animParam", text = node.params["name"] ?: "move", nums = floatArrayOf(inputFloat(node, "value", ctx, HashSet()))))
            "ANIM_SPEED" -> out.add(VAction("animSpeed", nums = floatArrayOf(inputFloat(node, "value", ctx, HashSet()))))
        }
        execFrom(node, "then", ctx, out, visited)
    }

    private fun sourceFor(node: VNode, port: String): VNode? {
        val link = def.links.firstOrNull { it.toNode == node.id && it.toPort == port } ?: return null
        return node(link.fromNode)
    }

    fun inputFloat(node: VNode, port: String, ctx: VContext, seen: MutableSet<String>): Float {
        val src = sourceFor(node, port)
        if (src != null) {
            val v = evalValue(src, ctx, seen)
            return when (v) { is Float -> v; is Boolean -> if (v) 1f else 0f; is String -> v.toFloatOrNull() ?: 0f; else -> 0f }
        }
        return (node.params[port] ?: node.params["v"] ?: "0").toFloatOrNull() ?: 0f
    }

    fun inputBool(node: VNode, port: String, ctx: VContext, seen: MutableSet<String>): Boolean {
        val src = sourceFor(node, port)
        if (src != null) {
            return when (val v = evalValue(src, ctx, seen)) { is Boolean -> v; is Float -> v != 0f; is String -> v == "true"; else -> false }
        }
        val p = node.params[port] ?: node.params["v"] ?: "false"
        return p == "true" || p.toFloatOrNull() == 1f
    }

    fun inputStr(node: VNode, port: String, ctx: VContext, seen: MutableSet<String>): String {
        val src = sourceFor(node, port)
        if (src != null) {
            return when (val v = evalValue(src, ctx, seen)) { is String -> v; is Float -> fmtNum(v); is Boolean -> v.toString(); else -> "" }
        }
        return node.params[port] ?: node.params["v"] ?: node.params["text"] ?: ""
    }

    fun evalValue(node: VNode, ctx: VContext, seen: MutableSet<String>): Any {
        if (!seen.add(node.id)) return 0f
        fun f(port: String) = inputFloat(node, port, ctx, seen)
        fun b(port: String) = inputBool(node, port, ctx, seen)
        fun s(port: String) = inputStr(node, port, ctx, seen)
        return when (node.type) {
            "CONST_NUM" -> (node.params["v"] ?: "0").toFloatOrNull() ?: 0f
            "CONST_STR" -> node.params["v"] ?: ""
            "CONST_BOOL" -> (node.params["v"] ?: "true") == "true"
            "INPUT_AXIS" -> when (node.params["axis"] ?: "Horizontal") { "Vertical" -> ctx.axisV; else -> ctx.axisH }
            "KEY_PRESSED" -> ctx.keys.contains(node.params["key"] ?: "Space")
            "IS_GROUNDED" -> ctx.grounded
            "TIME" -> ctx.time
            "POS_X" -> ctx.pos.x; "POS_Y" -> ctx.pos.y; "POS_Z" -> ctx.pos.z
            "OTHER_NAME" -> ctx.otherName
            "ADD" -> f("a") + f("b")
            "SUB" -> f("a") - f("b")
            "MUL" -> f("a") * f("b")
            "DIV" -> { val d = f("b"); if (kotlin.math.abs(d) < 1e-6f) 0f else f("a") / d }
            "GT" -> f("a") > f("b")
            "EQ" -> kotlin.math.abs(f("a") - f("b")) < 1e-4f
            "AND" -> b("a") && b("b")
            "OR" -> b("a") || b("b")
            "NOT" -> !b("a")
            "SELECT" -> if (inputBool(node, "cond", ctx, seen)) f("a") else f("b")
            "TO_STR" -> { val v = evalPortAny(node, "a", ctx, seen); when (v) { is Float -> fmtNum(v); is Boolean -> v.toString(); is String -> v; else -> "" } }
            else -> 0f
        }
    }

    private fun evalPortAny(node: VNode, port: String, ctx: VContext, seen: MutableSet<String>): Any {
        val src = sourceFor(node, port) ?: return node.params[port] ?: 0f
        return evalValue(src, ctx, seen)
    }

    private fun fmtNum(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()
}
