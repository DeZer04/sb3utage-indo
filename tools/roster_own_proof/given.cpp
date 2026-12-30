// Proof of utage_roster_given.inc (a made character's looks get his own name while his files are read) without the game: the whole of
// utage_roster.cpp, as it is, on the emulated memory of bounds.cpp, with the files of one character and his general (given.py).
//   ./given <main.dol> <list of given.py> <transcript> [state to write] [state to read]
// 1. LivePiece finds what the game's own 0x8072A3DC and 0x8072917C (interpret.inc) find in the same table, and nothing else.
// 2. The files are read in the game's order through the loader's hooks, member by member; every name a piece asks for, and then every
//    look of both, is asked for by the two from the places the game asks from. He gets his own, the general the disc's, whoever was
//    read first, whichever costume; a second time after a retry (the battle's files go and come again).
// 3. Alone he gets from every place what he got before the change, a scene included. In a session with a 1.0.9 nothing is renamed.
// 4. A state from before the change: everything is still found. A state with such pieces: version 3, which 1.0.9 refuses.
// 5. His own effect collection, and his motions' effects moved to it.
// 6. The select's picture and panel: his are drawn as open while his general isn't, by the flag function itself; nobody else's, from no
//    other place, and nothing of the save is written.
// The transcript (every request and its answer) has to be the same before and after the change for a character whose files carry their
// own names, and in a session for everybody: run.sh compares. With BASARA_ROSTER_GIVE_NAMES=0, 2 has to fail.
#define main bounds_main
#include "bounds.cpp"
#undef main
#include "interpret.inc"
// Compiled against an older tree (without utage_roster_given.inc) only the transcripts are of use.

struct Member { uint32_t type = 0, print = 0; std::string name; std::vector<std::pair<uint32_t, std::string>> asks; };
struct Look { uint32_t print = 0; bool his = false; int owner = -1; };  // what a piece in memory is: the content's print, from one of a character's files, whose
std::map<std::string, std::vector<Member>> g_files;
std::map<uint32_t, Look> g_pieces;               // by the piece's address
std::map<uint32_t, const Member*> g_member;
std::map<uint32_t, uint32_t> g_dti;              // class -> its DTI
std::FILE* g_out = nullptr; bool g_write = true; int g_bad = 0; uint64_t g_questions = 0;
std::string g_scene;
constexpr uint32_t kRes = 0x81000000u, kPieces = 0x81010000u, kDtis = 0x81300000u, kFree = 0x81400000u, kNames = 0x81500000u;
uint32_t g_nextPiece = kPieces, g_nextFree = kFree;
std::map<std::string, int> g_kindsOfBad;
const char* g_word = "FAIL";  // "as before": in a session with a 1.0.9, and for a character the change leaves alone
void Bad(const std::string& kind, const std::string& what) {
    ++g_bad;
    if (++g_kindsOfBad[kind] <= 3) std::printf("%s: %s: %s: %s\n", g_word, g_scene.c_str(), kind.c_str(), what.c_str());
}
void Line(const char* f, ...) { if (!g_write) return; va_list a; va_start(a, f); std::vfprintf(g_out, f, a); va_end(a); }
uint32_t Crc(const std::string& low) { uint32_t c = 0xFFFFFFFFu; for (const char ch : low) { c ^= uint8_t(ch); for (int i = 0; i < 8; ++i) c = c >> 1 ^ (c & 1 ? 0xEDB88320u : 0u); } return c; }
uint32_t Row(uint32_t type, uint32_t crc, uint32_t shift) { return kRes + 0x4038u + (uint32_t((uint64_t(type) << 32 | crc) >> shift & 0x7FFu) << 4); }
uint32_t Find(uint32_t type, const std::string& name) {
    const uint32_t crc = Crc(Lower(name));
    for (uint32_t s = 0; s <= 16; ++s) for (uint32_t i = 0; i < 4; ++i) {
        const uint32_t p = Memory::Read32(Row(type, crc, s) + 4 * i);
        if (p && Memory::Read32(p + 0x58u) == type && Memory::Read32(p + 0x5Cu) == crc) return p;
    }
    return 0;
}
void PutText(uint32_t at, const std::string& s) { for (size_t i = 0; i <= s.size(); ++i) Memory::Write8(at + uint32_t(i), i < s.size() ? uint8_t(s[i]) : 0); }
uint32_t Insert(uint32_t type, const std::string& name) {
    if (name.size() > 63) Bad("a name of more than 63 letters", name);
    const uint32_t crc = Crc(Lower(name)), p = g_nextPiece; g_nextPiece += 0x80u;
    PutText(p + 4u, name); Memory::Write32(p + 0x44u, 1u); Memory::Write32(p + 0x58u, type); Memory::Write32(p + 0x5Cu, crc);
    for (uint32_t s = 0; s <= 16; ++s) for (uint32_t i = 0; i < 4; ++i) if (Memory::Read32(Row(type, crc, s) + 4 * i) == 0) { Memory::Write32(Row(type, crc, s) + 4 * i, p); return p; }
    Bad("the table is full", name); return p;
}
void Remove(uint32_t p) {
    for (uint32_t s = 0; s <= 16; ++s) for (uint32_t i = 0; i < 4; ++i) { const uint32_t at = Row(Memory::Read32(p + 0x58u), Memory::Read32(p + 0x5Cu), s) + 4 * i; if (Memory::Read32(at) == p) Memory::Write32(at, 0); }
    g_pieces.erase(p); g_member.erase(p);
}
std::string Say(uint32_t p) {
    if (p == 0) return "nothing";
    const auto l = g_pieces.find(p); char b[128];
    std::snprintf(b, sizeof b, "%s %08X %s", GuestCString(p + 4u, 64).c_str(), l != g_pieces.end() ? l->second.print : 0u, l != g_pieces.end() && l->second.his ? "his" : "disc");
    return b;
}

