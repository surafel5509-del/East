package com.east.engine.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.View
import com.east.engine.math.Vec3
import com.east.engine.math.rayFromCamera
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 3D viewport surface with touch navigation:
 * 1 finger drag = orbit (or move selected object with the Move tool),
 * 2 fingers = pinch dolly + pan, tap = pick, long-press = object menu.
 */
class EastGLView(context: Context, val renderer: GlRenderer) : GLSurfaceView(context) {

    var onTap: (Float, Float) -> Unit = { _, _ -> }
    var onLongPress: (Float, Float) -> Unit = { _, _ -> }
    /** When true and the touch starts near the selected object, drag moves it on the ground plane. */
    var moveDragEnabled: () -> Boolean = { false }
    var onDragSelectedDelta: (Vec3) -> Unit = {}
    var isNearSelected: (Float, Float) -> Boolean = { _, _ -> false }
    /** Sculpt mode: while enabled, one-finger drags sculpt instead of orbiting. */
    var sculptEnabled: () -> Boolean = { false }
    var onSculpt: (Float, Float) -> Unit = { _, _ -> }

    private var lastX = 0f; private var lastY = 0f
    private var downX = 0f; private var downY = 0f; private var downTime = 0L
    private var pinchDist = 0f
    private var draggingObject = false
    private var sculpting = false
    private var lastGroundPoint: Vec3? = null
    private var longFired = false
    private val longRunnable = Runnable { if (!longFired) { longFired = true; onLongPress(downX, downY) } }

    // FOV used for picking; renderer updates it every frame.
    var pickFov = 60f

    private fun screenRay(x: Float, y: Float): com.east.engine.math.Ray {
        val ndcX = (x / width.coerceAtLeast(1)) * 2f - 1f
        val ndcY = 1f - (y / height.coerceAtLeast(1)) * 2f
        return rayFromCamera(renderer.camEye, renderer.orbitTarget, Vec3.UP, pickFov, renderer.aspect, ndcX, ndcY)
    }

    private fun groundPoint(x: Float, y: Float, planeY: Float): Vec3? {
        val r = screenRay(x, y)
        if (abs(r.dir.y) < 1e-4f) return null
        val t = (planeY - r.origin.y) / r.dir.y
        if (t < 0f) return null
        return r.origin + r.dir * t
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; downX = event.x; downY = event.y
                downTime = System.currentTimeMillis(); longFired = false
                sculpting = sculptEnabled()
                if (sculpting) { removeCallbacks(longRunnable); onSculpt(event.x, event.y) }
                draggingObject = !sculpting && moveDragEnabled() && isNearSelected(event.x, event.y)
                if (draggingObject) {
                    lastGroundPoint = groundPoint(event.x, event.y, renderer.orbitTarget.y)
                    removeCallbacks(longRunnable)
                } else postDelayed(longRunnable, 550)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longRunnable)
                draggingObject = false; sculpting = false
                if (event.pointerCount == 2) pinchDist = pointerDist(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 2) {
                    val d = pointerDist(event)
                    if (pinchDist > 0f) renderer.orbitDist = (renderer.orbitDist * (pinchDist / d)).coerceIn(3f, 60f)
                    pinchDist = d
                    // Pan target along camera right/up ground projection.
                    val c = pointerCenter(event)
                    val dx = c.first - lastX; val dy = c.second - lastY
                    val k = renderer.orbitDist * 0.0016f
                    val yaw = renderer.orbitYawDeg * Math.PI.toFloat() / 180f
                    val right = Vec3(kotlin.math.cos(yaw), 0f, -kotlin.math.sin(yaw))
                    val fwdGround = Vec3(-kotlin.math.sin(yaw), 0f, -kotlin.math.cos(yaw))
                    renderer.orbitTarget -= right * dx * k
                    renderer.orbitTarget += fwdGround * dy * k
                    lastX = c.first; lastY = c.second
                } else if (event.pointerCount == 1) {
                    val dx = event.x - lastX; val dy = event.y - lastY
                    if (hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > 24f) removeCallbacks(longRunnable)
                    if (sculpting) {
                        onSculpt(event.x, event.y)
                    } else if (draggingObject) {
                        val gp = groundPoint(event.x, event.y, renderer.orbitTarget.y)
                        val prev = lastGroundPoint
                        if (gp != null && prev != null) onDragSelectedDelta(gp - prev)
                        lastGroundPoint = gp
                    } else {
                        renderer.orbitYawDeg -= dx * 0.35f
                        renderer.orbitPitchDeg = (renderer.orbitPitchDeg + dy * 0.35f).coerceIn(-10f, 85f)
                    }
                    lastX = event.x; lastY = event.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longRunnable)
                val dt = System.currentTimeMillis() - downTime
                val moved = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                if (dt < 350 && moved < 30f && !draggingObject && !longFired) onTap(event.x, event.y)
                draggingObject = false; sculpting = false; pinchDist = 0f
            }
        }
        return true
    }

    private fun pointerDist(e: MotionEvent): Float =
        hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble()).toFloat()
    private fun pointerCenter(e: MotionEvent): Pair<Float, Float> =
        (e.getX(0) + e.getX(1)) / 2f to (e.getY(0) + e.getY(1)) / 2f
}

/** Virtual joystick shown in Play mode: axis (−1..1, −1..1) via [onAxis]. */
class JoystickView(context: Context) : View(context) {
    var onAxis: (Float, Float) -> Unit = { _, _ -> }
    private var knobX = 0f; private var knobY = 0f
    private var active = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) / 2f * 0.92f
        paint.style = Paint.Style.FILL; paint.color = Color.argb(70, 255, 255, 255)
        canvas.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 3f; paint.color = Color.argb(160, 255, 255, 255)
        canvas.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.FILL; paint.color = Color.argb(170, 47, 158, 143)
        canvas.drawCircle(cx + knobX * r * 0.62f, cy + knobY * r * 0.62f, r * 0.34f, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cx = width / 2f; val cy = height / 2f
        val maxR = minOf(width, height) / 2f * 0.62f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                active = true
                var dx = (event.x - cx) / maxR; var dy = (event.y - cy) / maxR
                val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (len > 1f) { dx /= len; dy /= len }
                knobX = dx; knobY = dy
                onAxis(dx, -dy) // screen up = forward positive
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = false; knobX = 0f; knobY = 0f
                onAxis(0f, 0f); invalidate()
            }
        }
        return true
    }
}
