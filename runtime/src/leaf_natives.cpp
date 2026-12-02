#include "abi_bridge.h"

#include <cstdlib>

// The switch for the guard-free typed natives (leaf_natives.h), read at the first such call:
// BASARA_LEAF_NATIVES=0 sends them through the registry and its guards, as before 1.0.8.
bool GuardFreeNativesInit() noexcept {
    const char* v = std::getenv("BASARA_LEAF_NATIVES");
    const bool on = !(v != nullptr && v[0] == '0');
    if (g_guardFreeNatives.exchange(on ? 1 : 0, std::memory_order_relaxed) < 0) {
        RT_LOGF(RT_TAG_RUNTIME, "leaf natives: %s\n", on ? "on" : "off (BASARA_LEAF_NATIVES=0)");
    }
    return on;
}
