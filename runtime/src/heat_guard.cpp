// The heat guard's own side (heat_guard.h has the rule): what it looks at, the file that remembers a phone which took its fast
// cores away, the lines in the log, and the upscaler. The fps limit is asked for by basara_frameskip.cpp, the resolution by
// display_settings.cpp.
#include "heat_guard.h"

#include "det_clock.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "thermal.h"

#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#include <aurora/aurora.h>

namespace HeatGuard {
namespace {

std::atomic<int> g_stage{0};

const char* Env(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr ? value : "";
}

// Remembered for each graphics driver by itself: a POCO F4 that lost its fast cores at 45.1 to 45.7 C on the phone's own driver
// kept them at 45.5 C with Turnip, at 55 to 59 pictures a second with the clocks halved (2026-12-27). Held at 30 there, it would
// only have lost by it.
std::string DriverLine() {
    const char* driver = Env("BASARA_GPU_DRIVER");
    return std::string("driver ") + (*driver != '\0' ? driver : "the phone's own");
}

bool Remembered() {
    const char* path = Env("BASARA_HEAT_FILE");
    FILE* file = *path != '\0' ? std::fopen(path, "rb") : nullptr;
    if (file == nullptr) return false;
    const std::string mine = DriverLine();
    char line[512];
    bool found = false;
    while (!found && std::fgets(line, sizeof(line), file) != nullptr) {
        line[std::strcspn(line, "\r\n")] = '\0';
        found = mine.compare(0, sizeof(line) - 1, line) == 0;
    }
    std::fclose(file);
    return found;
}

void Remember(float batteryC) {
    const char* path = Env("BASARA_HEAT_FILE");
    FILE* file = *path != '\0' && !Remembered() ? std::fopen(path, "ab") : nullptr;
    if (file == nullptr) return;
    std::fprintf(file, "This phone took the fast cores away at %.1f C of battery.\n%.510s\n", batteryC, DriverLine().c_str());
    std::fclose(file);
}

} // namespace

int Stage() { return DetClock::Enabled() ? 0 : g_stage.load(std::memory_order_relaxed); }
int FpsCap() { return StageFpsCap(Stage()); }
int ResolutionStep() { return StageResolutionStep(Stage()); }

void Frame(bool coresLost, int displayHz) {
    static const bool s_off = std::strcmp(Env("BASARA_HEAT_GUARD"), "0") == 0;
    static const std::vector<TestPoint> s_test = ParseTest(std::getenv("BASARA_HEAT_TEST"));
    static const auto s_start = std::chrono::steady_clock::now();
    static Rule s_rule;
    static bool s_started = false, s_lost = false;
    static int64_t s_next = 0, s_since = 0;
    if (s_off && s_started) return;
    const int64_t now =
        std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - s_start).count();
    if (!s_started) {
        s_started = true;
        const bool forced = std::strcmp(Env("BASARA_HEAT_GUARD"), "1") == 0;
        const bool before = Remembered();
        if (forced || before) s_rule.Arm();
        RT_LOGF(RT_TAG_RUNTIME, "heat guard: %s; this run: driver %s, game mode %s, upscaler %d, 3D resolution %.2gx%s\n",
                s_off      ? "off (BASARA_HEAT_GUARD=0)"
                : forced   ? "ready (BASARA_HEAT_GUARD=1)"
                : before   ? "ready (this phone took its fast cores away before, on this driver)"
                           : "waits (this phone has not taken its fast cores away yet, on this driver)",
                *Env("BASARA_GPU_DRIVER") != '\0' ? "the player's own" : "the phone's",
                *Env("BASARA_GAME_MODE") != '\0' ? Env("BASARA_GAME_MODE") : "unknown", aurora_get_fsr(),
                RuntimeConfigFile::ResolutionMultiplier(), s_test.empty() ? "" : "; TEST: pretended temperatures");
        if (s_off) return;
    }
    s_lost |= coresLost;
    if (now < s_next) return;
    s_next = now + 1000;
    Look look{now, Thermal::BatteryC(), displayHz, s_lost};
    if (!s_test.empty()) look = TestLook(s_test, now);
    s_lost = false;
    const bool armedBefore = s_rule.armed(), droppedBefore = s_rule.dropped();
    const int before = s_rule.stage();
    const bool changed = s_rule.See(look);
    if (s_rule.armed() && !armedBefore) {
        RT_LOGF(RT_TAG_RUNTIME, "heat guard: ready from now on: the phone took its fast cores away at %.1f C\n", look.batteryC);
        if (s_test.empty()) Remember(look.batteryC);
    }
    if (s_rule.dropped() != droppedBefore) {
        RT_LOGF(RT_TAG_RUNTIME, "heat guard: the display went %s at %.1f C\n",
                s_rule.dropped() ? "down to 60 Hz" : "back up", look.batteryC);
    }
    if (!changed) return;
    const int stage = s_rule.stage();
    g_stage.store(stage, std::memory_order_relaxed);
    aurora_set_upscaler_light(StageLightUpscaler(Stage()));
    static constexpr const char* kWhat[] = {
        "the player's own settings", "light upscaler, 90% of the resolution",
        "light upscaler, 80% of the resolution, at most 45 fps", "light upscaler, 80% of the resolution, at most 30 fps"};
    RT_LOGF(RT_TAG_RUNTIME, "heat guard: stage %d -> %d at %.1f C, display %d Hz, after %d s: %s%s\n", before, stage,
            look.batteryC, look.displayHz, static_cast<int>((now - s_since) / 1000), kWhat[stage],
            DetClock::Enabled() ? " (not in a session with others)" : "");
    s_since = now;
}

} // namespace HeatGuard

#ifdef __ANDROID__
#include <jni.h>
// GameActivity.nativeHeatStage: the stage that holds now, for the app's short message; 0 in a session with others. Any thread.
extern "C" JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeHeatStage(JNIEnv*, jclass) {
    return HeatGuard::Stage();
}
#endif
