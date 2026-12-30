#include "cheats_extra.h"

#include "cheats.h"
#include "memory.h"
#include "runtime_log.h"

#include <algorithm>
#include <atomic>
#include <bit>
#include <cstring>
#include <string>
#include <utility>

#ifdef __ANDROID__
#include <jni.h>
#endif

// Sengoku Basara 3 Utage (S3HJ08). Static anchors, no heap offset involved (research_1208/gecko/report.md):
// - game = *(0x808F3498): player slot i at +0x230 + 4i (HP +0x204, max +0x208, player object +0x1C0), koban +0x2E8
//   (cap 99,999; add 0x800ED01C).
// - score = *(0x808F34B0): combo +0x404 (cap 99,999; 0x800FCB40), kill-based kokudaka +0x418 (cap 99,999; 0x800FD02C),
//   kills +0x42C (cap 9,999; 0x804B3C88): the number on the screen, in the pause menu and on the result page.
// - root = *(0x808F34C0): the game data the game keeps and saves at root+0x28 (lottery draws +0x24); general i
//   root+0xE3C+i*0x60 (level +4, EXP +8; 0x8010D978); equipment of general i root+0x197C+i*0x2D0 (0x8010D9A8), weapon
//   k<7 at +4+k*0x24 (owned u8 +4, level u8 +7, slots u8 +8, bonuses u32 +0xC..+0x1C). root+0x9598 is only a working
//   copy: every accessor first copies root+0x28 over it (0x8010E404) and writes it back after a change (0x8010D958),
//   so what was written there was gone at the game's next read (Max All Levels/Weapons and 999 draws did nothing).
// - player object: Boost/Drive gauge u32 +0x14A0 (Boost cap 10,000; Drive stocks cap 30,000), its timer float +0x1408,
//   jump float +0xA0C and scale floats +0x50/+0x54/+0x58 (from the character's own record at +0x132C, floats +0x94 and
//   +0xF0, 0x804B7C4C), hatena box counters u32 +0x1430 and +0x1434, statues +0x143C and +0x1438, attack float +0x1354 and
//   defense float +0x134C (set by player init 0x804B7910; every frame 0x804AB87C makes the values the hits are reckoned
//   with from them, +0x1358 and +0x1350, with the bonuses of that moment). Critical hits float +0x135C: added to the
//   chance of one (0x80122F50), so 9999 there makes every hit a critical one and leaves the attack as it is.
//   Speed bonus float +0x914 (the community's dash code): cleared at the head of every update (0x8012C064) and set again
//   by the dash with some gear or skills (0x804C07E4), so what is written there between two frames is never used; the
//   base factor +0x910 does not change the player's run or dash either (tried in the game).
// The values each community code wrote are in research_1208/gecko/codes.tsv (kills at player +0x42C: another counter of
// the player object, back at 0 a moment later).
int UtageRosterMaxProgress(bool levels, bool weapons);  // hle/utage_roster.cpp: the extra characters' own records
bool UtageRosterRefusesProgress(const char* what);  // two characters of one general play together (the same file)
extern "C" int SaveState_LoadsDone();                   // hle/savestate.cpp
bool UtageTopCamOn();                                   // hle/utage_topcam.cpp: the view from above is chosen

