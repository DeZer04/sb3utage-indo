#include "pipeline_cache.hpp"

#include "clear.hpp"
#include "../gx/pipeline.hpp"
#include "../fs_helper.hpp"
#include "../sqlite_utils.hpp"
#include "../webgpu/gpu.hpp"

#include <aurora/gfx.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <deque>
#include <filesystem>
#include <limits>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#if defined(__linux__)
#include <fcntl.h>
#include <pthread.h>
#include <sched.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/resource.h>
#include <unistd.h>
#endif

#include <SDL3/SDL_iostream.h>
#include <absl/container/flat_hash_map.h>
#include <absl/container/flat_hash_set.h>
#include <fmt/format.h>
#include <tracy/Tracy.hpp>

namespace aurora::gfx {
static Module Log("aurora::gfx::pipeline_cache");

constexpr int PipelineCacheSchema = 1;
constexpr const char* InitialPipelineCacheName = "initial_pipeline_cache.db";
constexpr const char* SdlVfsName = "aurora_pipeline_cache_sdl_vfs";

struct CachedPipeline {
  wgpu::RenderPipeline pipeline;
  uint32_t firstFrameUsed = UINT32_MAX;
  // The residency cap (trim_pipelines) lets go of GX pipelines no draw has bound for a while; the recipe
  // stays, so the next draw that needs one builds it again from the driver's cache.
  NewPipelineCallback create;
  uint32_t lastUsed = 0;   // g_pipelineClock (frames) when a draw last bound it
  bool evictable = false;  // GX pipelines; the few clear pipelines stay
};

struct PendingPipeline {
  PipelineRef hash;
  uint32_t firstFrameUsed = UINT32_MAX;
  NewPipelineCallback create;
  // False for a cached pipeline built only to fill the translated-shader and driver caches
  // (prewarm_cached_pipelines): dropped once built unless a draw asked for it meanwhile.
  bool keep = true;
  bool evictable = false;  // a GX pipeline (CachedPipeline::evictable once built)
};

struct PipelineCacheWrite {
  ShaderType type;
  PipelineRef hash;
  uint32_t configVersion;
  ByteBuffer config;
  uint32_t firstFrameUsed = UINT32_MAX;
  bool remove = false;  // the row goes (forget_pipeline); only type and hash count
};

struct SdlVfsSqliteFile {
  sqlite3_file base;
  SDL_IOStream* io = nullptr;
};

static std::mutex g_pipelineMutex;
static bool g_hasPipelineThread = false;
static bool g_pipelineFrameActive = false;
static std::atomic_bool g_skipUnreadyGxPipelines = false;
static size_t g_pipelinesPerFrame = 0;
// Keep first-use compilation bounded. The render command stream remains ordered;
// it waits for a queued pipeline only when the corresponding draw is consumed.
constexpr size_t MaxQueuedPipelineBuilds = 256;
// First-use compilation works best as a short parallel burst. Leave two logical processors for the
// render and game threads, and cap large hosts to limit driver submissions and memory use.
constexpr size_t ReservedLogicalProcessors = 2;
constexpr size_t MaxPipelineWorkers = 22;
// Draw-time workers: they build what a draw needs (g_priorityPipelines), on any core just under the
// game. Background workers build the rest (g_backgroundPipelines: a prewarm), and help with draw-time
// jobs only in a burst (more than PriorityBurst waiting, a stage load).
constexpr size_t PriorityPipelineWorkers = 2;
constexpr size_t PriorityBurst = 4;
// For synchronous pipeline fallback (OpenGL)
#ifdef NDEBUG
constexpr size_t BuildPipelinesPerFrame = 5;
#else
constexpr size_t BuildPipelinesPerFrame = 1;
#endif
static std::vector<std::thread> g_pipelineThreads;
static bool g_pipelineThreadEnd = false;
static size_t g_activePipelineCompiles = 0;
static std::condition_variable g_pipelineCv;
static absl::flat_hash_map<PipelineRef, CachedPipeline> g_pipelines;
static std::deque<PendingPipeline> g_priorityPipelines;
static std::deque<PendingPipeline> g_backgroundPipelines;
static absl::flat_hash_set<PipelineRef> g_pendingPipelines;
// Jobs in g_priorityPipelines, and jobs a worker is building now: a draw that finds its pipeline
// still waiting in the background queue adds a draw-time copy unless one of these has it.
static absl::flat_hash_set<PipelineRef> g_priorityHashes;
static absl::flat_hash_set<PipelineRef> g_buildingPipelines;
// Pipelines whose shader can't be built, whoever tries (junk state a crash left in the cache, or one a draw
// made): their draws are skipped, nothing waits for them, and their rows leave the cache. The error used to
// be fatal, so on a PC each start ended at the same row with an error window (2026-12-26); a phone's crash
// guard left it out after one crash.
static absl::flat_hash_set<PipelineRef> g_failedPipelines;
// Builds that never ended (give_up_stuck_pipelines), no longer counted: when one ends after all it is not
// counted down again.
static absl::flat_hash_set<PipelineRef> g_givenUpPipelines;
static absl::flat_hash_map<PipelineRef, std::chrono::steady_clock::time_point> g_buildStarts;
// The cached rows of a pipeline that are stored under another hash (load_pipeline_cache_entries).
static absl::flat_hash_map<PipelineRef, std::vector<PipelineRef>> g_storedRows;
// The error of the pipeline this thread is building, for the renderer's error callback.
static thread_local std::string* t_pipelineBuildError = nullptr;
// Pipelines the driver's pipeline cache holds: built this session, or cached ones on a start with
// the driver cache warm (discard_cached_pipelines). A draw waits a little only for these (about 4 ms
// to build); a cold one (160-200 ms on an Adreno 710) is skipped at once.
static absl::flat_hash_set<PipelineRef> g_warmPipelines;
// On demand (g_lazyPipelines): the cached GX pipelines wait here unbuilt. A draw builds the one it
// needs (find_pipeline_impl, as for a new one); prewarm_cached_pipelines queues them all. Keeping
// every cached pipeline built held about 750 MB more on a Poco X6 (7800 of them), and building
// them at every start kept the game busy for minutes. With the translated shaders on disk
// and the driver's cache warm, one builds in about 4 ms (0.6.0-dev1, Adreno 710).
static bool g_lazyPipelines = false;
static std::vector<PendingPipeline> g_dormantPipelines;
static absl::flat_hash_set<PipelineRef> g_dormantHashes;
// Draws that asked for a pipeline while it was being built warm-only: it is kept after all.
static absl::flat_hash_set<PipelineRef> g_wantedPipelines;
// Pipeline residency (trim_pipelines). Every pipeline a draw ever bound stayed built for the rest of the
// session: on a PowerVR GE8320 phone with 3.8 GB the driver keeps each one's programs and state, and a long
// session through many stages and menus kept adding to them while the GPU ran out of memory (vivo V2204,
// 1.0.8, after 30 minutes). Pipelines no draw has bound for a while are let go of above a cap; their recipes
// wait here, and a draw that needs one again queues it like a new one (requeue_evicted_locked), built in
// milliseconds from the driver's cache. The memory log line reports both counts.
static absl::flat_hash_map<PipelineRef, PendingPipeline> g_evictedPipelines;
// Frames begun (begin_pipeline_frame): a pause or the app in the background does not age the pipelines.
static std::atomic<uint32_t> g_pipelineClock{1};
constexpr uint32_t PipelineClockPerSecond = 30;  // idle times below are in frames at 30 fps
static std::atomic<uint64_t> g_pipelinesEvicted{0};
static std::atomic<uint64_t> g_pipelinesRebuilt{0};

static sqlite3* g_pipelineCacheDb = nullptr;
static sqlite3_stmt* g_pipelineCacheLoadStmt = nullptr;
static sqlite3_stmt* g_pipelineCacheUpsertStmt = nullptr;
static bool g_pipelineCacheBroken = false;
static std::thread g_pipelineCacheWriterThread;
static std::condition_variable g_pipelineCacheWriterCv;
static std::mutex g_pipelineCacheWriterMutex;
static std::deque<PipelineCacheWrite> g_pipelineCacheWriteQueue;
static absl::flat_hash_set<PipelineRef> g_pipelineCachePendingWrites;
static bool g_pipelineCacheWriterStop = false;
static int g_sdlVfsRegisterResult = SQLITE_ERROR;

static SdlVfsSqliteFile* sdl_vfs_file(sqlite3_file* file) {
  return reinterpret_cast<SdlVfsSqliteFile*>(file);
}

static sqlite3_vfs* default_vfs(sqlite3_vfs* vfs) {
  return static_cast<sqlite3_vfs*>(vfs->pAppData);
}

static int sdl_vfs_close(sqlite3_file* file) {
  auto* vfsFile = sdl_vfs_file(file);
  if (vfsFile->io != nullptr) {
    SDL_CloseIO(vfsFile->io);
    vfsFile->io = nullptr;
  }
  return SQLITE_OK;
}

static int sdl_vfs_read(sqlite3_file* file, void* buffer, int amount, sqlite3_int64 offset) {
  auto* vfsFile = sdl_vfs_file(file);
  if (vfsFile->io == nullptr || offset < 0 || amount < 0) {
    return SQLITE_IOERR_READ;
  }
  if (SDL_SeekIO(vfsFile->io, offset, SDL_IO_SEEK_SET) < 0) {
    return SQLITE_IOERR_SEEK;
  }

  auto* dst = static_cast<uint8_t*>(buffer);
  int total = 0;
  while (total < amount) {
    const size_t read = SDL_ReadIO(vfsFile->io, dst + total, static_cast<size_t>(amount - total));
    if (read == 0) {
      if (SDL_GetIOStatus(vfsFile->io) == SDL_IO_STATUS_EOF) {
        std::memset(dst + total, 0, static_cast<size_t>(amount - total));
        return SQLITE_IOERR_SHORT_READ;
      }
      return SQLITE_IOERR_READ;
    }
    if (read > static_cast<size_t>(std::numeric_limits<int>::max() - total)) {
      return SQLITE_IOERR_READ;
    }
    total += static_cast<int>(read);
  }
  return SQLITE_OK;
}

static int sdl_vfs_write(sqlite3_file*, const void*, int, sqlite3_int64) { return SQLITE_READONLY; }

static int sdl_vfs_truncate(sqlite3_file*, sqlite3_int64) { return SQLITE_READONLY; }

static int sdl_vfs_sync(sqlite3_file*, int) { return SQLITE_OK; }

static int sdl_vfs_file_size(sqlite3_file* file, sqlite3_int64* size) {
  auto* vfsFile = sdl_vfs_file(file);
  if (vfsFile->io == nullptr || size == nullptr) {
    return SQLITE_IOERR_FSTAT;
  }

  const auto ioSize = SDL_GetIOSize(vfsFile->io);
  if (ioSize < 0) {
    return SQLITE_IOERR_FSTAT;
  }
  *size = static_cast<sqlite3_int64>(ioSize);
  return SQLITE_OK;
}

static int sdl_vfs_lock(sqlite3_file*, int) { return SQLITE_OK; }

static int sdl_vfs_unlock(sqlite3_file*, int) { return SQLITE_OK; }

static int sdl_vfs_check_reserved_lock(sqlite3_file*, int* reserved) {
  if (reserved != nullptr) {
    *reserved = 0;
  }
  return SQLITE_OK;
}

static int sdl_vfs_file_control(sqlite3_file*, int op, void* arg) {
  switch (op) {
  case SQLITE_FCNTL_LOCKSTATE:
    *static_cast<int*>(arg) = SQLITE_LOCK_NONE;
    return SQLITE_OK;
  case SQLITE_FCNTL_HAS_MOVED:
    *static_cast<int*>(arg) = 0;
    return SQLITE_OK;
  case SQLITE_FCNTL_SIZE_HINT:
    return SQLITE_OK;
  default:
    return SQLITE_NOTFOUND;
  }
}

static int sdl_vfs_sector_size(sqlite3_file*) { return 4096; }

static int sdl_vfs_device_characteristics(sqlite3_file*) {
  return SQLITE_IOCAP_IMMUTABLE | SQLITE_IOCAP_UNDELETABLE_WHEN_OPEN;
}

static constexpr sqlite3_io_methods SdlVfsIoMethods{
    .iVersion = 1,
    .xClose = sdl_vfs_close,
    .xRead = sdl_vfs_read,
    .xWrite = sdl_vfs_write,
    .xTruncate = sdl_vfs_truncate,
    .xSync = sdl_vfs_sync,
    .xFileSize = sdl_vfs_file_size,
    .xLock = sdl_vfs_lock,
    .xUnlock = sdl_vfs_unlock,
    .xCheckReservedLock = sdl_vfs_check_reserved_lock,
    .xFileControl = sdl_vfs_file_control,
    .xSectorSize = sdl_vfs_sector_size,
    .xDeviceCharacteristics = sdl_vfs_device_characteristics,
};

static int sdl_vfs_open(sqlite3_vfs*, sqlite3_filename name, sqlite3_file* file, int flags, int* outFlags) {
  auto* vfsFile = sdl_vfs_file(file);
  vfsFile->base.pMethods = nullptr;
  vfsFile->io = nullptr;

  if (name == nullptr || (flags & SQLITE_OPEN_READWRITE) != 0 || (flags & SQLITE_OPEN_READONLY) == 0) {
    return SQLITE_CANTOPEN;
  }

  vfsFile->io = SDL_IOFromFile(name, "rb");
  if (vfsFile->io == nullptr) {
    return SQLITE_CANTOPEN;
  }

  vfsFile->base.pMethods = &SdlVfsIoMethods;
  if (outFlags != nullptr) {
    *outFlags = SQLITE_OPEN_READONLY;
  }
  return SQLITE_OK;
}

static int sdl_vfs_delete(sqlite3_vfs*, const char*, int) { return SQLITE_READONLY; }

static int sdl_vfs_access(sqlite3_vfs*, const char* name, int flags, int* result) {
  if (result == nullptr) {
    return SQLITE_IOERR_ACCESS;
  }
  if (name == nullptr || flags == SQLITE_ACCESS_READWRITE) {
    *result = 0;
    return SQLITE_OK;
  }

  auto* io = SDL_IOFromFile(name, "rb");
  *result = io != nullptr ? 1 : 0;
  if (io != nullptr) {
    SDL_CloseIO(io);
  }
  return SQLITE_OK;
}

static int sdl_vfs_full_pathname(sqlite3_vfs*, const char* name, int outSize, char* out) {
  if (name == nullptr || out == nullptr || outSize <= 0) {
    return SQLITE_CANTOPEN;
  }
  sqlite3_snprintf(outSize, out, "%s", name);
  return SQLITE_OK;
}

static void* sdl_vfs_dl_open(sqlite3_vfs*, const char*) { return nullptr; }

static void sdl_vfs_dl_error(sqlite3_vfs*, int bytes, char* message) {
  if (message != nullptr && bytes > 0) {
    sqlite3_snprintf(bytes, message, "%s", "Dynamic loading is unsupported");
  }
}

static void (*sdl_vfs_dl_sym(sqlite3_vfs*, void*, const char*))(void) { return nullptr; }

static void sdl_vfs_dl_close(sqlite3_vfs*, void*) {}

static int sdl_vfs_randomness(sqlite3_vfs* vfs, int bytes, char* out) {
  if (auto* base = default_vfs(vfs); base != nullptr && base->xRandomness != nullptr) {
    return base->xRandomness(base, bytes, out);
  }
  if (out != nullptr && bytes > 0) {
    std::memset(out, 0, static_cast<size_t>(bytes));
  }
  return bytes;
}

static int sdl_vfs_sleep(sqlite3_vfs* vfs, int microseconds) {
  if (auto* base = default_vfs(vfs); base != nullptr && base->xSleep != nullptr) {
    return base->xSleep(base, microseconds);
  }
  return microseconds;
}

static int sdl_vfs_current_time(sqlite3_vfs* vfs, double* time) {
  if (auto* base = default_vfs(vfs); base != nullptr && base->xCurrentTime != nullptr) {
    return base->xCurrentTime(base, time);
  }
  if (time != nullptr) {
    *time = 2440587.5;
  }
  return SQLITE_OK;
}

static int sdl_vfs_get_last_error(sqlite3_vfs*, int, char*) { return SQLITE_OK; }

static bool register_sdl_vfs() {
  static std::once_flag registerOnce;
  std::call_once(registerOnce, [] {
    auto* baseVfs = sqlite3_vfs_find(nullptr);
    static sqlite3_vfs sdlVfs{
        .iVersion = 1,
        .szOsFile = static_cast<int>(sizeof(SdlVfsSqliteFile)),
        .mxPathname = 4096,
        .pNext = nullptr,
        .zName = SdlVfsName,
        .pAppData = baseVfs,
        .xOpen = sdl_vfs_open,
        .xDelete = sdl_vfs_delete,
        .xAccess = sdl_vfs_access,
        .xFullPathname = sdl_vfs_full_pathname,
        .xDlOpen = sdl_vfs_dl_open,
        .xDlError = sdl_vfs_dl_error,
        .xDlSym = sdl_vfs_dl_sym,
        .xDlClose = sdl_vfs_dl_close,
        .xRandomness = sdl_vfs_randomness,
        .xSleep = sdl_vfs_sleep,
        .xCurrentTime = sdl_vfs_current_time,
        .xGetLastError = sdl_vfs_get_last_error,
    };
    g_sdlVfsRegisterResult = sqlite3_vfs_register(&sdlVfs, 0);
  });
  return g_sdlVfsRegisterResult == SQLITE_OK;
}

#if defined(__cpp_lib_atomic_ref)
static std::atomic_ref queuedPipelines{g_stats.queuedPipelines};
static std::atomic_ref createdPipelines{g_stats.createdPipelines};
#else
struct AtomicStatRef {
  uint32_t& ref;
  void operator++() { __atomic_fetch_add(&ref, 1, __ATOMIC_RELAXED); }
  void operator--() { __atomic_fetch_sub(&ref, 1, __ATOMIC_RELAXED); }
  void operator++(int) { __atomic_fetch_add(&ref, 1, __ATOMIC_RELAXED); }
  void operator--(int) { __atomic_fetch_sub(&ref, 1, __ATOMIC_RELAXED); }
  void operator=(uint32_t val) { __atomic_store_n(&ref, val, __ATOMIC_RELAXED); }
  uint32_t load() const { return __atomic_load_n(&ref, __ATOMIC_RELAXED); }
};
static AtomicStatRef queuedPipelines{g_stats.queuedPipelines};
static AtomicStatRef createdPipelines{g_stats.createdPipelines};
#endif

template <typename PipelineConfig>
static PipelineCacheWrite make_pipeline_cache_write(ShaderType type, PipelineRef hash, const PipelineConfig& config,
                                                    uint32_t firstFrameUsed) {
  static_assert(std::has_unique_object_representations_v<PipelineConfig>);

  PipelineCacheWrite write{
      .type = type,
      .hash = hash,
      .configVersion = config.version,
      .config = ByteBuffer(sizeof(config)),
      .firstFrameUsed = firstFrameUsed,
  };
  std::memcpy(write.config.data(), &config, sizeof(config));
  return write;
}

static void enqueue_pipeline_cache_write(PipelineCacheWrite write) {
  if (g_pipelineCacheBroken || g_pipelineCacheDb == nullptr) {
    return;
  }

  {
    std::lock_guard lock{g_pipelineCacheWriterMutex};
    if (!g_pipelineCachePendingWrites.insert(write.hash).second) {
      return;
    }
    g_pipelineCacheWriteQueue.emplace_back(std::move(write));
  }
  g_pipelineCacheWriterCv.notify_one();
}

// Builds a pipeline. A validation error of the renderer comes back in `error` instead of ending the program.
static wgpu::RenderPipeline create_checked(const NewPipelineCallback& create, std::string& error) {
  std::string* const outer = t_pipelineBuildError;
  t_pipelineBuildError = &error;
  auto pipeline = create();
  t_pipelineBuildError = outer;
  if (!error.empty()) {
    pipeline = {};
  }
  return pipeline;
}

// Its rows leave the cache. Caller holds g_pipelineMutex.
static void forget_pipeline_locked(ShaderType type, PipelineRef hash) {
  g_failedPipelines.insert(hash);
  std::vector<PipelineRef> rows{hash};
  if (const auto it = g_storedRows.find(hash); it != g_storedRows.end()) {
    rows.insert(rows.end(), it->second.begin(), it->second.end());
  }
  if (g_pipelineCacheBroken || g_pipelineCacheDb == nullptr) {
    return;
  }
  {
    std::lock_guard lock{g_pipelineCacheWriterMutex};
    for (const PipelineRef row : rows) {
      g_pipelineCacheWriteQueue.push_back(PipelineCacheWrite{.type = type, .hash = row, .configVersion = 0, .remove = true});
    }
  }
  g_pipelineCacheWriterCv.notify_one();
}

static void log_failed_pipeline(PipelineRef hash, std::string_view error) {
  Log.warn("Pipeline 0x{:x} can't be built: its draws are skipped and it leaves the shader cache ({})",
           static_cast<uint64_t>(hash), error.substr(0, error.find('\n')));
}

template <typename Queue>
static auto find_pending_pipeline(Queue& queue, PipelineRef hash) {
  return std::find_if(queue.begin(), queue.end(), [=](const PendingPipeline& pending) { return pending.hash == hash; });
}

// A persistent resolve is the last chance to complete its producing draw, so promote its queued
// build ahead of first-use work. One already taken by a worker is compiling and has no entry.
static bool promote_pending_pipeline_for_wait(PipelineRef hash) {
  auto priorityIt = find_pending_pipeline(g_priorityPipelines, hash);
  if (priorityIt != g_priorityPipelines.end()) {
    if (priorityIt != g_priorityPipelines.begin()) {
      PendingPipeline pending = std::move(*priorityIt);
      g_priorityPipelines.erase(priorityIt);
      g_priorityPipelines.emplace_front(std::move(pending));
    }
    return true;
  }

  auto backgroundIt = find_pending_pipeline(g_backgroundPipelines, hash);
  if (backgroundIt == g_backgroundPipelines.end()) {
    return false;
  }
  PendingPipeline pending = std::move(*backgroundIt);
  g_backgroundPipelines.erase(backgroundIt);
  g_priorityHashes.insert(pending.hash);
  g_priorityPipelines.emplace_front(std::move(pending));
  return true;
}

template <typename Queue>
static bool remove_pending_pipeline(Queue& queue, PipelineRef hash) {
  const auto it = find_pending_pipeline(queue, hash);
  if (it == queue.end()) {
    return false;
  }
  queue.erase(it);
  return true;
}

static bool never_built(PipelineRef hash);

template <typename PipelineConfig>
static PipelineRef find_pipeline_impl(ShaderType type, const PipelineConfig& config, NewPipelineCallback&& cb,
                                      bool persist, std::optional<uint32_t> firstFrameUsedOverride) {
  ZoneScoped;

  const PipelineRef hash = xxh3_hash(config, static_cast<HashType>(type));
  const uint32_t firstFrameUsed = firstFrameUsedOverride.value_or(current_frame());
  const bool cachePreload = firstFrameUsedOverride.has_value();
  if (!cachePreload && never_built(hash)) {
    static std::atomic_bool s_logged{false};
    if (!s_logged.exchange(true, std::memory_order_relaxed)) {
      Log.warn("Pipeline 0x{:x} was in the driver when the app last stopped: never built on this driver, its "
               "draws are skipped",
               static_cast<uint64_t>(hash));
    }
    return hash;
  }
  bool notifyWorker = false;
  bool syncCreate = false;
  bool removedPending = false;
  bool notifyWaiters = false;
  std::optional<PipelineCacheWrite> cacheWrite;
  {
    std::scoped_lock guard{g_pipelineMutex};
    if (g_failedPipelines.contains(hash)) {
      return hash;
    }
    const bool deferGxPipeline = g_hasPipelineThread && g_pipelineFrameActive && type == ShaderType::GX;
    const bool skipUnreadyGxPipeline = deferGxPipeline && g_skipUnreadyGxPipelines.load(std::memory_order_relaxed);
    auto pipelineIt = g_pipelines.find(hash);
    if (pipelineIt != g_pipelines.end()) {
      if (persist && firstFrameUsed < pipelineIt->second.firstFrameUsed) {
        pipelineIt->second.firstFrameUsed = firstFrameUsed;
        cacheWrite = make_pipeline_cache_write(type, hash, config, firstFrameUsed);
      }
    } else if (g_pendingPipelines.contains(hash)) {
      if (!cachePreload) {
        g_wantedPipelines.insert(hash);
        // Still waiting in the background queue (a prewarm job): the draw-time workers build it
        // now from this draw's own recipe, and the later of the two builds is dropped
        // (pipeline_worker). Scanning a queue of thousands under this mutex for every such draw
        // held up the GX thread.
        if (deferGxPipeline && !g_priorityHashes.contains(hash) && !g_buildingPipelines.contains(hash)) {
          g_priorityPipelines.emplace_back(PendingPipeline{
              .hash = hash,
              .firstFrameUsed = firstFrameUsed,
              .create = std::move(cb),
              .evictable = type == ShaderType::GX,
          });
          g_priorityHashes.insert(hash);
          ++queuedPipelines;
          notifyWorker = true;
          if (persist) {
            cacheWrite = make_pipeline_cache_write(type, hash, config, firstFrameUsed);
          }
        }
      }
      if (g_pipelineFrameActive && !deferGxPipeline) {
        syncCreate = true;
      }
    } else {
      // A draw asking again for a pipeline the residency cap let go of: its own recipe builds it now.
      g_evictedPipelines.erase(hash);
      if (g_pipelineFrameActive && !deferGxPipeline) {
        syncCreate = true;
      } else {
        if (!cachePreload && deferGxPipeline && g_pendingPipelines.size() >= MaxQueuedPipelineBuilds &&
            !g_backgroundPipelines.empty()) {
          // The newest background entry no draw asked for (a prewarm one); a recorded draw keeps its
          // hash, and dropping one a persistent bake waits on lost that bake for good.
          int scanned = 0;
          for (auto it = g_backgroundPipelines.end(); it != g_backgroundPipelines.begin() && scanned < 64; ++scanned) {
            --it;
            if (!g_wantedPipelines.contains(it->hash)) {
              g_pendingPipelines.erase(it->hash);
              g_backgroundPipelines.erase(it);
              --queuedPipelines;
              break;
            }
          }
        }

        // Keep the pipeline queued past the cap rather than compiling synchronously: the recorded draw
        // references this hash forever, and dropping it baked one-shot EFB copies incomplete.
        if (!cachePreload && g_pendingPipelines.size() >= MaxQueuedPipelineBuilds && !skipUnreadyGxPipeline) {
          syncCreate = true;
        } else {
          auto& targetQueue = deferGxPipeline ? g_priorityPipelines : g_backgroundPipelines;
          if (deferGxPipeline) {
            g_priorityHashes.insert(hash);
          }
          targetQueue.emplace_back(PendingPipeline{
              .hash = hash,
              .firstFrameUsed = firstFrameUsed,
              .create = std::move(cb),
              .evictable = type == ShaderType::GX,
          });
          g_pendingPipelines.insert(hash);
          ++queuedPipelines;
          if (persist) {
            cacheWrite = make_pipeline_cache_write(type, hash, config, firstFrameUsed);
          }
          notifyWorker = true;
        }
      }
    }
  }

  if (syncCreate) {
    std::string error;
    const auto pipeline = create_checked(cb, error);
    {
      std::scoped_lock guard{g_pipelineMutex};
      removedPending = remove_pending_pipeline(g_priorityPipelines, hash);
      g_priorityHashes.erase(hash);
      removedPending = remove_pending_pipeline(g_backgroundPipelines, hash) || removedPending;
      if (removedPending) {
        g_pendingPipelines.erase(hash);
      }
      g_wantedPipelines.erase(hash);
      if (!error.empty()) {
        forget_pipeline_locked(type, hash);
      } else {
        auto [it, inserted] = g_pipelines.try_emplace(hash, CachedPipeline{
                                                                .pipeline = pipeline,
                                                                .firstFrameUsed = firstFrameUsed,
                                                                .create = std::move(cb),
                                                                .lastUsed = g_pipelineClock.load(std::memory_order_relaxed),
                                                                .evictable = type == ShaderType::GX,
                                                            });
        if (!inserted && persist && firstFrameUsed < it->second.firstFrameUsed) {
          it->second.firstFrameUsed = firstFrameUsed;
        }
        if (inserted) {
          ++createdPipelines;
        }
        if (persist) {
          cacheWrite = make_pipeline_cache_write(type, hash, config, firstFrameUsed);
        }
      }
      notifyWaiters = true;
    }
    if (!error.empty()) {
      log_failed_pipeline(hash, error);
    }
  }

  if (cacheWrite) {
    enqueue_pipeline_cache_write(std::move(*cacheWrite));
  }

  if (notifyWorker) {
    // Compiler workers and renderer waiters share this condition variable.
    g_pipelineCv.notify_all();
  }
  if (notifyWaiters) {
    g_pipelineCv.notify_all();
  }
  if (removedPending) {
    --queuedPipelines;
  }

  return hash;
}

static void pipeline_cache_abort() {
  g_pipelineCacheBroken = true;
  if (g_pipelineCacheLoadStmt != nullptr) {
    sqlite3_finalize(g_pipelineCacheLoadStmt);
    g_pipelineCacheLoadStmt = nullptr;
  }
  if (g_pipelineCacheUpsertStmt != nullptr) {
    sqlite3_finalize(g_pipelineCacheUpsertStmt);
    g_pipelineCacheUpsertStmt = nullptr;
  }
  if (g_pipelineCacheDb != nullptr) {
    sqlite3_close(g_pipelineCacheDb);
    g_pipelineCacheDb = nullptr;
  }
}

static bool write_pipeline_cache_record(const PipelineCacheWrite& write);

static std::string pipeline_cache_seed_path() {
  if (g_config.resourcesPath == nullptr || g_config.resourcesPath[0] == '\0') {
    return InitialPipelineCacheName;
  }

  std::string path{g_config.resourcesPath};
  if (path.back() != '/' && path.back() != '\\') {
    path += '/';
  }
  path += InitialPipelineCacheName;
  return path;
}

static sqlite3* open_pipeline_cache_seed_db(const std::string& path) {
  if (!register_sdl_vfs()) {
    Log.warn("Failed to register SDL pipeline cache seed VFS");
    return nullptr;
  }

  sqlite3* seedDb = nullptr;
  const auto ret =
      sqlite3_open_v2(path.c_str(), &seedDb, SQLITE_OPEN_READONLY | SQLITE_OPEN_PRIVATECACHE, SdlVfsName);
  if (ret != SQLITE_OK) {
    if (seedDb != nullptr) {
      sqlite3_close(seedDb);
    }
    Log.info("No bundled initial pipeline cache found at '{}'", path);
    return nullptr;
  }

  bool schemaMatch = false;
  const auto schemaQuery = fmt::format("SELECT 1 FROM aurora_schema WHERE value = {}", PipelineCacheSchema);
  const auto schemaRet =
      sqlite::exec(seedDb, schemaQuery.c_str(), [&schemaMatch](int, char**, char**) { schemaMatch = true; });
  if (schemaRet != SQLITE_OK) {
    Log.warn("Failed to read bundled pipeline cache schema from '{}': {}", path, sqlite3_errmsg(seedDb));
    sqlite3_close(seedDb);
    return nullptr;
  }
  if (!schemaMatch) {
    Log.warn("Bundled pipeline cache '{}' does not use schema version {}", path, PipelineCacheSchema);
    sqlite3_close(seedDb);
    return nullptr;
  }

  return seedDb;
}

static void seed_pipeline_cache() {
  if (g_pipelineCacheBroken || g_pipelineCacheDb == nullptr || g_pipelineCacheUpsertStmt == nullptr) {
    return;
  }

  const auto seedPath = pipeline_cache_seed_path();
  // The bundled list changes only with an app update, but merging it rewrote all its rows (30 MB on
  // the 0.5.8 list) at every start. Its size and time, as the app copied it, mark the one merged.
  int64_t fingerprint = 0;
  {
    std::error_code ec;
    const auto size = std::filesystem::file_size(seedPath, ec);
    const auto time = ec ? std::filesystem::file_time_type{} : std::filesystem::last_write_time(seedPath, ec);
    if (!ec) {
      fingerprint = static_cast<int64_t>(size) * 1000003 ^ static_cast<int64_t>(time.time_since_epoch().count());
    }
  }
  if (fingerprint != 0) {
    sqlite::exec(g_pipelineCacheDb,
                 "CREATE TABLE IF NOT EXISTS pipeline_cache_seed (id INTEGER PRIMARY KEY, fingerprint INTEGER NOT NULL)");
    bool merged = false;
    const auto query = fmt::format("SELECT 1 FROM pipeline_cache_seed WHERE id = 0 AND fingerprint = {}", fingerprint);
    sqlite::exec(g_pipelineCacheDb, query.c_str(), [&merged](int, char**, char**) { merged = true; });
    if (merged) {
      Log.info("Bundled pipeline cache '{}' already merged", seedPath);
      return;
    }
  }
  const auto seedStart = std::chrono::steady_clock::now();
  sqlite3* seedDb = open_pipeline_cache_seed_db(seedPath);
  if (seedDb == nullptr) {
    return;
  }

  sqlite3_stmt* seedStmt = nullptr;
  auto closeSeed = [&] {
    if (seedStmt != nullptr) {
      sqlite3_finalize(seedStmt);
      seedStmt = nullptr;
    }
    sqlite3_close(seedDb);
  };

  auto ret = sqlite3_prepare_v3(seedDb,
                                "SELECT type, hash, config_version, config_size, config, first_frame_used "
                                "FROM pipeline_cache",
                                -1, 0, &seedStmt, nullptr);
  if (ret != SQLITE_OK) {
    Log.warn("Failed to read bundled pipeline cache rows from '{}': {}", seedPath, sqlite3_errmsg(seedDb));
    closeSeed();
    return;
  }

  bool writeFailed = false;
  bool readFailed = false;
  uint32_t mergedRows = 0;
  uint32_t skippedRows = 0;
  {
    sqlite::Transaction tx(g_pipelineCacheDb, Log, true);
    if (!tx) {
      Log.error("Failed to begin pipeline cache seed transaction");
      closeSeed();
      pipeline_cache_abort();
      return;
    }

    while ((ret = sqlite3_step(seedStmt)) == SQLITE_ROW) {
      const auto typeValue = sqlite3_column_int(seedStmt, 0);
      const auto hashValue = sqlite3_column_int64(seedStmt, 1);
      const auto configVersionValue = sqlite3_column_int(seedStmt, 2);
      const auto configSizeValue = sqlite3_column_int(seedStmt, 3);
      const auto* configBlob = static_cast<const uint8_t*>(sqlite3_column_blob(seedStmt, 4));
      const auto configBlobSize = sqlite3_column_bytes(seedStmt, 4);
      const auto firstFrameUsedValue = sqlite3_column_int64(seedStmt, 5);
      constexpr auto MaxShaderTypeValue = std::numeric_limits<std::underlying_type_t<ShaderType>>::max();
      if (typeValue < 0 || typeValue > MaxShaderTypeValue || configVersionValue < 0 || configSizeValue < 0 ||
          configSizeValue != configBlobSize || (configBlobSize > 0 && configBlob == nullptr) ||
          firstFrameUsedValue < 0 || firstFrameUsedValue > std::numeric_limits<uint32_t>::max()) {
        ++skippedRows;
        continue;
      }

      PipelineCacheWrite write{
          .type = static_cast<ShaderType>(typeValue),
          .hash = static_cast<PipelineRef>(hashValue),
          .configVersion = static_cast<uint32_t>(configVersionValue),
          .config = ByteBuffer(static_cast<size_t>(configBlobSize)),
          .firstFrameUsed = static_cast<uint32_t>(firstFrameUsedValue),
      };
      if (configBlobSize > 0) {
        std::memcpy(write.config.data(), configBlob, static_cast<size_t>(configBlobSize));
      }

      if (!write_pipeline_cache_record(write)) {
        writeFailed = true;
        break;
      }
      ++mergedRows;
    }

    if (!writeFailed && ret != SQLITE_DONE) {
      Log.warn("Failed while reading bundled pipeline cache rows from '{}': {}", seedPath, sqlite3_errmsg(seedDb));
      readFailed = true;
    }

    if (!writeFailed && !readFailed) {
      tx.commit();
    }
  }

  closeSeed();

  if (writeFailed) {
    pipeline_cache_abort();
    return;
  }

  if (!readFailed) {
    if (fingerprint != 0) {
      const auto mark = fmt::format("INSERT OR REPLACE INTO pipeline_cache_seed (id, fingerprint) VALUES (0, {})",
                                    fingerprint);
      sqlite::exec(g_pipelineCacheDb, mark.c_str());
    }
    Log.info("Seeded pipeline cache from '{}' ({} rows merged, {} rows skipped) in {} ms", seedPath, mergedRows,
             skippedRows,
             std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - seedStart)
                 .count());
  }
}

