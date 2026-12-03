#include "timebase_contract.h"
#include "det_clock.h"
#include "memory.h"
#include "guest_interrupt_context.h"
#include "hle_stubs.h"
#include "ppc_runtime.h"
#include "audio_backend.h"
#include "ax_dsp.h"
#include "music_attenuation.h"
#include "runtime_log.h"

#include <algorithm>
#include <cstdint>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <string>
#include <mutex>
#include <vector>

namespace {
constexpr uint32_t kDefaultSampleRate = 32000u;
constexpr uint32_t kAudioChannels = 2u;
constexpr uint32_t kBytesPerSample = 2u;
constexpr uint32_t kAIInitializedAddr = 0x808F3540u;  // Basara          // __AI_init_flag (NSMBW)
constexpr uint32_t kAICallbackBusyAddr = 0x808F3544u;  // Basara         // __AID_Active (NSMBW)
constexpr uint32_t kAICallbackStackSwitchAddr = 0x808F3574u;  // Basara  // __CallbackStack (NSMBW)
constexpr uint32_t kAIDmaCallbackAddr = 0x808F3578u;  // Basara          // __AID_Callback (NSMBW)

// Max completed 3 ms DMA blocks delivered per tick. Draining several at once catches up
// backlog from a long frame without letting a large stall spiral into an unbounded loop. A
// busy game may poll only once a frame, so this must cover a slow frame (16 blocks = 48 ms);
// at 4 a 20 ms frame lost a third of its audio for good.
constexpr int kMaxBlocksPerTick = 16;
// Elapsed time held for blocks not yet delivered. Beyond this the excess is dropped (a gap)
// rather than played late forever.
constexpr double kMaxAccumulatedSeconds = 0.150;

struct AIDmaState {
    std::mutex mutex;
    uint32_t startAddr = 0;
    uint32_t registerStartAddr = 0;
    uint32_t length = 0;
    uint32_t callback = 0;
    bool enabled = false;
    uint32_t sampleRate = kDefaultSampleRate;
    uint32_t bytesLeft = 0;
    double accumulatorSeconds = 0.0;
    // Deterministic mode: the virtual tick at which the DMA block in flight completes (0 = no
    // block started yet). Integer ticks, not the floating accumulator, so every device delivers each
    // block at exactly the same point.
    uint64_t detBlockDueTicks = 0;
    bool tickActive = false;
    bool loggedBackendFailure = false;
    bool loggedMissingCallback = false;
    bool loggedAccessFailure = false;
};

AIDmaState g_ai{};

// Audio degradation is invisible to the player except as silence, so every
// notice below reaches stderr unconditionally. The ones that sit on the
// per-DMA-frame path keep their one-shot latch in g_ai.
void ReportAudioProblem(const char* who, const char* what) {
    RT_LOGF(RT_TAG_AUDIO, "%s: %s\n", who, what);
    std::fflush(stderr);
}

bool EnsureAudioBackend(uint32_t sampleRate) {
    return AudioBackend::Instance().Init(sampleRate, kAudioChannels);
}

uint32_t EncodeAIDmaStartRegister(uint32_t startAddr) {
    return startAddr & 0x1fffffe0u;
}

uint32_t EncodeAIDmaLengthRegister(uint32_t length) {
    return length & 0x000fffe0u;
}

// NSMBW bring-up: the loudest sample of the AI output, reported every ~15 s of 32 kHz stereo for the
// first minute, so a game that runs silently shows up in the log of an automated run.
void MeterAudioBlock(const uint8_t* src, uint32_t bytes) {
    constexpr uint64_t kReportBytes = 32000ull * 2 * kBytesPerSample * 15;  // frames * channels
    static uint64_t s_bytes = 0;
    static int s_peak = 0;
    static int s_reports = 0;
    if (s_reports >= 4) {
        return;
    }
    for (uint32_t i = 0; i + 1 < bytes; i += 2) {
        const int value = static_cast<int16_t>(static_cast<uint16_t>((src[i] << 8) | src[i + 1]));
        s_peak = std::max(s_peak, value < 0 ? -value : value);
    }
    s_bytes += bytes;
    if (s_bytes >= kReportBytes) {
        RT_LOGF(RT_TAG_AUDIO, "[meter] output peak %d of 32767 over the last ~15 s\n", s_peak);
        s_bytes = 0;
        s_peak = 0;
        ++s_reports;
    }
}

// BASARA_LOG_FPS: the AI output since the last report: loudest sample, samples at full scale, and
// first-difference energy against signal energy (normal audio stays well under 0.5; noise near the
// top of the band, like the broken AHX voices, reaches 2-4).
std::atomic<uint32_t> g_outPeak{0}, g_outClipped{0};
std::atomic<uint64_t> g_outEnergy{0}, g_outDiffEnergy{0};

void MeasureOutputBlock(const uint8_t* src, uint32_t bytes) {
    static const bool enabled = std::getenv("BASARA_LOG_FPS") != nullptr;
    if (!enabled) {
        return;
    }
    uint32_t peak = 0, clipped = 0;
    uint64_t energy = 0, diffEnergy = 0;
    int prev[2] = {0, 0};
    for (uint32_t i = 0; i + 3 < bytes; i += 4) {
        for (int ch = 0; ch < 2; ++ch) {
            const int v = static_cast<int16_t>(static_cast<uint16_t>(src[i + ch * 2] << 8 | src[i + ch * 2 + 1]));
            const uint32_t a = static_cast<uint32_t>(v < 0 ? -v : v);
            peak = std::max(peak, a);
            clipped += a >= 32767 ? 1u : 0u;
            energy += static_cast<uint64_t>(a) * a;
            const int64_t d = static_cast<int64_t>(v) - prev[ch];
            diffEnergy += static_cast<uint64_t>(d * d);
            prev[ch] = v;
        }
    }
    uint32_t old = g_outPeak.load(std::memory_order_relaxed);
    while (peak > old && !g_outPeak.compare_exchange_weak(old, peak, std::memory_order_relaxed)) {
    }
    g_outClipped.fetch_add(clipped, std::memory_order_relaxed);
    g_outEnergy.fetch_add(energy, std::memory_order_relaxed);
    g_outDiffEnergy.fetch_add(diffEnergy, std::memory_order_relaxed);
}

bool PushAudioBlock(uint32_t startAddr, uint32_t length) {
    if (startAddr == 0 || length == 0) {
        return false;
    }
    const uint32_t bytes = length;
    const uint8_t* src = nullptr;
    try {
        src = static_cast<const uint8_t*>(Memory::GetPointer(startAddr, bytes));
    } catch (const Memory::AccessViolation&) {
        src = nullptr;
    }

    if (src) {
        if (const uint8_t* speaker = AxDspHle::SpeakerBlock(startAddr, bytes)) {
            src = speaker;  // the Music / Sound Effects volumes, applied outside guest memory
        }
        MeterAudioBlock(src, bytes);
        MeasureOutputBlock(src, bytes);
        // BASARA_AUDIO_DUMP=path: append the AI output (big-endian 16-bit, right/left) to a raw file.
        static std::FILE* s_dump = [] {
            const char* path = std::getenv("BASARA_AUDIO_DUMP");
            return path && *path ? std::fopen(path, "wb") : nullptr;
        }();
        if (s_dump) {
            std::fwrite(src, 1, bytes, s_dump);
        }
        return AudioBackend::Instance().PushWiiAiSamplesBE16(src, bytes);
    }

    const uint32_t sampleCount = bytes / kBytesPerSample;
    if (sampleCount == 0) {
        return false;
    }
    std::vector<int16_t> samples(sampleCount);
    try {
        for (uint32_t i = 0; i < sampleCount; ++i) {
            const uint32_t addr = startAddr + i * kBytesPerSample;
            samples[i] = static_cast<int16_t>(Memory::Read16(addr));
        }
    } catch (const Memory::AccessViolation&) {
        return false;
    }
    // Memory::Read16 has converted endianness, but the Wii AI frame order is
    // still right, left. Convert it to the host's left, right convention.
    for (uint32_t i = 0; i + 1 < sampleCount; i += 2) {
        std::swap(samples[i], samples[i + 1]);
    }
    return AudioBackend::Instance().PushSamplesLE16(samples.data(), samples.size());
}

} // namespace

