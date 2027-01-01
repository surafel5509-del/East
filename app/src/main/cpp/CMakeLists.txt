cmake_minimum_required(VERSION 3.22.1)
project(eastlua C CXX)

# Vendored Lua 5.4.7 (lua/lua, MIT licence) — sandboxed subset:
# io/os/package/debug/loadlib are intentionally excluded from the build.
file(GLOB LUA_SOURCES "${CMAKE_CURRENT_SOURCE_DIR}/lua/*.c")

add_library(eastlua SHARED
    lua_bridge.cpp
    ${LUA_SOURCES}
)

target_include_directories(eastlua PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/lua)
target_compile_definitions(eastlua PRIVATE LUA_USE_LINUX=0)
target_link_libraries(eastlua android log)
