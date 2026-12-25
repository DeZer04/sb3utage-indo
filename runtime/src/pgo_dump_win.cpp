// Windows instrumented builds (MKW_PGO=generate) for testers: the PC's twin of pgo_dump.cpp. Testers play the
// "perekam" build and send back <data dir>\pgo\; tools\b-pgo-win.ps1 checks those files against the build and merges
// them for the MKW_PGO=use build.
//
// - One file per run: <data dir>\pgo\sb3utage-pgo-<yyyyMMdd-HHmmss>-<8 hex>.profraw, so sessions and testers never
//   overwrite each other, with a .json beside it (the build, the run's length and CPU time, the CPU, Windows).
// - Written every BASARA_PGO_DUMP seconds (60 by default), from the start of the run, and at exit. The counters are
//   cumulative, so each write holds the whole run. Each goes to a fresh .tmp that replaces the .profraw only once it
//   is whole: a crash or a force close keeps the last complete write (Android's 9c08a59 fix, which also stopped the
//   profile runtime merging every write into one file, 1.0.8's InitializeDataSections x664 skew).
// - This file defines __llvm_profile_runtime, so the profile runtime's own start-up (a default_%m.profraw in the
//   working folder, written at exit) is not linked: every write is one of the above.
// PgoDumpNow() (the F9 menu's "Save Recording Now") writes at once; PgoDumpDirectory() names the folder.
// PgoDumpFinal() is the last write: atexit, and ExitForAuroraWindowClose (aurora_events.h), which closes the game with
// ExitProcess and so runs no atexit handler (closing the window, the F9 menu's Quit).
#if defined(MKW_PGO_GENERATE) && defined(_WIN32)

#include "runtime_config.h"
#include "runtime_log.h"

#include <windows.h>

#include <intrin.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <mutex>
#include <random>
#include <string>
#include <thread>

extern "C" {
// Defined here: the profile runtime's InstrProfilingRuntime.o (its static start-up and atexit write) stays out.
int __llvm_profile_runtime = 0;
int __llvm_profile_write_file(void);
void __llvm_profile_set_filename(const char*);
}

void PgoDumpFinal();

