#include "cpu_boost.h"
#include "det_clock.h"
#include "display_settings.h"
#include "hle_stubs.h"
#include "host_suspend.h"
#include "graphics_info.h"

#include "memory.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "heat_guard.h"
#include "thermal.h"

#include <dolphin/gx/GXAurora.h>
#include <dolphin/vi.h>

#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iterator>
#include <string>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>

#include <aurora/aurora.h>
#include <aurora/gfx.h>
#if defined(__ANDROID__)
#include <SDL3/SDL.h>
#include <android/native_window.h>
#include <dlfcn.h>
#endif

namespace DisplaySettings {
namespace {

// Basara: NSMBW widened its EGG::Screen / dScreen / mVideo canvas here by writing their statics
// (0x803504E0, 0x8042AF0C, 0x8042A058, ...). Those are Basara .text, so only the host side (the
// renderer and aurora's 3D projection) follows the aspect; the game's own canvas is left alone.
constexpr float kLinesPerScale = 480.0f;
constexpr float kRatio16x9 = 16.0f / 9.0f;

std::mutex g_mutex;
Settings g_current;
Settings g_pending;
bool g_hasPending = false;
bool g_rendererDirty = true;
uint32_t g_surfaceWidth = 0;
uint32_t g_surfaceHeight = 0;

// Dynamic resolution: a factor on the player's render lines, lowered while the renderer holds the
// game back and raised again once it has room. The player's choice stays the ceiling.
constexpr float kDynSteps[] = {1.0f, 0.9f, 0.8f, 0.7f, 0.6f, 0.5f};
constexpr int kDynStepCount = static_cast<int>(sizeof(kDynSteps) / sizeof(kDynSteps[0]));
// Floor 240 lines (0.5x), as in 1.1. 1.2 raised it to 480 for a sharper picture on Mali, and that
// left dynamic resolution with nothing to do at 1x, the most common setting on weak phones: ultimates
// and cutscenes that 1.1 carried at 240-360 lines stayed at 480 and fell to 5-20 fps (1.2 reports,
// Adreno 610/618, Mali-G52/G57). Coarse for a moment beats a slide show; the steps climb back.
constexpr float kDynMinLines = 240.0f;
// Emergency only: a GPU far past its budget (an ultimate's full-screen effects took a Mali-G52 MC2 to
// 46-64 ms a frame at 480 lines under the 30 FPS Lock) may drop below the floor to this many lines,
// in one jump, and climbs back to 480 the usual way once the GPU has room again.
constexpr float kDynEmergencyLines = 336.0f;
constexpr double kDynEmergencyGpuMs = 22.0;   // per 60 fps frame; doubled under the 30 FPS Lock
constexpr uint64_t kDynEmergencyDrops = 6;    // presenter drops in one window (a tenth of the frames)
// A spike also jumps to the step predicted to fit, down to the 240-line floor (the emergency lines, 336,
// date from the 480-line floor and now stop above it). The frame time is split into a part that stays at
// any render size (the surface-size passes, the encode) and a part that follows the pixels, the square
// of the line factor; the aim is a share of the frame period. An OPPO A54 (GE8320, 30 FPS Lock) on the
// 3D main menu at 1x went 100% -> 70% at "prepare 66.8 ms", then 70 -> 60 -> 50 a step per five
// windows: 14-20 fps for ~18 s (1.0.7-dev22). Its worker time there fit ~13 ms + 51 ms x the pixel
// share, which this model puts at 50% in one jump. BASARA_DYNRES_JUMP=0: the emergency lines only.
constexpr double kDynJumpShare = 0.8;         // of the frame period (26.7 ms under the 30 FPS Lock)
constexpr double kDynJumpFixedShare = 0.25;   // of the measured frame time, kept at any render size
bool DynJump() {
    static const bool on = [] {
        const char* v = std::getenv("BASARA_DYNRES_JUMP");
        return v == nullptr || v[0] != '0';
    }();
    return on;
}
// Under 480 lines already (Ultra Low: 360) the emergency floor is 70% of the player's lines, never
// below 240: 336 sat above 360 x 0.9, so dynamic resolution could not move there at all.
constexpr float kDynEmergencyMinLines = 240.0f;
bool g_dynEmergency = false;

float EmergencyLines(float lines) {
    return std::min(kDynEmergencyLines, std::max(kDynEmergencyMinLines, lines * 0.7f));
}
constexpr uint32_t kDynWindowFrames = 60;     // one decision a second at 60 fps
// ...or after this long, with this many frames: a Mali-G57 MC2 at 2x drew a battle at 11 fps, where 60
// frames took 5.5 s before the GPU spike jump. 30 fps keeps its 60 frames in 2 s.
constexpr double kDynWindowMaxSeconds = 2.0;
constexpr uint32_t kDynWindowMinFrames = 10;
constexpr double kDynDownBusyMs = 15.0;       // worker this busy a cycle: it is the limit
constexpr double kDynDownWaitMs = 2.0;        // ...or the game waits this long a frame for it
constexpr double kDynDownWaitBusyMs = 13.0;  //    while the worker is at least this busy
constexpr double kDynUpBusyMs = 11.5;         // predicted worker time at the next step up
// Vulkan: the GPU's own time a presented frame (timestamps). The worker there hands the GPU its
// work and goes on, so a GPU that fills the frame barely shows in the worker's time.
constexpr double kDynDownGpuMs = 15.5;        // GPU this busy a frame: it is the limit
constexpr double kDynUpGpuMs = 14.0;          // predicted GPU time at the next step up
constexpr int kDynUpWindows = 3;              // calm windows in a row before stepping up
constexpr int kDynUpWindowsMax = 24;          // ...raised up to this while steps up keep bouncing back
constexpr int kDynBounceWindows = 5;          // a step down this soon after a step up is a bounce
constexpr int kDynMinGapWindows = 5;          // windows between two dynamic steps (each one rebuilds the targets)
int g_dynSinceChange = 1 << 20;
// While the phone runs hot (Thermal::Hot, ten seconds ahead), at least this step: the GPU shares the
// SoC's heat budget with the CPU, so fewer pixels keep the CPU clocks up in a long battle.
constexpr int kDynHotStep = 2;                // 80%
// ...but only while the GPU does a real share of the frame: a CPU-bound game gains nothing from it.
constexpr double kDynHotBusyMs = 8.0;
// PowerVR: an OPPO A54 (GE8320) ran out of GPU memory in a battle (vkQueueSubmit2:
// VK_ERROR_OUT_OF_DEVICE_MEMORY) after dynamic resolution held 90%, and froze another time 10 s after a
// step to 100%; every run that stayed at 80% or below was clean, and the game's own GPU memory stayed
// flat (no leak). Dynamic resolution goes no higher than 80% there; a fixed resolution is left alone.
int DynTopStep() {
    std::string name = GraphicsInfo::Name();
    std::transform(name.begin(), name.end(), name.begin(), [](unsigned char c) { return std::tolower(c); });
    return name.find("powervr") != std::string::npos ? 2 : 0;
}
std::atomic<bool> g_dynEnabled{false};
int g_dynStep = 0;
int g_dynCalm = 0;
int g_dynUpNeed = kDynUpWindows;              // calm windows needed now (grows on bounces)
int g_dynSinceUp = 1 << 20;                   // windows since the last step up
uint32_t g_dynFrames = 0;
bool g_dynSkipWindow = true;                  // the window after a resize carries its stall
AuroraFrameWorkerTotals g_dynLast{};
// The GPU timestamps fill the frame period at any resolution, the clock lowered to fit: under the 30 FPS
// Lock (an OPPO A18, Mali-G52 MC2: 29.9 ms a frame at 1128x504 and at 967x432) and at 60 fps (an Infinix
// X6882, Mali-G57 MC2: 16.0-16.6 ms a frame from 100% down to 50% in the menus, at 59.6 fps with no
// frame late). So the GPU time alone took a steady picture down a step after another. A step down also
// needs frames that came late, from the window's wall time: its game frames in that many seconds, the
// background left out.
std::chrono::steady_clock::time_point g_dynWindowStart{};
uint64_t g_dynWindowPaused = 0;               // HostSuspend::PausedNanoseconds() at g_dynWindowStart
constexpr double kDynMissShare = 0.95;        // a window this far under the target fps (57, 28.5) missed frames
constexpr double kDynHoldShare = 59.0 / 60.0; // ...and this close to it (59, 29.5) held every one

// Basara's cameras are all 4:3 and widescreen is the host's (ApplyGuestCameraAspect, aurora's wide
// projection), so every aspect applies while playing: 4:3 writes the stock camera aspect back.
int32_t EffectiveAspect(int32_t aspect) {
    if (aspect == kAspectFill && g_surfaceHeight > g_surfaceWidth) {
        return kAspect16x9;  // portrait: the picture above the touch controls
    }
    return aspect;
}

bool SurfaceWiderThan169() {
    return g_surfaceWidth != 0 && g_surfaceHeight != 0 &&
           static_cast<float>(g_surfaceWidth) / static_cast<float>(g_surfaceHeight) > kRatio16x9;
}

// Render scale 0 ("match screen resolution"): exactly as many lines as the picture is tall on the
// surface, so it renders 1:1 (a 2560x1080 surface in Fill renders 2560x1080, with the game's view
// widened to match), not the window size with the EFB's workspace rows squeezed in.
float RenderLines(float renderScale, int32_t aspect) {
    if (renderScale > 0.0f || g_surfaceWidth == 0 || g_surfaceHeight == 0) {
        return LinesForScale(renderScale);
    }
    const float w = static_cast<float>(g_surfaceWidth), h = static_cast<float>(g_surfaceHeight);
    const bool fillsSurface = aspect == kAspectFill;
    const float pictureAspect = aspect == kAspect4x3 ? 4.0f / 3.0f : kRatio16x9;
    return fillsSurface ? h : std::min(h, w / pictureAspect);
}

void ApplyRenderer(const Settings& settings) {
    const int32_t aspect = EffectiveAspect(settings.aspect);
    if (aspect == kAspect4x3) {
        AuroraSetViewportPolicy(AURORA_VIEWPORT_FIT);
        VILockAspectRatio(4, 3);
    } else if (aspect == kAspect16x9) {
        VIUnlockAspectRatio();
        AuroraSetViewportPolicy(AURORA_VIEWPORT_16_9);
    } else {
        // The framebuffer takes the surface's aspect; the game draws the wider view into it.
        VIUnlockAspectRatio();
        AuroraSetViewportPolicy(AURORA_VIEWPORT_STRETCH);
    }
    const float lines = RenderLines(settings.renderScale, aspect);
    const float factor = kDynSteps[g_dynStep];  // 0 (100%) unless dynamic resolution or the heat lowered it
    const float floorLines = g_dynEmergency ? std::min(EmergencyLines(lines), kDynMinLines) : kDynMinLines;
    const float dynLines = factor < 1.0f && lines > 0.0f ? std::max(std::min(lines, floorLines), lines * factor)
                                                         : lines;
    VISetFrameBufferLines(dynLines);
    RT_LOGF(RT_TAG_VI, "display: aspect %d%s, render %.0f lines (%.2gx, dynamic %.0f%%), surface %ux%u\n", aspect,
            aspect != settings.aspect ? " (game booted in 4:3)" : "", dynLines, settings.renderScale,
            factor * 100.0f, g_surfaceWidth, g_surfaceHeight);
}

// Once a window: steps the dynamic factor from the frame worker's time. Returns true when it changed.
bool DynamicResolutionTick() {
    const bool dynamic = g_dynEnabled.load(std::memory_order_relaxed);
    // Only the little cores left (CpuBoost::LittleCoresHold): the heat's step at once, not a window at a time. Below 1x
    // the player has chosen fewer lines himself, and they stay.
    const bool cores = CpuBoost::LittleCoresHold() &&
                       RenderLines(g_current.renderScale, EffectiveAspect(g_current.aspect)) >= kLinesPerScale;
    const bool hot = Thermal::Hot() || cores;
    // The heat guard (heat_guard.h): its step at once, and never above it while it holds. Below 1x likewise not.
    const int guardStep = RenderLines(g_current.renderScale, EffectiveAspect(g_current.aspect)) >= kLinesPerScale
                              ? HeatGuard::ResolutionStep() : 0;
    if (cores && g_dynStep < kDynHotStep) {
        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (only the little cores left)\n",
                kDynSteps[g_dynStep] * 100.0f, kDynSteps[kDynHotStep] * 100.0f);
        g_dynStep = kDynHotStep;
        g_dynCalm = 0;
        g_dynSinceChange = 0;
        g_dynSkipWindow = true;
        return true;
    }
    if (g_dynStep < guardStep) {
        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (heat guard)\n", kDynSteps[g_dynStep] * 100.0f,
                kDynSteps[guardStep] * 100.0f);
        g_dynStep = guardStep;
        g_dynCalm = 0;
        g_dynSinceChange = 0;
        g_dynSkipWindow = true;
        return true;
    }
    if (!dynamic && !hot && g_dynStep <= guardStep) {
        g_dynFrames = 0;
        g_dynSkipWindow = true;  // the worker totals since now are stale when this wakes up
        g_dynWindowStart = {};
        return false;
    }
    if (!dynamic && !hot) {
        // Neither the player's dynamic resolution nor the heat: back to full, a step a window.
        if (++g_dynFrames < kDynWindowFrames) {
            return false;
        }
        g_dynFrames = 0;
        g_dynWindowStart = {};
        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (cool again)\n", kDynSteps[g_dynStep] * 100.0f,
                kDynSteps[g_dynStep - 1] * 100.0f);
        g_dynStep -= 1;
        g_dynCalm = 0;
        if (g_dynStep == 0) g_dynEmergency = false;
        return true;
    }
    if (dynamic && g_dynStep < DynTopStep()) {
        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (the most on PowerVR)\n",
                kDynSteps[g_dynStep] * 100.0f, kDynSteps[DynTopStep()] * 100.0f);
        g_dynStep = DynTopStep();
        g_dynCalm = 0;
        g_dynSinceChange = 0;
        g_dynSkipWindow = true;
        return true;
    }
    ++g_dynFrames;
    // The window's wall time, the background left out (unknown, -1, for the first one).
    const auto windowNow = std::chrono::steady_clock::now();
    const uint64_t pausedNow = HostSuspend::PausedNanoseconds();
    double secs = -1.0;
    if (g_dynWindowStart != std::chrono::steady_clock::time_point{}) {
        secs = std::chrono::duration<double>(windowNow - g_dynWindowStart).count() -
               static_cast<double>(pausedNow - g_dynWindowPaused) / 1e9;
    }
    if (g_dynFrames < kDynWindowFrames && (g_dynFrames < kDynWindowMinFrames || secs < kDynWindowMaxSeconds)) {
        return false;
    }
    const uint32_t frames = g_dynFrames;
    AuroraFrameWorkerTotals now{};
    aurora_get_frame_worker_totals(&now);
    const uint64_t cycles = now.cycles - g_dynLast.cycles;
    const double busyMs = cycles ? (now.busyNanos - g_dynLast.busyNanos) / 1e6 / cycles : 0.0;
    const double waitMs = (now.producerWaitNanos - g_dynLast.producerWaitNanos) / 1e6 / frames;
    const uint64_t gpuFrames = now.gpuFrames - g_dynLast.gpuFrames;
    // Per frame the worker rendered, not per present: the GPU time of frames the presenter dropped
    // lands on the next present, and a Mali-G57 MP1 then read 80-140 ms "a frame" and went to 50%.
    const uint64_t gpuDivisor = std::max<uint64_t>(gpuFrames, cycles);
    const double gpuMs = gpuFrames ? (now.gpuNanos - g_dynLast.gpuNanos) / 1e6 / gpuDivisor : 0.0;
    // Signals that need no GPU timestamps (stock Adreno drivers give implausible ones, so 1.2 never
    // saw its ultimates as a GPU spike): the worker held in prepare by a GPU that is frames behind
    // (the in-flight bound waits there), and frames the presenter threw away.
    const double prepareMs = cycles ? (now.prepareNanos - g_dynLast.prepareNanos) / 1e6 / cycles : 0.0;
    const uint64_t dropped = now.droppedPresents - g_dynLast.droppedPresents;
    g_dynLast = now;
    g_dynFrames = 0;
    const double fps = secs > 0.1 ? frames / secs : -1.0;  // frames a second over the window
    g_dynWindowStart = windowNow;
    g_dynWindowPaused = pausedNow;
    if (g_dynSinceUp < (1 << 20)) {
        ++g_dynSinceUp;
        if (g_dynSinceUp % 30 == 0 && g_dynUpNeed > kDynUpWindows) {
            g_dynUpNeed = std::max(g_dynUpNeed / 2, kDynUpWindows);  // the steps up hold again
        }
    }
    if (g_dynSinceChange < (1 << 20)) {
        ++g_dynSinceChange;
    }
    if (g_dynSkipWindow || cycles == 0) {
        g_dynSkipWindow = false;
        return false;
    }

    int step = g_dynStep;
    const char* reason = "";
    // The thresholds are for a 60 fps picture. Under the 30 FPS Lock a picture has two retraces, so the
    // worker and the GPU get twice the time: a GPU at 16-22 ms there costs no frame, and the 60 fps
    // thresholds took a Mali-G52 MC2 at a steady 30 fps from 720 down to 360 lines for nothing. Render
    // frameskip N draws one frame in N+1: a picture has N+1 times that.
    // An FPS Limit (BasaraFrameskip_Mode 2 = 30, 10-59 = that limit) gives each picture 60/limit retraces.
    const int fsMode = BasaraFrameskip_Mode();
    const int fpsCap = fsMode == 2 ? 30 : fsMode >= 10 && fsMode < 60 ? fsMode : 60;
    const double budget = (60.0 / fpsCap) * (1 + BasaraRenderSkip_Effective());
    const double targetFps = 60.0 / budget;
    const bool missed = (fps > 0.0 && fps < targetFps * kDynMissShare) || dropped > 0 || waitMs > kDynDownWaitMs;
    static const bool s_cycleTest = [] {
        const char* v = std::getenv("BASARA_DYNRES");
        return v && *v == '2';
    }();
    const float curLines = RenderLines(g_current.renderScale, EffectiveAspect(g_current.aspect));
    const bool gpuSpike = gpuMs > kDynEmergencyGpuMs * budget || prepareMs > kDynEmergencyGpuMs * budget ||
                          dropped >= kDynEmergencyDrops;
    if (dynamic && !s_cycleTest && curLines > 0.0f && gpuSpike) {
        // GPU spike: jump straight to the deepest step that keeps the emergency lines.
        const float emergencyLines = EmergencyLines(curLines);
        int target = g_dynStep;
        while (target + 1 < kDynStepCount && curLines * kDynSteps[target + 1] >= emergencyLines - 0.5f) {
            ++target;
        }
        // ...or deeper, to the step predicted to fit (kDynJumpShare), never under the 240-line floor. The
        // frame time is the worker's cycle when the GPU holds it in prepare (no timestamps on tier 0).
        int predicted = -1;
        double frameMs = 0.0;
        if (DynJump()) {
            frameMs = std::max(std::max(gpuMs, busyMs), prepareMs);
            const double wantMs = kDynJumpShare * (1000.0 / 60.0) * budget;
            const double share = (wantMs / std::max(frameMs, 1.0) - kDynJumpFixedShare) / (1.0 - kDynJumpFixedShare);
            const float want = kDynSteps[g_dynStep] * static_cast<float>(std::sqrt(std::clamp(share, 0.0, 1.0)));
            const float floorLines = std::min(emergencyLines, kDynMinLines);
            predicted = g_dynStep;
            while (predicted + 1 < kDynStepCount && kDynSteps[predicted] > want + 0.001f &&
                   curLines * kDynSteps[predicted + 1] >= floorLines - 0.5f) {
                ++predicted;
            }
            target = std::max(target, predicted);
        }
        if (target > g_dynStep &&
            (predicted >= 0 || !g_dynEmergency || curLines * kDynSteps[g_dynStep] > emergencyLines)) {
            g_dynEmergency = true;
            g_dynCalm = 0;
            g_dynSinceChange = 0;
            char predictedNote[64] = "";
            if (predicted >= 0) {
                std::snprintf(predictedNote, sizeof(predictedNote), ", %.1f ms a frame predicts %.0f%%", frameMs,
                              kDynSteps[predicted] * 100.0f);
            }
            RT_LOGF(RT_TAG_VI,
                    "dynamic resolution: %.0f%% -> %.0f%% (gpu spike: gpu %.2f ms, prepare %.2f ms a frame, %llu "
                    "dropped, emergency %.0f lines%s)\n",
                    kDynSteps[g_dynStep] * 100.0f, kDynSteps[target] * 100.0f, gpuMs, prepareMs,
                    static_cast<unsigned long long>(dropped), curLines * kDynSteps[target], predictedNote);
            g_dynStep = target;
            g_dynSkipWindow = true;
            return true;
        }
    }
    if (s_cycleTest) {
        // BASARA_DYNRES=2 (test): walk down every step and back up, one a window.
        static int s_dir = 1;
        if (step + s_dir < 0 || step + s_dir >= kDynStepCount) s_dir = -s_dir;
        step += s_dir;
    } else if (dynamic &&
               (busyMs > kDynDownBusyMs * budget || gpuMs > kDynDownGpuMs * budget ||
                (waitMs > kDynDownWaitMs && busyMs > kDynDownWaitBusyMs * budget)) &&
               missed) {
        g_dynCalm = 0;
        step = std::min(step + 1, kDynStepCount - 1);
        if (step != g_dynStep && g_dynSinceUp <= kDynBounceWindows) {
            g_dynUpNeed = std::min(g_dynUpNeed * 2, kDynUpWindowsMax);  // the last step up did not hold
        }
    } else if (hot && step < kDynHotStep && std::max(busyMs, gpuMs) >= kDynHotBusyMs * budget) {
        g_dynCalm = 0;
        step += 1;
        reason = ", running hot";
    } else if (hot && step <= kDynHotStep) {
        g_dynCalm = 0;  // hold: no step up while hot (CPU-bound: stays where it is, often 100%)
    } else if (!dynamic) {
        step -= 1;  // hot only: below the heat's step from an earlier dynamic run, back up to it
    } else if (step > std::max(DynTopStep(), guardStep)) {
        // Predicted worker time one step up. Measured on Mali (G81, ~9,000 draws) the worker grows about
        // linearly with the line factor, not with the pixel count: most of it is per draw, not per pixel
        // (50% 8 ms, 100% 16.7 ms). The square kept it at 50% for good (8.2 ms -> 11.8 > 11.5).
        const float ratio = kDynSteps[step - 1] / kDynSteps[step];
        const double predicted = busyMs * ratio;
        // Linear like the worker's: on the Redmi (Adreno 618) a calm battle took 12.8 ms at 100% and still
        // 10.5 ms at 60%, most of it in passes at the display's size. The square kept it at 60% for good.
        const double predictedGpu = gpuMs * ratio;
        bool fits = predicted < kDynUpBusyMs * budget && predictedGpu < kDynUpGpuMs * budget;
        // A GPU that fills the frame period reads near it at any resolution, so its prediction never
        // fits: with every frame on time, step up anyway. A step up that does not hold is a bounce and
        // doubles the calm windows needed (g_dynUpNeed).
        if (!fits && predicted < kDynUpBusyMs * budget && fps >= targetFps * kDynHoldShare && waitMs < 1.0 &&
            dropped == 0) {
            fits = true;
        }
        if (fits && ++g_dynCalm >= g_dynUpNeed) {
            g_dynCalm = 0;
            step -= 1;
            g_dynSinceUp = 0;
        } else if (!fits) {
            g_dynCalm = 0;
        }
    }
    // At the 480-line floor a step down changes nothing on screen: hold instead of stepping in the
    // dark (a step up from there would then wait out windows that bought nothing).
    if (step > g_dynStep && !s_cycleTest) {
        const float floorLines = g_dynEmergency ? std::min(EmergencyLines(curLines), kDynMinLines) : kDynMinLines;
        if (curLines > 0.0f && curLines * kDynSteps[g_dynStep] <= floorLines) {
            return false;
        }
    }
    if (step == g_dynStep) {
        return false;
    }
    if (dynamic && !s_cycleTest && g_dynSinceChange < kDynMinGapWindows) {
        return false;  // too soon after the last step: wait (the calm count is kept)
    }
    g_dynSinceChange = 0;
    RT_LOGF(RT_TAG_VI,
            "dynamic resolution: %.0f%% -> %.0f%% (worker %.2f ms a cycle, gpu %.2f ms a frame, game waited %.2f ms a "
            "frame, prepare %.2f ms, %llu dropped, %.1f fps%s)\n",
            kDynSteps[g_dynStep] * 100.0f, kDynSteps[step] * 100.0f, busyMs, gpuMs, waitMs, prepareMs,
            static_cast<unsigned long long>(dropped), fps, reason);
    g_dynStep = step;
    g_dynSkipWindow = true;
    // Back at or above the normal floor: the emergency is over.
    if (g_dynEmergency && (step == 0 || curLines * kDynSteps[step] >= kDynMinLines)) {
        g_dynEmergency = false;
    }
    return true;
}

