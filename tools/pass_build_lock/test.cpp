// aurora/lib/vulkan/pass_build_lock.hpp with threads that act as a phone's: up to four that build pipelines one after the other,
// and one that draws pictures, some of whose render passes are new to the driver.
//   clang++ -std=c++20 -O1 -pthread [-fsanitize=thread] -I ../../aurora/lib/vulkan test.cpp -o test && ./test
// Checked: the driver is never entered by two at once; with NewKinds a picture waits for the build that runs and for no other, however
// many new passes it has and however many threads build; nothing hangs (the program ends); builds go on; what Report says adds up. As109 is printed beside it.
#include "pass_build_lock.hpp"

#include <cstdio>
#include <cstdlib>
#include <random>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;
using Ms = std::chrono::milliseconds;

struct Driver {  // the compiler that only one thread may be in
  std::atomic<int> inside{0};
  std::atomic<int> twice{0};
  void Compile(Ms time) {
    if (inside.fetch_add(1) != 0) twice.fetch_add(1);
    std::this_thread::sleep_for(time);
    inside.fetch_sub(1);
  }
};

void Draw(std::chrono::microseconds time) {  // the draws between a pass's begin and end: work, not sleep
  for (const auto until = Clock::now() + time; Clock::now() < until;) {
  }
}

struct Result {
  double worstMs = 0, allMs = 0;
  int builds = 0, twice = 0;
  uint32_t reported = 0;
};

Result Run(PassBuildLock::Mode mode, int pictures, int every, int newPasses, Ms build, Ms gap, unsigned seed,
           std::chrono::microseconds draws, unsigned threads = 2) {
  PassBuildLock lock;
  lock.mode = mode;
  Driver driver;
  Result out;
  std::atomic<bool> stop{false};
  std::atomic<int> builds{0};
  std::vector<std::thread> workers;
  for (unsigned w = 0; w < threads; ++w) {
    workers.emplace_back([&, w] {
      std::mt19937 rng(seed + w);
      while (!stop.load()) {
        {
          const auto held = lock.Short();  // the shader modules
          driver.Compile(Ms(0));
        }
        {
          const auto held = lock.Build();
          driver.Compile(build);
        }
        builds.fetch_add(1);
        std::this_thread::sleep_for(gap + std::chrono::microseconds(rng() % 300));
      }
    });
  }
  uint64_t number = 100;
  for (int p = 0; p < pictures; ++p) {
    const auto from = Clock::now();
    const int fresh = p % every == every - 1 ? newPasses : 0;
    for (int i = 0; i < 12 + fresh; ++i) {
      const uint64_t kind = i < 12 ? static_cast<uint64_t>(i) : ++number;
      for (const uint64_t part : {uint64_t{1} << 32, uint64_t{2} << 32}) {  // its begin and its end
        auto held = lock.Pass(kind | part);
        if (held.owns_lock()) driver.Compile(Ms(0));
        lock.Done(kind | part, held);
        if (held.owns_lock()) held.unlock();
        Draw(draws);
      }
    }
    if (p != 0) {  // the first has all twelve of its passes new
      const double ms = std::chrono::duration<double, std::milli>(Clock::now() - from).count();
      out.worstMs = std::max(out.worstMs, ms);
      out.allMs += ms;
    }
    std::this_thread::sleep_for(Ms(5));
  }
  stop.store(true);
  for (auto& w : workers) w.join();
  out.builds = builds.load();
  out.twice = driver.twice.load();
  return out;
}

