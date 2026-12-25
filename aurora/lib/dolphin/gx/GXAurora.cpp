#include "dolphin/gx/GXAurora.h"

#include <algorithm>
#include <cmath>
#include <limits>

#include "__gx.h"
#include "gx.hpp"
#include "../../gx/gx_thread.hpp"
#include "../../window.hpp"
#include "../vi/vi_internal.hpp"

#include "../../gfx/common.hpp"
#include "../../gx/fifo.hpp"
#include "../../gx/command_processor.hpp"
#include <aurora/gfx.h>

// Single definition for the `Log` that gx.hpp declares for this directory.
aurora::Module Log("aurora::gx");

static void GXWriteString(const char* label) {
  auto length = strlen(label);

  if (length > std::numeric_limits<u16>::max()) {
    Log.warn("Debug marker size over u16 max, truncating");
    length = std::numeric_limits<u16>::max();
  }

  GX_WRITE_U16(length);
  GX_WRITE_DATA(label, length);
}

void GXPushDebugGroup(const char* label) {
  GX_WRITE_AURORA(GX_LOAD_AURORA_DEBUG_GROUP_PUSH);
  GXWriteString(label);
}

void GXPopDebugGroup() { GX_WRITE_AURORA(GX_LOAD_AURORA_DEBUG_GROUP_POP); }

void GXInsertDebugMarker(const char* label) {
  GX_WRITE_AURORA(GX_LOAD_AURORA_DEBUG_MARKER_INSERT);
  GXWriteString(label);
}

void AuroraSetViewportPolicy(AuroraViewportPolicy policy) {
  AURORA_GX_SYNC(Settings);
  const bool changed = g_gxState.viewportPolicy != policy;
  if (changed) {
    // Finish commands using the old framebuffer mapping before changing it.
    aurora::gx::fifo::drain();
  }
  g_gxState.viewportPolicy = policy;
  aurora::window::set_frame_buffer_aspect_fit(policy == AURORA_VIEWPORT_FIT);
  aurora::window::set_force_aspect_16_9(policy == AURORA_VIEWPORT_16_9);
  aurora::window::set_present_surface_fill(policy == AURORA_VIEWPORT_STRETCH);
  if (changed) {
    // Reapply the guest viewport and scissor after a resize.
    aurora::gx::set_logical_viewport(g_gxState.logicalViewport);
    aurora::gx::set_logical_scissor(g_gxState.logicalScissor);
  }
}

void AuroraGetRenderSize(u32* width, u32* height) {
  AURORA_GX_SYNC(Query);
  // The guest CPU thread uses this safe render-size value outside render passes.
  const auto renderSize = aurora::gfx::get_frame_buffer_size();
  if (width != nullptr) {
    *width = renderSize.x;
  }
  if (height != nullptr) {
    *height = renderSize.y;
  }
}

void AuroraGetPictureSize(u32* width, u32* height) {
  AURORA_GX_SYNC(Query);
  const auto renderSize = aurora::gfx::get_frame_buffer_size();
  const auto [baseWidth, baseHeight] = aurora::vi::configured_fb_size();
  const auto [visibleWidth, visibleHeight] = aurora::vi::visible_fb_size();
  const auto scaled = [](u32 size, u32 part, u32 whole) {
    return whole == 0 ? size : static_cast<u32>(std::lround(static_cast<double>(size) * part / whole));
  };
  if (width != nullptr) {
    *width = scaled(renderSize.x, std::min(visibleWidth, baseWidth), baseWidth);
  }
  if (height != nullptr) {
    *height = scaled(renderSize.y, std::min(visibleHeight, baseHeight), baseHeight);
  }
}

void AuroraGetSurfaceSize(u32* width, u32* height) {
  const auto windowSize = aurora::window::get_window_size();
  if (width != nullptr) {
    *width = windowSize.native_fb_width;
  }
  if (height != nullptr) {
    *height = windowSize.native_fb_height;
  }
}