// Real widescreen (Hor+, 1.1) when Config.toml real_widescreen asks (BASARA_WIDE_GUEST): the Android
// app's Widescreen 3D, on unless a Low-End preset is. Off: 16:9 and Fill stretch the 4:3 picture as
// 1.0 did, without the extra enemies the wider camera wakes (the sound broke up on slower phones). Network play always uses it: the camera's width decides which enemies wake.
bool RealWidescreen() {
    static const bool s_on = RuntimeConfigFile::RealWidescreen();
    return s_on || DetClock::Enabled();
}

#if defined(_WIN32)
// PC: the title, the main menu and the pages under it are flat planes set out for the game's own view. Their backdrop
// ends at x = +-1.175 of it, and pieces that wait outside lie just past its side: on a 21:9 window the widened camera
// showed a black strip of 3.5 % at both sides, and those pieces (PC 1.0.9). They keep the game's own view over the whole
// window, picture and text alike, as with Wider View off. The character selects, whose figure would be stretched, are
// widened as before, from the moment their page fades in until it fades out. BASARA_WIDE_TITLE=1 widens everything.
constexpr uint32_t kAreaSystemPtr = 0x808F3FA8u, kAreaDepth = 0x3824u, kAreaList = 0x382Cu, kAreaMax = 8u;
constexpr uint32_t kTitleAreaVtable = 0x8086D5DCu;  // aTitle
constexpr uint32_t kUnitSystemPtr = 0x808F4020u;    // sUnit: move lines of 0x18 bytes from +0x20, head +0xC, next +0xC
constexpr uint32_t kSelectLine = 11u;
constexpr uint32_t kSelectVtables[] = {0x8087C4A0u, 0x8087C660u, 0x8087C7F8u};  // uCharacterSelectCommon, Story, Versus
constexpr uint32_t kSelectRuns = 2u;  // their byte +0x1A: 1 loading, 2 shown, then 0 or 1 again while the page fades out