extern "C" void AIClockInit_801A1138(uint32_t clock_mode)
{
    // clock_mode is unused: AID/DSP rate is controlled separately by AI state, and
    // treating it as a sample-rate switch would break Wii AX's normal 32 kHz cadence.
    (void)clock_mode;
    uint32_t rate = kDefaultSampleRate;
    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        rate = g_ai.sampleRate;
    }
    if (!EnsureAudioBackend(rate)) {
        ReportAudioProblem("__AIClockInit", "audio backend init failed");
    }
}

PPC_NATIVE_OVERRIDE_VOID(805BA610, AIClockInit_801A1138, (uint32_t clock_mode), (clock_mode));

extern "C" void OSInitAudioSystem_801A1358()
{
    AIClockInit_801A1138(1);
    AxDspHle::InitAram();
    AxDspHle::Init();
    if (!EnsureAudioBackend(kDefaultSampleRate)) {
        ReportAudioProblem("__OSInitAudioSystem", "audio backend init failed");
    }
}

PPC_NATIVE_OVERRIDE_VOID(805BA830, OSInitAudioSystem_801A1358, (), ());

extern "C" void OSStopAudioSystem_801A1520()
{
    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        g_ai.enabled = false;
        g_ai.registerStartAddr = 0;
        g_ai.bytesLeft = 0;
        g_ai.accumulatorSeconds = 0.0;
        g_ai.detBlockDueTicks = 0;
    }
    AxDspHle::Stop();
}

PPC_NATIVE_OVERRIDE_VOID(805BAA00, OSStopAudioSystem_801A1520, (), ());

// Do NOT stub Audio__Manager__Init_80717150 / Audio__Manager__InitSelf_8071724c: they must
// run translated to init AudioHandleHolder::sInstance, or createSceneSoundManager NULL-vtable crashes.

extern "C" void AIInit_801240b0(uint32_t callback_stack_switch)
{
    const uint32_t rate = kDefaultSampleRate;
    uint32_t initialized = 0;
    const bool alreadyInitialized = Memory::TryRead32(kAIInitializedAddr, initialized) && initialized == 1u;
    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        g_ai.sampleRate = rate;
        if (!alreadyInitialized) {
            g_ai.callback = 0;
            g_ai.loggedMissingCallback = false;
            g_ai.loggedAccessFailure = false;
        }
    }
    if (!alreadyInitialized) {
        Memory::TryWrite32(kAIDmaCallbackAddr, 0);
        Memory::TryWrite32(kAICallbackBusyAddr, 0);
        Memory::TryWrite32(kAICallbackStackSwitchAddr, callback_stack_switch);
        Memory::TryWrite32(kAIInitializedAddr, 1);
    }
    if (!EnsureAudioBackend(rate)) {
        ReportAudioProblem("AIInit", "audio backend init failed");
    } else {
        RT_LOG(RT_TAG_AUDIO) << "AIInit_801240b0 called: Audio subsystem initialized (HLE)" << std::endl;
    }
}

PPC_NATIVE_OVERRIDE_VOID(80559160, AIInit_801240b0, (uint32_t callback_stack_switch), (callback_stack_switch));

extern "C" uint32_t AICheckInit_80124094()
{
    uint32_t initialized = 0;
    Memory::TryRead32(kAIInitializedAddr, initialized);
    return initialized;
}

extern "C" void DSPInit_8015d444()
{
    AxDspHle::Init();
    RT_LOG(RT_TAG_AUDIO) << "DSPInit_8015d444 called: DSP hardware boundary initialized (HLE)" << std::endl;
}

PPC_NATIVE_OVERRIDE_VOID(8058f110, DSPInit_8015d444, (), ());

extern "C" uint32_t DSPCheckInit_8015d504()
{
    return AxDspHle::CheckInit();
}

extern "C" uint32_t DSPAddTask_8015d50c(uint32_t task_ptr)
{
    return AxDspHle::AddTask(task_ptr);
}

extern "C" void __DSP_boot_task_8015dc60(uint32_t task_ptr)
{
    AxDspHle::AssertTask(task_ptr);
    RT_LOG(RT_TAG_AUDIO) << "__DSP_boot_task called: booted DSP task at 0x"
              << std::hex << task_ptr << std::dec << std::endl;
}

