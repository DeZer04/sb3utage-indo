#include "cpu_boost.h"

#include "cpu_core_state.h"
#include "cpu_pin_watch.h"

#include "det_clock.h"
#include "runtime_log.h"
#include "system_stats.h"
#include "thermal.h"

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#if defined(__ANDROID__)
#include <android/api-level.h>
#include <dirent.h>
#include <dlfcn.h>
#include <sched.h>
#include <sys/resource.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <string>
#endif

namespace CpuBoost {

namespace {

LittleHold g_littleHold;

int64_t SteadyMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

struct LittleTest {
    bool off = false;
    int from = 0, seconds = 0;
};
const LittleTest& LittleCoresTest() {
    static const LittleTest s_test = [] {
        LittleTest test;
        const char* env = std::getenv("BASARA_LITTLE_CORES");
        if (env != nullptr && std::sscanf(env, "%d:%d", &test.from, &test.seconds) == 2) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: little cores: a test, from second %d for %d s\n", test.from, test.seconds);
        } else if (env != nullptr && std::strcmp(env, "0") == 0) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: little cores: left alone (BASARA_LITTLE_CORES=0)\n");
            test.off = true;
        }
        return test;
    }();
    return s_test;
}

// Once a frame: the test's pretended case, and a line when it starts and when it is over.
void FollowLittleHold() {
    static const int64_t s_start = SteadyMs();
    static int64_t s_since = -1;
    const int64_t now = SteadyMs(), second = (now - s_start) / 1000;
    const LittleTest& test = LittleCoresTest();
    if (second >= test.from && second < static_cast<int64_t>(test.from) + test.seconds) {
        g_littleHold.Seen(now);
    }
    const bool on = LittleCoresHold();
    if (on == (s_since >= 0)) {
        return;
    }
    if (on) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: little cores: at most 30 fps and 80%% of the resolution from now, until the "
                "others are back for 60 s\n");
        s_since = now;
    } else {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: little cores: over after %d s, back to the player's own fps and resolution\n",
                static_cast<int>((now - s_since) / 1000));
        s_since = -1;
    }
}

} // namespace

static std::atomic<bool> s_littleSeen{false};
bool TakeLittleCoresSeen() { return s_littleSeen.exchange(false, std::memory_order_relaxed); }

bool LittleCoresHold() {
    // The lease first: before the first frame the app may ask while env.txt is not read yet.
    return g_littleHold.On(SteadyMs()) && !DetClock::Enabled() && !LittleCoresTest().off;
}

#if defined(__ANDROID__)
namespace {

constexpr int kMaxCpus = 32;
constexpr int64_t kFrameTargetNanos = 16'666'667;
// A scene the game itself runs at 30 pictures a second (a 2-player battle, a cutscene without Cutscene 60) has twice
// the time for each. Against the 60 fps target its normal work (about 20 ms on a Snapdragon 8 Elite) counted as late in
// every frame, and the system was asked for more clock all through the battle: heat for nothing. Not the whole 33 ms:
// the rest is for the GX thread and the GPU, which come after the game thread, and for a sudden heavy frame.
constexpr int64_t kSlowSceneTargetNanos = 25'000'000;

// A clock of one core from its cpufreq folder in kHz: cpuinfo_max_freq (what it can do), scaling_max_freq (what the
// system allows it now), scaling_cur_freq; -1 when the file is missing or closed to apps.
long long CpuFreqKhz(int cpu, const char* name) {
    char path[96];
    std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/%s", cpu, name);
    FILE* file = std::fopen(path, "r");
    if (file == nullptr) {
        return -1;
    }
    long long khz = -1;
    if (std::fscanf(file, "%lld", &khz) != 1) {
        khz = -1;
    }
    std::fclose(file);
    return khz;
}

long long MaxFreqKhz(int cpu) {
    return CpuFreqKhz(cpu, "cpuinfo_max_freq");
}

// Phones mix core types (little, mid, prime). The scheduler starts a busy thread on a mid core and
// may keep it there, which on a Snapdragon 8 Gen 2 is the difference between 60 fps and 35 in a
// crowded battle. The game thread is the one that has to finish within the frame, so it is pinned to
// the fastest cluster, or, where the kernel refuses that (some vendors reject a prime-core-only mask),
// to every core but the slowest cluster. Everything else keeps the default placement.
cpu_set_t g_pinMask;
cpu_set_t g_wideMask;  // where it may run while the phone keeps those cores closed (PinWatch)
cpu_set_t g_given;     // what the system made of the last mask set: less than asked for when it keeps some cores back
PinWatch g_watch;
int g_widened = 0;
int64_t g_widenedAt = 0;
bool g_pinned = false;
int g_repins = 0;

bool PinTo(const long long* freq, long long minKhz, int known) {
    cpu_set_t set;
    CPU_ZERO(&set);
    int chosen = 0;
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        if (freq[cpu] >= minKhz) {
            CPU_SET(cpu, &set);
            ++chosen;
        }
    }
    if (chosen == 0 || chosen == known) {
        return false;
    }
    if (sched_setaffinity(0, sizeof(set), &set) != 0) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: %d cores from %lld MHz refused (%s)\n", chosen, minKhz / 1000,
                std::strerror(errno));
        return false;
    }
    RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread %d on %d of %d cores (%lld MHz and up)\n", gettid(),
            chosen, known, minKhz / 1000);
    g_pinMask = g_given = set;
    // Closed cores: every core but the slowest cluster; with only two core types, every core.
    CPU_ZERO(&g_wideMask);
    long long slowest = -1;
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        if (freq[cpu] > 0) {
            slowest = slowest < 0 ? freq[cpu] : std::min(slowest, freq[cpu]);
        }
    }
    for (int pass = 0; pass < 2 && (pass == 0 || CPU_EQUAL(&g_wideMask, &g_pinMask)); ++pass) {
        for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
            if (freq[cpu] > (pass == 0 ? slowest : 0)) {
                CPU_SET(cpu, &g_wideMask);
            }
        }
    }
    g_watch = PinWatch();
    g_widenedAt = 0;  // closed cores before Sustained Performance was on are no longer being timed
    g_pinned = true;
    return true;
}

