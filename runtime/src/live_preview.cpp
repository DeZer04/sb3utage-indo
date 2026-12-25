// Mod Studio live preview (live_preview.h): the commands the desktop Mod Studio's session sends through its folder
// (BASARA_LIVE_DIR), the textures reloaded at once and game files swapped at a quiet frame head.
//
// Threads: a low-priority watcher lists <dir>\cmd every 150 ms (an empty folder: one directory read), does the
// texture reloads and notices itself (both may be asked from any thread) and queues the file swaps; sMain's frame head
// (the game thread, where save states are made too) does the swaps once the game has read none of a command's files
// for 800 ms, so a swap never lands between two reads of one archive (music and movies stream all the time: the disc
// as a whole is never quiet). The watcher also writes <dir>\status.txt twice a second.
//
// op=reload ("Muat ulang karakter") starts the battle again through the game's own area jump, and every mission made
// after a player file was swapped loads the player's archives from the disc again ("Reload character" below).
#include "live_preview.h"

#include "abi_bridge.h"
#include "pc_menu.h"
#include "runtime_log.h"

#include <aurora/gfx.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#else
#include <unistd.h>
#endif

namespace fs = std::filesystem;

// hle/storage/dvd.cpp
bool DvdLiveReplaceFile(const std::string& dvdPath, const fs::path& hostPath, std::string& why);
uint32_t DvdReadCount();
int64_t DvdMillisSinceRead(const std::string& dvdPath);

namespace LivePreview {
namespace {

using Clock = std::chrono::steady_clock;
constexpr auto kPoll = std::chrono::milliseconds(150);
constexpr auto kStatusEvery = std::chrono::milliseconds(500);
constexpr auto kQuietFile = std::chrono::milliseconds(800);  // a file the game read this recently is mid-load
constexpr size_t kMaxCommandBytes = 256 * 1024;
constexpr size_t kMaxNoticeBytes = 300;

struct FileSwap {
    std::string discPath;  // "/nativeWii/..."
    fs::path hostPath;     // inside the live folder
};
struct FilesCommand {
    std::string name;  // the command file's name, for its result
    std::vector<FileSwap> files;
    std::vector<std::string> refused;  // lines refused before the swap ("<line>|<why>")
};

fs::path g_dir;  // BASARA_LIVE_DIR, absolute and normalised; empty: off
bool g_active = false;
bool g_indonesian = false;
std::once_flag g_startOnce;

// A reload asked for (op=reload): it waits for the file swaps before it, then for a battle that has finished loading.
enum class ReloadState { Idle, Waiting, Running, Done, Refused };
const char* ReloadStateName(ReloadState state) {
    switch (state) {
    case ReloadState::Waiting: return "waiting";
    case ReloadState::Running: return "running";
    case ReloadState::Done: return "done";
    case ReloadState::Refused: return "refused";
    default: return "idle";
    }
}

std::mutex g_mutex;  // the members below
std::vector<FilesCommand> g_pendingFiles;
std::string g_lastCommand, g_lastError, g_lastFiles;
uint64_t g_filesApplied = 0, g_filesFailed = 0, g_textureReloads = 0;
bool g_waitNoticeShown = false;
std::vector<std::pair<std::string, int64_t>> g_swapped;  // disc paths swapped this session, steady ms of the swap
std::string g_areas;                                      // the game's area stack, "aGame>aBattle>aMission"
std::string g_reloadCommand, g_reloadDetail;              // the reload's command name and its last word
ReloadState g_reloadState = ReloadState::Idle;
int g_filesShown = 0;  // swapped files the game has read since their swap

std::atomic<bool> g_stop{false};
std::thread* g_watcher = nullptr;  // never deleted: it ends with the process
std::atomic<uint64_t> g_frames{0};
std::atomic<int64_t> g_quietMs{0};

const char* Tr(const char* en, const char* id) { return g_indonesian ? id : en; }

std::string Format(const char* format, long long a) {
    char text[512];
    std::snprintf(text, sizeof(text), format, a);
    return text;
}

int64_t SteadyMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now().time_since_epoch()).count();
}

void Notice(const std::string& text, double seconds = 4.0) {
    RT_LOGF(RT_TAG_RUNTIME, "live preview: %s\n", text.c_str());
    PcMenu::PostNotice(text, seconds);
}

std::string PathText(const fs::path& path) {
    const auto text = path.u8string();
    return std::string(text.begin(), text.end());
}

