#ifndef AURORA_GFX_H
#define AURORA_GFX_H

#ifdef __cplusplus
#include <cstddef>
#include <cstdint>

extern "C" {
#else
#include "stddef.h"
#include "stdint.h"
#endif

#ifndef NDEBUG
#define AURORA_GFX_DEBUG_GROUPS
#endif

void aurora_push_debug_group(const char* label);
void aurora_pop_debug_group();

typedef struct {
  uint32_t queuedPipelines;
  uint32_t createdPipelines;
  uint32_t drawCallCount;
  uint32_t mergedDrawCallCount;
  uint32_t lastVertSize;
  uint32_t lastUniformSize;
  uint32_t lastIndexSize;
  uint32_t lastStorageSize;
  uint32_t lastTextureUploadSize;
  uint32_t presentedFrameCount;
  uint32_t interpolatedFrameCount;
} AuroraStats;

typedef struct {
  uint64_t totalPresentCount;
  uint32_t sampleCount;
  double framesPerSecond;
  double averageFrameTimeMs;
  double p95FrameTimeMs;
  double jitterMs;
  // framesPerSecond with duplicated presentation slots scaled out, so this is the rate of frames
  // that carried new motion. Equal to framesPerSecond when every slot replayed real interpolation.
  double effectiveFramesPerSecond;
  // Longest gap between two frames with new motion in the last second (what a stutter feels like).
  double worstFrameTimeMs;
  // Presents with new motion since start (not duplicated slots), for exact rates over any window.
  uint64_t totalNewMotionCount;
} AuroraPresentTiming;

const AuroraStats* aurora_get_stats();
void aurora_get_present_timing(AuroraPresentTiming* timing);

// Frame worker totals since start: its cycles, its own time (seal, encode, submit, prepare), of which
// preparing the next frame (where a GPU that has fallen behind holds it), and the time the game
// thread spent waiting for it.
typedef struct {
  uint64_t cycles;
  uint64_t busyNanos;
  uint64_t prepareNanos;
  uint64_t producerWaitNanos;
  // GPU time of the presented frames and their count, from the Vulkan backend's timestamps (both 0
  // on Dawn or with AURORA_VK_GPU_TIMING=0).
  uint64_t gpuNanos;
  uint64_t gpuFrames;
  // Rendered frames the presenter threw away because Present() fell behind (any backend).
  uint64_t droppedPresents;
} AuroraFrameWorkerTotals;
void aurora_get_frame_worker_totals(AuroraFrameWorkerTotals* totals);
// One line: live host textures and the size of each texture cache.
void aurora_texture_memory_report(char* buffer, size_t size);
// The system's onTrimMemory level (Android ComponentCallbacks2): cached textures and idle pipelines are let go
// of at the next frame when memory runs low (gfx/memory_guard.cpp).
void aurora_on_trim_memory(int androidLevel);
// Any thread: 1 memory low, 2 out of memory, 3 GPU work dropped too (cached textures uploaded again).
void aurora_request_memory_trim(int level);

// Interpolation health: the per-frame fields describe the last sealed frame, the counters
// accumulate since it was configured. This answers "output FPS dropped but the game held 60".
typedef struct {
  uint32_t targetFps;          // configured target, 0 when interpolation is off
  uint32_t targetSamples;      // slots the pacing controller currently aims for
  uint32_t activeSamples;      // slots latched for the latest sealed frame
  uint32_t candidates;         // perspective draws in the latest sealed frame
  uint32_t matchable;          // candidates whose identity also existed last frame
  uint32_t matches;            // draws matched to the previous frame
  uint32_t eligible;           // latest frame inserted interpolated slots
  uint32_t replaySafe;         // latest frame could replay its command stream
  uint64_t framesSealed;
  uint64_t framesLowMatch;
  uint64_t framesReplayUnsafe;
  uint64_t slotReductions;
  uint64_t lateSealDrops;
} AuroraFrameInterpolationDiagnostics;

void aurora_get_frame_interpolation_diagnostics(AuroraFrameInterpolationDiagnostics* diagnostics);

// Generates transform-interpolated perspective frames between consecutive 60 Hz logical frames.
// Supported targets are 0 (off), 120, 180 and 240. Guest simulation and VI timing are unchanged.
void aurora_set_frame_interpolation_fps(uint32_t targetFps);
// NSMBW: V-Sync on (Fifo) or off (Immediate, else Mailbox); off by default.
void aurora_set_vsync(bool enabled);
bool aurora_get_vsync();
uint32_t aurora_get_frame_interpolation_fps();

// Newly encountered GX pipelines compile on the bounded worker queue. Draws whose pipeline is not
// ready are skipped rather than stalling submission, and pick it up once compilation finishes.
void aurora_set_skip_unready_pipelines(bool enabled);
bool aurora_get_skip_unready_pipelines();
uint32_t aurora_get_queued_pipeline_count();
// Cached pipelines not built yet (they build when a draw needs one), and building them all in the
// background: keep = false only fills the shader caches.
uint32_t aurora_get_dormant_pipeline_count();
uint32_t aurora_prewarm_cached_pipelines(bool keep);
// The dormant list is no longer needed (a warm start builds each pipeline when drawn).
void aurora_discard_cached_pipelines();
// Writes the driver's pipeline cache to disk now, from any thread (the app leaving the screen).
void aurora_save_pipeline_caches();

// Controls whether display copies bypass the Wii's vertical copy filter.
void aurora_set_disable_copy_filter(bool disabled);
bool aurora_get_disable_copy_filter();
// Settings > Performance > Disable Fog: draw without GX fog (Dolphin's Disable Fog).
void aurora_set_disable_fog(bool disabled);
bool aurora_get_disable_fog();
// The generated shaders' generation: it changes when an update makes different shaders for the same
// pipelines (a driver pipeline cache built before then does not hold them). "" for the original code.
const char* aurora_shader_generation();
// The driver's pipeline cache identity (Vulkan pipelineCacheUUID, hex); "" where unknown. A driver
// cache another driver wrote (a system update, a custom GPU driver) is ignored by this one.
const char* aurora_driver_cache_id();
// Nothing builds behind the game and a pipeline that crashed the driver is never built again: PowerVR
// B-Series on a Vulkan 1.1/1.2 driver (an ADVAN S50), whose shader compiler crashed there even one build
// at a time. False everywhere else, Rogue on the same drivers too (an OPPO A54 builds the prewarm fine;
// it still gets one build at a time inside the Vulkan backend).
bool aurora_serial_pipeline_builds();
// A PowerVR GPU on the Vulkan renderer (the boot builds its shaders on the Preparing shaders screen there).
bool aurora_gpu_is_powervr();
// The same for Rogue on those drivers once its compiler has crashed on this phone (pipeline_cache.cpp's
// crash guard, an OPPO A16): aurora_serial_pipeline_builds is true from then on. No effect elsewhere.
void aurora_stop_background_pipeline_builds();
// The renderer drawing, for logs: "vulkan" (aurora's own backend), "dawn vulkan", "opengles", "opengl",
// "null" or "other". AuroraInfo.backend stays the API asked for (Vulkan when the GPU falls back to GLES).
const char* aurora_renderer_name();
// Settings > Display > Screen Colours: brightness, contrast, saturation and gamma 0-100 (50 = as the game
// draws) and FXAA, on the copy of the picture to the screen (not with FSR or SGSR, which draw it). Any thread.
void aurora_set_color_adjust(int brightness, int contrast, int saturation, int gamma, bool fxaa);
// Settings > Performance > Reduce Effects (Experimental): skip additive 3D effect draws.
void aurora_set_reduce_effects(bool on);
bool aurora_get_reduce_effects();

// Texture mod tools, the app's Settings > Textures in the game (gfx/texture_replacement.cpp). Any thread.
// Save On-Screen Textures: every texture the next few frames draw is written as a PNG under its replacement
// name, with an index.txt (most drawn first), to <dump folder>/Snapshot_<date-time>; Dump Textures may be off.
// Copies that folder's path to `folder` (`size` bytes at most) and returns true; false when there is no dump
// folder or the last snapshot is still being taken or written.
bool aurora_texture_snapshot(char* folder, size_t size);
// -1 while a snapshot is taken or written, else the number of textures the last one wrote.
int aurora_texture_snapshot_result();
// Reload Textures, at the next draw: the texture packs are indexed again (`packs` as AuroraConfig.texturePacks;
// null keeps the list) and every replacement is dropped, so edited files show. False when texture replacement
// is off in this run (it is set up at start only).
bool aurora_reload_textures(const char* packs);
// -1 while a reload waits for the next draw, else the replacements the last one indexed.
int aurora_texture_reload_result();
// Texture Creator Mode: the packs' files are looked at every 2 s and reloaded a moment after one changes.
void aurora_set_texture_watch(bool on);

// Guest-RAM write tracking. `generation` changes whenever guest RAM covering a host range was
// written (or returns AURORA_GUEST_WRITE_UNTRACKED); `notify` reports writes aurora made itself.
#define AURORA_GUEST_WRITE_UNTRACKED UINT64_MAX
typedef uint64_t (*AuroraGuestWriteGenerationCallback)(const void* hostPtr, size_t size);
typedef void (*AuroraGuestWriteNotifyCallback)(const void* hostPtr, size_t size);
void aurora_set_guest_write_hooks(AuroraGuestWriteGenerationCallback generation,
                                  AuroraGuestWriteNotifyCallback notify);

#ifdef __cplusplus
}
#endif

#endif