// Helper threads that never hold the game thread up within a frame (the render worker queues GPU
// work a frame behind, the SDL audio callback is a few hundred microseconds) are kept off the game
// thread's cores, which on a phone with two big cores (Helio G81) are otherwise shared with them.
// The GX thread is not one: it is in the hint session instead and the scheduler places it (except on
// the Android 10 four-big-core phones of PinHelpers).
bool IsHelperThread(const char* name) {
    // The AX mix worker, only as an experiment (BASARA_MIX_WORKER_OFFCORE=1): an OPPO A54 battle spent
    // ~30 us an AX frame handing each mix to it on the game thread's own cluster; off those cores its
    // wakeup cannot displace the game thread, but each mix runs on slower cores.
    static const bool s_mixOffCore = [] {
        const char* value = std::getenv("BASARA_MIX_WORKER_OFFCORE");
        return value != nullptr && value[0] == '1';
    }();
    return std::strncmp(name, "FrameWorker", 11) == 0 || std::strncmp(name, "SDLAudio", 8) == 0 ||
           (s_mixOffCore && std::strncmp(name, "AXMixWorker", 11) == 0);
}

bool ReadThreadName(int tid, char* name, size_t size) {
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/self/task/%d/comm", tid);
    FILE* file = std::fopen(path, "r");
    if (file == nullptr) {
        return false;
    }
    const bool ok = std::fgets(name, static_cast<int>(size), file) != nullptr;
    std::fclose(file);
    if (ok) {
        name[std::strcspn(name, "\n")] = '\0';
    }
    return ok;
}

// Calls visit(tid, name) for every thread of the process.
template <typename Visit>
void ForEachThread(Visit visit) {
    DIR* dir = opendir("/proc/self/task");
    if (dir == nullptr) {
        return;
    }
    while (dirent* entry = readdir(dir)) {
        const int tid = std::atoi(entry->d_name);
        char name[32];
        if (tid > 0 && ReadThreadName(tid, name, sizeof(name))) {
            visit(tid, name);
        }
    }
    closedir(dir);
}

int g_helperPins = 0;