PPC_NATIVE_OVERRIDE_VOID(8058f980, __DSP_boot_task_8015dc60, (uint32_t task_ptr), (task_ptr));

extern "C" void __AXOutInitDSP_801269bc(CpuContext* ctx)
{
    AxDspHle::InitForAXOut(ctx);
    RT_LOG(RT_TAG_AUDIO) << "__AXOutInitDSP called: native AX/DSP HLE initialized." << std::endl;
}

// Basara: __AXOutInitDSP = 0x803740CC (task 0x805AAE00, spins on 0x80662CA0 until the init callback runs).
PPC_NATIVE_OVERRIDE_VOID(8055BD30, __AXOutInitDSP_801269bc, (CpuContext* ctx), (ctx));

extern "C" void AIInitDMA_80123fcc(uint32_t start_addr, uint32_t length)
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    g_ai.startAddr = start_addr;
    g_ai.registerStartAddr = EncodeAIDmaStartRegister(start_addr);
    g_ai.length = EncodeAIDmaLengthRegister(length);
    g_ai.bytesLeft = g_ai.length;
}

PPC_NATIVE_OVERRIDE_VOID(80559050, AIInitDMA_80123fcc, (uint32_t start_addr, uint32_t length), (start_addr, length));

// AIRegisterDMACallback stores the callback in the guest global __AID_Callback (0x8042A4F0 in NSMBW).
// Returns the old callback pointer.
extern "C" uint32_t AIRegisterDMACallback_80123f88(uint32_t callback)
{
    uint32_t old_callback = 0;
    Memory::TryRead32(kAIDmaCallbackAddr, old_callback);
    Memory::TryWrite32(kAIDmaCallbackAddr, callback);
    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        g_ai.callback = callback;
        g_ai.loggedMissingCallback = false;
    }
    return old_callback;
}
PPC_NATIVE_OVERRIDE(80559000, AIRegisterDMACallback_80123f88, uint32_t, (uint32_t callback), (callback));  // Utage AIRegisterDMACallback

// AIStartDMA toggles the AI DMA control register on hardware. Keep the guest-visible
// DMA state here and let the VI tick advance the hardware boundary.
extern "C" void AIStartDMA_80124048()
{
    const uint32_t rate = kDefaultSampleRate;
    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        g_ai.sampleRate = rate;
        g_ai.enabled = true;
        g_ai.bytesLeft = g_ai.length;
        g_ai.detBlockDueTicks = 0;
    }
    if (!EnsureAudioBackend(rate)) {
        ReportAudioProblem("AIStartDMA", "audio backend init failed");
    }
}

PPC_NATIVE_OVERRIDE_VOID(805590D0, AIStartDMA_80124048, (), ());

// Utage: AIStopDMA clears the DMA enable bit; the length and the bytes-left count stay.
extern "C" void AIStopDMA_utage()
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    g_ai.enabled = false;
}
PPC_NATIVE_OVERRIDE_VOID(805590F0, AIStopDMA_utage, (), ());

extern "C" uint32_t AIGetDMABytesLeft_8012405c()
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    return g_ai.bytesLeft;
}
PPC_NATIVE_OVERRIDE(80559110, AIGetDMABytesLeft_8012405c, uint32_t, (), ());

extern "C" uint32_t AIGetDMAStartAddr_8012406c()
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    return g_ai.registerStartAddr;
}
PPC_NATIVE_OVERRIDE(80559120, AIGetDMAStartAddr_8012406c, uint32_t, (), ());  // Utage AIGetDMAStartAddr

extern "C" uint32_t AIGetDMALength_80124084()
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    return g_ai.length;
}
PPC_NATIVE_OVERRIDE(80559140, AIGetDMALength_80124084, uint32_t, (), ());  // Utage AIGetDMALength

extern "C" uint32_t AIGetDSPSampleRate_8012409c()
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    // SDK AIGetDSPSampleRate returns AIDFR^1: 0 for 32 kHz, 1 for 48 kHz.
    return (g_ai.sampleRate == 48000u) ? 1u : 0u;
}

extern "C" void DSPSendMailToDSP_8015d430(uint32_t mail)
{
    AxDspHle::SendMailToDSP(mail);
}
PPC_NATIVE_OVERRIDE_VOID(8058F0F0, DSPSendMailToDSP_8015d430, (uint32_t mail), (mail));

extern "C" void SoundPlayerSetVolume_800a35e0(uint32_t soundPlayer, float volume)
{
    MusicAttenuation::SetSoundPlayerVolume(soundPlayer, volume);
}

extern "C" uint32_t DSPCheckMailToDSP_8015d3fc()
{
    return AxDspHle::CheckMailToDSP();
}
PPC_NATIVE_OVERRIDE(8058F0B0, DSPCheckMailToDSP_8015d3fc, uint32_t, (), ());

extern "C" uint32_t DSPCheckMailFromDSP_8015d40c()
{
    return AxDspHle::CheckMailFromDSP();
}
PPC_NATIVE_OVERRIDE(8058F0C0, DSPCheckMailFromDSP_8015d40c, uint32_t, (), ());

extern "C" uint32_t DSPReadMailFromDSP_8015d41c()
{
    return AxDspHle::ReadMailFromDSP();
}
REGISTER_NATIVE_FUNCTION(0x8058F0D0, DSPReadMailFromDSP_8015d41c);

extern "C" uint32_t DSPAssertTask_8015d57c(uint32_t taskPtr)
{
    return AxDspHle::AssertTask(taskPtr);
}
PPC_NATIVE_OVERRIDE(8058F290, DSPAssertTask_8015d57c, uint32_t, (uint32_t taskPtr), (taskPtr));

