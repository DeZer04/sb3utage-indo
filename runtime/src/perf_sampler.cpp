// BASARA_PERF_SAMPLER=1 (on in the perf test builds, GameActivity): a light sampling profiler that runs
// for the whole session, so a player's Send Log carries a CPU profile of their phone and no adb is needed.
// The game thread (SDLThread), the GX thread (GxThread) and the frame worker (FrameWorker; the list is
// BASARA_PERF_SAMPLER_THREADS) are each sampled on their own CPU-time clock, about 250 times a second of
// the time they run (BASARA_PERF_SAMPLER_HZ): waiting costs nothing, and a thread blocked in a call is
// never interrupted. The signal handler records the pc, x30 and the frame-pointer chain. Every 60 s
// (BASARA_PERF_SAMPLER_S) the sampler thread folds the window's samples into functions, by the function
// starts of the unwind table (.eh_frame_hdr), so the stripped libmain of a release still gives exact
// functions, and appends to perf-profile.txt in the run's log folder:
//   T  a sampled thread: samples, CPU time (user/system), context switches, the core it last ran on;
//   F  self and inclusive samples of a function, the most inclusive and the most self first;
//   E  caller -> callee samples;
//   P  every thread of the process by CPU time in the window.
// Functions in libmain are written as m:<offset of the function start>, named offline against the
// unstripped library of the same build id (the header line). The first window starts 20 s after the
// game thread is found. BASARA_PROFILE (guest_profiler.cpp, the one-off sampler) wins: both use SIGPROF.
#include "runtime_log.h"

#include <filesystem>

std::filesystem::path RuntimeRunLogDirectory();  // main.cpp

