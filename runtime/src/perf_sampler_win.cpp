// Windows twin of perf_sampler.cpp: BASARA_PERF_SAMPLER=1 (on by default in a "perf" test build, whose
// BASARA_APP_VERSION from the launcher holds "perf"; BASARA_PERF_SAMPLER=0 turns it off there) profiles the game
// thread (the main thread, written as SDLThread as on Android), GxThread and FrameWorker (aurora names them) for the
// whole session and appends to perf-profile.txt in the run's log folder every 60 s, in the Android format, so
// tools/perf-profile-report.py reads both (--lib SB3Utage.exe, unstripped, of the same build):
//   T  a sampled thread: samples, CPU time (user/system), context switches, cycles, ticks it did not run;
//   F  self and inclusive samples of a function, the most inclusive and the most self first;
//   E  caller -> callee samples;
//   P  every thread of the process by CPU time in the window (unnamed ones by their start routine).
// How: a sampler thread wakes about 250 times a second (BASARA_PERF_SAMPLER_HZ) on a high-resolution timer; a
// target that ran since the last tick (its cycle count moved) is suspended, its registers read and its stack
// unwound with the x64 unwind tables (.pdata) of the module each frame is in (RtlVirtualUnwind, from tables this
// file looked up itself, so nothing is locked while the thread is stopped), then resumed; a thread that waited is
// not sampled, which is close to Android's CPU-time clocks; a sample that lands in one of ntdll's waiting calls is
// only counted (wait_samples on the T line), not folded. Functions in the exe are m:<RVA of the function start
// in .pdata>, exact on the stripped release exe; other modules' functions are dll!nearest-export. The cost of the
// stops is measured and written on every window (S line).
#include "runtime_log.h"

#include <filesystem>

std::filesystem::path RuntimeRunLogDirectory();  // main.cpp

#if defined(_WIN32) && defined(__x86_64__)

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <tlhelp32.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace PerfSampler {
namespace {

constexpr int kDepth = 16;
constexpr int kMaxTargets = 4;

DWORD g_mainThreadId = 0;  // the thread that ran the static constructors: the game thread (RuntimeMain)

struct Sample {
    uintptr_t frames[kDepth];
    uint32_t depth;
};

// A loaded module: its extent and its unwind table, read from its PE headers in memory.
struct Module {
    uintptr_t base = 0, end = 0;
    const RUNTIME_FUNCTION* table = nullptr;
    uint32_t count = 0;
    std::string name;
    bool exe = false;
    bool exportsRead = false;
    std::vector<std::pair<uint32_t, std::string>> exports;  // by RVA
};
std::vector<Module> g_modules;  // by base; changed only between samples

void AddModule(HMODULE handle, bool exe) {
    const auto base = reinterpret_cast<uintptr_t>(handle);
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return;
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE || nt->OptionalHeader.Magic != IMAGE_NT_OPTIONAL_HDR64_MAGIC) return;
    Module m;
    m.base = base;
    m.end = base + nt->OptionalHeader.SizeOfImage;
    m.exe = exe;
    const IMAGE_DATA_DIRECTORY& pdata = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXCEPTION];
    if (pdata.VirtualAddress != 0 && pdata.Size >= sizeof(RUNTIME_FUNCTION)) {
        m.table = reinterpret_cast<const RUNTIME_FUNCTION*>(base + pdata.VirtualAddress);
        m.count = pdata.Size / sizeof(RUNTIME_FUNCTION);
    }
    wchar_t path[MAX_PATH] = {};
    GetModuleFileNameW(handle, path, MAX_PATH);
    const wchar_t* leaf = std::wcsrchr(path, L'\\');
    leaf = leaf ? leaf + 1 : path;
    char narrow[MAX_PATH] = {};
    WideCharToMultiByte(CP_UTF8, 0, leaf, -1, narrow, sizeof(narrow), nullptr, nullptr);
    m.name = narrow;
    g_modules.push_back(std::move(m));
}

