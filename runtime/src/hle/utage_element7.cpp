// Element 7: Basara 4 Sumeragi's 7th element ("AttrShake", 揺れ: a quake) as a new element of Utage, for the extra
// characters (utage_roster.cpp) whose own rPlParam record carries mAtkAttr 7 (Ashikaga Yoshiteru). Research notes:
//
//
// Utage numbers its elements 1 fire, 2 lightning, 3 dark, 4 light, 5 ice, 6 wind; a hit's element is its attacker's
// (uActor +0x874, copied at init from rPlParam.mAtkAttr), it procs at the attacker's chance (uPlayer +0x1364, from the
// weapon's element level), and a proc sets damage info flag 0x200. Element 7 already passes the game's code without
// harm (every switch on the element ends in its default), except in two tables it indexes past their six entries:
// - the hit spark of a proc (0x801A8CAC: rows of 8 words at 0x8087CC68 + 0x20 * row, word 7 a padding 0 = common spark
//   row 0): its padding words get 0x62, the game's own "no spark" (0x801255C4 then plays neither spark nor element SE);
//   written at element 7's first proc, never read for elements 0..6;
// - the select screen status panel's frame table (0x80844C48[7] = text bytes): the icon is put in place below.
// What element 7 does, natively, only when the proc's element is 7 (the gate of every path here):
// - the proc (the element status function 0x80124CA8, entered for every proc; element 7 falls through its switches):
//   B4S's plcommon mAttrShake values: camera shake 5.0 for 20 frames (uBasaraCamera::setShake 0x801514C4 on the
//   attacker's camera, and the victim's when it is a player); the character's own hit effect (B4S cm062: rocks + ground
//   crack) at the victim; two area hits at the victim from the character's own attack tables (B4S commonDamage 100/101
//   converted into its IDX, moveset.toml [element7] hits): one uShellPl each (the game's invisible attack carrier for
//   players) placed where the victim stands, its row in the character's own table (the roster runs the shell's init
//   in its own names); an SE on the victim's bank. The shells' own hits never proc again (no cascade).
// - the element icon (select status panel, stage list header / versus, equip): element 7's own icon texture
//   (nativeWii/roster/element7.arc, member roster\element7\icon, 128x128 laid out like the atlas common_008 with the
//   icon in cell 0) put on the pane while element 7 shows, the atlas put back as soon as the pane shows another element.
//   No icon file: the pane is hidden (the game's own rule for an element it has no icon for).
// The overrides (0x8014A48C, 0x80057318, 0x802AEC64, 0x802B6D18) are the game's code for every other call.
//
// PC test switches: BASARA_E7_TEST_PROC=1 sets a roster player's element chance to 1.0 every frame head (every hit
// procs), =2 every human player's (the game's own elements of a vanilla character: the regression check);
// BASARA_E7_SE=<id> the proc's SE id (victim's bank).
#include "utage_roster.h"

#include "abi_bridge.h"
#include "hle_stubs.h"
#include "memory.h"
#include "ppc_runtime.h"
#include "runtime_log.h"

#include <toml.hpp>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <initializer_list>
#include <iterator>
#include <string>
#include <unordered_map>
#include <vector>

extern "C" const char* DVDResolveHostPathForTest(const char* dvdPath);

