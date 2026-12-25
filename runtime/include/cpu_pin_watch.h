#pragma once

// The game thread pinned to the fastest cores, when the phone closes those cores. A POCO F4 (one prime core) that got
// hot (battery about 45.7 C) took its prime core away for 40 to 80 seconds at a time. The affinity mask stays as it
// was set, so nothing looks wrong, but the kernel then runs the thread on any core, there a little one: 45 ms a frame
// instead of 14, 16 fps instead of 60, until the core came back.
// This decides, once a frame, when to allow the next fastest cores as well and when to try the fastest ones alone
// again. Only the decision: cpu_boost.cpp sets the masks. No system calls, so it runs in a test on a PC.

#include <algorithm>
#include <cstdint>

namespace CpuBoost {

class PinWatch {
public:
    enum class Step { Keep, Widen, Narrow };

    static constexpr int kOffFrames = 20;      // in a row off the pinned cores: they are closed, not a passing move
    static constexpr int kProbeFrames = 3;     // the same while trying them again: little time on a little core
    static constexpr int kSettledFrames = 60;  // on them again for so long: open, the next wait starts short
    static constexpr int64_t kFirstWaitMs = 10'000, kLongestWaitMs = 40'000;

    // onPinned: this frame ran on one of the cores the thread is pinned to.
    Step Frame(bool onPinned, int64_t nowMs) {
        if (wide_) {
            if (nowMs < retryAt_) {
                return Step::Keep;
            }
            wide_ = false;
            probing_ = true;
            off_ = on_ = 0;
            return Step::Narrow;
        }
        if (onPinned) {
            off_ = 0;
            if (probing_ && ++on_ >= kSettledFrames) {
                probing_ = false;
                wait_ = kFirstWaitMs;
            }
            return Step::Keep;
        }
        on_ = 0;
        if (++off_ < (probing_ ? kProbeFrames : kOffFrames)) {
            return Step::Keep;
        }
        Closed(nowMs);
        return Step::Widen;
    }

    // The cores are closed: seen by Frame, or by the caller right after it set the fastest ones alone again.
    void Closed(int64_t nowMs) {
        if (probing_) {
            wait_ = std::min(wait_ * 2, kLongestWaitMs);
        }
        wide_ = true;
        probing_ = false;
        off_ = 0;
        retryAt_ = nowMs + wait_;
    }

    // Off them for another reason than closed cores (Android had reset the mask): counted from the start.
    void Repinned() {
        wide_ = probing_ = false;
        off_ = on_ = 0;
    }

    bool wide() const { return wide_; }
    bool settled() const { return !wide_ && !probing_; }  // on the pinned cores, and not only trying them

private:
    bool wide_ = false, probing_ = false;
    int off_ = 0, on_ = 0;
    int64_t wait_ = kFirstWaitMs, retryAt_ = 0;
};

} // namespace CpuBoost
