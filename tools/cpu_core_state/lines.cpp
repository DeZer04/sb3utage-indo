// The render lines while the game eases off for the little cores (LittleCoresHold), with the real display_settings.cpp: no
// GPU, a clock of its own and a frame that costs what a case says. lines.sh builds and runs it.
#include "cpu_boost.h"
#include "det_clock.h"
#include "heat_guard.h"
#include "display_settings.h"
#include "platform/host_platform.h"
#include "thermal.h"

#include <SDL3/SDL.h>
#include <aurora/aurora.h>
#include <aurora/gfx.h>
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <dolphin/gx/GXAurora.h>
#include <dolphin/vi.h>
#include <filesystem>
#include <optional>
#include <string_view>

void TestLog(const char* format, ...) {
    va_list args;
    va_start(args, format);
    std::vprintf(format, args);
    va_end(args);
}

namespace {
bool g_hold = false, g_bad = false;
int g_guard = 0;  // the heat guard's stage (heat_guard.h)
float g_lines = 0.0f;
double g_gpuMs = 6.0;
int64_t g_ms = 1000000;
AuroraFrameWorkerTotals g_totals{};

void Frames(int count, int ms) {
    for (int i = 0; i < count; ++i) {
        g_ms += ms;
        g_totals.cycles += 1;
        g_totals.gpuFrames += 1;
        g_totals.busyNanos += 5000000;
        g_totals.gpuNanos += static_cast<uint64_t>(g_gpuMs * 1e6);
        DisplaySettings::OnFrameBoundary(2400, 1080);
    }
}
void Lines(const char* when, float want, float scale) {
    const bool ok = g_lines > want - 0.5f && g_lines < want + 0.5f && DisplaySettings::Current().renderScale == scale;
    std::printf("%s %s: %.0f lines, the player's choice %.2gx\n", ok ? "lines" : "WRONG lines", when, g_lines,
                DisplaySettings::Current().renderScale);
    g_bad |= !ok;
}
void Start(float scale, bool dynamic) {
    DisplaySettings::Settings settings;
    settings.renderScale = scale;
    DisplaySettings::Request(settings);
    DisplaySettings::SetDynamicResolution(dynamic);
    Frames(400, 16);
}
} // namespace

namespace CpuBoost { bool LittleCoresHold() { return g_hold; } }
namespace Thermal { bool Hot() { return false; } }
namespace HeatGuard { int ResolutionStep() { return StageResolutionStep(g_guard); } }
namespace DetClock::detail { bool g_enabled = false; }
namespace HostSuspend { uint64_t PausedNanoseconds() { return 0; } }
namespace RuntimePlatform {  // no Config.toml: the defaults
std::optional<std::filesystem::path> ExecutableDirectory() noexcept { return std::nullopt; }
std::filesystem::path ApplicationDataDirectory(std::string_view) { return "."; }
}
int BasaraFrameskip_Mode() { return g_hold ? 2 : 0; }
int BasaraRenderSkip_Effective() { return 0; }
extern "C" {
void VISetFrameBufferLines(float lines) { g_lines = lines; }
void VILockAspectRatio(int, int) {}
void VIUnlockAspectRatio() {}
int __wrap_clock_gettime(clockid_t, timespec* t) {
    t->tv_sec = g_ms / 1000;
    t->tv_nsec = g_ms % 1000 * 1000000;
    return 0;
}
void aurora_get_frame_worker_totals(AuroraFrameWorkerTotals* totals) { *totals = g_totals; }
void AuroraSetViewportPolicy(AuroraViewportPolicy) {}
void AuroraSetWidePerspectiveAspect(float) {}
void AuroraSetFill2D(bool) {}
uint32_t aurora_get_frame_interpolation_fps() { return 0; }
int aurora_get_texture_filter() { return 0; }
void aurora_set_texture_filter(int) {}
SDL_Window** SDL_GetWindows(int* count) { *count = 0; return nullptr; }
SDL_PropertiesID SDL_GetWindowProperties(SDL_Window*) { return 0; }
void* SDL_GetPointerProperty(SDL_PropertiesID, const char*, void* value) { return value; }
void SDL_free(void*) {}
}

int main() {
    Start(2.0f, false);
    Lines("at 2x", 960, 2.0f);
    g_hold = true;
    Frames(1, 60);
    Lines("one picture into the fall", 768, 2.0f);
    Frames(1000, 60);
    Lines("a minute later", 768, 2.0f);
    g_hold = false;
    Frames(125, 16);
    Lines("two seconds after it is over", 960, 2.0f);
    Start(1.0f, false);
    g_hold = true;
    Frames(1, 60);
    Lines("1x in the fall", 384, 1.0f);
    g_hold = false;
    Frames(125, 16);
    Lines("1x after it", 480, 1.0f);
    Start(0.75f, false);
    g_hold = true;
    Frames(100, 60);
    Lines("0.75x is the player's own low value", 360, 0.75f);
    g_hold = false;
    Start(2.0f, true);  // dynamic resolution that is lower already
    g_gpuMs = 60.0;
    Frames(200, 60);
    const float low = g_lines;
    g_hold = true;
    Frames(1, 60);
    Lines("lower already by dynamic resolution", low, 2.0f);
    if (low >= 768.0f) { std::printf("WRONG: it was not lower\n"); g_bad = true; }
    g_hold = false;
    g_gpuMs = 4.0;
    Frames(6000, 16);
    Lines("dynamic resolution with an easy scene after it", 960, 2.0f);
    Start(2.0f, false);  // the heat guard, stage by stage
    g_guard = 1;
    Frames(1, 17);
    Lines("heat guard, stage 1", 864, 2.0f);
    Frames(3000, 17);
    Lines("heat guard, stage 1 for a minute", 864, 2.0f);
    g_guard = 3;
    Frames(1, 17);
    Lines("heat guard, stage 3", 768, 2.0f);
    g_hold = true;
    Frames(100, 60);
    Lines("heat guard, stage 3 and the little cores", 768, 2.0f);
    g_hold = false;
    g_guard = 1;
    Frames(125, 17);
    Lines("heat guard, back at stage 1", 864, 2.0f);
    g_guard = 0;
    Frames(125, 17);
    Lines("heat guard over", 960, 2.0f);
    Start(0.75f, false);
    g_guard = 3;
    Frames(100, 17);
    Lines("heat guard at 0.75x: the player's own low value", 360, 0.75f);
    g_guard = 0;
    Start(2.0f, true);
    g_guard = 2;
    Frames(6000, 17);
    Lines("heat guard with dynamic resolution and an easy scene", 768, 2.0f);
    g_guard = 0;
    Frames(6000, 17);
    Lines("and after it", 960, 2.0f);
    std::printf(g_bad ? "render lines: WRONG\n" : "render lines: all as expected\n");
    return g_bad;
}