bool Looks(uint32_t type) { return type != 0x73850D05u && std::set<uint32_t>{0x58A15856u, 0x241F5DEBu, 0x6D5AE854u, 0x4E397417u, 0x276DE8B7u, 0x76042FD2u, 0x052CCE4Eu}.count(type) != 0; }

// ---- the game's side: the request, the loader and its members ----
bool g_readingHis = false; int g_readingOwner = -1;
int OwnerOf(const std::string& path) {
    for (size_t n = 0; n < g_chars.size(); ++n) for (const auto& [asked, own] : g_chars[n].ownArchives) if (own == path) return int(n);
    return -1;
}
CpuContext g_loader;  // the loader's own thread
void Finder(CpuContext* c) {
    const uint32_t type = Memory::Read32(uint32_t(c->gpr[4]) + 0x1Cu); const std::string name = GuestCString(uint32_t(c->gpr[5]), 255);
    uint32_t p = Find(type, name);
    if (p == 0 && type == 0x73850D05u && g_files.count(Lower(name)) != 0) {
        p = Insert(type, Lower(name)); g_pieces[p] = {0, name.compare(0, 7, "roster\\") == 0};
        CpuContext keep = g_loader; g_loader = {}; g_loader.gpr[1] = kStack - 0x8000u; g_loader.gpr[3] = p; g_loader.lr = 0x806C0000u;
        CpuContextScope scope(&g_loader);
        ArchiveLoadHook(&g_loader); g_loader = keep;
    }
    if (p != 0) Memory::Write32(p + 0x44u, Memory::Read32(p + 0x44u) + 1u);
    c->gpr[3] = p;
}
uint32_t Request(CpuContext* c, uint32_t type, const std::string& name, uint32_t place, uint32_t caller = 0x800F0000u) {
    static uint32_t s_text = 0; const uint32_t text = kNames + 0x100u * (s_text++ % 64u); PutText(text, name);
    const uint32_t frame = uint32_t(c->gpr[1]); Memory::Write32(frame, frame + 0x40u); Memory::Write32(frame + 0x44u, caller);
    Memory::Write32(frame + 0x40u, 0u);
    c->gpr[3] = kRes; c->gpr[4] = g_dti.at(type); c->gpr[5] = text; c->gpr[6] = 1; c->lr = place;
    g_reads = 0; g_calls = 0; ++g_questions;
    ResourceRequest(c, Finder, true);
    const uint32_t p = uint32_t(c->gpr[3]);
    Line("%s | %08X %s | at %08X | %s\n", g_scene.c_str(), type, name.c_str(), place, Say(p).c_str());
    return p;
}
void ArchiveOriginal(CpuContext* c) {  // 0x806C0FCC: member by member to vt+0x34
    const uint32_t archive = uint32_t(c->gpr[3]); const std::string path = GuestCString(archive + 4u, 64);
    const bool outer = g_readingHis; const int outerOwner = g_readingOwner; g_readingHis = path.compare(0, 7, "roster\\") == 0; g_readingOwner = OwnerOf(path);
    for (const Member& m : g_files.at(path)) {
        const CpuContext keep = *c;
        const uint32_t at = uint32_t(c->gpr[1]) + 0x200u; PutText(at, m.name);
        g_member[0] = &m; c->gpr[3] = kRes; c->gpr[4] = kFree; c->gpr[5] = g_dti.at(m.type); c->gpr[6] = at; c->gpr[7] = 0; c->lr = 0x806C12D8u;
        MemberHook(c); *c = keep;
    }
    g_readingHis = outer; g_readingOwner = outerOwner; c->gpr[3] = 1;
}
bool DiscHas(uint32_t type, const std::string& asked, uint32_t print) {
    for (const auto& [path, list] : g_files) if (path.compare(0, 7, "roster\\") != 0) for (const Member& m : list) if (m.type == type && m.print == print && Lower(m.name) == Lower(asked)) return true;
    return false;
}
void MemberOriginal(CpuContext* c) {  // 0x807281CC: the piece of that name if one lives, else a new one, which asks for its own names
    const Member& m = *g_member[0]; const uint32_t type = Memory::Read32(uint32_t(c->gpr[5]) + 0x1Cu); const std::string name = GuestCString(uint32_t(c->gpr[6]), 64);
    uint32_t p = Find(type, name);
    if (p != 0) { Memory::Write32(p + 0x44u, Memory::Read32(p + 0x44u) + 1u); c->gpr[3] = p; return; }
    p = Insert(type, name); const bool his = g_readingHis; const int owner = g_readingOwner; g_pieces[p] = {m.print, his, owner}; g_member[p] = &m;
    Line("%s | read %s\n", g_scene.c_str(), Say(p).c_str());
    for (const auto& [t, asked] : m.asks) {  // what a piece holds: his pieces his own ones, as far as his files brought them by now, the general's none of his
        const uint32_t got = Request(c, t, asked, t == 0x241F5DEBu && m.type == 0x58A15856u ? 0x806CBBFCu : 0x800836E8u);
        if (!Looks(t) || got == 0) continue;
        const bool gotHis = g_pieces[got].his;
        if (his && gotHis && g_pieces[got].owner != owner && !DiscHas(t, asked, g_pieces[got].print)) Bad("his piece holds the other character's look", m.name + " holds " + Say(got));
        if (!his && gotHis && !DiscHas(t, asked, g_pieces[got].print)) Bad("a piece of the general holds his look", m.name + " holds " + Say(got));
        if (!his || gotHis) continue;
        for (const auto& [q, o] : g_member) if (q != 0 && g_pieces.count(q) != 0 && g_pieces[q].his && o->type == t && Lower(o->name) == Lower(asked) && o->print != g_pieces[got].print) { Bad("his piece holds the general's look", m.name + " holds " + Say(got)); break; }
    }
    c->gpr[3] = p;
}
void Alloc(CpuContext* c) { c->gpr[3] = g_nextFree; g_nextFree += (uint32_t(c->gpr[4]) + 31u) & ~31u; }
void GameRequest(CpuContext* c) { ResourceRequest(c, Finder, true); }  // the game's 0x80728A00 with the app's hook on it
void (*TheFunction(uint32_t address))(CpuContext*) {
    if (address == 0x80001800u) return &Alloc;
    if (address == kGetResource) return &GameRequest;
    return &GameFunction;
}

