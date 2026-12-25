// Proof without the game: the host's save after a co-op session (runtime/src/netplay/netplay_start.cpp, the whole file as it is).
// Every run of the app is a process of its own. On Linux (sh run.sh: an x86_64 build with Android's own C++ library) it is ended at
// each file operation in turn, also in the middle of a write; or each operation in turn fails; or the storage is full from it on.
//   coop_save_return <empty folder> disk     the folder is a small file system of its own: it is really full, to the block
//   coop_save_return <empty folder> [1: not closed a second time in the start that follows]      exit code 1 when anything is wrong
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <functional>
#include <iostream>
#include <map>
#include <set>
#include <string>
#include <vector>
#include "netplay_files.h"
#include "netplay_start.h"
#include "roster_side.h"
#include "runtime_config.h"
#include "nand_path.h"
#include "netplay/net_socket.h"
#if defined(__linux__)
#include <fcntl.h>
#include <signal.h>
#include <sys/ptrace.h>
#include <sys/syscall.h>
#include <sys/user.h>
#include <sys/wait.h>
#include <unistd.h>
#else
#include <process.h>
#endif
namespace fs = std::filesystem;
using Bytes = std::vector<uint8_t>;

// ---- what the tested file needs of the app ----
fs::path g_root;
bool g_talk = std::getenv("VERBOSE") != nullptr;
void TestLog(const char* f, ...) { if (!g_talk) return; va_list a; va_start(a, f); std::fprintf(stderr, "    "); std::vfprintf(stderr, f, a); va_end(a); }
fs::path RuntimeConfigFile::ApplicationDataDirectory() { return g_root; }
namespace AndroidBridge { bool RestartGame() { return true; } }
void NetplaySession::SendBye() {}
std::string Netplay::CleanText(const std::string& text, size_t) { return text; }
// ... and of utage_roster.cpp
int UtageRosterRepairSave(const fs::path& share);
namespace UtageRoster {
constexpr size_t kRecord = 64;
size_t RecordBytes() { return kRecord; }
size_t BitCount() { return 0; }
constexpr const char* kSideFile = "share/roster_h.bin";
bool g_noticeRepaired = false;
std::vector<fs::path> SideCopies(const fs::path&) { return {}; }
}
#include "pieces.inc"

// ---- saves with a number ----
const fs::path kShare = fs::path(NetplayFiles::kSave).parent_path();
Bytes SaveOf(int n) { Bytes d(81920); for (size_t i = 0; i < d.size(); ++i) d[i] = static_cast<uint8_t>(n * 31 + i * 7 + (i >> 9)); std::memcpy(d.data(), "\0SFX", 4); return d; }
Bytes Level(int n) { Bytes d(UtageRoster::kRecord, 1); d[4] = d[5] = d[6] = 0; d[7] = static_cast<uint8_t>(n); return d; }
RosterSide::Entries SideOf(int n) { return {{"azai/azai", Level(n)}, {"hanbei/hanbei", Level(3)}}; }
void Put(const fs::path& p, const Bytes& d) { fs::create_directories(p.parent_path()); std::ofstream(p, std::ios::binary | std::ios::trunc).write(reinterpret_cast<const char*>(d.data()), static_cast<std::streamsize>(d.size())); }
Bytes Get(const fs::path& p) { return RosterSide::FileBytes(p); }
// What a save folder holds: the save's number and the extra character's: 0 none, -1 there but not whole.
struct Pair { int save, side; bool operator==(const Pair&) const = default; };
Pair In(const fs::path& nand) {
    Pair p{0, 0};
    const fs::path share = nand / kShare;
    if (fs::exists(share / "save_h.bin")) { const Bytes d = Get(share / "save_h.bin"); p.save = -1; for (int n = 1; n < 20; ++n) if (d.size() > 8 && d[4] == static_cast<uint8_t>(n * 31 + 28) && d == SaveOf(n)) p.save = n; }
    // closed between the two renames: the one on its way that names this save is the one that counts (RosterSide::Repair, SaveData.java)
    RosterSide::Entries fresh; const bool onItsWay = RosterSide::Parse(Get(share / RosterSide::kNewName), fresh) && RosterSide::BelongsTo(fresh, Get(share / "save_h.bin"));
    if (onItsWay || fs::exists(share / "roster_h.bin")) { RosterSide::Entries e; const bool good = RosterSide::Parse(Get(share / (onItsWay ? RosterSide::kNewName : RosterSide::kName)), e) && e["azai/azai"].size() == UtageRoster::kRecord && e["hanbei/hanbei"] == Level(3); p.side = good ? e["azai/azai"][7] : -1; }
    return p;
}
std::string Text(const Pair& p) { return "save " + std::to_string(p.save) + ", extra characters " + std::to_string(p.side); }
// The game saves in the folder it runs on (nand_isfs.cpp, utage_roster.cpp).
bool GameSaves(const fs::path& nand, int n, bool side) {
    const fs::path share = nand / kShare, temp = nand / "tmp/save_h.bin";
    Put(temp, SaveOf(n)); fs::create_directories(share);
    std::error_code ec; RosterSide::Entries e = SideOf(n);
    if (side && !RosterSide::WriteNew(share, e, temp, ec)) return false;
    fs::rename(temp, share / "save_h.bin", ec);
    if (!ec && side) RosterSide::PutNew(share, ec);
    if (fs::path banner = nand / NetplayFiles::kStart[2]; !fs::exists(banner)) Put(banner, Bytes(500, 9));
    return !ec;
}