namespace {

namespace fs = std::filesystem;

std::mutex g_mutex;
fs::path g_dir;          // <data dir>\pgo
fs::path g_profraw;      // the run's .profraw
fs::path g_temp;         // its .tmp
fs::path g_meta;         // the run's .json
std::string g_tempNarrow;  // g_temp as the profile runtime's fopen takes it
bool g_ready = false;
bool g_ended = false;
unsigned g_dumps = 0;
std::string g_started;   // UTC, ISO 8601
std::string g_runName;
std::chrono::steady_clock::time_point g_begin = std::chrono::steady_clock::now();
std::atomic<int> g_lastResult{1};

std::string Utf8(const fs::path& path) {
    const auto text = path.u8string();
    return std::string(text.begin(), text.end());
}

std::string UtcNow(const char* format) {
    const std::time_t now = std::time(nullptr);
    std::tm tm{};
    gmtime_s(&tm, &now);
    char text[32];
    std::strftime(text, sizeof(text), format, &tm);
    return text;
}

std::string JsonText(const std::string& text) {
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

// The path as the system's ANSI code page spells it (the profile runtime opens it with fopen), or its 8.3 short
// form when a character does not fit (a user name in another script), or "" when neither works.
std::string NarrowPath(const fs::path& path) {
    const auto convert = [](const std::wstring& wide) -> std::string {
        BOOL lossy = FALSE;
        const int size = WideCharToMultiByte(CP_ACP, WC_NO_BEST_FIT_CHARS, wide.c_str(), -1, nullptr, 0, nullptr, &lossy);
        if (size <= 0 || lossy) return {};
        std::string out(static_cast<size_t>(size), '\0');
        WideCharToMultiByte(CP_ACP, WC_NO_BEST_FIT_CHARS, wide.c_str(), -1, out.data(), size, nullptr, &lossy);
        out.resize(static_cast<size_t>(size) - 1);
        return lossy ? std::string() : out;
    };
    if (std::string direct = convert(path.wstring()); !direct.empty()) return direct;
    wchar_t shortDir[MAX_PATH];
    const DWORD n = GetShortPathNameW(path.parent_path().wstring().c_str(), shortDir, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) return {};
    return convert((fs::path(shortDir) / path.filename()).wstring());
}

std::string CpuName() {
    int regs[4] = {};
    char brand[49] = {};
    __cpuid(regs, static_cast<int>(0x80000000u));
    if (static_cast<unsigned>(regs[0]) < 0x80000004u) return "?";
    for (unsigned leaf = 0; leaf < 3; ++leaf) {
        __cpuid(regs, static_cast<int>(0x80000002u + leaf));
        std::memcpy(brand + leaf * 16, regs, 16);
    }
    std::string name(brand);
    const size_t first = name.find_first_not_of(' ');
    return first == std::string::npos ? "?" : name.substr(first);
}

std::string WindowsVersion() {
    using RtlGetVersionFn = LONG(WINAPI*)(OSVERSIONINFOW*);
    OSVERSIONINFOW info{};
    info.dwOSVersionInfoSize = sizeof(info);
    if (const HMODULE ntdll = GetModuleHandleW(L"ntdll.dll")) {
        if (const auto get = reinterpret_cast<RtlGetVersionFn>(GetProcAddress(ntdll, "RtlGetVersion"))) {
            get(&info);
        }
    }
    char text[48];
    std::snprintf(text, sizeof(text), "%lu.%lu.%lu", info.dwMajorVersion, info.dwMinorVersion, info.dwBuildNumber);
    return text;
}

// This exe's PE TimeDateStamp and SizeOfImage, from its own header in memory.
void ImageStamp(unsigned long& stamp, unsigned long& size) {
    stamp = size = 0;
    const auto* base = reinterpret_cast<const unsigned char*>(GetModuleHandleW(nullptr));
    if (base == nullptr) return;
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(base);
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(base + dos->e_lfanew);
    stamp = nt->FileHeader.TimeDateStamp;
    size = nt->OptionalHeader.SizeOfImage;
}

double ProcessCpuSeconds() {
    FILETIME created, exited, kernel, user;
    if (!GetProcessTimes(GetCurrentProcess(), &created, &exited, &kernel, &user)) return 0.0;
    const auto ticks = [](const FILETIME& t) {
        return (static_cast<unsigned long long>(t.dwHighDateTime) << 32) | t.dwLowDateTime;
    };
    return static_cast<double>(ticks(kernel) + ticks(user)) / 1e7;
}

bool Replace(const fs::path& from, const fs::path& to) {
    return MoveFileExW(from.wstring().c_str(), to.wstring().c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH) != 0;
}

void WriteMeta(double seconds) {
    static const std::string cpu = CpuName();
    static const std::string windows = WindowsVersion();
    unsigned long stamp = 0, imageSize = 0;
    ImageStamp(stamp, imageSize);
    wchar_t exe[MAX_PATH] = {};
    GetModuleFileNameW(nullptr, exe, MAX_PATH);
    std::error_code ec;
    const auto exeSize = fs::file_size(exe, ec);
    const char* version = std::getenv("BASARA_APP_VERSION");
    SYSTEM_INFO system{};
    GetNativeSystemInfo(&system);
    MEMORYSTATUSEX memory{};
    memory.dwLength = sizeof(memory);
    GlobalMemoryStatusEx(&memory);
    char text[2048];
    std::snprintf(text, sizeof(text),
                  "{\n"
                  "  \"format\": 1,\n"
                  "  \"run\": \"%s\",\n"
                  "  \"profraw\": \"%s\",\n"
                  "  \"app_version\": \"%s\",\n"
                  "  \"exe\": {\"name\": \"%s\", \"size\": %llu, \"pe_timestamp\": %lu, \"size_of_image\": %lu},\n"
                  "  \"started_utc\": \"%s\",\n"
                  "  \"updated_utc\": \"%s\",\n"
                  "  \"seconds\": %.0f,\n"
                  "  \"cpu_seconds\": %.0f,\n"
                  "  \"dumps\": %u,\n"
                  "  \"ended\": %s,\n"
                  "  \"cpu\": \"%s\",\n"
                  "  \"logical_cpus\": %lu,\n"
                  "  \"ram_mb\": %llu,\n"
                  "  \"windows\": \"%s\"\n"
                  "}\n",
                  JsonText(g_runName).c_str(), JsonText(Utf8(g_profraw.filename())).c_str(),
                  JsonText(version ? version : "").c_str(), JsonText(Utf8(fs::path(exe).filename())).c_str(),
                  static_cast<unsigned long long>(ec ? 0 : exeSize), stamp, imageSize, g_started.c_str(),
                  UtcNow("%Y-%m-%dT%H:%M:%SZ").c_str(), seconds, ProcessCpuSeconds(), g_dumps,
                  g_ended ? "true" : "false", JsonText(cpu).c_str(), system.dwNumberOfProcessors,
                  static_cast<unsigned long long>(memory.ullTotalPhys >> 20), windows.c_str());
    const fs::path temp = fs::path(g_meta).concat(L".tmp");
    if (FILE* file = _wfopen(temp.wstring().c_str(), L"wb")) {
        const bool ok = std::fwrite(text, 1, std::strlen(text), file) == std::strlen(text);
        std::fclose(file);
        if (ok) Replace(temp, g_meta);
    }
}

// One write: the whole profile into the .tmp, then over the .profraw. Under g_mutex.
bool DumpLocked() {
    if (!g_ready) return false;
    std::error_code ec;
    fs::remove(g_temp, ec);
    const int result = __llvm_profile_write_file();
    g_lastResult.store(result, std::memory_order_relaxed);
    if (result != 0 || !Replace(g_temp, g_profraw)) return false;
    ++g_dumps;
    WriteMeta(std::chrono::duration<double>(std::chrono::steady_clock::now() - g_begin).count());
    return true;
}

bool Prepare() {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ready) return true;
    std::error_code ec;
    g_dir = RuntimeConfigFile::ApplicationDataDirectory() / "pgo";
    fs::create_directories(g_dir, ec);
    std::random_device random;
    char name[64];
    std::snprintf(name, sizeof(name), "sb3utage-pgo-%s-%08x", UtcNow("%Y%m%d-%H%M%S").c_str(),
                  static_cast<unsigned>(random() ^ (GetCurrentProcessId() * 2654435761u)));
    g_runName = name;
    g_started = UtcNow("%Y-%m-%dT%H:%M:%SZ");
    g_profraw = g_dir / (g_runName + ".profraw");
    g_temp = g_dir / (g_runName + ".profraw.tmp");
    g_meta = g_dir / (g_runName + ".json");
    g_tempNarrow = NarrowPath(g_temp);
    if (g_tempNarrow.empty()) {
        // No ANSI or short spelling of the data folder: the user's temp folder, under the same names.
        wchar_t tempDir[MAX_PATH];
        const DWORD n = GetTempPathW(MAX_PATH, tempDir);
        if (n == 0 || n >= MAX_PATH) return false;
        g_dir = fs::path(tempDir) / "SB3Utage-pgo";
        fs::create_directories(g_dir, ec);
        g_profraw = g_dir / (g_runName + ".profraw");
        g_temp = g_dir / (g_runName + ".profraw.tmp");
        g_meta = g_dir / (g_runName + ".json");
        g_tempNarrow = NarrowPath(g_temp);
        if (g_tempNarrow.empty()) return false;
    }
    __llvm_profile_set_filename(g_tempNarrow.c_str());
    g_ready = true;
    return true;
}


struct PgoDumper {
    PgoDumper() {
        std::atexit([] { PgoDumpFinal(); });
        std::thread([] {
            // The data folder is only looked up once the game has set itself up (Documents, portable.txt or
            // SB3UTAGE_DATA_DIR from the launcher).
            std::this_thread::sleep_for(std::chrono::seconds(5));
            int seconds = 60;
            if (const char* v = std::getenv("BASARA_PGO_DUMP")) seconds = std::max(5, std::atoi(v));
            if (!Prepare()) {
                RT_LOGF(RT_TAG_RUNTIME, "PGO recorder: no folder to write to, nothing is recorded\n");
                return;
            }
            RT_LOGF(RT_TAG_RUNTIME, "PGO recorder: %s every %d s and at exit\n", Utf8(g_profraw).c_str(), seconds);
            {
                std::lock_guard<std::mutex> lock(g_mutex);
                DumpLocked();
            }
            for (;;) {
                std::this_thread::sleep_for(std::chrono::seconds(seconds));
                std::lock_guard<std::mutex> lock(g_mutex);
                if (g_ended) return;
                if (!DumpLocked()) {
                    RT_LOGF(RT_TAG_RUNTIME, "PGO recorder: write %u failed (%d)\n", g_dumps + 1,
                            g_lastResult.load(std::memory_order_relaxed));
                }
            }
        }).detach();
    }
} g_pgoDumper;

}  // namespace

// The run's last write (see the top of this file); later calls do nothing.
void PgoDumpFinal() {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ended) return;
    g_ended = true;
    DumpLocked();
}

std::filesystem::path PgoDumpDirectory() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_ready ? g_dir : RuntimeConfigFile::ApplicationDataDirectory() / "pgo";
}

// The F9 menu's "Save Recording Now": true when the write went through.
bool PgoDumpNow(unsigned* dumps) {
    if (!Prepare()) return false;
    std::lock_guard<std::mutex> lock(g_mutex);
    const bool ok = DumpLocked();
    if (dumps != nullptr) *dumps = g_dumps;
    return ok;
}

#endif
