cmake_minimum_required(VERSION 3.22)
project(unsigned_voice LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Inference kernels are always optimized, including in debug APKs. AGP configures the
# debug variant with CMAKE_BUILD_TYPE=Debug, whose NDK flags carry no -O level, so ggml
# ran at -O0 (measured 69.9 s vs 5.9 s optimized for the same clip on the same CPU).
# Directory-level compile options follow CMAKE_<LANG>_FLAGS_<CONFIG> on the command
# line, so the last -O wins for every whisper/ggml/JNI object. Symbols are kept (-g).
add_compile_options(-O3)
add_compile_definitions(NDEBUG)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_COREML OFF CACHE BOOL "" FORCE)
set(WHISPER_OPENVINO OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
# GGML_NATIVE=OFF alone still defaults to AVX2/FMA/F16C. Android x86_64
# and older host CPUs do not guarantee those instructions (real SIGILL regression).
foreach(feature AVX AVX2 FMA F16C BMI2 AVX_VNNI AVX512 AVX512_VBMI AVX512_VNNI AVX512_BF16)
    set(GGML_${feature} OFF CACHE BOOL "" FORCE)
endforeach()
# ARMv7 must not inherit AArch64 dot-product/i8mm assumptions. The default CPU backend
# targets the selected NDK ABI, not the build host's instruction set.
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(GGML_CPU_ARM_ARCH "armv7-a" CACHE STRING "" FORCE)
endif()
# The engine source is fetched at build time from an exact commit and checked against SHA-256
# (deps.cmake), not vendored or kept as a submodule.
include(FetchContent)
if(POLICY CMP0169)
    cmake_policy(SET CMP0169 OLD)
endif()
include("${CMAKE_CURRENT_LIST_DIR}/deps.cmake")
FetchContent_Declare(whisper URL "${UNSIGNED_whisper_URL}" URL_HASH "SHA256=${UNSIGNED_whisper_SHA256}"
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_GetProperties(whisper)
if(NOT whisper_POPULATED)
    FetchContent_Populate(whisper)
endif()
add_subdirectory("${whisper_SOURCE_DIR}" whisper EXCLUDE_FROM_ALL)
add_library(voice_whisper SHARED voice_jni.cpp)
if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(voice_whisper PRIVATE ${JNI_INCLUDE_DIRS})
endif()
target_link_libraries(voice_whisper PRIVATE whisper)
target_compile_options(voice_whisper PRIVATE -Wall -Wextra -Werror)
# Do not publish internal whisper/ggml symbols from the JNI library.
if(UNIX AND NOT APPLE)
    target_link_options(voice_whisper PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,-z,max-page-size=16384")
endif()