int main(int argc, char** argv) {
  const int scale = argc > 1 ? std::atoi(argv[1]) : 1;
  int bad = 0;
  const auto check = [&](bool ok, const std::string& what) {
    std::printf("%s  %s\n", ok ? "ok " : "BAD", what.c_str());
    bad += ok ? 0 : 1;
  };
  // Builds of 60 ms; ten new passes in a picture, whose own work is 44 parts of 0.5 ms.
  constexpr Ms kBuild{60};
  for (const unsigned threads : {1u, 2u, 4u}) {
    for (const auto [mode, name] : {std::pair{PassBuildLock::Mode::As109, "as 1.0.9"}, std::pair{PassBuildLock::Mode::NewKinds, "builds give way"},
                                    std::pair{PassBuildLock::Mode::EveryPass, "every pass"}}) {
      const Result r = Run(mode, 60 * scale, 20, 10, kBuild, Ms(0), 7, std::chrono::microseconds(500), threads);
      std::printf("%u threads, %-16s worst picture %4.0f ms, %d builds\n", threads, name, r.worstMs, r.builds);
      const std::string who = std::string(name) + ", " + std::to_string(threads) + " threads";
      check(r.twice == 0, who + ": nobody beside a build");
      check(r.builds > 5, who + ": builds go on");
      if (mode == PassBuildLock::Mode::NewKinds) check(r.worstMs < 22.0 + 1.6 * kBuild.count(), who + ": a picture waits for one build");
    }
  }
  for (unsigned seed = 0; seed < 6u * static_cast<unsigned>(scale); ++seed) {
    const Result r = Run(PassBuildLock::Mode::NewKinds, 80, 3, 4, Ms(1), Ms(0), seed, std::chrono::microseconds(20), 1 + seed % 4);
    if (r.twice != 0) check(false, "short builds, seed " + std::to_string(seed));
  }
  check(true, "short builds, many new passes: ended");
  {
    const Result r = Run(PassBuildLock::Mode::Never, 40, 2, 10, Ms(3), Ms(0), 1, std::chrono::microseconds(0));
    check(r.worstMs < 15.0, "never: no picture waits");
  }
  {
    using Mode = PassBuildLock::Mode;
    const auto version = [](uint32_t major, uint32_t minor, uint32_t patch) { return major << 22 | minor << 12 | patch; };
    const char* rogue = "PowerVR Rogue GE8320";
    const char* bxm = "PowerVR B-Series BXM-8-256";
    check(PassBuildLock::Default(version(1, 1, 170), rogue) == Mode::NewKinds, "TECNO BG7 (Rogue, 1.1.170): its new passes wait");
    check(PassBuildLock::Default(version(1, 1, 131), rogue) == Mode::Never, "OPPO A16, A54 (Rogue, 1.1.131): free");
    check(PassBuildLock::Default(version(1, 1, 169), rogue) == Mode::Never && PassBuildLock::Default(version(1, 1, 171), rogue) == Mode::Never &&
              PassBuildLock::Default(version(1, 3, 170), rogue) == Mode::Never, "no other version of it");
    check(PassBuildLock::Default(version(1, 1, 170), bxm) == Mode::Never && PassBuildLock::Default(version(1, 3, 303), bxm) == Mode::Never,
          "B-Series: free");
    check(PassBuildLock::FromWord("0") == Mode::Never && PassBuildLock::FromWord("109") == Mode::As109 &&
              PassBuildLock::FromWord("all") == Mode::EveryPass && PassBuildLock::FromWord("1") == Mode::NewKinds, "the words");
  }
  {
    PassBuildLock lock;  // the crash guard's switch: free at first, and from then on every pass is new once and waits
    lock.mode = PassBuildLock::Mode::Never;
    check(!lock.Pass(1).owns_lock(), "free: no lock");
    lock.mode = PassBuildLock::Mode::NewKinds;
    {
      const auto held = lock.Pass(1);
      check(held.owns_lock(), "switched on: the same pass waits, it was never noted as finished");
      lock.Done(1, held);
    }
    check(!lock.Pass(1).owns_lock(), "... and only once");
  }
  {
    PassBuildLock lock;  // a pass that needs the lock again and again can't stop the builds for good
    std::atomic<bool> stop{false};
    std::thread pass([&] {
      for (uint64_t k = 0; !stop.load(); ++k) {
        {
          const auto held = lock.Pass(k);
          lock.Done(k, held);
        }
        std::this_thread::sleep_for(Ms(2));
      }
    });
    std::atomic<int> builds{0};
    std::vector<std::thread> workers;
    for (int w = 0; w < 4; ++w) {
      workers.emplace_back([&] {
        while (!stop.load()) {
          const auto held = lock.Build();
          std::this_thread::sleep_for(Ms(5));
          builds.fetch_add(1);
        }
      });
    }
    std::this_thread::sleep_for(std::chrono::seconds(3));
    stop.store(true);
    pass.join();
    for (auto& w : workers) w.join();
    std::printf("new passes without end: %d builds in 3 s (one every 250 ms)\n", builds.load());
    check(builds.load() >= 8 && builds.load() <= 18, "builds go on even then, one at a time");
    PassBuildLock::Waits w;
    check(!lock.Report(w), "no report before ten seconds are over");
  }
  {
    PassBuildLock lock;
    for (int i = 0; i < 3; ++i) {
      std::atomic<bool> in{false};
      std::thread build([&] {
        const auto held = lock.Build();
        in.store(true);
        std::this_thread::sleep_for(Ms(30));
      });
      while (!in.load()) std::this_thread::yield();
      const auto held = lock.Pass(static_cast<uint64_t>(i));
      lock.Done(static_cast<uint64_t>(i), held);
      build.join();
    }
    std::this_thread::sleep_for(PassBuildLock::kWindow);
    PassBuildLock::Waits w;
    const bool said = lock.Report(w);
    std::printf("report: %u waits, longest %u ms, %u ms in all\n", w.count, w.longestMs, w.totalMs);
    check(said && w.count == 3 && w.longestMs >= 20 && w.totalMs >= 60 && w.totalMs <= 3 * w.longestMs && w.newKinds == 3, "three waits, reported once");
    check(!lock.Report(w), "and not twice");
  }
  std::printf("%s\n", bad == 0 ? "ALL OK" : "FAILED");
  return bad == 0 ? 0 : 1;
}
