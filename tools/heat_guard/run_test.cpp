// heat_guard.cpp itself on a clock of its own: the lines it writes, the file it keeps, what it asks of the upscaler, and the
// fps limit it leaves the player (the functions of basara_frameskip.cpp, taken from there by run.sh).
#include "heat_guard.h"

#include "det_clock.h"
#include "thermal.h"

#include <aurora/aurora.h>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

long long g_testMs = 1000000;
namespace {
bool g_light = false, g_bad = false;
float g_c = 30.0f;
bool g_utageThermalLock = false, g_utageCoreLock = false;
int g_utageHeatCap = 0;
#include "modes.inc"
void Check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "right" : "WRONG", what);
    g_bad |= !ok;
}
void Play(int seconds, float c, int hz, bool lost = false) {
    g_c = c;
    for (int i = 0; i < seconds * 10; ++i) {
        g_testMs += 100;
        HeatGuard::Frame(lost, hz);
    }
}
} // namespace

void TestLog(const char* format, ...) {
    va_list args;
    va_start(args, format);
    std::vprintf(format, args);
    va_end(args);
}
namespace Thermal { float BatteryC() { return g_c; } }
namespace DetClock::detail { bool g_enabled = false; }
extern "C" {
void aurora_set_upscaler_light(bool light) { g_light = light; }
int aurora_get_fsr() { return 2; }
}

int main(int argc, char** argv) {
    const std::string which = argc > 1 ? argv[1] : "";
    using namespace HeatGuard;
    if (which == "new") {  // a phone that has not lost them yet, and loses them at 45.4 C
        Play(300, 44.5f, 60);
        Check(Stage() == 0 && !g_light, "waits");
        Play(2, 45.4f, 60, true);
        Check(Stage() == 3 && FpsCap() == 30 && ResolutionStep() == 2 && g_light, "ready at the loss, stage 3");
        Play(61, 43.9f, 120);
        Check(Stage() == 2 && FpsCap() == 45, "cooler: stage 2");
    } else if (which == "known") {  // the next start: the file is there
        Play(1, 43.6f, 120);
        Check(Stage() == 1 && FpsCap() == 0 && ResolutionStep() == 1 && g_light, "stage 1 without a loss");
        DetClock::detail::g_enabled = true;
        Check(Stage() == 0 && FpsCap() == 0 && ResolutionStep() == 0, "nothing in a session with others");
    } else if (which == "off") {
        Play(300, 45.5f, 60, true);
        Check(Stage() == 0 && !g_light, "left out");
    } else if (which == "test") {  // BASARA_HEAT_TEST: the real temperature (30 C) is not looked at
        Play(100, 30.0f, 0);
        Check(Stage() == 3, "the pretended loss at 45.2 C");
        Play(400, 30.0f, 0);
        Check(Stage() == 0 && !g_light, "the pretended cooling: the own settings again");
    } else {  // the modes: 0 off, 1 auto, 2 the 30 FPS Lock, 10-59 a limit
        const auto held = [](int mode, int cap, bool cores = false) {
            g_utageHeatCap = cap;
            g_utageCoreLock = cores;
            return HeldMode(mode);
        };
        bool same = true, never = true;
        for (int mode = 0; mode < 60; ++mode) {
            if (mode > 2 && mode < 10) continue;
            same &= held(mode, 0) == mode;
            for (const int cap : {30, 45}) never &= CapOf(held(mode, cap)) <= cap && CapOf(held(mode, cap)) > 0 && (CapOf(mode) == 0 || CapOf(held(mode, cap)) <= CapOf(mode));
        }
        Check(same, "no stage: every mode as chosen");
        Check(never, "a stage never lifts a player's lower limit and always holds its own");
        Check(held(0, 45) == 45 && held(1, 45) == 45 && held(50, 45) == 45 && held(40, 45) == 40 && held(2, 45) == 2, "45: off, auto and 50 go to 45; 40 and 30 stay");
        Check(held(0, 30) == 2 && held(45, 30) == 2 && held(20, 30) == 20, "30: the lock; 20 stays");
        Check(held(0, 45, true) == 2 && held(20, 45, true) == 20, "with the little cores' rule: the lower of both");
    }
    return g_bad;
}
