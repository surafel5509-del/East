# EAST Lua API Reference

Lua **5.4.7** (vendored from lua/lua, MIT), one sandboxed VM per scripted object.
Base/string/math/table/utf8/coroutine libraries are available.
`io`, `os`, `package`, `debug`, `dofile`, `loadfile`, `require` are **nil** in the sandbox.

## Lifecycle

```lua
function Start()
  print("Hello")          -- goes to the editor Console (Play mode)
end

function Update(dt)       -- dt in seconds
end

function OnCollisionEnter(otherName)  -- new physics contact (incl. triggers)
end
```

UI buttons call `OnCollisionEnter("UI:<text>")` on every scripted object —
handle it like:

```lua
function OnCollisionEnter(other)
  if other == "UI:Tap me" then print("button!") end
end
```

## Transform (your object)

| Call | Returns |
|---|---|
| `Transform.Translate(x, y, z)` | — (relative move) |
| `Transform.SetPosition(x, y, z)` | — |
| `Transform.GetPosition()` | `x, y, z` |
| `Transform.RotateY(degrees)` | — |
| `Transform.Rotate(xDeg, yDeg, zDeg)` | — |
| `Transform.SetRotation(x, y, z)` | — |
| `Transform.GetRotation()` | `x, y, z` |

## Input

| Call | Returns |
|---|---|
| `Input.GetAxis("Horizontal")` | −1..1 (A/D, arrows, joystick X) |
| `Input.GetAxis("Vertical")` | −1..1 (W/S, arrows, joystick Y) |
| `Input.IsKeyPressed("Space")` / `IsKeyDown` | boolean — W A S D, Space, Up/Down/Left/Right |

## Physics / Rigidbody

| Call | Returns |
|---|---|
| `Physics.IsGrounded()` | boolean (support below, from last physics step) |
| `Physics.RaycastDown(maxDist)` | `hit, dist, objectName` (ray from object centre down) |
| `Rigidbody.AddVelocity(x, y, z)` | instant velocity change |
| `Rigidbody.AddForce(x, y, z)` | force queued for this frame (÷ mass, ×dt) |

## Audio

| Call | Returns |
|---|---|
| `Audio.PlayTone(freqHz, durationSec)` | — one-shot synthesized tone |
| `Audio.PlayTone(freqHz)` | 0.5 s |

## Objects & scenes

| Call | Returns |
|---|---|
| `GameObject.SelfName()` | your object's name |
| `GameObject.Find(name)` | boolean (exists in scene) |
| `Object.Translate(name, x, y, z)` | move any object by name (self = fast path) |
| `Scene.Load(name)` | switch to scene by name (applied after this frame) |
| `print(...)`, `Log(...)` | console output |

Global: `deltaTime` (same value passed to `Update`).

## Example (the bundled 3D template player)

```lua
local speed = 6.0
function Start() print("Welcome to EAST Engine!") end
function Update(dt)
  local mx = Input.GetAxis("Horizontal")
  local mz = Input.GetAxis("Vertical")
  if mx ~= 0 or mz ~= 0 then
    Transform.Translate(mx * speed * dt, 0, -mz * speed * dt)
    Transform.RotateY(120 * dt * mz)
  end
end
function OnCollisionEnter(otherName) print("Collision with " .. otherName) end
```

## Error handling

Load errors are reported in the Console when you press Play or **Check syntax**
in the Inspector. A runtime error in `Update` disables that object's script
and logs the Lua error — other objects keep running.


## Storage (persistence)
Key/value strings persisted to app-private storage (loaded at Play start, saved at Play stop):
```lua
Storage.Set("best", "1230")          -- value stored as string
local best = Storage.GetOr("best", "0")
if Storage.Has("best") then ... end
Storage.Delete("best")
for _, k in ipairs(Storage.Keys()) do print(k) end
```
`Storage.Get` returns `nil` when the key is absent.


## Anim (skeletal animation)
```lua
Anim.Play("Run")            -- state (with AnimMachine) or clip name; crossfades
Anim.SetFloat("move", 0.8)  -- state-machine parameter
Anim.SetSpeed(1.5)
Anim.Pause()                -- Anim.Resume() to continue
```
With an AnimMachine component, `Anim.Play` requests a state and transitions
declared in the machine supply the crossfade duration. Without a machine,
`Anim.Play` switches the Skeletal clip directly. Visual scripting has
matching ANIM_PLAY / ANIM_SET_PARAM / ANIM_SPEED nodes.


## Object (cross-object queries)
```lua
local x, y, z = Object.GetPosition("Player")  -- nil if no such object
Object.Translate("Coin", 0, 5, 0)             -- move another object
```
`Transform.GetPosition()` returns three numbers (x, y, z) — use
`local x, y, z = Transform.GetPosition()`. If `Update` throws an error the
script is disabled after one console message (fix the error and press Play
again). Run **Check** in the Script tab to validate syntax before playing.
