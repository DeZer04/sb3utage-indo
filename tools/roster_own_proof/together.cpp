// Proof on this PC, without the game: the extra characters' side file and the game's save take their places together
// (runtime/include/roster_side.h and what utage_roster.cpp does around the save's rename), with the app closed at every step.
//   python gen.py <worktree>; clang++ -std=gnu++20 -O2 -I. -I<worktree>/runtime/include together.cpp -o together
//   ./together <empty folder> [rounds] [a real roster_h.bin of an older version]      exit code 1 when anything is wrong
#include <atomic>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <random>
#include <string>
#include <thread>
#include <tuple>
#ifdef _WIN32
#define NOMINMAX
#include <windows.h>
#endif
#include "roster_side.h"
namespace fs = std::filesystem;
std::vector<std::string> g_log;
void LogF(const char* f, ...) { char b[2048]; va_list a; va_start(a, f); std::vsnprintf(b, sizeof b, f, a); va_end(a); if (g_log.size() < 200) g_log.push_back(b); }
#define RT_LOGF(tag, ...) LogF(__VA_ARGS__)
// ---- what the tested source needs of utage_roster.cpp ----
struct Character { std::string key; };
std::vector<Character> g_chars{{"azai-local/azai"}, {"hanbei/hanbei"}};
RosterSide::Entries g_side;
bool g_sideLoaded = false, g_sideUnsaved = false;
uint32_t g_frameNo = 0;
constexpr const char* kSideFile = "share/roster_h.bin";
fs::path g_share;
fs::path SidePath() { return g_share / "roster_h.bin"; }
bool g_noSpace = false;
bool EnvOn(const char*) { return false; }
int UtageRosterRepairSave(const fs::path& share);
size_t g_recordBytes = 0;  // 0: the entries of the first tests are numbers
size_t RecordBytes() { return g_recordBytes; }
size_t BitCount() { return 0; }
bool g_session = false;
namespace NetplaySession { bool Active() { return g_session; } }
std::vector<fs::path> g_folders;
std::atomic<int> g_notice{0};
bool g_noticeRepaired = false;
std::vector<fs::path> SaveStateFoldersKept() { return g_folders; }
RosterSide::Found MendSide(const fs::path& file, RosterSide::Entries& side, int tries);
namespace UtageRoster { using ::RecordBytes; using ::BitCount; using ::MendSide; }
#include "pieces_side.inc"

struct Closed { int step; };
int g_dieAt = 0;
void Step(int step) { if (step == g_dieAt) throw Closed{step}; }
int g_bad = 0, g_all = 0;
void Ok(bool good, const std::string& what) { ++g_all; if (!good && ++g_bad <= 40) std::printf("WRONG: %s\n", what.c_str()); }

constexpr size_t kSaveSize = 81920;
std::vector<uint8_t> SaveOf(uint32_t n) { std::vector<uint8_t> d(kSaveSize); for (size_t i = 0; i < d.size(); ++i) d[i] = static_cast<uint8_t>((n >> (i % 4 * 8)) + i * 7); return d; }
void Put(const fs::path& p, const std::vector<uint8_t>& d) { fs::create_directories(p.parent_path()); std::ofstream(p, std::ios::binary | std::ios::trunc).write(reinterpret_cast<const char*>(d.data()), static_cast<std::streamsize>(d.size())); }
std::vector<uint8_t> Num(uint32_t n) { return {uint8_t(n >> 24), uint8_t(n >> 16), uint8_t(n >> 8), uint8_t(n)}; }
long SaveIn() { const auto d = RosterSide::FileBytes(g_share / "save_h.bin"); if (d.empty()) return -1; for (long n = 0; n < 4096; ++n) { if (d[0] == uint8_t(n) && d == SaveOf(static_cast<uint32_t>(n))) return n; } return -2; }
long SideOf(const RosterSide::Entries& e) { const auto i = e.find("azai/azai"); return i == e.end() || i->second.size() < 4 ? -1 : long(i->second[0]) << 24 | long(i->second[1]) << 16 | long(i->second[2]) << 8 | i->second[3]; }
long SideIn() { RosterSide::Entries e; const auto d = RosterSide::FileBytes(SidePath()); if (d.empty()) return -1; return RosterSide::Parse(d, e) ? SideOf(e) : -2; }
std::string Files() { std::string s; for (const auto& f : fs::directory_iterator(g_share)) s += f.path().filename().string() + " "; return s; }
void Clean() { std::error_code ec; fs::remove_all(g_share.parent_path(), ec); fs::create_directories(g_share); fs::create_directories(g_share.parent_path() / "tmp"); }
void Start() {  // a new run of the app: its memory is empty; the start looks at the folder, later the roster reads its file
    g_side.clear(); g_sidePending.reset(); g_sideUnsaved = g_sideLoaded = g_sideUnread = false;
    UtageRosterRepairSave(g_share);
    LoadSide();
}
// What the game does at a save (0x807EE4DC): its file whole in /tmp, then the rename of nand_isfs.cpp. What it gets back.
bool GameSaves(uint32_t n, bool side) {
    if (side) { g_side["azai/azai"] = Num(n); SideAtSave(); }
    const fs::path temp = g_share.parent_path() / "tmp" / "save_h.bin", place = g_share / "save_h.bin";
    Put(temp, SaveOf(n));
    std::error_code ec;
    bool renamed = false;
    if (UtageRosterSaveFileReady(temp, place)) { fs::rename(temp, place, ec); renamed = !ec; }
    UtageRosterSaveFileDone(place, renamed);
    return renamed;
}

