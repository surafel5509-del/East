// EAST Lua bridge: JNI <-> Lua 5.4 C API.
//
// One lua_State per scripted object. Kotlin owns the scene/physics/input;
// before every Update() it copies self transform + input state into the
// EastState struct below, Lua mutates pos/rot and queues requests
// (velocity adds, tones, named-object moves, logs), and Kotlin applies
// the queues after the call. No JNI callbacks from inside Lua.
//
// Sandbox: only base/string/math/table/utf8/coroutine libs are opened.
// io, os, package, debug, dofile, loadfile, require are nilled out.

#include <jni.h>
#include <cstring>
#include <cstdlib>
#include <cstdio>
#include <map>
#include <string>

extern "C" {
#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"
}

namespace {

constexpr int MAX_LOG = 16384;
constexpr int MAX_TONES = 64;
constexpr int MAX_VEL = 64;
constexpr int MAX_NAMED = 64;

// Persistent key/value storage shared by all Lua states (Lua Storage API).
// Kotlin mirrors this map to an app-private JSON file via the JNI dump/set below.
std::map<std::string, std::string> g_storage;


struct EastState {
    lua_State* L = nullptr;
    char selfName[128] = "";
    float pos[3] = {0, 0, 0};
    float rot[3] = {0, 0, 0};
    float axisH = 0, axisV = 0;
    int grounded = 0;
    int rayHit = 0;
    float rayDist = 0;
    char rayName[128] = "";
    char keysCsv[512] = "";
    char namesCsv[2048] = "";
    char logBuf[MAX_LOG] = "";
    int logLen = 0;
    float tones[MAX_TONES][2] = {};
    int toneCount = 0;
    float velAdds[MAX_VEL][3] = {};
    int velCount = 0;
    float forceAdds[MAX_VEL][3] = {};
    int forceCount = 0;
    // "name|dx|dy|dz\n" lines, and scene load requests "name\n"
    char namedMoves[4096] = "";
    int namedLen = 0;
    char sceneLoads[512] = "";
    int sceneLen = 0;
    // Animation commands, one per line: "play:<stateOrClip>", "param:<name>:<float>",
    // "speed:<float>", "pause", "resume".
    char animCmds[4096] = "";
    int animLen = 0;
    // "name:x,y,z;name:x,y,z" snapshot of all object positions (Object.GetPosition).
    char objectsCsv[8192] = "";
    char errBuf[1024] = "";
};

EastState* self(lua_State* L) {
    void** space = static_cast<void**>(lua_getextraspace(L));
    return static_cast<EastState*>(*space);
}

bool csvHas(const char* csv, const char* needle) {
    if (!needle || !*needle) return false;
    size_t nlen = strlen(needle);
    const char* p = csv;
    while (*p) {
        const char* comma = strchr(p, ',');
        size_t len = comma ? static_cast<size_t>(comma - p) : strlen(p);
        if (len == nlen && strncmp(p, needle, nlen) == 0) return true;
        if (!comma) break;
        p = comma + 1;
    }
    return false;
}

void appendLog(EastState* s, const char* text) {
    size_t len = strlen(text);
    if (s->logLen + (int)len + 2 >= MAX_LOG) return;
    memcpy(s->logBuf + s->logLen, text, len);
    s->logLen += (int)len;
    s->logBuf[s->logLen++] = '\n';
    s->logBuf[s->logLen] = '\0';
}

float num(lua_State* L, int idx) { return (float)lua_tonumber(L, idx); }
const char* str(lua_State* L, int idx) { return lua_tostring(L, idx) ?: ""; }

/* ---- print / Log ---- */
int l_print(lua_State* L) {
    EastState* s = self(L);
    char buf[1024] = "";
    int top = lua_gettop(L);
    for (int i = 1; i <= top; i++) {
        const char* piece = luaL_tolstring(L, i, nullptr);
        if (i > 1) strncat(buf, " ", sizeof(buf) - strlen(buf) - 1);
        strncat(buf, piece ? piece : "", sizeof(buf) - strlen(buf) - 1);
        lua_pop(L, 1);
    }
    appendLog(s, buf);
    return 0;
}

/* ---- Transform ---- */
int t_translate(lua_State* L) {
    EastState* s = self(L);
    s->pos[0] += num(L, 1); s->pos[1] += num(L, 2); s->pos[2] += num(L, 3);
    return 0;
}
int t_setPosition(lua_State* L) {
    EastState* s = self(L);
    s->pos[0] = num(L, 1); s->pos[1] = num(L, 2); s->pos[2] = num(L, 3);
    return 0;
}
int t_getPosition(lua_State* L) {
    EastState* s = self(L);
    lua_pushnumber(L, s->pos[0]); lua_pushnumber(L, s->pos[1]); lua_pushnumber(L, s->pos[2]);
    return 3;
}
int t_rotateY(lua_State* L) { self(L)->rot[1] += num(L, 1); return 0; }
int t_rotate(lua_State* L) {
    EastState* s = self(L);
    s->rot[0] += num(L, 1); s->rot[1] += num(L, 2); s->rot[2] += num(L, 3);
    return 0;
}
int t_setRotation(lua_State* L) {
    EastState* s = self(L);
    s->rot[0] = num(L, 1); s->rot[1] = num(L, 2); s->rot[2] = num(L, 3);
    return 0;
}
int t_getRotation(lua_State* L) {
    EastState* s = self(L);
    lua_pushnumber(L, s->rot[0]); lua_pushnumber(L, s->rot[1]); lua_pushnumber(L, s->rot[2]);
    return 3;
}

/* ---- Input ---- */
int i_getAxis(lua_State* L) {
    EastState* s = self(L);
    const char* axis = str(L, 1);
    float v = 0;
    if (strcmp(axis, "Horizontal") == 0) v = s->axisH;
    else if (strcmp(axis, "Vertical") == 0) v = s->axisV;
    lua_pushnumber(L, v);
    return 1;
}
int i_isKeyPressed(lua_State* L) {
    EastState* s = self(L);
    lua_pushboolean(L, csvHas(s->keysCsv, str(L, 1)));
    return 1;
}

/* ---- Physics / Rigidbody ---- */
int p_isGrounded(lua_State* L) { lua_pushboolean(L, self(L)->grounded != 0); return 1; }
int p_raycastDown(lua_State* L) {
    EastState* s = self(L);
    float maxDist = (float)luaL_optnumber(L, 1, 100.0);
    bool hit = s->rayHit != 0 && s->rayDist <= maxDist;
    lua_pushboolean(L, hit);
    lua_pushnumber(L, hit ? s->rayDist : maxDist);
    lua_pushstring(L, hit ? s->rayName : "");
    return 3;
}
int rb_addVelocity(lua_State* L) {
    EastState* s = self(L);
    if (s->velCount < MAX_VEL) {
        s->velAdds[s->velCount][0] = num(L, 1);
        s->velAdds[s->velCount][1] = num(L, 2);
        s->velAdds[s->velCount][2] = num(L, 3);
        s->velCount++;
    }
    return 0;
}
int rb_addForce(lua_State* L) {
    EastState* s = self(L);
    if (s->forceCount < MAX_VEL) {
        s->forceAdds[s->forceCount][0] = num(L, 1);
        s->forceAdds[s->forceCount][1] = num(L, 2);
        s->forceAdds[s->forceCount][2] = num(L, 3);
        s->forceCount++;
    }
    return 0;
}

/* ---- Audio ---- */
int a_playTone(lua_State* L) {
    EastState* s = self(L);
    if (s->toneCount < MAX_TONES) {
        s->tones[s->toneCount][0] = num(L, 1);
        s->tones[s->toneCount][1] = (float)luaL_optnumber(L, 2, 0.5);
        s->toneCount++;
    }
    return 0;
}

/* ---- GameObject / Object / Scene ---- */
int g_selfName(lua_State* L) { lua_pushstring(L, self(L)->selfName); return 1; }
int g_find(lua_State* L) {
    EastState* s = self(L);
    lua_pushboolean(L, csvHas(s->namesCsv, str(L, 1)) || strcmp(str(L, 1), s->selfName) == 0);
    return 1;
}
int o_translate(lua_State* L) {
    EastState* s = self(L);
    const char* name = str(L, 1);
    if (strcmp(name, s->selfName) == 0) {
        s->pos[0] += num(L, 2); s->pos[1] += num(L, 3); s->pos[2] += num(L, 4);
        return 0;
    }
    char line[256];
    snprintf(line, sizeof(line), "%s|%g|%g|%g\n", name, num(L, 2), num(L, 3), num(L, 4));
    size_t len = strlen(line);
    if (s->namedLen + (int)len < (int)sizeof(s->namedMoves)) {
        memcpy(s->namedMoves + s->namedLen, line, len);
        s->namedLen += (int)len; s->namedMoves[s->namedLen] = '\0';
    }
    return 0;
}
int sc_load(lua_State* L) {
    EastState* s = self(L);
    const char* name = str(L, 1);
    size_t len = strlen(name);
    if (s->sceneLen + (int)len + 2 < (int)sizeof(s->sceneLoads)) {
        memcpy(s->sceneLoads + s->sceneLen, name, len);
        s->sceneLen += (int)len;
        s->sceneLoads[s->sceneLen++] = '\n'; s->sceneLoads[s->sceneLen] = '\0';
    }
    return 0;
}

int s_storageSet(lua_State* L) {
    const char* key = luaL_checkstring(L, 1);
    if (lua_isnil(L, 2)) g_storage.erase(key);
    else g_storage[key] = luaL_checkstring(L, 2);
    return 0;
}

int s_storageGet(lua_State* L) {
    const char* key = luaL_checkstring(L, 1);
    auto it = g_storage.find(key);
    if (it == g_storage.end()) lua_pushnil(L);
    else lua_pushstring(L, it->second.c_str());
    return 1;
}

int s_storageKeys(lua_State* L) {
    lua_newtable(L);
    int i = 1;
    for (const auto& kv : g_storage) {
        lua_pushstring(L, kv.first.c_str());
        lua_rawseti(L, -2, i++);
    }
    return 1;
}

void appendAnimCmd(EastState* s, const char* line) {
    size_t len = strlen(line);
    if (s->animLen + (int)len + 2 < (int)sizeof(s->animCmds)) {
        memcpy(s->animCmds + s->animLen, line, len);
        s->animLen += (int)len;
        s->animCmds[s->animLen++] = '\n';
        s->animCmds[s->animLen] = '\0';
    }
}

int an_play(lua_State* L) {
    char buf[256];
    snprintf(buf, sizeof(buf), "play:%s", str(L, 1));
    appendAnimCmd(self(L), buf);
    return 0;
}

int an_setFloat(lua_State* L) {
    char buf[256];
    snprintf(buf, sizeof(buf), "param:%s:%g", str(L, 1), num(L, 2));
    appendAnimCmd(self(L), buf);
    return 0;
}

int an_setSpeed(lua_State* L) {
    char buf[64];
    snprintf(buf, sizeof(buf), "speed:%g", num(L, 1));
    appendAnimCmd(self(L), buf);
    return 0;
}

int an_pause(lua_State* L) { appendAnimCmd(self(L), "pause"); return 0; }
int an_resume(lua_State* L) { appendAnimCmd(self(L), "resume"); return 0; }

int o_getPosition(lua_State* L) {
    // Object.GetPosition(name) -> x, y, z (multiple returns) or nil.
    char want[128];
    snprintf(want, sizeof(want), "%s", str(L, 1));
    for (char* p = want; *p; p++) if (*p == ',' || *p == ';' || *p == ':') *p = '_';
    EastState* s = self(L);
    const char* csv = s->objectsCsv;
    while (csv && *csv) {
        const char* semi = strchr(csv, ';');
        size_t entryLen = semi ? (size_t)(semi - csv) : strlen(csv);
        const char* colon = nullptr;
        for (size_t i = 0; i < entryLen; i++) if (csv[i] == ':') { colon = csv + i; break; }
        if (colon) {
            size_t nameLen = (size_t)(colon - csv);
            if (strlen(want) == nameLen && strncmp(csv, want, nameLen) == 0) {
                char nums[128];
                size_t nl = entryLen - (size_t)(colon - csv) - 1;
                if (nl >= sizeof(nums)) nl = sizeof(nums) - 1;
                memcpy(nums, colon + 1, nl); nums[nl] = '\0';
                char* comma1 = strchr(nums, ',');
                if (comma1) {
                    char* comma2 = strchr(comma1 + 1, ',');
                    if (comma2) {
                        *comma1 = '\0'; *comma2 = '\0';
                        lua_pushnumber(L, strtod(nums, nullptr));
                        lua_pushnumber(L, strtod(comma1 + 1, nullptr));
                        lua_pushnumber(L, strtod(comma2 + 1, nullptr));
                        return 3;
                    }
                }
            }
        }
        if (!semi) break;
        csv = semi + 1;
    }
    lua_pushnil(L);
    return 1;
}

void setTableFunc(lua_State* L, const char* table, const char* name, lua_CFunction fn) {
    lua_getglobal(L, table);
    lua_pushcfunction(L, fn);
    lua_setfield(L, -2, name);
    lua_pop(L, 1);
}

void registerApi(lua_State* L) {
    const char* tables[] = {"Transform", "Input", "Physics", "Rigidbody", "Audio", "GameObject", "Object", "Scene"};
    for (auto t : tables) { lua_newtable(L); lua_setglobal(L, t); }

    setTableFunc(L, "Transform", "Translate", t_translate);
    setTableFunc(L, "Transform", "SetPosition", t_setPosition);
    setTableFunc(L, "Transform", "GetPosition", t_getPosition);
    setTableFunc(L, "Transform", "RotateY", t_rotateY);
    setTableFunc(L, "Transform", "Rotate", t_rotate);
    setTableFunc(L, "Transform", "SetRotation", t_setRotation);
    setTableFunc(L, "Transform", "GetRotation", t_getRotation);

    setTableFunc(L, "Input", "GetAxis", i_getAxis);
    setTableFunc(L, "Input", "IsKeyPressed", i_isKeyPressed);
    setTableFunc(L, "Input", "IsKeyDown", i_isKeyPressed);

    setTableFunc(L, "Physics", "IsGrounded", p_isGrounded);
    setTableFunc(L, "Physics", "RaycastDown", p_raycastDown);

    setTableFunc(L, "Rigidbody", "AddVelocity", rb_addVelocity);
    setTableFunc(L, "Rigidbody", "AddForce", rb_addForce);

    setTableFunc(L, "Audio", "PlayTone", a_playTone);

    setTableFunc(L, "GameObject", "SelfName", g_selfName);
    setTableFunc(L, "GameObject", "Find", g_find);
    setTableFunc(L, "Object", "Translate", o_translate);
    setTableFunc(L, "Object", "GetPosition", o_getPosition);
    setTableFunc(L, "Object", "SelfName", g_selfName);
    setTableFunc(L, "Scene", "Load", sc_load);
    setTableFunc(L, "Anim", "Play", an_play);
    setTableFunc(L, "Anim", "SetFloat", an_setFloat);
    setTableFunc(L, "Anim", "SetSpeed", an_setSpeed);
    setTableFunc(L, "Anim", "Pause", an_pause);
    setTableFunc(L, "Anim", "Resume", an_resume);
    setTableFunc(L, "Scene", "GetSelfName", g_selfName);

    lua_pushcfunction(L, l_print);
    lua_setglobal(L, "print");
    lua_pushcfunction(L, l_print);
    lua_setglobal(L, "Log");

    lua_pushcfunction(L, s_storageSet);
    lua_setglobal(L, "east_storage_set");
    lua_pushcfunction(L, s_storageGet);
    lua_setglobal(L, "east_storage_get");
    lua_pushcfunction(L, s_storageKeys);
    lua_setglobal(L, "east_storage_keys");
}

EastState* fromHandle(jlong h) { return reinterpret_cast<EastState*>(static_cast<uintptr_t>(h)); }
jlong toHandle(EastState* s) { return static_cast<jlong>(reinterpret_cast<uintptr_t>(s)); }

bool callIfFunction(EastState* s, const char* fn, int nargs) {
    // Zero-argument call only (Start). One-arg callbacks use the helpers below:
    // Lua requires [function, arg1, ...] on the stack, so the argument must be
    // pushed AFTER the function — pushing it before (as earlier code did) makes
    // pcall treat the argument as the function and the callback never runs.
    lua_State* L = s->L;
    lua_getglobal(L, fn);
    if (!lua_isfunction(L, -1)) { lua_pop(L, 1); return true; }
    if (lua_pcall(L, nargs, 0, 0) != LUA_OK) {
        snprintf(s->errBuf, sizeof(s->errBuf), "%s: %s", fn, lua_tostring(L, -1) ?: "?");
        lua_pop(L, 1);
        return false;
    }
    return true;
}

bool callWithNumber(EastState* s, const char* fn, double v) {
    lua_State* L = s->L;
    lua_getglobal(L, fn);
    if (!lua_isfunction(L, -1)) { lua_pop(L, 1); return true; }
    lua_pushnumber(L, v);
    if (lua_pcall(L, 1, 0, 0) != LUA_OK) {
        snprintf(s->errBuf, sizeof(s->errBuf), "%s: %s", fn, lua_tostring(L, -1) ?: "?");
        lua_pop(L, 1);
        return false;
    }
    return true;
}

bool callWithString(EastState* s, const char* fn, const char* v) {
    lua_State* L = s->L;
    lua_getglobal(L, fn);
    if (!lua_isfunction(L, -1)) { lua_pop(L, 1); return true; }
    lua_pushstring(L, v ? v : "");
    if (lua_pcall(L, 1, 0, 0) != LUA_OK) {
        snprintf(s->errBuf, sizeof(s->errBuf), "%s: %s", fn, lua_tostring(L, -1) ?: "?");
        lua_pop(L, 1);
        return false;
    }
    return true;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeCreate(JNIEnv* env, jobject thiz, jstring jname) {
    (void)env; (void)thiz;
    auto* s = new EastState();
    const char* name = jname ? env->GetStringUTFChars(jname, nullptr) : "";
    snprintf(s->selfName, sizeof(s->selfName), "%s", name ? name : "");
    if (jname && name) env->ReleaseStringUTFChars(jname, name);

    s->L = luaL_newstate();
    if (!s->L) { delete s; return 0; }
    void** space = static_cast<void**>(lua_getextraspace(s->L));
    *space = s;

    // Open sandboxed libs only.
    luaopen_base(s->L);
    luaopen_string(s->L);
    luaopen_math(s->L);
    luaopen_table(s->L);
    luaopen_utf8(s->L);
    luaopen_coroutine(s->L);
    // Remove anything dangerous that base may have exposed.
    const char* banned[] = {"io", "os", "package", "debug", "dofile", "loadfile", "require", nullptr};
    for (int i = 0; banned[i]; i++) {
        lua_pushnil(s->L);
        lua_setglobal(s->L, banned[i]);
    }
    registerApi(s->L);
    return toHandle(s);
}

JNIEXPORT jboolean JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeLoad(JNIEnv* env, jobject thiz, jlong h, jstring jsrc) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s || !s->L) return JNI_FALSE;
    const char* src = env->GetStringUTFChars(jsrc, nullptr);
    int status = luaL_loadstring(s->L, src ? src : "");
    env->ReleaseStringUTFChars(jsrc, src);
    if (status != LUA_OK) {
        snprintf(s->errBuf, sizeof(s->errBuf), "%s", lua_tostring(s->L, -1) ?: "load error");
        lua_pop(s->L, 1);
        return JNI_FALSE;
    }
    if (lua_pcall(s->L, 0, 0, 0) != LUA_OK) {
        snprintf(s->errBuf, sizeof(s->errBuf), "%s", lua_tostring(s->L, -1) ?: "runtime error");
        lua_pop(s->L, 1);
        return JNI_FALSE;
    }
    s->errBuf[0] = '\0';
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeCallStart(JNIEnv* env, jobject thiz, jlong h) {
    (void)env; (void)thiz;
    EastState* s = fromHandle(h);
    if (!s || !s->L) return JNI_FALSE;
    return callIfFunction(s, "Start", 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeCallUpdate(
        JNIEnv* env, jobject thiz, jlong h, jfloat dt,
        jfloatArray jtransform, jfloat axisH, jfloat axisV,
        jboolean grounded, jboolean rayHit, jfloat rayDist, jstring jrayName,
        jstring jkeys, jstring jnames, jstring jobjects) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s || !s->L) return JNI_FALSE;

    float tr[6] = {0, 0, 0, 0, 0, 0};
    if (jtransform && env->GetArrayLength(jtransform) >= 6) env->GetFloatArrayRegion(jtransform, 0, 6, tr);
    memcpy(s->pos, tr, sizeof(s->pos));
    memcpy(s->rot, tr + 3, sizeof(s->rot));
    s->axisH = axisH; s->axisV = axisV;
    s->grounded = grounded ? 1 : 0;
    s->rayHit = rayHit ? 1 : 0;
    s->rayDist = rayDist;

    auto copyStr = [&](jstring js, char* dst, size_t cap) {
        dst[0] = '\0';
        if (!js) return;
        const char* c = env->GetStringUTFChars(js, nullptr);
        if (c) { snprintf(dst, cap, "%s", c); env->ReleaseStringUTFChars(js, c); }
    };
    copyStr(jrayName, s->rayName, sizeof(s->rayName));
    copyStr(jkeys, s->keysCsv, sizeof(s->keysCsv));
    copyStr(jnames, s->namesCsv, sizeof(s->namesCsv));
    copyStr(jobjects, s->objectsCsv, sizeof(s->objectsCsv));

    lua_pushnumber(s->L, dt);
    lua_setglobal(s->L, "deltaTime");

    bool ok = callWithNumber(s, "Update", dt);

    tr[0] = s->pos[0]; tr[1] = s->pos[1]; tr[2] = s->pos[2];
    tr[3] = s->rot[0]; tr[4] = s->rot[1]; tr[5] = s->rot[2];
    if (jtransform) env->SetFloatArrayRegion(jtransform, 0, 6, tr);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeCallCollision(JNIEnv* env, jobject thiz, jlong h, jstring jother) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s || !s->L) return JNI_FALSE;
    const char* other = env->GetStringUTFChars(jother, nullptr);
    bool ok = callWithString(s, "OnCollisionEnter", other ? other : "");
    env->ReleaseStringUTFChars(jother, other);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetLogs(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s) return env->NewStringUTF("");
    jstring out = env->NewStringUTF(s->logBuf);
    s->logLen = 0; s->logBuf[0] = '\0';
    return out;
}

