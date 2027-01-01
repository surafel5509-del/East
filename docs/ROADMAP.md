# EAST Roadmap (honest status)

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

## Next phases (not in v0.1 — do not mistake roadmap for shipped features)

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
