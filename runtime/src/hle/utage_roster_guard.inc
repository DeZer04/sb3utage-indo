// ---- the last guard: whose records are these? ----
// Before an extra character's records go to the side file and his general's back into the save, both have to be who they should be.
// Not the pick of that moment says it but a mark that travels with the bytes: six bytes of the equipment record that the game's
// copiers (0x80108AEC) leave out and its save file doesn't hold, weapon entries 0 and 1, +0xD..+0xF: a sign, a hash of the
// owner's name, a check byte. It is put on when a record is taken from its keeper (the save's place, the side file's entry), and
// again by whoever earns something in the place (GuardEarned): the general who plays on with an extra character's records makes
// them his. Records without a mark come from an older app and are taken as they are, once. A level or an experience below the
// last good one is the second sign. When anything disagrees neither of the two is written, both keepers have their last good
// record, and the log has one FAULT line.
struct GuardGood {
    uint32_t level = 0, exp = 0;
};
struct GuardPlace {
    std::vector<uint8_t> records;
    std::vector<uint32_t> bits;
};
std::map<std::string, GuardGood> g_guardGood;  // level and experience as last taken from the keeper or given to him
std::map<int, GuardPlace> g_guardGeneral;      // a general's last good record, by number
uint32_t g_guardFaults = 0;
bool g_guardProgress = true;  // (the offline proof's records go up and down)

std::string GuardKey(int n, int base) { return n >= 0 ? SideKey(n) : "general#" + std::to_string(base); }
constexpr uint32_t kMarkAt[6] = {0xDu, 0xEu, 0xFu, 0x31u, 0x32u, 0x33u};  // in EquipmentData_H
std::array<uint8_t, 6> GuardMark(const std::string& key) {
    uint32_t h = 0x811C9DC5u;
    for (const char c : key) h = (h ^ static_cast<uint8_t>(c)) * 0x01000193u;
    const uint8_t b[4] = {static_cast<uint8_t>(h >> 24), static_cast<uint8_t>(h >> 16), static_cast<uint8_t>(h >> 8), static_cast<uint8_t>(h)};
    return {0x5B, b[0], b[1], b[2], b[3], static_cast<uint8_t>(b[0] ^ b[1] ^ b[2] ^ b[3] ^ 0xA7)};
}
void GuardStamp(std::vector<uint8_t>& records, const std::string& key) {
    const auto mark = GuardMark(key);
    for (size_t i = 0; i < mark.size(); ++i) records[kRecords[0].size + kMarkAt[i]] = mark[i];
}
void GuardClear(std::vector<uint8_t>& records) {
    for (const uint32_t at : kMarkAt) records[kRecords[0].size + at] = 0;
}
std::array<uint8_t, 6> GuardMarkOf(const std::vector<uint8_t>& records) {
    std::array<uint8_t, 6> m{};
    for (size_t i = 0; i < m.size(); ++i) m[i] = records[kRecords[0].size + kMarkAt[i]];
    return m;
}
bool GuardMarked(const std::array<uint8_t, 6>& m) { return m[0] == 0x5B && (m[1] ^ m[2] ^ m[3] ^ m[4] ^ 0xA7) == m[5]; }
std::string GuardOwner(const std::array<uint8_t, 6>& m) {
    if (!GuardMarked(m)) return "nobody";
    for (size_t n = 0; n < g_chars.size(); ++n) {
        if (GuardMark(SideKey(static_cast<int>(n))) == m) return g_chars[n].key;
    }
    for (int b = 0; b < kBaseCount; ++b) {
        if (GuardMark(GuardKey(-1, b)) == m) return "general " + std::to_string(b);
    }
    return "somebody unknown";
}
GuardGood GuardProgress(const std::vector<uint8_t>& records, const Stash* s) {
    const auto word = [](const uint8_t* p) { return uint32_t(p[0]) << 24 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 8 | p[3]; };
    const uint8_t* p = s != nullptr && s->levelShown ? s->realLevelExp : records.data() + 4;
    return {word(p), word(p + 4)};
}
void GuardFault(const char* when, const std::string& why, const char* then = "neither of the two is written, both keep their last good records") {
    if (++g_guardFaults > 40) return;
    RT_LOGF(RT_TAG_MOD, "roster: FAULT: the last guard (%s): %s: %s\n", when, why.c_str(), then);
}

