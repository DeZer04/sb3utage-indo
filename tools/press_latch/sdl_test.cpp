// The press latch with SDL's own events (runtime/src/press_latch.cpp as it is, SDL's virtual gamepad and pushed keys): a second
// thread plays the player, as Android's UI thread does, the main thread the game that reads once a picture. No game, no phone.
// sdl_test.exe [on|off]: with "off" set BASARA_PRESS_LATCH=0 as well; the short presses must then be lost as before.
#include "det_clock.h"
#include "press_latch.h"

#include <SDL3/SDL.h>

#include <atomic>
#include <cstdio>
#include <cstring>
#include <string>
#include <thread>

namespace DetClock::detail {
bool g_enabled = false;  // det_clock.cpp's: on in a session
}

namespace {
int g_wrong = 0;
void Check(bool ok, const std::string& what) {
    std::printf("%s %s\n", ok ? "right" : "WRONG", what.c_str());
    g_wrong += !ok;
}

SDL_Joystick* g_stick = nullptr;
SDL_JoystickID g_id = 0;
SDL_Gamepad* g_pad = nullptr;

enum class Source { Pad, Raw, Trigger, Key, Touch };
const char* Name(Source s) {
    static constexpr const char* kNames[] = {"gamepad", "raw joystick button", "trigger", "key", "touch"};
    return kNames[static_cast<int>(s)];
}
void Set(Source s, bool down) {
    switch (s) {
    case Source::Pad:
    case Source::Raw:
        SDL_SetJoystickVirtualButton(g_stick, SDL_GAMEPAD_BUTTON_SOUTH, down);
        SDL_UpdateJoysticks();
        break;
    case Source::Trigger:
        SDL_SetJoystickVirtualAxis(g_stick, SDL_GAMEPAD_AXIS_LEFT_TRIGGER, down ? SDL_JOYSTICK_AXIS_MAX : SDL_JOYSTICK_AXIS_MIN);
        SDL_UpdateJoysticks();
        break;
    case Source::Key: {
        SDL_Event e{};
        e.type = down ? SDL_EVENT_KEY_DOWN : SDL_EVENT_KEY_UP;
        e.key.scancode = SDL_SCANCODE_X;
        e.key.down = down;
        SDL_PushEvent(&e);
        break;
    }
    case Source::Touch: PressLatch::NoteTouch(down ? 0x20u : 0u); break;
    }
}
bool g_key = false;  // a pushed event does not change SDL's keyboard state: the test keeps it
unsigned g_touch = 0, g_touchSince = 0;

bool Sample(Source s) {
    PressLatch::TakeTouch(false);
    PressLatch::TakeKeys(false);
    PressLatch::TakePad(g_id, false);
    switch (s) {
    case Source::Pad: return PressLatch::PadButton(g_id, SDL_GAMEPAD_BUTTON_SOUTH, SDL_GetGamepadButton(g_pad, SDL_GAMEPAD_BUTTON_SOUTH));
    case Source::Raw: return PressLatch::JoyButton(g_id, SDL_GAMEPAD_BUTTON_SOUTH, SDL_GetJoystickButton(g_stick, SDL_GAMEPAD_BUTTON_SOUTH));
    case Source::Trigger:
        return PressLatch::PadTrigger(g_id, SDL_GAMEPAD_AXIS_LEFT_TRIGGER,
                                      SDL_GetGamepadAxis(g_pad, SDL_GAMEPAD_AXIS_LEFT_TRIGGER) * 255 / 32767) >= 128;
    case Source::Key: return PressLatch::Key(SDL_SCANCODE_X, g_key);
    case Source::Touch: {
        const unsigned since = g_touchSince;
        g_touchSince = 0;
        return (PressLatch::Touch(g_touch, since) & 0x20u) != 0;
    }
    }
    return false;
}

struct Seen {
    int presses = 0, reads = 0, down = 0;
};
// The player presses `count` times (down ms, up ms) while the game reads every `picture` ms; in a session it samples twice, one right
// after the other, and reads the second.
Seen Play(Source s, bool session, int picture, int down, int up, int count) {
    DetClock::detail::g_enabled = session;
    for (int i = 0; i < 3; ++i) {
        PressLatch::Latched(), PressLatch::Latched(), PressLatch::GameRead();  // two latches a read
        Sample(s);
        SDL_Delay(20);
    }
    std::atomic<bool> over{false};
    std::thread player([&] {
        SDL_Delay(picture);
        for (int i = 0; i < count; ++i) {
            g_key = true, g_touch = 0x20u, g_touchSince |= 0x20u;
            Set(s, true);
            SDL_DelayPrecise(static_cast<Uint64>(down) * 1000000);
            g_key = false, g_touch = 0;
            Set(s, false);
            SDL_DelayPrecise(static_cast<Uint64>(up) * 1000000);
        }
        SDL_Delay(3 * picture);
        over = true;
    });
    Seen seen;
    bool before = false;
    while (!over) {
        SDL_DelayPrecise(static_cast<Uint64>(picture) * 1000000);
        if (session) {
            PressLatch::Latched();
            Sample(s);
            PressLatch::Latched();
        }
        const bool now = Sample(s);
        PressLatch::GameRead();
        seen.presses += now && !before;
        seen.down += now;
        ++seen.reads;
        before = now;
    }
    player.join();
    return seen;
}
}  // namespace

