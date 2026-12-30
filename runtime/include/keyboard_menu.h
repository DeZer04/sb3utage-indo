#pragma once

// What the camera keys and the START key of a keyboard mean on a phone: in a battle the camera and START, in a menu the arrows
// that choose and the button that confirms. The camera keys are the arrow keys there, and Enter is START: a player who has just
// plugged in a keyboard tries exactly these two in a menu. (On a PC the arrows are the D-pad.) The rule alone, without SDL or the
// game: tools/keyboard/keyboard_menu_test.cpp. virtual_remote.cpp asks it at every read.

namespace KeyboardMenu {

// Where the game is (UtageKeyPlace, hle/basara_frameskip.cpp).
enum Place : int {
    kBattle,     // a battle runs
    kPaused,     // its pause menu, or what follows the fight (retry, give up)
    kElsewhere,  // every other screen, films and scenes too
};

// `playerCamera`: a battle's camera (uPlCamera) is alive; `phase`: sMediator +0x19C, 0 a battle begins, 1 it runs, 2 its pause menu,
// 3 to 8 what follows the fight; `stopped`: the other stop, in the words of sMain. The camera comes first: the phase stays as it was
// when a battle ends (5 in the result pages and in every menu after them), and the camera lives on in the pause menu. All of it
// read from the running game on 27 Dec 2026 (keyboard_menu_test.cpp).
constexpr Place PlaceOf(bool playerCamera, unsigned phase, bool stopped) {
    return !playerCamera ? kElsewhere : phase > 1u || stopped ? kPaused : kBattle;
}

struct Meaning {
    bool camera[4] = {};  // up, down, left, right
    bool arrows[4] = {};
    bool start = false;
    bool confirm = false;
};

// A key keeps the meaning it had when it went down until it is let go: Enter opens the pause menu and is still held when the menu
// is there, where it would choose the first line at once; an arrow held for the camera would run through the menu.
class Keys {
public:
    Meaning See(Place place, const bool camera[4], bool start) {
        Meaning now;
        for (int i = 0; i < 4; ++i) {
            if (!camera[i]) camera_[i] = kUp;
            else if (camera_[i] == kUp) camera_[i] = place == kBattle ? kFirst : kSecond;
            now.camera[i] = camera_[i] == kFirst;
            now.arrows[i] = camera_[i] == kSecond;
        }
        if (!start) start_ = kUp;
        else if (start_ == kUp) start_ = place == kBattle ? kFirst : place == kPaused ? kSecond : kBoth;
        now.start = start_ == kFirst || start_ == kBoth;  // elsewhere both: a film is skipped by START, a menu wants the other
        now.confirm = start_ == kSecond || start_ == kBoth;
        return now;
    }

private:
    enum State : unsigned char { kUp, kFirst, kSecond, kBoth };
    State camera_[4] = {};
    State start_ = kUp;
};

} // namespace KeyboardMenu
