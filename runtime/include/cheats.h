#pragma once

#include <cstdint>

struct CpuContext;

// Cheats for Sengoku Basara 3 Utage (S3HJ08): cheats.cpp Apply, from the fps manager hook.
// Set in Config.toml [cheats] at start and from the Android launcher through JNI (SetFromLauncher);
// never applied in a LAN session, where the players' games must stay identical. The setters may be
// called from any thread.
namespace Cheats {

// The money Infinite holds and Once sets at most.
constexpr uint32_t kMaxMoney = 9'999'999;

enum MoneyMode : int32_t { kMoneyOff = 0, kMoneyInfinite = 1, kMoneyOnce = 2 };

// False in a LAN session: a cheat there would make this player's game diverge.
bool Available();

// money: kMoney*; amount: the money Infinite holds and Once sets (clamped to kMaxMoney); onceSeq: a Once
// request is applied at the next frame when it differs from the last one seen; unlockAll: see Apply().
void SetFromLauncher(int32_t money, uint32_t amount, uint32_t onceSeq, bool infiniteHp, bool infiniteBasara,
                     bool unlockAll, bool infiniteBoost);

// Camera distance (1 = the game's own camera, up to 2 = twice as far from what it looks at).
// Config.toml [cheats] camera_distance, env BASARA_CAMERA_DISTANCE, or the launcher.
// In a co-op session the host's choice counts on every device (NetplaySession::SessionCameraDistance): the
// view is part of the game's own state, which must be the same everywhere.
float CameraDistance();
void SetCameraDistance(float distance);
// What this device's player chose, whatever counts now, in percent (100-200): the lobby sends the host's.
int ChosenCameraPercent();

// Keeps the enabled cheats applied. Call once a frame on the guest thread. Unlock all opens the
// generals, extra costumes, Japan game destinations and gallery; what the game saves with them stays
// after the cheat is turned off.
void Apply();

} // namespace Cheats

