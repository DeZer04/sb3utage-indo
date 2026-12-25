#include "trigger_pull.h"

#include <initializer_list>
#include <iostream>

namespace {
int g_failed = 0;

void Check(const char* what, int got, int want) {
    if (got != want) {
        std::cerr << what << ": " << got << ", expected " << want << '\n';
        ++g_failed;
    }
}

struct Read {
    int axis;
    bool key;
};

// How often a new press starts over these reads; `end` gets whether it is down after the last one.
int Presses(std::initializer_list<Read> reads, TriggerKey& key, bool& end) {
    TriggerPull pull;
    int presses = 0;
    for (const Read& read : reads) {
        const bool before = pull.down;
        if (pull.Update(key.Level(read.axis, read.key)) && !before) ++presses;
    }
    end = pull.down;
    return presses;
}
} // namespace

int main() {
    bool end = false;
    {
        TriggerKey key;
        Check("held about half-way", Presses({{130, true}, {126, true}, {129, true}, {120, true}, {131, true}, {97, true},
                                             {128, true}}, key, end), 1);
        Check("held about half-way, at the end", end, 1);
        Check("let go and pulled again", Presses({{200, true}, {95, true}, {127, true}, {128, true}, {0, false}}, key, end), 2);
        Check("let go", end, 0);
        Check("a light touch once the axis is known", Presses({{0, true}, {20, true}, {90, true}, {0, true}}, key, end), 0);
    }
    {
        TriggerKey key;
        Check("first pull, the key before the axis", Presses({{0, true}, {20, true}, {110, true}, {255, true}, {255, true}},
                                                            key, end), 1);
        Check("second pull, the key before the axis", Presses({{0, true}, {20, true}, {255, true}, {60, true}, {0, true},
                                                             {0, false}}, key, end), 1);
        Check("second pull, let go", end, 0);
    }
    {
        TriggerKey key;
        Check("plain button, axis at rest", Presses({{0, false}, {0, true}, {0, true}, {0, false}, {0, true}}, key, end), 2);
        Check("plain button, axis not quite at rest", Presses({{2, false}, {2, true}, {3, true}, {1, false}}, key, end), 1);
        Check("plain button, let go", end, 0);
    }
    if (g_failed == 0) std::cout << "trigger_pull_tests: ok\n";
    return g_failed == 0 ? 0 : 1;
}
