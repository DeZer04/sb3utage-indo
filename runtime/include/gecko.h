#pragma once

#include <string>
#include <string_view>

// Gecko codes (the cheat codes of the Wii's Gecko OS and USB Gecko, as Dolphin runs them) for Sengoku Basara 3
// Utage (S3HJ08): gecko.cpp. Only codes that change the game's data run here. The game's code is recompiled
// ahead of time, so codes that patch or insert PowerPC instructions (C0/C2, writes into .text) cannot work and
// are refused when they are set. Codes run once a frame on the guest thread, never in a LAN session.
namespace Gecko {

// Sets the codes from the text of a Dolphin game INI (S3HJ08.ini): its [Gecko] codes, run when named in
// [Gecko_Enabled]; `on` false stops all of them. Any thread; the same text and switch again change nothing.
// Returns one line per [Gecko] code, in order: "<state>\t<detail>", state R = can run, A = changes the game's
// code or runs PowerPC code (cannot run in this port), I = invalid; the detail names the line and why (ASCII).
std::string SetCodes(bool on, std::string_view ini);

// The same lines for the codes set now, with state O for a code turned off while it ran (the detail says why).
std::string States();

// Runs the enabled codes: once a frame on the guest thread (Utage's fps manager hook, frame head).
void RunFrame();

} // namespace Gecko