static bool prepare_pipeline_cache_db() {
  if (g_pipelineCacheBroken) {
    return false;
  }
  if (g_pipelineCacheDb != nullptr) {
    return true;
  }

  const auto path = fs_path_to_string(fs_path_from_string(g_config.pipelineCachePath) / "pipeline_cache.db");
  auto ret = sqlite3_open(path.c_str(), &g_pipelineCacheDb);
  if (ret != SQLITE_OK) {
    Log.error("Failed to open pipeline cache database: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return false;
  }

  ret = sqlite::exec(g_pipelineCacheDb, "PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;");
  if (ret != SQLITE_OK) {
    Log.error("Failed to set pipeline cache pragmas: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return false;
  }

  bool schemaFailed = false;
  {
    sqlite::Transaction tx(g_pipelineCacheDb, Log, true);
    if (!tx) {
      Log.error("Failed to begin pipeline cache schema transaction");
      schemaFailed = true;
    } else {
      ret = sqlite::exec(g_pipelineCacheDb, "CREATE TABLE IF NOT EXISTS aurora_schema(value INTEGER);");
      if (ret != SQLITE_OK) {
        Log.error("Failed to create pipeline cache schema table: {}", sqlite3_errmsg(g_pipelineCacheDb));
        schemaFailed = true;
      }
    }

    bool schemaMatch = false;
    if (!schemaFailed) {
      const auto schemaQuery = fmt::format("SELECT 1 FROM aurora_schema WHERE value = {}", PipelineCacheSchema);
      ret = sqlite::exec(g_pipelineCacheDb, schemaQuery.c_str(),
                         [&schemaMatch](int, char**, char**) { schemaMatch = true; });
      if (ret != SQLITE_OK) {
        Log.error("Failed to read pipeline cache schema version: {}", sqlite3_errmsg(g_pipelineCacheDb));
        schemaFailed = true;
      }
    }

    if (!schemaFailed && !schemaMatch) {
      const auto schemaSql = fmt::format(
          R"(DROP TABLE IF EXISTS pipeline_cache;
CREATE TABLE pipeline_cache (
  type INTEGER NOT NULL,
  hash INTEGER NOT NULL,
  config_version INTEGER NOT NULL,
  config_size INTEGER NOT NULL,
  config BLOB NOT NULL,
  first_frame_used INTEGER NOT NULL,
  PRIMARY KEY (type, hash)
);
CREATE INDEX pipeline_cache_load_order_idx
  ON pipeline_cache(type, config_version, first_frame_used);
DELETE FROM aurora_schema;
INSERT INTO aurora_schema VALUES ({});)",
          PipelineCacheSchema);
      ret = sqlite::exec(g_pipelineCacheDb, schemaSql.c_str());
      if (ret != SQLITE_OK) {
        Log.error("Failed to initialize pipeline cache schema: {}", sqlite3_errmsg(g_pipelineCacheDb));
        schemaFailed = true;
      }
    }

    if (!schemaFailed) {
      tx.commit();
    }
  }

  if (schemaFailed) {
    pipeline_cache_abort();
    return false;
  }

  ret = sqlite3_prepare_v3(g_pipelineCacheDb,
                           "SELECT hash, config, first_frame_used FROM pipeline_cache "
                           "WHERE type = ? AND config_version = ? "
                           "ORDER BY first_frame_used ASC, rowid ASC",
                           -1, SQLITE_PREPARE_PERSISTENT, &g_pipelineCacheLoadStmt, nullptr);
  if (ret != SQLITE_OK) {
    Log.error("Failed to prepare pipeline cache load statement: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return false;
  }

  ret = sqlite3_prepare_v3(
      g_pipelineCacheDb,
      "INSERT INTO pipeline_cache (type, hash, config_version, config_size, config, first_frame_used) "
      "VALUES (?, ?, ?, ?, ?, ?) "
      "ON CONFLICT(type, hash) DO UPDATE SET "
      "config_version = excluded.config_version, "
      "config_size = excluded.config_size, "
      "config = excluded.config, "
      "first_frame_used = MIN(pipeline_cache.first_frame_used, excluded.first_frame_used)",
      -1, SQLITE_PREPARE_PERSISTENT, &g_pipelineCacheUpsertStmt, nullptr);
  if (ret != SQLITE_OK) {
    Log.error("Failed to prepare pipeline cache upsert statement: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return false;
  }

  seed_pipeline_cache();
  if (g_pipelineCacheBroken) {
    return false;
  }

  return true;
}

static void prune_old_pipeline_cache_versions() {
  if (!prepare_pipeline_cache_db()) {
    return;
  }

  const auto clearDelete = fmt::format("DELETE FROM pipeline_cache WHERE type = {} AND config_version < {}",
                                       underlying(ShaderType::Clear), clear::ClearPipelineConfigVersion);
  auto ret = sqlite::exec(g_pipelineCacheDb, clearDelete.c_str());
  if (ret != SQLITE_OK) {
    Log.error("Failed to prune clear pipeline cache rows: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return;
  }

  const auto gxDelete = fmt::format("DELETE FROM pipeline_cache WHERE type = {} AND config_version < {}",
                                    underlying(ShaderType::GX), gx::GXPipelineConfigVersion);
  ret = sqlite::exec(g_pipelineCacheDb, gxDelete.c_str());
  if (ret != SQLITE_OK) {
    Log.error("Failed to prune GX pipeline cache rows: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
  }
}

static bool write_pipeline_cache_record(const PipelineCacheWrite& write) {
  if (write.remove) {
    const auto sql = fmt::format("DELETE FROM pipeline_cache WHERE type = {} AND hash = {}", underlying(write.type),
                                 static_cast<int64_t>(write.hash));
    if (sqlite::exec(g_pipelineCacheDb, sql.c_str()) != SQLITE_OK) {
      Log.error("Failed to remove a pipeline cache row: {}", sqlite3_errmsg(g_pipelineCacheDb));
      return false;
    }
    return true;
  }
  const auto fail = [&]() {
    sqlite3_reset(g_pipelineCacheUpsertStmt);
    sqlite3_clear_bindings(g_pipelineCacheUpsertStmt);
    return false;
  };

  auto ret = sqlite3_bind_int(g_pipelineCacheUpsertStmt, 1, underlying(write.type));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache type: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }
  ret = sqlite3_bind_int64(g_pipelineCacheUpsertStmt, 2, static_cast<sqlite3_int64>(write.hash));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache hash: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }
  ret = sqlite3_bind_int(g_pipelineCacheUpsertStmt, 3, static_cast<int>(write.configVersion));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache config version: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }
  ret = sqlite3_bind_int(g_pipelineCacheUpsertStmt, 4, static_cast<int>(write.config.size()));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache config size: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }
  ret = sqlite3_bind_blob64(g_pipelineCacheUpsertStmt, 5, write.config.data(), write.config.size(), SQLITE_TRANSIENT);
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache config blob: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }
  ret = sqlite3_bind_int64(g_pipelineCacheUpsertStmt, 6, static_cast<sqlite3_int64>(write.firstFrameUsed));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache first-frame-used: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }

  ret = sqlite3_step(g_pipelineCacheUpsertStmt);
  if (ret != SQLITE_DONE) {
    Log.error("Failed to upsert pipeline cache row: {}", sqlite3_errmsg(g_pipelineCacheDb));
    return fail();
  }

  sqlite3_reset(g_pipelineCacheUpsertStmt);
  sqlite3_clear_bindings(g_pipelineCacheUpsertStmt);
  return true;
}

