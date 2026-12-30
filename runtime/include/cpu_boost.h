#pragma once

#include <cstdint>

// Android: keeps the game thread on the phone's fastest CPU cores and tells the system how long each
// frame's work took (ADPF performance hint), so the governor raises clocks before frames run late.
// Elsewhere these do nothing.
namespace CpuBoost {

// Called on the game thread once per presented frame with the frame's work, idle waits excluded.
// thirtyFps: the scene draws 30 pictures a second, so the system may take longer for each (less heat).
// The first call sets up the thread (affinity, hint session); BASARA_CPU_BOOST=0 turns both off.
void ReportFrameWork(uint64_t workNanos, bool thirtyFps);

// Sustained Performance while playing: false lets every thread run anywhere and closes the hint
// session; true pins and hints again. Applied on the game thread at its next frame.
void SetEnabled(bool enabled);

// The phone leaves the app only its little cores and the game comes late on them, now or less than a minute ago: at most
// 30 pictures a second (basara_frameskip.cpp) and 80 % of the resolution (display_settings.cpp) until it is over. Lower
// values of the player's own stay, his settings are never written, and never in a session with others (DetClock). Any
// thread. BASARA_LITTLE_CORES=0 leaves the rule out; =S:N pretends the case from second S for N seconds (a PC too).
bool LittleCoresHold();
// Whether the phone was found so since the last call (the real case, never the pretended one): for the heat guard, which
// remembers such a phone (heat_guard.h).
bool TakeLittleCoresSeen();

} // namespace CpuBoost