JNIEXPORT jstring JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetError(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    return env->NewStringUTF(s ? s->errBuf : "no state");
}

JNIEXPORT jfloatArray JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetTones(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    int n = s ? s->toneCount : 0;
    jfloatArray arr = env->NewFloatArray(n * 2);
    if (s && n > 0) env->SetFloatArrayRegion(arr, 0, n * 2, &s->tones[0][0]);
    if (s) s->toneCount = 0;
    return arr;
}

JNIEXPORT jfloatArray JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetVelAdds(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    int n = s ? s->velCount : 0;
    jfloatArray arr = env->NewFloatArray(n * 3);
    if (s && n > 0) env->SetFloatArrayRegion(arr, 0, n * 3, &s->velAdds[0][0]);
    if (s) s->velCount = 0;
    return arr;
}

JNIEXPORT jfloatArray JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetForceAdds(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    int n = s ? s->forceCount : 0;
    jfloatArray arr = env->NewFloatArray(n * 3);
    if (s && n > 0) env->SetFloatArrayRegion(arr, 0, n * 3, &s->forceAdds[0][0]);
    if (s) s->forceCount = 0;
    return arr;
}

JNIEXPORT jstring JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetNamedMoves(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s) return env->NewStringUTF("");
    jstring out = env->NewStringUTF(s->namedMoves);
    s->namedLen = 0; s->namedMoves[0] = '\0';
    return out;
}