static void pipeline_cache_writer() {
#ifdef TRACY_ENABLE
  tracy::SetThreadName("Pipeline cache writer thread");
#endif

  while (true) {
    std::deque<PipelineCacheWrite> batch;
    {
      std::unique_lock lock{g_pipelineCacheWriterMutex};
      g_pipelineCacheWriterCv.wait(lock,
                                   [] { return g_pipelineCacheWriterStop || !g_pipelineCacheWriteQueue.empty(); });
      if (g_pipelineCacheWriterStop && g_pipelineCacheWriteQueue.empty()) {
        return;
      }
      batch.swap(g_pipelineCacheWriteQueue);
      g_pipelineCachePendingWrites.clear();
    }

    bool writeFailed = false;
    {
      sqlite::Transaction tx(g_pipelineCacheDb, Log, true);
      if (!tx) {
        Log.error("Failed to begin pipeline cache write transaction");
        writeFailed = true;
      } else {
        for (const auto& write : batch) {
          if (!write_pipeline_cache_record(write)) {
            writeFailed = true;
            break;
          }
        }

        if (!writeFailed) {
          tx.commit();
        }
      }
    }

    if (writeFailed) {
      pipeline_cache_abort();
      return;
    }
  }
}

// Boot prewarm telemetry: how long the cached-recipe rebuild takes and how well the
// Dawn blob cache served it. Logged once, when the launch queue first drains.
static std::atomic_bool g_prewarmActive{false};
static std::chrono::steady_clock::time_point g_prewarmStart{};
static uint32_t g_prewarmCount = 0;


