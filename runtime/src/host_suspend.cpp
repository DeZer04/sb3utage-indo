#include "host_suspend.h"

#include "det_clock.h"
#include "guest_interrupt_context.h"
#include "memory.h"
#include "runtime_log.h"

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <mutex>
#include <string>
#include <thread>
#include <sstream>

#include "fiber_manager.h"

size_t NandPendingCallbackCount();  // hle/storage/nand_async.cpp

namespace HostSuspend {
namespace {

using Clock = std::chrono::steady_clock;

// Basara: NSMBW's backup Quick Save (SaveGame 0x8092F5F0, dSaveMng_c, dNandThread_c, scene word)
// has no counterpart here; those addresses are Basara .text. A pause never writes a backup, so the
// Saving / DeleteBackup states are never entered and no guest function is called.
constexpr uint32_t kSaveGame = 0;
constexpr uint32_t kStartDeleteQuickNandSave = 0;
constexpr uint32_t kSaveMngInstance = 0;
constexpr auto kSaveTimeout = std::chrono::seconds(4);

enum class State { Running, Saving, Paused, DeleteBackup };

std::mutex g_mutex;
std::condition_variable g_wake;
bool g_pauseWanted = false;   // guarded by g_mutex
bool g_backupWanted = false;  // guarded by g_mutex
std::atomic<bool> g_pauseRequested{false};  // g_pauseWanted, readable without the lock
State g_state = State::Running;  // the game thread's
bool g_backupWritten = false;    // the game thread's: a Quick Save of ours is on the NAND
Clock::time_point g_saveDeadline;
std::atomic<uint64_t> g_pausedNs{0};
std::atomic<uint64_t> g_retraceSkipNs{0};  // AddPausedNanoseconds' time, for the next retrace to skip
std::atomic<bool> g_paused{false};

bool NandBusy() {
    return false;
}

bool BackupAllowed() {
    return false;
}

void CallGuest(uint32_t function, uint32_t r3, uint32_t r4) {
    // Like a retrace callback: on a private copy of the interrupted thread's registers.
    GuestInterruptCallbackContext interrupt;
    CpuContext* cpu = interrupt.get();
    cpu->gpr[3] = r3;
    cpu->gpr[4] = r4;
    InvokeIndirectCpu(function, cpu);
}

// BASARA_TEST_SUSPEND="<pause ms>:<resume ms>" (Windows testing): a pause with a backup at the first
// time after the game's first retrace, and a resume at the second.
void TestSchedule() {
    static const auto start = Clock::now();
    static const struct { long pauseMs, resumeMs; } plan = [] {
        const char* text = std::getenv("BASARA_TEST_SUSPEND");
        if (text == nullptr) {
            return decltype(plan){-1, -1};
        }
        char* end = nullptr;
        const long pause = std::strtol(text, &end, 10);
        const long resume = end != nullptr && *end == ':' ? std::strtol(end + 1, nullptr, 10) : -1;
        return decltype(plan){pause, resume};
    }();
    static bool paused = false;
    if (plan.pauseMs < 0) {
        return;
    }
    const long ms = static_cast<long>(std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count());
    if (!paused && ms >= plan.pauseMs) {
        paused = true;
        RequestPause(true);
        if (plan.resumeMs >= 0) {
            // The game thread is about to block: resume from another thread.
            std::thread([resumeAt = start + std::chrono::milliseconds(plan.resumeMs)] {
                std::this_thread::sleep_until(resumeAt);
                RequestResume();
            }).detach();
        }
    }
}

// Where the guest stood when the app left the screen, in the log: a game frozen while it still draws
// (a Penyatuan Negeri map left on the light of a picked area, GitHub issue #3) is paused by the player
// on the way to Share Log, and the stall watchdog only looks at the first 20 s. Every guest thread is
// parked here (the game thread is in OnRetrace), so the dump only reads. Twice a run at most, after 30 s,
// and only with BASARA_PAUSE_DUMP=1: on an OPPO A54 (Helio P35) the dump of 30 guest threads in a battle
// held the game thread 35-52 s after the player came back from the settings.
void LogGuestStateAtPause() {
    static const bool s_on = [] {
        const char* v = std::getenv("BASARA_PAUSE_DUMP");
        return v != nullptr && *v == '1';
    }();
    static const Clock::time_point s_start = Clock::now();
    static int s_dumps = 0;
    if (!s_on || s_dumps >= 2 || Clock::now() - s_start < std::chrono::seconds(30)) {
        return;
    }
    ++s_dumps;
    std::ostringstream dump;
    Fiber::GuestFiberManager::DumpGuestThreads(dump);
    RT_LOGF(RT_TAG_RUNTIME, "suspend: guest state at the pause: %zu NAND callback(s) waiting\n",
            NandPendingCallbackCount());
    RT_LOG(RT_TAG_RUNTIME) << dump.str() << std::endl;
}

} // namespace

void RequestPause(bool backup) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_pauseWanted = true;
    g_backupWanted = g_backupWanted || backup;
    g_pauseRequested.store(true, std::memory_order_release);
}

