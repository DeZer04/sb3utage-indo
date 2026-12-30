// ---- for whom is this request? ----
// An extra character has the number of the general he is built on, and so have all names the game makes from it. The one who asks
// tells which of the two is meant: a player's slot, an actor, the scene that is played, the file being unpacked. "No other actor of
// that number lives" does not: the mission's own list loads the enemy 宗茂 before his actor exists, and would bring him the files
// of an extra character who fights against him. Places the game asks from (run\files, 1025 logs):
//   0x800836E8 / 0x80083750 / 0x806CBBFC / 0x806D573C  names inside a file being unpacked: whose file it is
//   0x80015958 / 0x80015984  the battle's talk: always by player 1's number (0x800ECBB4(sMediator, 0))
//   0x8001DA9C / 0x8001DB30  the scene loader's 0x8001D8BC: the player slot in r26
//   0x800E6F48               the mission's own list of generals (0x800CC918): enemies and allies, never a player
//   0x8000B5E0               the weapons that list of the mission names (its records' +8), read ahead in the same step (0x800CC904)
//   0x801B4248..0x801B7100, 0x800C864C < 0x801B4940  the actors of a scene and their weapons: whose scene it is
//   0x800C842C < 0x800C86B8  the same request again, one function deeper (WeaponEffectFrame): as 0x800C864C
//   0x800C842C < 0x8009956C  the effects of a motion: his records name his own collection (PatchMef), so this number is the game's
//   0x802FCC58..0x802FF670, 0x80551378, 0x805513DC, 0x800C864C < 0x802FE358 / 0x802FE38C  a page's model: its slot (PreviewCharacter)
//   0x800FDBDC..0x800FE200, 0x8001C57C..0x8001CBBC  the players' files: their slot (PreloadCharacter)
// Everything else is told by the context (an actor's own calls) or by the tables of the records (PairAsks, AloneAsks).

// The effects of a weapon: 0x800C8558 asks for their file itself (0x800C864C) and once more through 0x800C83A8 (0x800C842C). The
// frame of the one who called 0x800C8558 (its return address at +4), 0: no such request. Until 26 Dec 2026 the second one was not
// known: with an extra character and his general as the two players it got the general's file, and 宗茂's lightning played on
// Azai's weapon in the preparation. As before in a co-op session with a 1.0.9.
uint32_t WeaponEffectFrame(const CpuContext* ctx) {
    const uint32_t lr = static_cast<uint32_t>(ctx->lr);
    const uint32_t up = Guest32(static_cast<uint32_t>(ctx->gpr[1]));
    if (lr == 0x800C864Cu) return up;
    return lr == 0x800C842Cu && Guest32(up + 4u) == 0x800C86B8u && NetplayCompat::CourseMayDiffer() ? Guest32(up) : 0u;
}

// The one in a player slot, for a name he would bring under his own: else it is the game's.
int SlotPlays(uint32_t slot) {
    const int n = slot < 2u ? g_pick[slot] : -1;
    return n >= 0 && !g_chars[static_cast<size_t>(n)].nameTag.empty() ? n : kPlaysBase;
}
// An archive of the general's own that an extra character's fighter loads because he brings none: what it names is meant for him.
std::unordered_map<std::string, int> g_borrowed;
std::string AsArchive(const std::string& name) {
    std::string key = Lower(name);
    std::replace(key.begin(), key.end(), '/', '\\');
    return key;
}
bool LaidOverFor(const Character& c, const std::string& key) {
    std::string file = key + ".arc";
    std::replace(file.begin(), file.end(), '\\', '/');
    if (std::find(c.files.begin(), c.files.end(), file) == c.files.end()) return false;
    const int theirs = FstEntry("nativeWii/" + file), own = FstEntry(c.dir + "/" + file);
    return std::any_of(g_swapped.begin(), g_swapped.end(), [&](const auto& s) {
        return s.first == static_cast<uint32_t>(theirs) && s.second == static_cast<uint32_t>(own);
    });
}
// Whose content an archive has: a character's, kPlaysBase = the game's, -1 = can't be told (none of the game's files). An archive of
// the game's names the game's own generals, whether one of them is there yet or not: rom\enemy\mNNN brings the enemy general whole
// (m001 0, m004 1, m010 / m033 / m044 5, m038 16), before the mission's list or an actor tells of him, and what its materials, effects
// and sounds are given then they keep.
int ContentOf(const std::string& path) {
    const std::string key = AsArchive(path);
    if (key.compare(0, 7, "roster\\") == 0) {
        for (size_t n = 0; n < g_chars.size(); ++n) {
            const std::string dir = OwnPath(g_chars[n], "");
            if (key.compare(0, dir.size(), dir) == 0) return static_cast<int>(n);
        }
        return -1;
    }
    if (key.compare(0, 9, "rom\\demo\\") == 0) {
        const int d = DemoOwnerNow();
        return d >= 0 ? d : kPlaysBase;
    }
    for (const int n : g_pick) {
        if (n >= 0 && LaidOverFor(g_chars[static_cast<size_t>(n)], key)) return n;
    }
    if (const auto b = g_borrowed.find(key); b != g_borrowed.end()) return b->second;
    int id = -1;
    if (std::sscanf(key.c_str(), "rom\\player\\pl%3d\\", &id) == 1) return kPlaysBase;
    return key.compare(0, 4, "rom\\") == 0 ? kPlaysBase : -1;
}