void PinHelpers() {
    static const bool s_enabled = [] {
        const char* value = std::getenv("BASARA_CPU_HELPERS");
        return value == nullptr || std::strcmp(value, "0") != 0;
    }();
    static const cpu_set_t others = [] {
        cpu_set_t set;
        CPU_ZERO(&set);
        for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
            if (!CPU_ISSET(cpu, &g_pinMask) && MaxFreqKhz(cpu) > 0) {
                CPU_SET(cpu, &set);
            }
        }
        return set;
    }();
    // Android 10 phones whose fast cluster has four cores or more (Snapdragon 660/665: 4x A73 + 4x A53)
    // keep the render workers and the GX thread on that cluster with the game thread, the way ARMSX2
    // confines every busy emulator thread to the performance tier when the tier has a core for each:
    // the game thread, two frame workers and the GX thread fit on four cores, and the other side is
    // the A53 cluster, where the render worker's encode left a realme 5 (Adreno 610) waiting 6-11 ms a
    // frame on it. Android 11+ is unchanged. BASARA_CPU_HELPERS=fast forces it, 0 turns placement off.
    static const bool s_shareFast = [] {
        const char* value = std::getenv("BASARA_CPU_HELPERS");
        if (value != nullptr && std::strcmp(value, "fast") == 0) {
            return true;
        }
        return android_get_device_api_level() < 30 && CPU_COUNT(&g_pinMask) >= 4;
    }();
    // The AX mix worker where the game thread has a core of its own (a POCO F4: the prime core). The game
    // thread wakes it about six times a frame and the scheduler kept it on the waker's core: on a 1.0.9-perf1
    // log every mix ran there and pre-empted the game thread, 0.9 ms a frame. It goes to the next fastest
    // cores instead (the F4's three 2.4 GHz ones) rather than to any other core, where a little one would
    // make each mix slower. BASARA_MIX_WORKER_OFFCORE=0 leaves it to the scheduler, 1 keeps it off the game
    // thread's cores on every phone (IsHelperThread).
    static const cpu_set_t nextFastest = [] {
        long long best = -1;
        for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
            if (!CPU_ISSET(cpu, &g_pinMask)) {
                best = std::max(best, MaxFreqKhz(cpu));
            }
        }
        cpu_set_t set;
        CPU_ZERO(&set);
        for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
            if (best > 0 && !CPU_ISSET(cpu, &g_pinMask) && MaxFreqKhz(cpu) == best) {
                CPU_SET(cpu, &set);
            }
        }
        return set;
    }();
    static const bool s_mixNextFastest = [] {
        return std::getenv("BASARA_MIX_WORKER_OFFCORE") == nullptr && CPU_COUNT(&g_pinMask) == 1 &&
               CPU_COUNT(&nextFastest) > 0;
    }();
    if (!s_enabled || CPU_COUNT(&others) == 0) {
        return;
    }
    ForEachThread([&](int tid, const char* name) {
        const bool worker = std::strncmp(name, "FrameWorker", 11) == 0;
        const bool gx = std::strncmp(name, "GxThread", 8) == 0;
        const cpu_set_t* target = nullptr;
        if (s_shareFast && (worker || gx)) {
            target = &g_pinMask;
        } else if (s_mixNextFastest && std::strncmp(name, "AXMixWorker", 11) == 0) {
            target = &nextFastest;
        } else if (IsHelperThread(name)) {
            target = &others;
        } else {
            return;
        }
        cpu_set_t current;
        if (sched_getaffinity(tid, sizeof(current), &current) == 0 && CPU_EQUAL(&current, target)) {
            return;
        }
        if (sched_setaffinity(tid, sizeof(*target), target) == 0 && ++g_helperPins <= 6) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: %s (%d) %s (%d cores)\n", name, tid,
                    target == &g_pinMask     ? "shares the game thread's cluster"
                    : target == &nextFastest ? "on the next fastest cores"
                                             : "kept off the game thread's cores",
                    CPU_COUNT(target));
        }
    });
}

void UpdateHintThreads();

bool Place(const cpu_set_t& mask) {
    if (sched_setaffinity(0, sizeof(mask), &mask) != 0) {
        return false;
    }
    if (sched_getaffinity(0, sizeof(g_given), &g_given) != 0) {
        g_given = mask;
    }
    return true;
}

