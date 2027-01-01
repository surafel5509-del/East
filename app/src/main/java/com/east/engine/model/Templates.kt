package com.east.engine.model

import com.east.engine.math.Vec3

/** Project templates: the first thing a user plays with. All objects are real scene objects. */
object Templates {

    fun emptyProject(name: String = "My East Game"): Project {
        val p = Project(name)
        p.scenes.add(template3D())
        p.settings.appName = name
        return p
    }

    fun emptyScene(name: String = "Scene1"): Scene = Scene(name)

    private fun phys(block: PhysicsDef.() -> Unit) = PhysicsDef().apply(block)

    fun template3D(): Scene {
        val s = Scene("3D Sandbox")
        s.objects.addAll(listOf(
            GameObject(name = "Main Camera", transform = TransformDef(Vec3(7f, 6f, 9f), Vec3(-32f, 38f, 0f), Vec3(1f, 1f, 1f)),
                camera = CameraDef(fov = 60f, near = 0.1f, far = 200f, isMain = true)),
            GameObject(name = "Sun", transform = TransformDef(Vec3(6f, 12f, 4f), Vec3(-50f, 30f, 0f), Vec3(1f, 1f, 1f)),
                light = LightDef(LightType.DIRECTIONAL, "#fff2d9", 2.6f, 60f, 45f, true)),
            GameObject(name = "Warm Point Light", transform = TransformDef(Vec3(-3f, 2.2f, 2f), Vec3(), Vec3(1f, 1f, 1f)),
                light = LightDef(LightType.POINT, "#ff9a3c", 18f, 9f, 90f, false)),
            GameObject(name = "Ground", transform = TransformDef(Vec3(0f, -0.1f, 0f), Vec3(), Vec3(30f, 1f, 30f)),
                mesh = MeshDef(MeshShape.PLANE, MaterialDef("#4a7c59", roughness = 0.95f)),
                physics = phys { bodyType = BodyType.STATIC; collider = ColliderType.BOX; size = Vec3(0.5f, 0.1f, 0.5f); useGravity = false }),
            GameObject(name = "Player", transform = TransformDef(Vec3(0f, 1.2f, 0f), Vec3(), Vec3(1f, 1f, 1f)),
                mesh = MeshDef(MeshShape.CAPSULE, MaterialDef("#2f7fe0", metallic = 0.2f, roughness = 0.4f)),
                physics = phys { collider = ColliderType.CAPSULE; size = Vec3(0.35f, 0.8f, 0.35f) },
                script = ScriptDef(DEFAULT_PLAYER_SCRIPT_3D)),
            GameObject(name = "Crate A", transform = TransformDef(Vec3(2.6f, 2.6f, -1f), Vec3(), Vec3(1f, 1f, 1f)),
                mesh = MeshDef(MeshShape.BOX, MaterialDef("#b07a3f", roughness = 0.85f)),
                physics = phys { size = Vec3(0.5f, 0.5f, 0.5f) }),
            GameObject(name = "Crate B", transform = TransformDef(Vec3(2.6f, 3.7f, -1f), Vec3(0f, 18f, 0f), Vec3(0.9f, 0.9f, 0.9f)),
                mesh = MeshDef(MeshShape.BOX, MaterialDef("#c1604a", roughness = 0.8f)),
                physics = phys { size = Vec3(0.45f, 0.45f, 0.45f) }),
            GameObject(name = "Ball", transform = TransformDef(Vec3(-2.4f, 3f, -2f), Vec3(), Vec3(1f, 1f, 1f)),
                mesh = MeshDef(MeshShape.SPHERE, MaterialDef("#e0b83f", metallic = 0.85f, roughness = 0.25f)),
                physics = phys { collider = ColliderType.SPHERE; size = Vec3(0.6f, 0.6f, 0.6f); restitution = 0.65f }),
            GameObject(name = "Crystal", transform = TransformDef(Vec3(-3.4f, 1.1f, -3.4f), Vec3(), Vec3(1f, 1f, 1f)),
                mesh = MeshDef(MeshShape.CONE, MaterialDef("#b78fe0", roughness = 0.2f, emission = "#7a3cff", emissionIntensity = 0.9f)),
                animation = AnimationDef("spin", 45f, true)),
            GameObject(name = "Patrol Bot", transform = TransformDef(Vec3(-5f, 0.6f, 2f), Vec3(), Vec3(1f, 1f, 1f)),
                mesh = MeshDef(MeshShape.BOX, MaterialDef("#d95f4b", metallic = 0.6f, roughness = 0.35f)),
                physics = phys { bodyType = BodyType.KINEMATIC; useGravity = false; size = Vec3(0.5f, 0.5f, 0.5f) },
                nav = NavDef(mutableListOf(Vec3(-5f, 0.6f, 2f), Vec3(5f, 0.6f, 2f), Vec3(5f, 0.6f, -5f), Vec3(-5f, 0.6f, -5f)), 2.2f, true)),
            GameObject(name = "Coin Fountain", transform = TransformDef(Vec3(0f, 0.4f, -4.5f), Vec3(), Vec3(1f, 1f, 1f)),
                particles = ParticleDef(90, "#ffd75e", 0.09f, 1.6f, -3f, 2.2f, true)),
            GameObject(name = "Title UI", ui = UiDef("label", "EAST 3D Sandbox - WASD / joystick to move", 16, "#ffffff", "#55000000"))
        ))
        // Sculptable hills + a ball that rolls on them, and a jointed crate chain.
        val hills = TerrainDef(width = 16, height = 16, cellSize = 1f)
        hills.randomHills(42, 2.2f)
        s.objects.add(GameObject(name = "Hills", transform = TransformDef(Vec3(-7.5f, 0f, -6f), Vec3(), Vec3(1f, 1f, 1f)), terrain = hills))
        s.objects.add(GameObject(name = "Hill Ball", transform = TransformDef(Vec3(-7.5f, 3.6f, -6f), Vec3(), Vec3(1f, 1f, 1f)),
            mesh = MeshDef(MeshShape.SPHERE, MaterialDef("#e06a3f", metallic = 0.3f, roughness = 0.45f)),
            physics = phys { collider = ColliderType.SPHERE; size = Vec3(0.45f, 0.45f, 0.45f); restitution = 0.3f; friction = 0.9f }))
        val chainA = GameObject(name = "Chain A", transform = TransformDef(Vec3(4.6f, 3.2f, 2.2f), Vec3(), Vec3(1f, 1f, 1f)),
            mesh = MeshDef(MeshShape.BOX, MaterialDef("#3f8fe0", roughness = 0.5f)),
            physics = phys { size = Vec3(0.35f, 0.35f, 0.35f) })
        val chainB = GameObject(name = "Chain B", transform = TransformDef(Vec3(4.6f, 1.4f, 2.2f), Vec3(), Vec3(1f, 1f, 1f)),
            mesh = MeshDef(MeshShape.BOX, MaterialDef("#d95f4b", roughness = 0.5f)),
            physics = phys { size = Vec3(0.35f, 0.35f, 0.35f) })
        s.objects.addAll(listOf(chainA, chainB))
        s.joints.add(JointDef(aId = chainA.id, bId = chainB.id, restLength = -1f, stiffness = 0.9f))
        // Skeletal animation demo: built-in rig driven by an AnimMachine.
        // Idle (slow sway) <-> Walk crossfades on the "move" param, which the
        // visual script below sets from the Horizontal input axis squared.
        val walkerMachine = AnimMachineDef()
        walkerMachine.states.add(AnimStateDef("Idle", "Walk", 0.12f, true))
        walkerMachine.states.add(AnimStateDef("Walk", "Walk", 1f, true))
        walkerMachine.entryState = "Idle"
        walkerMachine.transitions.add(AnimTransitionDef("Idle", "Walk", 0.35f, false, 0.85f, true, "move", ">", 0.02f))
        walkerMachine.transitions.add(AnimTransitionDef("Walk", "Idle", 0.35f, false, 0.85f, true, "move", "<", 0.01f))
        walkerMachine.params["move"] = 0f
        val walkerVs = VisualScriptDef()
        val upd = VNode(type = "EV_UPDATE", x = 20f, y = 20f).also { walkerVs.nodes.add(it) }
        val axH = VNode(type = "INPUT_AXIS", x = 20f, y = 140f).also { it.params["axis"] = "Horizontal"; walkerVs.nodes.add(it) }
        val mul = VNode(type = "MUL", x = 240f, y = 120f).also { walkerVs.nodes.add(it) }
        val setP = VNode(type = "ANIM_SET_PARAM", x = 460f, y = 80f).also { it.params["name"] = "move"; walkerVs.nodes.add(it) }
        walkerVs.links.addAll(listOf(
            VLink(upd.id, "then", setP.id, "in"),
            VLink(axH.id, "out", mul.id, "a"),
            VLink(axH.id, "out", mul.id, "b"),
            VLink(mul.id, "out", setP.id, "value")
        ))
        s.objects.add(GameObject(name = "Walker", transform = TransformDef(Vec3(-2f, 0f, 3f), Vec3(0f, 25f, 0f), Vec3(1f, 1f, 1f)),
            skeletal = SkeletalDef(rig = "builtin", clip = "Walk"),
            animMachine = walkerMachine,
            visualScript = walkerVs))
        return s
    }

