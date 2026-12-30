// Save states (test build, feature/savestate): save the whole game into a slot and load it back, from the
// in-game menu. Design: option (g), the "rendezvous load".
//
// Where: only at the frame head, sMain's update calling the fps apply 0x800EA558 from 0x800CC6D4
// (basara_frameskip.cpp calls SaveState_FrameHead there). At that point every other guest thread is parked
// in an HLE wait (OSSleepTicks or OSSleepThread) at a known site; the census found that in every frame of
// the title, menus, map screens, cutscenes and battles. Outside loading screens, movies and save dialogs
// they are the same five threads at the same sites in every session.
//
// Save: guest RAM (MEM1, MEM2, the Kamek area, the locked cache; all-zero 64 KiB blocks left out), each
// parked thread's register file and wait site, the main thread's registers, and the host state the game
// can see or that mirrors it: the time base, interrupts, VI, the AI DMA registers, the AX DSP mail state,
// the GX HLE state, the TLUT objects, aurora's logical GX state (decoded registers, the GX shadow, the
// register caches), the frameskip/camera mirrors and a manifest of NAND /tmp (the disc archives the game
// copies there). Copying RAM runs on the game thread (tens of ms); compression (zstd 1) and the file write
// run on a worker.
//
// Load: the file is read and unpacked on the worker, then applied at a frame head of THIS process where
// the same threads are parked at the same sites, with the same guest stack chains, and main is at the same
// guest SP. RAM and host state are put back, each parked thread gets its saved registers, main gets its
// saved registers, and the register guards made before the load skip their restore (g_saveStateLoadEpoch,
// abi_bridge.h). No host stack is saved: the current process's own parked host frames carry on, so a state
// survives an app restart. Before a load the game's NAND save is copied to States/nand_backup.
//
// Cost when unused: one relaxed atomic load per frame head, plus a few stores per guest thread park.
#include "cheats_extra.h"
#include "abi_bridge.h"
#include "det_clock.h"
#include "fiber_manager.h"
#include "memory.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "hle/os/os_internal.h"
#include "hle/storage/nand_internal.h"
#include "hle/audio/ax_dsp.h"
#include "hle/gx/gx_internal.h"
#include <aurora/aurora.h>
#include <xxhash.h>
#include <zstd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <deque>
#include <filesystem>
#include <fstream>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#if defined(__ANDROID__) || defined(__linux__)
#include <link.h>
#endif
#if defined(__ANDROID__)
#include <jni.h>
#endif

// Elsewhere in the runtime (FIXes in tools/u_manual.py).
uint64_t SaveStateTimeBase();
void SaveStateSetTimeBase(uint64_t value);
// utage_roster.cpp: the extra characters' side of a state (its own chunk "ROST", only with extra characters installed)
namespace UtageRoster {
void StateBeforeSave();
void StateWrite(std::vector<uint8_t>& out);
bool StateCheck(const uint8_t* p, size_t n, const std::function<uint32_t(uint32_t)>& word, std::string& why);
void StateLoaded(const uint8_t* p, size_t n);
// the game's own generals' switching (utage_own_ougi.inc), chunk "OWNZ": only while one has his packs
void OwnOugiStateWrite(std::vector<uint8_t>& out);
void OwnOugiStateLoaded(const uint8_t* p, size_t n);
void ShortNamesIn(std::vector<uint8_t>& table);  // utage_roster.h: a long folder name of a mod as this app has it in its own table
}
bool VI_SaveStateWords(bool restore, uint32_t* w, size_t n);
bool Audio_SaveStateWords(bool restore, uint32_t* w, size_t n);
namespace AxDspHle {
void SaveStateBytes(std::vector<uint8_t>& out);
bool LoadStateBytes(const uint8_t* p, size_t n);
}
void GxSaveStateZScale(bool restore, float* v);
void GxSaveStateResetCaches();
void UtageSaveStateMirrors(bool restore, float* fps, uint8_t* flags);
size_t NandPendingCallbackCount();
size_t DVD_HLE_AsyncPending();  // dvd.cpp: asynchronous reads not yet delivered
namespace OsHleInternal {
bool SleepTimerIsPending(uint32_t threadPtr);
}
extern "C" bool AuroraGxThreadEnabled();
extern "C" uint64_t AuroraGxThreadMark();
extern "C" void AuroraGxThreadWaitMark(uint64_t ticket);
extern "C" void GX__LoadTexObj_80170f2c(uint32_t oa, uint32_t tid);