namespace UtageElement7 {
namespace {

constexpr uint32_t kElement = 7u;
// The hit spark rows' padding words (index 7) and the game's "no spark" type.
constexpr uint32_t kSparkPadding[4] = {0x8087CC84u, 0x8087CCA4u, 0x8087CCC4u, 0x8087CCE4u};
constexpr uint32_t kNoSpark = 0x62u;
// The proc: 0x80124CA8(victim r29, damage info r30) calls 0x8014A48C (uActorInfo +0x218 = f1) before its element switch.
constexpr uint32_t kStatusCallReturn = 0x80124D10u;
// The damage info's hitter shell: +0x28 for any uShell-derived hitter (uShellPl too, 0x80116D44), +0x2C for a uShellHit
// only (0x80116F74).
constexpr uint32_t kInfoFlags = 0x0u, kInfoElement = 0xCu, kInfoAttackerActor = 0x1Cu, kInfoAttackerPlayer = 0x20u,
                   kInfoHitterShell = 0x28u, kInfoShell = 0x2Cu;
// The game's queued direct hit (grabs, throws, wall hits: 0x801A86FC): 0x80120858(victim, hitter, ATK record, attack
// data resource, b51, b52, b53) -> victim +0xE44 hitter, +0xE48 ATK, +0xE4C resource, +0xE50 = 1, +0xE51..E53; the
// victim's update takes it past its invulnerability (+0xE40, the muteki every accepted hit sets: 0x8011DC20) and its
// one-hit-a-frame slot (0x8012051C fills it). b51 = 1: element 0 for that hit (no new proc), b52 = 1: knocked along the
// hitter's facing, b53 = 1: dropped if the victim cannot be damaged (0x8013A190). Its IDX row -> attack index as
// 0x801A2188 does (0x8007C558 (IDX table, row) -> +0xC -> +0xC), the gate 0x80136228 (victim, hitter, index, 0).
constexpr uint32_t kQueueHit = 0x80120858u, kIdxEntry = 0x8007C558u, kIdxCount = 0x8007C594u, kHitGate = 0x80136228u;
// Camera: 0x800ECF54(sMediator, slot) -> uBasaraCamera; setShake(camera, mode, width f1, frames f2) (mode 1: width <= 8).
constexpr uint32_t kMediatorPtr = 0x808F3498u, kCameraOfSlot = 0x800ECF54u, kSetShake = 0x801514C4u;
constexpr uint32_t kPlayerSlot = 0x1140u;  // uPlayer: its player slot
// Effects: 0x800C88C0(manager, collection, row, quaternion*, position*, mask, -1, line, [sp+8] owner, [sp+0xC] 0).
constexpr uint32_t kEffectManagerPtr = 0x808F3FC0u, kSpawnWorld = 0x800C88C0u, kEffectLine = 0x1Cu;
// Shells: 0x801105F8(sShell, DTI, owner, 4, 0x1A) -> unit (setOwner inside). uShellPl (DTI 0x80923910, the game's
// invisible attack carrier for players): +0x8B4 attack row (its owner's table, added at its first
// update), +0x8DC a 2nd row (0 none), +0x8B8 mode (2: the position written here), +0x8BC life (frames), +0x30 position,
// +0x40 rotation, +0x828 its attack object. Its init (0x804F5F74) binds actorParam\\plNNN\\plNNN's tables by the
// owner's base id: the roster runs it in an extra character's own names (utage_roster.cpp ShellInitHook), so the
// character's own IDX rows are bound, a vanilla actor of its base in the battle or not.
constexpr uint32_t kShellManagerPtr = 0x808F34C8u, kMakeShell = 0x801105F8u, kDtiShellPl = 0x80923910u;
// Sounds: 0x800D28F0(sSound, bank, id, actor, actor, -1, 0, 0); bank = actor +0x7B8.
constexpr uint32_t kSoundPtr = 0x808F4014u, kPlaySe = 0x800D28F0u, kSeBank = 0x7B8u;
constexpr uint32_t kDefaultSe = 0x187u;  // the reaction's heavy crunch (0x80125808)
// Resources and textures.
constexpr uint32_t kResourcePtr = 0x808F3FF8u, kGetResource = 0x800D0FB4u, kRelease = 0x806A8BB8u, kAddRef = 0x806A8BACu;
constexpr uint32_t kDtiArchive = 0x809BE5B8u, kDtiTexture = 0x809BE9B8u;
// UI panes (the pane objects of a layout: +9 visible, +0x28 rTexture, +0x40..+0x4C UV window, +0xD0..+0xDC the cell,
// +0x1F8 = the texture's +0x6C, as 0x8005FF50 sets it); a view's panes: +0x34 count, +0x40 array.
constexpr uint32_t kSetVisible = 0x8015825Cu, kSetFrame = 0x80158A6Cu;
constexpr uint32_t kSelectPanelFrameReturn = 0x802A4314u;  // 0x802A4080's 0x80057318 call (element at sp+0x18C)
constexpr uint32_t kHeaderFrames = 0x80845198u, kEquipFrames = 0x8084560Cu, kSelectFrames = 0x80844C48u;

uint32_t Guest32(uint32_t addr) {
    uint32_t value = 0;
    return Memory::TryRead32(addr, value) ? value : 0u;
}

float GuestF32(uint32_t addr) {
    const uint32_t bits = Guest32(addr);
    float f = 0.0f;
    std::memcpy(&f, &bits, 4);
    return f;
}

void WriteF32(uint32_t addr, float f) {
    uint32_t bits = 0;
    std::memcpy(&bits, &f, 4);
    Memory::Write32(addr, bits);
}

bool EnvOn(const char* name) {
    const char* e = std::getenv(name);
    return e != nullptr && *e != 0 && std::strcmp(e, "0") != 0;
}

// Everything a native here may change of the caller's registers, kept: the overridden functions are leaves (or
// change nothing but memory and r3), their callers may count on it.
struct SavedRegs {
    CpuContext* ctx;
    uint32_t gpr[32];
    PPC_FPR fpr[32];
    uint32_t cr, lr, ctr, xer, fpscr;
    explicit SavedRegs(CpuContext* c) : ctx(c) {
        std::memcpy(gpr, ctx->gpr, sizeof(gpr));
        std::memcpy(fpr, ctx->fpr, sizeof(fpr));
        cr = ctx->cr;
        lr = ctx->lr;
        ctr = ctx->ctr;
        xer = ctx->xer;
        fpscr = ctx->fpscr;
    }
    ~SavedRegs() {
        std::memcpy(ctx->gpr, gpr, sizeof(gpr));
        std::memcpy(ctx->fpr, fpr, sizeof(fpr));
        ctx->cr = cr;
        ctx->lr = lr;
        ctx->ctr = ctr;
        ctx->xer = xer;
        ctx->fpscr = fpscr;
    }
    SavedRegs(const SavedRegs&) = delete;
    SavedRegs& operator=(const SavedRegs&) = delete;
};

// A game function on the guest stack below the caller's frame, arguments r3.. (and f1..), stack words from [sp+8].
uint32_t Call(CpuContext* ctx, uint32_t fn, std::initializer_list<uint32_t> args, std::initializer_list<float> fargs = {},
              std::initializer_list<uint32_t> stack = {}) {
    if (ctx == nullptr || fn == 0 || !Memory::Contains(static_cast<uint32_t>(ctx->gpr[1]) - 0x80u, 0x80u)) return 0;
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t frame = (sp - 0x40u) & ~0xFu;
    Memory::Write32(frame, sp);  // the back chain
    uint32_t at = frame + 8u;
    for (uint32_t w : stack) {
        Memory::Write32(at, w);
        at += 4u;
    }
    ctx->gpr[1] = frame;
    uint32_t r = 3;
    for (uint32_t a : args) ctx->gpr[r++] = a;
    int f = 1;
    for (float v : fargs) ctx->fpr[f++].d = static_cast<double>(v);
    InvokeIndirectCpu(fn, ctx);
    const uint32_t result = static_cast<uint32_t>(ctx->gpr[3]);
    ctx->gpr[1] = sp;
    return result;
}

uint32_t CallWithString(CpuContext* ctx, uint32_t fn, const std::string& s, std::initializer_list<uint32_t> before,
                        uint32_t after) {
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t str = (sp - 0x80u - static_cast<uint32_t>(s.size()) - 1u) & ~0xFu;
    for (size_t i = 0; i < s.size(); ++i) Memory::Write8(str + static_cast<uint32_t>(i), static_cast<uint8_t>(s[i]));
    Memory::Write8(str + static_cast<uint32_t>(s.size()), 0);
    ctx->gpr[1] = str - 0x10u;
    const std::vector<uint32_t> b(before);
    const uint32_t result = b.size() == 2 ? Call(ctx, fn, {b[0], b[1], str, after}) : 0u;
    ctx->gpr[1] = sp;
    return result;
}

// ---- data: moveset.toml [element7] of the character ----
struct Quake {
    bool loaded = false;
    int eco = 0, row = -1;            // its own hit effect: collection 1 or 2 of its own, row
    std::vector<int> hits;            // IDX entries of its own attack tables, one victim-centred hit shell each
    float shakeWidth = 5.0f, shakeFrames = 20.0f, shellLife = 6.0f;
    int se = -1;
};
std::unordered_map<std::string, Quake> g_quake;

const Quake& QuakeOf(const UtageRoster::ActorCharacter& ac) {
    Quake& q = g_quake[ac.key];
    if (q.loaded) return q;
    q.loaded = true;
    const std::string path = ac.dir + "/moveset.toml";
    const char* host = DVDResolveHostPathForTest(path.c_str());
    if (host == nullptr) return q;
    try {
        const toml::value doc = toml::parse(std::filesystem::u8path(host));
        if (!doc.contains("element7")) return q;
        const toml::value& e = doc.at("element7");
        auto num = [&](const char* k, double d) {
            if (!e.contains(k)) return d;
            const toml::value& v = e.at(k);
            return v.is_floating() ? v.as_floating() : v.is_integer() ? static_cast<double>(v.as_integer()) : d;
        };
        q.eco = static_cast<int>(num("effect_eco", 0));
        q.row = static_cast<int>(num("effect_row", -1));
        q.shakeWidth = static_cast<float>(num("shake_width", 5.0));
        q.shakeFrames = static_cast<float>(num("shake_frames", 20.0));
        q.shellLife = static_cast<float>(num("hit_frames", 6.0));
        q.se = static_cast<int>(num("se", -1));
        if (e.contains("hits")) {
            for (const auto& h : e.at("hits").as_array()) {
                if (h.is_integer()) q.hits.push_back(static_cast<int>(h.as_integer()));
            }
        }
    } catch (const std::exception& ex) {
        RT_LOGF(RT_TAG_MOD, "element7: %s: moveset.toml [element7] not read (%s)\n", ac.key.c_str(), ex.what());
    }
    RT_LOGF(RT_TAG_MOD, "element7: %s: effect eco %d row %d, %zu area hits, shake %.1f x %.0f frames, SE %d\n",
            ac.key.c_str(), q.eco, q.row, q.hits.size(), q.shakeWidth, q.shakeFrames, q.se);
    return q;
}

// ---- the proc ----
uint32_t g_shells[16] = {};  // the last quake shells made (their hits never proc again)
uint32_t g_nextShell = 0;
int g_procs = 0;

bool OwnShell(uint32_t shell) {
    if (shell == 0) return false;
    for (uint32_t s : g_shells) {
        if (s == shell) return true;
    }
    return false;
}

// A quake shell the game has ended is forgotten at the next frame head (its memory may become another unit's): cUnit
// +4 bits 29-31, 1 new / 2 alive.
void SweepShells() {
    for (uint32_t& s : g_shells) {
        if (s == 0) continue;
        const uint32_t st = Guest32(s + 4u) >> 29;
        if (st != 1u && st != 2u) s = 0;
    }
}

uint32_t g_camera = 0;  // the last camera shaken (BASARA_E7_LOG: its shake state is logged)
void ShakeCamera(CpuContext* ctx, uint32_t slot, const Quake& q) {
    const uint32_t mediator = Guest32(kMediatorPtr);
    const uint32_t camera = mediator != 0 && slot < 2 ? Call(ctx, kCameraOfSlot, {mediator, slot}) : 0u;
    if (camera != 0) Call(ctx, kSetShake, {camera, 1u}, {q.shakeWidth, q.shakeFrames});
    if (camera != 0) g_camera = camera;
}

uint32_t SpawnAtVictim(CpuContext* ctx, const UtageRoster::ActorCharacter& ac, const Quake& q, uint32_t victim) {
    const int group = q.eco == 2 ? ac.collection2 : ac.collection;
    const uint32_t mgr = Guest32(kEffectManagerPtr);
    if (group < 0 || q.row < 0 || mgr == 0) return 0;
    // the position on the guest stack, below this frame: a block kept from the heap is not ours any more after a loaded state
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]), at = (sp - 0x80u - 0x20u) & ~0xFu;
    for (uint32_t k = 0; k < 3; ++k) Memory::Write32(at + 4u * k, Guest32(victim + 0x30u + 4u * k));
    WriteF32(at + 12u, 1.0f);
    ctx->gpr[1] = at - 0x10u;
    const uint32_t eff = Call(ctx, kSpawnWorld, {mgr, static_cast<uint32_t>(group), static_cast<uint32_t>(q.row), victim + 0x40u,
                                                 at, 1u, 0xFFFFFFFFu, kEffectLine}, {}, {0u, 0u});
    ctx->gpr[1] = sp;
    return eff;
}