static void note_pipeline_queue_drained() {
  if (!g_prewarmActive.exchange(false, std::memory_order_acq_rel)) {
    return;
  }
  // Persist the monolithic Vulkan pipeline cache once after boot prewarm only; doing it on
  // every drained burst stalls the device lock mid-race. Later first-use compiles are
  // covered by the shutdown serialize.
  webgpu::serialize_pipeline_caches();
  const auto elapsed =
      std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - g_prewarmStart);
  const auto stats = webgpu::blob_cache_stats();
  Log.info("Pipeline prewarm finished: {} pipelines in {:.1f} s (Dawn blob cache: {}/{} hits, {} stores, {:.1f} MiB "
           "loaded)",
           g_prewarmCount, elapsed.count() / 1000.0, stats.hits, stats.lookups, stats.stores,
           static_cast<double>(stats.hitBytes) / (1024.0 * 1024.0));
}

// Crash guard for the driver's shader compiler (1.0.6-dev9): each worker notes the pipeline it hands
// the driver in a shared map of pipeline_cache.db-building, which the kernel keeps when the process
// dies. The next start adds what it finds there to pipeline_cache.db-skip, and those pipelines stay
// out of the prewarm from then on (a draw that needs one still builds it, except on the drivers of
// never_built). An ADVAN S50 (PowerVR
// BXM-8-256, Vulkan 1.1.170) crashed in the driver's compiler (libufwriter.so) during the boot
// prewarm (1.0.5). A swipe out of Recents mid-build costs only a few pipelines built when first
// drawn instead. Clear Shader Cache deletes both files (DevTools, names starting pipeline_cache.db).
//
// Slot i holds the pipeline worker i is building (WGSL, SPIR-V, then the driver); slot
// PipelineBuildSlots + i the same pipeline while it is inside the driver (vkCreateGraphicsPipelines,
// marked by the Vulkan backend on PowerVR, aurora_pipeline_driver_mark). With one build in the driver
// at a time the other worker's pipeline was only being prepared, yet both went to the skip list: an
// OPPO A16 (GE8320) added two or three pipelines at each of six crashes (1.0.7), and which one the
// compiler crashed on could not be told. Where a start finds a mark, only the marked pipeline is left
// out.
constexpr size_t PipelineBuildSlots = 32;
// Behind them one word: 1 while the render passes run free of the build lock (aurora_render_passes_free).
constexpr size_t PassesFreeWord = 2 * PipelineBuildSlots;
constexpr size_t PipelineBuildWords = PassesFreeWord + 1;
constexpr size_t MaxSkippedPipelines = 512;
static volatile uint64_t* g_pipelineBuildSlots = nullptr;
static std::atomic_uint32_t g_nextPipelineBuildSlot{0};
static absl::flat_hash_set<PipelineRef> g_skippedPipelines;
// This worker's slot and the pipeline it is building, for the driver mark.
static thread_local volatile uint64_t* t_pipelineBuildSlot = nullptr;
static thread_local uint64_t t_pipelineBuildHash = 0;
static std::mutex g_skipFileMutex;
static std::string g_skipFilePath;  // set before the workers start (open_pipeline_build_guard)