uint32_t Guest32(uint32_t addr) {
    uint32_t value = 0;
    return addr != 0 && Memory::TryRead32(addr, value) ? value : 0u;
}

bool FlatPage() {
    const uint32_t areas = Guest32(kAreaSystemPtr);
    const uint32_t depth = areas != 0 ? Guest32(areas + kAreaDepth) : 0u;
    if (depth == 0 || depth > kAreaMax || Guest32(Guest32(areas + kAreaList + 4u * (depth - 1u))) != kTitleAreaVtable) {
        return false;
    }
    const uint32_t units = Guest32(kUnitSystemPtr);
    uint32_t unit = units != 0 ? Guest32(units + 0x20u + 0x18u * kSelectLine + 0xCu) : 0u;
    for (int n = 0; unit != 0 && n < 64; ++n, unit = Guest32(unit + 0xCu)) {
        const uint32_t vtable = Guest32(unit);
        if (std::find(std::begin(kSelectVtables), std::end(kSelectVtables), vtable) == std::end(kSelectVtables)) continue;
        return ((Guest32(unit + 0x18u) >> 8) & 0xFFu) != kSelectRuns;
    }
    return true;
}

// The aspect the cameras are widened to, for a surface of this one: the surface's own, or on a flat page 0 (the game's
// own view). Once per frame, on the game thread.
float PageAspect(float surface) {
    constexpr float kCamera = kRatio16x9 * 480.0f / 448.0f;  // the menus' cameras (1.905): not widened up to here
    constexpr float kStep = 1.0f / 24.0f;  // about as long as the pages take to fade
    static const bool s_all = [] {
        const char* env = std::getenv("BASARA_WIDE_TITLE");
        return env != nullptr && *env == '1';
    }();
    static float s_part = 1.0f;  // of the widening
    if (s_all || surface <= kCamera) return surface;
    s_part = FlatPage() ? std::max(0.0f, s_part - kStep) : std::min(1.0f, s_part + kStep);
    if (s_part >= 1.0f) return surface;
    return s_part <= 0.0f ? 0.0f : kCamera + (surface - kCamera) * s_part;
}
#endif

