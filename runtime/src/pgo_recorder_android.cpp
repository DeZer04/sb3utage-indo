// Android instrumented builds (MKW_PGO=generate) for testers: the phone's twin of the PC's pgo_dump_win.cpp
// (perf/pc-1.0.9). The "perekam" APK (a version name with "pgogen") sets BASARA_PGO_DIR (GameActivity, PgoRecorder:
// SB3Utage/pgo, which a file manager and the in-game Send PGO Profile reach), and then:
// - one file per run: <dir>/sb3utage-pgo-<yyyyMMdd-HHmmss>-<8 hex>.profraw with a .json beside it (the app's version,
//   the run's length and CPU time, the phone, its class), so runs and testers never overwrite each other;
// - written every BASARA_PGO_DUMP seconds (60 by default) from the start, and when the app leaves the screen
//   (PgoRecorder.dumpNow from GameActivity.onPause: a run swiped away from Recents keeps all but its last moments).
//   The counters are cumulative, so each write holds the whole run. Each goes to a fresh .tmp that replaces the
//   .profraw only once it is whole (9c08a59): a crash or a kill mid-write keeps the last whole one.
// Without BASARA_PGO_DIR (a developer's run over adb) pgo_dump.cpp writes libmain.profraw into the run's log folder,
// as before. tools/b-pgo-android.ps1 checks and merges what testers send back.
#if defined(MKW_PGO_GENERATE) && defined(__ANDROID__)

#include <jni.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <random>
#include <string>
#include <thread>

extern "C" int __llvm_profile_write_file(void);
extern "C" void __llvm_profile_set_filename(const char*);

namespace basara_pgo_recorder {

// Named apart from pgo_dump.cpp's: both can share a unity batch.
std::mutex g_recLock;
std::string g_recProfraw;  // the run's .profraw
std::string g_recTemp;     // its .tmp, the profile runtime's file name
std::string g_recMeta;     // the run's .json
std::string g_recRun;
std::string g_recStarted;  // UTC, ISO 8601
bool g_recReady = false;
unsigned g_recDumps = 0;
unsigned g_recFailures = 0;
const std::chrono::steady_clock::time_point g_recBegin = std::chrono::steady_clock::now();

const char* RecEnv(const char* name) {
    const char* v = std::getenv(name);
    return v != nullptr ? v : "";
}

std::string RecUtcNow(const char* format) {
    const time_t now = time(nullptr);
    struct tm tm {};
    gmtime_r(&now, &tm);
    char text[32];
    strftime(text, sizeof(text), format, &tm);
    return text;
}

std::string RecProp(const char* name) {
    char value[PROP_VALUE_MAX] = {};
    __system_property_get(name, value);
    return value;
}

std::string RecJson(const std::string& text) {
    std::string out;
    for (const char c : text) {
        if (c == '"' || c == '\\') {
            out += '\\';
            out += c;
        } else if (static_cast<unsigned char>(c) < 0x20) {
            char escaped[8];
            std::snprintf(escaped, sizeof(escaped), "\\u%04x", c);
            out += escaped;
        } else {
            out += c;
        }
    }
    return out;
}

double RecProcessCpuSeconds() {
    timespec ts{};
    if (clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &ts) != 0) return 0.0;
    return static_cast<double>(ts.tv_sec) + static_cast<double>(ts.tv_nsec) / 1e9;
}

std::string RecBaseName(const std::string& path) {
    const size_t slash = path.find_last_of('/');
    return slash == std::string::npos ? path : path.substr(slash + 1);
}

void RecWriteMeta(double seconds, bool final) {
    static const std::string device = RecProp("ro.product.manufacturer") + " " + RecProp("ro.product.model");
    static const std::string soc = [] {
        std::string s = RecProp("ro.soc.manufacturer") + " " + RecProp("ro.soc.model");
        if (s == " ") s = RecProp("ro.board.platform");
        return s;
    }();
    static const std::string android = RecProp("ro.build.version.release") + " (SDK " + RecProp("ro.build.version.sdk") + ")";
    char text[3072];
    std::snprintf(text, sizeof(text),
                  "{\n"
                  "  \"format\": 1,\n"
                  "  \"platform\": \"android\",\n"
                  "  \"run\": \"%s\",\n"
                  "  \"profraw\": \"%s\",\n"
                  "  \"app_version\": \"%s\",\n"
                  "  \"started_utc\": \"%s\",\n"
                  "  \"updated_utc\": \"%s\",\n"
                  "  \"seconds\": %.0f,\n"
                  "  \"cpu_seconds\": %.0f,\n"
                  "  \"dumps\": %u,\n"
                  "  \"left_screen\": %s,\n"
                  "  \"device\": \"%s\",\n"
                  "  \"soc\": \"%s\",\n"
                  "  \"android\": \"%s\",\n"
                  "  \"gpu\": \"%s\",\n"
                  "  \"phone_class\": \"%s\",\n"
                  "  \"cpu_max_mhz\": \"%s\",\n"
                  "  \"ram_mb\": \"%s\",\n"
                  "  \"cpus\": %ld\n"
                  "}\n",
                  RecJson(g_recRun).c_str(), RecJson(RecBaseName(g_recProfraw)).c_str(),
                  RecJson(RecEnv("BASARA_APP_VERSION")).c_str(), g_recStarted.c_str(),
                  RecUtcNow("%Y-%m-%dT%H:%M:%SZ").c_str(), seconds, RecProcessCpuSeconds(), g_recDumps,
                  final ? "true" : "false", RecJson(device).c_str(), RecJson(soc).c_str(), RecJson(android).c_str(),
                  RecJson(RecEnv("BASARA_PGO_GPU")).c_str(), RecJson(RecEnv("BASARA_PGO_CLASS")).c_str(),
                  RecJson(RecEnv("BASARA_PGO_CPU_MHZ")).c_str(), RecJson(RecEnv("BASARA_PGO_RAM_MB")).c_str(),
                  sysconf(_SC_NPROCESSORS_CONF));
    const std::string temp = g_recMeta + ".tmp";
    if (FILE* file = std::fopen(temp.c_str(), "wb")) {
        const size_t length = std::strlen(text);
        const bool ok = std::fwrite(text, 1, length, file) == length;
        const bool closed = std::fclose(file) == 0;
        if (ok && closed) std::rename(temp.c_str(), g_recMeta.c_str());
    }
}

