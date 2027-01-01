package com.east.engine.editor

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import com.east.engine.model.GameObject
import com.east.engine.model.Scene
import com.east.engine.model.VLink
import com.east.engine.model.VNode
import com.east.engine.model.VNodeTypes
import com.east.engine.model.newId

/**
 * Touch node-graph editor for VisualScriptDef.
 * Drag node titles to move; tap an output port then an input port to link
 * (or reverse); tap ⚙ to edit parameters; tap ✕ to delete a node.
 * Links are drawn as lines between cards.
 */
class NodeGraphEditor(ctx: Context) : FrameLayout(ctx) {

    var scene: Scene? = null
    var target: GameObject? = null
    var onChanged: () -> Unit = {}
    var onLog: (String) -> Unit = {}

    private data class Pending(val nodeId: String, val port: String, val isInput: Boolean, val kind: String)
    private var pending: Pending? = null
    private val linksView = LinksView(ctx)

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpI(v: Int): Int = dp(v.toFloat())

    init {
        setBackgroundColor(Color.parseColor("#0d1622"))
        addView(linksView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private inner class LinksView(c: Context) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3f; color = Color.parseColor("#2f9e8f") }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val vs = target?.visualScript ?: return
            val byId = vs.nodes.associateBy { it.id }
            for (l in vs.links) {
                val a = byId[l.fromNode] ?: continue
                val b = byId[l.toNode] ?: continue
                val x1 = dp(a.x) + dpI(168); val y1 = dp(a.y) + dpI(52)
                val x2 = dp(b.x); val y2 = dp(b.y) + dpI(52)
                paint.color = if (l.fromPort == "then") Color.parseColor("#ffb84d") else Color.parseColor("#2f9e8f")
                canvas.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), paint)
            }
        }
    }

    fun bind(scene: Scene?, target: GameObject?) {
        this.scene = scene; this.target = target
        pending = null
        rebuild()
    }

    fun refresh() = rebuild()

    private fun portBtn(text: String, active: Boolean, onClick: () -> Unit): Button = Button(context).apply {
        this.text = text; textSize = 9f; isAllCaps = false
        setPadding(dpI(4), dpI(1), dpI(4), dpI(1)); minHeight = 0; minimumHeight = 0
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(if (active) "#2f9e8f" else "#24374c"))
        setOnClickListener { onClick() }
    }

    fun rebuild() {
        // Remove card views (keep LinksView at index 0).
        val toRemove = mutableListOf<View>()
        for (i in 0 until childCount) { val c = getChildAt(i); if (c !== linksView) toRemove.add(c) }
        toRemove.forEach { removeView(it) }
        val vs = target?.visualScript ?: return
        for (node in vs.nodes) {
            val card = buildCard(node)
            val lp = LayoutParams(dpI(168), LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
            lp.leftMargin = dp(node.x); lp.topMargin = dp(node.y)
            card.layoutParams = lp
            addView(card)
        }
        linksView.invalidate()
    }

    private fun buildCard(node: VNode): LinearLayout {
        val meta = VNodeTypes.of(node.type)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1d2c3d"))
            setPadding(dpI(6), dpI(4), dpI(6), dpI(6))
        }
        val title = TextView(context).apply {
            text = meta.title; textSize = 11f; setTextColor(Color.parseColor("#8fd8cb"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dpI(2), dpI(4), dpI(2), dpI(6))
        }
        // Drag by title.
        var startX = 0f; var startY = 0f; var nodeStartX = 0f; var nodeStartY = 0f
        title.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = ev.rawX; startY = ev.rawY; nodeStartX = node.x; nodeStartY = node.y; true }
                MotionEvent.ACTION_MOVE -> {
                    val dens = resources.displayMetrics.density
                    node.x = (nodeStartX + (ev.rawX - startX) / dens).coerceIn(0f, 3000f)
                    node.y = (nodeStartY + (ev.rawY - startY) / dens).coerceIn(0f, 2000f)
                    val lp = card.layoutParams as LayoutParams
                    lp.leftMargin = dp(node.x); lp.topMargin = dp(node.y)
                    card.layoutParams = lp
                    linksView.invalidate()
                    true
                }
                MotionEvent.ACTION_UP -> { onChanged(); true }
                else -> false
            }
        }
        card.addView(title)

        if (node.params.isNotEmpty()) {
            val summary = TextView(context).apply {
                text = node.params.entries.joinToString("  ") { "${it.key}=${it.value}" }
                textSize = 9f; setTextColor(Color.parseColor("#7f95ab"))
            }
            card.addView(summary)
        }

        // Ports.
        fun isPending(nodeId: String, port: String, isInput: Boolean) =
            pending?.let { it.nodeId == nodeId && it.port == port && it.isInput == isInput } ?: false

        when (meta.category) {
            "event" -> {
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(portBtn("then ▸", isPending(node.id, "then", false)) { tapPort(node.id, "then", false, "exec") },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(row)
            }
            "exec" -> {
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(portBtn("▶ in", isPending(node.id, "in", true)) { tapPort(node.id, "in", true, "exec") },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(portBtn("then ▸", isPending(node.id, "then", false)) { tapPort(node.id, "then", false, "exec") },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(row)
                if (meta.inputs.isNotEmpty()) {
                    val vrow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (port in meta.inputs) {
                        vrow.addView(portBtn(port, isPending(node.id, port, true)) { tapPort(node.id, port, true, "value") },
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    card.addView(vrow)
                }
            }
            else -> { // value
                if (meta.inputs.isNotEmpty()) {
                    val vrow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (port in meta.inputs) {
                        vrow.addView(portBtn(port, isPending(node.id, port, true)) { tapPort(node.id, port, true, "value") },
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    card.addView(vrow)
                }
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(portBtn("out ▸", isPending(node.id, "out", false)) { tapPort(node.id, "out", false, "value") },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(row)
            }
        }

        // Footer: configure / delete.
        val foot = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        foot.addView(portBtn("⚙ params", false) { showParamsDialog(node) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(portBtn("✕", false) {
            val vs = target?.visualScript ?: return@portBtn
            vs.nodes.removeAll { it.id == node.id }
            vs.links.removeAll { it.fromNode == node.id || it.toNode == node.id }
            onChanged(); rebuild()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(foot)
        return card
    }

    private fun tapPort(nodeId: String, port: String, isInput: Boolean, kind: String) {
        val vs = target?.visualScript ?: return
        val cur = pending
        if (cur == null) {
            pending = Pending(nodeId, port, isInput, kind)
            onLog("Port '${port}' selected — now tap a matching ${if (isInput) "output" else "input"} port")
            rebuild(); return
        }
        pending = null
        if (cur.kind != kind || cur.isInput == isInput || cur.nodeId == nodeId) {
            onLog("Can't link those ports (need output → input, same kind, different nodes)")
            rebuild(); return
        }
        val outP = if (cur.isInput) Pending(nodeId, port, false, kind) else cur
        val inP = if (cur.isInput) cur else Pending(nodeId, port, true, kind)
        vs.links.removeAll { it.toNode == inP.nodeId && it.toPort == inP.port }
        vs.links.add(VLink(outP.nodeId, outP.port, inP.nodeId, inP.port))
        onLog("Linked ${outP.port} → ${inP.port}")
        onChanged(); rebuild()
    }

    private fun showParamsDialog(node: VNode) {
        val meta = VNodeTypes.of(node.type)
        val keys = (meta.defaultParams.keys + meta.inputs + node.params.keys).distinct()
        if (keys.isEmpty()) { onLog("${meta.title} has no parameters"); return }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val edits = LinkedHashMap<String, EditText>()
        for (k in keys) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val lab = TextView(context).apply { text = k; textSize = 11f }
            lab.layoutParams = LinearLayout.LayoutParams(dpI(70), LinearLayout.LayoutParams.WRAP_CONTENT)
            val e = EditText(context).apply { setText(node.params[k] ?: meta.defaultParams[k] ?: ""); textSize = 12f }
            e.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            row.addView(lab); row.addView(e)
            box.addView(row)
            edits[k] = e
        }
        AlertDialog.Builder(context)
            .setTitle(meta.title)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                for ((k, e) in edits) node.params[k] = e.text.toString()
                onChanged(); rebuild()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun addNode(type: String) {
        val vs = target?.visualScript ?: run { onLog("Select an object with a Visual Script first (+ Component → VisualScript)"); return }
        val meta = VNodeTypes.of(type)
        val node = VNode(id = newId("node"), type = type)
        meta.defaultParams.forEach { (k, v) -> node.params[k] = v }
        val n = vs.nodes.size
        node.x = 24f + (n % 5) * 34f
        node.y = 24f + (n / 5) * 150f + (n % 3) * 12f
        vs.nodes.add(node)
        onChanged(); rebuild()
        onLog("Added ${meta.title} — drag it, wire its ports, set ⚙ params")
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = false
}
