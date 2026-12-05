#pragma once
// What the Vulkan backend (vk_webgpu.cpp) holds, for the memory log line (gfx/memory_guard.cpp). Plain C so
// both sides of the renamed-symbol boundary can share it.
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
  // VMA, all heaps: what its blocks reserve from the driver and what the allocations in them use.
  uint64_t vmaBlockBytes;
  uint64_t vmaAllocationBytes;
  uint32_t vmaBlocks;
  uint32_t vmaAllocations;
  // VMA's figure for heap 0 (the driver's with VK_EXT_memory_budget, VMA's own estimate without).
  uint64_t heapBudgetBytes;
  uint64_t heapUsageBytes;
  // By kind, as created through the WebGPU calls (count and bytes of their allocations).
  int64_t textures, textureBytes;      // sampled textures (game textures, copies, replacements)
  int64_t targets, targetBytes;        // render attachments (EFB, offscreen, depth)
  int64_t buffers, bufferBytes;        // buffers (the stream rings, uniform and readback buffers)
  int64_t stagingChunks, stagingBytes; // upload staging chunks, in use or idle
  int64_t stagingIdle;                 // of those, idle in the pool
  int64_t pipelines;                   // live VkPipelines (render and compute)
  int64_t commandPools;                // command pools made (one a command slot)
  int64_t descriptorPools;
  // Out-of-memory results seen and how they ended (vk_webgpu.cpp RecoverFromOom).
  uint64_t oomEvents;      // out-of-memory results from the driver (or injected)
  uint64_t oomRecovered;   // retried after freeing memory, and the retry worked
  uint64_t oomDropped;     // submissions whose GPU work was dropped (sent without command buffers)
  uint64_t oomInjected;    // of oomEvents, injected (AURORA_VK_INJECT_OOM)
} AuroraVkMemoryStats;

#ifdef __cplusplus
}
#endif
