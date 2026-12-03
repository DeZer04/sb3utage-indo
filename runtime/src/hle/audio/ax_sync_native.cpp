// __AXSyncPBs (0x8055CBE0) as native code, with its per-voice helpers __AXSyncPB (0x8055C690) and
// __AXDepopVoice (0x8055C520). Every 3 ms AX frame, __AXOutNewFrame walks the voice stacks (priority 31
// down to 1): a running voice is costed in DSP cycles (two tables), a voice over the budget is stopped
// and queued for its callback, the others copy the fields their sync flags name from the CPU's VPB to
// the DSP's PB (or, for a few, back), then the free stack (priority 0) is cleared. Translated, it was the
// largest part of the AX frame after the DSP mails (PC battle: ~39 % of the AX callback; an OPPO A54
// spends 5-6.6 ms a battle frame in that callback).
//
// The code below follows the guest instructions one for one (addresses in the comments); every copy is a
// byte copy, as the lhz/sth and lwz/stw pairs are. BASARA_AX_SYNC_NATIVE=0 keeps the native walk but runs
// the translated helpers (still in the build: only the walk is replaced); =compare runs each helper
// both ways on the same state, logs any difference and keeps the translated result.
#include "abi_bridge.h"
#include "hle_stubs.h"
#include "memory.h"
#include "memory_access.h"
#include "runtime_log.h"

#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>