// Taken from the keeper: marked from here on. False (and a FAULT line): the keeper already had another's.
bool GuardTaken(std::vector<uint8_t>& records, int n, int base, const Stash* s, const char* when, const char* then = "his last good ones are taken when there are any") {
    const std::string key = GuardKey(n, base);
    const auto mark = GuardMarkOf(records);
    if (GuardMarked(mark) && mark != GuardMark(key)) {
        GuardFault(when, "the records kept for " + (n >= 0 ? g_chars[static_cast<size_t>(n)].key : GuardOwner(GuardMark(key))) + " are those of " + GuardOwner(mark), then);
        return false;
    }
    GuardStamp(records, key);
    g_guardGood[key] = GuardProgress(records, s);
    return true;
}
// An extra character's entry of the side file with another's mark: no way to it is known, but every save of his would be refused from
// then on. The entries as they are are kept, he gets his own out of the newest good copy that has it, else what the entry holds is
// his from now on; the next save writes it.
void GuardEntry(int n, const char* when) {
    const auto entry = g_side.find(SideKey(n));
    const size_t size = RecordBytes() + BitCount();
    if (entry == g_side.end() || entry->second.size() != size) return;
    const auto mine = GuardMark(SideKey(n));
    const auto others = [&](const std::vector<uint8_t>& e) { const auto m = GuardMarkOf(e); return GuardMarked(m) && m != mine; };
    if (!others(entry->second)) return;
    const std::string whose = GuardOwner(GuardMarkOf(entry->second));
    const fs::path share = SidePath().parent_path();
    std::error_code ec;
    const std::string kept = RosterSide::KeepAside(share, "damaged", RosterSide::Whole(g_side), ec);
    std::string then = "his from now on";
    for (const auto& c : RosterSide::GoodCopies(SideCopies(share), size)) {
        const auto e = c.entries.find(SideKey(n));
        if (e == c.entries.end() || others(e->second)) continue;
        entry->second = e->second;
        then = "his own taken from " + c.file.filename().string();
        break;
    }
    GuardStamp(entry->second, SideKey(n));
    GuardFault(when, "the entry of " + g_chars[static_cast<size_t>(n)].key + " is marked as " + whose + "'s", (then + "; the entries before it kept as " + (kept.empty() ? "nothing" : kept)).c_str());
}
// The general's, out of his place. Another's there: his last good ones instead, when this session has them.
void GuardGeneral(std::vector<uint8_t>& records, std::vector<uint32_t>& bits, int base, const char* when) {
    if (GuardTaken(records, -1, base, nullptr, when)) {
        g_guardGeneral[base] = {records, bits};
    } else if (const auto good = g_guardGeneral.find(base); good != g_guardGeneral.end()) {
        records = good->second.records;
        bits = good->second.bits;
    }
}
// What speaks against giving `records` to that keeper; empty: nothing.
std::string GuardCheck(const std::vector<uint8_t>& records, int n, int base, const Stash* s) {
    const std::string key = GuardKey(n, base), name = n >= 0 ? g_chars[static_cast<size_t>(n)].key : "general " + std::to_string(base);
    const auto mark = GuardMarkOf(records);
    if (mark != GuardMark(key)) return "what would go to " + name + " is marked as " + GuardOwner(mark) + "'s";
    const auto good = g_guardGood.find(key);
    const GuardGood now = GuardProgress(records, s);
    // The experience decides: a level too high for it (a cheat code of the player's that writes the level alone) is put right by the
    // game's own result page, and that is no fall.
    if (g_guardProgress && good != g_guardGood.end() &&
        (now.exp < good->second.exp || (now.exp == good->second.exp && now.level < good->second.level))) {
        return name + " would fall from level " + std::to_string(good->second.level) + ", experience " + std::to_string(good->second.exp) + " to " +
               std::to_string(now.level) + ", " + std::to_string(now.exp);
    }
    return {};
}
void GuardWritten(const std::vector<uint8_t>& records, int n, int base, const Stash* s) { g_guardGood[GuardKey(n, base)] = GuardProgress(records, s); }

// One extra character in his general's place: both for their keepers, his to the side file's entry. False: he is not packed; the
// general's own (s.records) go back all the same.
bool GuardedPack(const Stash& s, uint32_t save, const char* when) {
    std::vector<uint8_t> records;
    std::vector<uint32_t> bits;
    ReadPlace(save, s.base, records, bits, save + kFlagWords);
    std::string why = GuardCheck(records, s.n, s.base, &s);
    if (why.empty()) why = GuardCheck(s.records, -1, s.base, nullptr);
    if (!why.empty()) {
        GuardFault(when, why);
        return false;
    }
    Pack(s, records, bits);
    GuardWritten(records, s.n, s.base, &s);
    static int s_seen = 0;
    if (++s_seen <= 20) {
        const GuardGood now = GuardProgress(records, &s);
        RT_LOGF(RT_TAG_MOD, "roster: the last guard (%s): the records are %s's (level %u, experience %u), general %d has his own back\n", when,
                g_chars[static_cast<size_t>(s.n)].key.c_str(), now.level, now.exp, s.base);
    }
    return true;
}

// Somebody earned something in general `id`'s place while an extra character's records are in it: they are now of the one who plays
// in that slot, whoever that is.
void GuardEarned(uint32_t save, uint32_t id, uint32_t slot) {
    const auto s = std::find_if(g_stash.begin(), g_stash.end(), [&](const Stash& x) { return static_cast<uint32_t>(x.base) == id && x.n >= 0; });
    const uint32_t mediator = Guest32(kMediatorPtr);
    if (s == g_stash.end() || slot > 1u || mediator == 0 || Guest32(mediator + kPlayerId + 4u * slot) != id) return;
    if (slot == 1u && !TwoPlayers(mediator) && Guest32(mediator + kMode) != 3u) return;
    const int pick = g_pick[slot] >= 0 ? g_pick[slot] : g_heldPick[slot];
    const int n = pick >= 0 && static_cast<uint32_t>(g_chars[static_cast<size_t>(pick)].base) == id ? pick : -1;
    const auto mark = GuardMark(GuardKey(n, static_cast<int>(id)));
    const uint32_t place = save + kRecords[1].offset + id * kRecords[1].size;
    for (size_t i = 0; i < mark.size(); ++i) Memory::Write8(place + kMarkAt[i], mark[i]);
    if (n == s->n) return;
    static int s_seen = 0;
    if (++s_seen <= 10) {
        RT_LOGF(RT_TAG_MOD, "roster: the last guard: player %u (%s) earned something with %s's records\n", slot + 1u,
                n >= 0 ? g_chars[static_cast<size_t>(n)].key.c_str() : "the general himself", g_chars[static_cast<size_t>(s->n)].key.c_str());
    }
}