fs::path PathFromUtf8(const std::string& text) {
    return fs::path(std::u8string(text.begin(), text.end()));
}

// `relative` (forward or back slashes) inside the live folder, or empty when it would leave it.
fs::path InsideLiveDir(const std::string& relative) {
    if (relative.empty() || relative.size() > 1024 || relative.find(':') != std::string::npos ||
        relative.front() == '/' || relative.front() == '\\') {
        return {};
    }
    fs::path path;
    std::string part;
    std::stringstream parts(relative);
    while (std::getline(parts, part, '/')) {
        std::stringstream pieces(part);
        std::string piece;
        while (std::getline(pieces, piece, '\\')) {
            if (piece.empty() || piece == "." || piece == "..") return {};
            path /= PathFromUtf8(piece);
        }
    }
    return g_dir / path;
}

// "nativeWii/rom/..." or "/nativeWii/rom/..." -> "/nativeWii/rom/...", or empty.
std::string DiscPath(std::string path) {
    std::replace(path.begin(), path.end(), '\\', '/');
    if (path.empty() || path.size() > 512 || path.find("..") != std::string::npos) return {};
    if (path.front() != '/') path.insert(path.begin(), '/');
    return path;
}

std::string Clean(std::string text) {
    for (char& c : text) {
        if (static_cast<unsigned char>(c) < 0x20) c = ' ';
    }
    if (text.size() > kMaxNoticeBytes) text.resize(kMaxNoticeBytes);
    return text;
}

bool ReadText(const fs::path& path, std::string& out) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
    return out.size() <= kMaxCommandBytes;
}

// Written whole beside and renamed over the old one (the reader never sees half a file).
void WriteAtomically(const fs::path& path, const std::string& text) {
    const fs::path temp = fs::path(path).concat(L".tmp");
    {
        std::ofstream out(temp, std::ios::binary | std::ios::trunc);
        if (!out) return;
        out << text;
    }
    std::error_code ec;
    fs::rename(temp, path, ec);
    if (ec) fs::remove(temp, ec);
}

void SetError(const std::string& error) {
    std::lock_guard lock(g_mutex);
    g_lastError = error;
}

