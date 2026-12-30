// Data/instruction/locked cache maintenance HLE.

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <chrono>
#include <iostream>

#include "abi_bridge.h"
#include "memory.h"
#include "hle_stubs.h"
#include "ppc_runtime.h"
#include "runtime_log.h"
#include "hle/gx/gx_internal.h"

// ============================================================================
// Data cache maintenance (DCInvalidate/Flush/Store)
// These touch hardware on console; on host we fast-path them to avoid huge
// translated loops while still validating the guest range.
// ============================================================================
namespace {
struct CacheRange {
    uint32_t start = 0;
    uint32_t size = 0;
};

constexpr uint32_t kCacheLineSize = 32;

bool NormalizeCacheRange(uint32_t addr, uint32_t length, CacheRange& out)
{
    if (length == 0) {
        return false;
    }

    const uint32_t alignedStart = addr & ~(kCacheLineSize - 1u);
    const uint64_t end = static_cast<uint64_t>(addr) + static_cast<uint64_t>(length) + (kCacheLineSize - 1u);
    const uint64_t alignedEnd = end & ~(static_cast<uint64_t>(kCacheLineSize) - 1u);
    if (alignedEnd <= alignedStart || alignedEnd >= 0x100000000ull) {
        return false;
    }

    out.start = alignedStart;
    out.size = static_cast<uint32_t>(alignedEnd - alignedStart);
    return out.size != 0;
}

bool ValidateCacheRange(const char* label, const CacheRange& range)
{
    if (range.size == 0) {
        return false;
    }

    if (!::Memory::Contains(range.start, range.size)) {
        RT_LOG(RT_TAG_OS) << label << ": range 0x" << std::hex << range.start
                  << " len=0x" << range.size << std::dec
                  << " outside guest memory; skipping" << std::endl;
        return false;
    }
    return true;
}

void DcRangeOpUntimed(const char* label, uint32_t addr, uint32_t length)
{
    CacheRange range{};
    if (!NormalizeCacheRange(addr, length, range) || !ValidateCacheRange(label, range)) {
        return;
    }

    GxNotifyGuestRamDmaWrite(range.start, range.size);
}

// The game makes about a thousand of these a battle frame (the gxhle line counts and times them). The
// phones have the log on, so only one call in sixteen is timed and stands for all: two clock reads cost
// about as much as the call itself.
void DcRangeOp(const char* label, uint32_t addr, uint32_t length)
{
    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;
    if (!s_stats) {
        DcRangeOpUntimed(label, addr, length);
        return;
    }
    static uint32_t s_calls = 0;
    ++g_gxHleCounters.dcOps;
    if (++s_calls % 16u != 0) {
        DcRangeOpUntimed(label, addr, length);
        return;
    }
    const auto start = std::chrono::steady_clock::now();
    DcRangeOpUntimed(label, addr, length);
    g_gxHleCounters.dcOpNanos += 16u * static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - start).count());
}
} // namespace

extern "C" void DCInvalidateRange_801a1600(uint32_t addr, uint32_t length)
{
    DcRangeOp("DCInvalidateRange_801a1600", addr, length);
}

extern "C" void DCFlushRange_801a162c(uint32_t addr, uint32_t length)
{
    DcRangeOp("DCFlushRange_801a162c", addr, length);
}

extern "C" void DCStoreRange_801a165c(uint32_t addr, uint32_t length)
{
    DcRangeOp("DCStoreRange_801a165c", addr, length);
}

extern "C" void DCFlushRangeNoSync_801a168c(uint32_t addr, uint32_t length)
{
    DcRangeOp("DCFlushRangeNoSync_801a168c", addr, length);
}

extern "C" void DCStoreRangeNoSync_801a16b8(uint32_t addr, uint32_t length)
{
    DcRangeOp("DCStoreRangeNoSync_801a16b8", addr, length);
}

PPC_NATIVE_OVERRIDE_VOID(805BAAF0, DCInvalidateRange_801a1600, (uint32_t addr, uint32_t length), (addr, length));
PPC_NATIVE_OVERRIDE_VOID(805BAB20, DCFlushRange_801a162c, (uint32_t addr, uint32_t length), (addr, length));
PPC_NATIVE_OVERRIDE_VOID(805BAB50, DCStoreRange_801a165c, (uint32_t addr, uint32_t length), (addr, length));
PPC_NATIVE_OVERRIDE_VOID(805BAB80, DCFlushRangeNoSync_801a168c, (uint32_t addr, uint32_t length), (addr, length));
PPC_NATIVE_OVERRIDE_VOID(805BABB0, DCStoreRangeNoSync_801a16b8, (uint32_t addr, uint32_t length), (addr, length));