#if defined(__linux__)

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <dirent.h>
#include <dlfcn.h>
#include <link.h>
#include <pthread.h>
#include <string>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <thread>
#include <ucontext.h>
#include <unistd.h>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace PerfSampler {
namespace {

constexpr int kDepth = 16;
constexpr uint32_t kRingSize = 1u << 14;  // samples a thread; drained four times a second
constexpr int kMaxTargets = 4;

struct Sample {
    uintptr_t frames[kDepth];
    uint32_t depth;
};

struct Target {
    std::string name;
    pid_t tid = 0;
    int timer = -1;
    Sample* ring = nullptr;
    std::atomic<uint32_t> head{0};  // the handler's next slot (only the thread itself writes it)
    std::atomic<uint32_t> tail{0};  // the sampler's next read
    std::atomic<uint32_t> dropped{0};
};

Target g_targets[kMaxTargets];
int g_targetCount = 0;

// The kernel's struct sigevent (64 bytes): SIGEV_THREAD_ID is not in every libc's.
struct KernelSigevent {
    union {
        int sivalInt;
        void* sivalPtr;
    } value;
    int signo;
    int notify;
    union {
        int tid;
        int pad[12];
    } un;
};
constexpr int kSigevThreadId = 4;

// A thread's CPU-time clock (Linux MAKE_THREAD_CPUCLOCK(tid, CPUCLOCK_SCHED)).
clockid_t ThreadCpuClock(pid_t tid) {
    return static_cast<clockid_t>((~static_cast<unsigned>(tid) << 3) | 6u);
}

// A pair of words of this process's memory (a frame record) without faulting on a bad frame pointer.
bool ReadFrameRecord(uintptr_t address, uintptr_t out[2]) {
    iovec local{out, 2 * sizeof(uintptr_t)};
    iovec remote{reinterpret_cast<void*>(address), 2 * sizeof(uintptr_t)};
    return syscall(SYS_process_vm_readv, getpid(), &local, 1, &remote, 1, 0) ==
           static_cast<long>(2 * sizeof(uintptr_t));
}

void OnSample(int, siginfo_t* info, void* context) {
    const int saved = errno;
    const int index = info != nullptr && info->si_code == SI_TIMER ? info->si_value.sival_int : -1;
    if (index < 0 || index >= g_targetCount) {
        errno = saved;
        return;
    }
    Target& target = g_targets[index];
    const uint32_t head = target.head.load(std::memory_order_relaxed);
    if (head - target.tail.load(std::memory_order_acquire) >= kRingSize) {
        target.dropped.fetch_add(1, std::memory_order_relaxed);
        errno = saved;
        return;
    }
    Sample& sample = target.ring[head & (kRingSize - 1)];
    const auto* uc = static_cast<const ucontext_t*>(context);
#if defined(__aarch64__)
    uintptr_t fp = uc->uc_mcontext.regs[29];
    sample.frames[0] = uc->uc_mcontext.pc;
    // A leaf, or a function still in its prologue, has its return address only in x30; where it was
    // stored, the frame walk repeats it and the fold counts the function once.
    sample.frames[1] = uc->uc_mcontext.regs[30];
    uint32_t depth = 2;
#elif defined(__x86_64__)
    uintptr_t fp = uc->uc_mcontext.gregs[REG_RBP];
    sample.frames[0] = uc->uc_mcontext.gregs[REG_RIP];
    uint32_t depth = 1;
#else
    uintptr_t fp = 0;
    sample.frames[0] = 0;
    uint32_t depth = 1;
#endif
    // Frame records: [fp] = the caller's fp, [fp + 8] = the return address, each above the last.
    while (depth < kDepth && fp != 0 && (fp & 7) == 0) {
        uintptr_t record[2] = {};
        if (!ReadFrameRecord(fp, record) || record[1] == 0) {
            break;
        }
        sample.frames[depth++] = record[1];
        if (record[0] <= fp || record[0] - fp > (1u << 20)) {
            break;
        }
        fp = record[0];
    }
    sample.depth = depth;
    target.head.store(head + 1, std::memory_order_release);
    errno = saved;
}

// libmain: its extent, build id and the function starts of its .eh_frame_hdr table.
struct Library {
    uintptr_t base = 0, end = 0;
    std::string name = "?";
    std::string buildId;
    const int32_t* table = nullptr;  // (initial location, FDE) pairs, relative to hdr
    uintptr_t hdr = 0;
    uint32_t count = 0;
};
Library g_lib;

void FindLibrary() {
    Dl_info self{};
    dladdr(reinterpret_cast<const void*>(&FindLibrary), &self);
    g_lib.base = reinterpret_cast<uintptr_t>(self.dli_fbase);
    g_lib.end = g_lib.base;
    if (self.dli_fname != nullptr) {
        const char* slash = std::strrchr(self.dli_fname, '/');
        g_lib.name = slash ? slash + 1 : self.dli_fname;
    }
    dl_iterate_phdr(
        [](dl_phdr_info* info, size_t, void*) {
            if (info->dlpi_addr != g_lib.base) {
                return 0;
            }
            for (int i = 0; i < info->dlpi_phnum; ++i) {
                const ElfW(Phdr)& ph = info->dlpi_phdr[i];
                const uintptr_t at = info->dlpi_addr + ph.p_vaddr;
                if (ph.p_type == PT_LOAD) {
                    g_lib.end = std::max<uintptr_t>(g_lib.end, at + ph.p_memsz);
                } else if (ph.p_type == PT_GNU_EH_FRAME) {
                    // version 1, eh_frame_ptr pcrel|sdata4, fde_count udata4, table datarel|sdata4: what
                    // lld writes. Anything else leaves the table out (functions are then pc / 256).
                    const auto* h = reinterpret_cast<const uint8_t*>(at);
                    if (h[0] == 1 && h[1] == 0x1B && h[2] == 0x03 && h[3] == 0x3B) {
                        uint32_t count = 0;
                        std::memcpy(&count, h + 8, sizeof(count));
                        g_lib.hdr = at;
                        g_lib.count = count;
                        g_lib.table = reinterpret_cast<const int32_t*>(h + 12);
                    }
                } else if (ph.p_type == PT_NOTE) {
                    // NT_GNU_BUILD_ID: namesz 4 ("GNU"), type 3.
                    const auto* p = reinterpret_cast<const uint8_t*>(at);
                    const uint8_t* end = p + ph.p_memsz;
                    while (p + 12 <= end) {
                        uint32_t namesz, descsz, type;
                        std::memcpy(&namesz, p, 4);
                        std::memcpy(&descsz, p + 4, 4);
                        std::memcpy(&type, p + 8, 4);
                        const uint8_t* desc = p + 12 + ((namesz + 3) & ~3u);
                        if (type == 3 && namesz == 4 && desc + descsz <= end) {
                            char hex[3];
                            for (uint32_t k = 0; k < descsz; ++k) {
                                std::snprintf(hex, sizeof(hex), "%02x", desc[k]);
                                g_lib.buildId += hex;
                            }
                        }
                        p = desc + ((descsz + 3) & ~3u);
                    }
                }
            }
            return 1;
        },
        nullptr);
}

bool InLibrary(uintptr_t address) { return address >= g_lib.base && address < g_lib.end; }

// The start of the libmain function holding `address`, as an offset in the library.
uintptr_t FunctionStart(uintptr_t address) {
    if (g_lib.table == nullptr) {
        return (address - g_lib.base) & ~uintptr_t{0xFF};
    }
    const intptr_t want = static_cast<intptr_t>(address - g_lib.hdr);
    uint32_t lo = 0, hi = g_lib.count;
    while (hi - lo > 1) {
        const uint32_t mid = (lo + hi) / 2;
        if (g_lib.table[2 * mid] <= want) lo = mid; else hi = mid;
    }
    return static_cast<uintptr_t>(g_lib.hdr + g_lib.table[2 * lo]) - g_lib.base;
}

// A function key: libmain offsets as they are, other libraries' functions with the top bit set and an
// index into g_foreignNames (by dladdr's nearest exported symbol, looked up once an address).
constexpr uintptr_t kForeign = uintptr_t{1} << 63;
std::vector<std::string> g_foreignNames;
std::unordered_map<std::string, uint32_t> g_foreignIndex;
std::unordered_map<uintptr_t, uintptr_t> g_foreignCache;

uintptr_t KeyOf(uintptr_t address) {
    if (InLibrary(address)) {
        return FunctionStart(address);
    }
    if (const auto it = g_foreignCache.find(address); it != g_foreignCache.end()) {
        return it->second;
    }
    Dl_info info{};
    std::string name = "?";
    if (dladdr(reinterpret_cast<const void*>(address), &info) != 0 && info.dli_fname != nullptr) {
        const char* slash = std::strrchr(info.dli_fname, '/');
        name = slash ? slash + 1 : info.dli_fname;
        char text[64];
        if (info.dli_sname != nullptr) {
            name += ":";
            name += info.dli_sname;
        } else {
            std::snprintf(text, sizeof(text), "+%llX",
                          static_cast<unsigned long long>((address - reinterpret_cast<uintptr_t>(info.dli_fbase)) & ~0xFFFull));
            name += text;
        }
    }
    auto [it, inserted] = g_foreignIndex.try_emplace(name, static_cast<uint32_t>(g_foreignNames.size()));
    if (inserted) {
        g_foreignNames.push_back(name);
    }
    const uintptr_t key = kForeign | it->second;
    if (g_foreignCache.size() < (1u << 16)) {
        g_foreignCache.emplace(address, key);
    }
    return key;
}

std::string KeyText(uintptr_t key) {
    if ((key & kForeign) != 0) {
        return g_foreignNames[static_cast<uint32_t>(key & ~kForeign)];
    }
    char text[32];
    std::snprintf(text, sizeof(text), "m:%llX", static_cast<unsigned long long>(key));
    return text;
}

struct Counts {
    uint32_t self = 0, incl = 0;
};

struct Window {
    uint32_t samples = 0;
    std::unordered_map<uintptr_t, Counts> functions;
    struct EdgeHash {
        size_t operator()(unsigned __int128 v) const noexcept {
            return std::hash<uint64_t>{}(static_cast<uint64_t>(v) * 0x9E3779B97F4A7C15ull ^ static_cast<uint64_t>(v >> 64));
        }
    };
    std::unordered_map<unsigned __int128, uint32_t, EdgeHash> edges;  // caller << 64 | callee
};

void Fold(const Sample& sample, Window& window) {
    ++window.samples;
    uintptr_t keys[kDepth];
    uint32_t n = 0;
    for (uint32_t d = 0; d < sample.depth && d < kDepth; ++d) {
        // A return address is the instruction after the call: look up the call itself.
        const uintptr_t address = d == 0 ? sample.frames[0] : sample.frames[d] - 1;
        const uintptr_t key = KeyOf(address);
        if (n == 0 || keys[n - 1] != key) {
            keys[n++] = key;
        }
    }
    if (n == 0) {
        return;
    }
    window.functions[keys[0]].self++;
    for (uint32_t i = 0; i < n; ++i) {
        bool seen = false;
        for (uint32_t j = 0; j < i && !seen; ++j) seen = keys[j] == keys[i];
        if (!seen) {
            window.functions[keys[i]].incl++;
        }
    }
    for (uint32_t i = 0; i + 1 < n && i < 6; ++i) {
        window.edges[(static_cast<unsigned __int128>(keys[i + 1]) << 64) | keys[i]]++;
    }
}

struct ThreadTimes {
    unsigned long long userTicks = 0, systemTicks = 0;
    unsigned long long voluntary = 0, involuntary = 0;
    int cpu = -1;
    std::string name;
};

bool ReadThreadTimes(pid_t tid, ThreadTimes& out) {
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/self/task/%d/stat", static_cast<int>(tid));
    FILE* file = std::fopen(path, "r");
    if (file == nullptr) {
        return false;
    }
    char text[1024] = {};
    const size_t n = std::fread(text, 1, sizeof(text) - 1, file);
    std::fclose(file);
    text[n] = 0;
    // "tid (comm) state ..." with comm free to hold spaces: fields after the last ')'.
    const char* open = std::strchr(text, '(');
    const char* close = std::strrchr(text, ')');
    if (open == nullptr || close == nullptr || close < open) {
        return false;
    }
    out.name.assign(open + 1, close);
    // Fields 3.. after the ')': state(3) ... utime(14) stime(15) ... processor(39).
    const char* p = close + 2;
    int field = 3;
    while (*p != 0 && field <= 39) {
        if (field == 14) out.userTicks = std::strtoull(p, nullptr, 10);
        if (field == 15) out.systemTicks = std::strtoull(p, nullptr, 10);
        if (field == 39) out.cpu = std::atoi(p);
        const char* space = std::strchr(p, ' ');
        if (space == nullptr) break;
        p = space + 1;
        ++field;
    }
    std::snprintf(path, sizeof(path), "/proc/self/task/%d/status", static_cast<int>(tid));
    if (FILE* status = std::fopen(path, "r")) {
        char line[128];
        while (std::fgets(line, sizeof(line), status) != nullptr) {
            if (std::strncmp(line, "voluntary_ctxt_switches:", 24) == 0) out.voluntary = std::strtoull(line + 24, nullptr, 10);
            if (std::strncmp(line, "nonvoluntary_ctxt_switches:", 27) == 0) out.involuntary = std::strtoull(line + 27, nullptr, 10);
        }
        std::fclose(status);
    }
    return true;
}

std::vector<pid_t> ThreadIds() {
    std::vector<pid_t> tids;
    if (DIR* dir = opendir("/proc/self/task")) {
        while (dirent* entry = readdir(dir)) {
            if (entry->d_name[0] != '.') tids.push_back(static_cast<pid_t>(std::atoi(entry->d_name)));
        }
        closedir(dir);
    }
    return tids;
}

pid_t ThreadNamed(const std::string& name) {
    for (const pid_t tid : ThreadIds()) {
        ThreadTimes times;
        if (ReadThreadTimes(tid, times) && times.name == name) {
            return tid;
        }
    }
    return 0;
}

bool StartTimer(int index, long periodNanos) {
    Target& target = g_targets[index];
    KernelSigevent event{};
    event.value.sivalInt = index;
    event.signo = SIGPROF;
    event.notify = kSigevThreadId;
    event.un.tid = target.tid;
    int timer = -1;
    if (syscall(SYS_timer_create, ThreadCpuClock(target.tid), &event, &timer) != 0) {
        RT_LOGF(RT_TAG_RUNTIME, "perf sampler: no timer for %s (errno %d)\n", target.name.c_str(), errno);
        return false;
    }
    itimerspec spec{};
    spec.it_interval.tv_nsec = periodNanos;
    spec.it_value.tv_nsec = periodNanos;
    if (syscall(SYS_timer_settime, timer, 0, &spec, nullptr) != 0) {
        RT_LOGF(RT_TAG_RUNTIME, "perf sampler: timer for %s not set (errno %d)\n", target.name.c_str(), errno);
        syscall(SYS_timer_delete, timer);
        return false;
    }
    target.timer = timer;
    return true;
}

double Ms(unsigned long long ticks) {
    static const long hz = std::max(1L, sysconf(_SC_CLK_TCK));
    return ticks * 1000.0 / static_cast<double>(hz);
}

void WriteWindow(FILE* out, unsigned index, double atSeconds, double seconds, std::vector<Window>& windows,
                 std::vector<ThreadTimes>& lastTimes, std::unordered_map<pid_t, ThreadTimes>& lastAll) {
    std::fprintf(out, "== window %u at %.0f s (%.0f s)\n", index, atSeconds, seconds);
    for (int i = 0; i < g_targetCount; ++i) {
        Target& target = g_targets[i];
        Window& window = windows[i];
        ThreadTimes now;
        const bool alive = ReadThreadTimes(target.tid, now);
        const ThreadTimes& last = lastTimes[i];
        std::fprintf(out, "T %s tid %d samples %u dropped %u cpu_ms %.0f user_ms %.0f sys_ms %.0f vcsw %llu ivcsw %llu cpu %d%s\n",
                     target.name.c_str(), static_cast<int>(target.tid), window.samples,
                     target.dropped.exchange(0, std::memory_order_relaxed),
                     Ms(now.userTicks + now.systemTicks - last.userTicks - last.systemTicks),
                     Ms(now.userTicks - last.userTicks), Ms(now.systemTicks - last.systemTicks),
                     now.voluntary - last.voluntary, now.involuntary - last.involuntary, now.cpu,
                     alive ? "" : " (gone)");
        if (alive) lastTimes[i] = now;
        std::vector<std::pair<uintptr_t, Counts>> list(window.functions.begin(), window.functions.end());
        std::unordered_set<uintptr_t> chosen;
        std::sort(list.begin(), list.end(), [](const auto& a, const auto& b) { return a.second.incl > b.second.incl; });
        for (size_t k = 0; k < list.size() && k < 250; ++k) chosen.insert(list[k].first);
        std::sort(list.begin(), list.end(), [](const auto& a, const auto& b) { return a.second.self > b.second.self; });
        for (size_t k = 0; k < list.size() && k < 150 && list[k].second.self > 0; ++k) chosen.insert(list[k].first);
        std::sort(list.begin(), list.end(), [](const auto& a, const auto& b) { return a.second.incl > b.second.incl; });
        for (const auto& [key, counts] : list) {
            if (chosen.count(key) != 0 && counts.incl >= 2) {
                std::fprintf(out, "F %u %u %s\n", counts.self, counts.incl, KeyText(key).c_str());
            }
        }
        std::vector<std::pair<unsigned __int128, uint32_t>> edges(window.edges.begin(), window.edges.end());
        std::sort(edges.begin(), edges.end(), [](const auto& a, const auto& b) { return a.second > b.second; });
        for (size_t k = 0; k < edges.size() && k < 200 && edges[k].second >= 3; ++k) {
            std::fprintf(out, "E %u %s %s\n", edges[k].second,
                         KeyText(static_cast<uintptr_t>(edges[k].first >> 64)).c_str(),
                         KeyText(static_cast<uintptr_t>(edges[k].first)).c_str());
        }
        window = Window{};
    }
    // Every thread of the process by CPU time in the window.
    std::vector<std::pair<double, std::string>> all;
    std::unordered_map<pid_t, ThreadTimes> current;
    for (const pid_t tid : ThreadIds()) {
        ThreadTimes now;
        if (!ReadThreadTimes(tid, now)) continue;
        const auto it = lastAll.find(tid);
        const unsigned long long before = it != lastAll.end() ? it->second.userTicks + it->second.systemTicks : 0;
        const double ms = Ms(now.userTicks + now.systemTicks - before);
        if (ms >= 10.0) {
            char text[96];
            std::snprintf(text, sizeof(text), "%s tid %d cpu %d", now.name.c_str(), static_cast<int>(tid), now.cpu);
            all.emplace_back(ms, text);
        }
        current.emplace(tid, std::move(now));
    }
    lastAll = std::move(current);
    std::sort(all.begin(), all.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
    for (size_t k = 0; k < all.size() && k < 30; ++k) {
        std::fprintf(out, "P %.0f %s\n", all[k].first, all[k].second.c_str());
    }
    std::fflush(out);
}

void Run() {
    // The Java side sets the environment just before the library loads; give it a moment.
    const char* on = nullptr;
    for (int i = 0; i < 30 && (on = std::getenv("BASARA_PERF_SAMPLER")) == nullptr; ++i) {
        std::this_thread::sleep_for(std::chrono::seconds(1));
    }
    if (on == nullptr || on[0] != '1' || std::getenv("BASARA_PROFILE") != nullptr) {
        return;
    }
    // Wait for the game thread, then let the boot settle.
    pid_t game = 0;
    for (int i = 0; i < 600 && (game = ThreadNamed("SDLThread")) == 0; ++i) {
        std::this_thread::sleep_for(std::chrono::seconds(1));
    }
    if (game == 0) {
        return;
    }
    std::this_thread::sleep_for(std::chrono::seconds(20));

    std::string names = "SDLThread,GxThread,FrameWorker";
    if (const char* v = std::getenv("BASARA_PERF_SAMPLER_THREADS"); v != nullptr && *v != 0) names = v;
    long hz = 250;
    if (const char* v = std::getenv("BASARA_PERF_SAMPLER_HZ")) hz = std::clamp(std::atol(v), 10L, 1000L);
    long windowSeconds = 60;
    if (const char* v = std::getenv("BASARA_PERF_SAMPLER_S")) windowSeconds = std::clamp(std::atol(v), 5L, 600L);

    FindLibrary();
    for (size_t start = 0; start <= names.size() && g_targetCount < kMaxTargets;) {
        size_t comma = names.find(',', start);
        if (comma == std::string::npos) comma = names.size();
        const std::string name = names.substr(start, comma - start);
        start = comma + 1;
        if (name.empty()) continue;
        const pid_t tid = ThreadNamed(name);
        if (tid == 0) {
            RT_LOGF(RT_TAG_RUNTIME, "perf sampler: no thread named %s\n", name.c_str());
            continue;
        }
        Target& target = g_targets[g_targetCount];
        target.name = name;
        target.tid = tid;
        target.ring = new Sample[kRingSize];
        ++g_targetCount;
    }
    if (g_targetCount == 0) {
        return;
    }
    struct sigaction action {};
    action.sa_sigaction = OnSample;
    action.sa_flags = SA_SIGINFO | SA_RESTART | SA_ONSTACK;
    sigemptyset(&action.sa_mask);
    sigaction(SIGPROF, &action, nullptr);
    std::vector<ThreadTimes> lastTimes(g_targetCount);
    std::unordered_map<pid_t, ThreadTimes> lastAll;
    for (int i = 0; i < g_targetCount; ++i) {
        ReadThreadTimes(g_targets[i].tid, lastTimes[i]);
    }
    for (const pid_t tid : ThreadIds()) {
        ThreadTimes now;
        if (ReadThreadTimes(tid, now)) lastAll.emplace(tid, std::move(now));
    }
    for (int i = 0; i < g_targetCount; ++i) {
        StartTimer(i, 1000000000L / hz);
    }

    const std::filesystem::path path = ::RuntimeRunLogDirectory() / "perf-profile.txt";
    FILE* out = std::fopen(path.string().c_str(), "a");
    if (out == nullptr) {
        RT_LOGF(RT_TAG_RUNTIME, "perf sampler: cannot write %s\n", path.string().c_str());
        return;
    }
    const char* version = std::getenv("BASARA_APP_VERSION");
    std::fprintf(out, "# perf-profile 1: %s build-id %s base %llX, %zu functions in its unwind table; app %s; %ld Hz of "
                 "thread CPU time, windows of %ld s\n",
                 g_lib.name.c_str(), g_lib.buildId.c_str(), static_cast<unsigned long long>(g_lib.base),
                 static_cast<size_t>(g_lib.count), version ? version : "?", hz, windowSeconds);
    RT_LOGF(RT_TAG_RUNTIME, "perf sampler: %d threads at %ld Hz, windows of %ld s, to %s (build id %s)\n", g_targetCount,
            hz, windowSeconds, path.string().c_str(), g_lib.buildId.c_str());

    std::vector<Window> windows(g_targetCount);
    const auto begin = std::chrono::steady_clock::now();
    auto windowStart = begin;
    unsigned windowIndex = 0;
    for (;;) {
        std::this_thread::sleep_for(std::chrono::milliseconds(250));
        for (int i = 0; i < g_targetCount; ++i) {
            Target& target = g_targets[i];
            const uint32_t head = target.head.load(std::memory_order_acquire);
            uint32_t tail = target.tail.load(std::memory_order_relaxed);
            for (; tail != head; ++tail) {
                Fold(target.ring[tail & (kRingSize - 1)], windows[i]);
            }
            target.tail.store(tail, std::memory_order_release);
        }
        const auto now = std::chrono::steady_clock::now();
        const double seconds = std::chrono::duration<double>(now - windowStart).count();
        if (seconds >= static_cast<double>(windowSeconds)) {
            const double at = std::chrono::duration<double>(now - begin).count();
            WriteWindow(out, ++windowIndex, at, seconds, windows, lastTimes, lastAll);
            // A mark in console.log, to line the window up with the frame log around it.
            RT_LOGF(RT_TAG_RUNTIME, "perf sampler: window %u (%.0f s) written\n", windowIndex, seconds);
            windowStart = now;
        }
    }
}

struct Starter {
    Starter() {
        std::thread([] {
            pthread_setname_np(pthread_self(), "PerfSampler");
            Run();
        }).detach();
    }
};
Starter g_starter;

}  // namespace
}  // namespace PerfSampler

#endif
