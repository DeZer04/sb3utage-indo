#pragma once

// Settings > Display > Talk Box with 2 Players: the battle HUD's talk box (face, name, text strip) left out of 2-player
// battles, co-op and split screen. The voices play on, and the mission announcements stay.
// Config.toml [video] hide_talk_2p, env BASARA_HIDE_TALK_2P (1; 2 = with one player too, for tests), or the launcher.
namespace UtageTalkBox {

void SetHidden(bool hidden);
// What this device's player chose, whatever counts now: the lobby sends the host's.
bool Chosen();
// Once a frame on the game thread, with whether a 2-player battle runs.
void Update(bool twoPlayers);

}  // namespace UtageTalkBox