void RequestResume() {
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_pauseWanted = false;
        g_backupWanted = false;
        g_pauseRequested.store(false, std::memory_order_release);
    }
    g_wake.notify_all();
}

bool Paused() {
    return g_paused.load(std::memory_order_acquire);
}

uint64_t PausedNanoseconds() {
    return g_pausedNs.load(std::memory_order_acquire);
}

void AddPausedNanoseconds(uint64_t ns) {
    g_pausedNs.fetch_add(ns, std::memory_order_acq_rel);
    g_retraceSkipNs.fetch_add(ns, std::memory_order_relaxed);
}

uint64_t OnRetrace() {
    TestSchedule();
    // The usual case, on every retrace check: running, and nobody asked for a pause.
    if (g_state == State::Running && !g_pauseRequested.load(std::memory_order_acquire)) {
        // The PC menu's hold (AddPausedNanoseconds) is skipped as a pause's time is.
        return g_retraceSkipNs.load(std::memory_order_relaxed) != 0 ? g_retraceSkipNs.exchange(0) : 0;
    }
    // The guest code called from here can poll VI again: that nested retrace is left alone.
    static thread_local bool inside = false;
    if (inside) {
        return 0;
    }
    struct Guard {
        Guard() { inside = true; }
        ~Guard() { inside = false; }
    } guard;
    if (DetClock::Enabled()) {
        return 0;  // deterministic (network) play keeps its own time: never paused from here
    }
    bool pauseWanted = false, backupWanted = false;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        pauseWanted = g_pauseWanted;
        backupWanted = g_backupWanted;
    }
    switch (g_state) {
    case State::Running:
        if (!pauseWanted) {
            return 0;
        }
        if (backupWanted && BackupAllowed()) {
            if (kSaveGame != 0) {
                CallGuest(kSaveGame, 0, 1);  // SaveGame(_, quick = true)
            }
            g_backupWritten = true;
            g_saveDeadline = Clock::now() + kSaveTimeout;
            g_state = State::Saving;
            RT_LOGF(RT_TAG_RUNTIME, "suspend: writing a Quick Save as a backup\n");
            return 0;  // the game runs on until its NAND thread has written it
        }
        g_state = State::Paused;
        break;
    case State::Saving:
        if (NandBusy() && Clock::now() < g_saveDeadline) {
            return 0;
        }
        RT_LOGF(RT_TAG_RUNTIME, "suspend: backup %s\n", NandBusy() ? "still writing (timed out)" : "written");
        g_state = pauseWanted ? State::Paused : State::DeleteBackup;
        if (g_state == State::DeleteBackup) {
            return 0;
        }
        break;
    case State::DeleteBackup:
        if (NandBusy()) {
            return 0;
        }
        if (kStartDeleteQuickNandSave != 0) {
            CallGuest(kStartDeleteQuickNandSave, Memory::Read32(kSaveMngInstance), 0);
        }
        g_backupWritten = false;
        g_state = State::Running;
        RT_LOGF(RT_TAG_RUNTIME, "suspend: back in the game, backup Quick Save deleted\n");
        return 0;
    case State::Paused:
        break;
    }

    // Paused: block the game thread (and with it every guest thread) until resumed.
    RT_LOGF(RT_TAG_RUNTIME, "suspend: game paused\n");
    LogGuestStateAtPause();
    const auto stopped = Clock::now();
    g_paused.store(true, std::memory_order_release);
    {
        std::unique_lock<std::mutex> lock(g_mutex);
        g_wake.wait(lock, [] { return !g_pauseWanted; });
    }
    g_paused.store(false, std::memory_order_release);
    const uint64_t pausedNs =
        static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - stopped).count());
    g_pausedNs.fetch_add(pausedNs, std::memory_order_acq_rel);
    g_state = g_backupWritten ? State::DeleteBackup : State::Running;
    RT_LOGF(RT_TAG_RUNTIME, "suspend: resumed after %.1f s\n", static_cast<double>(pausedNs) / 1e9);
    return pausedNs;
}

} // namespace HostSuspend
