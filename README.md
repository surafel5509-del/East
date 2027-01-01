# EAST Game Engine (Android)

[![Build EAST APK](https://github.com/surafel5509-del/East/actions/workflows/android.yml/badge.svg?branch=arena%2F4bec9f5c-east)](https://github.com/surafel5509-del/East/actions/workflows/android.yml?query=branch%3Aarena%2F4bec9f5c-east)

**EAST** is an Android-first 2D & 3D game engine and touch editor, built as a native
Android app (Kotlin + OpenGL ES 3.0 + Lua 5.4 via NDK). It is not a web page and
not a UI mockup: the editor viewport is a real GPU renderer, physics is a real
impulse solver, and scripts run in a real embedded Lua 5.4 VM.

Platform: Android API 26+ (OpenGL ES 3.0). Build status: see the
[Build EAST APK workflow](.github/workflows/android.yml) in the Actions tab.

## Get the APK

The APK is built by GitHub Actions (the sandbox used to write the code has no
Android SDK, so builds are verified in CI — we never claim an APK we haven't built):

1. Open this repo on GitHub → **Actions** → latest **Build EAST APK** run.
2. Download the **`EAST-engine-debug-apk`** artifact → unzip → `app-debug.apk`.
3. Sideload it on an Android phone/tablet (API 26+, OpenGL ES 3.0), landscape.

Or build it yourself: open the repo root in **Android Studio** (Ladybug or newer),
let it sync (Gradle 8.9 / AGP 8.5.2 / Kotlin 2.0.20 / JDK 17 / NDK 26), run ▶.
Command line: `./gradlew :app:assembleDebug` (generate the wrapper once with
`gradle wrapper --gradle-version 8.9` if `gradlew` is missing).

## What's new in v0.2
- **Sculptable terrain**: heightfield component (Sculpt ↑/↓ tools — drag on the 3D view, Flatten, Random hills) with real mesh + **heightfield collision** (balls rest/roll on slopes). Included in the 3D template.
- **Visual scripting**: node-graph editor (Nodes tab) — ~30 node types (events, input, math/logic, actions), drag nodes, tap ports to link, ⚙ parameter dialog; runs in Play alongside Lua.
- **Character controller** component (axis move + grounded jump), **distance joints** (Inspector → Joints, position-projected in the solver), **spotlights** with cone falloff, **sky env reflections**, **LOD mesh swapping**, **custom GLSL materials** (bad GLSL falls back to PBR + console error), **GLB import** + external `.bin` resolution, sprite-sheet frames + walk-cycle legs.
- Build panel can export `player_project.json` for the standalone player APK.

## What's new in v0.3
- **Skeletal animation**: glTF skins + animation clips (translation/rotation/scale, LINEAR/STEP, quaternion slerp) parsed and GPU-skinned (up to 64 joints, skinned shadow pass). Inspector → *Skeletal Animation* picks clips from your model. No asset handy? **Built-in procedural rig** (13-joint humanoid with a looping walk cycle) — Add → *Rigged Walker*, or +Component → Skeletal on any object. The 3D template includes a walker demo.
- **Lua Storage API**: persistent key/value pairs (`Storage.Set/Get/GetOr/Has/Delete/Keys`) saved to app-private storage on Play stop and reloaded on Play start — high scores and save data survive restarts in both editor and player.
- **Tile sheets**: assign a sheet texture to a Tilemap and set Sheet tile px — painted values slice the image left→right, top→bottom.
- **Mesh Info** button in Assets: vertex/triangle counts plus skin/clip summary for imported models.

## What's new in v0.4
- **Animation state machines**: add an *AnimMachine* component — named states (clip/speed/loop), transitions guarded by exit-time and/or float parameters, with crossfade blending. Drive params from Lua (`Anim.SetFloat("move", x)`, `Anim.Play("Run")`, `Anim.SetSpeed`, `Anim.Pause/Resume`) or visual-script nodes (**ANIM_PLAY / ANIM_SET_PARAM / ANIM_SPEED**). The template Walker now idles slowly and crossfades into a full walk as you push the joystick/WASD.
- **Clip crossfading** everywhere: switching clips (`Anim.Play` on a plain Skeletal component) blends poses over the Skeletal **Blend** duration instead of popping.
- **CUBICSPLINE** glTF samplers: Hermite interpolation for translation/scale (rotation uses slerp approximation).
- **GPU-instanced particles**: 3D emitters now render as instanced camera-facing billboards (one draw call per emitter, soft round sprites, per-particle fade/growth) instead of GL points; falls back to points if the program fails to link.

## What's new in v0.5 (professional upgrade)
- **Script system fixed & rebuilt**: the Lua bridge called `Update(dt)`/`OnCollisionEnter(name)` with a corrupted stack (callbacks never ran — only `Start()` worked). Fixed with proper argument passing, per-object error throttling (a failing script disables itself with one clear console message instead of dying silently), and a new `Object.GetPosition(name)` API.
- **Full script editor** (new </> Script tab): file list of object scripts + .lua assets, line-number gutter, syntax highlighting, ✓ Check button, 9 ready-to-run templates (movement, platformer jump, pickup+save, chase, anim driver…), + New .lua, attach asset to selected object.
- **Controls fixed**: same root cause as above (scripts-driven movement never ran); joystick + JUMP button + WASD/arrows verified wired in both editor and player.
- **Professional UI**: icon toolbar (💾 ↩ ↪ ▶ ⏹ 🎬 🔨), glyph tabs (▤ ▦ </> ◷ ⛓ ⚙), hierarchy type glyphs (◆ mesh, ▣ sprite, ▲ terrain, ◉ rigged, ƒ script…), texture thumbnails in Assets.
- **PBR texture maps**: Normal / Roughness / Metallic map slots per material (derivative-based normal perturbation, REPEAT wrap, mipmaps + anisotropy). Inspector texture spinners for all four maps.
- **Full glTF scene import**: node hierarchy transforms applied, all primitives/meshes merged, quantized (normalized integer) attributes decoded, non-indexed primitives handled.
- **Project ZIP**: Build panel → *Export project (.zip)* packs project + all assets (textures/scripts/models incl. GLB) into one archive; *Import project (.zip)* restores everything. Small readable project.east.json inside; assets as real files.

## What works today (v0.1)

The editor (landscape, touch-first):

- **Toolbar**: Save (autosaves too), Undo/Redo (snapshot history), Play/Pause/Stop,
  2D/3D viewport toggle, tool menu (Hand/Move/Rotate/Scale gizmos, Tile paint), +Object.
- **Hierarchy**: parent–child tree, tap to select, long-press for Duplicate/Rename/Delete,
  component tags per object. Inspector can re-parent objects.
- **Inspector**: live editing of Transform, Sprite 2D, Mesh 3D, PBR Material
  (metallic/roughness/emission/shader kind/texture), Light, Camera, Physics
  (body type, collider, restitution/friction/trigger/layer), **Lua script editor
  with syntax checker**, Animation clips, Audio source, Navigation waypoints,
  in-game UI elements, Particles, Tilemap. Components can be added/removed.
- **3D viewport**: OpenGL ES 3.0 forward renderer — GGX PBR, PCF shadow map,
  point lights, sky gradient + sun, fog, ACES tonemapping, frustum culling,
  editor grid, selection box + XYZ gizmo, collider debug view. One-finger orbit,
  two-finger pinch/pan, tap-pick, long-press menu, drag-to-move/rotate/scale the selection.
- **2D viewport**: Canvas renderer — tilemaps (paintable with the Tile tool),
  patterned/imported sprites with animation frames, parallax hills, particles,
  grid + collider debug. One-finger pan, pinch zoom, tap select.
- **Play mode**: physics + Lua + navigation + animation + particles + spatial
  audio run for real; Stop restores the edited scene. On-screen joystick + JUMP
  button feed Lua `Input`; WASD/arrows/Space work too.
- **Bottom panels**: Console (engine + Lua errors/logs), Assets (import images,
  `.lua` scripts, OBJ/glTF models as project assets; prefabs: save & instantiate),
  Profiler (FPS, draw calls, triangles, bodies, heap), Build/Settings
  (export/import `.east.json`, new-project templates, quality presets, orientation).

**Physics**: 2D rigid bodies (circle/AABB vs bodies and solid tiles) and 3D
sphere/AABB colliders — gravity, restitution, friction, triggers with
`OnCollisionEnter`, kinematic bodies, raycasts, plus A\* pathfinding over the
tilemap grid for nav agents.

**Lua 5.4.7** (vendored `lua/lua`, MIT): one sandboxed VM per scripted object.
`Start()`, `Update(dt)`, `OnCollisionEnter(name)`; APIs `Transform`, `Input`,
`Physics`, `Rigidbody`, `Audio`, `GameObject`, `Object`, `Scene`, `print`.
No `io`/`os`/`package`/`debug` in the sandbox. Full reference: [docs/LUA_API.md](docs/LUA_API.md).

**Audio**: synthesized sources via AudioTrack — one-shots from Lua
(`Audio.PlayTone`) and looping `Audio Source` components with distance attenuation.

**Import**: images (PNG/JPG/etc. → sprite/albedo textures), `.lua` scripts,
OBJ meshes, and glTF/GLB-style JSON glTF with embedded buffers (external `.bin`
buffers are rejected with an explanation until the pipeline phase lands).

**Projects**: `.east.json` (JSON) holds scenes, settings, assets and prefabs.
Templates: 3D Sandbox (PBR scene, falling crates, patrol bot, Lua player) and
2D Platformer (tilemap, coin triggers, jumping hero, A\* patrol).

**Standalone player**: `PlayerActivity` runs a project with no editor chrome.
To ship your game: export `.east.json` from the editor, copy it to
`app/src/main/assets/player_project.json` in your copy of this project, build —
the resulting APK *is* your game (joystick/UI/physics/Lua included).

## How to use (quick start)

1. Install the APK, rotate to landscape.
2. Press **▶ Play**. In the 3D template, move with WASD or the joystick.
   In the 2D template (`Scenes → New Scene: 2D template`, or +Object → Tilemap etc.),
   A/D + Space jump onto platforms and collect coins.
3. Tap an object → Inspector → edit Transform/Material/Physics, or tap **+ Component → Lua**,
   write a script, **Check syntax**, Play.
4. **Save** keeps your project on-device; **Build tab → Export .east.json** shares the file.

## Architecture

```
app/src/main/java/com/east/engine/
  MainActivity.kt/Panels...  editor workbench (Views, touch gestures)
  PlayerActivity.kt          standalone player
  model/                     scene graph, components, templates, JSON codec
  math/                      Vec3/Mat4, rays          (pure Kotlin, unit-tested)
  physics/                   impulse solver 2D+3D, raycast, A*   (unit-tested)
  render/                    GLES3 renderer, mesh factory, OBJ/glTF import, 2D canvas view
  lua/                       JNI LuaRuntime
  audio/                     AudioTrack synth engine
  engine/Runtime.kt          play-mode coordinator (Lua+physics+nav+anim+particles)
app/src/main/cpp/            lua_bridge.cpp (JNI) + vendored Lua 5.4.7 subset
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for design notes and
[docs/ROADMAP.md](docs/ROADMAP.md) for what's intentionally next
(skeletal animation, FBX pipeline, terrain sculpting, visual scripting node
graph, in-editor APK signing) — those are **not** claimed in v0.1.

## Tests

`./gradlew :app:testDebugUnitTest` — math, physics resting/bounce/trigger/raycast,
A\*, scene JSON round-trips, OBJ/glTF parsing. CI runs them on every push.

License: project code MIT; vendored Lua MIT (lua/lua); AndroidX/Apache-2.0 deps as-is.