static void appendHex(std::string& out, const std::string& s) {
    static const char* hexd = "0123456789abcdef";
    for (unsigned char c : s) { out.push_back(hexd[c >> 4]); out.push_back(hexd[c & 15]); }
}

JNIEXPORT void JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeStorageSet(JNIEnv* env, jclass clazz, jstring jkey, jstring jvalue) {
    (void)clazz;
    const char* k = jkey ? env->GetStringUTFChars(jkey, nullptr) : "";
    const char* v = jvalue ? env->GetStringUTFChars(jvalue, nullptr) : "";
    if (k) g_storage[k] = v ? v : "";
    if (jvalue && v) env->ReleaseStringUTFChars(jvalue, v);
    if (jkey && k) env->ReleaseStringUTFChars(jkey, k);
}

JNIEXPORT jstring JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeStorageDump(JNIEnv* env, jclass clazz) {
    (void)clazz;
    std::string out;
    for (const auto& kv : g_storage) {
        appendHex(out, kv.first);
        out.push_back(' ');
        appendHex(out, kv.second);
        out.push_back('\n');
    }
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetSceneLoads(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s) return env->NewStringUTF("");
    jstring out = env->NewStringUTF(s->sceneLoads);
    s->sceneLen = 0; s->sceneLoads[0] = '\0';
    return out;
}

JNIEXPORT jstring JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeGetAnimCmds(JNIEnv* env, jobject thiz, jlong h) {
    (void)thiz;
    EastState* s = fromHandle(h);
    if (!s) return env->NewStringUTF("");
    jstring out = env->NewStringUTF(s->animCmds);
    s->animLen = 0; s->animCmds[0] = '\0';
    return out;
}

JNIEXPORT void JNICALL
Java_com_east_engine_lua_LuaRuntime_nativeDestroy(JNIEnv* env, jobject thiz, jlong h) {
    (void)env; (void)thiz;
    EastState* s = fromHandle(h);
    if (!s) return;
    if (s->L) lua_close(s->L);
    delete s;
}

} // extern "C"
