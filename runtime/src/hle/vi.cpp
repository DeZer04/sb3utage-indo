#include <sstream>
#ifdef __ANDROID__
#include <csignal>
#include <dlfcn.h>
#include <sched.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <unwind.h>
#endif
#include "frame_input.h"
#include "det_hash.h"
#include "timebase_contract.h"
#include "det_clock.h"
#include "hle_stubs.h"
#include "memory.h"
#include "abi_bridge.h"
#include "guest_interrupt_context.h"
#include "ppc_runtime.h"
#include "aurora_events.h"
#include "settings_overlay.h"
#include "fiber_manager.h"
#include "platform/host_platform.h"
#include "runtime_log.h"
#include "host_suspend.h"
#include "guest_profiler.h"
#include "cpu_boost.h"
#include "heat_guard.h"
#include "thermal.h"
#include "audio_backend.h"
#include "audio/ax_dsp.h"
#include "system_stats.h"
#include "system_bridge.h"
#include <filesystem>
#include <fstream>

#include <dolphin/gx/GXAurora.h>
#include <dolphin/vi.h>

#include <algorithm>
#include <array>
#include <cstdlib>
#include <cstring>
#include <atomic>
#include <chrono>
#include <cmath>
#include <string>
#include <unordered_map>
#include <vector>
#include <cstdint>
#include <cstdio>
#include <iostream>
#include <map>
#include <mutex>
#include <thread>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <dwmapi.h>
#elif defined(__ANDROID__)
#include <android/choreographer.h>
#include <android/looper.h>
#endif

#include <aurora/aurora.h>
#include <aurora/gfx.h>

// Forward declaration for OSWakeupThread - used to wake threads on VI retrace queue
extern "C" void OSWakeupThread_HLE_801aaaa4(CpuContext* ctx);

// Forward declaration for OSSleepThread - used by VIWaitForRetrace HLE
extern "C" void OSSleepThread_HLE_801aa9b8(CpuContext* cpu);

extern "C" uint32_t GX_HLE_TakeBreakPtCallback();
// gx_stubs.cpp: the gxhle line's counts a frame over the window, then cleared.
extern "C" void GX_HLE_TakeCounterReport(char* out, size_t size, double frames);
extern "C" bool AuroraGxThreadEnabled();
extern "C" void AuroraTakeGxThreadStats(uint64_t* chunks, uint64_t* closures, uint64_t* bytes, uint64_t* syncs,
                                        uint32_t syncCount, uint64_t* producerWaitNanos, uint64_t* gxBusyNanos);
extern "C" int g_gxFrameCount;
extern "C" int32_t OS__DisableInterrupts_801a65ac();
extern "C" int32_t OS__RestoreInterrupts_801a65d4(int32_t level);

// Aurora frame cycle tracking - needs external linkage for the GX HLE
// (declared in gx_internal.h, consumed by gx_frame.cpp). We need to call
// aurora_begin_frame() before GX commands and aurora_end_frame() after.
std::atomic_bool g_auroraFrameActive{false};
std::atomic_bool g_auroraFrameHadWork{false};

// dvd.cpp: disc reads so far, and the preload's bytes (-1 when off), for the stall watchdog.
uint32_t DvdReadCount();
int64_t DvdPreloadBytes();

namespace {

using namespace std::chrono_literals;
using Clock = std::chrono::steady_clock;

constexpr uint32_t kGuestGxRenderModeCopyBytes = 0x39;

bool ReadGuestRenderModeObj(uint32_t guestPtr, GXRenderModeObj& out) {
    if (guestPtr == 0 || !Memory::Contains(guestPtr, kGuestGxRenderModeCopyBytes)) {
        return false;
    }

    try {
        out.viTVmode = static_cast<VITVMode>(Memory::Read32(guestPtr + 0x00));
        out.fbWidth = Memory::Read16(guestPtr + 0x04);
        out.efbHeight = Memory::Read16(guestPtr + 0x06);
        out.xfbHeight = Memory::Read16(guestPtr + 0x08);
        out.viXOrigin = Memory::Read16(guestPtr + 0x0a);
        out.viYOrigin = Memory::Read16(guestPtr + 0x0c);
        out.viWidth = Memory::Read16(guestPtr + 0x0e);
        out.viHeight = Memory::Read16(guestPtr + 0x10);
        out.xFBmode = static_cast<VIXFBMode>(Memory::Read32(guestPtr + 0x14));
        out.field_rendering = Memory::Read8(guestPtr + 0x18);
        out.aa = Memory::Read8(guestPtr + 0x19);

        for (size_t i = 0; i < 12; ++i) {
            out.sample_pattern[i][0] = Memory::Read8(guestPtr + 0x1a + static_cast<uint32_t>(i * 2));
            out.sample_pattern[i][1] = Memory::Read8(guestPtr + 0x1a + static_cast<uint32_t>(i * 2) + 1);
        }
        for (size_t i = 0; i < 7; ++i) {
            out.vfilter[i] = Memory::Read8(guestPtr + 0x32 + static_cast<uint32_t>(i));
        }
    } catch (const Memory::AccessViolation&) {
        return false;
    }

    return true;
}

struct ViState {
    bool initialized = false;
    uint32_t tvFormat = 0; // VIGetTvFormat returns VI_NTSC before VIInit
    uint32_t nextFrameBuffer = 0;
    uint32_t currentFrameBuffer = 0;
    uint32_t retraceCount = 0;
    bool black = true;  // Utage: VIInit leaves the screen black
    uint32_t preRetraceCallback = 0;
    uint32_t postRetraceCallback = 0;
    uint32_t renderWidth = 640;
    uint32_t renderHeight = 480;
    uint32_t viXOrigin = 0;
    uint32_t viYOrigin = 0;
    uint32_t xfbWidth = 640;
    uint32_t xfbHeight = 480;
    bool fieldOdd = false;
    Clock::time_point lastRetrace = Clock::now();
    std::chrono::microseconds retraceInterval{16666us}; // ~60 Hz
    // Deterministic mode: the virtual tick of the last retrace (see det_clock.h); lastRetrace above
    // keeps real time for presentation only.
    uint64_t detLastRetraceTicks = 0;
    bool hasValidXfb = false; // True once we've received at least one GXCopyDisp
    uint32_t readyXfb = 0;    // XFB address from the most recent GXCopyDisp

    // VIConfigure/VISetNextFrameBuffer/VISetBlack only write pending values below; VIFlush arms them but
    // the commit happens at the next retrace, matching real VI hardware. A VIFlush called from a
    // pre-retrace callback therefore misses the imminent field and lands one field late.

    // Pending values (written by VISetNextFrameBuffer, VISetBlack, VIConfigure)
    uint32_t pendingNextFrameBuffer = 0;
    bool pendingBlack = true;
    // Matches the active-state default (NTSC before VIInit) and the pending
    // 16666us interval below; a flush before any VIConfigure must not commit
    // PAL timing onto an NTSC-interval state.
    uint32_t pendingTvFormat = 0;
    uint32_t pendingRenderWidth = 640;
    uint32_t pendingRenderHeight = 480;
    uint32_t pendingViXOrigin = 0;
    uint32_t pendingViYOrigin = 0;
    uint32_t pendingXfbWidth = 640;
    uint32_t pendingXfbHeight = 480;
    std::chrono::microseconds pendingRetraceInterval{16666us};
    // V-Sync: the interval the display lock wants for the next retrace (0 = the game's own interval).
    std::chrono::nanoseconds lockedInterval{0};
    
