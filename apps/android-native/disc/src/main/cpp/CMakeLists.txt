# The SB3Utage app's disc reader (disc/, a copy of U3Wii-Android runtime/disc at dev/1.0.8 54064d9) and the zstd
# decompressor it needs for RVZ (zstd/, v1.5.7 lib/common + lib/decompress, BSD), behind the studio's JNI wrapper.
cmake_minimum_required(VERSION 3.22.1)
project(sb3ums_disc C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

file(GLOB ZSTD_SOURCES ${CMAKE_CURRENT_SOURCE_DIR}/zstd/common/*.c ${CMAKE_CURRENT_SOURCE_DIR}/zstd/decompress/*.c)
add_library(zstd_decompress STATIC ${ZSTD_SOURCES})
target_include_directories(zstd_decompress PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/zstd)
target_compile_definitions(zstd_decompress PRIVATE ZSTD_DISABLE_ASM=1)
target_compile_options(zstd_decompress PRIVATE -O2 -ffunction-sections -fdata-sections)

# one translation unit: sb3ums_disc_jni.cpp includes disc/disc_extract.cpp so it can use the reader's internals
add_library(sb3ums_disc SHARED sb3ums_disc_jni.cpp)
target_include_directories(sb3ums_disc PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(sb3ums_disc PRIVATE -O2 -fexceptions -ffunction-sections -fdata-sections)
target_link_libraries(sb3ums_disc PRIVATE zstd_decompress)
target_link_options(sb3ums_disc PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

# "Ringankan": meshoptimizer 1.3's simplifier (meshopt/, MIT), the same source the web studio runs as WebAssembly.
# -ffp-contract=off: WebAssembly has no fused multiply-add, and with it arm64 would choose other triangles.
add_library(sb3ums_mesh SHARED meshopt/sb3ums_mesh_jni.cpp meshopt/simplifier.cpp meshopt/allocator.cpp)
target_include_directories(sb3ums_mesh PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/meshopt)
target_compile_definitions(sb3ums_mesh PRIVATE NDEBUG)
target_compile_options(sb3ums_mesh PRIVATE -O3 -ffp-contract=off -fno-exceptions -fno-rtti -ffunction-sections -fdata-sections)
target_link_options(sb3ums_mesh PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
