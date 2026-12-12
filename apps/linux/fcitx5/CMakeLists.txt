cmake_minimum_required(VERSION 3.16)
file(STRINGS "${CMAKE_CURRENT_SOURCE_DIR}/../Cargo.toml" CARGO_VERSION REGEX "^version = " LIMIT_COUNT 1)
string(REGEX REPLACE "^version = \"([^\"]+)\".*" "\\1" CARGO_VERSION "${CARGO_VERSION}")
project(fcitx5-unsigned VERSION ${CARGO_VERSION} LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

find_package(PkgConfig REQUIRED)
pkg_check_modules(FCITX5_CORE REQUIRED IMPORTED_TARGET Fcitx5Core)

add_library(unsigned-fcitx5 MODULE
    unsigned_fcitx5.cpp
    unsigned_fcitx5.h
)

set_target_properties(unsigned-fcitx5 PROPERTIES
    PREFIX "lib"
    OUTPUT_NAME "unsigned-fcitx5"
)

target_link_libraries(unsigned-fcitx5 PRIVATE PkgConfig::FCITX5_CORE)

install(TARGETS unsigned-fcitx5 DESTINATION "${CMAKE_INSTALL_LIBDIR}/fcitx5")
install(FILES unsigned.conf DESTINATION "${CMAKE_INSTALL_DATADIR}/fcitx5/addon")
