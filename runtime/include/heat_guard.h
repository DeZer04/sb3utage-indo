#pragma once

// The heat guard: a phone that takes its fast cores away when it gets hot is kept from getting that far. A POCO F4
// (HyperOS) lost them at 45.1 to 45.7 C of battery, 20 times in 5 sessions, and fell from 60 to about 20 fps each time;
// they came back at about 44.5 C. Its display had gone from 120 to 60 Hz 50 to 450 seconds before every one of them, at 44 to
// 45 C. The system's own forecast (thermal.h) is never valid there.
//
// Three stages by the battery's temperature, each until it has been clearly cooler for a minute:
//   1  from 43.5 C while it isn't falling: the light upscaler, 90 % of the resolution
//   2  from 44.2 C, or the display's drop to 60 Hz above 43 C: 80 %, at most 45 pictures a second
//   3  from 44.9 C: at most 30 (the 30 FPS Lock)
// The graphics chip gives way first: it is what runs without a rest there, and nobody sees its first step. The display's
// rate alone means nothing: other phones lower it all the time to save power (a Xiaomi 15 43 times at 38.8 C).
//
// Only on a phone that has lost its fast cores while hot, with the graphics driver in use (kept in a file, BASARA_HEAT_FILE), never in a session with others
// (DetClock), and the player's own settings are neither written nor raised. BASARA_HEAT_GUARD=0 leaves it out, 1 turns
// it on from the start on any phone. BASARA_HEAT_TEST pretends the temperatures (ParseTest), on a PC too.
// This file is the rule alone, without system calls: tools/heat_guard tests it. heat_guard.cpp does the rest.

#include <array>
#include <cstdint>
#include <cstdlib>
#include <vector>

namespace HeatGuard {

constexpr int kStages = 3;
constexpr std::array<float, kStages> kOnC{43.5f, 44.2f, 44.9f};
constexpr std::array<float, kStages> kOffC{42.5f, 43.5f, 44.0f};
constexpr float kDropC = 43.0f;         // the display's drop counts from here
constexpr float kLostC = 42.0f;         // lost cores count from here: a battery saver closes them on a cool phone too
constexpr int64_t kCoolMs = 60000;      // so long at or under a stage's kOffC, then one stage down
constexpr int64_t kGapMs = 30000;       // no look for longer (paused, in the background): the temperature alone decides again
constexpr int64_t kFallMs = 60000;      // "falling" compares with this long ago

struct Look {
    int64_t ms = 0;
    float batteryC = -1.0f;  // unknown: <= 0
    int displayHz = 0;       // unknown: 0
    bool lost = false;       // the system left the app its little cores only
};

class Rule {
public:
    // Armed or not, the display is followed. True when the stage changed.
    bool See(const Look& look) {
        const int before = stage_;
        if (look.displayHz >= 85) fast_ = true;
        const bool known = look.batteryC > 0.0f;
        if (look.lost && known && look.batteryC >= kLostC) armed_ = true;
        dropped_ = fast_ && look.displayHz > 0 && look.displayHz <= 61;
        const bool gap = last_ >= 0 && look.ms - last_ > kGapMs;
        last_ = look.ms;
        if (gap) {
            samples_.clear();
            coolSince_ = -1;
        }
        if (!known || !armed_) {
            if (!armed_) stage_ = 0;
            return stage_ != before;  // not known for a moment: as it was
        }
        const bool falling = Falling(look);
        int want = 0;
        if (look.batteryC >= kOnC[0] && !falling) want = 1;
        if (look.batteryC >= kOnC[1] || (dropped_ && look.batteryC >= kDropC)) want = 2;
        if (look.batteryC >= kOnC[2]) want = 3;
        if (gap || want > stage_) {
            stage_ = want;
            coolSince_ = -1;
        } else if (stage_ > 0 && look.batteryC <= kOffC[stage_ - 1] && want < stage_) {
            if (coolSince_ < 0) {
                coolSince_ = look.ms;
            } else if (look.ms - coolSince_ >= kCoolMs) {
                --stage_;
                coolSince_ = look.ms;
            }
        } else {
            coolSince_ = -1;
        }
        return stage_ != before;
    }