// Utage voice streams (issue #5). sSound (pointer at 0x808F4014) keeps 4 stream slots of 0x720 bytes
// from +0x14120 (their count at +0x28E4C). A stream file longer than 32 KB a channel plays from a 32 KB
// ring as a LOOPING AX voice (0x8072F5BC, stream mode); only sSound::StreamThread (priority 2, a 1 ms
// poll loop at 0x80740854) refills the ring's halves and stops the voice when it passes the data's end
// (0x80731F98, slot +0x6FC end, +0x700 its last look at the voice, +0x710 end read), and only for a slot
// in state 1. A slot it leaves alone loops its ring forever: the line repeats over the next ones. This
// guard watches each such voice from the AI tick, counts the ring bytes it has played and stops it (as
// AXSetVoiceState(voice, 0) does) once that passes the file's data by 4 KB, which the game's own stop
// always beats. It logs a voice the StreamThread left alone for over 300 ms, and every stop.
// BASARA_STREAM_GUARD=0 turns it off, =2 only logs.
namespace {
constexpr uint32_t kUtageSoundPtr = 0x808F4014u;          // sSound::mpInstance (SDA r13-0x650C)
constexpr uint32_t kStreamSlotsOffset = 0x14120u;
constexpr uint32_t kStreamSlotSize = 0x720u;
constexpr uint32_t kStreamSlotCountOffset = 0x28E4Cu;
constexpr uint32_t kStreamThreadOffset = 0x2AA60u;        // the StreamThread's OSThread (MtThread +0x70)
constexpr uint32_t kStreamRingBytes = 0x8000u;
constexpr uint32_t kStreamHeaderBytes = 0x60u;            // the DSP ADPCM header at the ring's start
constexpr uint32_t kStreamGuardMargin = 0x1000u;
constexpr int64_t kStreamUnservicedMs = 300;
constexpr uint32_t kStreamLogBudget = 40;

int StreamGuardMode()
{
    static const int mode = [] {
        const char* v = std::getenv("BASARA_STREAM_GUARD");
        if (v != nullptr && v[0] == '0') {
            return 0;
        }
        if (v != nullptr && v[0] == '2') {
            return 2;
        }
        return 1;
    }();
    return mode;
}

bool StreamRead16(uint32_t addr, uint16_t& out)
{
    try {
        out = Memory::Read16(addr);
        return true;
    } catch (const Memory::AccessViolation&) {
        return false;
    }
}

// AXVPB fields are halfword-aligned words (the SDK writes them with stw at +0x9A..): read the halves.
bool StreamRead32(uint32_t addr, uint32_t& out)
{
    uint16_t hi = 0;
    uint16_t lo = 0;
    if (!StreamRead16(addr, hi) || !StreamRead16(addr + 2u, lo)) {
        return false;
    }
    out = static_cast<uint32_t>(hi) << 16 | lo;
    return true;
}

// AXSetVoiceState(vpb, AX_PB_STATE_STOP) (0x8055D330): pb.state 0, sync |= AX_SYNC_USER_STATE, depop.
void StreamStopVoice(uint32_t vpb)
{
    uint16_t state = 0;
    uint32_t sync = 0;
    if (vpb == 0 || !StreamRead16(vpb + 0x38u, state) || state == 0 || !Memory::TryRead32(vpb + 0x1Cu, sync)) {
        return;
    }
    try {
        Memory::Write16(vpb + 0x38u, 0);
    } catch (const Memory::AccessViolation&) {
        return;
    }
    Memory::TryWrite32(vpb + 0x1Cu, sync | 4u);
    Memory::TryWrite32(vpb + 0x20u, 1u);
}

struct StreamWatch {
    uint32_t voice = 0;
    uint32_t stride = 0;
    uint32_t readPos = 0;
    uint32_t lastCur = 0;
    uint32_t played = 0;
    uint32_t lastLook = 0;
    std::chrono::steady_clock::time_point lastService{};
    bool reported = false;
    bool stopped = false;
};

void UtageStreamGuard()
{
    using Clock = std::chrono::steady_clock;
    const int mode = StreamGuardMode();
    if (mode == 0) {
        return;
    }
    uint32_t sound = 0;
    uint32_t count = 0;
    if (!Memory::TryRead32(kUtageSoundPtr, sound) || sound == 0 ||
        !Memory::TryRead32(sound + kStreamSlotCountOffset, count)) {
        return;
    }
    count = std::min<uint32_t>(count, 4u);

    static StreamWatch s_watch[4];
    static Clock::time_point s_lastRun{};
    static Clock::time_point s_summaryStart{};
    static uint32_t s_voices = 0;
    static uint32_t s_stops = 0;
    static uint32_t s_logs = 0;
    static int64_t s_longestGapMs = 0;
    const Clock::time_point now = Clock::now();
    // The tick itself stood still (background, debugger): nobody was late, start every clock again.
    const bool resumed = s_lastRun == Clock::time_point{} || now - s_lastRun > std::chrono::milliseconds(250);
    s_lastRun = now;
    if (s_summaryStart == Clock::time_point{}) {
        s_summaryStart = now;
    }

    for (uint32_t i = 0; i < count; ++i) {
        StreamWatch& w = s_watch[i];
        const uint32_t slot = sound + kStreamSlotsOffset + i * kStreamSlotSize;
        uint32_t streaming = 0, stride = 0, channels = 0, voice = 0, buf = 0, readPos = 0;
        uint32_t file = 0, fileLoops = 0, look = 0, state = 0, cmd = 0, flags = 0, endAt = 0;
        uint16_t running = 0, looping = 0;
        uint32_t loopAddr = 0, endAddr = 0, curAddr = 0;
        bool ok = Memory::TryRead32(slot + 0x6ACu, streaming) && streaming != 0 &&
                  Memory::TryRead32(slot + 0x708u, stride) && stride > kStreamRingBytes &&
                  Memory::TryRead32(slot + 0x90u, channels) && channels != 0 && channels <= 6 &&
                  Memory::TryRead32(slot + 0x6C0u, voice) && voice != 0 &&
                  Memory::TryRead32(slot + 0x6D8u, buf) && buf != 0 &&
                  Memory::TryRead32(slot + 0x6F8u, readPos) && Memory::TryRead32(slot + 0x6BCu, file) &&
                  Memory::TryRead32(slot + 0x700u, look) && Memory::TryRead32(slot + 0x4u, state) &&
                  Memory::TryRead32(slot + 0x8u, cmd) && Memory::TryRead32(slot + 0x6F0u, flags) &&
                  Memory::TryRead32(slot + 0x6FCu, endAt) &&
                  StreamRead16(voice + 0x38u, running) && StreamRead16(voice + 0x96u, looping) &&
                  StreamRead32(voice + 0x9Au, loopAddr) && StreamRead32(voice + 0x9Eu, endAddr) &&
                  StreamRead32(voice + 0xA2u, curAddr);
        // The game's own ring arithmetic (0x80731D18): physical = virtual - 0x80000000.
        const uint32_t ring = buf - 0x80000000u;
        ok = ok && looping == 1 && loopAddr == ring * 2u + 2u && endAddr == (ring + kStreamRingBytes) * 2u - 1u;
        const uint32_t cur = curAddr >> 1;
        ok = ok && cur >= ring && cur < ring + kStreamRingBytes;
        if (!ok) {
            w.voice = 0;
            continue;
        }
        // A looping file (BGM) never ends here: only the unserviced log applies to it.
        const bool fileEnds = file != 0 && Memory::TryRead32(file + 0x214u, fileLoops) && fileLoops == 0;
        uint8_t endRead = 0;
        try {
            endRead = Memory::Read8(slot + 0x710u);
        } catch (const Memory::AccessViolation&) {
        }

        // A new stream in this slot: another voice, or the same AXVPB handed out again (the read
        // position starts over).
        if (w.voice != voice || w.stride != stride || readPos < w.readPos) {
            w = StreamWatch{};
            w.voice = voice;
            w.stride = stride;
            w.lastCur = cur;
            w.played = cur > ring + kStreamHeaderBytes ? cur - (ring + kStreamHeaderBytes) : 0u;
            w.lastLook = look;
            w.lastService = now;
            ++s_voices;
        }
        w.readPos = readPos;
        const uint32_t moved = (cur - w.lastCur) & (kStreamRingBytes - 1u);
        w.lastCur = cur;
        if (running == 1) {
            w.played += moved;
        }
        // The StreamThread writes its last look at the voice (+0x700) on every pass over a playing slot.
        if (look != w.lastLook || moved == 0 || resumed) {
            w.lastLook = look;
            w.lastService = now;
            w.reported = false;
        }
        const int64_t gapMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - w.lastService).count();
        if (running == 1) {
            s_longestGapMs = std::max(s_longestGapMs, gapMs);
        }
        if (running == 1 && gapMs > kStreamUnservicedMs && !w.reported && s_logs < kStreamLogBudget) {
            w.reported = true;
            ++s_logs;
            const uint32_t thread = sound + kStreamThreadOffset;
            uint16_t tState = 0;
            uint32_t tSuspend = 0, tPriority = 0, tQueue = 0, tMutex = 0, schedDisable = 0, runBits = 0;
            StreamRead16(thread + 0x2C8u, tState);
            Memory::TryRead32(thread + 0x2CCu, tSuspend);
            Memory::TryRead32(thread + 0x2D0u, tPriority);
            Memory::TryRead32(thread + 0x2DCu, tQueue);
            Memory::TryRead32(thread + 0x2F0u, tMutex);
            Memory::TryRead32(0x808F3A58u, schedDisable);
            Memory::TryRead32(0x808F3A60u, runBits);
            RT_LOGF(RT_TAG_AUDIO,
                    "stream slot %u: its voice played %lld ms without sSound::StreamThread servicing it "
                    "(slot state %u cmd %u flags %#x end read %u; voice at %#x, ring %#x, last look %#x, end %#x; "
                    "%u of %u bytes played); StreamThread state %u suspend %d priority %d queue %#x mutex %#x; "
                    "scheduler disable %u run bits %#x\n",
                    i, static_cast<long long>(gapMs), state, cmd, flags, static_cast<unsigned>(endRead), cur, ring,
                    look, endAt, w.played, stride - kStreamHeaderBytes, static_cast<unsigned>(tState),
                    static_cast<int32_t>(tSuspend),
                    static_cast<int32_t>(tPriority), tQueue, tMutex, schedDisable, runBits);
        }
        if (running == 1 && fileEnds && w.played > stride - kStreamHeaderBytes + kStreamGuardMargin) {
            if (!w.stopped && s_logs < kStreamLogBudget) {
                ++s_logs;
                RT_LOGF(RT_TAG_AUDIO,
                        "stream guard: slot %u's voice played %u bytes, past its %u bytes of data; %s "
                        "(StreamThread last serviced it %lld ms ago; slot state %u cmd %u flags %#x end read %u)\n",
                        i, w.played, stride - kStreamHeaderBytes,
                        mode == 1 ? "stopped it" : "left it playing (BASARA_STREAM_GUARD=2)",
                        static_cast<long long>(gapMs), state, cmd, flags, static_cast<unsigned>(endRead));
            }
            if (!w.stopped && mode == 1) {
                ++s_stops;
            }
            w.stopped = true;
            if (mode == 1) {
                for (uint32_t ch = 0; ch < channels; ++ch) {
                    uint32_t v = 0;
                    if (Memory::TryRead32(slot + 0x6C0u + ch * 4u, v)) {
                        StreamStopVoice(v);
                    }
                }
            }
        }
    }

