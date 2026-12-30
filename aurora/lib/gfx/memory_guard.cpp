#include "memory_guard.hpp"

#include "pipeline_cache.hpp"
#include "texture.hpp"
#include "../gx/gx.hpp"
#include "../gx/gx_thread.hpp"
#include <aurora/gfx.h>
#include "../internal.hpp"
#include "../webgpu/gpu.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>

#if defined(_WIN32)
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <psapi.h>
#else
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>
#endif

namespace aurora::memory {
static Module Log("aurora::memory");

uint64_t device_ram_mb() noexcept {
  static const uint64_t s_mb = [] {
#if defined(_WIN32)
    MEMORYSTATUSEX status{};
    status.dwLength = sizeof(status);
    return GlobalMemoryStatusEx(&status) ? static_cast<uint64_t>(status.ullTotalPhys >> 20) : uint64_t{0};
#else
    const long pages = sysconf(_SC_PHYS_PAGES);
    const long size = sysconf(_SC_PAGESIZE);
    return pages > 0 && size > 0 ? (static_cast<uint64_t>(pages) * static_cast<uint64_t>(size)) >> 20 : uint64_t{0};
#endif
  }();
  return s_mb;
}

bool low_ram() noexcept {
  static const bool s_low = [] {
    if (const char* v = std::getenv("AURORA_LOW_RAM"); v != nullptr && *v != '\0') {
      return v[0] == '1';
    }
    const uint64_t mb = device_ram_mb();
    return mb != 0 && mb <= 4608;
  }();
  return s_low;
}

namespace {
std::atomic<int> g_trimRequest{0};
std::atomic<const char*> g_trimReason{nullptr};

void request_trim(int level, const char* reason) noexcept {
  int current = g_trimRequest.load(std::memory_order_relaxed);
  while (level > current) {
    if (g_trimRequest.compare_exchange_weak(current, level, std::memory_order_acq_rel)) {
      g_trimReason.store(reason, std::memory_order_release);
      break;
    }
  }
}

// What the GX thread owns, copied out for the log thread (sizes only; a torn pair is one line off).
struct Snapshot {
  std::atomic<uint64_t> contentBytes{0}, paletteBytes{0};
  std::atomic<uint32_t> contentEntries{0}, paletteEntries{0}, sourceEntries{0}, textureObjects{0};
  std::atomic<uint64_t> trims{0}, trimFreedBytes{0}, trimPipelines{0};
} g_snapshot;

void take_snapshot() noexcept {
  const gx::TextureCacheSizes sizes = gx::texture_cache_sizes();
  g_snapshot.contentBytes.store(sizes.contentBytes, std::memory_order_relaxed);
  g_snapshot.paletteBytes.store(sizes.paletteBytes, std::memory_order_relaxed);
  g_snapshot.contentEntries.store(static_cast<uint32_t>(sizes.contentEntries), std::memory_order_relaxed);
  g_snapshot.paletteEntries.store(static_cast<uint32_t>(sizes.paletteEntries), std::memory_order_relaxed);
  g_snapshot.sourceEntries.store(static_cast<uint32_t>(sizes.sourceEntries), std::memory_order_relaxed);
  g_snapshot.textureObjects.store(static_cast<uint32_t>(sizes.textureObjects), std::memory_order_relaxed);
}

void run_trim(int level, const char* reason) noexcept {
  const auto start = std::chrono::steady_clock::now();
  const size_t textures = gx::trim_texture_caches(level);
  // The replacement cache through its own Reload Textures (texture_replacement.cpp belongs to the mods work):
  // every replacement dropped at the next draw and loaded again from disk when drawn. Out of memory only.
  const bool replacements = level >= 2 && aurora_reload_textures(nullptr);
  const uint32_t pipelines = gfx::trim_pipelines(level, low_ram());
  const uint64_t staging = webgpu::vulkan_trim_memory(level >= 2 ? 2 : 1);
  const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
  g_snapshot.trims.fetch_add(1, std::memory_order_relaxed);
  g_snapshot.trimFreedBytes.fetch_add(textures + staging, std::memory_order_relaxed);
  g_snapshot.trimPipelines.fetch_add(pipelines, std::memory_order_relaxed);
  Log.info("memory: trim {} ({}): texture caches let go of {} MiB, {} idle pipelines, idle staging {} MiB{}, in "
           "{:.1f} ms{}",
           level, reason != nullptr ? reason : "asked", textures >> 20, pipelines, staging >> 20,
           replacements ? ", replacements dropped (reloaded when drawn)" : "", ms,
           level >= 3 ? "; cached textures are decoded and uploaded again" : "");
  take_snapshot();
}

// --- the memory log thread ---

struct ProcessMemory {
  bool valid = false;
  uint64_t pssKb = 0, pssAnonKb = 0, pssFileKb = 0, rssKb = 0, swapKb = 0, gpuMappedKb = 0;
  uint64_t availableKb = 0, totalKb = 0;
};

#if !defined(_WIN32)
// The kB value after `key` in a /proc file's "Key:   123 kB" lines, for each key asked for.
void read_kb_fields(const char* path, const char* const* keys, uint64_t* const* out, size_t count) {
  std::FILE* f = std::fopen(path, "re");
  if (f == nullptr) {
    return;
  }
  char line[256];
  while (std::fgets(line, sizeof(line), f) != nullptr) {
    for (size_t i = 0; i < count; ++i) {
      const size_t len = std::strlen(keys[i]);
      if (std::strncmp(line, keys[i], len) == 0) {
        *out[i] = std::strtoull(line + len, nullptr, 10);
      }
    }
  }
  std::fclose(f);
}

// GPU memory the process has mapped: the driver's device files in /proc/self/maps (/dev/dri for PowerVR and
// Turnip, /dev/kgsl-3d0 for Adreno, /dev/mali0). Not every GPU allocation is mapped, so a floor.
uint64_t gpu_mapped_kb() {
  std::FILE* f = std::fopen("/proc/self/maps", "re");
  if (f == nullptr) {
    return 0;
  }
  uint64_t total = 0;
  char line[512];
  while (std::fgets(line, sizeof(line), f) != nullptr) {
    if (std::strstr(line, "/dev/dri/") == nullptr && std::strstr(line, "/dev/kgsl") == nullptr &&
        std::strstr(line, "/dev/mali") == nullptr && std::strstr(line, "/dev/pvr") == nullptr) {
      continue;
    }
    unsigned long long begin = 0, end = 0;
    if (std::sscanf(line, "%llx-%llx", &begin, &end) == 2 && end > begin) {
      total += (end - begin) >> 10;
    }
  }
  std::fclose(f);
  return total;
}
#endif

ProcessMemory read_process_memory() {
  ProcessMemory m;
#if defined(_WIN32)
  PROCESS_MEMORY_COUNTERS_EX counters{};
  counters.cb = sizeof(counters);
  if (GetProcessMemoryInfo(GetCurrentProcess(), reinterpret_cast<PROCESS_MEMORY_COUNTERS*>(&counters),
                           sizeof(counters))) {
    m.rssKb = counters.WorkingSetSize >> 10;
    m.pssKb = counters.PrivateUsage >> 10;  // private bytes stand in for PSS
    m.valid = true;
  }
  MEMORYSTATUSEX status{};
  status.dwLength = sizeof(status);
  if (GlobalMemoryStatusEx(&status)) {
    m.availableKb = status.ullAvailPhys >> 10;
    m.totalKb = status.ullTotalPhys >> 10;
  }
#else
  {
    const char* keys[] = {"VmRSS:", "VmSwap:"};
    uint64_t* out[] = {&m.rssKb, &m.swapKb};
    read_kb_fields("/proc/self/status", keys, out, 2);
  }
  {
    // Android 10+ and Linux 4.14+: one pass of the kernel over the mappings (smaps itself would be ~1 MB of text).
    const char* keys[] = {"Pss:", "Pss_Anon:", "Pss_File:"};
    uint64_t* out[] = {&m.pssKb, &m.pssAnonKb, &m.pssFileKb};
    read_kb_fields("/proc/self/smaps_rollup", keys, out, 3);
  }
  {
    const char* keys[] = {"MemAvailable:", "MemTotal:"};
    uint64_t* out[] = {&m.availableKb, &m.totalKb};
    read_kb_fields("/proc/meminfo", keys, out, 2);
  }
  m.gpuMappedKb = gpu_mapped_kb();
  m.valid = m.rssKb != 0;
#endif
  return m;
}

std::mutex g_monitorMutex;
std::condition_variable g_monitorCv;
std::thread* g_monitorThread = nullptr;  // never destroyed: a process ending without aurora shutdown must not terminate on it
bool g_monitorStop = false;
const char* g_monitorReason = nullptr;  // guarded by g_monitorMutex
std::chrono::steady_clock::time_point g_monitorStart{};

void write_lines(const char* reason) {
  const auto uptime = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::steady_clock::now() - g_monitorStart);
  const ProcessMemory p = read_process_memory();
  constexpr auto mb = [](uint64_t kb) { return static_cast<unsigned long long>(kb >> 10); };
  if (p.valid) {
    Log.info("memory: {} s, {}: pss {} MB (anon {}, file {}), rss {} MB, swap {} MB, gpu mapped {} MB; device {} of {} "
             "MB available{}",
             uptime.count(), reason, mb(p.pssKb), mb(p.pssAnonKb), mb(p.pssFileKb), mb(p.rssKb), mb(p.swapKb),
             mb(p.gpuMappedKb), mb(p.availableKb), mb(p.totalKb), low_ram() ? ", low-RAM settings" : "");
  }
  AuroraVkMemoryStats vk{};
  if (webgpu::vulkan_memory_stats(vk)) {
    constexpr auto mib = [](int64_t bytes) { return static_cast<long long>(bytes >> 20); };
    Log.info("memory gpu: VMA {} MiB in {} blocks ({} MiB in {} allocations; heap 0 usage {} of {} MiB); textures {} "
             "({} MiB), render targets {} ({} MiB), buffers {} ({} MiB), staging {} chunks ({} MiB, {} idle); {} "
             "VkPipelines, {} command pools, {} descriptor pools; out of memory {} ({} injected, {} recovered, {} "
             "submissions dropped)",
             vk.vmaBlockBytes >> 20, vk.vmaBlocks, vk.vmaAllocationBytes >> 20, vk.vmaAllocations,
             vk.heapUsageBytes >> 20, vk.heapBudgetBytes >> 20, vk.textures, mib(vk.textureBytes), vk.targets,
             mib(vk.targetBytes), vk.buffers, mib(vk.bufferBytes), vk.stagingChunks, mib(vk.stagingBytes),
             vk.stagingIdle, vk.pipelines, vk.commandPools, vk.descriptorPools, vk.oomEvents, vk.oomInjected,
             vk.oomRecovered, vk.oomDropped);
  }
  const gfx::PipelineResidency pipes = gfx::pipeline_residency();
  const auto& s = g_snapshot;
  const gx::thread::ChunkMemory chunks = gx::thread::chunk_memory();
  Log.info("memory caches: pipelines {} held, {} let go of ({} this session, {} built again), {} queued; textures {} "
           "alive (~{} MiB), content cache {} MiB ({}), palette {} MiB ({}), sources {}, texture objects {}; {} "
           "trims ({} MiB, {} pipelines); GX stream {} chunks ({} large, {} MiB)",
           pipes.live, pipes.evicted, pipes.evictedTotal, pipes.rebuiltTotal, pipes.pending,
           gfx::TextureRef::s_liveCount.load(std::memory_order_relaxed),
           gfx::TextureRef::s_liveBytes.load(std::memory_order_relaxed) >> 20, s.contentBytes.load() >> 20,
           s.contentEntries.load(), s.paletteBytes.load() >> 20, s.paletteEntries.load(), s.sourceEntries.load(),
           s.textureObjects.load(), s.trims.load(), s.trimFreedBytes.load() >> 20,
           s.trimPipelines.load(), chunks.chunks, chunks.large, chunks.bytes >> 20);
}

// AURORA_MEM_LOG_S: seconds between the memory lines (60; 0 turns the periodic ones off).
int log_interval_seconds() {
  static const int s_seconds = [] {
    const char* v = std::getenv("AURORA_MEM_LOG_S");
    return v != nullptr && *v != '\0' ? std::max(0, std::atoi(v)) : 60;
  }();
  return s_seconds;
}

void monitor_main() {
#if defined(__linux__)
  pthread_setname_np(pthread_self(), "AuroraMemory");
  setpriority(PRIO_PROCESS, static_cast<id_t>(syscall(SYS_gettid)), 10);  // reading smaps_rollup is not urgent
#endif
  const int interval = log_interval_seconds();
  std::unique_lock lock(g_monitorMutex);
  const char* reason = "start";
  for (;;) {
    lock.unlock();
    write_lines(reason);
    lock.lock();
    const auto wake = [] { return g_monitorStop || g_monitorReason != nullptr; };
    if (interval > 0) {
      g_monitorCv.wait_for(lock, std::chrono::seconds(interval), wake);
    } else {
      g_monitorCv.wait(lock, wake);
    }
    if (g_monitorStop) {
      return;
    }
    reason = g_monitorReason != nullptr ? g_monitorReason : "periodic";
    g_monitorReason = nullptr;
  }
}

void start_monitor() noexcept {
  static std::once_flag s_started;
  std::call_once(s_started, [] {
    g_monitorStart = std::chrono::steady_clock::now();
    try {
      g_monitorThread = new std::thread(monitor_main);
    } catch (...) {
    }
  });
}

// AURORA_MEM_TRIM_TEST=frames[:level] (testing, any renderer): a trim of that level (2 by default) every that
// many frames, as an out-of-memory result would ask for; with AURORA_VK_INJECT_OOM on the Vulkan renderer the
// whole recovery runs instead.
struct TrimTest {
  uint32_t frames = 0;
  int level = 2;
};
const TrimTest& trim_test() {
  static const TrimTest s_test = [] {
    TrimTest t;
    if (const char* v = std::getenv("AURORA_MEM_TRIM_TEST"); v != nullptr && *v != '\0') {
      unsigned frames = 0;
      int level = 2;
      if (std::sscanf(v, "%u:%d", &frames, &level) >= 1) {
        t.frames = frames;
        t.level = std::clamp(level, 1, 3);
      }
    }
    return t;
  }();
  return s_test;
}
} // namespace

