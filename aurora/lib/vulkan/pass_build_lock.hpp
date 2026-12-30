#pragma once

// The one lock for what a PowerVR driver compiles (vk_webgpu.cpp). Its compiler is not safe from two threads: pipelines are
// built one at a time, and a render pass of a kind the driver has not finished before, for which it compiles inside
// vkCmdBeginRenderPass and vkCmdEndRenderPass, never beside a build (a TECNO BG7, GE8320, crashed there at nearly every
// start of 1.0.8.1). The picture stands still while such a pass waits, and on a GE8320 a build takes 200 to 300 ms and the
// first start after an install builds for eight to ten minutes. 1.0.9 let every new framebuffer wait for a build of its
// own, at its begin and at its end. So here a build does not start while a pass waits, nor for a moment after a new pass:
// the picture's other new passes then find the lock free, and a picture waits for the one build that runs already. A phone
// has four threads that build; one that stood at the lock before the pass came looks again once it has it, and gives it back.
// Only the driver that is known to crash waits by default (Default): an OPPO A16 (GE8320, Vulkan 1.1.131) plays smoothly without
// it, and none of 78 logs from other PowerVR drivers without the lock has a crash in a pass. A phone whose compiler crashes all
// the same takes the lock from its next start on (pipeline_cache.cpp, open_pipeline_build_guard).
// No Vulkan in this file: tools/pass_build_lock tests it with threads.

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <string_view>
#include <thread>
#include <unordered_set>

class PassBuildLock {
public:
  enum class Mode : uint8_t {
    Never,      // passes take no lock: 1.0.8.1, with its crash
    NewKinds,   // a pass of a new kind; builds give way to it
    EveryPass,  // all of them; builds give way
    As109,      // a pass of a new kind; builds give way to nobody
  };
  using Clock = std::chrono::steady_clock;
  static constexpr std::chrono::milliseconds kHold{100};      // no build starts for so long after a new pass
  static constexpr std::chrono::milliseconds kMostHeld{250};  // held back for so long in all, one of the builds goes on
  static constexpr std::chrono::seconds kWindow{10};

  struct Waits {
    uint32_t count = 0, longestMs = 0, totalMs = 0;
    uint32_t newKinds = 0;  // passes at the lock since the last report, those that found it free too
  };

  // Changed once at most after the device is made, by the crash guard, before the workers build.
  std::atomic<Mode> mode{Mode::NewKinds};

  // The mode of a PowerVR driver nobody has said anything about: free, but for the TECNO BG7's.
  static Mode Default(uint32_t vulkanVersion, std::string_view gpu) {
    constexpr uint32_t kCrashed = 1u << 22 | 1u << 12 | 170u;  // VK_MAKE_API_VERSION(0, 1, 1, 170)
    return vulkanVersion == kCrashed && gpu.find("Rogue") != std::string_view::npos ? Mode::NewKinds : Mode::Never;
  }
  // AURORA_VK_PASS_LOCK: 0, 109 or all; any other word is the lock of 1.1.0.
  static Mode FromWord(std::string_view word) {
    return word == "0" ? Mode::Never : word == "109" ? Mode::As109 : word == "all" ? Mode::EveryPass : Mode::NewKinds;
  }

  // For a pass, at its begin or its end: the lock, or none when the driver has finished this kind before.
  [[nodiscard]] std::unique_lock<std::mutex> Pass(uint64_t kind) {
    std::unique_lock lock(mutex_, std::defer_lock);
    const Mode now = mode.load(std::memory_order_relaxed);
    if (now == Mode::Never) {
      return lock;
    }
    if (now != Mode::EveryPass) {
      std::lock_guard guard(kindsMutex_);
      if (kinds_.contains(kind)) {
        return lock;
      }
    }
    newKinds_.fetch_add(1, std::memory_order_relaxed);
    if (lock.try_lock()) {
      Hold();
      return lock;
    }
    const auto from = Clock::now();
    waiting_.fetch_add(1);
    lock.lock();
    Hold();
    waiting_.fetch_sub(1);
    const auto to = Clock::now();
    Note(static_cast<uint32_t>(std::chrono::duration_cast<std::chrono::milliseconds>(to - from).count()), to);
    return lock;
  }

  // After the pass's call, with what Pass returned: this kind is known from now on.
  void Done(uint64_t kind, const std::unique_lock<std::mutex>& lock) {
    if (lock.owns_lock() && mode != Mode::EveryPass) {
      std::lock_guard guard(kindsMutex_);
      kinds_.insert(kind);
    }
    if (lock.owns_lock()) {
      Hold();
    }
  }

  // For a build, and for anything else that takes the driver a while.
  [[nodiscard]] std::unique_lock<std::mutex> Build() {
    std::unique_lock lock(mutex_, std::defer_lock);
    while (true) {
      while (HeldBack()) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
      }
      lock.lock();
      if (!HeldBack()) {
        heldFrom_.store(kNever);
        return lock;
      }
      lock.unlock();  // a pass came while this stood at the lock
    }
  }

  // For what is over in a moment but must not run beside a build either (the shader modules): it gives way to nobody.
  [[nodiscard]] std::unique_lock<std::mutex> Short() { return std::unique_lock(mutex_); }

  // The waits of the last ten seconds, once those are over; false when there were none.
  bool Report(Waits& out) {
    if (!noted_.load(std::memory_order_relaxed)) {
      return false;
    }
    std::lock_guard guard(waitsMutex_);
    if (waits_.count == 0 || Clock::now() - since_ < kWindow) {
      return false;
    }
    out = waits_;
    out.newKinds = newKinds_.exchange(0, std::memory_order_relaxed);
    waits_ = {};
    noted_.store(false, std::memory_order_relaxed);
    return true;
  }

private:
  static constexpr Clock::rep kNever = Clock::time_point::min().time_since_epoch().count();

  void Hold() {
    if (mode != Mode::As109) {
      holdUntil_.store((Clock::now() + kHold).time_since_epoch().count());
    }
  }

  // Whether a build has to wait now. The time counts for all of them together, from the first that was held back since the
  // last build began: however many new passes come, one build goes on every kMostHeld.
  bool HeldBack() {
    if (mode == Mode::Never || mode == Mode::As109) {
      return false;
    }
    const auto now = Clock::now().time_since_epoch().count();
    if (waiting_.load() == 0 && now >= holdUntil_.load()) {
      return false;
    }
    Clock::rep from = kNever;
    if (heldFrom_.compare_exchange_strong(from, now)) {
      return true;
    }
    return now - from < std::chrono::duration_cast<Clock::duration>(kMostHeld).count();
  }

  void Note(uint32_t ms, Clock::time_point now) {
    std::lock_guard guard(waitsMutex_);
    if (waits_.count++ == 0) {
      since_ = now;
    }
    waits_.longestMs = std::max(waits_.longestMs, ms);
    waits_.totalMs += ms;
    noted_.store(true, std::memory_order_relaxed);
  }

  std::mutex mutex_, kindsMutex_, waitsMutex_;
  std::unordered_set<uint64_t> kinds_;
  std::atomic<int> waiting_{0};
  std::atomic<Clock::rep> holdUntil_{kNever}, heldFrom_{kNever};
  std::atomic<uint32_t> newKinds_{0};
  std::atomic<bool> noted_{false};
  Waits waits_;
  Clock::time_point since_{};
};