namespace SaveStateImpl {

using Clock = std::chrono::steady_clock;
namespace fs = std::filesystem;

constexpr uint32_t kSchema = 1;
constexpr uint32_t kMainThread = 0x8097E918u;  // the default thread (MT's game loop)
constexpr uint32_t kFrameHeadLr = 0x800CC6D4u;
constexpr int kSlots = 5;
constexpr double kSaveTimeoutSeconds = 3.0;
constexpr double kLoadTimeoutSeconds = 10.0;
constexpr uint32_t kBlock = 64u * 1024u;

double Seconds(Clock::time_point a, Clock::time_point b) { return std::chrono::duration<double>(b - a).count(); }
double Ms(Clock::time_point a, Clock::time_point b) { return std::chrono::duration<double, std::milli>(b - a).count(); }

uint32_t Rd32(uint32_t a) {
    uint32_t v = 0;
    return ::Memory::TryRead32(a, v) ? v : 0xDEADDEADu;
}

// ---------------------------------------------------------------------------------------------------
// Wait notes: where each guest thread parked last (os_sleep.cpp calls SaveStateNoteWait at every park).
// Only the game thread writes and reads them (all guest fibers run on it).
struct WaitNote {
    uint32_t thread = 0;
    uint32_t kind = 0;  // 1 OSSleepThread (arg = queue), 2 OSSleepTicks (arg = ticks, low word)
    uint32_t arg = 0;
    uint32_t lr = 0;
    uint32_t sp = 0;
    uint32_t r4 = 0;
    int32_t irq = 0;
};
constexpr size_t kNoteSlots = 512;
WaitNote g_notes[kNoteSlots];

WaitNote* FindNote(uint32_t thread, bool create) {
    const size_t start = (thread >> 5) * 2654435761u % kNoteSlots;
    for (size_t i = 0; i < 8; ++i) {
        WaitNote& n = g_notes[(start + i) % kNoteSlots];
        if (n.thread == thread) return &n;
        if (n.thread == 0) {
            if (!create) return nullptr;
            n.thread = thread;
            return &n;
        }
    }
    if (!create) return nullptr;
    WaitNote& n = g_notes[start];  // full around here: reuse (a lost note only refuses a save)
    n = WaitNote{};
    n.thread = thread;
    return &n;
}

// ---------------------------------------------------------------------------------------------------
// Little helpers for the byte stream.
struct Writer {
    std::vector<uint8_t>& out;
    void Bytes(const void* p, size_t n) {
        const auto* b = static_cast<const uint8_t*>(p);
        out.insert(out.end(), b, b + n);
    }
    template <typename T>
    void Pod(const T& v) {
        static_assert(std::is_trivially_copyable_v<T>);
        Bytes(&v, sizeof(T));
    }
    void Str(const std::string& s) {
        Pod(static_cast<uint32_t>(s.size()));
        Bytes(s.data(), s.size());
    }
};

struct Reader {
    const uint8_t* p;
    size_t n;
    size_t pos = 0;
    bool ok = true;
    bool Bytes(void* dst, size_t len) {
        if (!ok || len > n - pos) return ok = false;
        std::memcpy(dst, p + pos, len);
        pos += len;
        return true;
    }
    template <typename T>
    bool Pod(T& v) {
        return Bytes(&v, sizeof(T));
    }
    bool Str(std::string& s) {
        uint32_t len = 0;
        if (!Pod(len) || len > n - pos) return ok = false;
        s.assign(reinterpret_cast<const char*>(p + pos), len);
        pos += len;
        return true;
    }
    const uint8_t* Skip(size_t len) {
        if (!ok || len > n - pos) {
            ok = false;
            return nullptr;
        }
        const uint8_t* at = p + pos;
        pos += len;
        return at;
    }
};

constexpr uint32_t Fourcc(const char (&s)[5]) {
    return static_cast<uint32_t>(s[0]) | (static_cast<uint32_t>(s[1]) << 8) | (static_cast<uint32_t>(s[2]) << 16) |
           (static_cast<uint32_t>(s[3]) << 24);
}

void PutChunk(std::vector<uint8_t>& out, uint32_t fourcc, const std::vector<uint8_t>& body) {
    Writer w{out};
    w.Pod(fourcc);
    w.Pod(static_cast<uint64_t>(body.size()));
    w.Bytes(body.data(), body.size());
}

// ---------------------------------------------------------------------------------------------------
// Identity.
std::string BuildId() {
    static const std::string id = [] {
#if defined(__ANDROID__) || defined(__linux__)
        struct Search {
            uintptr_t address;
            std::string out;
        } search{reinterpret_cast<uintptr_t>(&BuildId), {}};
        dl_iterate_phdr(
            [](dl_phdr_info* info, size_t, void* data) -> int {
                auto* s = static_cast<Search*>(data);
                bool mine = false;
                for (int i = 0; i < info->dlpi_phnum && !mine; ++i) {
                    const ElfW(Phdr)& ph = info->dlpi_phdr[i];
                    const uintptr_t start = info->dlpi_addr + ph.p_vaddr;
                    mine = ph.p_type == PT_LOAD && s->address >= start && s->address < start + ph.p_memsz;
                }
                if (!mine) return 0;
                for (int i = 0; i < info->dlpi_phnum; ++i) {
                    const ElfW(Phdr)& ph = info->dlpi_phdr[i];
                    if (ph.p_type != PT_NOTE) continue;
                    const auto* note = reinterpret_cast<const uint8_t*>(info->dlpi_addr + ph.p_vaddr);
                    const uint8_t* end = note + ph.p_memsz;
                    while (note + sizeof(ElfW(Nhdr)) <= end) {
                        const auto* h = reinterpret_cast<const ElfW(Nhdr)*>(note);
                        const uint8_t* name = note + sizeof(ElfW(Nhdr));
                        const uint8_t* desc = name + ((h->n_namesz + 3u) & ~3u);
                        if (h->n_type == NT_GNU_BUILD_ID && h->n_namesz == 4 && std::memcmp(name, "GNU", 4) == 0) {
                            char hex[3];
                            for (size_t k = 0; k < h->n_descsz && k < 20; ++k) {
                                std::snprintf(hex, sizeof(hex), "%02x", desc[k]);
                                s->out += hex;
                            }
                            return 1;
                        }
                        note = desc + ((h->n_descsz + 3u) & ~3u);
                    }
                }
                return 1;
            },
            &search);
        return search.out.empty() ? std::string("unknown") : search.out;
#else
        return std::string("pc-") + __DATE__ + " " + __TIME__;
#endif
    }();
    return id;
}

// The translation patch in use: GameActivity sets BASARA_STATE_PATCH ("<id> <version>", "none").
std::string PatchIdentity() {
    const char* v = std::getenv("BASARA_STATE_PATCH");
    return v != nullptr && v[0] != '\0' ? std::string(v) : std::string("unknown");
}

std::string AppVersion() {
    const char* v = std::getenv("BASARA_APP_VERSION");
    return v != nullptr && v[0] != '\0' ? std::string(v) : std::string("pc");
}

fs::path StateDir() {
    static const fs::path dir = [] {
        if (const char* v = std::getenv("BASARA_STATE_DIR"); v != nullptr && v[0] != '\0') return fs::u8path(v);
        return RuntimeConfigFile::ApplicationDataDirectory() / "States";
    }();
    return dir;
}

fs::path BackupDir() { return StateDir() / "nand_backup"; }

fs::path SlotPath(int slot, const char* ext) {
    return StateDir() / ("slot" + std::to_string(slot) + ext);
}

// ---------------------------------------------------------------------------------------------------
// File header: 512 bytes, then the zstd frame of the payload.
struct FileHeader {
    char magic[8];  // "SB3UST01"
    uint32_t schema;
    uint32_t headerBytes;
    char gameId[8];
    char buildId[48];
    char appVersion[32];
    char patch[96];
    char scene[16];
    int64_t unixTime;
    uint64_t rawSize;
    uint64_t compSize;
    uint64_t rawHash;
    uint32_t level;
    uint32_t slot;
    double saveMs;
    uint8_t rosterKept;  // 1: saved by an app that keeps the extra characters' side (chunk "ROST" when there is one); 0: older
    uint8_t reserved[512 - 8 - 4 - 4 - 8 - 48 - 32 - 96 - 16 - 8 - 8 - 8 - 8 - 4 - 4 - 8 - 1];
};
static_assert(sizeof(FileHeader) == 512);

template <size_t N>
void CopyText(char (&dst)[N], const std::string& s) {
    std::memset(dst, 0, N);
    std::memcpy(dst, s.data(), std::min(N - 1, s.size()));
}
template <size_t N>
std::string Text(const char (&src)[N]) {
    return std::string(src, strnlen(src, N));
}

// ---------------------------------------------------------------------------------------------------
// Status for the app (nativeStateResult) and the log.
std::mutex g_statusMutex;
std::string g_status;

void SetStatus(const std::string& s) {
    std::lock_guard<std::mutex> lock(g_statusMutex);
    g_status = s;
}

// ---------------------------------------------------------------------------------------------------
// One parked thread, as saved and as found.
struct ParkRec {
    uint32_t thread = 0;
    uint32_t kind = 0;
    uint32_t lr = 0;
    uint32_t sp = 0;
    uint32_t arg = 0;
    uint32_t r4 = 0;
    int32_t irq = 0;
    uint32_t pad = 0;
    uint64_t chain = 0;
    CpuContext ctx{};
};

// The guest stack's back chain from `sp`: every frame's back pointer and saved return address.
uint64_t ChainHash(uint32_t sp) {
    uint64_t h = 1469598103934665603ull;
    for (int i = 0; i < 24 && sp != 0; ++i) {
        const uint32_t back = Rd32(sp);
        if (back == 0xDEADDEADu || back == 0 || back <= sp || back - sp > 0x100000u) break;
        const uint32_t lr = Rd32(back + 4u);
        h = (h ^ back) * 1099511628211ull;
        h = (h ^ lr) * 1099511628211ull;
        sp = back;
    }
    return h;
}

struct FiberView {
    uint32_t thread;
    bool terminated;
    bool scheduler;
    CpuContext ctx;
};

// Every live non-main thread parked at a noted wait; false (with a reason) when one is not.
bool CollectParks(std::vector<ParkRec>& out, std::string& why) {
    std::vector<FiberView> fibers;
    Fiber::GuestFiberManager::ForEachFiberForSaveState(
        [](void* user, uint32_t thread, Fiber::GuestFiber& f) {
            static_cast<std::vector<FiberView>*>(user)->push_back({thread, f.terminated, f.isSchedulerFiber, f.cpuContext});
        },
        &fibers);
    std::sort(fibers.begin(), fibers.end(), [](const FiberView& a, const FiberView& b) { return a.thread < b.thread; });
    for (const FiberView& f : fibers) {
        if (f.terminated || f.scheduler || f.thread == kMainThread) continue;
        const uint16_t osState = static_cast<uint16_t>(Rd32(f.thread + 0x2C8u) >> 16);
        if (osState == 0 || osState == 8) continue;  // not started / moribund
        const int32_t suspend = static_cast<int32_t>(Rd32(f.thread + 0x2CCu));
        const uint32_t queue = Rd32(f.thread + 0x2DCu);
        const WaitNote* note = FindNote(f.thread, false);
        char buf[160];
        if (note == nullptr || note->lr != f.ctx.lr || note->sp != f.ctx.gpr[1]) {
            std::snprintf(buf, sizeof(buf), "thread %08X is not parked at a known wait (lr %08X sp %08X)", f.thread,
                          f.ctx.lr, f.ctx.gpr[1]);
            why = buf;
            return false;
        }
        const bool parked = note->kind == 1 ? (osState == OsHleInternal::kThreadStateWaiting && queue == note->arg)
                                            : (note->kind == 2 && osState == OsHleInternal::kThreadStateReady &&
                                               suspend > 0 && OsHleInternal::SleepTimerIsPending(f.thread));
        if (!parked) {
            std::snprintf(buf, sizeof(buf), "thread %08X is running (state %u, suspend %d)", f.thread, osState, suspend);
            why = buf;
            return false;
        }
        ParkRec r;
        r.thread = f.thread;
        r.kind = note->kind;
        r.lr = note->lr;
        r.sp = note->sp;
        r.arg = note->kind == 1 ? note->arg : 0;  // a sleep's length is data, not identity
        r.r4 = note->kind == 1 ? note->r4 : 0;
        r.irq = note->irq;
        r.chain = ChainHash(note->sp);
        r.ctx = f.ctx;
        out.push_back(r);
    }
    return true;
}

bool MovieOpen() {
    const uint32_t movies = Rd32(0x808F34A8u);
    return movies != 0 && movies != 0xDEADDEADu && Rd32(movies + 0x34u) != 0 && Rd32(movies + 0x34u) != 0xDEADDEADu;
}

// Anything that makes this frame head a bad place to save or load, beyond the threads.
bool HostBusy(std::string& why) {
    if (DetClock::Enabled()) {
        why = "deterministic/LAN play";
        return true;
    }
    {
        std::lock_guard<std::mutex> lock(g_fdMutex);
        if (!g_fileHandles.empty()) {
            why = "a NAND file is open (saving)";
            return true;
        }
    }
    if (NandPendingCallbackCount() != 0) {
        why = "NAND callbacks pending";
        return true;
    }
    if (DVD_HLE_AsyncPending() != 0) {
        why = "a disc read is in flight";
        return true;
    }
    if (MovieOpen()) {
        why = "a movie is playing";
        return true;
    }
    if (g_hleGxState.inBegin || g_hleGxState.fifoByteCount != 0 || IsDisplayListActive()) {
        why = "GX is mid-draw";
        return true;
    }
    return false;
}

void Quiesce() {
    AxDspHle::JoinMixWorker();
    if (AuroraGxThreadEnabled()) AuroraGxThreadWaitMark(AuroraGxThreadMark());
    aurora_wait_for_frame_worker();
}

// An MT object's class name: vtable slot 6 is getDTI, a lis/addi/blr returning its MtDTI, whose +4 is the name
// (as basara_frameskip.cpp's lock target reads it).
std::string ClassName(uint32_t obj) {
    std::string name;
    const uint32_t vt = Rd32(obj);
    if (obj == 0 || vt < 0x80000000u || vt == 0xDEADDEADu) return name;
    const uint32_t fn = Rd32(vt + 0x18u), i0 = Rd32(fn), i1 = Rd32(fn + 4u), i2 = Rd32(fn + 8u);
    if ((i0 >> 26) != 15u || (i1 >> 26) != 14u || i2 != 0x4E800020u) return name;
    const uint32_t dti = ((i0 & 0xFFFFu) << 16) + static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(i1 & 0xFFFFu)));
    const uint32_t text = Rd32(dti + 4u);
    for (uint32_t k = 0; k < 32 && text != 0xDEADDEADu; ++k) {
        const uint32_t word = Rd32((text + k) & ~3u);
        const char c = static_cast<char>((word >> (8 * (3 - ((text + k) & 3u)))) & 0xFFu);
        if (c == 0) break;
        name.push_back(c);
    }
    return name;
}

// For the slot list: a battle has the player camera (sUnit move line 38, uPlCamera); the game asks for 30 fps
// in its cutscenes.
std::string SceneLabel(float fps) {
    const uint32_t unitSystem = Rd32(0x808F4020u);
    const uint32_t camera = unitSystem != 0 && unitSystem != 0xDEADDEADu ? Rd32(unitSystem + 0x20u + 0x18u * 38u + 0xCu) : 0;
    const bool battle = camera != 0 && camera != 0xDEADDEADu && ClassName(camera) == "uPlCamera";
    if (fps == 30.0f) return battle ? "battle-cutscene" : "cutscene";
    return battle ? "battle" : "menu";
}

