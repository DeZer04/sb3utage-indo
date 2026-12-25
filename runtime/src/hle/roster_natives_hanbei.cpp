// Takenaka Hanbei (B4S pl032) on carrier uPl005 Kanbei: his own native slot functions (de-carrier option B;
// roster_natives.h). His moveset puts every carrier-specific slot on uPlayer's own function (base_slots)
// and opts in here with [[slot_native]].
//
// hanbei.weapon - slot 14 (vt+0x40, the actor's per-frame calc). Kanbei's own slot 14 (0x80393320) is the only carrier
// code his whip-sword cannot do without: Kanbei's init (slot 5, kept) makes weapon sub-model 0 an OWNER-UPDATED uPlWep
// (0x80552AB0(w, 1): flag 1 of +0x7E8), so nothing else animates or places it. Kanbei's slot 14 does, after uPlayer's
// (0x804A95D8): the weapon's motion found in its list -> it plays in the body's root space (+0x20 = the actor, +0x24 =
// -1, its chain off), else it hangs from joint 0x32 with the ball chain's physics; then the weapon's vt+0x3C (motion)
// / vt+0x40 (calc) / vt+0x4C. It ALSO spawns Kanbei's ball-impact world effect + an attack at the weapon (effect row
// 0xF/0xE, vt+0x84) on every motion with g0 b24, with a +0x1578 timer - Kanbei's ball, not Hanbei's sword.
// This native keeps only the weapon part, the B4S way (uPl032, NH-H12): every body
// motion plays on the weapon with the same id (the roster's weapon_mirror = [0] does that through the layered
// setMotion), and a body motion without a weapon twin shows the FOLDED sword, wd7um_00 #255 (B4S: missing id ->
// #255), instead of Kanbei's ball-on-a-chain pose. The weapon stays in the body's root space (as every twin does).
// No ball impact, no chain physics.
// The 固有奥義 cycle (B4S: all three in one battle) swaps the body's 固有奥義 pack (+0xFAC, OugiStep) while Kanbei's
// uPlWep loader gave the weapon only the EQUIPPED one's twin list (pack 5 = +0x82C; none with 固有奥義 unequipped): when
// the body's pack changes, the weapon's pack 5 becomes the matching wd7um_00_zab0N (the archive the cycle loaded), so
// 固有奥義 弐 / 参 swing the whip-sword's own motions instead of a folded or bind pose (dch1a: 4#0-4#3 had no twin).
//
// Where it hangs: B4S
// makes the weapon on the right-hand weapon joint 50 (uPl032 0x753EC1: makeSubModel(.., slot 0, 1, 0x32); getter
// 0x752ED5 answers 0x32 too) and every wp032_00* motion keeps joint 0 at the identity (position 0, rotation 1): the
// grip IS the hand joint, joints 1-8 unroll the whip from there. Kanbei's "twin found" path put his ball in the body's
// ROOT space (+0x24 = -1) because his chain motions carry the ball's own place; Hanbei's twins in root space put the
// grip at his feet = the sword lying on the ground (and the whip unrolling there, out of sight). So the weapon always
// hangs from joint 50 here. A list slot with no tracks (the converter's 35 "Kanbei slot" fillers of wp005_00, 2-6 in
// the packs, whose tracks did not survive) is no twin either: B4S has no motion there -> #255.
//
// PC A/B: BASARA_HANBEI_WEAPON=carrier runs Kanbei's slot 14 instead (0x80393320, the behaviour before the
// de-carrier); =nofold keeps the native but leaves a twin-less motion as the mirror left it (no #255); =root keeps the
// native with the old root-space placement and empty slots taken as twins (the first version's behaviour).
#include "roster_natives.h"

#include "memory.h"
#include "ppc_runtime.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <initializer_list>

