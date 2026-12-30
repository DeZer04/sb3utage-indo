#include "netplay_compat.h"

#include "memory.h"
#include "netplay_session.h"

#include <xxhash.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <string_view>

namespace NetplayCompat {
namespace {

std::atomic<uint64_t> g_files{0};  // NoteFileTable
std::atomic<int> g_crossPlay{-1};  // -1: BASARA_NET_CROSSPLAY decides

std::string CompatEnv(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr ? std::string(value) : std::string();
}

// The disc's game code and revision at the start of MEM1. Without the maker code: it reads 08 while the game
// boots and 01 later, so two phones with one game file differed by when each one asked.
std::string CompatDiscId() {
    char id[5] = {};
    uint32_t w0 = 0, w1 = 0;
    if (!Memory::TryRead32(0x80000000u, w0) || !Memory::TryRead32(0x80000004u, w1)) {
        return "?";
    }
    for (int i = 0; i < 4; ++i) id[i] = static_cast<char>((w0 >> (24 - 8 * i)) & 0xFFu);
    for (char& c : id) {
        if (c != 0 && (c < 0x20 || c > 0x7E)) c = '?';
    }
    char text[32];
    std::snprintf(text, sizeof(text), "%s rev %u", id, static_cast<unsigned>(w1 & 0xFFu));
    return text;
}

// The FST the runtime published (address at 0x80000038, size at 0x8000003C): every entry's type, name and
// size, and the names. Disc offsets are left out: files a patch or mod adds get theirs from the order the
// host's file system lists them in, which differs between phones with the very same files.
uint64_t CompatFileTable() {
    uint32_t address = 0, size = 0;
    if (!Memory::TryRead32(0x80000038u, address) || !Memory::TryRead32(0x8000003Cu, size) || address == 0 ||
        size < 12 || size > (16u << 20) || !Memory::Contains(address, size)) {
        return 0;
    }
    const uint8_t* fst = Memory::GetPointer(address, size);
    const auto word = [fst](uint32_t at) {
        return (static_cast<uint32_t>(fst[at]) << 24) | (static_cast<uint32_t>(fst[at + 1]) << 16) |
               (static_cast<uint32_t>(fst[at + 2]) << 8) | fst[at + 3];
    };
    const uint32_t entries = word(8);  // the root's entry count
    if (entries == 0 || static_cast<uint64_t>(entries) * 12u > size) {
        return 0;
    }
    XXH3_state_t* state = XXH3_createState();
    XXH3_64bits_reset(state);
    for (uint32_t i = 0; i < entries; ++i) {
        const uint32_t kind = word(i * 12u);
        const bool directory = (kind >> 24) != 0;
        const uint32_t third = word(i * 12u + 8u);  // a file's size, a directory's end
        const uint32_t kept[2] = {kind, third};
        XXH3_64bits_update(state, kept, sizeof(kept));
        if (directory) {
            const uint32_t parent = word(i * 12u + 4u);
            XXH3_64bits_update(state, &parent, sizeof(parent));
        }
    }
    XXH3_64bits_update(state, fst + entries * 12u, size - entries * 12u);  // the names
    const uint64_t hash = XXH3_64bits_digest(state);
    XXH3_freeState(state);
    return hash;
}

} // namespace

uint8_t KnownHere() {
    const auto is = [](const char* name, const char* wanted) {
        const char* value = std::getenv(name);
        return value != nullptr && std::strcmp(value, wanted) == 0;
    };
#if defined(__aarch64__)
    constexpr bool kPhone = true;
#else
    constexpr bool kPhone = false;
#endif
    uint8_t knows = kKnowsCourse110;
    if ((kPhone || is("BASARA_KNOW_REVERB", "1")) && !is("BASARA_REVERB_NATIVE", "0") && !is("BASARA_REVERB_COMPARE", "1")) {
        knows |= kKnowsNativeReverb;
    }
    return knows;
}

void NoteFileTable() { g_files.store(CompatFileTable(), std::memory_order_release); }

bool CourseMayDiffer() {
    constexpr bool kFromSim8 = std::string_view(kSimVersion) != "utage-sim-7";
    return kFromSim8 || !NetplaySession::Active() || NetplaySession::AllKnow(kKnowsCourse110);
}

void SetCrossPlay(bool on) {
    g_crossPlay.store(on ? 1 : 0, std::memory_order_relaxed);
}

bool CrossPlay() {
    const int set = g_crossPlay.load(std::memory_order_relaxed);
    if (set >= 0) {
        return set != 0;
    }
    const char* value = std::getenv("BASARA_NET_CROSSPLAY");
    return value != nullptr && value[0] == '1';
}

std::string ModsKey() {
    const std::string state = CompatEnv("BASARA_STATE_PATCH");
    const size_t mods = state.find("+m:");
    return mods == std::string::npos ? std::string() : state.substr(mods + 3);
}

Info Local() {
    Info info;
    info.crossPlay = CrossPlay();
    info.sim = kSimVersion;
    info.app = CompatEnv("BASARA_APP_VERSION");
    if (info.app.empty()) info.app = "?";
    info.appCode = static_cast<uint32_t>(std::strtoul(CompatEnv("BASARA_APP_VERSION_CODE").c_str(), nullptr, 10));
    const std::string state = CompatEnv("BASARA_STATE_PATCH");
    info.patch = state.substr(0, state.find("+m:"));
    // "<id> ?": the patch last chosen is not installed any more (GameActivity.statePatch), so none is played.
    if (info.patch.empty() || info.patch.ends_with(" ?")) info.patch = "none";
    info.mods = ModsKey();
    info.modsList = CompatEnv("BASARA_MODS");
    info.modSetKnown = ParseMods(CompatEnv("BASARA_MODS_SET"), info.modSet) && info.modSet.empty() == info.mods.empty();
    info.game = CompatDiscId();
    info.files = g_files.load(std::memory_order_acquire);
    return info;
}

bool ParseMods(const std::string& text, std::vector<Mod>& out) {
    out.clear();
    if (text == "none") return true;
    const auto digit = [](char c) {
        return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;
    };
    for (size_t at = 0; at < text.size();) {
        const size_t end = std::min(text.find('\n', at), text.size());
        const std::string line = text.substr(at, end - at);
        at = end + 1;
        const size_t tab = line.find('\t'), second = tab == std::string::npos ? tab : line.find('\t', tab + 1);
        Mod mod;
        bool good = tab != 0 && second != std::string::npos && line.size() - second - 1 >= 2 * mod.sha.size();
        for (size_t i = 0; good && i < mod.sha.size(); ++i) {
            const int high = digit(line[second + 1 + 2 * i]), low = digit(line[second + 2 + 2 * i]);
            good = high >= 0 && low >= 0;
            if (good) mod.sha[i] = static_cast<uint8_t>(high << 4 | low);
        }
        if (!good) {
            out.clear();
            return false;
        }
        mod.id = line.substr(0, tab);
        mod.version = line.substr(tab + 1, second - tab - 1);
        out.push_back(std::move(mod));
    }
    return !out.empty();
}

std::string ModsText(const Info& info) {
    if (info.mods.empty()) return "none";
    return info.modsList.empty() ? info.mods : info.modsList;
}

Difference Compare(const Info& ours, const Info& theirs) {
    const auto appText = [](const Info& info) {
        return info.appCode != 0 ? info.app + " (" + std::to_string(info.appCode) + ")" : info.app;
    };
    if (ours.crossPlay && theirs.crossPlay) {
        // PC + Android: the simulation's version instead of the app's (a PC and a phone build differ there).
        if (ours.sim != theirs.sim) return {"sim", ours.sim, theirs.sim};
    } else if (ours.app != theirs.app || ours.appCode != theirs.appCode) {
        return {"app", appText(ours), appText(theirs)};
    }
    if (ours.game != theirs.game) return {"game", ours.game, theirs.game};
    if (ours.patch != theirs.patch) {
        // The mods' key holds the patch too: compared by name here.
        const std::string mods = ModsText(theirs);
        return {"patch", ours.patch, theirs.patch, mods != ModsText(ours) ? mods : std::string()};
    }
    if (ours.mods != theirs.mods) return {"mods", ModsText(ours), ModsText(theirs)};
    // 0: a file table not published yet (the game still booting); the session's early full-memory checks
    // catch a real difference then.
    if (ours.files != 0 && theirs.files != 0 && ours.files != theirs.files) {
        char a[20], b[20];
        std::snprintf(a, sizeof(a), "%016llx", static_cast<unsigned long long>(ours.files));
        std::snprintf(b, sizeof(b), "%016llx", static_cast<unsigned long long>(theirs.files));
        return {"files", a, b};
    }
    return {};
}

uint64_t Hash(const Info& info) {
    const std::string all = "room 2\n" + (info.crossPlay ? "crossplay " + info.sim : info.app + '\n' +
                            std::to_string(info.appCode)) + '\n' + info.game;
    return XXH3_64bits(all.data(), all.size());
}

uint32_t RelayAppVersion(const Info& info) {
    if (!info.crossPlay) {
        return info.appCode;
    }
    // 0x80000000 and up: never a real version code. With the Hash's own version, so that an app from before it is told
    // "another version" and not "another setup".
    const std::string version = "room 2 " + info.sim;
    return 0x80000000u | static_cast<uint32_t>(XXH3_64bits(version.data(), version.size()) & 0x7FFFFFFFu);
}

} // namespace NetplayCompat
