#ifndef AURORA_IMGUI_H
#define AURORA_IMGUI_H

#include <imgui.h>

#ifdef __cplusplus
#include <cstdint>

extern "C" {
#else
#include "stdint.h"
#endif

ImTextureID aurora_imgui_add_texture(uint32_t width, uint32_t height, const void* rgba8);
// The in-app recorder takes the game's picture without the overlays. What belongs to the game (the roster's 固有奥義 slots
// and QTE buttons) is drawn into this list too: null while nothing is recorded, else a list in display coordinates that
// goes over the recorded picture. The arguments say where the game's picture lies on the display. Inside an ImGui frame.
ImDrawList* aurora_imgui_recorded_list(float left, float top, float width, float height);

#ifdef __cplusplus
}
#endif

#endif