// ----------------------------------------------------------------------------
// CPU Cache Maintenance Stubs (DC/IC/LC)
// These are safe to no-op because the host CPU handles caching.
// ----------------------------------------------------------------------------
extern "C" void Cache_Maintenance_Stub()
{
}

namespace {

constexpr uint32_t kCacheOpLineSize = 32u;
constexpr uint32_t kLcOpPageSize = 4096u;
constexpr uint32_t kLcOpMaxBlocksPerTransfer = 128u;

uint32_t AlignDown32(uint32_t value)
{
    return value & ~(kCacheOpLineSize - 1u);
}

uint32_t AlignUp32(uint32_t value)
{
    return (value + (kCacheOpLineSize - 1u)) & ~(kCacheOpLineSize - 1u);
}

uint32_t DecodeLcBlockCount(uint32_t encodedBlockCount)
{
    const uint32_t blocks = encodedBlockCount & 0x7Fu;
    return blocks == 0 ? kLcOpMaxBlocksPerTransfer : blocks;
}

bool CopyGuestRange(uint32_t dstAddr, uint32_t srcAddr, uint32_t len, const char* opName)
{
    if (len == 0) {
        return true;
    }

    try {
        auto* dst = ::Memory::GetPointer(dstAddr, len);
        auto* src = ::Memory::GetPointer(srcAddr, len);
        std::memmove(dst, src, len);
        return true;
    } catch (const ::Memory::AccessViolation& e) {
        RT_LOG(RT_TAG_OS) << opName << ": memory access failed @0x" << std::hex << e.address()
                  << " len=0x" << len << std::dec << " (" << e.reason() << ")" << std::endl;
        return false;
    }
}

} // namespace

extern "C" void DCZeroRange_HLE_801a16e4(CpuContext* ctx)
{
    const uint32_t addr = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t len = static_cast<uint32_t>(ctx->gpr[4]);
    if (len == 0) {
        return;
    }

    RT_LOG(RT_TAG_OS) << "DCZeroRange dbg addr=0x" << std::hex << addr << " len=0x" << len << " lr=0x" << ctx->lr << std::dec << std::endl;
    const uint32_t alignedAddr = AlignDown32(addr);
    const uint32_t alignedLen = AlignUp32((addr - alignedAddr) + len);
    try {
        auto* dst = ::Memory::GetPointer(alignedAddr, alignedLen);
        std::memset(dst, 0, alignedLen);
        GxNotifyGuestRamDmaWrite(alignedAddr, alignedLen);
    } catch (const ::Memory::AccessViolation& e) {
        RT_LOG(RT_TAG_OS) << "DCZeroRange: memory access failed @0x" << std::hex << e.address()
                  << " len=0x" << alignedLen << std::dec << " (" << e.reason() << ")" << std::endl;
    }
}

extern "C" void LCLoadBlocks_HLE_801a1894(CpuContext* ctx)
{
    const uint32_t dstAddr = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t srcAddr = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t blocks = DecodeLcBlockCount(static_cast<uint32_t>(ctx->gpr[5]));
    const uint32_t len = blocks * kCacheOpLineSize;
    if (CopyGuestRange(dstAddr, srcAddr, len, "LCLoadBlocks")) {
        // RAM->LC loads are DMA reads on console, but the destination range is
        // still a guest RAM alias as far as the runtime is concerned; notify it
        // the same way LCStoreBlocks below does.
        GxNotifyGuestRamDmaWrite(dstAddr, len);
    }
}

extern "C" void LCStoreBlocks_HLE_801a18b8(CpuContext* ctx)
{
    const uint32_t dstAddr = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t srcAddr = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t blocks = DecodeLcBlockCount(static_cast<uint32_t>(ctx->gpr[5]));
    const uint32_t len = blocks * kCacheOpLineSize;
    if (CopyGuestRange(dstAddr, srcAddr, len, "LCStoreBlocks")) {
        // LC->RAM stores are DMA writes on console; no flush follows them.
        GxNotifyGuestRamDmaWrite(dstAddr, len);
    }
}