    fun template2D(): Scene {
        val s = Scene("2D Platformer")
        s.settings.skyTop = "#274b73"; s.settings.skyBottom = "#9fd4ff"; s.settings.gravity = -22f
        val tm = TilemapDef(width = 40, height = 12, tileSize = 1f)
        tm.ensureTiles()
        // Tile y grows upward (world). Ground = rows 0-1, platforms above.
        for (x in 0 until 40) { tm.set(x, 0, 2); tm.set(x, 1, 1) }
        for (x in 6..9) tm.set(x, 3, 1)
        for (x in 16..19) tm.set(x, 5, 1)
        for (x in 26..29) tm.set(x, 4, 1)
        s.objects.addAll(listOf(
            GameObject(name = "Main Camera 2D", transform = TransformDef(Vec3(10f, 6f, 10f), Vec3(), Vec3(1f, 1f, 1f)),
                camera = CameraDef(orthographic = true, isMain = true)),
            GameObject(name = "Tilemap", tilemap = tm),
            GameObject(name = "Hero", transform = TransformDef(Vec3(2f, 3.5f, 0f), Vec3(), Vec3(1f, 1f, 1f)),
                sprite = SpriteDef("#2f7fe0", "hero", null, 4, false),
                physics = phys { collider = ColliderType.BOX; size = Vec3(0.4f, 0.5f, 0.4f); restitution = 0.05f },
                script = ScriptDef(DEFAULT_PLAYER_SCRIPT_2D)),
            GameObject(name = "Coin 1", transform = TransformDef(Vec3(8f, 4.9f, 0f), Vec3(), Vec3(1f, 1f, 1f)),
                sprite = SpriteDef("#ffd75e", "coin", null, 6, false),
                animation = AnimationDef("bob", 2f, true),
                physics = phys { bodyType = BodyType.STATIC; collider = ColliderType.CIRCLE; size = Vec3(0.35f, 0.35f, 0.35f); isTrigger = true; useGravity = false }),
            GameObject(name = "Coin 2", transform = TransformDef(Vec3(18f, 6.9f, 0f), Vec3(), Vec3(1f, 1f, 1f)),
                sprite = SpriteDef("#ffd75e", "coin", null, 6, false),
                animation = AnimationDef("bob", 2f, true),
                physics = phys { bodyType = BodyType.STATIC; collider = ColliderType.CIRCLE; size = Vec3(0.35f, 0.35f, 0.35f); isTrigger = true; useGravity = false }),
            GameObject(name = "Enemy", transform = TransformDef(Vec3(20f, 2.5f, 0f), Vec3(), Vec3(1f, 1f, 1f)),
                sprite = SpriteDef("#d95f4b", "enemy", null, 4, false),
                physics = phys { bodyType = BodyType.KINEMATIC; useGravity = false; size = Vec3(0.4f, 0.4f, 0.4f) },
                nav = NavDef(mutableListOf(Vec3(20f, 2.5f, 0f), Vec3(30f, 2.5f, 0f)), 1.6f, true)),
            GameObject(name = "Sparkles", transform = TransformDef(Vec3(12f, 5f, 0f), Vec3(), Vec3(1f, 1f, 1f)),
                particles = ParticleDef(60, "#9fe8ff", 0.08f, 1.2f, 1.5f, 3f, true)),
            GameObject(name = "Hint UI", ui = UiDef("label", "2D Platformer - A/D move, Space jump", 15, "#ffffff", "#55000000"))
        ))
        return s
    }

