// The press latch's rule (runtime/include/press_latch.h): made cases, and the game's part played at several picture rates, alone
// and as in a room (two latches a picture, one right after the other). No game, no phone.
#include "press_latch.h"

#include <cstdio>
#include <random>
#include <string>
#include <utility>
#include <vector>

using namespace PressLatch;

namespace {
int g_wrong = 0;
void Check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "right" : "WRONG", what);
    g_wrong += !ok;
}
constexpr int64_t kMs = 1'000'000;

// The samples a button gives after `changes` (ms, down), all noted before the first of them.
std::string Shown(const std::vector<std::pair<int, bool>>& changes, int samples, int hold, bool startDown = false, bool tapsOnly = false) {
    Button b;
    if (startDown) {
        b.Note(true, 0);
        for (int i = 0; i < 8; ++i) b.Take(hold);
    }
    for (const auto& [ms, down] : changes) b.Note(down, ms * kMs, tapsOnly);
    std::string s;
    for (int i = 0; i < samples; ++i) {
        b.Take(hold);
        s += (b.Forced(hold) ? b.shown : b.now) ? '#' : '.';
    }
    return s;
}

void Cases() {
    Check(Shown({{100, true}, {140, false}}, 4, 1) == "#...", "a tap that is over is down for one read");
    Check(Shown({{100, true}, {140, false}}, 6, 2) == "##....", "in a room for the two latches of a picture");
    Check(Shown({{100, true}}, 4, 1) == "####", "a press that lasts is as before");
    Check(Shown({{100, false}, {150, true}}, 4, 1, true) == ".###", "let go and pressed again: up for one read");
    Check(Shown({{100, false}, {150, true}}, 6, 2, true) == "..####", "in a room for two latches");
    Check(Shown({{100, false}, {112, true}}, 4, 1, true) == "####", "a gap of 12 ms in a hold is none");
    Check(Shown({{100, false}, {150, true}}, 4, 1, true, true) == "####", "an analog trigger: no new press while held");
    Check(Shown({{100, true}, {130, false}}, 4, 1, false, true) == "#...", "an analog trigger's short pull is kept");
    Check(Shown({{100, true}, {140, false}, {180, true}}, 4, 1) == "####", "two presses in one read, the second held: held at once");
    Check(Shown({{100, true}, {140, false}, {180, true}, {220, false}}, 4, 1) == "#...", "a double tap in one read is one press");
    Check(Shown({{100, true}, {103, false}, {106, true}}, 4, 1) == "####", "a contact that bounces when pressed");
    Check(Shown({{100, false}, {102, true}, {104, false}}, 4, 1, true) == "....", "and when let go: no extra press");
    Button b;
    b.Note(true, 0), b.Note(false, 40 * kMs), b.Forget();
    b.Take(1);
    Check(!b.shown && !b.Forced(1), "nothing is left over after a menu");
    ReadPace p;
    const auto picture = [&p](int latches) { for (int i = 0; i < latches; ++i) p.Latched(); p.GameRead(); };
    picture(1), picture(1);
    Check(p.hold() == 1, "a 60 scene: one latch a read");
    picture(2);
    Check(p.hold() == 2, "a 2-player battle: two");
    picture(300);
    Check(p.hold() == 2, "a loading screen does not count");
    picture(1), picture(1);
    Check(p.hold() == 1, "and back");
}

// The game's place: presses of `tap` ms every `every` ms on average, pictures of about `frame` ms, `latches` samples at a picture's
// end, `apart` ms between them; the game reads the last of them.
struct Seen { int taps = 0, before = 0, latch = 0; };
Seen Play(double frame, double tap, double every, int latches, double apart, bool touchKept) {
    std::mt19937 rng(7);
    std::uniform_real_distribution<double> u(0.0, 1.0);
    Seen seen;
    std::vector<std::pair<double, bool>> changes;
    for (double t = 200; t < 600000;) {
        const double d = tap * (0.9 + 0.2 * u(rng));
        changes.push_back({t, true}), changes.push_back({t + d, false});
        ++seen.taps;
        t += d + (every - tap) * (0.8 + 0.4 * u(rng));
    }
    Button b;
    size_t next = 0;
    bool now = false, since = false, gameOld = false, gameNew = false;
    for (double t = 0; t < 601000;) {
        t += frame * (0.9 + 0.2 * u(rng));
        bool old = false, latched = false;
        for (int i = 0; i < latches; ++i) {
            const double at = t - (latches - 1 - i) * apart;
            while (next < changes.size() && changes[next].first <= at) {
                now = changes[next].second;
                since = since || now;
                b.Note(now, static_cast<int64_t>(changes[next].first * kMs));
                ++next;
            }
            old = now || (touchKept && since);  // the code before: touch kept a press for the next sample, the others nothing
            since = false;
            b.Take(latches);
            latched = b.Forced(latches) ? b.shown : now;
        }
        seen.before += old && !gameOld;
        seen.latch += latched && !gameNew;
        gameOld = old, gameNew = latched;
    }
    return seen;
}

void Table() {
    std::printf("\nshort presses the game sees, of 100 (before -> with the latch)\n");
    std::printf("%-34s %14s %14s %14s\n", "", "tap 30 ms", "tap 40 ms", "mashing 60/50");
    bool all = true;
    for (const double fps : {30.0, 25.0, 20.0, 15.0, 12.0}) {
        for (int kind = 0; kind < 4; ++kind) {
            const double frame = 1000 / fps;
            const int latches = kind < 2 ? 1 : 2;
            const bool touch = (kind & 1) != 0;
            static constexpr const char* kKind[] = {"alone, gamepad", "alone, touch", "room, gamepad", "room, touch"};
            std::printf("%2.0f pictures/s, %-18s", fps, kKind[kind]);
            for (const auto& [tap, every] : {std::pair{30.0, 400.0}, std::pair{40.0, 400.0}, std::pair{60.0, 110.0}}) {
                const Seen s = Play(frame, tap, every, latches, 0.5, touch);
                std::printf("   %4.0f -> %4.0f", 100.0 * s.before / s.taps, 100.0 * s.latch / s.taps);
                // a press takes one read down and one up: mashing faster than that nobody can show
                if (every > 2.5 * frame) all = all && s.latch * 1000L >= s.taps * 995L;
                all = all && s.latch >= s.before;
            }
            std::printf("\n");
        }
    }
    Check(all, "every tap that two reads have room for is seen, and never fewer than before");
}
}  // namespace

int main() {
    Cases();
    Table();
    std::printf("%s\n", g_wrong == 0 ? "all right" : "WRONG");
    return g_wrong == 0 ? 0 : 1;
}