    // Set by VIFlush(); cleared after commit in AdvanceRetrace
    bool flushArmed = false;
};

std::mutex g_viMutex;
ViState g_vi;

// Guest-side state addresses used by the SDK's VI globals.
constexpr uint32_t kViInitializedFlagAddr   = 0x808F3B48;  // Basara (NSMBW 0x8042a7c0)  // IsInitialized (NSMBW)
constexpr uint32_t kViTvFormatAddr          = 0x808F3BB8;  // Basara (NSMBW 0x8042a830)  // CurrTvMode (NSMBW)
constexpr uint32_t kViRenderWidthAddr       = 0x8098B334;  // Basara (NSMBW 0x8038fae4)  // HorVer.DispSizeX (NSMBW)
constexpr uint32_t kViRenderHeightAddr      = 0x8098B336;  // Basara (NSMBW 0x8038fae6)  // HorVer.DispSizeY (NSMBW)
constexpr uint32_t kViXfbWidthAddr          = 0x8098B342;  // Basara (NSMBW 0x8038faf2)  // HorVer.FBSizeX (NSMBW)
constexpr uint32_t kViXfbHeightAddr         = 0x8098B34C;  // Basara (NSMBW 0x8038fafc)  // HorVer+0x1C (PanSizeY) (NSMBW)
constexpr uint32_t kViRetraceCountAddr      = 0x808F3BF4;  // Basara (NSMBW 0x8042a86c)  // retraceCount (NSMBW); // matches VIWaitForRetrace/handler
constexpr uint32_t kViTimingGuardAddr       = 0x808F3B54;  // Basara (NSMBW 0x8042a7cc)  // IsInitialized+0xC = __VIDimming_All_Clear in NSMBW (offset-matched; MKW name unverified)
constexpr uint32_t kViPreRetraceCallback    = 0x808F3BC8;  // Basara (NSMBW 0x8042a840)  // PreCB (NSMBW)
constexpr uint32_t kViPostRetraceCallback   = 0x808F3BC4;  // Basara (NSMBW 0x8042a83c)  // PostCB (NSMBW)
constexpr uint32_t kViNextFrameBufferAddr   = 0x808F3BB0;  // Basara (NSMBW 0x8042a828)  // CurrBufAddr in the SDK layout (offset-matched to MKW) (NSMBW)
constexpr uint32_t kViNextFrameBufferHwAddr = 0x8098B360;  // Basara (NSMBW 0x8038fb10)  // HorVer.bufAddr (NSMBW)
constexpr uint32_t kViRetraceQueueAddr      = 0x808F3BD0;  // Basara (NSMBW 0x8042a848)  // retraceQueue (NSMBW); // Thread queue for VIWaitForRetrace

// (MKW gated the post-retrace callback on EGG::BaseSystem::sSystem at 0x80386F60; not used for NSMBW.)

// ============================================================================
// V-Sync display lock (Windows)
// ============================================================================
// With V-Sync on, presents wait for vblank. A game clock of exactly 60.000 Hz against a display that
// really runs at 59.94 (or 179.96 / 3) drops or repeats a frame every few seconds, and a full flip
// queue makes Present block. So the VI clock runs at exactly k display periods per retrace (k = 1 on a
// 60 Hz display, 3 at 180 Hz), with its phase pulled gently toward the middle of a vblank interval so
// each frame lands on the same vblank every time. The compositor reports the display's exact period
// and the time of its last vblank. Displays with no whole fraction near 60 (75, 144 Hz) keep the
// game's own clock.

struct DisplayLock {
    bool valid = false;
    int k = 0;
    std::chrono::nanoseconds period{0};
    Clock::time_point vblank{};
    Clock::time_point lastQuery{};
    bool logged = false;
};
DisplayLock g_displayLock;  // under g_viMutex

#if defined(__ANDROID__)
// The display's vsync on Android, from the Choreographer: a thread of its own with a looper takes
// every frame callback (the vsync's CLOCK_MONOTONIC time, steady_clock's clock on Android) and the
// refresh period. Started the first time V-Sync asks for it, then runs for the process's life.
namespace AndroidVsync {
std::atomic<int64_t> g_lastVsync{0};
std::atomic<int64_t> g_period{0};         // from the refresh rate callback
std::atomic<int64_t> g_measuredPeriod{0}; // the shortest recent gap between callbacks, until then
int64_t g_previous = 0;
int64_t g_shortest = 0;
int g_gaps = 0;

void OnFrame(int64_t frameTimeNanos, void* data) {
    auto* choreographer = static_cast<AChoreographer*>(data);
    g_lastVsync.store(frameTimeNanos, std::memory_order_release);
    // Callbacks can skip vsyncs but never come closer together than one, so the shortest gap of a
    // batch is the period.
    if (g_previous != 0) {
        const int64_t gap = frameTimeNanos - g_previous;
        if (gap > 2'000'000 && (g_shortest == 0 || gap < g_shortest)) {
            g_shortest = gap;
        }
        if (++g_gaps == 32) {
            g_measuredPeriod.store(g_shortest, std::memory_order_release);
            g_gaps = 0;
            g_shortest = 0;
        }
    }
    g_previous = frameTimeNanos;
    AChoreographer_postFrameCallback64(choreographer, OnFrame, choreographer);
}

void OnRefreshRate(int64_t vsyncPeriodNanos, void*) {
    g_period.store(vsyncPeriodNanos, std::memory_order_release);
}

void Start() {
    static std::once_flag once;
    std::call_once(once, [] {
        std::thread([] {
            ALooper_prepare(0);
            AChoreographer* choreographer = AChoreographer_getInstance();
            if (choreographer == nullptr) {
                return;
            }
            // API 30; on Android 10 the period comes from the measured gaps between frame callbacks.
            using RegisterFn = void (*)(AChoreographer*, AChoreographer_refreshRateCallback, void*);
            if (const auto registerRefreshRate = reinterpret_cast<RegisterFn>(
                    dlsym(RTLD_DEFAULT, "AChoreographer_registerRefreshRateCallback"))) {
                registerRefreshRate(choreographer, OnRefreshRate, nullptr);
            }
            AChoreographer_postFrameCallback64(choreographer, OnFrame, choreographer);
            while (true) {
                ALooper_pollOnce(-1, nullptr, nullptr, nullptr);
            }
        }).detach();
    });
}

// The display period and the time of a recent vsync, once both are known.
bool Timing(int64_t* period, int64_t* vsync) {
    Start();
    *vsync = g_lastVsync.load(std::memory_order_acquire);
    *period = g_period.load(std::memory_order_acquire);
    if (*period <= 0) {
        *period = g_measuredPeriod.load(std::memory_order_acquire);
    }
    return *vsync != 0 && *period > 0;
}
} // namespace AndroidVsync
#endif

void RefreshDisplayLockLocked(Clock::time_point now) {
    DisplayLock& d = g_displayLock;
    if (!settings_overlay::VSync()) {
        d.valid = false;
        d.logged = false;
        return;
    }
    if (d.lastQuery != Clock::time_point{} && now - d.lastQuery < 250ms) {
        return;
    }
    d.lastQuery = now;
#if defined(_WIN32)
    using GetTimingFn = HRESULT(WINAPI*)(HWND, DWM_TIMING_INFO*);
    static const GetTimingFn getTiming = [] {
        HMODULE dwm = ::LoadLibraryW(L"dwmapi.dll");
        return dwm != nullptr ? reinterpret_cast<GetTimingFn>(
                                    reinterpret_cast<void*>(::GetProcAddress(dwm, "DwmGetCompositionTimingInfo")))
                              : nullptr;
    }();
    DWM_TIMING_INFO info{};
    info.cbSize = sizeof(info);
    LARGE_INTEGER frequency{}, qpcNow{};
    const HRESULT result = getTiming != nullptr ? getTiming(nullptr, &info) : E_NOTIMPL;
    if (FAILED(result) || info.qpcRefreshPeriod == 0 || !::QueryPerformanceFrequency(&frequency) ||
        !::QueryPerformanceCounter(&qpcNow)) {
        if (!d.logged) {
            d.logged = true;
            RT_LOGF(RT_TAG_VI, "V-Sync: no display timing (0x%08lX); the game keeps its own clock\n",
                    static_cast<unsigned long>(result));
        }
        d.valid = false;
        return;
    }
    const auto steadyNow = Clock::now();
    const double nsPerTick = 1e9 / static_cast<double>(frequency.QuadPart);
    const auto period = std::chrono::nanoseconds(static_cast<int64_t>(info.qpcRefreshPeriod * nsPerTick));
    const double hz = 1e9 / static_cast<double>(period.count());
    const int k = static_cast<int>(std::lround(hz / 60.0));
    d.valid = k >= 1 && k <= 8 && std::fabs(hz / k - 60.0) < 60.0 * 0.02;
    d.k = k;
    d.period = period;
    d.vblank = steadyNow - std::chrono::nanoseconds(static_cast<int64_t>(
                               static_cast<double>(qpcNow.QuadPart - static_cast<LONGLONG>(info.qpcVBlank)) * nsPerTick));
    if (!d.logged) {
        d.logged = true;
        RT_LOGF(RT_TAG_VI, "V-Sync: display %.3f Hz, %s\n", hz,
                d.valid ? (std::string("game clock locked at ") + std::to_string(k) + " refresh(es) per frame").c_str()
                        : "no whole fraction near 60 Hz; the game keeps its own clock");
    }
#elif defined(__ANDROID__)
    int64_t periodNanos = 0, vsyncNanos = 0;
    if (!AndroidVsync::Timing(&periodNanos, &vsyncNanos)) {
        d.valid = false;  // the Choreographer's first callbacks are still to come
        return;
    }
    const auto period = std::chrono::nanoseconds(periodNanos);
    const double hz = 1e9 / static_cast<double>(periodNanos);
    const int k = static_cast<int>(std::lround(hz / 60.0));
    const bool valid = k >= 1 && k <= 8 && std::fabs(hz / k - 60.0) < 60.0 * 0.02;
    // A display that changes its rate (a 120 Hz phone settling on 60) is logged again.
    if (!d.logged || valid != d.valid || k != d.k) {
        d.logged = true;
        RT_LOGF(RT_TAG_VI, "V-Sync: display %.3f Hz, %s\n", hz,
                valid ? (std::string("game clock locked at ") + std::to_string(k) + " refresh(es) per frame").c_str()
                      : "no whole fraction near 60 Hz; the game keeps its own clock");
    }
    d.valid = valid;
    d.k = k;
    d.period = period;
    d.vblank = Clock::time_point(std::chrono::nanoseconds(vsyncNanos));
#else
    d.valid = false;
#endif
}

// The interval to the retrace after `retrace`: k display periods, nudged toward the target phase.
std::chrono::nanoseconds LockedIntervalAfter(Clock::time_point retrace) {
    const DisplayLock& d = g_displayLock;
    if (!d.valid || d.period.count() <= 0) {
        return std::chrono::nanoseconds(0);
    }
    const int64_t period = d.period.count();
    // Presents go out about 6.5 ms after their retrace (aurora's kNativePresentOffsetNanos): put that
    // moment halfway between two vblanks, the most room either way.
    constexpr int64_t kPresentOffset = 6'500'000;
    int64_t target = (period / 2 - kPresentOffset) % period;
    if (target < 0) target += period;
    int64_t phase = (std::chrono::duration_cast<std::chrono::nanoseconds>(retrace - d.vblank).count()) % period;
    if (phase < 0) phase += period;
    int64_t error = phase - target;
    if (error > period / 2) error -= period;
    if (error < -period / 2) error += period;
    const int64_t correction = std::clamp<int64_t>(-error / 20, -100'000, 100'000);
    return std::chrono::nanoseconds(period * d.k + correction);
}

std::chrono::microseconds IntervalForFormat(uint32_t tvFormat) {
    // NTSC-ish defaults to 60 Hz; PAL uses 50 Hz.
    return tvFormat == 1 ? 20000us : 16666us;
}

// Shared busy-wait budget for deadline-precise sleeps (matches Aurora's
// presenter spin window). Larger windows burn a core for no visible gain.
constexpr std::chrono::microseconds kFinalSpinWindow{500};

void SleepPreciselyUntil(Clock::time_point deadline, bool finishWithSpin = false,
                         std::chrono::microseconds spinWindow = 750us) {
    const auto now = Clock::now();
    if (now >= deadline) {
        return;
    }
    const auto timerDeadline =
        finishWithSpin && deadline - now > spinWindow ? deadline - spinWindow : deadline;
#if defined(_WIN32)
#ifndef CREATE_WAITABLE_TIMER_HIGH_RESOLUTION
#define CREATE_WAITABLE_TIMER_HIGH_RESOLUTION 0x00000002
#endif
    struct HighResolutionTimer {
        HANDLE handle = CreateWaitableTimerExW(nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION,
                                               TIMER_MODIFY_STATE | SYNCHRONIZE);
        ~HighResolutionTimer() {
            if (handle != nullptr) {
                CloseHandle(handle);
            }
        }
    };
    static thread_local HighResolutionTimer timer;
    if (timer.handle != nullptr) {
        const auto remaining100ns =
            std::chrono::duration_cast<std::chrono::duration<int64_t, std::ratio<1, 10000000>>>(timerDeadline - now);
        LARGE_INTEGER due{};
        due.QuadPart = -std::max<int64_t>(remaining100ns.count(), 1);
        if (SetWaitableTimerEx(timer.handle, &due, 0, nullptr, nullptr, nullptr, 0) != FALSE) {
            WaitForSingleObject(timer.handle, INFINITE);
            if (!finishWithSpin) {
                return;
            }
        }
    }
#endif
    if (!finishWithSpin) {
        std::this_thread::sleep_until(deadline);
        return;
    }
    if (Clock::now() < timerDeadline) {
        std::this_thread::sleep_until(timerDeadline);
    }
    // This runs only for the final fraction of a VI interval. Do not yield the
    // host thread here: a scheduler quantum is larger than the remaining
    // budget and would recreate the 17-18 ms sawtooth this path removes.
    while (Clock::now() < deadline) {
#if defined(_WIN32)
        YieldProcessor();
#endif
    }
}

void ViSetR3(CpuContext* ctx, uint32_t value)
{
    if (ctx) {
        ctx->gpr[3] = value;
    }
}

void WriteGuestStateLocked() {
    try {
        Memory::Write8(kViInitializedFlagAddr, 1);
        Memory::Write8(kViTimingGuardAddr, 1);
        Memory::Write32(kViTvFormatAddr, g_vi.tvFormat);
        Memory::Write16(kViRenderWidthAddr, static_cast<uint16_t>(g_vi.renderWidth));
        Memory::Write16(kViRenderHeightAddr, static_cast<uint16_t>(g_vi.renderHeight));
        Memory::Write16(kViXfbWidthAddr, static_cast<uint16_t>(g_vi.xfbWidth));
        Memory::Write16(kViXfbHeightAddr, static_cast<uint16_t>(g_vi.xfbHeight));
        Memory::Write32(kViRetraceCountAddr, g_vi.retraceCount);
        Memory::Write32(kViPreRetraceCallback, g_vi.preRetraceCallback);
        Memory::Write32(kViPostRetraceCallback, g_vi.postRetraceCallback);
        // Write PENDING frame buffer to guest memory so SDK code sees the queued value
        Memory::Write32(kViNextFrameBufferAddr, g_vi.pendingNextFrameBuffer);
        Memory::Write32(kViNextFrameBufferHwAddr, g_vi.pendingNextFrameBuffer);
    } catch (const ::Memory::AccessViolation& e) {
        LogMemoryError(RT_TAG_VI, "WriteGuestStateLocked", e);
    }
}

// The interval to the next retrace: the display lock's while V-Sync holds one (NTSC only).
std::chrono::nanoseconds ActiveIntervalLocked() {
    if (g_vi.lockedInterval.count() > 0 && g_vi.tvFormat != 1) {
        return g_vi.lockedInterval;
    }
    return g_vi.retraceInterval;
}

uint64_t IntervalTicks(std::chrono::microseconds interval) {
    return TimeBaseContract::NanosecondsToTicks(
        static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(interval).count()));
}

void EnsureInitializedLocked() {
    if (g_vi.initialized) {
        return;
    }
    g_vi.initialized = true;
    g_vi.retraceInterval = IntervalForFormat(g_vi.tvFormat);
    g_vi.lastRetrace = Clock::now();
    g_vi.detLastRetraceTicks = DetClock::Now();
    WriteGuestStateLocked();
}

// GXRenderModeObj::viTVmode encodes the output family (0 NTSC, 1 PAL, 2 MPAL,
// 5 EURGB60) in bits [4:2].
uint32_t ExtractTvFormat(uint32_t tvMode) {
    return (tvMode >> 2) & 0x7;
}

// Re-entry guard to prevent AdvanceRetrace calling itself via OSWakeupThread -> SelectThread
static std::atomic<bool> s_inAdvanceRetrace{false};

// Set while VI_HLE_PresentFrame runs its seal/pace/pre-warm sequence. Guest callbacks
// serviced during that window (pace-loop alarms, GX timing polls) still see the stale
// hasValidXfb/g_auroraFrameActive flags; a retrace-context present fired from them would
// end the freshly pre-warmed empty frame and show it as a black frame group.
static std::atomic<bool> s_presentSequenceActive{false};

// NSMBW bring-up: frames the guest actually handed to the presenter (an XFB was ready), and a one-shot
// watchdog that dumps every guest thread's state if none arrived after 12 s and again after 30 s, so
// a boot that stalls in a wait loop shows where each thread is parked.
static std::atomic<uint32_t> s_presentedXfbFrames{0};

#ifdef __ANDROID__
// Basara bring-up: sample the guest host thread's native stack from the watchdog (no root for
// debuggerd). PCs are printed as libmain.so offsets; symbolize offline with llvm-symbolizer.
static std::atomic<pid_t> s_guestTid{0};
static uintptr_t s_samplePcs[48];
static std::atomic<int> s_sampleCount{-1};
static _Unwind_Reason_Code SampleUnwind(_Unwind_Context* uc, void* arg) {
    int& n = *static_cast<int*>(arg);
    if (n >= 48) return _URC_END_OF_STACK;
    s_samplePcs[n++] = _Unwind_GetIP(uc);
    return _URC_NO_REASON;
}
static void SampleSignalHandler(int) {
    int n = 0;
    _Unwind_Backtrace(SampleUnwind, &n);
    s_sampleCount.store(n, std::memory_order_release);
}
static void SampleGuestThread(int round) {
    const pid_t tid = s_guestTid.load();
    if (tid == 0) return;
    static bool installed = false;
    if (!installed) { installed = true; signal(SIGUSR2, SampleSignalHandler); }
    Dl_info self{};
    dladdr(reinterpret_cast<void*>(&SampleSignalHandler), &self);
    const uintptr_t base = reinterpret_cast<uintptr_t>(self.dli_fbase);
    s_sampleCount.store(-1);
    syscall(SYS_tgkill, getpid(), tid, SIGUSR2);
    for (int i = 0; i < 200 && s_sampleCount.load(std::memory_order_acquire) < 0; ++i)
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    const int n = s_sampleCount.load();
    std::ostringstream os;
    os << "[sample " << round << "] tid " << tid << ":";
    for (int i = 0; i < n; ++i) {
        const uintptr_t pc = s_samplePcs[i];
        if (pc >= base && pc - base < 0x20000000u) os << " 0x" << std::hex << (pc - base);
        else os << " ?";
    }
    RT_LOG(RT_TAG_VI) << os.str() << std::endl;
}
// Every host thread of the process: its name, state (R running, S sleeping, D in the kernel) and the CPU
// it used over one second, so a stall shows which thread spins and which waits.
static void LogHostThreads() {
    struct Sample {
        std::string name;
        char state = '?';
        unsigned long long ticks = 0;
    };
    const auto read = [] {
        std::map<int, Sample> threads;
        std::error_code ec;
        for (const auto& entry : std::filesystem::directory_iterator("/proc/self/task", ec)) {
            const std::string dir = entry.path().string();
            Sample s;
            std::ifstream comm(dir + "/comm");
            std::getline(comm, s.name);
            std::ifstream statFile(dir + "/stat");
            std::string stat;
            std::getline(statFile, stat);
            // "tid (name) S ppid ... utime stime": fields after the name's closing parenthesis.
            const size_t close = stat.rfind(')');
            if (close == std::string::npos) continue;
            std::istringstream rest(stat.substr(close + 2));
            std::string field;
            rest >> s.state;
            for (int i = 0; i < 10 && rest >> field; ++i) {
            }
            unsigned long long utime = 0, stime = 0;
            rest >> utime >> stime;
            s.ticks = utime + stime;
            threads[std::atoi(entry.path().filename().string().c_str())] = s;
        }
        return threads;
    };
    const auto before = read();
    std::this_thread::sleep_for(std::chrono::seconds(1));
    const auto after = read();
    std::ostringstream os;
    os << "[watchdog] host threads (state, cpu ticks in 1 s):";
    for (const auto& [tid, s] : after) {
        const auto it = before.find(tid);
        const unsigned long long used = it != before.end() && s.ticks >= it->second.ticks ? s.ticks - it->second.ticks : 0;
        os << ' ' << tid << ':' << s.name << ':' << s.state << ':' << used;
    }
    RT_LOG(RT_TAG_VI) << os.str() << std::endl;
}
#else
static void SampleGuestThread(int) {}
static void LogHostThreads() {}
#endif