namespace {

namespace N = UtageRosterNatives;

constexpr uint32_t kKanbeiCalc = 0x80393320u;   // uPl005 slot 14 (vt+0x40), the carrier's
constexpr uint32_t kWeapon0 = 0x880u;            // uActor sub-model 0 (makeSubModel 0x80115D4C)
constexpr uint32_t kMotionLayer0 = 0x344u;       // u16 bank << 8 | index of layer 0 (body and weapon alike)
constexpr uint32_t kFindMotion = 0x807DC928u;    // uModel: the motion data of id r4 in its banks, 0 = none
constexpr uint32_t kOwnerUpdated = 0x80552AB0u;  // uPlWep: set flag r4 of +0x7E8 (Kanbei: flag 1 every frame)
constexpr uint32_t kParent = 0x20u, kParentJoint = 0x24u;  // sub-model attachment (makeSubModel's r8 = joint)
constexpr uint32_t kHandJoint = 0x32u;           // joint 50: B4S uPl032's weapon joint (0x753EC1), Kanbei's chain end
constexpr uint32_t kChain = 0x7F8u;              // uPlWep's first cloth / chain object (its vt+0x40 steps +0x7F8..+0x814)
constexpr uint32_t kFolded = 0x00FFu;            // bank 0 #255: B4S's folded-sword pose (wp032_00 -> wd7um_00 #255)
constexpr float kFoldBlend = 8.0f;               // frames (the twin-less body motions are neutral / damage / moves)
constexpr uint32_t kBodyZabPack = 0xFACu;        // uPlayer pack table +0xF98, button 5 (固有奥義; OugiStep writes it)
constexpr uint32_t kWeaponZabPack = 0x82Cu;      // uPlWep pack table +0x818, entry 5 (its vt+0x8C(5, 4) binds bank 4)
constexpr uint32_t kResourcePtr = 0x808F3FF8u, kGetResource = 0x800D0FB4u, kRelease = 0x806A8BB8u;
constexpr uint32_t kDtiMotionList = 0x809BE6D8u;

enum class Mode { kNative, kCarrier, kNoFold, kRoot };
Mode WeaponMode() {
    static const Mode s_mode = [] {
        const char* e = std::getenv("BASARA_HANBEI_WEAPON");
        if (e == nullptr) return Mode::kNative;
        if (std::strcmp(e, "carrier") == 0) return Mode::kCarrier;
        if (std::strcmp(e, "nofold") == 0) return Mode::kNoFold;
        if (std::strcmp(e, "root") == 0) return Mode::kRoot;
        return Mode::kNative;
    }();
    return s_mode;
}
bool StatesLog() {
    static const bool s_on = std::getenv("BASARA_ROSTER_STATES") != nullptr;
    return s_on;
}

uint16_t Motion(uint32_t model) { return static_cast<uint16_t>(N::Read32(model + kMotionLayer0) >> 16); }

uint32_t Vt(uint32_t object, uint32_t offset) { return N::Read32(N::Read32(object) + offset); }

// A guest call with f1..f3 too (UtageRosterNatives::Call keeps r3..r10, not the FPRs).
uint32_t CallF3(CpuContext* ctx, uint32_t fn, std::initializer_list<uint32_t> args, float f1, float f2, float f3) {
    PPC_FPR saved[3];
    for (int i = 0; i < 3; ++i) saved[i] = ctx->fpr[1 + i];
    ctx->fpr[1].d = static_cast<double>(f1);
    ctx->fpr[2].d = static_cast<double>(f2);
    ctx->fpr[3].d = static_cast<double>(f3);
    const uint32_t r = N::Call(ctx, fn, args);
    for (int i = 0; i < 3; ++i) ctx->fpr[1 + i] = saved[i];
    return r;
}

// A guest call (sResource, DTI, path, flags) with the path written below the stack (as utage_roster's CallWithString).
uint32_t GetMotionList(CpuContext* ctx, const char* path) {
    const uint32_t resource = N::Read32(kResourcePtr);
    if (resource == 0) return 0;
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const size_t n = std::strlen(path);
    const uint32_t str = (sp - 0x80u - static_cast<uint32_t>(n) - 1u) & ~0xFu;
    if (!Memory::Contains(str, static_cast<uint32_t>(n) + 1u)) return 0;
    for (size_t i = 0; i <= n; ++i) Memory::Write8(str + static_cast<uint32_t>(i), static_cast<uint8_t>(path[i]));
    ctx->gpr[1] = str - 0x10u;
    const uint32_t list = N::Call(ctx, kGetResource, {resource, kDtiMotionList, str, 0x80u});
    ctx->gpr[1] = sp;
    return list;
}

struct Seen {
    uint32_t actor = 0;
    int folds = 0;
    uint32_t bodyZab = 0;  // the body's 固有奥義 pack the weapon's pack 5 was matched to
};
Seen g_seen[2];
Seen& SeenFor(uint32_t actor) {
    for (Seen& s : g_seen) {
        if (s.actor == actor) return s;
    }
    Seen& s = g_seen[0].actor == 0 ? g_seen[0] : g_seen[1];
    s = {actor, 0, 0};
    return s;
}

void HanbeiWeapon(const N::SlotCall& c) {
    CpuContext* ctx = c.ctx;
    const uint32_t self = c.actor;
    if (WeaponMode() == Mode::kCarrier) {
        N::Invoke(kKanbeiCalc, ctx);
        return;
    }
    N::Invoke(c.fallback, ctx);  // uPlayer 0x804A95D8 (base): model calc, the body's cloth
    const uint32_t r3 = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t w = N::Read32(self + kWeapon0);
    if (w == 0 || !Memory::Contains(w, 0x800u) || N::Read32(w) == 0) return;
    Seen& seen = SeenFor(self);
    if (seen.folds == 0) {
        seen.folds = 1;
        N::Log("roster: %s hanbei.weapon (slot %u, fallback %08X): weapon %08X, folded #255 %s, chain %08X, on joint %s\n",
               c.character, c.slot, c.fallback, w, N::Call(ctx, kFindMotion, {w, kFolded}) != 0 ? "in its list" : "MISSING",
               N::Read32(w + kChain), WeaponMode() == Mode::kRoot ? "-1 (root space, BASARA_HANBEI_WEAPON=root)" : "50 (B4S hand)");
    }
    // the 固有奥義 cycle: the weapon's pack 5 follows the body's (names are the actor's own here: pl005 -> his files)
    const uint32_t bodyZab = N::Read32(self + kBodyZabPack);
    if (bodyZab != 0 && bodyZab != seen.bodyZab && WeaponMode() == Mode::kNative) {
        seen.bodyZab = bodyZab;
        for (int z = 0; z < 3; ++z) {
            char path[48];
            std::snprintf(path, sizeof(path), "motion\\pl005\\pl005_zab%02d", z);
            const uint32_t body = GetMotionList(ctx, path);
            if (body != 0) N::Call(ctx, kRelease, {body});
            if (body != bodyZab) continue;
            std::snprintf(path, sizeof(path), "motion\\pl005\\wp005_00_zab%02d", z);
            const uint32_t list = GetMotionList(ctx, path);
            const uint32_t old = N::Read32(w + kWeaponZabPack);
            if (list != 0 && list != old) {
                N::Write32(w + kWeaponZabPack, list);  // the uPlWep's reference now (its dtor releases it)
                if (old != 0) N::Call(ctx, kRelease, {old});
            } else if (list != 0) {
                N::Call(ctx, kRelease, {list});
            }
            N::Log("roster: %s hanbei.weapon: 固有奥義 pack %d (body %08X) -> weapon pack 5 %08X (was %08X)\n", c.character, z,
                   bodyZab, list, old);
            break;
        }
    }
    // the twin of the body's layer-0 motion (the mirror played it), else the folded sword
    const uint16_t body = Motion(self);
    const uint32_t found = N::Call(ctx, kFindMotion, {w, body});
    // a motion entry (+0 tracks, +4 track count): an empty filler slot is no twin (B4S: no motion -> #255)
    const bool twin = found != 0 && (WeaponMode() == Mode::kRoot || !Memory::Contains(found, 8u) || N::Read32(found + 4u) != 0);
    bool rootSpace = twin;
    if (!twin && WeaponMode() != Mode::kNoFold && N::Call(ctx, kFindMotion, {w, kFolded}) != 0) {
        rootSpace = true;
        if (Motion(w) != kFolded) {
            CallF3(ctx, Vt(w, 0x58u), {w, 0u, kFolded, 0u}, kFoldBlend, 0.0f, 1.0f);
            if (StatesLog() && seen.folds < 40) {
                ++seen.folds;
                N::Log("roster: %s hanbei.weapon: body %u#%u has no weapon twin%s -> folded sword #255\n", c.character,
                       body >> 8, body & 0xFFu, found != 0 ? " (an empty slot)" : "");
            }
        }
    }
    N::Write32(w + kParent, self);
    // B4S: always the hand (joint 0 of every wp032_00 motion is the identity); =root: the old root-space placement
    const bool inRoot = rootSpace && WeaponMode() == Mode::kRoot;
    N::Write32(w + kParentJoint, inRoot ? 0xFFFFFFFFu : kHandJoint);
    if (rootSpace) {
        // Kanbei's own "twin found" path: his ball chain off (its state byte 0, its anchor -1) while a motion places it
        const uint32_t chain = N::Read32(w + kChain);
        if (chain != 0 && Memory::Contains(chain + 0x30u, 0x1360u)) {
            N::Write32(chain + 0x38u, N::Read32(chain + 0x38u) & 0x00FFFFFFu);
            N::Write32(chain + 0x30u + 0x1358u, 0xFFFFFFFFu);
        }
    }
    N::Call(ctx, kOwnerUpdated, {w, 1u});
    N::Call(ctx, Vt(w, 0x3Cu), {w});  // its motion
    N::Call(ctx, Vt(w, 0x40u), {w});  // its calc (uPlWep 0x80553474: parent transform)
    N::Call(ctx, Vt(w, 0x4Cu), {w});
    ctx->gpr[3] = r3;
}

}  // namespace

ROSTER_SLOT_NATIVE("hanbei.weapon", HanbeiWeapon)