void log_now(const char* reason) noexcept {
  {
    std::lock_guard lock(g_monitorMutex);
    g_monitorReason = reason;
  }
  g_monitorCv.notify_all();
}

void stop_monitor() noexcept {
  {
    std::lock_guard lock(g_monitorMutex);
    g_monitorStop = true;
  }
  g_monitorCv.notify_all();
  if (g_monitorThread != nullptr && g_monitorThread->joinable()) {
    g_monitorThread->join();
  }
}

void frame_maintenance() noexcept {
  static uint32_t s_frames = 0;
  ++s_frames;
  if (s_frames == 1) {
    Log.info("memory: device {} MB{}; pipeline cap and smaller caches {} (AURORA_LOW_RAM); memory lines every {} s "
             "(AURORA_MEM_LOG_S)",
             device_ram_mb(), low_ram() ? " (4 GB or less)" : "", low_ram() ? "on" : "off", log_interval_seconds());
    take_snapshot();
    start_monitor();
  }
  const TrimTest& test = trim_test();
  if (test.frames != 0 && s_frames % test.frames == 0) {
    request_trim(test.level, "AURORA_MEM_TRIM_TEST");
  }
  const int level = g_trimRequest.exchange(0, std::memory_order_acq_rel);
  if (level > 0) {
    run_trim(level, g_trimReason.exchange(nullptr, std::memory_order_acq_rel));
    log_now("after a trim");
    return;
  }
  // Every couple of seconds at 60 fps: idle pipelines above the cap (low RAM), idle staging beyond two chunks.
  if (s_frames % 120 == 0) {
    if (const uint32_t evicted = gfx::trim_pipelines(0, low_ram()); evicted != 0) {
      g_snapshot.trimPipelines.fetch_add(evicted, std::memory_order_relaxed);
      const gfx::PipelineResidency pipes = gfx::pipeline_residency();
      Log.info("memory: {} pipelines no draw bound for a while let go of ({} held, {} let go of so far, {} built "
               "again)",
               evicted, pipes.live, pipes.evictedTotal, pipes.rebuiltTotal);
    }
  }
  if (s_frames % 600 == 0) {
    webgpu::vulkan_trim_memory(0);
  }
  if (s_frames % 30 == 0) {
    take_snapshot();
  }
}
} // namespace aurora::memory

void aurora_request_memory_trim(int level) {
  aurora::memory::request_trim(std::clamp(level, 1, 3), level >= 3   ? "GPU work dropped"
                                                        : level == 2 ? "out of memory"
                                                                     : "memory warning");
}

void aurora_on_trim_memory(int androidLevel) {
  // ComponentCallbacks2: RUNNING_MODERATE 5, RUNNING_LOW 10, RUNNING_CRITICAL 15 (in front), UI_HIDDEN 20,
  // BACKGROUND 40, MODERATE 60, COMPLETE 80 (in the background, next in line to be killed).
  int level = 0;
  const char* reason = nullptr;
  if (androidLevel == 15) {
    level = 2;
    reason = "system: memory critical";
  } else if (androidLevel == 10) {
    level = 1;
    reason = "system: memory low";
  } else if (androidLevel >= 40) {
    level = 1;
    reason = "system: in the background";
  }
  aurora::memory::Log.info("memory: onTrimMemory({}){}", androidLevel, level != 0 ? ", trimming at the next frame" : "");
  if (level != 0) {
    aurora::memory::request_trim(level, reason);
  }
  aurora::memory::log_now("onTrimMemory");
}
