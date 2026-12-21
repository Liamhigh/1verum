cmake_minimum_required(VERSION 3.22.1)
project(voinference)

# On-device LLM inference bridge (ON_DEVICE_LLM_ARCHITECTURE.md). Wraps llama.cpp's
# public C API for the single shared on-device model (DeviceTier.kt):
# LFM3 by default, with MiniCPM5 and legacy GGUF models supported by llama.cpp.
#
# llama.cpp is NOT vendored into this repo's git history — it's fetched at CMake
# configure time, pinned to a fixed commit and archive checksum for reproducible
# builds. Overrides must supply both VO_LLAMA_CPP_COMMIT and VO_LLAMA_CPP_SHA256.

include(FetchContent)

set(VO_LLAMA_CPP_COMMIT "8642541b255bfb5dc39cd351a178be09013a55d6" CACHE STRING
    "llama.cpp b11960: minimum runtime supporting LFM3")
set(VO_LLAMA_CPP_SHA256 "1688a167a8edd9499cdd0c19b8bd044f0fa184b466981977bbf2222d884953a4" CACHE STRING
    "SHA-256 of the pinned llama.cpp source archive")

# Keep the native build lean: only the inference library, none of llama.cpp's own
# examples/tests/tools/server, which roughly triples build time and isn't used here.
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    llama_cpp
    # Public archive avoids requiring Git credentials or cloning repository history.
    URL https://codeload.github.com/ggerganov/llama.cpp/tar.gz/${VO_LLAMA_CPP_COMMIT}
    URL_HASH SHA256=${VO_LLAMA_CPP_SHA256}
)
FetchContent_MakeAvailable(llama_cpp)

add_library(voinference SHARED voinference_jni.cpp)

# Android 15+ runs 16 KB memory pages on some devices, and Google Play requires every
# native library to be 16 KB-aligned. NDK r27 still defaults to 4 KB max-page-size, so
# without these flags the loader reports "LOAD segment not aligned" for libvoinference.so.
target_link_options(voinference PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")

target_link_libraries(voinference PRIVATE llama ggml log android)
target_include_directories(voinference PRIVATE ${llama_cpp_SOURCE_DIR}/include ${llama_cpp_SOURCE_DIR}/ggml/include)