uint32_t QuakeShell(CpuContext* ctx, uint32_t attacker, uint32_t victim, int idx, float life) {
    const uint32_t mgr = Guest32(kShellManagerPtr);
    if (mgr == 0 || idx < 0) return 0;
    const uint32_t shell = Call(ctx, kMakeShell, {mgr, kDtiShellPl, attacker, 4u, 0x1Au});
    if (shell == 0 || !Memory::Contains(shell, 0x8E0u)) return 0;  // 0: the 30-shell cap
    Memory::Write32(shell + 0x8B4u, static_cast<uint32_t>(idx));
    Memory::Write32(shell + 0x8DCu, 0u);
    Memory::Write32(shell + 0x8B8u, 2u);
    WriteF32(shell + 0x8BCu, life);
    // where the victim stands (position +0x30, rotation +0x40), free-standing: a shell never hits its parent (e3b: the
    // blown-away victims' parented form left the victim standing), and B4S's quake knocks the victim down too
    for (uint32_t k = 0; k < 0x20u; k += 4u) Memory::Write32(shell + 0x30u + k, Guest32(victim + 0x30u + k));
    WriteF32(shell + 0x3Cu, 1.0f);
    g_shells[g_nextShell++ % 16u] = shell;
    return shell;
}

// The proc's victim takes the quake's first area hit directly (queued, as the game's grabs do): its shells cannot hit
// it - the proc comes from the hit that just armed its muteki, and its own weapon writes the victim's hit slot last
// (static research). Returns the ATK index queued, -1 if none.
int DirectHit(CpuContext* ctx, uint32_t attacker, uint32_t victim, int idx) {
    const uint32_t atkObj = Guest32(attacker + 0x828u);
    const uint32_t idxTab = atkObj != 0 ? Guest32(atkObj + 0x174u) : 0u, res = atkObj != 0 ? Guest32(atkObj + 0x17Cu) : 0u;
    if (idxTab == 0 || res == 0 || idx < 0) return -1;
    if (idx >= static_cast<int>(Call(ctx, kIdxCount, {idxTab}))) return -2;
    const uint32_t e = Call(ctx, kIdxEntry, {idxTab, static_cast<uint32_t>(idx)});
    const uint32_t entry = e != 0 ? Guest32(e + 0xCu) : 0u;
    if (entry == 0) return -3;
    const uint32_t atkIdx = Guest32(entry + 0xCu);
    if (atkIdx >= Guest32(res + 0x60u)) return -4;
    const uint32_t rec = Guest32(Guest32(res + 0x64u) + 4u * atkIdx);
    if (rec == 0 || Guest32(rec + 0xCu) == 0) return -5;
    if (Call(ctx, kHitGate, {victim, attacker, atkIdx, 0u}) == 0) return -6;
    Call(ctx, kQueueHit, {victim, attacker, Guest32(rec + 0xCu), res, 1u, 1u, 1u});
    return static_cast<int>(atkIdx);
}