void HandleCommand(const fs::path& file) {
    std::string text;
    const std::string name = PathText(file.stem());
    const bool read = ReadText(file, text);
    std::error_code ec;
    fs::remove(file, ec);
    if (!read) {
        SetError(name + ": can't be read");
        return;
    }
    std::string op;
    std::vector<std::pair<std::string, std::string>> lines;
    std::stringstream stream(text);
    std::string line;
    while (std::getline(stream, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        const size_t equals = line.find('=');
        if (line.empty() || line.front() == '#' || equals == std::string::npos) continue;
        std::string key = line.substr(0, equals), value = line.substr(equals + 1);
        if (key == "op") op = value;
        else lines.emplace_back(std::move(key), std::move(value));
    }
    {
        std::lock_guard lock(g_mutex);
        g_lastCommand = name;
    }
    if (op == "textures") {
        if (!aurora_reload_textures(nullptr)) {
            SetError(name + ": texture replacement is off in this run");
            return;
        }
        std::lock_guard lock(g_mutex);
        ++g_textureReloads;
    } else if (op == "files") {
        FilesCommand command{name, {}, {}};
        for (const auto& [key, value] : lines) {
            if (key != "file") continue;
            const size_t bar = value.find('|');
            const std::string disc = bar == std::string::npos ? std::string() : DiscPath(value.substr(0, bar));
            const fs::path host = bar == std::string::npos ? fs::path() : InsideLiveDir(value.substr(bar + 1));
            if (disc.empty() || host.empty()) {
                command.refused.push_back(Clean(value) + "|not a disc path and a file of the session");
                continue;
            }
            command.files.push_back({disc, host});
        }
        std::lock_guard lock(g_mutex);
        g_pendingFiles.push_back(std::move(command));
        g_waitNoticeShown = false;
    } else if (op == "notice") {
        for (const auto& [key, value] : lines) {
            if (key == "text" && !value.empty()) Notice(Clean(value), 5.0);
        }
    } else if (op == "reload") {
        std::lock_guard lock(g_mutex);
        if (g_reloadState == ReloadState::Waiting || g_reloadState == ReloadState::Running) {
            WriteAtomically(g_dir / "result" / (PathFromUtf8(name) += L".txt"), "fail=reload|busy\n");
            return;
        }
        g_reloadCommand = name;
        g_reloadDetail.clear();
        g_reloadState = ReloadState::Waiting;
    } else {
        SetError(name + ": unknown op \"" + Clean(op) + "\"");
    }
}

void WriteStatus() {
    std::ostringstream s;
    {
        std::lock_guard lock(g_mutex);
#if defined(_WIN32)
        const long pid = static_cast<long>(GetCurrentProcessId());
#else
        const long pid = static_cast<long>(getpid());
#endif
        s << "version=1\n"
          << "pid=" << pid << "\n"
          << "frames=" << g_frames.load(std::memory_order_relaxed) << "\n"
          << "last_command=" << g_lastCommand << "\n"
          << "texture_reloads=" << g_textureReloads << "\n"
          << "textures=" << aurora_texture_reload_result() << "\n"
          << "files_waiting=" << g_pendingFiles.size() << "\n"
          << "files_applied=" << g_filesApplied << "\n"
          << "files_failed=" << g_filesFailed << "\n"
          << "files_last=" << g_lastFiles << "\n"
          << "disc_quiet_ms=" << g_quietMs.load(std::memory_order_relaxed) << "\n"
          << "files_shown=" << g_filesShown << "/" << g_swapped.size() << "\n"
          << "areas=" << g_areas << "\n"
          << "reload=" << ReloadStateName(g_reloadState) << "\n"
          << "reload_detail=" << g_reloadDetail << "\n"
          << "last_error=" << g_lastError << "\n";
    }
    WriteAtomically(g_dir / "status.txt", s.str());
}

void Watcher() {
#if defined(_WIN32)
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_BELOW_NORMAL);
#endif
    const fs::path commands = g_dir / "cmd";
    std::error_code ec;
    fs::create_directories(commands, ec);
    fs::create_directories(g_dir / "result", ec);
    auto nextStatus = Clock::now();
    while (!g_stop.load(std::memory_order_relaxed)) {
        std::vector<fs::path> files;
        for (fs::directory_iterator it(commands, ec), end; !ec && it != end; it.increment(ec)) {
            if (it->path().extension() == ".cmd") files.push_back(it->path());
        }
        std::sort(files.begin(), files.end());
        for (const fs::path& file : files) HandleCommand(file);
        if (!files.empty() || Clock::now() >= nextStatus) {
            WriteStatus();
            nextStatus = Clock::now() + kStatusEvery;
        }
        std::this_thread::sleep_for(kPoll);
    }
}

void Start() {
#if defined(_WIN32)
    const wchar_t* dir = _wgetenv(L"BASARA_LIVE_DIR");  // the session folder may have any name: not the ANSI page
    if (dir == nullptr || *dir == L'\0') return;
    const fs::path given(dir);
#else
    const char* dir = std::getenv("BASARA_LIVE_DIR");
    if (dir == nullptr || *dir == '\0') return;
    const fs::path given = PathFromUtf8(dir);
#endif
    std::error_code ec;
    fs::path path = fs::weakly_canonical(given, ec);
    if (ec || !path.is_absolute() || !fs::is_directory(path, ec)) {
        RT_LOGF(RT_TAG_RUNTIME, "live preview: BASARA_LIVE_DIR is not a folder: %s\n", PathText(given).c_str());
        return;
    }
    g_dir = path;
    const char* lang = std::getenv("SB3UTAGE_LANG");
    g_indonesian = lang != nullptr && std::strcmp(lang, "id") == 0;
    g_active = true;
    RT_LOGF(RT_TAG_RUNTIME, "live preview: on, folder %s\n", PathText(g_dir).c_str());
    // Stopped and joined at exit, before the state above is destroyed (atexit runs this first: it is registered later).
    g_watcher = new std::thread(Watcher);
    std::atexit([] {
        g_stop.store(true, std::memory_order_relaxed);
        if (g_watcher->joinable()) g_watcher->join();
    });
    Notice(Tr("Mod Studio: live preview is on", "Mod Studio: pratinjau langsung aktif"), 5.0);
}

