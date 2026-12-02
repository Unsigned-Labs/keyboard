cmake_minimum_required(VERSION 3.24)
# The Android app's native libraries besides the Rust JNI library: one CMake project because
# a Gradle module has a single externalNativeBuild entry.
project(unsigned_native LANGUAGES C CXX)
add_subdirectory("${CMAKE_CURRENT_LIST_DIR}/../voice" voice)
add_subdirectory("${CMAKE_CURRENT_LIST_DIR}/../translate" translate)