// ---------------------------------------------------------------------------------------------------
// Guest RAM.
struct Region {
    uint32_t base;
    uint32_t size;
};
std::vector<Region> Regions() {
    std::vector<Region> r = {{0x80000000u, 24u << 20}, {0x90000000u, 128u << 20}, {0x81800000u, 2u << 20},
                             {0xE0000000u, 0x4000u}};
    std::vector<Region> out;
    for (const Region& x : r) {
        if (::Memory::Contains(x.base, x.size) && ::Memory::GetPointer(x.base, x.size) != nullptr) out.push_back(x);
    }
    return out;
}

bool AllZero(const uint8_t* p, size_t n) {
    const auto* w = reinterpret_cast<const uint64_t*>(p);
    const size_t words = n / 8;
    for (size_t i = 0; i < words; i += 8) {
        uint64_t acc = 0;
        for (size_t k = i; k < std::min(words, i + 8); ++k) acc |= w[k];
        if (acc != 0) return false;
    }
    for (size_t i = words * 8; i < n; ++i) {
        if (p[i] != 0) return false;
    }
    return true;
}

// RAM chunk: per region base, size, block size, block count, a bitmap of non-zero blocks, their bytes.
void CaptureRam(std::vector<uint8_t>& out, size_t& nonZeroBytes) {
    Writer w{out};
    const auto regions = Regions();
    w.Pod(static_cast<uint32_t>(regions.size()));
    nonZeroBytes = 0;
    for (const Region& r : regions) {
        const uint8_t* p = ::Memory::GetPointer(r.base, r.size);
        const uint32_t block = std::min(kBlock, r.size);
        const uint32_t count = (r.size + block - 1) / block;
        std::vector<uint8_t> bitmap((count + 7) / 8, 0);
        for (uint32_t i = 0; i < count; ++i) {
            const uint32_t len = std::min(block, r.size - i * block);
            if (!AllZero(p + static_cast<size_t>(i) * block, len)) bitmap[i / 8] |= static_cast<uint8_t>(1u << (i % 8));
        }
        w.Pod(r.base);
        w.Pod(r.size);
        w.Pod(block);
        w.Pod(count);
        w.Bytes(bitmap.data(), bitmap.size());
        for (uint32_t i = 0; i < count; ++i) {
            if ((bitmap[i / 8] & (1u << (i % 8))) == 0) continue;
            const uint32_t len = std::min(block, r.size - i * block);
            w.Bytes(p + static_cast<size_t>(i) * block, len);
            nonZeroBytes += len;
        }
    }
}

bool CheckRam(const uint8_t* p, size_t n, std::string& why) {
    Reader rd{p, n};
    uint32_t regions = 0;
    rd.Pod(regions);
    const auto here = Regions();
    for (uint32_t k = 0; k < regions && rd.ok; ++k) {
        uint32_t base = 0, size = 0, block = 0, count = 0;
        rd.Pod(base);
        rd.Pod(size);
        rd.Pod(block);
        rd.Pod(count);
        if (!rd.ok || block == 0 || count != (size + block - 1) / block) break;
        const bool known = std::any_of(here.begin(), here.end(), [&](const Region& r) { return r.base == base && r.size == size; });
        if (!known) {
            why = "the state's memory layout differs";
            return false;
        }
        const uint8_t* bitmap = rd.Skip((count + 7) / 8);
        if (bitmap == nullptr) break;
        for (uint32_t i = 0; i < count; ++i) {
            if ((bitmap[i / 8] & (1u << (i % 8))) != 0 && rd.Skip(std::min(block, size - i * block)) == nullptr) break;
        }
    }
    if (!rd.ok || rd.pos != n) {
        why = "the state's memory image is damaged";
        return false;
    }
    return true;
}

// A piece of a state's memory image (zeros where a block was left out); false when it is not in it.
bool RamPiece(const uint8_t* p, size_t n, uint32_t addr, uint32_t len, std::vector<uint8_t>& out) {
    Reader rd{p, n};
    uint32_t regions = 0;
    rd.Pod(regions);
    for (uint32_t k = 0; k < regions && rd.ok; ++k) {
        uint32_t base = 0, size = 0, block = 0, count = 0;
        rd.Pod(base);
        rd.Pod(size);
        rd.Pod(block);
        rd.Pod(count);
        const uint8_t* bitmap = rd.Skip((count + 7) / 8);
        if (bitmap == nullptr || block == 0) break;
        const bool here = addr >= base && addr - base <= size && len <= size - (addr - base);
        if (here) out.assign(len, 0);
        for (uint32_t i = 0; i < count; ++i) {
            if ((bitmap[i / 8] & (1u << (i % 8))) == 0) continue;
            const uint32_t at = i * block, bytes = std::min(block, size - at);
            const uint8_t* data = rd.Skip(bytes);
            if (data == nullptr) return false;
            if (!here) continue;
            const uint32_t from = std::max(at, addr - base), to = std::min(at + bytes, addr - base + len);
            if (from < to) std::memcpy(out.data() + (from - (addr - base)), data + (from - at), to - from);
        }
        if (here) return true;
    }
    return false;
}

// One big-endian word of a state's memory image (0: not in it, or a block left out because it was all zero).
uint32_t RamWord(const uint8_t* p, size_t n, uint32_t addr) {
    Reader rd{p, n};
    uint32_t regions = 0;
    rd.Pod(regions);
    for (uint32_t k = 0; k < regions && rd.ok; ++k) {
        uint32_t base = 0, size = 0, block = 0, count = 0;
        rd.Pod(base);
        rd.Pod(size);
        rd.Pod(block);
        rd.Pod(count);
        const uint8_t* bitmap = rd.Skip((count + 7) / 8);
        if (bitmap == nullptr) break;
        const bool here = addr >= base && addr - base + 4u <= size;
        for (uint32_t i = 0; i < count; ++i) {
            const uint8_t* data = (bitmap[i / 8] & (1u << (i % 8))) != 0 ? rd.Skip(std::min(block, size - i * block)) : nullptr;
            if (!here || (addr - base) / block != i) continue;
            const uint32_t at = (addr - base) % block;
            if (data == nullptr || at + 4u > block) return 0;
            return uint32_t(data[at]) << 24 | uint32_t(data[at + 1]) << 16 | uint32_t(data[at + 2]) << 8 | data[at + 3];
        }
    }
    return 0;
}

void RestoreRam(const uint8_t* p, size_t n) {
    Reader rd{p, n};
    uint32_t regions = 0;
    rd.Pod(regions);
    for (uint32_t k = 0; k < regions; ++k) {
        uint32_t base = 0, size = 0, block = 0, count = 0;
        rd.Pod(base);
        rd.Pod(size);
        rd.Pod(block);
        rd.Pod(count);
        uint8_t* dst = ::Memory::GetPointer(base, size);
        const uint8_t* bitmap = rd.Skip((count + 7) / 8);
        for (uint32_t i = 0; i < count; ++i) {
            const uint32_t len = std::min(block, size - i * block);
            uint8_t* at = dst + static_cast<size_t>(i) * block;
            if ((bitmap[i / 8] & (1u << (i % 8))) != 0) {
                std::memcpy(at, rd.Skip(len), len);
            } else {
                std::memset(at, 0, len);
            }
        }
        // A RAM copy bumps none of the GX caches' write generations: notify the whole region, as a DMA.
        if (base == 0x80000000u || base == 0x90000000u) GxNotifyGuestRamDmaWrite(base, size);
    }
}

// ---------------------------------------------------------------------------------------------------
// GX HLE state (gx_internal.h globals).
struct GxHleBlob {
    GXAttrType vtxDesc[26];
    VtxAttrFmt vtxAttrFmt[8][26];
    HleGxState::VtxArray vtxArray[26];
    GXVtxFmt currentVtxFmt;
    float viewport[6];
    float projection[7];
    int32_t scissor[4];
    uint32_t alphaValid;
    TexCopyState texCopy;
    float zscale[3];
    BoundTexInfo bound[8];
};
static_assert(std::is_trivially_copyable_v<GxHleBlob>);

void CaptureGxHle(std::vector<uint8_t>& out) {
    GxHleBlob b{};
    std::memcpy(b.vtxDesc, g_hleGxState.vtxDesc, sizeof(b.vtxDesc));
    std::memcpy(b.vtxAttrFmt, g_hleGxState.vtxAttrFmt, sizeof(b.vtxAttrFmt));
    std::memcpy(b.vtxArray, g_hleGxState.vtxArray, sizeof(b.vtxArray));
    b.currentVtxFmt = g_hleGxState.currentVtxFmt;
    std::memcpy(b.viewport, g_viewportState, sizeof(b.viewport));
    std::memcpy(b.projection, g_projectionVector, sizeof(b.projection));
    b.scissor[0] = g_scissorLeft;
    b.scissor[1] = g_scissorTop;
    b.scissor[2] = g_scissorWidth;
    b.scissor[3] = g_scissorHeight;
    b.alphaValid = g_alphaCompareValid ? 1u : 0u;
    b.texCopy = g_texCopyState;
    GxSaveStateZScale(false, b.zscale);
    for (size_t i = 0; i < 8; ++i) b.bound[i] = g_boundTexMaps[i];
    Writer{out}.Pod(b);
    // The TLUT objects the game set up (the guest object itself is never written): addr, data, format, n.
    std::lock_guard<std::mutex> lock(g_tlutObjMutex);
    Writer w{out};
    w.Pod(static_cast<uint32_t>(g_TlutObjMeta.size()));
    for (const auto& [addr, meta] : g_TlutObjMeta) {
        w.Pod(addr);
        w.Pod(meta.dataAddr);
        w.Pod(meta.format);
        w.Pod(static_cast<uint32_t>(meta.entries));
    }
}