void GXSetViewportRender(f32 left, f32 top, f32 wd, f32 ht, f32 nearz, f32 farz) {
  GX_WRITE_AURORA(GX_LOAD_AURORA_VIEWPORT_RENDER);
  GX_WRITE_F32(left);
  GX_WRITE_F32(top);
  GX_WRITE_F32(wd);
  GX_WRITE_F32(ht);
  GX_WRITE_F32(nearz);
  GX_WRITE_F32(farz);
}

void GXSetScissorRender(u32 left, u32 top, u32 wd, u32 ht) {
  GX_WRITE_AURORA(GX_LOAD_AURORA_SCISSOR_RENDER);
  GX_WRITE_U32(left);
  GX_WRITE_U32(top);
  GX_WRITE_U32(wd);
  GX_WRITE_U32(ht);
}

namespace {
void WriteMappedRenderState(const aurora::gx::MappedRenderState& mapped) {
  GXSetViewportRender(mapped.viewport.left, mapped.viewport.top, mapped.viewport.width, mapped.viewport.height,
                      mapped.viewport.znear, mapped.viewport.zfar);
  GXSetScissorRender(static_cast<u32>(std::max(mapped.scissor.x, 0)),
                     static_cast<u32>(std::max(mapped.scissor.y, 0)),
                     static_cast<u32>(std::max(mapped.scissor.width, 0)),
                     static_cast<u32>(std::max(mapped.scissor.height, 0)));
}
} // namespace

void GXSetViewportScissorRenderSafeArea(f32 aspect) {
  // Reads decoded viewport state, then writes FIFO registers: both belong to the producer once idle.
  AURORA_GX_SYNC(Query);
  const auto [targetWidth, targetHeight] = aurora::gfx::get_render_target_size();
  if (targetWidth == 0 || targetHeight == 0 || !std::isfinite(aspect) || aspect <= 0.0f) {
    return;
  }

  // Apply queued viewport changes before direct layout draws use the safe area.
  aurora::gx::fifo::drain();
  auto mapped = aurora::gx::map_logical_render_state();
  const float targetAspect = static_cast<float>(targetWidth) / static_cast<float>(targetHeight);

  float safeLeft = 0.0f;
  float safeTop = 0.0f;
  float safeWidth = static_cast<float>(targetWidth);
  float safeHeight = static_cast<float>(targetHeight);
  if (targetAspect > aspect) {
    safeWidth = safeHeight * aspect;
    safeLeft = (static_cast<float>(targetWidth) - safeWidth) * 0.5f;
  } else if (targetAspect < aspect) {
    safeHeight = safeWidth / aspect;
    safeTop = (static_cast<float>(targetHeight) - safeHeight) * 0.5f;
  }

  const float scaleX = safeWidth / static_cast<float>(targetWidth);
  const float scaleY = safeHeight / static_cast<float>(targetHeight);
  mapped.viewport.left = safeLeft + mapped.viewport.left * scaleX;
  mapped.viewport.top = safeTop + mapped.viewport.top * scaleY;
  mapped.viewport.width *= scaleX;
  mapped.viewport.height *= scaleY;

  const float scissorLeft = safeLeft + static_cast<float>(mapped.scissor.x) * scaleX;
  const float scissorTop = safeTop + static_cast<float>(mapped.scissor.y) * scaleY;
  const float scissorRight =
      safeLeft + static_cast<float>(mapped.scissor.x + mapped.scissor.width) * scaleX;
  const float scissorBottom =
      safeTop + static_cast<float>(mapped.scissor.y + mapped.scissor.height) * scaleY;
  const int32_t left = std::clamp(static_cast<int32_t>(std::floor(scissorLeft)), 0,
                                  static_cast<int32_t>(targetWidth));
  const int32_t top = std::clamp(static_cast<int32_t>(std::floor(scissorTop)), 0,
                                 static_cast<int32_t>(targetHeight));
  const int32_t right = std::clamp(static_cast<int32_t>(std::ceil(scissorRight)), left,
                                   static_cast<int32_t>(targetWidth));
  const int32_t bottom = std::clamp(static_cast<int32_t>(std::ceil(scissorBottom)), top,
                                    static_cast<int32_t>(targetHeight));
  mapped.scissor = {left, top, right - left, bottom - top};

  WriteMappedRenderState(mapped);
}

