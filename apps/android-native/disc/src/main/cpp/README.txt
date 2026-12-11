disc/   copy of F:\basara_work\U3Wii-Android runtime/disc/disc_extract.{h,cpp} at dev/1.0.8 54064d9 (2026-12-06):
        ISO, RVZ (zstd / none), WBFS and Wii NKit images, read in place. Do not edit here: copy again when the app's
        reader changes (another agent is optimising it on perf/rvz-read).
zstd/   zstd v1.5.7 (BSD, see zstd/LICENSE): lib/zstd.h, zstd_errors.h, lib/common/*, lib/decompress/* (as bundled in
        U3Wii-Android third_party/deps/zstd).
sb3ums_disc_jni.cpp   the studio's JNI wrapper (DiscNative.kt). It includes disc/disc_extract.cpp (one translation
        unit) to reach the reader's Image class for the raw reads of the TMD hash.