// Fill: aurora's 3D projection widens to the surface (Hor+); Basara's camera aspect follows too.
void ApplyGameCanvas(int32_t aspect) {
    // 3D: cameras set up for 16:9 follow the surface's aspect (aurora's projection), the same view
    // height with more or less to the sides, instead of being stretched or squashed onto it.
    // Basara's cameras are all 4:3, so 16:9 widens them too (Hor+) instead of stretching the picture.
    const bool fitted = aspect == kAspectFill && g_surfaceWidth != 0 && g_surfaceHeight != 0;
    bool wider = RealWidescreen();
#if defined(_WIN32)
    // PC: a 16:9 window (854x480 is 1.779) and the 16:9 choice keep the picture they always had, whatever the switch
    // says. A co-op session as on every device.
    wider = wider && (DetClock::Enabled() || (fitted && static_cast<float>(g_surfaceWidth) >
                                                            static_cast<float>(g_surfaceHeight) * kRatio16x9 * 1.01f));
#endif
    AuroraSetWidePerspectiveAspect(
        !wider ? 0.0f
#if defined(_WIN32)
        : fitted          ? PageAspect(static_cast<float>(g_surfaceWidth) / static_cast<float>(g_surfaceHeight))
#else
        : fitted          ? static_cast<float>(g_surfaceWidth) / static_cast<float>(g_surfaceHeight)
#endif
        : aspect == kAspect16x9 ? kRatio16x9 : 0.0f);
    // Proportional HUD (Config.toml fill_2d, BASARA_FILL_2D): 2D (HUD, text, menus) keeps its 16:9
    // shape in the middle instead of stretching to the edges, as Dolphin shows it. It was a test
    // switch while players found the narrowed HUD worse; with Hor+ it matches Dolphin's proportions.
    static const bool s_fill2D = RuntimeConfigFile::Fill2D();
    AuroraSetFill2D(fitted && s_fill2D);
}

} // namespace