// Every module of the process (a DLL loaded later is found at the next window).
void ReadModules() {
    std::vector<Module> keep;
    keep.swap(g_modules);
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE, GetCurrentProcessId());
    const HMODULE exe = GetModuleHandleW(nullptr);
    if (snap != INVALID_HANDLE_VALUE) {
        MODULEENTRY32W entry{};
        entry.dwSize = sizeof(entry);
        for (BOOL ok = Module32FirstW(snap, &entry); ok; ok = Module32NextW(snap, &entry)) {
            const auto base = reinterpret_cast<uintptr_t>(entry.hModule);
            const auto old = std::find_if(keep.begin(), keep.end(), [&](const Module& m) { return m.base == base; });
            if (old != keep.end()) {
                g_modules.push_back(std::move(*old));
            } else {
                AddModule(entry.hModule, entry.hModule == exe);
            }
        }
        CloseHandle(snap);
    }
    std::sort(g_modules.begin(), g_modules.end(), [](const Module& a, const Module& b) { return a.base < b.base; });
}

const Module* ModuleOf(uintptr_t address) {
    size_t lo = 0, hi = g_modules.size();
    while (lo < hi) {
        const size_t mid = (lo + hi) / 2;
        if (g_modules[mid].end <= address) lo = mid + 1; else hi = mid;
    }
    return lo < g_modules.size() && address >= g_modules[lo].base ? &g_modules[lo] : nullptr;
}

// The unwind table entry holding `address` (an indirect entry resolved), or null for a leaf function.
const RUNTIME_FUNCTION* EntryOf(const Module& m, uintptr_t address) {
    if (m.table == nullptr) return nullptr;
    const auto rva = static_cast<DWORD>(address - m.base);
    uint32_t lo = 0, hi = m.count;
    while (lo < hi) {
        const uint32_t mid = (lo + hi) / 2;
        if (m.table[mid].EndAddress <= rva) lo = mid + 1; else hi = mid;
    }
    if (lo >= m.count || rva < m.table[lo].BeginAddress) return nullptr;
    const RUNTIME_FUNCTION* entry = &m.table[lo];
    if ((entry->UnwindData & 1u) != 0) {
        entry = reinterpret_cast<const RUNTIME_FUNCTION*>(m.base + (entry->UnwindData & ~1u));
    }
    return entry;
}

// The function's own start: a chained entry (UNW_FLAG_CHAININFO, a function split into parts) leads to it.
uint32_t PrimaryStart(const Module& m, const RUNTIME_FUNCTION* entry) {
    for (int guard = 0; guard < 32; ++guard) {
        const auto* info = reinterpret_cast<const uint8_t*>(m.base + entry->UnwindData);
        if ((info[0] >> 3 & UNW_FLAG_CHAININFO) == 0) break;
        const uint32_t codes = (info[2] + 1u) & ~1u;
        entry = reinterpret_cast<const RUNTIME_FUNCTION*>(info + 4 + 2 * codes);
    }
    return entry->BeginAddress;
}

// The stack walk of a stopped thread. No allocation, no lock: only the module list and the stack.
void Walk(CONTEXT& ctx, Sample& sample) {
    sample.depth = 0;
    MEMORY_BASIC_INFORMATION region{};
    if (VirtualQuery(reinterpret_cast<void*>(ctx.Rsp), &region, sizeof(region)) == 0) {
        sample.frames[sample.depth++] = ctx.Rip;
        return;
    }
    const uintptr_t lo = reinterpret_cast<uintptr_t>(region.BaseAddress);
    const uintptr_t hi = lo + region.RegionSize;
    while (sample.depth < kDepth) {
        sample.frames[sample.depth++] = ctx.Rip;
        if (ctx.Rsp < lo || ctx.Rsp + 8 > hi || (ctx.Rsp & 7) != 0) break;
        const Module* m = ModuleOf(ctx.Rip);
        if (m == nullptr) break;  // generated code, or a module loaded since the last window
        const RUNTIME_FUNCTION* entry = EntryOf(*m, ctx.Rip);
        if (entry == nullptr) {
            // A leaf: the return address is on top of the stack.
            ctx.Rip = *reinterpret_cast<const DWORD64*>(ctx.Rsp);
            ctx.Rsp += 8;
        } else {
            void* handlerData = nullptr;
            DWORD64 establisher = 0;
            RtlVirtualUnwind(UNW_FLAG_NHANDLER, m->base, ctx.Rip, const_cast<RUNTIME_FUNCTION*>(entry), &ctx,
                             &handlerData, &establisher, nullptr);
        }
        if (ctx.Rip == 0) break;
    }
}

