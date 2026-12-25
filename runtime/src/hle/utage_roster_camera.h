// The skill cameras of the roster characters (utage_roster.cpp, MoveCamera yaw / x / z), read by the battle camera's getView
// (utage_topcam.cpp): a cue turns the game's own camera; here the view is on its way there, or around a shifted target.
#pragma once

#include <cstdint>

// The view of `camera` this frame, from the game's own eye and target (changed in place); false: the game's view.
// `paused`: the game stands still, so a turn on its way waits too.
bool UtageRosterCameraView(uint32_t camera, bool paused, float eye[3], float target[3]);