    if (now - s_summaryStart >= std::chrono::seconds(60)) {
        if (s_voices != 0) {
            RT_LOGF(RT_TAG_AUDIO,
                    "streams (60 s): %u long voices, StreamThread's longest gap while one played %lld ms, "
                    "%u guard stops\n",
                    s_voices, static_cast<long long>(s_longestGapMs), s_stops);
        }
        s_summaryStart = now;
        s_voices = 0;
        s_stops = 0;
        s_longestGapMs = 0;
    }
}
} // namespace

// Each delivered block runs the AI DMA callback and deferred AX task callbacks before the
// next block, preserving the SoundThread/DSP interleave order real hardware provides.
// BASARA_LOG_FPS: time in the speaker push and in the AI DMA callback (guest AX code), and blocks.
std::atomic<uint64_t> g_tickPushNanos{0}, g_tickCallbackNanos{0};
// ... and of the callback's time, what other guest threads ran in it (preemption at its safe points).
std::atomic<uint64_t> g_tickCallbackAwayNanos{0};
// Audio polls (from any pump) and the longest time between two: blocks pile up across such a gap.
std::atomic<uint32_t> g_tickPolls{0};
std::atomic<uint32_t> g_tickMaxGapMicros{0};
std::atomic<uint32_t> g_tickBlocks{0};
// Ticks that left a due block to a later pump because the AX mix was still running.
std::atomic<uint32_t> g_tickMixDeferrals{0};
// Blocks that joined a mix still running (the guest waited for it), and the largest backlog seen.
std::atomic<uint32_t> g_tickForcedJoins{0};
std::atomic<uint32_t> g_tickMaxBacklogTenths{0};

