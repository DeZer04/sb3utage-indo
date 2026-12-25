#pragma once

// Mod Studio live preview (live_preview.cpp). Off unless the launcher's live mode started the game with
// BASARA_LIVE_DIR (SB3UtageLauncher --live, which the desktop Mod Studio runs): a folder of the studio's session that
// only that launcher and the studio write. The game then watches <dir>\cmd for small text commands:
//   op=textures                    the texture packs are indexed again and every replacement dropped (the studio wrote
//                                  new PNGs into its live texture pack): they show within a frame or two
//   op=files                       game files are read from new host files from now on, one line each:
//   file=<disc path>|<host path>   (the host path relative to BASARA_LIVE_DIR, inside it). Applied at sMain's frame
//                                  head once the game has left those files alone for a moment (never in the middle
//                                  of a load); the
//                                  game shows them the next time it loads them (a stage started again)
//   op=notice / text=<line>        a notice over the game
//   op=reload                      "Muat ulang karakter": in a battle, once the swaps before it are done and no scene,
//                                  loading screen or save runs, the game makes its mission area again (its own area
//                                  jump), which loads the stage and the players' archives again (the battle starts
//                                  over). Out of a battle it is refused ("reload=refused"): the next battle loads the
//                                  files anyway, as every mission made after a player file was swapped does.
// status.txt also gives "areas=" (the game's area stack, "aGame>aBattle>aMission"), "reload=" (idle, waiting,
// running, done, refused), "reload_detail=" and "files_shown=" (swapped files the game read since their swap / all).
// Each command is one file <name>.cmd (written as .tmp and renamed), done in name order and deleted. The game writes
// <dir>\status.txt (key=value lines) about twice a second. Nothing here reads a path outside BASARA_LIVE_DIR, and a
// file the disc doesn't have is never added.
namespace LivePreview {

// sMain's frame head (basara_frameskip.cpp), game thread: starts the watcher the first time (when BASARA_LIVE_DIR is
// set) and applies the file changes that wait for a quiet disc.
void FrameHead();

// Whether this run is a live preview (BASARA_LIVE_DIR set).
bool Active();

} // namespace LivePreview