    const val DEFAULT_PLAYER_SCRIPT_3D = """-- EAST Lua: attached to Player (3D)
-- WASD / arrow keys, or the touch joystick in Play mode.
local speed = 6.0

function Start()
  print("Welcome to EAST Engine! Player started.")
end

function Update(dt)
  local mx = Input.GetAxis("Horizontal")
  local mz = Input.GetAxis("Vertical")
  if mx ~= 0 or mz ~= 0 then
    Transform.Translate(mx * speed * dt, 0, -mz * speed * dt)
    Transform.RotateY(120 * dt * mz)
  end
end

function OnCollisionEnter(otherName)
  print("Collision with " .. otherName)
end
"""

    const val DEFAULT_PLAYER_SCRIPT_2D = """-- EAST Lua: attached to Hero (2D)
local speed = 5.0
local jumpPower = 9.0

function Start()
  print("Hero ready. A/D to move, Space to jump.")
end

function Update(dt)
  local mx = Input.GetAxis("Horizontal")
  if mx ~= 0 then Transform.Translate(mx * speed * dt, 0, 0) end
  if Input.IsKeyPressed("Space") and Physics.IsGrounded() then
    Rigidbody.AddVelocity(0, jumpPower, 0)
  end
end

function OnCollisionEnter(otherName)
  print("Hero touched: " .. otherName)
end
"""
}