void ApplyFiles(std::vector<FilesCommand> commands) {
    for (FilesCommand& command : commands) {
        std::ostringstream result;
        int ok = 0, failed = 0;
        for (const std::string& line : command.refused) {
            result << "fail=" << line << "\n";
            ++failed;
        }
        for (const FileSwap& swap : command.files) {
            std::string why;
            if (DvdLiveReplaceFile(swap.discPath, swap.hostPath, why)) {
                result << "ok=" << swap.discPath << "\n";
                ++ok;
                const int64_t at = SteadyMs();
                std::lock_guard lock(g_mutex);
                const auto known = std::find_if(g_swapped.begin(), g_swapped.end(),
                                                [&](const auto& entry) { return entry.first == swap.discPath; });
                if (known != g_swapped.end()) known->second = at;
                else g_swapped.emplace_back(swap.discPath, at);
            } else {
                result << "fail=" << swap.discPath << "|" << why << "\n";
                ++failed;
            }
        }
        WriteAtomically(g_dir / "result" / (PathFromUtf8(command.name) += L".txt"), result.str());
        {
            std::lock_guard lock(g_mutex);
            g_filesApplied += static_cast<uint64_t>(ok);
            g_filesFailed += static_cast<uint64_t>(failed);
            g_lastFiles = command.name;
            if (failed != 0) g_lastError = command.name + ": " + std::to_string(failed) + " file(s) not swapped";
        }
        if (ok != 0) {
            // Retry keeps the battle's archives (laptop test 2026-12-18); a new mission loads them again (the archives
            // the game keeps are let go when one is made, MissionStartFrame), and op=reload makes one at once.
            Notice(Format(Tr("Mod Studio: %lld file(s) updated. The next battle loads them; \"Reload character\" in "
                             "the studio starts this battle again with them (the game's retry keeps the old ones).",
                             "Mod Studio: %lld file diperbarui. Pertempuran berikutnya memuatnya; \"Muat ulang "
                             "karakter\" di studio memulai pertempuran ini lagi dengan file baru (coba lagi/retry di "
                             "game masih memakai yang lama)."),
                          ok),
                   8.0);
        }
        if (failed != 0) {
            Notice(Format(Tr("Mod Studio: %lld file(s) could not be swapped while playing: restart the game from the "
                             "studio.",
                             "Mod Studio: %lld file tidak bisa diganti saat bermain: mulai ulang game dari studio."),
                          failed),
                   7.0);
        }
    }
}

// ---- Reload character (op=reload): the battle made again by the game's own area jump ----
//
// Utage runs on MT Framework, whose scenes are areas (cArea) stacked in sArea (pointer 0x808F3FA8), a parent before
// its child: aGame > aBattle > aMission in a battle (aMissionQuest in the quests). sArea keeps the depth at +0x3824,
// a pending jump (the target area's MtDTI) at +0x3828 and the areas from +0x382C; an area's byte +0x20 is set once its
// ready steps are done and it has started (sArea::move 0x806E28E0). sArea vt+0x2C (0x806E2DE4) is the jump the game's
// own flows ask for (title, results, map, missions); sArea::move runs it once the top area is ready (0x806E2BA8): the
// areas the target's chain does not share end (vt+0x28) and are deleted top down, the new ones are made, and a jump
// to the area on top makes that area again.
//
// A mission loads its stage and the players' archives in its own load area (sBasaraResource 0x800D0FB8 at its first
// ready step, let go at its end 0x800D1168) and in sPlCtrl's tables, which its ready steps release and fill again
// (0x800FD0E0 -> 0x800FDA30). The game's retry is a step inside aMission and keeps all of that; the preparation
// (map) screen is aTenka, a sibling of aBattle. sMediator also keeps the players' archives across missions (below),
// so a new aMission still found them cached until MissionStartFrame lets them go: then it reads the model, motion and
// weapon archives from the disc again. A reload starts the mission from its beginning (its loading screen and
// opening), as a sortie does: the battle's progress is lost; the save is untouched (the game writes it outside a
// mission's making, and a reload waits while a save unit runs).
constexpr uint32_t kAreaSystemPtr = 0x808F3FA8u;
constexpr uint32_t kAreaDepth = 0x3824u, kAreaJump = 0x3828u, kAreaList = 0x382Cu, kAreaMax = 8u;
constexpr uint32_t kAreaStarted = 0x20u;   // u8
constexpr uint32_t kAreaJumpSlot = 0x2Cu;  // sArea vtable
constexpr uint32_t kDtiMission = 0x808FFE40u, kDtiMissionQuest = 0x808FFE60u;
constexpr uint32_t kUnitSystemPtr = 0x808F4020u;  // sUnit: 64 move lines of 0x18 bytes from +0x20, head +0xC, next +0xC
// sMediator (pointer 0x808F3498) keeps both players' archives (+0x260..+0x284: motion, weapon, model, sound, default
// motion) from character select (uIdPlModel 0x802FDA3C), the map screens (aTenka 0x8001DAAC) and the battle's
// uPlayer (0x804A7938), so they outlive a mission; 0x800ED42C lets them all go (aTitle's first ready step 0x8001E324,
// and aMovie when memory runs low 0x80019E94).
constexpr uint32_t kMediatorPtr = 0x808F3498u, kClearPlayerArchives = 0x800ED42Cu;
constexpr auto kReloadWaitLimit = std::chrono::seconds(180);  // for a loading screen, a cutscene or a save to end
constexpr auto kReloadRunLimit = std::chrono::seconds(120);  // for the new mission to load

