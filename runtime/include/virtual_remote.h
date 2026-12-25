#pragma once

#include "wii_remote_input.h"

#include <cstdint>

// Basara plays on a Classic Controller, so a keyboard, an ordinary gamepad or the touch overlay has
// to become one. Every port with no real Wii Remote but with an aurora PAD source (an SDL gamepad,
// or the keyboard when it is switched on for that port in the settings overlay) is presented to the
// game as a Wii Remote with a Classic Controller attached. aurora's PADRead supplies the state, which
// picks up the user's button remapping. Port 1 also always has a built-in keyboard layout, so the
// game is playable without any setup:
//
//   arrows        D-pad                       W A S D          left stick
//   X / Space     A                           I J K L          right stick
//   Z / L Shift   B                           Q / E            L / R
//   V             X                           1 / 3            ZL / ZR
//   C / L Ctrl    Y                           Enter / Esc      +
//   H             Home                        - / Tab          -
//
// Gamepads follow the Classic Controller by position, as in Dolphin's Classic layout: A east, B south,
// X north, Y west, triggers L and R, shoulders ZL and ZR, Start +, Back -, Guide Home, both sticks.

namespace VirtualRemote {

// True when `chan` should report a connected Wii Remote driven by a keyboard or gamepad.
bool Present(uint32_t chan);
// Fills one frame of the virtual remote on `chan`; false when Present(chan) is false.
bool Sample(uint32_t chan, WiiRemoteInput::KpadSample& sample);

// On-screen Classic Controller and phone motion for player 1 (the Android app's overlay, through
// JNI). tilt is -1 (counter-clockwise) .. 1 (clockwise). The bits match TouchControlsView.
enum TouchButton : uint32_t {
    kTouchLeft = 0x0001, kTouchRight = 0x0002, kTouchUp = 0x0004, kTouchDown = 0x0008,
    kTouchB = 0x0010, kTouchA = 0x0020, kTouchX = 0x0040, kTouchPlus = 0x0080, kTouchMinus = 0x0100,
    kTouchY = 0x0200, kTouchL = 0x0400, kTouchR = 0x0800, kTouchZL = 0x1000, kTouchZR = 0x2000,
    kTouchHome = 0x4000,
};
void SetTouchState(uint32_t touchButtons, bool shake, float tilt);
// The on-screen sticks, -1..1 with +y up.
void SetTouchSticks(float leftX, float leftY, float rightX, float rightY);

// The player's gamepad buttons (Android Settings > Controls > Gamepad Buttons, Config.toml [input]
// gamepad_map): "a=b,b=a,zl=leftshoulder,l=lefttrigger,..." gives each Classic button (a b x y l r zl
// zr plus minus home up down left right) one SDL gamepad button or trigger by its SDL name. A button
// left out is not on the gamepad. Empty: the Dolphin layout above, through aurora's PAD remapping.
// Applies to every gamepad; the sticks stay as they are. May be called from any thread.
void SetGamepadMap(const char* map);

// The sticks (Config.toml [input] left_stick_* / right_stick_*, the PC menu's and the launcher's Controls):
// deadzone 0-90 % of the way out (-1: the PAD's own, about 24 %), sensitivity 25-300 %, each axis turned around.
// Which gamepad stick plays each Classic stick is gamepad_map's lstick= / rstick= (leftstick, rightstick, none).
// With all of it as it comes, the sticks are the PAD's; otherwise they are read from SDL. Any thread.
struct StickTuning {
    int deadzone = -1;
    int sensitivity = 100;
    bool invertX = false;
    bool invertY = false;
};
void SetStickTuning(int stick, const StickTuning& tuning);  // stick 0 the left, 1 the right (camera)
StickTuning GetStickTuning(int stick);

// The PC menu's test view: what player `chan`'s virtual remote reads now from its gamepad (straight from SDL,
// through the player's map, also while the menu holds the game's controls) and from the keyboard: WPAD_CL_BUTTON_*
// bits, sticks -1..1 with +y up, triggers 0-255.
struct Preview {
    uint32_t cl = 0;
    float lStick[2] = {};
    float rStick[2] = {};
    uint8_t triggerL = 0;
    uint8_t triggerR = 0;
    bool pad = false;
};
bool PreviewState(uint32_t chan, Preview& out);

// Two players on one phone (Settings > Controls > Two Players (Touch + Gamepad)): the touch controls
// play player 1 alone and the first gamepad plays player 2. Off: a gamepad plays player 1 with them.
void SetTouchPlusPad(bool on);
// Switch 固有奥義 with the D-Pad: a gamepad's D-pad switches it in a roster character's battles and does not walk there.
void SetDpadSwitch(bool on);
// The PAD port whose gamepad plays `chan`, or -1 when only touch does.
int PadPortFor(uint32_t chan);

} // namespace VirtualRemote
