#include "virtual_remote.h"

float UtageLockOnStickX();  // lock target (hle/basara_frameskip.cpp)
void UtageLockOnPlayerStick(float x);
bool UtageRosterDpadSwitch(uint32_t player);  // hle/utage_roster.cpp
int UtageKeyPlace();  // hle/basara_frameskip.cpp

#include "input_bindings.h"
#include "keybinds.h"
#include "keyboard_menu.h"
#include "memory.h"
#include "netplay_session.h"
#include "press_latch.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "trigger_pull.h"

#include <dolphin/pad.h>
#include <SDL3/SDL_gamepad.h>
#include <SDL3/SDL_joystick.h>
#include <SDL3/SDL_keyboard.h>
#include <SDL3/SDL_timer.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>

namespace VirtualRemote {
namespace {
// Two Players (Touch + Gamepad): touch plays player 1 alone, the first gamepad (port 0) player 2.
std::atomic<bool> g_touchPlusPad{[] {
    const char* env = std::getenv("BASARA_TOUCH_PLUS_PAD");
    return env != nullptr && env[0] == '1';
}()};

// Settings > Controls > Gamepad > Switch 固有奥義 with the D-Pad. While this device's player has a roster character in a
// battle, a gamepad's D-pad does not walk: its arrows go out with kClRosterSwitch, a bit no Classic Controller has.
// KPADRead (hle/input/kpad.cpp) takes both off before the game sees them and hands the arrows to the roster code. The
// mark is part of the sample, so in a network session both devices see the same presses and need no common setting.
std::atomic<bool> g_dpadSwitch{[] {
    const char* env = std::getenv("BASARA_DPAD_SWITCH");
    return env != nullptr && env[0] == '1';
}()};

bool DpadSwitches(uint32_t chan) {
    return g_dpadSwitch.load(std::memory_order_relaxed) &&
           UtageRosterDpadSwitch(NetplaySession::Active() ? static_cast<uint32_t>(NetplaySession::LocalSlot()) : chan);
}

// The PAD port whose gamepad plays `chan`, or -1 for touch only. In a network session each device
// sends its channel 0 alone (netplay_session.cpp), so the two players' split stays off there: touch
// and the first gamepad both play this device's player.
int PadPortForChannel(uint32_t chan) {
    if (!g_touchPlusPad.load(std::memory_order_relaxed) || NetplaySession::Active()) return static_cast<int>(chan);
    if (chan == 0) return -1;
    return chan == 1 ? 0 : static_cast<int>(chan);
}

// WPAD_BUTTON_* bits as the game reads them from KPADStatus.hold.
constexpr uint32_t kWpadLeft = 0x0001, kWpadRight = 0x0002, kWpadDown = 0x0004, kWpadUp = 0x0008,
                   kWpadPlus = 0x0010, kWpadTwo = 0x0100, kWpadOne = 0x0200, kWpadA = 0x0800,
                   kWpadMinus = 0x1000, kWpadHome = 0x8000;

// The remote's D-pad by screen direction. Held sideways with the D-pad under the left thumb, the
// pad's "up" arrow points left, "right" points up, "down" points right and "left" points down.
constexpr uint32_t kScreenLeft = kWpadUp, kScreenRight = kWpadDown, kScreenUp = kWpadRight,
                   kScreenDown = kWpadLeft;

// WPAD_CL_BUTTON_* bits (KPADStatus.ex_status.cl.hold), as in wii_remote_input.cpp.
constexpr uint32_t kClUp = 0x0001, kClLeft = 0x0002, kClZR = 0x0004, kClX = 0x0008, kClA = 0x0010, kClY = 0x0020,
                   kClB = 0x0040, kClZL = 0x0080, kClR = 0x0200, kClPlus = 0x0400, kClHome = 0x0800,
                   kClMinus = 0x1000, kClL = 0x2000, kClDown = 0x4000, kClRight = 0x8000;


// What the game's motion code looks for (dGameKeyCore_c::setShakeY and the tilt code after
// setConfigKey): a shake is acc.y changing by at least 0.28 g between consecutive frames on four
// frames (gaps of up to two allowed), then a five-frame cool-down; the tilt angle is -acc.z, through
// KPAD's acc_vertical, at 16384 angle units per g. A shake request swings y by +-1.2 g around rest
// for at least kShakeFrames reads, enough for one detection, and holding it keeps shaking.
constexpr float kShakeSwingG = 1.2f;
constexpr int kShakeFrames = 10;
constexpr float kMaxTiltRadians = 0.7853982f;  // 45 degrees
constexpr float kTiltFollow = 0.3f;            // share of the way to the requested tilt per frame
// aurora's PADRead polls SDL; the game probes and reads all four channels each frame.
constexpr uint64_t kPadRefreshNs = 4'000'000;

struct Intent {
    uint32_t cl = 0;                  // WPAD_CL_BUTTON_* bits
    float lStick[2] = {};             // -1..1, +y up
    float rStick[2] = {};
    uint8_t triggerL = 0;             // 0..255
    uint8_t triggerR = 0;
    bool shake = false;               // the phone being shaken: accelerometer only
    float tilt = 0.0f;                // -1 counter-clockwise (left) .. 1 clockwise (right)
};

struct Motion {
    int shakeFramesLeft = 0;
    uint32_t shakePhase = 0;
    float tilt = 0.0f;
};

// Written by the Android UI thread (SetTouchState), read on the guest thread. The *SinceRead
// latches keep a press shorter than one input read (a quick tap) visible for one read. The buttons go by press_latch.h;
// theirs counts only with BASARA_PRESS_LATCH=0.
std::atomic<uint32_t> g_touchButtons{0};
std::atomic<uint32_t> g_touchButtonsSinceRead{0};
std::atomic<bool> g_touchShake{false};
std::atomic<bool> g_touchShakeSinceRead{false};
std::atomic<float> g_touchTilt{0.0f};
std::array<std::atomic<float>, 4> g_touchSticks{};  // left x, y, right x, y

// SetGamepadMap: one source per Classic button, in kMapButtons order. -1 = none, 0.. = an
// SDL_GamepadButton, kAxisSource + n = SDL_GamepadAxis n (a trigger). Off = PadIntent's own layout.
struct MapButton {
    const char* name;
    uint32_t cl;
};
constexpr MapButton kMapButtons[] = {
    {"a", kClA}, {"b", kClB}, {"x", kClX}, {"y", kClY}, {"l", kClL}, {"r", kClR}, {"zl", kClZL},
    {"zr", kClZR}, {"plus", kClPlus}, {"minus", kClMinus}, {"home", kClHome}, {"up", kClUp},
    {"down", kClDown}, {"left", kClLeft}, {"right", kClRight},
};
constexpr size_t kMapCount = sizeof(kMapButtons) / sizeof(kMapButtons[0]);
constexpr int kAxisSource = 100;
// kJoySource + n = raw joystick button n: generic USB pads send BUTTON_1..16, which SDL's Android
// joystick numbers 20..35 and its automatic gamepad mapping leaves out (GitHub issue #7).
constexpr int kJoySource = 200;
std::array<std::atomic<int>, kMapCount> g_map{};
std::atomic<bool> g_mapOn{false};
// The PC layout without a map (aurora's PAD defaults through PadIntent): the PC menu's test view uses it.
constexpr std::array<int, kMapCount> kDefaultSources = {
    SDL_GAMEPAD_BUTTON_EAST, SDL_GAMEPAD_BUTTON_SOUTH, SDL_GAMEPAD_BUTTON_NORTH, SDL_GAMEPAD_BUTTON_WEST,
    kAxisSource + SDL_GAMEPAD_AXIS_LEFT_TRIGGER, kAxisSource + SDL_GAMEPAD_AXIS_RIGHT_TRIGGER,
    SDL_GAMEPAD_BUTTON_LEFT_SHOULDER, SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER, SDL_GAMEPAD_BUTTON_START,
    SDL_GAMEPAD_BUTTON_BACK, SDL_GAMEPAD_BUTTON_GUIDE, SDL_GAMEPAD_BUTTON_DPAD_UP, SDL_GAMEPAD_BUTTON_DPAD_DOWN,
    SDL_GAMEPAD_BUTTON_DPAD_LEFT, SDL_GAMEPAD_BUTTON_DPAD_RIGHT,
};
// Which gamepad stick plays each Classic stick (gamepad_map lstick= / rstick=): 0 the left, 1 the right, -1 none.
std::array<std::atomic<int>, 2> g_stickSource{0, 1};
// StickTuning per stick, and whether anything differs from the PAD's own sticks (then they come from SDL).
std::mutex g_tuningMutex;
std::array<StickTuning, 2> g_tuning{};
std::atomic<bool> g_tuningActive{false};

void UpdateTuningActive() {
    bool active = g_stickSource[0].load(std::memory_order_relaxed) != 0 || g_stickSource[1].load(std::memory_order_relaxed) != 1;
    {
        std::lock_guard<std::mutex> lock(g_tuningMutex);
        for (const StickTuning& t : g_tuning) {
            active = active || t.deadzone >= 0 || t.sensitivity != 100 || t.invertX || t.invertY;
        }
    }
    g_tuningActive.store(active, std::memory_order_relaxed);
}

// A gamepad stick read from SDL, -1..1 with +y up (SDL's y grows downward): no movement inside the deadzone, the
// rest stretched over the whole way out, times the sensitivity, kept on the unit circle, axes turned as asked.
void TunedStick(SDL_Gamepad* gamepad, int source, const StickTuning& tuning, float* out) {
    out[0] = out[1] = 0.0f;
    if (gamepad == nullptr || source < 0) return;
    const SDL_GamepadAxis ax = source == 0 ? SDL_GAMEPAD_AXIS_LEFTX : SDL_GAMEPAD_AXIS_RIGHTX;
    const SDL_GamepadAxis ay = source == 0 ? SDL_GAMEPAD_AXIS_LEFTY : SDL_GAMEPAD_AXIS_RIGHTY;
    float x = std::clamp(SDL_GetGamepadAxis(gamepad, ax) / 32767.0f, -1.0f, 1.0f);
    float y = std::clamp(-SDL_GetGamepadAxis(gamepad, ay) / 32767.0f, -1.0f, 1.0f);
    const float dead = tuning.deadzone < 0 ? 8000.0f / 32767.0f : std::clamp(tuning.deadzone, 0, 90) / 100.0f;
    const float mag = std::sqrt(x * x + y * y);
    if (mag <= dead || mag <= 0.0f) return;
    const float scaled = std::min(1.0f, (std::min(mag, 1.0f) - dead) / std::max(0.01f, 1.0f - dead) *
                                            (std::clamp(tuning.sensitivity, 25, 300) / 100.0f));
    x = x / mag * scaled;
    y = y / mag * scaled;
    out[0] = tuning.invertX ? -x : x;
    out[1] = tuning.invertY ? -y : y;
}

void TunedSticks(SDL_Gamepad* gamepad, float* left, float* right) {
    std::array<StickTuning, 2> tuning;
    {
        std::lock_guard<std::mutex> lock(g_tuningMutex);
        tuning = g_tuning;
    }
    TunedStick(gamepad, g_stickSource[0].load(std::memory_order_relaxed), tuning[0], left);
    TunedStick(gamepad, g_stickSource[1].load(std::memory_order_relaxed), tuning[1], right);
}

// Config.toml [input] left_stick_* / right_stick_* (runtime_config.h), once at the first read.
void LoadStickTuning() {
    StickTuning left, right;
    left.deadzone = RuntimeConfigFile::StickDeadzone(false);
    left.sensitivity = RuntimeConfigFile::StickSensitivity(false);
    left.invertX = RuntimeConfigFile::StickInvertX(false);
    left.invertY = RuntimeConfigFile::StickInvertY(false);
    right.deadzone = RuntimeConfigFile::StickDeadzone(true);
    right.sensitivity = RuntimeConfigFile::StickSensitivity(true);
    right.invertX = RuntimeConfigFile::StickInvertX(true);
    right.invertY = RuntimeConfigFile::StickInvertY(true);
    {
        std::lock_guard<std::mutex> lock(g_tuningMutex);
        g_tuning = {left, right};
    }
    UpdateTuningActive();
}

std::mutex g_mutex;
std::array<PADStatus, PAD_MAX_CONTROLLERS> g_pads{};
uint64_t g_padsReadNs = 0;
bool g_keyboardOnAPort = false;
std::array<Motion, PAD_MAX_CONTROLLERS> g_motion{};
std::array<bool, PAD_MAX_CONTROLLERS> g_announced{};

// Test hook for checking the gamepad mapping without hardware: BASARA_VIRTUAL_GAMEPAD=1 attaches an
// SDL virtual gamepad driven by generated/b/vgamepad.txt ("B=hex [A=lx,ly,rx,ry,lt,rt]", SDL's button
// order and axes from -1 to 1).
void PumpVirtualGamepad() {
    static const bool enabled = std::getenv("BASARA_VIRTUAL_GAMEPAD") != nullptr;
    if (!enabled) {
        return;
    }
    static SDL_Joystick* joystick = nullptr;
    static bool attached = false;
    if (!attached) {
        attached = true;
        SDL_VirtualJoystickDesc desc;
        SDL_INIT_INTERFACE(&desc);
        desc.type = SDL_JOYSTICK_TYPE_GAMEPAD;
        desc.naxes = SDL_GAMEPAD_AXIS_COUNT;
        desc.nbuttons = SDL_GAMEPAD_BUTTON_COUNT;
        desc.name = "Virtual Test Gamepad";
        const SDL_JoystickID id = SDL_AttachVirtualJoystick(&desc);
        joystick = id != 0 ? SDL_OpenJoystick(id) : nullptr;
        RT_LOGF(RT_TAG_RUNTIME, "virtual gamepad: id=%u opened=%d %s\n", static_cast<unsigned>(id),
                joystick != nullptr ? 1 : 0, joystick != nullptr ? "" : SDL_GetError());
    }
    static uint64_t lastCheck = 0;
    const uint64_t now = SDL_GetTicksNS();
    if (joystick == nullptr || now - lastCheck < 15000000) {
        return;
    }
    lastCheck = now;
    FILE* fp = fopen("generated/b/vgamepad.txt", "r");
    if (fp == nullptr) {
        return;
    }
    char buf[96]{};
    const bool read = fgets(buf, sizeof(buf), fp) != nullptr;
    fclose(fp);
    uint32_t buttons = 0;
    float axes[6] = {0.0f, 0.0f, 0.0f, 0.0f, -1.0f, -1.0f};
    if (read) {
        sscanf(buf, "B=%x", &buttons);
        if (const char* a = strstr(buf, "A=")) {
            sscanf(a + 2, "%f,%f,%f,%f,%f,%f", &axes[0], &axes[1], &axes[2], &axes[3], &axes[4], &axes[5]);
        }
    }
    for (int i = 0; i < SDL_GAMEPAD_BUTTON_COUNT; ++i) {
        SDL_SetJoystickVirtualButton(joystick, i, (buttons >> i) & 1u);
    }
    for (int i = 0; i < 6; ++i) {
        SDL_SetJoystickVirtualAxis(joystick, i, static_cast<Sint16>(axes[i] * 32767.0f));
    }
}

void RefreshPadsLocked() {
    const uint64_t now = SDL_GetTicksNS();
    if (g_padsReadNs != 0 && now - g_padsReadNs < kPadRefreshNs) {
        return;
    }
    g_padsReadNs = now;
    PumpVirtualGamepad();
    PADRead(g_pads.data());
    InputBindings::Apply(g_pads.data());
    g_keyboardOnAPort = false;
    for (uint32_t port = 0; port < PAD_MAX_CONTROLLERS; ++port) {
        uint32_t count = 0;
        if (PADGetKeyButtonBindings(port, &count) != nullptr) {
            g_keyboardOnAPort = true;
        }
    }
}

// One stick from four keys, keeping a diagonal on the unit circle.
void KeyStick(float* stick, bool up, bool down, bool left, bool right) {
    const float x = (right ? 1.0f : 0.0f) - (left ? 1.0f : 0.0f);
    const float y = (up ? 1.0f : 0.0f) - (down ? 1.0f : 0.0f);
    const float scale = x != 0.0f && y != 0.0f ? 0.7071068f : 1.0f;
    stick[0] = x * scale;
    stick[1] = y * scale;
}

// The built-in layout for port 1, used while no port has aurora's keyboard switched on.
Intent KeyboardIntent() {
    Intent intent;
    if (SDL_GetKeyboardFocus() == nullptr) {
        return intent;
    }
    // The keys come from the F10 bar (Config.toml [keyboard]); none count while one is being
    // picked by a capture, or until the key picked is let go.
    if (Keybinds::Suppressed()) {
        return intent;
    }
    using namespace Keybinds;
    const auto bit = [&intent](int action, uint32_t cl) {
        if (Held(action)) intent.cl |= cl;
    };
    bit(kUp, kClUp);
    bit(kDown, kClDown);
    bit(kLeft, kClLeft);
    bit(kRight, kClRight);
    bit(Keybinds::kA, kClA);
    bit(Keybinds::kB, kClB);
    bit(Keybinds::kX, kClX);
    bit(Keybinds::kY, kClY);
    bit(Keybinds::kZL, kClZL);
    bit(Keybinds::kZR, kClZR);
    bit(kPlus, kClPlus);
    bit(kMinus, kClMinus);
    bit(kHome, kClHome);
    if (Held(Keybinds::kL)) {
        intent.cl |= kClL;
        intent.triggerL = 255;
    }
    if (Held(Keybinds::kR)) {
        intent.cl |= kClR;
        intent.triggerR = 255;
    }
    KeyStick(intent.lStick, Held(kLStickUp), Held(kLStickDown), Held(kLStickLeft), Held(kLStickRight));
#if defined(__ANDROID__)
    // The camera keys choose in a menu, and START confirms there (keyboard_menu.h).
    static KeyboardMenu::Keys s_keys;
    const bool camera[4] = {Held(kRStickUp), Held(kRStickDown), Held(kRStickLeft), Held(kRStickRight)};
    const KeyboardMenu::Meaning now = s_keys.See(static_cast<KeyboardMenu::Place>(UtageKeyPlace()), camera, Held(kPlus));
    KeyStick(intent.rStick, now.camera[0], now.camera[1], now.camera[2], now.camera[3]);
    constexpr uint32_t kArrows[4] = {kClUp, kClDown, kClLeft, kClRight};
    for (int i = 0; i < 4; ++i) {
        if (now.arrows[i]) intent.cl |= kArrows[i];
    }
    if (!now.start) intent.cl &= ~kClPlus;
    if (now.confirm) intent.cl |= kClA;
    if (Held(kHome)) intent.cl |= kClPlus;  // a TV remote's OK: START alone, as ever (KeyboardKeys.java REMOTE)
#else
    KeyStick(intent.rStick, Held(kRStickUp), Held(kRStickDown), Held(kRStickLeft), Held(kRStickRight));
#endif
    return intent;
}

// The on-screen Classic Controller and phone motion set through SetTouchState and SetTouchSticks.
Intent TouchIntent() {
    Intent intent;
    const uint32_t touch = PressLatch::Touch(g_touchButtons.load(std::memory_order_relaxed),
                                             g_touchButtonsSinceRead.exchange(0, std::memory_order_relaxed));
    const auto bit = [&](uint32_t button, uint32_t cl) {
        if (touch & button) intent.cl |= cl;
    };
    bit(kTouchLeft, kClLeft);
    bit(kTouchRight, kClRight);
    bit(kTouchUp, kClUp);
    bit(kTouchDown, kClDown);
    bit(kTouchA, kClA);
    bit(kTouchB, kClB);
    bit(kTouchX, kClX);
    bit(kTouchY, kClY);
    bit(kTouchZL, kClZL);
    bit(kTouchZR, kClZR);
    bit(kTouchPlus, kClPlus);
    bit(kTouchMinus, kClMinus);
    bit(kTouchHome, kClHome);
    if (touch & kTouchL) {
        intent.cl |= kClL;
        intent.triggerL = 255;
    }
    if (touch & kTouchR) {
        intent.cl |= kClR;
        intent.triggerR = 255;
    }
    intent.lStick[0] = g_touchSticks[0].load(std::memory_order_relaxed);
    intent.lStick[1] = g_touchSticks[1].load(std::memory_order_relaxed);
    intent.rStick[0] = g_touchSticks[2].load(std::memory_order_relaxed);
    intent.rStick[1] = g_touchSticks[3].load(std::memory_order_relaxed);
    intent.shake = g_touchShake.load(std::memory_order_relaxed) ||
                   g_touchShakeSinceRead.exchange(false, std::memory_order_relaxed);
    intent.tilt = std::clamp(g_touchTilt.load(std::memory_order_relaxed), -1.0f, 1.0f);
    return intent;
}

// File-based virtual pad automation (works without window focus). A line of words, or
// "CL=hex [LS=x,y]" for raw Classic bits and a left stick. Player 2 (PC tests, BASARA_VPAD2=1): generated/b/vpad2.txt
// on channel 1, which is then present without a gamepad.
bool Vpad2On() {
    static const bool on = [] {
        const char* env = std::getenv("BASARA_VPAD2");
        return env != nullptr && env[0] == '1';
    }();
    return on;
}

Intent AutomationIntent(int which = 0) {
    static uint64_t lastCheck[2] = {};
    static Intent fileIntent[2];
    Intent& file = fileIntent[which & 1];
    const uint64_t now = SDL_GetTicksNS();
    if (now - lastCheck[which & 1] > 15000000) {
        lastCheck[which & 1] = now;
        file = {};
        FILE* fp = fopen(which == 1 ? "generated/b/vpad2.txt" : "generated/b/vpad.txt", "r");
        if (fp != nullptr) {
            char buf[64]{};
            if (fgets(buf, sizeof(buf), fp) != nullptr) {
                for (char* p = buf; *p; ++p) *p = static_cast<char>(toupper(*p));
                if (strncmp(buf, "CL=", 3) == 0) {
                    file.cl = static_cast<uint32_t>(std::strtoul(buf + 3, nullptr, 16));
                    if (const char* ls = strstr(buf, "LS=")) {
                        sscanf(ls + 3, "%f,%f", &file.lStick[0], &file.lStick[1]);
                    }
                    if (const char* rs = strstr(buf, "RS=")) {
                        sscanf(rs + 3, "%f,%f", &file.rStick[0], &file.rStick[1]);
                    }
                } else {
                    if (strstr(buf, "X") || strstr(buf, "2") || strstr(buf, "A")) file.cl |= kClA;
                    if (strstr(buf, "START") || strstr(buf, "PLUS") || strstr(buf, "ENTER")) file.cl |= kClPlus;
                    if (strstr(buf, "UP")) file.cl |= kClUp;
                    if (strstr(buf, "DOWN")) file.cl |= kClDown;
                    if (strstr(buf, "LEFT")) file.cl |= kClLeft;
                    if (strstr(buf, "RIGHT")) file.cl |= kClRight;
                    if (strstr(buf, "1") || strstr(buf, "B") || strstr(buf, "RUN")) file.cl |= kClB;
                }
            }
            fclose(fp);
        }
    }
    return file;
}

// An analog trigger as a button. g_pulled: per channel, L and R of the layout, then one for each button of the map.
struct Pulled {
    TriggerPull pull;
    uint64_t letGoNs = 0;
    int lowest = 0;  // since then
};
Pulled g_pulled[PAD_MAX_CONTROLLERS][2 + kMapCount] = {};
bool TriggerDown(uint32_t chan, size_t slot, int level, bool analog = true) {
    Pulled& p = g_pulled[chan % PAD_MAX_CONTROLLERS][slot];
    const bool before = p.pull.down;
    const bool down = p.pull.Update(level);
    if (!analog) return down;
    // For a player's "it keeps starting over while I hold it": presses in quick succession, and how far up it came.
    if (before && !down) {
        p.letGoNs = SDL_GetTicksNS();
        p.lowest = level;
    } else if (!down) {
        p.lowest = std::min(p.lowest, level);
    } else if (!before && p.letGoNs != 0) {
        const uint64_t ms = (SDL_GetTicksNS() - p.letGoNs) / 1000000;
        static uint32_t s_quick = 0;
        if (ms < 300 && (++s_quick <= 8 || s_quick % 64 == 0)) {
            RT_LOGF(RT_TAG_RUNTIME, "gamepad %u: trigger %s pressed again %u ms after it was let go (it came up to %d of 255; %u so far)\n",
                    chan + 1, slot < 2 ? (slot == 0 ? "l" : "r") : kMapButtons[slot - 2].name,
                    static_cast<unsigned>(ms), p.lowest, s_quick);
        }
    }
    return down;
}

// How far a trigger is pulled, 0..255. `level` is what SDL or the PAD said; it stays unless the trigger is an axis and
// has a key too (TriggerKey).
uint8_t TriggerLevel(uint32_t chan, SDL_Gamepad* gamepad, SDL_GamepadAxis trigger, uint8_t level) {
    if (level == 0 || gamepad == nullptr) return level;
    SDL_Joystick* joystick = SDL_GetGamepadJoystick(gamepad);
    int count = 0;
    SDL_GamepadBinding** bindings = SDL_GetGamepadBindings(gamepad, &count);
    if (joystick == nullptr || bindings == nullptr) return level;
    int axis = -1;
    bool hasKey = false, key = false;
    for (int i = 0; i < count; ++i) {
        const SDL_GamepadBinding& b = *bindings[i];
        if (b.output_type != SDL_GAMEPAD_BINDTYPE_AXIS || b.output.axis.axis != trigger) continue;
        if (b.input_type == SDL_GAMEPAD_BINDTYPE_BUTTON) {
            hasKey = true;
            key = key || SDL_GetJoystickButton(joystick, b.input.button);
        } else if (b.input_type == SDL_GAMEPAD_BINDTYPE_AXIS && b.input.axis.axis_max != b.input.axis.axis_min) {
            const float at = static_cast<float>(SDL_GetJoystickAxis(joystick, b.input.axis.axis) - b.input.axis.axis_min) /
                             static_cast<float>(b.input.axis.axis_max - b.input.axis.axis_min);
            axis = std::max(axis, static_cast<int>(std::clamp(at, 0.0f, 1.0f) * 255.0f));
        }
    }
    SDL_free(bindings);
    if (!hasKey || axis < 0) return level;
    static SDL_JoystickID s_pad[PAD_MAX_CONTROLLERS] = {};
    static TriggerKey s_key[PAD_MAX_CONTROLLERS][2] = {};
    chan %= PAD_MAX_CONTROLLERS;
    if (const SDL_JoystickID id = SDL_GetJoystickID(joystick); id != s_pad[chan]) {
        s_pad[chan] = id;
        s_key[chan][0] = s_key[chan][1] = {};
    }
    return static_cast<uint8_t>(s_key[chan][trigger == SDL_GAMEPAD_AXIS_RIGHT_TRIGGER].Level(axis, key));
}

// A gamepad's button and trigger as this sample shows them: a press too short for the game's read is kept (press_latch.h).
bool PadButton(SDL_Gamepad* gamepad, SDL_GamepadButton button) {
    return PressLatch::PadButton(SDL_GetGamepadID(gamepad), button, SDL_GetGamepadButton(gamepad, button));
}
uint8_t PadTrigger(SDL_Gamepad* gamepad, SDL_GamepadAxis trigger, uint8_t level) {
    return gamepad == nullptr ? level : static_cast<uint8_t>(PressLatch::PadTrigger(SDL_GetGamepadID(gamepad), trigger, level));
}
// The same for the buttons that aurora's PADRead has put together (the layout without a map).
uint32_t KeptPadButtons(uint32_t port, SDL_Gamepad* gamepad, uint32_t buttons) {
    if (gamepad == nullptr) return buttons;
    const SDL_JoystickID id = SDL_GetGamepadID(gamepad);
    u32 count = 0;
    const PADButtonMapping* map = PADGetButtonMappings(port, &count);
    for (u32 i = 0; map != nullptr && i < count; ++i) {
        if (map[i].nativeButton >= SDL_GAMEPAD_BUTTON_COUNT) continue;  // none, or an axis
        const bool now = (buttons & map[i].padButton) != 0;
        if (PressLatch::PadButton(id, static_cast<int>(map[i].nativeButton), now) != now) buttons ^= map[i].padButton;
    }
    return buttons;
}

// The player's own gamepad buttons (SetGamepadMap) in place of the layout below; the sticks stay.
// L and R carry how far their source is pulled, as the Classic triggers do.
void ApplyGamepadMap(uint32_t chan, SDL_Gamepad* gamepad, Intent& intent,
                     const std::array<int, kMapCount>* fixed = nullptr) {
    intent.cl = 0;
    intent.triggerL = 0;
    intent.triggerR = 0;
    for (size_t i = 0; i < kMapCount; ++i) {
        const int source = fixed != nullptr ? (*fixed)[i] : g_map[i].load(std::memory_order_relaxed);
        if (source < 0) {
            continue;
        }
        uint8_t level = 0;
        if (source >= kJoySource) {
            SDL_Joystick* joystick = SDL_GetGamepadJoystick(gamepad);
            if (joystick != nullptr && PressLatch::JoyButton(SDL_GetJoystickID(joystick), source - kJoySource,
                                                             SDL_GetJoystickButton(joystick, source - kJoySource))) {
                level = 255;
            }
        } else if (source >= kAxisSource) {
            const auto trigger = static_cast<SDL_GamepadAxis>(source - kAxisSource);
            const int value = SDL_GetGamepadAxis(gamepad, trigger);
            level = PadTrigger(gamepad, trigger,
                               TriggerLevel(chan, gamepad, trigger, static_cast<uint8_t>(std::clamp(value * 255 / 32767, 0, 255))));
        } else if (PadButton(gamepad, static_cast<SDL_GamepadButton>(source))) {
            level = 255;
        }
        const uint32_t cl = kMapButtons[i].cl;
        if (cl == kClL) {
            intent.triggerL = std::max(intent.triggerL, level);
        } else if (cl == kClR) {
            intent.triggerR = std::max(intent.triggerR, level);
        }
        if (TriggerDown(chan, 2 + i, level, source >= kAxisSource && source < kJoySource)) intent.cl |= cl;
    }
}

// A gamepad (after the user's remapping) as the Classic Controller, by position as in Dolphin's
// Classic layout: A east, B south, X north, Y west, the triggers as L and R, the shoulders as ZL
// and ZR. PADStatus has no left shoulder or guide button, so those two come from SDL directly.
Intent PadIntent(uint32_t chan, const PADStatus& pad) {
    Intent intent;
    const s32 index = PADGetIndexForPort(chan);
    SDL_Gamepad* gamepad = index >= 0 ? PADGetSDLGamepadForIndex(static_cast<u32>(index)) : nullptr;
    const uint32_t b = KeptPadButtons(chan, gamepad, pad.button);
    const auto bit = [&](uint32_t button, uint32_t cl) {
        if (b & button) intent.cl |= cl;
    };
    bit(PAD_BUTTON_LEFT, kClLeft);
    bit(PAD_BUTTON_RIGHT, kClRight);
    bit(PAD_BUTTON_UP, kClUp);
    bit(PAD_BUTTON_DOWN, kClDown);
    bit(PAD_BUTTON_B, kClA);
    bit(PAD_BUTTON_A, kClB);
    bit(PAD_BUTTON_Y, kClX);
    bit(PAD_BUTTON_X, kClY);
    bit(PAD_BUTTON_START, kClPlus);
    bit(PAD_TRIGGER_Z, kClZR);
    const bool back = (pad.extButton & PAD_BUTTON_BACK) != 0;
    if (gamepad != nullptr ? PressLatch::PadButton(SDL_GetGamepadID(gamepad), SDL_GAMEPAD_BUTTON_BACK, back) : back) {
        intent.cl |= kClMinus;
    }
    if (gamepad != nullptr) {
        if (PadButton(gamepad, SDL_GAMEPAD_BUTTON_LEFT_SHOULDER)) intent.cl |= kClZL;
        if (PadButton(gamepad, SDL_GAMEPAD_BUTTON_GUIDE)) intent.cl |= kClHome;
    }
    const auto trigger = [&](uint32_t button, SDL_GamepadAxis axis, uint8_t level) -> uint8_t {
        return (b & button) != 0 ? 255 : PadTrigger(gamepad, axis, TriggerLevel(chan, gamepad, axis, level));
    };
    intent.triggerL = trigger(PAD_TRIGGER_L, SDL_GAMEPAD_AXIS_LEFT_TRIGGER, pad.triggerLeft);
    intent.triggerR = trigger(PAD_TRIGGER_R, SDL_GAMEPAD_AXIS_RIGHT_TRIGGER, pad.triggerRight);
    if (TriggerDown(chan, 0, intent.triggerL)) intent.cl |= kClL;
    if (TriggerDown(chan, 1, intent.triggerR)) intent.cl |= kClR;
    intent.lStick[0] = std::clamp(pad.stickX / 127.0f, -1.0f, 1.0f);
    intent.lStick[1] = std::clamp(pad.stickY / 127.0f, -1.0f, 1.0f);
    intent.rStick[0] = std::clamp(pad.substickX / 127.0f, -1.0f, 1.0f);
    intent.rStick[1] = std::clamp(pad.substickY / 127.0f, -1.0f, 1.0f);
    // The player's stick settings (Controls): the sticks from SDL, tuned, instead of the PAD's.
    if (g_tuningActive.load(std::memory_order_relaxed)) {
        if (gamepad != nullptr) {
            TunedSticks(gamepad, intent.lStick, intent.rStick);
        }
    }
    if (g_mapOn.load(std::memory_order_relaxed)) {
        if (gamepad != nullptr) {
            ApplyGamepadMap(chan, gamepad, intent);
        }
    }
    return intent;
}

// Accelerometer for the requested motion, in KPAD's frame (rest: y = -1). Tilting clockwise lowers
// the right end and raises the left one, where the remote's pointer end is, so gravity shows up on
// the remote's long axis (KPAD z) as +sin(angle).
void ApplyMotion(Motion& motion, const Intent& intent, WiiRemoteInput::KpadSample& sample) {
    if (intent.shake) {
        motion.shakeFramesLeft = std::max(motion.shakeFramesLeft, kShakeFrames);
    }
    motion.tilt += (intent.tilt - motion.tilt) * kTiltFollow;
    if (std::fabs(motion.tilt) < 0.001f) {
        motion.tilt = 0.0f;
    }
    const float angle = motion.tilt * kMaxTiltRadians;
    sample.acc[0] = 0.0f;
    sample.acc[1] = -std::cos(angle);
    sample.acc[2] = std::sin(angle);
    if (motion.shakeFramesLeft > 0) {
        --motion.shakeFramesLeft;
        sample.acc[1] += (motion.shakePhase++ & 1u) != 0 ? kShakeSwingG : -kShakeSwingG;
    }
}

void AnnounceLocked(uint32_t chan, bool pad, uint32_t port) {
    if (g_announced[chan]) {
        return;
    }
    g_announced[chan] = true;
    const char* source = "keyboard";
    if (pad) {
        const s32 index = PADGetIndexForPort(port);
        SDL_Gamepad* gamepad = index >= 0 ? PADGetSDLGamepadForIndex(static_cast<u32>(index)) : nullptr;
        const char* name = gamepad != nullptr ? SDL_GetGamepadName(gamepad) : nullptr;
        source = name != nullptr ? name : g_keyboardOnAPort ? "keyboard (settings bindings)" : "controller";
    }
    RT_LOGF(RT_TAG_RUNTIME, "player %u: %s as a sideways Wii Remote\n", chan + 1, source);
}

} // namespace

void SetDpadSwitch(bool on) { g_dpadSwitch.store(on, std::memory_order_relaxed); }

void SetTouchState(uint32_t touchButtons, bool shake, float tilt) {
    g_touchButtons.store(touchButtons, std::memory_order_relaxed);
    g_touchButtonsSinceRead.fetch_or(touchButtons, std::memory_order_relaxed);
    PressLatch::NoteTouch(touchButtons);
    g_touchShake.store(shake, std::memory_order_relaxed);
    if (shake) {
        g_touchShakeSinceRead.store(true, std::memory_order_relaxed);
    }
    g_touchTilt.store(std::isfinite(tilt) ? tilt : 0.0f, std::memory_order_relaxed);
}

void SetTouchSticks(float leftX, float leftY, float rightX, float rightY) {
    g_touchSticks[0].store(leftX, std::memory_order_relaxed);
    g_touchSticks[1].store(leftY, std::memory_order_relaxed);
    g_touchSticks[2].store(rightX, std::memory_order_relaxed);
    g_touchSticks[3].store(rightY, std::memory_order_relaxed);
}

void SetGamepadMap(const char* map) {
    std::array<int, kMapCount> sources;
    sources.fill(-1);
    std::array<int, 2> sticks{0, 1};
    size_t found = 0;
    const std::string text = map != nullptr ? map : "";
    size_t start = 0;
    while (start < text.size()) {
        size_t end = text.find(',', start);
        if (end == std::string::npos) end = text.size();
        const std::string entry = text.substr(start, end - start);
        start = end + 1;
        const size_t eq = entry.find('=');
        if (eq == std::string::npos) {
            continue;
        }
        const auto trim = [](std::string s) {
            const size_t a = s.find_first_not_of(" \t");
            const size_t b = s.find_last_not_of(" \t");
            return a == std::string::npos ? std::string() : s.substr(a, b - a + 1);
        };
        const std::string key = trim(entry.substr(0, eq));
        const std::string value = trim(entry.substr(eq + 1));
        // Which gamepad stick plays each Classic stick (the PC Controls): leftstick, rightstick or none.
        if (key == "lstick" || key == "rstick") {
            sticks[key == "lstick" ? 0 : 1] = value == "leftstick" ? 0 : value == "rightstick" ? 1 : -1;
            continue;
        }
        for (size_t i = 0; i < kMapCount; ++i) {
            if (key != kMapButtons[i].name) {
                continue;
            }
            const SDL_GamepadButton button = SDL_GetGamepadButtonFromString(value.c_str());
            const SDL_GamepadAxis axis = SDL_GetGamepadAxisFromString(value.c_str());
            if (value.size() > 3 && value.compare(0, 3, "joy") == 0 &&
                value.find_first_not_of("0123456789", 3) == std::string::npos && value.size() <= 6) {
                sources[i] = kJoySource + std::stoi(value.substr(3));
            } else if (button != SDL_GAMEPAD_BUTTON_INVALID) {
                sources[i] = static_cast<int>(button);
            } else if (axis == SDL_GAMEPAD_AXIS_LEFT_TRIGGER || axis == SDL_GAMEPAD_AXIS_RIGHT_TRIGGER) {
                sources[i] = kAxisSource + static_cast<int>(axis);
            } else {
                break;
            }
            ++found;
            break;
        }
    }
    for (size_t i = 0; i < kMapCount; ++i) {
        g_map[i].store(sources[i], std::memory_order_relaxed);
    }
    g_stickSource[0].store(sticks[0], std::memory_order_relaxed);
    g_stickSource[1].store(sticks[1], std::memory_order_relaxed);
    UpdateTuningActive();
    const bool on = !text.empty();
    if (g_mapOn.exchange(on) != on || on) {
        static std::string s_last;
        static std::mutex s_logMutex;
        std::lock_guard<std::mutex> lock(s_logMutex);
        if (s_last != text) {
            s_last = text;
            if (on) {
                RT_LOGF(RT_TAG_RUNTIME, "gamepad buttons: %zu set by the player (%s)\n", found, text.c_str());
            } else {
                RT_LOGF(RT_TAG_RUNTIME, "gamepad buttons: default layout\n");
            }
        }
    }
}

bool Present(uint32_t chan) {
    if (chan >= PAD_MAX_CONTROLLERS) {
        return false;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    RefreshPadsLocked();
    const int port = PadPortForChannel(chan);
    return chan == 0 || (port >= 0 && g_pads[port].err == PAD_ERR_NONE) || (chan == 1 && Vpad2On());
}

bool Sample(uint32_t chan, WiiRemoteInput::KpadSample& sample) {
    if (chan >= PAD_MAX_CONTROLLERS) {
        return false;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    const int port = PadPortForChannel(chan);
    // The short presses first, then what is now: a press that comes between the two is in this sample or the next one.
    const bool blocked = InputBindings::InputBlocked();
    if (chan == 0) {
        PressLatch::TakeTouch(blocked);
        PressLatch::TakeKeys(blocked || Keybinds::Suppressed());
    }
    if (const s32 index = port >= 0 ? PADGetIndexForPort(static_cast<u32>(port)) : -1; index >= 0) {
        if (SDL_Gamepad* gamepad = PADGetSDLGamepadForIndex(static_cast<u32>(index))) {
            PressLatch::TakePad(SDL_GetGamepadID(gamepad), blocked);
        }
    }
    RefreshPadsLocked();
    const bool pad = port >= 0 && g_pads[port].err == PAD_ERR_NONE;
    if (chan != 0 && !pad && !(chan == 1 && Vpad2On())) {
        return false;
    }
    AnnounceLocked(chan, pad, static_cast<uint32_t>(std::max(port, 0)));
    Intent intent;
    static const bool s_configMap = [] {
        SetGamepadMap(RuntimeConfigFile::GamepadMap().c_str());
        LoadStickTuning();
        return true;
    }();
    (void)s_configMap;
    if (pad) {
        intent = PadIntent(static_cast<uint32_t>(port), g_pads[port]);
    }
    constexpr uint32_t kClArrows = kClUp | kClDown | kClLeft | kClRight;
    const bool dpadSwitches = DpadSwitches(chan);
    uint32_t padArrows = 0;  // a gamepad's
    const auto takeArrows = [&](Intent& from) { padArrows |= from.cl & kClArrows, from.cl &= ~kClArrows; };
    takeArrows(intent);
    const auto merge = [&intent](const Intent& other) {
        intent.cl |= other.cl;
        intent.shake = intent.shake || other.shake;
        if (other.tilt != 0.0f) {
            intent.tilt = other.tilt;
        }
        for (int axis = 0; axis < 2; ++axis) {
            if (other.lStick[axis] != 0.0f) intent.lStick[axis] = other.lStick[axis];
            if (other.rStick[axis] != 0.0f) intent.rStick[axis] = other.rStick[axis];
        }
        intent.triggerL = std::max(intent.triggerL, other.triggerL);
        intent.triggerR = std::max(intent.triggerR, other.triggerR);
    };
    if (chan == 0 && !g_keyboardOnAPort) {
        merge(KeyboardIntent());
    }
    if (chan == 0) {
        merge(TouchIntent());
        Intent automation = AutomationIntent();  // the test driver stands in for a gamepad
        takeArrows(automation);
        merge(automation);
        // Lock target: turns the camera toward the locked enemy while the player's right stick rests.
        UtageLockOnPlayerStick(intent.rStick[0]);  // a flick switches the locked enemy
        if (intent.rStick[0] == 0.0f) intent.rStick[0] = UtageLockOnStickX();
    }
    if (chan == 1 && Vpad2On()) {
        merge(AutomationIntent(1));
    }
    // A press belongs to the one that got it first, the game or the 固有奥義 switch, until it is let go: an arrow held
    // while the pause menu opens or closes does nothing on the other side.
    static uint32_t s_gameArrows[PAD_MAX_CONTROLLERS] = {}, s_rosterArrows[PAD_MAX_CONTROLLERS] = {};
    s_gameArrows[chan] &= padArrows;
    s_rosterArrows[chan] &= padArrows;
    (dpadSwitches ? s_rosterArrows : s_gameArrows)[chan] |= padArrows & ~(s_gameArrows[chan] | s_rosterArrows[chan]);
    intent.cl |= s_gameArrows[chan];
    uint32_t switchArrows = dpadSwitches ? s_rosterArrows[chan] : 0u;  // these switch the 固有奥義 instead of walking
    if (blocked) {
        intent = {};  // the settings overlay owns input; the remote stays connected at rest
        switchArrows = 0;
    }
    sample = {};
    ApplyMotion(g_motion[chan], intent, sample);
    // Basara only goes past its controller screen with an extension on the remote (WPADProbe type
    // 1 or 2), so the virtual remote always carries a Classic Controller. The remote's own buttons
    // follow it, for the code that still reads those.
    sample.hasClassic = true;
    intent.cl &= ~kClHome;  // Utage: the HOME Menu is an untranslated module (hbm.rso)
    if (switchArrows != 0) intent.cl &= ~kClArrows;
    sample.clHold = intent.cl | (switchArrows != 0 ? switchArrows | WiiRemoteInput::kClRosterSwitch : 0u);
    const auto wpad = [&](uint32_t cl, uint32_t button) {
        if (intent.cl & cl) sample.hold |= button;
    };
    wpad(kClUp, kScreenUp);
    wpad(kClDown, kScreenDown);
    wpad(kClLeft, kScreenLeft);
    wpad(kClRight, kScreenRight);
    wpad(kClA, kWpadTwo);
    wpad(kClB, kWpadOne);
    wpad(kClX, kWpadA);
    wpad(kClPlus, kWpadPlus);
    wpad(kClMinus, kWpadMinus);
    wpad(kClHome, kWpadHome);
    for (int axis = 0; axis < 2; ++axis) {
        sample.clLStick[axis] = intent.lStick[axis];
        sample.clRStick[axis] = intent.rStick[axis];
        sample.clLStickRaw[axis] = static_cast<int16_t>(intent.lStick[axis] * 511.0f);
        sample.clRStickRaw[axis] = static_cast<int16_t>(intent.rStick[axis] * 511.0f);
    }
    sample.clTriggerL = intent.triggerL;
    sample.clTriggerR = intent.triggerR;
    return true;
}

void SetTouchPlusPad(bool on) {
    if (g_touchPlusPad.exchange(on) != on) {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_announced[0] = g_announced[1] = false;  // say again who plays what
        RT_LOGF(RT_TAG_RUNTIME, "two players: %s\n", on ? "touch plays player 1, the first gamepad player 2" : "off");
    }
}

int PadPortFor(uint32_t chan) { return chan < PAD_MAX_CONTROLLERS ? PadPortForChannel(chan) : -1; }

void SetStickTuning(int stick, const StickTuning& tuning) {
    if (stick < 0 || stick > 1) return;
    {
        std::lock_guard<std::mutex> lock(g_tuningMutex);
        g_tuning[static_cast<size_t>(stick)] = tuning;
    }
    UpdateTuningActive();
}

StickTuning GetStickTuning(int stick) {
    std::lock_guard<std::mutex> lock(g_tuningMutex);
    return stick >= 0 && stick <= 1 ? g_tuning[static_cast<size_t>(stick)] : StickTuning{};
}

bool PreviewState(uint32_t chan, Preview& out) {
    out = {};
    if (chan >= PAD_MAX_CONTROLLERS) return false;
    std::lock_guard<std::mutex> lock(g_mutex);
    struct Looking {
        Looking() { PressLatch::Look(true); }
        ~Looking() { PressLatch::Look(false); }
    } looking;
    RefreshPadsLocked();
    const int port = PadPortForChannel(chan);
    const s32 index = port >= 0 ? PADGetIndexForPort(static_cast<u32>(port)) : -1;
    SDL_Gamepad* gamepad = index >= 0 ? PADGetSDLGamepadForIndex(static_cast<u32>(index)) : nullptr;
    Intent intent;
    if (gamepad != nullptr) {
        out.pad = true;
        // From SDL, not the PAD (which reads nothing while the menu holds the controls): the map or the PC layout.
        if (g_mapOn.load(std::memory_order_relaxed)) {
            ApplyGamepadMap(static_cast<uint32_t>(port), gamepad, intent);
        } else {
            ApplyGamepadMap(static_cast<uint32_t>(port), gamepad, intent, &kDefaultSources);
        }
        TunedSticks(gamepad, intent.lStick, intent.rStick);
    }
    if (chan == 0 && !g_keyboardOnAPort) {
        const Intent keys = KeyboardIntent();
        intent.cl |= keys.cl;
        for (int axis = 0; axis < 2; ++axis) {
            if (keys.lStick[axis] != 0.0f) intent.lStick[axis] = keys.lStick[axis];
            if (keys.rStick[axis] != 0.0f) intent.rStick[axis] = keys.rStick[axis];
        }
        intent.triggerL = std::max(intent.triggerL, keys.triggerL);
        intent.triggerR = std::max(intent.triggerR, keys.triggerR);
    }
    out.cl = intent.cl;
    for (int axis = 0; axis < 2; ++axis) {
        out.lStick[axis] = intent.lStick[axis];
        out.rStick[axis] = intent.rStick[axis];
    }
    out.triggerL = intent.triggerL;
    out.triggerR = intent.triggerR;
    return out.pad || chan == 0;
}

} // namespace VirtualRemote