// Where nothing builds behind the game (PowerVR B-Series on Vulkan 1.1/1.2, aurora_serial_pipeline_builds) a
// pipeline that was in it when the app last stopped is never built again: its draws are skipped. An
// ADVAN S50 (BXM-8-256, Vulkan 1.1.170) crashed in the driver's compiler on two nearly identical
// pipelines of one scene (1.0.6.1), so building them when first drawn would crash there again. One a
// swipe out of Recents interrupted stays out too, until Clear Shader Cache. The set is filled before
// the workers and the first draw (initialize_pipeline_cache) and only read after.
static bool never_built(PipelineRef hash) {
  return !g_skippedPipelines.empty() && g_skippedPipelines.contains(hash) && aurora_serial_pipeline_builds();
}

static void open_pipeline_build_guard() {
#if defined(__linux__)
  if (g_pipelineBuildSlots != nullptr || g_config.pipelineCachePath == nullptr || g_config.pipelineCachePath[0] == '\0') {
    return;
  }
  const auto dir = fs_path_from_string(g_config.pipelineCachePath);
  const auto skipPath = fs_path_to_string(dir / "pipeline_cache.db-skip");
  // 1.0.7.3: a PowerVR on a Vulkan 1.3 driver builds one pipeline at a time and marks it in the driver.
  // Before, four workers raced inside its compiler (Scudo aborts on a Xiaomi 24094RAD4G and an Infinix
  // X6851, 1.0.7.1/1.0.7.2) and each crash put two unmarked pipelines on the skip list and counted toward
  // the background stop; with the stop working now, never_built() would drop their draws for good (the
  // Infinix had 29 and pipeline_cache.db-nobg3). Those records start over once (pipeline_cache.db-guard).
  bool resetGuard = false;
  {
    const auto guardPath = fs_path_to_string(dir / "pipeline_cache.db-guard");
    unsigned version = 0;
    if (std::FILE* f = std::fopen(guardPath.c_str(), "r")) {
      if (std::fscanf(f, "%u", &version) != 1) version = 0;
      std::fclose(f);
    }
    if (version < 2) {
      resetGuard = webgpu::g_powervrVulkan13;
      if (resetGuard) {
        std::error_code ec;
        for (const char* name : {"pipeline_cache.db-skip", "pipeline_cache.db-crashes", "pipeline_cache.db-nobg3"}) {
          std::filesystem::remove(dir / name, ec);
        }
        Log.warn("Pipeline crash guard: the skip list, crash count and background stop from before 1.0.7.3 are "
                 "cleared (PowerVR, Vulkan 1.3: they came from four builds racing in the driver)");
      }
      if (std::FILE* f = std::fopen(guardPath.c_str(), "w")) {
        std::fprintf(f, "2\n");
        std::fclose(f);
      }
    }
  }
  if (std::FILE* f = std::fopen(skipPath.c_str(), "r")) {
    unsigned long long hash = 0;
    while (g_skippedPipelines.size() < MaxSkippedPipelines && std::fscanf(f, "%llx", &hash) == 1) {
      g_skippedPipelines.insert(static_cast<PipelineRef>(hash));
    }
    std::fclose(f);
  }
  const auto buildPath = fs_path_to_string(dir / "pipeline_cache.db-building");
  const int fd = open(buildPath.c_str(), O_RDWR | O_CREAT | O_CLOEXEC, 0600);
  if (fd < 0) {
    return;
  }
  // The building slots, then the driver marks (a file from before 1.0.7 grows by zeros).
  constexpr size_t bytes = PipelineBuildWords * sizeof(uint64_t);
  void* map = MAP_FAILED;
  if (ftruncate(fd, bytes) == 0) {
    map = mmap(nullptr, bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  }
  close(fd);
  if (map == MAP_FAILED) {
    return;
  }
  auto* slots = static_cast<volatile uint64_t*>(map);
  g_skipFilePath = skipPath;
  size_t marked = 0;
  for (size_t i = 0; i < PipelineBuildSlots; ++i) {
    marked += slots[PipelineBuildSlots + i] != 0 ? 1 : 0;
  }
  // Every PowerVR marks the pipeline inside the driver (1.0.7.3, serial builds on every driver). A crash with
  // no mark there came from outside the compiler (an OPPO A54's libsrv_um crash at the first frame): the
  // pipelines being prepared are kept, and it neither counts toward the background stop nor turns the float
  // TEV forms off.
  const bool marksActive = webgpu::g_powervrVulkan;
  size_t found = 0;
  size_t prepared = 0;
  std::FILE* skipFile = nullptr;
  for (size_t i = 0; i < PipelineBuildSlots; ++i) {
    const auto building = static_cast<PipelineRef>(slots[i]);
    const auto inDriver = static_cast<PipelineRef>(slots[PipelineBuildSlots + i]);
    slots[i] = 0;
    slots[PipelineBuildSlots + i] = 0;
    if (resetGuard) {
      continue;  // the last run before 1.0.7.3: unmarked, from the race
    }
    // With a mark, the pipelines the other workers were preparing stay in the prewarm.
    const auto hash = marked > 0 ? inDriver : marksActive ? PipelineRef{0} : building;
    if (marked > 0 && building != 0 && inDriver == 0) {
      ++prepared;
      Log.info("Pipeline 0x{:x} was being prepared, not in the driver, when the app last stopped: kept",
               static_cast<uint64_t>(building));
    }
    if (hash == 0) {
      continue;
    }
    ++found;
    if (marked > 0) {
      Log.warn("Pipeline 0x{:x} was inside the driver when the app last stopped", static_cast<uint64_t>(hash));
    }
    if (g_skippedPipelines.size() < MaxSkippedPipelines && g_skippedPipelines.insert(hash).second) {
      if (skipFile == nullptr) skipFile = std::fopen(skipPath.c_str(), "a");
      if (skipFile != nullptr) std::fprintf(skipFile, "%016llx\n", static_cast<unsigned long long>(hash));
    }
  }
  if (skipFile != nullptr) std::fclose(skipFile);
  if (found > 0) {
    Log.warn("{} pipeline(s) were in the driver when the app last stopped: left out of the prewarm ({} in all{})",
             found, g_skippedPipelines.size(),
             marked > 0 ? fmt::format(", {} being prepared kept", prepared) : std::string(", none marked"));
  }
  // PowerVR on the default float TEV/texcoords (webgpu::g_floatTevFallback): a compiler crash here (a
  // pipeline inside the driver at a native crash) or a failed build (aurora_pipeline_driver_failed) turns
  // them off for good on this phone, before anything is built: the integer forms of 1.0.6 and 1.0.7-dev19,
  // which an OPPO A16 (GE8320) played without a problem. The shader generation changes with them, so the
  // boot build starts again once. pipeline_cache.db-inttev keeps it; Clear Shader Cache removes it.
  {
    const auto intTevPath = fs_path_to_string(dir / "pipeline_cache.db-inttev");
    bool intTev = false;
    if (std::FILE* f = std::fopen(intTevPath.c_str(), "r")) {
      std::fclose(f);
      intTev = true;
    } else if (const char* crashed = std::getenv("AURORA_LAST_EXIT_CRASHED");
               found > 0 && crashed != nullptr && crashed[0] == '1' && webgpu::g_floatTevFallback) {
      if (std::FILE* marker = std::fopen(intTevPath.c_str(), "w")) std::fclose(marker);
      intTev = true;
    }
    if (intTev && webgpu::g_floatTevFallback) {
      webgpu::g_fastTev = false;
      webgpu::g_fastTexcoords = false;
      webgpu::g_floatTevFallback = false;
      Log.warn("GX TEV: 8-bit integer and texcoords s24 on this phone from now on: its shader compiler crashed or "
               "failed on the float forms (pipeline_cache.db-inttev)");
    }
  }
  // The render passes ran free of the build lock (PassBuildLock::Default) and the last run ended in a native crash with a build
  // in the driver: a pass that was new to the driver may have compiled beside it, and its compiler is not safe from two threads
  // (a TECNO BG7, GE8320, Vulkan 1.1.170, at nearly every start of 1.0.8.1). From this start on they wait on this phone. The crash
  // stands for that and does not count toward the background stop below. pipeline_cache.db-passlock keeps it; Clear Shader Cache
  // removes it. AURORA_VK_PASS_LOCK wins.
  bool passesLockedNow = false;
  {
    const auto passLockPath = fs_path_to_string(dir / "pipeline_cache.db-passlock");
    const char* crashed = std::getenv("AURORA_LAST_EXIT_CRASHED");
    bool lockPasses = false;
    if (std::FILE* f = std::fopen(passLockPath.c_str(), "r")) {
      std::fclose(f);
      lockPasses = true;
    } else if (found > 0 && crashed != nullptr && crashed[0] == '1' && slots[PassesFreeWord] == 1) {
      if (std::FILE* marker = std::fopen(passLockPath.c_str(), "w")) std::fclose(marker);
      lockPasses = passesLockedNow = true;
    }
    if (lockPasses && aurora_lock_render_passes()) {
      Log.warn("Render passes of a new kind wait for the pipeline builds on this phone{}: the driver's shader compiler crashed "
               "while they did not (pipeline_cache.db-passlock)", passesLockedNow ? " from now on" : "");
    }
    slots[PassesFreeWord] = aurora_render_passes_free() ? 1 : 0;
  }
  // Pipelines inside the driver when the last run ended in a native crash (AURORA_LAST_EXIT_CRASHED, from the
  // app's exit reasons; a swipe out of Recents mid-build leaves them there too, without the crash): the
  // compiler crashed here. The guard now names only that pipeline and a failed build is no longer fatal, so
  // one crash no longer stops the background build: building at draw time instead ran an OPPO A16's battles
  // (GE8320) at 1-4 fps for minutes, each build ~300 ms and holding up the frame worker (1.0.7.1-test2).
  // After a third such crash PowerVR Rogue stops building behind the game for good, as B-Series does from
  // the start. pipeline_cache.db-crashes counts them and pipeline_cache.db-nobg3 keeps the stop; Clear Shader
  // Cache removes both (names starting pipeline_cache.db). The test builds' one-crash marker goes.
  std::error_code markerError;
  std::filesystem::remove(dir / "pipeline_cache.db-nobg", markerError);
  const auto noBackgroundPath = fs_path_to_string(dir / "pipeline_cache.db-nobg3");
  const auto crashesPath = fs_path_to_string(dir / "pipeline_cache.db-crashes");
  bool stopBackground = false;
  if (std::FILE* f = std::fopen(noBackgroundPath.c_str(), "r")) {
    std::fclose(f);
    stopBackground = true;
  } else if (const char* crashed = std::getenv("AURORA_LAST_EXIT_CRASHED");
             found > 0 && !passesLockedNow && crashed != nullptr && crashed[0] == '1') {
    unsigned crashes = 0;
    if (std::FILE* f = std::fopen(crashesPath.c_str(), "r")) {
      if (std::fscanf(f, "%u", &crashes) != 1) crashes = 0;
      std::fclose(f);
    }
    ++crashes;
    if (std::FILE* f = std::fopen(crashesPath.c_str(), "w")) {
      std::fprintf(f, "%u\n", crashes);
      std::fclose(f);
    }
    Log.warn("The driver's shader compiler crashed here ({} of 3 before the background build stops)", crashes);
    if (crashes >= 3) {
      if (std::FILE* marker = std::fopen(noBackgroundPath.c_str(), "w")) std::fclose(marker);
      stopBackground = true;
    }
  }
  if (stopBackground) {
    aurora_stop_background_pipeline_builds();
  }
  g_pipelineBuildSlots = slots;
#endif
}

static void close_pipeline_build_guard() {
#if defined(__linux__)
  if (g_pipelineBuildSlots != nullptr) {
    munmap(const_cast<uint64_t*>(g_pipelineBuildSlots), PipelineBuildWords * sizeof(uint64_t));
    g_pipelineBuildSlots = nullptr;
  }
#endif
}

} // namespace aurora::gfx