// ---- 4. a side file that is there but can't be used as it is ----
std::vector<uint8_t> Person(uint32_t level, uint32_t exp) { std::vector<uint8_t> r(g_recordBytes, 0x5A); for (size_t i = 0; i < 4; ++i) { r[4 + i] = uint8_t(level >> (24 - 8 * i)); r[8 + i] = uint8_t(exp >> (24 - 8 * i)); } return r; }
uint32_t ExpOf(const RosterSide::Entries& e, const char* who) { const auto i = e.find(who); return i == e.end() ? 0u : static_cast<uint32_t>(RosterSide::Progress(i->second)); }
int Aside(const char* what, const std::vector<uint8_t>* same = nullptr) { int n = 0; for (const auto& f : fs::directory_iterator(g_share)) n += f.path().filename().string().find(std::string("roster_h_") + what + "_2") == 0 && (same == nullptr || RosterSide::FileBytes(f.path()) == *same); return n; }
bool GoodNow() { RosterSide::Entries e; std::vector<uint8_t> d; return RosterSide::Look(SidePath(), g_recordBytes, e, d) == RosterSide::Found::kGood; }
bool PersonSaves(uint32_t n, uint32_t exp) {  // the game saves, Azai in play with this experience
    if (!g_sideUnread) g_side["azai/azai"] = Person(9, exp);
    SideAtSave();
    const fs::path temp = g_share.parent_path() / "tmp" / "save_h.bin", place = g_share / "save_h.bin";
    Put(temp, SaveOf(n)); std::error_code ec; bool renamed = false;
    if (UtageRosterSaveFileReady(temp, place)) { fs::rename(temp, place, ec); renamed = !ec; }
    UtageRosterSaveFileDone(place, renamed);
    return renamed;
}
void CannotBeUsed() {
    g_recordBytes = 200;
    const char* people[] = {"azai/azai", "hanbei/hanbei", "katsuie/katsuie"};
    RosterSide::Entries now, before, older;
    for (int k = 0; k < 3; ++k) { now[people[k]] = Person(9, 900 + k); before[people[k]] = Person(5, 500 + k); older[people[k]] = Person(3, 300 + k); }
    before.erase("katsuie/katsuie");
    for (const char* mark : {"#equip", "#costume"}) for (const char* p : people) now[std::string(p) + mark] = {1};
    RosterSide::Mirror(now, {"azai-local/azai", "hanbei-local/hanbei"}); now["last#pick"] = {1, 2, 3}; now["quest#4"] = std::vector<uint8_t>(60, 7);
    const std::vector<uint8_t> whole = RosterSide::Whole(now);
    g_folders = {g_share.parent_path() / "states" / "1"};
    const auto put = [&](const std::vector<uint8_t>& d, bool copies) {
        Clean(); fs::remove_all(g_folders[0]); Put(SidePath(), d); Put(g_share / "save_h.bin", SaveOf(5));
        if (!copies) return;
        Put(g_folders[0] / "share" / "roster_h.bin", RosterSide::Whole(older)); Put(g_share / "roster_h_before_pair.bin", RosterSide::Whole(before));
        Put(g_share / "roster_h_before_state.bin", std::vector<uint8_t>(whole.begin(), whole.end() - 9));  // (a damaged copy is none)
        fs::last_write_time(g_folders[0] / "share" / "roster_h.bin", fs::file_time_type::clock::now() - std::chrono::hours(5));
    };
    const size_t sumsAt = whole.size() - 16 - 4 * now.size();
    // cut off at every length, with older copies and without; the counter-test: the rule before 2026-12-25 on the same files
    int oldLost = 0, lengths = 0;
    for (size_t n = 0; n < whole.size(); ++n) for (bool copies : {true, false}) {
        const std::vector<uint8_t> cut(whole.begin(), whole.begin() + static_cast<long>(n));
        if (n == sumsAt) continue;  // (every entry whole, without the sums: as an older app writes it, below)
        RosterSide::Entries left; RosterSide::Parse(cut, left); RosterSide::Join(left);
        put(cut, copies); Start();
        const std::string at = "cut at " + std::to_string(n) + (copies ? ", copies there" : ", no copy");
        bool right = true, lost = false;
        for (int k = 0; k < 3; ++k) {
            const uint32_t want = left.count(people[k]) ? 900u + k : !copies ? 0u : k == 2 ? 300u + k : 500u + k;
            right = right && ExpOf(g_side, people[k]) == want && (want == 0 || g_side.count(std::string(people[k]) + "#equip") == 1);
            lost = lost || left.count(people[k]) == 0;
        }
        Ok(right, at + ": each has the newest that is left of him");
        Ok(Aside("damaged", &cut) == 1 && Aside("damaged") == 1 && GoodNow() && !g_sideUnread, at + ": kept, and put right: " + Files());
        const auto mended = RosterSide::FileBytes(SidePath()); const bool told = std::exchange(g_noticeRepaired, false); Start(); Ok(told && !g_noticeRepaired, at + ": the player is told once");
        Ok(Aside("damaged") == 1 && RosterSide::FileBytes(SidePath()) == mended, at + ": the next start finds a good one");
        Ok(PersonSaves(6, 990) && ExpOf(g_side, "azai/azai") == 990 && Aside("damaged", &cut) == 1, at + ": saves go through, the damaged one stays");
        if (copies) { ++lengths; put(cut, true); g_side.clear(); RosterSide::Parse(RosterSide::FileBytes(SidePath()), g_side); g_sideUnread = false;  // as it was
            PersonSaves(6, 990); RosterSide::Entries e; RosterSide::Parse(RosterSide::FileBytes(SidePath()), e);
            oldLost += lost && Aside("damaged") == 0 && (e.count("hanbei/hanbei") == 0 || e.count("katsuie/katsuie") == 0); }
    }
    std::printf("cut at each of %d lengths; counter-test: the rule before lost a character for good at %d of them\n", lengths, oldLost);
    Ok(oldLost > lengths / 2, "the counter-test sees the old fault");
    // blocks of zeros (a phone that went off) and one byte changed: everybody has his record as it was, or a copy's as it was; never one
    // with a hole. Where the sums are gone as well only that nobody is gone or without a level.
    const auto intact = [&](size_t from, size_t to) {
        bool right = (GoodNow() || Aside("newer") == 1) && !g_sideUnread; int fromCopy = 0;
        for (int k = 0; k < 3; ++k) {
            const auto i = g_side.find(people[k]); if (i == g_side.end()) return -1;
            const auto& copy = k == 2 ? older[people[k]] : before[people[k]]; const uint64_t level = RosterSide::Progress(i->second) >> 32;
            right = right && (i->second == now[people[k]] || i->second == copy || (to > sumsAt && from < sumsAt && (level == 9 || level == (k == 2 ? 3u : 5u)))); fromCopy += i->second == copy;
        }
        return right ? fromCopy : -1;
    };
    int unseen = 0, taken = 0, places = 0;
    for (size_t at = 0; at < whole.size(); at += at < sumsAt ? 3 : 1, ++places) {
        std::vector<uint8_t> d = whole; d[at] ^= 0x10; put(d, true); Start(); const int n = intact(at, at + 1); taken += std::max(n, 0);
        const bool own = at >= sumsAt + 8 && at < whole.size() - 8;  // in the entries' own sums, while the last one says that all are right
        Ok(own ? n == 0 && Aside("damaged") == 0 : n >= 0 && Aside("damaged", &d) + Aside("newer", &d) == 1, "one byte changed at " + std::to_string(at) + ": " + Files());
        if (at < sumsAt) { d.resize(sumsAt); put(d, true); Start(); unseen += Aside("damaged") + Aside("newer") == 0; }  // the counter-test: the same without sums
    }
    std::printf("one byte changed at %d places of %zu: %d records out of a copy; counter-test: without the sums %d go unnoticed\n", places, whole.size(), taken, unseen);
    Ok(unseen > 100, "the counter-test of the sums");
    for (size_t size : {16u, 64u, 512u, 4096u}) for (size_t at = 0; at < whole.size(); at += size / 4 + 1) {
        std::vector<uint8_t> d = whole; std::fill(d.begin() + long(at), d.begin() + long(std::min(d.size(), at + size)), uint8_t(0)); if (d == whole) continue;
        put(d, true); Start(); Ok(intact(at, at + size) >= 0, std::to_string(size) + " zeros at " + std::to_string(at));
    }
    // something else in it, bytes behind the end, an entry of another size, level 0
    std::vector<uint8_t> none(40, 0x55), more = whole, odd, zero; more.push_back(1);
    { auto e = now; e["hanbei/hanbei"].pop_back(); odd = RosterSide::Whole(e); e = now; e["hanbei/hanbei"] = std::vector<uint8_t>(g_recordBytes, 0); e["hanbei-local/hanbei"] = e["hanbei/hanbei"]; zero = RosterSide::Whole(e); }
    std::vector<uint8_t> empty;
    for (const auto& [d, what, hanbei] : {std::tuple{&none, "something else", 501u}, std::tuple{&more, "a byte too much", 901u}, std::tuple{&odd, "one twin too short", 901u}, std::tuple{&zero, "his records all zero", 501u}, std::tuple{&empty, "zero bytes", 501u}}) {
        put(*d, true); Start(); Ok(ExpOf(g_side, "hanbei/hanbei") == hanbei && Aside("damaged", d) == 1 && GoodNow(), std::string(what) + ": his experience " + std::to_string(ExpOf(g_side, "hanbei/hanbei")));
    }
    // several in one second: none is written over
    put(none, false); Start(); Put(SidePath(), more); Start(); Put(SidePath(), odd); Start(); Ok(Aside("damaged") == 3 && Aside("damaged", &none) == 1 && Aside("damaged", &more) == 1, "three of them: " + Files());
    // an app before the sums: its file is good, and gets them with the next save; one of now read by that app's rule (by the count)
    std::vector<uint8_t> old(whole.begin(), whole.begin() + long(sumsAt)); put(old, true); Start();
    Ok(Aside("damaged") == 0 && ExpOf(g_side, "azai/azai") == 900 && RosterSide::FileBytes(SidePath()) == old && PersonSaves(6, 990) && RosterSide::FileBytes(SidePath()).size() > old.size() && GoodNow(), "a file without sums: " + Files());
    // a newer app's: it stays until a save, a copy of it for good
    std::vector<uint8_t> newer = whole; newer[7] = 2; put(newer, true); Start();
    Ok(RosterSide::FileBytes(SidePath()) == newer && Aside("newer", &newer) == 1 && ExpOf(g_side, "azai/azai") == 500, "a newer app's: untouched, a copy made, " + Files());
    Start(); Start(); Ok(Aside("newer") == 1, "one copy, however often it is read");
    Ok(PersonSaves(6, 990) && GoodNow() && Aside("newer", &newer) == 1, "then a save");
    // no copy can be made (storage full): nothing is written over it, no save with him in play, one without him goes through
    for (const auto* d : {&none, &newer}) {
        put(*d, true); RosterSide::g_testNoAside = true; Start(); Ok(g_sideUnread && RosterSide::FileBytes(SidePath()) == *d, "not kept: not touched");
        Ok(!PersonSaves(6, 990) && SaveIn() == 5 && RosterSide::FileBytes(SidePath()) == *d, "no save with him"); g_sideUnsaved = false; g_sidePending.reset();
        Ok(GameSaves(7, false) && SaveIn() == 7 && RosterSide::FileBytes(SidePath()) == *d, "one without him"); WriteSide(); Ok(RosterSide::FileBytes(SidePath()) == *d, "nor by any other way");
        RosterSide::g_testNoAside = false; LoadSide(1); Ok(!g_sideUnread && PersonSaves(8, 990) && SaveIn() == 8, "and again when it can");
    }
#ifdef _WIN32
    // really held by another program: for a moment, and for longer
    const auto hold = [] { return CreateFileW(SidePath().c_str(), GENERIC_READ, 0, nullptr, OPEN_EXISTING, 0, nullptr); };
    put(whole, true); HANDLE h = hold(); Ok(h != INVALID_HANDLE_VALUE, "held");
    std::thread soon([&] { std::this_thread::sleep_for(std::chrono::milliseconds(70)); CloseHandle(h); }); Start(); soon.join();
    Ok(!g_sideUnread && ExpOf(g_side, "azai/azai") == 900 && Aside("damaged") == 0, "held for a moment: read");
    h = hold(); Start(); Ok(g_sideUnread && g_side.empty(), "held: not read");
    Ok(!PersonSaves(6, 990) && SaveIn() == 5, "no save with him in play"); CloseHandle(h);
    Ok(RosterSide::FileBytes(SidePath()) == whole, "the file is as it was"); g_sidePending.reset(); g_sideUnsaved = false; LoadSide(1);
    Ok(!g_sideUnread && ExpOf(g_side, "azai/azai") == 900 && PersonSaves(6, 990) && ExpOf(g_side, "hanbei/hanbei") == 901, "read again, saved, nobody lost anything");
#endif
    // a co-op session's file over the host's own
    const fs::path played = g_share.parent_path() / "tmp" / "roster_h.bin"; auto further = now; further["azai/azai"] = Person(10, 950); auto less = now; less["azai/azai"] = Person(1, 0);
    put(whole, false); Put(played, RosterSide::Whole(further)); Ok(UtageRosterMayReplace(SidePath(), played) && Aside("before_coop") == 0, "the session's is further: nothing to keep");
    Put(played, RosterSide::Whole(less)); Ok(UtageRosterMayReplace(SidePath(), played) && Aside("before_coop", &whole) == 1, "the session's has less: the own one is kept");
    put(whole, false); RosterSide::g_testNoAside = true; Ok(!UtageRosterMayReplace(SidePath(), played), "it can't be kept: no"); RosterSide::g_testNoAside = false;
    fs::remove(SidePath()); fs::create_directories(SidePath()); Ok(!UtageRosterMayReplace(SidePath(), played), "it can't be read: no"); fs::remove(SidePath()); Ok(UtageRosterMayReplace(SidePath(), played), "none there: yes");
    // the first look at the folder (netplay_start.cpp) puts it right too, before co-op or a backup reads it
    put(std::vector<uint8_t>(whole.begin(), whole.end() - 40), true); UtageRosterMendSave(g_share); Ok(GoodNow() && Aside("damaged") == 1, "the first look");
    g_session = true; put(none, true); Start(); Ok(ExpOf(g_side, "azai/azai") == 0 && Aside("damaged") == 1, "in a co-op session no copy of one device is used"); g_session = false;
    g_folders.clear(); g_recordBytes = 0;
}

