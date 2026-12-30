// Proof of the three general things of 28 Dec 2026 without the game: the whole of utage_roster.cpp, as it is, on the emulated memory of bounds.cpp.
//   ./limits <main.dol> <file list> [moveset.toml ..]     (list: a character's files below its folder, one a line; sh bounds.sh <worktree> limits)
// 1. Short folder names (ShortDirs): tables made by dvd_contract.h, as dvd.cpp makes them, for ids of every length. Without a path that is too
//    long the table stays byte for byte; with one only letters of folder names change. Every file is then looked for by the game's own code
//    (0x8058FC70, interpret.inc) under the name we give it: the right one, 64 letters at most; every other file as before. A loaded
//    state with the old table becomes the same table. For a room the number is made of the table as 1.0.9 has it, and in a session with
//    a 1.0.9 the table stays as it is and every file is found there too. BASARA_ROSTER_SHORT_DIRS=0 leaves the long names, and the test has to notice.
// 2. The companions' voices (HisVoice): 0, 1, 5 and 16 as in 1.0.9 for every number but 54 (Date's three men); with a partner on 1.0.9 everybody is.
// 4. A saved battle and the disc's files (OtherGameFiles of savestate.cpp, as it is): entries that an extra character has changed with each
//    other (SwapEntries) and long folder names are the same files; another size, name or folder is not.
// 3. The limits: what is kept and what the log says of the rest; the saved state's shape is 1.0.9's, eight modes come back from a state.
#define main bounds_main
#include "bounds.cpp"
#undef main
#include "interpret.inc"
#include "hle/dvd_contract.h"

int g_bad = 0; uint64_t g_checks = 0;
void Check(bool ok, const std::string& what) { ++g_checks; if (!ok && ++g_bad <= 40) { std::printf("FAIL: %s\n", what.c_str()); std::fflush(stdout); } }
constexpr uint32_t kTable = 0x81000000u;
using Files = std::vector<std::string>;
std::vector<uint8_t> Table(const Files& files) {
    std::vector<DvdFstContract::RegisteredFile> r;
    uint32_t place = 0x1000u;
    for (const std::string& f : files) { r.push_back({{}, "/" + f, 100u + uint32_t(r.size()), place}); place += 0x100u; }
    return DvdFstContract::BuildImage(r).bytes;
}
void Put(const std::vector<uint8_t>& t) {
    std::copy(t.begin(), t.end(), g_low.begin() + (kTable - kLow));
    PutLow(0x80000038u, kTable); PutLow(0x8000003Cu, uint32_t(t.size()));
    g_reads = 0;
}
std::vector<uint8_t> Now(size_t n) { return {g_low.begin() + (kTable - kLow), g_low.begin() + (kTable - kLow) + n}; }
uint8_t* Memory::GetPointer(uint32_t a, size_t) { return Low(a); }
#define XXH_INLINE_ALL
#include <xxhash.h>
#include "pieces_files.inc"
uint64_t g_files = 0;  // what a room would say
void NetplayCompat::NoteFileTable() { g_reads = 0; g_files = CompatFileTable(); g_reads = 0; }
uint64_t NumberOf(const std::vector<uint8_t>& t) { const std::vector<uint8_t> keep = Now(t.size()); Put(t); const uint64_t n = CompatFileTable(); Put(keep); return n; }
void Forget() { g_fst = {}; g_fstPristine.clear(); g_shortDirs.clear(); g_files = 0; }
void Publish() { g_reads = 0; UtageRoster::FileTablePublished(); g_reads = 0; }
void Game(uint32_t fn, uint32_t r3) {
    g_reads = 0; g_cpu = {}; g_cpu.gpr[1] = 0x817F0000u; g_cpu.gpr[2] = 0x808FB000u; g_cpu.gpr[13] = 0x808FA520u; g_cpu.gpr[3] = r3; g_cpu.lr = STOP;
    Interpret(g_cpu, fn);
}
void TakeOver() {  // as 0x8058FC40 does at the start (a conditional blr the interpreter has no need of otherwise)
    const uint32_t base = Memory::Read32(0x80000038u), count = Memory::Read32(base + 8u);
    PutLow(0x808F3734u, 0x80000000u); PutLow(0x808F3730u, base); PutLow(0x808F3728u, count); PutLow(0x808F372Cu, base + 12u * count);
}
int Entry(const std::string& path) {  // the game's own search
    for (size_t i = 0; i <= path.size(); ++i) g_low[0x817E0000u - kLow + i] = i < path.size() ? uint8_t(path[i]) : 0;
    Game(0x8058FC70u, 0x817E0000u);
    return int32_t(g_cpu.gpr[3]);
}
uint32_t SizeOf(int entry) { g_reads = 0; return entry > 0 ? Guest32(kTable + 12u * uint32_t(entry) + 8u) : 0u; }
std::string Slash(std::string s) { std::replace(s.begin(), s.end(), '\\', '/'); return s; }

