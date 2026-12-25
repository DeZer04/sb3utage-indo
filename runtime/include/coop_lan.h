#pragma once

#include <cstdint>
#include <string>

// Co-op (Wi-Fi): the app's front end to network play on one Wi-Fi or a phone's hotspot. The Android
// app (GameActivity's co-op window) drives the lobby through these, polls Status a few times a second,
// and restarts the game itself once TakeRestart says the session is written (NetplayStart::WriteSession),
// so none of it needs the game to keep drawing behind its window.
namespace CoopLan {

// Open a room for two. inputDelay: frames, 0 = from the measured round trip (NetplayLobby::SetInputDelay).
void Host(int inputDelay);
// Look for rooms on every local network (Wi-Fi, hotspot), by broadcast and by asking each address.
void Browse();
// Join a room from the list (its id as Status lists it).
void Join(uint64_t roomId);
// Ask one address directly (Advanced: a network that drops broadcasts) and join its room once it answers.
void JoinAddress(const std::string& address);
// Internet (room code): a room on the relay at `relay` ("host:port"); the code shows in the status once the
// relay made it. JoinRelay joins the room with that code. isPublic: also in the relay's list, for players looking
// for someone to play with; SetPublic changes it while the room is open.
void HostRelay(const std::string& relay, int inputDelay, bool isPublic = false);
void SetPublic(bool isPublic);
void JoinRelay(const std::string& relay, const std::string& code);
// Host: start the session with the player who joined, or remove them from the room.
void Start();
void Kick(int slot);
// Close the room or stop looking.
void Stop();

// Everything the window shows, as JSON: the lobby (phase, rooms, members, a refusal and its reason, this
// device's addresses) and the running session (slot, ping, waiting, lost, left, out of sync). It also does
// the automatic steps (joining the address asked for once its room answers).
std::string StatusJson();

// What this device plays (NetplayCompat), for the window: {"ready", "patch", "mods", "files", "compat", "appCode"}.
// ready: the game's file table is loaded, so a room can be made or joined. compat and appCode are what the relay
// compares, for the list of public rooms.
std::string SetupJson();

// The session is ready on every device: writes it for the next start and returns true once; the app then
// restarts the game into it.
bool TakeRestart();

} // namespace CoopLan