// ---- one run of the app ----
#if defined(__linux__)
void Mark(long what) { syscall(9999, what); }
#else
void Mark(long) {}
#endif
enum { kOwn = 0, kOnSession = 10, kInSession = 20, kNotWritten = 30, kNoSpace = 31, kBad = 40 };
// Fills the disk but for so many blocks.
void Fill(int blocks) {
    const fs::path file = g_root.parent_path() / "filler"; const std::string block(4096, 'x'); std::error_code ec; fs::remove(file, ec);
#if defined(__linux__)
    const int fd = open(file.c_str(), O_CREAT | O_WRONLY, 0600); long size = 0;
    for (ssize_t n; (n = write(fd, block.data(), block.size())) > 0;) size += n;
    if (ftruncate(fd, std::max(0L, size - blocks * 4096L)) != 0) std::exit(2);
    close(fd);
#endif
}
// "start"          a start of the app without a session, traced
// "play N S"       the same, and the game saves N (S 1: with the extra character) where it runs
// "session N S"    the session the file says starts; the game saves N (0: nothing) in it; leaving it is traced
// "closed N S"     ... the app is closed instead
// "enter"          the start of the session is traced; closed then
// "host"           the room's session is written for the host, traced; "guest": for the other player
int Work(const std::string& what, int n, bool side) {
    NetplaySession::Config config; int file = 0;
    const auto root = [] { return RuntimeNandPath::NandRootOverride().empty() ? kOwn : kOnSession; };
    if (what == "start") { Mark(1); const bool took = NetplayStart::TakePendingSession(config, file); Mark(2); return took ? kInSession : root(); }
    if (what == "play") { if (NetplayStart::TakePendingSession(config, file)) return kInSession; return GameSaves(RuntimeNandPath::ResolveNandRootPath(), n, side) ? root() : kBad; }
    if (what == "enter") { Mark(1); const bool took = NetplayStart::TakePendingSession(config, file); Mark(2); return took ? kInSession : kBad; }
    if (what == "session" || what == "closed") {
        if (!NetplayStart::TakePendingSession(config, file)) return kBad;
        if (n != 0 && !GameSaves(RuntimeNandPath::ResolveNandRootPath(), n, side)) return kBad;
        if (what == "closed") return kInSession;
        if (const char* blocks = std::getenv("FILL")) Fill(std::atoi(blocks));
        Mark(1); NetplayStart::PrepareToLeave(); Mark(2);
        return kInSession;
    }
    if (what == "host" || what == "guest") {
        NetplayLobby::Plan plan; plan.sessionId = 77; plan.players = 2; plan.localSlot = what == "host" ? 0 : 1; plan.host = "192.0.2.1:52130"; plan.names = {"a", "b"};
        const fs::path nand = what == "host" ? RuntimeNandPath::ResolveNandRootPath() : g_root / "HostNAND";
        for (const char* path : NetplayFiles::kStart) if (fs::exists(nand / path)) plan.nandFiles[path] = Get(nand / path);
        Mark(1); const auto written = NetplayStart::WriteSession(plan); Mark(2);
        return written == NetplayStart::Written::kYes ? kOwn : written == NetplayStart::Written::kNoSpace ? kNoSpace : kNotWritten;
    }
    return kBad;
}