// ---- who is there ----
Character g_him; int g_costume = 0; std::string g_pl;
struct Who { int n; int costume; bool player; };  // n >= 0 = he, -1 = the general; player: the general is the other player
bool OnDisc(const std::string& end) { return g_files.count("rom\\player\\" + g_pl + "\\" + g_pl + end) != 0; }
std::string EndOf(const std::string& end, int costume) { return costume == 1 && OnDisc(end + "_2p") ? end + "_2p" : end; }
CpuContext g_asker;
void Load(const Who& w, const std::string& plainEnd) {
    const std::string end = EndOf(plainEnd, w.costume); if (!OnDisc(end)) return;
    const std::string name = "rom\\player\\" + g_pl + "\\" + g_pl + end;
    g_asker = {}; g_asker.gpr[1] = kStack;
    if (w.n >= 0) { g_nameContexts.push_back({&g_asker, w.n}); Request(&g_asker, 0x73850D05u, name, 0x800F1000u); g_nameContexts.pop_back(); return; }
    if (!w.player) { Request(&g_asker, 0x73850D05u, name, 0x800E6F48u); return; }
    g_asker.gpr[28] = 0x81600000u; g_asker.gpr[29] = uint32_t(g_him.base); g_asker.gpr[31] = 0x81600000u + 0x4E0u + 0x30u;
    Memory::Write32(0x81600000u, 0u); Request(&g_asker, 0x73850D05u, name, 0x800FDBDCu);
}
const char* const kBattle[] = {"_def", "", "_model", "_wep00", "_ev_face", "_ev_hand"};
void LoadBattle(const Who& w) { for (const char* end : kBattle) Load(w, end); }
using Pieces = std::map<std::pair<uint32_t, std::string>, uint32_t>;  // class, name -> print
void Collect(Pieces& s, const std::string& path) { for (const Member& m : g_files.at(path)) s.try_emplace({m.type, Lower(m.name)}, m.print); }
void Answers(const Who& w) {  // every piece of his files: who asks, what he gets
    Pieces own, disc; const Character& me = w.n >= 0 ? g_chars[size_t(w.n)] : g_him;
    for (const char* plain : kBattle) {
        const std::string end = EndOf(plain, w.costume); if (!OnDisc(end)) continue;
        const std::string name = "rom\\player\\" + g_pl + "\\" + g_pl + end;
        if (const auto a = me.ownArchives.find(name); w.n >= 0 && a != me.ownArchives.end()) Collect(own, a->second); else Collect(disc, name);
    }
    Pieces all = own; all.insert(disc.begin(), disc.end());
    for (const auto& [what, print] : all) {
        const bool brings = own.count(what) != 0;
        for (const uint32_t place : {0x800F1000u, 0x800C864Cu, 0x800C842Cu}) {
            g_asker = {}; g_asker.gpr[1] = kStack; g_asker.gpr[28] = g_asker.gpr[29] = g_asker.gpr[31] = 0;
            if (w.n >= 0) g_nameContexts.push_back({&g_asker, w.n});
            const uint32_t p = Request(&g_asker, what.first, what.second, place);
            if (w.n >= 0) g_nameContexts.pop_back();
            if (!Looks(what.first) || !g_him.nameTag.size()) continue;
            const Look got = p != 0 ? g_pieces[p] : Look{};
            const std::string asked = what.second + " -> " + Say(p);
            if (p == 0) Bad(w.n >= 0 ? "nothing for him" : "nothing for the general", asked);
            else if (got.print == print) continue;  // the same content, whoever's file it came from
            else if (w.n >= 0 && brings) Bad(got.his ? "another content of his" : "he gets the general's look", asked);
            else if (got.his) Bad("the general gets his look", asked);  // else: the other costume's, or the other file of the disc with that name
        }
    }
}
void Forget(bool all) {  // the battle's files go (retry, back to the menu); `all`: the menus' too
    std::vector<uint32_t> gone;
    for (const auto& [p, l] : g_pieces) { const std::string n = GuestCString(p + 4u, 64); if (all || n.size() < 3 || n.compare(n.size() - 3, 3, "_id") != 0) gone.push_back(p); }
    for (const uint32_t p : gone) Remove(p);
}
void General(bool there) {
    VanillaActors& v = g_vanilla[g_him.base]; v.objects.clear(); v.vtable = 0x808A0000u;
    if (there) { Memory::Write32(0x81700000u, v.vtable); v.objects.push_back(0x81700000u); }
}
// one battle: who is read in which order; asked with everything there, and once more after a retry
void Battle(const std::string& name, bool he, bool general, bool generalFirst, bool player, int generalCostume) {
    for (int round = 0; round < 2; ++round) {
        g_scene = name + (round ? ", again" : "");
        const Who him{0, g_costume, true}, other{-1, generalCostume, player};
        General(general);
        if (round == 0 && he) Load(him, "_id");
        if (general && generalFirst) LoadBattle(other);
        if (he) LoadBattle(him);
        if (general && !generalFirst) LoadBattle(other);
        if (he) Answers(him);
        if (general) Answers(other);
        if (he && !general) {  // a scene, a helper: by the game's name, nobody told for whom
            const uint32_t places[] = {0x801B4300u, 0x800F1000u, 0x800C842Cu};
            Pieces all; for (const char* plain : kBattle) { const std::string end = EndOf(plain, g_costume); if (OnDisc(end)) Collect(all, "rom\\player\\" + g_pl + "\\" + g_pl + end); }
            for (const auto& [what, print] : all) for (const uint32_t place : places) {
                g_asker = {}; g_asker.gpr[1] = kStack; const uint32_t p = Request(&g_asker, what.first, what.second, place);
                if (p == 0 && Looks(what.first)) Bad("nothing, though he is alone", what.second);
            }
        }
        Forget(false);
    }
    General(false); Forget(true); g_borrowed.clear();
}
void Clean() {
    for (const uint32_t a : g_lowWritten) g_low[a - kLow] = g_lowPristine[a - kLow];
    g_lowWritten.clear(); g_written.clear(); g_pieces.clear(); g_member.clear(); g_nextPiece = kPieces; g_nextFree = kFree; g_borrowed.clear(); g_archiveLoads.clear(); g_nameContexts.clear();
    Memory::Write32(kResourcePtr, kRes); Memory::Write32(kMediatorPtr, 0u); Memory::Write32(0x800000E4u, 0x80700000u);
    Memory::Write32(kAllocatorPtr, 0x81710000u); Memory::Write32(0x81710000u, 0x81710100u); Memory::Write32(0x8171011Cu, 0x80001800u);
    uint32_t at = kDtis;
    for (auto& [type, dti] : g_dti) { if (dti == 0 || (dti >= kDtis && dti < kFree)) { dti = at; at += 0x20u; } Memory::Write32(dti + 0x1Cu, type); }
    g_chars.clear(); g_chars.push_back(g_him); g_pick[0] = 0; g_pick[1] = -1; g_nameHooks = g_ownNamesActive = true; g_own = {}; g_ownUiOn = g_statusOn = false;
}