void GXRestoreViewportScissorRender() {
  AURORA_GX_SYNC(Query);
  // Run queued GX draws before leaving the direct layout safe area.
  aurora::gx::fifo::drain();
  WriteMappedRenderState(aurora::gx::map_logical_render_state());
}

void GXSetTexCopySrcRender(u16 left, u16 top, u16 wd, u16 ht) {
  AURORA_GX_FORWARD(GXSetTexCopySrcRender(left, top, wd, ht));
  aurora::gx::g_gxState.texCopySrc = {left, top, wd, ht};
  aurora::gx::g_gxState.texCopySrcRenderSpace = true;
}

void GXCreateFrameBuffer(u32 width, u32 height) {
  AURORA_GX_FORWARD(GXCreateFrameBuffer(width, height));
  aurora::gx::fifo::drain();
  aurora::gfx::begin_offscreen(width, height);
}

void GXRestoreFrameBuffer() {
  AURORA_GX_FORWARD(GXRestoreFrameBuffer());
  aurora::gx::fifo::drain();
  aurora::gfx::end_offscreen();
}

// See aurora/gfx.h. One TEV stage (texel x vertex colour), no depth, no alpha test: what much of the game's own 2D uses.
void* aurora_gx_picture_texture(const void* pixels, uint16_t width, uint16_t height, uint32_t mips) {
  if (pixels == nullptr || width == 0 || height == 0) return nullptr;
  auto* obj = new GXTexObj{};
  GXInitTexObj(obj, pixels, width, height, GX_TF_RGBA8_PC, GX_CLAMP, GX_CLAMP, mips > 1 ? GX_TRUE : GX_FALSE);
  GXInitTexObjLOD(obj, mips > 1 ? GX_LIN_MIP_LIN : GX_LINEAR, GX_LINEAR, 0.0f, mips > 1 ? static_cast<float>(mips - 1) : 0.0f,
                  0.0f, GX_FALSE, GX_FALSE, GX_ANISO_1);
  return obj;
}

static void PicturesBegin() {
  AURORA_GX_FORWARD(PicturesBegin());
  aurora::gx::fifo::drain();
  aurora::gx::fifo::pictures::begin();
}

static void PicturesEnd() {
  AURORA_GX_FORWARD(PicturesEnd());
  aurora::gx::fifo::drain();
  aurora::gx::fifo::pictures::end();
}

