// Basara's __AXGetCurrentProfile (80375FF4): when the profile flag *0x80662D28 is set it returns
// &buffer[index * 0x38] (buffer *0x80662D34, index *0x80662D2C wrapping at *0x80662D30) and the AX
// frame code copies an AXPROFILE (OSTime stamps) there. Nothing in the DOL writes the flag, the
// buffer or the count (AXInitProfile is not linked), so profiling is always off in the game; in
// the SJ01 demo scene those words get stray values and the copies land in .data/.text (the render
// bucket counts at 0x8049C270 among them). Always "no profile" here; stray values are logged once.
#include "hle_stubs.h"
#include "memory.h"
#include "runtime_log.h"

#include "timebase_contract.h"

#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <iostream>

namespace {

constexpr uint32_t kProfileFlagAddr = 0x808F36B0u;
std::atomic<bool> g_logged{false};

// __AXOutNewFrame (0x8055B990) stamps its phases into its own static AXPROFILE at 0x80927D00 every
// frame (OSGetTime at the start, around __AXProcessAux, around the user frame callback, at the end,
// then the voice count at +0x30) and asks for the profile buffer here right after. BASARA_LOG_FPS
// sums the phases (the "ax frame" line): PB sync and the DSP mails, aux (reverb), the game's sound
// callback, and the next frame's command list.
constexpr uint32_t kAxFrameTimesAddr = 0x80927D00u;
std::atomic<uint64_t> g_axPhaseTicks[4]{};
std::atomic<uint32_t> g_axFrames{0};
std::atomic<uint64_t> g_axVoices{0};

uint64_t ReadTime(uint32_t addr) {
    return (static_cast<uint64_t>(Memory::Read32(addr)) << 32) | Memory::Read32(addr + 4u);
}

void NoteAxFrame() {
    uint64_t t[6];
    for (uint32_t i = 0; i < 6; ++i) t[i] = ReadTime(kAxFrameTimesAddr + 8u * i);
    // start <= aux start <= aux end <= user start <= user end <= end, or a frame cut short.
    for (int i = 1; i < 6; ++i) {
        if (t[i] < t[i - 1] || t[i] - t[i - 1] > TimeBaseContract::kTicksPerSecond) return;
    }
    g_axPhaseTicks[0].fetch_add(t[1] - t[0], std::memory_order_relaxed);
    g_axPhaseTicks[1].fetch_add(t[2] - t[1], std::memory_order_relaxed);
    g_axPhaseTicks[2].fetch_add(t[4] - t[3], std::memory_order_relaxed);
    g_axPhaseTicks[3].fetch_add(t[5] - t[4], std::memory_order_relaxed);
    g_axVoices.fetch_add(Memory::Read32(kAxFrameTimesAddr + 0x30u), std::memory_order_relaxed);
    g_axFrames.fetch_add(1, std::memory_order_relaxed);
}

} // namespace

// The "ax frame" line (vi.cpp): milliseconds in each phase since the last call, AX frames and voices.
void BasaraAxProfile_TakeStats(double ms[4], uint32_t* frames, uint64_t* voices) {
    for (int i = 0; i < 4; ++i) {
        ms[i] = g_axPhaseTicks[i].exchange(0, std::memory_order_relaxed) * 1000.0 /
                static_cast<double>(TimeBaseContract::kTicksPerSecond);
    }
    *frames = g_axFrames.exchange(0, std::memory_order_relaxed);
    *voices = g_axVoices.exchange(0, std::memory_order_relaxed);
}

extern "C" void BasaraAxProfile_HLE_80375ff4(CpuContext* ctx) {
    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;
    if (s_stats) NoteAxFrame();
    const uint32_t flag = Memory::Read32(kProfileFlagAddr);
    if (flag != 0 && !g_logged.exchange(true, std::memory_order_relaxed)) {
        std::cerr << "[basara] AX profile words are set (game never sets them): flag=0x" << std::hex
                  << flag << " index=0x" << Memory::Read32(kProfileFlagAddr + 4u) << " count=0x"
                  << Memory::Read32(kProfileFlagAddr + 8u) << " buffer=0x"
                  << Memory::Read32(kProfileFlagAddr + 12u) << " lr=0x" << ctx->lr << std::dec
                  << std::endl;
    }
    ctx->gpr[0] = flag;
    ctx->gpr[3] = 0;
}
PPC_NATIVE_OVERRIDE_VOID(8055DA60, BasaraAxProfile_HLE_80375ff4, (CpuContext* ctx), (ctx));