float LinesForScale(float renderScale) {
    return renderScale > 0.0f ? kLinesPerScale * renderScale : 0.0f;
}

// Deterministic mode (network play): the game reads 4:3 or widescreen (SCGetAspectRatio), so 4:3 plays as
// 16:9 there. Fill stays: its wider view is aurora's projection alone and never reaches the game's memory.
Settings Lockstep(Settings settings) {
    if (DetClock::Enabled() && settings.aspect == kAspect4x3) {
        settings.aspect = kAspect16x9;
    }
    return settings;
}

void Initialize(const Settings& requested) {
    const Settings settings = Lockstep(requested);
    std::lock_guard<std::mutex> lock(g_mutex);
    g_current = settings;
    if (g_hasPending) {
        g_pending = Lockstep(g_pending);  // the Android app asked for its settings before the session was read
    }
    g_rendererDirty = true;
}

void Request(const Settings& settings) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_pending = Lockstep(settings);
    g_hasPending = true;
}

#if defined(__ANDROID__)
// On 90/120 Hz panels the compositor and the panel otherwise run at the high rate for a 60 fps game.
// ANativeWindow_setFrameRate (API 30) asks for 60; with frame interpolation on (120-240 fps
// output) the preference is cleared so the panel can go high. Checked once a second because the
// window behind the SDL window changes when the surface is recreated. BASARA_SURFACE_FPS=0: off.
void ApplySurfaceFrameRate() {
    static int s_frames = 0;
    if (++s_frames < 60) {
        return;
    }
    s_frames = 0;
    using SetFrameRateFn = int32_t (*)(ANativeWindow*, float, int8_t);
    static const SetFrameRateFn s_set = [] {
        const char* env = std::getenv("BASARA_SURFACE_FPS");
        if (env != nullptr && std::strcmp(env, "0") == 0) {
            return static_cast<SetFrameRateFn>(nullptr);
        }
        void* lib = dlopen("libandroid.so", RTLD_NOW);
        return lib ? reinterpret_cast<SetFrameRateFn>(dlsym(lib, "ANativeWindow_setFrameRate")) : nullptr;
    }();
    if (s_set == nullptr) {
        return;
    }
    int count = 0;
    SDL_Window** windows = SDL_GetWindows(&count);
    SDL_Window* sdlWindow = windows != nullptr && count > 0 ? windows[0] : nullptr;
    SDL_free(windows);
    auto* window = sdlWindow != nullptr ? static_cast<ANativeWindow*>(SDL_GetPointerProperty(
                                              SDL_GetWindowProperties(sdlWindow),
                                              SDL_PROP_WINDOW_ANDROID_WINDOW_POINTER, nullptr))
                                        : nullptr;
    const float want = aurora_get_frame_interpolation_fps() != 0 ? 0.0f : 60.0f;
    static ANativeWindow* s_window = nullptr;
    static float s_want = -1.0f;
    if (window == nullptr || (window == s_window && want == s_want)) {
        return;
    }
    const int32_t result = s_set(window, want, 1 /* ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE */);
    s_window = window;
    s_want = want;
    RT_LOGF(RT_TAG_VI, "display: surface frame rate %s (%d)\n", want > 0.0f ? "60 Hz" : "free", result);
}
#endif

