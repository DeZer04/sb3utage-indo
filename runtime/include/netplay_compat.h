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

// What an app knows beyond 1.0.9, a bit each. In a room without PC + Android both apps are the same one; under cross-play a
// 1.0.9 may be on the other side (it is utage-sim-7 too), or later a newer one. So each player's app sends its bits with its join
// request, and the session goes by those that every player has (NetplaySession::AllKnow), the same on every device. An app of
// 1.0.9 sends none. A bit keeps its meaning for ever: what a later version adds takes a bit of its own, so that one and this
// one still play with everything this one knows.
// Test builds are different: each may know more of 1.1.0 than the one before, and nothing else keeps them apart (PCs compare
// kSimVersion only, and "1.1.0-rc11" meets an app_min of 1.1.0). rc11 says 1 << 1 and doesn't know what came after it (hit_sounds, a
// made character's own names, the companions' voices): beside rc12 the two would drift apart. So bit 3 took its place, and it
// counts only between apps with the same kCourse110: every other pair plays the course of 1.0.9.
enum Knows : uint8_t {
    // 1 << 0 is spoken for: 60 FPS with 2 Players (feature/coop-60).
    // 1 << 1 is used up: the test builds of 1.1.0 up to rc11 say it for a part of kKnowsCourse110. Never give it away again.
    kKnowsNativeReverb = 1 << 2,  // runs the native reverb in a room whose players' apps all say so (axfx_reverb_native.cpp)
    kKnowsCourse110 = 1 << 3,     // exactly the changes of 1.1.0 in what the game computes (CourseMayDiffer), as kCourse110 counts them
    // (a recording keeps four bits, netplay_replay.cpp: the next one needs more room there)
};
// Which state of the course of 1.1.0 this app has: sent behind the bits in the join request, where 1.0.9 and rc11 stop reading.
// RULE: one more whenever a program given to anybody computes otherwise than the last one given out (12 = rc12, 13 = rc13 and rc14, 14 = rc15, 15 = rc16, 16 = rc17, 17 = the line after it). The released
// 1.1.0 keeps the number of the candidate it is made from, for ever: what a later version adds takes a bit of its own.
inline constexpr uint16_t kCourse110 = 17;
// What the two have in common to go by, of an app that says `knows` and `course` (0: it said none).
constexpr uint8_t KnownWith(uint8_t knows, uint16_t course) {
    return course == kCourse110 ? knows : static_cast<uint8_t>(knows & ~kKnowsCourse110);
}
// What this device says in the next room: everything above, but the native reverb only from an arm64 app that has it on.
// So a room with a PC keeps the game's own, and a tester's BASARA_REVERB_NATIVE=0 or _COMPARE=1 (env.txt) counts for both
// devices. BASARA_KNOW_REVERB=1 lets a PC say it too (tests of two PCs).
uint8_t KnownHere();

// The disc's file table has just been written, and nothing has touched it yet: the number of it that a room compares (Info::files)
// is made now and stays for the run. Later an extra character who is played has his files laid over the general's (sizes change
// places) and long folder names are shortened: a room opened in the middle of his battle was refused with the very same files.
void NoteFileTable();

// May the game run otherwise than in 1.0.9 here? Always outside a session, alone or with two players on one device. In a
// session when every player's app has the repairs of 1.1.0: all must compute every frame alike. The answer stays the same from
// the session's start to its end; it is not to be kept from before that. The one question for every repair of 1.1.0 that
// changes what the game computes or how many random numbers it takes.
bool CourseMayDiffer();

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
