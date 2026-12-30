// The heat guard's rule (runtime/include/heat_guard.h) on made cases and on what a POCO F4 measured: battery temperature by
// the minute, the display's drop to 60 Hz and the first loss of the fast cores, from three of its logs. No game, no phone.
#include "heat_guard.h"

#include <algorithm>
#include <cstdio>
#include <iterator>
#include <string>
#include <utility>

using namespace HeatGuard;

namespace {
int g_wrong = 0;
void Check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "right" : "WRONG", what);
    g_wrong += !ok;
}
// `rule` for `seconds` at one temperature; the stage at the end.
int Hold(Rule& rule, int64_t& ms, int seconds, float c, int hz, bool lost = false) {
    for (int i = 0; i < seconds; ++i) rule.See({ms += 1000, c, hz, lost});
    return rule.stage();
}
Rule Armed() {
    Rule rule;
    rule.Arm();
    return rule;
}

void Cases() {
    int64_t t = 0;
    Rule cool;
    Check(Hold(cool, t, 600, 45.5f, 60) == 0, "a phone that never lost its cores: nothing at 45.5 C");
    Check(Hold(cool, t, 5, 38.0f, 60, true) == 0 && !cool.armed(), "cores gone on a cool phone (battery saver): not remembered");
    Check(Hold(cool, t, 1, 45.3f, 60, true) == 3 && cool.armed(), "cores gone at 45.3 C: remembered, and at once at stage 3");

    Rule a = Armed();
    Check(Hold(a, t, 300, 43.4f, 120) == 0, "43.4 C: nothing yet");
    Check(Hold(a, t, 1, 43.5f, 120) == 1, "43.5 C: stage 1");
    Check(Hold(a, t, 600, 43.0f, 120) == 1, "43.0 C for ten minutes: still stage 1 (not clearly cooler)");
    Check(Hold(a, t, 1, 44.2f, 120) == 2, "44.2 C: stage 2");
    Check(Hold(a, t, 1, 44.9f, 120) == 3, "44.9 C: stage 3");
    Check(Hold(a, t, 60, 44.0f, 120) == 3, "44.0 C for 59 s: still stage 3");
    Check(Hold(a, t, 1, 44.0f, 120) == 2, "for a minute: stage 2");
    Check(Hold(a, t, 600, 43.9f, 120) == 2, "43.9 C: stays at stage 2");
    Check(Hold(a, t, 61, 43.4f, 120) == 1, "43.4 C for a minute: stage 1");
    Check(Hold(a, t, 30, 42.4f, 120) == 1 && Hold(a, t, 5, 42.8f, 120) == 1 && Hold(a, t, 60, 42.4f, 120) == 1,
          "42.4 C with a warmer moment in between: the minute starts again");
    Check(Hold(a, t, 1, 42.4f, 120) == 0, "then the player's own settings");

    Rule falling = Armed();
    Hold(falling, t, 1, 45.5f, 120);
    t += 60000;
    int highest = 0;
    float c = 44.1f;
    for (int i = 0; i < 1200; ++i) {
        falling.See({t += 1000, c, 120, false});
        if (i > 70) highest = std::max(highest, falling.stage());
        c -= 0.002f;
    }
    Check(highest <= 1 && falling.stage() == 0, "cooling from 44.1 to 41.7 C: no stage starts again");

    Rule display = Armed();
    Check(Hold(display, t, 60, 38.8f, 120) == 0 && Hold(display, t, 600, 38.8f, 60) == 0, "60 Hz at 38.8 C (a Xiaomi 15 saving power): nothing");
    Check(Hold(display, t, 1, 43.1f, 60) == 2, "60 Hz at 43.1 C after 120: stage 2");
    Check(Hold(display, t, 600, 43.2f, 60) == 2, "and it holds while the display stays there");
    Rule sixty = Armed();
    Check(Hold(sixty, t, 600, 43.2f, 60) == 0, "a 60 Hz phone at 43.2 C: its rate says nothing");

    Rule unknown = Armed();
    Check(Hold(unknown, t, 600, -1.0f, 60) == 0, "no temperature: nothing");
    Hold(unknown, t, 1, 44.5f, 60);
    Check(Hold(unknown, t, 20, -1.0f, 60) == 2, "a temperature missing for a moment: as it was");

    Rule pause = Armed();
    Hold(pause, t, 10, 45.0f, 120);
    t += 300000;
    Check(Hold(pause, t, 1, 41.0f, 120) == 0, "back from five minutes in the background, cool: the own settings at once");
    t += 300000;
    Check(Hold(pause, t, 1, 45.0f, 120) == 3, "back and hot: stage 3 at once");
}

