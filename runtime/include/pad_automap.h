#pragma once

// The gamepad mappings this port gives Android pads that SDL maps badly or not at all (controller_mapping_wizard.cpp asks; pure,
// tools/gamepad/pad_automap_test.cpp). The cases are those of our other port, B4S-Android (runtime/pcport/pad_automap.h, 2026-12-10).
//
// SDL's Android joystick numbers a pad's buttons by their key codes: 0 A, 1 B, 2 X, 3 Y, 4 BACK/SELECT, 5 MODE, 6 START/MENU,
// 7 THUMBL, 8 THUMBR, 9 L1, 10 R1, 11..14 the D-pad (a hat too), 15 L2, 16 R2, 20..35 BUTTON_1..16. The GUID keeps the low 16 bits.

#include <array>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>

namespace PadAutomap {

// The first 16 bits of the button mask, which SDL's Android joystick keeps in bytes 12 and 13 of the GUID.
inline unsigned ButtonMask(const uint8_t guid[16]) { return static_cast<unsigned>(guid[12]) | static_cast<unsigned>(guid[13]) << 8; }

// Some output of `bindings` is bound to `input` ("b15").
inline bool Uses(std::string_view bindings, std::string_view input) {
    for (size_t at = bindings.find(input); at != std::string_view::npos; at = bindings.find(input, at + 1)) {
        const size_t end = at + input.size();
        if (at > 0 && bindings[at - 1] == ':' && (end == bindings.size() || bindings[end] == ',')) return true;
    }
    return false;
}

// The L2/R2 key codes are buttons 15 and 16, which SDL's own mapping leaves out: it takes the triggers from axes only, so on a pad
// whose L2/R2 are plain buttons they did nothing in the game though Gamepad Buttons offered them. A second binding beside an axis
// is fine (SDL reads the trigger from whichever is non-zero); a mapping that already uses the button keeps it.
inline std::string WithDigitalTriggers(std::string bindings) {
    if (!bindings.empty() && bindings.back() != ',') bindings += ',';
    if (!Uses(bindings, "b15")) bindings += "lefttrigger:b15,";
    if (!Uses(bindings, "b16")) bindings += "righttrigger:b16,";
    return bindings;
}

// A pad with BUTTON_13..16: SDLControllerManager.getButtonMask runs out of bits and gives 0xFFFFFFFF, so SDL makes up a mapping to
// A, B, X, Y (0..3), which such a pad never sends. `name` is the existing mapping's, "*" for one SDL made up.
inline bool EveryBitSet(unsigned mask, int buttons, std::string_view name) {
    return mask == 0xffff && buttons >= 36 && name == "*";
}

// The bindings for a pad whose face buttons Android only knows by number, in the usual DirectInput PS order: 1 triangle, 2 circle,
// 3 cross, 4 square, 5/6 L2/R2, 7/8 L1/R1, 9 select, 10 start, 11/12 L3/R3, 13 home. Keys with a name of their own that the pad has
// beside them (Start, L1...) are bound as well: SDL takes an output from any of its bindings.
inline std::string Numbered(unsigned mask, int buttons, int axes, int hats) {
    static constexpr std::array<std::pair<const char*, int>, 13> kNumbered = {{
        {"y", 20}, {"b", 21}, {"a", 22}, {"x", 23}, {"lefttrigger", 24}, {"righttrigger", 25},
        {"leftshoulder", 26}, {"rightshoulder", 27}, {"back", 28}, {"start", 29},
        {"leftstick", 30}, {"rightstick", 31}, {"guide", 32},
    }};
    static constexpr std::array<const char*, 11> kNamed = {"a", "b", "x", "y", "back", "guide", "start", "leftstick",
                                                           "rightstick", "leftshoulder", "rightshoulder"};
    std::string bindings;
    const auto add = [&bindings](const char* output, int button) {
        bindings += std::string(output) + ":b" + std::to_string(button) + ",";
    };
    for (const auto& [output, button] : kNumbered) {
        if (button < buttons) add(output, button);
    }
    for (int i = 0; i < static_cast<int>(kNamed.size()); ++i) {
        if ((mask & 1u << i) != 0) add(kNamed[static_cast<size_t>(i)], i);
    }
    if ((mask & 0x8000u) != 0) {
        add("lefttrigger", 15);
        add("righttrigger", 16);
    }
    // SDL's Android joystick lists AXIS_HAT_X/Y as a hat, and the axes sorted X, Y, RX, RY, Z, RZ, then the rest
    // (SDLControllerManager RangeComparator). These PS-style DirectInput pads put the right stick on Z/RZ: a2/a3 with four axes,
    // a4/a5 when RX/RY are there too. The vc46 guess of a2/a3 on an eight-axis "Twin USB Gamepad" left the right stick dead and
    // the d-pad (a hat) unmapped.
    bindings += hats > 0 ? "dpup:h0.1,dpright:h0.2,dpdown:h0.4,dpleft:h0.8," : "dpup:b11,dpdown:b12,dpleft:b13,dpright:b14,";
    if (axes >= 2) bindings += "leftx:a0,lefty:a1,";
    if (axes >= 6) bindings += "rightx:a4,righty:a5,";
    else if (axes >= 4) bindings += "rightx:a2,righty:a3,";
    return bindings;
}

// SDL's usual Android layout, for a pad with a stick whose face buttons the system doesn't report.
inline std::string Named(int axes) {
    std::string bindings = "a:b0,b:b1,x:b2,y:b3,back:b4,start:b6,leftstick:b7,rightstick:b8,leftshoulder:b9,"
                           "rightshoulder:b10,dpup:b11,dpdown:b12,dpleft:b13,dpright:b14,leftx:a0,lefty:a1,";
    if (axes >= 4) bindings += "rightx:a2,righty:a3,";
    if (axes >= 6) bindings += "lefttrigger:a4,righttrigger:a5,";
    return WithDigitalTriggers(bindings);
}

} // namespace PadAutomap