void ReadExports(Module& m) {
    m.exportsRead = true;
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(m.base);
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(m.base + dos->e_lfanew);
    const IMAGE_DATA_DIRECTORY& dir = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
    if (dir.VirtualAddress == 0) return;
    const auto* exports = reinterpret_cast<const IMAGE_EXPORT_DIRECTORY*>(m.base + dir.VirtualAddress);
    const auto* functions = reinterpret_cast<const DWORD*>(m.base + exports->AddressOfFunctions);
    const auto* names = reinterpret_cast<const DWORD*>(m.base + exports->AddressOfNames);
    const auto* ordinals = reinterpret_cast<const WORD*>(m.base + exports->AddressOfNameOrdinals);
    for (DWORD i = 0; i < exports->NumberOfNames; ++i) {
        const DWORD rva = functions[ordinals[i]];
        if (rva >= dir.VirtualAddress && rva < dir.VirtualAddress + dir.Size) continue;  // forwarded
        m.exports.emplace_back(rva, reinterpret_cast<const char*>(m.base + names[i]));
    }
    std::sort(m.exports.begin(), m.exports.end());
}

// Function keys: the exe's functions as their start RVA, others with the top bit set and an index into g_names.
constexpr uintptr_t kForeign = uintptr_t{1} << 63;
std::vector<std::string> g_names;
std::unordered_map<std::string, uint32_t> g_nameIndex;
std::unordered_map<uintptr_t, uintptr_t> g_keyCache;

uintptr_t KeyOf(uintptr_t address) {
    if (const auto it = g_keyCache.find(address); it != g_keyCache.end()) return it->second;
    const Module* m = ModuleOf(address);
    uintptr_t key;
    if (m != nullptr && m->exe) {
        const RUNTIME_FUNCTION* entry = EntryOf(*m, address);
        key = entry != nullptr ? PrimaryStart(*m, entry) : ((address - m->base) & ~uintptr_t{0xF});
    } else {
        std::string name = "?";
        if (m != nullptr) {
            Module& mm = const_cast<Module&>(*m);
            if (!mm.exportsRead) ReadExports(mm);
            const auto rva = static_cast<uint32_t>(address - m->base);
            const auto it = std::upper_bound(mm.exports.begin(), mm.exports.end(), std::make_pair(rva, std::string("\xff")));
            char text[32];
            if (it != mm.exports.begin() && rva - std::prev(it)->first < 0x10000) {
                name = m->name + "!" + std::prev(it)->second;
            } else {
                std::snprintf(text, sizeof(text), "+%X", rva & ~0xFFFu);
                name = m->name + text;
            }
        }
        auto [it, inserted] = g_nameIndex.try_emplace(name, static_cast<uint32_t>(g_names.size()));
        if (inserted) g_names.push_back(name);
        key = kForeign | it->second;
    }
    if (g_keyCache.size() < (1u << 17)) g_keyCache.emplace(address, key);
    return key;
}

std::string KeyText(uintptr_t key) {
    if ((key & kForeign) != 0) return g_names[static_cast<uint32_t>(key & ~kForeign)];
    char text[32];
    std::snprintf(text, sizeof(text), "m:%llX", static_cast<unsigned long long>(key));
    return text;
}

