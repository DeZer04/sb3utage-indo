// Per-character native slot functions for the roster player class (utage_roster.cpp), de-carrier option B.
//
// A roster character plays on a clone slot of a carrier class (Azai on uPl016, Ashikaga on uPl000, Hanbei on uPl005,
// Katsuie on uPl001). Its object has a vtable of its own whose every slot is RESOLVED when the vtable is made:
//   the carrier's function (default), uPlayer's own function (moveset `base_slots`, minus `carrier_allow`), a
//   [[route]]'s guest function, or a native registered here ([[slot_native]]).
// Code that cannot be written as moveset data (phases in moveset.toml) goes into a file of its own per character,
// runtime/src/hle/roster_natives_<char>.cpp, which registers its functions by name:
//
//     #include "roster_natives.h"
//     namespace {
//     void KatsuieHitLanded(const UtageRosterNatives::SlotCall& c) {
//         UtageRosterNatives::Invoke(c.fallback, c.ctx);  // what the slot would have run (base / carrier / route)
//         ...
//     }
//     }  // namespace
//     ROSTER_SLOT_NATIVE("katsuie.hit_landed", KatsuieHitLanded)
//
// and the character's moveset.toml asks for it:
//
//     [[slot_native]]
//     slot = 33
//     fn = "katsuie.hit_landed"
//
// Any slot except 0 (dtor), 4 (getDTI), 5 (init), 20 (layered setMotion) and 37 (setMotion) can carry one. On a class
// state slot it runs instead of the moveset's native state for that action. The function runs with the actor's own
// names (its loads find its files), r3 = the actor; it must leave ctx->gpr[3] as a guest function would (the return
// value). Registered names are listed in the log at the first attach; an unknown name is logged and ignored.
#pragma once

#include <cstdint>
#include <initializer_list>

struct CpuContext;

namespace UtageRosterNatives {

struct SlotCall {
    CpuContext* ctx;        // r3 = the actor, r4.. the slot's own arguments
    uint32_t actor;         // the roster actor (uPlNNN object)
    uint32_t slot;          // vtable slot (vt + 8 + 4 * slot)
    uint32_t fallback;      // the guest function the slot resolved to without this native (base / carrier / route)
    const char* character;  // the roster character's key (roster.toml)
    int action;             // the moveset action of a class state slot (SlotAction), else -1
};
using SlotFn = void (*)(const SlotCall&);

// Registration (static initialisers of roster_natives_<char>.cpp): false if the name is taken.
bool Register(const char* name, SlotFn fn);
SlotFn Find(const char* name);

// Guest calls from a native: an indirect call of a guest function with the context as it is (Invoke), or with
// arguments r3.. (Call; r3 returned, the caller's r3..r10 kept).
void Invoke(uint32_t fn, CpuContext* ctx);
uint32_t Call(CpuContext* ctx, uint32_t fn, std::initializer_list<uint32_t> args);
// Guest memory (big-endian words) and the runtime log (RT_TAG_MOD, "roster: " is not added).
uint32_t Read32(uint32_t addr);
void Write32(uint32_t addr, uint32_t value);
void Log(const char* fmt, ...);

}  // namespace UtageRosterNatives

#define ROSTER_SLOT_NATIVE_CAT2(a, b) a##b
#define ROSTER_SLOT_NATIVE_CAT(a, b) ROSTER_SLOT_NATIVE_CAT2(a, b)
#define ROSTER_SLOT_NATIVE(name, fn)                                                                              \
    namespace {                                                                                                   \
    [[maybe_unused]] const bool ROSTER_SLOT_NATIVE_CAT(kRosterSlotNative_, __LINE__) =                            \
        UtageRosterNatives::Register(name, fn);                                                                   \
    }
