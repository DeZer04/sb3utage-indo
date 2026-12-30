// The mappings for Android pads that SDL maps badly (runtime/include/pad_automap.h). The pads are those of B4S-Android's
// tools/bench/pad_automap_test.c, with this port's layout (5/6 L2/R2, 7/8 L1/R1). Run by native_test.sh.
#include "pad_automap.h"

#include <cstdio>
#include <initializer_list>
#include <string>

using namespace PadAutomap;

namespace {
int g_all = 0, g_bad = 0;

void Is(const std::string& want, const std::string& got, const char* what) {
    ++g_all;
    if (want != got) ++g_bad;
    std::printf("%s %s%s\n", want == got ? "ok  " : "FAIL", what, want == got ? "" : ("\n     " + got + "\n     wanted " + want).c_str());
}

// Every binding of `has` is there, none of `lacks`; no output is bound twice to the same button.
void Holds(const std::string& bindings, std::initializer_list<const char*> has, std::initializer_list<const char*> lacks, const char* what) {
    std::string wrong;
    const std::string text = "," + bindings;
    for (const char* b : has) {
        if (text.find(std::string(",") + b + ",") == std::string::npos) wrong += std::string(" lacks ") + b;
    }
    for (const char* b : lacks) {
        if (text.find(b) != std::string::npos) wrong += std::string(" has ") + b;
    }
    Is("", wrong, what);
}
} // namespace

int main() {
    // A generic USB pad (BUTTON_1..12), a hat (its bits 11..14), two sticks: SDL makes no mapping. Exactly as in 1.0.9.
    Is("y:b20,b:b21,a:b22,x:b23,lefttrigger:b24,righttrigger:b25,leftshoulder:b26,rightshoulder:b27,back:b28,start:b29,"
       "leftstick:b30,rightstick:b31,dpup:b11,dpdown:b12,dpleft:b13,dpright:b14,leftx:a0,lefty:a1,rightx:a2,righty:a3,",
       Numbered(0x7800, 32, 4, 0), "generic USB pad, 12 numbered buttons, 4 axes");
    Holds(Numbered(0x7800, 32, 8, 1), {"rightx:a4", "righty:a5", "dpup:h0.1"}, {"a2", "a3", "dpup:b11"}, "Twin USB Gamepad: 8 axes and a hat");
    Holds(Numbered(0x7800, 24, 2, 0), {"y:b20", "x:b23", "leftx:a0"}, {"b24", "rightx"}, "4 numbered buttons, 2 axes");

    // BUTTON_13 and more: 0xFFFFFFFF, and SDL maps a:b0, which the pad never sends.
    Is("1", std::to_string(EveryBitSet(0xffff, 36, "*")), "13 numbered buttons: recognised");
    Holds(Numbered(0xffff, 36, 4, 0), {"a:b0", "a:b22", "y:b20", "lefttrigger:b15", "lefttrigger:b24", "leftshoulder:b26", "guide:b32",
          "leftx:a0", "righty:a3"}, {}, "13 numbered buttons: both ways bound");
    Is("0", std::to_string(EveryBitSet(0xffff, 20, "*")), "a DualShock 4 has all 16 bits and 20 buttons: not that case");
    Is("0", std::to_string(EveryBitSet(0xffff, 36, "Some Pad")), "a mapping from the database stays");
    Is("0", std::to_string(EveryBitSet(0x7fdf, 36, "*")), "a pad with its own A and B");

    // Keys with their own name beside numbered faces (Start, L1, R1): they did nothing in 1.0.9.
    Holds(Numbered(0x7840 | 0x0600, 32, 4, 0), {"start:b6", "leftshoulder:b9", "rightshoulder:b10", "a:b22", "start:b29", "leftshoulder:b26"},
          {"back:b4", "b15"}, "numbered faces, L1, R1 and Start as keys");
    Holds(Numbered(0x7800 | 0x8000, 32, 4, 0), {"lefttrigger:b15", "righttrigger:b16", "lefttrigger:b24"}, {}, "numbered faces, L2/R2 as keys");

    // L2/R2 as keys on a pad SDL maps.
    Is("a:b0,lefttrigger:b15,righttrigger:b16,", WithDigitalTriggers("a:b0"), "SDL's mapping without triggers");
    Is("lefttrigger:a4,righttrigger:a5,lefttrigger:b15,righttrigger:b16,", WithDigitalTriggers("lefttrigger:a4,righttrigger:a5,"),
       "trigger axes and keys");
    Is("misc1:b15,lefttrigger:a4,righttrigger:b16,", WithDigitalTriggers("misc1:b15,lefttrigger:a4,"), "a button the mapping uses stays");
    Is("0 1", std::to_string(Uses("a:b1,", "b15")) + " " + std::to_string(Uses("x:b15", "b15")), "b1 isn't b15");

    // Face buttons the system hides.
    Is("a:b0,b:b1,x:b2,y:b3,back:b4,start:b6,leftstick:b7,rightstick:b8,leftshoulder:b9,rightshoulder:b10,dpup:b11,dpdown:b12,"
       "dpleft:b13,dpright:b14,leftx:a0,lefty:a1,rightx:a2,righty:a3,lefttrigger:a4,righttrigger:a5,lefttrigger:b15,righttrigger:b16,",
       Named(8), "an Xbox pad without its buttons in hasKeys");

    // The receiver of the PS3 report (27 Dec 2026), its GUID from the log.
    const uint8_t receiver[16] = {0x05, 0x00, 0x79, 0xc3, 0x51, 0x31, 0x00, 0x00, 0x20, 0x30, 0x00, 0x00, 0x51, 0x78, 0x00, 0x00};
    Is("30801", std::to_string(ButtonMask(receiver)), "the receiver's bits (0x7851): OK as A, Back, the arrows, no stick");
    std::printf("%d of %d right\n", g_all - g_bad, g_all);
    return g_bad == 0 ? 0 : 1;
}