bool RestoreGxHle(const uint8_t* p, size_t n, GxHleBlob& b) {
    Reader rd{p, n};
    if (!rd.Pod(b)) return false;
    uint32_t tluts = 0;
    if (!rd.Pod(tluts) || static_cast<size_t>(tluts) * 16u != n - rd.pos) return false;
    std::memcpy(g_hleGxState.vtxDesc, b.vtxDesc, sizeof(b.vtxDesc));
    std::memcpy(g_hleGxState.vtxAttrFmt, b.vtxAttrFmt, sizeof(b.vtxAttrFmt));
    std::memcpy(g_hleGxState.vtxArray, b.vtxArray, sizeof(b.vtxArray));
    g_hleGxState.currentVtxFmt = b.currentVtxFmt;
    g_hleGxState.InvalidateVtxLayoutHash();
    std::memcpy(g_viewportState, b.viewport, sizeof(b.viewport));
    std::memcpy(g_projectionVector, b.projection, sizeof(b.projection));
    g_scissorLeft = b.scissor[0];
    g_scissorTop = b.scissor[1];
    g_scissorWidth = b.scissor[2];
    g_scissorHeight = b.scissor[3];
    g_alphaCompareValid = b.alphaValid != 0;
    g_texCopyState = b.texCopy;
    GxSaveStateZScale(true, b.zscale);
    for (auto& bound : g_boundTexMaps) bound = BoundTexInfo{};  // the next load of each slot goes to aurora
    std::lock_guard<std::mutex> lock(g_tlutObjMutex);
    for (uint32_t i = 0; i < tluts; ++i) {
        uint32_t addr = 0, data = 0, format = 0, entries = 0;
        rd.Pod(addr);
        rd.Pod(data);
        rd.Pod(format);
        rd.Pod(entries);
        SetTlutObjMeta(addr, data, format, static_cast<uint16_t>(entries)).dirty = true;  // rebuilt at its next load
    }
    return true;
}

// The textures bound at the save, bound again where the guest object still describes the same texture
// (the game may skip loading a texture it thinks is still bound).
int RebindTextures(const GxHleBlob& b) {
    int rebound = 0;
    for (uint32_t slot = 0; slot < 8; ++slot) {
        const BoundTexInfo& saved = b.bound[slot];
        if (saved.objAddr == 0 || !::Memory::Contains(saved.objAddr, 32)) continue;
        const TexObjMeta now = ExtractTexObjMetaFromGuest(saved.objAddr);
        if (now.dataAddr != saved.dataAddr || now.width != saved.width || now.height != saved.height ||
            now.format != saved.format) {
            continue;
        }
        GX__LoadTexObj_80170f2c(saved.objAddr, slot);
        ++rebound;
    }
    return rebound;
}

// ---------------------------------------------------------------------------------------------------
// NAND /tmp: the disc archives the game copied there. The state keeps a manifest (path, size, hash); the
// contents go once into States/tmpstore/<hash>.bin, so a fresh process gets them back at a load.
struct TmpEntry {
    std::string rel;
    uint64_t size = 0;
    uint64_t hash = 0;
};
struct TmpCacheEntry {
    uint64_t size = 0;
    int64_t mtime = 0;
    uint64_t hash = 0;
};
std::unordered_map<std::string, TmpCacheEntry> g_tmpHashCache;  // game thread only

fs::path TmpRoot() { return GetNandBasePath() / "tmp"; }
fs::path StorePath(uint64_t hash) {
    char name[40];
    std::snprintf(name, sizeof(name), "%016llx.bin", static_cast<unsigned long long>(hash));
    return StateDir() / "tmpstore" / name;
}

bool ReadFile(const fs::path& path, std::vector<uint8_t>& out) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    in.seekg(0, std::ios::end);
    const std::streamoff size = in.tellg();
    if (size < 0) return false;
    in.seekg(0);
    out.resize(static_cast<size_t>(size));
    in.read(reinterpret_cast<char*>(out.data()), size);
    return static_cast<bool>(in) || size == 0;
}

// Written to <path>.tmp, then renamed over <path>.
bool WriteFileAtomic(const fs::path& path, const void* data, size_t size) {
    std::error_code ec;
    fs::create_directories(path.parent_path(), ec);
    fs::path tmp = path;
    tmp += ".tmp";
    {
        std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
        if (!out) return false;
        out.write(static_cast<const char*>(data), static_cast<std::streamsize>(size));
        out.flush();
        if (!out) return false;
    }
    fs::rename(tmp, path, ec);
    if (ec) {
        fs::remove(path, ec);
        fs::rename(tmp, path, ec);
    }
    return !ec;
}

int64_t MtimeOf(const fs::path& p) {
    std::error_code ec;
    const auto t = fs::last_write_time(p, ec);
    return ec ? 0 : static_cast<int64_t>(t.time_since_epoch().count());
}

// Game thread: the manifest; contents the store lacks are handed to the worker in `pending`.
void ScanTmp(std::vector<TmpEntry>& manifest, std::vector<std::pair<uint64_t, std::vector<uint8_t>>>& pending) {
    std::error_code ec;
    const fs::path root = TmpRoot();
    if (!fs::is_directory(root, ec)) return;
    for (fs::recursive_directory_iterator it(root, fs::directory_options::skip_permission_denied, ec), end;
         !ec && it != end; it.increment(ec)) {
        if (!it->is_regular_file(ec)) continue;
        const fs::path& path = it->path();
        const std::string rel = fs::relative(path, root, ec).generic_string();
        const uint64_t size = it->file_size(ec);
        const int64_t mtime = MtimeOf(path);
        TmpCacheEntry& cached = g_tmpHashCache[rel];
        if (cached.size != size || cached.mtime != mtime || cached.hash == 0) {
            std::vector<uint8_t> bytes;
            if (!ReadFile(path, bytes)) continue;
            cached = {bytes.size(), mtime, XXH3_64bits(bytes.data(), bytes.size()) | 1u};
            if (!fs::exists(StorePath(cached.hash), ec)) pending.emplace_back(cached.hash, std::move(bytes));
        }
        manifest.push_back({rel, cached.size, cached.hash});
    }
}

// Game thread, at a load: every file of the manifest in /tmp, from the store where it is missing or differs.
bool SyncTmp(const std::vector<TmpEntry>& manifest, int& copied, std::string& why) {
    copied = 0;
    const fs::path root = TmpRoot();
    std::error_code ec;
    for (const TmpEntry& e : manifest) {
        const fs::path dst = root / fs::u8path(e.rel);
        const auto cached = g_tmpHashCache.find(e.rel);
        const int64_t mtime = MtimeOf(dst);
        bool same = false;
        if (fs::is_regular_file(dst, ec) && fs::file_size(dst, ec) == e.size) {
            if (cached != g_tmpHashCache.end() && cached->second.size == e.size && cached->second.mtime == mtime) {
                same = cached->second.hash == e.hash;
            } else {
                std::vector<uint8_t> bytes;
                if (ReadFile(dst, bytes)) {
                    const uint64_t h = XXH3_64bits(bytes.data(), bytes.size()) | 1u;
                    g_tmpHashCache[e.rel] = {bytes.size(), mtime, h};
                    same = h == e.hash;
                }
            }
        }
        if (same) continue;
        std::vector<uint8_t> bytes;
        if (!ReadFile(StorePath(e.hash), bytes) || bytes.size() != e.size ||
            (XXH3_64bits(bytes.data(), bytes.size()) | 1u) != e.hash) {
            why = "NAND /tmp copy of " + e.rel + " is missing";
            return false;
        }
        if (!WriteFileAtomic(dst, bytes.data(), bytes.size())) {
            why = "could not write NAND /tmp/" + e.rel;
            return false;
        }
        g_tmpHashCache[e.rel] = {e.size, MtimeOf(dst), e.hash};
        ++copied;
    }
    return true;
}

void SerializeTmp(std::vector<uint8_t>& out, const std::vector<TmpEntry>& manifest) {
    Writer w{out};
    w.Pod(static_cast<uint32_t>(manifest.size()));
    for (const TmpEntry& e : manifest) {
        w.Str(e.rel);
        w.Pod(e.size);
        w.Pod(e.hash);
    }
}

bool ParseTmp(const uint8_t* p, size_t n, std::vector<TmpEntry>& manifest) {
    Reader rd{p, n};
    uint32_t count = 0;
    rd.Pod(count);
    for (uint32_t i = 0; i < count && rd.ok; ++i) {
        TmpEntry e;
        rd.Str(e.rel);
        rd.Pod(e.size);
        rd.Pod(e.hash);
        if (e.rel.find("..") != std::string::npos) return false;
        manifest.push_back(e);
    }
    return rd.ok && rd.pos == n;
}

// The game's own save, copied before a load (an old state then saved in game would overwrite newer progress).
bool BackupNandSave(std::string& where) {
    std::error_code ec;
    const fs::path data = GetNandBasePath() / fs::u8path(CurrentNandDataDir().substr(1));
    if (!fs::is_directory(data, ec)) return true;  // no save yet
    char stamp[32];
    const std::time_t now = std::time(nullptr);
    std::tm tm{};
#if defined(_WIN32)
    localtime_s(&tm, &now);
#else
    localtime_r(&now, &tm);
#endif
    std::strftime(stamp, sizeof(stamp), "%Y%m%d-%H%M%S", &tm);
    const fs::path backups = BackupDir();
    const fs::path dst = backups / stamp;
    fs::create_directories(dst, ec);
    fs::copy(data, dst, fs::copy_options::recursive | fs::copy_options::overwrite_existing, ec);
    if (ec) return false;
    where = dst.filename().string();
    // Keep the last five.
    std::vector<fs::path> all;
    for (const auto& e : fs::directory_iterator(backups, ec)) {
        if (e.is_directory(ec)) all.push_back(e.path());
    }
    std::sort(all.begin(), all.end());
    for (size_t i = 0; i + 5 < all.size(); ++i) fs::remove_all(all[i], ec);
    return true;
}

