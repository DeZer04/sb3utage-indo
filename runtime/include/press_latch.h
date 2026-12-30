#pragma once

#include <cstdint>

// Short presses between two of the game's reads. The game reads its pads once a picture (KPADRead from a single place, 0x807EB764)
// and looks at one state, so a press that began and ended between two pictures never reached it: at 20 pictures a second one tap of
// 40 ms in five, at 15 two in five. Touch kept such a press for the next read already, but not in a room: there the input is taken
// at every retrace, two for a picture of a 2-player battle, and a late phone runs both one right after the other, so that the
// second replaced what the first had caught.
// Every source notes its changes here when they happen (touch: the UI thread; gamepads and keys: an SDL event watch):
//  - a press that is over before the game's read is shown down for one read, and up in the next;
//  - a button let go and pressed again between two reads is shown up for one read. Under kGapNs it is not: a worn contact or a thumb
//    on a button's edge must not end a charge.
// Anything longer than a read is as before, and what the source says now is what counts: a change nobody noted costs nothing.
// Only this device's own input, before a session sends it: packets, recordings and the other device know nothing of it.
// BASARA_PRESS_LATCH=0 (env.txt): as before, but counted. This file is the rule alone (tools/press_latch tests it), press_latch.cpp
// the rest.
namespace PressLatch {

constexpr int64_t kGapNs = 20'000'000;

struct Button {
    bool now = false;      // what the source said last
    bool shown = false;    // what the last sample said
    uint8_t waiting = 0;   // changes from `shown` to `now` that no sample has shown: 0, 1 or 2
    uint8_t age = 255;     // samples since `shown` changed
    bool counted = false;  // this change is in the count of those kept
    int64_t upAt = 0;

    // tapsOnly (analog triggers): no new press while one is shown. Some pads report one pull twice, by its key and by its axis.
    void Note(bool down, int64_t ns, bool tapsOnly = false) {
        if (down == now) return;
        now = down;
        if (down && waiting != 0 && (ns - upAt < kGapNs || (tapsOnly && shown))) {
            --waiting;  // the gap was none
            return;
        }
        if (!down) upAt = ns;
        if (++waiting > 2) waiting = 1;  // more than one read can show: the newest state, without the tap before it
    }

    // The next sample; a change stays for `hold` of them. True when this one shows a change that is over by now.
    bool Take(int hold) {
        if (age < 255) ++age;
        if (waiting != 0 && age >= hold) {
            shown = !shown;
            --waiting;
            age = 0;
            counted = false;
        }
        if (shown == now || !Forced(hold) || counted) return false;
        counted = true;
        return true;
    }

    // This sample shows `shown` whatever the source says now.
    bool Forced(int hold) const { return waiting != 0 || age < hold; }

    // Nothing is waiting: a menu has the input, or the game stood still.
    void Forget() {
        shown = now;
        waiting = 0;
        age = 255;
    }
    bool Busy() const { return waiting != 0 || age < 8; }
};

// How many samples one read of the game takes: 1 alone (each read samples), in a session the retraces of a picture.
class ReadPace {
public:
    void Latched() { ++latches_; }
    void GameRead() {
        if (latches_ >= 1 && latches_ <= kMost) {  // not after a loading screen
            hold_ = latches_ > last_ ? latches_ : last_;
            last_ = latches_;
        }
        latches_ = 0;
    }
    int hold() const { return hold_; }

private:
    static constexpr int kMost = 4;
    int latches_ = 0, last_ = 1, hold_ = 1;
};

// press_latch.cpp. Notes come from any thread, everything else from the game's (VirtualRemote::Sample, WiiRemoteInput). Gamepads by
// their SDL_JoystickID, not by port: a pad may change its port with the very press that is to be kept.
void NoteTouch(uint32_t buttons);
// The next sample of a source, before its state is read. blocked: a menu has the input, nothing is kept for later.
void TakeTouch(bool blocked);
void TakeKeys(bool blocked);
void TakePad(uint32_t joystick, bool blocked);
// What this sample shows, from what the source says now. sinceRead: the touch buttons pressed since the last sample (the code
// before, used with BASARA_PRESS_LATCH=0).
uint32_t Touch(uint32_t now, uint32_t sinceRead);
bool Key(int scancode, bool now);
bool PadButton(uint32_t joystick, int button, bool now);  // SDL_GamepadButton
int PadTrigger(uint32_t joystick, int axis, int level);   // SDL_GamepadAxis, 0..255
bool JoyButton(uint32_t joystick, int button, bool now);  // a raw joystick button
// The settings' test view looks without taking (VirtualRemote::PreviewState): the getters say what is now.
void Look(bool on);
// In a session: the input was taken for a retrace (FrameInput::Latch); the game read its pads (KPADRead of player 1).
void Latched();
void GameRead();

}  // namespace PressLatch