void StartStallWatchdogOnce() {
    static std::once_flag once;
#ifdef __ANDROID__
    if (s_guestTid.load() == 0) s_guestTid.store(static_cast<pid_t>(syscall(SYS_gettid)));
#endif
    std::call_once(once, [] {
        std::thread([] {
            const auto start = std::chrono::steady_clock::now();
            for (const int seconds : {12, 20}) {
                std::this_thread::sleep_until(start + std::chrono::seconds(seconds));
                const uint32_t frames = s_presentedXfbFrames.load(std::memory_order_relaxed);
                const bool black = g_vi.black;  // racy read; diagnostics only
                // Retraces tell a stopped VI clock from a stuck game; the disc counters tell a stuck
                // host read from a game that never asks (preload -1 = off). Racy reads, diagnostics only.
                const int64_t preload = DvdPreloadBytes();
                RT_LOGF(RT_TAG_VI,
                        "[watchdog] %d s: %u guest frame(s) presented, VI black=%d, retraces %u, disc reads %u, "
                        "preload %lld MiB\n",
                        seconds, frames, black ? 1 : 0, g_vi.retraceCount, DvdReadCount(),
                        static_cast<long long>(preload < 0 ? -1 : preload >> 20));
                if (frames > 2 && !black) {  // also dump when stalled after the first frame
                    continue;
                }
                // A pause (app in the background) stops frames on purpose: not a stall.
                if (settings_overlay::BootShaderProgressVisible()) {
                    RT_LOGF(RT_TAG_VI, "[watchdog] building shaders; no stall dump\n");
                    continue;
                }
                if (HostSuspend::Paused() || HostSuspend::PausedNanoseconds() != 0) {
                    RT_LOGF(RT_TAG_VI, "[watchdog] game was paused; no stall dump\n");
                    continue;
                }
                RT_LOGF(RT_TAG_VI, "[watchdog] stalled; guest threads:\n");
                std::ostringstream dump;
                Fiber::GuestFiberManager::DumpGuestThreads(dump);
                RT_LOG(RT_TAG_VI) << dump.str() << std::endl;
                for (int round = 0; round < 6; ++round) {
                    SampleGuestThread(round);
                    std::this_thread::sleep_for(std::chrono::milliseconds(37));
                }
            }
            // Utage: later in the run as well. An OPPO A54 froze in a battle (1.0.7.1-pvr1): no frame for
            // good while the game thread still polled VI (a pause still came through) and
            // sSound::StreamThread went unserviced, with nothing in the log to say where it stood. 10 s
            // without a presented frame while running gives the guest threads, the game thread's native
            // stack and every host thread's state, twice a run at most.
            uint32_t lastFrames = s_presentedXfbFrames.load(std::memory_order_relaxed);
            uint64_t lastPaused = HostSuspend::PausedNanoseconds();
            auto lastChange = std::chrono::steady_clock::now();
            for (int dumps = 0; dumps < 2;) {
                std::this_thread::sleep_for(std::chrono::seconds(2));
                const uint32_t frames = s_presentedXfbFrames.load(std::memory_order_relaxed);
                const uint64_t paused = HostSuspend::PausedNanoseconds();
                const auto now = std::chrono::steady_clock::now();
                if (frames != lastFrames || paused != lastPaused || HostSuspend::Paused() ||
                    settings_overlay::BootShaderProgressVisible()) {
                    lastFrames = frames;
                    lastPaused = paused;
                    lastChange = now;
                    continue;
                }
                if (now - lastChange < std::chrono::seconds(10)) {
                    continue;
                }
                ++dumps;
                lastChange = now;
                RT_LOGF(RT_TAG_VI,
                        "[watchdog] no frame for 10 s while running (%u presented, retraces %u, disc reads %u); "
                        "guest threads:\n",
                        frames, g_vi.retraceCount, DvdReadCount());
                std::ostringstream dump;
                Fiber::GuestFiberManager::DumpGuestThreads(dump);
                RT_LOG(RT_TAG_VI) << dump.str() << std::endl;
                for (int round = 0; round < 6; ++round) {
                    SampleGuestThread(round);
                    std::this_thread::sleep_for(std::chrono::milliseconds(37));
                }
                LogHostThreads();
            }
        }).detach();
    });
}

// (NSMBW logged its four pre-linked boot RELs and dScene_c scene switches here, from
// __OSModuleInfoList and 0x80428730; Basara has no such RELs and 0x80428730 is its .text.)

void AdvanceRetrace(CpuContext* ctx, Clock::time_point retraceStamp, bool serviceAurora) {
    // Prevent re-entry - this can happen if OSWakeupThread triggers SelectThread
    // which goes idle and calls ProcessTimerEvents again
    if (s_inAdvanceRetrace.exchange(true)) {
        return;
    }
    StartStallWatchdogOnce();

    uint32_t preCb = 0;
    uint32_t postCb = 0;
    uint32_t retraceValue = 0;
    bool hasXfbReady = false;
    uint32_t readyXfb = 0;
    uint32_t currentFb = 0;
    bool isBlack = false;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        
        // Commit pending state if VIFlush armed it (see ViState).
        if (g_vi.flushArmed) {
            // Commit pending -> active
            g_vi.nextFrameBuffer = g_vi.pendingNextFrameBuffer;
            g_vi.black = g_vi.pendingBlack;
            g_vi.tvFormat = g_vi.pendingTvFormat;
            g_vi.renderWidth = g_vi.pendingRenderWidth;
            g_vi.renderHeight = g_vi.pendingRenderHeight;
            g_vi.viXOrigin = g_vi.pendingViXOrigin;
            g_vi.viYOrigin = g_vi.pendingViYOrigin;
            g_vi.xfbWidth = g_vi.pendingXfbWidth;
            g_vi.xfbHeight = g_vi.pendingXfbHeight;
            g_vi.retraceInterval = g_vi.pendingRetraceInterval;
            
            // Clear flush armed flag
            g_vi.flushArmed = false;
            
        }
        
        g_vi.retraceCount++;
        g_vi.fieldOdd = !g_vi.fieldOdd;
        g_vi.currentFrameBuffer = g_vi.nextFrameBuffer;
        currentFb = g_vi.currentFrameBuffer;
        g_vi.lastRetrace = retraceStamp;
        RefreshDisplayLockLocked(Clock::now());
        g_vi.lockedInterval = LockedIntervalAfter(retraceStamp);
        retraceValue = g_vi.retraceCount;
        preCb = g_vi.preRetraceCallback;
        postCb = g_vi.postRetraceCallback;
        hasXfbReady = g_vi.hasValidXfb;
        readyXfb = g_vi.readyXfb;
        isBlack = g_vi.black;
        WriteGuestStateLocked();
    }

    // Deterministic mode: this retrace starts a frame. Fingerprint guest memory as the previous
    // frame left it, then latch every channel's input for the new one before any guest code reads it.
    if (DetClock::Enabled()) {
        DetHash::OnRetrace(retraceValue);
        FrameInput::Latch(retraceValue);
    }

    // Wake up threads sleeping on the VI retrace queue (VIWaitForRetrace).
    // The retrace count has been incremented and written to guest memory.
    if (ctx) {
        // Bring-up trace: the first wakeups show whether a VIWaitForRetrace sleeper was queued and
        // whether waking it made the OS see a runnable thread.
        static int s_wakeLogs = 0;
        const bool logWake = s_wakeLogs < 6;
        uint32_t queueHead = 0;
        if (logWake) {
            Memory::TryRead32(kViRetraceQueueAddr, queueHead);
        }
        ctx->gpr[3] = kViRetraceQueueAddr;
        OSWakeupThread_HLE_801aaaa4(ctx);
        if (logWake) {
            ++s_wakeLogs;
            uint32_t runQueueBits = 0;
            Memory::TryRead32(0x808F3A60u, runQueueBits);  // RunQueueBits (Basara)
            RT_LOGF(RT_TAG_VI, "[retrace %u] woke retrace queue (head 0x%08X) -> RunQueueBits 0x%08X\n",
                    retraceValue, queueHead, runQueueBits);
        }
    }

    if (serviceAurora) {
        // Process window events (but don't present - that happens in GXCopyDisp)
        UpdateAuroraAndProcessEvents();

        // Start a new Aurora frame if one isn't already active
        if (!g_auroraFrameActive.load(std::memory_order_acquire)) {
            if (BeginAuroraFrame()) {
                g_auroraFrameActive.store(true, std::memory_order_release);
            }
        }
    }

    static int s_cbLogs = 0;  // Basara bring-up
    if (s_cbLogs < 6) {
        RT_LOGF(RT_TAG_VI, "[retrace %u] preCb=0x%08X postCb=0x%08X\n", retraceValue, preCb, postCb);
    }
    if (ctx) {
        // Basara: GX breakpoint interrupt, see GX_HLE_TakeBreakPtCallback (gx_stubs.cpp).
        if (const uint32_t bpCb = GX_HLE_TakeBreakPtCallback()) {
            InvokeIndirectCpu(bpCb, ctx);
        }
        ctx->gpr[3] = retraceValue;
        if (preCb) {
            InvokeIndirectCpu(preCb, ctx);
        }
        if (postCb) {
            // Mario Kart Wii gated this on EGG::BaseSystem::sSystem being non-null because its
            // callback dereferenced it during early boot. NSMBW has no BaseSystem (its EGG is the
            // older TSystem<...>), and none of its direct VISetPostRetraceCallback calls install a
            // callback, so follow the SDK: call whatever callback is set.
            InvokeIndirectCpu(postCb, ctx);
        }
    }

    // VISetBlack(TRUE) keeps frame submission running but shows only the clear color: GX render work is
    // skipped and Aurora's end_frame() clears to black, matching the hardware manual's "signal continues,
    // pixels go black" behavior. When not black, submission waits for hasXfbReady (GXCopyDisp done).
    if (serviceAurora && !s_presentSequenceActive.load(std::memory_order_acquire)) {
        const bool frameActive = g_auroraFrameActive.load(std::memory_order_acquire);
        const bool xfbMatches = (readyXfb != 0 && readyXfb == currentFb);
        const bool shouldPresentXfb = hasXfbReady && !isBlack && xfbMatches;
        const bool shouldPresentBlack = isBlack && frameActive;
        const bool shouldSubmit = frameActive && (shouldPresentXfb || shouldPresentBlack);

        if (shouldSubmit) {
            if (!isBlack || settings_overlay::StartupScreenVisible()) {
                // Normal presentation: draw overlay on top of GX content
                settings_overlay::Draw();
            }
            // Outside startup, VI black remains a pure black presentation.
            // Unpaced: this present already runs in retrace context.
            VI_HLE_PresentFrame(shouldPresentXfb, false);
        } else if (g_auroraFrameHadWork.load(std::memory_order_acquire) && !shouldPresentXfb && !isBlack) {
            // GX work is in progress but frame not complete - just poll window events
            // Don't call aurora_end_frame() as that would present incomplete work
            UpdateAuroraAndProcessEvents();
        }
    }

    if (s_cbLogs < 6) {
        ++s_cbLogs;
        RT_LOGF(RT_TAG_VI, "[retrace %u] done\n", retraceValue);
    }
    // Clear re-entry guard
    s_inAdvanceRetrace.store(false);
}

// Elastic retrace (BASARA_ELASTIC_VSYNC=0 turns it off). The game steps once per retrace, so on a
// fixed 60 Hz grid a frame that needs 20 ms waits for the 33 ms boundary: 30 fps, half speed. While
// the game is still busy a due retrace is held back for up to one more interval; once it goes idle
// the held retrace fires at once and the grid moves to that instant, so the same frame runs at 50.
bool ElasticVsync() {
    static const bool on = [] {
        const char* v = std::getenv("BASARA_ELASTIC_VSYNC");
        return v == nullptr || std::strcmp(v, "0") != 0;
    }();
    return on;
}

// Starts at kStartupRetraces: before Basara's main loop (802BE4F4) the game thread polls CRI while
// its file server thread loads the startup files one step per retrace, behind a black screen; 60
// retraces a second stretched that to 14 s on a phone. Nothing is shown yet, so retraces then come
// every kStartupInterval, until the main loop sets its own value at its first frame.
constexpr int64_t kStartupRetraces = 1;
constexpr auto kStartupInterval = std::chrono::milliseconds(2);
std::atomic<int64_t> g_catchUpRetraceNanos{0};  // Utage: no Basara main-loop hook ends the startup mode