// BASARA_E7_LOG: the quake's shells and the camera watched for a few frame heads after a proc (the victim's HP and
// position, each shell's unit state, life +0x8BC, attack object and place; uBasaraCamera +0x15D shaking, +0x160 width,
// +0x164 frames left); a shell's hits are logged by Proc ("quake shell ... hit": the hit's element status entry, with
// BASARA_E7_TEST_PROC every hit).
struct Watch {
    uint32_t shells[4] = {};
    uint32_t victim = 0;  // its uActorInfo HP (+0x204) is logged too
    int frames = 0;
};
Watch g_watch;

void Proc(CpuContext* ctx) {
    const uint32_t victim = static_cast<uint32_t>(ctx->gpr[29]), info = static_cast<uint32_t>(ctx->gpr[30]);
    if (victim == 0 || info == 0 || Guest32(info + kInfoElement) != kElement) return;
    const uint32_t attacker = Guest32(info + kInfoAttackerPlayer) != 0 ? Guest32(info + kInfoAttackerPlayer)
                                                                         : Guest32(info + kInfoAttackerActor);
    if (OwnShell(Guest32(info + kInfoHitterShell)) || OwnShell(Guest32(info + kInfoShell))) {  // a quake's own: no cascade
        static const bool s_log = EnvOn("BASARA_E7_LOG");
        static int s_hits = 0;
        if (s_log && s_hits < 40) {
            ++s_hits;
            const uint32_t vi = Guest32(victim + 0x8B0u);
            RT_LOGF(RT_TAG_MOD, "element7: quake shell %08X hit %08X (HP %d)\n",
                    Guest32(info + kInfoHitterShell) != 0 ? Guest32(info + kInfoHitterShell) : Guest32(info + kInfoShell), victim,
                    vi != 0 ? static_cast<int>(Guest32(vi + 0x204u)) : -1);
        }
        return;
    }
    UtageRoster::ActorCharacter ac;
    if (!UtageRoster::CharacterOfActor(attacker, ac)) {
        RT_LOGF(RT_TAG_MOD, "element7: a proc of element 7 by %08X, not an extra character's actor: nothing done\n", attacker);
        return;
    }
    SavedRegs keep(ctx);
    for (uint32_t w : kSparkPadding) {
        if (Guest32(w) != kNoSpark) Memory::Write32(w, kNoSpark);
    }
    const Quake& q = QuakeOf(ac);
    ShakeCamera(ctx, static_cast<uint32_t>(ac.slot), q);
    if (const uint32_t vinfo = Guest32(victim + 0x8B0u); vinfo != 0 && (Guest32(vinfo + 0x24Cu) & 1u) != 0) {
        const uint32_t flags = Guest32(vinfo + 0x24Cu);  // a player victim (2P): its camera too
        const uint32_t vslot = (flags & 8u) != 0 ? 0u : (flags & 0x10u) != 0 ? 1u : 2u;
        if (vslot < 2 && vslot != static_cast<uint32_t>(ac.slot)) ShakeCamera(ctx, vslot, q);
    }
    const uint32_t eff = SpawnAtVictim(ctx, ac, q, victim);
    const int direct = q.hits.empty() ? -1 : DirectHit(ctx, attacker, victim, q.hits[0]);
    uint32_t shells[4] = {};
    int made = 0;
    for (int idx : q.hits) {  // their init runs in its own names (the roster's uShellPl hook): its own tables
        if (made < 4) shells[made++] = QuakeShell(ctx, attacker, victim, idx, q.shellLife);
    }
    static const int s_seEnv = [] {
        const char* e = std::getenv("BASARA_E7_SE");
        return e != nullptr ? static_cast<int>(std::strtol(e, nullptr, 0)) : -1;
    }();
    const int se = s_seEnv >= 0 ? s_seEnv : q.se >= 0 ? q.se : static_cast<int>(kDefaultSe);
    if (const uint32_t sound = Guest32(kSoundPtr); sound != 0 && se > 0) {
        Call(ctx, kPlaySe, {sound, Guest32(victim + kSeBank), static_cast<uint32_t>(se), victim, victim, 0xFFFFFFFFu, 0u, 0u});
    }
    g_watch = {};
    for (int k = 0; k < 4; ++k) g_watch.shells[k] = shells[k];
    g_watch.victim = victim;
    g_watch.frames = 12;
    if (++g_procs <= 40 || EnvOn("BASARA_E7_LOG")) {
        const uint32_t vi = Guest32(victim + 0x8B0u);
        RT_LOGF(RT_TAG_MOD, "element7: %s proc #%d on %08X (HP %d, flags %08X): shake %.1f/%.0f, effect %08X, direct hit "
                "%d (IDX %d), shells %08X %08X, SE %d\n", ac.key.c_str(), g_procs, victim,
                vi != 0 ? static_cast<int>(Guest32(vi + 0x204u)) : -1, Guest32(info + kInfoFlags), q.shakeWidth,
                q.shakeFrames, eff, direct, q.hits.empty() ? -1 : q.hits[0], shells[0], shells[1], se);
    }
}