struct Counts {
    uint32_t self = 0, incl = 0;
};

struct Window {
    uint32_t samples = 0;
    uint32_t waits = 0;  // samples stopped in a kernel wait (left out of the F/E lines: CPU time only, as on Android)
    std::unordered_map<uintptr_t, Counts> functions;
    struct EdgeHash {
        size_t operator()(unsigned __int128 v) const noexcept {
            return std::hash<uint64_t>{}(static_cast<uint64_t>(v) * 0x9E3779B97F4A7C15ull ^ static_cast<uint64_t>(v >> 64));
        }
    };
    std::unordered_map<unsigned __int128, uint32_t, EdgeHash> edges;  // caller << 64 | callee
};

// A sample whose leaf is one of ntdll's waiting system calls: the thread was blocked, not running. The sampler wakes
// on the wall clock, and a thread that ran a little since the last tick still gets sampled where it now waits.
bool IsWait(uintptr_t key) {
    if ((key & kForeign) == 0) return false;
    static std::unordered_map<uintptr_t, bool> s_memo;
    if (const auto it = s_memo.find(key); it != s_memo.end()) return it->second;
    const std::string& name = g_names[static_cast<uint32_t>(key & ~kForeign)];
    const bool wait = name.rfind("ntdll.dll!", 0) == 0 &&
                      (name.find("Wait") != std::string::npos || name.find("DelayExecution") != std::string::npos ||
                       name.find("RemoveIoCompletion") != std::string::npos);
    s_memo.emplace(key, wait);
    return wait;
}

void Fold(const Sample& sample, Window& window) {
    if (sample.depth > 0 && IsWait(KeyOf(sample.frames[0]))) {
        ++window.waits;
        return;
    }
    ++window.samples;
    uintptr_t keys[kDepth];
    uint32_t n = 0;
    for (uint32_t d = 0; d < sample.depth && d < kDepth; ++d) {
        // A return address is the instruction after the call: look up the call itself.
        const uintptr_t address = d == 0 ? sample.frames[0] : sample.frames[d] - 1;
        const uintptr_t key = KeyOf(address);
        if (n == 0 || keys[n - 1] != key) keys[n++] = key;
    }
    if (n == 0) return;
    window.functions[keys[0]].self++;
    for (uint32_t i = 0; i < n; ++i) {
        bool seen = false;
        for (uint32_t j = 0; j < i && !seen; ++j) seen = keys[j] == keys[i];
        if (!seen) window.functions[keys[i]].incl++;
    }
    for (uint32_t i = 0; i + 1 < n && i < 6; ++i) {
        window.edges[(static_cast<unsigned __int128>(keys[i + 1]) << 64) | keys[i]]++;
    }
}

// Every thread of this process from NtQuerySystemInformation(SystemProcessInformation): CPU time (100 ns) and
// context switches. x64 layouts: the process record is 0x100 bytes, its threads follow, 0x50 bytes each.
struct ThreadStat {
    unsigned long long kernel = 0, user = 0;
    unsigned long contextSwitches = 0;
    uintptr_t start = 0;
};
using NtQuerySystemInformationFn = LONG(WINAPI*)(ULONG, void*, ULONG, ULONG*);
using NtQueryInformationThreadFn = LONG(WINAPI*)(HANDLE, ULONG, void*, ULONG, ULONG*);

