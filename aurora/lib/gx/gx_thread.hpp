#pragma once

// Optional GX thread (BASARA_GX_THREAD=1). The producer (game) thread keeps only the __gx shadow
// registers and the FIFO write buffer; everything that decodes or consumes GX state (g_gxState, gfx
// staging, texture caches) runs on the GX thread, in submission order:
//   - FIFO bytes are handed over in chunks (drain() submits instead of decoding),
//   - void API calls that touch decoded state are posted as closures (post()),
//   - calls that return decoded state to the caller wait for the GX thread to go idle (sync()) and
//     then run on the producer; while it is idle the producer owns every GX structure.
// Off by default; with it off every function here is a no-op and offload() is false.

#include <atomic>
#include <cstdint>
#include <functional>

// on_gx_thread() compares thread pointers where the thread register holds one that is unique among
// live threads: tpidr_el0 on arm64 Linux and Android. (Apple's arm64 keeps it elsewhere.)
#if defined(__aarch64__) && defined(__linux__)
#define AURORA_GX_THREAD_TP_CHECK 1
#else
#define AURORA_GX_THREAD_TP_CHECK 0
#endif

namespace aurora::gx::thread {

// Why the producer waited for the GX thread (logged as counts).
enum class SyncReason : uint8_t {
  DrawDone,
  BeginFrame,
  EndFrame,
  Query,
  Copy,
  Settings,
  Other,
  Count,
};

namespace detail {
// enabled()'s answer once the backend is known, -1 until then.
extern std::atomic<int> g_enabledKnown;
bool enabled_slow() noexcept;
// The GX thread's thread pointer (tpidr_el0), stored by the thread itself before it runs anything;
// 0 before that, after shutdown, in the bisect modes that run items on the producer (2, 4) and with
// BASARA_GX_THREAD_TP=0. While it is 0, on_gx_thread() asks on_gx_thread_slow().
extern std::atomic<uintptr_t> g_gxThreadTp;
bool on_gx_thread_slow() noexcept;
// BASARA_GX_SYNC_AFTER's mask once read; every bit set until then, so the first call reads it.
extern std::atomic<unsigned> g_syncAfterMask;
void sync_after_slow(unsigned bit);
} // namespace detail

// Both are asked by nearly every GX call. As calls of their own (a static guard, then pthread_self
// through the PLT) they were ~1% of the game thread in a battle (OPPO A54), so the known answers
// are read inline: a load for enabled(), a load and the thread register for on_gx_thread().
inline bool enabled() noexcept {
  const int known = detail::g_enabledKnown.load(std::memory_order_relaxed);
  return known >= 0 ? known != 0 : detail::enabled_slow();
}
inline bool on_gx_thread() noexcept {
#if AURORA_GX_THREAD_TP_CHECK
  // Thread pointers are unique among live threads, and the GX thread lives until shutdown() clears
  // this, so equality means "this is the GX thread".
  if (const uintptr_t gxTp = detail::g_gxThreadTp.load(std::memory_order_relaxed); gxTp != 0) {
    return reinterpret_cast<uintptr_t>(__builtin_thread_pointer()) == gxTp;
  }
#endif
  return detail::on_gx_thread_slow();
}
// True on the producer while the GX thread is enabled: callers forward instead of running inline.
inline bool offload() noexcept { return enabled() && !on_gx_thread(); }

// Hand the producer's pending FIFO bytes to the GX thread without waiting.
void submit();
// Submit pending FIFO bytes, then run fn on the GX thread after them.
void post(std::function<void()> fn, const char* name = nullptr);
// Submit pending FIFO bytes and wait until the GX thread has run everything queued.
void sync(SyncReason reason);
// Like post(), and returns a ticket that wait_fence() can wait for without draining what is queued
// after it.
uint64_t post_fenced(std::function<void()> fn, const char* name = nullptr);
// Wait until the GX thread has finished the fenced item `ticket` (0 returns at once).
void wait_fence(uint64_t ticket, SyncReason reason);
// True once the GX thread has finished the fenced item `ticket` (0 counts as finished).
bool fence_reached(uint64_t ticket);
// A position after everything handed to the GX thread so far plus the pending FIFO bytes, without
// queuing anything (producer only; 0 when not offloading). Cheaper than post_fenced() when data the
// queued commands point at has to outlive them.
uint64_t stream_mark() noexcept;
// True once the GX thread has run everything up to `mark` (0 counts as reached).
bool stream_mark_reached(uint64_t mark) noexcept;
// Hand over the pending bytes and wait until `mark` is reached.
void wait_stream_mark(uint64_t mark, SyncReason reason);

// Producer only, while offloading: whether a forwarded state change may be written into the FIFO
// stream as a GX_LOAD_AURORA command instead of a posted closure. Not while a display list is being
// recorded (the command would wait in the list) and not in the bisect mode that runs posts on the
// producer (BASARA_GX_THREAD=2); BASARA_GX_STREAM_STATE=0 turns it off.
bool state_in_stream() noexcept;
// GX_LOAD_AURORA_CALL: runs registered callback `index` on `arg` (unknown indexes do nothing).
void run_stream_call(uint8_t index, uint32_t arg);

// Bisecting (BASARA_GX_SYNC_AFTER=mask): the producer syncs right after the call sites in `bit`
// (1 GXCallDisplayList, 2 GXEnd, 4 GXLoadTexObj, 8 every posted closure). No-op when not offloading.
enum : unsigned { kSyncAfterDisplayList = 1, kSyncAfterEnd = 2, kSyncAfterLoadTexObj = 4, kSyncAfterPost = 8 };
inline void sync_after(unsigned bit) {
  if ((detail::g_syncAfterMask.load(std::memory_order_relaxed) & bit) != 0) detail::sync_after_slow(bit);
}

// Producer only (fifo::write_data_grow): moves the pending bytes into a kept chunk of at least `needed`
// bytes; false when there is none and the buffer has to grow by itself.
bool swap_for_larger_chunk(uint32_t needed);

// The memory of the free chunks, for the memory log.
struct ChunkMemory {
  uint32_t chunks = 0;
  uint32_t large = 0; // of them, grown past fifo::kInitialCapacity
  uint64_t bytes = 0;
};
ChunkMemory chunk_memory() noexcept;

struct Stats {
  uint64_t chunks = 0;
  uint64_t closures = 0;
  uint64_t bytes = 0;
  uint64_t syncs[static_cast<int>(SyncReason::Count)] = {};
  uint64_t producerWaitNanos = 0;
  uint64_t gxBusyNanos = 0;
};
// Totals since the last call (reset on read).
Stats take_stats() noexcept;

void shutdown();

} // namespace aurora::gx::thread

#define AURORA_GX_FORWARD(...)                                                                                         \
  do {                                                                                                                 \
    if (aurora::gx::thread::offload()) {                                                                               \
      aurora::gx::thread::post([=] { __VA_ARGS__; }, #__VA_ARGS__);                                                                  \
      return;                                                                                                          \
    }                                                                                                                  \
  } while (0)

#define AURORA_GX_SYNC(reason)                                                                                         \
  do {                                                                                                                 \
    if (aurora::gx::thread::offload()) aurora::gx::thread::sync(aurora::gx::thread::SyncReason::reason);              \
  } while (0)