// ---- the icon ----
uint32_t g_iconArchive = 0, g_icon = 0;
bool g_iconTried = false;
struct Swapped {
    uint32_t pane = 0, original = 0;  // the pane's own texture, one reference held here while the icon is on it
};
Swapped g_swapped[8];

uint32_t Icon(CpuContext* ctx) {
    if (g_iconTried) return g_icon;
    g_iconTried = true;
    const uint32_t resource = Guest32(kResourcePtr);
    if (resource == 0) return 0;
    if (DVDResolveHostPathForTest("/nativeWii/roster/element7.arc") == nullptr) {
        RT_LOGF(RT_TAG_MOD, "element7: no nativeWii/roster/element7.arc: element 7's icon panes stay hidden\n");
        return 0;
    }
    g_iconArchive = CallWithString(ctx, kGetResource, "roster\\element7", {resource, kDtiArchive}, 1u);
    if (g_iconArchive != 0) g_icon = CallWithString(ctx, kGetResource, "roster\\element7\\icon", {resource, kDtiTexture}, 0x80u);
    RT_LOGF(RT_TAG_MOD, "element7: icon archive %08X, texture %08X\n", g_iconArchive, g_icon);
    return g_icon;
}

// The pane gets the icon texture (its own kept), frame 0 of a 4-column grid (the atlas' cell size).
bool PutIcon(CpuContext* ctx, uint32_t pane) {
    const uint32_t icon = Icon(ctx);
    if (pane == 0 || icon == 0) return false;
    const uint32_t current = Guest32(pane + 0x28u);
    if (current != icon) {
        Swapped* slot = nullptr;
        for (Swapped& s : g_swapped) {
            if (s.pane == pane) slot = &s;
        }
        for (Swapped& s : g_swapped) {
            if (slot == nullptr && s.pane == 0) slot = &s;
        }
        if (slot == nullptr) return false;
        if (slot->pane == pane && slot->original != 0) Call(ctx, kRelease, {slot->original});  // stale (pane remade)
        slot->pane = pane;
        slot->original = current;  // the pane's reference, now ours
        Call(ctx, kAddRef, {icon});
        Memory::Write32(pane + 0x28u, icon);
        Memory::Write32(pane + 0x1F8u, Guest32(icon + 0x6Cu));
    }
    const uint32_t w = Guest32(pane + 0xD8u) - Guest32(pane + 0xD0u), h = Guest32(pane + 0xDCu) - Guest32(pane + 0xD4u);
    Memory::Write32(pane + 0x40u, 0u);
    Memory::Write32(pane + 0x48u, w);
    Memory::Write32(pane + 0x44u, 0u);
    Memory::Write32(pane + 0x4Cu, h);
    return true;
}