bool aurora_gx_draw_pictures(const AuroraPictureVertex* vertices, const AuroraPictureBatch* batches, uint32_t batchCount) {
  if (vertices == nullptr || batches == nullptr || batchCount == 0 || aurora::gx::fifo::in_display_list()) return false;
  const __GXData_struct game = *__gx;
  PicturesBegin();
  // The lines the display copy shows, not the 640x528 workspace: a 456 line game would show the picture 1.16 times too tall.
  const auto whole = aurora::vi::configured_fb_size();
  auto fb = aurora::vi::visible_fb_size();
  fb.x = std::min(fb.x, whole.x);
  fb.y = std::min(fb.y, whole.y);
  GXSetScissorBoxOffset(0, 0);
  GXSetViewport(0.0f, 0.0f, static_cast<f32>(fb.x), static_cast<f32>(fb.y), 0.0f, 1.0f);
  GXSetScissor(0, 0, fb.x, fb.y);
  // A view 2 units wide: the widescreen rules leave it alone (they look for screen-sized ones).
  const f32 proj[4][4] = {{1.0f, 0.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f, 0.0f}, {0.0f, 0.0f, -1.0f, -0.5f}, {0.0f, 0.0f, 0.0f, 1.0f}};
  GXSetProjection(proj, GX_ORTHOGRAPHIC);
  const f32 identity[3][4] = {{1.0f, 0.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 1.0f, 0.0f}};
  GXLoadPosMtxImm(identity, GX_PNMTX0);
  GXSetCurrentMtx(GX_PNMTX0);
  GXClearVtxDesc();
  GXSetVtxDesc(GX_VA_POS, GX_DIRECT);
  GXSetVtxDesc(GX_VA_CLR0, GX_DIRECT);
  GXSetVtxDesc(GX_VA_TEX0, GX_DIRECT);
  GXSetVtxAttrFmt(GX_VTXFMT7, GX_VA_POS, GX_POS_XYZ, GX_F32, 0);
  GXSetVtxAttrFmt(GX_VTXFMT7, GX_VA_CLR0, GX_CLR_RGBA, GX_RGBA8, 0);
  GXSetVtxAttrFmt(GX_VTXFMT7, GX_VA_TEX0, GX_TEX_ST, GX_F32, 0);
  GXSetNumChans(1);
  GXSetChanCtrl(GX_COLOR0A0, GX_FALSE, GX_SRC_REG, GX_SRC_VTX, 0, GX_DF_NONE, GX_AF_NONE);
  GXSetNumTexGens(1);
  GXSetTexCoordGen(GX_TEXCOORD0, GX_TG_MTX2x4, GX_TG_TEX0, GX_IDENTITY);
  GXSetNumIndStages(0);
  GXSetNumTevStages(1);
  GXSetTevDirect(GX_TEVSTAGE0);
  GXSetTevSwapModeTable(GX_TEV_SWAP0, GX_CH_RED, GX_CH_GREEN, GX_CH_BLUE, GX_CH_ALPHA);
  GXSetTevSwapMode(GX_TEVSTAGE0, GX_TEV_SWAP0, GX_TEV_SWAP0);
  GXSetTevOrder(GX_TEVSTAGE0, GX_TEXCOORD0, GX_TEXMAP0, GX_COLOR0A0);
  GXSetTevOp(GX_TEVSTAGE0, GX_MODULATE);
  GXSetAlphaCompare(GX_ALWAYS, 0, GX_AOP_AND, GX_ALWAYS, 0);
  GXSetFog(GX_FOG_NONE, 0.0f, 1.0f, 0.1f, 1.0f, GXColor{0, 0, 0, 0});
  GXSetCullMode(GX_CULL_NONE);
  GXSetZMode(GX_FALSE, GX_ALWAYS, GX_FALSE);
  GXSetColorUpdate(GX_TRUE);
  GXSetAlphaUpdate(GX_FALSE);
  GXSetDstAlpha(GX_FALSE, 0);
  for (uint32_t i = 0; i < batchCount; ++i) {
    const AuroraPictureBatch& b = batches[i];
    if (b.texture == nullptr || b.count < 3) continue;
    GXTexObj obj = *static_cast<const GXTexObj*>(b.texture);
    GXLoadTexObj(&obj, GX_TEXMAP0);
    GXSetBlendMode(GX_BM_BLEND, b.darken != 0 ? GX_BL_ZERO : GX_BL_ONE, b.darken != 0 ? GX_BL_INVSRCCLR : GX_BL_INVSRCALPHA,
                   GX_LO_CLEAR);
    for (uint32_t at = 0; at < b.count; at += 3000) {
      const uint32_t n = std::min<uint32_t>(b.count - at, 3000);
      GXBegin(GX_TRIANGLES, GX_VTXFMT7, static_cast<u16>(n));
      for (uint32_t k = 0; k < n; ++k) {
        const AuroraPictureVertex& v = vertices[b.first + at + k];
        GXPosition3f32(v.x, v.y, 0.0f);
        GXColor4u8(v.rgba[0], v.rgba[1], v.rgba[2], v.rgba[3]);
        GXTexCoord2f32(v.u, v.v);
      }
      GXEnd();
    }
  }
  PicturesEnd();
  *__gx = game;
  return true;
}