enum How { kWhole, kEndAt, kEndHalf, kFailAt, kFullFrom, kFullHalf };
struct Ran { int code = -1; bool ended = false; int steps = 0; std::string at; };  // steps: file operations in the traced part (at -1: only counted)
#if defined(__linux__)
const char* Name(long nr) {
    switch (nr) {
        case SYS_open: case SYS_openat: return "open"; case SYS_write: case SYS_pwrite64: case SYS_writev: return "write"; case SYS_sendfile: return "sendfile"; case SYS_copy_file_range: return "copy_file_range";
        case SYS_rename: case SYS_renameat: case SYS_renameat2: return "rename"; case SYS_unlink: case SYS_unlinkat: case SYS_rmdir: return "remove"; case SYS_mkdir: case SYS_mkdirat: return "mkdir";
        case SYS_fsync: case SYS_fdatasync: return "fsync"; case SYS_ftruncate: return "ftruncate"; case SYS_fchmod: return "fchmod"; default: return nullptr;
    }
}
Ran Run(const std::string& what, int n = 0, bool side = true, How how = kWhole, int at = 0) {
    std::fflush(stdout);
    const pid_t child = fork();
    const bool traced = how != kWhole || at != 0;
    if (child == 0) { if (traced) { ptrace(PTRACE_TRACEME, 0, 0, 0); raise(SIGSTOP); } _exit(Work(what, n, side)); }
    Ran r; int status = 0; bool on = false, leaving = false, half = false; long set = 0;
    waitpid(child, &status, 0);
    if (!traced) { if (WIFEXITED(status)) r.code = WEXITSTATUS(status); else std::printf("the run '%s' crashed\n", what.c_str()); return r; }
    ptrace(PTRACE_SETOPTIONS, child, 0, PTRACE_O_TRACESYSGOOD | PTRACE_O_EXITKILL);
    for (int signal = 0;;) {
        ptrace(PTRACE_SYSCALL, child, 0, signal); signal = 0;
        waitpid(child, &status, 0);
        if (WIFEXITED(status)) { r.code = WEXITSTATUS(status); return r; }
        if (WIFSIGNALED(status)) { if (!r.ended) std::printf("the run '%s' crashed, signal %d\n", what.c_str(), WTERMSIG(status)); return r; }
        if (WSTOPSIG(status) != (SIGTRAP | 0x80)) { signal = WSTOPSIG(status); continue; }
        user_regs_struct regs; ptrace(PTRACE_GETREGS, child, 0, &regs);
        if (leaving) {  // the way out of a system call
            leaving = false;
            if (set != 0) { regs.rax = static_cast<unsigned long>(set); set = 0; ptrace(PTRACE_SETREGS, child, 0, &regs); }
            if (half) { half = false; if (how == kEndHalf) { r.ended = true; kill(child, SIGKILL); } }
            continue;
        }
        leaving = true;
        const long nr = static_cast<long>(regs.orig_rax);
        if (nr == 9999) { on = regs.rdi == 1; continue; }
        const char* name = Name(nr);
        if (!on || name == nullptr) continue;
        const bool writes = !std::strcmp(name, "write") || !std::strcmp(name, "sendfile") || !std::strcmp(name, "copy_file_range");
        if (!std::strcmp(name, "write") && regs.rdi <= 2) continue;  // the log
        const long flags = nr == SYS_open ? static_cast<long>(regs.rsi) : static_cast<long>(regs.rdx);
        if (!std::strcmp(name, "open") && !(flags & (O_CREAT | O_TRUNC | O_WRONLY | O_RDWR))) continue;
        ++r.steps;
        const auto refuse = [&](long error) { regs.orig_rax = static_cast<unsigned long>(-1); set = -error; ptrace(PTRACE_SETREGS, child, 0, &regs); };
        const auto cut = [&] { auto& count = nr == SYS_sendfile ? regs.r10 : nr == SYS_copy_file_range ? regs.r8 : regs.rdx; count = std::min<unsigned long>(count, 81920) / 2; if (count == 0) count = 1; ptrace(PTRACE_SETREGS, child, 0, &regs); half = true; };
        if (r.steps == at) r.at = name;
        if (r.steps == at && how == kEndAt) { r.ended = true; kill(child, SIGKILL); continue; }
        if (r.steps == at && how == kEndHalf) { if (writes) cut(); else { r.ended = true; kill(child, SIGKILL); } continue; }
        if (r.steps == at && how == kFailAt) { refuse(EIO); continue; }
        if (how == kFullHalf && r.steps == at && writes) { cut(); continue; }
        if ((how == kFullFrom && r.steps >= at) || (how == kFullHalf && r.steps > at)) {
            const bool makes = !std::strcmp(name, "mkdir") || (!std::strcmp(name, "open") && (flags & O_CREAT));  // (a folder without room for one more name)
            if (writes || makes) refuse(ENOSPC);
        }
    }
}
#else
std::string g_self;
Ran Run(const std::string& what, int n = 0, bool side = true, How = kWhole, int = 0) {
    std::fflush(stdout); Ran r; const std::string folder = g_root.string(), number = std::to_string(n);
    r.code = static_cast<int>(_spawnl(_P_WAIT, g_self.c_str(), "coop_save_return", "run", folder.c_str(), what.c_str(), number.c_str(), side ? "1" : "0", nullptr)); return r;
}
#endif

