#include "cheats_extra.h"

#include "cheats.h"
#include "memory.h"
#include "runtime_log.h"

#include <algorithm>
#include <atomic>
#include <bit>
#include <cstring>

#ifdef __ANDROID__
#include <jni.h>
#endif

// Sengoku Basara 3 Utage (S3HJ08). Static anchors, no heap offset involved (research_1208/gecko/report.md):
// - game = *(0x808F3498): player slot i at +0x230 + 4i (HP +0x204, max +0x208, player object +0x1C0), koban +0x2E8
//   (cap 99,999; add 0x800ED01C).
// - score = *(0x808F34B0): combo +0x404 (cap 99,999; 0x800FCB40), kill-based kokudaka +0x418 (cap 99,999; 0x800FD02C).
// - root = *(0x808F34C0): game data root+0x9598 (lottery draws +0x24); general i root+0xA3AC+i*0x60 (level +4, EXP +8);
//   equipment of general i root+0xAEEC+i*0x2D0, weapon k<7 at +4+k*0x24 (owned u8 +4, level u8 +7, slots u8 +8,
//   bonuses u32 +0xC..+0x1C).
// - player object: Boost/Drive gauge u32 +0x14A0 (Boost cap 10,000; Drive stocks cap 30,000), its timer float +0x1408,
//   kills u32 +0x42C (cap 9,999), attack float +0x135C, defense float +0x134C, jump float +0xA0C, scale floats
//   +0x50/+0x54/+0x58, speed factor float +0x914, hatena box counters u32 +0x1430/+0x143C (set by player init 0x804B7910).
// The values each community code wrote are in research_1208/gecko/codes.tsv.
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

// Sengoku Boost / Drive: the timer kept from running down and the gauge kept, while it runs.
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
            gaugeBefore = gauge;  // not running: what the gauge holds before the next one
        } else {
            if (neverEnds && timer > 0.0f && now < timer && WF(p + 0x1408u, timer)) {
                LogOnce(loggedTimer, "Sengoku Boost/Drive kept running");
                now = timer;
            }
            if (keepGauge && gauge < gaugeBefore && W32(p + 0x14A0u, gaugeBefore)) {
                LogOnce(loggedGauge, "Sengoku Boost/Drive gauge kept");
                gauge = gaugeBefore;
            }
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

void Infinite2pHp(uint32_t game) {
    static bool s_logged = false;
    const uint32_t st = Pointer(game + 0x234u);
    if (st == 0) return;
    uint32_t now = 0, max = 0;
    if (R32(st + 0x204u, now) && R32(st + 0x208u, max) && max > 0 && max <= 10000000u && now < max && W32(st + 0x204u, max)) {
        LogOnce(s_logged, "infinite HP for player 2 refilled");
    }
}

// Player stats the player init sets (attack, defense, jump, scale, speed): written while the cheat is on.
void PlayerStats(uint32_t p) {
    static bool s_logged = false;
    float f = 0.0f;
    bool wrote = false;
    if (V(kAttackMax) != 0 && RF(p + 0x135Cu, f) && f != 9999.0f && f >= 0.0f && f < 100000.0f) wrote |= WF(p + 0x135Cu, 9999.0f);
    if (V(kDefenseMax) != 0 && RF(p + 0x134Cu, f) && f != 9999.0f && f >= 0.0f && f < 100000.0f) wrote |= WF(p + 0x134Cu, 9999.0f);
    if (V(kHighJump) != 0 && RF(p + 0xA0Cu, f) && f != 50.0f && f > 0.0f && f < 1000.0f) wrote |= WF(p + 0xA0Cu, 50.0f);
    if (V(kFastDash) != 0 && RF(p + 0x914u, f) && f != 4.0f && f > 0.0f && f < 100.0f) wrote |= WF(p + 0x914u, 4.0f);
    if (V(kBigCharacters) != 0) {
        for (uint32_t off : {0x50u, 0x54u, 0x58u}) {
            if (RF(p + off, f) && f > 0.2f && f < 1.5f) wrote |= WF(p + off, 1.59375f);
        }
    }
    if (V(kHatena99) != 0) {
        uint32_t n = 0;
        for (uint32_t off : {0x1430u, 0x143Cu}) {
            if (R32(p + off, n) && n < 99u) wrote |= W32(p + off, 99u);
        }
    }
    if (wrote) LogOnce(s_logged, "player stats set (attack/defense/jump/size/dash/hatena)");
}

// The save's game data is in place: 30 generals with levels 1..200.
bool SaveLoaded(uint32_t root) {
    for (uint32_t i = 0; i < 30u; ++i) {
        uint32_t level = 0;
        if (!R32(root + 0xA3ACu + i * 0x60u + 4u, level) || level < 1u || level > 200u) return false;
    }
    return true;
}

void MaxLevels(uint32_t root) {
    for (uint32_t i = 0; i < 30u; ++i) {
        const uint32_t g = root + 0xA3ACu + i * 0x60u;
        W32(g + 4u, 200u);
        W32(g + 8u, 3000000u);
    }
    RT_LOGF(RT_TAG_OS, "cheats: every general to level 200, EXP MAX\n");
}

void MaxWeapons(uint32_t root) {
    for (uint32_t i = 0; i < 30u; ++i) {
        for (uint32_t k = 0; k < 7u; ++k) {
            const uint32_t w = root + 0xAEECu + i * 0x2D0u + 4u + k * 0x24u;
            W8(w + 4u, 1);    // owned
            W8(w + 7u, 100);  // level MAX (CodePark's value)
            W8(w + 8u, 6);    // gear slots
            for (uint32_t b = 0xCu; b <= 0x1Cu; b += 4u) W32(w + b, 10000u);
        }
    }
    RT_LOGF(RT_TAG_OS, "cheats: every weapon owned, level MAX, 6 slots, bonuses MAX\n");
}

} // namespace

void Set(const int32_t* values, size_t count) {
    for (size_t i = 0; i < kCount; ++i) {
        g_values[i].store(i < count ? values[i] : 0, std::memory_order_relaxed);
    }
    int32_t none = -1;
    g_levelsDone.compare_exchange_strong(none, V(kMaxLevelsSeq));
    none = -1;
    g_weaponsDone.compare_exchange_strong(none, V(kMaxWeaponsSeq));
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
        const uint32_t slot = Pointer(game + 0x230u);
        const uint32_t player = slot != 0 ? Pointer(slot + 0x1C0u) : 0;
        if (player != 0) {
            static GrowToMax s_kills;
            if (V(kKillsMax) != 0) s_kills.Run(player, player + 0x42Cu, 9999u, "kill count MAX");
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
        if (R32(root + 0x9598u + 0x24u, draws) && draws < 999u && W32(root + 0x9598u + 0x24u, 999u)) {
            LogOnce(s_logged, "lottery draws kept at 999");
        }
    }
    const int32_t levels = V(kMaxLevelsSeq), weapons = V(kMaxWeaponsSeq);
    const int32_t levelsDone = g_levelsDone.load(std::memory_order_relaxed);
    const int32_t weaponsDone = g_weaponsDone.load(std::memory_order_relaxed);
    if (levelsDone >= 0 && levels != levelsDone) {
        g_levelsDone.store(levels, std::memory_order_relaxed);
        MaxLevels(root);
    }
    if (weaponsDone >= 0 && weapons != weaponsDone) {
        g_weaponsDone.store(weapons, std::memory_order_relaxed);
        MaxWeapons(root);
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
