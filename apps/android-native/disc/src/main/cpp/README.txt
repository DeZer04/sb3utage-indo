disc/   copy of F:\basara_work\U3Wii-Android runtime/disc/disc_extract.{h,cpp} at dev/1.0.8 54064d9 (2026-12-06):
        ISO, RVZ (zstd / none), WBFS and Wii NKit images, read in place. Do not edit here: copy again when the app's
        reader changes (another agent is optimising it on perf/rvz-read).
zstd/   zstd v1.5.7 (BSD, see zstd/LICENSE): lib/zstd.h, zstd_errors.h, lib/common/*, lib/decompress/* (as bundled in
        U3Wii-Android third_party/deps/zstd).
sb3ums_disc_jni.cpp   the studio's JNI wrapper (DiscNative.kt). It includes disc/disc_extract.cpp (one translation
        unit) to reach the reader's Image class for the raw reads of the TMD hash.
meshopt/  meshoptimizer 1.3 (MIT, see meshopt/LICENSE.md): simplifier.cpp, allocator.cpp, meshoptimizer.h, unchanged; the
        same version as the web studio's WASM build, so "Ringankan" keeps the same triangles.
        sb3ums_mesh_jni.cpp is the studio's wrapper (core M3dLight.kt, Simplifier), built as libsb3ums_mesh.so; on the PC
        src/test/host/build_mesh_dll.sh makes the DLL the JVM tests load.
The licences of the bundled code are in the app too: app/src/main/assets/licenses/.