// The Vulkan backend, around its driver calls for a pipeline on PowerVR (vk_webgpu.cpp): this worker's
// pipeline is inside the driver (true) or out of it again (false). Other threads have no slot.
extern "C" void aurora_pipeline_driver_mark(bool inDriver) {
  using namespace aurora::gfx;
  if (volatile uint64_t* slot = t_pipelineBuildSlot; slot != nullptr) {
    slot[PipelineBuildSlots] = inDriver ? t_pipelineBuildHash : 0;
  }
}

// The driver failed to build this worker's pipeline where that is not fatal (PowerVR on Vulkan 1.1/1.2):
// it goes to pipeline_cache.db-skip now, so later starts leave it out of the prewarm. The set this start
// reads stays as it was (read without a lock).
extern "C" void aurora_pipeline_driver_failed() {
  using namespace aurora::gfx;
  if (t_pipelineBuildSlot == nullptr || g_skipFilePath.empty()) {
    return;
  }
  std::lock_guard lock{g_skipFileMutex};
  if (std::FILE* f = std::fopen(g_skipFilePath.c_str(), "a")) {
    std::fprintf(f, "%016llx\n", static_cast<unsigned long long>(t_pipelineBuildHash));
    std::fclose(f);
  }
  Log.warn("Pipeline 0x{:x}: the driver failed to build it; left out of later prewarms",
           static_cast<uint64_t>(t_pipelineBuildHash));
  // PowerVR on the default float TEV: the next start uses the integer forms (see open_pipeline_build_guard).
  // Not this run: the workers read the flags while they build.
  if (aurora::webgpu::g_floatTevFallback && g_skipFilePath.size() > 4) {
    const std::string intTevPath = g_skipFilePath.substr(0, g_skipFilePath.size() - 4) + "inttev";
    if (std::FILE* marker = std::fopen(intTevPath.c_str(), "w")) std::fclose(marker);
  }
}

namespace aurora::gfx {

static void compile_pending_pipeline(PendingPipeline pending) {
  std::string error;
  auto result = create_checked(pending.create, error);
  bool counted = true;
  {
    std::lock_guard lock{g_pipelineMutex};
    g_buildingPipelines.erase(pending.hash);
    g_buildStarts.erase(pending.hash);
    counted = g_givenUpPipelines.erase(pending.hash) == 0;
    const bool keep = g_wantedPipelines.erase(pending.hash) > 0 || pending.keep;
    if (!error.empty()) {
      forget_pipeline_locked(pending.evictable ? ShaderType::GX : ShaderType::Clear, pending.hash);
    } else {
      g_warmPipelines.insert(pending.hash);
      if (!counted) {
        g_failedPipelines.erase(pending.hash);  // it was only very slow
      }
    }
    if (keep && error.empty()) {
      const auto [_, inserted] =
          g_pipelines.try_emplace(pending.hash, CachedPipeline{
                                                    .pipeline = std::move(result),
                                                    .firstFrameUsed = pending.firstFrameUsed,
                                                    .create = std::move(pending.create),
                                                    .lastUsed = g_pipelineClock.load(std::memory_order_relaxed),
                                                    .evictable = pending.evictable,
                                                });
      if (inserted) {
        ++createdPipelines;
      }
    }
    g_pendingPipelines.erase(pending.hash);
  }
  result = {};  // a warm-only build: the caches have it now
  if (!error.empty()) {
    log_failed_pipeline(pending.hash, error);
  }
  g_pipelineCv.notify_all();
  if (!counted) {
    return;  // give_up_stuck_pipelines did
  }
  --queuedPipelines;
  if (queuedPipelines.load() == 0) {
    note_pipeline_queue_drained();
  }
}

#if defined(__linux__)
// The cores with the lowest maximum frequency (big.LITTLE's small ones); none when all are alike.
static std::vector<int> little_cores() {
  std::vector<std::pair<int, long>> cores;
  const int count = static_cast<int>(std::max(1u, std::thread::hardware_concurrency()));
  for (int c = 0; c < count; ++c) {
    const std::string path = "/sys/devices/system/cpu/cpu" + std::to_string(c) + "/cpufreq/cpuinfo_max_freq";
    if (std::FILE* f = std::fopen(path.c_str(), "r")) {
      long khz = 0;
      if (std::fscanf(f, "%ld", &khz) == 1 && khz > 0) {
        cores.emplace_back(c, khz);
      }
      std::fclose(f);
    }
  }
  std::vector<int> little;
  if (cores.empty()) {
    return little;
  }
  const auto [lo, hi] = std::minmax_element(cores.begin(), cores.end(),
                                            [](const auto& x, const auto& y) { return x.second < y.second; });
  if (lo->second == hi->second) {
    return little;
  }
  for (const auto& [core, khz] : cores) {
    if (khz == lo->second) {
      little.push_back(core);
    }
  }
  return little;
}

// Draw-time workers sit just under the game (nice 5). Background workers take the lowest CPU and
// I/O priority and stay on the small cores, so a full build behind the game leaves the big cores to
// the game, GX and render threads and to the thread that delivers touch and gamepad input. With all
// six workers at nice 10 on every core, a dialog waiting for A ignored it for minutes (0.5.8, Poco X6).
static void configure_pipeline_worker(bool background) {
  setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), background ? 19 : 5);  // this thread only
  if (!background) {
    return;
  }
  syscall(SYS_ioprio_set, 1 /* IOPRIO_WHO_PROCESS */, 0, (2 << 13) | 7);  // best effort, lowest level
  const auto little = little_cores();
  if (!little.empty()) {
    cpu_set_t set;
    CPU_ZERO(&set);
    for (const int core : little) {
      CPU_SET(core, &set);
    }
    sched_setaffinity(0, sizeof(set), &set);
  }
}
#endif

static void pipeline_worker(bool background) {
#ifdef TRACY_ENABLE
  tracy::SetThreadName(background ? "Pipeline background thread" : "Pipeline compilation thread");
#endif
#if defined(__linux__)
  pthread_setname_np(pthread_self(), background ? "AuroraPipeBg" : "AuroraPipeline");
  configure_pipeline_worker(background);
#endif
  const uint32_t buildSlot = g_nextPipelineBuildSlot.fetch_add(1);
  volatile uint64_t* const slot =
      g_pipelineBuildSlots != nullptr && buildSlot < PipelineBuildSlots ? &g_pipelineBuildSlots[buildSlot] : nullptr;

  while (true) {
    PendingPipeline pending;
    {
      std::unique_lock lock{g_pipelineMutex};
      const auto takesPriority = [background] {
        return !g_priorityPipelines.empty() && (!background || g_priorityPipelines.size() > PriorityBurst);
      };
      g_pipelineCv.wait(lock, [&] {
        return g_pipelineThreadEnd || takesPriority() || (background && !g_backgroundPipelines.empty());
      });
      if (g_pipelineThreadEnd) {
        return;
      }
      const bool fromPriority = takesPriority();
      auto& source = fromPriority ? g_priorityPipelines : g_backgroundPipelines;
      pending = std::move(source.front());
      source.pop_front();
      if (fromPriority) {
        g_priorityHashes.erase(pending.hash);
      }
      // The second of two jobs for one pipeline (a draw-time copy of a background one): built already.
      if (g_pipelines.contains(pending.hash) || !g_pendingPipelines.contains(pending.hash)) {
        lock.unlock();
        --queuedPipelines;
        if (queuedPipelines.load() == 0) {
          note_pipeline_queue_drained();
        }
        g_pipelineCv.notify_all();
        continue;
      }
      g_buildingPipelines.insert(pending.hash);
      g_buildStarts[pending.hash] = std::chrono::steady_clock::now();
      ++g_activePipelineCompiles;
    }
    if (slot != nullptr) *slot = pending.hash;
    t_pipelineBuildSlot = slot;
    t_pipelineBuildHash = pending.hash;
    compile_pending_pipeline(std::move(pending));
    t_pipelineBuildSlot = nullptr;
    if (slot != nullptr) {
      slot[PipelineBuildSlots] = 0;
      *slot = 0;
    }
    {
      std::lock_guard lock{g_pipelineMutex};
      --g_activePipelineCompiles;
    }
    g_pipelineCv.notify_all();
  }
}

// AURORA_GL_PIPELINE_BUDGET_MS=N, for an A/B on OpenGL ES (no pipeline threads there): the cached
// pipelines rebuilt behind the game stop for the frame once N ms went into them, one a frame at least.
// An ADVAN S50 rebuilt 3774 of them at every start, 5 a frame for 62 s, with frames of 100-412 ms.
// Pipelines a draw waits for still go up to 5 a frame. Unset or 0: 5 a frame, as before.
static double gl_pipeline_budget_ms() {
  static const double budget = [] {
    const char* v = std::getenv("AURORA_GL_PIPELINE_BUDGET_MS");
    return v != nullptr ? std::max(0.0, std::atof(v)) : 0.0;
  }();
  return budget;
}

static void build_synchronous_pipelines_for_frame() {
  const double budgetMs = gl_pipeline_budget_ms();
  const auto start = std::chrono::steady_clock::now();
  size_t background = 0;
  while (g_pipelinesPerFrame < BuildPipelinesPerFrame) {
    PendingPipeline pending;
    {
      std::lock_guard lock{g_pipelineMutex};
      if (g_priorityPipelines.empty() && g_backgroundPipelines.empty()) {
        return;
      }
      const bool priority = !g_priorityPipelines.empty();
      if (!priority && budgetMs > 0.0 && background > 0 &&
          std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count() >= budgetMs) {
        return;
      }
      auto& source = priority ? g_priorityPipelines : g_backgroundPipelines;
      pending = std::move(source.front());
      source.pop_front();
      background += priority ? 0 : 1;
    }
    compile_pending_pipeline(std::move(pending));
    ++g_pipelinesPerFrame;
  }
}

static size_t pipeline_worker_count() {
  const size_t logicalProcessors = std::thread::hardware_concurrency();
  if (logicalProcessors == 0) {
    return 1;
  }
  const size_t availableWorkers =
      logicalProcessors > ReservedLogicalProcessors ? logicalProcessors - ReservedLogicalProcessors : 1;
  return std::clamp(availableWorkers, size_t{1}, MaxPipelineWorkers);
}

template <typename PipelineConfig, typename CreateFn>
static void load_pipeline_cache_entries(ShaderType type, uint32_t configVersion, CreateFn&& create) {
  if (!prepare_pipeline_cache_db()) {
    return;
  }

  auto ret = sqlite3_bind_int(g_pipelineCacheLoadStmt, 1, underlying(type));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache load type: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return;
  }
  ret = sqlite3_bind_int(g_pipelineCacheLoadStmt, 2, static_cast<int>(configVersion));
  if (ret != SQLITE_OK) {
    Log.error("Failed to bind pipeline cache load config version: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
    return;
  }

  uint32_t skipped = 0;
  uint32_t unsupported = 0;
  while ((ret = sqlite3_step(g_pipelineCacheLoadStmt)) == SQLITE_ROW) {
    const auto storedHash = static_cast<PipelineRef>(sqlite3_column_int64(g_pipelineCacheLoadStmt, 0));
    const auto* configBlob = static_cast<const uint8_t*>(sqlite3_column_blob(g_pipelineCacheLoadStmt, 1));
    const auto configSize = sqlite3_column_bytes(g_pipelineCacheLoadStmt, 1);
    const auto firstFrameUsed = static_cast<uint32_t>(sqlite3_column_int64(g_pipelineCacheLoadStmt, 2));
    if (configSize != static_cast<int>(sizeof(PipelineConfig)) || (configSize != 0 && configBlob == nullptr)) {
      continue;
    }
    if (xxh3_hash_s(configBlob, static_cast<size_t>(configSize), static_cast<HashType>(type)) != storedHash) {
      Log.warn("Skipping cached pipeline configuration with mismatched content hash");
      continue;
    }
    PipelineConfig config;
    std::memcpy(&config, configBlob, sizeof(config));
    if (config.version != configVersion) {
      continue;
    }
    if constexpr (std::is_same_v<PipelineConfig, gx::PipelineConfig>) {
      if (!gx::valid_pipeline_config(config)) {
        Log.warn("Skipping invalid cached GX pipeline configuration");
        continue;
      }
      // Rows written before the alpha references left the key (gx.hpp alpha_compare_key) collapse
      // into one pipeline per shader here; find_pipeline_impl drops the duplicates.
      config.shaderConfig.alphaCompare = gx::alpha_compare_key(config.shaderConfig.alphaCompare);
      // The player's settings key the pipelines too (Disable Fog, the vertex loader the GPU needs):
      // built as this start draws them, and rows that become alike merge in find_pipeline_impl. The
      // stored row keeps its own key (no write back).
      gx::apply_setting_keys(config);
      // Vertex pulling on a GPU without vertex storage buffers cannot link, and a link failure is fatal
      // (Mali-G52 OpenGL ES, 2026-11-26): never built, its draws are skipped too.
      if (gx::pipeline_unsupported(config)) {
        ++unsupported;
        continue;
      }
    }

    const PipelineRef hash = xxh3_hash(config, static_cast<HashType>(type));
    if (g_skippedPipelines.contains(hash)) {
      ++skipped;
      continue;
    }
    if (hash != storedHash) {
      std::scoped_lock guard{g_pipelineMutex};
      g_storedRows[hash].push_back(storedHash);
    }
    if (g_lazyPipelines && type == ShaderType::GX) {
      std::scoped_lock guard{g_pipelineMutex};
      if (g_dormantHashes.insert(hash).second) {
        g_dormantPipelines.push_back(PendingPipeline{
            .hash = hash,
            .firstFrameUsed = firstFrameUsed,
            .create = [=] { return create(config); },
            .evictable = true,
        });
      }
      continue;
    }
    find_pipeline_impl(type, config, [=] { return create(config); }, false, firstFrameUsed);
  }

  if (ret != SQLITE_DONE) {
    Log.error("Failed to read pipeline cache rows: {}", sqlite3_errmsg(g_pipelineCacheDb));
    pipeline_cache_abort();
  }
  if (skipped > 0) {
    Log.info("Left {} cached pipeline(s) out (pipeline_cache.db-skip): built when first drawn", skipped);
  }
  if (unsupported > 0) {
    Log.warn("Left {} cached pipeline(s) out: this GPU has no vertex storage buffers for them", unsupported);
  }

  sqlite3_reset(g_pipelineCacheLoadStmt);
  sqlite3_clear_bindings(g_pipelineCacheLoadStmt);
}

