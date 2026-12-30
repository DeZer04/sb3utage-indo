// A model whose header names fewer materials or draws than it has (home-made models of texture and character mods: "own texture for
// this part" of our own Mod Studio made such ones).
//
// A model file is a header, a few tables and an MDL0. Three numbers of the header are the lengths of lists in the MDL0, in every one
// of the game's own models: +0x08 the materials, +0x28 the entries of "DrawOpa", +0x2C those of "DrawXlu". The game makes its own
// lists as long as the header says, but goes through the MDL0's to their end:
// - The materials are made by the loader (rModel's, 0x806CB978: list at +0x64, one word for each from the header's table +0x144) and
//   copied when a figure gets the model (0x8074ADC8, its list at +0x160).
// - While a figure fades (near the camera, a body that goes) its draws are sorted anew, solid or not, in 0x80752B7C: every entry is
//   copied into one of two buffers of (+0x28 + +0x2C) * 8 + 1 bytes (0x806B0CB0), by a flag of the entry's material.
// With numbers that are too small it reads a material behind the end of the list and writes past the buffer, into whatever the heap
// holds there; the game stops minutes later at some other place (a player's log, 2026-12-26).
// So after the loader the numbers are compared with the MDL0's, and where they are too small they are put right, with the materials
// that are missing. The game does this, then: everything that comes later is as with a right model. A right model is only read.
// In a co-op session it waits for the next kSimVersion (NetplayCompat::CourseMayDiffer): a 1.0.9 on the other side goes on with the
// small lists, and a heap that is laid out otherwise is "out of sync" from the first such model on. BASARA_MODEL_COUNTS=0: off.
#include "utage_model_counts.h"

#include "abi_bridge.h"
#include "memory.h"
#include "netplay_compat.h"
#include "ppc_runtime.h"
#include "runtime_log.h"

#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <initializer_list>
#include <mutex>
#include <string>
#include <unordered_set>

