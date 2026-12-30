// The battle's main view comes back when an event scene lost its camera (utage_view_guard.cpp).
#pragma once

#include <cstdint>

namespace UtageViewGuard {

// Once a frame at its head (UtageLockOnUpdate, game thread). liveCamera: the player's camera as the unit system lists
// it now, 0 outside a battle.
void Update(uint32_t liveCamera);

}  // namespace UtageViewGuard