// Backlog (in blocks) below which a due block may wait for the mix worker instead of joining it.
// 8 blocks = 24 ms, inside the stretcher's 40-60 ms cushion. At 4 (1.0.7) an OPPO A54 battle
// still waited 1-3 ms a frame: a stretch of game code without a pump left 4-6 blocks due, and each
// one after the first then joined the mix its predecessor had just started.
// BASARA_AUDIO_OVERLAP_BLOCKS=1..16 sets it (4 is 1.0.7's).
double MixOverlapMaxBacklogBlocks()
{
    static const double s_blocks = [] {
        const char* v = std::getenv("BASARA_AUDIO_OVERLAP_BLOCKS");
        const int n = v ? std::atoi(v) : 0;
        return n >= 1 && n <= 16 ? static_cast<double>(n) : 8.0;
    }();
    return s_blocks;
}

bool MixOverlapEnabled()
{
    static const bool s_on = [] {
        const char* v = std::getenv("BASARA_AUDIO_OVERLAP");
        return !(v && *v == '0');
    }();
    return s_on;
}

uint32_t Audio_HLE_TakeMixDeferrals()
{
    return g_tickMixDeferrals.exchange(0, std::memory_order_relaxed);
}

void Audio_HLE_TakePollStats(uint32_t* polls, double* maxGapMs)
{
    *polls = g_tickPolls.exchange(0, std::memory_order_relaxed);
    *maxGapMs = g_tickMaxGapMicros.exchange(0, std::memory_order_relaxed) / 1000.0;
}

uint64_t Audio_HLE_TakeCallbackAwayNanos()
{
    return g_tickCallbackAwayNanos.exchange(0, std::memory_order_relaxed);
}

void Audio_HLE_TakeForcedJoins(uint32_t* joins, double* maxBacklogBlocks)
{
    *joins = g_tickForcedJoins.exchange(0, std::memory_order_relaxed);
    *maxBacklogBlocks = g_tickMaxBacklogTenths.exchange(0, std::memory_order_relaxed) / 10.0;
}

void Audio_HLE_TakeTickStats(uint64_t* pushNanos, uint64_t* callbackNanos, uint32_t* blocks)
{
    *pushNanos = g_tickPushNanos.exchange(0, std::memory_order_relaxed);
    *callbackNanos = g_tickCallbackNanos.exchange(0, std::memory_order_relaxed);
    *blocks = g_tickBlocks.exchange(0, std::memory_order_relaxed);
}

void Audio_HLE_TakeOutputStats(uint32_t* peak, uint32_t* clipped, double* diffRatio)
{
    *peak = g_outPeak.exchange(0, std::memory_order_relaxed);
    *clipped = g_outClipped.exchange(0, std::memory_order_relaxed);
    const uint64_t energy = g_outEnergy.exchange(0, std::memory_order_relaxed);
    const uint64_t diff = g_outDiffEnergy.exchange(0, std::memory_order_relaxed);
    *diffRatio = energy ? static_cast<double>(diff) / static_cast<double>(energy) : 0.0;
}

uint64_t OS_HLE_PreemptAwayNanos();  // os_scheduler.cpp