// Every frame: whether the thread still runs on the pinned cores (PinWatch). BASARA_CPU_PIN=strict never lets go.
void FollowClosedCores() {
    static const bool s_strict = [] {
        const char* value = std::getenv("BASARA_CPU_PIN");
        return value != nullptr && std::strcmp(value, "strict") == 0;
    }();
    if (!g_pinned || s_strict) {
        return;
    }
    const int cpu = sched_getcpu();
    if (cpu < 0 || cpu >= kMaxCpus) {
        return;
    }
    const int64_t now = std::chrono::duration_cast<std::chrono::milliseconds>(
                            std::chrono::steady_clock::now().time_since_epoch())
                            .count();
    const PinWatch::Step step = g_watch.Frame(CPU_ISSET(cpu, &g_pinMask), now);
    if (step == PinWatch::Step::Keep) {
        return;
    }
    if (step == PinWatch::Step::Narrow) {
        // The kernel moves the thread before it returns: still elsewhere, or refused, is still closed, and no frame is
        // spent on a little core to find out.
        const bool set = Place(g_pinMask);
        const int there = sched_getcpu();
        if (!set || (there >= 0 && there < kMaxCpus && !CPU_ISSET(there, &g_pinMask))) {
            g_watch.Closed(now);
            Place(g_wideMask);
        }
        return;
    }
    // Off the fastest cores with another mask than ours: Android reset it with a move between cgroups (KeepPinned), which
    // says nothing about the cores. Pinned again at once; closed ones are found 20 frames later.
    cpu_set_t current;
    if (sched_getaffinity(0, sizeof(current), &current) == 0 && !CPU_EQUAL(&current, &g_pinMask) && Place(g_pinMask)) {
        g_watch.Repinned();
        if (++g_repins <= 3 || g_repins % 100 == 0) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: affinity was reset (%d cores allowed), pinned again (%d times)\n",
                    CPU_COUNT(&current), g_repins);
        }
        return;
    }
    if (!Place(g_wideMask)) {
        // Neither: the system leaves the app the little cores only, in the background or on a hot phone (a POCO F4, whose
        // log says so through WatchCores). Asked again 20 frames later, so the first core that comes back is used at once.
        g_watch.Repinned();
        return;
    }
    if (g_widenedAt == 0) {
        g_widenedAt = now;
    }
    if (++g_widened <= 8 || g_widened % 50 == 0) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: the phone closed the fastest cores (the game thread ran on core %d): %d cores "
                "allowed (%d times)\n", cpu, CPU_COUNT(&g_wideMask), g_widened);
    }
}

// The fastest cores are open again (the frames since the last try ran there): one line with how long they were gone.
void ReportOpenCores() {
    if (g_widenedAt == 0 || g_watch.wide() || !g_watch.settled()) {
        return;
    }
    const int64_t now = std::chrono::duration_cast<std::chrono::milliseconds>(
                            std::chrono::steady_clock::now().time_since_epoch())
                            .count();
    if (g_widened <= 8 || g_widened % 50 == 0) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: the fastest cores are open again after %lld s\n",
                static_cast<long long>((now - g_widenedAt) / 1000));
    }
    g_widenedAt = 0;
}

// Android resets a thread's affinity to its cpuset when the app moves between cgroups (top-app,
// foreground): the logs of a Dimensity 7300 and a Snapdragon 8 Gen 2 show the game thread back on
// little cores minutes after a successful pin. Check about once a second and pin again; the helper
// threads and the hint session's thread list are refreshed at the same time.
void KeepPinned() {
    FollowClosedCores();
    ReportOpenCores();
    static int s_frames = 0;
    if (++s_frames < 60) {
        return;
    }
    s_frames = 0;
    UpdateHintThreads();
    if (!g_pinned) {
        return;
    }
    PinHelpers();
    const cpu_set_t& wanted = g_watch.wide() ? g_wideMask : g_pinMask;
    cpu_set_t current;
    // Or all of them the system gives: with some kept back the mask read never equals the one set, which looked like a
    // reset every second.
    if (sched_getaffinity(0, sizeof(current), &current) != 0 || CPU_EQUAL(&current, &wanted) ||
        CPU_EQUAL(&current, &g_given)) {
        return;
    }
    if (!Place(wanted)) {
        return;
    }
    if (++g_repins <= 3 || g_repins % 100 == 0) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: affinity was reset (%d cores allowed), pinned again (%d times)\n",
                CPU_COUNT(&current), g_repins);
    }
}

void PinToFastestCores() {
    long long freq[kMaxCpus];
    long long fastest = -1, slowest = -1;
    int known = 0;
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        freq[cpu] = MaxFreqKhz(cpu);
        if (freq[cpu] > 0) {
            ++known;
            fastest = freq[cpu] > fastest ? freq[cpu] : fastest;
            slowest = slowest < 0 || freq[cpu] < slowest ? freq[cpu] : slowest;
        }
    }
    if (known < 2 || fastest == slowest) {
        return;  // one core type: nothing to choose
    }
    if (PinTo(freq, fastest, known)) {
        return;
    }
    PinTo(freq, slowest + 1, known);
}