std::unordered_map<DWORD, ThreadStat> ReadThreadStats() {
    std::unordered_map<DWORD, ThreadStat> out;
    static const auto query = reinterpret_cast<NtQuerySystemInformationFn>(
        reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtQuerySystemInformation")));
    if (query == nullptr) return out;
    static std::vector<uint8_t> buffer(1u << 20);
    ULONG needed = 0;
    LONG status;
    while ((status = query(5, buffer.data(), static_cast<ULONG>(buffer.size()), &needed)) == static_cast<LONG>(0xC0000004)) {
        buffer.resize(std::max<size_t>(buffer.size() * 2, needed + (64u << 10)));
    }
    if (status < 0) return out;
    const uintptr_t self = GetCurrentProcessId();
    for (size_t offset = 0;;) {
        const uint8_t* p = buffer.data() + offset;
        ULONG next, threads;
        uintptr_t pid;
        std::memcpy(&next, p, 4);
        std::memcpy(&threads, p + 4, 4);
        std::memcpy(&pid, p + 0x50, 8);
        if (pid == self) {
            for (ULONG t = 0; t < threads; ++t) {
                const uint8_t* th = p + 0x100 + t * 0x50;
                ThreadStat s;
                std::memcpy(&s.kernel, th + 0x00, 8);
                std::memcpy(&s.user, th + 0x08, 8);
                std::memcpy(&s.start, th + 0x20, 8);
                uintptr_t tid;
                std::memcpy(&tid, th + 0x30, 8);
                std::memcpy(&s.contextSwitches, th + 0x40, 4);
                out[static_cast<DWORD>(tid)] = s;
            }
            break;
        }
        if (next == 0) break;
        offset += next;
    }
    return out;
}

std::string ThreadName(DWORD tid) {
    using GetThreadDescriptionFn = HRESULT(WINAPI*)(HANDLE, PWSTR*);
    static const auto get = reinterpret_cast<GetThreadDescriptionFn>(
        reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"kernel32.dll"), "GetThreadDescription")));
    if (tid == g_mainThreadId) return "SDLThread";
    std::string name;
    HANDLE h = OpenThread(THREAD_QUERY_LIMITED_INFORMATION, FALSE, tid);
    if (h == nullptr) return name;
    PWSTR text = nullptr;
    if (get != nullptr && SUCCEEDED(get(h, &text)) && text != nullptr) {
        char narrow[128] = {};
        WideCharToMultiByte(CP_UTF8, 0, text, -1, narrow, sizeof(narrow), nullptr, nullptr);
        name = narrow;
        LocalFree(text);
    }
    CloseHandle(h);
    return name;
}

// An unnamed thread by its start routine (ThreadQuerySetWin32StartAddress).
std::string StartRoutine(DWORD tid) {
    static const auto query = reinterpret_cast<NtQueryInformationThreadFn>(
        reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtQueryInformationThread")));
    HANDLE h = OpenThread(THREAD_QUERY_INFORMATION, FALSE, tid);
    if (h == nullptr || query == nullptr) {
        if (h) CloseHandle(h);
        return "?";
    }
    uintptr_t start = 0;
    const LONG status = query(h, 9, &start, sizeof(start), nullptr);
    CloseHandle(h);
    return status >= 0 && start != 0 ? "start " + KeyText(KeyOf(start)) : "?";
}

std::vector<DWORD> ThreadIds() {
    std::vector<DWORD> out;
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snap == INVALID_HANDLE_VALUE) return out;
    THREADENTRY32 entry{};
    entry.dwSize = sizeof(entry);
    const DWORD self = GetCurrentProcessId();
    for (BOOL ok = Thread32First(snap, &entry); ok; ok = Thread32Next(snap, &entry)) {
        if (entry.th32OwnerProcessID == self) out.push_back(entry.th32ThreadID);
    }
    CloseHandle(snap);
    return out;
}

DWORD ThreadNamed(const std::string& name) {
    if (name == "SDLThread") return g_mainThreadId;
    for (const DWORD tid : ThreadIds()) {
        if (ThreadName(tid) == name) return tid;
    }
    return 0;
}

struct Target {
    std::string name;
    DWORD tid = 0;
    HANDLE handle = nullptr;
    ULONG64 lastCycles = 0;
    uint32_t idleTicks = 0;
    ThreadStat last;
    ULONG64 windowCycles0 = 0;
};

double Ms100ns(unsigned long long ticks) { return static_cast<double>(ticks) / 1e4; }