void Parsing() {
    const auto p = ParseTest("0:40@120,30:43.6,60:44.3@60,90:45.2L,120:44@120");
    Check(p.size() == 5 && TestLook(p, 15000).batteryC > 41.7f && TestLook(p, 15000).batteryC < 41.9f, "the pretended temperature goes evenly");
    Check(TestLook(p, 59000).displayHz == 120 && TestLook(p, 61000).displayHz == 60, "the pretended rate changes at its point");
    Check(!TestLook(p, 89000).lost && TestLook(p, 100000).lost && !TestLook(p, 121000).lost, "the cores are gone between their points");
    Check(TestLook(p, 999000).batteryC == 44.0f, "after the last point everything stays");
    Check(ParseTest("rubbish").empty() && ParseTest("0:40;1:41").empty() && ParseTest("10:40,5:41").empty() && ParseTest(nullptr).empty(), "what can't be read is left out");
}

struct Log {
    const char* name;
    int drop, loss;  // seconds
    std::vector<std::pair<int, float>> battery;
};
// What the rule would have done, and when, on the phone as it really got hot (without the guard).
void Real(const Log& log) {
    Rule rule = Armed();
    int since[4] = {-1, -1, -1, -1};
    for (int s = 0; s <= log.loss; ++s) {
        float c = log.battery.front().second;
        for (size_t i = 0; i + 1 < log.battery.size(); ++i) {
            const auto [s0, c0] = log.battery[i];
            const auto [s1, c1] = log.battery[i + 1];
            if (s >= s0 && s <= s1) c = c0 + (c1 - c0) * static_cast<float>(s - s0) / static_cast<float>(s1 - s0);
        }
        rule.See({s * 1000, c, s < log.drop ? 120 : 60, false});
        for (int k = 1; k <= rule.stage(); ++k) {
            if (since[k] < 0) since[k] = s;
        }
    }
    std::printf("%s: stage 1 %d s, stage 2 %d s, stage 3 %d s before the cores went\n", log.name, log.loss - since[1],
                log.loss - since[2], since[3] < 0 ? -1 : log.loss - since[3]);
    Check(since[1] >= 0 && log.loss - since[1] >= 100 && since[2] >= 0 && log.loss - since[2] >= 60, "in time on this log");
}
} // namespace

int main() {
    Cases();
    Parsing();
    Real({"POCO F4, 26 Dec, 1.0.9", 661, 791, {{0, 34.1f}, {60, 34.7f}, {120, 36.6f}, {180, 38.2f}, {240, 38.6f}, {300, 39.9f}, {360, 40.9f}, {420, 42.0f}, {480, 42.5f}, {540, 43.3f}, {601, 43.7f}, {661, 44.3f}, {721, 44.8f}, {781, 45.3f}, {841, 45.3f}}});
    Real({"POCO F4, 24 Dec, 1.0.9-rc4", 251, 361, {{0, 41.0f}, {60, 41.0f}, {120, 41.6f}, {180, 42.7f}, {241, 43.6f}, {301, 44.7f}, {361, 45.1f}}});
    Real({"POCO F4, 25 Dec, 1.0.9-rc5", 810, 1260, {{0, 34.1f}, {60, 34.3f}, {120, 35.8f}, {180, 36.2f}, {240, 37.1f}, {300, 38.2f}, {360, 38.9f}, {420, 39.4f}, {480, 40.1f}, {540, 41.1f}, {600, 42.1f}, {660, 42.9f}, {720, 43.5f}, {780, 44.0f}, {840, 44.5f}, {900, 44.7f}, {960, 44.6f}, {1140, 44.6f}, {1200, 45.1f}, {1260, 45.3f}}});
    std::printf(g_wrong == 0 ? "heat guard rule: all as expected\n" : "heat guard rule: %d WRONG\n", g_wrong);
    return g_wrong != 0;
}