// ---------------------------------------------------------------------------------------------------
// A state in memory: header + chunks.
struct State {
    FileHeader header{};
    std::vector<uint8_t> payload;  // chunks
    // Parsed views into payload.
    const uint8_t* ram = nullptr;
    size_t ramSize = 0;
    CpuContext mainCtx{};
    uint64_t mainChain = 0;
    std::vector<ParkRec> parks;
    uint64_t timeBase = 0;
    uint32_t irqEnabled = 0, irqMask = 0;
    uint32_t vi[32] = {};
    uint32_t ai[8] = {};
    const uint8_t* ax = nullptr;
    size_t axSize = 0;
    const uint8_t* gxHle = nullptr;
    size_t gxHleSize = 0;
    const uint8_t* gxAurora = nullptr;
    size_t gxAuroraSize = 0;
    const uint8_t* roster = nullptr;
    size_t rosterSize = 0;
    const uint8_t* own = nullptr;
    size_t ownSize = 0;
    float fps = 60.0f;
    uint8_t mirrorFlags[4] = {};
    std::vector<TmpEntry> tmp;
};

// "1.0.8.1": digits and dots, as app/build.gradle tells a release from a test build.
// The disc's table of files as the runtime published it (address at 0x80000038, size at 0x8000003C: dvd.cpp), in the memory now
// and in the state's. The game keeps the sizes and places of its files from there, so a state goes on only with the files it was
// made with. The patch's name doesn't say that when the disc itself holds the patch: a state of a patched disc, loaded on the
// Japanese one, read a scene's archive with the other disc's size and ended the game when the scene came (2026-12-27).
// The places are left out, as in netplay_compat.cpp: those of added files follow the order the phone lists them in.
// An extra character who is played has his files laid over the general's: place and size of two entries change with each other
// (SwapEntries, utage_roster.cpp), and back when he is left. So a battle saved with him has them the other way round than the main
// menu after a new start, and sizes that only stand in each other's places are the same files (rc11 and rc12 refused such a battle).
bool OtherGameFiles(const State& s) {
    if (Text(s.header.patch).find("+live") != std::string::npos) return false;  // Mod Studio's live reload: its files change on purpose
    uint32_t address = 0, size = 0;
    if (!Memory::TryRead32(0x80000038u, address) || !Memory::TryRead32(0x8000003Cu, size) || address == 0 || size < 12 ||
        size > (16u << 20) || !Memory::Contains(address, size)) {
        return false;
    }
    const uint32_t was = RamWord(s.ram, s.ramSize, 0x80000038u), wasSize = RamWord(s.ram, s.ramSize, 0x8000003Cu);
    if (was == 0 || wasSize == 0) return false;
    if (wasSize != size) return true;
    std::vector<uint8_t> old;
    if (!RamPiece(s.ram, s.ramSize, was, wasSize, old)) return false;
    UtageRoster::ShortNamesIn(old);
    const uint8_t* now = Memory::GetPointer(address, size);
    const uint32_t entries = uint32_t(now[8]) << 24 | uint32_t(now[9]) << 16 | uint32_t(now[10]) << 8 | now[11];
    if (entries == 0 || uint64_t(entries) * 12u > size) return false;
    const auto word = [](const uint8_t* b) { return uint32_t(b[0]) << 24 | uint32_t(b[1]) << 16 | uint32_t(b[2]) << 8 | b[3]; };
    std::vector<uint32_t> sizesNow, sizesThen;  // of the files whose size isn't the one it was
    for (uint32_t at = 0; at < entries * 12u; at += 12) {  // kind and name, place, size (a folder's end)
        if (std::memcmp(now + at, old.data() + at, 4) != 0) return true;
        if (std::memcmp(now + at + 8, old.data() + at + 8, 4) == 0) continue;
        if (now[at] != 0) return true;  // a folder
        sizesNow.push_back(word(now + at + 8));
        sizesThen.push_back(word(old.data() + at + 8));
    }
    std::sort(sizesNow.begin(), sizesNow.end());
    std::sort(sizesThen.begin(), sizesThen.end());
    if (sizesNow != sizesThen) return true;
    return std::memcmp(now + entries * 12u, old.data() + entries * 12u, size - entries * 12u) != 0;  // the names
}

bool ReleaseVersion(const std::string& v) {
    return !v.empty() && v.find_first_not_of("0123456789.") == std::string::npos;
}

bool ParsePayload(State& s, std::string& why) {
    Reader rd{s.payload.data(), s.payload.size()};
    bool haveCpu = false, haveRam = false, haveOs = false;
    while (rd.ok && rd.pos < rd.n) {
        uint32_t fourcc = 0;
        uint64_t size = 0;
        if (!rd.Pod(fourcc) || !rd.Pod(size) || size > rd.n - rd.pos) {
            why = "the state is damaged (chunk table)";
            return false;
        }
        const uint8_t* body = rd.Skip(static_cast<size_t>(size));
        Reader c{body, static_cast<size_t>(size)};
        if (fourcc == Fourcc("RAM ")) {
            s.ram = body;
            s.ramSize = static_cast<size_t>(size);
            haveRam = CheckRam(body, s.ramSize, why);
            if (!haveRam) return false;
        } else if (fourcc == Fourcc("CPU ")) {
            uint32_t ctxSize = 0, count = 0;
            c.Pod(ctxSize);
            if (ctxSize != sizeof(CpuContext)) {
                why = "the state is from another build (register file)";
                return false;
            }
            c.Pod(s.mainCtx);
            c.Pod(s.mainChain);
            c.Pod(count);
            for (uint32_t i = 0; i < count && c.ok; ++i) {
                ParkRec r;
                c.Pod(r);
                s.parks.push_back(r);
            }
            haveCpu = c.ok && c.pos == c.n;
        } else if (fourcc == Fourcc("OS  ")) {
            c.Pod(s.timeBase);
            c.Pod(s.irqEnabled);
            c.Pod(s.irqMask);
            haveOs = c.ok;
        } else if (fourcc == Fourcc("VI  ")) {
            c.Bytes(s.vi, sizeof(s.vi));
        } else if (fourcc == Fourcc("AI  ")) {
            c.Bytes(s.ai, sizeof(s.ai));
        } else if (fourcc == Fourcc("AX  ")) {
            s.ax = body;
            s.axSize = static_cast<size_t>(size);
        } else if (fourcc == Fourcc("GXHL")) {
            s.gxHle = body;
            s.gxHleSize = static_cast<size_t>(size);
        } else if (fourcc == Fourcc("GXAU")) {
            s.gxAurora = body;
            s.gxAuroraSize = static_cast<size_t>(size);
        } else if (fourcc == Fourcc("HOOK")) {
            c.Pod(s.fps);
            c.Bytes(s.mirrorFlags, sizeof(s.mirrorFlags));
        } else if (fourcc == Fourcc("ROST")) {
            s.roster = body;
            s.rosterSize = static_cast<size_t>(size);
        } else if (fourcc == Fourcc("OWNZ")) {
            s.own = body;
            s.ownSize = static_cast<size_t>(size);
        } else if (fourcc == Fourcc("TMP ")) {
            if (!ParseTmp(body, static_cast<size_t>(size), s.tmp)) {
                why = "the state is damaged (NAND manifest)";
                return false;
            }
        }
        if (!c.ok) {
            why = "the state is damaged (chunk)";
            return false;
        }
    }
    if (!haveCpu || !haveRam || !haveOs || s.gxAurora == nullptr || s.gxHle == nullptr) {
        why = "the state is incomplete";
        return false;
    }
    if (s.gxAuroraSize != aurora_savestate_gx_size()) {
        why = "the state is from another build (GX state)";
        return false;
    }
    // Test builds with the extra characters saved states without a word about them: a character's records may sit in the place of
    // one of the game's own there, and the next save would write them as that one's progress. Nothing in the memory tells it, so
    // such a state is refused. No release without the mark above had the characters.
    if (s.roster == nullptr && s.header.rosterKept == 0 && !ReleaseVersion(Text(s.header.appVersion))) {
        why = "the state is from an older test version and could put wrong progress into the save|roster-unsafe";
        return false;
    }
    static const bool s_checkFiles = [] {  // BASARA_STATE_FILES=0: not looked at, as in 1.0.9 (for tests)
        const char* env = std::getenv("BASARA_STATE_FILES");
        return env == nullptr || env[0] != '0';
    }();
    if (s_checkFiles && OtherGameFiles(s)) {  // the app says it as for another patch (pc_menu.cpp, StateMessage.java: by the first words)
        why = "the state belongs to patch \"" + Text(s.header.patch) + "\" on a disc with other files";
        return false;
    }
    return UtageRoster::StateCheck(s.roster, s.rosterSize, [&](uint32_t addr) { return RamWord(s.ram, s.ramSize, addr); }, why);
}

// ---------------------------------------------------------------------------------------------------
// Worker: compression and files, off the game thread.
std::mutex g_workMutex;
std::condition_variable g_workCv;
std::deque<std::function<void()>> g_work;
std::atomic<bool> g_workerBusy{false};

void Post(std::function<void()> job) {
    static std::once_flag once;
    std::call_once(once, [] {
        std::thread([] {
            for (;;) {
                std::function<void()> job;
                {
                    std::unique_lock<std::mutex> lock(g_workMutex);
                    g_workCv.wait(lock, [] { return !g_work.empty(); });
                    job = std::move(g_work.front());
                    g_work.pop_front();
                }
                job();
                g_workerBusy.store(false, std::memory_order_release);
            }
        }).detach();
    });
    g_workerBusy.store(true, std::memory_order_release);
    {
        std::lock_guard<std::mutex> lock(g_workMutex);
        g_work.push_back(std::move(job));
    }
    g_workCv.notify_one();
}