int ForWhom(const CpuContext* ctx, uint32_t lr, uint32_t caller, const char*& how) {
    const uint32_t weapon = WeaponEffectFrame(ctx);
    if (weapon != 0) caller = Guest32(weapon + 4u);
    if (weapon == 0) switch (lr) {
        case 0x800836E8u: case 0x80083750u: case 0x806CBBFCu: case 0x806D573Cu: {
            const ArchiveLoad* load = CurrentArchive();
            how = "a name inside a file";
            return load != nullptr ? load->content : -1;
        }
        case 0x80015958u: case 0x80015984u: how = "the battle's talk, player 1"; return SlotPlays(0);
        case 0x8001DA9Cu: case 0x8001DB30u: how = "the scene loader's slot"; return SlotPlays(static_cast<uint32_t>(ctx->gpr[26]));
        case 0x800E6F48u: how = "the mission's own list"; return kPlaysBase;
        case 0x8000B5E0u: how = "the mission's own weapons"; return kPlaysBase;
        case 0x800C842Cu:
            how = "a motion's effects";
            if (caller != 0x8009956Cu) return -1;
            for (const int n : g_pick) {
                if (n >= 0 && !g_chars[static_cast<size_t>(n)].nameTag.empty() && g_chars[static_cast<size_t>(n)].collection < 0) return -1;
            }
            return kPlaysBase;
        default: break;
    }
    if ((lr >= 0x801B4248u && lr <= 0x801B7100u) || (weapon != 0 && caller == 0x801B4940u)) {
        how = "a scene";
        const int d = DemoOwnerNow();
        return d >= 0 ? d : kPlaysBase;
    }
    return -1;
}