uint32_t Guest32(uint32_t addr) {
    uint32_t value = 0;
    return Memory::TryRead32(addr, value) ? value : 0u;
}

uint8_t Guest8(uint32_t addr) { return addr != 0 && Memory::Contains(addr, 1) ? Memory::Read8(addr) : uint8_t{0}; }

// An MT object's MtDTI: its getDTI (vtable slot 6) is lis r3 / addi r3 / blr in this game, or a branch to one (aGame).
uint32_t ObjectDti(uint32_t object) {
    const uint32_t vtable = object != 0 ? Guest32(object) : 0u;
    uint32_t fn = vtable != 0 ? Guest32(vtable + 0x18u) : 0u;
    if (fn == 0) return 0;
    if (const uint32_t b = Guest32(fn); (b & 0xFC000003u) == 0x48000000u) {  // b <target>
        fn += (b & 0x02000000u) ? (b & 0x03FFFFFCu) - 0x04000000u : (b & 0x03FFFFFCu);
    }
    const uint32_t lis = Guest32(fn), addi = Guest32(fn + 4u);
    if ((lis >> 16) != 0x3C60u || (addi >> 16) != 0x3863u || Guest32(fn + 8u) != 0x4E800020u) return 0;
    return (lis << 16) + static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(addi & 0xFFFFu)));
}

std::string DtiName(uint32_t dti) {
    const uint32_t name = dti != 0 ? Guest32(dti + 4u) : 0u;
    std::string text;
    for (uint32_t i = 0; name != 0 && i < 40; ++i) {
        const uint8_t c = Guest8(name + i);
        if (c == 0) break;
        if (c < 0x20 || c > 0x7E) return "?";
        text.push_back(static_cast<char>(c));
    }
    return text;
}

struct Areas {
    uint32_t system = 0, depth = 0, jump = 0;
    uint32_t area[kAreaMax] = {};
    uint32_t Top() const { return depth != 0 ? area[depth - 1] : 0u; }
};

bool ReadAreas(Areas& areas) {
    areas.system = Guest32(kAreaSystemPtr);
    if (areas.system == 0) return false;
    areas.depth = Guest32(areas.system + kAreaDepth);
    areas.jump = Guest32(areas.system + kAreaJump);
    if (areas.depth > kAreaMax) return false;
    for (uint32_t i = 0; i < areas.depth; ++i) {
        areas.area[i] = Guest32(areas.system + kAreaList + 4u * i);
        if (areas.area[i] == 0) return false;
    }
    return true;
}

bool Started(uint32_t area) { return Guest8(area + kAreaStarted) != 0; }

// "aGame>aBattle>aMission", a * after an area still loading, " -> aTitle" for a jump the game waits to make.
std::string AreaNames(const Areas& areas) {
    std::string text;
    for (uint32_t i = 0; i < areas.depth; ++i) {
        if (i != 0) text += '>';
        text += DtiName(ObjectDti(areas.area[i]));
        if (!Started(areas.area[i])) text += '*';
    }
    if (areas.jump != 0) text += " -> " + DtiName(areas.jump);
    return text;
}