namespace UtageModelCounts {
namespace {

constexpr uint32_t kLoad = 0x806CB978u;                                                      // bool rModel::load(this, stream), from its vtable only
constexpr uint32_t kPath = 4u, kPathBytes = 64u, kData = 0x60u, kMaterialList = 0x64u;       // rModel
constexpr uint32_t kMaterials = 0x08u, kOpaque = 0x28u, kOthers = 0x2Cu, kMdl0 = 0x158u;     // its header
constexpr uint32_t kMdl0Magic = 0x4D444C30u, kMdl0Version = 11u, kMdl0Lists = 0x10u, kMdl0Materials = 0x30u;  // (its offsets count from itself)
constexpr uint32_t kHeapPtr = 0x808F3F60u, kMaterialClass = 0x809BDF58u;                     // the loader's heap; the class its materials are made of
constexpr uint32_t kMostEntries = 0x4000u, kMostMaterials = 255u;                            // (a material's number is one byte)

uint32_t Word(uint32_t at) { return Memory::Contains(at, 4u) ? Memory::Read32(at) : 0u; }

// A function of the game, with the registers of the caller as they were afterwards.
uint32_t Call(CpuContext* ctx, uint32_t fn, std::initializer_list<uint32_t> args) {
    if (fn == 0 || !Memory::Contains(static_cast<uint32_t>(ctx->gpr[1]) - 0x80u, 0x80u)) return 0;
    uint32_t gpr[13];
    for (uint32_t i = 0; i < 13; ++i) gpr[i] = static_cast<uint32_t>(ctx->gpr[i]);
    const uint32_t cr = ctx->cr, lr = ctx->lr, ctr = ctx->ctr, xer = ctx->xer, frame = (gpr[1] - 0x40u) & ~0xFu;
    Memory::Write32(frame, gpr[1]);  // the back chain
    ctx->gpr[1] = frame;
    uint32_t r = 3;
    for (uint32_t a : args) ctx->gpr[r++] = a;
    InvokeIndirectCpu(fn, ctx);
    const uint32_t result = static_cast<uint32_t>(ctx->gpr[3]);
    for (uint32_t i = 0; i < 13; ++i) ctx->gpr[i] = gpr[i];
    ctx->cr = cr;
    ctx->lr = lr;
    ctx->ctr = ctr;
    ctx->xer = xer;
    return result;
}
uint32_t CallOf(CpuContext* ctx, uint32_t object, uint32_t slot, std::initializer_list<uint32_t> args) { return Call(ctx, Word(Word(object) + slot), args); }

// The entries of a list of the MDL0 (0: no such list, or one without an end), eight bytes each until one begins with 1, as the game
// walks it. `list` gets its place.
uint32_t Entries(uint32_t mdl0, const char* name, uint32_t& list) {
    list = 0;
    const uint32_t offset = Word(mdl0 + kMdl0Lists), group = mdl0 + offset, count = offset != 0 ? Word(group + 4u) : 0u;
    const uint32_t length = static_cast<uint32_t>(std::strlen(name)) + 1u;
    for (uint32_t i = 1; i <= count && i < 256u; ++i) {  // a ResDic: its size, the number of entries, one in front, then those (16 bytes each)
        const uint32_t entry = group + 8u + 16u * i, text = group + Word(entry + 8u), data = Word(entry + 12u);
        if (data == 0 || !Memory::Contains(text, length)) continue;
        bool same = true;
        for (uint32_t k = 0; same && k < length; ++k) same = Memory::Read8(text + k) == static_cast<uint8_t>(name[k]);
        if (!same) continue;
        uint32_t n = 0;
        while (n < kMostEntries && Memory::Contains(group + data + 8u * n, 8u) && Memory::Read8(group + data + 8u * n) != 1u) ++n;
        if (n == kMostEntries || !Memory::Contains(group + data + 8u * n, 1u)) return 0;
        list = group + data;
        return n;
    }
    return 0;
}

std::string PathOf(uint32_t model) {
    std::string s;
    for (uint32_t i = 0; i < kPathBytes && Memory::Contains(model + kPath + i, 1u); ++i) {
        const uint8_t c = Memory::Read8(model + kPath + i);
        if (c == 0) break;
        s.push_back(c >= 0x20u && c < 0x7Fu ? static_cast<char>(c) : '?');
    }
    return s;
}

// The materials from `have` on, as the loader makes them (0x806CBC58..0x806CBD94). The header's table has no word for them (behind
// its end lies another table); in the game's models that word is 0x01000000, with 0x100 for a material whose draws are in "DrawXlu".
bool MoreMaterials(CpuContext* ctx, uint32_t model, uint32_t have, uint32_t want, uint32_t xlu, uint32_t nXlu) {
    const uint32_t heap = Word(kHeapPtr), old = Word(model + kMaterialList);
    const uint32_t other = Word(kMaterialClass + 0xCu), cls = other != 0 ? other : kMaterialClass;
    if (heap == 0 || (old == 0 && have != 0)) return false;
    const uint32_t list = CallOf(ctx, heap, 0x1Cu, {heap, 4u * want, 0x10u});
    if (list == 0 || !Memory::Contains(list, 4u * want)) return false;
    for (uint32_t i = 0; i < have; ++i) Memory::Write32(list + 4u * i, Word(old + 4u * i));
    for (uint32_t i = have; i < want; ++i) {
        const uint32_t material = CallOf(ctx, cls, 0xCu, {cls});
        if (material == 0 || !Memory::Contains(material, 0x18u)) {  // no memory left: as it was
            CallOf(ctx, heap, 0x20u, {heap, list});
            return false;
        }
        uint32_t word = 0x01000000u;
        for (uint32_t k = 0; k < nXlu; ++k) {
            if ((static_cast<uint32_t>(Memory::Read8(xlu + 8u * k + 1u)) << 8 | Memory::Read8(xlu + 8u * k + 2u)) == i) word = 0x01000100u;
        }
        uint32_t marks = (Word(material + 0x10u) & 0x00FFFFFFu) | i << 24, kind = Word(material + 0x14u);
        if (((kind ^ word) & 0xFFFF0000u) != 0) marks |= 0x00800000u;
        Memory::Write32(material + 0x10u, marks | 0x00400000u);
        Memory::Write32(material + 0x14u, (kind & 0xFFu) | (word & 0xFFFFFF00u));
        Memory::Write32(list + 4u * i, material);
    }
    Memory::Write32(model + kMaterialList, list);
    if (old != 0) CallOf(ctx, heap, 0x20u, {heap, old});
    return true;
}

void PutRight(CpuContext* ctx, uint32_t model) {
    const uint32_t data = Word(model + kData), mdl0 = Word(data + kMdl0);
    if (data == 0 || Word(mdl0) != kMdl0Magic || Word(mdl0 + 8u) != kMdl0Version) return;
    const uint32_t had[3] = {Word(data + kMaterials), Word(data + kOpaque), Word(data + kOthers)};
    uint32_t opa = 0, xlu = 0;
    const uint32_t offset = Word(mdl0 + kMdl0Materials);
    const uint32_t real[3] = {offset != 0 ? Word(mdl0 + offset + 4u) : 0u, Entries(mdl0, "DrawOpa", opa), Entries(mdl0, "DrawXlu", xlu)};
    if (real[0] <= had[0] && real[1] <= had[1] && real[2] <= had[2]) return;
    // the missing materials first: without them more draws would only be more reads behind the list
    const bool done = real[0] <= had[0] || (real[0] <= kMostMaterials && MoreMaterials(ctx, model, had[0], real[0], xlu, real[2]));
    if (done) {
        Memory::Write32(data + kMaterials, std::max(had[0], real[0]));
        Memory::Write32(data + kOpaque, std::max(had[1], real[1]));
        Memory::Write32(data + kOthers, std::max(had[2], real[2]));
    }
    static std::mutex s_mutex;
    static std::unordered_set<std::string> s_told;
    const std::string path = PathOf(model);
    const std::lock_guard<std::mutex> lock(s_mutex);
    if (s_told.size() < 64 && s_told.insert(path).second) {
        RT_LOGF(RT_TAG_MOD, "model %s: its numbers were too small (materials %u, solid draws %u, others %u; real %u, %u, %u): %s\n", path.c_str(),
                had[0], had[1], had[2], real[0], real[1], real[2], done ? "put right" : "LEFT AS THEY ARE");
    }
}

const RawDispatchRecord* g_original = nullptr;
void LoadHook(CpuContext* ctx) {
    const uint32_t model = static_cast<uint32_t>(ctx->gpr[3]);
    {
        PpcNonvolatileGprGuard gprs(ctx, g_original->preserveNonvolatileGprs);
        PpcNonvolatileFprGuard fprs(ctx, g_original->nonvolatileFprWriteMask);
        g_original->entry(ctx);
    }
    if ((ctx->gpr[3] & 0xFFu) != 0 && NetplayCompat::CourseMayDiffer()) PutRight(ctx, model);
}
const RawDispatchRecord kLoadRecord{kLoad, &LoadHook, kPpcAllNonvolatileFprMask, false};

} // namespace

void Install() {
    static bool s_done = false;
    if (s_done) return;  // always: files laid into a patch folder by hand are not in the list of mods
    s_done = true;
    if (const char* e = std::getenv("BASARA_MODEL_COUNTS"); e != nullptr && e[0] == '0') return;
    const auto* table = g_publishedStaticIndirectDispatchTable.load(std::memory_order_acquire);
    g_original = table != nullptr ? FindStaticIndirectDispatchEntryFast(table, kLoad) : nullptr;
    if (g_original == nullptr) {
        RT_LOGF(RT_TAG_MOD, "models: the loader %08X is not in the table: their numbers aren't looked at\n", kLoad);
        return;
    }
    TranslatedFunctionRegistry::SetRuntimeRedirect(&kLoadRecord);
    const size_t slot = ((kLoad >> 2) * 2654435761u) & (kIndirectDispatchCacheEntries - 1);
    g_indirectRawDispatchMemo[slot] = {};
    g_indirectResolvedDispatchMemo[slot] = {};
}

} // namespace UtageModelCounts