#if __has_include("utage_roster_given.inc")
// 1. the game's own search against LivePiece
void Search() {
    g_scene = "the table"; Clean(); std::mt19937 rng(20261226);
    std::vector<std::pair<uint32_t, std::string>> names;
    for (const auto& [path, list] : g_files) for (const Member& m : list) names.push_back({m.type, m.name});
    for (size_t i = names.size(); i < 3000; ++i) names.push_back({0x241F5DEBu, "Model\\Game\\x" + std::to_string(i)});
    int there = 0, asked = 0;
    for (const auto& [t, n] : names) if (rng() % 3u != 0 && Find(t, n) == 0) Insert(t, n);
    for (const auto& [t, n] : names) {
        CpuContext c{}; c.gpr[1] = kStack; c.gpr[2] = 0x808FB000u; c.gpr[13] = 0x808FA520u; c.gpr[3] = kRes; c.gpr[4] = g_dti.count(t) ? g_dti[t] : 0u; c.gpr[5] = kNames; PutText(kNames, n);
        g_reads = 0; c.lr = STOP; Interpret(c, 0x8072A3DCu); const uint32_t type = uint32_t(c.gpr[3]), crc = uint32_t(c.gpr[4]);
        if (type != t || crc != PieceNameKey(Lower(n))) Bad("another key than the game's", n);
        c.gpr[3] = kRes; c.gpr[5] = type; c.gpr[6] = crc; c.gpr[7] = 0; c.lr = STOP; Interpret(c, 0x8072917Cu); g_reads = 0;
        const uint32_t p = LivePiece(t, Lower(n)); ++asked; there += p != 0;
        if (p != uint32_t(c.gpr[3])) Bad("another piece than the game's search finds", n);
    }
    std::printf("the table: %d names asked, %d of them there, the game's search and ours agree on all but %d\n", asked, there, g_bad);
}
// both players have a character made from the same general, each with files of his own, with and without the general. What the first one
// changed the other one changed too, but otherwise, or he left it as the disc has it (by turns). Not covered, because no package made in
// Mod Studio changes them: the pieces whose name has the number without "pl" or "wp" (cp_face_msg_NNN, cp_name_pl_NNN), and a file of the
// disc that both use: it is read once, and holds the textures of the one it was read for (the hands of the story scenes).
uint32_t DiscPrint(const Member& w) {
    for (const auto& [path, list] : g_files) if (path.compare(0, 7, "roster\\") != 0) for (const Member& m : list) if (m.type == w.type && Lower(m.name) == Lower(w.name)) return m.print;
    return 0;
}
void Twins() {
    Character twin = g_him; twin.key += "2"; twin.dir += "2"; twin.nameTag.back() = twin.nameTag.back() == '1' ? '2' : '1'; twin.wpTag = "w" + twin.nameTag.substr(1); twin.tag = "tagtagtag2";
    for (auto& [asked, own] : twin.ownArchives) {
        const std::string was = own; own.insert(own.find("\\rom\\"), "2"); g_files[own] = g_files.at(was);
        for (Member& m : g_files[own]) {
            const uint32_t before = DiscPrint(m); if (m.print == before) continue;
            m.print = before != 0 && PieceNameKey(Lower(m.name)) % 3u == 0 ? before : m.print ^ 0x5A5A5A5Au;
        }
    }
    for (const bool general : {false, true}) for (int order = 0; order < 3; ++order) {
        Clean(); g_scene = std::string("two made characters of one general") + (general ? ", he too, order " : ", order ") + std::to_string(order + 1);
        g_chars.push_back(twin); g_pick[1] = 1; General(general); const Who a{0, g_costume, true}, b{1, g_costume, true}, other{-1, g_costume, false};
        Load(a, "_id"); Load(b, "_id");
        for (int k = 0; k < 3; ++k) { const int who = (k + order) % 3; if (who == 2 && general) LoadBattle(other); else if (who < 2) LoadBattle(who ? b : a); }
        Answers(a); Answers(b); if (general) Answers(other);
        Forget(true); g_borrowed.clear(); General(false);
    }
    for (const auto& [asked, own] : twin.ownArchives) g_files.erase(own);
}
// 4. and 5.
void StatesAndEffects(const char* writeTo) {
    g_functionAt = &TheFunction;
    // before the change: his files read under the general's names, then the new app goes on with that memory
    Clean(); g_scene = "a state from before"; g_mayDiffer = false; const Who him{0, g_costume, true};
    Load(him, "_id"); LoadBattle(him); g_mayDiffer = true;
    if (GivenInMemory()) Bad("a state from before counts as one with his names", "");
    const int before = g_bad; const bool gives = g_chars[0].givesNames;
    Pieces all; for (const char* plain : kBattle) { const std::string end = EndOf(plain, g_costume); if (!OnDisc(end)) continue; const std::string name = "rom\\player\\" + g_pl + "\\" + g_pl + end;
        const auto a = g_him.ownArchives.find(name); Collect(all, a != g_him.ownArchives.end() ? a->second : name); }
    for (const auto& [what, print] : all) for (const bool inside : {true, false}) {
        g_asker = {}; g_asker.gpr[1] = kStack; if (inside) g_nameContexts.push_back({&g_asker, 0});
        if (Request(&g_asker, what.first, what.second, 0x800F1000u) == 0) Bad("a piece isn't found any more", what.second);
        if (inside) g_nameContexts.pop_back();
    }
    GivenCollection(&g_asker, g_chars[0]); if (gives && g_chars[0].collection != -1) Bad("an effect collection for a state from before", "");
    std::vector<uint8_t> d; CarryWrite(d); std::string why;
    const auto word = [](uint32_t a) { return Memory::Read32(a); };
    const auto version = [&] { return d.size() < 4 ? 0u : *reinterpret_cast<const uint32_t*>(d.data()); };
    if (version() != 1u || !CarryCheck(d.data(), d.size(), word, why)) Bad("a state without his names", "version " + std::to_string(version()) + " " + why);
    // with his names
    Clean(); g_scene = "a state with his names"; Load(him, "_id"); LoadBattle(him);
    d.clear(); CarryWrite(d);
    if (version() != (gives ? 3u : 1u) || !CarryCheck(d.data(), d.size(), word, why)) Bad("the state's version", "version " + std::to_string(version()) + " " + why);
    if (writeTo != nullptr) { std::ofstream o(writeTo, std::ios::binary); o.write(reinterpret_cast<const char*>(d.data()), std::streamsize(d.size())); }
    if (gives) {
        g_scene = "his effects"; const std::string eco = "effect\\xls\\efl_" + g_him.nameTag, mefName = "effect\\mef\\" + g_him.nameTag;
        const bool brings = LivePiece(kGivenCollection, eco) != 0;
        const uint32_t mef = LivePiece(0x052CCE4Eu, mefName), from = 10u + uint32_t(g_him.base);
        if (mef != 0) {  // the three records the game made of the file: two of his general's collection, one of the common one
            const uint32_t list = 0x81720000u; Memory::Write32(mef + 0x60u, 3u); Memory::Write32(mef + 0x64u, list); Memory::Write32(mef + 0x68u, 0u);
            for (uint32_t i = 0; i < 3; ++i) { Memory::Write32(list + 4 * i, list + 0x100u * (i + 1)); Memory::Write32(list + 0x100u * (i + 1) + 4u, i == 2 ? 0u : from); }
        }
        g_dti[0x052CCE4Eu] = kDtiMotSeqEfct; Memory::Write32(kDtiMotSeqEfct + 0x1Cu, 0x052CCE4Eu);
        CpuContextScope scope(&g_asker); g_asker = {}; g_asker.gpr[1] = kStack; g_reads = 0;
        GivenCollection(&g_asker, g_chars[0]); const int first = g_chars[0].collection;
        if ((first >= 40) != brings) Bad("his effect collection", std::to_string(first));
        if (brings && GuestCString(Guest32(kCollectionNames + 4u * uint32_t(first))) != eco) Bad("the collection's name", eco);
        GivenCollection(&g_asker, g_chars[0]); if (g_chars[0].collection != first) Bad("another index in the next battle", std::to_string(g_chars[0].collection));
        if (mef != 0 && brings) {
            PatchMef(&g_asker, g_chars[0]);
            for (uint32_t i = 0; i < 3; ++i) if (Memory::Read32(0x81720000u + 0x100u * (i + 1) + 4u) != (i == 2 ? 0u : uint32_t(first))) Bad("a motion's effect isn't moved to his collection", std::to_string(i));
        }
        std::printf("his effects: %s\n", brings ? ("collection " + std::to_string(first) + (mef ? ", his motions' effects with it" : "")).c_str() : "he brings no list of his own: the general's names, as before");
        Forget(true); GivenCollection(&g_asker, g_chars[0]); if (g_chars[0].collection != -1) Bad("a collection without his files", "");
    }
    (void)before;
}
#endif

