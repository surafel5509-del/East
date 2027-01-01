package com.east.engine.editor

import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import com.east.engine.lua.LuaRuntime
import com.east.engine.math.Vec3
import com.east.engine.model.*

interface PanelCallbacks {
    fun onChanged(pushUndo: Boolean = true)
    fun onSelect(id: String?)
    fun onDuplicate(id: String)
    fun onDelete(id: String)
    fun onLog(level: String, msg: String)
    fun refreshAll()
}

/** Builds Hierarchy + Inspector panel content into the host containers. */
class Panels(val ctx: Context, val cb: PanelCallbacks) {

    private fun label(text: String, size: Float = 11f, color: Int = Color.parseColor("#dbe7f3"), bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text; textSize = size; setTextColor(color)
            setPadding(4, 4, 4, 4)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun smallBtn(text: String, onClick: () -> Unit): Button = Button(ctx).apply {
        this.text = text; textSize = 10f; isAllCaps = false
        setPadding(8, 2, 8, 2); minHeight = 0; minimumHeight = 0
        setOnClickListener { onClick() }
    }

    private fun row(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(2, 2, 2, 2)
    }

    private fun editNum(initial: String, signed: Boolean = true, onApply: (String) -> Unit = {}): EditText = EditText(ctx).apply {
        setText(initial); textSize = 11f; setTextColor(Color.parseColor("#dbe7f3"))
        setBackgroundColor(Color.parseColor("#101c29"))
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0
        setSingleLine(true); tag = initial
        setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && text.toString() != tag.toString()) { tag = text.toString(); onApply(text.toString()) }
        }
    }

    private fun editText(initial: String, multiline: Boolean = false, onApply: (String) -> Unit): EditText = EditText(ctx).apply {
        setText(initial); textSize = 11f; setTextColor(Color.parseColor("#dbe7f3"))
        setBackgroundColor(Color.parseColor("#101c29"))
        if (multiline) { minLines = 6; gravity = Gravity.TOP or Gravity.START; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        else setSingleLine(true)
        tag = initial
        setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && text.toString() != tag.toString()) { tag = text.toString(); onApply(text.toString()) }
        }
    }

    private fun vecRow(parent: LinearLayout, name: String, get: () -> Vec3, set: (Vec3) -> Unit) {
        val r = row()
        r.addView(label(name, color = Color.parseColor("#7f95ab")), LinearLayout.LayoutParams(52, LinearLayout.LayoutParams.WRAP_CONTENT))
        val v = get()
        val axes = listOf("X" to v.x, "Y" to v.y, "Z" to v.z)
        val edits = mutableListOf<EditText>()
        for ((_, _) in axes) {
            val e = editNum("")
            edits.add(e)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = 3
            e.layoutParams = lp
            r.addView(e)
        }
        fun refresh() { val cur = get(); edits[0].setText(fmt(cur.x)); edits[1].setText(fmt(cur.y)); edits[2].setText(fmt(cur.z)); edits.forEach { it.tag = it.text.toString() } }
        refresh()
        edits.forEach { e ->
            e.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val nv = Vec3(edits[0].text.toString().toFloatOrNull() ?: get().x, edits[1].text.toString().toFloatOrNull() ?: get().y, edits[2].text.toString().toFloatOrNull() ?: get().z)
                    set(nv); refresh(); cb.onChanged()
                }
            }
        }
        parent.addView(r)
    }

    private fun fmt(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else String.format(java.util.Locale.US, "%.2f", v)

    private fun switchRow(parent: LinearLayout, name: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        val r = row()
        r.addView(label(name), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(ctx); sw.isChecked = initial; sw.textSize = 10f
        sw.setOnCheckedChangeListener { _, checked -> onChange(checked); cb.onChanged() }
        r.addView(sw)
        parent.addView(r)
    }

    private fun <T> spinnerRow(parent: LinearLayout, name: String, items: List<T>, selected: Int, labelOf: (T) -> String, onSelect: (T) -> Unit) {
        val r = row()
        r.addView(label(name), LinearLayout.LayoutParams(86, LinearLayout.LayoutParams.WRAP_CONTENT))
        val sp = Spinner(ctx)
        sp.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, items.map(labelOf))
        sp.setSelection(selected.coerceIn(0, items.size - 1))
        var ready = false
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { if (ready) { onSelect(items[pos]); cb.onChanged() } }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        sp.post { ready = true }
        r.addView(sp, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(r)
    }

    private fun sliderRow(parent: LinearLayout, name: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
        val r = row()
        r.addView(label(name), LinearLayout.LayoutParams(72, LinearLayout.LayoutParams.WRAP_CONTENT))
        val sb = SeekBar(ctx)
        val range = max - min
        sb.max = 1000
        sb.progress = (((value - min) / range) * 1000).toInt().coerceIn(0, 1000)
        val valLabel = label(fmt(value))
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val v = min + range * p / 1000f
                valLabel.text = fmt(v)
                if (fromUser) onChange(v)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { cb.onChanged() }
        })
        r.addView(sb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(valLabel)
        parent.addView(r)
    }

    private fun colorRow(parent: LinearLayout, name: String, initial: String, onApply: (String) -> Unit) {
        val r = row()
        r.addView(label(name), LinearLayout.LayoutParams(72, LinearLayout.LayoutParams.WRAP_CONTENT))
        val swatch = View(ctx); swatch.setBackgroundColor(try { Color.parseColor(initial) } catch (e: Exception) { Color.WHITE })
        swatch.layoutParams = LinearLayout.LayoutParams(28, 28)
        r.addView(swatch)
        val e = editText(initial) { s -> onApply(s); try { swatch.setBackgroundColor(Color.parseColor(s)) } catch (_: Exception) {} }
        e.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        r.addView(e)
        parent.addView(r)
    }

    private fun section(parent: LinearLayout, title: String, onRemove: (() -> Unit)? = null): LinearLayout {
        val head = row()
        head.setBackgroundColor(Color.parseColor("#1d2c3d"))
        head.addView(label(title, 11f, Color.parseColor("#8fd8cb"), true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (onRemove != null) head.addView(smallBtn("x") { onRemove(); cb.onChanged(); cb.refreshAll() })
        parent.addView(head)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(4, 2, 4, 6) }
        parent.addView(body)
        return body
    }

    /* ---------------- Hierarchy ---------------- */
    fun buildHierarchy(container: LinearLayout, scene: Scene, selectedId: String?) {
        container.removeAllViews()
        fun tags(o: GameObject): String {
            val t = mutableListOf<String>()
            if (o.mesh != null) t.add("3D"); if (o.sprite != null) t.add("2D"); if (o.script != null) t.add("Lua")
            if (o.physics != null) t.add("Phys"); if (o.light != null) t.add("Light"); if (o.camera != null) t.add("Cam")
            if (o.tilemap != null) t.add("Tiles"); if (o.particles != null) t.add("FX"); if (o.audio != null) t.add("Audio")
            if (o.ui != null) t.add("UI"); if (o.nav != null) t.add("Nav"); if (o.animation != null) t.add("Anim")
            return if (t.isEmpty()) "" else "  [" + t.joinToString(" ") + "]"
        }
        fun walk(o: GameObject, depth: Int) {
            val rowBtn = row()
            rowBtn.setBackgroundColor(if (o.id == selectedId) Color.parseColor("#24506b") else Color.TRANSPARENT)
            val indent = "    ".repeat(depth)
            val tv = label((if (o.active) "" else "(off) ") + indent + o.name + tags(o), 11f,
                if (o.id == selectedId) Color.WHITE else Color.parseColor("#dbe7f3"))
            tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            rowBtn.addView(tv)
            rowBtn.setOnClickListener { cb.onSelect(o.id) }
            rowBtn.setOnLongClickListener {
                cb.onLog("info", "Long-press object menu: ${o.name}")
                val popup = android.widget.PopupMenu(ctx, rowBtn)
                popup.menu.add("Duplicate"); popup.menu.add("Rename"); popup.menu.add("Delete")
                popup.setOnMenuItemClickListener { item ->
                    when (item.title) {
                        "Duplicate" -> cb.onDuplicate(o.id)
                        "Delete" -> cb.onDelete(o.id)
                        "Rename" -> RenameDialog(ctx, o.name) { newName -> o.name = newName; cb.onChanged(); cb.refreshAll() }
                    }
                    true
                }
                popup.show(); true
            }
            container.addView(rowBtn)
            scene.childrenOf(o.id).forEach { walk(it, depth + 1) }
        }
        scene.roots().forEach { walk(it, 0) }
        if (scene.objects.isEmpty()) container.addView(label("(empty scene) + to add objects", color = Color.parseColor("#7f95ab")))
    }

    /* ---------------- Inspector ---------------- */
    fun buildInspector(container: LinearLayout, scene: Scene, obj: GameObject?, project: Project) {
        container.removeAllViews()
        if (obj == null) {
            container.addView(label("Scene: ${scene.name}\nSelect an object to edit its components.", 11f, Color.parseColor("#7f95ab")))
            val s = section(container, "Scene Settings")
            vecRowPing(s, "Gravity (Y)", scene.settings.gravity) { scene.settings.gravity = it }
            sliderRow(s, "Ambient", scene.settings.ambient, 0f, 1.5f) { scene.settings.ambient = it }
            sliderRow(s, "Fog", scene.settings.fogDensity, 0f, 0.08f) { scene.settings.fogDensity = it }
            colorRow(s, "Sky top", scene.settings.skyTop) { scene.settings.skyTop = it }
            colorRow(s, "Sky bottom", scene.settings.skyBottom) { scene.settings.skyBottom = it }
            switchRow(s, "Show grid", scene.settings.showGrid) { scene.settings.showGrid = it }
            switchRow(s, "Show colliders", scene.settings.showColliders) { scene.settings.showColliders = it }
            return
        }

        // Header: name + active + parent
        val head = section(container, "Object")
        val nameRow = row()
        nameRow.addView(label("Name"))
        val nameEdit = editText(obj.name) { obj.name = it.ifBlank { obj.name }; cb.refreshAll() }
        nameEdit.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        nameRow.addView(nameEdit); head.addView(nameRow)
        switchRow(head, "Active", obj.active) { obj.active = it }
        val parents = listOf<GameObject?>(null) + scene.objects.filter { it.id != obj.id }
        spinnerRow(head, "Parent", parents, parents.indexOfFirst { it?.id == obj.parentId }.let { if (it < 0) 0 else it },
            { it?.name ?: "(root)" }) { obj.parentId = it?.id }
        val btnRow = row()
        btnRow.addView(smallBtn("Duplicate") { cb.onDuplicate(obj.id) })
        btnRow.addView(smallBtn("Delete") { cb.onDelete(obj.id) })
        head.addView(btnRow)

        // Transform
        val tr = section(container, "Transform")
        vecRow(tr, "Position", { obj.transform.position }) { obj.transform.position = it }
        vecRow(tr, "Rotation", { obj.transform.rotation }) { obj.transform.rotation = it }
        vecRow(tr, "Scale", { obj.transform.scale }) { obj.transform.scale = it }

        // Sprite
        obj.sprite?.let { spr ->
            val b = section(container, "Sprite 2D", { obj.sprite = null })
            colorRow(b, "Color", spr.color) { spr.color = it }
            val patterns = listOf("rect", "circle", "hero", "enemy", "coin", "tile")
            spinnerRow(b, "Pattern", patterns, patterns.indexOf(spr.pattern).coerceAtLeast(0), { it }) { spr.pattern = it }
            switchRow(b, "Flip X", spr.flipX) { spr.flipX = it }
            textureSpinner(b, "Texture", spr.textureAssetId, project) { spr.textureAssetId = it }
        }

        // Mesh + material
        obj.mesh?.let { mesh ->
            val b = section(container, "Mesh 3D", { obj.mesh = null })
            spinnerRow(b, "Shape", MeshShape.values().toList(), MeshShape.values().indexOf(mesh.shape), { it.name.lowercase() }) { mesh.shape = it }
            textureSpinner(b, "Mesh asset", mesh.meshAssetId, project) { mesh.meshAssetId = it }
            val m = mesh.material
            colorRow(b, "Base color", m.color) { m.color = it }
            sliderRow(b, "Metallic", m.metallic, 0f, 1f) { m.metallic = it }
            sliderRow(b, "Roughness", m.roughness, 0.03f, 1f) { m.roughness = it }
            colorRow(b, "Emission", m.emission) { m.emission = it }
            sliderRow(b, "Emission I", m.emissionIntensity, 0f, 3f) { m.emissionIntensity = it }
            spinnerRow(b, "Shader", ShaderKind.values().toList(), ShaderKind.values().indexOf(m.shader), { it.name }) { m.shader = it }
            textureSpinner(b, "Albedo tex", m.textureAssetId, project) { m.textureAssetId = it }
        }

        // Light
        obj.light?.let { l ->
            val b = section(container, "Light", { obj.light = null })
            spinnerRow(b, "Type", LightType.values().toList(), LightType.values().indexOf(l.type), { it.name }) { l.type = it }
            colorRow(b, "Color", l.color) { l.color = it }
            sliderRow(b, "Intensity", l.intensity, 0f, 40f) { l.intensity = it }
            numFieldRow(b, "Range", l.range) { l.range = it }
            numFieldRow(b, "Angle", l.angle) { l.angle = it }
            switchRow(b, "Cast shadow", l.castShadow) { l.castShadow = it }
        }

        // Camera
        obj.camera?.let { c ->
            val b = section(container, "Camera", { obj.camera = null })
            numFieldRow(b, "FOV", c.fov) { c.fov = it }
            numFieldRow(b, "Near", c.near) { c.near = it }
            numFieldRow(b, "Far", c.far) { c.far = it }
            switchRow(b, "Orthographic", c.orthographic) { c.orthographic = it }
            switchRow(b, "Main camera", c.isMain) { c.isMain = it }
        }

        // Physics
        obj.physics?.let { p ->
            val b = section(container, "Physics", { obj.physics = null })
            spinnerRow(b, "Body", BodyType.values().toList(), BodyType.values().indexOf(p.bodyType), { it.name }) { p.bodyType = it }
            spinnerRow(b, "Collider", ColliderType.values().toList(), ColliderType.values().indexOf(p.collider), { it.name }) { p.collider = it }
            vecRow(b, "Size", { p.size }) { p.size = it }
            numFieldRow(b, "Mass", p.mass) { p.mass = it }
            switchRow(b, "Use gravity", p.useGravity) { p.useGravity = it }
            numFieldRow(b, "Gravity scale", p.gravityScale) { p.gravityScale = it }
            sliderRow(b, "Bounciness", p.restitution, 0f, 1f) { p.restitution = it }
            sliderRow(b, "Friction", p.friction, 0f, 1f) { p.friction = it }
            switchRow(b, "Is trigger", p.isTrigger) { p.isTrigger = it }
            numFieldRow(b, "Layer", p.layer.toFloat()) { p.layer = it.toInt() }
        }

        // Script
        obj.script?.let { script ->
            val b = section(container, "Lua Script", { obj.script = null })
            switchRow(b, "Enabled", script.enabled) { script.enabled = it }
            val code = editText(script.source, multiline = true) { script.source = it }
            code.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            b.addView(code)
            val r = row()
            r.addView(smallBtn("Check syntax") {
                val rt = LuaRuntime(obj.name)
                if (!rt.loaded) cb.onLog("error", "Lua VM failed to start (native lib missing?)")
                else {
                    val ok = rt.load(code.text.toString())
                    cb.onLog(if (ok) "ok" else "error", if (ok) "[${obj.name}] Lua syntax OK" else "[${obj.name}] ${rt.lastError}")
                    rt.close()
                }
            })
            r.addView(smallBtn("Clear") { code.setText(""); script.source = ""; code.tag = ""; cb.onChanged() })
            b.addView(r)
            b.addView(label("Start() / Update(dt) / OnCollisionEnter(name)\nAPI: Transform, Input, Physics, Rigidbody, Audio, GameObject, Scene", 9f, Color.parseColor("#7f95ab")))
        }

        // Animation
        obj.animation?.let { a ->
            val b = section(container, "Animation", { obj.animation = null })
            val clips = listOf("spin", "bob", "pulse", "walk")
            spinnerRow(b, "Clip", clips, clips.indexOf(a.clip).coerceAtLeast(0), { it }) { a.clip = it }
            numFieldRow(b, "Speed", a.speed) { a.speed = it }
            switchRow(b, "Playing", a.playing) { a.playing = it }
        }

        // Audio
        obj.audio?.let { a ->
            val b = section(container, "Audio Source", { obj.audio = null })
            numFieldRow(b, "Freq Hz", a.freq) { a.freq = it }
            sliderRow(b, "Volume", a.volume, 0f, 1f) { a.volume = it }
            val waves = listOf("sine", "square", "noise")
            spinnerRow(b, "Wave", waves, waves.indexOf(a.wave).coerceAtLeast(0), { it }) { a.wave = it }
            switchRow(b, "Spatial 3D", a.spatial) { a.spatial = it }
            switchRow(b, "Auto-play", a.autoPlay) { a.autoPlay = it }
        }

        // Nav
        obj.nav?.let { n ->
            val b = section(container, "Navigation", { obj.nav = null })
            numFieldRow(b, "Speed", n.speed) { n.speed = it }
            switchRow(b, "Loop patrol", n.loop) { n.loop = it }
            b.addView(label("Waypoints: ${n.waypoints.size}", 10f, Color.parseColor("#7f95ab")))
            val r = row()
            r.addView(smallBtn("+ At object") { n.waypoints.add(obj.transform.position.copyMutable()); cb.onChanged(); cb.refreshAll() })
            r.addView(smallBtn("Clear") { n.waypoints.clear(); cb.onChanged(); cb.refreshAll() })
            b.addView(r)
        }

        // UI
        obj.ui?.let { u ->
            val b = section(container, "UI Element", { obj.ui = null })
            val kinds = listOf("label", "button", "panel")
            spinnerRow(b, "Kind", kinds, kinds.indexOf(u.kind).coerceAtLeast(0), { it }) { u.kind = it }
            val tr2 = row(); tr2.addView(label("Text"))
            val te = editText(u.text) { u.text = it }
            te.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            tr2.addView(te); b.addView(tr2)
            numFieldRow(b, "Font size", u.fontSize.toFloat()) { u.fontSize = it.toInt() }
            colorRow(b, "Text color", u.color) { u.color = it }
            colorRow(b, "Background", u.bg) { u.bg = it }
        }

        // Particles
        obj.particles?.let { p ->
            val b = section(container, "Particles", { obj.particles = null })
            numFieldRow(b, "Count", p.count.toFloat()) { p.count = it.toInt().coerceIn(1, 2000) }
            colorRow(b, "Color", p.color) { p.color = it }
            numFieldRow(b, "Size", p.size) { p.size = it }
            numFieldRow(b, "Lifetime", p.lifetime) { p.lifetime = it }
            numFieldRow(b, "Gravity", p.gravity) { p.gravity = it }
            numFieldRow(b, "Spread", p.spread) { p.spread = it }
            switchRow(b, "Emitting", p.emitting) { p.emitting = it }
        }

        // Tilemap
        obj.tilemap?.let { tm ->
            val b = section(container, "Tilemap", { obj.tilemap = null })
            b.addView(label("${tm.width} x ${tm.height} tiles, size ${tm.tileSize}", 10f, Color.parseColor("#7f95ab")))
            numFieldRow(b, "Tile size", tm.tileSize) { tm.tileSize = it }
            val r = row()
            r.addView(smallBtn("Paint: solid") { cb.onLog("info", "Tile paint ON (solid): tap tiles in 2D view") ; tilePaintBrush = 1 })
            r.addView(smallBtn("Paint: deco") { tilePaintBrush = 2 })
            r.addView(smallBtn("Erase") { tilePaintBrush = 0 })
            b.addView(r)
            b.addView(label("Brush: ${when(tilePaintBrush){0->"erase";1->"solid";else->"deco"}} — enable Tile tool in toolbar, then tap the 2D view.", 9f, Color.parseColor("#7f95ab")))
        }

        // Add component
        val add = section(container, "+ Component")
        val r1 = row()
        if (obj.sprite == null) r1.addView(smallBtn("Sprite") { obj.sprite = SpriteDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.mesh == null) r1.addView(smallBtn("Mesh") { obj.mesh = MeshDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.light == null) r1.addView(smallBtn("Light") { obj.light = LightDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.camera == null) r1.addView(smallBtn("Camera") { obj.camera = CameraDef(); cb.onChanged(); cb.refreshAll() })
        add.addView(r1)
        val r2 = row()
        if (obj.physics == null) r2.addView(smallBtn("Physics") { obj.physics = defaultPhysics(); cb.onChanged(); cb.refreshAll() })
        if (obj.script == null) r2.addView(smallBtn("Lua") { obj.script = ScriptDef(DEFAULT_LUA); cb.onChanged(); cb.refreshAll() })
        if (obj.animation == null) r2.addView(smallBtn("Anim") { obj.animation = AnimationDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.audio == null) r2.addView(smallBtn("Audio") { obj.audio = AudioDef(); cb.onChanged(); cb.refreshAll() })
        add.addView(r2)
        val r3 = row()
        if (obj.nav == null) r3.addView(smallBtn("Nav") { obj.nav = NavDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.ui == null) r3.addView(smallBtn("UI") { obj.ui = UiDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.particles == null) r3.addView(smallBtn("Particles") { obj.particles = ParticleDef(); cb.onChanged(); cb.refreshAll() })
        if (obj.tilemap == null) r3.addView(smallBtn("Tilemap") { val t = TilemapDef(); t.ensureTiles(); obj.tilemap = t; cb.onChanged(); cb.refreshAll() })
        add.addView(r3)
    }

    private fun vecRowPing(parent: LinearLayout, name: String, value: Float, set: (Float) -> Unit) {
        val r = row()
        r.addView(label(name), LinearLayout.LayoutParams(90, LinearLayout.LayoutParams.WRAP_CONTENT))
        val e = editNum(fmt(value))
        e.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        r.addView(e)
        parent.addView(r)
        e.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) { e.text.toString().toFloatOrNull()?.let { set(it); cb.onChanged() } } }
    }

    private fun numFieldRow(parent: LinearLayout, name: String, value: Float, set: (Float) -> Unit) {
        val r = row()
        r.addView(label(name), LinearLayout.LayoutParams(86, LinearLayout.LayoutParams.WRAP_CONTENT))
        val e = editNum(fmt(value), signed = true)
        e.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        r.addView(e)
        parent.addView(r)
        e.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) { e.text.toString().toFloatOrNull()?.let { set(it); cb.onChanged() } } }
    }

    private fun textureSpinner(parent: LinearLayout, name: String, currentId: String?, project: Project, onSelect: (String?) -> Unit) {
        val textures = project.assets.filter { it.kind == "texture" || it.kind == "mesh" }
        val items = mutableListOf<Pair<String, String?>>( "(none)" to null)
        textures.forEach { items.add(it.name to it.id) }
        val idx = items.indexOfFirst { it.second == currentId }.let { if (it < 0) 0 else it }
        spinnerRow(parent, name, items, idx, { it.first }) { onSelect(it.second) }
    }

    companion object {
        @Volatile var tilePaintBrush = 1
        const val DEFAULT_LUA = """-- EAST Lua script (Start / Update / OnCollisionEnter)
function Start()
  print("Hello from " .. GameObject.SelfName() .. "!")
end

function Update(dt)
end
"""
    }
}

/** Simple text prompt dialog (avoids depending on AlertDialog input plumbing). */
fun RenameDialog(ctx: Context, initial: String, onOk: (String) -> Unit) {
    val edit = EditText(ctx); edit.setText(initial); edit.setSelection(initial.length)
    val dlg = android.app.AlertDialog.Builder(ctx)
        .setTitle("Rename object")
        .setView(edit)
        .setPositiveButton("OK") { _, _ -> onOk(edit.text.toString().ifBlank { initial }) }
        .setNegativeButton("Cancel", null)
        .create()
    dlg.show()
}
