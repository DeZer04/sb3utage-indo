// The press latch's own side (press_latch.h has the rule): each source's buttons, the SDL event watch that notes the changes of
// gamepads and keys when they come (on Android from the UI thread, in the middle of a picture), and the line in the log.
#include "press_latch.h"

#include "det_clock.h"
#include "runtime_log.h"
#include "trigger_pull.h"

#include <SDL3/SDL_events.h>
#include <SDL3/SDL_gamepad.h>
#include <SDL3/SDL_scancode.h>
#include <SDL3/SDL_timer.h>

#include <algorithm>
#include <array>
#include <bit>
#include <cstddef>
#include <cstdlib>
#include <mutex>

namespace PressLatch {
namespace {

// A leaf: nothing else is locked and nothing of SDL called while it is held (the watch runs inside SDL's joystick lock).
std::mutex g_mutex;

struct Kept {
    uint32_t presses = 0, gaps = 0;
};

// The buttons of one source, and what the last Take decided: down and up hold those whose state now does not count.
template <size_t N>
struct Buttons {
    std::array<Button, N> all{};
    std::array<uint64_t, (N + 63) / 64> busy{}, down{}, up{};

    void Note(size_t i, bool pressed, int64_t ns, bool tapsOnly = false) {
        if (i >= N) return;
        all[i].Note(pressed, ns, tapsOnly);
        busy[i / 64] |= 1ull << (i % 64);
    }
    void Take(int hold, bool forget, Kept& kept) {
        for (size_t w = 0; w < busy.size(); ++w) {
            down[w] = up[w] = 0;
            for (uint64_t left = busy[w]; left != 0; left &= left - 1) {
                const uint64_t bit = left & (~left + 1);
                Button& b = all[w * 64 + static_cast<size_t>(std::countr_zero(left))];
                if (forget) {
                    b.Forget();
                } else if (b.Take(hold)) {
                    ++(b.shown ? kept.presses : kept.gaps);
                }
                if (b.Forced(hold)) (b.shown ? down : up)[w] |= bit;
                if (!b.Busy()) busy[w] &= ~bit;
            }
        }
    }
    bool Shown(size_t i, bool now) const {
        if (i >= N) return now;
        const uint64_t bit = 1ull << (i % 64);
        return (down[i / 64] & bit) != 0 || (now && (up[i / 64] & bit) == 0);
    }
};

constexpr size_t kMapped = 32, kTriggerSlot = 30;  // the triggers behind SDL's gamepad buttons
static_assert(static_cast<size_t>(SDL_GAMEPAD_BUTTON_COUNT) <= kTriggerSlot);
struct Pad {
    uint32_t joystick = 0;
    Buttons<kMapped> mapped;
    Buttons<64> raw;
    std::array<TriggerPull, 2> pull{};
    int64_t taken = 0;
};
std::array<Pad, 8> g_pads{};
Buttons<32> g_touch;
Buttons<SDL_SCANCODE_COUNT> g_keys;
int64_t g_keysTaken = 0;

ReadPace g_pace;      // the game's thread
bool g_look = false;  // likewise, inside VirtualRemote's lock
Kept g_kept[3];       // touch, gamepads, keys; since the last line
uint32_t g_reads = 0;
int64_t g_lineAt = 0;

bool On() {
    static const bool s_on = [] {
        const char* v = std::getenv("BASARA_PRESS_LATCH");
        return v == nullptr || v[0] != '0';
    }();
    return s_on;
}

// After a longer standstill (loading, the PC menu) a gamepad's or key's press of long ago is not given to the game; touch
// always was.
constexpr int64_t kStaleNs = 250'000'000;

int64_t Now() { return static_cast<int64_t>(SDL_GetTicksNS()); }
int Hold() { return DetClock::Enabled() ? g_pace.hold() : 1; }

Pad* Find(uint32_t joystick, bool add) {
    Pad* free = nullptr;
    for (Pad& pad : g_pads) {
        if (pad.joystick == joystick) return &pad;
        if (pad.joystick == 0 && free == nullptr) free = &pad;
    }
    if (!add || free == nullptr) return nullptr;
    *free = {};
    free->joystick = joystick;
    return free;
}

bool SDLCALL Watch(void*, SDL_Event* e) {
    switch (e->type) {
    case SDL_EVENT_GAMEPAD_BUTTON_DOWN:
    case SDL_EVENT_GAMEPAD_BUTTON_UP: {
        const int64_t now = Now();
        std::lock_guard<std::mutex> lock(g_mutex);
        if (Pad* pad = Find(e->gbutton.which, true); pad != nullptr && e->gbutton.button < kTriggerSlot) {
            pad->mapped.Note(e->gbutton.button, e->gbutton.down, now);
        }
        break;
    }
    case SDL_EVENT_JOYSTICK_BUTTON_DOWN:
    case SDL_EVENT_JOYSTICK_BUTTON_UP: {
        const int64_t now = Now();
        std::lock_guard<std::mutex> lock(g_mutex);
        if (Pad* pad = Find(e->jbutton.which, true)) pad->raw.Note(e->jbutton.button, e->jbutton.down, now);
        break;
    }
    case SDL_EVENT_GAMEPAD_AXIS_MOTION: {
        if (e->gaxis.axis != SDL_GAMEPAD_AXIS_LEFT_TRIGGER && e->gaxis.axis != SDL_GAMEPAD_AXIS_RIGHT_TRIGGER) break;
        const size_t side = e->gaxis.axis == SDL_GAMEPAD_AXIS_RIGHT_TRIGGER ? 1 : 0;
        const int64_t now = Now();
        std::lock_guard<std::mutex> lock(g_mutex);
        if (Pad* pad = Find(e->gaxis.which, true)) {
            const bool down = pad->pull[side].Update(std::clamp(e->gaxis.value * 255 / 32767, 0, 255));
            pad->mapped.Note(kTriggerSlot + side, down, now, true);
        }
        break;
    }
    case SDL_EVENT_JOYSTICK_REMOVED: {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (Pad* pad = e->jdevice.which != 0 ? Find(e->jdevice.which, false) : nullptr) *pad = {};
        break;
    }
    case SDL_EVENT_KEY_DOWN:
    case SDL_EVENT_KEY_UP: {
        if (e->key.repeat) break;
        const int64_t now = Now();
        std::lock_guard<std::mutex> lock(g_mutex);
        g_keys.Note(static_cast<size_t>(e->key.scancode), e->key.down, now);
        break;
    }
    default: break;
    }
    return true;
}

void Start() {
    static const bool s_watching = [] {
        const bool ok = SDL_AddEventWatch(&Watch, nullptr);
        RT_LOGF(RT_TAG_RUNTIME, "press latch: %s%s\n", On() ? "on" : "off (BASARA_PRESS_LATCH=0), counting only",
                ok ? "" : "; no event watch, touch only");
        return ok;
    }();
    (void)s_watching;
}

// Every 20 s with something in it. Once a sample of player 1, under g_mutex.
void Line(int64_t now) {
    if (g_lineAt == 0) g_lineAt = now;
    ++g_reads;
    const int64_t span = now - g_lineAt;
    if (span < 20'000'000'000) return;
    const Kept t = g_kept[0], p = g_kept[1], k = g_kept[2];
    if (t.presses + t.gaps + p.presses + p.gaps + k.presses + k.gaps != 0) {
        RT_LOGF(RT_TAG_RUNTIME,
                "press latch: %.0f s, %.1f ms from one sample to the next, %d a read; %s: short presses %u touch, %u gamepad, "
                "%u keys, let go and pressed again %u, %u, %u\n",
                static_cast<double>(span) / 1e9, static_cast<double>(span) / 1e6 / g_reads, Hold(),
                On() ? "kept" : "would have been kept", t.presses, p.presses, k.presses, t.gaps, p.gaps, k.gaps);
    }
    g_kept[0] = g_kept[1] = g_kept[2] = {};
    g_reads = 0;
    g_lineAt = now;
}

} // namespace

void NoteTouch(uint32_t buttons) {
    const int64_t now = Now();
    std::lock_guard<std::mutex> lock(g_mutex);
    static uint32_t s_before = 0;
    for (uint32_t left = buttons ^ s_before; left != 0; left &= left - 1) {
        const auto i = static_cast<size_t>(std::countr_zero(left));
        g_touch.Note(i, ((buttons >> i) & 1u) != 0, now);
    }
    s_before = buttons;
}

void TakeTouch(bool blocked) {
    Start();
    const int64_t now = Now();
    std::lock_guard<std::mutex> lock(g_mutex);
    g_touch.Take(Hold(), blocked, g_kept[0]);
    Line(now);
}

void TakeKeys(bool blocked) {
    const int64_t now = Now();
    std::lock_guard<std::mutex> lock(g_mutex);
    g_keys.Take(Hold(), blocked || now - g_keysTaken > kStaleNs, g_kept[2]);
    g_keysTaken = now;
}

void TakePad(uint32_t joystick, bool blocked) {
    Start();
    const int64_t now = Now();
    std::lock_guard<std::mutex> lock(g_mutex);
    Pad* pad = joystick != 0 ? Find(joystick, true) : nullptr;  // known from its first sample on, so that its first press counts
    if (pad == nullptr) return;
    const bool forget = blocked || now - pad->taken > kStaleNs;
    pad->taken = now;
    pad->mapped.Take(Hold(), forget, g_kept[1]);
    Kept same;  // mostly the same presses once more
    pad->raw.Take(Hold(), forget, same);
}

uint32_t Touch(uint32_t now, uint32_t sinceRead) {
    if (!On()) return now | sinceRead;
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<uint32_t>((now & ~g_touch.up[0]) | g_touch.down[0]);
}

bool Key(int scancode, bool now) {
    if (!On() || g_look || scancode < 0) return now;
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_keys.Shown(static_cast<size_t>(scancode), now);
}

bool PadButton(uint32_t joystick, int button, bool now) {
    if (!On() || g_look || joystick == 0 || button < 0 || button >= static_cast<int>(kTriggerSlot)) return now;
    std::lock_guard<std::mutex> lock(g_mutex);
    const Pad* pad = Find(joystick, false);
    return pad != nullptr ? pad->mapped.Shown(static_cast<size_t>(button), now) : now;
}

int PadTrigger(uint32_t joystick, int axis, int level) {
    if (!On() || g_look || joystick == 0) return level;
    const size_t slot = kTriggerSlot + (axis == SDL_GAMEPAD_AXIS_RIGHT_TRIGGER ? 1 : 0);
    std::lock_guard<std::mutex> lock(g_mutex);
    const Pad* pad = Find(joystick, false);
    // Only a short pull that is over: how far a held one is pulled is the pad's own word.
    return pad != nullptr && !pad->mapped.all[slot].now && pad->mapped.Shown(slot, false) ? 255 : level;
}

bool JoyButton(uint32_t joystick, int button, bool now) {
    if (!On() || g_look || joystick == 0 || button < 0) return now;
    std::lock_guard<std::mutex> lock(g_mutex);
    const Pad* pad = Find(joystick, false);
    return pad != nullptr ? pad->raw.Shown(static_cast<size_t>(button), now) : now;
}

void Look(bool on) { g_look = on; }
void Latched() { g_pace.Latched(); }
void GameRead() { g_pace.GameRead(); }

} // namespace PressLatch