void Audio_HLE_Tick(CpuContext* ctx, uint32_t deltaMicros)
{
    g_tickPolls.fetch_add(1, std::memory_order_relaxed);
    if (deltaMicros > g_tickMaxGapMicros.load(std::memory_order_relaxed)) {
        g_tickMaxGapMicros.store(deltaMicros, std::memory_order_relaxed);  // the guest thread only
    }
    uint32_t startAddr = 0;
    uint32_t length = 0;
    uint32_t callback = 0;
    uint32_t sampleRate = kDefaultSampleRate;
    bool enabled = false;

    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        enabled = g_ai.enabled;
        startAddr = g_ai.startAddr;
        length = g_ai.length;
        callback = g_ai.callback;
        sampleRate = g_ai.sampleRate;

        if (enabled && startAddr != 0 && length != 0 && sampleRate != 0) {
            // SoundThread can hit the idle scheduler before the outer AXOut frame finishes;
            // retain elapsed time here rather than recursively entering the singleton AI/AX device.
            g_ai.accumulatorSeconds = std::min(
                g_ai.accumulatorSeconds + static_cast<double>(deltaMicros) / 1'000'000.0, kMaxAccumulatedSeconds);
            if (g_ai.tickActive) {
                return;
            }
            g_ai.tickActive = true;
        }
    }

    if (!enabled || startAddr == 0 || length == 0 || sampleRate == 0) {
        return;
    }

    // Resets tickActive on early return; the normal exit path disarms this and clears the
    // flag itself while already holding the mutex, avoiding a redundant lock acquisition.
    struct ActiveTickReset {
        bool armed = true;
        ~ActiveTickReset()
        {
            if (!armed) {
                return;
            }
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            g_ai.tickActive = false;
        }
    } activeTickReset;

    // Each block is timed by its own length (below, after the callback queues the next one).
    const auto durationOf = [](uint32_t bytes, uint32_t rate) {
        return static_cast<double>(bytes) / (static_cast<double>(rate) * kAudioChannels * kBytesPerSample);
    };
    double blockDuration = durationOf(length, sampleRate);
    if (blockDuration <= 0.0) {
        return;
    }

    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    CpuContextScope scope(cpu);

    int blocksCompleted = 0;
    while (true) {
        // Claim the block in one critical section; sample-then-consume separately gains
        // nothing since the callback below (the only reentrancy point) runs mutex-released.
        {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            if (g_ai.accumulatorSeconds < blockDuration) {
                break;
            }
        }
        // The previous block's AI callback just started the next AX mix on the worker. Joining it
        // now stalls the guest for a whole mix; with a small backlog leave the block to a later
        // pump (they run about every millisecond) so the mix overlaps guest work instead.
        if (MixOverlapEnabled() && AxDspHle::MixWorkerBusy()) {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            const double backlog = g_ai.accumulatorSeconds / blockDuration;
            if (backlog < MixOverlapMaxBacklogBlocks()) {
                g_tickMixDeferrals.fetch_add(1, std::memory_order_relaxed);
                break;
            }
            g_tickForcedJoins.fetch_add(1, std::memory_order_relaxed);
            const uint32_t tenths = static_cast<uint32_t>(backlog * 10.0);
            uint32_t seen = g_tickMaxBacklogTenths.load(std::memory_order_relaxed);
            while (tenths > seen && !g_tickMaxBacklogTenths.compare_exchange_weak(seen, tenths, std::memory_order_relaxed)) {
            }
        }
        {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            if (g_ai.accumulatorSeconds < blockDuration) {
                break;
            }
            g_ai.accumulatorSeconds -= blockDuration;
            g_ai.bytesLeft = 0;
        }

        // Everything below reads what the AX mix wrote (PushAudioBlock) or runs guest code
        // that reads its PB write-back and aux buffers (__AXOutNewFrame via the AI DMA
        // callback), so the mix worker must finish first; the join also publishes its
        // aux-out shadow.
        AxDspHle::JoinMixWorker();

        if (!EnsureAudioBackend(sampleRate)) {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            if (!g_ai.loggedBackendFailure) {
                g_ai.loggedBackendFailure = true;
                ReportAudioProblem("Audio", "audio backend unavailable; dropping samples");
            }
        } else {
            const auto pushStart = std::chrono::steady_clock::now();
            const bool pushed = PushAudioBlock(startAddr, length);
            g_tickPushNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now() - pushStart).count()), std::memory_order_relaxed);
            if (!pushed) {
                std::lock_guard<std::mutex> lock(g_ai.mutex);
                if (!g_ai.loggedAccessFailure) {
                    g_ai.loggedAccessFailure = true;
                    ReportAudioProblem("Audio", "failed to read DMA buffer; disabling audio DMA");
                }
                g_ai.enabled = false;
                return;
            }
        }

        if (callback != 0) {
            // Pointer lookup avoids copying the registry record per audio block.
            const auto* info = TranslatedFunctionRegistry::FindByAddressPtr(callback);
            if (!info || !info->rawCpuInvoker) {
                std::lock_guard<std::mutex> lock(g_ai.mutex);
                if (!g_ai.loggedMissingCallback) {
                    g_ai.loggedMissingCallback = true;
                    ReportAudioProblem("Audio", "AI DMA callback not registered; skipping");
                }
            } else {
                const auto callbackStart = std::chrono::steady_clock::now();
                const uint64_t awayBefore = OS_HLE_PreemptAwayNanos();
                Memory::TryWrite32(kAICallbackBusyAddr, 1);
                InvokeIndirectCpu(callback, cpu);
                Memory::TryWrite32(kAICallbackBusyAddr, 0);
                AxDspHle::ServiceDeferredCallbacks();
                g_tickCallbackAwayNanos.fetch_add(OS_HLE_PreemptAwayNanos() - awayBefore, std::memory_order_relaxed);
                g_tickCallbackNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now() - callbackStart).count()), std::memory_order_relaxed);
            }
        }
        g_tickBlocks.fetch_add(1, std::memory_order_relaxed);

        {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            startAddr = g_ai.startAddr;
            length = g_ai.length;
            callback = g_ai.callback;
            sampleRate = g_ai.sampleRate;
            g_ai.bytesLeft = g_ai.length;
        }
        // The callback may have queued a block of another length: the movie player (Mobiclip) varies
        // them, where AX keeps 3 ms. Timing it by the first block's length pushed more audio than time
        // passed whenever a tick took several blocks, as under the 30 FPS Lock (movies came in at
        // 1.5-1.85x real time and the stretcher played them at up to 2x: the stutter).
        blockDuration = sampleRate != 0 ? durationOf(length, sampleRate) : 0.0;
        if (blockDuration <= 0.0) {
            break;
        }

        if (++blocksCompleted >= kMaxBlocksPerTick) {
            break;
        }
    }

    // After the blocks, so __AXSyncPBs has copied the DSP's voice positions into the AXVPBs.
    if (blocksCompleted > 0) {
        UtageStreamGuard();
    }

    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        if (g_ai.length != 0 && blockDuration > 0.0) {
            const double bytesRemaining = g_ai.length * (g_ai.accumulatorSeconds / blockDuration);
            if (bytesRemaining < static_cast<double>(g_ai.length)) {
                g_ai.bytesLeft = g_ai.length - static_cast<uint32_t>(bytesRemaining);
            }
        }
        g_ai.tickActive = false;
        activeTickReset.armed = false;
    }
}

// Save states (savestate.cpp): 8 words in, or out with restore.
bool Audio_SaveStateWords(bool restore, uint32_t* w, size_t n) {
    if (n != 8) return false;
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    if (!restore) {
        w[0] = g_ai.startAddr;
        w[1] = g_ai.registerStartAddr;
        w[2] = g_ai.length;
        w[3] = g_ai.callback;
        w[4] = g_ai.enabled ? 1u : 0u;
        w[5] = g_ai.sampleRate;
        w[6] = g_ai.bytesLeft;
        w[7] = 0;
        return true;
    }
    g_ai.startAddr = w[0];
    g_ai.registerStartAddr = w[1];
    g_ai.length = w[2];
    g_ai.callback = w[3];
    g_ai.enabled = w[4] != 0;
    if (w[5] != 0) g_ai.sampleRate = w[5];
    g_ai.bytesLeft = w[6];
    g_ai.accumulatorSeconds = 0.0;
    return true;
}

namespace {

// Wall-clock delta since the previous poll, from whichever pump ran it. All
// pumps live on the guest thread, so the one thread_local cursor is shared and
// no interval is ever counted twice or dropped between them.
int64_t ConsumeAudioPollDeltaMicros()
{
    using Clock = std::chrono::steady_clock;
    static thread_local Clock::time_point lastPoll = Clock::now();

    const Clock::time_point now = Clock::now();
    const auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(now - lastPoll);
    // Advance by what is returned, not to `now`: the idle loop polls hundreds of times a second,
    // and dropping each poll's sub-microsecond remainder starved the output by ~0.4 ms a second.
    lastPoll += elapsed;

    // Cap the catch-up interval after a debugger pause or host stall; backlog drains via
    // kMaxBlocksPerTick per pass. Never return early on a zero delta: two scheduler passes
    // can land in the same microsecond and the backlog still needs servicing.
    constexpr int64_t kMaxPollDeltaMicros = 100'000;
    if (elapsed.count() > kMaxPollDeltaMicros) {
        lastPoll = now;
    }
    // microseconds::rep is long long; int64_t is long on LP64 Linux/Android.
    return std::clamp<int64_t>(elapsed.count(), 0, kMaxPollDeltaMicros);
}

} // namespace