// ADPF (Android 13+), looked up at run time so older systems still load the library.
using GetManagerFn = void* (*)();
using CreateSessionFn = void* (*)(void*, const int32_t*, size_t, int64_t);
using ReportFn = int (*)(void*, int64_t);
using SetThreadsFn = int (*)(void*, const int32_t*, size_t);
using CloseFn = void (*)(void*);
using UpdateTargetFn = int (*)(void*, int64_t);

void* g_manager = nullptr;
void* g_session = nullptr;
CreateSessionFn g_create = nullptr;
ReportFn g_report = nullptr;
SetThreadsFn g_setThreads = nullptr;  // Android 14+
CloseFn g_close = nullptr;
UpdateTargetFn g_updateTarget = nullptr;
int64_t g_target = kFrameTargetNanos;  // the session's target now
int32_t g_gameTid = 0;
int32_t g_gxTid = 0;  // the GX thread in the session, 0 when it is not

int32_t FindThread(const char* wanted) {
    int32_t found = 0;
    ForEachThread([&](int tid, const char* name) {
        if (found == 0 && std::strcmp(name, wanted) == 0) {
            found = tid;
        }
    });
    return found;
}

// The GX thread (BASARA_GX_THREAD) does the other half of each frame's draw work, so it shares the
// game thread's session: the boost then covers both instead of only the thread that reports.
void UpdateHintThreads() {
    if (g_manager == nullptr || g_create == nullptr) {
        return;
    }
    const int32_t gx = FindThread("GxThread");
    if (g_session != nullptr && gx == g_gxTid) {
        return;
    }
    const int32_t tids[2] = {g_gameTid, gx};
    const size_t count = gx != 0 ? 2 : 1;
    if (g_session != nullptr && g_setThreads != nullptr) {
        if (g_setThreads(g_session, tids, count) != 0) {
            return;
        }
    } else {
        if (g_session != nullptr && g_close != nullptr) {
            g_close(g_session);
        }
        g_session = g_create(g_manager, tids, count, g_target);
    }
    g_gxTid = g_session != nullptr ? gx : 0;
    if (g_session == nullptr) {
        g_create = nullptr;  // refused: do not ask again every second
    }
    RT_LOGF(RT_TAG_RUNTIME, "cpu boost: performance hint session %s (game thread%s)\n",
            g_session ? "on" : "unavailable", g_gxTid ? " + GX thread" : "");
}

// BASARA_HINT_TARGET=0 keeps the 60 fps target in every scene, as before 1.0.9 (for comparing heat and frame rates).
void FollowSceneRate(bool thirtyFps) {
    static const bool s_follow = [] {
        const char* value = std::getenv("BASARA_HINT_TARGET");
        return value == nullptr || std::strcmp(value, "0") != 0;
    }();
    const int64_t target = s_follow && thirtyFps ? kSlowSceneTargetNanos : kFrameTargetNanos;
    if (target == g_target || g_session == nullptr || g_updateTarget == nullptr) {
        return;
    }
    if (g_updateTarget(g_session, target) != 0) {
        g_updateTarget = nullptr;  // refused: the session keeps its target
        return;
    }
    g_target = target;
    static int s_logged = 0;
    if (++s_logged <= 6) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: performance hint target %.1f ms (scene at %d fps)\n", target / 1e6,
                thirtyFps ? 30 : 60);
    }
}

void CreateHintSession() {
    void* lib = dlopen("libandroid.so", RTLD_NOW);
    if (lib == nullptr) {
        return;
    }
    const auto getManager = reinterpret_cast<GetManagerFn>(dlsym(lib, "APerformanceHint_getManager"));
    g_create = reinterpret_cast<CreateSessionFn>(dlsym(lib, "APerformanceHint_createSession"));
    g_report = reinterpret_cast<ReportFn>(dlsym(lib, "APerformanceHint_reportActualWorkDuration"));
    g_setThreads = reinterpret_cast<SetThreadsFn>(dlsym(lib, "APerformanceHint_setThreads"));
    g_close = reinterpret_cast<CloseFn>(dlsym(lib, "APerformanceHint_closeSession"));
    g_updateTarget = reinterpret_cast<UpdateTargetFn>(dlsym(lib, "APerformanceHint_updateTargetWorkDuration"));
    if (getManager == nullptr || g_create == nullptr || g_report == nullptr) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: no performance hint API on this system\n");
        g_create = nullptr;
        return;
    }
    g_manager = getManager();
    g_gameTid = gettid();
    UpdateHintThreads();
}

