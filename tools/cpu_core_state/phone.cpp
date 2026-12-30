// A pretended phone under the real runtime/src/cpu_boost.cpp: eight cores as in a POCO F4, a system that takes cores away
// or holds their clock down, and a clock of its own, so that a minute passes in no time. One case a run; run.sh reads the
// log lines. The kernel's answers are the ones Linux gives: a mask without one open core is refused (EINVAL), a cpuset cut
// down puts every thread on what is left, and once it is whole again the mask set last counts (msm kernels, Linux 6.2) or
// everything is allowed (others).
#include "cpu_boost.h"
#include "cpu_core_state.h"
#include "det_clock.h"
#include "system_stats.h"
#include "thermal.h"

#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <sched.h>
#include <string>
#include <sys/types.h>

void TestLog(const char* format, ...) {  // tools/coop_save_return/stub/runtime_log.h
    va_list args;
    va_start(args, format);
    std::vfprintf(stderr, format, args);
    va_end(args);
}
namespace Thermal { void Start() {} }
namespace DetClock::detail { bool g_enabled = false; }
SystemStats SampleSystemStats() { SystemStats s; s.batteryTempC = 45.7f; return s; }

namespace {
constexpr long long kFull[8] = {1804800, 1804800, 1804800, 1804800, 2419200, 2419200, 2419200, 3187200};
long long g_limit[8] = {1804800, 1804800, 1804800, 1804800, 2419200, 2419200, 2419200, 3187200};
uint32_t g_cpuset = 0xFF, g_closed = 0, g_asked = 0xFF, g_allowed = 0xFF;
bool g_restores = true;
int64_t g_ms = 1000000;

uint32_t Bits(const cpu_set_t* set) {
    uint32_t mask = 0;
    for (int cpu = 0; cpu < 32; ++cpu) mask |= CPU_ISSET(cpu, set) ? 1u << cpu : 0;
    return mask;
}

void Cpuset(uint32_t mask) {
    g_cpuset = mask;
    g_allowed = g_restores && (g_asked & ~mask) == 0 ? g_asked : mask;
}

int Core() {
    const uint32_t open = g_allowed & ~g_closed;
    return open != 0 ? 31 - __builtin_clz(open) : 1;  // the fastest one open to it, else the kernel's own choice
}

void Frames(double seconds, double frameMs, double workMs, bool thirtyFps = false) {
    for (double t = 0.0; t < seconds * 1000.0; t += frameMs) {
        g_ms += static_cast<int64_t>(frameMs);
        CpuBoost::ReportFrameWork(static_cast<uint64_t>(workMs * 1e6), thirtyFps);
    }
}

// What the frame rate and the resolution ask every frame (LittleCoresHold).
void Hold(const char* when, bool want) {
    const bool on = CpuBoost::LittleCoresHold();
    std::fprintf(stderr, "%s %s: the game %s\n", on == want ? "hold" : "WRONG hold", when, on ? "eases off" : "is left alone");
}

FILE* Text(const std::string& text) {
    static char s_text[64];
    std::snprintf(s_text, sizeof(s_text), "%s", text.c_str());
    return fmemopen(s_text, std::strlen(s_text), "r");
}
} // namespace

extern "C" {
FILE* __real_fopen(const char* path, const char* mode);
FILE* __wrap_fopen(const char* path, const char* mode) {
    int cpu = 0;
    char name[64];
    if (std::sscanf(path, "/sys/devices/system/cpu/cpu%d/cpufreq/%63s", &cpu, name) == 2) {
        if (cpu > 7) return nullptr;
        return Text(std::to_string(std::strcmp(name, "cpuinfo_max_freq") == 0 ? kFull[cpu] : g_limit[cpu]) + "\n");
    }
    if (std::strcmp(path, "/sys/devices/system/cpu/online") == 0) return Text("0-7\n");
    if (std::strcmp(path, "/proc/self/cpuset") == 0) return Text("/top-app\n");
    return __real_fopen(path, mode);
}
int __wrap_sched_getcpu() { return Core(); }
int __wrap_sched_setaffinity(pid_t, size_t, const cpu_set_t* set) {
    const uint32_t mask = Bits(set) & g_cpuset;
    if ((mask & ~g_closed) == 0) { errno = EINVAL; return -1; }
    g_asked = Bits(set);
    g_allowed = mask;
    return 0;
}
int __wrap_sched_getaffinity(pid_t, size_t size, cpu_set_t* set) {
    std::memset(set, 0, size);
    for (int cpu = 0; cpu < 8; ++cpu) if (g_allowed >> cpu & 1u) CPU_SET(cpu, set);
    return 0;
}
int __wrap_clock_gettime(clockid_t, timespec* t) {
    t->tv_sec = g_ms / 1000;
    t->tv_nsec = g_ms % 1000 * 1000000;
    return 0;
}
}