bool AdvanceDueRetraces(CpuContext* ctx, int maxToProcess, bool serviceAurora, bool guestIdle = true,
                        bool allowCatchUp = false)
{
    bool advancedAny = false;

    if (DetClock::Enabled()) {
        for (int catchUpCount = 0; catchUpCount < maxToProcess; ++catchUpCount) {
            uint64_t due = 0;
            {
                std::lock_guard<std::mutex> lock(g_viMutex);
                if (!g_vi.initialized) {
                    return advancedAny;
                }
                due = g_vi.detLastRetraceTicks + IntervalTicks(g_vi.retraceInterval);
                if (DetClock::Now() < due) {
                    return advancedAny;
                }
                g_vi.detLastRetraceTicks = due;
            }
            // With frame wait 1 (the pages after a battle, movies) sMain spins on OSGetTime until its next frame. The
            // reads take the timeline past the retrace in a fraction of the real time, the idle loop finds it due and
            // never comes to its own wait: those pages ran 3 to 4 times too fast. Only this device's real time waits
            // here. The boot's logos stay quick.
            if (UtageBootOver()) DetClock::PaceTo(due);
            AdvanceRetrace(ctx, Clock::now(), serviceAurora);
            advancedAny = true;
        }
        return advancedAny;
    }

    // NSMBW: a paused app (Android in the background) blocks the game here; the retrace clock then
    // skips the paused time instead of catching up on it.
    if (const uint64_t pausedNs = HostSuspend::OnRetrace(); pausedNs != 0) {
        std::lock_guard<std::mutex> lock(g_viMutex);
        g_vi.lastRetrace += std::chrono::nanoseconds(pausedNs);
    }

    for (int catchUpCount = 0; catchUpCount < maxToProcess; ++catchUpCount) {
        Clock::time_point target;
        auto now = Clock::now();
        {
            std::lock_guard<std::mutex> lock(g_viMutex);
            if (!g_vi.initialized) {
                return advancedAny;
            }
            const bool startup = g_catchUpRetraceNanos.load(std::memory_order_relaxed) == kStartupRetraces;
            const auto interval = startup ? std::chrono::nanoseconds(kStartupInterval)
                                          : ActiveIntervalLocked();
            target = g_vi.lastRetrace + interval;
            if (now < target) {
                // Frameskip catch-up: the game is behind, so its next step may start now.
                const int64_t earliest = g_catchUpRetraceNanos.load(std::memory_order_acquire);
                if (!allowCatchUp || catchUpCount != 0 || earliest == 0 ||
                    now.time_since_epoch() < std::chrono::nanoseconds(earliest)) {
                    return advancedAny;
                }
                target = now;
            }
            if (ElasticVsync()) {
                if (!guestIdle && now < target + interval) {
                    return advancedAny;
                }
                // Late by more than a couple of ms: re-phase the grid instead of catching up.
                if (now - target > std::chrono::milliseconds(2)) {
                    target = now;
                }
            }
        }

        AdvanceRetrace(ctx, target, serviceAurora);
        advancedAny = true;
    }

    return advancedAny;
}

} // namespace

// Force one retrace boundary to pass, whether or not its wall-clock deadline
// has arrived, so the guest's retrace callbacks (AsyncDisplay's counters and
// friends) run. VI_HLE_PollRetrace below is the time-driven counterpart.
void VI_HLE_ForceRetrace(CpuContext* ctx) {
    Clock::time_point target;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        target = g_vi.lastRetrace + ActiveIntervalLocked();
    }
    AdvanceRetrace(ctx, target, true);
}

bool VI_HLE_IsAdvancingRetrace() {
    return s_inAdvanceRetrace.load(std::memory_order_acquire);
}

// Advance every retrace whose interval has already elapsed. Called from the game's own VI queries
// (VIGetRetraceCount, VIGetNextFrameBuffer, VIGetNextField) in the middle of its frame, so the game
// is busy there: an elastic retrace stays held for the idle loop. Treating these calls as idle let
// the held retrace fire mid-frame, the grid moved there, and the frame's VIWaitForRetrace then
// waited a whole fresh interval (Redmi battles: ~9 ms idle and 1.7 retraces a frame at 30-45 fps).
void VI_HLE_PollRetrace(CpuContext* ctx) {
    AdvanceDueRetraces(ctx, 8, true, false);
}

void VI_HLE_PollRetraceIdle(CpuContext* ctx) {
    AdvanceDueRetraces(ctx, 8, true, true, true);
}

// From the middle of guest work (a GX call): an elastic retrace may still wait for the idle loop.
void VI_HLE_PollRetraceBusy(CpuContext* ctx) {
    AdvanceDueRetraces(ctx, 8, true, false);
}

void VI_HLE_ProcessRetracesDeferred(int maxToProcess) {
    // A wall-clock pump (GX work, host frame waits); deterministic mode delivers retraces only from
    // the scheduler and the guest's own VI calls.
    if (maxToProcess <= 0 || !OS_HLE_InterruptsEnabled() || DetClock::Enabled()) {
        return;
    }

    // This entry point runs from the middle of an arbitrary translated function
    // (GX__Begin's timing service, the host frame loop). Retrace callbacks are
    // an interrupt from that function's point of view, so they get a private
    // copy of its register file exactly as the hardware interrupt would.
    GuestInterruptCallbackContext interrupt;
    CpuContext* cpu = interrupt.get();

    // Host renderer ownership is not a guest critical section. Deliver due VI
    // callbacks at wall-clock cadence while suppressing thread switches and
    // all recursive Aurora/event work until the native GX call has unwound.
    OS_HLE_BeginDeferredGuestCallbacks();
    try {
        AdvanceDueRetraces(cpu, maxToProcess, false, false);
    } catch (...) {
        OS_HLE_EndDeferredGuestCallbacks();
        throw;
    }
    OS_HLE_EndDeferredGuestCallbacks();
}

uint64_t VI_HLE_DetNextRetraceTicks() {
    std::lock_guard<std::mutex> lock(g_viMutex);
    if (!g_vi.initialized) {
        return DetClock::kNever;
    }
    return g_vi.detLastRetraceTicks + IntervalTicks(g_vi.retraceInterval);
}

// BASARA_LOG_FPS: the scheduler's sleeps waiting for the next retrace.
std::atomic<uint32_t> g_retracePollSleeps{0}, g_retracePollEntries{0};
std::atomic<uint64_t> g_retracePollSleepNanos{0};

void VI_HLE_WaitForNextRetracePoll() {
    Clock::time_point retraceDeadline;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        retraceDeadline = g_vi.lastRetrace + ActiveIntervalLocked();
    }
    // A frameskip catch-up retrace (VI_HLE_PollRetraceIdle) may be due before the regular one.
    if (const int64_t earliest = g_catchUpRetraceNanos.load(std::memory_order_acquire); earliest != 0) {
        retraceDeadline = std::min(retraceDeadline, Clock::time_point(std::chrono::nanoseconds(earliest)));
    }

    const auto now = Clock::now();
    if (now >= retraceDeadline) {
        return;
    }
    // Audio DMA and alarm queues still need regular service even when the VI
    // deadline is farther away. The high-resolution wait removes the 1 ms
    // scheduler overshoot when retrace is the next event.
    const bool retraceIsNext = retraceDeadline <= now + 1ms;
    g_retracePollEntries.fetch_add(1, std::memory_order_relaxed);
    SleepPreciselyUntil(retraceIsNext ? retraceDeadline : now + 1ms, retraceIsNext,
                        kFinalSpinWindow);
    g_retracePollSleeps.fetch_add(1, std::memory_order_relaxed);
    g_retracePollSleepNanos.fetch_add(static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - now).count()), std::memory_order_relaxed);
}

namespace {

// Retrace count consumed by the most recent paced present. This is a slot memo
// against the VI timeline, not a second clock: it only answers "did a retrace
// already elapse while this frame was being produced?". Producer-thread only.
uint32_t s_lastPacedRetraceCount = ~0u;

// Last presentation anchor handed to Aurora, in nanoseconds on the VI retrace
// grid. Guarantees consecutive sealed frames never share an anchor (see the
// comment at the stamping site). Producer-thread only, like the memo above.
uint64_t s_lastPresentAnchorNanos = 0;

// Sleeps to the same VI retrace boundary VIWaitForRetrace targets, servicing alarms every 1 ms so audio
// DMA and timers keep running, then delivers that retrace so guest logic starts exactly on the grid.
void PaceToRetraceBoundary(Clock::time_point deadline) {
    constexpr auto kServiceSlice = 1ms;
    for (;;) {
        const auto now = Clock::now();
        if (now >= deadline) {
            break;
        }
        if (deadline - now > kServiceSlice + kFinalSpinWindow) {
            SleepPreciselyUntil(now + kServiceSlice);
            OS_HLE_ProcessAlarmsDeferred(8);
            // Audio DMA is a 3 ms cadence and this wait is up to a full display
            // period long. Without a pump here the blocks that came due during
            // the wait are all delivered at once when the guest next reaches
            // idle, which the guest observes as AI slack jitter.
            Audio_HLE_PollDeferred();
            continue;
        }
        SleepPreciselyUntil(deadline, true, kFinalSpinWindow);
        break;
    }
    VI_HLE_ProcessRetracesDeferred(1);
}

} // namespace

// Single owner of the Aurora frame presentation sequence: seals the active frame, optionally paces the
// producer to the VI retrace boundary, and pre-warms the next frame. Paced from GXCopyDisp; unpaced for
// the retrace-context black/boot present path in AdvanceRetrace.
// BASARA_LOG_FPS (debug.basara.logfps on Android): every two seconds, the frames presented and where
// each frame's time went: the game (guest code and GX command building), aurora_end_frame (encoding,
// submission, and waiting on the GPU when it falls behind) and pacing to the retrace. A game share near
// the frame budget is CPU-bound; a large end_frame share is GPU-bound.
struct FrameTimes {
    Clock::time_point windowStart{};
    Clock::time_point lastPresentEnd{};
    double gameMs = 0, endFrameMs = 0, paceMs = 0, worstMs = 0, sumSq = 0;
    int slow = 0;
    int frames = 0;
};

static bool LogFpsEnabled() {
    static const bool on = std::getenv("BASARA_LOG_FPS") != nullptr;
    return on;
}

#if defined(__ANDROID__)
// For the battle clock (Poco X6, HyperOS: big cores at ~1190 MHz in battles while scaling_max_freq
// read 2400): each cluster's ceiling now, re-read every window since thermal limits and vendor
// policies lower it while playing, and the game thread's nice and uclamp request (sched_getattr;
// 0/1024 unless the thread itself is clamped: a cgroup's clamp does not show here). Appended to the
// system line so the existing "clusters A/B MHz" token keeps its form. On the game thread, once a
// window (two seconds): a few sysfs reads and one syscall.
static std::string GameThreadClockText() {
    std::string maxMHz;
    for (int policy = 0; policy < 16; ++policy) {
        char path[96];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/policy%d/scaling_max_freq", policy);
        FILE* file = std::fopen(path, "r");
        if (file == nullptr) {
            continue;
        }
        long long khz = 0;
        const bool ok = std::fscanf(file, "%lld", &khz) == 1 && khz > 0;
        std::fclose(file);
        if (ok) {
            maxMHz += maxMHz.empty() ? "" : "/";
            maxMHz += std::to_string(khz / 1000);
        }
    }
    // struct sched_attr with the uclamp fields (Linux 5.3), declared here so no NDK header or API
    // level is needed; the syscall is in the app seccomp allowlist since Android 8.
    struct SchedAttr {
        uint32_t size, policy;
        uint64_t flags;
        int32_t nice;
        uint32_t priority;
        uint64_t runtime, deadline, period;
        uint32_t utilMin, utilMax;
    } attr{};
    static_assert(sizeof(SchedAttr) == 56, "SCHED_ATTR_SIZE_VER1");
    char niceText[16] = "?", uclampText[32] = "?";
    if (syscall(SYS_sched_getattr, 0, &attr, sizeof(attr), 0) == 0) {
        std::snprintf(niceText, sizeof(niceText), "%d", attr.nice);
        // An older kernel answers with the 48-byte struct and no uclamp.
        if (attr.size >= sizeof(attr)) {
            std::snprintf(uclampText, sizeof(uclampText), "%u/%u", attr.utilMin, attr.utilMax);
        }
    }
    char text[160];
    std::snprintf(text, sizeof(text), ", max %s MHz, nice %s, uclamp %s", maxMHz.empty() ? "?" : maxMHz.c_str(),
                  niceText, uclampText);
    return text;
}
#endif

// The scheduler's idle time (no guest thread runnable, though its idle loop runs the audio DMA
// callbacks, which are guest code), and how many of those waits ended within a millisecond after a
// retrace: the game was waiting for the display.
std::atomic<uint64_t> g_idleNanos{0};
std::atomic<uint32_t> g_idleWaits{0}, g_idleRetraceEnds{0};

// The performance overlay (settings_overlay.cpp) needs the scheduler's idle time too.
static std::atomic<bool> g_overlayTiming{false};

bool VI_HLE_IdleTimingEnabled() {
    return LogFpsEnabled() || g_overlayTiming.load(std::memory_order_relaxed);
}

void VI_HLE_SetOverlayTiming(bool enabled) {
    g_overlayTiming.store(enabled, std::memory_order_relaxed);
}

// Guest thread only (the scheduler's), read by the fps log on the same thread.
std::array<uint64_t, 6> g_idleByEnder{};
std::array<uint32_t, 6> g_idleCountByEnder{};
std::unordered_map<uint32_t, uint64_t> g_idleByThread;
// dMain::mainThread's sleeps, by (wait queue, guest return address): wall time blocked, and the
// scheduler idle inside it.
struct MainWait {
    uint64_t blocked = 0, idle = 0;
    uint32_t count = 0;
};
std::unordered_map<uint64_t, MainWait> g_mainWaits;
std::atomic<uint64_t> g_idleNanosTotal{0};