int main(int argc, char** argv) {
    if (argc < 2) return 2;
    g_share = fs::path(argv[1]) / "together" / "share";
    const int rounds = argc > 2 ? std::atoi(argv[2]) : 2000;
    RosterSide::g_atStep = Step;
    const char* kWhere[] = {"", "before the first write", "side file half written", "side file whole, save not in place", "save in place, side file not", "both in place", "repair, before it moves a file", "repair, after it"};
    // 1. no extra character: nothing of ours is written or read
    Clean(); Start();
    for (uint32_t n = 1; n <= 3; ++n) { Ok(GameSaves(n, false), "a save without extra characters"); Ok(SaveIn() == long(n) && Files() == "save_h.bin ", "only the game's file is there: " + Files()); }
    Ok(g_log.empty(), "no line in the log");
    // ... and with an entry in the side file, but nothing new to say about it: the same
    Clean(); Put(SidePath(), RosterSide::Whole({{"azai/azai", Num(7)}})); Put(g_share / "save_h.bin", SaveOf(7)); Start();
    { const auto was = RosterSide::FileBytes(SidePath()); const auto time = fs::last_write_time(SidePath());
      Ok(GameSaves(8, false) && SaveIn() == 8 && RosterSide::FileBytes(SidePath()) == was && fs::last_write_time(SidePath()) == time, "a save that says nothing of him leaves his file alone"); }
    // 2. closed at every step, the repair closed as well (twice, at both of its places)
    for (int first : {0, 1}) for (int at = 1; at <= 5; ++at) for (int again : {0, 6, 7}) for (int third : {0, 6, 7}) {
        Clean();
        if (first) { Start(); Ok(GameSaves(1, true) && SaveIn() == 1 && SideIn() == 1, "a save goes through"); }  // else: the very first save
        Start();
        g_dieAt = at;
        try { GameSaves(2, true); Ok(false, "the app should have ended"); } catch (const Closed&) {}
        for (int k : {again, third}) { g_dieAt = k; try { Start(); } catch (const Closed&) {} }
        g_dieAt = 0;
        Start();
        const long save = SaveIn(), side = SideIn(), old = first ? 1 : -1, want = at >= 4 ? 2 : old;
        const std::string what = std::string("closed ") + kWhere[at] + (again ? std::string(", then in the ") + kWhere[again] : "") + (third ? std::string(", then in the ") + kWhere[third] : "") + (first ? "" : " (first save ever)");
        Ok(save == want && side == want && SideOf(g_side) == want, what + ": save " + std::to_string(save) + ", side file " + std::to_string(side) + ", in memory " + std::to_string(SideOf(g_side)));
        Ok(Files().find(".new") == std::string::npos, what + ": left over: " + Files());
        Ok(GameSaves(3, true) && SaveIn() == 3 && SideIn() == 3, what + ": the next save goes through");
        Start(); Ok(SideOf(g_side) == 3, what + ": and is read");
    }
    // any order of saves, closings, failures, loads and waits: the two on the disk are always of one save
    std::mt19937 rnd(20261225);
    Clean(); Start();
    long now = -1;
    for (int i = 0; i < rounds; ++i) {
        const uint32_t n = static_cast<uint32_t>(i % 4000) + 1;
        const int what = static_cast<int>(rnd() % 10);
        g_dieAt = what < 5 ? what + 1 : 0;
        const fs::path fresh = g_share / RosterSide::kNewName;
        const bool full = what == 5;
        if (full) fs::create_directories(fresh / "x");  // the side file can't be written
        bool closed = false, through = false;
        try { if (what == 6) { g_side["azai/azai"] = Num(n); SideAtSave(); g_frameNo += 1801; SidePendingFrame(); Ok(g_sideUnsaved, "the wait is over, not saved yet"); }  // the game's own file never came
              else through = GameSaves(n, true); } catch (const Closed& c) { closed = true; through = c.step >= 4; }
        g_dieAt = 0;
        if (full) { Ok(!through && g_sideUnsaved, "refused"); std::error_code ec; fs::remove_all(fresh, ec); }
        if (through) now = n;
        if (closed) { const int k = static_cast<int>(rnd() % 3); g_dieAt = k ? 5 + k : 0; try { Start(); } catch (const Closed&) {} g_dieAt = 0; Start(); }
        else if (rnd() % 4 == 0) LoadSide();  // the game loads its save
        Ok(SaveIn() == now && SideIn() == now, "round " + std::to_string(i) + " (" + std::to_string(what) + "): save " + std::to_string(SaveIn()) + ", side file " + std::to_string(SideIn()) + ", should be " + std::to_string(now));
        if (closed) Ok(SideOf(g_side) == now, "in memory after the start");
        Ok(Files().find(".new") == std::string::npos, "left over: " + Files());
    }
    // the right one can't take its place (its name is held): it is read under the other name, and no save writes over it
    Clean(); Start(); GameSaves(1, true); g_dieAt = 4; try { GameSaves(2, true); } catch (const Closed&) {} g_dieAt = 0;
    fs::remove(SidePath()); fs::create_directories(SidePath() / "x");
    Start();
    Ok(SideOf(g_side) == 2 && fs::exists(g_share / RosterSide::kNewName), "read from the .new");
    Ok(!GameSaves(3, true) && SaveIn() == 2, "no save while it can't move");
    fs::remove_all(SidePath()); Start();
    Ok(SideIn() == 2 && SaveIn() == 2 && GameSaves(4, true) && SideIn() == 4, "and it moves when it can");
    // a refused save is taken along by the next one
    Clean(); Start(); GameSaves(1, true); fs::create_directories(g_share / RosterSide::kNewName / "x");
    Ok(!GameSaves(2, true) && SaveIn() == 1 && SideIn() == 1 && g_sideUnsaved, "full storage: the old pair stays, the game gets its error");
    fs::remove_all(g_share / RosterSide::kNewName); g_side["azai/azai"] = Num(2); if (g_sideUnsaved) SideAtSave();
    Ok(GameSaves(3, false) && SaveIn() == 3 && SideIn() == 2, "the next save takes it along");
    // refused, and the game tries only its file again (its error page): never alone, and both when there is space
    Clean(); Start(); GameSaves(1, true); fs::create_directories(g_share / RosterSide::kNewName / "x");
    {   const fs::path temp = g_share.parent_path() / "tmp" / "save_h.bin", place = g_share / "save_h.bin"; g_side["azai/azai"] = Num(2); SideAtSave(); Put(temp, SaveOf(2));
        for (int again = 0; again < 3; ++again) { Ok(!UtageRosterSaveFileReady(temp, place) && SaveIn() == 1, "tried again while the storage is full: refused again"); UtageRosterSaveFileDone(place, false); g_frameNo += 2000; SidePendingFrame(); }
        fs::remove_all(g_share / RosterSide::kNewName); const bool goes = UtageRosterSaveFileReady(temp, place); if (goes) fs::rename(temp, place); UtageRosterSaveFileDone(place, goes);
        Ok(goes && SaveIn() == 2 && SideIn() == 2, "tried again with space: both"); }
    // a .new of another save (an older app played on, a save was imported): never taken
    Clean(); Start(); GameSaves(1, true); g_dieAt = 4; try { GameSaves(2, true); } catch (const Closed&) {} g_dieAt = 0;
    Put(g_share / "save_h.bin", SaveOf(9)); Start();
    Ok(SaveIn() == 9 && SideOf(g_side) == 1 && Files().find(".new") == std::string::npos, "a leftover of another save is dropped");
    // 3. a side file of an older version: every entry as it was; written again it differs only by the mark
    if (argc > 3) {
        Clean(); const auto old = RosterSide::FileBytes(argv[3]); Put(SidePath(), old); Put(g_share / "save_h.bin", SaveOf(5));
        RosterSide::Entries before; Ok(RosterSide::Parse(old, before) && !before.empty() && before.count(RosterSide::kSaveMark) == 0, "an older version's file");
        Start(); g_chars.clear(); SideAtSave(); Ok(GameSaves(6, false), "saved");
        RosterSide::Entries after; Ok(RosterSide::Parse(RosterSide::FileBytes(SidePath()), after), "read again");
        size_t same = 0; for (const auto& [k, v] : before) { const auto i = after.find(k); if (i != after.end() && i->second == v) ++same; }
        Ok(same == before.size() && after.count(RosterSide::kSaveMark) == 1, "every entry of the older version is kept");
        std::printf("older file: %zu entries, all kept: %zu; now %zu (the released names' twins, and the mark)\n", before.size(), same, after.size());
    }
    CannotBeUsed();
    std::printf("%d checks, %d wrong\n", g_all, g_bad);
    return g_bad ? 1 : 0;
}