static void load_pipeline_cache() {
  if (!prepare_pipeline_cache_db()) {
    return;
  }
  prune_old_pipeline_cache_versions();
  if (g_pipelineCacheBroken) {
    return;
  }
  load_pipeline_cache_entries<clear::PipelineConfig>(ShaderType::Clear, clear::ClearPipelineConfigVersion,
                                                     clear::create_pipeline);
  load_pipeline_cache_entries<gx::PipelineConfig>(ShaderType::GX, gx::GXPipelineConfigVersion,
                                                  gx::create_pipeline);
  const auto queued = queuedPipelines.load();
  if (queued > 0) {
    g_prewarmCount = queued;
    g_prewarmStart = std::chrono::steady_clock::now();
    g_prewarmActive.store(true, std::memory_order_release);
  }
}

static void start_pipeline_cache_writer() {
  if (!prepare_pipeline_cache_db()) {
    return;
  }

  g_pipelineCacheWriterStop = false;
  g_pipelineCacheWriterThread = std::thread(pipeline_cache_writer);
}

static void stop_pipeline_cache_writer() {
  if (g_pipelineCacheWriterThread.joinable()) {
    {
      std::lock_guard lock{g_pipelineCacheWriterMutex};
      g_pipelineCacheWriterStop = true;
    }
    g_pipelineCacheWriterCv.notify_one();
    g_pipelineCacheWriterThread.join();
  } else {
    g_pipelineCacheWriterStop = false;
  }

  g_pipelineCacheWriteQueue.clear();
  g_pipelineCachePendingWrites.clear();
}

template <>
PipelineRef find_pipeline(ShaderType type, const clear::PipelineConfig& config, NewPipelineCallback&& cb) {
  return find_pipeline_impl(type, config, std::move(cb), true, std::nullopt);
}

template <>
PipelineRef find_pipeline(ShaderType type, const gx::PipelineConfig& config, NewPipelineCallback&& cb) {
  return find_pipeline_impl(type, config, std::move(cb), true, std::nullopt);
}

void initialize_pipeline_cache() {
  g_pipelineCacheBroken = false;
  g_pipelineCacheWriterStop = false;
  g_pipelineFrameActive = false;
  g_pipelineThreadEnd = false;
  g_activePipelineCompiles = 0;
  // Before the workers start: each takes a slot of the map as it starts.
  g_nextPipelineBuildSlot = 0;
  open_pipeline_build_guard();

  if (webgpu::g_backendType == wgpu::BackendType::OpenGL || webgpu::g_backendType == wgpu::BackendType::OpenGLES ||
      webgpu::g_backendType == wgpu::BackendType::WebGPU) {
    g_hasPipelineThread = false;
  } else {
    g_hasPipelineThread = true;
    // Background workers: two on Android, on the small cores. Two built 8,400 cold shaders in about
    // 10 minutes on a Poco X6 with the game at 53-58 fps; four (every small core) took 5.7 minutes but
    // the game thread's CPU time per frame tripled (shared L3 and memory, driver locks) and the intro
    // movie stuttered at 26-39 fps (0.6.0-dev4d). Elsewhere the rest of the pool.
    // AURORA_PIPELINE_BG_WORKERS overrides it.
#if defined(__ANDROID__)
    size_t backgroundWorkers = 2;
#else
    size_t backgroundWorkers = std::max<size_t>(1, pipeline_worker_count() > PriorityPipelineWorkers
                                                       ? pipeline_worker_count() - PriorityPipelineWorkers
                                                       : 1);
#endif
    if (const char* env = std::getenv("AURORA_PIPELINE_BG_WORKERS")) {
      backgroundWorkers = std::clamp<size_t>(std::strtoul(env, nullptr, 10), 1, MaxPipelineWorkers);
    }
    g_pipelineThreads.reserve(PriorityPipelineWorkers + backgroundWorkers);
    for (size_t i = 0; i < PriorityPipelineWorkers; ++i) {
      g_pipelineThreads.emplace_back(pipeline_worker, false);
    }
    for (size_t i = 0; i < backgroundWorkers; ++i) {
      g_pipelineThreads.emplace_back(pipeline_worker, true);
    }
    Log.info("Enabled {} draw-time and {} background pipeline workers", PriorityPipelineWorkers, backgroundWorkers);
  }

  // On demand where worker threads build pipelines; AURORA_PIPELINE_LAZY=0 builds every cached one
  // at start as before.
  {
    const char* lazy = std::getenv("AURORA_PIPELINE_LAZY");
    g_lazyPipelines = g_hasPipelineThread && (lazy == nullptr || lazy[0] != '0');
  }
  // Disable Fog before the cached rows load: the app sets it through JNI too, which may only arrive
  // after this, so it passes it at start as well.
  if (const char* env = std::getenv("AURORA_DISABLE_FOG"); env != nullptr && env[0] != '\0') {
    aurora_set_disable_fog(env[0] == '1');
  }
  load_pipeline_cache();
  if (!g_pipelineCacheBroken) {
    start_pipeline_cache_writer();
  }
}

void shutdown_pipeline_cache() {
  if (g_hasPipelineThread) {
    {
      std::lock_guard lock{g_pipelineMutex};
      g_pipelineThreadEnd = true;
    }
    g_pipelineCv.notify_all();
    for (auto& thread : g_pipelineThreads) {
      thread.join();
    }
  }
  g_pipelineThreads.clear();
  g_hasPipelineThread = false;
  g_activePipelineCompiles = 0;
  close_pipeline_build_guard();

  stop_pipeline_cache_writer();
  pipeline_cache_abort();
  g_pipelineCacheBroken = false;
  g_pipelineFrameActive = false;
  g_pipelinesPerFrame = 0;
  g_pipelines.clear();
  g_evictedPipelines.clear();
  g_priorityPipelines.clear();
  g_backgroundPipelines.clear();
  g_pendingPipelines.clear();
  g_failedPipelines.clear();
  g_givenUpPipelines.clear();
  g_buildStarts.clear();
  g_storedRows.clear();

  queuedPipelines = 0;
  createdPipelines = 0;
}

void begin_pipeline_frame() {
  g_pipelineClock.fetch_add(1, std::memory_order_relaxed);
  g_pipelineFrameActive = true;
  if (!g_hasPipelineThread) {
    g_pipelinesPerFrame = 0;
  }
}

void end_pipeline_frame() {
  g_pipelineFrameActive = false;
  if (!g_hasPipelineThread) {
    build_synchronous_pipelines_for_frame();
  }
}

void set_skip_unready_pipelines(bool enabled) noexcept {
  g_skipUnreadyGxPipelines.store(enabled, std::memory_order_relaxed);
}

bool skip_unready_pipelines() noexcept { return g_skipUnreadyGxPipelines.load(std::memory_order_relaxed); }

uint32_t queued_pipeline_count() noexcept {
#if defined(__cpp_lib_atomic_ref)
  return queuedPipelines.load(std::memory_order_relaxed);
#else
  return queuedPipelines.load();
#endif
}

// A pipeline the residency cap let go of, asked for by a draw again: queued for the draw-time workers from
// its recipe. True if it is pending now. Caller holds g_pipelineMutex and notifies g_pipelineCv after.
static bool requeue_evicted_locked(PipelineRef ref) {
  const auto it = g_evictedPipelines.find(ref);
  if (it == g_evictedPipelines.end()) {
    return false;
  }
  PendingPipeline pending = std::move(it->second);
  g_evictedPipelines.erase(it);
  if (!g_pendingPipelines.insert(ref).second) {
    return true;
  }
  pending.keep = true;
  g_priorityHashes.insert(ref);
  g_priorityPipelines.push_back(std::move(pending));
  ++queuedPipelines;
  g_pipelinesRebuilt.fetch_add(1, std::memory_order_relaxed);
  return true;
}

bool try_pipeline(PipelineRef ref, wgpu::RenderPipeline& pipeline) {
  bool requeued = false;
  {
    std::scoped_lock lock{g_pipelineMutex};
    const auto it = g_pipelines.find(ref);
    if (it != g_pipelines.end()) {
      it->second.lastUsed = g_pipelineClock.load(std::memory_order_relaxed);
      pipeline = it->second.pipeline;
      return true;
    }
    requeued = requeue_evicted_locked(ref);
  }
  if (requeued) {
    g_pipelineCv.notify_all();
  }
  return false;
}

// Lets go of GX pipelines no draw has bound for a while (CachedPipeline::create keeps the recipe). Level 0
// (every couple of seconds): only above the cap, those idle for AURORA_PIPELINE_IDLE_S (60 s at 30 fps, in
// frames), down to 7/8 of it. Level 1 (the system's memory warning): idle 20 s, down to half. 2-3 (out of
// memory): every one idle for 5 s. The cap: AURORA_PIPELINE_CAP, else 1024 on a phone with 4 GB or less, else
// none.
uint32_t trim_pipelines(int level, bool lowRam) noexcept {
  static const uint32_t s_cap = [lowRam] {
    const char* env = std::getenv("AURORA_PIPELINE_CAP");
    return env != nullptr && *env != '\0' ? static_cast<uint32_t>(std::strtoul(env, nullptr, 10))
                                          : (lowRam ? 1024u : 0u);
  }();
  static const uint32_t s_idle = [] {
    const char* env = std::getenv("AURORA_PIPELINE_IDLE_S");
    const long v = env != nullptr ? std::strtol(env, nullptr, 10) : 0;
    return v > 0 ? static_cast<uint32_t>(v) : 60u;
  }();
  size_t target = 0;
  uint32_t minIdle = 5 * PipelineClockPerSecond;
  if (level <= 0) {
    if (s_cap == 0) {
      return 0;
    }
    target = s_cap - s_cap / 8;
    minIdle = s_idle * PipelineClockPerSecond;
  } else if (level == 1) {
    minIdle = std::min<uint32_t>(s_idle, 20) * PipelineClockPerSecond;
  }
  std::vector<wgpu::RenderPipeline> released;
  {
    std::scoped_lock lock{g_pipelineMutex};
    if (level <= 0 && g_pipelines.size() <= s_cap) {
      return 0;
    }
    if (level == 1) {
      target = g_pipelines.size() / 2;
    }
    const uint32_t now = g_pipelineClock.load(std::memory_order_relaxed);
    std::vector<std::pair<uint32_t, PipelineRef>> idle;
    for (const auto& [hash, entry] : g_pipelines) {
      if (entry.evictable && entry.create && entry.lastUsed + minIdle <= now) {
        idle.emplace_back(entry.lastUsed, hash);
      }
    }
    std::sort(idle.begin(), idle.end());
    for (const auto& [lastUsed, hash] : idle) {
      if (g_pipelines.size() <= target) {
        break;
      }
      const auto it = g_pipelines.find(hash);
      released.push_back(std::move(it->second.pipeline));
      g_evictedPipelines.insert_or_assign(hash, PendingPipeline{
                                                    .hash = hash,
                                                    .firstFrameUsed = it->second.firstFrameUsed,
                                                    .create = std::move(it->second.create),
                                                    .evictable = true,
                                                });
      g_pipelines.erase(it);
    }
  }
  g_pipelinesEvicted.fetch_add(released.size(), std::memory_order_relaxed);
  return static_cast<uint32_t>(released.size());  // the pipelines go with `released`, outside the lock
}

