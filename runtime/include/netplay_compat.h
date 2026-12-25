#pragma once

#include <array>
#include <cstdint>
#include <string>
#include <vector>

// Network play, the check before a session: two devices play in step only from the same game, so
// before anyone restarts the room compares what each one runs and names the first difference.
namespace NetplayCompat {

// A mod as it is played: its id and version, and the first half of its package's SHA-256 (whole, a long list would not fit
// the room's answer). The list is in the player's order, the top one (it wins) first.
struct Mod {
    std::string id;
    std::string version;
    std::array<uint8_t, 16> sha{};
    bool operator==(const Mod&) const = default;
};

struct Info {
    std::string app;       // the app's version name (BASARA_APP_VERSION), e.g. "1.0.9"
    uint32_t appCode = 0;  // and its version code (BASARA_APP_VERSION_CODE; 0 when not given, the PC)
    std::string patch;     // the translation patch: "<id> <version>", or "none" (BASARA_STATE_PATCH)
    std::string mods;      // the mods layer's key, "" without mods (the "+m:" part of BASARA_STATE_PATCH)
    std::string modsList;  // the mods by name and version (BASARA_MODS), only for messages
    std::vector<Mod> modSet;    // the same list exactly (BASARA_MODS_SET), which the other device can play too
    bool modSetKnown = false;   // not from an app before 1.0.9, nor when the list is too long for a message
    std::string game;      // the disc: its id and revision, e.g. "S3HJ rev 0"
    uint64_t files = 0;    // the game's file table as the guest sees it: every name and size (not disc offsets)
    // Experimental: PC + Android (SetCrossPlay, BASARA_NET_CROSSPLAY=1): the app's version is not compared when
    // both devices have it on; `sim` is compared instead (kSimVersion: what the session computes), so a PC build
    // and an Android build of the same game code can play together. Off: the version name and code must match.
    bool crossPlay = false;
    std::string sim;
};

// The simulation's version: bumped whenever a change can make two builds compute a frame differently (the
// translated game, the det-mode rules, natives that write guest memory, the session's input). Builds with the
// same value play together under cross-play; the replay check (netplay_replay.h) is what proves a value.
inline constexpr const char* kSimVersion = "utage-sim-7";  // 7: an extra character and his general in one battle; 6: the host's own-general 固有奥義 switch in the session, an extra character's records in for the 天下統一 question and his own outfit in the battle; 5: the Level MAX mod is level 200; 4: the host's roster_h.bin in the session (netplay_files.h)

// Experimental: PC + Android, for this device's next room (the Android app's co-op window; BASARA_NET_CROSSPLAY=1
// on a PC).
void SetCrossPlay(bool on);
bool CrossPlay();

// The key of the mods layer played (the "+m:" part of BASARA_STATE_PATCH), "" without mods that change game files. It is
// what a room and a save state compare, so what depends on it alone is the same on both devices and in a loaded state.
std::string ModsKey();

// This device. The disc part reads guest memory, so call it once the game has booted: files is 0 until the
// game's file table is there, and a room made or joined before that matches nobody's.
Info Local();

// The first difference that matters, or an empty field when the two can play together. field is
// "app", "patch", "mods", "game" or "files"; ours and theirs are the readable values.
struct Difference {
    std::string field;
    std::string ours;
    std::string theirs;
    // With "patch": the other device's mods when those differ too ("" when they are the same, or not known), so that
    // nobody changes the patch only to be refused for the mods.
    std::string theirMods;
    // Refused by the host: the mods it plays, exactly (Info::modSet), so this device can play them for the session.
    std::vector<Mod> hostMods;
    bool hostModsKnown = false;
    bool Any() const { return !field.empty(); }
};
Difference Compare(const Info& ours, const Info& theirs);

// The mods by name and version as messages show them, "none" without any.
std::string ModsText(const Info& info);

// "id<tab>version<tab>SHA-256 in hexadecimal" a line, as the app gives it; "none" without mods.
bool ParseMods(const std::string& text, std::vector<Mod>& out);

// One number for the relay's check at JOIN: the app and the game file, which a device can't change for a room. The patch,
// the mods and the files are the host's own check (netplay_lobby.cpp), which tells the other one exactly what to play. Up to
// 1.0.9-rc5 all of it was in here, and the relay turned a player away with the names only.
uint64_t Hash(const Info& info);
// The version the relay compares at JOIN: the version code, or under cross-play a number from kSimVersion
// (PC and Android builds then send the same one).
uint32_t RelayAppVersion(const Info& info);

} // namespace NetplayCompat