namespace {

// One DMA block's length on the virtual timeline: 0x180 bytes of 32 kHz stereo (3 ms) is exactly
// 182250 ticks.
uint64_t DetBlockTicks(uint32_t length, uint32_t sampleRate)
{
    const uint64_t bytesPerSecond = static_cast<uint64_t>(sampleRate) * kAudioChannels * kBytesPerSample;
    return bytesPerSecond == 0 ? 0 : static_cast<uint64_t>(length) * TimeBaseContract::kTicksPerSecond / bytesPerSecond;
}

// Deterministic counterpart of Audio_HLE_Tick: delivers every block whose virtual completion time
// has passed, in the same order (mix join, output push, AI DMA callback, deferred AX callbacks).
void AudioTickDeterministic(CpuContext* ctx)
{
    uint32_t startAddr = 0;
    uint32_t length = 0;
    uint32_t callback = 0;
    uint32_t sampleRate = kDefaultSampleRate;
    {
        std::lock_guard<std::mutex> lock(g_ai.mutex);
        if (!g_ai.enabled || g_ai.startAddr == 0 || g_ai.length == 0 || g_ai.sampleRate == 0 || g_ai.tickActive) {
            return;
        }
        startAddr = g_ai.startAddr;
        length = g_ai.length;
        callback = g_ai.callback;
        sampleRate = g_ai.sampleRate;
        const uint64_t blockTicks = DetBlockTicks(length, sampleRate);
        if (blockTicks == 0) {
            return;
        }
        if (g_ai.detBlockDueTicks == 0) {
            g_ai.detBlockDueTicks = DetClock::Now() + blockTicks;
        }
        if (DetClock::Now() < g_ai.detBlockDueTicks) {
            return;
        }
        g_ai.tickActive = true;
    }

    struct ActiveTickReset {
        ~ActiveTickReset()
        {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            g_ai.tickActive = false;
        }
    } activeTickReset;

    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    CpuContextScope scope(cpu);

    for (int blocksCompleted = 0; blocksCompleted < kMaxBlocksPerTick; ++blocksCompleted) {
        {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            if (DetClock::Now() < g_ai.detBlockDueTicks) {
                break;
            }
            g_ai.detBlockDueTicks += DetBlockTicks(length, sampleRate);
            g_ai.bytesLeft = 0;
        }

        AxDspHle::JoinMixWorker();
        if (EnsureAudioBackend(sampleRate) && !PushAudioBlock(startAddr, length)) {
            std::lock_guard<std::mutex> lock(g_ai.mutex);
            if (!g_ai.loggedAccessFailure) {
                g_ai.loggedAccessFailure = true;
                ReportAudioProblem("Audio", "failed to read DMA buffer; disabling audio DMA");
            }
            g_ai.enabled = false;
            return;
        }

        if (callback != 0) {
            const auto* info = TranslatedFunctionRegistry::FindByAddressPtr(callback);
            if (info && info->rawCpuInvoker) {
                Memory::TryWrite32(kAICallbackBusyAddr, 1);
                InvokeIndirectCpu(callback, cpu);
                Memory::TryWrite32(kAICallbackBusyAddr, 0);
                AxDspHle::ServiceDeferredCallbacks();
            }
        }

        std::lock_guard<std::mutex> lock(g_ai.mutex);
        startAddr = g_ai.startAddr;
        length = g_ai.length;
        callback = g_ai.callback;
        sampleRate = g_ai.sampleRate;
        g_ai.bytesLeft = g_ai.length;
        if (!g_ai.enabled || startAddr == 0 || length == 0 || DetBlockTicks(length, sampleRate) == 0) {
            break;
        }
    }

    std::lock_guard<std::mutex> lock(g_ai.mutex);
    const uint64_t blockTicks = DetBlockTicks(g_ai.length, g_ai.sampleRate);
    const uint64_t now = DetClock::Now();
    if (blockTicks != 0 && g_ai.detBlockDueTicks > now) {
        // The guest polls AIGetDMABytesLeft to size its work; report what is left of this block.
        const uint64_t remaining = std::min<uint64_t>(g_ai.detBlockDueTicks - now, blockTicks);
        g_ai.bytesLeft = static_cast<uint32_t>(remaining * g_ai.length / blockTicks) & ~0x1Fu;
    }
}

} // namespace

uint64_t Audio_HLE_DetNextEventTicks()
{
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    if (!g_ai.enabled || g_ai.startAddr == 0 || g_ai.length == 0 || g_ai.sampleRate == 0) {
        return DetClock::kNever;
    }
    if (g_ai.detBlockDueTicks == 0) {
        return DetClock::Now();  // not armed yet: the next poll arms it
    }
    return g_ai.detBlockDueTicks;
}

void Audio_HLE_Poll(CpuContext* ctx)
{
    MusicAttenuation::TickGuest();
    if (DetClock::Enabled()) {
        AudioTickDeterministic(ctx);
        return;
    }
    Audio_HLE_Tick(ctx, static_cast<uint32_t>(ConsumeAudioPollDeltaMicros()));
}

void Audio_HLE_PollDeferred()
{
    // A wall-clock pump; deterministic mode delivers audio blocks only from the scheduler.
    if (DetClock::Enabled()) {
        return;
    }
    static const bool s_off = [] {
        const char* v = std::getenv("BASARA_AUDIO_DEFERRED");
        return v && *v == '0';
    }();
    if (s_off) {
        return;
    }
    if (!OS_HLE_InterruptsEnabled()) {
        // Leave the elapsed interval unconsumed so the next poll still sees it.
        return;
    }

    GuestInterruptCallbackContext interrupt;
    CpuContext* cpu = interrupt.get();

    OS_HLE_BeginDeferredGuestCallbacks();
    try {
        Audio_HLE_Tick(cpu, static_cast<uint32_t>(ConsumeAudioPollDeltaMicros()));
    } catch (...) {
        OS_HLE_EndDeferredGuestCallbacks();
        throw;
    }
    OS_HLE_EndDeferredGuestCallbacks();
}
