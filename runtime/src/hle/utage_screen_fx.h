// Screen clips: pictures with their own timing drawn over the scene and under the game's HUD (extra characters' screen
// art: the kanji of 旋盤之極, the 生命之炎 strip, the 罰 blinds). utage_roster.cpp decides what shows; see [[state.phase.screen]].
//
// A character's file rom/ui/screen_fx.bin ("SCF1", little endian) holds pictures and clips; a clip is a list of frames (60 a
// second), a frame a list of textured convex pieces, back to front, in a 1280x720 picture (y down):
//   header   "SCF1" u16 textures, u16 clips, u32 frames, u32 pieces, u32 verts
//   texture  u16 w, u16 h, u32 offset of its RGBA8 pixels (premultiplied) from the file start
//   clip     char name[24], u32 first frame, u32 frames
//   frame    u32 first piece, u32 pieces
//   piece    u8 texture, u8 verts, u8 slot (255: none), u8 flags (bits 0-1 anchor 0 centre, 1 left, 2 right edge; bit 2: it
//            darkens the picture, dst x (1 - colour)), u32 first vert
//   vert     s16 x, s16 y (1/8 px), u16 u, u16 v (1/32768), u8 r, g, b, a (premultiplied)
// "<name>@2" is a clip's version for one half of the 2-player screen (drawn for the upper half, 360 px high).
#pragma once

#include <cstdint>
#include <string>

struct CpuContext;

namespace UtageScreenFx {

// The file's id, or -1 without one (host path; read once, a failed one is not tried again).
int Open(const std::string& hostPath);
// The clip's index, or -1.
int Clip(int file, const std::string& name);
int Frames(int file, int clip);

struct Picture {
    int file = -1, clip = -1;
    int frame = 0;
    float alpha = 1.0f;
    int half = -1;              // -1 the whole picture, 0 / 1 the upper / lower half (player 1 / 2 of the split screen)
    bool overHud = false;       // over the game's HUD instead of under it
    int8_t slots[4] = {-1, -1, -1, -1};  // the picture a slot piece shows: its u + n / 8; -1 = the piece is left out
};

// At each frame head on the game thread: forgets the last frame's pictures.
void BeginFrame();
// A picture for this frame, over the ones shown before it.
void Show(const Picture& p);
// Draws the file's textures once unseen, one a frame, so the first clip of the fight does not wait for their upload and
// for the pipelines: false when that is done.
bool Warm(int file);
// Whether the last frame's pictures were really drawn (the game's HUD was up).
bool Drawn(int half);
// The picture's aspect (width / height), as the display settings give it.
float Aspect();
// Two players' split screen: the second viewport has a camera and is on.
bool SplitScreen();

}  // namespace UtageScreenFx