// The pane's own texture back when the icon is on it (any other frame set on it).
void Restore(CpuContext* ctx, uint32_t pane) {
    if (pane == 0 || g_icon == 0) return;
    for (Swapped& s : g_swapped) {
        if (s.pane != pane) continue;
        if (Guest32(pane + 0x28u) == g_icon) {
            Call(ctx, kRelease, {g_icon});
            Memory::Write32(pane + 0x28u, s.original);
            Memory::Write32(pane + 0x1F8u, s.original != 0 ? Guest32(s.original + 0x6Cu) : 0u);
        } else if (s.original != 0) {
            Call(ctx, kRelease, {s.original});  // the pane was remade meanwhile
        }
        s = {};
    }
}

uint32_t ViewPane(uint32_t view, uint32_t pane) {
    if (static_cast<int32_t>(pane) < 0 || Guest32(view + 0x34u) <= pane) return 0;
    return Guest32(Guest32(view + 0x40u) + 4u * pane);
}

// 0x80057318: as the game (below), with the panes element 7 showed.
void SetFrame(CpuContext* ctx) {
    const uint32_t pane = static_cast<uint32_t>(ctx->gpr[3]), frame = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t cols0 = static_cast<uint32_t>(ctx->gpr[5]);
    const uint32_t baseU = static_cast<uint32_t>(ctx->gpr[6]), baseV = static_cast<uint32_t>(ctx->gpr[7]);
    if (g_icon != 0) {
        const bool seven = ctx->lr == kSelectPanelFrameReturn &&
                           Guest32(static_cast<uint32_t>(ctx->gpr[1]) + 0x18Cu) == kElement &&
                           frame == Guest32(kSelectFrames + 4u * kElement);
        if (!seven) {
            SavedRegs keep(ctx);
            Restore(ctx, pane);
        }
    }
    if (ctx->lr == kSelectPanelFrameReturn && Guest32(static_cast<uint32_t>(ctx->gpr[1]) + 0x18Cu) == kElement &&
        frame == Guest32(kSelectFrames + 4u * kElement)) {
        // the select status panel with element 7 (0x80844C48 has no 8th entry): its icon, or the pane hidden
        SavedRegs keep(ctx);
        if (!PutIcon(ctx, pane)) Memory::Write8(pane + 9u, 0);
        return;
    }
    // the game's: the cell (+0xD0..+0xDC) moved to column frame % cols, row frame / cols
    const uint32_t w = Guest32(pane + 0xD8u) - Guest32(pane + 0xD0u), h = Guest32(pane + 0xDCu) - Guest32(pane + 0xD4u);
    const uint32_t cols = cols0 == 0 ? 1u : cols0;
    const uint32_t row = frame / cols, col = frame - row * cols;
    const uint32_t u = baseU + w * col, v = baseV + h * row;
    Memory::Write32(pane + 0x40u, u);
    Memory::Write32(pane + 0x48u, u + w);
    Memory::Write32(pane + 0x44u, v);
    Memory::Write32(pane + 0x4Cu, v + h);
}