struct Id { std::string mod, chr; };
namespace StateCheck {  // OtherGameFiles with a state that is nothing but its file table
struct State { struct { char patch[32] = {}; } header; const uint8_t* ram = nullptr; size_t ramSize = 0; };
template <size_t N> std::string Text(const char (&s)[N]) { return std::string(s, strnlen(s, N)); }
uint32_t RamWord(const uint8_t*, size_t n, uint32_t addr) { return addr == 0x80000038u ? kTable : uint32_t(n); }
bool RamPiece(const uint8_t* p, size_t n, uint32_t, uint32_t len, std::vector<uint8_t>& out) { out.assign(p, p + n); return len == n; }
#include "pieces_state.inc"
bool Other(const std::vector<uint8_t>& then) { State s; s.ram = then.data(); s.ramSize = then.size(); g_reads = 0; const bool other = OtherGameFiles(s); g_reads = 0; return other; }
}  // namespace StateCheck
void SavedBattle(const Files& disc, const Files& his, const std::vector<Id>& ids, const std::string& what) {
    Files all = disc;
    for (const Id& id : ids) for (const std::string& f : his) all.push_back("nativeWii/roster/" + id.mod + "/" + id.chr + "/" + f);
    const std::vector<uint8_t> was = Table(all);  // as an older app publishes it: long names
    const uint32_t count = uint32_t(was[8]) << 24 | uint32_t(was[9]) << 16 | uint32_t(was[10]) << 8 | was[11];
    Forget(); Put(was); Publish(); g_reads = 0; Check(ReadFst(), what + ": the table can't be read"); g_reads = 0;
    const std::vector<uint8_t> menu = Now(was.size());  // the main menu after a new start
    const auto files = [&] { std::vector<uint32_t> v; for (uint32_t i = 1; i < count; ++i) if (menu[i * 12u] == 0) v.push_back(i); return v; }();
    const auto swapped = [&](std::vector<uint8_t> t, size_t n) {  // as SwapEntries leaves it: the first n files with the last n
        for (size_t k = 0; k < n; ++k) std::swap_ranges(t.begin() + files[k] * 12u + 4u, t.begin() + files[k] * 12u + 12u, t.begin() + files[files.size() - 1u - k] * 12u + 4u);
        return t;
    };
    Check(!StateCheck::Other(menu) && !StateCheck::Other(was), what + ": the same table counts as other files");
    Put(menu); g_reads = 0; SwapEntries(files[0], files.back()); g_reads = 0;
    Check(g_files == NumberOf(was) && NumberOf(Now(menu.size())) != g_files, what + ": a room opened while he is played says another number");
    Check(Now(menu.size()) == swapped(menu, 1), what + ": SwapEntries does something else than this test");
    Check(!StateCheck::Other(menu), what + ": a state of the menu, loaded while he is played, counts as other files");
    Put(menu);
    for (const size_t n : {size_t{1}, size_t{2}, files.size() / 2u}) {
        Check(!StateCheck::Other(swapped(menu, n)), what + ": a battle saved with him counts as other files (" + std::to_string(n) + " laid over)");
        Check(!StateCheck::Other(swapped(was, n)), what + ": the same from an app with the long names (" + std::to_string(n) + ")");
    }
    const auto differs = [&](std::vector<uint8_t> t, size_t at, const char* how) { t[at] ^= 1u; Check(StateCheck::Other(t), what + ": not noticed: " + how); };
    for (const std::vector<uint8_t>& t : {menu, swapped(menu, 2)}) {
        for (size_t k = 0; k < files.size(); k += 1u + files.size() / 9u) { differs(t, files[k] * 12u + 11u, "another size"); differs(t, files[k] * 12u + 3u, "another name"); }
        differs(t, 12u + 11u, "a folder's end"); differs(t, count * 12u + 3u, "a letter of a name");
        Check(StateCheck::Other({t.begin(), t.end() - 1}), what + ": not noticed: a shorter table");
    }
    std::printf("%-46s %zu files, up to %zu laid over: the same; another size, name, folder: noticed\n", what.c_str(), files.size(), files.size() / 2u);
}
void Folders(const Files& disc, const Files& his, const std::vector<Id>& ids, bool expectShort, const std::string& what) {
    Files all = disc;
    for (const Id& id : ids) for (const std::string& f : his) all.push_back("nativeWii/roster/" + id.mod + "/" + id.chr + "/" + f);
    const std::vector<uint8_t> was = Table(all);
    std::map<std::string, uint32_t> size; for (size_t i = 0; i < all.size(); ++i) size[all[i]] = 100u + uint32_t(i);
    Forget(); Put(was); Publish();
    const std::vector<uint8_t> now = Now(was.size());
    Check((was != now) == expectShort, what + (expectShort ? ": nothing got shorter" : ": the table changed"));
    const size_t entries = size_t(was[8]) << 24 | size_t(was[9]) << 16 | size_t(was[10]) << 8 | was[11];
    Check(std::equal(was.begin(), was.begin() + long(entries * 12u), now.begin()), what + ": an entry changed");
    const uint64_t number = NumberOf(was);  // what a 1.0.9 at the title says
    Check(g_files == number && number != 0, what + ": a room compares another number than 1.0.9's");
    Check((NumberOf(now) != number) == expectShort, what + ": the number doesn't notice the names");
    Publish(); g_files = number; Check(Now(was.size()) == now, what + ": a second time changes it again");
    g_reads = 0; Check(ReadFst(), what + ": the table can't be read"); g_reads = 0;
    TakeOver();  // the game takes the table over
    size_t longest = 0, before = 0; int asked = 0;
    for (const Id& id : ids) {
        Character c; c.key = id.mod + "/" + id.chr; c.dir = "/nativeWii/roster/" + c.key;
        g_chars.assign(1, c); g_pick[0] = 0; g_pick[1] = -1;
        for (const std::string& f : his) {
            const std::string file = c.dir.substr(1) + "/" + f;
            const int e = FstEntry(c.dir + "/" + f);
            Check(e > 0 && SizeOf(e) == size[file], what + ": not found by us: " + file);
            if (f.size() < 4 || f.compare(f.size() - 4, 4, ".arc") != 0) continue;
            const std::string own = OwnPath(c, f.substr(0, f.size() - 4));
            longest = std::max(longest, own.size()); before = std::max(before, file.size() - 14u);
            const int g = Entry("nativeWii/" + Slash(own) + ".arc"); ++asked;
            Check(g > 0 && SizeOf(g) == size[file], what + ": not found by the game: " + own);
            g_reads = 0; Check(ContentOf(own) == 0, what + ": not known as his: " + own);
        }
        g_chars.clear(); g_pick[0] = -1;
    }
    for (size_t i = 0; i < disc.size(); i += 7) { const int g = Entry(disc[i]); Check(g > 0 && SizeOf(g) == size[disc[i]], what + ": another file is lost: " + disc[i]); }
    Check(longest <= 64u, what + ": still " + std::to_string(longest) + " letters");
    // a state from before: the comparison of its table (savestate.cpp, OtherGameFiles), then the old table in memory
    { std::vector<uint8_t> copy = was; const auto known = g_shortDirs; g_reads = 0; UtageRoster::ShortNamesIn(copy); Check(copy == now, what + ": a state from before counts as one with other files");
      Check(known == g_shortDirs, what + ": the comparison changed the names we know"); std::vector<uint8_t> again = now; UtageRoster::ShortNamesIn(again); Check(again == now, what + ": a state of today changes");
      std::vector<uint8_t> cut(was.begin(), was.begin() + long(was.size() / 2)); UtageRoster::ShortNamesIn(cut); }
    Put(was); TakeOver(); g_reads = 0; g_fst = {};
    const uint32_t moved = FstPutRight(); g_reads = 0;
    Check(Now(was.size()) == now && moved == 0, what + ": a loaded state's table isn't the same");
    // a session with a 1.0.9: as if there were no short names
    Forget(); g_mayDiffer = false; g_session = true; Put(was); Publish(); g_reads = 0; Check(ReadFst() && Now(was.size()) == was, what + ": in a session with a 1.0.9 the table changed");
    Check(g_files == number, what + ": in a session with a 1.0.9 another number");
    { std::vector<uint8_t> room = was; UtageRoster::ShortNamesIn(room); Check(room == was && g_shortDirs.empty(), what + ": short names in a session with a 1.0.9"); }
    for (const Id& id : ids) {
        Character c; c.key = id.mod + "/" + id.chr; c.dir = "/nativeWii/roster/" + c.key;
        for (const std::string& f : his) {
            const int e = FstEntry(c.dir + "/" + f); Check(e > 0 && SizeOf(e) == size[c.dir.substr(1) + "/" + f], what + ": not found in a session with a 1.0.9: " + f);
            if (f.size() > 4 && f.compare(f.size() - 4, 4, ".arc") == 0) Check("nativeWii/" + Slash(OwnPath(c, f.substr(0, f.size() - 4))) + ".arc" == c.dir.substr(1) + "/" + f, what + ": another path in a session with a 1.0.9: " + f);
        }
    }
    g_mayDiffer = true; g_session = false;
    std::printf("%-46s longest path %zu -> %zu letters, %d looked for by the game's code\n", what.c_str(), before, longest, asked);
}