uint64_t VI_HLE_SinceRetraceNanos() {
    std::lock_guard<std::mutex> lock(g_viMutex);
    return static_cast<uint64_t>(std::max<int64_t>(0, std::chrono::duration_cast<std::chrono::nanoseconds>(
        Clock::now() - g_vi.lastRetrace).count()));
}

uint64_t VI_HLE_IdleNanosTotal() {
    return g_idleNanosTotal.load(std::memory_order_relaxed);
}

static std::atomic<uint64_t> g_schedulerIdleNanos{0};

void VI_HLE_AddSchedulerIdle(uint64_t nanos) {
    g_schedulerIdleNanos.fetch_add(nanos, std::memory_order_relaxed);
}

uint32_t VI_HLE_PresentedFramesTotal() {
    return s_presentedXfbFrames.load(std::memory_order_relaxed);
}

// The display's refresh period while V-Sync has the game's clock locked to it, else 0: the
// frametime graph shows frame times in whole refreshes then (settings_overlay.cpp).
double VI_HLE_LockedDisplayPeriodMs() {
    std::lock_guard<std::mutex> lock(g_viMutex);
    return g_displayLock.valid ? std::chrono::duration<double, std::milli>(g_displayLock.period).count() : 0.0;
}

void VI_HLE_NoteMainThreadWait(uint32_t queue, uint32_t lr, uint64_t blockedNanos, uint64_t idleNanos) {
    MainWait& wait = g_mainWaits[(uint64_t{queue} << 32) | lr];
    wait.blocked += blockedNanos;
    wait.idle += idleNanos;
    ++wait.count;
}

void VI_HLE_NoteSchedulerIdle(uint64_t nanos, int ender, uint32_t thread) {
    if (ender >= 0 && ender < 6) {
        g_idleByEnder[ender] += nanos;
        ++g_idleCountByEnder[ender];
    }
    g_idleByThread[thread] += nanos;
    g_idleNanos.fetch_add(nanos, std::memory_order_relaxed);
    g_idleNanosTotal.fetch_add(nanos, std::memory_order_relaxed);
    g_idleWaits.fetch_add(1, std::memory_order_relaxed);
    Clock::time_point lastRetrace;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        lastRetrace = g_vi.lastRetrace;
    }
    if (Clock::now() - lastRetrace < std::chrono::milliseconds(1)) {
        g_idleRetraceEnds.fetch_add(1, std::memory_order_relaxed);
    }
}

void OS_HLE_TakeIdleSteps(uint64_t* out);
void Audio_HLE_TakeTickStats(uint64_t* pushNanos, uint64_t* callbackNanos, uint32_t* blocks);
uint32_t Audio_HLE_TakeMixDeferrals();
void Audio_HLE_TakeForcedJoins(uint32_t* joins, double* maxBacklogBlocks);
void BasaraAxProfile_TakeStats(double ms[4], uint32_t* frames, uint64_t* voices);  // basara_axprofile.cpp
double UtageAXSyncPBs_TakeMs(double* cacheMs);  // ax_sync_native.cpp
uint64_t Audio_HLE_TakeCallbackAwayNanos();
void Audio_HLE_TakePollStats(uint32_t* polls, double* maxGapMs);
void Audio_HLE_TakeOutputStats(uint32_t* peak, uint32_t* clipped, double* diffRatio);
namespace AxDspHle {
void TakeMixStats(uint64_t* mixNanos, uint64_t* waitNanos, uint32_t* mixes, int* lastCpu);
uint64_t TakeMailNanos();
void TakeMailPartNanos(uint64_t parts[3]);
}

// dvd.cpp: time in the game's disc reads since start, and their count.
uint64_t DvdReadNanosTotal();
uint32_t DvdReadCount();

// Co-op (deterministic mode) has no display boundary to hold a finished frame to, so a picture came as soon as the
// game was done with it. A scene whose frames take turns between short and long work then showed them unevenly: on
// one of two phones 25 and 42 ms in turn at a full 30 fps (net12, 2026-12-22), a stutter on a 120 Hz screen. So a
// picture that comes early waits until one frame time after the one before; a late one is shown at once and the
// following ones keep its distance, which wears off by half a millisecond a frame.
static uint64_t EvenPictureNanos(Clock::time_point now) {
    constexpr size_t kFrames = 8;
    constexpr auto kWearOff = std::chrono::microseconds(500);
    constexpr auto kLongestHold = std::chrono::milliseconds(12);
    static std::array<uint32_t, kFrames> s_retraces{};  // the retrace count at the last pictures
    static size_t s_next = 0;
    static Clock::time_point s_shown{};
    uint32_t retrace = 0;
    std::chrono::nanoseconds interval{};
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        retrace = g_vi.retraceCount;
        interval = ActiveIntervalLocked();
    }
    const uint32_t span = retrace - s_retraces[s_next];
    s_retraces[s_next] = retrace;
    s_next = (s_next + 1) % kFrames;
    // The scene's own frame time, over the last pictures. Loading and menus that show several a retrace, or fewer
    // than one in four, are left alone.
    Clock::time_point show = now;
    if (span >= kFrames && span <= 4 * kFrames) {
        const auto frame = interval * span / static_cast<int64_t>(kFrames);
        show = std::clamp<Clock::time_point>(s_shown + frame - kWearOff, now, now + kLongestHold);
    }
    s_shown = show;
    if (show == now) {
        return 0;
    }
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(show.time_since_epoch()).count());
}