bool GivesNames() {  // is he one of those the change is for? (an older tree: false, only the transcripts count)
#if __has_include("utage_roster_given.inc")
    return g_him.givesNames;
#else
    return false;
#endif
}

#if __has_include("utage_roster_given.inc")
// 6.
void WorkingCopy(CpuContext* c) { c->gpr[3] = 0x81720000u; }
void (*FlagFunction(uint32_t address))(CpuContext*) { return address == 0x8010E404u ? &WorkingCopy : TheFunction(address); }
void Padlock() {
    constexpr uint32_t kPicture = 0x802A5CC4u, kPanel = 0x802A6378u, kLogic = 0x81730000u, kSave = 0x81740000u, kData = 0x81720000u;
    const uint32_t his = static_cast<uint32_t>(g_him.base), other = his == 5u ? 6u : 5u;
    uint32_t cell = 0; while (cell < kCells && kCellIds[cell] != his) ++cell;
    if (cell >= kCells) { std::printf("the select: he has no cell of his general's, not asked\n"); return; }
    const uint32_t word = kData + 0x1C0u + 4u * Memory::Read32(0x8083E260u + 4u * 7u);  // the generals who may be chosen
    int asked = 0;
    const auto scene = [&](const char* what, bool open) {
        Clean(); g_functionAt = &FlagFunction; g_scene = std::string("the select, ") + what;
        g_chars[0].unlock = "always"; g_pages.assign(2, {}); g_pages[1].chars = {0};
        g_sel = {}; g_sel.logic = kLogic; g_sel.page[0] = 1; g_selectGate = true; g_vs = {};
        Memory::Write32(kSavePtr, kSave); Memory::Write32(word, open ? 1u << his : 0u);
        Memory::Write32(kLogic + kSlotCell, 0u); Memory::Write32(kLogic + kSlotCell + kSlotStride, cell);
    };
    const auto ask = [&](uint32_t from, uint32_t group, uint32_t bit, uint32_t want) {
        const auto before = g_written; const auto low = g_lowWritten.size();
        CpuContext c{}; c.gpr[1] = kStack; c.gpr[3] = kSave; c.gpr[4] = group; c.gpr[5] = bit; c.lr = from;
        UtageRosterFlagGet_HLE(&c); ++asked;
        char b[120]; std::snprintf(b, sizeof b, "group %u, number %u from %08X: %u, not %u", group, bit, from, uint32_t(c.gpr[3]), want);
        if (uint32_t(c.gpr[3]) != want) Bad("another answer", b);
        for (const auto& [at, v] : g_written) {  // (a call into the game's code leaves its frame below the stack pointer)
            const auto was = before.find(at);
            if ((was == before.end() || was->second != v) && (at >= kStack || at < kStack - 0x100u)) { char w[16]; std::snprintf(w, sizeof w, " at %08X", at); Bad("something is written", std::string(b) + w); }
        }
        if (g_lowWritten.size() != low) Bad("something is written among the game's own data", b);
    };
    const auto both = [&](uint32_t want) { for (const uint32_t from : {kPicture, kPanel}) ask(from, 7u, his, want); };
    scene("his general isn't open", false); both(1u);
    for (const uint32_t from : {0x80191C64u, 0x8019218Cu, 0x802A7128u, 0x802A9E7Cu, 0x80269D14u}) ask(from, 7u, his, 0u);  // whoever else asks
    for (const uint32_t from : {kPicture, kPanel}) { ask(from, 7u, other, 0u); ask(from, 6u, his, 0u); ask(from, 7u, 31u, 0u); }
    scene("his general is open", true); both(1u); ask(kPicture, 7u, other, 0u); ask(0x80191C64u, 7u, his, 1u);
    scene("the cursor on the general himself", false); g_sel.page[0] = 0; Memory::Write32(kLogic + kSlotCell, cell); both(0u);
    scene("an empty cell of his page", false); Memory::Write32(kLogic + kSlotCell, 1u); both(0u);
    scene("the random cell of his page", false); Memory::Write32(kLogic + kSlotCell, kRandomCell); both(0u);
    scene("no cell at all", false); Memory::Write32(kLogic + kSlotCell, 0xFFFFFFFFu); both(0u);
    scene("two players, the other on the general himself", false); g_sel.twoPlayers = true; both(0u);
    scene("two players, the other elsewhere", false); g_sel.twoPlayers = true; Memory::Write32(kLogic + kSlotCell + kSlotStride, cell == 0 ? 1u : 0u); both(1u);
    scene("two players, he is player 2's", false); g_sel.twoPlayers = true; g_sel.page[0] = 0; g_sel.page[1] = 1; Memory::Write32(kLogic + kSlotCell, cell == 0 ? 1u : 0u);
    Memory::Write32(kLogic + kSlotCell + kSlotStride, 0u); both(1u);
    scene("he opens with his general", false); g_chars[0].unlock = "with_base"; both(0u);
    scene("no select of ours", false); g_selectGate = false; both(0u);
    scene("the select is closed", false); g_sel.logic = 0; both(0u);
    scene("a session with a 1.0.9", false); g_mayDiffer = false; both(0u); g_mayDiffer = true;
    scene("another object's flags", false); Memory::Write32(kSavePtr, kSave + 0x100u); both(0u);
    std::printf("the select: %d questions about who may be chosen\n", asked);
    Clean(); g_functionAt = &TheFunction; g_pages.assign(1, {}); g_sel = {}; g_selectGate = false;
}
#endif