int main(int argc, char** argv) {
    const bool on = argc < 2 || std::strcmp(argv[1], "off") != 0;
    SDL_SetHint(SDL_HINT_JOYSTICK_ALLOW_BACKGROUND_EVENTS, "1");
    if (!SDL_Init(SDL_INIT_GAMEPAD | SDL_INIT_EVENTS)) return std::printf("SDL: %s\n", SDL_GetError()), 2;
    SDL_VirtualJoystickDesc desc;
    SDL_INIT_INTERFACE(&desc);
    desc.type = SDL_JOYSTICK_TYPE_GAMEPAD;
    desc.naxes = SDL_GAMEPAD_AXIS_COUNT;
    desc.nbuttons = SDL_GAMEPAD_BUTTON_COUNT;
    desc.name = "Press latch test";
    g_id = SDL_AttachVirtualJoystick(&desc);
    g_stick = SDL_OpenJoystick(g_id);
    g_pad = SDL_OpenGamepad(g_id);
    if (g_stick == nullptr || g_pad == nullptr) return std::printf("no virtual gamepad: %s\n", SDL_GetError()), 2;
    Set(Source::Trigger, false);

    std::printf("the latch is %s\n", on ? "on" : "off");
    constexpr int kPicture = 60, kCount = 25;
    for (const Source s : {Source::Pad, Source::Raw, Source::Trigger, Source::Key, Source::Touch}) {
        for (const bool session : {false, true}) {
            const Seen tap = Play(s, session, kPicture, 28, 190, kCount);
            const bool kept = on || (s == Source::Touch && !session);  // touch alone kept them before
            char text[160];
            std::snprintf(text, sizeof(text), "%s, %s: %d of %d taps of 28 ms at %d ms a picture", Name(s), session ? "in a room" : "alone",
                          tap.presses, kCount, kPicture);
            Check(kept ? tap.presses == kCount : tap.presses < kCount * 3 / 4, text);
        }
    }
    // Let go for 28 ms, again and again, out of a hold.
    for (const bool session : {false, true}) {
        const Seen gap = Play(Source::Pad, session, kPicture, 190, 28, kCount);
        char text[160];
        std::snprintf(text, sizeof(text), "gamepad, %s: %d of %d presses with only 28 ms between them", session ? "in a room" : "alone",
                      gap.presses, kCount);
        Check(on ? gap.presses == kCount : gap.presses < kCount * 3 / 4, text);
    }
    // A hold is one press without a hole, with and without the latch; also a trigger.
    for (const Source s : {Source::Pad, Source::Trigger, Source::Touch}) {
        for (const bool session : {false, true}) {
            const Seen hold = Play(s, session, kPicture, 1500, 100, 1);
            char text[160];
            std::snprintf(text, sizeof(text), "%s, %s: held for 1.5 s: %d press, down for %d reads", Name(s), session ? "in a room" : "alone",
                          hold.presses, hold.down);
            Check(hold.presses == 1 && hold.down >= 1500 / kPicture - 3 && hold.down <= 1500 / kPicture + 1, text);
        }
    }
    SDL_CloseGamepad(g_pad);
    SDL_CloseJoystick(g_stick);
    SDL_Quit();
    std::printf("%s\n", g_wrong == 0 ? "all right" : "WRONG");
    return g_wrong == 0 ? 0 : 1;
}