bool Enabled() {
    const char* value = std::getenv("BASARA_CPU_BOOST");
    return value == nullptr || std::strcmp(value, "0") != 0;
}

// A/B switches for the battle clock, read once (env.txt): on a Poco X6 (HyperOS) the big cores run
// about 1190 MHz in battles while scaling_max_freq reads 2400, and the pin and the priority are
// suspects next to thermal limits, a vendor policy and the governor seeing the game thread sleep in
// its frame pacing. BASARA_CPU_PIN=0 keeps the hint session but places no thread (the game thread
// and its helpers stay where the scheduler puts them); BASARA_CPU_BOOST=0 turns off both.
bool PinEnabled() {
    static const bool s_enabled = [] {
        const char* value = std::getenv("BASARA_CPU_PIN");
        return value == nullptr || std::strcmp(value, "0") != 0;
    }();
    return s_enabled;
}

// BASARA_GAME_NICE: the game thread's nice, -10 by default or when the value is not a number, kept
// within -20..19 as the kernel would so the log shows what was set; "off" or "none" sets nothing and
// returns false. Independent of BASARA_CPU_BOOST, which never covered the priority.
bool GameNice(int* priority) {
    *priority = -10;
    const char* value = std::getenv("BASARA_GAME_NICE");
    if (value == nullptr || value[0] == '\0') {
        return true;
    }
    if (std::strcmp(value, "off") == 0 || std::strcmp(value, "none") == 0) {
        return false;
    }
    char* end = nullptr;
    const long n = std::strtol(value, &end, 10);
    if (end != value) {
        *priority = static_cast<int>(std::clamp(n, -20L, 19L));
    }
    return true;
}

// SetEnabled's request, taken on the game thread: -1 none, 0 off, 1 on.
std::atomic<int> g_request{-1};

// Boost off while playing (Sustained Performance turned on): every thread back on every core, and
// the hint session closed, as if the game had started with BASARA_CPU_BOOST=0.
void Unboost() {
    cpu_set_t all;
    CPU_ZERO(&all);
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        if (MaxFreqKhz(cpu) > 0) {
            CPU_SET(cpu, &all);
        }
    }
    // Nothing was placed without a pin (BASARA_CPU_PIN=0, or the system refused it): no affinity call.
    if (g_pinned && CPU_COUNT(&all) > 0) {
        sched_setaffinity(0, sizeof(all), &all);
        ForEachThread([&](int tid, const char* name) {
            if (IsHelperThread(name) || std::strncmp(name, "FrameWorker", 11) == 0 ||
                std::strncmp(name, "GxThread", 8) == 0) {
                sched_setaffinity(tid, sizeof(all), &all);
            }
        });
    }
    g_pinned = false;
    if (g_session != nullptr && g_close != nullptr) {
        g_close(g_session);
    }
    g_session = nullptr;
    g_gxTid = 0;
    RT_LOGF(RT_TAG_RUNTIME, "cpu boost: off (Sustained Performance)\n");
}

// Which cores the game thread runs on: one sample a frame, logged every 600 frames as the share on
// the fastest, middle and slowest clusters. Where the system refuses the pin and the hint session
// (HyperOS) the scheduler alone places it, and a frame on a little core costs about twice as much.
int g_coreClass[kMaxCpus];  // 2 fastest cluster, 1 middle, 0 slowest, -1 no such core
uint32_t g_coreFrames[3] = {};
uint32_t g_coreSamples = 0;

void ClassifyCores() {
    long long freq[kMaxCpus];
    long long fastest = -1, slowest = -1;
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        freq[cpu] = MaxFreqKhz(cpu);
        if (freq[cpu] > 0) {
            fastest = std::max(fastest, freq[cpu]);
            slowest = slowest < 0 ? freq[cpu] : std::min(slowest, freq[cpu]);
        }
    }
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        g_coreClass[cpu] = freq[cpu] <= 0 ? -1 : freq[cpu] == fastest ? 2 : freq[cpu] == slowest ? 0 : 1;
    }
}

uint32_t CoreMask(const cpu_set_t& set) {
    uint32_t mask = 0;
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        if (CPU_ISSET(cpu, &set)) {
            mask |= 1u << cpu;
        }
    }
    return mask;
}

uint32_t CoresOfClass(int wanted) {
    uint32_t mask = 0;
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        if (wanted < 0 ? g_coreClass[cpu] >= 0 : g_coreClass[cpu] == wanted) {
            mask |= 1u << cpu;
        }
    }
    return mask;
}