PipelineResidency pipeline_residency() noexcept {
  std::scoped_lock lock{g_pipelineMutex};
  return {
      .live = static_cast<uint32_t>(g_pipelines.size()),
      .evicted = static_cast<uint32_t>(g_evictedPipelines.size()),
      .pending = static_cast<uint32_t>(g_pendingPipelines.size()),
      .evictedTotal = g_pipelinesEvicted.load(std::memory_order_relaxed),
      .rebuiltTotal = g_pipelinesRebuilt.load(std::memory_order_relaxed),
  };
}

static bool wait_pipeline_impl(PipelineRef ref, wgpu::RenderPipeline& pipeline, bool fatalIfMissing,
                               bool persistentPass) {
  if (never_built(ref)) {
    return false;  // skipped, never fatal: it is not built on this driver (never_built)
  }
  std::unique_lock lock{g_pipelineMutex};
  if (!g_pipelines.contains(ref) && requeue_evicted_locked(ref)) {
    g_pipelineCv.notify_all();
  }
  if (!g_pipelines.contains(ref) && g_pendingPipelines.contains(ref)) {
    ZoneScopedN("wait_pipeline");
    const auto finished = [ref] {
      return g_pipelines.contains(ref) || !g_pendingPipelines.contains(ref) || g_pipelineThreadEnd;
    };
    if (persistentPass) {
      if (promote_pending_pipeline_for_wait(ref)) {
        g_pipelineCv.notify_all();
      }
      // A persistent resolve is the last chance to produce its texture, so timing out here corrupts it
      // permanently. Only a pass marked requireReadyPipelines takes this path.
    }
    g_pipelineCv.wait(lock, finished);
  }
  if (g_failedPipelines.contains(ref)) {
    return false;  // it can't be built (compile_pending_pipeline said so): skipped, never fatal
  }
  const auto it = g_pipelines.find(ref);
  if (it == g_pipelines.end()) {
    lock.unlock();
    if (fatalIfMissing) {
      Log.fatal("Pipeline 0x{:x} is unavailable at its ordered draw boundary", static_cast<uint64_t>(ref));
    }
    Log.error("Pipeline 0x{:x} is unavailable for a persistent resolve pass; dropping its draw",
              static_cast<uint64_t>(ref));
    return false;
  }
  it->second.lastUsed = g_pipelineClock.load(std::memory_order_relaxed);
  pipeline = it->second.pipeline;
  return true;
}

bool wait_pipeline(PipelineRef ref, wgpu::RenderPipeline& pipeline) {
  return wait_pipeline_impl(ref, pipeline, true, false);
}

// A draw whose pipeline is still building waits for it a little, from a budget of a few ms per
// 16 ms (AURORA_PIPELINE_WAIT_MS, 6 by default, as gu-native's Android build does), then is skipped
// for this frame. Built from the caches a pipeline takes about 4 ms, so most first uses now show at
// once instead of a frame or more later.
// A burst of first uses (a scene change: battle to cutscene and back, a stage start) ran through that
// budget at once and left objects missing for frames: 1045 draws skipped in one cutscene start on a
// Poco X6, and longer on a low-end phone, where a pipeline takes 10-30 ms even from the caches (1.0.7
// user report). After a 16 ms window with 8 or more skipped draws the budget is
// AURORA_PIPELINE_BURST_MS (20, 0 = off) for the next second: the change runs a little slower and its
// objects show.
bool wait_pipeline_briefly(PipelineRef ref, wgpu::RenderPipeline& pipeline) {
  static const auto budget = std::chrono::milliseconds([] {
    const char* env = std::getenv("AURORA_PIPELINE_WAIT_MS");
    return env != nullptr ? std::clamp(std::atoi(env), 0, 50) : 6;
  }());
  static const auto burstBudget = std::chrono::milliseconds([] {
    const char* env = std::getenv("AURORA_PIPELINE_BURST_MS");
    return env != nullptr ? std::clamp(std::atoi(env), 0, 50) : 20;
  }());
  static std::chrono::steady_clock::time_point s_window{};
  static std::chrono::nanoseconds s_left{};
  static uint32_t s_windowSkips = 0;
  static std::chrono::steady_clock::time_point s_burstUntil{};
  // Every 30 s with any: draws that waited for their pipeline, how long, and those skipped.
  static uint32_t s_waited = 0, s_skipped = 0;
  static std::chrono::nanoseconds s_waitedFor{};
  static std::chrono::steady_clock::time_point s_logged = std::chrono::steady_clock::now();
  const auto note = [](bool ready, std::chrono::nanoseconds waited) {
    ++(ready ? s_waited : s_skipped);
    s_windowSkips += ready ? 0u : 1u;
    s_waitedFor += waited;
    const auto now = std::chrono::steady_clock::now();
    if (now - s_logged >= std::chrono::seconds(30)) {
      Log.info("On-demand pipelines: {} draws waited ({:.1f} ms in all), {} skipped a frame", s_waited,
               s_waitedFor.count() / 1e6, s_skipped);
      s_logged = now;
      s_waited = s_skipped = 0;
      s_waitedFor = {};
    }
  };
  std::unique_lock lock{g_pipelineMutex};
  if (const auto ready = g_pipelines.find(ref); ready != g_pipelines.end()) {
    ready->second.lastUsed = g_pipelineClock.load(std::memory_order_relaxed);
    pipeline = ready->second.pipeline;  // finished since bind_pipeline's try_pipeline
    return true;
  }
  if (!g_pendingPipelines.contains(ref)) {
    if (!requeue_evicted_locked(ref)) {
      return false;
    }
    g_pipelineCv.notify_all();
  }
  if (budget.count() == 0 || !g_warmPipelines.contains(ref)) {
    note(false, {});  // cold: building takes 10+ frames, waiting would only slow this one
    return false;
  }
  const auto now = std::chrono::steady_clock::now();
  if (now - s_window >= std::chrono::milliseconds(16)) {
    if (s_windowSkips >= 8 && burstBudget > budget) {
      s_burstUntil = now + std::chrono::seconds(1);
    }
    s_windowSkips = 0;
    s_window = now;
    s_left = now < s_burstUntil ? burstBudget : budget;
  }
  if (s_left.count() <= 0) {
    note(false, {});
    return false;
  }
  if (promote_pending_pipeline_for_wait(ref)) {
    g_pipelineCv.notify_all();
  }
  g_pipelineCv.wait_until(lock, now + s_left, [ref] {
    return g_pipelines.contains(ref) || !g_pendingPipelines.contains(ref) || g_pipelineThreadEnd;
  });
  const auto waited = std::chrono::steady_clock::now() - now;
  s_left -= waited;
  const auto it = g_pipelines.find(ref);
  note(it != g_pipelines.end(), waited);
  if (it == g_pipelines.end()) {
    return false;
  }
  it->second.lastUsed = g_pipelineClock.load(std::memory_order_relaxed);
  pipeline = it->second.pipeline;
  return true;
}

void discard_cached_pipelines() {
  std::scoped_lock guard{g_pipelineMutex};
  g_warmPipelines.insert(g_dormantHashes.begin(), g_dormantHashes.end());
  g_dormantPipelines = {};
  g_dormantHashes = {};
}

uint32_t dormant_pipeline_count() noexcept {
  std::scoped_lock guard{g_pipelineMutex};
  return static_cast<uint32_t>(g_dormantPipelines.size());
}

// Queues every dormant cached pipeline in the background (the boot hold). keep = false builds them
// only to fill the caches: a draw that needs one later builds it again in a few ms, and memory holds
// only what is drawn.
uint32_t prewarm_cached_pipelines(bool keep) {
  uint32_t queued = 0;
  {
    std::scoped_lock guard{g_pipelineMutex};
    std::stable_sort(g_dormantPipelines.begin(), g_dormantPipelines.end(),
                     [](const PendingPipeline& a, const PendingPipeline& b) { return a.firstFrameUsed < b.firstFrameUsed; });
    for (auto& pending : g_dormantPipelines) {
      if (g_pipelines.contains(pending.hash) || g_pendingPipelines.contains(pending.hash)) {
        continue;
      }
      pending.keep = keep;
      g_pendingPipelines.insert(pending.hash);
      g_backgroundPipelines.emplace_back(std::move(pending));
      ++queuedPipelines;
      ++queued;
    }
    g_dormantPipelines.clear();
    g_dormantHashes.clear();
    if (queued > 0) {
      g_prewarmCount = queued;
      g_prewarmStart = std::chrono::steady_clock::now();
      g_prewarmActive.store(true, std::memory_order_release);
    }
  }
  g_pipelineCv.notify_all();
  Log.info("Prewarming {} cached pipelines ({})", queued, keep ? "kept" : "to fill the caches only");
  return queued;
}

bool wait_pipeline_for_persistent_pass(PipelineRef ref, wgpu::RenderPipeline& pipeline) {
  return wait_pipeline_impl(ref, pipeline, false, true);
}

bool note_pipeline_build_error(std::string_view message) noexcept {
  if (t_pipelineBuildError == nullptr) {
    return false;
  }
  if (t_pipelineBuildError->empty()) {
    *t_pipelineBuildError = message.empty() ? std::string_view{"no message"} : message;
    Log.warn("A pipeline's build has an error: {}", message.substr(0, message.find('\n')));
  }
  return true;
}

bool pipeline_build_failed() noexcept { return t_pipelineBuildError != nullptr && !t_pipelineBuildError->empty(); }

uint32_t give_up_stuck_pipelines(uint32_t seconds) {
  std::vector<PipelineRef> stuck;
  {
    std::scoped_lock guard{g_pipelineMutex};
    const auto now = std::chrono::steady_clock::now();
    for (const auto& [hash, since] : g_buildStarts) {
      if (now - since >= std::chrono::seconds(seconds) && g_givenUpPipelines.insert(hash).second) {
        stuck.push_back(hash);
      }
    }
    for (const PipelineRef hash : stuck) {
      g_pendingPipelines.erase(hash);
      forget_pipeline_locked(ShaderType::GX, hash);
      --queuedPipelines;
    }
  }
  for (const PipelineRef hash : stuck) {
    Log.warn("Pipeline 0x{:x} is not built after {} s: nothing waits for it any more, and it leaves the shader cache",
             static_cast<uint64_t>(hash), seconds);
  }
  if (!stuck.empty()) {
    g_pipelineCv.notify_all();
  }
  return static_cast<uint32_t>(stuck.size());
}

} // namespace aurora::gfx

void aurora_set_skip_unready_pipelines(const bool enabled) { aurora::gfx::set_skip_unready_pipelines(enabled); }

bool aurora_get_skip_unready_pipelines() { return aurora::gfx::skip_unready_pipelines(); }

uint32_t aurora_get_queued_pipeline_count() { return aurora::gfx::queued_pipeline_count(); }

uint32_t aurora_get_dormant_pipeline_count() { return aurora::gfx::dormant_pipeline_count(); }

void aurora_discard_cached_pipelines() { aurora::gfx::discard_cached_pipelines(); }

void aurora_save_pipeline_caches() { aurora::webgpu::serialize_pipeline_caches(); }

uint32_t aurora_prewarm_cached_pipelines(bool keep) { return aurora::gfx::prewarm_cached_pipelines(keep); }

uint32_t aurora_give_up_stuck_pipelines(uint32_t seconds) { return aurora::gfx::give_up_stuck_pipelines(seconds); }