void VI_HLE_PresentFrame(bool presentedXfb, bool paceToRetrace) {
    if (s_presentSequenceActive.exchange(true, std::memory_order_acq_rel)) {
        return;
    }
    GuestProfiler::OnFramePresented();
    static FrameTimes times;
    const Clock::time_point presentStart = Clock::now();
    const auto ms = [](Clock::duration d) { return std::chrono::duration<double, std::milli>(d).count(); };
    struct SequenceGuard {
        ~SequenceGuard() { s_presentSequenceActive.store(false, std::memory_order_release); }
    } sequenceGuard;
    if (presentedXfb) {
        s_presentedXfbFrames.fetch_add(1, std::memory_order_relaxed);
        // NSMBW: lift the runtime's startup cover at the game's first visible frame. Mario Kart's
        // runtime lifted it from a StrapScene::CheckInput hook that auto-accepted its strap screen;
        // NSMBW shows its own Wii Strap screen instead, and the player presses A as on a console.
        static std::once_flag firstVisibleFrame;
        if (!g_vi.black) {
            std::call_once(firstVisibleFrame, [] {
                RT_LOGF(RT_TAG_VI, "first visible guest frame presented; lifting the startup cover\n");
                settings_overlay::NotifyStrapInputAccepted();
            });
        }
    }
    Clock::time_point paceDeadline{};
    bool paceThisFrame = false;
    // Deterministic mode paces in the scheduler's idle wait instead, and must not deliver the
    // retrace from here (PaceToRetraceBoundary does), so frames present as soon as they are sealed.
    if (DetClock::Enabled()) {
        paceToRetrace = false;
    }
    if (paceToRetrace) {
        uint64_t baseNanos = 0;
        uint64_t intervalNanos = 0;
        uint32_t retraceCount = 0;
        {
            std::lock_guard<std::mutex> lock(g_viMutex);
            EnsureInitializedLocked();
            paceDeadline = g_vi.lastRetrace + ActiveIntervalLocked();
            retraceCount = g_vi.retraceCount;
            baseNanos = static_cast<uint64_t>(
                std::chrono::duration_cast<std::chrono::nanoseconds>(
                    g_vi.lastRetrace.time_since_epoch())
                    .count());
            intervalNanos = static_cast<uint64_t>(
                ActiveIntervalLocked().count());
        }
        // Hold the frame to its boundary only when no retrace elapsed during
        // its production. A frame that missed its boundary presents
        // immediately: hardware would quantize down to the next vblank here,
        // but free-running late frames matches the previous pacer and keeps a
        // heavy scene at e.g. 50 fps instead of hard 30.
        const uint32_t retracesElapsed = retraceCount - s_lastPacedRetraceCount;
        paceThisFrame = retracesElapsed == 0;
        s_lastPacedRetraceCount = retraceCount;
        // aurora_report_producer_paced needs a different signal than the pace-wait above: the guest
        // self-paces via VIWaitForRetrace, so one retrace per produced frame is the healthy locked-60
        // cadence, and zero only happens when production outruns VI. "Kept up" means <=1 retrace
        // elapsed; 2+ means a boundary was missed, so Aurora seals that frame without its interpolated
        // slots (a windowed backstop lowers the slot target only under sustained overload).
        aurora_report_producer_paced(retracesElapsed <= 1);
        // Stamp the sealed frame's presentation schedule so Aurora paces interpolated slots against
        // this same VI timeline. Anchor to the NEXT retrace boundary, not the period just produced,
        // since slots anchored to the current period would already be expired by seal time. Encoding
        // overruns are corrected by sliding the whole slot group forward onto a later boundary of this
        // same grid, so this stays the single cadence authority. Anchors must also be strictly
        // monotonic: two frames sealed before lastRetrace advances would collide on one boundary and
        // burst-present, so a colliding anchor steps onto the next grid point instead of repeating it.
        uint64_t anchorNanos = baseNanos + intervalNanos;
        if (s_lastPresentAnchorNanos != 0 && anchorNanos <= s_lastPresentAnchorNanos) {
            anchorNanos = s_lastPresentAnchorNanos + intervalNanos;
        }
        s_lastPresentAnchorNanos = anchorNanos;
        aurora_set_present_schedule(anchorNanos, intervalNanos);
    } else {
        // Retrace-context presents (VI black, boot) have no display period of
        // their own to subdivide; present as soon as the frame is ready. The
        // schedule grid is gone, so the anchor cursor must not constrain the
        // next paced frame.
        s_lastPresentAnchorNanos = 0;
        aurora_set_present_schedule(0, 0);
    }
    aurora_set_present_not_before(presentedXfb && DetClock::Enabled() ? EvenPictureNanos(presentStart) : 0);

    const Clock::time_point endFrameStart = Clock::now();
    aurora_end_frame();
    const Clock::time_point paceStart = Clock::now();
    if (paceThisFrame) {
        PaceToRetraceBoundary(paceDeadline);
        std::lock_guard<std::mutex> lock(g_viMutex);
        s_lastPacedRetraceCount = g_vi.retraceCount;
    }
    // The work this frame took: from the previous frame's end to this present, minus the scheduler's
    // idle waits (the game waiting for the retrace or a sleep).
    if (presentedXfb) {
        static Clock::time_point s_boostLastEnd{};
        static uint64_t s_boostLastIdle = 0;
        const uint64_t idle = g_schedulerIdleNanos.load(std::memory_order_relaxed);
        if (s_boostLastEnd != Clock::time_point{}) {
            const int64_t span =
                std::chrono::duration_cast<std::chrono::nanoseconds>(paceStart - s_boostLastEnd).count();
            const int64_t work = span - static_cast<int64_t>(idle - s_boostLastIdle);
            // Per game frame: with render frameskip a picture spans 1 + N of them.
            CpuBoost::ReportFrameWork(work > 0 ? static_cast<uint64_t>(work) / (1u + BasaraRenderSkip_Effective()) : 0,
                                      BasaraFrameskip_ThirtyFpsScene());
            const double displayMs = VI_HLE_LockedDisplayPeriodMs();
            HeatGuard::Frame(CpuBoost::TakeLittleCoresSeen(), displayMs > 0.0 ? static_cast<int>(std::lround(1000.0 / displayMs)) : 0);
        }
        s_boostLastEnd = Clock::now();
        s_boostLastIdle = idle;
    }
#if MKW_FP_SINGLE_FAST && defined(__aarch64__)
    // On arm64 the single-precision fast paths take guest FPSCR[NI] from FPCR.FZ alone, with AH clear
    // (PpcForceSingleValueInline). MkwApplyHostNiMode writes them with their mirror; should anything
    // ever change FPCR behind it on the game thread, say so once and put it back. One read a frame.
    {
        const uint32_t fpcr = MkwGetHostFpControl();
        if (((fpcr & kMkwFpControlFlushToZeroBits) != 0) != g_mkwHostNiActive ||
            (fpcr & kMkwFpControlGuestClearBits) != 0) [[unlikely]] {
            static bool s_fpcrLogged = false;
            if (!s_fpcrLogged) {
                s_fpcrLogged = true;
                RT_LOGF(RT_TAG_RUNTIME, "fp: FPCR %08x on the game thread disagreed with guest NI %s; set again\n",
                        fpcr, g_mkwHostNiActive ? "on" : "off");
            }
            MkwApplyHostNiMode(g_mkwHostNiActive ? 0x4u : 0u);
        }
    }
#endif
    // Always on: a frame that took over 20 ms (a dropped frame at 60) goes to the log with where the
    // time went, so a report of drops on someone's machine comes with its cause. At most 30 a minute.
    if (presentedXfb) {
        static Clock::time_point s_lastEnd{}, s_windowStart{};
        static int s_logged = 0;
        static uint64_t s_lastGx = 0, s_lastDvd = 0;
        static uint32_t s_lastDvdReads = 0;
        const uint64_t gxTotal = AuroraGxProcessNanosTotal();
        const double gxMs = (gxTotal - s_lastGx) / 1e6;
        s_lastGx = gxTotal;
        const uint64_t dvdTotal = DvdReadNanosTotal();
        const uint32_t dvdReads = DvdReadCount();
        const double dvdMs = (dvdTotal - s_lastDvd) / 1e6;
        const uint32_t frameReads = dvdReads - s_lastDvdReads;
        s_lastDvd = dvdTotal;
        s_lastDvdReads = dvdReads;
        // Page faults and this thread's own CPU time over the frame: a slow frame with the thread
        // mostly off the CPU and no faults was taken away by the system, not spent in the game.
        static unsigned s_lastFaults = 0;
        static double s_lastUser = 0, s_lastKernel = 0;
        const unsigned faults = GuestProfiler::ProcessPageFaults();
        double user = 0, kernel = 0;
        GuestProfiler::ThreadCpuMs(&user, &kernel);
        const unsigned frameFaults = faults - s_lastFaults;
        const double frameUser = user - s_lastUser, frameKernel = kernel - s_lastKernel;
        s_lastFaults = faults;
        s_lastUser = user;
        s_lastKernel = kernel;
        // Of the frame, the time in which no thread of the game had anything to run (they waited for a retrace, a timer, a reply):
        // a slow frame without it, and without CPU time, was waiting for another of them or taken away by the system.
        static uint64_t s_lastIdle = 0;
        const uint64_t idleNow = g_schedulerIdleNanos.load(std::memory_order_relaxed);
        const double frameIdle = (idleNow - s_lastIdle) / 1e6;
        s_lastIdle = idleNow;
        const Clock::time_point now = Clock::now();
        if (s_lastEnd != Clock::time_point{}) {
            // Time paused in the background (HostSuspend) is not the game's: left out of the frame it
            // fell in and of the summary below.
            static uint64_t s_framePausedBase = HostSuspend::PausedNanoseconds();
            const uint64_t pausedTotal = HostSuspend::PausedNanoseconds();
            const double framePausedMs = (pausedTotal - s_framePausedBase) / 1e6;
            s_framePausedBase = pausedTotal;
            const double frame = std::max(0.0, ms(now - s_lastEnd) - framePausedMs);
            if (now - s_windowStart > std::chrono::minutes(1)) {
                s_windowStart = now;
                s_logged = 0;
            }
            // Always on, every 10 s: the 1.2 logs had only slow frames, so a player's report could not
            // say how fast the game ran. Shown pictures a second, frame and thread-cpu
            // averages, frames over 20 ms.
            {
                static Clock::time_point s_sumStart{};
                static uint32_t s_sumFrames = 0, s_sumSlow = 0, s_sumLate = 0;
                static double s_sumLongest = 0;
                static double s_sumMs = 0, s_sumCpu = 0;
                static uint64_t s_sumPausedBase = 0;
                static uint64_t s_sumIdleBase = 0;  // the scheduler's waits: the retrace, and in co-op the others' input
                if (s_sumStart == Clock::time_point{}) {
                    s_sumStart = now;
                    s_sumPausedBase = pausedTotal;
                }
                ++s_sumFrames;
                s_sumSlow += frame > 20.0 * (1 + BasaraRenderSkip_Effective()) ? 1u : 0u;  // per picture
                s_sumLate += frame > 33.4 * (1 + BasaraRenderSkip_Effective()) ? 1u : 0u;  // two retraces and more
                s_sumLongest = std::max(s_sumLongest, frame);
                s_sumMs += std::min(frame, 2000.0);
                s_sumCpu += frameUser + frameKernel;
                const double pausedSpan = (pausedTotal - s_sumPausedBase) / 1e9;
                const double span = std::chrono::duration<double>(now - s_sumStart).count() - pausedSpan;
                if (span >= 10.0) {
                    char paused[48] = "";
                    if (pausedSpan >= 0.5) std::snprintf(paused, sizeof(paused), " (%.0f s paused left out)", pausedSpan);
                    const uint64_t idleTotal = g_schedulerIdleNanos.load(std::memory_order_relaxed);
                    RT_LOGF(RT_TAG_VI,
                            "summary %.0f s: %.1f fps shown, frame %.1f ms, "
                            "thread cpu %.1f ms, idle %.1f ms, %u frames over 20 ms, %u over 33, longest %.0f ms%s\n",
                            span, s_sumFrames / span, s_sumMs / s_sumFrames,
                            s_sumCpu / s_sumFrames, (idleTotal - s_sumIdleBase) / 1e6 / s_sumFrames, s_sumSlow, s_sumLate,
                            s_sumLongest, paused);
                    s_sumIdleBase = idleTotal;
                    s_sumStart = now;
                    s_sumPausedBase = pausedTotal;
                    s_sumFrames = s_sumSlow = s_sumLate = 0;
                    s_sumLongest = 0;
                    s_sumMs = s_sumCpu = 0;
                }
            }
            if (frame > 20.0 * (1 + BasaraRenderSkip_Effective()) && frame < 2000.0 && s_logged++ < 30) {
                RT_LOGF(RT_TAG_VI,
                        "slow frame %.1f ms: game %.2f (gx %.2f, disc %.2f in %u reads), present %.2f, "
                        "end_frame %.2f, pace %.2f; thread cpu %.1f user + %.1f kernel, %u page faults, idle %.1f\n",
                        frame, ms(presentStart - s_lastEnd), gxMs, dvdMs, frameReads,
                        ms(endFrameStart - presentStart),
                        ms(paceStart - endFrameStart), ms(now - paceStart), frameUser, frameKernel, frameFaults, frameIdle);
            }
        }
        s_lastEnd = now;
    }
    if (LogFpsEnabled() && presentedXfb) {
        const Clock::time_point now = Clock::now();
        if (times.lastPresentEnd != Clock::time_point{}) {
            const double game = ms(presentStart - times.lastPresentEnd) + ms(endFrameStart - presentStart);
            const double frame = ms(now - times.lastPresentEnd);
            times.gameMs += game;
            times.endFrameMs += ms(paceStart - endFrameStart);
            times.paceMs += ms(now - paceStart);
            times.worstMs = std::max(times.worstMs, frame);
            times.sumSq += frame * frame;
            times.slow += frame > 20.0 ? 1 : 0;
            ++times.frames;
        } else {
            times.windowStart = now;
        }
        times.lastPresentEnd = now;
        const double window = ms(now - times.windowStart);
        if (window >= 2000.0 && times.frames > 0) {
            const double n = times.frames;
            uint64_t gxNanos = 0, lockNanos = 0, draws = 0;
            AuroraTakeGxStats(&gxNanos, &lockNanos, &draws);
            const uint64_t decodeNanos = AuroraTakeGxDecodeNanos();
            uint64_t copies = 0, creates = 0;
            AuroraTakeCopyStats(&copies, &creates);
            RT_LOGF(RT_TAG_VI,
                    "fps %.1f: game %.2f ms (gx %.2f ms, vertex decode %.2f ms, lock wait %.2f ms, %.0f draws, %.1f copies, %.1f new copy "
                    "textures), end_frame %.2f ms, pace %.2f ms, worst frame %.1f ms, jitter %.2f ms, %d over 20 ms\n",
                    n * 1000.0 / window, times.gameMs / n, gxNanos / 1e6 / n, decodeNanos / 1e6 / n,
                    lockNanos / 1e6 / n, draws / n,
                    copies / n, creates / n, times.endFrameMs / n, times.paceMs / n, times.worstMs,
                    std::sqrt(std::max(0.0, times.sumSq / n - (window / n) * (window / n))), times.slow);
            const uint32_t waits = g_idleWaits.exchange(0, std::memory_order_relaxed);
            const uint32_t retraceEnds = g_idleRetraceEnds.exchange(0, std::memory_order_relaxed);
            static uint32_t s_windowRetraceCount = 0;
            uint32_t retraceCount = 0;
            {
                std::lock_guard<std::mutex> lock(g_viMutex);
                retraceCount = g_vi.retraceCount;
            }
            RT_LOGF(RT_TAG_VI,
                    "idle %.2f ms a frame in %.1f waits, %.0f%% of them ending at a retrace; %.2f retraces a frame\n",
                    g_idleNanos.exchange(0, std::memory_order_relaxed) / 1e6 / n, waits / n,
                    waits ? 100.0 * retraceEnds / waits : 0.0,
                    s_windowRetraceCount ? (retraceCount - s_windowRetraceCount) / n : 0.0);
            s_windowRetraceCount = retraceCount;
            static const char* const kEnders[] = {"sleep timer", "audio", "retrace", "fiber timer", "alarm",
                                                  "already runnable"};
            std::string enders;
            for (int i = 0; i < 6; ++i) {
                if (g_idleCountByEnder[i] == 0) continue;
                char part[96];
                std::snprintf(part, sizeof(part), " %s %.2f ms in %.1f;", kEnders[i], g_idleByEnder[i] / 1e6 / n,
                              g_idleCountByEnder[i] / n);
                enders += part;
            }
            std::vector<std::pair<uint32_t, uint64_t>> threads(g_idleByThread.begin(), g_idleByThread.end());
            std::sort(threads.begin(), threads.end(), [](const auto& a, const auto& b) { return a.second > b.second; });
            std::string waiters;
            for (size_t i = 0; i < threads.size() && i < 4; ++i) {
                char part[64];
                std::snprintf(part, sizeof(part), " %08X %.2f ms;", threads[i].first, threads[i].second / 1e6 / n);
                waiters += part;
            }
            RT_LOGF(RT_TAG_VI, "idle ended by (a frame):%s thread that waited:%s\n", enders.c_str(), waiters.c_str());
            std::vector<std::pair<uint64_t, MainWait>> mainWaits(g_mainWaits.begin(), g_mainWaits.end());
            std::sort(mainWaits.begin(), mainWaits.end(),
                      [](const auto& a, const auto& b) { return a.second.blocked > b.second.blocked; });
            for (size_t i = 0; i < mainWaits.size() && i < 5; ++i) {
                const MainWait& wait = mainWaits[i].second;
                const uint32_t lr = static_cast<uint32_t>(mainWaits[i].first);
                RT_LOGF(RT_TAG_VI, "main thread slept %.2f ms a frame (%.2f idle, %.1f times) on queue %08X from %08X\n",
                        wait.blocked / 1e6 / n, wait.idle / 1e6 / n, wait.count / n,
                        static_cast<uint32_t>(mainWaits[i].first >> 32), lr);
            }
            {
                uint64_t mixNanos = 0, mixWaitNanos = 0;
                uint32_t mixes = 0;
                int mixCpu = -1;
                AxDspHle::TakeMixStats(&mixNanos, &mixWaitNanos, &mixes, &mixCpu);
                RT_LOGF(RT_TAG_VI, "audio mix: %.2f ms a frame in %.1f mixes (%.3f ms each, last on cpu %d), guest waited %.2f ms\n",
                        mixNanos / 1e6 / n, mixes / n, mixes ? mixNanos / 1e6 / mixes : 0.0, mixCpu,
                        mixWaitNanos / 1e6 / n);
                uint64_t steps[7] = {};
                OS_HLE_TakeIdleSteps(steps);
                RT_LOGF(RT_TAG_VI, "retrace poll sleeps: %.2f ms a frame in %.1f (%.1f begun)\n",
                        g_retracePollSleepNanos.exchange(0) / 1e6 / n, g_retracePollSleeps.exchange(0) / n,
                        g_retracePollEntries.exchange(0) / n);
                RT_LOGF(RT_TAG_VI, "idle loop (ms a frame): sleep timers %.2f, audio %.2f, retrace %.2f, fiber timers %.2f, "
                        "alarms %.2f, wait %.2f; %.1f passes\n", steps[0] / 1e6 / n, steps[1] / 1e6 / n, steps[2] / 1e6 / n,
                        steps[3] / 1e6 / n, steps[4] / 1e6 / n, steps[5] / 1e6 / n, steps[6] / n);
                uint64_t pushNanos = 0, callbackNanos = 0;
                uint32_t blocks = 0;
                Audio_HLE_TakeTickStats(&pushNanos, &callbackNanos, &blocks);
                uint32_t forcedJoins = 0;
                double maxBacklog = 0.0;
                Audio_HLE_TakeForcedJoins(&forcedJoins, &maxBacklog);
                uint32_t polls = 0;
                double maxGapMs = 0.0;
                Audio_HLE_TakePollStats(&polls, &maxGapMs);
                RT_LOGF(RT_TAG_VI, "audio blocks: %.1f a frame, speaker push %.2f ms, AI callback %.2f ms (%.3f ms each, "
                        "other threads in it %.2f ms), %u mix overlaps, %u joined a running mix (backlog up to %.1f blocks), "
                        "%.1f polls a frame, longest gap %.1f ms\n",
                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,
                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeCallbackAwayNanos() / 1e6 / n,
                        Audio_HLE_TakeMixDeferrals(), forcedJoins, maxBacklog, polls / n, maxGapMs);
                // The same callback time a second: the game's AX callbacks (the AI DMA one and the DSP
                // resume ones after it, where the AXFX reverb runs) follow the 3 ms audio blocks, not the
                // frames, so their cost a frame grows as fps falls while their cost a second does not.
                RT_LOGF(RT_TAG_VI, "axfx: %.2f ms a second in the game's AX callbacks, %.0f blocks a second\n",
                        callbackNanos / 1e6 / (window / 1000.0), blocks / (window / 1000.0));
                {
                    double phase[4] = {};
                    uint32_t axFrames = 0;
                    uint64_t axVoices = 0;
                    BasaraAxProfile_TakeStats(phase, &axFrames, &axVoices);
                    uint64_t mailParts[3] = {};
                    AxDspHle::TakeMailPartNanos(mailParts);
                    double syncCacheMs = 0.0;
                    const double syncMs = UtageAXSyncPBs_TakeMs(&syncCacheMs);
                    RT_LOGF(RT_TAG_VI, "ax frame (ms a frame): pb sync + mails %.2f (DSP mail HLE %.2f: join %.2f, copy %.2f, "
                            "dispatch %.2f; __AXSyncPBs %.2f, its cache ops %.2f), aux %.2f, sound callback %.2f, next command list %.2f; "
                            "%.1f AX frames, %.0f voices\n",
                            phase[0] / n, AxDspHle::TakeMailNanos() / 1e6 / n, mailParts[0] / 1e6 / n,
                            mailParts[1] / 1e6 / n, mailParts[2] / 1e6 / n, syncMs / n, syncCacheMs / n, phase[1] / n,
                            phase[2] / n, phase[3] / n, axFrames / n,
                            axFrames ? static_cast<double>(axVoices) / axFrames : 0.0);
                }
                // The speaker: audio pushed against the window's length (less means the game runs
                // slower than real time), and pushes that found the output already empty (crackle).
                const AudioBackend::Stats out = AudioBackend::Instance().TakeStats();
                if (out.stretching) {
                    // Stretched: played vs pushed is the tempo at work; gaps are silences (input ran
                    // out), skips jumps over a backlog too long to catch up on.
                    RT_LOGF(RT_TAG_VI, "audio out: %.0f ms pushed, %.0f ms played in %.0f ms, tempo %.2f-%.2f, "
                            "%u gaps, %u skips, lowest backlog %.1f ms, %u reopens, %u xruns\n", out.pushedMs,
                            out.playedMs, window, out.minTempo, out.maxTempo, out.empty, out.dropped,
                            out.minQueuedMs, out.reopens, out.xruns);
                } else {
                    RT_LOGF(RT_TAG_VI, "audio out: %.0f ms pushed in %.0f ms, %u pushes, %u found it empty, %u "
                            "dropped full, lowest queue %.1f ms\n", out.pushedMs, window, out.pushes, out.empty,
                            out.dropped, out.minQueuedMs);
                }
                // What the game mixed: its loudest sample, samples stuck at full scale, and the share
                // of energy near the top of the band (normal audio < 0.5; 2-4 is noise). Noisy voices
                // are AX voice frames that mixed to loud near-Nyquist noise, with the last one's kind.
                uint32_t peak = 0, clipped = 0;
                double hf = 0.0;
                Audio_HLE_TakeOutputStats(&peak, &clipped, &hf);
                uint32_t voiceFormat = 0, voiceRatio = 0, voiceRms = 0;
                const uint32_t noisyVoices = AxDspHle::TakeNoisyVoiceStats(&voiceFormat, &voiceRatio, &voiceRms);
                char last[96] = "";
                if (noisyVoices) {
                    std::snprintf(last, sizeof(last), " (last: format %#x, %.0f Hz, rms %u)", voiceFormat,
                                  voiceRatio * 32000.0 / 65536.0, voiceRms);
                }
                const uint32_t limited = AxDspHle::TakeLimitedFrames();
                RT_LOGF(RT_TAG_VI, "audio level: peak %u, %u clipped samples, %u limited frames, hf %.2f, "
                        "%u noisy voice frames%s\n",
                        peak, clipped, limited, hf, noisyVoices, last);
            }
            {
                // The renderer: the frame worker's time a cycle, of which preparing the next frame (where a
                // GPU that is behind holds it), and the game thread's wait for it.
                static AuroraFrameWorkerTotals s_lastWorker{};
                AuroraFrameWorkerTotals worker{};
                aurora_get_frame_worker_totals(&worker);
                const uint64_t cycles = worker.cycles - s_lastWorker.cycles;
                RT_LOGF(RT_TAG_VI, "render: worker %.2f ms a cycle (prepare %.2f) in %llu cycles, game waited %.2f ms "
                        "a frame, %u shaders queued\n",
                        cycles ? (worker.busyNanos - s_lastWorker.busyNanos) / 1e6 / cycles : 0.0,
                        cycles ? (worker.prepareNanos - s_lastWorker.prepareNanos) / 1e6 / cycles : 0.0,
                        static_cast<unsigned long long>(cycles),
                        (worker.producerWaitNanos - s_lastWorker.producerWaitNanos) / 1e6 / n,
                        aurora_get_queued_pipeline_count());
                s_lastWorker = worker;
                {
                    char texReport[256];
                    aurora_texture_memory_report(texReport, sizeof(texReport));
                    RT_LOGF(RT_TAG_VI, "textures: %s\n", texReport);
                }
                // Taken with the GX thread off as well (then all zero): the gxhle line reports the closures.
                uint64_t chunks = 0, closures = 0, bytes = 0, waitNanos = 0, busyNanos = 0;
                uint64_t syncs[7] = {};
                AuroraTakeGxThreadStats(&chunks, &closures, &bytes, syncs, 7, &waitNanos, &busyNanos);
                if (AuroraGxThreadEnabled()) {
                    // BASARA_GX_THREAD=1: what the producer handed over a frame, why it waited for the GX
                    // thread (draw done, begin/end frame, queries, copies, settings, other) and for how long.
                    RT_LOGF(RT_TAG_VI, "gx thread: busy %.2f ms, game waited %.2f ms a frame; %.1f chunks (%.0f KB), "
                            "%.1f calls a frame; syncs a frame: drawdone %.1f, begin %.1f, end %.1f, query %.1f, "
                            "copy %.1f, settings %.1f, other %.1f\n",
                            busyNanos / 1e6 / n, waitNanos / 1e6 / n, chunks / double(n), bytes / 1024.0 / n,
                            closures / double(n), syncs[0] / double(n), syncs[1] / double(n), syncs[2] / double(n),
                            syncs[3] / double(n), syncs[4] / double(n), syncs[5] / double(n), syncs[6] / double(n));
                }
                {
                    // How often each GX HLE mechanism ran a frame (GxHleCounters in gx_internal.h) and the
                    // closures posted to the GX thread: the per-call costs the profiles suggest need counts.
                    char gxhle[512];
                    GX_HLE_TakeCounterReport(gxhle, sizeof(gxhle), n);
                    RT_LOGF(RT_TAG_VI, "gxhle: %s, %.1f closures\n", gxhle, closures / n);
                    // Indirect calls whose target the dispatch memo did not hold: each one searches the
                    // generated table, with cache misses on the way (FindRawByAddressPtrMiss).
                    static uint64_t s_lastDispatchMisses = 0;
                    const uint64_t dispatchMisses = TranslatedFunctionRegistry::RawDispatchMissCount();
                    RT_LOGF(RT_TAG_VI, "dispatch: %.0f indirect-call memo misses a frame, %zu runtime redirects\n",
                            (dispatchMisses - s_lastDispatchMisses) / n, TranslatedFunctionRegistry::RuntimeRedirectCount());
                    s_lastDispatchMisses = dispatchMisses;
                }
                const SystemStats sys = SampleSystemStats();
                std::string clusters;
                for (const int mhz : sys.clusterMHz) {
                    clusters += clusters.empty() ? "" : "/";
                    clusters += std::to_string(mhz);
                }
#if defined(__ANDROID__)
                const int cpu = sched_getcpu();
                const std::string clockText = GameThreadClockText();
#else
                const int cpu = -1;
                const std::string clockText;
#endif
                RT_LOGF(RT_TAG_VI, "system: game thread on cpu %d, process cpu %.0f%% of %d cores, clusters %s MHz, "
                        "cpu %.0f C, gpu %d%% %d MHz %.0f C, ram free %.2f GB, battery %.0f C, "
                        "thermal headroom %.2f status %d%s%s\n",
                        cpu, sys.processCpuPercent, sys.cores, clusters.c_str(), sys.cpuTempC, sys.gpuBusyPercent,
                        sys.gpuMHz, sys.gpuTempC, sys.ramAvailableBytes / 1073741824.0, sys.batteryTempC,
                        Thermal::Headroom(), Thermal::Status(), Thermal::Hot() ? " (hot)" : "", clockText.c_str());
            }
            g_mainWaits.clear();
            g_idleByEnder.fill(0);
            g_idleCountByEnder.fill(0);
            g_idleByThread.clear();
            times = FrameTimes{};
            times.windowStart = now;
            times.lastPresentEnd = now;
        }
    }
    settings_overlay::AdvancePresentedFrame();
    g_auroraFrameActive.store(false, std::memory_order_release);
    g_auroraFrameHadWork.store(false, std::memory_order_release);
    if (presentedXfb) {
        std::lock_guard<std::mutex> lock(g_viMutex);
        g_vi.hasValidXfb = false;
        g_vi.readyXfb = 0;
    }
    // Pre-warm the next frame so subsequent GX work has a valid frame context.
    {
        UpdateAuroraAndProcessEvents();
        if (BeginAuroraFrame()) {
            g_auroraFrameActive.store(true, std::memory_order_release);
        }
    }
}