void WatchFrame() {
    static const bool s_log = EnvOn("BASARA_E7_LOG");
    if (!s_log || g_watch.frames <= 0) return;
    --g_watch.frames;
    char line[640];
    const uint32_t v = g_watch.victim, vinfo = Guest32(v + 0x8B0u);
    const uint32_t vobj = Guest32(v + 0x828u);
    int at = std::snprintf(line, sizeof(line), "element7: watch: victim HP %d at (%.0f %.0f %.0f) muteki %.1f pending %u "
                           "ATK %08X slot %u hitter %08X class %u side %u; camera %08X shake %u width %.2f left %.1f;",
                           vinfo != 0 ? static_cast<int>(Guest32(vinfo + 0x204u)) : -1,
                           GuestF32(v + 0x30u), GuestF32(v + 0x34u), GuestF32(v + 0x38u), GuestF32(v + 0xE40u),
                           Memory::Read8(v + 0xE50u), Guest32(v + 0xE48u), vobj != 0 ? Memory::Read8(vobj + 0x25u) : 0u,
                           vobj != 0 ? Guest32(vobj + 0x90u) : 0u, vobj != 0 ? Guest32(vobj + 0x58u) : 0u,
                           vobj != 0 ? Guest32(vobj + 0x5Cu) : 0u, g_camera,
                           g_camera != 0 ? Memory::Read8(g_camera + 0x15Du) : 0u, GuestF32(g_camera + 0x160u),
                           GuestF32(g_camera + 0x164u));
    for (uint32_t sh : g_watch.shells) {
        if (sh == 0 || at <= 0 || at >= static_cast<int>(sizeof(line))) continue;
        // its attack object (+0x828): active hit records +0x124, its tables bound (IDX +0x174, shapes +0x178, attack
        // data +0x17C); its world matrix's translation (+0xD0)
        const uint32_t atk = Guest32(sh + 0x828u);
        at += std::snprintf(line + at, sizeof(line) - static_cast<size_t>(at), " shell %08X state %u life %.1f atk %08X "
                            "hits %u tables %d%d%d at (%.0f %.0f %.0f);", sh, Guest32(sh + 4u) >> 29,
                            GuestF32(sh + 0x8BCu), atk, atk != 0 ? Guest32(atk + 0x124u) : 0u,
                            atk != 0 && Guest32(atk + 0x174u) != 0, atk != 0 && Guest32(atk + 0x178u) != 0,
                            atk != 0 && Guest32(atk + 0x17Cu) != 0, GuestF32(sh + 0xD0u), GuestF32(sh + 0xD4u),
                            GuestF32(sh + 0xD8u));
    }
    RT_LOGF(RT_TAG_MOD, "%s\n", line);
}

}  // namespace

// A save state was loaded: the shells, the camera and the watched fight were of the memory before it.
void StateLoaded() {
    std::fill(std::begin(g_shells), std::end(g_shells), 0u);
    g_camera = 0;
    g_watch = {};
}

void FrameHead(CpuContext* ctx) {
    WatchFrame();
    SweepShells();
    static const int s_test = [] {
        const char* e = std::getenv("BASARA_E7_TEST_PROC");
        return e != nullptr ? std::atoi(e) : 0;
    }();
    static uint32_t s_logged[2] = {};
    (void)ctx;
    if (s_test <= 0) return;
    for (int slot = 0; slot < 2; ++slot) {
        const uint32_t actor = UtageRoster::PlayerActor(slot);
        if (actor == 0) continue;
        UtageRoster::ActorCharacter ac;
        const bool roster = UtageRoster::CharacterOfActor(actor, ac);
        if (s_test < 2 && !roster) continue;
        if (s_logged[slot] != actor) {
            s_logged[slot] = actor;
            RT_LOGF(RT_TAG_MOD, "element7: test: player %d's %s (%08X, element %u) element chance %.3f -> 1.0 each frame head\n",
                    slot + 1, roster ? ac.key.c_str() : "vanilla player", actor, Guest32(actor + 0x874u),
                    GuestF32(actor + 0x1364u));
        }
        static const bool s_log = EnvOn("BASARA_E7_LOG");
        static uint32_t s_frames = 0;
        if (s_log && slot == 0 && (++s_frames % 600u) == 0) {
            RT_LOGF(RT_TAG_MOD, "element7: test: player 1 %08X element %u chance %.3f (before the frame head's 1.0)\n", actor,
                    Guest32(actor + 0x874u), GuestF32(actor + 0x1364u));
        }
        WriteF32(actor + 0x1364u, 1.0f);
    }
}

}  // namespace UtageElement7