// ---------------------------------------------------------------------------------------------------
// Requests. g_frameWork is the frame head's one check: nonzero while a request waits (or the PC test
// driver runs).
enum : int { kOpNone = 0, kOpSave = 1, kOpLoad = 2, kOpWriting = 3 };  // writing: a save's file is on the worker
std::atomic<int> g_frameWork{0};
std::atomic<int> g_op{kOpNone};      // what the frame head should do
std::atomic<int> g_opSlot{0};
std::atomic<bool> g_loadReady{false};  // the worker has the state unpacked in g_loadState
std::unique_ptr<State> g_loadState;    // written by the worker before g_loadReady, then the game thread's
std::atomic<int64_t> g_opSinceNs{0};  // steady_clock ticks: the request, or a load's state ready
std::string g_lastRefusal;            // game thread only
bool g_opStarted = false;             // game thread: the frame head has seen this request

void MarkOpSince() { g_opSinceNs.store(Clock::now().time_since_epoch().count(), std::memory_order_relaxed); }
Clock::time_point OpSince() { return Clock::time_point(Clock::duration(g_opSinceNs.load(std::memory_order_relaxed))); }
int g_loadsDone = 0, g_savesDone = 0;

// PC test driver (BASARA_STATE_SCRIPT="SEC:save1,SEC:load1,..."; BASARA_STATE_SHOTS=dir for frame captures).
struct ScriptStep {
    double at;
    int op;
    int slot;
};
std::vector<ScriptStep> g_script;
size_t g_scriptNext = 0;
std::string g_shotDir;
std::string g_reqFile;
Clock::time_point g_firstFrameHead{};
double g_shotEvery = 0.0;  // BASARA_STATE_SHOT_EVERY: a frame capture every this many seconds
// BASARA_STATE_SHOT_BURST=<seconds>: while a burst runs (SaveState_ShotBurst, e.g. the roster runtime at a BASARA art),
// a capture every that many seconds, named b<milliseconds>.bmp (dense frame sheets; the t<tenths> captures go on)
double g_burstEvery = 0.0, g_burstUntil = -1.0, g_nextBurst = 0.0;
double g_lastPollT = 0.0;
double g_nextShot = 0.0;

void Finish(const std::string& status) {
    SetStatus(status);
    g_opStarted = false;
    g_op.store(kOpNone, std::memory_order_relaxed);
    if (g_script.empty() && g_reqFile.empty() && g_shotEvery <= 0.0) g_frameWork.store(0, std::memory_order_relaxed);
}

void RequestShot(const char* what, int n, uint32_t ahead) {
    if (g_shotDir.empty()) return;
    char name[64];
    std::snprintf(name, sizeof(name), "/state%02d_%s.bmp", n, what);
    static std::string s_path[4];  // aurora keeps the pointer's text: one per pending capture
    static int s_next = 0;
    std::string& path = s_path[s_next++ % 4];
    path = g_shotDir + name;
    aurora_request_frame_capture(aurora_current_frame() + ahead, path.c_str());
}

bool Request(int op, int slot) {
    if (slot < 1 || slot > kSlots || (op != kOpSave && op != kOpLoad)) return false;
    int expected = kOpNone;
    if (g_workerBusy.load(std::memory_order_acquire) || !g_op.compare_exchange_strong(expected, op)) {
        SetStatus("busy|" + std::to_string(slot) + "|another save or load is still running");
        return false;
    }
    SetStatus("");
    g_opSlot.store(slot, std::memory_order_relaxed);
    MarkOpSince();
    if (op == kOpLoad) {
        g_loadReady.store(false, std::memory_order_relaxed);
        // Read, check and unpack on the worker; the frame head applies it once it is ready.
        Post([slot] {
            const auto t0 = Clock::now();
            auto state = std::make_unique<State>();
            const fs::path path = SlotPath(slot, ".sbs");
            std::ifstream in(path, std::ios::binary);
            std::string why;
            if (!in) {
                why = "slot " + std::to_string(slot) + " is empty";
            } else {
                in.read(reinterpret_cast<char*>(&state->header), sizeof(FileHeader));
                const FileHeader& h = state->header;
                if (!in || std::memcmp(h.magic, "SB3UST01", 8) != 0) {
                    why = "not a save state file";
                } else if (h.schema != kSchema) {
                    why = "state format " + std::to_string(h.schema) + " (this app reads " + std::to_string(kSchema) + ")";
                } else if (Text(h.gameId) != "S3HJ08") {
                    why = "the state is from another game";
                } else if (Text(h.patch) != PatchIdentity()) {
                    why = "the state belongs to patch \"" + Text(h.patch) + "\", this game runs \"" + PatchIdentity() + "\"";
                } else {
                    std::vector<uint8_t> comp(static_cast<size_t>(h.compSize));
                    in.read(reinterpret_cast<char*>(comp.data()), static_cast<std::streamsize>(comp.size()));
                    if (!in || h.rawSize > (1ull << 31)) {
                        why = "the state file is cut short";
                    } else {
                        state->payload.resize(static_cast<size_t>(h.rawSize));
                        const size_t got = ZSTD_decompress(state->payload.data(), state->payload.size(), comp.data(), comp.size());
                        if (ZSTD_isError(got) || got != h.rawSize ||
                            XXH3_64bits(state->payload.data(), state->payload.size()) != h.rawHash) {
                            why = "the state file is damaged";
                        } else {
                            ParsePayload(*state, why);
                        }
                    }
                }
            }
            const double ms = Ms(t0, Clock::now());
            if (!why.empty()) {
                RT_LOGF(RT_TAG_RUNTIME, "savestate: load slot %d refused: %s (read %.0f ms)\n", slot, why.c_str(), ms);
                Finish("fail|" + std::to_string(slot) + "|" + why);
                return;
            }
            if (Text(state->header.buildId) != BuildId()) {
                RT_LOGF(RT_TAG_RUNTIME, "savestate: slot %d was saved by libmain %s (this one %s); loading anyway\n", slot,
                        Text(state->header.buildId).c_str(), BuildId().c_str());
            }
            RT_LOGF(RT_TAG_RUNTIME, "savestate: slot %d read and unpacked in %.0f ms (%.1f MB file, %.1f MB unpacked, %s, saved %s)\n",
                    slot, ms, state->header.compSize / 1048576.0, state->header.rawSize / 1048576.0,
                    Text(state->header.scene).c_str(), Text(state->header.appVersion).c_str());
            g_loadState = std::move(state);
            MarkOpSince();
            g_loadReady.store(true, std::memory_order_release);
        });
    }
    g_frameWork.store(1, std::memory_order_relaxed);
    return true;
}

// ---------------------------------------------------------------------------------------------------
// Save, at a frame head.
enum class Try { Done, Retry };

// The wait sites of the four permanent workers when they are idle (the census, every scene outside loading
// screens, movies and save dialogs): the DVD status poll, sSound's StreamThread, MT's two loaders. A save
// waits for a frame head where every other thread is parked at one of them, so a state can be loaded from
// any idle scene; elsewhere (a load going on, a save dialog's worker) it is refused after a few seconds.
bool IdleSite(uint32_t lr) {
    return lr == 0x8065FDA0u || lr == 0x807409A8u || lr == 0x807262E4u || lr == 0x80726A18u;
}

