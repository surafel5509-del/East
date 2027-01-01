package com.east.engine.editor

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.EditText

/**
 * Lightweight Lua syntax highlighting for the EAST script editor plus a
 * library of ready-to-run starter scripts (Templates menu). Highlighting is
 * token-based (comments → strings → numbers/keywords) and capped for
 * performance on very large files.
 */
object LuaSyntax {

    private val KEYWORDS = setOf(
        "local", "function", "end", "if", "then", "else", "elseif", "for", "while", "do",
        "return", "break", "in", "and", "or", "not", "nil", "true", "false", "repeat", "until"
    )

    private const val MAX_HIGHLIGHT_CHARS = 60000
    private val COL_COMMENT = Color.parseColor("#6b8299")
    private val COL_STRING = Color.parseColor("#ffd479")
    private val COL_NUMBER = Color.parseColor("#ff9e7d")
    private val COL_KEYWORD = Color.parseColor("#7fd4ff")
    private val COL_API = Color.parseColor("#8fd8cb")

    /** EAST API table names get their own tint so calls are easy to spot. */
    private val APIS = setOf(
        "Transform", "Input", "Physics", "Rigidbody", "Audio", "GameObject", "Object",
        "Scene", "Storage", "Anim", "print", "Log"
    )

    private var applying = false

    /** Apply coloring spans to [edit]'s current text (cursor/selection preserved). */
    fun highlight(edit: EditText) {
        if (applying) return
        applying = true
        try { highlightInner(edit) } finally { applying = false }
    }