// -----------------------------------------------------------------------------
// VI_HLE_SetXfbReady - Called by GXCopyDisp to signal EFB->XFB copy completed.
// This marks that we now have valid framebuffer data to present.
// -----------------------------------------------------------------------------
void VI_HLE_SetXfbReady(uint32_t xfbAddr) {
    std::lock_guard<std::mutex> lock(g_viMutex);
    g_vi.hasValidXfb = true;
    g_vi.readyXfb = xfbAddr;
    if (g_vi.currentFrameBuffer == 0 && g_vi.nextFrameBuffer == 0) {
        g_vi.currentFrameBuffer = xfbAddr;
        g_vi.nextFrameBuffer = xfbAddr;
        g_vi.pendingNextFrameBuffer = xfbAddr;
        WriteGuestStateLocked();
    } else if (g_vi.nextFrameBuffer != xfbAddr) {
        g_vi.nextFrameBuffer = xfbAddr;
        g_vi.pendingNextFrameBuffer = xfbAddr;
    }
}

// VIInit (0x801BC7A0) and its lower-level helper __VIInit (0x801BC5A0) both
// program MMIO at 0xCC0020xx on hardware. We skip all hardware access and seed
// the same defaults instead, so the two entry points share one body.
// Save states (savestate.cpp): kSaveStateViWords words in, or out with restore.
constexpr size_t kSaveStateViWords = 32;
bool VI_SaveStateWords(bool restore, uint32_t* w, size_t n) {
    if (n != kSaveStateViWords) return false;
    std::lock_guard<std::mutex> lock(g_viMutex);
    ViState& v = g_vi;
    uint32_t* const fields[] = {&v.tvFormat, &v.nextFrameBuffer, &v.currentFrameBuffer, &v.retraceCount,
                                &v.preRetraceCallback, &v.postRetraceCallback, &v.renderWidth, &v.renderHeight,
                                &v.viXOrigin, &v.viYOrigin, &v.xfbWidth, &v.xfbHeight, &v.readyXfb,
                                &v.pendingNextFrameBuffer, &v.pendingTvFormat, &v.pendingRenderWidth,
                                &v.pendingRenderHeight, &v.pendingViXOrigin, &v.pendingViYOrigin,
                                &v.pendingXfbWidth, &v.pendingXfbHeight};
    constexpr size_t kFields = sizeof(fields) / sizeof(fields[0]);
    static_assert(kFields + 8 <= kSaveStateViWords);
    bool* const bools[] = {&v.initialized, &v.black, &v.fieldOdd, &v.hasValidXfb, &v.pendingBlack, &v.flushArmed};
    if (!restore) {
        for (size_t i = 0; i < kSaveStateViWords; ++i) w[i] = 0;
        for (size_t i = 0; i < kFields; ++i) w[i] = *fields[i];
        for (size_t i = 0; i < 6; ++i) w[kFields + i] = *bools[i] ? 1u : 0u;
        w[kFields + 6] = static_cast<uint32_t>(v.retraceInterval.count());
        w[kFields + 7] = static_cast<uint32_t>(v.pendingRetraceInterval.count());
        return true;
    }
    for (size_t i = 0; i < kFields; ++i) *fields[i] = w[i];
    for (size_t i = 0; i < 6; ++i) *bools[i] = w[kFields + i] != 0;
    if (w[kFields + 6] != 0) v.retraceInterval = std::chrono::microseconds(w[kFields + 6]);
    if (w[kFields + 7] != 0) v.pendingRetraceInterval = std::chrono::microseconds(w[kFields + 7]);
    v.lastRetrace = Clock::now();
    return true;
}

static void SeedViStateForInit(CpuContext* ctx, const char* who)
{
    RT_LOG(RT_TAG_VI) << who << " called: seeding VI state (HLE)" << std::endl;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
    }
    ViSetR3(ctx, 0);
}

extern "C" void VIInit_HLE_801b94a4(CpuContext* ctx)
{
    SeedViStateForInit(ctx, "VIInit_801b94a4");
}
PPC_NATIVE_OVERRIDE_VOID(805CEFF0, VIInit_HLE_801b94a4, (CpuContext* ctx), (ctx));

extern "C" void __VIInit_HLE_801b9294(CpuContext* ctx)
{
    SeedViStateForInit(ctx, "__VIInit_801b9294");
}
PPC_NATIVE_OVERRIDE_VOID(805CEDF0, __VIInit_HLE_801b9294, (CpuContext* ctx), (ctx));

// -----------------------------------------------------------------------------
// Helper stubs referenced by VIInit switch cases (case D variants).
// These are hardware-specific; treat as no-ops to keep control flow intact.
// -----------------------------------------------------------------------------
extern "C" void VIInit_caseD_0_HLE_801b9934(CpuContext* ctx)
{
    (void)ctx;
    RT_LOG(RT_TAG_VI) << "VIInit_caseD_0_801b9934 stubbed" << std::endl;
}

extern "C" void VIInit_caseD_1_HLE_801b993c(CpuContext* ctx)
{
    (void)ctx;
    RT_LOG(RT_TAG_VI) << "VIInit_caseD_1_801b993c stubbed" << std::endl;
}

extern "C" void VIInit_caseD_2_HLE_801b9944(CpuContext* ctx)
{
    (void)ctx;
    RT_LOG(RT_TAG_VI) << "VIInit_caseD_2_801b9944 stubbed" << std::endl;
}

// -----------------------------------------------------------------------------
// VISetPreRetraceCallback (0x801BC3E0)
// -----------------------------------------------------------------------------
extern "C" void VISetPreRetraceCallback_HLE_801b90f4(CpuContext* ctx)
{
    const uint32_t newCb = ctx ? ctx->gpr[3] : 0;
    uint32_t prev = 0;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        prev = g_vi.preRetraceCallback;
        g_vi.preRetraceCallback = newCb;
        WriteGuestStateLocked();
    }
    ViSetR3(ctx, prev);
}
PPC_NATIVE_OVERRIDE_VOID(805CEC30, VISetPreRetraceCallback_HLE_801b90f4, (CpuContext* ctx), (ctx));

