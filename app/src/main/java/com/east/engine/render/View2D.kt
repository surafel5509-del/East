package com.east.engine.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import com.east.engine.engine.ParticlePool
import com.east.engine.model.GameObject
import com.east.engine.model.Project
import com.east.engine.model.Scene
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * EAST 2D viewport: Canvas rendering of tilemaps, sprites (procedural patterns
 * or imported textures), particles, grid, collider debug and selection.
 * Camera: one-finger drag pans, pinch zooms, tap selects, long-press opens the obj menu.
 */
class View2D(context: Context) : View(context) {

    var getProject: () -> Project = { throw IllegalStateException("getProject not set") }
    var getSelectedId: () -> String? = { null }
    var isPlaying: () -> Boolean = { false }
    /** Runtime particle pools by object id (play mode). */
    var getPools: () -> Map<String, ParticlePool> = { emptyMap() }
    var onTapSelect: (Float, Float) -> Unit = { _, _ -> }
    var onLongPress: (Float, Float) -> Unit = { _, _ -> }
    var onCameraChanged: () -> Unit = {}

    // Camera in world units.
    var camX = 10f; var camY = 6f; var scalePx = 64f // px per world unit

    private val texCache = HashMap<String, Bitmap?>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f; color = Color.WHITE }

    fun ensureCameraForScene(scene: Scene) {
        val camObj = scene.objects.firstOrNull { it.camera?.isMain == true }
        if (camObj != null) { camX = camObj.transform.position.x; camY = camObj.transform.position.y }
    }

    fun worldToScreenX(wx: Float): Float = width / 2f + (wx - camX) * scalePx
    fun worldToScreenY(wy: Float): Float = height / 2f - (wy - camY) * scalePx
    fun screenToWorldX(sx: Float): Float = camX + (sx - width / 2f) / scalePx
    fun screenToWorldY(sy: Float): Float = camY - (sy - height / 2f) / scalePx

    private fun colorOf(hex: String, fallback: Int = Color.WHITE): Int = try {
        val s = hex.removePrefix("#")
        when (s.length) {
            6 -> Color.rgb(s.substring(0, 2).toInt(16), s.substring(2, 4).toInt(16), s.substring(4, 6).toInt(16))
            8 -> Color.argb(s.substring(0, 2).toInt(16), s.substring(2, 4).toInt(16), s.substring(4, 6).toInt(16), s.substring(6, 8).toInt(16))
            else -> fallback
        }
    } catch (e: Exception) { fallback }

    private fun textureFor(assetId: String?, project: Project): Bitmap? {
        if (assetId == null) return null
        if (texCache.containsKey(assetId)) return texCache[assetId]
        val asset = project.assets.firstOrNull { it.id == assetId }
        val bmp = try {
            val dataUrl = asset?.dataUrl ?: return null.also { texCache[assetId] = null }
            val bytes = Base64.decode(dataUrl.substringAfter(","), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) { null }
        texCache[assetId] = bmp
        return bmp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val project = try { getProject() } catch (e: Exception) { return }
        val scene = project.active
        val st = scene.settings
        val time = System.currentTimeMillis() / 1000f

        // Sky gradient.
        val top = colorOf(st.skyTop); val bot = colorOf(st.skyBottom)
        val grad = android.graphics.LinearGradient(0f, 0f, 0f, height.toFloat(), top, bot, android.graphics.Shader.TileMode.CLAMP)
        paint.shader = grad; paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        // Parallax hills (two layers counter-scrolling with camera).
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(70, 60, 110, 80)
        var i = 0
        while (i < 8) {
            val hx = (((i * 420f - camX * scalePx * 0.3f) % (width + 480f)) + width + 480f) % (width + 480f) - 240f
            canvas.drawCircle(hx, height * 0.92f, 180f + (i % 3) * 40f, paint)
            i++
        }
        paint.color = Color.argb(90, 45, 85, 60)
        i = 0
        while (i < 7) {
            val hx = (((i * 380f - camX * scalePx * 0.55f) % (width + 420f)) + width + 420f) % (width + 420f) - 210f
            canvas.drawCircle(hx, height * 0.98f, 120f + (i % 2) * 50f, paint)
            i++
        }

        // Grid.
        if (st.showGrid) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
            paint.color = Color.argb(55, 255, 255, 255)
            val startX = kotlin.math.floor(screenToWorldX(0f)).toInt()
            val endX = kotlin.math.ceil(screenToWorldX(width.toFloat())).toInt()
            val startY = kotlin.math.floor(screenToWorldY(height.toFloat())).toInt()
            val endY = kotlin.math.ceil(screenToWorldY(0f)).toInt()
            var gx = startX
            while (gx <= endX) { val sx = worldToScreenX(gx.toFloat()); canvas.drawLine(sx, 0f, sx, height.toFloat(), paint); gx++ }
            var gy = startY
            while (gy <= endY) { val sy = worldToScreenY(gy.toFloat()); canvas.drawLine(0f, sy, width.toFloat(), sy, paint); gy++ }
        }

        // Tilemaps.
        for (o in scene.objects) {
            val tm = o.tilemap ?: continue
            if (!o.active) continue
            tm.ensureTiles()
            val ox = o.transform.position.x; val oy = o.transform.position.y; val ts = tm.tileSize
            val sheetBmp = textureFor(tm.textureAssetId, project)
            for (ty in 0 until tm.height) for (tx in 0 until tm.width) {
                val v = tm.get(tx, ty)
                if (v == 0) continue
                val x0 = worldToScreenX(ox + tx * ts); val x1 = worldToScreenX(ox + (tx + 1) * ts)
                val y1 = worldToScreenY(oy + ty * ts); val y0 = worldToScreenY(oy + (ty + 1) * ts)
                paint.style = Paint.Style.FILL
                if (sheetBmp != null) {
                    // Tile sheet: painted value v (1-based) indexes the sheet left->right, top->bottom.
                    val cols = tm.sheetCols(sheetBmp.width); val rows = tm.sheetRows(sheetBmp.height)
                    val total = maxOf(1, cols * rows)
                    val ti = ((v - 1) % total + total) % total
                    val sx = (ti % cols) * tm.tilePx; val sy = (ti / cols) * tm.tilePx
                    val src = android.graphics.Rect(sx, sy, sx + tm.tilePx, sy + tm.tilePx)
                    canvas.drawBitmap(sheetBmp, src, RectF(x0, y0, x1, y1), paint)
                } else {
                    val colHex = tm.palette.getOrElse(v) { "#8899aa" }
                    paint.color = colorOf(colHex, Color.GRAY)
                    canvas.drawRect(x0, y0, x1, y1, paint)
                }
                paint.color = Color.argb(60, 0, 0, 0)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f
                canvas.drawRect(x0, y0, x1, y1, paint)
            }
        }

        // Particles (behind sprites look fine for emitters).
        drawParticles(canvas, scene, time)

        // Sprites.
        val selId = getSelectedId()
        for (o in scene.objects) {
            val spr = o.sprite ?: continue
            if (!o.active) continue
            drawSprite(canvas, o, project, time)
            if (o.id == selId && !isPlaying()) {
                val b = spriteBounds(o)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 3f; paint.color = Color.YELLOW
                canvas.drawRect(worldToScreenX(b.left), worldToScreenY(b.top), worldToScreenX(b.right), worldToScreenY(b.bottom), paint)
            }
            if (st.showColliders && o.physics != null) {
                val p = o.physics!!
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f; paint.color = Color.argb(200, 90, 255, 140)
                val x0 = worldToScreenX(o.transform.position.x - p.size.x); val x1 = worldToScreenX(o.transform.position.x + p.size.x)
                val y0 = worldToScreenY(o.transform.position.y + p.size.y); val y1 = worldToScreenY(o.transform.position.y - p.size.y)
                if (p.collider.name == "CIRCLE") canvas.drawCircle((x0 + x1) / 2, (y0 + y1) / 2, (x1 - x0) / 2, paint)
                else canvas.drawRect(x0, y0, x1, y1, paint)
            }
        }

        // Object labels in edit mode.
        if (!isPlaying()) {
            paint.style = Paint.Style.FILL
            for (o in scene.objects) {
                if (!o.active || o.sprite == null) continue
                val x = worldToScreenX(o.transform.position.x) - o.name.length * 7f
                val y = worldToScreenY(o.transform.position.y) - scalePx * 0.75f
                paint.color = Color.argb(180, 10, 20, 30); paint.style = Paint.Style.FILL
                canvas.drawRect(x - 4, y - 22f, x + o.name.length * 14f + 4, y + 6f, paint)
                paint.color = Color.WHITE; paint.style = Paint.Style.FILL
                canvas.drawText(o.name, x, y, textPaint)
            }
        }
    }

    data class Bounds(val left: Float, val right: Float, val top: Float, val bottom: Float)
    fun spriteBounds(o: GameObject): Bounds {
        val hw = o.physics?.size?.x ?: (0.5f * o.transform.scale.x)
        val hh = o.physics?.size?.y ?: (0.5f * o.transform.scale.y)
        val w = maxOf(hw, 0.25f); val h = maxOf(hh, 0.25f)
        return Bounds(o.transform.position.x - w, o.transform.position.x + w, o.transform.position.y + h, o.transform.position.y - h)
    }

    private fun drawSprite(canvas: Canvas, o: GameObject, project: Project, time: Float) {
        val spr = o.sprite!!
        val b = spriteBounds(o)
        val x0 = worldToScreenX(b.left); val x1 = worldToScreenX(b.right)
        val y0 = worldToScreenY(b.top); val y1 = worldToScreenY(b.bottom)
        val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2
        val bmp = textureFor(spr.textureAssetId, project)
        paint.reset(); paint.isAntiAlias = true
        if (bmp != null) {
            paint.style = Paint.Style.FILL
            // Sprite-sheet: frameCount frames laid out horizontally.
            val srcRect = if (spr.frameCount > 1) {
                val fw = bmp.width / spr.frameCount
                val frameIdx = (kotlin.math.floor(time * spr.frameSpeed).toLong() % spr.frameCount).toInt()
                android.graphics.Rect(frameIdx * fw, 0, (frameIdx + 1) * fw, bmp.height)
            } else null
            if (spr.flipX) {
                canvas.save(); canvas.scale(-1f, 1f, cx, cy)
                if (srcRect != null) canvas.drawBitmap(bmp, srcRect, RectF(x0, y0, x1, y1), paint)
                else canvas.drawBitmap(bmp, null, RectF(x0, y0, x1, y1), paint)
                canvas.restore()
            } else {
                if (srcRect != null) canvas.drawBitmap(bmp, srcRect, RectF(x0, y0, x1, y1), paint)
                else canvas.drawBitmap(bmp, null, RectF(x0, y0, x1, y1), paint)
            }
            return
        }
        paint.style = Paint.Style.FILL
        paint.color = colorOf(spr.color)
        when (spr.pattern) {
            "circle" -> canvas.drawOval(x0, y0, x1, y1, paint)
            "coin" -> {
                val squish = abs(cos(time * 3f)).coerceAtLeast(0.25f)
                val hw = (x1 - x0) / 2 * squish
                canvas.drawOval(cx - hw, y0, cx + hw, y1, paint)
                paint.color = Color.argb(120, 255, 255, 255)
                canvas.drawOval(cx - hw * 0.4f, y0 + (y1 - y0) * 0.2f, cx + hw * 0.1f, y0 + (y1 - y0) * 0.45f, paint)
            }
            "hero" -> {
                // Walk-cycle legs (swing while moving horizontally).
                val vx = kotlin.math.abs(o.physics?.velocity?.x ?: 0f)
                val swing = if (vx > 0.2f) kotlin.math.sin(time * 14f) * (x1 - x0) * 0.22f else 0f
                paint.color = Color.rgb(45, 55, 80)
                val legH = (y1 - cy) * 0.35f
                canvas.drawRect(x0 + (x1 - x0) * 0.18f + swing, y1 - legH, x0 + (x1 - x0) * 0.42f + swing, y1, paint)
                canvas.drawRect(x0 + (x1 - x0) * 0.58f - swing, y1 - legH, x0 + (x1 - x0) * 0.82f - swing, y1, paint)
                paint.color = colorOf(spr.color)
                val body = RectF(x0, cy, x1, y1 - legH * 0.55f)
                canvas.drawRoundRect(body, 8f, 8f, paint)
                // head
                paint.color = Color.rgb(255, 214, 170)
                canvas.drawRoundRect(RectF(x0 + (x1 - x0) * 0.22f, y0, x1 - (x1 - x0) * 0.22f, cy + (y1 - y0) * 0.12f), 10f, 10f, paint)
                paint.color = colorOf(spr.color)
                val dir = if (spr.flipX) -1f else 1f
                paint.color = Color.BLACK
                canvas.drawCircle(cx + dir * (x1 - x0) * 0.12f, y0 + (y1 - y0) * 0.22f, (x1 - x0) * 0.06f, paint)
                canvas.drawCircle(cx + dir * (x1 - x0) * 0.24f, y0 + (y1 - y0) * 0.22f, (x1 - x0) * 0.06f, paint)
                paint.color = colorOf(spr.color)
                canvas.drawRect(x0 + (x1 - x0) * 0.3f, y0, x1 - (x1 - x0) * 0.3f, y0 + (y1 - y0) * 0.12f, paint)
            }
            "enemy" -> {
                canvas.drawRoundRect(RectF(x0, y0, x1, y1), 12f, 12f, paint)
                paint.color = Color.WHITE
                canvas.drawCircle(cx - (x1 - x0) * 0.18f, cy - (y1 - y0) * 0.1f, (x1 - x0) * 0.12f, paint)
                canvas.drawCircle(cx + (x1 - x0) * 0.18f, cy - (y1 - y0) * 0.1f, (x1 - x0) * 0.12f, paint)
                paint.color = Color.BLACK
                canvas.drawCircle(cx - (x1 - x0) * 0.18f, cy - (y1 - y0) * 0.08f, (x1 - x0) * 0.06f, paint)
                canvas.drawCircle(cx + (x1 - x0) * 0.18f, cy - (y1 - y0) * 0.08f, (x1 - x0) * 0.06f, paint)
                paint.strokeWidth = 4f; paint.style = Paint.Style.STROKE; paint.color = Color.BLACK
                canvas.drawLine(cx - (x1 - x0) * 0.25f, y1 - (y1 - y0) * 0.25f, cx + (x1 - x0) * 0.25f, y1 - (y1 - y0) * 0.15f, paint)
            }
            else -> canvas.drawRoundRect(RectF(x0, y0, x1, y1), 6f, 6f, paint)
        }
    }

    private fun drawParticles(canvas: Canvas, scene: Scene, time: Float) {
        val pools = getPools()
        val playing = isPlaying()
        paint.reset(); paint.isAntiAlias = true; paint.style = Paint.Style.FILL
        for (o in scene.objects) {
            val def = o.particles ?: continue
            if (!o.active) continue
            paint.color = colorOf(def.color)
            val r = (def.size * scalePx).coerceAtLeast(2f)
            val pool = pools[o.id]
            if (playing && pool != null) {
                for (i in 0 until pool.count) {
                    val x = worldToScreenX(pool.positions[i * 3]); val y = worldToScreenY(pool.positions[i * 3 + 1])
                    canvas.drawCircle(x, y, r, paint)
                }
            } else if (!playing) {
                val ox = o.transform.position.x; val oy = o.transform.position.y
                for (i in 0 until def.count) {
                    val seed = (i * 40503) % 1000
                    val phase = ((time / def.lifetime) + seed / 1000f) % 1f
                    val ang = (seed % 628) / 100f
                    val wx = ox + cos(ang) * def.spread * phase * 0.6f
                    val wy = oy + sin(ang * 2f) * phase * 2f + def.gravity * phase * phase * 0.4f
                    canvas.drawCircle(worldToScreenX(wx), worldToScreenY(wy), r, paint)
                }
            }
        }
        paint.reset()
    }

    fun hitTest(sx: Float, sy: Float): GameObject? {
        val scene = getProject().active
        val wx = screenToWorldX(sx); val wy = screenToWorldY(sy)
        for (o in scene.objects.asReversed()) {
            if (!o.active || o.sprite == null) continue
            val b = spriteBounds(o)
            if (wx in b.left..b.right && wy in b.bottom..b.top) return o
        }
        return null
    }

    /* ---------------- Touch: pan / pinch / tap / long-press ---------------- */
    private var lastX = 0f; private var lastY = 0f
    private var downTime = 0L; private var downX = 0f; private var downY = 0f
    private var pinchDist = 0f; private var pinchCenter = Pair(0f, 0f)
    private var longFired = false
    private val longRunnable = Runnable {
        if (!longFired) { longFired = true; onLongPress(downX, downY) }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; downX = event.x; downY = event.y
                downTime = System.currentTimeMillis(); longFired = false
                postDelayed(longRunnable, 550)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longRunnable)
                if (event.pointerCount == 2) {
                    pinchDist = pointerDist(event); pinchCenter = pointerCenter(event)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 2) {
                    val d = pointerDist(event); val c = pointerCenter(event)
                    if (pinchDist > 0f) {
                        val centerWorldX = screenToWorldX(c.first); val centerWorldY = screenToWorldY(c.second)
                        scalePx = (scalePx * (d / pinchDist)).coerceIn(12f, 320f)
                        camX += centerWorldX - screenToWorldX(c.first)
                        camY += centerWorldY - screenToWorldY(c.second)
                        onCameraChanged()
                    }
                    pinchDist = d; pinchCenter = c
                    lastX = c.first; lastY = c.second
                } else if (event.pointerCount == 1) {
                    val dx = event.x - lastX; val dy = event.y - lastY
                    if (hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > 24f) removeCallbacks(longRunnable)
                    camX -= dx / scalePx; camY += dy / scalePx
                    lastX = event.x; lastY = event.y
                    onCameraChanged()
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longRunnable)
                val dt = System.currentTimeMillis() - downTime
                val moved = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                if (dt < 350 && moved < 28f && !longFired) onTapSelect(event.x, event.y)
                pinchDist = 0f
            }
        }
        return true
    }

    private fun pointerDist(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1); val dy = e.getY(0) - e.getY(1)
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }
    private fun pointerCenter(e: MotionEvent): Pair<Float, Float> =
        (e.getX(0) + e.getX(1)) / 2f to (e.getY(0) + e.getY(1)) / 2f
}
