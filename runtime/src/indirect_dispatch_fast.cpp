// Indirect-call dispatch (1.0.7): the exact generated-table lookup (a rank bitmap) that an indirect
// call whose target the memo does not hold uses instead of the per-page binary search.
#include "abi_bridge.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <new>

#include "runtime_log.h"

// A named namespace around the anonymous one: this file shares a unity batch with others.
namespace TranslatedDispatch {
namespace {

// One block per 64 instruction slots (256 bytes of guest code) over the generated table's range:
// bit i is set when the block's address + 4 * i is a table entry, and baseRank is the table index
// of the block's first entry, so an entry's index is baseRank plus the set bits below its own.
// 16 bytes, so a block never straddles a cache line.
struct RankBlock {
    uint64_t bits;
    uint32_t baseRank;
    uint32_t reserved;
};

constexpr uint32_t kBytesPerBlock = 64u * 4u;
// Utage's table covers 8.4 MiB of guest code: 33,525 blocks, 524 KiB. A table spread much wider than
// that keeps the binary search instead of a bitmap that would be mostly empty.
constexpr uint64_t kMaxBlocks = (uint64_t{16} << 20) / sizeof(RankBlock);

// Set by Initialize before Finalize publishes the registry, and only read by lookups that saw that
// publication.
const StaticIndirectDispatchTable* g_rankTable = nullptr;
const RawDispatchRecord* g_rankEntries = nullptr;
const RankBlock* g_rankBlocks = nullptr;
uint32_t g_rankBase = 0;
uint32_t g_rankSpan = 0;  // bytes of guest address space the blocks cover

bool EnvIsOne(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr && std::strcmp(value, "1") == 0;
}

bool EnvIsZero(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr && std::strcmp(value, "0") == 0;
}

const RawDispatchRecord* FindExact(uint32_t address) noexcept {
    // Below the base wraps to a large offset: both ends are one compare.
    const uint32_t offset = address - g_rankBase;
    if (offset >= g_rankSpan) {
        return nullptr;
    }
    const RankBlock& block = g_rankBlocks[offset / kBytesPerBlock];
    const uint32_t bit = (offset >> 2) & 63u;
    if (((block.bits >> bit) & 1u) == 0) {
        return nullptr;
    }
    const uint64_t below = block.bits & ((uint64_t{1} << bit) - 1u);
    const RawDispatchRecord* record =
        &g_rankEntries[block.baseRank + static_cast<uint32_t>(__builtin_popcountll(below))];
    // A target that is not 4-byte aligned lands on the bit of the entry just below it; the search
    // finds nothing for it, and neither does this.
    return record->address == address ? record : nullptr;
}

const RawDispatchRecord* FindEntry(const StaticIndirectDispatchTable* table, uint32_t address) noexcept {
    if (table != nullptr && table == g_rankTable) {
        return FindExact(address);
    }
    return FindStaticIndirectDispatchEntry(table, address);
}

// Finalize has validated the table: entries sorted, unique and 4-byte aligned.
bool BuildRankIndex(const StaticIndirectDispatchTable* table, uint64_t& blockCount) {
    const RawDispatchRecord* entries = table->entries;
    const size_t count = table->entryCount;
    const uint32_t base = entries[0].address & ~(kBytesPerBlock - 1u);
    blockCount = (uint64_t{entries[count - 1].address} - base) / kBytesPerBlock + 1u;
    if (blockCount > kMaxBlocks || count > UINT32_MAX) {
        return false;
    }
    // Kept for the whole run, like the registry.
    auto* blocks = new (std::nothrow) RankBlock[blockCount]();
    if (blocks == nullptr) {
        return false;
    }
    for (size_t i = 0; i < count; ++i) {
        const uint32_t offset = entries[i].address - base;
        RankBlock& block = blocks[offset / kBytesPerBlock];
        // Ascending addresses: a block's first entry is the first one seen.
        if (block.bits == 0) {
            block.baseRank = static_cast<uint32_t>(i);
        }
        block.bits |= uint64_t{1} << ((offset >> 2) & 63u);
    }
    g_rankBlocks = blocks;
    g_rankEntries = entries;
    g_rankBase = base;
    g_rankSpan = static_cast<uint32_t>(blockCount * kBytesPerBlock);
    g_rankTable = table;
    return true;
}

// BASARA_DISPATCH_SELFTEST=1: the bitmap against the binary search for every instruction slot in its
// range and the halfword between each two, and a few addresses outside it. Returns the mismatches.
uint64_t SelfTest(const StaticIndirectDispatchTable* table, uint64_t& checked) {
    uint64_t mismatches = 0;
    checked = 0;
    const auto compare = [&](uint32_t address) {
        ++checked;
        const RawDispatchRecord* exact = FindExact(address);
        const RawDispatchRecord* searched = FindStaticIndirectDispatchEntry(table, address);
        if (exact == searched) {
            return;
        }
        if (mismatches < 8) {
            RT_LOGF(RT_TAG_RUNTIME, "dispatch self-test: 0x%08X gives entry %lld from the bitmap, %lld from the search\n",
                    address, exact ? static_cast<long long>(exact - table->entries) : -1LL,
                    searched ? static_cast<long long>(searched - table->entries) : -1LL);
        }
        ++mismatches;
    };
    const uint64_t end = uint64_t{g_rankBase} + g_rankSpan;
    for (uint64_t address = g_rankBase; address < end; address += 2) {
        compare(static_cast<uint32_t>(address));
    }
    compare(g_rankBase - 4u);
    compare(static_cast<uint32_t>(end));
    compare(0u);
    compare(0xFFFFFFFCu);
    return mismatches;
}

void Initialize(const StaticIndirectDispatchTable* table) {
    char exactState[160];
    if (table == nullptr) {
        std::snprintf(exactState, sizeof(exactState), "unavailable (no generated table)");
    } else if (EnvIsZero("BASARA_DISPATCH_EXACT")) {
        std::snprintf(exactState, sizeof(exactState), "off (BASARA_DISPATCH_EXACT=0: binary search)");
    } else {
        uint64_t blocks = 0;
        if (!BuildRankIndex(table, blocks)) {
            std::snprintf(exactState, sizeof(exactState), "unavailable (%llu blocks for the table's range)",
                          static_cast<unsigned long long>(blocks));
        } else {
            std::snprintf(exactState, sizeof(exactState), "on (%llu blocks, %llu KiB)",
                          static_cast<unsigned long long>(blocks),
                          static_cast<unsigned long long>(blocks * sizeof(RankBlock) / 1024u));
            if (EnvIsOne("BASARA_DISPATCH_SELFTEST")) {
                uint64_t checked = 0;
                const uint64_t mismatches = SelfTest(table, checked);
                RT_LOGF(RT_TAG_RUNTIME, "dispatch self-test: %llu addresses, %llu mismatches%s\n",
                        static_cast<unsigned long long>(checked), static_cast<unsigned long long>(mismatches),
                        mismatches != 0 ? ": the exact lookup is off for this run" : "");
                if (mismatches != 0) {
                    g_rankTable = nullptr;
                    std::snprintf(exactState, sizeof(exactState), "off (the self-test found mismatches)");
                }
            }
        }
    }
    RT_LOGF(RT_TAG_RUNTIME, "dispatch: exact table lookup %s\n", exactState);
}

} // namespace
} // namespace TranslatedDispatch

const RawDispatchRecord* FindStaticIndirectDispatchEntryFast(const StaticIndirectDispatchTable* table,
                                                             uint32_t address) noexcept {
    return TranslatedDispatch::FindEntry(table, address);
}

void InitializeIndirectDispatchFastPaths(const StaticIndirectDispatchTable* table) {
    TranslatedDispatch::Initialize(table);
}