Try DoSave(CpuContext* ctx, int slot) {
    std::string why;
    std::vector<ParkRec> parks;
    if (HostBusy(why) || !CollectParks(parks, why)) {
        g_lastRefusal = why;
        return Try::Retry;
    }
    for (const ParkRec& r : parks) {
        if (!IdleSite(r.lr)) {
            char buf[120];
            std::snprintf(buf, sizeof(buf), "thread %08X is busy (waits at %08X: loading or saving)", r.thread, r.lr);
            g_lastRefusal = buf;
            return Try::Retry;
        }
    }
    const auto t0 = Clock::now();
    UtageRoster::StateBeforeSave();
    Quiesce();
    aurora_flush_efb_copies_to_ram();
    float fps = 60.0f;
    uint8_t flags[4] = {};
    UtageSaveStateMirrors(false, &fps, flags);

    // RAM straight into the payload (no second copy): the worst case reserved, untouched pages cost nothing.
    std::vector<uint8_t> payload;
    payload.reserve(160u << 20);
    size_t nonZero = 0;
    {
        Writer w{payload};
        w.Pod(Fourcc("RAM "));
        const size_t sizeAt = payload.size();
        w.Pod(uint64_t{0});
        CaptureRam(payload, nonZero);
        const uint64_t ramBytes = payload.size() - sizeAt - sizeof(uint64_t);
        std::memcpy(payload.data() + sizeAt, &ramBytes, sizeof(ramBytes));
    }
    std::vector<uint8_t> body;
    const auto tRam = Clock::now();

    body.clear();
    {
        Writer w{body};
        w.Pod(static_cast<uint32_t>(sizeof(CpuContext)));
        w.Pod(*ctx);
        w.Pod(ChainHash(ctx->gpr[1]));
        w.Pod(static_cast<uint32_t>(parks.size()));
        for (const ParkRec& r : parks) w.Pod(r);
    }
    PutChunk(payload, Fourcc("CPU "), body);

    body.clear();
    {
        Writer w{body};
        w.Pod(SaveStateTimeBase());
        w.Pod(static_cast<uint32_t>(OsHleInternal::g_interrupts_enabled.load() ? 1u : 0u));
        w.Pod(OsHleInternal::g_interrupt_mask.load());
    }
    PutChunk(payload, Fourcc("OS  "), body);

    uint32_t vi[32] = {};
    VI_SaveStateWords(false, vi, 32);
    body.assign(reinterpret_cast<uint8_t*>(vi), reinterpret_cast<uint8_t*>(vi) + sizeof(vi));
    PutChunk(payload, Fourcc("VI  "), body);
    uint32_t ai[8] = {};
    Audio_SaveStateWords(false, ai, 8);
    body.assign(reinterpret_cast<uint8_t*>(ai), reinterpret_cast<uint8_t*>(ai) + sizeof(ai));
    PutChunk(payload, Fourcc("AI  "), body);
    body.clear();
    AxDspHle::SaveStateBytes(body);
    PutChunk(payload, Fourcc("AX  "), body);
    body.clear();
    CaptureGxHle(body);
    PutChunk(payload, Fourcc("GXHL"), body);
    body.assign(aurora_savestate_gx_size(), 0);
    if (!aurora_savestate_gx_capture(body.data(), body.size())) {
        RT_LOGF(RT_TAG_RUNTIME, "savestate: save slot %d failed: the GX state could not be read\n", slot);
        Finish("fail|" + std::to_string(slot) + "|the GX state could not be read");
        return Try::Done;
    }
    PutChunk(payload, Fourcc("GXAU"), body);
    body.clear();
    {
        Writer w{body};
        w.Pod(fps);
        w.Bytes(flags, sizeof(flags));
    }
    PutChunk(payload, Fourcc("HOOK"), body);

    std::vector<TmpEntry> manifest;
    auto pending = std::make_shared<std::vector<std::pair<uint64_t, std::vector<uint8_t>>>>();
    ScanTmp(manifest, *pending);
    body.clear();
    SerializeTmp(body, manifest);
    PutChunk(payload, Fourcc("TMP "), body);
    body.clear();
    UtageRoster::StateWrite(body);
    if (!body.empty()) PutChunk(payload, Fourcc("ROST"), body);
    body.clear();
    UtageRoster::OwnOugiStateWrite(body);
    if (!body.empty()) PutChunk(payload, Fourcc("OWNZ"), body);
    const auto t1 = Clock::now();

    auto header = std::make_shared<FileHeader>();
    std::memset(header.get(), 0, sizeof(FileHeader));
    std::memcpy(header->magic, "SB3UST01", 8);
    header->schema = kSchema;
    header->headerBytes = sizeof(FileHeader);
    CopyText(header->gameId, "S3HJ08");
    header->rosterKept = 1;
    CopyText(header->buildId, BuildId());
    CopyText(header->appVersion, AppVersion());
    CopyText(header->patch, PatchIdentity());
    const std::string scene = SceneLabel(fps);
    CopyText(header->scene, scene);
    header->unixTime = static_cast<int64_t>(std::time(nullptr));
    header->rawSize = payload.size();
    header->level = 1;
    header->slot = static_cast<uint32_t>(slot);
    header->saveMs = Ms(t0, t1);
    const double ramMs = Ms(t0, tRam);
    const size_t tmpFiles = manifest.size();
    const size_t tmpNew = pending->size();
    ++g_savesDone;
    RequestShot("save", g_savesDone + g_loadsDone, 2);
    g_op.store(kOpWriting, std::memory_order_relaxed);  // done here; Finish ends it once the file is written
    auto shared = std::make_shared<std::vector<uint8_t>>(std::move(payload));
    Post([slot, header, shared, pending, ramMs, nonZero, tmpFiles, tmpNew, scene] {
        const auto w0 = Clock::now();
        header->rawHash = XXH3_64bits(shared->data(), shared->size());
        std::vector<uint8_t> file(sizeof(FileHeader) + ZSTD_compressBound(shared->size()));
        const size_t comp = ZSTD_compress(file.data() + sizeof(FileHeader), file.size() - sizeof(FileHeader),
                                          shared->data(), shared->size(), 1);
        const auto w1 = Clock::now();
        std::string why;
        if (ZSTD_isError(comp)) {
            why = std::string("compression failed: ") + ZSTD_getErrorName(comp);
        } else {
            header->compSize = comp;
            std::memcpy(file.data(), header.get(), sizeof(FileHeader));
            file.resize(sizeof(FileHeader) + comp);
            for (auto& [hash, bytes] : *pending) WriteFileAtomic(StorePath(hash), bytes.data(), bytes.size());
            if (!WriteFileAtomic(SlotPath(slot, ".sbs"), file.data(), file.size())) {
                why = "could not write " + SlotPath(slot, ".sbs").string();
            } else {
                // The slot's summary for the menu (GameActivity reads it; no need to open the state).
                char json[512];
                std::snprintf(json, sizeof(json),
                              "{\"slot\":%d,\"time\":%lld,\"scene\":\"%s\",\"patch\":\"%s\",\"bytes\":%zu,\"app\":\"%s\",\"schema\":%u}\n",
                              slot, static_cast<long long>(header->unixTime), scene.c_str(), Text(header->patch).c_str(),
                              file.size(), Text(header->appVersion).c_str(), kSchema);
                WriteFileAtomic(SlotPath(slot, ".json"), json, std::strlen(json));
            }
        }
        const auto w2 = Clock::now();
        if (!why.empty()) {
            RT_LOGF(RT_TAG_RUNTIME, "savestate: save slot %d failed: %s\n", slot, why.c_str());
            Finish("fail|" + std::to_string(slot) + "|" + why);
            return;
        }
        RT_LOGF(RT_TAG_RUNTIME,
                "savestate: SAVED slot %d (%s): game thread %.0f ms (RAM %.0f ms, %.1f of 154 MB non-zero), compress %.0f ms, "
                "write %.0f ms, file %.1f MB (raw %.1f MB), NAND /tmp %zu files (%zu new to the store)\n",
                slot, scene.c_str(), header->saveMs, ramMs, nonZero / 1048576.0, Ms(w0, w1), Ms(w1, w2),
                header->compSize / 1048576.0, header->rawSize / 1048576.0, tmpFiles, tmpNew);
        char status[160];
        std::snprintf(status, sizeof(status), "saved|%d|%.1f MB|%.2f s", slot, (header->compSize + sizeof(FileHeader)) / 1048576.0,
                      (header->saveMs + Ms(w0, w2)) / 1000.0);
        Finish(status);
    });
    return Try::Done;
}

// ---------------------------------------------------------------------------------------------------
// Load, at a frame head of this process.
Try DoLoad(CpuContext* ctx, int slot) {
    State& s = *g_loadState;
    std::string why;
    std::vector<ParkRec> parks;
    if (HostBusy(why) || !CollectParks(parks, why)) {
        g_lastRefusal = why;
        return Try::Retry;
    }
    // The same threads parked at the same sites with the same guest stacks, and main at the same place.
    char buf[200];
    if (parks.size() != s.parks.size()) {
        std::snprintf(buf, sizeof(buf), "%zu threads parked here, the state has %zu", parks.size(), s.parks.size());
        g_lastRefusal = buf;
        return Try::Retry;
    }
    for (size_t i = 0; i < parks.size(); ++i) {
        const ParkRec& a = parks[i];
        const ParkRec& b = s.parks[i];
        if (a.thread != b.thread || a.kind != b.kind || a.lr != b.lr || a.sp != b.sp || a.chain != b.chain ||
            a.arg != b.arg || a.r4 != b.r4 || a.irq != b.irq) {
            std::snprintf(buf, sizeof(buf), "thread %08X waits at %08X sp %08X kind %u; the state has %08X at %08X sp %08X kind %u",
                          a.thread, a.lr, a.sp, a.kind, b.thread, b.lr, b.sp, b.kind);
            g_lastRefusal = buf;
            return Try::Retry;
        }
    }
    if (ctx->gpr[1] != s.mainCtx.gpr[1] || ctx->lr != s.mainCtx.lr || ChainHash(ctx->gpr[1]) != s.mainChain) {
        g_lastRefusal = "the game loop is not at the saved frame head";
        return Try::Retry;
    }

    const auto t0 = Clock::now();
    Quiesce();
    aurora_flush_efb_copies_to_ram();  // a readback in flight would land on the loaded RAM
    std::string backup;
    if (!BackupNandSave(backup)) {
        RT_LOGF(RT_TAG_RUNTIME, "savestate: load slot %d refused: the game's save could not be backed up\n", slot);
        g_loadState.reset();
        g_loadReady.store(false, std::memory_order_relaxed);
        Finish("fail|" + std::to_string(slot) + "|the game's save could not be backed up");
        return Try::Done;
    }
    int tmpCopied = 0;
    if (!SyncTmp(s.tmp, tmpCopied, why)) {
        RT_LOGF(RT_TAG_RUNTIME, "savestate: load slot %d refused: %s\n", slot, why.c_str());
        g_loadState.reset();
        g_loadReady.store(false, std::memory_order_relaxed);
        Finish("fail|" + std::to_string(slot) + "|" + why);
        return Try::Done;
    }
    const auto t1 = Clock::now();

    RestoreRam(s.ram, s.ramSize);
    UtageRoster::StateLoaded(s.roster, s.rosterSize);  // taken up at the roster's frame head, right after this one
    UtageRoster::OwnOugiStateLoaded(s.own, s.ownSize);
    const auto t2 = Clock::now();
    GxSaveStateResetCaches();
    GxHleBlob gx{};
    RestoreGxHle(s.gxHle, s.gxHleSize, gx);
    EnsureAuroraFrameActive();
    aurora_savestate_gx_restore(s.gxAurora, s.gxAuroraSize);
    const int rebound = RebindTextures(gx);
    SaveStateSetTimeBase(s.timeBase);
    OsHleInternal::g_interrupts_enabled.store(s.irqEnabled != 0);
    OsHleInternal::g_interrupt_mask.store(s.irqMask);
    VI_SaveStateWords(true, s.vi, 32);
    Audio_SaveStateWords(true, s.ai, 8);
    if (s.ax != nullptr) AxDspHle::LoadStateBytes(s.ax, s.axSize);
    UtageSaveStateMirrors(true, &s.fps, s.mirrorFlags);

    // Registers: each parked thread's saved file goes into its fiber record (it takes it back when it
    // wakes), main's into the live context; the guards made before this skip their restore.
    struct Install {
        const std::vector<ParkRec>* parks;
        int done;
    } install{&s.parks, 0};
    Fiber::GuestFiberManager::ForEachFiberForSaveState(
        [](void* user, uint32_t thread, Fiber::GuestFiber& f) {
            auto* in = static_cast<Install*>(user);
            for (const ParkRec& r : *in->parks) {
                if (r.thread == thread) {
                    f.cpuContext = r.ctx;
                    ++in->done;
                }
            }
        },
        &install);
    *ctx = s.mainCtx;
    MkwApplyHostNiMode(ctx->fpscr);
    ++g_saveStateLoadEpoch;
    const auto t3 = Clock::now();

    ++g_loadsDone;
    RequestShot("load", g_savesDone + g_loadsDone, 2);
    RT_LOGF(RT_TAG_RUNTIME,
            "savestate: LOADED slot %d (%s, saved by %s) in %.0f ms (RAM %.0f ms, NAND backup %s and /tmp %d files copied %.0f ms), "
            "%d threads, %d textures bound again, %.1f s after the request\n",
            slot, Text(s.header.scene).c_str(), Text(s.header.appVersion).c_str(), Ms(t0, t3), Ms(t2, t3) + Ms(t1, t2),
            backup.empty() ? "(no save)" : backup.c_str(), tmpCopied, Ms(t0, t1), install.done, rebound,
            Seconds(OpSince(), Clock::now()));
    char status[160];
    std::snprintf(status, sizeof(status), "loaded|%d|%s|%.2f s", slot, Text(s.header.scene).c_str(), Ms(t0, t3) / 1000.0);
    g_loadState.reset();
    g_loadReady.store(false, std::memory_order_relaxed);
    Finish(status);
    return Try::Done;
}

