#pragma once

// Which cores a phone leaves the game thread, looked at once a second, so that one log tells the cases apart. A POCO F4
// (HyperOS) that got hot fell from 60 to 15 fps for 50 to 80 seconds, seven times in 24 minutes, and its log showed
// only that the thread ran on little cores: the prime core closed, the middle ones too, or a mask of ours in the way?
// (It was the second: the system took the fast cores away from the whole app, where no mask of an app reaches.)
// Only the decision: cpu_boost.cpp reads the phone and writes the lines. No system calls, so it runs in a test on a PC
// (tools/cpu_core_state).

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <string>

namespace CpuBoost {

enum class CoreState {
    Normal,
    FastestGone,  // the fastest cores are closed, it may run on the ones in between
    LittleOnly,   // the system leaves the app nothing but the slowest cores: no mask of ours changes that
    OnLittle,     // faster ones are allowed, it runs on the slowest all the same and comes late: closed without saying so
    Slowed,       // on its cores, but the system holds their clock down, and it comes late
};

inline const char* CoreStateName(CoreState state) {
    switch (state) {
    case CoreState::Normal: return "normal";
    case CoreState::FastestGone: return "fastest closed";
    case CoreState::LittleOnly: return "only the little ones left to the app";
    case CoreState::OnLittle: return "on the little ones although others are allowed";
    case CoreState::Slowed: return "slowed down";
    }
    return "?";
}

struct CoreLook {
    uint32_t all = 0, fastest = 0, slowest = 0;  // the phone's cores, a bit each
    uint32_t allowed = 0;                        // where the thread may run now (sched_getaffinity)
    bool widened = false;                        // PinWatch let go of the fastest ones
    int onSlowest = 0, onMiddle = 0, onFastest = 0;  // the frames since the last look
    bool late = false;                           // they took longer than a frame may
    int limitPercent = -1;                       // the clock the system allows its cores now, of their full one; -1 unknown
};

constexpr int kSlowedPercent = 70;

inline CoreState JudgeCores(const CoreLook& look) {
    const uint32_t faster = look.all & ~look.slowest;
    const int frames = look.onSlowest + look.onMiddle + look.onFastest;
    if (faster == 0 || look.allowed == 0 || frames == 0) {
        return CoreState::Normal;  // one kind of core, or nothing known
    }
    if ((look.allowed & faster) == 0) {
        return CoreState::LittleOnly;
    }
    if (look.late && look.onSlowest * 10 >= frames * 9) {
        return CoreState::OnLittle;
    }
    if (look.widened || (look.allowed & look.fastest) == 0) {
        return CoreState::FastestGone;
    }
    if (look.late && look.limitPercent >= 0 && look.limitPercent < kSlowedPercent) {
        return CoreState::Slowed;
    }
    return CoreState::Normal;
}

// Two looks in a row make a state: a move between cgroups or a loading scene passes within one.
class CoreStates {
public:
    bool Look(CoreState seen, int64_t nowMs) {
        if (seen == state_) {
            candidate_ = state_;
            return false;
        }
        if (seen != candidate_) {
            candidate_ = seen;
            candidateSince_ = nowMs;
            return false;
        }
        before_ = state_;
        beforeMs_ = candidateSince_ - since_;
        state_ = seen;
        since_ = candidateSince_;
        return true;
    }

    CoreState state() const { return state_; }
    CoreState before() const { return before_; }
    int64_t beforeMs() const { return beforeMs_; }  // how long the one before lasted

private:
    CoreState state_ = CoreState::Normal, before_ = CoreState::Normal, candidate_ = CoreState::Normal;
    int64_t since_ = 0, candidateSince_ = 0, beforeMs_ = 0;
};

// While the app has only the little cores and is late on them, the game draws at most 30 pictures a second (it then moves
// up to 4 steps a picture instead of 2: its full speed down to 15 a second) at no more than 80 % of the resolution. It is
// a lease, not a switch: a look that finds them so gives it another minute, and it runs out by the clock alone, whether
// or not anything looks again (a pause, the background, a loading screen, the end of a battle). An older rule went by the
// battery's heat, which never fell while the game ran, and stayed on until the app was closed.
constexpr int64_t kLittleHoldMs = 60000;

class LittleHold {
public:
    void Seen(int64_t nowMs) { until_.store(nowMs + kLittleHoldMs, std::memory_order_relaxed); }
    bool On(int64_t nowMs) const { return nowMs < until_.load(std::memory_order_relaxed); }

private:
    std::atomic<int64_t> until_{INT64_MIN};
};

// Cores as Linux writes them: "0-3", "4-6,7" is "4-7", "-" for none.
inline std::string CoreList(uint32_t mask) {
    std::string text;
    for (int cpu = 0; cpu < 32; ++cpu) {
        if ((mask >> cpu & 1u) == 0) {
            continue;
        }
        int last = cpu;
        while (last < 31 && (mask >> (last + 1) & 1u) != 0) {
            ++last;
        }
        char part[16];
        std::snprintf(part, sizeof(part), last > cpu ? "%s%d-%d" : "%s%d", text.empty() ? "" : ",", cpu, last);
        text += part;
        cpu = last;
    }
    return text.empty() ? "-" : text;
}

} // namespace CpuBoost