int main(int argc, char** argv) {
    const std::string which = argc > 1 ? argv[1] : "";
    const auto core = [](const char* when) { std::fprintf(stderr, "core %s: %d\n", when, Core()); };
    if (which == "logic") {
        using namespace CpuBoost;
        const auto list = [](uint32_t mask, const char* want) {
            if (CoreList(mask) != want) std::fprintf(stderr, "WRONG %s, not %s\n", CoreList(mask).c_str(), want);
        };
        list(0x0F, "0-3"); list(0xF0, "4-7"); list(0x80, "7"); list(0, "-"); list(0x8F, "0-3,7"); list(~0u, "0-31"); list(1u << 31, "31");
        CoreLook one;
        one.all = one.fastest = one.slowest = one.allowed = 0xFF;
        one.onSlowest = 60;
        one.late = true;
        if (JudgeCores(one) != CoreState::Normal) std::fprintf(stderr, "WRONG a phone with one kind of core\n");
        std::fprintf(stderr, "logic done\n");
        return 0;
    }
    g_restores = which != "forgets";
    Frames(5, 16, 14);
    core("before");
    if (which == "f4" || which == "forgets" || which == "pin0" || which == "off") {
        Hold("before", false);
        Cpuset(0x0F);
        Frames(3.5, 60, 48);
        Hold("after three seconds", true);
        Frames(56.5, 60, 48);
        core("in the fall");
        Cpuset(0xFF);
        Frames(5, 16, 14);
        if (which == "f4") {
            Frames(53, 33, 14);
            Hold("58 s after they came back", true);
            Frames(4, 33, 14);
            Hold("62 s after they came back", false);
            Cpuset(0x0F);  // the next fall, forty seconds long, then another before the minute is over
            Frames(40, 60, 48);
            Cpuset(0xFF);
            Frames(30, 33, 14);
            Cpuset(0x0F);
            Frames(40, 60, 48);
            Cpuset(0xFF);
            Frames(59, 33, 14);
            Hold("a minute after the third fall", true);
            Frames(3, 33, 14);
            Hold("and a little later", false);
        }
    } else if (which == "longpause") {  // paused or in the background in the fall, for five minutes
        Cpuset(0x0F);
        Frames(20, 60, 48);
        Hold("in the fall", true);
        g_ms += 300000;
        Hold("after the pause, before any frame", false);
        Cpuset(0xFF);
        Frames(5, 16, 14);
        Hold("playing again", false);
    } else if (which == "shortpause") {  // ten seconds, and the cores are back after it
        Cpuset(0x0F);
        Frames(20, 60, 48);
        g_ms += 10000;
        Cpuset(0xFF);
        Frames(47, 33, 14);
        Hold("within the minute", true);
        Frames(6, 33, 14);
        Hold("after it", false);
    } else if (which == "noframes") {  // no picture is shown any more, so nothing looks: the clock ends it
        Cpuset(0x0F);
        Frames(20, 60, 48);
        g_ms += 59000;
        Hold("59 s later", true);
        g_ms += 1100;
        Hold("60 s later", false);
    } else if (which == "stays") {  // the cores never come back, but the scene gets light enough for 60 on them
        Cpuset(0x0F);
        Frames(120, 60, 48);
        Hold("late", true);
        Frames(30, 33, 20);
        Hold("still too much for 60", true);
        Frames(62, 33, 12);
        Hold("light for a minute", false);
        Frames(30, 60, 48);
        Hold("late again", true);
    } else if (which == "light") {  // only the little ones, and they do
        Cpuset(0x0F);
        Frames(120, 16, 12);
        Hold("in time on them", false);
        Frames(60, 33, 25, true);
        Hold("a scene of 30 pictures, in time", false);
    } else if (which == "session") {  // LAN and co-op: every device steps the game alike
        DetClock::detail::g_enabled = true;
        Cpuset(0x0F);
        Frames(60, 60, 48);
        Hold("in a session", false);
    } else if (which == "leftalone") {
        Cpuset(0x0F);
        Frames(60, 60, 48);
        Hold("switched off", false);
    } else if (which == "test") {  // BASARA_LITTLE_CORES=20:30
        Hold("at 5 s", false);
        Frames(20, 16, 14);
        Hold("at 25 s", true);
        Frames(80, 33, 14);
        Hold("at 105 s", true);
        Frames(8, 33, 14);
        Hold("at 113 s", false);
    } else if (which == "prime") {
        g_closed = 0x80;
        Frames(60, 18, 16);
        core("in the fall");
        g_closed = 0;
        Frames(45, 16, 14);
    } else if (which == "silent") {  // the fast cores closed without a word: the mask of all is still there
        g_closed = 0xF0;
        g_allowed = g_asked = 0xFF;
        Frames(60, 60, 48);
        core("in the fall");
        g_closed = 0;
        Frames(5, 16, 14);
    } else if (which == "slowed") {
        g_limit[7] = 1305600;
        Frames(60, 36, 34);
        core("in the fall");
        g_limit[7] = kFull[7];
        Frames(5, 16, 14);
    } else if (which == "cut6") {  // only the prime core taken out of the group
        Cpuset(0x7F);
        Frames(60, 18, 16);
        core("in the fall");
        Cpuset(0xFF);
        Frames(45, 16, 14);
    } else if (which == "away") {  // the app in the background for a minute, a frame or two around it
        Cpuset(0x0F);
        Frames(0.1, 50, 14);
        g_ms += 60000;
        Frames(0.1, 50, 14);
        Cpuset(0xFF);
        Frames(5, 16, 14);
    }
    if (which == "prime" || which == "silent" || which == "slowed" || which == "cut6" || which == "away") Hold("in this case", false);
    core("at the end");
    return 0;
}
