#pragma once
// fix/pvr-memory: memory on phones with little of it. PowerVR GE8320 phones with 3.8 GB ran out of GPU memory
// (vkQueueSubmit2 VK_ERROR_OUT_OF_DEVICE_MEMORY, 1.0.6.x to 1.0.8). This holds the low-RAM decision the caches
// size themselves by, the trims asked for when memory runs out (the Vulkan backend, the system's
// onTrimMemory) and the memory log line that shows in player logs how memory moves over a session.
#include <cstdint>

namespace aurora::memory {
// The device's RAM in MiB (0 when unknown).
uint64_t device_ram_mb() noexcept;
// 4 GB phones and smaller (at most 4608 MiB; a "4 GB" phone reports ~3800); AURORA_LOW_RAM=1/0 decides instead.
bool low_ram() noexcept;
// Called by the thread that owns the GX state, at the start of each frame end (aurora.cpp end_frame): runs a
// trim that was asked for, the periodic pipeline residency check and idle staging trim, and starts the
// memory log thread on the first call.
void frame_maintenance() noexcept;
// Wakes the log thread to write the memory lines now, with this reason (a string literal).
void log_now(const char* reason) noexcept;
void stop_monitor() noexcept;
} // namespace aurora::memory

extern "C" {
// Any thread: the GX thread drops cached textures and idle pipelines at its next frame. 1: the system warns
// that memory runs low; 2: out of memory; 3: GPU work was dropped as well (cached textures are uploaded again).
void aurora_request_memory_trim(int level);
// GameActivity.onTrimMemory's level (ComponentCallbacks2), through the runtime's JNI bridge.
void aurora_on_trim_memory(int androidLevel);
}
