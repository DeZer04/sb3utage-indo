// ---- two contents under one name ----
// The menus keep one file per name while somebody uses it. The files of both players' numbers that the scene of the preparation loads
// (tenka_plNNN: the header's name, the army, the small face) stay until it is left: after a battle with an extra character they are his,
// laid over the general's. When his general is chosen as the partner then, or only stands in the list of the companions, the game gave him
// the extra character's name and face (seen 28 Dec 2026: Yukimura in the list with Katsuie's face, and his equipment page with Katsuie's
// name), and the other way round. tenka\friend, the faces of all companions, comes after them, and a name that is there already is not read
// again. So a file that is wanted with another content than the loaded one is loaded beside it, by a path that says the same (".\" before
// the file, once more for each content) and with names of its own inside, and who asks for a picture gets the one of the person he means.
// The same for an army's name, which its other generals bring too. Only in the preparation: a battle, its pause page and its result pages
// load their files anew each time. While the loaded one is the right one its name stays as it is. Not in a co-op session with a 1.0.9.
std::unordered_map<std::string, int> g_menuContent;  // a menu file by the game's name -> whose content was loaded by it last
bool g_apart = false;                                // something was loaded beside another: the pictures' requests are looked at
int BriefingEntry(const CpuContext* ctx);            // (below) the general whose header asks for his army's name, -1 not told
bool Preparing() { return g_menuManager != 0 && Guest32(g_menuManager) == kTenkaManagerVtable; }
int MenuFileNumber(const std::string& key) {         // the general's number of a file of the preparation that an extra character brings, else -1
    if (key.find("\\tenka\\") == std::string::npos) return -1;  // (pause\waza_plNNN and result\plNNN are other pages')
    for (const Character& c : g_chars) {
        if (c.menuArchives.count(key) != 0) return c.base;
    }
    return -1;
}
int MenuContentNow(const std::string& key) {         // whose content the game's name of a menu file gives now
    for (const int n : g_pick) {
        if (n >= 0 && LaidOverFor(g_chars[static_cast<size_t>(n)], key)) return n;
    }
    return kPlaysBase;
}
int MenuPictureNumber(const std::string& key) {  // the same of something inside such a file or among the companions
    for (const Character& c : g_chars) {
        if (c.menuNames.count(key) != 0) return c.base;
    }
    int id = -1;
    for (const char* part : {"\\cp_face_msg_", "\\cp_name_pl_"}) {
        const size_t at = key.find(part);
        if (at != std::string::npos && std::sscanf(key.c_str() + at + std::strlen(part), "%3d_", &id) == 1 &&
            std::any_of(g_chars.begin(), g_chars.end(), [&](const Character& c) { return c.base == id; })) {
            return id;
        }
    }
    return -1;
}
std::string ApartPrefix(int whose) { return whose >= 0 ? MenuPrefix(g_chars[static_cast<size_t>(whose)]) : "game\\"; }
std::string ApartPath(const std::string& asked, int whose) {
    const size_t at = asked.rfind('\\');
    if (at == std::string::npos) return asked;
    std::string same = ".\\";
    for (int i = 0; whose >= 0 && i <= whose; ++i) {
        if (g_chars[static_cast<size_t>(i)].base == g_chars[static_cast<size_t>(whose)].base) same += ".\\";
    }
    return asked.substr(0, at + 1) + same + asked.substr(at + 1);
}
// Whose content a path made by ApartPath brings (`plain`: the path without it), -1: an ordinary path.
int ApartOf(const std::string& path, std::string& plain) {
    plain = path;
    int times = 0;
    for (size_t at; (at = plain.find("\\.\\")) != std::string::npos; ++times) plain.erase(at, 2);
    if (times == 0) return -1;
    if (times == 1) return kPlaysBase;
    const int base = MenuFileNumber(AsArchive(plain));
    for (size_t n = 0; n < g_chars.size(); ++n) {
        if (g_chars[n].base == base && --times == 1) return static_cast<int>(n);
    }
    return -1;
}
// The one of `whose` (an extra character, kPlaysBase) under this name; false: what the game's name gives is right, or there is no other.
template <typename Fn>
bool Apart(CpuContext* ctx, Fn fn, const std::string& asked, int whose) {
    if (!Preparing() || g_memberOriginal == nullptr || (whose < 0 && whose != kPlaysBase) || !NetplayCompat::CourseMayDiffer()) return false;
    const uint32_t dti = static_cast<uint32_t>(ctx->gpr[4]), place = static_cast<uint32_t>(ctx->lr) - 4u;
    if (place == 0x806DB8BCu || place == 0x806DB8E8u) return false;  // a picture asks for its palette by its own name
    std::string given;
    uint32_t found = 0;
    if (dti == kDtiArchive) {
        const auto held = g_menuContent.find(AsArchive(asked));
        if (held == g_menuContent.end() || held->second == whose) return false;
        given = ApartPath(asked, whose);
        g_apart = true;
    } else {
        if (!g_apart) return false;
        given = ApartPrefix(whose) + asked;
        found = CallWithString(ctx, kFindLoaded, given, {static_cast<uint32_t>(ctx->gpr[3]), dti}, {});
        if (found == 0) return false;
    }
    static std::unordered_set<std::string> s_seen;
    if (s_seen.size() < 80 && s_seen.insert(given).second) {
        RT_LOGF(RT_TAG_MOD, "roster: apart: %s of %s: %s (LR %08X)\n", asked.c_str(), whose >= 0 ? PickName(whose) : "the general", given.c_str(), place + 4u);
    }
    uint32_t args[8];
    for (int i = 0; i < 8; ++i) args[i] = static_cast<uint32_t>(ctx->gpr[3 + i]);
    const auto lr = ctx->lr;
    CallWithName(ctx, fn, given);
    if (found != 0) Call(ctx, kReleaseLoaded, {found});  // the reference of the search
    if (ctx->gpr[3] != 0) return true;
    for (int i = 0; i < 8; ++i) ctx->gpr[3 + i] = args[i];
    ctx->lr = lr;
    return false;
}
// A request of the preparation that nobody else has told: a file is meant as it lies on the disc now, a picture for the player of that
// number, else for the general. A pair of one number is told by its own rules (MenuRequest).
template <typename Fn>
bool ApartRequest(CpuContext* ctx, Fn fn) {
    if (g_menuContent.empty() || !Preparing()) return false;
    const bool archive = static_cast<uint32_t>(ctx->gpr[4]) == kDtiArchive;
    if (!archive && !g_apart) return false;
    const std::string asked = GuestCString(static_cast<uint32_t>(ctx->gpr[5])), key = AsArchive(asked);
    const int number = archive ? MenuFileNumber(key) : MenuPictureNumber(key);
    if (number < 0 || number == PairBase()) return false;
    int whose = kPlaysBase;
    for (const int n : g_pick) {
        if (whose == kPlaysBase && n >= 0 && g_chars[static_cast<size_t>(n)].base == number) whose = n;
    }
    // an army has more generals than this one: his own is meant on his own header, and elsewhere (the flags) when he leads
    if (whose >= 0 && (key.find("\\army\\army_") != std::string::npos || key.find("\\flag\\flag-") != std::string::npos)) {
        const int entry = BriefingEntry(ctx);
        if (entry >= 0 ? entry != number : whose != g_pick[0]) whose = kPlaysBase;
    }
    return Apart(ctx, fn, asked, archive ? MenuContentNow(key) : whose);
}
// The general's own face or name in the preparation, whoever else of his number plays. False: not there, it goes on as before.
template <typename Fn>
bool TheGenerals(CpuContext* ctx, Fn fn, const std::string& asked) {
    if (!Preparing()) return false;
    if (!Apart(ctx, fn, asked, kPlaysBase)) fn(ctx);
    return true;
}
// The name a member gets while such a file is unpacked, and a picture of the companions or of another general of the same army (`companions`)
// whose name is there already; empty: its own.
std::string ApartMember(CpuContext* ctx, int whose, int number, bool companions, const std::string& name) {
    const std::string key = Lower(name);
    if (whose != -1) {
        if (number < 0 || !MenuNameOf(key, number)) return {};
    } else if (companions) {
        if (MenuPictureNumber(key) < 0) return {};
        const uint32_t found = CallWithString(ctx, kFindLoaded, name, {Guest32(kResourcePtr), kDtiTexture}, {});
        if (found == 0) return {};
        Call(ctx, kReleaseLoaded, {found});
        g_apart = true;
        whose = kPlaysBase;
    } else {
        return {};
    }
    const std::string own = ApartPrefix(whose) + name;
    return own.size() <= 63u ? own : std::string();
}