// BASARA_ROSTER_FILELOG=1 (tests): every request that has to do with a picked character's number, once per mission and situation:
// asked for, by which place, for whom, by which rule, and what was given. The form is fixed (v=1; other tools read it): fields
// "name=value" separated by " | ", always all of them and in this order.
bool FileLogOn() {
    static const bool s_on = EnvOn("BASARA_ROSTER_FILELOG");
    return s_on;
}
int g_menuWho = -1;                    // the same for a menu's file (MenuRequest)
const char* g_menuHow = nullptr;
struct RosterObject;
RosterObject* FindRosterObject(uint32_t self);
int CharacterOfObject(const RosterObject* o);
// Only for that log: nothing told the owner; whose fighter's function asks? The first fighter's address in the registers a function
// keeps, then in the frames of its callers. kPlaysBase = the general's, a character = his (then a rule is missing), -1 = none.
int FighterAsks(const CpuContext* ctx) {
    const auto whose = [](uint32_t word) {
        if (word < 0x80000000u) return -1;
        if (const RosterObject* o = FindRosterObject(word)) return CharacterOfObject(o);
        for (const int n : g_pick) {
            if (n >= 0 && IsVanillaActor(g_chars[static_cast<size_t>(n)].base, word)) return kPlaysBase;
        }
        return -1;
    };
    for (int r = 31; r >= 14; --r) {
        if (const int w = whose(static_cast<uint32_t>(ctx->gpr[r])); w != -1) return w;
    }
    uint32_t at = static_cast<uint32_t>(ctx->gpr[1]);
    for (int frame = 0; frame < 6; ++frame) {
        const uint32_t up = Guest32(at);
        if (up <= at || up - at > 0x800u) break;
        for (uint32_t a = up - 4u; a > at + 4u; a -= 4u) {
            if (const int w = whose(Guest32(a)); w != -1) return w;
        }
        at = up;
    }
    return -1;
}
const char* g_uiHow = nullptr;  // how OwnUiRequest / DemoRequest told whose a picture or a scene is; nullptr = none of theirs
std::unordered_map<const CpuContext*, std::string> g_given;  // only while that log is on: the name CallWithName gave last
struct FileNote {
    CpuContext* ctx;
    std::string asked;
    uint32_t lr = 0, caller = 0, dti = 0;
    int who = -1, fighter = -1, menuWho = -1;
    const char* how = "not told";
    const char* menuHow = nullptr;
    bool on = false, logging = false;
    std::string outer;
    FileNote(CpuContext* c, std::string name, uint32_t place, uint32_t up) : ctx(c), asked(std::move(name)), lr(place), caller(up) {
        on = FileLogOn() && (g_pick[0] >= 0 || g_pick[1] >= 0);
        if (!on) return;
        logging = true;
        dti = static_cast<uint32_t>(c->gpr[4]);
        fighter = FighterAsks(c);
        g_menuWho = -1;
        g_menuHow = nullptr;
        if (const auto g = g_given.find(c); g != g_given.end()) {  // this request is made while another one loads: that one's stays
            outer = g->second;
            g_given.erase(g);
        }
    }
    ~FileNote() {
        if (!logging) return;
        if (on) Write();
        if (outer.empty()) g_given.erase(ctx);
        else g_given[ctx] = outer;
    }
    void Write() {
        if (who == -1 && std::strcmp(how, "not told") == 0) {
            if (menuHow != nullptr) {
                who = menuWho;
                how = menuHow;
            } else if (fighter == kPlaysBase) {
                who = kPlaysBase;
                how = "the general's own fighter asks";
            } else if (fighter >= 0) {
                how = "not told, but his own fighter asks";
            }
        }
        const auto g = g_given.find(ctx);
        const std::string given = g != g_given.end() ? g->second : asked;
        const std::string low = Lower(asked);
        bool his = Lower(given) != low;
        bool general = false;
        for (const int n : g_pick) {
            if (n < 0) continue;
            const Character& c = g_chars[static_cast<size_t>(n)];
            char number[8];
            std::snprintf(number, sizeof(number), "%03d", c.base);
            his = his || low.find(number) != std::string::npos || LaidOverFor(c, AsArchive(asked));
            if (VanillaAlive(c.base) || MissionHas(c.base)) general = true;
        }
        if (!his) return;
        const uint32_t mediator = Guest32(kMediatorPtr);
        std::string laid = "-";
        for (const int n : g_pick) {
            if (n >= 0 && laid == "-" && LaidOverFor(g_chars[static_cast<size_t>(n)], AsArchive(asked))) laid = g_chars[static_cast<size_t>(n)].key;
        }
        const std::string whose = who == kPlaysBase ? "general" : who >= 0 ? g_chars[static_cast<size_t>(who)].key : "-";
        char head[96], at[96];
        std::snprintf(head, sizeof(head), "v=1 | mission=%d | mode=%d | general=%s", mediator != 0 ? static_cast<int>(Guest32(mediator + kMissionId)) : -1,
                      mediator != 0 ? static_cast<int>(Guest32(mediator + kMode)) : -1, general ? "yes" : "no");
        std::snprintf(at, sizeof(at), " | at=%08X<%08X | dti=%08X", lr, caller, dti);
        const std::string line = std::string(head) + " | p1=" + PickName(g_pick[0]) + " | p2=" + (TwoPlayers(mediator) || TagPlays(mediator) ? PickName(g_pick[1]) : "nobody") + " | asked=" + asked + at +
                                 " | whose=" + whose + " | rule=" + how + " | given=" + given + " | laid=" + laid + " | there=" + (ctx->gpr[3] != 0 ? "1" : "0");
        static std::unordered_set<std::string> s_seen;
        if (s_seen.size() < 60000 && s_seen.insert(line).second) RT_LOGF(RT_TAG_MOD, "roster-file: %s\n", line.c_str());
    }
};
