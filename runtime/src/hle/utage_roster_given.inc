// ---- a made character's pieces get his own name while they are read ----
// A character with own_names loads his battle files from his folder, under their own archive names. The packages made in Mod Studio
// ("Buat Karakter") leave the names inside as the disc has them: model\game\pl023\pl023_BM stays that. sResource keeps one piece for
// each name and class, so beside the general himself (partner, enemy, player 2) the file that was read first gave its look to both.
// So the members that carry his general's number get his own name when the loader hands them over (MemberHook), by the rule of the
// converted characters: "plNNN" -> name_tag, "wpNNN" -> "w" + name_tag[1..]. The name keeps its length. Whoever asks for him then
// gets the piece of that name (MapFor), but only if it is there now, looked up in sResource's own table. Hence
//   - a kind that isn't renamed (below), a file he doesn't bring, a save state from before: the game's name, as always;
//   - only his is there and a place asks by the game's name (a scene, a helper outside every context): his (OnlyGiven), as before.
// Looks only: textures, models, effects. Numbers (actorParam), motions and sounds stay shared, and so do the lists some files hold of
// other pieces (rom\player\plNNN\plNNN_b in plNNN.arc: classes and name checksums that keep a skill's pieces loaded, a missing one is 0).
// A model brings its own joints, so a battle beside the general can run otherwise than in 1.0.9: with one of those in a session
// nothing is renamed (CourseMayDiffer), and nothing is found under such a name then either.
// Characters whose files do carry their own names (the converted ones) are left exactly as they are, also the few of their pieces
// with the general's name (event faces and hands). BASARA_ROSTER_GIVE_NAMES=0: off.
constexpr uint32_t kGivenKinds[] = {
    0x58A15856u, 0x241F5DEBu,                            // model, texture
    0x6D5AE854u, 0x4E397417u, 0x276DE8B7u, 0x76042FD2u,  // effects: EFL, EAN, E2D, the collection's list
    0x052CCE4Eu,                                         // the motions' effects (MEF)
};
constexpr uint32_t kGivenCollection = 0x76042FD2u;
bool GivenKind(uint32_t type) { return std::find(std::begin(kGivenKinds), std::end(kGivenKinds), type) != std::end(kGivenKinds); }
void ReplaceAll(std::string& s, const std::string& from, const std::string& to);
// His name for a name of the game's (lower case, '\\'); the same name back when his general's number isn't in it.
std::string OwnNameOf(const Character& c, std::string name) {
    ReplaceAll(name, c.plToken, c.nameTag);
    ReplaceAll(name, c.wpToken, c.wpTag);
    return name;
}
// Decided once, when the roster is read: his files have the general's names inside, and not one name of his own.
void NoteGivesNames(Character& c) {
    c.givesNames = false;
    if (c.nameTag.empty() || c.ownArchives.empty()) return;
    size_t theirs = 0;
    for (const std::string& name : c.ownNames) {
        if (name.find(c.nameTag) != std::string::npos || name.find(c.wpTag) != std::string::npos) return;
        if (name.find(c.plToken) != std::string::npos || name.find(c.wpToken) != std::string::npos) ++theirs;
    }
    c.givesNames = theirs != 0;
}
bool GivingNames() {
    static const bool s_off = [] {
        const char* v = std::getenv("BASARA_ROSTER_GIVE_NAMES");
        return v != nullptr && std::strcmp(v, "0") == 0;
    }();
    return !s_off && NetplayCompat::CourseMayDiffer();
}

