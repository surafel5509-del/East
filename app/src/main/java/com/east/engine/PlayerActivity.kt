package com.east.engine

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.east.engine.audio.AudioEngine
import com.east.engine.engine.Runtime
import com.east.engine.model.Project
import com.east.engine.model.Templates
import com.east.engine.render.EastGLView
import com.east.engine.render.GlRenderer
import com.east.engine.render.JoystickView
import com.east.engine.render.View2D

/**
 * EAST Player: runs a game project with no editor UI.
 * Put your exported .east.json at assets/player_project.json and rebuild the APK
 * to ship a standalone game. Without that asset it plays the built-in 3D template.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var project: Project
    private lateinit var runtime: Runtime
    private lateinit var glRenderer: GlRenderer
    private lateinit var glView: EastGLView
    private lateinit var view2D: View2D
    private var twoD = false
    private var joyH = 0f; private var joyV = 0f; private var virtualJump = false
    private val pressedKeys = HashSet<String>()
    private val handler = Handler(Looper.getMainLooper())
    private var lastTime = 0L
    private val audio = AudioEngine()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        project = try {
            val text = assets.open("player_project.json").bufferedReader().readText()
            Project.fromJson(text)
        } catch (e: Exception) {
            Templates.emptyProject("EAST Game")
        }
        twoD = project.active.objects.any { it.tilemap != null || it.sprite != null }

        runtime = Runtime(project, audio, onLog = { level, msg -> if (level == "error") android.util.Log.e("EAST", msg) },
            storageFile = java.io.File(filesDir, "east_storage.json"),
            onSceneLoad = { name ->
                val idx = project.scenes.indexOfFirst { it.name == name }
                if (idx >= 0) {
                    runOnUiThread {
                        if (runtime.playing) runtime.stop(restore = false)
                        project.activeScene = idx
                        runtime = Runtime(project, audio, onLog = { l, m -> if (l == "error") android.util.Log.e("EAST", m) },
                            storageFile = java.io.File(filesDir, "east_storage.json"),
                            onSceneLoad = { /* nested scene loads handled by new runtime loop reads */ })
                        runtime.cameraPos = { glRenderer.cameraEye() }
                        runtime.is2DSceneOverride = twoD
                        GlRenderer.poolsProvider = { runtime.particlePools }
                        runtime.start(); rebuildUi()
                        if (twoD) view2D.invalidate()
                    }
                }
            })
        runtime.is2DSceneOverride = twoD

        glRenderer = GlRenderer(getProject = { project }, getSelectedId = { null }, isPlaying = { true })
        // Follow the Player/Hero object with the orbit target when present.
        runtime.cameraPos = { glRenderer.cameraEye() }
        GlRenderer.poolsProvider = { runtime.particlePools }

        val host = FrameLayout(this)
        glView = EastGLView(this, glRenderer)
        glView.setEGLContextClientVersion(3)
        glView.setRenderer(glRenderer)
        glView.renderMode = android.opengl.GLSurfaceView.RENDERMODE_CONTINUOUSLY

        view2D = View2D(this)
        view2D.getProject = { project }
        view2D.isPlaying = { true }
        view2D.getPools = { runtime.particlePools }

        if (twoD) {
            view2D.ensureCameraForScene(project.active)
            host.addView(view2D)
            // Follow scripted hero loosely: keep camera centered on first sprite that moves? (pan via touch still works)
        } else {
            host.addView(glView)
        }

        val joystick = JoystickView(this).apply { onAxis = { h, v -> joyH = h; joyV = v } }
        val joyLp = FrameLayout.LayoutParams(dp(130), dp(130), Gravity.BOTTOM or Gravity.START)
        joyLp.leftMargin = dp(12); joyLp.bottomMargin = dp(12)
        joystick.layoutParams = joyLp
        host.addView(joystick)

        val jump = Button(this).apply {
            text = "JUMP"; textSize = 12f
            setOnTouchListener { _, ev ->
                virtualJump = ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE
                true
            }
        }
        val jumpLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        jumpLp.rightMargin = dp(14); jumpLp.bottomMargin = dp(18)
        jump.layoutParams = jumpLp
        host.addView(jump)

        val exit = Button(this).apply {
            text = "✕"; textSize = 12f
            setOnClickListener { finish() }
        }
        val exitLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        exitLp.rightMargin = dp(8); exitLp.topMargin = dp(8)
        exit.layoutParams = exitLp
        host.addView(exit)

        uiHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val uiLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        uiLp.topMargin = dp(8)
        uiHost.layoutParams = uiLp
        host.addView(uiHost)

        setContentView(host)
        rebuildUi()
        runtime.start()
        handler.post(loop)
    }

    private lateinit var uiHost: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rebuildUi() {
        if (!::uiHost.isInitialized) return
        uiHost.removeAllViews()
        for (o in project.active.objects) {
            val u = o.ui ?: continue
            if (!o.active) continue
            if (u.kind == "button") {
                val b = Button(this).apply {
                    text = u.text; textSize = u.fontSize.toFloat()
                    setTextColor(try { Color.parseColor(u.color) } catch (e: Exception) { Color.WHITE })
                    if (u.bg != "#00000000") try { setBackgroundColor(Color.parseColor(u.bg)) } catch (e: Exception) {}
                    setOnClickListener {
                        audio.playTone(880f, 0.12f, 0.4f)
                        for ((_, rt) in runtime.luaStates) rt.collision("UI:${u.text}")
                    }
                }
                uiHost.addView(b)
            } else if (u.kind == "label") {
                val t = TextView(this).apply {
                    text = u.text; textSize = u.fontSize.toFloat()
                    setTextColor(try { Color.parseColor(u.color) } catch (e: Exception) { Color.WHITE })
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    if (u.bg != "#00000000") try { setBackgroundColor(Color.parseColor(u.bg)) } catch (e: Exception) {}
                }
                uiHost.addView(t)
            } else {
                val p = View(this); p.minimumHeight = dp(24)
                if (u.bg != "#00000000") try { p.setBackgroundColor(Color.parseColor(u.bg)) } catch (e: Exception) {}
                uiHost.addView(p)
            }
        }
    }

    private val loop = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val dt = if (lastTime == 0L) 0.016f else ((now - lastTime) / 1000f).coerceIn(0.001f, 0.05f)
            lastTime = now
            if (runtime.playing && !runtime.paused) {
                var h = joyH; var v = joyV
                if (pressedKeys.contains("D") || pressedKeys.contains("Right")) h += 1f
                if (pressedKeys.contains("A") || pressedKeys.contains("Left")) h -= 1f
                if (pressedKeys.contains("W") || pressedKeys.contains("Up")) v += 1f
                if (pressedKeys.contains("S") || pressedKeys.contains("Down")) v -= 1f
                runtime.axisH = h.coerceIn(-1f, 1f); runtime.axisV = v.coerceIn(-1f, 1f)
                val keys = pressedKeys.toMutableSet(); if (virtualJump) keys.add("Space")
                runtime.keysCsv = keys.joinToString(",")
                runtime.step(dt)
                if (!twoD) {
                    // Gentle follow: orbit target = Player/Hero if present.
                    val hero = project.active.findByName("Player") ?: project.active.findByName("Hero")
                    if (hero != null) {
                        val t = project.active.worldOf(hero).position
                        glRenderer.orbitTarget = com.east.engine.math.Vec3(t.x, t.y + 0.5f, t.z)
                    }
                } else {
                    val hero = project.active.findByName("Hero") ?: project.active.findByName("Player")
                    if (hero != null && ::view2D.isInitialized) {
                        view2D.camX = hero.transform.position.x
                        view2D.camY = hero.transform.position.y + 1f
                    }
                }
            }
            if (twoD && ::view2D.isInitialized) view2D.invalidate()
            handler.postDelayed(this, 16)
        }
    }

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

    override fun onPause() { super.onPause(); if (::glView.isInitialized) glView.onPause() }
    override fun onResume() { super.onResume(); if (::glView.isInitialized) glView.onResume() }
    override fun onDestroy() {
        handler.removeCallbacks(loop)
        if (::runtime.isInitialized && runtime.playing) runtime.stop(restore = false)
        audio.stopAll()
        super.onDestroy()
    }
}
