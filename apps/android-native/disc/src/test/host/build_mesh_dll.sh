#!/bin/sh
# Builds sb3ums_mesh.dll (the simplifier behind "Ringankan", for the PC) so core's JVM tests can compare it with the web's
# WebAssembly:  sh apps/android-native/disc/src/test/host/build_mesh_dll.sh   -> disc/build/host/sb3ums_mesh.dll
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
CPP="$HERE/../../main/cpp/meshopt"
OUT=${1:-$HERE/../../../build/host}
TC=${LLVM_MINGW:-F:/basara_work/U3Wii-Android/third_party/llvm-mingw}
JDK=${JAVA_HOME:-F:/basara_work/tools/jdk/jdk-21.0.13+9}
mkdir -p "$OUT"
"$TC/bin/x86_64-w64-mingw32-clang++" -std=c++17 -O3 -DNDEBUG -ffp-contract=off -fno-exceptions -fno-rtti -shared -static -I"$JDK/include" -I"$JDK/include/win32" \
  "$CPP/sb3ums_mesh_jni.cpp" "$CPP/simplifier.cpp" "$CPP/allocator.cpp" -o "$OUT/sb3ums_mesh.dll"
echo "built $OUT/sb3ums_mesh.dll"
