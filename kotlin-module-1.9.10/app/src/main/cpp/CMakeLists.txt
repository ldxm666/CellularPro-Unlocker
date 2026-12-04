cmake_minimum_required(VERSION 3.22.1)

project(cellularvip_native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Single shared library for the whole module. Only arm64-v8a is built (the
# Gradle abiFilter pins that), and libc/liblog are the only dependencies.
add_library(cellularvip_native SHARED native_patch.cpp)

target_compile_options(cellularvip_native PRIVATE -O2 -fvisibility=hidden -fno-exceptions -fno-rtti)
target_link_libraries(cellularvip_native log)