namespace CheatsExtra {
namespace {

std::atomic<int32_t> g_values[kCount];
// The Max All Levels / Max All Weapons numbers already done: the first numbers the app sends when the game starts
// (-1 = none sent yet). A press while the game runs, even before the save is loaded, is done once it is.
std::atomic<int32_t> g_levelsDone{-1}, g_weaponsDone{-1};

int32_t V(Index i) { return g_values[i].load(std::memory_order_relaxed); }

bool InRam(uint32_t p) {
    return (p >= 0x80000000u && p < 0x81800000u - 0x2000u) || (p >= 0x90000000u && p < 0x94000000u - 0x2000u);
}

bool R32(uint32_t a, uint32_t& v) { return Memory::TryRead32(a, v); }
bool W32(uint32_t a, uint32_t v) { return Memory::TryWrite32(a, v); }
bool RF(uint32_t a, float& f) {
    uint32_t v = 0;
    if (!R32(a, v)) return false;
    f = std::bit_cast<float>(v);
    return true;
}
bool WF(uint32_t a, float f) { return W32(a, std::bit_cast<uint32_t>(f)); }
void W8(uint32_t a, uint8_t v) {
    uint32_t word = 0;
    const uint32_t aligned = a & ~3u;
    if (!R32(aligned, word)) return;
    const unsigned shift = (3u - (a & 3u)) * 8u;
    word = (word & ~(0xFFu << shift)) | (uint32_t(v) << shift);
    W32(aligned, word);
}

void LogOnce(bool& done, const char* what) {
    if (!done) {
        done = true;
        RT_LOGF(RT_TAG_OS, "cheats: %s\n", what);
    }
}

uint32_t Pointer(uint32_t at) {
    uint32_t p = 0;
    return R32(at, p) && InRam(p) ? p : 0;
}

// A counter that should jump to `cap` as soon as the game adds to it (the add functions' own cap stays).
struct GrowToMax {
    uint32_t owner = 0, last = 0;
    bool logged = false;
    void Run(uint32_t owner_, uint32_t addr, uint32_t cap, const char* what) {
        uint32_t now = 0;
        if (!R32(addr, now) || now > cap) {
            owner = 0;
            return;
        }
        if (owner_ == owner && now > last && now < cap && W32(addr, cap)) {
            LogOnce(logged, what);
            now = cap;
        }
        owner = owner_;
        last = now;
    }
};

// Kill-based kokudaka times n: each increase is multiplied (up to the cap), or MAX on any increase.
struct Multiply {
    uint32_t owner = 0, last = 0;
    bool logged = false;
    void Run(uint32_t owner_, uint32_t addr, uint32_t cap, int mode) {
        uint32_t now = 0;
        if (!R32(addr, now) || now > cap) {
            owner = 0;
            return;
        }
        if (owner_ == owner && now > last && now < cap) {
            static constexpr uint32_t kFactor[] = {1, 2, 5, 10};
            const uint32_t want = mode >= 4 ? cap
                                            : std::min<uint64_t>(cap, uint64_t(last) + uint64_t(now - last) * kFactor[mode]);
            if (want != now && W32(addr, want)) {
                LogOnce(logged, "kokudaka multiplied");
                now = want;
            }
        }
        owner = owner_;
        last = now;
    }
};

// Sengoku Boost / Drive: the timer kept from running down, and the gauge given back when it is over (while it runs, the
// game makes the gauge from the timer every frame, 0x804ACD34, and leaves it empty).
struct BoostHold {
    uint32_t player = 0;
    float timer = 0.0f;
    uint32_t gaugeBefore = 0;
    bool loggedTimer = false, loggedGauge = false;
    void Run(uint32_t p, bool neverEnds, bool keepGauge) {
        float now = 0.0f;
        uint32_t gauge = 0;
        if (!RF(p + 0x1408u, now) || !R32(p + 0x14A0u, gauge) || !(now >= 0.0f && now < 100000.0f) || gauge > 30000u) {
            player = 0;
            return;
        }
        if (p != player) {
            player = p;
            timer = now;
            gaugeBefore = gauge;
            return;
        }
        if (now <= 0.0f) {
            if (keepGauge && timer > 0.0f && gauge < gaugeBefore && W32(p + 0x14A0u, gaugeBefore)) {
                LogOnce(loggedGauge, "Sengoku Boost/Drive gauge kept");
                gauge = gaugeBefore;
            }
            gaugeBefore = gauge;  // not running: what the gauge holds before the next one
        } else if (neverEnds && timer > 0.0f && now < timer && WF(p + 0x1408u, timer)) {
            LogOnce(loggedTimer, "Sengoku Boost/Drive kept running");
            now = timer;
        }
        timer = now;
    }
};

// Drive stocks full once the gauge grows past one stock (Boost mode never goes past 10,000).
struct DriveStocks {
    uint32_t player = 0, last = 0;
    bool logged = false;
    void Run(uint32_t p) {
        uint32_t now = 0;
        if (!R32(p + 0x14A0u, now) || now > 30000u) {
            player = 0;
            return;
        }
        if (p == player && now > last && now > 10000u && now < 30000u && W32(p + 0x14A0u, 30000u)) {
            LogOnce(logged, "Sengoku Drive stocks filled");
            now = 30000u;
        }
        player = p;
        last = now;
    }
};

// A stat the player init sums up once a battle (level, weapon, gear): held at `value` while the cheat is on, the player's
// own one put back when it goes off in the middle of a battle.
struct HeldStat {
    uint32_t offset;
    float value;
    uint32_t player = 0;
    float own = 0.0f;
    bool Run(uint32_t p, bool on) {
        if (p != player) player = 0;  // another battle's object: its init has set it
        if (!on) {
            Release();
            return false;
        }
        float now = 0.0f;
        if (!RF(p + offset, now) || now == value || !(now >= 0.0f && now < 100000.0f) || !WF(p + offset, value)) return false;
        player = p;
        own = now;
        return true;
    }
    void Release() {
        float now = 0.0f;
        if (player != 0 && RF(player + offset, now) && now == value) WF(player + offset, own);
        player = 0;
    }
};
HeldStat g_attack{0x1354u, 9999.0f}, g_critical{0x135Cu, 9999.0f}, g_defense{0x134Cu, 9999.0f};

// A stat that comes straight from the character's own record: when the cheat is off and its value is still there (switched
// off, or a save state made with it), the character's own one goes back in.
struct RecordStat {
    uint32_t offset, recordOffset;
    float value, from, to;
    bool Run(uint32_t p, bool on) const {
        float now = 0.0f;
        if (!RF(p + offset, now) || (now == value) == on) return false;
        if (on) return now >= from && now < to && WF(p + offset, value);
        const uint32_t record = Pointer(p + 0x132Cu);
        float own = 0.0f;
        if (record != 0 && RF(record + recordOffset, own) && own > 0.0f && own < 1000.0f) WF(p + offset, own);
        return false;
    }
};
constexpr RecordStat kJump{0xA0Cu, 0x94u, 50.0f, 0.001f, 1000.0f};
constexpr RecordStat kScale[3] = {{0x50u, 0xF0u, 1.59375f, 0.2f, 1.5f}, {0x54u, 0xF0u, 1.59375f, 0.2f, 1.5f}, {0x58u, 0xF0u, 1.59375f, 0.2f, 1.5f}};

uint32_t Player1() {
    const uint32_t game = Pointer(0x808F3498u);
    const uint32_t slot = game != 0 ? Pointer(game + 0x230u) : 0;
    return slot != 0 ? Pointer(slot + 0x1C0u) : 0;
}

// The battle camera goes the extra way of the dash too. Its follow handler (0x804CCCA4) measures the player's step against
// where he stood when his own update began (player +0x7A0, 0x804CCDD8), so it never sees what was added before that, and
// it moves at most 14 units or 1.2 times the step it saw: he ran out of the picture. The handler starts from the camera's
// eye +0x30 and target +0x50, and its ground and the ray that keeps the eye before a wall (0x80150E28) come after it: both
// points moved as far as he was leave it the same picture as without the cheat. Only player 1's battle camera while it
// follows him (+0x140 == 5). Left alone: an enemy is locked (+0x4B4, +0x4B0: both points go by the enemy, and it is fast
// enough), the game held an end of it still in the last frame (+0x4BC, 0x804CEAF0), the top-down view (it has him in the
// middle).
bool CarryCamera(uint32_t p, float dx, float dz) {
    const uint32_t game = Pointer(0x808F3498u);
    const uint32_t camera = game != 0 ? Pointer(game + 0x2DCu) : 0;
    uint32_t vtable = 0, mode = 0, follows = 0, flags = 0, lock = 0, enemy = 0;
    if (camera == 0 || !R32(camera, vtable) || vtable != 0x808AC8C8u || !R32(camera + 0x140u, mode) || mode != 5u ||
        !R32(camera + 0x2E8u, follows) || follows != p || !R32(camera + 0x4BCu, flags) || (flags & 0x08100000u) != 0 ||
        !R32(camera + 0x4B4u, lock) || !R32(camera + 0x4B0u, enemy) || ((lock >> 24) != 0 && enemy != 0) || UtageTopCamOn()) {
        return false;
    }
    float eyeX = 0.0f, eyeZ = 0.0f, targetX = 0.0f, targetZ = 0.0f;
    return RF(camera + 0x30u, eyeX) && RF(camera + 0x38u, eyeZ) && RF(camera + 0x50u, targetX) && RF(camera + 0x58u, targetZ) &&
           WF(camera + 0x30u, eyeX + dx) && WF(camera + 0x38u, eyeZ + dz) && WF(camera + 0x50u, targetX + dx) &&
           WF(camera + 0x58u, targetZ + dz);
}

// The dash (action 0x15 at +0x1A, after a few seconds of running; 0x804C07E4) twice as fast: every frame he goes on by
// as much again as the game moves him. The game's own ground and walls come after it, from the new place on. What is
// added is half of all the way since the last frame (the game's step and what was added then), which settles at one
// step of the game's: what a wall took back is not gone the other way next, or he and the camera would shake along it.
struct FastDash {
    static constexpr float kExtra = 1.0f;
    static constexpr float kShare = kExtra / (1.0f + kExtra);
    uint32_t player = 0;  // dashing since the last frame, where he was left and what was added
    float x = 0.0f, z = 0.0f, addedX = 0.0f, addedZ = 0.0f;
    bool logged = false, loggedCamera = false;
    void Run(uint32_t p, bool on) {
        uint32_t action = 0;
        float nowX = 0.0f, nowZ = 0.0f;
        if (!on || !R32(p + 0x18u, action) || ((action >> 8) & 0xFFu) != 0x15u || !RF(p + 0x30u, nowX) || !RF(p + 0x38u, nowZ)) {
            player = 0;
            return;
        }
        const float dx = nowX - x, dz = nowZ - z, way = dx * dx + dz * dz;
        if (p != player || !(way < 100.0f * 100.0f)) {  // begins to dash, or was put somewhere else
            addedX = addedZ = 0.0f;
        } else if (way > 0.01f) {
            const float moreX = (dx + addedX) * kShare, moreZ = (dz + addedZ) * kShare;
            if (WF(p + 0x30u, nowX + moreX) && WF(p + 0x38u, nowZ + moreZ)) {
                nowX += moreX;
                nowZ += moreZ;
                addedX = moreX;
                addedZ = moreZ;
                LogOnce(logged, "fast dash");
                if (CarryCamera(p, moreX, moreZ)) LogOnce(loggedCamera, "fast dash: the camera goes with him");
            }
        }
        player = p;
        x = nowX;
        z = nowZ;
    }
};

void Infinite2pHp(uint32_t game) {
    static bool s_logged = false;
    const uint32_t st = Pointer(game + 0x234u);
    if (st == 0) return;
    uint32_t now = 0, max = 0;
    if (R32(st + 0x204u, now) && R32(st + 0x208u, max) && max > 0 && max <= 10000000u && now < max && W32(st + 0x204u, max)) {
        LogOnce(s_logged, "infinite HP for player 2 refilled");
    }
}

// Player stats the player init sets (attack, defense, jump, scale): written while the cheat is on.
void PlayerStats(uint32_t p) {
    static bool s_logged = false;
    static FastDash s_dash;
    static int s_loads = 0;
    static bool s_used = false;  // jump or size on since the start, or a state loaded: else nothing is looked for
    if (const int loads = SaveState_LoadsDone(); loads != s_loads) {
        s_loads = loads;
        s_used = true;
        g_attack.player = g_critical.player = g_defense.player = 0;  // the values of the battle before
    }
    bool wrote = false;
    wrote |= g_attack.Run(p, V(kAttackMax) != 0);
    wrote |= g_critical.Run(p, V(kAttackMax) != 0);
    wrote |= g_defense.Run(p, V(kDefenseMax) != 0);
    s_used |= V(kHighJump) != 0 || V(kBigCharacters) != 0;
    if (s_used) {
        wrote |= kJump.Run(p, V(kHighJump) != 0);
        for (const RecordStat& scale : kScale) wrote |= scale.Run(p, V(kBigCharacters) != 0);
    }
    s_dash.Run(p, V(kFastDash) != 0);
    if (V(kHatena99) != 0) {
        // Two kinds of each; the pages show their sum with two digits (0x802F9F18), 100 would read "00".
        for (const auto& [off, other] : {std::pair{0x1430u, 0x1434u}, std::pair{0x143Cu, 0x1438u}}) {
            uint32_t n = 0, found = 0;
            if (R32(p + off, n) && R32(p + other, found) && found <= 99u && n != 99u - found) wrote |= W32(p + off, 99u - found);
        }
    }
    if (wrote) LogOnce(s_logged, "player stats set (attack/defense/jump/size/hatena)");
}

// The save's game data is in place: 30 generals with levels 1..200.
bool SaveLoaded(uint32_t root) {
    for (uint32_t i = 0; i < 30u; ++i) {
        uint32_t level = 0;
        if (!R32(root + 0xE3Cu + i * 0x60u + 4u, level) || level < 1u || level > 200u) return false;
    }
    return true;
}

// Who has more experience already (the game goes up to 9,999,999) keeps it: less would be a loss, and the extra characters' guard
// takes a record that falls for another's and refuses every save of it (utage_roster_guard.inc GuardCheck).
void MaxLevels(uint32_t root) {
    for (uint32_t i = 0; i < 30u; ++i) {
        const uint32_t g = root + 0xE3Cu + i * 0x60u;
        uint32_t exp = 0;
        W32(g + 4u, 200u);
        if (!R32(g + 8u, exp) || exp < 3000000u) W32(g + 8u, 3000000u);
    }
    RT_LOGF(RT_TAG_OS, "cheats: every general to level 200, EXP MAX\n");
}

void MaxWeapons(uint32_t root) {
    for (uint32_t i = 0; i < 30u; ++i) {
        for (uint32_t k = 0; k < 7u; ++k) {
            const uint32_t w = root + 0x197Cu + i * 0x2D0u + 4u + k * 0x24u;
            W8(w + 4u, 1);    // owned
            W8(w + 7u, 100);  // level MAX (CodePark's value)
            W8(w + 8u, 6);    // gear slots
            for (uint32_t b = 0xCu; b <= 0x1Cu; b += 4u) W32(w + b, 10000u);
        }
    }
    RT_LOGF(RT_TAG_OS, "cheats: every weapon owned, level MAX, 6 slots, bonuses MAX\n");
}

// Which of them are switched on, one line at the start and after every change: a player's 99,999 kokudaka in one battle looked
// like a fault of the game's until the cheat was found further down in the log (28 Dec 2026).
void LogSwitchedOn() {
    static constexpr const char* kNames[kCount] = {"player 2's HP", "koban MAX", "combo MAX", "kokudaka", "kills MAX", "Boost never ends",
                                                   "gauge kept", "Drive stocks MAX", "attack MAX", "defense MAX", "high jump", "big characters",
                                                   "fast dash", "99 boxes", "999 draws", "max levels", "max weapons"};
    static constexpr const char* kTimes[5] = {"", " x2", " x5", " x10", " MAX"};
    std::string on;
    for (int i = 0; i < kCount; ++i) {
        const int32_t v = V(static_cast<Index>(i));
        if (v == 0) continue;
        on += (on.empty() ? "" : ", ") + std::string(kNames[i]);
        if (i == kKokudaka) on += kTimes[std::min(std::max(v, 0), 4)];
        if (i == kMaxLevelsSeq || i == kMaxWeaponsSeq) on += " (used " + std::to_string(v) + " times)";
    }
    RT_LOGF(RT_TAG_OS, "cheats switched on: %s\n", on.empty() ? "none" : on.c_str());
}

} // namespace

void Set(const int32_t* values, size_t count) {
    static std::atomic<bool> s_told{false};
    bool changed = false;
    for (size_t i = 0; i < kCount; ++i) {
        const int32_t v = i < count ? values[i] : 0;
        changed = g_values[i].exchange(v, std::memory_order_relaxed) != v || changed;
    }
    if (!s_told.exchange(true) || changed) LogSwitchedOn();
    int32_t none = -1;
    g_levelsDone.compare_exchange_strong(none, V(kMaxLevelsSeq));
    none = -1;
    g_weaponsDone.compare_exchange_strong(none, V(kMaxWeaponsSeq));
}

void BeforeState() {
    if (!Cheats::Available()) return;
    const uint32_t p = Player1();
    if (p == 0) return;
    g_attack.Release();
    g_critical.Release();
    g_defense.Release();
    if (V(kHighJump) != 0) kJump.Run(p, false);
    if (V(kBigCharacters) != 0) {
        for (const RecordStat& scale : kScale) scale.Run(p, false);
    }
}

void Apply() {
    if (!Cheats::Available()) return;
    static uint32_t s_frame = 0;
    ++s_frame;
    const uint32_t game = Pointer(0x808F3498u);
    if (game != 0) {
        if (V(kHpPlayer2) != 0) Infinite2pHp(game);
        static GrowToMax s_koban;
        if (V(kKobanMax) != 0) s_koban.Run(game, game + 0x2E8u, 99999u, "koban MAX");
        const uint32_t player = Player1();
        if (player != 0) {
            static BoostHold s_boost;
            if (V(kBoostNeverEnds) != 0 || V(kGaugeKept) != 0) s_boost.Run(player, V(kBoostNeverEnds) != 0, V(kGaugeKept) != 0);
            static DriveStocks s_drive;
            if (V(kDriveStocksMax) != 0) s_drive.Run(player);
            PlayerStats(player);
        }
    }
    const uint32_t score = Pointer(0x808F34B0u);
    if (score != 0) {
        static GrowToMax s_combo;
        if (V(kComboMax) != 0) s_combo.Run(score, score + 0x404u, 99999u, "combo MAX");
        static GrowToMax s_kills;
        if (V(kKillsMax) != 0) s_kills.Run(score, score + 0x42Cu, 9999u, "kill count MAX");
        static Multiply s_kokudaka;
        const int mode = V(kKokudaka);
        if (mode > 0) s_kokudaka.Run(score, score + 0x418u, 99999u, std::min(mode, 4));
    }
    // The save's data: looked at twice a second, and only once a save is loaded.
    if (s_frame % 30u != 1u) return;
    const uint32_t root = Pointer(0x808F34C0u);
    if (root == 0 || !SaveLoaded(root)) return;
    if (V(kLottery999) != 0) {
        static bool s_logged = false;
        uint32_t draws = 0;
        if (R32(root + 0x28u + 0x24u, draws) && draws < 999u && W32(root + 0x28u + 0x24u, 999u)) {
            LogOnce(s_logged, "lottery draws kept at 999");
        }
    }
    const int32_t levels = V(kMaxLevelsSeq), weapons = V(kMaxWeaponsSeq);
    const int32_t levelsDone = g_levelsDone.load(std::memory_order_relaxed);
    const int32_t weaponsDone = g_weaponsDone.load(std::memory_order_relaxed);
    if (levelsDone >= 0 && levels != levelsDone) {
        g_levelsDone.store(levels, std::memory_order_relaxed);
        if (!UtageRosterRefusesProgress("Max All Levels")) {
            MaxLevels(root);
            UtageRosterMaxProgress(true, false);
        }
    }
    if (weaponsDone >= 0 && weapons != weaponsDone) {
        g_weaponsDone.store(weapons, std::memory_order_relaxed);
        if (!UtageRosterRefusesProgress("Max All Weapons")) {
            MaxWeapons(root);
            UtageRosterMaxProgress(false, true);
        }
    }
}

} // namespace CheatsExtra

#ifdef __ANDROID__
// GameActivity.nativeApplyExtraCheats: Settings > Cheats > More Cheats (cheats_extra.h order).
extern "C" JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeApplyExtraCheats(JNIEnv* env, jclass,
                                                                                                     jintArray values) {
    if (values == nullptr) return;
    const jsize n = std::min<jsize>(env->GetArrayLength(values), CheatsExtra::kCount);
    int32_t copy[CheatsExtra::kCount] = {};
    env->GetIntArrayRegion(values, 0, n, reinterpret_cast<jint*>(copy));
    CheatsExtra::Set(copy, static_cast<size_t>(n));
}
#endif
