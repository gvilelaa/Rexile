cmake_minimum_required(VERSION 3.22)
project(rexterm CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(GHOSTTY "${CMAKE_CURRENT_SOURCE_DIR}/ghostty")
if(NOT EXISTS "${GHOSTTY}/lib/${ANDROID_ABI}/libghostty-vt.a")
  message(FATAL_ERROR "libghostty-vt is missing. Run scripts/bootstrap.sh first.")
endif()

add_library(ghostty-vt STATIC IMPORTED)
set_target_properties(ghostty-vt PROPERTIES
  IMPORTED_LOCATION "${GHOSTTY}/lib/${ANDROID_ABI}/libghostty-vt.a"
  INTERFACE_INCLUDE_DIRECTORIES "${GHOSTTY}/include"
  INTERFACE_COMPILE_DEFINITIONS GHOSTTY_STATIC)

add_library(rexterm SHARED rexterm.cpp)
target_compile_options(rexterm PRIVATE -Wall -Wextra -O2 -fvisibility=hidden)
target_link_options(rexterm PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL)
target_link_libraries(rexterm PRIVATE ghostty-vt log jnigraphics)
