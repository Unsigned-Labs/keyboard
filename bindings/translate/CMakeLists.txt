cmake_minimum_required(VERSION 3.24)
project(unsigned_translate LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Inference kernels are always optimized, including in debug APKs (AGP's Debug config carries
# no -O level; see bindings/voice/CMakeLists.txt for the measured cost).
add_compile_options(-O3)
add_compile_definitions(NDEBUG)

# Third-party engine sources are fetched at build time from exact commits and checked against
# SHA-256 (deps.cmake), not vendored into this repository.
include(FetchContent)
# FetchContent_Populate places sources where CTranslate2 expects its submodules.
if(POLICY CMP0169)
    cmake_policy(SET CMP0169 OLD)
endif()
include("${CMAKE_CURRENT_LIST_DIR}/deps.cmake")
foreach(dep IN ITEMS ctranslate2 sentencepiece)
    FetchContent_Declare(${dep} URL "${UNSIGNED_${dep}_URL}" URL_HASH "SHA256=${UNSIGNED_${dep}_SHA256}"
        DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
    FetchContent_GetProperties(${dep})
    if(NOT ${dep}_POPULATED)
        FetchContent_Populate(${dep})
    endif()
endforeach()
# CTranslate2's own submodules, placed where its CMakeLists expects them.
foreach(dep IN ITEMS ruy cpu_features spdlog)
    FetchContent_Declare(${dep} URL "${UNSIGNED_${dep}_URL}" URL_HASH "SHA256=${UNSIGNED_${dep}_SHA256}"
        DOWNLOAD_EXTRACT_TIMESTAMP TRUE SOURCE_DIR "${ctranslate2_SOURCE_DIR}/third_party/${dep}")
    FetchContent_GetProperties(${dep})
    if(NOT ${dep}_POPULATED)
        FetchContent_Populate(${dep})
    endif()
endforeach()
FetchContent_Declare(cpuinfo URL "${UNSIGNED_cpuinfo_URL}" URL_HASH "SHA256=${UNSIGNED_cpuinfo_SHA256}"
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE SOURCE_DIR "${ctranslate2_SOURCE_DIR}/third_party/ruy/third_party/cpuinfo")
FetchContent_GetProperties(cpuinfo)
if(NOT cpuinfo_POPULATED)
    FetchContent_Populate(cpuinfo)
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
# CTranslate2: CPU only, Ruy GEMM (int8 and float32), no OpenMP/MKL, no CLI/tests.
set(WITH_MKL OFF CACHE BOOL "" FORCE)
set(WITH_DNNL OFF CACHE BOOL "" FORCE)
set(WITH_OPENBLAS OFF CACHE BOOL "" FORCE)
set(WITH_RUY ON CACHE BOOL "" FORCE)
set(WITH_CUDA OFF CACHE BOOL "" FORCE)
set(OPENMP_RUNTIME NONE CACHE STRING "" FORCE)
set(BUILD_CLI OFF CACHE BOOL "" FORCE)
set(BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(RUY_MINIMAL_BUILD ON CACHE BOOL "" FORCE)
set(CPUINFO_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(CPUINFO_BUILD_UNIT_TESTS OFF CACHE BOOL "" FORCE)
set(CPUINFO_BUILD_MOCK_TESTS OFF CACHE BOOL "" FORCE)
set(CPUINFO_BUILD_BENCHMARKS OFF CACHE BOOL "" FORCE)
add_subdirectory("${ctranslate2_SOURCE_DIR}" ctranslate2 EXCLUDE_FROM_ALL)
# CTranslate2 unsets CMAKE_POSITION_INDEPENDENT_CODE for itself; it is linked into a shared library.
set_target_properties(ctranslate2 PROPERTIES POSITION_INDEPENDENT_CODE ON)
if(ANDROID)
    target_compile_options(ctranslate2 PRIVATE -include "${CMAKE_CURRENT_LIST_DIR}/android_compat.h")
endif()
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    # CTranslate2 has NEON kernels for arm64 only; on 32-bit ARM it would select an ISA it does
    # not define because the NDK enables NEON. Its generic kernels are used there (Ruy keeps NEON).
    target_compile_options(ctranslate2 PRIVATE -U__ARM_NEON)
endif()
# SentencePiece: static, no protobuf from the system, no tools.
set(SPM_ENABLE_SHARED OFF CACHE BOOL "" FORCE)
set(SPM_ENABLE_TCMALLOC OFF CACHE BOOL "" FORCE)
set(SPM_BUILD_TEST OFF CACHE BOOL "" FORCE)
set(SPM_USE_BUILTIN_PROTOBUF ON CACHE BOOL "" FORCE)
set(SPM_ABSL_PROVIDER internal CACHE STRING "" FORCE)
add_subdirectory("${sentencepiece_SOURCE_DIR}" sentencepiece EXCLUDE_FROM_ALL)

add_library(translate_ct2 SHARED translate_jni.cpp)
if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(translate_ct2 PRIVATE ${JNI_INCLUDE_DIRS})
endif()
target_include_directories(translate_ct2 PRIVATE "${sentencepiece_SOURCE_DIR}/src")
target_link_libraries(translate_ct2 PRIVATE ctranslate2 sentencepiece-static)
target_compile_options(translate_ct2 PRIVATE -Wall -Wextra -Werror)
if(UNIX AND NOT APPLE)
    target_link_options(translate_ct2 PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,-z,max-page-size=16384")
endif()