// ---- the checks ----
int g_bad = 0, g_all = 0;
std::map<std::string, int> g_wrong;
std::string g_part;
void Ok(bool good, const std::string& what) { ++g_all; if (good) return; ++g_bad; if (++g_wrong[g_part] <= 3) std::printf("WRONG: %s: %s\n", g_part.c_str(), what.c_str()); }
fs::path Own() { return g_root / "NAND"; }
fs::path Session() { return g_root / "Netplay/SessionNAND"; }
bool Marked() { return fs::exists(Session() / ".host"); }
int Kept() { int n = 0; for (const auto& e : fs::directory_iterator(g_root / "Netplay")) n += e.path().filename().string().rfind("SessionKept", 0) == 0; return n; }
std::string Left() {  // what the save folder should not have
    std::string s;
    for (const fs::path& folder : {Own() / kShare, (Own() / kShare).parent_path()}) if (fs::exists(folder)) for (const auto& e : fs::directory_iterator(folder)) {
        const std::string name = e.path().filename().string();
        if (name != "save_h.bin" && name != "roster_h.bin" && name != "banner.bin" && name != "share") s += name + " ";
    }
    return s;
}
// A session is written and about to start; the player's own save is `own` (0: none yet).
void Fresh(int own, bool side) {
    std::error_code ec; for (const auto& e : fs::directory_iterator(g_root)) fs::remove_all(e.path(), ec);
    fs::create_directories(g_root / "Netplay");
    if (own != 0) GameSaves(Own(), own, side);
    if (const int code = Run("host").code; code != kOwn) { std::printf("the session can't be written (%d)\n", code); std::exit(2); }
}
constexpr Pair kOld{1, 1}, kNew{2, 2};
void Whole(const Pair& p, const std::string& when) { Ok(p.save >= 0 && p.side >= 0 && p.save == p.side, when + ": the player's own files are not both of one save: " + Text(p)); }
// A session that could not be written: nothing of it is there (but the last one's, when its save is still to come), and the next try
// is as good as the first: the session has the host's files as they are, and its save comes home.
void Again(const std::string& who, const std::string& what) {
    Ok(!fs::exists(g_root / "Netplay/session.txt") && !fs::exists(g_root / "Netplay/session.txt.coop"), what + ": session.txt is left"); Ok(!fs::exists(Session()) || Marked(), what + ": half a session is left");
    std::map<std::string, Bytes> want; for (const char* path : NetplayFiles::kStart) want[path] = Get((who == "host" ? Own() : g_root / "HostNAND") / path);
    const int code = Run(who).code; Ok(code == kOwn, what + ": the next try: " + std::to_string(code));
    for (const auto& [path, bytes] : want) Ok(Get(Session() / path) == bytes, what + ": the next try, " + path);
    const Pair before = In(Own()); Ok(Run("session", 8).code == kInSession, what + ": it doesn't start"); Ok(In(Own()) == (who == "host" ? Pair{8, 8} : before), what + ": then " + Text(In(Own())));
}
// The end of it: the app starts once more as usual, the session's save is there, whole, and nothing is left behind; and it stays so.
void Arrives(const Pair& want, const std::string& what) {
    Run("start"); Run("start");
    Ok(In(Own()) == want, what + ": in the end " + Text(In(Own())) + ", should be " + Text(want)); Ok(!Marked(), what + ": .host is still there"); Ok(Left().empty(), what + ": left behind: " + Left());
    Ok(Run("play", 7).code == kOwn && In(Own()) == Pair{7, 7}, what + ": the game doesn't save in the player's own folder");
    Run("start"); Ok(In(Own()) == Pair{7, 7}, what + ": the next start puts the old session over a newer save: " + Text(In(Own())));
}