namespace {

// SDA globals (r13 = 0x808FA520) and tables.
constexpr uint32_t kPbArrayPtr = 0x808F3690u;      // __AXPB: the DSP's PBs, 0x140 bytes each
constexpr uint32_t kItdArrayPtr = 0x808F3694u;     // __AXITD: 0x40 bytes a voice
constexpr uint32_t kMaxVoices = 0x808F369Cu;
constexpr uint32_t kNumVoices = 0x808F36A0u;       // voices synced this frame
constexpr uint32_t kCyclesUsed = 0x808F36A4u;
constexpr uint32_t kCyclesMax = 0x808F36A8u;
constexpr uint32_t kCommandListCycles = 0x808F35ECu;  // __AXGetCommandListCycles (0x8055AEA0)
constexpr uint32_t kCallbackStack = 0x808F3588u;      // __AXPushCallbackStack (0x8055A340)
constexpr uint32_t kStackHeads = 0x80924980u;         // __AXGetStackHead (0x8055A0F0), 32 priorities
constexpr uint32_t kMixCycleTable = 0x808B1448u;
constexpr uint32_t kRemoteCycleTable = 0x808B14C8u;
constexpr uint32_t kDepopFirst = 0x808F3640u;         // the 20 depop accumulators, 0x808F3640..0x808F368C
constexpr uint32_t kPbSize = 0x140u;
constexpr uint32_t kVpbSize = 0x28u + kPbSize;        // links, index, flags, ITD pointer, then the PB copy

enum class Mode { Native, TranslatedHelpers, Compare };

Mode GetMode() {
    static const Mode s_mode = [] {
        const char* v = std::getenv("BASARA_AX_SYNC_NATIVE");
        if (v != nullptr && v[0] == '0') return Mode::TranslatedHelpers;
        if (v != nullptr && (v[0] == 'c' || v[0] == '2')) return Mode::Compare;
        return Mode::Native;
    }();
    return s_mode;
}

inline uint32_t RotL(uint32_t v, unsigned n) { return n == 0 ? v : (v << n) | (v >> (32u - n)); }

// A guest block reached through its host bytes when it lies in one mapping, else through Memory::.
struct Block {
    uint32_t addr = 0;
    uint8_t* host = nullptr;
    Block(uint32_t a, uint32_t size) : addr(a) { MemoryInline::TryGetPointerFast(a, size, host); }
    uint16_t R16(uint32_t off) const {
        return host ? static_cast<uint16_t>(host[off] << 8 | host[off + 1]) : Memory::Read16(addr + off);
    }
    uint32_t R32(uint32_t off) const {
        if (!host) return Memory::Read32(addr + off);
        return static_cast<uint32_t>(host[off]) << 24 | static_cast<uint32_t>(host[off + 1]) << 16 |
               static_cast<uint32_t>(host[off + 2]) << 8 | host[off + 3];
    }
    void W16(uint32_t off, uint16_t v) {
        if (!host) return Memory::Write16(addr + off, v);
        host[off] = static_cast<uint8_t>(v >> 8);
        host[off + 1] = static_cast<uint8_t>(v);
    }
    void W32(uint32_t off, uint32_t v) {
        if (!host) return Memory::Write32(addr + off, v);
        host[off] = static_cast<uint8_t>(v >> 24);
        host[off + 1] = static_cast<uint8_t>(v >> 16);
        host[off + 2] = static_cast<uint8_t>(v >> 8);
        host[off + 3] = static_cast<uint8_t>(v);
    }
};

// to[off, off + n) = from[off, off + n): the PB copies (lhz/sth, lwz/stw, memcpy at 0x800043C4).
void Copy(Block& to, const Block& from, uint32_t off, uint32_t n) {
    if (to.host && from.host) {
        std::memmove(to.host + off, from.host + off, n);
        return;
    }
    for (uint32_t i = 0; i < n; ++i) Memory::Write8(to.addr + off + i, Memory::Read8(from.addr + off + i));
}

void CopyHalves(Block& to, const Block& from, uint32_t off, uint32_t count) { Copy(to, from, off, 2u * count); }

uint32_t Read32(uint32_t addr) { return Memory::Read32(addr); }
void Write32(uint32_t addr, uint32_t v) { Memory::Write32(addr, v); }

// __AXDepopVoice (0x8055C520): each accumulator += the PB's signed 16-bit depop value.
void DepopVoiceNative(uint32_t pbAddr) {
    // (accumulator, PB offset) as the guest pairs them.
    static constexpr std::array<std::pair<uint32_t, uint32_t>, 20> kPairs{{
        {0x808F368Cu, 0x52}, {0x808F3680u, 0x54}, {0x808F3674u, 0x56}, {0x808F3668u, 0x58},
        {0x808F3688u, 0x5A}, {0x808F367Cu, 0x5C}, {0x808F3670u, 0x5E}, {0x808F3664u, 0x60},
        {0x808F3684u, 0x62}, {0x808F3678u, 0x64}, {0x808F366Cu, 0x66}, {0x808F3660u, 0x68},
        {0x808F365Cu, 0xFA}, {0x808F3658u, 0xFC}, {0x808F3654u, 0xFE}, {0x808F3650u, 0x100},
        {0x808F364Cu, 0x102}, {0x808F3648u, 0x104}, {0x808F3644u, 0x106}, {0x808F3640u, 0x108},
    }};
    const Block pb(pbAddr, kPbSize);
    for (const auto& [acc, off] : kPairs) {
        const int32_t value = static_cast<int16_t>(pb.R16(off));
        Write32(acc, Read32(acc) + static_cast<uint32_t>(value));
    }
}

// __AXSyncPB (0x8055C690): the DSP PB of this voice from its VPB copy, field groups by sync flag.
void SyncPBNative(uint32_t vpbAddr) {
    Write32(kNumVoices, Read32(kNumVoices) + 1u);
    const Block vpb(vpbAddr, kVpbSize);
    Block dst(Read32(kPbArrayPtr) + vpb.R32(0x18) * kPbSize, kPbSize);
    Block src(vpbAddr + 0x28u, kPbSize);
    const uint32_t flags = vpb.R32(0x1C);
    if (flags == 0) {  // 0x8055C6DC: nothing to send; the DSP's state, position and loop flag come back
        Copy(src, dst, 0x10, 2);
        Copy(src, dst, 0x6A, 2);
        Copy(src, dst, 0x7A, 2);
        Copy(src, dst, 0x7C, 2);
        return;
    }
    if (flags & 0x80000000u) {  // 0x8055C708: the whole PB
        Copy(dst, src, 0, kPbSize);
        return;
    }
    if (flags & 0x1u) CopyHalves(dst, src, 0x08, 2);
    if (flags & 0x2u) Copy(dst, src, 0x0C, 4);
    if (flags & 0x4u) {
        Copy(dst, src, 0x10, 2);
    } else {
        Copy(src, dst, 0x10, 2);
    }
    if (flags & 0x8u) Copy(dst, src, 0x12, 2);
    if (flags & 0x10u) Copy(dst, src, 0x14, 0x30);
    if (flags & 0x40u) {
        CopyHalves(dst, src, 0x4E, 2);
    } else if (flags & 0x20u) {  // 0x8055C7AC: the whole mix block, then the voice's ITD buffer cleared
        CopyHalves(dst, src, 0x44, 7);
        const uint32_t itd = vpb.R32(0x24);
        for (uint32_t i = 0; i < 0x40u; i += 4) Write32(itd + i, 0);
    }
    if (flags & 0x80u) Copy(dst, src, 0x52, 0x18);
    if (flags & 0x200u) {
        Copy(src, dst, 0x6A, 2);
        Copy(dst, src, 0x6C, 2);
    } else if (flags & 0x100u) {
        CopyHalves(dst, src, 0x6A, 2);
    }
    if (flags & 0x7800u) {  // 0x8055C880
        if (flags & 0x800u) Copy(dst, src, 0x6E, 2);
        if (flags & 0x1000u) Copy(dst, src, 0x72, 4);
        if (flags & 0x2000u) Copy(dst, src, 0x76, 4);
        if (flags & 0x4000u) {
            Copy(dst, src, 0x7A, 4);
        } else {
            Copy(src, dst, 0x7A, 4);
        }
    } else if (flags & 0x400u) {
        Copy(dst, src, 0x6E, 0x10);
    } else {
        Copy(src, dst, 0x7A, 4);
    }
    if (flags & 0x8000u) Copy(dst, src, 0x7E, 0x28);
    if (flags & 0x20000u) {
        CopyHalves(dst, src, 0xA6, 2);
    } else if (flags & 0x10000u) {
        CopyHalves(dst, src, 0xA6, 7);
    }
    if (flags & 0x40000u) CopyHalves(dst, src, 0xB4, 3);
    if (flags & 0x100000u) {
        CopyHalves(dst, src, 0xBE, 2);
    } else if (flags & 0x80000u) {
        CopyHalves(dst, src, 0xBA, 4);
    }
    if (flags & 0x400000u) {
        CopyHalves(dst, src, 0xCC, 5);
    } else if (flags & 0x200000u) {
        CopyHalves(dst, src, 0xC2, 10);
    }
    if (flags & 0x800000u) Copy(dst, src, 0xD6, 2);
    if (flags & 0x1000000u) Copy(dst, src, 0xD8, 2);
    if (flags & 0x2000000u) Copy(dst, src, 0xDA, 0x20);
    if (flags & 0x4000000u) Copy(dst, src, 0xFA, 0x10);
    if (flags & 0x8000000u) Copy(dst, src, 0x10A, 0x0A);
    if (flags & 0x20000000u) {
        CopyHalves(dst, src, 0x118, 2);
    } else if (flags & 0x40000000u) {
        CopyHalves(dst, src, 0x11E, 5);
    } else if (flags & 0x10000000u) {
        CopyHalves(dst, src, 0x114, 10);
    }
}

// BASARA_AX_SYNC_NATIVE=compare: a helper run translated and native from the same state.
struct Snapshot {
    struct Range {
        uint32_t addr;
        uint32_t size;
        std::array<uint8_t, kVpbSize> bytes;
    };
    std::array<Range, 4> ranges{};
    int count = 0;
    void Add(uint32_t addr, uint32_t size) {
        if (addr == 0 || count == static_cast<int>(ranges.size())) return;
        Range& r = ranges[count++];
        r.addr = addr;
        r.size = size;
        for (uint32_t i = 0; i < size; ++i) r.bytes[i] = Memory::Read8(addr + i);
    }
    void Take() {
        for (int k = 0; k < count; ++k) {
            for (uint32_t i = 0; i < ranges[k].size; ++i) ranges[k].bytes[i] = Memory::Read8(ranges[k].addr + i);
        }
    }
    void Restore() const {
        for (int k = 0; k < count; ++k) {
            for (uint32_t i = 0; i < ranges[k].size; ++i) Memory::Write8(ranges[k].addr + i, ranges[k].bytes[i]);
        }
    }
};

std::atomic<uint64_t> g_compared{0};
// BASARA_LOG_FPS: host time in the whole walk (no guest safe point inside it, so nothing else runs).
std::atomic<uint64_t> g_syncNanos{0};
// ... and of it, the four cache operations on the PB and ITD arrays (DC ranges notify GX's caches).
std::atomic<uint64_t> g_syncCacheNanos{0};

template <typename F>
void TimedCacheOp(F&& op) {
    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;
    if (!s_stats) {
        op();
        return;
    }
    const auto start = std::chrono::steady_clock::now();
    op();
    g_syncCacheNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now() - start).count()), std::memory_order_relaxed);
}
std::atomic<uint64_t> g_mismatched{0};

