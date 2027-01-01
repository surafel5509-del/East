# EAST Roadmap (honest status)

## Done in v0.5
- Script system: bridge callback stack bug fixed (Update/OnCollisionEnter now execute), error throttling, Object.GetPosition API.
- Full script editor tab (gutter, highlighting, templates, .lua assets, attach).
- PBR normal/roughness/metallic texture maps + anisotropy; glTF scene-graph import (transforms, merged primitives, quantized accessors).
- Project ZIP export/import; UI iconography pass; texture thumbnails.

## Done in v0.4
- Animation state machines (states/transitions/params, exit-time + condition guards), pose crossfade blending, CUBICSPLINE Hermite sampling.
- Lua Anim API (Play/SetFloat/SetSpeed/Pause/Resume) + visual-script ANIM_* nodes.
- GPU-instanced billboard particles in the GL renderer (points fallback).

## Done in v0.3
- Skeletal animation: glTF skin/clip import, GPU skinning (≤64 joints), skinned shadows, AnimationDef inspector, built-in procedural walk rig.
- Lua Storage persistence API (bridge map + app-private JSON file, auto load/save with Play lifecycle).
- Tilemap tile-sheet slicing (texture + tilePx). Assets mesh Info (verts/tris/skins/clips).

## Done in v0.2
- Sculptable terrain (heightfield mesh + collision, sculpt tools, flatten/random hills).
- Visual scripting: node-graph editor (Nodes tab, ~30 nodes) + runtime executor wired into the play loop.
- Spotlights (cone falloff), sky env reflections, LOD swapping, custom GLSL shader materials (PBR fallback).
- GLB import; external .bin resolution for .gltf; sprite-sheet frames; walk-cycle legs.
- Distance joints (solver-enforced), character controller component.
- Tests: V2Test covers terrain sculpt/sample/collision, joints, visual-script eval + runtime, character movement/jump, terrain mesh, GLB parse, v2 JSON round-trip.

## Done in v0.1 (this build)

- Native Android editor app (landscape, touch): hierarchy, inspector, console,
  assets, profiler, build/settings panels — all functional.
- Real GLES 3.0 3D renderer (PBR, shadows, sky, fog, culling) + 2D Canvas renderer.
- Physics: 2D rigid-body impulse solver, 3D sphere/AABB, triggers, raycast, A\*.
- Lua 5.4 scripting (embedded VM, sandboxed) with editor syntax checking.
- Animation clips (spin/bob/pulse/walk), particle systems, nav patrols,
  in-game UI (label/button/panel), synthesized spatial audio.
- Asset import: images, Lua scripts, OBJ, embedded-buffer glTF. Prefabs.
- Project templates (3D sandbox, 2D platformer), `.east.json` export/import,
  standalone Player activity, CI-built APK.

## Next (v0.6 — not shipped yet)
- Skeletal editor posing (bone gizmos), animation layers/avatar masks, root-motion extraction.
- Second shadow-casting light (spot shadow map), texture compression pipeline.
- GPU particle instancing, texture compression (KTX2), more shadow-casting lights.
- Lua persistence API (save/load player progress), tile-sheet import.
- FBX→glTF conversion path, mesh preview in Assets.

(Archive of the original v0.1 roadmap follows:)

1. **Asset pipeline**: external `.bin` glTF/GLB, FBX→glTF conversion worker,
   texture compression (ASTC/ETC2), dependency graph, mesh inspection/preview.
2. **3D depth**: more point/spot lights with shadows, environment reflections
   (IBL probes/skybox cubemaps), LOD, terrain heightmap + sculpt brushes,
   water surface, instanced rendering for foliage/multi-mesh draws.
3. **Animation**: skeletal/rig playback from imported models, blending,
   state machines, 2D sprite-sheet frameping + skeletal 2D.
4. **Physics depth**: joints/constraints, continuous collision, vehicle
   physics, character controller component, physics materials.
5. **Visual scripting**: node graph editor (events/logic/variables) compiling
   to the same runtime actions Lua exposes — behind the same API, no fake nodes.
6. **Editor polish**: multi-select, drag re-parenting, tilemap layer editing UI,
   undo coalescing per-field, keyboard shortcuts, shader editor with live
   compile errors (custom GLSL fragments), material graph.
7. **Build/export**: in-app "package player" flow that assembles a signed
   player APK/AAB (keystore UI), splash/icon generation from project settings.
8. **Perf**: GPU instancing/batching in 2D, async asset streaming,
   frame-pacing hints, on-device profiler overlay with CPU/GPU timings.