// One write: the whole profile into the .tmp, then over the .profraw. Under g_recLock.
bool RecDumpLocked(bool leftScreen) {
    if (!g_recReady) return false;
    std::remove(g_recTemp.c_str());
    if (__llvm_profile_write_file() != 0 || std::rename(g_recTemp.c_str(), g_recProfraw.c_str()) != 0) {
        ++g_recFailures;
        return false;
    }
    ++g_recDumps;
    RecWriteMeta(std::chrono::duration<double>(std::chrono::steady_clock::now() - g_recBegin).count(), leftScreen);
    return true;
}

bool RecPrepare(const char* dir) {
    std::lock_guard<std::mutex> lock(g_recLock);
    if (g_recReady) return true;
    mkdir(dir, 0775);
    std::random_device random;
    char name[64];
    std::snprintf(name, sizeof(name), "sb3utage-pgo-%s-%08x", RecUtcNow("%Y%m%d-%H%M%S").c_str(),
                  static_cast<unsigned>(random() ^ (static_cast<unsigned>(getpid()) * 2654435761u)));
    g_recRun = name;
    g_recStarted = RecUtcNow("%Y-%m-%dT%H:%M:%SZ");
    const std::string base = std::string(dir) + "/" + g_recRun;
    g_recProfraw = base + ".profraw";
    g_recTemp = base + ".profraw.tmp";
    g_recMeta = base + ".json";
    __llvm_profile_set_filename(g_recTemp.c_str());
    g_recReady = true;
    return true;
}

struct PgoTesterRecorder {
    PgoTesterRecorder() {
        std::thread([] {
            // The Java side sets BASARA_PGO_DIR with the other directories just before the library loads; a run
            // without it (adb) is pgo_dump.cpp's.
            for (int i = 0; i < 60 && *RecEnv("BASARA_PGO_DIR") == '\0' && *RecEnv("BASARA_LOG_DIR") == '\0' &&
                            *RecEnv("WIICOMPILED_DATA_DIR") == '\0';
                 ++i) {
                std::this_thread::sleep_for(std::chrono::seconds(1));
            }
            const char* dir = RecEnv("BASARA_PGO_DIR");
            if (*dir == '\0') return;
            int seconds = 60;
            if (const char* v = std::getenv("BASARA_PGO_DUMP")) seconds = std::max(5, std::atoi(v));
            RecPrepare(dir);
            std::fprintf(stderr, "[runtime] PGO recorder: %s every %d s and when the app leaves the screen\n",
                         g_recProfraw.c_str(), seconds);
            {
                std::lock_guard<std::mutex> lock(g_recLock);
                RecDumpLocked(false);
            }
            for (;;) {
                std::this_thread::sleep_for(std::chrono::seconds(seconds));
                std::lock_guard<std::mutex> lock(g_recLock);
                if (!RecDumpLocked(false) && g_recFailures <= 3) {
                    std::fprintf(stderr, "[runtime] PGO recorder: write %u failed (%s)\n", g_recDumps + 1,
                                 std::strerror(errno));
                }
            }
        }).detach();
    }
} g_pgoTesterRecorder;

}  // namespace basara_pgo_recorder

// PgoRecorder.dumpNow (GameActivity.onPause, Send PGO Profile): a write at once; true when it went through.
extern "C" JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_PgoRecorder_nativeDumpNow(JNIEnv*, jclass) {
    using namespace basara_pgo_recorder;
    std::lock_guard<std::mutex> lock(g_recLock);
    return RecDumpLocked(true) ? JNI_TRUE : JNI_FALSE;
}

#endif
