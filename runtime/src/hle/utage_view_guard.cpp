// A battle with a black world and the HUD on it: the game's own views are off.
// An event scene keeps the cameras of the 8 views (sMediator +0xF8, 8 bytes each), takes them away and switches the
// views off (0x800EBBB4, with the scene flag +0xE8); its end gives back what it kept (0x800F0CE0). A mission that ends
// while a scene runs leaves the flag on: the next mission's opening scene then counts as one already running, keeps
// nothing, and at its end nothing comes back. View 0 stays without a camera, the game sends no world at all. Seen on
// the PC (27 December), each time after our test driver had written "won" into a running scene; no player has reported
// it. This is a net for the ways to it that nobody has ruled out.
// Here the view gets the player's camera and its "on" back, as the game sets them (0x80017258: the setter 0x800C6F9C
// writes +0x34 and +0x40). Only in a running battle of one player with no scene, after kFrames frames in that state,
// which a normal battle never shows, and only a camera that is alive: the mediator's pointer is cleared by its own
// update (0x800E9E90), which may stand still while a battle loads, so the unit system has to list the same one.
// It writes the game's memory, so not with others and not in a replay. BASARA_VIEW_GUARD=0 turns it off.

#include "utage_view_guard.h"

#include "det_clock.h"
#include "memory.h"
#include "runtime_log.h"

#include <cstdint>
#include <cstdlib>

bool UtageSplitScreen();  // basara_frameskip.cpp

namespace UtageViewGuard {
namespace {

constexpr uint32_t kMediatorPtr = 0x808F3498u, kCameraPtr = 0x808F3FB0u;
constexpr uint32_t kSceneFlag = 0xE8u, kPhase = 0x19Cu, kPlayerCamera = 0x2DCu;  // sMediator
constexpr uint32_t kViewCamera = 0x34u, kViewOn = 0x40u;                         // sBasaraCamera, view 0
constexpr uint32_t kPhaseBattle = 1u;
constexpr int kFrames = 20;

bool Enabled() {
    static const bool s_on = [] {
        const char* env = std::getenv("BASARA_VIEW_GUARD");
        return env == nullptr || env[0] != '0';
    }();
    return s_on;
}

}  // namespace

void Update(uint32_t liveCamera) {
    static int s_frames = 0;
    uint32_t mediator = 0, views = 0, camera = 0, player = 0, phase = 0;
    const bool lost = liveCamera != 0 && Enabled() && !DetClock::Enabled() && !UtageSplitScreen() &&
                      Memory::TryRead32(kMediatorPtr, mediator) && mediator != 0 &&
                      Memory::TryRead32(kCameraPtr, views) && views != 0 &&
                      Memory::TryRead32(mediator + kPhase, phase) && phase == kPhaseBattle &&
                      Memory::TryRead32(views + kViewCamera, camera) && camera == 0 &&
                      Memory::Read8(mediator + kSceneFlag) == 0 &&
                      Memory::TryRead32(mediator + kPlayerCamera, player) && player == liveCamera;
    if (!lost) {
        s_frames = 0;
        return;
    }
    if (++s_frames < kFrames) return;
    s_frames = 0;
    const uint32_t on = Memory::Read8(views + kViewOn);
    Memory::Write32(views + kViewCamera, player);
    Memory::Write8(views + kViewOn, 1);
    static int s_logs = 0;
    if (s_logs++ < 20) {
        RT_LOGF(RT_TAG_MOD, "main view: it had no camera (on %u) for %d frames without a scene; the player's camera %08X is back\n",
                on, kFrames, player);
    }
}

}  // namespace UtageViewGuard