void Run() {
    const char* on = std::getenv("BASARA_PERF_SAMPLER");
    const char* version = std::getenv("BASARA_APP_VERSION");
    const bool perfBuild = version != nullptr && std::strstr(version, "perf") != nullptr;
    if (on != nullptr ? on[0] != '1' : !perfBuild) return;

    // Let the boot settle (the GX thread and the frame worker start with the first frames).
    std::this_thread::sleep_for(std::chrono::seconds(20));
    std::string names = "SDLThread,GxThread,FrameWorker";
    if (const char* v = std::getenv("BASARA_PERF_SAMPLER_THREADS"); v != nullptr && *v != 0) names = v;
    long hz = 250;
    if (const char* v = std::getenv("BASARA_PERF_SAMPLER_HZ")) hz = std::clamp(std::atol(v), 10L, 1000L);
    long windowSeconds = 60;
    if (const char* v = std::getenv("BASARA_PERF_SAMPLER_S")) windowSeconds = std::clamp(std::atol(v), 5L, 600L);

    ReadModules();
    std::vector<Target> targets;
    for (size_t start = 0; start <= names.size() && targets.size() < kMaxTargets;) {
        size_t comma = names.find(',', start);
        if (comma == std::string::npos) comma = names.size();
        const std::string name = names.substr(start, comma - start);
        start = comma + 1;
        if (name.empty()) continue;
        DWORD tid = 0;
        for (int i = 0; i < 30 && (tid = ThreadNamed(name)) == 0; ++i) std::this_thread::sleep_for(std::chrono::seconds(1));
        if (tid == 0) {
            RT_LOGF(RT_TAG_RUNTIME, "perf sampler: no thread named %s\n", name.c_str());
            continue;
        }
        HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_QUERY_INFORMATION, FALSE, tid);
        if (h == nullptr) {
            RT_LOGF(RT_TAG_RUNTIME, "perf sampler: cannot open %s (%lu)\n", name.c_str(), GetLastError());
            continue;
        }
        Target t;
        t.name = name;
        t.tid = tid;
        t.handle = h;
        QueryThreadCycleTime(h, &t.lastCycles);
        t.windowCycles0 = t.lastCycles;
        targets.push_back(std::move(t));
    }
    if (targets.empty()) return;

    const std::filesystem::path path = ::RuntimeRunLogDirectory() / "perf-profile.txt";
    FILE* out = _wfopen(path.wstring().c_str(), L"a");
    if (out == nullptr) {
        RT_LOGF(RT_TAG_RUNTIME, "perf sampler: cannot write %s\n", path.string().c_str());
        return;
    }
    const Module* exe = ModuleOf(reinterpret_cast<uintptr_t>(GetModuleHandleW(nullptr)));
    unsigned long stamp = 0, imageSize = 0;
    if (exe != nullptr) {
        const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(exe->base);
        const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(exe->base + dos->e_lfanew);
        stamp = nt->FileHeader.TimeDateStamp;
        imageSize = nt->OptionalHeader.SizeOfImage;
    }
    std::fprintf(out, "# perf-profile 1: %s build-id pe%08lX-%08lX base %llX, %u functions in its unwind table; app %s; "
                 "%ld Hz wall clock, threads that ran only; windows of %ld s; windows\n",
                 exe ? exe->name.c_str() : "?", stamp, imageSize,
                 static_cast<unsigned long long>(exe ? exe->base : 0), exe ? exe->count : 0u, version ? version : "?",
                 hz, windowSeconds);
    RT_LOGF(RT_TAG_RUNTIME, "perf sampler: %zu threads at %ld Hz, windows of %ld s, to %s\n", targets.size(), hz,
            windowSeconds, path.string().c_str());

    // A high-resolution waitable timer (Windows 10 1803+), else a plain one (the process's timer resolution).
    HANDLE timer = CreateWaitableTimerExW(nullptr, nullptr, 0x00000002 /*CREATE_WAITABLE_TIMER_HIGH_RESOLUTION*/,
                                          TIMER_ALL_ACCESS);
    if (timer == nullptr) timer = CreateWaitableTimerExW(nullptr, nullptr, 0, TIMER_ALL_ACCESS);
    LARGE_INTEGER due;
    due.QuadPart = -static_cast<LONGLONG>(10000000LL / hz);
    SetWaitableTimer(timer, &due, static_cast<LONG>(std::max(1L, 1000L / hz)), nullptr, nullptr, FALSE);
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_HIGHEST);

    std::vector<Window> windows(targets.size());
    std::unordered_map<DWORD, ThreadStat> lastAll = ReadThreadStats();
    for (Target& t : targets) {
        if (const auto it = lastAll.find(t.tid); it != lastAll.end()) t.last = it->second;
    }
    LARGE_INTEGER freq, a, b;
    QueryPerformanceFrequency(&freq);
    long long stoppedTicks = 0;
    uint32_t stops = 0, failed = 0;
    const auto begin = std::chrono::steady_clock::now();
    auto windowStart = begin;
    unsigned windowIndex = 0;
    alignas(16) CONTEXT ctx;
    Sample sample;
    for (;;) {
        WaitForSingleObject(timer, 1000);
        for (size_t i = 0; i < targets.size(); ++i) {
            Target& t = targets[i];
            ULONG64 cycles = 0;
            if (!QueryThreadCycleTime(t.handle, &cycles)) continue;
            if (cycles == t.lastCycles) {
                ++t.idleTicks;
                continue;
            }
            t.lastCycles = cycles;
            QueryPerformanceCounter(&a);
            if (SuspendThread(t.handle) == static_cast<DWORD>(-1)) continue;
            std::memset(&ctx, 0, sizeof(ctx));
            ctx.ContextFlags = CONTEXT_CONTROL | CONTEXT_INTEGER;
            const bool got = GetThreadContext(t.handle, &ctx) != 0;
            if (got) Walk(ctx, sample);
            ResumeThread(t.handle);
            QueryPerformanceCounter(&b);
            stoppedTicks += b.QuadPart - a.QuadPart;
            ++stops;
            if (got) Fold(sample, windows[i]); else ++failed;
        }
        const auto now = std::chrono::steady_clock::now();
        const double seconds = std::chrono::duration<double>(now - windowStart).count();
        if (seconds < static_cast<double>(windowSeconds)) continue;

        const double at = std::chrono::duration<double>(now - begin).count();
        std::fprintf(out, "== window %u at %.0f s (%.0f s)\n", ++windowIndex, at, seconds);
        std::fprintf(out, "S stops %u failed %u stopped_ms %.1f (%.1f us a stop)\n", stops, failed,
                     1000.0 * static_cast<double>(stoppedTicks) / static_cast<double>(freq.QuadPart),
                     stops ? 1e6 * static_cast<double>(stoppedTicks) / static_cast<double>(freq.QuadPart) / stops : 0.0);
        stops = failed = 0;
        stoppedTicks = 0;
        const std::unordered_map<DWORD, ThreadStat> all = ReadThreadStats();
        for (size_t i = 0; i < targets.size(); ++i) {
            Target& t = targets[i];
            Window& window = windows[i];
            const auto it = all.find(t.tid);
            const ThreadStat now = it != all.end() ? it->second : t.last;
            ULONG64 cycles = t.lastCycles;
            QueryThreadCycleTime(t.handle, &cycles);
            std::fprintf(out, "T %s tid %lu samples %u dropped 0 cpu_ms %.0f user_ms %.0f sys_ms %.0f csw %lu gcycles %.2f "
                         "idle_ticks %u wait_samples %u%s\n",
                         t.name.c_str(), t.tid, window.samples, Ms100ns(now.user + now.kernel - t.last.user - t.last.kernel),
                         Ms100ns(now.user - t.last.user), Ms100ns(now.kernel - t.last.kernel),
                         now.contextSwitches - t.last.contextSwitches,
                         static_cast<double>(cycles - t.windowCycles0) / 1e9, t.idleTicks, window.waits,
                         it != all.end() ? "" : " (gone)");
            t.last = now;
            t.windowCycles0 = cycles;
            t.idleTicks = 0;
            std::vector<std::pair<uintptr_t, Counts>> list(window.functions.begin(), window.functions.end());
            std::unordered_set<uintptr_t> chosen;
            std::sort(list.begin(), list.end(), [](const auto& x, const auto& y) { return x.second.incl > y.second.incl; });
            for (size_t k = 0; k < list.size() && k < 250; ++k) chosen.insert(list[k].first);
            std::sort(list.begin(), list.end(), [](const auto& x, const auto& y) { return x.second.self > y.second.self; });
            for (size_t k = 0; k < list.size() && k < 150 && list[k].second.self > 0; ++k) chosen.insert(list[k].first);
            std::sort(list.begin(), list.end(), [](const auto& x, const auto& y) { return x.second.incl > y.second.incl; });
            for (const auto& [key, counts] : list) {
                if (chosen.count(key) != 0 && counts.incl >= 2) {
                    std::fprintf(out, "F %u %u %s\n", counts.self, counts.incl, KeyText(key).c_str());
                }
            }
            std::vector<std::pair<unsigned __int128, uint32_t>> edges(window.edges.begin(), window.edges.end());
            std::sort(edges.begin(), edges.end(), [](const auto& x, const auto& y) { return x.second > y.second; });
            for (size_t k = 0; k < edges.size() && k < 200 && edges[k].second >= 3; ++k) {
                std::fprintf(out, "E %u %s %s\n", edges[k].second, KeyText(static_cast<uintptr_t>(edges[k].first >> 64)).c_str(),
                             KeyText(static_cast<uintptr_t>(edges[k].first)).c_str());
            }
            window = Window{};
        }
        std::vector<std::pair<double, std::string>> busy;
        for (const auto& [tid, now] : all) {
            const auto it = lastAll.find(tid);
            const unsigned long long before = it != lastAll.end() ? it->second.user + it->second.kernel : 0;
            const double ms = Ms100ns(now.user + now.kernel - before);
            if (ms < 10.0) continue;
            std::string name = ThreadName(tid);
            if (name.empty()) name = StartRoutine(tid);
            char text[256];
            std::snprintf(text, sizeof(text), "%s tid %lu csw %lu", name.c_str(), tid,
                          now.contextSwitches - (it != lastAll.end() ? it->second.contextSwitches : 0));
            busy.emplace_back(ms, text);
        }
        lastAll = all;
        std::sort(busy.begin(), busy.end(), [](const auto& x, const auto& y) { return x.first > y.first; });
        for (size_t k = 0; k < busy.size() && k < 30; ++k) std::fprintf(out, "P %.0f %s\n", busy[k].first, busy[k].second.c_str());
        std::fflush(out);
        RT_LOGF(RT_TAG_RUNTIME, "perf sampler: window %u (%.0f s) written\n", windowIndex, seconds);
        ReadModules();  // DLLs loaded since (the samples of this window are already folded)
        windowStart = now;
    }
}

struct Starter {
    Starter() {
        g_mainThreadId = GetCurrentThreadId();
        // A perf test build also logs frame timing (as the Android perf builds' GameActivity does). Set before the
        // first frame: every reader takes BASARA_LOG_FPS once, at its first call.
        const char* version = std::getenv("BASARA_APP_VERSION");
        if (version != nullptr && std::strstr(version, "perf") != nullptr && std::getenv("BASARA_LOG_FPS") == nullptr) {
            _putenv_s("BASARA_LOG_FPS", "1");
        }
        std::thread([] { Run(); }).detach();
    }
};
Starter g_starter;

}  // namespace
}  // namespace PerfSampler

#endif
