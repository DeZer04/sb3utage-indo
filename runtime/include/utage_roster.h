#pragma once

#include <cstdint>
#include <string>
#include <vector>

struct CpuContext;

// Extra playable characters ("clone slots", docs/sb3umod-spec.md draft 3 `characters`). A mod character plays with a
// base character's moveset (its uPlNNN class, motions, sounds, AI: the game keeps the base's id everywhere) and brings
// its own model, weapons, portrait, name card and progress. The mods' merged layer carries the definitions
// (nativeWii/roster/roster.toml, written by the mod applier) and each character's files below its own folder; the
// runtime lays a character's files over its base's (the published FST's entries swapped) while it is picked, and keeps
// its progress in a side file beside the save (the save file's layout never changes).
namespace UtageRoster {

// Game thread, at sMain's frame head (UtageFpsApply_HLE): definitions, the files laid over, progress.
void FrameHead(CpuContext* ctx);

// Number of extra characters the active mods define (0 when none, or before the disc is ready).
int Count();

// dvd.cpp, when the game's file table is written: rooms take their number of it (NetplayCompat::NoteFileTable), then a character's folder gets short names in it if one of its paths is too long
// for the game (utage_roster.cpp, ShortDirs).
void FileTablePublished();
// The same in a file table copied out of a saved state, before the two are compared: one from before has the long names.
void ShortNamesIn(std::vector<uint8_t>& table);

// For netplay's compatibility check: a digest of the active definitions and their files ("" when none).
std::string Fingerprint();

// For element 7 (utage_element7.cpp): the extra character a battle actor plays, when it is one (its own vtable in
// place). base: its base's id; collection / collection2: its own effect collections (-1 none); vanillaBaseAlive: a
// non-player actor of its base lives (requests outside its contexts then keep the game's names); dir: its folder.
struct ActorCharacter {
    int character = -1, slot = -1, base = -1, collection = -1, collection2 = -1;
    bool vanillaBaseAlive = false;
    std::string key, dir;
};
bool CharacterOfActor(uint32_t actor, ActorCharacter& out);

// The player actor of a slot (sMediator's uActorInfo +0x1C0) while it is a built uPlNNN (by its class name); else 0.
uint32_t PlayerActor(int slot);

}  // namespace UtageRoster

// Element 7 (utage_element7.cpp, B4S's 揺 "AttrShake"): a 7th element for extra characters whose own rPlParam record
// carries mAtkAttr 7 (Ashikaga Yoshiteru). Elements 1-6 keep the game's code.
namespace UtageElement7 {

// Game thread, at the roster's frame head: the PC test switches.
void FrameHead(CpuContext* ctx);

}  // namespace UtageElement7
