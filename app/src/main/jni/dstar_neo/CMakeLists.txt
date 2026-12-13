cmake_minimum_required(VERSION 3.22)
project(archdstarneo C CXX)

set(CMAKE_C_STANDARD 99)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Vendor mbelib-neo with no build-time network dependency. The PFFFT archive
# is pinned by SHA-256 in mbelib-neo/tools/ci-dependency-pins.env.
set(MBELIB_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(MBELIB_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(MBELIB_BUILD_BENCHMARKS OFF CACHE BOOL "" FORCE)
set(MBELIB_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(MBELIB_ENABLE_NATIVE OFF CACHE BOOL "" FORCE)
set(MBELIB_ENABLE_SIMD OFF CACHE BOOL "" FORCE)
set(MBELIB_ENABLE_WARNINGS OFF CACHE BOOL "" FORCE)
set(MBELIB_WARNINGS_AS_ERRORS OFF CACHE BOOL "" FORCE)
set(MBELIB_ENABLE_HARDENING OFF CACHE BOOL "" FORCE)
set(MBELIB_ENABLE_LTO OFF CACHE BOOL "" FORCE)

add_subdirectory(mbelib-neo mbelib-neo-build EXCLUDE_FROM_ALL)

add_library(archdstarneo SHARED dstar_neo_jni.cpp)
target_include_directories(archdstarneo PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/mbelib-neo/include)
target_compile_options(archdstarneo PRIVATE -O3)
target_link_libraries(archdstarneo mbe-static m)
if(ANDROID)
    target_link_libraries(archdstarneo log)
endif()