// The piece of this class and name (lower case) that sResource has now, 0 = none. Its table, as 0x8072917C searches it: the class's
// hash and the name's crc as one number, shifted by 0..16, the low 11 bits choose a row of four. Reads only.
constexpr uint32_t kPieceRows = 0x4038u, kPieceClass = 0x58u, kPieceName = 0x5Cu;
uint32_t PieceNameKey(const std::string& low) {
    uint32_t crc = 0xFFFFFFFFu;
    for (const char ch : low) {
        crc ^= static_cast<uint8_t>(ch);
        for (int bit = 0; bit < 8; ++bit) crc = (crc >> 1) ^ (0xEDB88320u & (0u - (crc & 1u)));
    }
    return crc;
}
uint32_t LivePiece(uint32_t type, const std::string& low) {
    const uint32_t resource = Guest32(kResourcePtr);
    if (resource == 0 || !Memory::Contains(resource + kPieceRows, 0x8000u)) return 0;
    const uint32_t name = PieceNameKey(low);
    const uint64_t both = uint64_t(type) << 32 | name;
    for (uint32_t shift = 0; shift <= 16u; ++shift) {
        const uint32_t row = resource + kPieceRows + ((static_cast<uint32_t>(both >> shift) & 0x7FFu) << 4);
        for (uint32_t i = 0; i < 4u; ++i) {
            const uint32_t piece = Guest32(row + 4u * i);
            if (piece != 0 && Guest32(piece + kPieceClass) == type && Guest32(piece + kPieceName) == name) return piece;
        }
    }
    return 0;
}
// `own` = OwnNameOf of the name asked for; type = the class's hash (its DTI's +0x1C), 0 = not known.
bool GivenThere(const Character& c, const std::string& own, uint32_t type) {
    return c.givesNames && GivenKind(type) && LivePiece(type, own) != 0;
}
uint32_t ClassOf(uint32_t dti) { return dti != 0 ? Guest32(dti + 0x1Cu) : 0u; }

// The game's name is asked for, nobody has it, and a picked character's own piece of that name is there.
bool OnlyGiven(const std::string& asked, uint32_t type, std::string& own) {
    if (!GivenKind(type)) return false;
    std::string key = Lower(asked);
    std::replace(key.begin(), key.end(), '/', '\\');
    for (const int n : g_pick) {
        if (n < 0 || !g_chars[static_cast<size_t>(n)].givesNames) continue;
        const std::string his = OwnNameOf(g_chars[static_cast<size_t>(n)], key);
        if (his == key || !GivenThere(g_chars[static_cast<size_t>(n)], his, type)) continue;
        if (LivePiece(type, key) != 0) return false;
        own = his;
        return true;
    }
    return false;
}

// The character whose own battle file this is, if its members get his name; -1 none.
int GivesNamesIn(const std::string& path) {
    if (!GivingNames()) return -1;
    const std::string low = Lower(path);
    for (size_t n = 0; n < g_chars.size(); ++n) {
        if (!g_chars[n].givesNames) continue;
        for (const auto& [asked, own] : g_chars[n].ownArchives) {
            if (own == low) return static_cast<int>(n);
        }
    }
    return -1;
}
// What a member of such a file is called; "" = as it is. Only the number's letters change, the rest keeps its capitals.
std::string GivenMember(const Character& c, const std::string& name, uint32_t type) {
    if (!GivenKind(type)) return {};
    const std::string low = Lower(name), own = OwnNameOf(c, low);
    if (own == low || own.size() != name.size()) return own != low ? own : std::string();
    std::string given = name;
    for (size_t i = 0; i < given.size(); ++i) {
        if (own[i] != low[i]) given[i] = own[i];
    }
    return given;
}
// A save state with such pieces in it: an app that doesn't know their names would find nothing under the game's.
bool GivenInMemory() {
    for (const int n : g_pick) {
        if (n < 0 || !g_chars[static_cast<size_t>(n)].givesNames) continue;
        const Character& c = g_chars[static_cast<size_t>(n)];
        for (const std::string& name : c.ownNames) {
            const std::string own = OwnNameOf(c, name);
            if (own == name) continue;
            for (const uint32_t type : kGivenKinds) {
                if (LivePiece(type, own) != 0) return true;
            }
        }
    }
    return false;
}
