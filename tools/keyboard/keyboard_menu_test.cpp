// What the arrow keys and Enter mean (runtime/include/keyboard_menu.h). Run by native_test.sh.
#include "keyboard_menu.h"

#include <cstdio>
#include <string>
#include <vector>

using namespace KeyboardMenu;

namespace {
int g_all = 0, g_bad = 0;

struct Step { Place place; const char* held; };  // held: u d l r, E

// One word a step: U D L R the camera, u d l r the arrows, S START, o confirm.
void Is(const std::string& want, const std::vector<Step>& steps, const char* what) {
    Keys keys;
    std::string got;
    for (const Step& step : steps) {
        const std::string held = step.held;
        const bool camera[4] = {held.find('u') != held.npos, held.find('d') != held.npos, held.find('l') != held.npos, held.find('r') != held.npos};
        const Meaning m = keys.See(step.place, camera, held.find('E') != held.npos);
        std::string word;
        for (int i = 0; i < 4; ++i) {
            if (m.camera[i]) word += "UDLR"[i];
            if (m.arrows[i]) word += "udlr"[i];
        }
        if (m.start) word += 'S';
        if (m.confirm) word += 'o';
        got += (got.empty() ? "" : " ") + (word.empty() ? std::string("-") : word);
    }
    ++g_all;
    if (want != got) ++g_bad;
    std::printf("%s %s%s\n", want == got ? "ok  " : "FAIL", what, want == got ? "" : (": " + got + ", wanted " + want).c_str());
}
} // namespace

int main() {
    Is("L L R -", {{kBattle, "l"}, {kBattle, "l"}, {kBattle, "r"}, {kBattle, ""}}, "a battle: the camera");
    Is("d - d", {{kElsewhere, "d"}, {kElsewhere, ""}, {kElsewhere, "d"}}, "a menu: the arrows");
    Is("UR", {{kBattle, "ur"}}, "two at once");
    Is("S - So - So", {{kBattle, "E"}, {kBattle, ""}, {kElsewhere, "E"}, {kElsewhere, ""}, {kElsewhere, "E"}}, "Enter: START in a battle, both elsewhere");
    Is("S S S - o", {{kBattle, "E"}, {kPaused, "E"}, {kPaused, "E"}, {kPaused, ""}, {kPaused, "E"}}, "Enter opens the pause menu, held on it chooses nothing; the next press does");
    Is("o o - S", {{kPaused, "E"}, {kBattle, "E"}, {kBattle, ""}, {kBattle, "E"}}, "Enter on 'go on': the battle runs, held on it doesn't open the menu again");
    Is("L L - l", {{kBattle, "l"}, {kPaused, "l"}, {kPaused, ""}, {kPaused, "l"}}, "an arrow held for the camera doesn't run through the menu");
    Is("r Ur Ur", {{kPaused, "r"}, {kBattle, "ru"}, {kBattle, "ru"}}, "each key by itself");
    // The place, by the values of the running game (runs hk1 and hk2, 27 Dec 2026, split screen).
    const struct { Place want; bool camera; unsigned phase; const char* what; } read[] = {
        {kElsewhere, false, 0, "select page, preparation, equipment, shop"},
        {kElsewhere, false, 1, "a battle loads"},
        {kBattle, true, 1, "a battle, playing"},
        {kPaused, true, 2, "the pause menu of either player"},
        {kPaused, true, 5, "won, the last moment"},
        {kElsewhere, false, 5, "the result pages, and the menus after them"},
        {kElsewhere, false, 2, "a menu after a battle left through its pause menu, should the phase stay there (not read)"},
    };
    for (const auto& r : read) {
        ++g_all;
        const bool good = PlaceOf(r.camera, r.phase, false) == r.want;
        if (!good) ++g_bad;
        std::printf("%s %s\n", good ? "ok  " : "FAIL", r.what);
    }
    std::printf("%d of %d right\n", g_all - g_bad, g_all);
    return g_bad == 0 ? 0 : 1;
}
