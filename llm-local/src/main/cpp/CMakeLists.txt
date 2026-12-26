cmake_minimum_required(VERSION 3.22.1)
project(llama_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# llama.cpp is fetched at configure time (pinned tag) and linked statically into libllama_jni.so.
# It brings its own ggml; that copy is hidden inside this library (--exclude-libs), so it cannot
# clash with the ggml inside libwhisper_jni*.so.
include(FetchContent)
set(LLAMA_CPP_TAG "b13438" CACHE STRING "llama.cpp git tag")

set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP        OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL          OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS     OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE         OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS       OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES    OFF CACHE BOOL "" FORCE)

# Optional NPU backend (Qualcomm Hexagon). Needs the Hexagon SDK, see npu/build.sh.
option(LLAMA_JNI_HEXAGON "build the Hexagon NPU backend" OFF)
if (LLAMA_JNI_HEXAGON)
    set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
endif()

if (DEFINED LLAMA_CPP_SOURCE_DIR AND EXISTS "${LLAMA_CPP_SOURCE_DIR}/CMakeLists.txt")
    # Offline / host builds: -DLLAMA_CPP_SOURCE_DIR=/path/to/llama.cpp
    add_subdirectory(${LLAMA_CPP_SOURCE_DIR} llama_build)
else()
    FetchContent_Declare(
        llama
        GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
        GIT_TAG        ${LLAMA_CPP_TAG}
        GIT_SHALLOW    TRUE
        # same patch as for whisper.cpp (see there)
        PATCH_COMMAND  ${CMAKE_COMMAND} -DGGML_CPU_C=<SOURCE_DIR>/ggml/src/ggml-cpu/ggml-cpu.c
                       -P ${CMAKE_CURRENT_LIST_DIR}/../../../../app/src/main/cpp/patch-ggml-barrier.cmake
    )
    FetchContent_MakeAvailable(llama)
endif()

set(LLAMA_JNI_LIB_NAME "llama_jni" CACHE STRING "name of the JNI library")
add_library(llama_jni SHARED llama_jni.cpp)
set_target_properties(llama_jni PROPERTIES OUTPUT_NAME ${LLAMA_JNI_LIB_NAME})
if (LLAMA_JNI_HEXAGON)
    target_compile_definitions(llama_jni PRIVATE LLAMA_JNI_NPU=1)
    target_include_directories(llama_jni PRIVATE ${HEXAGON_SDK_ROOT}/incs ${HEXAGON_SDK_ROOT}/incs/stddef)
endif()
target_compile_options(llama_jni PRIVATE -O3)

if (ANDROID)
    find_library(LOG_LIB log)
    target_link_libraries(llama_jni PRIVATE llama ${LOG_LIB} android)
    target_link_options(llama_jni PRIVATE "-Wl,--exclude-libs,ALL")
else()
    # Host build (compile check only)
    find_package(JNI REQUIRED)
    target_include_directories(llama_jni PRIVATE ${JNI_INCLUDE_DIRS})
    target_link_libraries(llama_jni PRIVATE llama)
endif()

# Embeddings for the search index: a small library of its own (see embed_jni.cpp)
if (NOT LLAMA_JNI_HEXAGON)
    add_library(llama_embed SHARED embed_jni.cpp)
    target_compile_options(llama_embed PRIVATE -O3)
    if (ANDROID)
        target_link_libraries(llama_embed PRIVATE llama ${LOG_LIB} android)
        target_link_options(llama_embed PRIVATE "-Wl,--exclude-libs,ALL")
    else()
        target_include_directories(llama_embed PRIVATE ${JNI_INCLUDE_DIRS})
        target_link_libraries(llama_embed PRIVATE llama)
    endif()
endif()
