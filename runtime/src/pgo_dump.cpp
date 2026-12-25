// Instrumented (MKW_PGO=generate) builds only: the game process is killed rather than exited on
// Android, so the profile runtime's atexit dump never runs. A background thread writes the
// counters every BASARA_PGO_DUMP seconds (30 by default) to <log or data dir>/libmain.profraw;
// the counters are cumulative, so the last write holds the whole session. Each write goes to a fresh .tmp that is
// renamed over libmain.profraw: written in place, the profile runtime merged every write into the file (the default
// %m merge mode stays on after set_filename), so a 23-minute run held 47 snapshots summed and the boot and menus
// weighed ~47x the last minute (InitializeDataSections, once a start, read 664 in libmain_20261204-1054). The file
// on the phone is then always one whole write, safe to pull at any time (found in the B2H session, 0c84315).
// Windows: pgo_dump_win.cpp (one file a run in <data dir>\pgo, for testers).
#if defined(MKW_PGO_GENERATE) && !defined(_WIN32)

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>

extern "C" int __llvm_profile_write_file(void);
extern "C" void __llvm_profile_set_filename(const char*);

namespace {

const char* DumpDirectory() {
    for (const char* name : {"BASARA_LOG_DIR", "WIICOMPILED_DATA_DIR"}) {
        const char* v = std::getenv(name);
        if (v && *v) return v;
    }
    return nullptr;
}

struct PgoDumper {
    PgoDumper() {
        std::thread([] {
            // The Java side sets the directories just before the library loads; give it a moment.
            const char* dir = nullptr;
            for (int i = 0; i < 60 && !(dir = DumpDirectory()); ++i) {
                std::this_thread::sleep_for(std::chrono::seconds(1));
            }
            // The testers' recorder APK (BASARA_PGO_DIR) writes one file a run from pgo_recorder_android.cpp.
            if (std::getenv("BASARA_PGO_DIR") != nullptr) return;
            static std::string path = std::string(dir ? dir : "/data/local/tmp") + "/libmain.profraw";
            static std::string temp = path + ".tmp";
            __llvm_profile_set_filename(temp.c_str());
            int seconds = 30;
            if (const char* v = std::getenv("BASARA_PGO_DUMP")) seconds = std::max(5, std::atoi(v));
            for (;;) {
                std::this_thread::sleep_for(std::chrono::seconds(seconds));
                std::remove(temp.c_str());
                if (__llvm_profile_write_file() == 0) std::rename(temp.c_str(), path.c_str());
            }
        }).detach();
    }
} g_pgoDumper;

}  // namespace

#endif