template <typename Native>
void CompareHelper(const char* name, uint32_t guestAddr, uint32_t arg, uint32_t flags, Snapshot& before,
                   CpuContext* ctx, Native&& native) {
    before.Take();
    ctx->gpr[3] = arg;
    InvokeIndirectCpu(guestAddr, ctx);  // the translated helper
    Snapshot translated = before;
    translated.Take();
    before.Restore();
    native();
    Snapshot nativeAfter = before;
    nativeAfter.Take();
    g_compared.fetch_add(1, std::memory_order_relaxed);
    for (int k = 0; k < translated.count; ++k) {
        const auto& t = translated.ranges[k];
        const auto& n = nativeAfter.ranges[k];
        if (std::memcmp(t.bytes.data(), n.bytes.data(), t.size) == 0) continue;
        uint32_t first = 0;
        while (t.bytes[first] == n.bytes[first]) ++first;
        if (g_mismatched.fetch_add(1, std::memory_order_relaxed) < 20) {
            RT_LOGF(RT_TAG_AUDIO,
                    "ax sync compare: %s(%08X) flags %08X differs at %08X+%X: translated %02X, native %02X\n",
                    name, arg, flags, t.addr, first, t.bytes[first], n.bytes[first]);
        }
        break;
    }
    translated.Restore();  // the translated result stands
    if ((g_compared.load(std::memory_order_relaxed) & 0x3FFFu) == 0) {
        RT_LOGF(RT_TAG_AUDIO, "ax sync compare: %llu helper calls checked, %llu differed\n",
                static_cast<unsigned long long>(g_compared.load()), static_cast<unsigned long long>(g_mismatched.load()));
    }
}

