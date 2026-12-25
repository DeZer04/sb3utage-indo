#pragma once

// The NAND files a network session starts from, sent by its host (netplay_lobby.cpp) and kept in a replay
// (netplay_replay.cpp): every device then plays from the same save.
namespace NetplayFiles {

inline constexpr const char* kSave = "title/00010000/5333484a/data/share/save_h.bin";  // Utage's save (S3HJ)
// The extra characters' progress (utage_roster.cpp), a side file of that save. The game gives both players' generals
// their experience in the one save a battle runs on (0x804DDC54, once for each player), in a session the host's; an
// extra character's progress goes the same way.
inline constexpr const char* kRoster = "title/00010000/5333484a/data/share/roster_h.bin";

inline constexpr const char* kStart[] = {
    kSave,
    kRoster,
    "title/00010000/5333484a/data/banner.bin",
    "title/00000001/00000002/data/setting.txt",
};

} // namespace NetplayFiles