// Why a battle can't be ended now, or nullptr. The game itself leaves a mission only from its pause menu or its
// results, never in the middle of a scene: ending one during the stage's opening title card left the next mission
// drawing no 3D at all (laptop test 2026-12-18; a later reload cleared it). So a reload waits for the opening and
// the cutscenes (uDemo* units and their uMotionCamera), a BASARA attack's cameras (uEffectCam*), the loading
// screen's fade (uIdLoading), a save (uSaveMain) and a movie (uMovie). One walk over sUnit's move lines.
const char* MissionBusy() {
    const uint32_t system = Guest32(kUnitSystemPtr);
    if (system == 0) return "the game has no units";
    std::unordered_map<uint32_t, const char*> verdict;  // per vtable
    for (uint32_t line = 0; line < 64u; ++line) {
        uint32_t unit = Guest32(system + 0x20u + 0x18u * line + 0xCu);
        for (int n = 0; unit != 0 && n < 4096; ++n) {
            const uint32_t vt = Guest32(unit);
            auto it = verdict.find(vt);
            if (it == verdict.end()) {
                const std::string name = DtiName(ObjectDti(unit));
                const char* why = nullptr;
                if (name.rfind("uDemo", 0) == 0 || name == "uMotionCamera" || name == "uOfsMotCamera") {
                    why = "a scene is playing";
                } else if (name.rfind("uEffectCam", 0) == 0) {
                    why = "an attack's camera is playing";
                } else if (name == "uIdLoading") {
                    why = "the battle is still loading";
                } else if (name == "uSaveMain") {
                    why = "the game is saving";
                } else if (name == "uMovie") {
                    why = "a movie is playing";
                }
                it = verdict.emplace(vt, why).first;
            }
            if (it->second != nullptr) return it->second;
            unit = Guest32(unit + 0xCu);
        }
    }
    return nullptr;
}

// The game's function `fn` with r3 and r4, on the game thread at the frame head. The frame head runs inside sMain's
// call of the fps apply (0x800EA558), a call that clobbers the volatile registers anyway; they are put back for the
// hook's own code after it.
bool CallGame(uint32_t fn, uint32_t r3, uint32_t r4) {
    CpuContext* ctx = TryGetCpuContext();
    if (ctx == nullptr || fn == 0 || !Memory::Contains(ctx->gpr[1] - 0x40u, 0x40u)) return false;
    uint32_t gpr[13];
    std::memcpy(gpr, ctx->gpr, sizeof(gpr));
    const uint32_t cr = ctx->cr, lr = ctx->lr, ctr = ctx->ctr, xer = ctx->xer;
    const uint32_t frame = (ctx->gpr[1] - 0x40u) & ~0xFu;
    Memory::Write32(frame, ctx->gpr[1]);  // the back chain
    ctx->gpr[1] = frame;
    ctx->gpr[3] = r3;
    ctx->gpr[4] = r4;
    InvokeIndirectCpu(fn, ctx);
    std::memcpy(ctx->gpr, gpr, sizeof(gpr));
    ctx->cr = cr;
    ctx->lr = lr;
    ctx->ctr = ctr;
    ctx->xer = xer;
    return true;
}

// Swapped files the game read after `sinceMs` (steady ms; their swap time when sinceMs is 0).
int CountRead(int64_t sinceMs) {
    const int64_t now = SteadyMs();
    int count = 0;
    std::lock_guard lock(g_mutex);
    for (const auto& [path, swappedMs] : g_swapped) {
        const int64_t ago = DvdMillisSinceRead(path);
        if (ago >= 0 && ago != INT64_MAX && now - ago >= std::max(sinceMs, swappedMs)) ++count;
    }
    return count;
}

struct ReloadRun {
    Clock::time_point since{};
    uint32_t dti = 0;
    int64_t startedMs = 0;
    bool jumped = false;   // the game made the jump (its target cleared)
    bool loading = false;  // and the new mission was seen loading
    int nextCheck = 0;     // frames until the next look at the units
    bool waitNoticed = false;
};
ReloadRun g_run;  // game thread

void ReloadEnd(ReloadState state, const std::string& detail, const std::string& result) {
    std::string name;
    {
        std::lock_guard lock(g_mutex);
        g_reloadState = state;
        g_reloadDetail = detail;
        name = g_reloadCommand;
    }
    g_run = ReloadRun{};
    RT_LOGF(RT_TAG_RUNTIME, "live preview: reload %s (%s)\n", ReloadStateName(state), detail.c_str());
    if (!name.empty()) WriteAtomically(g_dir / "result" / (PathFromUtf8(name) += L".txt"), result);
}