std::string FirstLine(const char* path) {
    char line[128] = "";
    if (FILE* file = std::fopen(path, "r")) {
        if (std::fgets(line, sizeof(line), file) == nullptr) {
            line[0] = '\0';
        }
        std::fclose(file);
    }
    line[std::strcspn(line, "\r\n")] = '\0';
    return line[0] != '\0' ? line : "?";
}

// "0-3 1804/1804/1804, 4-6 710/1478/2419, 7 1305/1305/3187": each cluster's cores with their clock now, the one the system
// allows now and the full one, in MHz.
std::string ClusterText() {
    std::string text;
    const uint32_t all = CoresOfClass(-1);
    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {
        const long long full = (all >> cpu & 1u) != 0 ? MaxFreqKhz(cpu) : -1;
        if (full <= 0) {
            continue;
        }
        uint32_t cluster = 1u << cpu;
        while (cpu + 1 < kMaxCpus && (all >> (cpu + 1) & 1u) != 0 && MaxFreqKhz(cpu + 1) == full) {
            cluster |= 1u << ++cpu;
        }
        char part[96];
        std::snprintf(part, sizeof(part), "%s%s %lld/%lld/%lld", text.empty() ? "" : ", ", CoreList(cluster).c_str(),
                      CpuFreqKhz(cpu, "scaling_cur_freq") / 1000, CpuFreqKhz(cpu, "scaling_max_freq") / 1000, full / 1000);
        text += part;
    }
    return text;
}

// Once a second, whatever was pinned (BASARA_CPU_PIN=0 and Sustained Performance too): which cores the phone leaves the
// game thread (cpu_core_state.h). A line at the start for comparison and one for every change, with all that tells the
// cases apart; the files are read for those lines only, but for the one clock limit.
void WatchCores(uint64_t workNanos, bool thirtyFps) {
    static CoreStates s_states;
    static CoreLook s_look;
    static uint64_t s_work = 0;
    static int64_t s_next = 0;
    static int s_lines = 0;
    static bool s_started = false;
    if (const int cpu = sched_getcpu(); cpu >= 0 && cpu < kMaxCpus) {
        s_look.onSlowest += g_coreClass[cpu] == 0;
        s_look.onMiddle += g_coreClass[cpu] == 1;
        s_look.onFastest += g_coreClass[cpu] == 2;
    }
    s_work += workNanos;
    const int64_t now = SteadyMs();
    if (now < s_next) {
        return;
    }
    const bool gap = now > s_next + 2000;  // the first look, or the game stood still (paused, the background)
    s_next = now + 1000;
    const CoreLook seen = s_look;
    const int frames = seen.onSlowest + seen.onMiddle + seen.onFastest;
    const double workMs = frames > 0 ? s_work / 1e6 / frames : 0.0;
    s_look = CoreLook();
    s_work = 0;
    cpu_set_t allowed;
    if ((gap && s_started) || sched_getaffinity(0, sizeof(allowed), &allowed) != 0) {
        return;
    }
    CoreLook look = seen;
    look.all = CoresOfClass(-1);
    look.fastest = CoresOfClass(2);
    look.slowest = CoresOfClass(0);
    look.allowed = CoreMask(allowed);
    look.widened = g_pinned && g_watch.wide();
    look.late = workMs > (thirtyFps ? 2.0 : 1.0) * kFrameTargetNanos / 1e6;
    if (look.late) {
        const uint32_t on = look.onFastest * 2 >= frames ? look.fastest
                            : look.onSlowest * 2 >= frames ? look.slowest
                                                           : look.all & ~look.fastest & ~look.slowest;
        const int cpu = on != 0 ? __builtin_ctz(on) : -1;
        const long long full = cpu >= 0 ? MaxFreqKhz(cpu) : -1;
        const long long limit = cpu >= 0 ? CpuFreqKhz(cpu, "scaling_max_freq") : -1;
        look.limitPercent = full > 0 && limit > 0 ? static_cast<int>(limit * 100 / full) : -1;
    }
    const bool first = !s_started;
    s_started = true;
    const CoreState state = JudgeCores(look);
    const bool changed = s_states.Look(state, now);
    // Late to begin with; after that as long as 60 pictures a second would be too much for them, or it came and went.
    if (state == CoreState::LittleOnly && s_states.state() == state &&
        (look.late || (LittleCoresHold() && workMs > kFrameTargetNanos / 1e6))) {
        g_littleHold.Seen(now);
        s_littleSeen.store(true, std::memory_order_relaxed);
    }
    if (!first && (!changed || (++s_lines > 40 && s_lines % 10 != 0))) {
        return;
    }
    std::string text = first ? "at the start" : CoreStateName(s_states.state());
    if (changed && s_states.before() != CoreState::Normal) {
        text += std::string(", after ") + std::to_string(s_states.beforeMs() / 1000) + " s " + CoreStateName(s_states.before());
    }
    char battery[32] = "";
    if (!first) {  // its first sample looks for the phone's thermal sensors: not at the start
        std::snprintf(battery, sizeof(battery), ", battery %.1f C", SampleSystemStats().batteryTempC);
    }
    RT_LOGF(RT_TAG_RUNTIME, "cpu boost: cores %s: allowed %s of %s (group %s, online %s), %d/%d/%d frames on "
            "fastest/middle/slowest, work %.1f ms a frame, MHz now/allowed/full %s%s%s\n", text.c_str(),
            CoreList(look.allowed).c_str(), CoreList(look.all).c_str(), FirstLine("/proc/self/cpuset").c_str(),
            FirstLine("/sys/devices/system/cpu/online").c_str(), look.onFastest, look.onMiddle, look.onSlowest, workMs,
            ClusterText().c_str(), battery, g_pinned ? "" : ", not pinned");
}