    void Arm() { armed_ = true; }
    bool armed() const { return armed_; }
    int stage() const { return stage_; }
    bool dropped() const { return dropped_; }  // the display went from a high rate to 60

private:
    // Cooler than a minute ago; not known yet counts as rising. One sample every 10 s, for the last 70.
    bool Falling(const Look& look) {
        if (samples_.empty() || look.ms - samples_.back().ms >= 10000) {
            samples_.push_back(look);
            while (look.ms - samples_.front().ms > kFallMs + 10000) samples_.erase(samples_.begin());
        }
        const Look& old = samples_.front();
        return look.ms - old.ms >= kFallMs && look.batteryC < old.batteryC - 0.05f;
    }

    bool armed_ = false, fast_ = false, dropped_ = false;
    int stage_ = 0;
    int64_t last_ = -1, coolSince_ = -1;
    std::vector<Look> samples_;
};

constexpr int StageFpsCap(int stage) { return stage >= 3 ? 30 : stage == 2 ? 45 : 0; }
constexpr int StageResolutionStep(int stage) { return stage >= 2 ? 2 : stage; }  // display_settings.cpp kDynSteps: 90 %, 80 %
constexpr bool StageLightUpscaler(int stage) { return stage >= 1; }

// BASARA_HEAT_TEST="0:40@120,30:43.6,60:44.3@60,90:45.2L,120:44": from second 0 on 40 C at 120 Hz, by second 30 43.6 C...
// The temperature goes evenly from point to point; the rate (@) stays until the next one given; L: the fast cores are gone
// from this point to the next. After the last point everything stays. Empty when it can't be read.
struct TestPoint {
    double second = 0.0;
    float batteryC = 0.0f;
    int displayHz = 0;
    bool lost = false;
};

inline std::vector<TestPoint> ParseTest(const char* text) {
    std::vector<TestPoint> points;
    int hz = 120;
    while (text != nullptr && *text != '\0') {
        char* end = nullptr;
        TestPoint p;
        p.second = std::strtod(text, &end);
        if (end == text || *end != ':' || (!points.empty() && p.second <= points.back().second)) return {};
        text = end + 1;
        p.batteryC = std::strtof(text, &end);
        if (end == text) return {};
        text = end;
        if (*text == '@') {
            hz = static_cast<int>(std::strtol(text + 1, &end, 10));
            if (end == text + 1) return {};
            text = end;
        }
        p.displayHz = hz;
        if (*text == 'L') {
            p.lost = true;
            ++text;
        }
        points.push_back(p);
        if (*text == ',') {
            ++text;
        } else if (*text != '\0') {
            return {};
        }
    }
    return points;
}

inline Look TestLook(const std::vector<TestPoint>& points, int64_t ms) {
    Look look;
    look.ms = ms;
    const double second = ms / 1000.0;
    for (size_t i = 0; i < points.size(); ++i) {
        if (i > 0 && second < points[i].second) break;
        const TestPoint& p = points[i];
        look.batteryC = p.batteryC;
        look.displayHz = p.displayHz;
        look.lost = p.lost;
        if (i + 1 < points.size() && second > p.second) {
            const TestPoint& q = points[i + 1];
            const double part = second < q.second ? (second - p.second) / (q.second - p.second) : 1.0;
            look.batteryC += static_cast<float>((q.batteryC - p.batteryC) * part);
        }
    }
    return look;
}

// heat_guard.cpp. Frame: the game thread, once a picture; coresLost and displayHz (0 unknown) as found since the last one.
void Frame(bool coresLost, int displayHz);
// What holds now, for any thread: 0 when nothing does, in a session with others too.
int Stage();
int FpsCap();          // at most this many pictures a second
int ResolutionStep();  // at least this step down (kDynSteps)

} // namespace HeatGuard