void PollTestDriver() {
    const auto now = Clock::now();
    if (g_firstFrameHead == Clock::time_point{}) g_firstFrameHead = now;
    if (g_op.load(std::memory_order_relaxed) != kOpNone) return;
    const double t = Seconds(g_firstFrameHead, now);
    g_lastPollT = t;
    if (g_burstEvery > 0.0 && !g_shotDir.empty() && t < g_burstUntil && t >= g_nextBurst) {
        g_nextBurst = t + g_burstEvery;
        static std::string s_burstPath;
        char name[64];
        std::snprintf(name, sizeof(name), "/b%07.0f.bmp", t * 1000.0);
        s_burstPath = g_shotDir + name;
        aurora_request_frame_capture(aurora_current_frame() + 1, s_burstPath.c_str());
        return;
    }
    if (g_shotEvery > 0.0 && !g_shotDir.empty() && t >= g_nextShot) {
        g_nextShot = t + g_shotEvery;
        static std::string s_path;
        char name[64];
        std::snprintf(name, sizeof(name), "/t%05.0f.bmp", t * 10.0);
        s_path = g_shotDir + name;
        aurora_request_frame_capture(aurora_current_frame() + 2, s_path.c_str());
    }
    if (g_scriptNext < g_script.size() && t >= g_script[g_scriptNext].at) {
        const ScriptStep step = g_script[g_scriptNext++];
        RT_LOGF(RT_TAG_RUNTIME, "savestate: test driver at %.1f s: %s slot %d\n", t, step.op == kOpSave ? "save" : "load", step.slot);
        Request(step.op, step.slot);
        return;
    }
    static uint32_t s_poll = 0;
    if (!g_reqFile.empty() && ++s_poll % 15 == 0) {
        std::ifstream in(g_reqFile);
        std::string op;
        int slot = 0;
        if (in >> op >> slot) {
            in.close();
            std::error_code ec;
            fs::remove(g_reqFile, ec);
            Request(op == "save" ? kOpSave : kOpLoad, slot);
        }
    }
}

bool InitTestDriver() {
    if (const char* v = std::getenv("BASARA_STATE_SCRIPT"); v != nullptr) {
        for (const char* p = v; *p;) {
            char* end = nullptr;
            const double at = std::strtod(p, &end);
            if (end == p || *end != ':') break;
            p = end + 1;
            const int op = std::strncmp(p, "save", 4) == 0 ? kOpSave : std::strncmp(p, "load", 4) == 0 ? kOpLoad : kOpNone;
            if (op == kOpNone) break;
            const int slot = std::atoi(p + 4);
            g_script.push_back({at, op, slot});
            while (*p && *p != ',') ++p;
            if (*p == ',') ++p;
        }
    }
    if (const char* v = std::getenv("BASARA_STATE_SHOTS"); v != nullptr) g_shotDir = v;
    if (const char* v = std::getenv("BASARA_STATE_REQ"); v != nullptr) g_reqFile = v;
    if (const char* v = std::getenv("BASARA_STATE_SHOT_EVERY"); v != nullptr) g_shotEvery = std::atof(v);
    if (const char* v = std::getenv("BASARA_STATE_SHOT_BURST"); v != nullptr) g_burstEvery = std::atof(v);
    if (!g_script.empty() || !g_reqFile.empty() || g_shotEvery > 0.0) g_frameWork.store(1, std::memory_order_relaxed);
    return true;
}
const bool g_testDriverReady = InitTestDriver();

void FrameHeadSlow(CpuContext* ctx) {
    PollTestDriver();
    const int op = g_op.load(std::memory_order_relaxed);
    if (op == kOpNone || op == kOpWriting) return;
    const int slot = g_opSlot.load(std::memory_order_relaxed);
    if (op == kOpLoad && !g_loadReady.load(std::memory_order_acquire)) return;  // still reading
    if (!g_opStarted) {
        g_opStarted = true;
        g_lastRefusal.clear();
    }
    // As a real save would: due sleep timers delivered and higher-priority ready threads run first.
    OsHleInternal::PreemptAtSafePoint(OsHleInternal::kPreemptGetTime);
    if (op == kOpSave) CheatsExtra::BeforeState();
    const Try result = op == kOpSave ? DoSave(ctx, slot) : DoLoad(ctx, slot);
    if (result == Try::Done) return;
    const double waited = Seconds(OpSince(), Clock::now());
    if (waited < (op == kOpSave ? kSaveTimeoutSeconds : kLoadTimeoutSeconds)) return;
    RT_LOGF(RT_TAG_RUNTIME, "savestate: %s slot %d cancelled after %.1f s: %s\n", op == kOpSave ? "save" : "load", slot,
            waited, g_lastRefusal.c_str());
    if (op == kOpLoad) {
        g_loadState.reset();
        g_loadReady.store(false, std::memory_order_relaxed);
    }
    Finish(std::string(op == kOpSave ? "nosave|" : "noload|") + std::to_string(slot) + "|" + g_lastRefusal);
}

} // namespace SaveStateImpl

// os_sleep.cpp: every OSSleepTicks / OSSleepThread park.
void SaveStateNoteWait(uint32_t thread, uint32_t kind, uint32_t arg, uint32_t lr, uint32_t sp, uint32_t r4, int32_t irq) {
    SaveStateImpl::WaitNote* n = SaveStateImpl::FindNote(thread, true);
    n->kind = kind;
    n->arg = arg;
    n->lr = lr;
    n->sp = sp;
    n->r4 = r4;
    n->irq = irq;
}

// basara_frameskip.cpp: sMain's frame head.
void SaveState_FrameHead(CpuContext* ctx) {
    if (SaveStateImpl::g_frameWork.load(std::memory_order_relaxed) == 0) return;
    SaveStateImpl::FrameHeadSlow(ctx);
}

// The save folders kept before a load (each the title's "data" folder), for the extra characters' side file (utage_roster.cpp).
std::vector<std::filesystem::path> SaveStateFoldersKept() {
    std::vector<std::filesystem::path> all;
    std::error_code ec;
    for (const auto& e : std::filesystem::directory_iterator(SaveStateImpl::BackupDir(), ec)) all.push_back(e.path());
    return all;
}

// States loaded since the start: host-side state tied to the old session is dropped when it changes (screen clips).
extern "C" int SaveState_LoadsDone() { return SaveStateImpl::g_loadsDone; }

// The PC menu (pc_menu.cpp): the app's requests and answers, as the JNI below gives them.
// op 1 save, 2 load; false when another one is still running.
bool SaveState_Request(int op, int slot) {
    return SaveStateImpl::Request(op, slot);
}

// "" while one runs, else "<saved|loaded|fail|nosave|noload|busy>|slot|detail..." once.
std::string SaveState_TakeResult() {
    std::string s;
    std::lock_guard<std::mutex> lock(SaveStateImpl::g_statusMutex);
    s.swap(SaveStateImpl::g_status);
    return s;
}

// A save, or a load whose file is read and unpacked, waits for the next frame head (the PC menu lets the game reach
// it rather than holding it there).
bool SaveState_NeedsFrameHead() {
    const int op = SaveStateImpl::g_op.load(std::memory_order_relaxed);
    return op == SaveStateImpl::kOpSave ||
           (op == SaveStateImpl::kOpLoad && SaveStateImpl::g_loadReady.load(std::memory_order_acquire));
}

std::filesystem::path SaveState_Dir() {
    return SaveStateImpl::StateDir();
}

#if defined(__ANDROID__)
extern "C" {
// GameActivity.nativeStateRequest(op, slot): op 1 save, 2 load. False when another one is still running.
JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeStateRequest(JNIEnv*, jclass, jint op, jint slot) {
    return SaveStateImpl::Request(op, slot) ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativeStateResult(): "" while one runs, else "<saved|loaded|fail|nosave|noload|busy>|slot|detail..."
// once (then "" again).
JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeStateResult(JNIEnv* env, jclass) {
    std::string s;
    {
        std::lock_guard<std::mutex> lock(SaveStateImpl::g_statusMutex);
        s.swap(SaveStateImpl::g_status);
    }
    return env->NewStringUTF(s.c_str());
}
} // extern "C"
#endif

// The roster runtime's frame-sheet bursts (BASARA_STATE_SHOT_BURST): dense captures for this many seconds from now.
extern "C" void SaveState_ShotBurst(double seconds) {
    if (SaveStateImpl::g_burstEvery <= 0.0) return;
    SaveStateImpl::g_burstUntil = SaveStateImpl::g_lastPollT + seconds;
    SaveStateImpl::g_nextBurst = SaveStateImpl::g_lastPollT;
}
