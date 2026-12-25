#pragma once

#include <cstddef>
#include <cstdint>

// Built-in cheats in place of the community Gecko codes that change the game's code (04 into .text, C2 ASM),
// which cannot run in this port (gecko.cpp refuses them): the same effects by writing the game's data once a
// frame. cheats_extra.cpp; set from Settings > Cheats (GameActivity.nativeApplyExtraCheats). Off in LAN play.
namespace CheatsExtra {

// The values, in this order (0 = off unless said):
enum Index : int {
    kHpPlayer2 = 0,     // infinite HP for player 2 too (CodePark 2P)
    kKobanMax,          // koban 99,999 as soon as it grows (CP37)
    kComboMax,          // combo 99,999 on a hit (CP39)
    kKokudaka,          // kill-based kokudaka: 1 x2, 2 x5, 3 x10, 4 MAX (CP40/41)
    kKillsMax,          // kill count 9,999 on a kill (CP38)
    kBoostNeverEnds,    // Sengoku Boost / Drive timer does not run down (CP32/36)
    kGaugeKept,         // Boost / Drive gauge given back when it is over (CP31/35)
    kDriveStocksMax,    // Sengoku Drive stocks full as soon as they grow (CP34)
    kAttackMax,         // attack 9999 and every hit a critical one (CP42)
    kDefenseMax,        // defense 9999 (CP43)
    kHighJump,          // jump power 50 (CP46)
    kBigCharacters,     // player scale 1.59375 (CP45)
    kFastDash,          // the dash twice as fast (CP44)
    kHatena99,          // 99 hatena boxes / samurai statues (GH01)
    kLottery999,        // 999 lottery draws left, kept (CP16/17)
    kMaxLevelsSeq,      // a new number: every general to level 200 and EXP MAX once (CP09)
    kMaxWeaponsSeq,     // a new number: every weapon owned, level MAX, 6 slots, bonuses MAX once (CP23-26)
    kCount
};

// From the launcher (any thread): `count` values in the order above; missing ones are 0.
void Set(const int32_t* values, size_t count);

// Once a frame on the guest thread (Gecko::RunFrame calls it at the frame head).
void Apply();

// Before a save state is taken (guest thread, frame head): player 1's own attack, defense, jump and size go back in, so
// that the state is right without the cheats too; Apply writes the cheats' values again in the same frame.
void BeforeState();

} // namespace CheatsExtra
