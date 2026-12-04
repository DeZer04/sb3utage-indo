#pragma once

#include <SDL3/SDL_events.h>

struct CpuContext;

// The PC in-game menu (pc_menu.cpp): what the Android app's in-game Settings gives a phone, for the Windows build,
// drawn with the runtime's ImGui overlay. F9, the menu button in the window's corner, the F10 bar's "Menu", or a
// gamepad's Guide button (or both sticks pressed) open it:
// - Cheats: the built-in cheats (cheats.cpp), More Cheats (cheats_extra.cpp) and Gecko codes (gecko.cpp), each on or
//   off, kept in Config.toml and GeckoCodes\S3HJ08.ini;
// - Save States: the five slots of hle/savestate.cpp with Save, Load and a name, and a picture of each;
// - Game: pause, FPS Limit, Game Speed, camera distance, the top-down camera, screenshots, the folders, the language.
// Keys while playing: F1-F5 load a state, Shift+F1-F5 save one, F6 or Pause holds the game, F12 takes a screenshot.
// The menu holds the game at its frame head while open (Game > Pause While the Menu Is Open). Nothing here runs in a
// LAN session (Cheats::Available) nor on Android, whose app has its own menu.
namespace PcMenu {

// sMain's frame head (basara_frameskip.cpp, before SaveState_FrameHead), game thread: holds the game while the menu
// or the pause key asks for it, drawing the menu over the last picture meanwhile.
void FrameHead(CpuContext* ctx);

// settings_overlay::HandleEvents: the hotkeys and the gamepad's menu button.
void HandleEvent(const SDL_Event& event);

// settings_overlay::Draw, inside the frame's ImGui scope: the menu, its corner button and the notices.
void Draw();

// The game's controls are off: the menu is open (or a button that closed it is still held).
bool BlocksGameInput();

// The mouse pointer stays shown (settings_overlay's auto-hide).
bool WantsCursor();

// Opens the menu (the F10 bar's Menu item).
void Open();

} // namespace PcMenu