// -----------------------------------------------------------------------------
// VISetPostRetraceCallback (0x801BC430)
// -----------------------------------------------------------------------------
extern "C" void VISetPostRetraceCallback_HLE_801b9138(CpuContext* ctx)
{
    const uint32_t newCb = ctx ? ctx->gpr[3] : 0;
    uint32_t prev = 0;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        prev = g_vi.postRetraceCallback;
        g_vi.postRetraceCallback = newCb;
        WriteGuestStateLocked();
    }
    ViSetR3(ctx, prev);
}
PPC_NATIVE_OVERRIDE_VOID(805CEC80, VISetPostRetraceCallback_HLE_801b9138, (CpuContext* ctx), (ctx));

// -----------------------------------------------------------------------------
// VIGetDTVStatus (0x801BE070)
// Reads DTV status from VI hardware (MMIO 0xCC00206E). Stub to "not ready".
// -----------------------------------------------------------------------------
extern "C" void VIGetDTVStatus_HLE_801bad38(CpuContext* ctx)
{
    ViSetR3(ctx, 0); // return 0 -> not ready / disabled
}
PPC_NATIVE_OVERRIDE_VOID(805D0910, VIGetDTVStatus_HLE_801bad38, (CpuContext* ctx), (ctx));

// VIGetScanMode (Utage 0x805D08B0; newer SDK than Basara's): 2 progressive when VICLK is 54 MHz,
// else 1/0 from DCR. No VI hardware here: interlaced, as VIGetDTVStatus reports no component cable.
extern "C" void VIGetScanMode_HLE_utage(CpuContext* ctx)
{
    ViSetR3(ctx, 0);
}
PPC_NATIVE_OVERRIDE_VOID(805D08B0, VIGetScanMode_HLE_utage, (CpuContext* ctx), (ctx));

// -----------------------------------------------------------------------------
// VIConfigure & related helpers: translate GXRenderModeObj into guest globals.
// -----------------------------------------------------------------------------
extern "C" void VIConfigure_HLE_801b9f6c(CpuContext* ctx)
{
    // One read of the guest GXRenderModeObj serves both the VI pending state and
    // aurora, rather than unpacking the same 0x39 bytes twice.
    const uint32_t renderModePtr = ctx ? ctx->gpr[3] : 0;
    GXRenderModeObj renderMode{};
    if (!ReadGuestRenderModeObj(renderModePtr, renderMode)) {
        RT_LOG(RT_TAG_VI) << "VIConfigure: invalid GXRenderModeObj pointer 0x"
                  << std::hex << renderModePtr << std::dec << std::endl;
        ViSetR3(ctx, 0);
        return;
    }

    const uint32_t decodedTvFormat =
        ExtractTvFormat(static_cast<uint32_t>(renderMode.viTVmode));
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();

        // Write to PENDING state - will be committed on next retrace after VIFlush
        g_vi.pendingTvFormat = decodedTvFormat;
        g_vi.pendingRetraceInterval = IntervalForFormat(g_vi.pendingTvFormat);
        g_vi.pendingRenderWidth =
            renderMode.viWidth != 0 ? renderMode.viWidth : renderMode.fbWidth;
        g_vi.pendingRenderHeight =
            renderMode.viHeight != 0 ? renderMode.viHeight : renderMode.xfbHeight;
        g_vi.pendingViXOrigin = renderMode.viXOrigin;
        g_vi.pendingViYOrigin = renderMode.viYOrigin;
        g_vi.pendingXfbWidth = renderMode.fbWidth;
        g_vi.pendingXfbHeight =
            renderMode.xfbHeight != 0 ? renderMode.xfbHeight : renderMode.efbHeight;
    }

    ::VIConfigure(&renderMode);

    ViSetR3(ctx, 0);
}
PPC_NATIVE_OVERRIDE_VOID(805CFAD0, VIConfigure_HLE_801b9f6c, (CpuContext* ctx), (ctx));

extern "C" void VIFlush_HLE_801ba9a4(CpuContext* ctx)
{
    uint32_t guestNextFb = 0;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();

        if (g_vi.pendingNextFrameBuffer == 0) {
            try {
                guestNextFb = Memory::Read32(kViNextFrameBufferAddr);
            } catch (const Memory::AccessViolation&) {
                guestNextFb = 0;
            }
            if (guestNextFb == 0) {
                try {
                    guestNextFb = Memory::Read32(kViNextFrameBufferHwAddr);
                } catch (const Memory::AccessViolation&) {
                    guestNextFb = 0;
                }
            }
            if (guestNextFb != 0) {
                g_vi.pendingNextFrameBuffer = guestNextFb;
            }
        }
        
        // Arm only; the commit happens at the next retrace (see ViState).
        g_vi.flushArmed = true;
    }

    // NOTE: We do NOT set hasValidXfb here. Frame readiness is signaled ONLY by
    // GXCopyDisp (which sets hasValidXfb = true), as that's when the EFB->XFB
    // copy is complete and we have a valid frame to present.

    ViSetR3(ctx, 0);
}
PPC_NATIVE_OVERRIDE_VOID(805D0500, VIFlush_HLE_801ba9a4, (CpuContext* ctx), (ctx));

extern "C" void VISetNextFrameBuffer_HLE_801baab8(CpuContext* ctx)
{
    const uint32_t fbPtr = ctx ? ctx->gpr[3] : 0;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        // Write to PENDING state - will be committed on next retrace after VIFlush
        g_vi.pendingNextFrameBuffer = fbPtr;
        // Also update guest memory for SDK code that reads this directly
        WriteGuestStateLocked();
    }
    ViSetR3(ctx, 0);
}
PPC_NATIVE_OVERRIDE_VOID(805D0620, VISetNextFrameBuffer_HLE_801baab8, (CpuContext* ctx), (ctx));

extern "C" void VIGetNextFrameBuffer_HLE_801bab24(CpuContext* ctx)
{
    uint32_t fb = 0;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        // Return PENDING value - what was set by VISetNextFrameBuffer
        fb = g_vi.pendingNextFrameBuffer;
    }
    ViSetR3(ctx, fb);
    VI_HLE_PollRetrace(ctx);
}

extern "C" void VISetBlack_HLE_801bab2c(CpuContext* ctx)
{
    const bool makeBlack = ctx ? (ctx->gpr[3] != 0) : false;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        // Write to PENDING state - will be committed on next retrace after VIFlush
        g_vi.pendingBlack = makeBlack;
    }
    ViSetR3(ctx, 0);
}
PPC_NATIVE_OVERRIDE_VOID(805D0690, VISetBlack_HLE_801bab2c, (CpuContext* ctx), (ctx));

extern "C" void VIGetRetraceCount_HLE_801baba4(CpuContext* ctx)
{
    uint32_t count = 0;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        count = g_vi.retraceCount;
    }
    ViSetR3(ctx, count);
    VI_HLE_PollRetrace(ctx);
}
PPC_NATIVE_OVERRIDE_VOID(805D0710, VIGetRetraceCount_HLE_801baba4, (CpuContext* ctx), (ctx));  // Utage VIGetRetraceCount

extern "C" void VIGetNextField_HLE_801babac(CpuContext* ctx)
{
    bool fieldOdd = false;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        fieldOdd = g_vi.fieldOdd;
    }
    ViSetR3(ctx, fieldOdd ? 1 : 0);
    VI_HLE_PollRetrace(ctx);
}
PPC_NATIVE_OVERRIDE_VOID(805D0720, VIGetNextField_HLE_801babac, (CpuContext* ctx), (ctx));  // Utage VIGetNextField

extern "C" void VIGetCurrentLine_HLE_801bac48(CpuContext* ctx)
{
    uint32_t height = 480;
    std::chrono::nanoseconds interval{16666us};
    Clock::time_point last;
    {
        std::lock_guard<std::mutex> lock(g_viMutex);
        EnsureInitializedLocked();
        height = g_vi.xfbHeight;
        interval = ActiveIntervalLocked();
        last = g_vi.lastRetrace;
    }
    auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - last);
    if (DetClock::Enabled()) {
        uint64_t lastTicks = 0;
        {
            std::lock_guard<std::mutex> lock(g_viMutex);
            lastTicks = g_vi.detLastRetraceTicks;
        }
        const uint64_t now = DetClock::Now();
        elapsed = std::chrono::duration_cast<std::chrono::microseconds>(
            TimeBaseContract::TicksToDuration(now > lastTicks ? now - lastTicks : 0));
    }
    uint32_t line = 0;
    if (interval.count() > 0 && height > 0) {
        const uint64_t scaled = static_cast<uint64_t>(elapsed.count()) * height;
        const uint64_t intervalUs = static_cast<uint64_t>(std::max<int64_t>(1, interval.count() / 1000));
        line = static_cast<uint32_t>(std::min<uint64_t>(height - 1, scaled / intervalUs));
    }
    ViSetR3(ctx, line);
}
PPC_NATIVE_OVERRIDE_VOID(805D07C0, VIGetCurrentLine_HLE_801bac48, (CpuContext* ctx), (ctx));

extern "C" void VIWaitForRetrace_HLE_801b99ec(CpuContext* ctx)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    
    if (Fiber::GuestFiberManager::IsInitialized()) {
        const int32_t irqState = OS__DisableInterrupts_801a65ac();
        uint32_t retraceCount = 0;
        {
            std::lock_guard<std::mutex> lock(g_viMutex);
            EnsureInitializedLocked();
            retraceCount = g_vi.retraceCount;
        }

        do {
            cpu->gpr[3] = kViRetraceQueueAddr;
            OSSleepThread_HLE_801aa9b8(cpu);

            {
                std::lock_guard<std::mutex> lock(g_viMutex);
                EnsureInitializedLocked();
                if (g_vi.retraceCount != retraceCount) {
                    break;
                }
            }
        } while (true);

        OS__RestoreInterrupts_801a65d4(irqState);
    } else {
        std::chrono::nanoseconds interval{16666us};
        Clock::time_point target;
        {
            std::lock_guard<std::mutex> lock(g_viMutex);
            EnsureInitializedLocked();
            interval = ActiveIntervalLocked();
            target = g_vi.lastRetrace + interval;
        }

        const auto now = Clock::now();
        if (now < target) {
            SleepPreciselyUntil(target, true);
        }
        AdvanceRetrace(cpu, target, true);
    }
    ViSetR3(cpu, 0);
}
PPC_NATIVE_OVERRIDE_VOID(805CF540, VIWaitForRetrace_HLE_801b99ec, (CpuContext* ctx), (ctx));

// Utage: the save manager's busy query (0x8010EA8C, state != 0). See tools/u_manual.py.
extern "C" void UtageSaveBusy_HLE_8010ea8c(CpuContext* ctx)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    const uint32_t caller = cpu->lr;
    cpu->gpr[3] = ::Memory::Read32(0x808F40D4u);  // the manager (r13-0x644C)
    InvokeIndirectCpu(0x807F187Cu, cpu);          // its state, read under its mutex
    const uint32_t busy = cpu->gpr[3] != 0 ? 1u : 0u;
    if (busy && (caller == 0x8010E77Cu || caller == 0x8010E7DCu)) {
        VIWaitForRetrace_HLE_801b99ec(cpu);  // the spin loops: give the worker a frame
    }
    // The save page's two steps that wait for a save: 0x804EC234 (r29 = the page, r30 = 1: it shows the step's message itself) and
    // 0x804EBDCC, the very first save, "creating new save data" (r30 = the page, every caller lets it show its message). When the job
    // ended with an error (a full storage, a refused save) the game leaves the page's +0x2C (0 saved, 1 not saved, else stay here
    // for good) as it was, -1 on a new page: "saving" for ever. Now it does what it does for a save that can't even start: 1 and
    // the message 0x1A, and the page goes on to its own "not saved" and back to the menu.
    // A player whose first save failed may go on without one: the game keeps that answer (sSave +0x21DFC, 0x804E97EC) as if a broken
    // save lay on the disk. A new save made later in the menu goes through, but the game would call it broken until the next start:
    // no save and no auto save any more, and it offers to delete it. A new save that is there ends that answer.
    if (!busy && (caller == 0x804EC318u || caller == 0x804EBEE0u)) {
        const bool create = caller == 0x804EBEE0u;
        const int32_t result = static_cast<int32_t>(::Memory::Read32(::Memory::Read32(0x808F40D4u) + 0xF310u));  // the job's (0x807F18F4)
        const uint32_t page = static_cast<uint32_t>(cpu->gpr[create ? 30 : 29]);
        if (result != 0 && ::Memory::Read32(page) == 0x808AD6B4u) {
            RT_LOGF(RT_TAG_NAND, "the game's %s failed (%d): its page says so and goes back\n", create ? "first save" : "save", result);
            ::Memory::Write32(page + 0x2Cu, 1u);
            if (create || cpu->gpr[30] == 1u) {
                cpu->gpr[3] = page;
                cpu->gpr[4] = 0x1Au;
                InvokeIndirectCpu(0x804EB36Cu, cpu);
            }
        } else if (create && result == 0 && ::Memory::Read32(page) == 0x808AD6B4u && ::Memory::Read32(page + 0xB4u) == 0) {
            const uint32_t without = ::Memory::Read32(0x808F34C0u) + 0x21DFCu;
            if (::Memory::Read8(without) != 0) {
                RT_LOGF(RT_TAG_NAND, "a new save is there: the game saves again\n");
                ::Memory::Write8(without, 0);
            }
        }
    }
    ViSetR3(cpu, busy);
}
PPC_NATIVE_OVERRIDE_VOID(8010EA8C, UtageSaveBusy_HLE_8010ea8c, (CpuContext* ctx), (ctx));