// Game thread, every frame head: a mission area the game has just made (after a sortie, a result, or a reload) and
// whose ready steps have not begun (step byte +0x2C still 0; sArea calls ready only after this frame head) gets the
// player archives sMediator keeps let go of, as aTitle's first ready step does, when this session swapped a player
// file or a reload asked for it: its loads then find nothing cached and read the files, where the archives from
// character select or the map screen would have been used again.
constexpr uint32_t kMissionStep = 0x2Cu;  // aMissionRoot's ready step (u8), aMission and aMissionQuest alike
bool g_missionSeen = false;               // the mission being made was looked at
void MissionStartFrame(const Areas& areas, bool reloading) {
    const uint32_t top = areas.Top();
    const uint32_t dti = ObjectDti(top);
    if ((dti != kDtiMission && dti != kDtiMissionQuest) || Started(top)) {
        g_missionSeen = false;
        return;
    }
    if (g_missionSeen) return;
    g_missionSeen = true;
    bool playerFiles = false;
    {
        std::lock_guard lock(g_mutex);
        for (const auto& entry : g_swapped) playerFiles = playerFiles || entry.first.find("/rom/player/") != std::string::npos;
    }
    if (Guest8(top + kMissionStep) != 0 || (!reloading && !playerFiles)) return;
    const uint32_t mediator = Guest32(kMediatorPtr);
    const bool cleared = mediator != 0 && CallGame(kClearPlayerArchives, mediator, 0);
    RT_LOGF(RT_TAG_RUNTIME, "live preview: %s is being made: the kept player archives let go (%s)\n",
            DtiName(dti).c_str(), cleared ? "done" : "failed");
}

// Game thread, every frame head while a reload is asked for or running.
void ReloadFrame(const Areas& areas, bool filesPending) {
    const auto now = Clock::now();
    ReloadState state;
    {
        std::lock_guard lock(g_mutex);
        state = g_reloadState;
    }
    if (state == ReloadState::Waiting) {
        if (filesPending) return;  // an earlier Terapkan's files are swapped first
        const uint32_t top = areas.Top();
        const uint32_t dti = ObjectDti(top);
        if (dti != kDtiMission && dti != kDtiMissionQuest) {
            Notice(Tr("Mod Studio: not in a battle: the new files load when the next battle starts.",
                      "Mod Studio: tidak sedang bertarung: file baru dimuat saat pertempuran berikutnya dimulai."),
                   6.0);
            ReloadEnd(ReloadState::Refused, "not in a battle: " + AreaNames(areas), "fail=reload|not in a battle\n");
            return;
        }
        if (g_run.nextCheck > 0) {  // the units are looked at every 10th frame
            --g_run.nextCheck;
            return;
        }
        g_run.nextCheck = 10;
        const char* busy = nullptr;
        if (areas.jump != 0) busy = "the game is changing scene";
        else if (!Started(top)) busy = "the battle is still loading";
        else busy = MissionBusy();
        if (busy != nullptr) {
            if (now - g_run.since > kReloadWaitLimit) {
                Notice(Tr("Mod Studio: the game stayed busy, press \"Reload character\" again in a moment.",
                          "Mod Studio: game masih sibuk, tekan \"Muat ulang karakter\" lagi sebentar lagi."),
                       5.0);
                ReloadEnd(ReloadState::Refused, busy, std::string("fail=reload|") + busy + "\n");
            } else {
                if (!g_run.waitNoticed) {
                    g_run.waitNoticed = true;
                    Notice(Tr("Mod Studio: the battle starts again once this scene is over (+ skips a cutscene)...",
                              "Mod Studio: pertempuran dimulai lagi setelah adegan ini selesai (+ melewati "
                              "cutscene)..."),
                           4.0);
                }
                std::lock_guard lock(g_mutex);
                g_reloadDetail = busy;
            }
            return;
        }
        const uint32_t jump = Guest32(Guest32(areas.system) + kAreaJumpSlot);
        if (!CallGame(jump, areas.system, dti) || Guest32(areas.system + kAreaJump) != dti) {
            ReloadEnd(ReloadState::Refused, "the game did not take the jump", "fail=reload|no jump\n");
            return;
        }
        g_run.since = now;
        g_run.dti = dti;
        g_run.startedMs = SteadyMs();
        {
            std::lock_guard lock(g_mutex);
            g_reloadState = ReloadState::Running;
            g_reloadDetail = DtiName(dti);
        }
        RT_LOGF(RT_TAG_RUNTIME, "live preview: reload, %s made again (%s)\n", DtiName(dti).c_str(),
                AreaNames(areas).c_str());
        Notice(Tr("Mod Studio: reloading the character, the battle starts again...",
                  "Mod Studio: memuat ulang karakter, pertempuran dimulai lagi..."),
               5.0);
        return;
    }
    if (state != ReloadState::Running) return;
    if (!g_run.jumped) {
        g_run.jumped = areas.jump == 0;  // (MissionStartFrame lets go of the player archives for the new one)
    } else if (!g_run.loading) {
        g_run.loading = areas.depth != 0 && !Started(areas.Top());
    }
    const uint32_t top = areas.Top();
    if (g_run.jumped && (g_run.loading || ObjectDti(top) != g_run.dti) && areas.jump == 0 && top != 0 &&
        Started(top)) {
        const int read = CountRead(g_run.startedMs);
        int swapped = 0;
        {
            std::lock_guard lock(g_mutex);
            swapped = static_cast<int>(g_swapped.size());
        }
        Notice(Format(Tr("Mod Studio: character reloaded (%lld changed file(s) loaded again).",
                         "Mod Studio: karakter dimuat ulang (%lld file yang diubah dimuat lagi)."),
                      read),
               6.0);
        ReloadEnd(ReloadState::Done, std::to_string(read) + "/" + std::to_string(swapped) + " " + AreaNames(areas),
                  "ok=reload|" + DtiName(ObjectDti(top)) + "\nread=" + std::to_string(read) + "\nswapped=" +
                      std::to_string(swapped) + "\n");
    } else if (now - g_run.since > kReloadRunLimit) {
        ReloadEnd(ReloadState::Refused, "the battle did not finish loading: " + AreaNames(areas),
                  "fail=reload|timeout\n");
    }
}

} // namespace