void SampleCore() {
    const int cpu = sched_getcpu();
    if (cpu >= 0 && cpu < kMaxCpus && g_coreClass[cpu] >= 0) {
        ++g_coreFrames[g_coreClass[cpu]];
    }
    if (++g_coreSamples < 600) {
        return;
    }
    const double n = static_cast<double>(g_coreFrames[0] + g_coreFrames[1] + g_coreFrames[2]);
    if (n > 0) {
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread frames on fastest/middle/slowest cores %.0f/%.0f/%.0f%%\n",
                g_coreFrames[2] * 100.0 / n, g_coreFrames[1] * 100.0 / n, g_coreFrames[0] * 100.0 / n);
    }
    g_coreFrames[0] = g_coreFrames[1] = g_coreFrames[2] = 0;
    g_coreSamples = 0;
}

} // namespace

void SetEnabled(bool enabled) {
    g_request.store(enabled ? 1 : 0, std::memory_order_release);
}

void ReportFrameWork(uint64_t workNanos, bool thirtyFps) {
    static bool s_started = false;
    static bool s_active = false;
    if (!s_started) {
        s_started = true;
        Thermal::Start();
        ClassifyCores();
        // Above the app's other threads (nice -10, within what Android leaves an app): helper and
        // background threads no longer preempt it inside a frame. Core and clock stay the system's.
        // BASARA_GAME_NICE sets another value or none (GameNice).
        int priority = 0;
        if (!GameNice(&priority)) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority not set (BASARA_GAME_NICE=%s)\n",
                    std::getenv("BASARA_GAME_NICE"));
        } else if (setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), priority) == 0) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority %d\n", priority);
        } else {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority %d refused (%s)\n", priority,
                    std::strerror(errno));
        }
        if (!Enabled()) {
            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: off (BASARA_CPU_BOOST=0)\n");
        } else {
            if (PinEnabled()) {
                PinToFastestCores();
            } else {
                RT_LOGF(RT_TAG_RUNTIME, "cpu boost: cores left to the scheduler (BASARA_CPU_PIN=0)\n");
            }
            CreateHintSession();
            s_active = true;
        }
    }
    const int request = g_request.exchange(-1, std::memory_order_acq_rel);
    if (request == 0 && s_active) {
        Unboost();
        s_active = false;
    } else if (request == 1 && !s_active) {
        if (PinEnabled()) {
            PinToFastestCores();
        }
        if (g_manager != nullptr) {
            UpdateHintThreads();
        } else {
            CreateHintSession();
        }
        s_active = true;
        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: on again (Sustained Performance off)\n");
    }
    if (s_active) {
        KeepPinned();
    }
    if (s_active) {
        FollowSceneRate(thirtyFps);
    }
    if (s_active && g_session != nullptr && workNanos > 0) {
        g_report(g_session, static_cast<int64_t>(workNanos));
    }
    SampleCore();
    WatchCores(workNanos, thirtyFps);
    FollowLittleHold();
}
#else
void SetEnabled(bool) {}
void ReportFrameWork(uint64_t, bool) { FollowLittleHold(); }
#endif

} // namespace CpuBoost
