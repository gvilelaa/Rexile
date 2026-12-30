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

# Debug builds count what the library holds. Wrapping the calls keeps the counters out of the code that a release has.
if(CMAKE_BUILD_TYPE STREQUAL "Debug")
  target_sources(rexterm PRIVATE counts.cpp)
  foreach(name malloc calloc realloc posix_memalign aligned_alloc free mmap64 munmap mremap mallopt
      ghostty_terminal_new ghostty_terminal_free ghostty_snapshot_decoder_new ghostty_snapshot_decoder_new_buf
      ghostty_snapshot_decoder_ready ghostty_snapshot_decoder_decode ghostty_snapshot_decoder_free
      ghostty_render_state_new ghostty_render_state_free ghostty_search_new ghostty_search_free)
    target_link_options(rexterm PRIVATE -Wl,--wrap=${name})
  endforeach()
endif()