toml::value Toml(const std::string& text) { std::istringstream in(text); return toml::parse(in, "test"); }
int main(int argc, char** argv) {
    if (argc < 3) return 2;
    { std::ifstream in(argv[1], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {});
      auto w = [&](size_t o) { return uint32_t(d[o]) << 24 | uint32_t(d[o + 1]) << 16 | uint32_t(d[o + 2]) << 8 | d[o + 3]; };
      if (d.size() < 256) return 2;
      for (int i = 0; i < 18; ++i) if (const uint32_t at = w(0x48 + 4 * i), n = w(0x90 + 4 * i); n) std::copy_n(d.begin() + w(4 * i), n, g_low.begin() + (at - kLow)); }
    g_lowPristine = g_low;
    Files his; { std::ifstream in(argv[2]); for (std::string l; std::getline(in, l);) { while (!l.empty() && l.back() == '\r') l.pop_back(); if (!l.empty()) his.push_back(l); } }
    Files disc;
    for (int b = 0; b < 30; ++b) for (const char* end : {"", "_def", "_model", "_model_2p", "_wep00", "_ev_face_2p"}) { char f[96]; std::snprintf(f, sizeof f, "nativeWii/rom/player/pl%03d/pl%03d%s.arc", b, b, end); disc.push_back(f); }
    for (const char* f : {"nativeWii/roster/roster.toml", "nativeWii/roster/select.arc", "nativeWii/roster/element7.arc", "nativeWii/sound/a.dspw", "opening.bnr", "nativeWii/rosteropt/maxlevel.toml"}) disc.push_back(f);
    const auto text = [](size_t n, char c) { return std::string(n, c); };
    // 1. the folders
    Folders(disc, his, {}, false, "nobody");
    Folders(disc, his, {{"azai", "azai"}, {"hanbei", "hanbei"}}, false, "ours");
    size_t end = 0; for (const std::string& f : his) if (f.size() > 4 && f.compare(f.size() - 4, 4, ".arc") == 0) end = std::max(end, f.size() - 4u);
    const size_t fits = 64u - 7u - 2u - end;  // letters of both ids together that still fit
    Folders(disc, his, {{text(fits - 5u, 'a'), "zz_zz"}}, false, "64 letters: just fits");
    Folders(disc, his, {{text(fits - 4u, 'a'), "zz_zz"}}, true, "65 letters");
    Folders(disc, his, {{"sasuke-uchiha-ab12", "sasuke_uchiha"}, {"azai", "azai"}, {"zio", "zio"}}, true, "Mod Studio's Sasuke Uchiha beside ours");
    Folders(disc, his, {{"a-name-of-twenty-fiv-ab12", "a_name_of_twenty_fiv"}}, true, "25 letters");
    Folders(disc, his, {{text(40, 'm'), text(24, 'c')}}, true, "the longest ids there can be");
    Folders(disc, his, {{"zio", text(24, 'c')}, {"zio", "x"}}, true, "a short mod with a long character and a short one");
    Folders(disc, his, {{text(40, 'm'), "one"}, {text(40, 'm'), "a_second_character"}, {"b" + text(39, 'm'), "one"}}, true, "three characters of two long mods");
    { const std::string taken = ShortName("sasuke_uchiha"); Check(taken.size() == 5 && taken[0] == '~' && ShortName(taken) == taken, "ShortName"); }
    _putenv("BASARA_ROSTER_SHORT_DIRS=0");
    const int bad = g_bad; std::printf("(switched off, what comes now has to fail)\n");
    Folders(disc, his, {{"sasuke-uchiha-ab12", "sasuke_uchiha"}}, true, "off");
    if (g_bad == bad) { std::printf("FAIL: the test doesn't notice the long names\n"); return 1; }
    g_bad = bad; _putenv("BASARA_ROSTER_SHORT_DIRS=1"); Forget();
    // 4. saved battles
    SavedBattle(disc, his, {{"azai", "azai"}, {"hanbei", "hanbei"}}, "a saved battle, ours");
    SavedBattle(disc, his, {{"kamen-rider-zio-heisei", "zio"}, {"azai", "azai"}}, "a saved battle, long names");
    // 2. the companions
    const auto old = [](int base, int speaker) { const int r = base == 16 ? 58 : base == 5 ? 57 : base == 0 ? 23 : base == 1 ? 22 : -1; return speaker == r; };
    int more = 0;
    for (const bool differ : {true, false}) for (int b = 0; b < kBaseCount; ++b) for (int s = 0; s <= 0xFFFF; ++s) {
        g_mayDiffer = differ; g_session = !differ; const bool is = HisVoice(b, s);
        if (!differ || ((b == 0 || b == 1 || b == 5 || b == 16) && !(b == 0 && s == 54))) Check(is == old(b, s), "voice " + std::to_string(s) + " of " + std::to_string(b)); else more += is;
    }
    g_mayDiffer = true; g_session = false; std::printf("companions: 0, 1, 5, 16 and a session with a 1.0.9 as before; %d voices more\n", more);
    // 3. the limits
    Character c; c.key = "test/test"; c.dir = "/nativeWii/roster/test/test";
    std::string t = "[[state]]\naction = 0\n[[state.phase]]\nmotion = [0, 100]\n";
    for (int i = 0; i < 40; ++i) t += "[[state.phase.shell]]\nrow = " + std::to_string(i) + "\n";
    for (int i = 0; i < 40; ++i) t += "[[state.phase.effect]]\nrow = " + std::to_string(i) + "\n";
    for (int i = 0; i < 10; ++i) t += "[[mode]]\nname = 'm" + std::to_string(i) + "'\ntime = [10, 20, 30]\n";
    for (int i = 0; i < 20; ++i) t += "[[bit_effect]]\nrow = " + std::to_string(i) + "\nbit = " + std::to_string(i) + "\n";
    Moveset m; const uint64_t lines = g_lines; Check(ParseMoveset(c, Toml(t), m), "the test's move file");
    Check(m.modes.size() == 8 && m.bitEffects.size() == 16 && m.states[0].phases[0].shells.size() == 32 && m.states[0].phases[0].effects.size() == 32, "what is kept");
    Check(g_lines - lines >= 2u + 4u + 8u + 8u, "the log doesn't say what is left out");
    std::printf("limits: %zu modes, %zu bit effects, %zu shells, %zu effects kept of 10, 20, 40, 40; %llu lines in the log\n", m.modes.size(), m.bitEffects.size(), m.states[0].phases[0].shells.size(),
                m.states[0].phases[0].effects.size(), static_cast<unsigned long long>(g_lines - lines));
    // A state with an extra character in battle loads only when the battle's number is the writer's (CarryCheck): these are 1.0.9's (x86-64).
    Check(CarryShape(false) == 0x0100006500000611ull && CarryShape(true) == 0x01002219000009E0ull, "the saved state's shape isn't 1.0.9's: its states would be refused");
    std::printf("state shape: menus %016llX battle %016llX\n", static_cast<unsigned long long>(CarryShape(false)), static_cast<unsigned long long>(CarryShape(true)));
    { auto a = std::make_unique<RosterObject>(), b = std::make_unique<RosterObject>(); a->actor = 0x90001234u;
      for (size_t i = 0; i < 8; ++i) { a->modes[i].on = i % 3 != 0; a->modes[i].left = float(i) + 0.5f; } for (size_t i = 0; i < 16; ++i) a->bitEffect[i] = 0x91000000u + uint32_t(i);
      std::vector<uint8_t> d; CarryOut out{d}; CarryObject(out, *a, m); CarryIn in{d.data(), d.size()}; CarryObject(in, *b, m);
      bool same = in.ok && in.at == d.size() && b->actor == a->actor;
      for (size_t i = 0; i < 8; ++i) same = same && b->modes[i].on == a->modes[i].on && b->modes[i].left == a->modes[i].left; for (size_t i = 0; i < 16; ++i) same = same && b->bitEffect[i] == a->bitEffect[i];
      Check(same, "eight modes and sixteen effects don't come back from a state");
      std::vector<uint8_t> e; CarryOut out2{e}; CarryObject(out2, *a, Moveset{}); Check(d.size() == e.size() + 8u * 4u + 4u * sizeof(RosterObject::ModeRun), "the state of a character with few of them has another size"); }
    for (int i = 3; i < argc; ++i) {
        Character x; x.key = "file/" + std::to_string(i); const uint64_t from = g_lines; Moveset mv; const bool ok = ParseMoveset(x, toml::parse(std::string(argv[i])), mv);
        std::printf("%s: %s, %zu states, %zu modes, %zu bit effects, %llu lines\n", argv[i], ok ? "read" : "NOT READ", mv.states.size(), mv.modes.size(), mv.bitEffects.size(), static_cast<unsigned long long>(g_lines - from));
    }
    std::printf("%llu checks, %d failed\n", static_cast<unsigned long long>(g_checks), g_bad); std::fflush(stdout);
    std::_Exit(g_bad ? 1 : 0);
}