bool Active() { return g_active; }

void FrameHead() {
    std::call_once(g_startOnce, Start);
    if (!g_active) return;
    g_frames.fetch_add(1, std::memory_order_relaxed);
    static uint32_t s_reads = 0;
    static Clock::time_point s_lastRead = Clock::now();
    const auto now = Clock::now();
    if (const uint32_t reads = DvdReadCount(); reads != s_reads) {
        s_reads = reads;
        s_lastRead = now;
    }
    g_quietMs.store(std::chrono::duration_cast<std::chrono::milliseconds>(now - s_lastRead).count(),
                    std::memory_order_relaxed);
    // A command goes whole (a model and its motions together) once the game has read none of its files for a moment:
    // music and movies stream all the time, so the disc as a whole is never quiet.
    std::vector<FilesCommand> ready;
    {
        std::lock_guard lock(g_mutex);
        while (!g_pendingFiles.empty()) {
            int64_t quiet = INT64_MAX;
            for (const FileSwap& swap : g_pendingFiles.front().files) {
                const int64_t ms = DvdMillisSinceRead(swap.discPath);
                if (ms >= 0) quiet = std::min(quiet, ms);
            }
            if (quiet < kQuietFile.count()) {
                if (!g_waitNoticeShown) {
                    g_waitNoticeShown = true;
                    PcMenu::PostNotice(Tr("Mod Studio: waiting for the game to finish loading those files...",
                                          "Mod Studio: menunggu game selesai memuat file itu..."),
                                       3.0);
                }
                break;
            }
            ready.push_back(std::move(g_pendingFiles.front()));
            g_pendingFiles.erase(g_pendingFiles.begin());
        }
    }
    if (!ready.empty()) ApplyFiles(std::move(ready));

    // The area stack and the swapped files the game has read, for status.txt (twice a second is plenty), and a reload.
    Areas areas;
    const bool known = ReadAreas(areas);
    bool reloading = false, filesPending = false;
    {
        std::lock_guard lock(g_mutex);
        reloading = g_reloadState == ReloadState::Waiting || g_reloadState == ReloadState::Running;
        filesPending = !g_pendingFiles.empty();
    }
    static uint64_t s_nextLook = 0;
    if (const uint64_t frame = g_frames.load(std::memory_order_relaxed); frame >= s_nextLook || reloading) {
        s_nextLook = frame + 15;
        const std::string names = known ? AreaNames(areas) : std::string("?");
        const int shown = CountRead(0);
        std::lock_guard lock(g_mutex);
        g_areas = names;
        g_filesShown = shown;
    }
    if (known) MissionStartFrame(areas, reloading);
    if (reloading) {
        if (g_run.since == Clock::time_point{}) g_run.since = Clock::now();
        if (known) ReloadFrame(areas, filesPending);
        else if (Clock::now() - g_run.since > kReloadWaitLimit)
            ReloadEnd(ReloadState::Refused, "no area stack", "fail=reload|no area stack\n");
    }
}

} // namespace LivePreview
