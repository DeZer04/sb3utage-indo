#pragma once

// The extra characters' side file (share/roster_h.bin, hle/utage_roster.cpp): what doesn't need the game's memory.

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <map>
#include <string>
#include <system_error>
#include <thread>
#include <vector>

#include <fcntl.h>
#ifdef _WIN32
#include <io.h>
#else
#include <unistd.h>
#endif

namespace RosterSide {

// "<key>" -> its records, "<key>#equip" / "<key>#costume" -> its marks, "quest#<n>" -> whose run 日本遊戯 n is, "last#pick" -> who was chosen last
// (for a load), "last#player1" / "last#player2" -> the same for each player (for the select).
using Entries = std::map<std::string, std::vector<uint8_t>>;

// A character's progress is kept under "<mod id>/<character id>". The packages of the closed tests have "-local" at the end
// of their mod id (azai-local/azai, released: azai/azai). It is one character with one progress, whichever package is on:
// both use the released one's entry.
inline std::string Key(const std::string& key) {
    constexpr size_t kLocal = 6;  // "-local"
    const size_t slash = key.find('/');
    if (slash == std::string::npos || slash <= kLocal || key.compare(slash - kLocal, kLocal, "-local") != 0) return key;
    return key.substr(0, slash - kLocal) + key.substr(slash);
}

// The entry `from` and its marks over `to`'s.
inline void Copy(Entries& side, const std::string& from, const std::string& to) {
    const auto mine = [](const std::string& name, const std::string& key) {  // not azai/azai2
        return name.compare(0, key.size(), key) == 0 && (name.size() == key.size() || name[key.size()] == '#');
    };
    Entries copied;
    for (const auto& [name, bytes] : side) {
        if (mine(name, from)) copied[to + name.substr(from.size())] = bytes;
    }
    for (auto it = side.begin(); it != side.end();) it = mine(it->first, to) ? side.erase(it) : std::next(it);
    side.merge(copied);
}

// Level and experience (PlayerData_H +4, +8) as one number.
inline uint64_t Progress(const std::vector<uint8_t>& record) {
    uint64_t v = 0;
    for (size_t i = 4; i < 12; ++i) v = v << 8 | (i < record.size() ? record[i] : 0u);
    return v;
}

inline std::vector<std::string> LocalKeys(const Entries& side) {
    std::vector<std::string> keys;
    for (const auto& [name, bytes] : side) {
        if (name.find('#') == std::string::npos && Key(name) != name) keys.push_back(name);
    }
    return keys;
}

// After reading: a test package's entry becomes the character's when he has none, or when it is at least as far (an app
// from before this rule played on with it). Returns the characters taken over, for the log.
inline std::vector<std::string> Join(Entries& side) {
    std::vector<std::string> taken;
    for (const std::string& local : LocalKeys(side)) {
        const std::string key = Key(local);
        const auto own = side.find(key);
        if (own != side.end() && (own->second == side[local] || Progress(own->second) > Progress(side[local]))) continue;
        Copy(side, local, key);
        taken.push_back(key);
    }
    return taken;
}

// Before writing: the test packages' entries (those in the file and those `playing`) say the same, so an older app that
// only knows them loses nothing either.
inline void Mirror(Entries& side, const std::vector<std::string>& playing) {
    std::vector<std::string> locals = LocalKeys(side);
    locals.insert(locals.end(), playing.begin(), playing.end());
    for (const std::string& local : locals) {
        const std::string key = Key(local);
        if (key != local && side.find(key) != side.end()) Copy(side, key, local);
    }
}

// ---- the file ----
inline std::vector<uint8_t> FileBytes(const std::filesystem::path& path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return {};
    return std::vector<uint8_t>((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
}

// FNV-1a, 64 bits, big endian (SaveData.java makes the same).
inline std::vector<uint8_t> Print(const std::vector<uint8_t>& save) {
    uint64_t h = 0xCBF29CE484222325ull;
    for (const uint8_t b : save) h = (h ^ b) * 0x100000001B3ull;
    std::vector<uint8_t> out;
    for (int s = 56; s >= 0; s -= 8) out.push_back(static_cast<uint8_t>(h >> s));
    return out;
}
// The sums behind the entries (2026-12-25): "SUMS", u32 count, a u32 for each entry (its bytes in the file) in their order, then Print of
// everything before "SUMS". Older apps read by the count, don't look behind the last entry, and write the file without them; a file
// without them is as good as before.
constexpr const char* kSums = "SUMS";
inline uint32_t Sum(const uint8_t* from, const uint8_t* to) {
    uint32_t h = 0x811C9DC5u;
    for (; from != to; ++from) h = (h ^ *from) * 0x01000193u;
    return h;
}

// roster_h.bin: "SB3R" u32 version 1, u32 count, then per entry: u16 key length, key, u32 size, bytes; the sums. False: not such a file,
// not all of it, or not as it was written. What could be read is in `out`; `bad`: the names among it whose sums don't fit.
inline bool Parse(const std::vector<uint8_t>& d, Entries& out, std::vector<std::string>* bad = nullptr) {
    const auto rd32 = [&](size_t at) { return at + 4 <= d.size() ? (uint32_t(d[at]) << 24 | uint32_t(d[at + 1]) << 16 |
                                                                  uint32_t(d[at + 2]) << 8 | d[at + 3]) : 0u; };
    if (d.size() < 12 || std::memcmp(d.data(), "SB3R", 4) != 0 || rd32(4) != 1) return false;
    const uint32_t n = rd32(8);
    std::vector<std::pair<std::string, uint32_t>> sums;
    const auto entry = [&](size_t& p) {
        const size_t from = p;
        if (p + 2 > d.size()) return false;
        const size_t kl = (size_t(d[p]) << 8) | d[p + 1];
        p += 2;
        if (p + kl + 4 > d.size()) return false;
        const std::string key(reinterpret_cast<const char*>(d.data() + p), kl);
        p += kl;
        const uint32_t size = rd32(p);
        p += 4;
        if (size > d.size() - p) return false;
        out[key].assign(d.begin() + static_cast<std::ptrdiff_t>(p), d.begin() + static_cast<std::ptrdiff_t>(p + size));
        p += size;
        sums.emplace_back(key, Sum(d.data() + from, d.data() + p));
        return true;
    };
    size_t p = 12;
    bool whole = true;
    for (uint32_t i = 0; i < n && whole; ++i) whole = entry(p);
    if (whole && p == d.size()) return true;
    const uint64_t length = 16 + 4 * uint64_t(n);  // the sums, from the end: an entry with a broken length doesn't hide them
    if (d.size() < 12 + length) return false;
    const size_t at = d.size() - static_cast<size_t>(length);
    if (std::memcmp(d.data() + at, kSums, 4) != 0 || rd32(at + 4) != n) return false;
    const std::vector<uint8_t> all = Print(std::vector<uint8_t>(d.begin(), d.begin() + static_cast<std::ptrdiff_t>(at)));
    if (whole && p == at && std::equal(all.begin(), all.end(), d.end() - 8)) return true;
    for (size_t i = 0; bad != nullptr && i < sums.size(); ++i) {
        if (rd32(at + 8 + 4 * i) != sums[i].second) bad->push_back(sums[i].first);
    }
    return false;
}
inline std::vector<uint8_t> Whole(const Entries& entries) {
    std::vector<uint8_t> d = {'S', 'B', '3', 'R'}, sums;
    const auto w32 = [](std::vector<uint8_t>& to, uint32_t v) { for (int s = 24; s >= 0; s -= 8) to.push_back(static_cast<uint8_t>(v >> s)); };
    w32(d, 1);
    w32(d, static_cast<uint32_t>(entries.size()));
    for (const auto& [key, bytes] : entries) {
        const size_t from = d.size();
        d.push_back(static_cast<uint8_t>(key.size() >> 8));
        d.push_back(static_cast<uint8_t>(key.size()));
        d.insert(d.end(), key.begin(), key.end());
        w32(d, static_cast<uint32_t>(bytes.size()));
        d.insert(d.end(), bytes.begin(), bytes.end());
        w32(sums, Sum(d.data() + from, d.data() + d.size()));
    }
    const std::vector<uint8_t> all = Print(d);
    d.insert(d.end(), kSums, kSums + 4);
    w32(d, static_cast<uint32_t>(entries.size()));
    d.insert(d.end(), sums.begin(), sums.end());
    d.insert(d.end(), all.begin(), all.end());
    return d;
}

// Its bytes on the disk before it takes the old one's place, as the game's own save (nand_async.cpp): a phone that goes off
// right after the rename must not leave an empty file.
inline bool FileOnDisk(const std::filesystem::path& path) {
#ifdef _WIN32
    const int fd = _wopen(path.c_str(), _O_RDWR | _O_BINARY);
    if (fd < 0) return false;
    const bool ok = _commit(fd) == 0;
    _close(fd);
#else
    const int fd = open(path.c_str(), O_RDWR);
    if (fd < 0) return false;
    const bool ok = fsync(fd) == 0;
    close(fd);
#endif
    return ok;
}

// The renames done in it so far are on the disk before anything that comes after (battery empty: never the later one alone).
inline void FolderOnDisk(const std::filesystem::path& folder) {
#ifndef _WIN32
    const int fd = open(folder.c_str(), O_RDONLY);
    if (fd < 0) return;
    fsync(fd);  // (a file system that can't do it for a folder says so; the order is then its own)
    close(fd);
#else
    (void)folder;
#endif
}

// ---- the side file and the game's save: both or neither ----
// The game writes its save beside the old one and puts it in its place by one rename (0x805A6B00, ISFS rename), which is there or
// isn't. The side file goes with it: written whole as roster_h.bin.new with the print of the save it belongs to ("save#") just
// before that rename, and put in its place just after. An app closed in between leaves the .new; Repair looks whose it is: the
// save in place has that print = the save went through, so the side file does as well; else neither did. The app's backup reads
// the two by the same rule (SaveData.java).
constexpr const char* kSaveName = "save_h.bin";
constexpr const char* kName = "roster_h.bin";
constexpr const char* kNewName = "roster_h.bin.new";
constexpr const char* kSaveMark = "save#";

// Where an app may be closed (tests: the app ends there, tools/roster_own_proof/together.cpp and BASARA_ROSTER_TEST_DIE).
enum Step { kNothingYet = 1, kHalfWritten, kSideWritten, kSaveIn, kBothIn, kRepairBefore, kRepairAfter };
inline void (*g_atStep)(int) = nullptr;
inline void At(Step step) {
    if (g_atStep != nullptr) g_atStep(step);
}

inline bool BelongsTo(const Entries& side, const std::vector<uint8_t>& save) {
    const auto mark = side.find(kSaveMark);
    return !save.empty() && mark != side.end() && mark->second == Print(save);
}

enum class Repaired { kNothing, kTaken, kDropped, kCannotMove };  // kCannotMove: the .new is the right one and stays under its name
inline Repaired Repair(const std::filesystem::path& share, std::error_code& ec) {
    namespace fs = std::filesystem;
    const fs::path fresh = share / kNewName;
    if (std::error_code none; !fs::exists(fresh, none)) return Repaired::kNothing;
    Entries side;
    const bool through = Parse(FileBytes(fresh), side) && BelongsTo(side, FileBytes(share / kSaveName));
    At(kRepairBefore);
    if (through) fs::rename(fresh, share / kName, ec);
    else fs::remove(fresh, ec);
    At(kRepairAfter);
    return !through ? Repaired::kDropped : ec ? Repaired::kCannotMove : Repaired::kTaken;
}

// ---- a side file that is there but can't be used as it is ----
// Never written over by a fresh start (2026-12-25). Locked or a read error: nothing of the extra characters is saved while it lasts,
// nor the game's save with one of them in play. Damaged, or from a newer app: a copy with the date in its name first, then every
// character that can still be read out of it, the others out of the newest good copy that has them, and only then new.
enum class Found { kNone, kGood, kDamaged, kNewer, kUnread };

// An entry that can't be right: a name with bytes no name has, or a character's ("<mod>/<character>") that isn't of the size of the
// records or has a level no general has (a block of zeros on the disk); for files without sums. size 0: only the name is looked at.
constexpr uint64_t kTopLevel = 200;
inline bool Odd(const std::string& name, const std::vector<uint8_t>& bytes, size_t size) {
    if (name.empty() || std::any_of(name.begin(), name.end(), [](char c) { return static_cast<uint8_t>(c) < 0x20u || c == 0x7F; })) return true;
    if (size == 0 || name.find('/') == std::string::npos || name.find('#') != std::string::npos) return false;
    const uint64_t level = Progress(bytes) >> 32;
    return bytes.size() != size || level == 0 || level > kTopLevel;
}

// What is there, in `out` what can be used of it, in `d` its bytes. A read that fails is tried again `tries` times in all.
inline Found Look(const std::filesystem::path& file, size_t recordSize, Entries& out, std::vector<uint8_t>& d, int tries = 1) {
    namespace fs = std::filesystem;
    out.clear();
    for (int i = 1;; ++i) {
        std::error_code ec;
        const fs::file_type type = fs::status(file, ec).type();
        if (type == fs::file_type::not_found) return Found::kNone;
        if (type == fs::file_type::regular) {
            const uintmax_t size = fs::file_size(file, ec);
            d = FileBytes(file);
            if (!ec && d.size() == size) break;
        }
        if (i >= tries) return Found::kUnread;
        std::this_thread::sleep_for(std::chrono::milliseconds(40));
    }
    if (d.size() >= 12 && std::memcmp(d.data(), "SB3R", 4) == 0 && (d[4] != 0 || d[5] != 0 || d[6] != 0 || d[7] > 1)) return Found::kNewer;
    std::vector<std::string> bad;
    bool good = Parse(d, out, &bad);
    for (const std::string& name : bad) out.erase(name);  // (a mark or a note of his is made new; his records come out of a copy)
    for (auto it = out.begin(); it != out.end();) {
        const bool odd = Odd(it->first, it->second, recordSize);
        good = good && !odd;
        it = odd ? out.erase(it) : std::next(it);
    }
    return good ? Found::kGood : Found::kDamaged;
}

// `d` beside the side file as roster_h_<what>_<date>-<time>.bin: a name nothing has yet, whole on the disk. One with the same bytes
// is there already: that one. Its name; empty: it can't be kept.
inline bool g_testNoAside = false;  // (together.cpp: the storage is full)
inline std::string KeepAside(const std::filesystem::path& share, const std::string& what, const std::vector<uint8_t>& d, std::error_code& ec) {
    namespace fs = std::filesystem;
    if (g_testNoAside) return {};
    std::error_code none;
    for (const auto& e : fs::directory_iterator(share, none)) {
        const std::string name = e.path().filename().string();
        if (name.compare(0, 9, "roster_h_") == 0 && name.find(what) != std::string::npos && FileBytes(e.path()) == d) return name;
    }
    char stamp[32];
    const std::time_t now = std::time(nullptr);
    std::tm tm{};
#ifdef _WIN32
    localtime_s(&tm, &now);
#else
    localtime_r(&now, &tm);
#endif
    std::strftime(stamp, sizeof(stamp), "%Y%m%d-%H%M%S", &tm);
    std::string name;
    for (int i = 1; name.empty() || fs::exists(share / name, none); ++i) {
        name = "roster_h_" + what + "_" + stamp + (i > 1 ? "_" + std::to_string(i) : std::string()) + ".bin";
        if (i > 1000) return {};
    }
    std::ofstream out(share / name, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(d.data()), static_cast<std::streamsize>(d.size()));
    out.close();
    if (out && FileOnDisk(share / name) && FileBytes(share / name) == d) {
        FolderOnDisk(share);
        return name;
    }
    ec = std::make_error_code(std::errc::io_error);
    fs::remove(share / name, none);
    return {};
}

// The good ones among `copies`, the newest first.
struct GoodCopy {
    std::filesystem::path file;
    std::filesystem::file_time_type time;
    Entries entries;
};
inline std::vector<GoodCopy> GoodCopies(const std::vector<std::filesystem::path>& copies, size_t recordSize) {
    std::vector<GoodCopy> good;
    for (const auto& file : copies) {
        GoodCopy c{file, {}, {}};
        std::vector<uint8_t> d;
        std::error_code ec;
        if (Look(file, recordSize, c.entries, d) != Found::kGood) continue;
        c.time = std::filesystem::last_write_time(file, ec);
        if (!ec) good.push_back(std::move(c));
    }
    std::stable_sort(good.begin(), good.end(), [](const GoodCopy& a, const GoodCopy& b) { return a.time > b.time; });
    return good;
}

// Whether a character of `from` has less progress in `to`, or is missing there.
inline bool Loses(const Entries& from, const Entries& to) {
    return std::any_of(from.begin(), from.end(), [&](const auto& e) {
        if (e.first.find('/') == std::string::npos || e.first.find('#') != std::string::npos) return false;
        const auto there = to.find(e.first);
        return there == to.end() || Progress(there->second) < Progress(e.second);
    });
}

struct Mended {
    Found found = Found::kNone;  // kUnread also when no copy of a damaged or newer one could be made: then it must not be written over either
    std::string kept;            // the copy's name
    std::vector<std::string> taken;  // "<character> from <file>"
    size_t whole = 0;                // entries that could be read
    std::error_code ec;
};
// The side file as it is there, put right when it must be: `side` is what the characters go on with. A damaged one is replaced at
// once by what was put together, so everything that reads it later (co-op, the app's backup) has a good one; a newer app's stays.
inline Mended Mend(const std::filesystem::path& file, const std::vector<std::filesystem::path>& copies, size_t recordSize, Entries& side, int tries = 1) {
    namespace fs = std::filesystem;
    Mended m;
    std::vector<uint8_t> d;
    m.found = Look(file, recordSize, side, d, tries);
    if (m.found != Found::kDamaged && m.found != Found::kNewer) return m;
    const fs::path share = file.parent_path();
    Join(side);  // one twin may be whole and the other not
    m.whole = side.size();
    m.kept = KeepAside(share, m.found == Found::kNewer ? "newer" : "damaged", d, m.ec);
    if (m.kept.empty()) {
        side.clear();
        m.found = Found::kUnread;
        return m;
    }
    for (const GoodCopy& c : GoodCopies(copies, recordSize)) {
        for (const auto& [name, bytes] : c.entries) {
            if (name == kSaveMark || side.count(name) != 0) continue;
            side[name] = bytes;
            if (name.find('/') != std::string::npos && name.find('#') == std::string::npos) m.taken.push_back(name + " from " + c.file.filename().string());
        }
    }
    // A record whose marks were behind the damage: without them his equipment would be taken for his general's and start new.
    Entries marks;
    for (const auto& [name, bytes] : side) {
        if (name.find('/') == std::string::npos || name.find('#') != std::string::npos) continue;
        for (const char* mark : {"#equip", "#costume"}) marks[name + mark] = {1};
    }
    side.merge(marks);
    if (m.found == Found::kNewer) return m;
    side.erase(kSaveMark);
    const std::vector<uint8_t> whole = Whole(side);
    const fs::path temp = fs::path(file).concat(".tmp");
    std::ofstream out(temp, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(whole.data()), static_cast<std::streamsize>(whole.size()));
    out.close();
    if (out && FileOnDisk(temp)) fs::rename(temp, file, m.ec);
    else m.ec = std::make_error_code(std::errc::io_error);  // (its copy is made: the next save replaces it)
    if (!m.ec) FolderOnDisk(share);
    return m;
}

// Right before the save's rename: `written` is the game's file, complete. False: the save must not go through either.
inline bool WriteNew(const std::filesystem::path& share, Entries& side, const std::filesystem::path& written, std::error_code& ec) {
    namespace fs = std::filesystem;
    At(kNothingYet);
    if (Repair(share, ec) == Repaired::kCannotMove) return false;  // the one that is there is still the only right one
    ec.clear();
    const std::vector<uint8_t> save = FileBytes(written);
    if (save.empty()) return false;
    side[kSaveMark] = Print(save);
    const std::vector<uint8_t> d = Whole(side);
    const fs::path fresh = share / kNewName;
    std::ofstream out(fresh, std::ios::binary | std::ios::trunc);
    const auto put = [&](size_t from, size_t to) { out.write(reinterpret_cast<const char*>(d.data() + from), static_cast<std::streamsize>(to - from)); };
    put(0, d.size() / 2);
    if (g_atStep != nullptr) out.flush();
    At(kHalfWritten);
    put(d.size() / 2, d.size());
    out.close();
    if (out && FileOnDisk(fresh) && fs::file_size(fresh, ec) == d.size() && !ec) {
        FolderOnDisk(share);
        At(kSideWritten);
        return true;
    }
    std::error_code gone;
    fs::remove(fresh, gone);
    return false;
}
// Right after it, and it is in its place. False: the .new stays for the next start (or load), which takes it.
inline bool PutNew(const std::filesystem::path& share, std::error_code& ec) {
    At(kSaveIn);
    FolderOnDisk(share);
    std::filesystem::rename(share / kNewName, share / kName, ec);
    if (!ec) FolderOnDisk(share);
    if (!ec) At(kBothIn);
    return !ec;
}

}  // namespace RosterSide