void OnFrameBoundary(uint32_t surfaceWidth, uint32_t surfaceHeight) {
#if defined(__ANDROID__)
    ApplySurfaceFrameRate();
#endif
    // BASARA_TEX_FILTER_FILE=path (test): the digit in that file (0-2) is the Texture Detail mode,
    // read every 10 frames, so one scene can be compared with and without it.
    static const char* s_texFilterFile = std::getenv("BASARA_TEX_FILTER_FILE");
    static uint32_t s_texFilterFrames = 0;
    if (s_texFilterFile && *s_texFilterFile && ++s_texFilterFrames % 10 == 0) {
        if (FILE* f = std::fopen(s_texFilterFile, "rb")) {
            const int c = std::fgetc(f);
            std::fclose(f);
            if (c >= '0' && c <= '2' && aurora_get_texture_filter() != c - '0') {
                aurora_set_texture_filter(c - '0');
                RT_LOGF(RT_TAG_VI, "texture filter test: mode %d\n", c - '0');
            }
        }
    }
    Settings settings;
    bool renderer = false;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_hasPending) {
            g_current = g_pending;
            g_hasPending = false;
            g_rendererDirty = true;
        }
        if (surfaceWidth != 0 && surfaceHeight != 0 &&
            (surfaceWidth != g_surfaceWidth || surfaceHeight != g_surfaceHeight)) {
            const bool wasLandscape = g_surfaceWidth >= g_surfaceHeight;
            g_surfaceWidth = surfaceWidth;
            g_surfaceHeight = surfaceHeight;
            // A "match screen" render follows every size, and every render a turn between landscape
            // and portrait (Fill becomes 16:9 there: EffectiveAspect).
            if (g_current.renderScale <= 0.0f || (surfaceWidth >= surfaceHeight) != wasLandscape) {
                g_rendererDirty = true;
            }
        }
        if (DynamicResolutionTick()) {
            g_rendererDirty = true;
        }
        settings = g_current;
        renderer = g_rendererDirty;
        g_rendererDirty = false;
    }
    if (renderer) {
        ApplyRenderer(settings);
    }
    ApplyGameCanvas(EffectiveAspect(settings.aspect));
}

void SetDynamicResolution(bool enabled) {
    if (g_dynEnabled.exchange(enabled, std::memory_order_relaxed) != enabled) {
        RT_LOGF(RT_TAG_VI, "dynamic resolution %s\n", enabled ? "on" : "off");
    }
}

Settings Current() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_current;
}

Settings Latest() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_hasPending ? g_pending : g_current;
}

bool GameWidescreen() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (g_hasPending ? g_pending : g_current).aspect != kAspect4x3;
}

bool SurfaceWide() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return SurfaceWiderThan169();
}

} // namespace DisplaySettings
