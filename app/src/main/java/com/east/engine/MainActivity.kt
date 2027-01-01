package com.east.engine

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.east.engine.audio.AudioEngine
import com.east.engine.editor.PanelCallbacks
import com.east.engine.editor.Panels
import com.east.engine.editor.RenameDialog
import com.east.engine.engine.Runtime
import com.east.engine.math.Mat4
import com.east.engine.math.Vec3
import com.east.engine.math.rayFromCamera
import com.east.engine.math.rayHitAabb
import com.east.engine.math.rayHitSphere
import com.east.engine.model.*
import com.east.engine.render.EastGLView
import com.east.engine.render.GlRenderer
import com.east.engine.render.JoystickView
import com.east.engine.render.View2D
import java.io.File
import kotlin.math.hypot

/**
 * EAST Editor activity (Android-first, landscape touch workbench).
 * Panels: toolbar / hierarchy / viewport (GL 3D or Canvas 2D) / inspector / bottom tabs.
 * Play mode runs the same Runtime used by the standalone PlayerActivity.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var project: Project
    private var selectedId: String? = null
    private var mode2D = false
    private var tool = "hand" // hand|move|rotate|scale|tile

    private lateinit var runtime: Runtime
    private lateinit var glRenderer: GlRenderer
    private lateinit var glView: EastGLView
    private lateinit var view2D: View2D
    private lateinit var viewportHost: FrameLayout
    private lateinit var hierarchyBox: LinearLayout
    private lateinit var inspectorBox: LinearLayout
    private lateinit var consoleText: TextView
    private lateinit var consoleScroll: ScrollView
    private lateinit var assetsBox: LinearLayout
    private lateinit var assetsScrollView: ScrollView
    private lateinit var profilerScrollView: ScrollView
    private lateinit var buildScrollView: ScrollView
    private lateinit var nodesScrollView: ScrollView
    private lateinit var nodeEditor: com.east.engine.editor.NodeGraphEditor
    private lateinit var scriptScrollView: ScrollView
    private lateinit var scriptEdit: EditText
    private lateinit var scriptGutter: TextView
    private lateinit var scriptFilesBox: LinearLayout
    private lateinit var scriptTargetLabel: TextView
    private lateinit var scriptStatusLabel: TextView
    private var scriptTargetObjId: String? = null
    private var scriptTargetAssetId: String? = null
    private var scriptLoading: Boolean = false
    private var pendingZipBytes: ByteArray? = null
    private lateinit var profilerText: TextView
    private lateinit var buildBox: LinearLayout
    private lateinit var bottomPanel: LinearLayout
    private lateinit var leftPanel: LinearLayout
    private lateinit var rightPanel: LinearLayout
    private lateinit var joystick: JoystickView
    private lateinit var uiOverlay: LinearLayout
    private lateinit var playButtonsRow: LinearLayout
    private lateinit var projectNameLabel: TextView
    private lateinit var statusLabel: TextView
    private lateinit var btnPlayPause: Button
    private lateinit var btnMode2D: Button
    private lateinit var btnMode3D: Button
    private lateinit var btnTool: Button

    private val handler = Handler(Looper.getMainLooper())
    private var lastFrameTime = 0L
    private var frameCount = 0
    private var fps = 0f
    private var lastFpsTime = 0L
    private val logLines = mutableListOf<String>()
    private val audio = AudioEngine()

    // Undo/redo via JSON snapshots (baseline = lastJson).
    private val undoStack = mutableListOf<String>()
    private val redoStack = mutableListOf<String>()
    private var lastJson: String = ""
    private var lastPushMs = 0L
    private var pendingAutosave: Runnable? = null

    // Input state.
    private val pressedKeys = HashSet<String>()
    private var joyH = 0f; private var joyV = 0f
    private var virtualJump = false

    private var lastSyncOrbit = Triple(0f, 0f, 0f)
    private var lastSync2D = Pair(0f, 0f)

    private var pendingAssetKind: String = "texture"
    private val exportLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(project.toJson().toByteArray()) }
                log("ok", "Exported project (${project.toJson().length} bytes) to ${uri.lastPathSegment}")
            } catch (e: Exception) { log("error", "Export failed: ${e.message}") }
        }
    }
    private val zipExportLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) {
            val bytes = pendingZipBytes
            try {
                if (bytes == null) throw IllegalArgumentException("nothing to export")
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                log("ok", "Exported project ZIP (${bytes.size} bytes) to ${uri.lastPathSegment}")
            } catch (e: Exception) { log("error", "ZIP export failed: ${e.message}") }
            pendingZipBytes = null
        }
    }
    private val importLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                if (pendingAssetKind == "projectzip") {
                    val zipBytes = contentResolver.openInputStream(uri)?.readBytes() ?: throw IllegalArgumentException("empty file")
                    val res = com.east.engine.model.ProjectZip.import(zipBytes)
                    loadProject(res.project, recordUndo = true)
                    log("ok", "Imported project '${res.project.name}' from ZIP (${res.restoredAssets} assets restored, ${res.missingAssets} missing)")
                } else {
                val text = contentResolver.openInputStream(uri)?.readBytes()?.toString(Charsets.UTF_8) ?: throw IllegalArgumentException("empty file")
                if (pendingAssetKind == "project") {
                    val p = Project.fromJson(text)
                    loadProject(p, recordUndo = true)
                    log("ok", "Imported project '${p.name}'")
                } else {
                    val name = displayName(uri)
                    val asset = when (pendingAssetKind) {
                        "texture" -> {
                            val bytes = contentResolver.openInputStream(uri)?.readBytes() ?: throw IllegalArgumentException("empty file")
                            val dataUrl = "data:image/*;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                            AssetDef(name = name, kind = "texture", dataUrl = dataUrl)
                        }
                        "script" -> AssetDef(name = name, kind = "script", text = text)
                        "mesh" -> {
                            if (name.endsWith(".glb", true) || name.endsWith(".bin", true)) {
                                val bytes = contentResolver.openInputStream(uri)?.readBytes() ?: throw IllegalArgumentException("empty file")
                                AssetDef(name = name, kind = "mesh", dataUrl = "data:application/octet-stream;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
                            } else AssetDef(name = name, kind = "mesh", text = text)
                        }
                        else -> AssetDef(name = name, kind = pendingAssetKind, text = text)
                    }
                    project.assets.add(asset)
                    log("ok", "Imported asset ${asset.name} (${asset.kind}) — assign it in the Inspector")
                    recordChange(force = true); refreshAssets()
                }
                }
            } catch (e: Exception) { log("error", "Import failed: ${e.message}") }
        }
    }

    private fun col(hex: String) = Color.parseColor(hex)
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun mkBtn(text: String, onClick: (View) -> Unit = {}): Button = Button(this).apply {
        this.text = text; textSize = 10f; isAllCaps = false
        setPadding(dp(6), dp(2), dp(6), dp(2)); minHeight = 0; minimumHeight = 0
        setTextColor(col("#dbe7f3")); setBackgroundColor(col("#24374c"))
        setOnClickListener { onClick(it) }
    }

    private fun smallLabel(text: String, size: Float = 10f, color: String = "#dbe7f3") = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(col(color)); setPadding(dp(3), dp(2), dp(3), dp(2))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        project = loadInitialProject()
        lastJson = project.toJson()
        mode2D = detect2D(project.active)

        runtime = Runtime(project, audio, onLog = { level, msg -> log(level, msg) }, onSceneLoad = { name -> runOnUiThread { switchSceneByName(name) } }, storageFile = java.io.File(filesDir, "east_storage.json"))
        runtime.cameraPos = { glRenderer.cameraEye() }
        runtime.is2DScene = { mode2D }

        glRenderer = GlRenderer(getProject = { project }, getSelectedId = { selectedId }, isPlaying = { runtime.playing },
            onError = { msg -> runOnUiThread { log("error", msg) } })
        GlRenderer.poolsProvider = { runtime.particlePools }

        buildLayout()
        wireViewports()
        refreshAll()
        showMode(mode2D)
        log("info", "EAST Engine ready — project '${project.name}', scene '${project.active.name}'")
        log("info", "Tip: Play ▶ runs your game. 2D/3D toggle switches viewport. Long-press objects for menu.")
        handler.post(loopRunnable)
    }

    private fun detect2D(scene: Scene): Boolean =
        scene.objects.any { it.tilemap != null || it.sprite != null } || scene.objects.firstOrNull { it.camera?.isMain == true }?.camera?.orthographic == true

    private fun loadInitialProject(): Project {
        val f = File(filesDir, "east_project.json")
        if (f.exists()) {
            try { return Project.fromJson(f.readText()) } catch (e: Exception) { /* fall through */ }
        }
        return Templates.emptyProject("My East Game")
    }

    /* ---------------- Layout ---------------- */
    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(col("#0d1622"))
        }

        // Toolbar.
        val toolbarScroll = HorizontalScrollView(this)
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(col("#16222f")); setPadding(dp(4), dp(3), dp(4), dp(3)) }
        val logo = smallLabel("EAST", 13f, "#2f9e8f"); logo.setTypeface(Typeface.DEFAULT_BOLD)
        toolbar.addView(logo)
        projectNameLabel = smallLabel(project.name, 11f, "#ffffff"); toolbar.addView(projectNameLabel)
        toolbar.addView(mkBtn("💾 Save") { saveInternal(); log("ok", "Project saved") })
        toolbar.addView(mkBtn("↩ Undo") { undo() })
        toolbar.addView(mkBtn("↪ Redo") { redo() })
        btnPlayPause = mkBtn("▶ Play") { togglePlay() }; toolbar.addView(btnPlayPause)
        toolbar.addView(mkBtn("⏹") { stopPlay() })
        btnMode2D = mkBtn("2D") { showMode(true) }; btnMode3D = mkBtn("3D") { showMode(false) }
        toolbar.addView(btnMode2D); toolbar.addView(btnMode3D)
        btnTool = mkBtn("🧰 Tool: Hand") { showToolMenu() }; toolbar.addView(btnTool)
        toolbar.addView(mkBtn("+ Object") { showAddObjectMenu(it) })
        toolbar.addView(mkBtn("🎬 Scenes") { showScenesMenu(it) })
        toolbar.addView(mkBtn("◀ Panels") { leftPanel.visibility = if (leftPanel.visibility == View.GONE) View.VISIBLE else View.GONE })
        toolbar.addView(mkBtn("Panels ▶") { rightPanel.visibility = if (rightPanel.visibility == View.GONE) View.VISIBLE else View.GONE })
        toolbar.addView(mkBtn("Bottom") { bottomPanel.visibility = if (bottomPanel.visibility == View.GONE) View.VISIBLE else View.GONE })
        toolbar.addView(mkBtn("🔨 Build") { bottomPanel.visibility = View.VISIBLE; showBottomTab("build") })
        toolbarScroll.addView(toolbar)
        root.addView(toolbarScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Middle row.
        val middle = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(middle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Left: hierarchy.
        leftPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col("#16222f")) }
        leftPanel.layoutParams = LinearLayout.LayoutParams(dp(185), LinearLayout.LayoutParams.MATCH_PARENT)
        val leftHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(col("#1d2c3d")) }
        leftHead.addView(smallLabel("HIERARCHY", 10f, "#8fd8cb"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        leftHead.addView(mkBtn("+") { showAddObjectMenu(it) })
        leftPanel.addView(leftHead)
        val hierScroll = ScrollView(this)
        hierarchyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hierScroll.addView(hierarchyBox)
        leftPanel.addView(hierScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        middle.addView(leftPanel)

        // Center: viewport.
        viewportHost = FrameLayout(this)
        middle.addView(viewportHost, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))

        // UI overlay (in-game UI) top-center inside viewport.
        uiOverlay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val uiLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        uiLp.topMargin = dp(8)
        uiOverlay.layoutParams = uiLp
        viewportHost.addView(uiOverlay)

        // Play controls: joystick bottom-left, buttons bottom-right.
        joystick = JoystickView(this).apply {
            onAxis = { h, v -> joyH = h; joyV = v }
            visibility = View.GONE
        }
        val joyLp = FrameLayout.LayoutParams(dp(130), dp(130), Gravity.BOTTOM or Gravity.START)
        joyLp.leftMargin = dp(10); joyLp.bottomMargin = dp(10)
        joystick.layoutParams = joyLp
        viewportHost.addView(joystick)

        playButtonsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        val jumpBtn = mkBtn("JUMP") {}
        jumpBtn.setOnTouchListener { _, ev ->
            virtualJump = ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE
            true
        }
        playButtonsRow.addView(jumpBtn)
        val pbLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        pbLp.rightMargin = dp(10); pbLp.bottomMargin = dp(14)
        playButtonsRow.layoutParams = pbLp
        viewportHost.addView(playButtonsRow)

        // Right: inspector.
        rightPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col("#16222f")) }
        rightPanel.layoutParams = LinearLayout.LayoutParams(dp(235), LinearLayout.LayoutParams.MATCH_PARENT)
        val rightHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(col("#1d2c3d")) }
        rightHead.addView(smallLabel("INSPECTOR", 10f, "#8fd8cb"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        rightHead.addView(mkBtn("⛶") { rightPanel.visibility = View.GONE })
        rightPanel.addView(rightHead)
        val inspScroll = ScrollView(this)
        inspectorBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inspScroll.addView(inspectorBox)
        rightPanel.addView(inspScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        middle.addView(rightPanel)

        // Bottom panel with tabs.
        bottomPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col("#101c29")) }
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(col("#16222f")) }
        tabRow.addView(smallLabel("⌄", 11f))
        for ((tab, title) in listOf("console" to "▤ Console", "assets" to "▦ Assets", "script" to "</> Script", "profiler" to "◷ Profiler", "nodes" to "⛓ Nodes", "build" to "⚙ Build / Settings")) {
            tabRow.addView(mkBtn(title) { showBottomTab(tab) })
        }
        tabRow.addView(mkBtn("Clear console") { logLines.clear(); renderConsole() })
        bottomPanel.addView(tabRow)
        bottomPanel.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(132))

        consoleScroll = ScrollView(this)
        consoleText = TextView(this).apply { textSize = 10f; setTextColor(col("#cfe3f5")); typeface = Typeface.MONOSPACE; setPadding(dp(6), dp(4), dp(6), dp(4)) }
        consoleScroll.addView(consoleText)
        bottomPanel.addView(consoleScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        assetsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        assetsScrollView = ScrollView(this); assetsScrollView.addView(assetsBox)
        assetsScrollView.visibility = View.GONE
        bottomPanel.addView(assetsScrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        profilerText = smallLabel("", 11f)
        profilerScrollView = ScrollView(this); profilerScrollView.addView(profilerText)
        profilerScrollView.visibility = View.GONE
        bottomPanel.addView(profilerScrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        buildBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buildScrollView = ScrollView(this); buildScrollView.addView(buildBox)
        buildScrollView.visibility = View.GONE
        bottomPanel.addView(buildScrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Visual-scripting node graph panel.
        val nodesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nodesToolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        nodesToolbar.addView(mkBtn("+ Node") { showNodeTypeMenu(it) })
        nodesToolbar.addView(smallLabel("Drag titles to move · tap output port → input port to link · ⚙ edits params", 9f, "#7f95ab"))
        nodesBox.addView(nodesToolbar)
        val nodesHScroll = HorizontalScrollView(this)
        nodeEditor = com.east.engine.editor.NodeGraphEditor(this).apply {
            onChanged = { recordChange() }
            onLog = { msg -> log("info", msg) }
            layoutParams = LinearLayout.LayoutParams(dp(1100), dp(215))
        }
        nodesHScroll.addView(nodeEditor)
        nodesBox.addView(nodesHScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(215)))
        nodesScrollView = ScrollView(this)
        nodesScrollView.addView(nodesBox)
        nodesScrollView.visibility = View.GONE
        bottomPanel.addView(nodesScrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Full Lua script editor panel: file list + gutter + syntax highlighting.
        val scriptBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scriptSide = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col("#16222f")) }
        scriptSide.layoutParams = LinearLayout.LayoutParams(dp(148), LinearLayout.LayoutParams.MATCH_PARENT)
        scriptSide.addView(smallLabel("SCRIPTS", 9f, "#8fd8cb"))
        val sideScroll = ScrollView(this)
        scriptFilesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sideScroll.addView(scriptFilesBox)
        scriptSide.addView(sideScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        scriptSide.addView(mkBtn("+ New .lua") { createScriptAsset() })
        scriptBox.addView(scriptSide)

        val scriptMain = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scriptTools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scriptTargetLabel = smallLabel("", 10f, "#8fd8cb")
        scriptTools.addView(scriptTargetLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        scriptTools.addView(mkBtn("✓ Check") { checkScriptEditor() })
        scriptTools.addView(mkBtn("▤ Templates") { showScriptTemplates(it) })
        scriptTools.addView(mkBtn("⤓ Attach") { attachScriptAssetToSelected() })
        scriptMain.addView(scriptTools)
        val editorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scriptGutter = TextView(this).apply {
            textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(col("#5f7a9e"))
            setPadding(dp(6), dp(6), dp(4), dp(6)); gravity = Gravity.TOP or Gravity.END
            setBackgroundColor(col("#0d1622"))
        }
        scriptEdit = EditText(this).apply {
            textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(col("#dbe7f3"))
            setBackgroundColor(col("#101c29")); gravity = Gravity.TOP or Gravity.START
            setPadding(dp(4), dp(6), dp(6), dp(6))
            isSingleLine = false; minLines = 8
            hint = "-- Select a script on the left, or tap + New .lua"
            setHintTextColor(col("#5f7a9e"))
        }
        scriptEdit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (scriptLoading) return
                flushScriptEditor(recordUndo = false)
                updateScriptGutter()
                com.east.engine.editor.LuaSyntax.highlight(scriptEdit)
            }
        })
        scriptEdit.setOnScrollChangeListener { _, _, scrollY, _, _ -> scriptGutter.scrollTo(0, scrollY) }
        editorRow.addView(scriptGutter, LinearLayout.LayoutParams(dp(40), LinearLayout.LayoutParams.MATCH_PARENT))
        editorRow.addView(scriptEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        scriptMain.addView(editorRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        scriptStatusLabel = smallLabel("", 9f, "#7f95ab")
        scriptMain.addView(scriptStatusLabel)
        scriptBox.addView(scriptMain, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        scriptBox.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(238))
        scriptScrollView = ScrollView(this)
        scriptScrollView.addView(scriptBox)
        scriptScrollView.visibility = View.GONE
        bottomPanel.addView(scriptScrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(bottomPanel)

        // Status bar.
        statusLabel = smallLabel("", 9f, "#7f95ab")
        statusLabel.setBackgroundColor(col("#0d1622"))
        root.addView(statusLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        buildBottomPanels()
    }

    private fun showBottomTab(tab: String) {
        consoleScroll.visibility = if (tab == "console") View.VISIBLE else View.GONE
        assetsScrollView.visibility = if (tab == "assets") View.VISIBLE else View.GONE
        profilerScrollView.visibility = if (tab == "profiler") View.VISIBLE else View.GONE
        buildScrollView.visibility = if (tab == "build") View.VISIBLE else View.GONE
        nodesScrollView.visibility = if (tab == "nodes") View.VISIBLE else View.GONE
        scriptScrollView.visibility = if (tab == "script") View.VISIBLE else View.GONE
        bottomPanel.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, if (tab == "nodes" || tab == "script") dp(262) else dp(132))
        if (tab == "script") {
            flushScriptEditor(recordUndo = false)
            refreshScriptFiles()
            if (scriptTargetObjId == null && scriptTargetAssetId == null) {
                val firstObj = project.active.objects.firstOrNull { it.script != null }
                if (firstObj != null) selectScriptTarget(objId = firstObj.id)
                else project.assets.firstOrNull { it.kind == "script" }?.let { selectScriptTarget(assetId = it.id) }
            }
            loadScriptIntoEditor()
        }
        if (tab == "nodes" && ::nodeEditor.isInitialized) {
            nodeEditor.bind(project.active, selectedId?.let { project.active.find(it) })
        }
        if (tab == "assets") refreshAssets()
        if (tab == "build") buildBuildPanel()
    }

    /* ---------------- Viewports ---------------- */
    private fun wireViewports() {
        glView = EastGLView(this, glRenderer)
        glView.setEGLContextClientVersion(3)
        glView.setRenderer(glRenderer)
        glView.renderMode = android.opengl.GLSurfaceView.RENDERMODE_CONTINUOUSLY
        glView.preserveEGLContextOnPause = true
        glView.onTap = { x, y -> if (!runtime.playing) pick3D(x, y) }
        glView.onLongPress = { x, y ->
            if (!runtime.playing) {
                val id = pick3DId(x, y)
                if (id != null) { select(id); showObjectMenu(glView, project.active.find(id)!!) }
            }
        }
        glView.moveDragEnabled = { !runtime.playing && (tool == "move" || tool == "rotate" || tool == "scale") }
        glView.isNearSelected = { x, y ->
            val sel = selectedId?.let { project.active.find(it) }
            if (sel == null) false else {
                val w = project.active.worldOf(sel)
                val p = glRenderer.projectToScreen(w.position, glView.width.toFloat(), glView.height.toFloat())
                if (p == null) false else hypot((x - p.first).toDouble(), (y - p.second).toDouble()) < dp(80)
            }
        }
        glView.sculptEnabled = { !runtime.playing && (tool == "sculptUp" || tool == "sculptDown") }
        glView.onSculpt = { x, y -> sculptAt(x, y) }
        glView.onDragSelectedDelta = { delta ->
            val sel = selectedId?.let { project.active.find(it) }
            if (sel != null) {
                when (tool) {
                    "rotate" -> sel.transform.rotation.y += delta.x * 60f + delta.z * 60f
                    "scale" -> {
                        val k = (1f + delta.x * 0.25f + delta.z * 0.1f).coerceIn(0.8f, 1.25f)
                        sel.transform.scale = Vec3(sel.transform.scale.x * k, sel.transform.scale.y * k, sel.transform.scale.z * k)
                    }
                    else -> sel.transform.position += Vec3(delta.x, 0f, delta.z)
                }
                recordChange()
                refreshInspectorOnly()
            }
        }

        view2D = View2D(this)
        view2D.getProject = { project }
        view2D.getSelectedId = { selectedId }
        view2D.isPlaying = { runtime.playing }
        view2D.getPools = { runtime.particlePools }
        view2D.onTapSelect = { x, y -> on2DTap(x, y) }
        view2D.onLongPress = { x, y ->
            if (!runtime.playing) {
                val hit = view2D.hitTest(x, y)
                if (hit != null) { select(hit.id); showObjectMenu(view2D, hit) }
            }
        }
        view2D.onCameraChanged = { /* camera sync happens in loop when changed */ }
    }

    private fun on2DTap(x: Float, y: Float) {
        if (runtime.playing) return
        if (tool == "tile") {
            val scene = project.active
            val tmObj = scene.objects.firstOrNull { it.tilemap != null }
            if (tmObj != null) {
                val tm = tmObj.tilemap!!
                val wx = view2D.screenToWorldX(x); val wy = view2D.screenToWorldY(y)
                val tx = ((wx - tmObj.transform.position.x) / tm.tileSize).toInt()
                val ty = ((wy - tmObj.transform.position.y) / tm.tileSize).toInt()
                if (tx in 0 until tm.width && ty in 0 until tm.height) {
                    tm.set(tx, ty, Panels.tilePaintBrush)
                    recordChange(); view2D.invalidate()
                    return
                }
            }
        }
        val hit = view2D.hitTest(x, y)
        select(hit?.id)
    }

    private fun showMode(twoD: Boolean) {
        mode2D = twoD
        runtime.is2DSceneOverride = twoD
        btnMode2D.setBackgroundColor(col(if (twoD) "#2f9e8f" else "#24374c"))
        btnMode3D.setBackgroundColor(col(if (!twoD) "#2f9e8f" else "#24374c"))
        viewportHost.removeView(glView); viewportHost.removeView(view2D)
        // Re-add overlays order: viewport first, overlays already added — add viewport at index 0.
        if (twoD) {
            view2D.ensureCameraForScene(project.active)
            viewportHost.addView(view2D, 0)
            view2D.invalidate()
        } else {
            viewportHost.addView(glView, 0)
        }
        // Keep overlays on top.
        viewportHost.bringChildToFront(uiOverlay)
        viewportHost.bringChildToFront(joystick)
        viewportHost.bringChildToFront(playButtonsRow)
        statusLabel.text = "Viewport: ${if (twoD) "2D" else "3D"}  •  Tool: $tool  •  ${if (runtime.playing) "PLAYING" else "EDIT"}"
    }

    /* ---------------- Picking (3D) ---------------- */
    private fun screenRay(x: Float, y: Float, w: Float, h: Float): com.east.engine.math.Ray {
        val ndcX = (x / w.coerceAtLeast(1f)) * 2f - 1f
        val ndcY = 1f - (y / h.coerceAtLeast(1f)) * 2f
        return rayFromCamera(glRenderer.camEye, glRenderer.orbitTarget, Vec3.UP, glRenderer.currentFov, glRenderer.aspect, ndcX, ndcY)
    }

    private var lastSculptPt: Pair<Float, Float>? = null

    private fun sculptAt(x: Float, y: Float) {
        val scene = project.active
        val tObj = selectedId?.let { scene.find(it)?.takeIf { o -> o.terrain != null } }
            ?: scene.objects.firstOrNull { it.terrain != null } ?: return
        val tm = tObj.terrain!!
        val dens = resources.displayMetrics.density
        lastSculptPt?.let { (lx, ly) ->
            if (hypot((x - lx).toDouble(), (y - ly).toDouble()) < 7f * dens) return
        }
        lastSculptPt = x to y
        val w = scene.worldOf(tObj)
        val ray = screenRay(x, y, glView.width.toFloat(), glView.height.toFloat())
        if (kotlin.math.abs(ray.dir.y) < 1e-4f) return
        val t = (w.position.y + 1f - ray.origin.y) / ray.dir.y
        if (t < 0f) return
        val hit = ray.origin + ray.dir * t
        val cellX = ((hit.x - w.position.x) / tm.cellSize + tm.width / 2f).toInt()
        val cellZ = ((hit.z - w.position.z) / tm.cellSize + tm.height / 2f).toInt()
        val delta = if (tool == "sculptDown") -0.18f else 0.18f
        if (tm.sculpt(cellX, cellZ, 2, delta) > 0) recordChange()
    }

    private fun showNodeTypeMenu(anchor: View) {
        val sel = selectedId?.let { project.active.find(it) }
        if (sel == null || sel.visualScript == null) {
            log("error", "Select an object with a Visual Script component first (Inspector → + Component → VisualScript)")
            return
        }
        val popup = PopupMenu(this, anchor)
        com.east.engine.model.VNodeTypes.ALL.forEach { popup.menu.add(it.title) }
        popup.setOnMenuItemClickListener { item ->
            val meta = com.east.engine.model.VNodeTypes.ALL.firstOrNull { it.title == item.title.toString() }
            if (meta != null) {
                if (::nodeEditor.isInitialized) nodeEditor.bind(project.active, sel)
                nodeEditor.addNode(meta.type)
            }
            true
        }
        popup.show()
    }

    private fun pick3DId(x: Float, y: Float): String? {
        val scene = project.active
        val ray = screenRay(x, y, glView.width.toFloat(), glView.height.toFloat())
        var bestId: String? = null; var bestT = Float.POSITIVE_INFINITY
        for (o in scene.objects) {
            if (!o.active) continue
            val isMesh = o.mesh != null
            val isSprite = o.sprite != null
            if (!isMesh && !isSprite) continue
            val w = scene.worldOf(o)
            val t: Float
            val shape = o.mesh?.shape
            if (shape == MeshShape.SPHERE) {
                val r = 0.5f * maxOf(w.scale.x, maxOf(w.scale.y, w.scale.z))
                t = rayHitSphere(ray, w.position, r)
            } else {
                val half = localHalfExtents(o)
                val hw = Vec3(half.x * w.scale.x, half.y * w.scale.y, half.z * w.scale.z)
                // Rotate half extents by yaw for a conservative AABB.
                val yaw = w.rotation.y * Math.PI.toFloat() / 180f
                val c = kotlin.math.cos(yaw); val s = kotlin.math.sin(yaw)
                val ex = Vec3(abs(hw.x * c) + abs(hw.z * s), hw.y, abs(hw.x * s) + abs(hw.z * c))
                t = rayHitAabb(ray, w.position - ex, w.position + ex)
            }
            if (t >= 0f && t < bestT) { bestT = t; bestId = o.id }
        }
        return bestId
    }

    private fun localHalfExtents(o: GameObject): Vec3 = when (o.mesh?.shape) {
        MeshShape.PLANE -> Vec3(0.5f, 0.06f, 0.5f)
        MeshShape.SPHERE -> Vec3(0.5f, 0.5f, 0.5f)
        MeshShape.CAPSULE -> Vec3(0.25f, 0.5f, 0.25f)
        null -> Vec3(0.5f, 0.5f, 0.5f)
        else -> Vec3(0.5f, 0.5f, 0.5f)
    }

    private fun pick3D(x: Float, y: Float) {
        select(pick3DId(x, y))
    }

    /* ---------------- Selection / panels refresh ---------------- */
    private val panels = object : PanelCallbacks {
        override fun onOpenNodes() {
            bottomPanel.visibility = View.VISIBLE
            showBottomTab("nodes")
        }
        override fun onOpenScriptEditor() {
            openScriptEditorForSelected()
        }
        override fun onChanged(pushUndo: Boolean) { recordChange(force = pushUndo) }
        override fun onSelect(id: String?) { select(id) }
        override fun onDuplicate(id: String) { duplicateObject(id) }
        override fun onDelete(id: String) { deleteObject(id) }
        override fun onLog(level: String, msg: String) { log(level, msg) }
        override fun refreshAll() { refreshAll() }
    }
    private lateinit var panelHelper: Panels

    private fun select(id: String?) {
        selectedId = id
        refreshHierarchyAndInspector()
        updateStatus()
        if (::nodeEditor.isInitialized && nodesScrollView.visibility == View.VISIBLE) {
            nodeEditor.bind(project.active, id?.let { project.active.find(it) })
        }
    }

    private fun refreshAll() {
        if (::scriptFilesBox.isInitialized) refreshScriptFiles()
        projectNameLabel.text = project.name
        refreshHierarchyAndInspector()
        rebuildUiOverlay()
        if (mode2D) view2D.invalidate()
    }

    private fun refreshHierarchyAndInspector() {
        Panels(this, panels).buildHierarchy(hierarchyBox, project.active, selectedId)
        val obj = selectedId?.let { project.active.find(it) }
        Panels(this, panels).buildInspector(inspectorBox, project.active, obj, project)
    }

    private fun refreshInspectorOnly() {
        val obj = selectedId?.let { project.active.find(it) }
        Panels(this, panels).buildInspector(inspectorBox, project.active, obj, project)
    }

    private fun updateStatus() {
        val sel = selectedId?.let { project.active.find(it)?.name } ?: "none"
        statusLabel.text = "Selected: $sel  •  ${if (mode2D) "2D" else "3D"}  •  Tool: $tool  •  ${project.active.objects.size} objects  •  ${if (runtime.playing) "PLAYING" else "EDIT"}"
    }

    /* ---------------- Undo ---------------- */
    private fun recordChange(force: Boolean = false) {
        val cur = project.toJson()
        if (cur == lastJson) return
        val now = System.currentTimeMillis()
        if (force || now - lastPushMs > 800) {
            undoStack.add(lastJson)
            if (undoStack.size > 60) undoStack.removeAt(0)
            redoStack.clear()
            lastPushMs = now
        }
        lastJson = cur
        scheduleAutosave()
    }

    private fun beforeChange() {
        undoStack.add(lastJson)
        if (undoStack.size > 60) undoStack.removeAt(0)
        redoStack.clear()
        lastPushMs = System.currentTimeMillis()
    }

    private fun undo() {
        if (undoStack.isEmpty()) { log("info", "Nothing to undo"); return }
        redoStack.add(project.toJson())
        val prev = undoStack.removeAt(undoStack.size - 1)
        restoreJson(prev, "Undo")
    }

    private fun redo() {
        if (redoStack.isEmpty()) { log("info", "Nothing to redo"); return }
        undoStack.add(project.toJson())
        val next = redoStack.removeAt(redoStack.size - 1)
        restoreJson(next, "Redo")
    }

    private fun restoreJson(json: String, labelText: String) {
        try {
            val wasPlaying = runtime.playing
            if (wasPlaying) runtime.stop(restore = false)
            project = Project.fromJson(json)
            lastJson = project.toJson()
            if (selectedId != null && project.active.find(selectedId!!) == null) selectedId = null
            runtime = Runtime(project, audio, onLog = { l, m -> log(l, m) }, onSceneLoad = { n -> runOnUiThread { switchSceneByName(n) } }, storageFile = java.io.File(filesDir, "east_storage.json"))
            runtime.cameraPos = { glRenderer.cameraEye() }; runtime.is2DScene = { mode2D }
            GlRenderer.poolsProvider = { runtime.particlePools }
            mode2D = detect2D(project.active)
            showMode(mode2D)
            refreshAll(); updatePlayUi()
            log("info", "$labelText done")
            scheduleAutosave()
        } catch (e: Exception) { log("error", "$labelText failed: ${e.message}") }
    }

    private fun scheduleAutosave() {
        pendingAutosave?.let { handler.removeCallbacks(it) }
        val r = Runnable { saveInternal() }
        pendingAutosave = r
        handler.postDelayed(r, 1500)
    }

    private fun saveInternal() {
        try { File(filesDir, "east_project.json").writeText(project.toJson()) } catch (e: Exception) { log("error", "Save failed: ${e.message}") }
    }

    private fun loadProject(p: Project, recordUndo: Boolean) {
        if (runtime.playing) runtime.stop(restore = false)
        if (recordUndo) beforeChange()
        project = p
        lastJson = p.toJson()
        selectedId = null
        runtime = Runtime(project, audio, onLog = { l, m -> log(l, m) }, onSceneLoad = { n -> runOnUiThread { switchSceneByName(n) } }, storageFile = java.io.File(filesDir, "east_storage.json"))
        runtime.cameraPos = { glRenderer.cameraEye() }; runtime.is2DScene = { mode2D }
        GlRenderer.poolsProvider = { runtime.particlePools }
        mode2D = detect2D(p.active)
        showMode(mode2D)
        refreshAll(); updatePlayUi(); scheduleAutosave()
    }

    /* ---------------- Structural ops ---------------- */
    private fun duplicateObject(id: String) {
        beforeChange()
        val copy = project.active.duplicate(id)
        if (copy != null) select(copy.id)
        recordChange(force = true)
        log("info", "Duplicated ${copy?.name}")
    }

    private fun deleteObject(id: String) {
        val obj = project.active.find(id) ?: return
        beforeChange()
        project.active.deleteWithChildren(id)
        if (selectedId == id) selectedId = null
        recordChange(force = true)
        refreshAll()
        log("info", "Deleted ${obj.name}")
    }

    private fun addObject(obj: GameObject) {
        beforeChange()
        project.active.objects.add(obj)
        recordChange(force = true)
        select(obj.id)
        if (mode2D != detect2D(project.active)) showMode(detect2D(project.active))
    }

    private fun showAddObjectMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val items = listOf(
            "Empty Object", "3D Box", "3D Sphere", "3D Capsule", "3D Cylinder", "3D Cone", "3D Plane (Ground)",
            "Sprite 2D", "Tilemap", "Directional Light", "Point Light", "Camera", "Particles FX",
            "UI Label", "UI Button", "Audio Source", "Nav Patrol Bot",
            "Terrain (sculptable)", "Spot Light", "Character Bot", "Rigged Walker"
        )
        items.forEach { popup.menu.add(it) }
        popup.setOnMenuItemClickListener { item ->
            val off = Vec3((Math.random() * 2 - 1).toFloat() * 0.5f, 0.5f, (Math.random() * 2 - 1).toFloat() * 0.5f)
            val base = if (mode2D) Vec3(view2D.camX, view2D.camY + 1f, 0f) else off
            val obj = when (item.title.toString()) {
                "Empty Object" -> GameObject(name = "Empty", transform = TransformDef(base))
                "3D Box" -> GameObject(name = "Box", transform = TransformDef(base + Vec3(0f, 0.5f, 0f)), mesh = MeshDef(MeshShape.BOX, defaultMaterial("#c1604a")), physics = defaultPhysics { size = Vec3(0.5f, 0.5f, 0.5f) })
                "3D Sphere" -> GameObject(name = "Sphere", transform = TransformDef(base + Vec3(0f, 1f, 0f)), mesh = MeshDef(MeshShape.SPHERE, defaultMaterial("#e0b83f")), physics = defaultPhysics { collider = ColliderType.SPHERE; size = Vec3(0.6f, 0.6f, 0.6f) })
                "3D Capsule" -> GameObject(name = "Capsule", transform = TransformDef(base + Vec3(0f, 1f, 0f)), mesh = MeshDef(MeshShape.CAPSULE, defaultMaterial("#2f7fe0")), physics = defaultPhysics { collider = ColliderType.CAPSULE; size = Vec3(0.35f, 0.8f, 0.35f) })
                "3D Cylinder" -> GameObject(name = "Cylinder", transform = TransformDef(base + Vec3(0f, 0.5f, 0f)), mesh = MeshDef(MeshShape.CYLINDER, defaultMaterial("#7fb2d9")), physics = defaultPhysics {})
                "3D Cone" -> GameObject(name = "Cone", transform = TransformDef(base + Vec3(0f, 0.5f, 0f)), mesh = MeshDef(MeshShape.CONE, defaultMaterial("#b78fe0")))
                "3D Plane (Ground)" -> GameObject(name = "Ground", transform = TransformDef(Vec3(), Vec3(), Vec3(20f, 1f, 20f)), mesh = MeshDef(MeshShape.PLANE, MaterialDef("#4a7c59", roughness = 0.95f)), physics = defaultPhysics { bodyType = BodyType.STATIC; size = Vec3(0.5f, 0.1f, 0.5f); useGravity = false })
                "Sprite 2D" -> GameObject(name = "Sprite", transform = TransformDef(Vec3(view2D.camX, view2D.camY, 0f)), sprite = SpriteDef("#2f7fe0", "rect"), physics = defaultPhysics { collider = ColliderType.BOX; size = Vec3(0.5f, 0.5f, 0.5f) })
                "Tilemap" -> { val t = TilemapDef(width = 24, height = 12); t.ensureTiles(); for (x in 0 until 24) t.set(x, 0, 1); GameObject(name = "Tilemap", transform = TransformDef(Vec3(view2D.camX - 12f, view2D.camY - 4f, 0f)), tilemap = t) }
                "Directional Light" -> GameObject(name = "Sun", transform = TransformDef(Vec3(5f, 10f, 3f), Vec3(-50f, 25f, 0f)), light = LightDef(LightType.DIRECTIONAL, "#fff2d9", 2.6f, 60f, 45f, true))
                "Point Light" -> GameObject(name = "Point Light", transform = TransformDef(base + Vec3(0f, 2f, 0f)), light = LightDef(LightType.POINT, "#ff9a3c", 16f, 9f, 90f, false))
                "Camera" -> GameObject(name = "Camera", transform = TransformDef(base + Vec3(0f, 4f, 8f), Vec3(-25f, 0f, 0f)), camera = CameraDef(isMain = false))
                "Particles FX" -> GameObject(name = "Particles", transform = TransformDef(base + Vec3(0f, 1f, 0f)), particles = ParticleDef())
                "UI Label" -> GameObject(name = "Label UI", ui = UiDef("label", "Hello EAST!", 16, "#ffffff", "#55000000"))
                "UI Button" -> GameObject(name = "Button UI", ui = UiDef("button", "Tap me", 15, "#ffffff", "#2f9e8f"))
                "Audio Source" -> GameObject(name = "Motor Sound", transform = TransformDef(base), audio = AudioDef(freq = 110f, volume = 0.4f, spatial = true, autoPlay = true, wave = "square"))
                "Nav Patrol Bot" -> GameObject(name = "Patrol Bot", transform = TransformDef(base + Vec3(0f, 0.6f, 0f)),
                    mesh = MeshDef(MeshShape.BOX, defaultMaterial("#d95f4b")),
                    physics = defaultPhysics { bodyType = BodyType.KINEMATIC; useGravity = false },
                    nav = NavDef(mutableListOf(base + Vec3(-3f, 0.6f, 0f), base + Vec3(3f, 0.6f, 0f)), 2f, true))
                "Terrain (sculptable)" -> { val t = TerrainDef(); t.randomHills(11, 1.8f); GameObject(name = "Terrain", transform = TransformDef(base.copyMutable().apply { y = 0f }), terrain = t) }
                "Spot Light" -> GameObject(name = "Spot Light", transform = TransformDef(base + Vec3(0f, 5f, 2f), Vec3(55f, 0f, 0f)), light = LightDef(LightType.SPOT, "#ffe9b0", 30f, 14f, 55f, false))
                "Character Bot" -> GameObject(name = "Bot", transform = TransformDef(base + Vec3(0f, 1f, 0f)),
                    mesh = MeshDef(MeshShape.CAPSULE, defaultMaterial("#35c48d")),
                    physics = defaultPhysics { collider = ColliderType.CAPSULE; size = Vec3(0.35f, 0.8f, 0.35f) },
                    character = CharacterDef(speed = 5f, jumpPower = 9f))
                "Rigged Walker" -> GameObject(name = "Walker", transform = TransformDef(base.copyMutable().apply { y = 0f }),
                    skeletal = SkeletalDef(rig = "builtin", clip = "Walk"))
                else -> GameObject(name = "Object", transform = TransformDef(base))
            }
            if (item.title == "Sprite 2D" || item.title == "Tilemap") showMode(true)
            addObject(obj)
            log("info", "Added ${obj.name}")
            true
        }
        popup.show()
    }

    private fun showObjectMenu(anchor: View, obj: GameObject) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Duplicate"); popup.menu.add("Rename"); popup.menu.add("Delete")
        popup.menu.add("Add Lua script"); popup.menu.add("Add Physics"); popup.menu.add("Add Animation"); popup.menu.add("Add Audio")
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "Duplicate" -> duplicateObject(obj.id)
                "Delete" -> deleteObject(obj.id)
                "Rename" -> RenameDialog(this, obj.name) { obj.name = it; recordChange(force = true); refreshAll() }
                "Add Lua script" -> { beforeChange(); obj.script = ScriptDef(Panels.DEFAULT_LUA); recordChange(force = true); refreshAll(); log("info", "Lua added — edit it in the Inspector, then Play") }
                "Add Physics" -> { beforeChange(); if (obj.physics == null) obj.physics = defaultPhysics(); recordChange(force = true); refreshAll() }
                "Add Animation" -> { beforeChange(); if (obj.animation == null) obj.animation = AnimationDef(); recordChange(force = true); refreshAll() }
                "Add Audio" -> { beforeChange(); if (obj.audio == null) obj.audio = AudioDef(); recordChange(force = true); refreshAll() }
            }
            true
        }
        popup.show()
    }

    private fun showToolMenu() {
        val popup = PopupMenu(this, btnTool)
        for ((t, labelText) in listOf("hand" to "Hand (orbit/pan)", "move" to "Move gizmo", "rotate" to "Rotate gizmo", "scale" to "Scale gizmo", "tile" to "Tile paint (2D)", "sculptUp" to "Sculpt terrain \u2191", "sculptDown" to "Sculpt terrain \u2193")) {
            popup.menu.add(labelText)
        }
        popup.setOnMenuItemClickListener { item ->
            tool = when (item.title.toString()) {
                "Hand (orbit/pan)" -> "hand"; "Move gizmo" -> "move"; "Rotate gizmo" -> "rotate"; "Scale gizmo" -> "scale"
                "Sculpt terrain \u2191" -> "sculptUp"; "Sculpt terrain \u2193" -> "sculptDown"; else -> "tile"
            }
            btnTool.text = "🧰 Tool: ${tool.replaceFirstChar { it.uppercase() }}"
            if (tool == "tile") showMode(true)
            updateStatus()
            true
        }
        popup.show()
    }

    private fun showScenesMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        project.scenes.forEachIndexed { i, s -> popup.menu.add("Go: ${s.name}").setOnMenuItemClickListener { switchScene(i); true } }
        popup.menu.add("New Scene: 3D template")
        popup.menu.add("New Scene: 2D template")
        popup.menu.add("New Scene: Empty")
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "New Scene: 3D template" -> { beforeChange(); project.scenes.add(Templates.template3D()); switchScene(project.scenes.size - 1); recordChange(force = true) }
                "New Scene: 2D template" -> { beforeChange(); val s = Templates.template2D(); s.name = "2D Scene ${project.scenes.size}"; project.scenes.add(s); switchScene(project.scenes.size - 1); recordChange(force = true) }
                "New Scene: Empty" -> { beforeChange(); project.scenes.add(Scene("Scene ${project.scenes.size + 1}")); switchScene(project.scenes.size - 1); recordChange(force = true) }
            }
            true
        }
        // MenuItem click listeners above conflict with popup listener for scene items; Go items handled there.
        popup.show()
    }

    private fun switchScene(index: Int) {
        if (runtime.playing) runtime.stop(restore = false)
        project.activeScene = index.coerceIn(0, project.scenes.size - 1)
        selectedId = null
        runtime = Runtime(project, audio, onLog = { l, m -> log(l, m) }, onSceneLoad = { n -> runOnUiThread { switchSceneByName(n) } }, storageFile = java.io.File(filesDir, "east_storage.json"))
        runtime.cameraPos = { glRenderer.cameraEye() }; runtime.is2DScene = { mode2D }
        GlRenderer.poolsProvider = { runtime.particlePools }
        mode2D = detect2D(project.active)
        showMode(mode2D)
        refreshAll(); updatePlayUi()
        log("info", "Scene: ${project.active.name}")
    }

    private fun switchSceneByName(name: String) {
        val idx = project.scenes.indexOfFirst { it.name == name }
        if (idx >= 0) switchScene(idx) else log("error", "Scene.Load('$name'): scene not found")
    }

    /* ---------------- Play mode ---------------- */
    private fun togglePlay() {
        if (runtime.playing) {
            runtime.paused = !runtime.paused
            log("info", if (runtime.paused) "Paused" else "Resumed")
        } else {
            lastJson = project.toJson() // baseline: Stop restores via Runtime snapshot anyway
            flushScriptEditor(recordUndo = false)
            runtime.start()
        }
        updatePlayUi()
    }

    private fun stopPlay() {
        if (runtime.playing) {
            runtime.stop(restore = true)
            refreshAll()
        }
        updatePlayUi()
    }

    private fun updatePlayUi() {
        val playing = runtime.playing
        btnPlayPause.text = when { !playing -> "▶ Play"; runtime.paused -> "▶ Resume"; else -> "⏸ Pause" }
        joystick.visibility = if (playing) View.VISIBLE else View.GONE
        playButtonsRow.visibility = if (playing) View.VISIBLE else View.GONE
        if (!playing) { joyH = 0f; joyV = 0f; virtualJump = false }
        rebuildUiOverlay()
        updateStatus()
    }

    private fun rebuildUiOverlay() {
        uiOverlay.removeAllViews()
        val scene = project.active
        for (o in scene.objects) {
            val u = o.ui ?: continue
            if (!o.active) continue
            val v: View = if (u.kind == "button") {
                Button(this).apply {
                    text = u.text; textSize = u.fontSize.toFloat()
                    setTextColor(try { Color.parseColor(u.color) } catch (e: Exception) { Color.WHITE })
                    if (u.bg != "#00000000") try { setBackgroundColor(Color.parseColor(u.bg)) } catch (e: Exception) {}
                    setOnClickListener {
                        log("info", "UI button '${u.text}' pressed")
                        audio.playTone(880f, 0.12f, 0.4f)
                        if (runtime.playing) {
                            for ((_, rt) in runtime.luaStates) rt.collision("UI:${u.text}")
                        }
                    }
                }
            } else {
                TextView(this).apply {
                    text = u.text; textSize = u.fontSize.toFloat()
                    setTextColor(try { Color.parseColor(u.color) } catch (e: Exception) { Color.WHITE })
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    if (u.bg != "#00000000") try { setBackgroundColor(Color.parseColor(u.bg)) } catch (e: Exception) {}
                }
            }
            if (u.kind == "panel") {
                val p = View(this); p.minimumHeight = dp(24)
                if (u.bg != "#00000000") try { p.setBackgroundColor(Color.parseColor(u.bg)) } catch (e: Exception) {}
                uiOverlay.addView(p)
            } else uiOverlay.addView(v)
            val lp = v.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = if (uiOverlay.childCount > 1) dp(4) else 0
            v.layoutParams = lp
        }
        uiOverlay.visibility = if (runtime.playing) View.VISIBLE else View.GONE
    }

    /* ---------------- Loop ---------------- */
    private val loopRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val dt = if (lastFrameTime == 0L) 0.016f else ((now - lastFrameTime) / 1000f).coerceIn(0.001f, 0.05f)
            lastFrameTime = now
            frameCount++
            if (now - lastFpsTime >= 500) {
                fps = frameCount * 1000f / maxOf(1L, now - lastFpsTime)
                frameCount = 0; lastFpsTime = now
                updateProfiler()
            }
            if (runtime.playing && !runtime.paused) {
                // Keyboard + joystick -> Input API.
                var h = joyH; var v = joyV
                if (pressedKeys.contains("D") || pressedKeys.contains("Right")) h += 1f
                if (pressedKeys.contains("A") || pressedKeys.contains("Left")) h -= 1f
                if (pressedKeys.contains("W") || pressedKeys.contains("Up")) v += 1f
                if (pressedKeys.contains("S") || pressedKeys.contains("Down")) v -= 1f
                runtime.axisH = h.coerceIn(-1f, 1f); runtime.axisV = v.coerceIn(-1f, 1f)
                val keys = pressedKeys.toMutableSet()
                if (virtualJump) keys.add("Space")
                runtime.keysCsv = keys.joinToString(",")
                runtime.step(dt)
            }
            syncCameraObjects()
            if (mode2D) view2D.invalidate()
            handler.postDelayed(this, 16)
        }
    }

    private fun syncCameraObjects() {
        if (runtime.playing) return
        val scene = project.active
        val mainCam = scene.objects.firstOrNull { it.camera?.isMain == true }
        if (mode2D) {
            if (view2D.camX != lastSync2D.first || view2D.camY != lastSync2D.second) {
                lastSync2D = view2D.camX to view2D.camY
                if (mainCam != null) { mainCam.transform.position.x = view2D.camX; mainCam.transform.position.y = view2D.camY }
            }
        } else {
            val key = Triple(glRenderer.orbitYawDeg, glRenderer.orbitPitchDeg, glRenderer.orbitDist)
            if (key != lastSyncOrbit) {
                lastSyncOrbit = key
                if (mainCam != null) {
                    mainCam.transform.position = glRenderer.cameraEye()
                    mainCam.transform.rotation.y = -glRenderer.orbitYawDeg + 180f
                    mainCam.transform.rotation.x = -glRenderer.orbitPitchDeg
                }
            }
        }
    }

    private fun updateProfiler() {
        if (profilerText.parent == null) return
        val usedMb = (java.lang.Runtime.getRuntime().totalMemory() - java.lang.Runtime.getRuntime().freeMemory()) / (1024 * 1024)
        profilerText.text = "FPS: ${fps.toInt()}   Frame: ${if (fps > 0) (1000f / fps).toInt() else 0} ms\n" +
            "Draw calls: ${glRenderer.drawCalls}   Triangles: ${glRenderer.triangles}   Culled: ${glRenderer.culled}\n" +
            "Physics bodies: ${runtime.bodyCount()}   Lua scripts: ${runtime.luaStates.size}   Objects: ${project.active.objects.size}\n" +
            "Heap: ${usedMb} MB   Quality: ${project.settings.quality}   Mode: ${if (mode2D) "2D" else "3D"}${if (runtime.playing) " ▶" else ""}"
    }

    /* ---------------- Bottom panels content ---------------- */
    private fun buildBottomPanels() {
        buildBuildPanel()
        refreshAssets()
        renderConsole()
    }

    private fun buildBuildPanel() {
        buildBox.removeAllViews()
        fun btnRow(vararg defs: Pair<String, () -> Unit>) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            defs.forEach { (t, f) -> r.addView(mkBtn(t) { f() }) }
            buildBox.addView(r)
        }
        buildBox.addView(smallLabel("Android Export & Project Settings", 11f, "#8fd8cb"))
        btnRow(
            "Export .east.json" to { exportLauncher.launch(project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_") + ".east.json") },
            "Export player_project.json" to { exportLauncher.launch("player_project.json") },
            "Export project (.zip)" to { pendingZipBytes = com.east.engine.model.ProjectZip.export(project); zipExportLauncher.launch(project.name.replace(Regex("[^A-Za-z0-9 _-]"), "_") + ".east.zip") },
            "Import project (.zip)" to { pendingAssetKind = "projectzip"; importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
            "Import .east.json" to { pendingAssetKind = "project"; importLauncher.launch(arrayOf("application/json", "text/plain")) },
            "New Project…" to { showNewProjectDialog() }
        )
        buildBox.addView(smallLabel("APK: this editor IS an Android app. Build its APK with Android Studio (open this repo) or the GitHub Actions workflow (APK artifact). To ship YOUR game as a standalone APK: copy your exported .east.json to assets/player_project.json in a copy of this project and build — see README.", 9f, "#7f95ab"))
        btnRow(
            "Save as Prefab (selected)" to {
                val sel = selectedId?.let { project.active.find(it) }
                if (sel == null) log("error", "Select an object first")
                else {
                    val json = Json.write(objectToMap(sel))
                    project.prefabs.add(PrefabDef(name = sel.name + " Prefab", objectJson = json))
                    recordChange(force = true); refreshAssets()
                    log("ok", "Saved prefab '${sel.name} Prefab' — instantiate from Assets tab")
                }
            }
        )
        // Settings fields.
        fun fieldRow(name: String, initial: String, apply: (String) -> Unit) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(smallLabel(name))
            val e = EditText(this).apply { setText(initial); textSize = 11f; setTextColor(col("#dbe7f3")); setBackgroundColor(col("#101c29")) }
            e.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) { apply(e.text.toString()); recordChange(force = true) } }
            r.addView(e, LinearLayout.LayoutParams(dp(220), LinearLayout.LayoutParams.WRAP_CONTENT))
            buildBox.addView(r)
        }
        fieldRow("App name", project.settings.appName) { project.settings.appName = it; project.name = it; projectNameLabel.text = it }
        fieldRow("Package ID", project.settings.packageId) { project.settings.packageId = it }
        fieldRow("Version name", project.settings.versionName) { project.settings.versionName = it }
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(smallLabel("Quality"))
        val q = Spinner(this)
        q.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("low", "medium", "high"))
        q.setSelection(listOf("low", "medium", "high").indexOf(project.settings.quality).coerceAtLeast(0))
        var qReady = false
        q.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (qReady) { project.settings.quality = listOf("low", "medium", "high")[pos]; recordChange(force = true); log("info", "Quality: ${project.settings.quality} (shadow resolution updates next frame)") }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        q.post { qReady = true }
        r.addView(q)
        r.addView(smallLabel("Orientation"))
        val o = Spinner(this)
        o.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("landscape", "portrait", "sensor"))
        o.setSelection(listOf("landscape", "portrait", "sensor").indexOf(project.settings.orientation).coerceAtLeast(0))
        var oReady = false
        o.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (oReady) {
                    project.settings.orientation = listOf("landscape", "portrait", "sensor")[pos]
                    requestedOrientation = when (project.settings.orientation) {
                        "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        "sensor" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
                        else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    }
                    recordChange(force = true)
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        o.post { oReady = true }
        r.addView(o)
        buildBox.addView(r)
    }

    /* ---------------- Script editor ---------------- */

    private fun openScriptEditorForSelected() {
        bottomPanel.visibility = View.VISIBLE
        val sel = selectedId?.let { project.active.find(it) }
        if (sel?.script != null) selectScriptTarget(objId = sel.id)
        showBottomTab("script")
    }

    private fun selectScriptTarget(objId: String? = null, assetId: String? = null) {
        flushScriptEditor(recordUndo = true)
        scriptTargetObjId = objId; scriptTargetAssetId = assetId
        refreshScriptFiles()
        loadScriptIntoEditor()
    }

    private fun scriptTargetSource(): String? =
        scriptTargetObjId?.let { id -> project.active.find(id)?.script?.source }
            ?: scriptTargetAssetId?.let { id -> project.assets.firstOrNull { it.id == id }?.text }

    private fun flushScriptEditor(recordUndo: Boolean) {
        if (!::scriptEdit.isInitialized || scriptLoading) return
        val text = scriptEdit.text.toString()
        var changed = false
        val objId = scriptTargetObjId; val assetId = scriptTargetAssetId
        if (objId != null) {
            project.active.find(objId)?.script?.let { sc -> if (sc.source != text) { sc.source = text; changed = true } }
        } else if (assetId != null) {
            project.assets.firstOrNull { it.id == assetId }?.let { a -> if (a.text != text) { a.text = text; changed = true } }
        }
        if (changed && recordUndo) recordChange(force = true)
    }

    private fun loadScriptIntoEditor() {
        if (!::scriptEdit.isInitialized) return
        scriptLoading = true
        val src = scriptTargetSource()
        scriptEdit.setText(src ?: "")
        scriptEdit.setSelection(0)
        scriptLoading = false
        scriptTargetLabel.text = when {
            scriptTargetObjId != null -> "Object script: " + (project.active.find(scriptTargetObjId!!)?.name ?: "?")
            scriptTargetAssetId != null -> "Asset: " + (project.assets.firstOrNull { it.id == scriptTargetAssetId }?.name ?: "?")
            else -> "No script selected"
        }
        updateScriptGutter()
        com.east.engine.editor.LuaSyntax.highlight(scriptEdit)
        scriptStatusLabel.text = if (src == null) "Select a script on the left, or tap + New .lua." else ""
        scriptStatusLabel.setTextColor(col("#7f95ab"))
    }

    private fun updateScriptGutter() {
        if (!::scriptGutter.isInitialized || !::scriptEdit.isInitialized) return
        val lines = (scriptEdit.text?.count { it == '\n' } ?: 0) + 1
        scriptGutter.text = (1..lines).joinToString("\n")
    }

    private fun refreshScriptFiles() {
        if (!::scriptFilesBox.isInitialized) return
        scriptFilesBox.removeAllViews()
        for (o in project.active.objects) {
            if (o.script == null) continue
            val tag = if (o.id == scriptTargetObjId) "▸ " else ""
            scriptFilesBox.addView(mkBtn(tag + "ƒ " + o.name) { selectScriptTarget(objId = o.id) })
        }
        for (a in project.assets.filter { it.kind == "script" }) {
            val tag = if (a.id == scriptTargetAssetId) "▸ " else ""
            scriptFilesBox.addView(mkBtn(tag + "▤ " + a.name) { selectScriptTarget(assetId = a.id) })
        }
        if (scriptFilesBox.childCount == 0) scriptFilesBox.addView(smallLabel("(no scripts yet)", 9f, "#7f95ab"))
    }

    private fun createScriptAsset() {
        flushScriptEditor(recordUndo = true)
        var n = project.assets.count { it.kind == "script" } + 1
        var name = "script$n.lua"
        while (project.assets.any { it.name == name }) { n++; name = "script$n.lua" }
        val a = AssetDef(name = name, kind = "script", text = com.east.engine.editor.Panels.DEFAULT_LUA)
        project.assets.add(a)
        recordChange(force = true)
        refreshAssets()
        selectScriptTarget(assetId = a.id)
        log("ok", "Created $name — edit it here, then Attach it to an object")
    }

    private fun attachScriptAssetToSelected() {
        flushScriptEditor(recordUndo = true)
        val assetId = scriptTargetAssetId
        if (assetId == null) { log("info", "Select a .lua asset on the left first, then Attach"); return }
        val sel = selectedId?.let { project.active.find(it) }
        if (sel == null) { log("error", "Select an object in the Hierarchy first"); return }
        val a = project.assets.firstOrNull { it.id == assetId } ?: return
        beforeChange()
        if (sel.script == null) sel.script = ScriptDef()
        sel.script!!.source = a.text ?: ""
        recordChange(force = true); refreshAll()
        log("ok", "Attached '${a.name}' to ${sel.name}")
        selectScriptTarget(objId = sel.id)
    }

    private fun ensureScriptTargetForTemplate(): Boolean {
        if (scriptTargetObjId != null || scriptTargetAssetId != null) return true
        val sel = selectedId?.let { project.active.find(it) } ?: return false
        beforeChange()
        if (sel.script == null) sel.script = ScriptDef()
        recordChange(force = true)
        selectScriptTarget(objId = sel.id)
        return true
    }

    private fun checkScriptEditor() {
        flushScriptEditor(recordUndo = false)
        val src = scriptEdit.text.toString()
        val rt = com.east.engine.lua.LuaRuntime("ScriptEditor")
        if (!rt.loaded) {
            scriptStatusLabel.text = "✗ Lua VM failed to start (native lib missing?)"
            scriptStatusLabel.setTextColor(col("#ff8a7d"))
            return
        }
        val ok = rt.load(src)
        val msg = if (ok) "✓ Syntax OK — " + src.lines().size + " lines" else "✗ " + rt.lastError
        scriptStatusLabel.text = msg
        scriptStatusLabel.setTextColor(col(if (ok) "#7fd48a" else "#ff8a7d"))
        log(if (ok) "ok" else "error", "Script check: $msg")
        rt.close()
    }

    private fun showScriptTemplates(anchor: View) {
        val popup = PopupMenu(this, anchor)
        com.east.engine.editor.LuaSyntax.SNIPPETS.keys.forEach { popup.menu.add(it) }
        popup.setOnMenuItemClickListener { item ->
            val code = com.east.engine.editor.LuaSyntax.SNIPPETS[item.title.toString()]
            if (code != null && ensureScriptTargetForTemplate()) {
                scriptLoading = true
                scriptEdit.setText(code)
                scriptEdit.setSelection(0)
                scriptLoading = false
                flushScriptEditor(recordUndo = true)
                updateScriptGutter()
                com.east.engine.editor.LuaSyntax.highlight(scriptEdit)
                log("ok", "Inserted template '${item.title}'")
            }
            true
        }
        popup.show()
    }

    private fun meshStats(a: AssetDef): String {
        val bytes = a.dataUrl?.let { url ->
            try { Base64.decode(url.substringAfter(","), Base64.DEFAULT) } catch (e: Exception) { null }
        }
        val text = a.text
        val byName: (String) -> ByteArray? = { name ->
            project.assets.firstOrNull { it.name == name || it.name.endsWith("/" + name) }
                ?.dataUrl?.let { u -> try { Base64.decode(u.substringAfter(","), Base64.DEFAULT) } catch (e: Exception) { null } }
                ?: project.assets.firstOrNull { it.name == name || it.name.endsWith("/" + name) }?.text?.toByteArray()
        }
        return try {
            val mesh = when {
                a.name.endsWith(".glb", true) -> com.east.engine.render.MeshFactory.parseGlb(bytes ?: throw IllegalArgumentException("no binary data"), byName)
                a.name.endsWith(".obj", true) -> com.east.engine.render.MeshFactory.parseObj(text ?: throw IllegalArgumentException("no text data"))
                else -> com.east.engine.render.MeshFactory.parseGltf(text ?: throw IllegalArgumentException("no text data"), byName)
            }
            val tris = if (mesh.indices != null) mesh.indices.size / 3 else mesh.vertexCount / 3
            val sk = try {
                val bundle = if (a.name.endsWith(".glb", true)) com.east.engine.render.MeshFactory.parseSkeletalGlb(bytes!!, byName)
                    else com.east.engine.render.MeshFactory.parseSkeletal(text!!, byName)
                " · SKINNED: ${bundle.first.jointCount} joints, clips [${bundle.second.joinToString(", ") { it.name }}]"
            } catch (e: Exception) { "" }
            "${a.name}: ${mesh.vertexCount} verts, $tris tris$sk"
        } catch (e: Exception) { "${a.name}: parse failed — ${e.message}" }
    }

    private fun thumbBitmap(a: AssetDef): android.graphics.Bitmap? {
        val bytes = a.dataUrl?.let { url ->
            try { Base64.decode(url.substringAfter(","), Base64.DEFAULT) } catch (e: Exception) { null }
        } ?: return null
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: Exception) { null }
    }

    private fun refreshAssets() {
        assetsBox.removeAllViews()
        fun btnRow(vararg defs: Pair<String, () -> Unit>) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            defs.forEach { (t, f) -> r.addView(mkBtn(t) { f() }) }
            assetsBox.addView(r)
        }
        btnRow(
            "Import Image" to { pendingAssetKind = "texture"; importLauncher.launch(arrayOf("image/*")) },
            "Import Lua" to { pendingAssetKind = "script"; importLauncher.launch(arrayOf("text/*", "application/octet-stream")) },
            "Import OBJ/glTF/GLB/.bin" to { pendingAssetKind = "mesh"; importLauncher.launch(arrayOf("text/*", "application/octet-stream", "model/*")) },
            "Import Project" to { pendingAssetKind = "project"; importLauncher.launch(arrayOf("application/json", "text/plain")) },
            "Import ZIP" to { pendingAssetKind = "projectzip"; importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }
        )
        assetsBox.addView(smallLabel("Imported assets are assigned in the Inspector (Texture / Mesh asset dropdowns).", 9f, "#7f95ab"))
        if (project.assets.isEmpty()) assetsBox.addView(smallLabel("(no imported assets yet)", 10f, "#7f95ab"))
        for (a in project.assets) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (a.kind == "texture") {
                thumbBitmap(a)?.let { bmp ->
                    val iv = ImageView(this)
                    iv.setImageBitmap(bmp)
                    iv.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                    iv.setPadding(dp(2), 0, dp(4), 0)
                    r.addView(iv)
                }
            }
            r.addView(smallLabel("${a.kind}: ${a.name}", 10f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(mkBtn("Use as script") {
                val sel = selectedId?.let { project.active.find(it) }
                if (sel == null || a.text == null) log("error", "Select an object (asset needs text content)")
                else { beforeChange(); if (sel.script == null) sel.script = ScriptDef(); sel.script!!.source = a.text!!; recordChange(force = true); refreshAll(); log("ok", "Script '${a.name}' attached to ${sel.name}") }
            })
            if (a.kind == "mesh") r.addView(mkBtn("Info") { log("info", meshStats(a)) })
            r.addView(mkBtn("Del") { project.assets.remove(a); recordChange(force = true); refreshAssets() })
            assetsBox.addView(r)
        }
        assetsBox.addView(smallLabel("Prefabs", 11f, "#8fd8cb"))
        if (project.prefabs.isEmpty()) assetsBox.addView(smallLabel("(none — select an object, then Build tab: Save as Prefab)", 10f, "#7f95ab"))
        for (pf in project.prefabs) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(smallLabel(pf.name, 10f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(mkBtn("Instantiate") {
                try {
                    val obj = objectFromMap(Json.parse(pf.objectJson).asMap())
                    obj.id = newId("obj")
                    obj.transform.position += Vec3(0.8f, 0.3f, 0f)
                    project.active.objects.add(obj)
                    recordChange(force = true); select(obj.id)
                    log("ok", "Instantiated prefab ${pf.name}")
                } catch (e: Exception) { log("error", "Prefab failed: ${e.message}") }
            })
            assetsBox.addView(r)
        }
    }

    private fun showNewProjectDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameEdit = EditText(this).apply { setText("My East Game"); setHint("Project name") }
        box.addView(nameEdit)
        val radio = RadioGroup(this)
        val r3 = RadioButton(this).apply { text = "3D Sandbox template"; isChecked = true }
        val r2 = RadioButton(this).apply { text = "2D Platformer template" }
        val r0 = RadioButton(this).apply { text = "Empty project" }
        radio.addView(r3); radio.addView(r2); radio.addView(r0)
        box.addView(radio)
        android.app.AlertDialog.Builder(this)
            .setTitle("New EAST Project")
            .setView(box)
            .setPositiveButton("Create") { _, _ ->
                val name = nameEdit.text.toString().ifBlank { "My East Game" }
                val p = when {
                    r2.isChecked -> { val pp = Templates.emptyProject(name); pp.scenes.clear(); pp.scenes.add(Templates.template2D()); pp.activeScene = 0; pp }
                    r0.isChecked -> { val pp = Templates.emptyProject(name); pp.scenes.clear(); pp.scenes.add(Scene("Scene1")); pp.activeScene = 0; pp }
                    else -> Templates.emptyProject(name)
                }
                loadProject(p, recordUndo = true)
                log("ok", "Created project '$name'")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /* ---------------- Console ---------------- */
    private fun log(level: String, msg: String) {
        val prefix = when (level) { "error" -> "✖"; "warn" -> "⚠"; "lua" -> "◆"; "ok" -> "✔"; else -> "•" }
        logLines.add("$prefix $msg")
        while (logLines.size > 400) logLines.removeAt(0)
        runOnUiThread { renderConsole() }
    }

    private fun renderConsole() {
        if (!::consoleText.isInitialized) return
        consoleText.text = logLines.joinToString("\n")
        consoleScroll.post { consoleScroll.fullScroll(View.FOCUS_DOWN) }
    }

    /* ---------------- Keyboard input ---------------- */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        keyName(keyCode)?.let { pressedKeys.add(it) }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        keyName(keyCode)?.let { pressedKeys.remove(it) }
        return super.onKeyUp(keyCode, event)
    }
    private fun keyName(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_W -> "W"; KeyEvent.KEYCODE_A -> "A"; KeyEvent.KEYCODE_S -> "S"; KeyEvent.KEYCODE_D -> "D"
        KeyEvent.KEYCODE_SPACE -> "Space"
        KeyEvent.KEYCODE_DPAD_UP -> "Up"; KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
        KeyEvent.KEYCODE_DPAD_LEFT -> "Left"; KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
        else -> null
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "asset"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
            }
        } catch (_: Exception) {}
        return name
    }

    override fun onPause() {
        super.onPause()
        glView.onPause()
        saveInternal()
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
    }

    override fun onDestroy() {
        handler.removeCallbacks(loopRunnable)
        if (runtime.playing) runtime.stop(restore = false)
        audio.stopAll()
        super.onDestroy()
    }

    companion object {
        private fun abs(v: Float) = kotlin.math.abs(v)
    }
}