extern "C" uint32_t LCStoreData_HLE_801a18dc(CpuContext* ctx)
{
    const uint32_t dstAddr = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t srcAddr = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t len = static_cast<uint32_t>(ctx->gpr[5]);
    if (CopyGuestRange(dstAddr, srcAddr, len, "LCStoreData") && len != 0) {
        GxNotifyGuestRamDmaWrite(dstAddr, len);
    }

    const uint32_t pagesQueued = len == 0 ? 0u : ((len + kLcOpPageSize - 1u) / kLcOpPageSize);
    ctx->gpr[3] = pagesQueued;
    return pagesQueued;
}

extern "C" uint32_t LCQueueLength_HLE_801a197c(CpuContext*)
{
    // We execute LC transfers synchronously, so the DMA queue is always drained.
    return 0;
}

extern "C" void LCQueueWait_HLE_801a1988(CpuContext*)
{
    // Synchronous HLE copy completes immediately.
}

PPC_NATIVE_OVERRIDE_VOID(805baad0, Cache_Maintenance_Stub, (), ()); // DCEnable
PPC_NATIVE_OVERRIDE_VOID(805babe0, DCZeroRange_HLE_801a16e4, (CpuContext* ctx), (ctx)); // DCZeroRange
PPC_NATIVE_OVERRIDE_VOID(805bac10, Cache_Maintenance_Stub, (), ()); // ICInvalidateRange
PPC_NATIVE_OVERRIDE_VOID(805bac50, Cache_Maintenance_Stub, (), ()); // ICFlashInvalidate
PPC_NATIVE_OVERRIDE_VOID(805bac60, Cache_Maintenance_Stub, (), ()); // ICEnable
PPC_NATIVE_OVERRIDE_VOID(805bac80, Cache_Maintenance_Stub, (), ()); // __LCEnable
PPC_NATIVE_OVERRIDE_VOID(805bad50, Cache_Maintenance_Stub, (), ()); // LCEnable
PPC_NATIVE_OVERRIDE_VOID(805bad90, Cache_Maintenance_Stub, (), ()); // LCDisable
PPC_NATIVE_OVERRIDE_VOID(805BADC0, LCLoadBlocks_HLE_801a1894, (CpuContext* ctx), (ctx));  // Utage LCLoadBlocks
PPC_NATIVE_OVERRIDE_VOID(805BADF0, LCStoreBlocks_HLE_801a18b8, (CpuContext* ctx), (ctx));  // Utage LCStoreBlocks
PPC_NATIVE_OVERRIDE(805BAE20, LCStoreData_HLE_801a18dc, uint32_t, (CpuContext* ctx), (ctx));  // Utage LCStoreData
PPC_NATIVE_OVERRIDE(805BAEC0, LCQueueLength_HLE_801a197c, uint32_t, (CpuContext* ctx), (ctx));  // Utage LCQueueLength
PPC_NATIVE_OVERRIDE_VOID(805BAED0, LCQueueWait_HLE_801a1988, (CpuContext* ctx), (ctx));  // Utage LCQueueWait
// Utage: MT Framework's locked-cache manager. Its enable (0x8060FB10) calls LCEnable and sets the
// flag byte 0x809AEC00 that every locked-cache user checks (acquire 0x8060FBF0). With the flag set,
// model bone matrices are built at 0xE0000000 and DMA'd out; that path comes out with zero rotation
// rows here (cause not pinned down), so every skinned model exploded across the screen. With the
// flag left at 0 MT builds the matrices straight into their buffers, which renders correctly and
// skips a copy that buys nothing on a host CPU.
extern "C" void UtageMtLockedCacheEnable_HLE() {}
PPC_NATIVE_OVERRIDE_VOID(8060FB10, UtageMtLockedCacheEnable_HLE, (), ());
PPC_NATIVE_OVERRIDE_VOID(805bb040, Cache_Maintenance_Stub, (), ()); // OS____CacheInit

extern "C" void BasaraFillDbg(uint32_t fn, uint32_t a, uint32_t b, uint32_t c, uint32_t lr)
{
    if (a <= 0x808BA5A8u && 0x808BA5A8u < a + c)
        RT_LOG(RT_TAG_OS) << "FILL dbg fn=0x" << std::hex << fn << " dst=0x" << a << " val=0x" << b
                          << " len=0x" << c << " lr=0x" << lr << std::dec << std::endl;
}