void DepopVoice(uint32_t pbAddr, CpuContext* ctx) {
    switch (GetMode()) {
    case Mode::Native:
        DepopVoiceNative(pbAddr);
        return;
    case Mode::TranslatedHelpers:
        ctx->gpr[3] = pbAddr;
        InvokeIndirectCpu(0x8055C520u, ctx);
        return;
    case Mode::Compare: {
        Snapshot s;
        s.Add(kDepopFirst, 0x50u);
        CompareHelper("__AXDepopVoice", 0x8055C520u, pbAddr, 0, s, ctx, [&] { DepopVoiceNative(pbAddr); });
        return;
    }
    }
}

void SyncPB(uint32_t vpbAddr, CpuContext* ctx) {
    switch (GetMode()) {
    case Mode::Native:
        SyncPBNative(vpbAddr);
        return;
    case Mode::TranslatedHelpers:
        ctx->gpr[3] = vpbAddr;
        InvokeIndirectCpu(0x8055C690u, ctx);
        return;
    case Mode::Compare: {
        Snapshot s;
        s.Add(vpbAddr, kVpbSize);
        s.Add(Read32(kPbArrayPtr) + Read32(vpbAddr + 0x18u) * kPbSize, kPbSize);
        s.Add(Read32(vpbAddr + 0x24u), 0x40u);
        s.Add(kNumVoices, 4);
        CompareHelper("__AXSyncPB", 0x8055C690u, vpbAddr, Read32(vpbAddr + 0x1Cu), s, ctx,
                      [&] { SyncPBNative(vpbAddr); });
        return;
    }
    }
}

// Extra DSP cycles of a running voice (0x8055CC98..0x8055CDE4).
uint32_t VoiceCycles(const Block& vpb) {
    uint32_t cycles = 0x183;
    if (vpb.R16(0xE2) != 0) cycles += 0x135;
    if (vpb.R16(0xEA) != 0) cycles += 0x400;
    if (vpb.R16(0x6C) == 1) cycles += 0x1B;
    const uint32_t srcType = vpb.R16(0x30);
    const uint32_t ratio = static_cast<uint32_t>(vpb.R16(0xCE)) << 16 | vpb.R16(0xD0);
    const uint32_t scaled = ((ratio << 9) + 0x10000u - 0x8000u) >> 16;
    cycles += srcType == 0 ? scaled + 0x619u : srcType == 1 ? scaled + 0x5BAu : 0x25Du;
    const uint32_t mix = vpb.R32(0x34);
    for (unsigned rot : {13u, 2u, 8u, 18u}) cycles += Read32(kMixCycleTable + (RotL(mix, rot) & 0x7Cu));
    if (vpb.R16(0xFE) == 1) {
        cycles += 0x265;
        const uint32_t lpf = vpb.R16(0x13C);
        if (lpf == 1) {
            cycles += 0x76;
        } else if (lpf == 2) {
            cycles += 0x342;
        }
        const uint32_t remote = vpb.R16(0x100);
        for (unsigned rot : {30u, 2u, 20u, 22u, 24u, 26u, 28u, 0u}) {
            cycles += Read32(kRemoteCycleTable + (RotL(remote, rot) & 0xCu));
        }
    }
    return cycles;
}

}  // namespace

