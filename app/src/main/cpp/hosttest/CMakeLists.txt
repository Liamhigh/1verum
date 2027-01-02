# Desktop check of voinference_core.cpp; not part of the app.
#   cmake -S app/src/main/cpp/hosttest -B build/hosttest -DVO_LLAMA_DIR=<llama.cpp source>
#   cmake --build build/hosttest && build/hosttest/vo_core_test <model.gguf> [<file for its memory> [<its mmproj .gguf>]]
cmake_minimum_required(VERSION 3.22.1)
project(vo_core_test CXX C)
set(CMAKE_CXX_STANDARD 17)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
add_subdirectory(${VO_LLAMA_DIR} llama)
add_executable(vo_core_test core_test.cpp ../voinference_core.cpp)
target_include_directories(vo_core_test PRIVATE ..)
target_link_libraries(vo_core_test PRIVATE mtmd llama ggml)
