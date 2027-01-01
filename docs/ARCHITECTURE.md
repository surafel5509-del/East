# EAST Architecture

## Principles

1. **Native Android first.** Kotlin app, OpenGL ES 3.0 viewport, NDK Lua.
   The same APK contains the editor and the player — what you play in the
   editor is what ships.
2. **No pretend features.** Every button mutates real state or explains why it
   can't (APK signing is done by the normal Android build, not a fake in-app button).
3. **Testable core.** Math, scene model, physics, A\*, JSON and mesh parsers
   are pure Kotlin with JVM unit tests; Android/GL/native glue stays thin.

## Layers

```
┌─────────────────────────────────────────────────────────────┐
│ MainActivity (editor)          PlayerActivity (game)        │
│  Panels: hierarchy/inspector/console/assets/profiler/build  │
├─────────────────────────────────────────────────────────────┤
│ Runtime (play loop)                                         │
│  Lua Update → Nav → Animation → Physics substeps (120 Hz)   │
│  → collision events → Lua → particles → spatial audio       │
├──────────┬───────────────┬───────────────┬──────────────────┤
│ GL3      │ Physics       │ Lua (JNI)     │ Audio            │
│ renderer │ impulse 2D/3D │ Lua 5.4.7     │ AudioTrack synth │
│ PBR/shadow│ raycast, A*  │ sandboxed     │                  │
├──────────┴───────────────┴───────────────┴──────────────────┤
│ Model: Scene/Project JSON (.east.json), templates, assets   │
│ Math: Vec3, Mat4 (column-major), camera rays                │
└─────────────────────────────────────────────────────────────┘
```

## Key decisions

- **Scene = plain data.** `GameObject` carries optional component bags
  (mesh, sprite, physics, script, …). Serialization is a custom dependency-free
  JSON codec (`model/Json.kt`) so the model runs in JVM tests without Android stubs.
  Undo is snapshot-based (capped history, coalesced) — simple and correct for
  editor-scale scenes; Play snapshots and restores on Stop.
- **Rendering.** GLES 3.0 forward pipeline written directly (no engine
  dependencies): GGX PBR, one shadow-casting directional light with PCF soft
  shadows, up to 4 point lights, sky/fog/ACES. Quality presets change shadow
  resolution (off/1024/2048). 2D rendering is Canvas (sprites/tilemaps need no
  GPU batching at editor scale; the draw-call profiler makes costs visible).
- **Physics.** Hand-written impulse solver (semi-implicit Euler, positional
  correction, restitution + Coulomb-style friction, contact event de-dup).
  2D: circles/AABB vs bodies + tilemap solids in XY. 3D: spheres/AABB min-axis
  resolution. This is a deliberate v0.1 scope: predictable on devices, fully
  unit-tested (resting contact, bounce, triggers, raycast). Box2D-style
  continuous collision and joints are roadmap items.
- **Lua bridge.** C++ JNI (`cpp/lua_bridge.cpp`): one `lua_State` per scripted
  object; Kotlin copies transform/input state in before `Update`, Lua queues
  requests (velocity, tones, named moves, scene loads, logs) that Kotlin
  applies after. No JNI upcalls from Lua — fast and crash-resistant.
  Sandboxed library subset (no io/os/package/debug).
- **Renderer ↔ runtime** communicate through callbacks (`getProject`,
  `poolsProvider`) so the editor, player and tests share one code path.

## Performance notes

- Physics substeps capped at 120 Hz with dt clamp (spiral-of-death guard).
- Frustum culling by bounding sphere in the GL renderer; Profiler tab exposes
  draw calls/triangles culled/FPS so regressions are visible on-device.
- Meshes/textures are cached by asset id on the GL thread; particles are
  fixed-size CPU pools.

## File map

| Area | Files |
|---|---|
| Editor UI | `MainActivity.kt`, `editor/Panels.kt`, `render/TouchViews.kt` |
| Player | `PlayerActivity.kt` |
| Model | `model/Scene.kt`, `model/Json.kt`, `model/Templates.kt` |
| Physics | `physics/Physics.kt` |
| 3D | `render/GlRenderer.kt`, `render/MeshFactory.kt` (OBJ/glTF) |
| 2D | `render/View2D.kt` |
| Lua | `lua/LuaRuntime.kt`, `cpp/lua_bridge.cpp`, `cpp/lua/` (vendored) |
| Audio | `audio/AudioEngine.kt` |
| Loop | `engine/Runtime.kt` |