// ---- hooks ----
using namespace UtageElement7;

// uActorInfo::setX (0x8014A48C: stfs f1, 0x218(r3); blr; 14 callers): the game's store, and after the element status
// function's call (0x80124CA8, LR 0x80124D10: victim r29, damage info r30) element 7's proc.
extern "C" void UtageElement7StatusHook_HLE(CpuContext* ctx) {
    WriteF32(static_cast<uint32_t>(ctx->gpr[3]) + 0x218u, static_cast<float>(ctx->fpr[1].d));
    if (ctx->lr != kStatusCallReturn) return;
    const uint32_t element = Guest32(static_cast<uint32_t>(ctx->gpr[30]) + kInfoElement);
    static const bool s_log = EnvOn("BASARA_E7_LOG");
    static int s_seen = 0;
    if (s_log && s_seen < 60) {
        ++s_seen;
        RT_LOGF(RT_TAG_MOD, "element7: element status of %08X: element %u, info flags %08X, attacker %08X, shell %08X\n",
                static_cast<uint32_t>(ctx->gpr[29]), element, Guest32(static_cast<uint32_t>(ctx->gpr[30])),
                Guest32(static_cast<uint32_t>(ctx->gpr[30]) + kInfoAttackerPlayer),
                Guest32(static_cast<uint32_t>(ctx->gpr[30]) + kInfoShell));
    }
    if (element == kElement) Proc(ctx);
}
PPC_NATIVE_OVERRIDE_VOID(8014A48C, UtageElement7StatusHook_HLE, (CpuContext* ctx), (ctx));

// A pane's frame in a grid (0x80057318(pane, frame, columns, baseU, baseV), a leaf; 0x80158A6C ends in it): the game's,
// and element 7 on the select status panel.
extern "C" void UtageElement7SetFrame_HLE(CpuContext* ctx) { SetFrame(ctx); }
PPC_NATIVE_OVERRIDE_VOID(80057318, UtageElement7SetFrame_HLE, (CpuContext* ctx), (ctx));

// The element icon of uIdCommon's stage list header (pane 0x52) and the versus loadout (0x7B): 0x802AEC64(view, pane,
// element). The game: 1..6 the frame of table 0x80845198 in 4 columns, else the pane hidden; element 7: its icon.
extern "C" void UtageElement7HeaderIcon_HLE(CpuContext* ctx) {
    SavedRegs keep(ctx);
    const uint32_t view = static_cast<uint32_t>(ctx->gpr[3]), pane = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t element = static_cast<uint32_t>(ctx->gpr[5]);
    if (element == 0 || element > 6) {
        if (element == kElement && Icon(ctx) != 0) {
            Call(ctx, kSetVisible, {view, pane, 1u});
            if (PutIcon(ctx, ViewPane(view, pane))) return;
        }
        Call(ctx, kSetVisible, {view, pane, 0u});
        return;
    }
    Restore(ctx, ViewPane(view, pane));
    Call(ctx, kSetFrame, {view, pane, Guest32(kHeaderFrames + 4u * element), 4u, 0u, 0u});
}
PPC_NATIVE_OVERRIDE_VOID(802AEC64, UtageElement7HeaderIcon_HLE, (CpuContext* ctx), (ctx));

// The equip screen's weapon element icon: 0x802B6D18(view, pane, element). The game: 1..6 shown with the frame of table
// 0x8084560C, else hidden; element 7: its icon.
extern "C" void UtageElement7EquipIcon_HLE(CpuContext* ctx) {
    SavedRegs keep(ctx);
    const uint32_t view = static_cast<uint32_t>(ctx->gpr[3]), pane = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t element = static_cast<uint32_t>(ctx->gpr[5]);
    if (element - 1u > 5u) {
        if (element == kElement && Icon(ctx) != 0) {
            Call(ctx, kSetVisible, {view, pane, 1u});
            if (PutIcon(ctx, ViewPane(view, pane))) return;
        }
        Call(ctx, kSetVisible, {view, pane, 0u});
        return;
    }
    Call(ctx, kSetVisible, {view, pane, 1u});
    Restore(ctx, ViewPane(view, pane));
    Call(ctx, kSetFrame, {view, pane, Guest32(kEquipFrames + 4u * element), 4u, 0u, 0u});
}
PPC_NATIVE_OVERRIDE_VOID(802B6D18, UtageElement7EquipIcon_HLE, (CpuContext* ctx), (ctx));