    private fun highlightInner(edit: EditText) {
        val text = edit.text ?: return
        val src = text.toString()
        if (src.length > MAX_HIGHLIGHT_CHARS) return
        val selStart = edit.selectionStart; val selEnd = edit.selectionEnd
        val out = SpannableStringBuilder(src)
        val commentRanges = mutableListOf<IntRange>()
        val stringRanges = mutableListOf<IntRange>()

        fun span(range: IntRange, color: Int) {
            if (range.first < 0 || range.last >= src.length || range.first > range.last) return
            out.setSpan(ForegroundColorSpan(color), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        fun inRanges(pos: Int, ranges: List<IntRange>): Boolean = ranges.any { pos in it }

        // Comments (-- to end of line; long comments --[[ ]] handled simply).
        var i = 0
        while (i < src.length - 1) {
            if (src[i] == '-' && src[i + 1] == '-') {
                var end = src.indexOf('\n', i)
                if (end < 0) end = src.length - 1
                if (end + 1 < src.length && src[end + 1] == '\n') { /* keep */ }
                val r = i..end
                commentRanges.add(r); span(r, COL_COMMENT)
                i = end + 1
            } else i++
        }
        // Strings.
        var j = 0
        while (j < src.length) {
            val c = src[j]
            if ((c == '"' || c == '\'') && !inRanges(j, commentRanges)) {
                var k = j + 1
                while (k < src.length && src[k] != c && src[k] != '\n') {
                    if (src[k] == '\\') k++
                    k++
                }
                if (k < src.length && src[k] == c) {
                    val r = j..k
                    stringRanges.add(r); span(r, COL_STRING)
                    j = k + 1
                    continue
                }
            }
            j++
        }
        // Words: keywords, API tables, numbers.
        val wordRe = Regex("[A-Za-z_][A-Za-z0-9_]*|\\d+(?:\\.\\d+)?")
        for (m in wordRe.findAll(src)) {
            val pos = m.range.first
            if (inRanges(pos, commentRanges) || inRanges(pos, stringRanges)) continue
            val w = m.value
            when {
                KEYWORDS.contains(w) -> span(m.range, COL_KEYWORD)
                APIS.contains(w) -> span(m.range, COL_API)
                w[0].isDigit() -> span(m.range, COL_NUMBER)
            }
        }
        edit.setText(out)
        try { edit.setSelection(selStart.coerceIn(0, src.length), selEnd.coerceIn(0, src.length)) } catch (_: Exception) {}
    }

    /** Ready-to-run starter scripts, insertable from the Script tab Templates menu. */
    val SNIPPETS: LinkedHashMap<String, String> = linkedMapOf(
        "Blank script" to """-- EAST Lua script
-- Callbacks: Start() once at Play, Update(dt) every frame,
-- OnCollisionEnter(otherName) when a physics contact begins.
function Start()
  print("Hello from " .. GameObject.SelfName() .. "!")
end

function Update(dt)
end
""",
        "Move with axes (2D/3D)" to """-- Move this object with Input axes (WASD / arrows / joystick).
-- Horizontal = right+, Vertical = up/forward+.
local speed = 4

function Update(dt)
  local h = Input.GetAxis("Horizontal")
  local v = Input.GetAxis("Vertical")
  Transform.Translate(h * speed * dt, 0, -v * speed * dt)
end
""",
        "Platformer jump" to """-- Horizontal run + grounded jump (Space / JUMP button).
-- Needs a Physics component with gravity.
local speed = 5
local jumpPower = 9

function Update(dt)
  local h = Input.GetAxis("Horizontal")
  Transform.Translate(h * speed * dt, 0, 0)
  if Input.IsKeyPressed("Space") and Physics.IsGrounded() then
    Rigidbody.AddVelocity(0, jumpPower, 0)
  end
end
""",
        "Spin + bob" to """-- Idle animation without any components.
local t = 0

function Update(dt)
  t = t + dt
  Transform.RotateY(90 * dt)
  local x, y, z = Transform.GetPosition()
  Transform.SetPosition(x, 1.0 + math.sin(t * 2.0) * 0.25, z)
end
""",
        "Pickup counter + save" to """-- Collect coins: each new contact with a *Coin* object
-- plays a tone, bumps a persistent high score (Storage).
local score = 0

function Start()
  score = tonumber(Storage.GetOr("score", "0")) or 0
  print("Score: " .. score)
end

function OnCollisionEnter(other)
  if string.find(other, "Coin") then
    score = score + 1
    Storage.Set("score", tostring(score))
    Audio.PlayTone(880, 0.15)
    print("Coin! Score = " .. score)
    Object.Translate(other, 0, 100, 0) -- fling the coin away (or deactivate it)
  end
end
""",
        "Chase the player" to """-- Simple patrol: walk toward the object named "Player".
local speed = 2.0

function Update(dt)
  local mx, my, mz = Transform.GetPosition()
  local tx, ty, tz = Object.GetPosition("Player")
  if tx then
    local dx = tx - mx
    local dz = tz - mz
    local len = math.sqrt(dx * dx + dz * dz)
    if len > 0.1 then
      Transform.Translate(dx / len * speed * dt, 0, dz / len * speed * dt)
      Transform.SetRotation(0, math.deg(math.atan2(dx, dz)), 0)
    end
  end
end
""",
        "Drive animation state" to """-- Feed the AnimMachine: "move" param = input magnitude.
-- States Idle <-> Walk crossfade automatically.
function Update(dt)
  local h = Input.GetAxis("Horizontal")
  local v = Input.GetAxis("Vertical")
  Anim.SetFloat("move", h * h + v * v)
end

function OnCollisionEnter(other)
  if other == "Enemy" then
    Anim.Play("Hurt")        -- manual state request (crossfades)
    Audio.PlayTone(220, 0.3)
  end
end
""",
        "Timer → next scene" to """-- After 5 seconds of play, load another scene.
local t = 0

function Update(dt)
  t = t + dt
  if t >= 5 then
    Scene.Load("Scene1")
  end
end
""",
        "Look at movement" to """-- Face the direction of input (2D top-down style).
function Update(dt)
  local h = Input.GetAxis("Horizontal")
  local v = Input.GetAxis("Vertical")
  if h ~= 0 or v ~= 0 then
    local angle = math.deg(math.atan2(h, -v))
    Transform.SetRotation(0, angle, 0)
  end
  Transform.Translate(h * 3 * dt, 0, -v * 3 * dt)
end
"""
    )
}