// The "ax frame" line (vi.cpp): milliseconds in __AXSyncPBs since the last call.
double UtageAXSyncPBs_TakeMs(double* cacheMs) {
    *cacheMs = g_syncCacheNanos.exchange(0, std::memory_order_relaxed) / 1e6;
    return g_syncNanos.exchange(0, std::memory_order_relaxed) / 1e6;
}

namespace {
void SyncPBs(CpuContext* ctx);
}

extern "C" void UtageAXSyncPBs_HLE(CpuContext* ctx) {
    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;
    if (!s_stats) {
        SyncPBs(ctx);
        return;
    }
    const auto start = std::chrono::steady_clock::now();
    SyncPBs(ctx);
    g_syncNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now() - start).count()), std::memory_order_relaxed);
}

namespace {
void SyncPBs(CpuContext* ctx) {
    const uint32_t lessDspCycles = static_cast<uint32_t>(ctx->gpr[3]);
    Write32(kNumVoices, 0);
    TimedCacheOp([] {
        DCInvalidateRange_801a1600(Read32(kPbArrayPtr), Read32(kMaxVoices) * kPbSize);
        DCInvalidateRange_801a1600(Read32(kItdArrayPtr), Read32(kMaxVoices) << 6);
    });
    uint32_t cycles = Read32(kCommandListCycles) + Read32(kMaxVoices) * 0x258u + lessDspCycles + 0x20u;
    for (uint32_t priority = 31; priority != 0; --priority) {
        for (uint32_t vpbAddr = Read32(kStackHeads + priority * 4u); vpbAddr != 0;) {
            Block vpb(vpbAddr, kVpbSize);
            if (vpb.R16(0x6C) == 1) cycles += 0x81;
            if (vpb.R32(0x20) != 0) DepopVoice(Read32(kPbArrayPtr) + vpb.R32(0x18) * kPbSize, ctx);
            if (vpb.R16(0x38) == 1) {  // running
                cycles += VoiceCycles(vpb);
                if (Read32(kCyclesMax) > cycles) {
                    SyncPB(vpbAddr, ctx);
                } else {  // 0x8055CE00: over the DSP's budget: stopped, and its callback queued
                    const uint32_t pbAddr = Read32(kPbArrayPtr) + vpb.R32(0x18) * kPbSize;
                    if (Memory::Read16(pbAddr + 0x10u) == 1) DepopVoice(pbAddr, ctx);
                    vpb.W16(0x38, 0);
                    Memory::Write16(pbAddr + 0x10u, 0);
                    Write32(vpbAddr + 8u, Read32(kCallbackStack));
                    Write32(kCallbackStack, vpbAddr);
                }
            } else {
                SyncPB(vpbAddr, ctx);
            }
            vpb.W32(0x1C, 0);
            vpb.W32(0x20, 0);
            vpbAddr = vpb.R32(0x00);
        }
    }
    Write32(kCyclesUsed, cycles);
    for (uint32_t vpbAddr = Read32(kStackHeads); vpbAddr != 0;) {  // the free stack
        Block vpb(vpbAddr, kVpbSize);
        if (vpb.R32(0x20) != 0) DepopVoice(Read32(kPbArrayPtr) + vpb.R32(0x18) * kPbSize, ctx);
        vpb.W32(0x20, 0);
        Memory::Write16(Read32(kPbArrayPtr) + vpb.R32(0x18) * kPbSize + 0x10u, 0);
        vpbAddr = vpb.R32(0x00);
    }
    TimedCacheOp([] {
        DCFlushRange_801a162c(Read32(kPbArrayPtr), Read32(kMaxVoices) * kPbSize);
        DCFlushRange_801a162c(Read32(kItdArrayPtr), Read32(kMaxVoices) << 6);
    });
}
}  // namespace
PPC_NATIVE_OVERRIDE_VOID(8055CBE0, UtageAXSyncPBs_HLE, (CpuContext* ctx), (ctx));