int main(int argc, char** argv) {
    if (argc < 4) return 2;
    { std::ifstream in(argv[1], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {});
      auto w = [&](size_t o) { return uint32_t(d[o]) << 24 | uint32_t(d[o + 1]) << 16 | uint32_t(d[o + 2]) << 8 | d[o + 3]; };
      if (d.size() < 256) return 2;
      for (int i = 0; i < 18; ++i) if (const uint32_t at = w(0x48 + 4 * i), n = w(0x90 + 4 * i); n) std::copy_n(d.begin() + w(4 * i), n, g_low.begin() + (at - kLow)); }
    g_lowPristine = g_low;
    { std::ifstream in(argv[2]); std::string l; std::vector<Member>* list = nullptr;
      while (std::getline(in, l)) {
          std::istringstream s(l); std::string k; s >> k;
          if (k == "C") { std::string costume; s >> g_him.key >> g_him.base >> g_costume >> g_him.nameTag >> g_him.dir; }
          else if (k == "F") { std::string p; s >> p; list = &g_files[p]; }
          else if (k == "M" && list != nullptr) {
              Member m; std::string print, asks; s >> std::hex >> m.type >> m.name >> m.print >> asks; g_dti.try_emplace(m.type, 0u);
              for (size_t a = 0; asks != "-" && a < asks.size();) { size_t b = asks.find(',', a); if (b == std::string::npos) b = asks.size(); m.asks.push_back({uint32_t(std::stoul(asks.substr(a, 8), nullptr, 16)), asks.substr(a + 9, b - a - 9)}); g_dti.try_emplace(m.asks.back().first, 0u); a = b + 1; }
              list->push_back(m);
          }
      } }
    g_dti[0x73850D05u] = kDtiArchive; g_dti[0x241F5DEBu] = kDtiTexture; g_costume = g_him.costume = std::max(0, g_costume);
    { char n[8]; std::snprintf(n, sizeof n, "%03d", g_him.base); g_him.plToken = g_pl = std::string("pl") + n; g_him.wpToken = std::string("wp") + n; g_him.wpTag = "w" + g_him.nameTag.substr(1); g_him.tag = "tagtagtag1"; }
    const std::string folder = AsArchive(g_him.dir.substr(11)) + "\\";
    for (const auto& [path, list] : g_files) if (path.compare(0, folder.size(), folder) == 0) { g_him.ownArchives[path.substr(folder.size())] = path; g_him.ownFiles.push_back(path); for (const Member& m : list) g_him.ownNames.insert(Lower(m.name)); }
#if __has_include("utage_roster_given.inc")
    NoteGivesNames(g_him);
    std::printf("%s: %zu files of his own, %s\n", g_him.key.c_str(), g_him.ownFiles.size(), g_him.givesNames ? "the general's names inside: his looks get his own" : "names of his own inside: nothing is changed");
#endif
    CpuContextScope scope(&g_asker); TranslatedFunctionRegistry::Finalize(); g_functionAt = &TheFunction;
    static const RawDispatchRecord s_archive{kArchiveLoad, &ArchiveOriginal, 0, true}, s_member{kMember, &MemberOriginal, 0, true};
    g_archiveLoadOriginal = &s_archive; g_memberOriginal = &s_member;
    if (argc > 5) {  // may a state written by the other version be loaded here?
        std::ifstream in(argv[5], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {}); Clean(); std::string why;
        const bool ok = CarryCheck(d.data(), d.size(), [](uint32_t a) { return Memory::Read32(a); }, why);
        std::printf("the state is %s%s\n", ok ? "taken" : "refused: ", why.c_str()); return ok ? 1 : 0;
    }
    g_out = std::fopen(argv[3], "wb"); if (g_out == nullptr) return 2;
    for (const bool session : {true, false}) {  // with a 1.0.9 first: then nothing is renamed
        g_mayDiffer = !session; g_word = session || !GivesNames() ? "as before" : "FAIL"; Clean(); const std::string s = session ? "session, " : ""; const int before = g_bad;
        Battle(s + "alone", true, false, false, false, 0);
        for (const int costume : {0, 1}) for (const bool first : {true, false}) for (const bool player : {false, true})
            Battle(s + (player ? "the general is player 2" : "the general in the mission") + (first ? ", read first" : ", read after him") + ", costume " + std::to_string(costume + 1), true, true, first, player, costume);
        if (session) { std::printf("in a session with a 1.0.9: %d looks go to the wrong one, as in 1.0.9 itself\n", g_bad - before); g_bad = before; g_kindsOfBad.clear(); }
        else if (!GivesNames()) { std::printf("%d looks go to the wrong one, as before: he is left as he is\n", g_bad - before); g_bad = before; g_kindsOfBad.clear(); }
    }
#if __has_include("utage_roster_given.inc")
    { const int looks = g_bad; g_write = false; g_word = "FAIL"; if (GivesNames()) Twins(); Search(); StatesAndEffects(argc > 4 ? argv[4] : nullptr); Padlock(); std::printf("%d wrong looks, %d other faults\n", looks, g_bad - looks); }
#endif
    std::fclose(g_out);
    for (const auto& [k, n] : g_kindsOfBad) std::printf("  %d times: %s\n", n, k.c_str());
    std::printf("%s: %llu questions, %d wrong\n", g_him.key.c_str(), static_cast<unsigned long long>(g_questions), g_bad);
    std::fflush(stdout); std::_Exit(g_bad ? 1 : 0);
}