int main(int argc, char** argv) {
    if (argc < 2) return 2;
#if !defined(__linux__)
    g_self = argv[0];
    if (argc > 5 && std::string(argv[1]) == "run") { g_root = argv[2]; return Work(argv[3], std::atoi(argv[4]), argv[5][0] == '1'); }
#endif
    g_root = fs::absolute(argv[1]) / "app"; fs::create_directories(g_root);
    const bool pairs = argc < 3 || std::atoi(argv[2]) == 0;

    g_part = "a session as it should be";
    Fresh(1, true); Ok(Run("session", 2).code == kInSession && In(Own()) == kNew && !Marked() && Left().empty(), "left: " + Text(In(Own())) + " " + Left()); Arrives(kNew, "left");
    Fresh(1, true); Run("closed", 2); Ok(In(Own()) == kOld && Marked(), "closed: the own save is untouched"); Arrives(kNew, "closed");
    Fresh(1, true); Run("session", 0); Ok(In(Own()) == kOld, "nothing saved in it"); Arrives(kOld, "nothing saved in it");
    Fresh(1, false); Run("session", 2, false); Ok(In(Own()) == Pair{2, 0}, "without extra characters: " + Text(In(Own())));
    Fresh(1, false); Run("session", 2, true); Arrives(kNew, "the first extra character in a session");
    Fresh(1, true); Run("closed", 2, false); fs::remove(Session() / kShare / "roster_h.bin"); Run("start"); Ok(In(Own()) == Pair{2, 1}, "a session without the file: the player's own characters stay");
    Fresh(0, true); Run("session", 2); Ok(fs::exists(Own() / NetplayFiles::kStart[2]), "a new install gets banner.bin, too"); Arrives(kNew, "a new install");

    g_part = "twice in a row";
    Fresh(1, true); for (int n = 2; n < 6; ++n) { Run(n % 2 ? "closed" : "session", n); if (n % 2) Run("start"); Ok(In(Own()) == Pair{n, n}, "session " + std::to_string(n) + ": " + Text(In(Own()))); Ok(Run("host").code == kOwn, "the next one starts"); }
    Fresh(1, true); Run("closed", 2); Ok(Run("host").code == kOwn && In(Own()) == kNew, "a new room right after a closed one: its save is home before the folder is emptied: " + Text(In(Own())));
    Fresh(1, true); Run("closed", 2); fs::create_directories(g_root / "HostNAND"); GameSaves(g_root / "HostNAND", 9, true);
    Ok(Run("guest").code == kOwn && In(Own()) == kNew, "the same as a guest: " + Text(In(Own()))); Run("session", 10); Ok(In(Own()) == kNew, "the guest's own save isn't touched by the host's"); Run("start"); Ok(In(Own()) == kNew, "nor at the next start");

    g_part = "the session's copy is damaged";
    for (const int size : {0, 1, 40000, 81919, -1}) {
        Fresh(1, true); Run("closed", 2);
        Bytes d = SaveOf(2); if (size < 0) std::fill(d.begin(), d.end(), uint8_t(0)); else d.resize(static_cast<size_t>(size));
        Put(Session() / kShare / "save_h.bin", d); Run("start"); const std::string what = size < 0 ? "all zeros" : std::to_string(size) + " bytes";
        Ok(In(Own()) == kOld, what + ": the own save must stay: " + Text(In(Own()))); Ok(!Marked() && Kept() == 1, what + ": put aside"); Arrives(kOld, what);
    }
    Fresh(1, true); Run("closed", 2); { Bytes d = Get(Session() / kShare / "roster_h.bin"); d.resize(12 + (2 + 9 + 4 + UtageRoster::kRecord) + 30); Put(Session() / kShare / "roster_h.bin", d); } Run("start");
    Ok(In(Own()).save == 2, "its extra characters' file is cut: the save comes home: " + Text(In(Own()))); { RosterSide::Entries e; Ok(RosterSide::Parse(Get(Own() / kShare / "roster_h.bin"), e) && e["azai/azai"] == Level(2), "... with those that can be read"); }

    g_part = "the player's own save is another one by now";
    for (const char* how : {"session", "closed"}) { Fresh(1, true); Run("closed", 2); GameSaves(Own(), 5, true); Run("start"); Ok(In(Own()) == Pair{5, 5}, std::string(how) + ": an imported save is overwritten: " + Text(In(Own()))); Ok(Kept() == 1, "the session's is kept aside"); Arrives({5, 5}, "imported"); }
#if defined(__linux__)
    if (argc > 2 && std::string(argv[2]) == "disk") {
        g_part = "a disk that is full"; int now = 0, later = 0;
        for (int blocks = 0; blocks < 60; ++blocks) for (const bool side : {true, false}) {
            Fill(0); fs::remove(g_root.parent_path() / "filler"); Fresh(1, side); setenv("FILL", std::to_string(blocks).c_str(), 1); Run("session", 2, side); unsetenv("FILL");
            const Pair want{2, side ? 2 : 0}, old{1, side ? 1 : 0}; const std::string what = std::to_string(blocks) + " blocks free" + (side ? "" : ", no extra character");
            Ok(In(Own()) == old || In(Own()) == want, what + ": " + Text(In(Own()))); const int code = Run("start").code;
            Ok(In(Own()) == old || In(Own()) == want, what + ", next start: " + Text(In(Own()))); ++(In(Own()) == want ? now : later);
            Ok(In(code == kOnSession ? Session() : Own()) == want, what + ": the player goes on from " + Text(In(code == kOnSession ? Session() : Own())));
            fs::remove(g_root.parent_path() / "filler"); Run("start"); Ok(In(Own()) == want && !Marked() && Left().empty(), what + ", room again: " + Text(In(Own())) + " " + Left());
        }
        g_part = "a disk that is full, a new session"; int no = 0;
        for (int blocks = 0; blocks < 200; blocks += 7) for (const char* who : {"host", "guest"}) {
            fs::remove(g_root.parent_path() / "filler"); Fresh(1, true); fs::remove(g_root / "Netplay/session.txt"); std::error_code ec; fs::remove_all(Session(), ec); GameSaves(g_root / "HostNAND", 9, true);
            Fill(blocks); const std::string what = std::string(who) + ", " + std::to_string(blocks) + " blocks free"; const int code = Run(who).code;
            Ok(code == (blocks * 4096 < (512 << 10) + 82500 ? kNoSpace : kOwn), what + ": " + std::to_string(code)); Ok(In(Own()) == kOld, what + ": " + Text(In(Own())));
            fs::remove(g_root.parent_path() / "filler"); if (code != kOwn) { ++no; Again(who, what); }
        }
        for (int blocks = 0; blocks < 40; ++blocks) {  // the last one's save is still to come
            fs::remove(g_root.parent_path() / "filler"); Fresh(1, true); Run("closed", 2);
            Fill(blocks); const std::string what = "still to come, " + std::to_string(blocks) + " blocks free"; const int code = Run("host").code;
            Ok(code == kNoSpace, what + ": " + std::to_string(code)); Ok(In(Own()) == (Marked() ? kOld : kNew), what + ": " + Text(In(Own())));
            fs::remove(g_root.parent_path() / "filler"); if (code != kOwn) { ++no; Again("host", what); }
        }
        std::printf("a new session with too little room: refused %d times\n", no);
        std::printf("a full disk: kept at once %d times, at the next start with room %d times\n%d checks, %d wrong\n", now, later, g_all, g_bad); return g_bad ? 1 : 0;
    }
    Fresh(1, true); Run("closed", 2); GameSaves(g_root / "NAND-B", 5, true); setenv("TEST_NAND", "NAND-B", 1); Run("start"); unsetenv("TEST_NAND");
    Ok(In(g_root / "NAND-B") == Pair{5, 5}, "the save of another game file is overwritten: " + Text(In(g_root / "NAND-B"))); Run("start"); Ok(In(Own()) == kNew, "the save comes home to its own game: " + Text(In(Own())));

    // ---- ended, refused, full, at every file operation ----
    std::set<std::string> kinds; int count = 0;
    struct Case { const char* name; int own; bool side; Pair before, after; };
    for (const Case& c : {Case{"with extra characters", 1, true, kOld, kNew}, Case{"without extra characters", 1, false, {1, 0}, {2, 0}}, Case{"on a new install", 0, true, {0, 0}, kNew}}) {
        const auto whole = [&](const std::string& when) { const Pair p = In(Own()); Ok(p == c.before || p == c.after, when + ": the player's own files are not both of one save: " + Text(p)); };
        const auto home = [&](const std::string& what) { Run("start"); Ok(In(Own()) == c.after, what + ": the session's save is lost: " + Text(In(Own())) + ", should be " + Text(c.after)); Ok(!Marked(), what + ": .host is still there"); Ok(Left().empty(), what + ": left behind: " + Left()); };
        for (const char* first : {"session", "start"}) {
            const bool leave = !std::strcmp(first, "session");
            const std::string part = std::string(c.name) + ", " + (leave ? "leaving the session" : "the start after it was closed");
            const auto begin = [&] { Fresh(c.own, c.side); if (!leave) Run("closed", 2, c.side); };
            const auto go = [&](How how, int at) { return Run(first, leave ? 2 : 0, c.side, how, at); };
            begin(); const int steps = go(kWhole, -1).steps; count += steps;
            std::printf("%s: %d file operations\n", part.c_str(), steps);
            g_part = part + ", closed";
            for (int at = 1; at <= steps; ++at) for (const How how : {kEndAt, kEndHalf}) {
                begin(); const Ran r = go(how, at); kinds.insert(r.at); const std::string what = std::string(how == kEndAt ? "before " : "in the middle of ") + r.at + " " + std::to_string(at);
                whole(what); home(what);
            }
            if (pairs) for (int at = 1; at <= steps; ++at) for (int again = 1;; ++again) {  // ... and closed again in the next start
                begin(); const Ran r = go(kEndAt, at); const Ran s = Run("start", 0, true, kEndHalf, again); if (!s.ended) break;
                const std::string what = "before " + r.at + " " + std::to_string(at) + ", then in " + s.at + " " + std::to_string(again); whole(what); home(what);
            }
            g_part = part + ", one operation fails";
            for (int at = 1; at <= steps; ++at) { begin(); const std::string what = go(kFailAt, at).at + " " + std::to_string(at); whole(what); home(what); }
            g_part = part + ", storage full";
            for (int at = 1; at <= steps; ++at) for (const How how : {kFullFrom, kFullHalf}) {
                begin(); const std::string what = go(how, at).at + " " + std::to_string(at) + (how == kFullHalf ? " (half)" : ""); whole(what);
                const int code = Run("start", 0, true, kFullFrom, 1).code; whole(what + ", the next start, still full");
                const Pair seen = In(code == kOnSession ? Session() : Own()); Ok(seen == c.after, what + ", still full: the player goes on from " + Text(seen));
                Ok(Run("play", 6, c.side).code >= 0, what); Run("start"); Ok(In(Own()) == Pair{6, c.side ? 6 : 0}, what + ", room again, played on: " + Text(In(Own())) + ", should be 6"); Ok(!Marked() && Left().empty(), what + ": left behind: " + Left());
            }
        }
        // the session's own start: the player's save is not touched by it, wherever it is closed
        g_part = std::string(c.name) + ", closed while the session starts";
        Fresh(c.own, c.side); const int steps = Run("enter", 0, true, kWhole, -1).steps;
        for (int at = 1; at <= steps; ++at) { Fresh(c.own, c.side); Run("enter", 0, true, kEndHalf, at); Run("start"); Run("start"); Ok(In(Own()) == c.before || c.own == 0, std::to_string(at) + ": " + Text(In(Own()))); }
        g_part = std::string(c.name) + ", the next session is written while the last one's save is still to come";
        Fresh(c.own, c.side); Run("closed", 2, c.side); const int writes = Run("host", 0, true, kWhole, -1).steps;
        for (int at = 1; at <= writes; ++at) for (const How how : {kEndHalf, kFullFrom, kFailAt}) {
            Fresh(c.own, c.side); Run("closed", 2, c.side); const Ran r = Run("host", 0, true, how, at); const std::string what = r.at + " " + std::to_string(at) + (how == kEndHalf ? " closed" : how == kFullFrom ? " full" : " fails"); whole(what);
            Ok(r.code != kNoSpace || how == kFullFrom, what + ": says that the storage is full"); if (how == kFullFrom && r.code != kOwn && !Marked()) Ok(r.code == kNoSpace, what + ": doesn't say that the storage is full");  // (still to come: the disk says so itself, see "a disk that is full")
            if (r.code == kNotWritten || r.code == kNoSpace) { Again("host", what); continue; }
            fs::remove(g_root / "Netplay/session.txt"); home(what);
        }
        for (const char* who : {"host", "guest"}) {
            g_part = std::string(c.name) + ", the session can't be written, " + who;
            const auto begin = [&] { std::error_code ec; for (const auto& e : fs::directory_iterator(g_root)) fs::remove_all(e.path(), ec); fs::create_directories(g_root / "Netplay"); if (c.own != 0) GameSaves(Own(), c.own, c.side); GameSaves(g_root / "HostNAND", 9, true); };
            begin(); const int all = Run(who, 0, true, kWhole, -1).steps; count += all; std::printf("%s: %d file operations\n", g_part.c_str(), all);
            for (int at = 1; at <= all; ++at) for (const How how : {kFailAt, kFullFrom, kFullHalf}) {
                begin(); const Ran r = Run(who, 0, true, how, at); const std::string what = r.at + " " + std::to_string(at) + (how == kFailAt ? " fails" : " full"); Ok(In(Own()) == c.before, what + ": the own save is " + Text(In(Own())));
                if (r.code != kOwn) { Ok(r.code == (how == kFailAt ? kNotWritten : kNoSpace), what + ": the wrong reason: " + std::to_string(r.code)); Again(who, what); }
                else { Run("start"); Ok(In(Own()) == c.before, what + ": written, not started: " + Text(In(Own()))); }
            }
        }
    }
    std::printf("kinds of file operations met:"); for (const std::string& k : kinds) std::printf(" %s", k.c_str()); std::printf("\n");
#endif
    for (const auto& [part, n] : g_wrong) std::printf("  %5d wrong: %s\n", n, part.c_str());
    std::printf("%d checks, %d wrong\n", g_all, g_bad);
    return g_bad ? 1 : 0;
}
