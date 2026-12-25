#include <absl/container/flat_hash_set.h>
#include <array>
#include "command_processor.hpp"
#include "gx_thread.hpp"

#include "../gfx/common.hpp"
#include "../dolphin/gx/__gx.h"
#include "../gfx/texture_replacement.hpp"
#include "dolphin/gx/GXAurora.h"
#include "gx.hpp"
#include "gx_fmt.hpp"
#include "frame_interpolation.hpp"
#include "pipeline.hpp"
#include "shader_info.hpp"
#include "vertex_loader.hpp"
#include "../internal.hpp"

#include <absl/container/flat_hash_map.h>
#include <tracy/Tracy.hpp>

#include <algorithm>
#include <atomic>
#include <bit>
#include <cstdlib>
#include <chrono>
#include <string_view>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <memory>
#include <optional>
#include <new>
#include <type_traits>
#include <vector>

namespace aurora::gx {
u32 g_vtxArrayEpoch = 1;
bool write_raw_draw(GXPrimitive prim, GXVtxFmt vtxFmt, const void* vertices, u16 vtxCount, u32 vertexBytes);  // GXVert.cpp
}

namespace aurora::gx::fifo {
static Module Log("aurora::gx::fifo");
static void dump_fifo_desync(const char* reason, const u8* data, u32 pos, u32 size);

using IndexBuffer = std::vector<u16>;

static u32 prepare_idx_template(IndexBuffer& buf, GXPrimitive prim, u16 vtxCount, bool nativeList) {
  size_t writePos = 0;
  if (nativeList) {
    // Native line/point list (vertex inputs on a GPU without vertex storage buffers, gx
    // apply_setting_keys): GX_LINES as its pairs, GX_LINESTRIP as one pair per segment, GX_POINTS as is.
    const u32 count = prim == GX_LINESTRIP ? (static_cast<u32>(vtxCount) - 1u) * 2u
                      : prim == GX_LINES   ? static_cast<u32>(vtxCount) & ~1u
                                           : vtxCount;
    buf.resize(count);
    for (u32 i = 0; i < count; ++i) {
      buf[writePos++] = static_cast<u16>(prim == GX_LINESTRIP ? (i + 1u) / 2u : i);
    }
  } else if (prim == GX_QUADS) {
    // GX renders a three-vertex remainder as a triangle. One/two are ignored.
    const u32 completeVertices = static_cast<u32>(vtxCount) & ~3u;
    buf.resize((completeVertices / 4u) * 6u + (vtxCount % 4u == 3u ? 3u : 0u));

    for (u32 v = 0; v < completeVertices; v += 4) {
      const u16 idx0 = v;
      const u16 idx1 = static_cast<u16>(v + 1);
      const u16 idx2 = static_cast<u16>(v + 2);
      const u16 idx3 = static_cast<u16>(v + 3);
      buf[writePos++] = idx0;
      buf[writePos++] = idx1;
      buf[writePos++] = idx2;
      buf[writePos++] = idx2;
      buf[writePos++] = idx3;
      buf[writePos++] = idx0;
    }
    if (vtxCount % 4u == 3u) {
      buf[writePos++] = static_cast<u16>(completeVertices);
      buf[writePos++] = static_cast<u16>(completeVertices + 1u);
      buf[writePos++] = static_cast<u16>(completeVertices + 2u);
    }
  } else if (prim == GX_TRIANGLES) {
    const u32 completeVertices = (static_cast<u32>(vtxCount) / 3u) * 3u;
    buf.resize(completeVertices);
    for (u32 v = 0; v < completeVertices; ++v) {
      buf[writePos++] = v;
    }
  } else if (prim == GX_TRIANGLEFAN) {
    const u32 indexCount = vtxCount < 3 ? 0u : (static_cast<u32>(vtxCount) - 2u) * 3u;
    buf.resize(indexCount);
    for (u32 v = 0; indexCount != 0 && v < vtxCount; ++v) {
      if (v < 3) {
        buf[writePos++] = v;
        continue;
      }
      buf[writePos++] = 0;
      buf[writePos++] = static_cast<u16>(v - 1);
      buf[writePos++] = v;
    }
  } else if (prim == GX_TRIANGLESTRIP) {
    const u32 indexCount = vtxCount < 3 ? 0u : (static_cast<u32>(vtxCount) - 2u) * 3u;
    buf.resize(indexCount);
    for (u32 v = 0; indexCount != 0 && v < vtxCount; ++v) {
      if (v < 3) {
        buf[writePos++] = v;
        continue;
      }
      if ((v & 1) == 0) {
        buf[writePos++] = static_cast<u16>(v - 2);
        buf[writePos++] = static_cast<u16>(v - 1);
      } else {
        buf[writePos++] = static_cast<u16>(v - 1);
        buf[writePos++] = static_cast<u16>(v - 2);
      }
      buf[writePos++] = v;
    }
  } else if (prim == GX_LINES || prim == GX_LINESTRIP || prim == GX_POINTS) {
    buf = {0, 1, 3, 3, 2, 0};
    writePos = 6;
  } else
    UNLIKELY FATAL("unsupported primitive type {}", static_cast<u32>(prim));
  CHECK(writePos == buf.size(), "index template size mismatch ({} != {})", writePos, buf.size());
  return static_cast<u32>(writePos);
}

// Empty/incomplete draws consume FIFO bytes but cannot produce a primitive.
static bool has_complete_primitive(GXPrimitive prim, u16 count) {
  if (prim == GX_POINTS) return count >= 1;
  if (prim == GX_LINES || prim == GX_LINESTRIP) return count >= 2;
  return count >= 3;
}

// GX FIFO opcodes - use CP_ prefix to avoid clashing with GXCommandList.h macros
static constexpr u8 CP_CMD_NOP = GX_NOP;
static constexpr u8 CP_CMD_LOAD_CP_REG = GX_LOAD_CP_REG;
static constexpr u8 CP_CMD_LOAD_XF_REG = GX_LOAD_XF_REG;
static constexpr u8 CP_CMD_LOAD_INDX_A = GX_LOAD_INDX_A;
static constexpr u8 CP_CMD_LOAD_INDX_B = GX_LOAD_INDX_B;
static constexpr u8 CP_CMD_LOAD_INDX_C = GX_LOAD_INDX_C;
static constexpr u8 CP_CMD_LOAD_INDX_D = GX_LOAD_INDX_D;
static constexpr u8 CP_CMD_CALL_DL = GX_CMD_CALL_DL;
static constexpr u8 CP_CMD_INVAL_VTX = GX_CMD_INVL_VC;
static constexpr u8 CP_CMD_LOAD_BP_REG = GX_LOAD_BP_REG & GX_OPCODE_MASK;

// Primitive type mask
static constexpr u8 CP_OPCODE_MASK = GX_OPCODE_MASK;
static constexpr u8 CP_VAT_MASK = GX_VAT_MASK;
static constexpr u8 CP_PRIMITIVE_START = 0x80;
static constexpr u8 CP_PRIMITIVE_END = 0xBF;

// Read helpers for big/little endian
#if _MSC_VER
template<typename T>
__forceinline // Yes, this was necessary.
inline T unaligned_load(const T* ptr) {
  return *static_cast<const __unaligned T*>(ptr);
}
#else
template<typename T>
inline T unaligned_load(const T* ptr) {
  T copy;
  memcpy(&copy, ptr, sizeof(T));
  return copy;
}
#endif

static inline u16 read_u16(const u8* ptr, bool bigEndian) {
  const u16 val = unaligned_load(reinterpret_cast<const u16*>(ptr));
  if (bigEndian) {
    return bswap(val);
  }
  return val;
}

static inline u32 read_u32(const u8* ptr, bool bigEndian) {
  const u32 val = unaligned_load(reinterpret_cast<const u32*>(ptr));
  if (bigEndian) {
    return bswap(val);
  }
  return val;
}

static bool is_draw_cmd(u8 cmd) {
  return cmd >= CP_PRIMITIVE_START && cmd <= CP_PRIMITIVE_END;
}

static GXPrimitive primitive_from_draw_cmd(u8 cmd) {
  switch (cmd & CP_OPCODE_MASK) {
  case GX_DRAW_QUADS:
  case 0x88:
    return GX_QUADS;
  case GX_DRAW_TRIANGLES:
    return GX_TRIANGLES;
  case GX_DRAW_TRIANGLE_STRIP:
    return GX_TRIANGLESTRIP;
  case GX_DRAW_TRIANGLE_FAN:
    return GX_TRIANGLEFAN;
  case GX_DRAW_LINES:
    return GX_LINES;
  case GX_DRAW_LINE_STRIP:
    return GX_LINESTRIP;
  case GX_DRAW_POINTS:
    return GX_POINTS;
  default:
    UNLIKELY FATAL("unsupported primitive command 0x{:02X}", cmd);
  }
}




static u32 bp_get(u32 reg, u32 size, u32 shift);
static inline f32 read_f32(const u8* ptr, bool bigEndian);

static GXPixelFmt decode_pixel_fmt(u32 peCtrl, u32 cmode1) {
  switch (bp_get(peCtrl, 3, 0)) {
  case 0:
    return GX_PF_RGB8_Z24;
  case 1:
    return GX_PF_RGBA6_Z24;
  case 2:
    return GX_PF_RGB565_Z16;
  case 3:
    return GX_PF_Z24;
  case 4:
    switch (bp_get(cmode1, 2, 9)) {
    case 0:
      return GX_PF_Y8;
    case 1:
      return GX_PF_U8;
    case 2:
      return GX_PF_V8;
    default:
      Log.warn("command_processor: unsupported cmode1 pixel subtype {}", bp_get(cmode1, 2, 9));
      return GX_PF_Y8;
    }
  case 5:
    return GX_PF_YUV420;
  default:
    Log.warn("command_processor: unsupported PE pixel format {}", bp_get(peCtrl, 3, 0));
    return GX_PF_RGB8_Z24;
  }
}

static inline u64 read_u64(const u8* ptr, bool bigEndian) {
  u64 loaded;
  // Unaligned-safe load
  memcpy(&loaded, ptr, sizeof(u64));

  if (bigEndian) {
    return bswap(loaded);
  }

  return loaded;
}

struct TexBpRegMapping {
  u8 texMapId;
  enum class Kind : uint8_t { Mode0, Mode1, Image0, Image1, Image2, Image3, Tlut } kind;
};

static std::optional<TexBpRegMapping> decode_tex_bp_reg(u32 regId) {
  constexpr std::array mode0Ids{0x80u, 0x81u, 0x82u, 0x83u, 0xA0u, 0xA1u, 0xA2u, 0xA3u};
  constexpr std::array mode1Ids{0x84u, 0x85u, 0x86u, 0x87u, 0xA4u, 0xA5u, 0xA6u, 0xA7u};
  constexpr std::array image0Ids{0x88u, 0x89u, 0x8Au, 0x8Bu, 0xA8u, 0xA9u, 0xAAu, 0xABu};
  constexpr std::array image1Ids{0x8Cu, 0x8Du, 0x8Eu, 0x8Fu, 0xACu, 0xADu, 0xAEu, 0xAFu};
  constexpr std::array image2Ids{0x90u, 0x91u, 0x92u, 0x93u, 0xB0u, 0xB1u, 0xB2u, 0xB3u};
  constexpr std::array image3Ids{0x94u, 0x95u, 0x96u, 0x97u, 0xB4u, 0xB5u, 0xB6u, 0xB7u};
  constexpr std::array tlutIds{0x98u, 0x99u, 0x9Au, 0x9Bu, 0xB8u, 0xB9u, 0xBAu, 0xBBu};

  for (u8 i = 0; i < MaxTextures; ++i) {
    if (regId == mode0Ids[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Mode0};
    }
    if (regId == mode1Ids[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Mode1};
    }
    if (regId == image0Ids[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Image0};
    }
    if (regId == image1Ids[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Image1};
    }
    if (regId == image2Ids[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Image2};
    }
    if (regId == image3Ids[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Image3};
    }
    if (regId == tlutIds[i]) {
      return TexBpRegMapping{.texMapId = i, .kind = TexBpRegMapping::Kind::Tlut};
    }
  }
  return std::nullopt;
}

// Helper to convert packed RGBA8 to Vec4<float>
static Vec4<float> unpack_color(u32 packed) {
  return {
      static_cast<float>(packed >> 24 & 0xFF) / 255.f,
      static_cast<float>(packed >> 16 & 0xFF) / 255.f,
      static_cast<float>(packed >> 8 & 0xFF) / 255.f,
      static_cast<float>(packed & 0xFF) / 255.f,
  };
}

static inline f32 read_f32(const u8* ptr, bool bigEndian) {
  u32 bits = read_u32(ptr, bigEndian);
  f32 val;
  std::memcpy(&val, &bits, sizeof(val));
  return val;
}

// Marks draw state dirty *and* invalidates the resolved-pipeline memo.
static inline void mark_pipeline_state_dirty() noexcept {
  g_gxState.stateDirty = true;
  g_gxState.pipelineStateGeneration = next_gx_state_epoch();
}

// Rejects a malformed XF write in release builds.
#define XF_REQUIRE(cond, msg, ...)                                                                                     \
  do {                                                                                                                 \
    if (!(cond)) UNLIKELY {                                                                                            \
      CHECK(cond, msg, ##__VA_ARGS__);                                                                                  \
      Log.warn(msg, ##__VA_ARGS__);                                                                                     \
      return true;                                                                                                     \
    }                                                                                                                  \
  } while (0)

static bool copy_xf_data(u32 addr, const u8* data, u32 len, bool bigEndian) {
  if (addr < 0x78) {
    // Position matrices (0x0000 - 0x0077)
    u32 mtxIdx = addr / 12;
    u32 startOffset = addr % 12;
    // We only support full writes to matrices
    XF_REQUIRE(mtxIdx < MaxPnMtx, "XF: PosMtx copy oob; mtxIdx={}", mtxIdx);
    XF_REQUIRE(startOffset == 0 && len == 12, "XF: PosMtx sub-copy unsupported: offs={}, len={}", startOffset, len);
    auto& mtx = g_gxState.pnMtx[mtxIdx].pos;
    f32* flat = reinterpret_cast<f32*>(&mtx);
    for (u32 i = 0; i < len; i++) {
      flat[i] = read_f32(data + i * 4, bigEndian);
    }
    g_gxState.stateDirty = true;
    return true;
  } else if (addr < 0x0F0) {
    // Texture matrices (0x078-0x0EF)
    u32 texBase = addr - 0x078;
    u32 mtxIdx = texBase / 12;
    u32 startOffset = texBase % 12;
    XF_REQUIRE(mtxIdx < MaxTexMtx, "XF TexMtx copy oob; mtxIdx={}", mtxIdx);
    XF_REQUIRE(startOffset == 0 && (len == 8 || len == 12), "XF TexMtx sub-copy unsupported: offs={}, len={}",
               startOffset, len);

    // Determine if 2x4 or 3x4 from count
    auto& mtx = g_gxState.texMtxs[mtxIdx];
    f32* flat = reinterpret_cast<f32*>(&mtx);
    for (u32 i = 0; i < len; i++) {
      flat[i] = read_f32(data + i * 4, bigEndian);
    }
    g_gxState.stateDirty = true;
    return true;
  } else if (addr >= 0x400 && addr < 0x45A) {
    // Normal matrices (0x400-0x459)
    u32 nrmBase = addr - 0x400;
    u32 mtxIdx = nrmBase / 9;
    u32 startOffset = nrmBase % 9;
    // We only support full writes to matrices
    XF_REQUIRE(mtxIdx < MaxPnMtx, "XF: NrmMtx copy oob; mtxIdx={}", mtxIdx);
    XF_REQUIRE(startOffset == 0 && len == 9, "XF: NrmMtx sub-copy unsupported: offs={}, len={}", startOffset, len);
    auto& mtx = g_gxState.pnMtx[mtxIdx].nrm;
    f32* flat = reinterpret_cast<f32*>(&mtx);
    for (u32 i = 0; i < len; i++) {
      u32 xfIdx = i;
      u32 row = xfIdx / 3;
      u32 col = xfIdx % 3;
      if (row < 3) {
        flat[row * 4 + col] = read_f32(data + i * 4, bigEndian);
      }
    }
    g_gxState.stateDirty = true;
    return true;
  } else if (addr >= 0x500 && addr < 0x5F0) {
    // Post-transform texture matrices (0x500-0x5EF)
    u32 ptBase = addr - 0x500;
    u32 mtxIdx = ptBase / 12;
    u32 startOffset = ptBase % 12;
    XF_REQUIRE(mtxIdx < MaxPTTexMtx, "XF: PTTexMtx copy oob; mtxIdx={}", mtxIdx);
    XF_REQUIRE(startOffset == 0 && len == 12, "XF: PTTexMtx sub-copy unsupported: offs={}, len={}", startOffset, len);
    auto& mtx = g_gxState.ptTexMtxs[mtxIdx];
    f32* flat = reinterpret_cast<f32*>(&mtx);
    for (u32 i = 0; i < len; i++) {
      flat[startOffset + i] = read_f32(data + i * 4, bigEndian);
    }
    g_gxState.stateDirty = true;
    return true;
  } else if (addr >= 0x600 && addr < 0x680) {
    // Lights (0x600-0x67F) - 8 lights, 16 values each
    u32 lightBase = addr - 0x600;
    u32 lightIdx = lightBase / 0x10;
    u32 startOffset = lightBase % 0x10;
    XF_REQUIRE(lightIdx < GX::MaxLights, "XF: Light copy oob; lightIdx={}", lightIdx);
    XF_REQUIRE(startOffset + len <= 0x10,
               "XF: Light copy that crosses across light boundaries unsupported: offs={}, len={}", startOffset, len);
    auto& light = g_gxState.lights[lightIdx];
    for (u32 i = 0; i < len; i++) {
      u32 field = startOffset + i;
      f32 val = read_f32(data + i * 4, bigEndian);
      u32 ival = read_u32(data + i * 4, bigEndian);
      switch (field) {
      case 3: // Color (packed u32)
        light.color = unpack_color(ival);
        break;
      case 4:
        light.cosAtt[0] = val;
        break; // a0
      case 5:
        light.cosAtt[1] = val;
        break; // a1
      case 6:
        light.cosAtt[2] = val;
        break; // a2
      case 7:
        light.distAtt[0] = val;
        break; // k0
      case 8:
        light.distAtt[1] = val;
        break; // k1
      case 9:
        light.distAtt[2] = val;
        break; // k2
      case 10:
        light.pos[0] = val;
        break; // px
      case 11:
        light.pos[1] = val;
        break; // py
      case 12:
        light.pos[2] = val;
        break; // pz
      case 13:
        light.dir[0] = val;
        break; // nx
      case 14:
        light.dir[1] = val;
        break; // ny
      case 15:
        light.dir[2] = val;
        break; // nz
      default:
        break; // padding (0-2)
      }
    }
    g_gxState.preparedLightsDirty = true;
    g_gxState.stateDirty = true;
    return true;
  }
  return false;
}

static void apply_xf_projection();
static void apply_xf_projection_again() noexcept;
// The projection in force is doubled sideways for this device's half (own view).
static bool g_ownViewWidened = false;
static std::atomic<int> g_ownViewWanted{-1};
// PROFILE OF 18 DECEMBER: the functions of this file that carry that name were tests inside process() and what it takes in.
// They are functions of their own (never inlined, no exceptions) because clang uses a function's recorded counts only while its
// branches are the recorded ones: one test more in process() and it is compiled without them (9 % of all counts). Don't fold
// them back before there is a new recording; release109/tools/pgo_match.sh says what no longer fits.
[[gnu::noinline]] static void own_view_after_viewport() noexcept {  // apart: profile of 18 December
  // The projection may have come before its viewport.
  if ((own_view_of_viewport() == ViewHalf::Mine) != g_ownViewWidened) UNLIKELY {
    apply_xf_projection_again();
  }
}
// Own view: half a screen's camera is twice as wide as the whole screen; its middle half in width is shown, at the
// half's own height of view. That is inside what the game culls for, so nothing is missing at the edges.
// Apart: profile of 18 December (own_view_after_viewport).
[[gnu::noinline]] static f32 own_view_widen(f32 widen) noexcept {
  g_ownViewWidened = own_view_of_viewport() == ViewHalf::Mine;
  return g_ownViewWidened && g_gxState.projType != GX_ORTHOGRAPHIC ? widen * 2.0f : widen;
}

static void apply_xf_viewport() {
  const auto& vp = g_gxState.xfViewport;
  const f32 sx = vp[0];
  const f32 sy = vp[1];
  const f32 sz = vp[2];
  const f32 ox = vp[3];
  const f32 oy = vp[4];
  const f32 oz = vp[5];
  const f32 width = sx * 2.0f;
  const f32 height = -sy * 2.0f;
  constexpr f32 z24Scale = 16777216.0f;

  set_logical_viewport({
      .left = ox - 340.0f - width / 2.0f,
      .top = oy - 340.0f - height / 2.0f,
      .width = width,
      .height = height,
      .znear = (oz - sz) / z24Scale,
      .zfar = oz / z24Scale,
  });
  own_view_after_viewport();
}

// NSMBW: the screen's aspect while the game's view is widened past 16:9 (0 = off). See below.
std::atomic<float> g_widePerspectiveAspect{0.0f};
// Basara: squeeze screen-sized 2D back to 16:9 while the picture fills a wider screen (see below).
std::atomic<bool> g_fill2D{false};
// The current projection is squeezed to 16:9 by Fill 2D (see fill2d_screen_layer), by this factor.
static bool g_fill2DSqueezed = false;
static float g_fill2DSqueeze = 1.0f;
// The current projection is an orthographic one that Hor+ widened as a camera (logged by
// fill2d_screen_layer, never stretched).
static bool g_orthoHorPlus = false;
// The current projection is a perspective one that Hor+ widened, by this factor (horplus_screen_plane).
static bool g_perspHorPlus = false;
static float g_perspWiden = 1.0f;
static const bool g_logOrtho = std::getenv("BASARA_LOG_ORTHO") != nullptr;

// Taken into its one place in the decoder, as when nothing else called it (profile of 18 December, own_view_after_viewport):
// own view goes through apply_xf_projection_again.
[[gnu::always_inline]] static inline void apply_xf_projection() {
  const auto& raw = g_gxState.xfProjection;
  auto& proj = g_gxState.proj;
  proj = {};
  // NSMBW: on a screen wider than 16:9 the picture fills it, so a camera set up for 16:9 would be
  // stretched sideways. Re-derive its horizontal scale from the screen's aspect instead: the same
  // vertical view, more to the sides (Hor+), around the same centre. Cameras already set up wider
  // are left alone. That covers the perspective ones (world map, title) and the orthographic one
  // the levels are drawn with; small orthographic views (render-to-texture work) are skipped.
  float widen = 1.0f;
  const float wide = g_widePerspectiveAspect.load(std::memory_order_relaxed);
  if (wide > 0.0f && raw[0] != 0.0f && raw[2] != 0.0f) {
    const float aspect = raw[2] / raw[0];
    const bool screenSized = g_gxState.projType != GX_ORTHOGRAPHIC || 2.0f / raw[2] > 150.0f;
    // Basara: a 4:3-only game (it never reads IPL.AR); every camera is 4:3 and is widened the same way.
    // Utage's cutscene, preparation-screen and menu cameras carry the Wii's 448/480 line correction in
    // their aspect: 16:9 is 1.905 (1.778 * 480/448) and 4:3 1.429. Left out, they were stretched to the
    // screen: on a 20:9 Poco a character on the preparation screen came out 17-19% wider than in Dolphin
    // (user screenshots, 1.0.7-dev9). The 448 lines fill the screen's height here, so aspect / wide gives
    // their true proportions, as for the others. (The battle camera is widened at its source, cheats.cpp.)
    // BASARA_WIDE_CORRECTED=0 leaves the corrected ones stretched, as before.
    static const bool corrected = [] {
      const char* v = std::getenv("BASARA_WIDE_CORRECTED");
      return !(v != nullptr && *v == '0');
    }();
    // Perspective ones only: a 2D view of 640x448 counted bottom-up has the 4:3 one's aspect (1.429), and the
    // Basara gauge, drawn with one, was narrowed as a camera (x0.643) instead of squeezed with the rest of the
    // HUD (x0.857): it stood apart from the portrait it belongs to (Poco X6, 1.0.7-dev18test2).
    const bool wideCamera = (aspect > 1.68f && aspect < 1.88f) || (aspect > 1.30f && aspect < 1.37f) ||
                            (corrected && g_gxState.projType != GX_ORTHOGRAPHIC &&
                             ((aspect > 1.885f && aspect < 1.95f) || (aspect > 1.40f && aspect < 1.46f)));
    if (wideCamera && screenSized && aspect < wide) {
      widen = aspect / wide;
    }
    // Each distinct perspective aspect is logged once (32 at most) with its widening: which cameras the
    // preparation screen, cutscenes and battles use on a phone, and whether they were widened.
    if (g_gxState.projType != GX_ORTHOGRAPHIC) {
      static std::array<std::atomic<int>, 32> s_seen{};
      static std::atomic<int> s_count{0};
      static std::mutex s_lock;
      const int key = static_cast<int>(std::lround(aspect * 1000.0f)) | (1 << 30);
      const int n = s_count.load(std::memory_order_acquire);
      bool known = n >= 32;
      for (int i = 0; i < n && !known; ++i) {
        known = s_seen[i].load(std::memory_order_relaxed) == key;
      }
      if (!known) UNLIKELY {
        std::lock_guard<std::mutex> lock(s_lock);
        const int m = s_count.load(std::memory_order_relaxed);
        bool again = false;
        for (int i = 0; i < m && !again; ++i) {
          again = s_seen[i].load(std::memory_order_relaxed) == key;
        }
        if (!again && m < 32) {
          s_seen[m].store(key, std::memory_order_relaxed);
          s_count.store(m + 1, std::memory_order_release);
          Log.info("Widescreen 3D: camera aspect {:.3f} on a {:.3f} screen, widened x{:.3f}", aspect, wide, widen);
        }
      }
    }
  }
  // Basara: its 2D (HUD, text, menus) is drawn with screen-sized orthographic views made for the
  // Wii's anamorphic 16:9 (a 4:3-shaped view the TV stretched). Filling a screen wider than 16:9
  // stretches it further; with Fill 2D on it is squeezed back around the centre instead, to the shape a
  // 16:9 TV gave its 448 lines (1.905 = 16:9 * 480/448: squeezed to 1.778, the round button icons came
  // out 0.93 as wide as high on 1.0.7-dev9).
  constexpr float kFill2DAspect = 16.0f / 9.0f * 480.0f / 448.0f;
  g_fill2DSqueezed = false;
  g_orthoHorPlus = g_gxState.projType == GX_ORTHOGRAPHIC && widen != 1.0f;
  g_perspHorPlus = g_gxState.projType != GX_ORTHOGRAPHIC && widen != 1.0f;
  g_perspWiden = widen;
  if (wide > 0.0f && widen == 1.0f && g_fill2D.load(std::memory_order_relaxed) &&
      g_gxState.projType == GX_ORTHOGRAPHIC && raw[0] != 0.0f && raw[2] != 0.0f && 2.0f / std::fabs(raw[2]) > 150.0f &&
      wide > kFill2DAspect + 0.01f) {
    widen = kFill2DAspect / wide;
    g_fill2DSqueezed = true;
    g_fill2DSqueeze = widen;
  }
  if (g_logOrtho && g_gxState.projType == GX_ORTHOGRAPHIC) {
    static std::mutex s_lock;
    static std::vector<std::array<float, 4>> s_seen;
    std::lock_guard<std::mutex> lock(s_lock);
    const std::array<float, 4> key{raw[0], raw[1], raw[2], raw[3]};
    if (s_seen.size() < 64 && std::find(s_seen.begin(), s_seen.end(), key) == s_seen.end()) {
      s_seen.push_back(key);
      std::fprintf(stderr, "[gx] ortho: %.0f x %.0f units (x scale %g offset %g, y scale %g offset %g), widen %.3f\n",
                   2.0f / std::fabs(raw[0]), 2.0f / std::fabs(raw[2]), raw[0], raw[1], raw[2], raw[3], widen);
    }
  }
  if (g_logOrtho && g_gxState.projType != GX_ORTHOGRAPHIC && raw[0] != 0.0f) {
    static std::mutex s_plock;
    static std::vector<std::array<int, 3>> s_pseen;
    std::lock_guard<std::mutex> lock(s_plock);
    const std::array<int, 3> key{static_cast<int>(raw[2] / raw[0] * 100.0f), static_cast<int>(raw[2] * 100.0f),
                                 static_cast<int>(raw[1] * 100.0f)};
    if (s_pseen.size() < 64 && std::find(s_pseen.begin(), s_pseen.end(), key) == s_pseen.end()) {
      s_pseen.push_back(key);
      std::fprintf(stderr, "[gx] persp: aspect %.3f (x scale %g offset %g, y scale %g offset %g), widen %.3f\n",
                   raw[2] / raw[0], raw[0], raw[1], raw[2], raw[3], widen);
    }
  }
  widen = own_view_widen(widen);
  proj.m0[0] = raw[0] * widen;
  proj.m1[1] = raw[2];
  proj.m2[2] = raw[4];
  proj.m2[3] = raw[5];

  if (g_gxState.projType == GX_ORTHOGRAPHIC) {
    proj.m0[3] = raw[1] * widen;
    proj.m1[3] = raw[3];
    proj.m3[3] = 1.0f;
  } else {
    proj.m0[2] = raw[1] * widen;
    proj.m1[2] = raw[3];
    proj.m3[2] = -1.0f;
  }

  g_gxState.stateDirty = true;
}

// Forward declarations for register handlers
static void handle_bp(u32 value, bool bigEndian);
static void handle_cp(u8 addr, u32 value, bool bigEndian);
// Apart: profile of 18 December (own_view_after_viewport).
[[gnu::noinline]] static void apply_xf_projection_again() noexcept { apply_xf_projection(); }

static void handle_xf(const u8* data, u32& pos, u32 size, bool bigEndian);
static bool handle_draw(u8 cmd, const u8* data, u32& pos, u32 size, bool bigEndian);
static bool skip_additive_2d(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept;
static bool skip_effect_draw(u16 vtxCount) noexcept;
static void log_view_draw(u16 vtxCount) noexcept;
static u16 own_view_count(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept;
static void log_view_2d(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept;
static bool handle_aurora(const u8* data, u32& pos, u32 size, bool bigEndian);

// NSMBW: time spent decoding GX commands (and waiting for the renderer lock first), and draws
// decoded, for the runtime's BASARA_LOG_FPS breakdown.
std::atomic<uint64_t> g_statProcessNanos{0}, g_statLockNanos{0};
std::atomic<uint64_t> g_statProcessTotalNanos{0};  // never reset: slow-frame breakdowns take deltas
// Of the GX time: the CPU vertex loader's decode and copy into staging (push_draw_vertices), sampled
// like ProcessTimer: how much a decode spread over other cores could take off the GX thread.
std::atomic<uint64_t> g_statDecodeNanos{0};
thread_local uint32_t t_decodeCalls = 0;
// Draws decoded, never reset: the performance overlay and AuroraTakeGxStats take deltas. Only the
// decoding thread writes it, so a relaxed load and store count a draw (note_stat_draw): two
// fetch_adds per draw were 5.1% of the GX thread in a busy battle (Poco X6). A draw decoded on
// another thread at the same moment may go uncounted, which a statistic can live with.
alignas(64) std::atomic<uint64_t> g_statDrawsTotal{0};
std::atomic<uint64_t> g_statDrawsTaken{0};          // g_statDrawsTotal at the last AuroraTakeGxStats
std::atomic<bool> g_statTimingForced{false};        // the performance overlay is showing
thread_local int t_statDepth = 0;  // only the outermost of nested process()/raw draws counts
static inline void note_stat_draw() {
  g_statDrawsTotal.store(g_statDrawsTotal.load(std::memory_order_relaxed) + 1, std::memory_order_relaxed);
}
// Timed on Windows always (the slow-frame log splits a frame into GX and the rest), elsewhere only
// while the runtime logs frame times (BASARA_LOG_FPS): two clock reads per outermost call add up on a
// phone. Read at first use: on Android the runtime sets the variable from a property after startup.
static bool StatTiming() {
#if defined(_WIN32)
  return true;
#else
  static const bool on = std::getenv("BASARA_LOG_FPS") != nullptr;
  return on || g_statTimingForced.load(std::memory_order_relaxed);
#endif
}
// The stat clock: thousands of process() calls a frame each read it, and on a phone a steady_clock
// read (vdso clock_gettime) cost about 1% of the game thread. The ARM generic timer is one register read.
static inline uint64_t stat_now_ns() {
#if defined(__aarch64__)
  // ns = ticks * (1e9 / freq) as a 32.32 fixed-point multiply: a 128-bit divide is a libgcc call
  // (__udivti3), and four of them a draw cost ~9% of the game thread in a 10,000-draw battle.
  // Some firmware leaves cntfrq_el0 at 0 (Galaxy S9 Exynos 9810): GX times came out ~1e9 times too
  // long, so an implausible frequency falls back to steady_clock.
  static const uint64_t mult = [] {
    uint64_t f;
    asm volatile("mrs %0, cntfrq_el0" : "=r"(f));
    if (f < 1000000u || f > 1000000000u) return uint64_t{0};
    return static_cast<uint64_t>((static_cast<unsigned __int128>(1000000000u) << 32) / f);
  }();
  if (mult != 0) {
    uint64_t ticks;
    asm volatile("mrs %0, cntvct_el0" : "=r"(ticks));
    return static_cast<uint64_t>((static_cast<unsigned __int128>(ticks) * mult) >> 32);
  }
#endif
  return std::chrono::duration_cast<std::chrono::nanoseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

// Only one outermost call in kStatSampleEvery is timed, and counted that many times over: on Cortex-A76
// phones (erratum 1188873) the kernel traps every counter read from user space, and timing each of the
// ~10,000 calls a battle frame cost 13% of the game thread. Over a 2 s log window the estimate holds.
constexpr uint32_t kStatSampleEvery = 16;
thread_local uint32_t t_statCalls = 0;
thread_local bool t_statSampled = false;  // the current outermost call is being timed

struct ProcessTimer {
  uint64_t start = 0;
  ProcessTimer() {
    if (StatTiming() && t_statDepth++ == 0) {
      t_statSampled = ++t_statCalls % kStatSampleEvery == 0;
      if (t_statSampled) start = stat_now_ns();
    }
  }
  ~ProcessTimer() {
    if (StatTiming() && --t_statDepth == 0 && t_statSampled) {
      const uint64_t elapsed = (stat_now_ns() - start) * kStatSampleEvery;
      g_statProcessTotalNanos.fetch_add(elapsed, std::memory_order_relaxed);
      g_statProcessNanos.fetch_add(elapsed,
                                   std::memory_order_relaxed);
    }
  }
};

// NSMBW debugging: BASARA_MERGE_SUSPECTS logs register writes that changed a value but left the state
// clean, when a draw then merged into the previous one (state that a merged draw would not see).
static bool MergeSuspectsOn() {
  static const bool on = std::getenv("BASARA_MERGE_SUSPECTS") != nullptr;
  return on;
}
static std::vector<u32> g_mergeSuspects;  // kind << 16 | register
static void note_write(u32 kind, u32 reg, u32 value, bool wasDirty) {
  static std::array<u32, 3 * 0x10000> shadow{};
  static std::array<bool, 3 * 0x10000> valid{};
  const u32 key = kind * 0x10000 + (reg & 0xFFFF);
  const bool changed = !valid[key] || shadow[key] != value;
  shadow[key] = value;
  valid[key] = true;
  if (!wasDirty && changed && !g_gxState.stateDirty) {
    g_mergeSuspects.push_back(kind << 16 | (reg & 0xFFFF));
  }
}

uint32_t process(const u8* data, u32 size, bool bigEndian) {
  ZoneScoped;
  ProcessTimer timer;
  // Everything decoded here mutates renderer state (GX state, the recorded command lists and the mapped staging buffers), so take the renderer GPU mutex once for the whole drain rather than once per draw command.
  const bool timeLock = StatTiming() && t_statDepth == 1 && t_statSampled;
  const uint64_t lockStart = timeLock ? stat_now_ns() : 0;
  std::lock_guard gpuLock(aurora::renderer_gpu_mutex());
  if (timeLock) {
    g_statLockNanos.fetch_add((stat_now_ns() - lockStart) * kStatSampleEvery, std::memory_order_relaxed);
  }
  u32 pos = 0;

  while (pos < size) {
    const u32 commandStart = pos;
    u8 cmd = data[pos++];
    u8 opcode = cmd & CP_OPCODE_MASK;
    // Log.warn("Processing opcode {:02x} at pos {} (size {})", opcode, pos - 1, size);

    switch (opcode) {
    case CP_CMD_NOP:
      continue;

    case CP_CMD_LOAD_BP_REG: {
      CHECK(pos + 4 <= size, "BP reg read overrun");
      u32 value = read_u32(data + pos, bigEndian);
      pos += 4;
      const bool wasDirty = g_gxState.stateDirty;
      handle_bp(value, bigEndian);
      if (MergeSuspectsOn()) note_write(0, value >> 24, value & 0xFFFFFF, wasDirty);
      break;
    }

    case CP_CMD_LOAD_CP_REG: {
      CHECK(pos + 5 <= size, "CP reg read overrun");
      u8 addr = data[pos++];
      u32 value = read_u32(data + pos, bigEndian);
      pos += 4;
      const bool wasDirty = g_gxState.stateDirty;
      handle_cp(addr, value, bigEndian);
      if (MergeSuspectsOn()) note_write(1, addr, value, wasDirty);
      break;
    }

    case CP_CMD_LOAD_XF_REG: {
      const bool wasDirty = g_gxState.stateDirty;
      const u32 start = pos;
      handle_xf(data, pos, size, bigEndian);
      if (MergeSuspectsOn() && start + 4 <= size) {
        const u32 header = read_u32(data + start, bigEndian);
        u32 hash = 2166136261u;
        for (u32 i = start + 4; i < pos; ++i) hash = (hash ^ data[i]) * 16777619u;
        note_write(2, header & 0xFFFF, hash, wasDirty);
      }
      break;
    }

    case CP_CMD_LOAD_INDX_A:
    case CP_CMD_LOAD_INDX_B:
    case CP_CMD_LOAD_INDX_C:
    case CP_CMD_LOAD_INDX_D: {
      ZoneScopedN("LOAD_INDX");
      CHECK(pos + 4 <= size, "indexed XF read overrun");
      const u32 value = read_u32(data + pos, bigEndian);
      pos += 4;

      const u32 arrayType = GX_POS_MTX_ARRAY + ((opcode - CP_CMD_LOAD_INDX_A) / 0x08);
      const u32 srcArrayIdx = value >> 16;
      const u16 len = static_cast<u16>(((value >> 12) & 0x0f) + 1);
      const u16 dstAddr = static_cast<u16>(value & 0x0fff);
      auto const& array = g_gxState.arrays[arrayType];
      const u32 byteOffset = srcArrayIdx * array.stride;
      const u32 byteCount = static_cast<u32>(len) * 4u;
      if (array.data == nullptr || array.stride == 0 || byteOffset + byteCount > array.size) {
        static u32 invalidIndexedXfLogCount = 0;
        if (invalidIndexedXfLogCount == 0) {
          dump_fifo_desync("indexed XF from empty array", data, pos >= 5 ? pos - 5 : 0, size);
        }
        if (invalidIndexedXfLogCount < 16) {
          Log.warn("Skipping indexed XF load with invalid source array: array={} idx={} stride={} offset={} bytes={} "
                   "size={} dst=0x{:04X}",
                   arrayType, srcArrayIdx, array.stride, byteOffset, byteCount, array.size, dstAddr);
          ++invalidIndexedXfLogCount;
        }
        break;
      }
      u8* srcData = ((u8*)array.data) + byteOffset;
      const bool wasDirtyIndx = g_gxState.stateDirty;
      if (MergeSuspectsOn()) {
        u32 hash = 2166136261u;
        for (u32 i = 0; i < byteCount; ++i) hash = (hash ^ srcData[i]) * 16777619u;
        // Kind 2 (XF) by destination address, as a direct XF write would be.
        const bool before = g_gxState.stateDirty;
        (void)before;
        copy_xf_data(dstAddr, srcData, len, bigEndian);
        note_write(2, 0x8000 | dstAddr, hash, wasDirtyIndx);
        break;
      }
      if (!copy_xf_data(dstAddr, srcData, len, bigEndian)) {
#ifndef NDEBUG
        Log.debug("Unimplemented indexed XF load (opcode 0x{:02X}, dstAddr=0x{:04X})", opcode, dstAddr);
#endif
      }
      break;
    }

    case CP_CMD_CALL_DL: {
      // Call display list: 8 bytes (address + size)
      CHECK(pos + 8 <= size, "call DL read overrun");
      dump_fifo_desync("nested call DL", data, pos >= 1 ? pos - 1 : 0, size);
      Log.warn("Ignoring nested GX_CMD_CALL_DL");
      pos += 8;
      break;
    }

    case CP_CMD_INVAL_VTX: {
      // GXInvalidateVtxCache tells the GPU that CPU-written indexed vertex arrays must be observed by subsequent draws.
      for (int i = GX_VA_POS; i <= GX_VA_TEX7; ++i) {
        g_gxState.arrays[i].cachedRange = {};
      }
      ++g_vtxArrayEpoch;
      // A merged draw retains its previous array uploads. Force a new draw so
      // handle_draw_unmerged observes the invalidation and uploads fresh data.
      // Pipeline configuration itself did not change.
      g_gxState.stateDirty = true;
      break;
    }

    case GX_LOAD_AURORA: {
      if (!handle_aurora(data, pos, size, bigEndian)) {
        return size;
      }
      break;
    }

    default:
      // Draw commands occupy the full 0x80-0xBF range.
      if (is_draw_cmd(cmd)) {
        try {
          if (!handle_draw(cmd, data, pos, size, bigEndian)) return size;
        } catch (const gfx::StagingBatchFull&) {
          return commandStart;
        }
      } else {
        static u32 unknownLogCount = 0;
        if (unknownLogCount < 16) {
          // Hex dump surrounding bytes for debugging
          u32 dumpStart = (pos > 17) ? pos - 17 : 0;
          u32 dumpEnd = (pos + 16 < size) ? pos + 16 : size;
          std::string hex;
          for (u32 i = dumpStart; i < dumpEnd; i++) {
            if (i == pos - 1)
              hex += fmt::format("[{:02x}]", data[i]);
            else
              hex += fmt::format(" {:02x}", data[i]);
          }
          Log.warn("  hex dump (pos {}-{}):{}", dumpStart, dumpEnd - 1, hex);
          Log.warn("command_processor: unknown opcode 0x{:02X} at pos {}", cmd, pos - 1);
          ++unknownLogCount;
        }
      }
      break;
    }
  }
  return size;
}

// Helper to extract bit fields from a 32-bit register
inline static u32 bp_get(u32 reg, u32 size, u32 shift) { return reg >> shift & (1u << size) - 1; }

static u8 normal_frac_bits(GXCompType type) {
  switch (type) {
  case GX_U8:
    return 7;
  case GX_S8:
    return 6;
  case GX_U16:
    return 15;
  case GX_S16:
    return 14;
  default:
    return 0;
  }
}

static void refresh_copy_filter_flags() {
  bool aa = false;
  for (const auto& sample : g_gxState.copyFilterSamplePattern) {
    aa |= sample[0] != 6 || sample[1] != 6;
  }
  g_gxState.copyFilterAa = aa;

  static constexpr std::array<u8, 7> DefaultVFilter{0, 0, 21, 22, 21, 0, 0};
  bool vf = false;
  for (size_t i = 0; i < DefaultVFilter.size(); ++i) {
    vf |= g_gxState.copyFilterVFilter[i] != DefaultVFilter[i];
  }
  g_gxState.copyFilterVf = vf;
}

// BP register handler - decodes BP (RAS/pixel engine) register writes and updates g_gxState
static void handle_bp(u32 value, bool bigEndian) {
  u32 regId = (value >> 24) & 0xFF;
  // Mask off the register ID from the value for field extraction
  // (the regId is stored in bits 24-31, data is in bits 0-23)

  if (regId == 0xFE) {
    g_gxState.bpRegCache[regId] = value & 0x00FFFFFF;
    return;
  } else {
    const u32 ssMask = g_gxState.bpRegCache[0xFE];
    // A preceding 0xFE write is rare; the common path only has to prove the mask is already wide open.
    if (ssMask != 0x00FFFFFF) UNLIKELY {
      g_gxState.bpRegCache[0xFE] = 0x00FFFFFF;
    }
    const u32 merged = (g_gxState.bpRegCache[regId] & ~ssMask) | (value & ssMask);
    value = (regId << 24) | (merged & 0x00FFFFFF);
    if (g_gxState.bpRegCache[regId] == value) return;
    g_gxState.bpRegCache[regId] = value;
  }
  // TEV color combiner stages (0xC0, 0xC2, 0xC4, ... 0xDE)
  if (regId >= 0xC0 && regId <= 0xDE && (regId & 1) == 0) {
    u32 stage = (regId - 0xC0) / 2;
    if (stage < MaxTevStages) {
      auto& s = g_gxState.tevStages[stage];
      s.colorPass.d = static_cast<GXTevColorArg>(bp_get(value, 4, 0));
      s.colorPass.c = static_cast<GXTevColorArg>(bp_get(value, 4, 4));
      s.colorPass.b = static_cast<GXTevColorArg>(bp_get(value, 4, 8));
      s.colorPass.a = static_cast<GXTevColorArg>(bp_get(value, 4, 12));
      s.colorOp.clamp = bp_get(value, 1, 19) != 0;
      s.colorOp.outReg = static_cast<GXTevRegID>(bp_get(value, 2, 22));
      if (bp_get(value, 2, 16) == 3) {
        // Bias==3 means compare mode: reconstruct GXTevOp enum (8 + 3-bit hw value)
        u32 hwOp = bp_get(value, 1, 18) | (bp_get(value, 2, 20) << 1);
        s.colorOp.op = static_cast<GXTevOp>(hwOp + 8);
        s.colorOp.bias = GX_TB_ZERO;
        s.colorOp.scale = GX_CS_SCALE_1;
      } else {
        // Normal mode: bit18 is op (0=ADD, 1=SUB), bits16-17 is bias, bits20-21 is scale
        s.colorOp.op = static_cast<GXTevOp>(bp_get(value, 1, 18));
        s.colorOp.bias = static_cast<GXTevBias>(bp_get(value, 2, 16));
        s.colorOp.scale = static_cast<GXTevScale>(bp_get(value, 2, 20));
      }
      mark_pipeline_state_dirty();
    }
    return;
  }

  // TEV alpha combiner stages (0xC1, 0xC3, 0xC5, ... 0xDF)
  if (regId >= 0xC1 && regId <= 0xDF && (regId & 1) == 1) {
    u32 stage = (regId - 0xC1) / 2;
    if (stage < MaxTevStages) {
      auto& s = g_gxState.tevStages[stage];
      s.tevSwapRas = static_cast<GXTevSwapSel>(bp_get(value, 2, 0));
      s.tevSwapTex = static_cast<GXTevSwapSel>(bp_get(value, 2, 2));
      s.alphaPass.d = static_cast<GXTevAlphaArg>(bp_get(value, 3, 4));
      s.alphaPass.c = static_cast<GXTevAlphaArg>(bp_get(value, 3, 7));
      s.alphaPass.b = static_cast<GXTevAlphaArg>(bp_get(value, 3, 10));
      s.alphaPass.a = static_cast<GXTevAlphaArg>(bp_get(value, 3, 13));
      s.alphaOp.clamp = bp_get(value, 1, 19) != 0;
      s.alphaOp.outReg = static_cast<GXTevRegID>(bp_get(value, 2, 22));
      if (bp_get(value, 2, 16) == 3) {
        u32 hwOp = bp_get(value, 1, 18) | (bp_get(value, 2, 20) << 1);
        s.alphaOp.op = static_cast<GXTevOp>(hwOp + 8);
        s.alphaOp.bias = GX_TB_ZERO;
        s.alphaOp.scale = GX_CS_SCALE_1;
      } else {
        s.alphaOp.op = static_cast<GXTevOp>(bp_get(value, 1, 18));
        s.alphaOp.bias = static_cast<GXTevBias>(bp_get(value, 2, 16));
        s.alphaOp.scale = static_cast<GXTevScale>(bp_get(value, 2, 20));
      }
      mark_pipeline_state_dirty();
    }
    return;
  }

  switch (regId) {
  // genMode (0x00)
  case 0x00: {
    g_gxState.numTexGens = bp_get(value, 4, 0);
    g_gxState.numChans = bp_get(value, 3, 4);
    // genMode owns the same numTexGens/numChans that XF 0x3F/0x09 decode, so the XF cache can no longer vouch for those two slots.
    g_gxState.invalidateXfReg(0x3F);
    g_gxState.invalidateXfReg(0x09);
    g_gxState.numTevStages = bp_get(value, 4, 10) + 1;
    u32 hwCull = bp_get(value, 2, 14);
    // Swap front/back to match GX convention
    switch (hwCull) {
    case GX_CULL_FRONT:
      g_gxState.cullMode = GX_CULL_BACK;
      break;
    case GX_CULL_BACK:
      g_gxState.cullMode = GX_CULL_FRONT;
      break;
    default:
      g_gxState.cullMode = static_cast<GXCullMode>(hwCull);
      break;
    }
    g_gxState.numIndStages = bp_get(value, 3, 16);
    mark_pipeline_state_dirty();
    break;
  }

  // Display copy sample pattern (0x01-0x04), six 4-bit samples per BP reg.
  case 0x01:
  case 0x02:
  case 0x03:
  case 0x04: {
    const size_t first = static_cast<size_t>(regId - 0x01) * 6;
    for (size_t i = 0; i < 6; ++i) {
      const size_t sample = first + i;
      g_gxState.copyFilterSamplePattern[sample / 2][sample % 2] = static_cast<u8>(bp_get(value, 4, i * 4));
    }
    refresh_copy_filter_flags();
    break;
  }

  // Indirect texture mask (0x0F).
  case 0x0F:
    g_gxState.indTexMask = static_cast<u8>(value & 0xFF);
    g_gxState.stateDirty = true;
    break;

  // TEV indirect stages (0x10-0x1F)
  case 0x10:
  case 0x11:
  case 0x12:
  case 0x13:
  case 0x14:
  case 0x15:
  case 0x16:
  case 0x17:
  case 0x18:
  case 0x19:
  case 0x1A:
  case 0x1B:
  case 0x1C:
  case 0x1D:
  case 0x1E:
  case 0x1F: {
    u32 stage = regId - 0x10;
    if (stage < MaxTevStages) {
      auto& s = g_gxState.tevStages[stage];
      s.indTexStage = static_cast<GXIndTexStageID>(bp_get(value, 2, 0));
      s.indTexFormat = static_cast<GXIndTexFormat>(bp_get(value, 2, 2));
      s.indTexBiasSel = static_cast<GXIndTexBiasSel>(bp_get(value, 3, 4));
      s.indTexAlphaSel = static_cast<GXIndTexAlphaSel>(bp_get(value, 2, 7));
      s.indTexMtxId = static_cast<GXIndTexMtxID>(bp_get(value, 4, 9));
      s.indTexWrapS = static_cast<GXIndTexWrap>(bp_get(value, 3, 13));
      s.indTexWrapT = static_cast<GXIndTexWrap>(bp_get(value, 3, 16));
      s.indTexUseOrigLOD = bp_get(value, 1, 19) != 0;
      s.indTexAddPrev = bp_get(value, 1, 20) != 0;
      mark_pipeline_state_dirty();
    }
    break;
  }

  // Scissor registers (0x20, 0x21)
  case 0x20:
  case 0x21: {
    const u32 scis0 = g_gxState.bpRegCache[0x20];
    const u32 scis1 = g_gxState.bpRegCache[0x21];
    const int32_t tp = static_cast<int32_t>(bp_get(scis0, 11, 0)) - 342;
    const int32_t lf = static_cast<int32_t>(bp_get(scis0, 11, 12)) - 342;
    const int32_t bm = static_cast<int32_t>(bp_get(scis1, 11, 0)) - 342;
    const int32_t rt = static_cast<int32_t>(bp_get(scis1, 11, 12)) - 342;
    const int32_t wd = std::max(rt - lf + 1, 0);
    const int32_t ht = std::max(bm - tp + 1, 0);
    set_logical_scissor({lf, tp, wd, ht});
    break;
  }

  // Line/point size (0x22)
  case 0x22: {
    g_gxState.lineWidth = static_cast<u8>(bp_get(value, 8, 0));
    g_gxState.pointSize = static_cast<u8>(bp_get(value, 8, 8));
    g_gxState.lineTexOffset = static_cast<GXTexOffset>(bp_get(value, 3, 16));
    g_gxState.pointTexOffset = static_cast<GXTexOffset>(bp_get(value, 3, 19));
    g_gxState.lineHalfAspect = bp_get(value, 1, 22) != 0;
    g_gxState.stateDirty = true;
    break;
  }

  // Indirect texture scale (0x25, 0x26)
  case 0x25: {
    if (MaxIndStages > 0) {
      g_gxState.indStages[0].scaleS = static_cast<GXIndTexScale>(bp_get(value, 4, 0));
      g_gxState.indStages[0].scaleT = static_cast<GXIndTexScale>(bp_get(value, 4, 4));
    }
    if (MaxIndStages > 1) {
      g_gxState.indStages[1].scaleS = static_cast<GXIndTexScale>(bp_get(value, 4, 8));
      g_gxState.indStages[1].scaleT = static_cast<GXIndTexScale>(bp_get(value, 4, 12));
    }
    mark_pipeline_state_dirty();
    break;
  }
  case 0x26: {
    if (MaxIndStages > 2) {
      g_gxState.indStages[2].scaleS = static_cast<GXIndTexScale>(bp_get(value, 4, 0));
      g_gxState.indStages[2].scaleT = static_cast<GXIndTexScale>(bp_get(value, 4, 4));
    }
    if (MaxIndStages > 3) {
      g_gxState.indStages[3].scaleS = static_cast<GXIndTexScale>(bp_get(value, 4, 8));
      g_gxState.indStages[3].scaleT = static_cast<GXIndTexScale>(bp_get(value, 4, 12));
    }
    mark_pipeline_state_dirty();
    break;
  }

  // Indirect texture reference (0x27)
  case 0x27: {
    for (u32 i = 0; i < MaxIndStages; i++) {
      g_gxState.indStages[i].texMapId = static_cast<GXTexMapID>(bp_get(value, 3, i * 6));
      g_gxState.indStages[i].texCoordId = static_cast<GXTexCoordID>(bp_get(value, 3, i * 6 + 3));
    }
    mark_pipeline_state_dirty();
    break;
  }

  // TEV order / tref (0x28-0x2F) - 2 stages per register
  case 0x28:
  case 0x29:
  case 0x2A:
  case 0x2B:
  case 0x2C:
  case 0x2D:
  case 0x2E:
  case 0x2F: {
    u32 idx = regId - 0x28;
    u32 stage0 = idx * 2;
    u32 stage1 = idx * 2 + 1;

    // Channel ID reverse mapping from hardware to GX
    static const GXChannelID r2c[] = {GX_COLOR0A0, GX_COLOR1A1,   GX_COLOR0A0,    GX_COLOR1A1,
                                      GX_COLOR0A0, GX_ALPHA_BUMP, GX_ALPHA_BUMPN, GX_COLOR_ZERO};

    if (stage0 < MaxTevStages) {
      auto& s = g_gxState.tevStages[stage0];
      s.texMapId = static_cast<GXTexMapID>(bp_get(value, 3, 0));
      s.texCoordId = static_cast<GXTexCoordID>(bp_get(value, 3, 3));
      // bit 6 = tex enable
      if (!bp_get(value, 1, 6)) {
        s.texMapId = GX_TEXMAP_NULL;
      }
      u32 chanHw = bp_get(value, 3, 7);
      s.channelId = (chanHw < 8) ? r2c[chanHw] : GX_COLOR_NULL;
    }
    if (stage1 < MaxTevStages) {
      auto& s = g_gxState.tevStages[stage1];
      s.texMapId = static_cast<GXTexMapID>(bp_get(value, 3, 12));
      s.texCoordId = static_cast<GXTexCoordID>(bp_get(value, 3, 15));
      if (!bp_get(value, 1, 18)) {
        s.texMapId = GX_TEXMAP_NULL;
      }
      u32 chanHw = bp_get(value, 3, 19);
      s.channelId = (chanHw < 8) ? r2c[chanHw] : GX_COLOR_NULL;
    }
    mark_pipeline_state_dirty();
    break;
  }

  // Z mode (0x40)
  case 0x40: {
    g_gxState.depthCompare = bp_get(value, 1, 0) != 0;
    g_gxState.depthFunc = static_cast<GXCompare>(bp_get(value, 3, 1));
    g_gxState.depthUpdate = bp_get(value, 1, 4) != 0;
    mark_pipeline_state_dirty();
    break;
  }

  // Blend mode / cmode0 (0x41)
  case 0x41: {
    bool blendEn = bp_get(value, 1, 0) != 0;
    bool logicEn = bp_get(value, 1, 1) != 0;
    bool dither = bp_get(value, 1, 2) != 0;
    g_gxState.colorUpdate = bp_get(value, 1, 3) != 0;
    g_gxState.alphaUpdate = bp_get(value, 1, 4) != 0;
    g_gxState.blendFacDst = static_cast<GXBlendFactor>(bp_get(value, 3, 5));
    g_gxState.blendFacSrc = static_cast<GXBlendFactor>(bp_get(value, 3, 8));
    bool subtract = bp_get(value, 1, 11) != 0;
    g_gxState.blendOp = static_cast<GXLogicOp>(bp_get(value, 4, 12));

    if (subtract) {
      g_gxState.blendMode = GX_BM_SUBTRACT;
    } else if (blendEn) {
      g_gxState.blendMode = GX_BM_BLEND;
    } else if (logicEn) {
      g_gxState.blendMode = GX_BM_LOGIC;
    } else {
      g_gxState.blendMode = GX_BM_NONE;
    }
    mark_pipeline_state_dirty();
    break;
  }

  // Dst alpha / cmode1 (0x42)
  case 0x42: {
    u8 alpha = bp_get(value, 8, 0);
    bool enabled = bp_get(value, 1, 8) != 0;
    g_gxState.dstAlpha = enabled ? alpha : UINT32_MAX;
    g_gxState.pixelFmt = decode_pixel_fmt(g_gxState.bpRegCache[0x43], value);
    mark_pipeline_state_dirty();
    break;
  }

  // PE control (0x43) - pixel format, z format, zcomp location
  case 0x43: {
    const GXPixelFmt pixelFmt = decode_pixel_fmt(value, g_gxState.bpRegCache[0x42]);
    // Utage's cutscene depth of field writes its mask into blue's low bits, read back as RGBA6 alpha.
    if (pixelFmt != g_gxState.pixelFmt) {
      gfx::reinterpret_efb(g_gxState.pixelFmt, pixelFmt);
    }
    g_gxState.pixelFmt = pixelFmt;
    g_gxState.zFmt = static_cast<GXZFmt16>(bp_get(value, 3, 3));
    g_gxState.zCompLocBeforeTex = bp_get(value, 1, 6) != 0;
    mark_pipeline_state_dirty();
    break;
  }
  case 0x44:
    g_gxState.fieldMask = value & 0x3u;
    break;

  // Bounding box clear/update registers (0x55, 0x56)
  case 0x55:
  case 0x56: {
    const u32 offset = (regId & 2u);
    g_gxState.boundingBox[offset] = static_cast<u16>(value & 0x3ffu);
    g_gxState.boundingBox[offset + 1] = static_cast<u16>((value >> 10) & 0x3ffu);
    break;
  }
  case 0x58:
    g_gxState.revBits = value & 0x00FFFFFFu;
    break;

  // Scissor box offset (0x59)
  case 0x59: {
    g_gxState.scissorOffsetX = static_cast<s32>(((value & 0x3ffu) << 1) - 0x156u);
    g_gxState.scissorOffsetY = static_cast<s32>(((value & 0xffc00u) >> 9) - 0x156u);
    set_logical_scissor(g_gxState.logicalScissor);
    break;
  }

  // TLUT load address / execute (0x64, 0x65)
  case 0x64:
    break;
  case 0x65: {
    const auto idx = bp_get(value, 10, 0);
    if (idx < MaxTluts) {
      auto& slot = g_gxState.loadedTluts[idx];
      slot.loadTlut0 = g_gxState.bpRegCache[0x64];
      slot.numEntries = static_cast<u16>(bp_get(value, 10, 10) + 1);
    }
    break;
  }
  case 0x68:
    g_gxState.fieldMode = value & 0x1u;
    break;

  // Alpha compare (0xF3)
  case 0xF3: {
    g_gxState.alphaCompare.ref0 = bp_get(value, 8, 0);
    g_gxState.alphaCompare.ref1 = bp_get(value, 8, 8);
    g_gxState.alphaCompare.comp0 = static_cast<GXCompare>(bp_get(value, 3, 16));
    g_gxState.alphaCompare.comp1 = static_cast<GXCompare>(bp_get(value, 3, 19));
    g_gxState.alphaCompare.op = static_cast<GXAlphaOp>(bp_get(value, 2, 22));
    mark_pipeline_state_dirty();
    break;
  }

  // TEV K color/alpha select (0xF6-0xFD)
  case 0xF6:
  case 0xF7:
  case 0xF8:
  case 0xF9:
  case 0xFA:
  case 0xFB:
  case 0xFC:
  case 0xFD: {
    u32 kselIdx = regId - 0xF6;
    // Swap table entries (packed into pairs of ksel registers)
    if (kselIdx < MaxTevSwap * 2) {
      u32 swapIdx = kselIdx / 2;
      if (kselIdx & 1) {
        g_gxState.tevSwapTable[swapIdx].blue = static_cast<GXTevColorChan>(bp_get(value, 2, 0));
        g_gxState.tevSwapTable[swapIdx].alpha = static_cast<GXTevColorChan>(bp_get(value, 2, 2));
      } else {
        g_gxState.tevSwapTable[swapIdx].red = static_cast<GXTevColorChan>(bp_get(value, 2, 0));
        g_gxState.tevSwapTable[swapIdx].green = static_cast<GXTevColorChan>(bp_get(value, 2, 2));
      }
    }
    // K color/alpha selection for 2 stages per register
    u32 stage0 = kselIdx * 2;
    u32 stage1 = kselIdx * 2 + 1;
    if (stage0 < MaxTevStages) {
      g_gxState.tevStages[stage0].kcSel = static_cast<GXTevKColorSel>(bp_get(value, 5, 4));
      g_gxState.tevStages[stage0].kaSel = static_cast<GXTevKAlphaSel>(bp_get(value, 5, 9));
    }
    if (stage1 < MaxTevStages) {
      g_gxState.tevStages[stage1].kcSel = static_cast<GXTevKColorSel>(bp_get(value, 5, 14));
      g_gxState.tevStages[stage1].kaSel = static_cast<GXTevKAlphaSel>(bp_get(value, 5, 19));
    }
    mark_pipeline_state_dirty();
    break;
  }

  // Fog A/B parameters (0xEE-0xF0)
  // FOG0 (0xEE): A parameter - sign(1)|exp(8)|mantissa(11) partial IEEE 754 float
  case 0xEE: {
    g_gxState.fog.fog0Raw = value;
    u32 a_mant = bp_get(value, 11, 0);
    u32 a_exp = bp_get(value, 8, 11);
    u32 a_sign = bp_get(value, 1, 19);
    u32 a_bits = (a_sign << 31) | (a_exp << 23) | (a_mant << 12);
    std::memcpy(&g_gxState.fog.aRaw, &a_bits, sizeof(g_gxState.fog.aRaw));
    u32 b_s = g_gxState.fog.fog2Raw & 0x1F;
    g_gxState.fog.a = std::ldexp(g_gxState.fog.aRaw, static_cast<int>(b_s));
    g_gxState.stateDirty = true;
    break;
  }
  // FOG1 (0xEF): B mantissa (24-bit)
  case 0xEF: {
    g_gxState.fog.fog1Raw = value;
    g_gxState.fog.bMagnitude = bp_get(value, 24, 0);
    u32 b_s = g_gxState.fog.fog2Raw & 0x1F;
    float B_mant = static_cast<float>(g_gxState.fog.bMagnitude) / 8388638.0f;
    g_gxState.fog.b = std::ldexp(B_mant, static_cast<int>(b_s) - 1);
    g_gxState.stateDirty = true;
    break;
  }
  // FOG2 (0xF0): B shift/exponent (5-bit)
  case 0xF0: {
    g_gxState.fog.fog2Raw = value;
    u32 b_s = bp_get(value, 5, 0);
    g_gxState.fog.bShift = b_s;
    u32 a_mant = bp_get(g_gxState.fog.fog0Raw, 11, 0);
    u32 a_exp = bp_get(g_gxState.fog.fog0Raw, 8, 11);
    u32 a_sign = bp_get(g_gxState.fog.fog0Raw, 1, 19);
    u32 a_bits = (a_sign << 31) | (a_exp << 23) | (a_mant << 12);
    std::memcpy(&g_gxState.fog.aRaw, &a_bits, sizeof(g_gxState.fog.aRaw));
    g_gxState.fog.a = std::ldexp(g_gxState.fog.aRaw, static_cast<int>(b_s));
    g_gxState.fog.bMagnitude = bp_get(g_gxState.fog.fog1Raw, 24, 0);
    float B_mant = static_cast<float>(g_gxState.fog.bMagnitude) / 8388638.0f;
    g_gxState.fog.b = std::ldexp(B_mant, static_cast<int>(b_s) - 1);
    g_gxState.stateDirty = true;
    break;
  }

  // Fog type + C parameter from FOG3 (0xF1)
  case 0xF1: {
    const u32 fogFunc = bp_get(value, 3, 21);
    const u32 fogProj = bp_get(value, 1, 20);
    GXFogType fogType = static_cast<GXFogType>(fogFunc | (fogProj << 3));
    g_gxState.fog.type = fogType;
    // Decode C parameter (same partial float encoding as A)
    u32 c_mant = bp_get(value, 11, 0);
    u32 c_exp = bp_get(value, 8, 11);
    u32 c_sign = bp_get(value, 1, 19);
    u32 c_bits = (c_sign << 31) | (c_exp << 23) | (c_mant << 12);
    std::memcpy(&g_gxState.fog.c, &c_bits, sizeof(g_gxState.fog.c));
    mark_pipeline_state_dirty();
    break;
  }

  // Fog color from FOGCLR (0xF2)
  case 0xF2: {
    u8 b = bp_get(value, 8, 0);
    u8 g = bp_get(value, 8, 8);
    u8 r = bp_get(value, 8, 16);
    g_gxState.fog.color = {
        static_cast<float>(r) / 255.f,
        static_cast<float>(g) / 255.f,
        static_cast<float>(b) / 255.f,
        1.f,
    };
    g_gxState.stateDirty = true;
    break;
  }

  // TEV and K color registers (0xE0-0xE7): even are RA, odd are BG.
  // Bit 23 selects a K color register over a TEV color register.
  case 0xE0:
  case 0xE1:
  case 0xE2:
  case 0xE3:
  case 0xE4:
  case 0xE5:
  case 0xE6:
  case 0xE7: {
    u32 idx = (regId - 0xE0) / 2;
    bool isRA = (regId & 1) == 0;
    bool isKColor = bp_get(value, 1, 23) != 0;

    if (isKColor) {
      // K color register (8-bit components)
      if (idx < GX_MAX_KCOLOR) {
        auto& kc = g_gxState.kcolors[idx];
        if (isRA) {
          kc[0] = static_cast<float>(bp_get(value, 8, 0)) / 255.f;  // R
          kc[3] = static_cast<float>(bp_get(value, 8, 12)) / 255.f; // A
        } else {
          kc[2] = static_cast<float>(bp_get(value, 8, 0)) / 255.f;  // B
          kc[1] = static_cast<float>(bp_get(value, 8, 12)) / 255.f; // G
        }
        g_gxState.stateDirty = true;
      }
    } else {
      // TEV color register (11-bit signed components)
      if (idx < MaxTevRegs) {
        auto& cr = g_gxState.colorRegs[idx];
        if (isRA) {
          // 11-bit signed: sign-extend from 11 bits
          s32 r = bp_get(value, 11, 0);
          if (r & 0x400)
            r |= ~0x7FF; // sign extend
          s32 a = bp_get(value, 11, 12);
          if (a & 0x400)
            a |= ~0x7FF;
          cr[0] = static_cast<float>(r) / 255.f;
          cr[3] = static_cast<float>(a) / 255.f;
        } else {
          s32 b = bp_get(value, 11, 0);
          if (b & 0x400)
            b |= ~0x7FF;
          s32 g = bp_get(value, 11, 12);
          if (g & 0x400)
            g |= ~0x7FF;
          cr[2] = static_cast<float>(b) / 255.f;
          cr[1] = static_cast<float>(g) / 255.f;
        }
        g_gxState.stateDirty = true;
      }
    }
    break;
  }

  // Indirect texture matrices (0x06-0x0E), three consecutive registers per 3x2 matrix:
  // matrix 0 at 0x06, matrix 1 at 0x09, matrix 2 at 0x0C.
  case 0x06:
  case 0x07:
  case 0x08:
  case 0x09:
  case 0x0A:
  case 0x0B:
  case 0x0C:
  case 0x0D:
  case 0x0E: {
    u32 idx = (regId - 0x06) / 3;    // matrix index (0-2)
    u32 column = (regId - 0x06) % 3; // column index (0-2)
    auto& info = g_gxState.indTexMtxs[idx];

    // Decode one packed matrix column: [m[0][column], m[1][column]].
    s32 col0 = bp_get(value, 11, 0);
    if (col0 & 0x400)
      col0 |= ~0x7FF; // sign-extend from 11 bits
    s32 col1 = bp_get(value, 11, 11);
    if (col1 & 0x400)
      col1 |= ~0x7FF;

    auto& packedColumn = column == 0 ? info.mtx.m0 : (column == 1 ? info.mtx.m1 : info.mtx.m2);
    packedColumn.x = static_cast<float>(col0) / 1024.0f;
    packedColumn.y = static_cast<float>(col1) / 1024.0f;

    // Accumulate the indirect matrix scale exponent. The SDK writes two bits per column, but the
    // hardware ignores the third column's top bit, leaving 5 bits for adjScale = scaleExp + 17.
    u32 scaleBits = bp_get(value, 2, 22);
    u32 shift = column * 2;
    if (column == 2) {
      info.adjScaleRaw = (info.adjScaleRaw & ~(1u << shift)) | ((scaleBits & 1u) << shift);
    } else {
      info.adjScaleRaw = (info.adjScaleRaw & ~(3u << shift)) | (scaleBits << shift);
    }
    info.scaleExp = static_cast<s8>(info.adjScaleRaw) - 17;

    g_gxState.stateDirty = true;
    break;
  }

  // SU texture coordinate scale registers (0x30-0x3F): even (suTs0) carry S-axis scale, bias, cyl
  // wrap and line/point offset; odd (suTs1) carry the T-axis equivalents.
  case 0x30:
  case 0x31:
  case 0x32:
  case 0x33:
  case 0x34:
  case 0x35:
  case 0x36:
  case 0x37:
  case 0x38:
  case 0x39:
  case 0x3A:
  case 0x3B:
  case 0x3C:
  case 0x3D:
  case 0x3E:
  case 0x3F: {
    u32 coordIdx = (regId - 0x30) / 2;
    bool isT = (regId & 1) != 0;
    auto& tcs = g_gxState.texCoordScales[coordIdx];
    if (isT) {
      tcs.scaleT = static_cast<u16>(bp_get(value, 16, 0));
      tcs.biasT = bp_get(value, 1, 16) != 0;
      tcs.cylWrapT = bp_get(value, 1, 17) != 0;
    } else {
      tcs.scaleS = static_cast<u16>(bp_get(value, 16, 0));
      tcs.biasS = bp_get(value, 1, 16) != 0;
      tcs.cylWrapS = bp_get(value, 1, 17) != 0;
      tcs.lineOffset = bp_get(value, 1, 18) != 0;
      tcs.pointOffset = bp_get(value, 1, 19) != 0;
    }
    g_gxState.stateDirty = true;
    break;
  }

  // Copy clear color (0x4F-0x50) and depth (0x51)
  case 0x49: {
    g_gxState.dispCopySrc.x = static_cast<int32_t>(bp_get(value, 10, 0));
    g_gxState.dispCopySrc.y = static_cast<int32_t>(bp_get(value, 10, 10));
    break;
  }
  case 0x4A: {
    g_gxState.dispCopySrc.width = static_cast<int32_t>(bp_get(value, 10, 0) + 1u);
    g_gxState.dispCopySrc.height = static_cast<int32_t>(bp_get(value, 10, 10) + 1u);
    break;
  }
  case 0x4D: {
    g_gxState.dispCopyDstWidth = static_cast<u16>(((bp_get(value, 10, 0) << 5) + 31u) >> 1);
    break;
  }
  case 0x4E: {
    const u32 iScale = bp_get(value, 9, 0);
    if (iScale != 0) {
      g_gxState.dispCopyYScale = 256.f / static_cast<float>(iScale);
    }
    break;
  }
  case 0x4F: {
    u8 r = bp_get(value, 8, 0);
    u8 a = bp_get(value, 8, 8);
    g_gxState.clearColor[0] = static_cast<float>(r) / 255.f;
    g_gxState.clearColor[3] = static_cast<float>(a) / 255.f;
    g_gxState.stateDirty = true;
    break;
  }
  case 0x50: {
    u8 b = bp_get(value, 8, 0);
    u8 g = bp_get(value, 8, 8);
    g_gxState.clearColor[2] = static_cast<float>(b) / 255.f;
    g_gxState.clearColor[1] = static_cast<float>(g) / 255.f;
    g_gxState.stateDirty = true;
    break;
  }
  case 0x51: {
    g_gxState.clearDepth = bp_get(value, 24, 0);
    g_gxState.stateDirty = true;
    break;
  }
  case 0xF4: {
    g_gxState.zTextureBias = value & 0x00FFFFFFu;
    mark_pipeline_state_dirty();
    break;
  }
  case 0xF5: {
    g_gxState.zTextureFmt = static_cast<u8>(bp_get(value, 2, 0));
    g_gxState.zTextureOp = static_cast<GXZTexOp>(bp_get(value, 2, 2));
    mark_pipeline_state_dirty();
    break;
  }
  case 0x52: {
    g_gxState.copyClamp = static_cast<GXFBClamp>(bp_get(value, 2, 0));
    g_gxState.texCopyFmt = static_cast<GXTexFmt>(bp_get(value, 4, 3));
    g_gxState.dispCopyGamma = static_cast<GXGamma>(bp_get(value, 2, 7));
    g_gxState.texCopyHalfScale = bp_get(value, 1, 9) != 0;
    g_gxState.dispCopyFrame2Field = bp_get(value, 2, 12);
    break;
  }
  case 0x53: {
    g_gxState.copyFilterVFilter[0] = static_cast<u8>(bp_get(value, 6, 0));
    g_gxState.copyFilterVFilter[1] = static_cast<u8>(bp_get(value, 6, 6));
    g_gxState.copyFilterVFilter[2] = static_cast<u8>(bp_get(value, 6, 12));
    g_gxState.copyFilterVFilter[3] = static_cast<u8>(bp_get(value, 6, 18));
    refresh_copy_filter_flags();
    break;
  }
  case 0x54: {
    g_gxState.copyFilterVFilter[4] = static_cast<u8>(bp_get(value, 6, 0));
    g_gxState.copyFilterVFilter[5] = static_cast<u8>(bp_get(value, 6, 6));
    g_gxState.copyFilterVFilter[6] = static_cast<u8>(bp_get(value, 6, 12));
    refresh_copy_filter_flags();
    break;
  }
  case 0xE8:
  case 0xE9:
  case 0xEA:
  case 0xEB:
  case 0xEC:
  case 0xED:
    g_gxState.fogRange[regId - 0xE8] = value & 0x00FFFFFFu;
    mark_pipeline_state_dirty();
    break;

  default:
    if (const auto mapping = decode_tex_bp_reg(regId); mapping.has_value()) {
      auto& slot = g_gxState.loadedTextures[mapping->texMapId];
      bool changed = false;
      switch (mapping->kind) {
      case TexBpRegMapping::Kind::Mode0:
        changed = slot.mode0 != value;
        if (changed) {
          slot.mode0 = value;
        }
        break;
      case TexBpRegMapping::Kind::Mode1:
        changed = slot.mode1 != value;
        if (changed) {
          slot.mode1 = value;
        }
        break;
      case TexBpRegMapping::Kind::Image0:
        changed = slot.image0 != value;
        if (changed) {
          slot.image0 = value;
          slot.mWidth = 0;
          slot.mHeight = 0;
          slot.mFormat = gfx::InvalidTextureFormat;
        }
        break;
      case TexBpRegMapping::Kind::Image3:
        changed = slot.image3 != value;
        if (changed) {
          slot.image3 = value;
        }
        break;
      case TexBpRegMapping::Kind::Tlut:
        // TLUT region's TMEM offset
        break;
      case TexBpRegMapping::Kind::Image1:
      case TexBpRegMapping::Kind::Image2:
        // GXTexRegion regs
        break;
      }
      if (changed) {
        g_gxState.stateDirty = true;
      }
    } else {
#ifndef NDEBUG
      Log.debug("Unhandled BP register 0x{:02X} (value 0x{:06X})", regId, value & 0xFFFFFF);
#endif
    }
    break;
  }
}

extern "C" void GXApplyBPReg(u8 reg, u32 value) {
  // The runtime replays raw guest FIFO / display-list BP writes (fog, TEV, blend, z, alpha compare)
  // through here. With the GX thread the decoded state belongs to that thread and lags the queue,
  // so the write has to go through the FIFO: applied here it raced the decode and landed before
  // the draws already queued (black preparation screen from fog, white flashes in battle).
  if (thread::offload()) {
    GX_WRITE_RAS_REG((static_cast<u32>(reg) << 24) | (value & 0x00FFFFFFu));
    return;
  }
  const bool wasDirty = g_gxState.stateDirty;
  handle_bp((static_cast<u32>(reg) << 24) | (value & 0x00FFFFFFu), true);
  if (MergeSuspectsOn()) note_write(0, 0x100 | reg, value & 0x00FFFFFFu, wasDirty);
}

static bool cacheable_cp_register(u8 addr) {
  return addr == 0x30 || addr == 0x40 || addr == 0x50 || addr == 0x60 || (addr >= 0x70 && addr <= 0x97);
}

static std::array<u32, 0x100> s_cpRegisterCache{};
static std::array<bool, 0x100> s_cpRegisterCacheValid{};

void reset_cp_register_cache() {
  s_cpRegisterCache.fill(0);
  s_cpRegisterCacheValid.fill(false);
}

static bool cp_register_write_unchanged(u8 addr, u32 value) {
  if (!cacheable_cp_register(addr)) return false;

  if (s_cpRegisterCacheValid[addr] && s_cpRegisterCache[addr] == value) {
    return true;
  }
  s_cpRegisterCacheValid[addr] = true;
  s_cpRegisterCache[addr] = value;
  return false;
}

// CP register handler - decodes CP register writes and updates g_gxState
static void handle_cp(u8 addr, u32 value, bool bigEndian) {
  if (cp_register_write_unchanged(addr, value)) return;

  switch (addr) {
  // VCD low (0x50)
  case 0x50: {
    auto& vd = g_gxState.vtxDesc;
    auto& svd = g_gxState.sourceVtxDesc;
    vd[GX_VA_PNMTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 0));
    vd[GX_VA_TEX0MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 1));
    vd[GX_VA_TEX1MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 2));
    vd[GX_VA_TEX2MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 3));
    vd[GX_VA_TEX3MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 4));
    vd[GX_VA_TEX4MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 5));
    vd[GX_VA_TEX5MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 6));
    vd[GX_VA_TEX6MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 7));
    vd[GX_VA_TEX7MTXIDX] = static_cast<GXAttrType>(bp_get(value, 1, 8));
    vd[GX_VA_POS] = static_cast<GXAttrType>(bp_get(value, 2, 9));
    vd[GX_VA_NRM] = static_cast<GXAttrType>(bp_get(value, 2, 11));
    vd[GX_VA_CLR0] = static_cast<GXAttrType>(bp_get(value, 2, 13));
    vd[GX_VA_CLR1] = static_cast<GXAttrType>(bp_get(value, 2, 15));
    for (int attr = GX_VA_PNMTXIDX; attr <= GX_VA_CLR1; ++attr) {
      svd[attr] = vd[attr];
    }
    mark_pipeline_state_dirty();
    g_gxState.clearVtxSizeCache();
    break;
  }

  // VCD high (0x60)
  case 0x60: {
    auto& vd = g_gxState.vtxDesc;
    auto& svd = g_gxState.sourceVtxDesc;
    vd[GX_VA_TEX0] = static_cast<GXAttrType>(bp_get(value, 2, 0));
    vd[GX_VA_TEX1] = static_cast<GXAttrType>(bp_get(value, 2, 2));
    vd[GX_VA_TEX2] = static_cast<GXAttrType>(bp_get(value, 2, 4));
    vd[GX_VA_TEX3] = static_cast<GXAttrType>(bp_get(value, 2, 6));
    vd[GX_VA_TEX4] = static_cast<GXAttrType>(bp_get(value, 2, 8));
    vd[GX_VA_TEX5] = static_cast<GXAttrType>(bp_get(value, 2, 10));
    vd[GX_VA_TEX6] = static_cast<GXAttrType>(bp_get(value, 2, 12));
    vd[GX_VA_TEX7] = static_cast<GXAttrType>(bp_get(value, 2, 14));
    for (int attr = GX_VA_TEX0; attr <= GX_VA_TEX7; ++attr) {
      svd[attr] = vd[attr];
    }
    mark_pipeline_state_dirty();
    g_gxState.clearVtxSizeCache();
    break;
  }

  // Matrix index A (0x30)
  case 0x30: {
    g_gxState.currentPnMtx = bp_get(value, 6, 0) / 3;
    for (u32 i = 0; i < 4 && i < MaxTexCoord; i++) {
      auto texMtx = static_cast<GXTexMtx>(bp_get(value, 6, 6 + i * 6));
      assert(texMtx >= 0 && texMtx <= GXTexMtx::GX_IDENTITY);
      g_gxState.tcgs[i].mtx = texMtx;
    }
    // Same matrix indices as XF 0x18, written from a different bank.
    g_gxState.invalidateXfReg(0x18);
    mark_pipeline_state_dirty();
    break;
  }

  // Matrix index B (0x40)
  case 0x40: {
    for (u32 i = 0; i < 4 && (i + 4) < MaxTexCoord; i++) {
      auto texMtx = static_cast<GXTexMtx>(bp_get(value, 6, i * 6));
      assert(texMtx >= 0 && texMtx <= GXTexMtx::GX_IDENTITY);
      g_gxState.tcgs[i + 4].mtx = texMtx;
    }
    // Same matrix indices as XF 0x19, written from a different bank.
    g_gxState.invalidateXfReg(0x19);
    mark_pipeline_state_dirty();
    break;
  }

  default:
    // VAT A registers (0x70-0x77)
    if (addr >= 0x70 && addr <= 0x77) {
      u32 fmt = addr - 0x70;
      auto& vf = g_gxState.vtxFmts[fmt];
      vf.attrs[GX_VA_POS].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 0));
      vf.attrs[GX_VA_POS].type = static_cast<GXCompType>(bp_get(value, 3, 1));
      vf.attrs[GX_VA_POS].frac = static_cast<u8>(bp_get(value, 5, 4));
      vf.attrs[GX_VA_NRM].type = static_cast<GXCompType>(bp_get(value, 3, 10));
      // NormalIndex3 (bit 31) only matters for NBT normals (bit 9), as in Dolphin's loader.
      if (bp_get(value, 1, 9) == 0) {
        vf.attrs[GX_VA_NRM].cnt = GX_NRM_XYZ;
      } else {
        vf.attrs[GX_VA_NRM].cnt = bp_get(value, 1, 31) != 0 ? GX_NRM_NBT3 : GX_NRM_NBT;
      }
      vf.attrs[GX_VA_NRM].frac = normal_frac_bits(vf.attrs[GX_VA_NRM].type);
      vf.attrs[GX_VA_CLR0].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 13));
      vf.attrs[GX_VA_CLR0].type = static_cast<GXCompType>(bp_get(value, 3, 14));
      vf.attrs[GX_VA_CLR0].frac = 0;
      vf.attrs[GX_VA_CLR1].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 17));
      vf.attrs[GX_VA_CLR1].type = static_cast<GXCompType>(bp_get(value, 3, 18));
      vf.attrs[GX_VA_CLR1].frac = 0;
      vf.attrs[GX_VA_TEX0].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 21));
      vf.attrs[GX_VA_TEX0].type = static_cast<GXCompType>(bp_get(value, 3, 22));
      vf.attrs[GX_VA_TEX0].frac = static_cast<u8>(bp_get(value, 5, 25));
      mark_pipeline_state_dirty();
      g_gxState.clearVtxSizeCache();
    }
    // VAT B registers (0x80-0x87)
    else if (addr >= 0x80 && addr <= 0x87) {
      u32 fmt = addr - 0x80;
      auto& vf = g_gxState.vtxFmts[fmt];
      vf.attrs[GX_VA_TEX1].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 0));
      vf.attrs[GX_VA_TEX1].type = static_cast<GXCompType>(bp_get(value, 3, 1));
      vf.attrs[GX_VA_TEX1].frac = static_cast<u8>(bp_get(value, 5, 4));
      vf.attrs[GX_VA_TEX2].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 9));
      vf.attrs[GX_VA_TEX2].type = static_cast<GXCompType>(bp_get(value, 3, 10));
      vf.attrs[GX_VA_TEX2].frac = static_cast<u8>(bp_get(value, 5, 13));
      vf.attrs[GX_VA_TEX3].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 18));
      vf.attrs[GX_VA_TEX3].type = static_cast<GXCompType>(bp_get(value, 3, 19));
      vf.attrs[GX_VA_TEX3].frac = static_cast<u8>(bp_get(value, 5, 22));
      vf.attrs[GX_VA_TEX4].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 27));
      vf.attrs[GX_VA_TEX4].type = static_cast<GXCompType>(bp_get(value, 3, 28));
      // TEX4 frac is in VAT C
      mark_pipeline_state_dirty();
      g_gxState.clearVtxSizeCache();
    }
    // VAT C registers (0x90-0x97)
    else if (addr >= 0x90 && addr <= 0x97) {
      u32 fmt = addr - 0x90;
      auto& vf = g_gxState.vtxFmts[fmt];
      vf.attrs[GX_VA_TEX4].frac = static_cast<u8>(bp_get(value, 5, 0));
      vf.attrs[GX_VA_TEX5].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 5));
      vf.attrs[GX_VA_TEX5].type = static_cast<GXCompType>(bp_get(value, 3, 6));
      vf.attrs[GX_VA_TEX5].frac = static_cast<u8>(bp_get(value, 5, 9));
      vf.attrs[GX_VA_TEX6].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 14));
      vf.attrs[GX_VA_TEX6].type = static_cast<GXCompType>(bp_get(value, 3, 15));
      vf.attrs[GX_VA_TEX6].frac = static_cast<u8>(bp_get(value, 5, 18));
      vf.attrs[GX_VA_TEX7].cnt = static_cast<GXCompCnt>(bp_get(value, 1, 23));
      vf.attrs[GX_VA_TEX7].type = static_cast<GXCompType>(bp_get(value, 3, 24));
      vf.attrs[GX_VA_TEX7].frac = static_cast<u8>(bp_get(value, 5, 27));
      mark_pipeline_state_dirty();
      g_gxState.clearVtxSizeCache();
    }
    // Array base addresses (0xA0-0xAF)
    else if (addr >= 0xA0 && addr <= 0xAF) {
      Log.error("CP_REG_ARRAYBASE_ID is not supported on Aurora. Use GX_LOAD_AURORA_ARRAYBASE instead.");
    }
    // Array strides (0xB0-0xBF)
    else if (addr >= 0xB0 && addr <= 0xBF) {
      u32 attrIdx = addr - 0xB0 + GX_VA_POS;
      if (attrIdx < GX_VA_MAX_ATTR) {
        auto& array = g_gxState.arrays[attrIdx];
        const auto newStride = static_cast<u8>(value);
        if (array.stride != newStride) {
          array.stride = newStride;
          mark_pipeline_state_dirty();
        }
      }
    }
    break;
  }
}

// XF register handler - decodes XF (transform unit) register writes and updates g_gxState
static void handle_xf(const u8* data, u32& pos, u32 size, bool bigEndian) {
  // These bounds must hold in release too: CHECK() is a no-op under NDEBUG, so relying on it alone let a truncated guest display list read past `data`.
  if (pos > size || size - pos < 4) UNLIKELY {
      CHECK(false, "XF header read overrun");
      pos = size;
      return;
    }
  u32 header = read_u32(data + pos, bigEndian);
  pos += 4;

  u32 count = ((header >> 16) & 0xFFFF) + 1;
  u32 addr = header & 0xFFFF;
  u32 dataBytes = count * 4;
  // Log.warn("  xf: addr {:04x} count {} dataBytes {} pos {} -> {}", addr, count, dataBytes, pos, pos + dataBytes);
  if (size - pos < dataBytes) UNLIKELY {
      CHECK(false, "XF data read overrun: need {} bytes at pos {}", dataBytes, pos);
      pos = size;
      return;
    }

  const u8* xfData = data + pos;

  if (copy_xf_data(addr, xfData, count, bigEndian)) {
    // copy_xf_data handled everything.
  } else if (addr >= 0x1000) {
    // XF registers (0x1000+)
    u32 xfAddr = addr - 0x1000;
    bool viewportUpdated = false;
    bool projectionUpdated = false;
    for (u32 i = 0; i < count; i++) {
      u32 reg = xfAddr + i;
      u32 val = read_u32(xfData + i * 4, bigEndian);

      // Skip register writes that decode to state we already hold.
      const bool cacheable = reg < g_gxState.xfRegCache.size();
      const bool unchanged = cacheable && g_gxState.xfRegMatches(reg, val);
      if (cacheable) g_gxState.storeXfReg(reg, val);
      // Viewport (0x1A-0x1F) and projection (0x20-0x26) keep their unconditional apply below; only the banks that already had skip semantics and the TexGen bank drop out here.
      if (unchanged && (reg <= 0x19 || reg >= 0x3F)) continue;

      switch (reg) {
      case 0x00:
        g_gxState.xfError = val;
        break;
      case 0x08:
        // XF vertex specs (numColors, numNormals, numTexCoords). numNormals backs up the VAT NBT bit
        // when a direct-normal stride is ambiguous (fix_direct_nbt_stride).
        g_gxState.xfNumNormals = static_cast<u8>((val >> 2) & 3);
        break;
      case 0x09:
        // numChans
        g_gxState.numChans = val;
        g_gxState.stateDirty = true;
        break;
      case 0x0A:
        // Ambient color 0
        g_gxState.colorChannelState[GX_COLOR0].ambColor = unpack_color(val);
        g_gxState.colorChannelState[GX_ALPHA0].ambColor = unpack_color(val);
        g_gxState.stateDirty = true;
        break;
      case 0x0B:
        // Ambient color 1
        g_gxState.colorChannelState[GX_COLOR1].ambColor = unpack_color(val);
        g_gxState.colorChannelState[GX_ALPHA1].ambColor = unpack_color(val);
        g_gxState.stateDirty = true;
        break;
      case 0x0C:
        // Material color 0
        g_gxState.colorChannelState[GX_COLOR0].matColor = unpack_color(val);
        g_gxState.colorChannelState[GX_ALPHA0].matColor = unpack_color(val);
        g_gxState.stateDirty = true;
        break;
      case 0x0D:
        // Material color 1
        g_gxState.colorChannelState[GX_COLOR1].matColor = unpack_color(val);
        g_gxState.colorChannelState[GX_ALPHA1].matColor = unpack_color(val);
        g_gxState.stateDirty = true;
        break;
      case 0x0E:
      case 0x0F:
      case 0x10:
      case 0x11: {
        // Channel control registers
        u32 chanId = reg - 0x0E;
        if (chanId < MaxColorChannels) {
          auto& chan = g_gxState.colorChannelConfig[chanId];
          chan.matSrc = static_cast<GXColorSrc>(bp_get(val, 1, 0));
          chan.lightingEnabled = bp_get(val, 1, 1) != 0;
          u32 lightsLo = bp_get(val, 4, 2);
          chan.ambSrc = static_cast<GXColorSrc>(bp_get(val, 1, 6));
          chan.diffFn = static_cast<GXDiffuseFn>(bp_get(val, 2, 7));
          u32 lightsHi = bp_get(val, 4, 11);
          switch (bp_get(val, 2, 9)) {
          case 1:
            chan.attnFn = GX_AF_SPEC;
            break;
          case 3:
            chan.attnFn = GX_AF_SPOT;
            break;
          case 0:
          case 2:
          default:
            chan.attnFn = GX_AF_NONE;
            break;
          }
          u32 lightMask = lightsLo | (lightsHi << 4);
          g_gxState.colorChannelState[chanId].lightMask = GX::LightMask{lightMask};
          mark_pipeline_state_dirty();
        }
        break;
      }
      case 0x12:
        g_gxState.dualTex = val;
        mark_pipeline_state_dirty();
        break;
      case 0x18: {
        // Matrix index A: PnMtx + TexCoord0-3 matrix indices
        g_gxState.currentPnMtx = bp_get(val, 6, 0) / 3;
        for (u32 i = 0; i < 4 && i < MaxTexCoord; i++) {
          auto texMtx = static_cast<GXTexMtx>(bp_get(val, 6, 6 + i * 6));
          assert(texMtx >= 0 && texMtx <= GXTexMtx::GX_IDENTITY);
          g_gxState.tcgs[i].mtx = texMtx;
        }
        mark_pipeline_state_dirty();
        break;
      }
      case 0x19: {
        // Matrix index B: TexCoord4-7 matrix indices
        for (u32 i = 0; i < 4 && (i + 4) < MaxTexCoord; i++) {
          g_gxState.tcgs[i + 4].mtx = static_cast<GXTexMtx>(bp_get(val, 6, i * 6));
        }
        mark_pipeline_state_dirty();
        break;
      }
      case 0x1A:
      case 0x1B:
      case 0x1C:
      case 0x1D:
      case 0x1E:
      case 0x1F: {
        // Viewport: sx, sy, sz, ox, oy, oz at XF 0x101A-0x101F
        const u32 vpOff = reg - 0x1A;
        g_gxState.xfViewport[vpOff] = read_f32(xfData + i * 4, bigEndian);
        viewportUpdated = true;
        break;
      }
      case 0x20:
      case 0x21:
      case 0x22:
      case 0x23:
      case 0x24:
      case 0x25:
      case 0x26: {
        // Projection: 6 params + type at XF 0x1020-0x1026
        const u32 projOff = reg - 0x20;
        if (projOff < g_gxState.xfProjection.size()) {
          g_gxState.xfProjection[projOff] = read_f32(xfData + i * 4, bigEndian);
        } else {
          g_gxState.projType = static_cast<GXProjectionType>(val);
        }
        projectionUpdated = true;
        break;
      }
      case 0x3F:
        // numTexGens
        g_gxState.numTexGens = val;
        mark_pipeline_state_dirty();
        break;
      default:
        // TexGen config (0x40-0x4F) and post-transform (0x50-0x5F)
        if (reg >= 0x40 && reg <= 0x4F) {
          u32 tcIdx = reg - 0x40;
          if (tcIdx < MaxTexCoord) {
            auto& tcg = g_gxState.tcgs[tcIdx];
            bool proj = bp_get(val, 1, 1) != 0;
            u32 form = bp_get(val, 1, 2);
            u32 tgType = bp_get(val, 3, 4);
            u32 srcRow = bp_get(val, 5, 7);
            tcg.inputFormAB11 = form == 0;

            if (tgType == 0) {
              tcg.type = proj ? GX_TG_MTX3x4 : GX_TG_MTX2x4;
            } else if (tgType == 1) {
              // Bump mapping
              tcg.type = static_cast<GXTexGenType>(bp_get(val, 3, 15) + 2);
            } else if (tgType == 2 || tgType == 3) {
              tcg.type = GX_TG_SRTG;
            }

            // Decode source from row
            static const GXTexGenSrc rowToSrc[] = {GX_TG_POS,  GX_TG_NRM,  GX_TG_COLOR0, GX_TG_BINRM, GX_TG_TANGENT,
                                                   GX_TG_TEX0, GX_TG_TEX1, GX_TG_TEX2,   GX_TG_TEX3,  GX_TG_TEX4,
                                                   GX_TG_TEX5, GX_TG_TEX6, GX_TG_TEX7};
            if (srcRow < 13) {
              tcg.src = rowToSrc[srcRow];
            }
            mark_pipeline_state_dirty();
          }
        } else if (reg >= 0x50 && reg <= 0x5F) {
          u32 tcIdx = reg - 0x50;
          if (tcIdx < MaxTexCoord) {
            g_gxState.tcgs[tcIdx].postMtx = static_cast<GXPTTexMtx>(bp_get(val, 6, 0) + 64);
            g_gxState.tcgs[tcIdx].normalize = bp_get(val, 1, 8) != 0;
            mark_pipeline_state_dirty();
          }
        } else {
#ifndef NDEBUG
          Log.debug("Unhandled XF register 0x{:04X} (value 0x{:08X})", reg, val);
#endif
        }
        break;
      }
    }
    if (viewportUpdated) {
      apply_xf_viewport();
    }
    if (projectionUpdated) {
      apply_xf_projection();
    }
  }

  pos += dataBytes;
}

// First FIFO desyncs of a session: dump the whole buffer being decoded (up to 8 KiB before the
// failure), so a tester log shows which command the decoder mis-sized. Twice per session at most.
static void dump_fifo_desync(const char* reason, const u8* data, u32 pos, u32 size) {
  static u32 dumps = 0;
  if (dumps >= 2) return;
  ++dumps;
  const u32 start = pos > 8192 ? (pos - 8192) & ~63u : 0;
  const u32 end = std::min(size, pos + 512);
  Log.warn("FIFO desync dump {} ({}): pos {} of {} bytes, rows {}-{}", dumps, reason, pos, size, start, end);
  std::string row;
  for (u32 rowStart = start; rowStart < end; rowStart += 64) {
    row.clear();
    for (u32 i = rowStart; i < std::min(end, rowStart + 64); ++i) row += fmt::format("{:02x}", data[i]);
    Log.warn("  fifo {:05d}: {}", rowStart, row);
  }
}

static void handle_draw_overrun(u8 cmd, u16 vtxCount, u32 vtxSize, u32 totalVtxBytes, const u8* data, const u32& pos,
                                u32 size) {
  dump_fifo_desync("truncated draw", data, pos >= 3 ? pos - 3 : 0, size);
  static u32 truncatedDrawLogCount = 0;
  if (truncatedDrawLogCount >= 64) {
    if (truncatedDrawLogCount == 64) {
      Log.warn("suppressing further truncated draw diagnostics");
    }
    ++truncatedDrawLogCount;
    return;
  }
  ++truncatedDrawLogCount;

  // Hex dump around the draw command for debugging
  u32 cmdPos = pos - 2 - 1; // opcode byte position (before vtxCount and pos++)
  u32 dumpStart = (cmdPos > 16) ? cmdPos - 16 : 0;
  u32 dumpEnd = (cmdPos + 32 < size) ? cmdPos + 32 : size;
  std::string hex;
  for (u32 i = dumpStart; i < dumpEnd; i++) {
    if (i == cmdPos)
      hex += fmt::format("[{:02x}]", data[i]);
    else
      hex += fmt::format(" {:02x}", data[i]);
  }
  Log.warn("  hex dump around truncated draw cmd (pos {}-{}):{}", dumpStart, dumpEnd - 1, hex);
  const auto fmt = static_cast<GXVtxFmt>(cmd & CP_VAT_MASK);
  const auto& vtxFmt = g_gxState.vtxFmts[fmt];
  Log.warn("  truncated draw cmd=0x{:02X} fmt={} vtxCount={} vtxSize={} desc pn={} pos={} nrm={} clr0={} clr1={} "
            "tex0={} tex1={} tex2={} tex3={} tex4={} tex5={} tex6={} tex7={}",
            cmd, static_cast<u32>(fmt), vtxCount, vtxSize, g_gxState.vtxDesc[GX_VA_PNMTXIDX],
            g_gxState.vtxDesc[GX_VA_POS], g_gxState.vtxDesc[GX_VA_NRM], g_gxState.vtxDesc[GX_VA_CLR0],
            g_gxState.vtxDesc[GX_VA_CLR1], g_gxState.vtxDesc[GX_VA_TEX0], g_gxState.vtxDesc[GX_VA_TEX1],
            g_gxState.vtxDesc[GX_VA_TEX2], g_gxState.vtxDesc[GX_VA_TEX3], g_gxState.vtxDesc[GX_VA_TEX4],
            g_gxState.vtxDesc[GX_VA_TEX5], g_gxState.vtxDesc[GX_VA_TEX6], g_gxState.vtxDesc[GX_VA_TEX7]);
  Log.warn("  fmt {} attrs pos({},{}) nrm({},{}) clr0({},{}) tex0({},{}) tex1({},{})",
            static_cast<u32>(fmt), static_cast<u32>(vtxFmt.attrs[GX_VA_POS].cnt),
            static_cast<u32>(vtxFmt.attrs[GX_VA_POS].type), static_cast<u32>(vtxFmt.attrs[GX_VA_NRM].cnt),
            static_cast<u32>(vtxFmt.attrs[GX_VA_NRM].type), static_cast<u32>(vtxFmt.attrs[GX_VA_CLR0].cnt),
            static_cast<u32>(vtxFmt.attrs[GX_VA_CLR0].type), static_cast<u32>(vtxFmt.attrs[GX_VA_TEX0].cnt),
            static_cast<u32>(vtxFmt.attrs[GX_VA_TEX0].type), static_cast<u32>(vtxFmt.attrs[GX_VA_TEX1].cnt),
            static_cast<u32>(vtxFmt.attrs[GX_VA_TEX1].type));
  Log.warn("stopping FIFO decode at truncated draw: need {} bytes at pos {}, have {}", totalVtxBytes, pos, size);
}

// Draw command handler - parses vertices inline and caches results
static bool is_plausible_fifo_opcode(u8 cmd) {
  if (cmd >= CP_PRIMITIVE_START && cmd <= CP_PRIMITIVE_END) return true;
  switch (cmd & CP_OPCODE_MASK) {
  case CP_CMD_NOP:
  case CP_CMD_LOAD_CP_REG:
  case CP_CMD_LOAD_XF_REG:
  case CP_CMD_LOAD_INDX_A:
  case CP_CMD_LOAD_INDX_B:
  case CP_CMD_LOAD_INDX_C:
  case CP_CMD_LOAD_INDX_D:
  case CP_CMD_CALL_DL:
  case CP_CMD_INVAL_VTX:
  case GX_LOAD_AURORA:
  case CP_CMD_LOAD_BP_REG:
    return true;
  default:
    return false;
  }
}

// Some display lists (Basara HUD and result screens after long sessions) leave NRMCNT=NBT in the
// VAT but send a single direct normal per vertex. Reading 3 normals then desyncs the FIFO: vertex
// floats become BP/XF writes that wreck TEV state (blank screen, wrong HUD colours). When the NBT
// stride cannot be right (overruns the buffer or ends on an invalid opcode) and the single-normal
// stride ends cleanly, use a single normal for this format until the game writes its VAT again.
// The NBT end can also land on a byte that merely looks like an opcode (Mali-G57 log 2026-11-09:
// 0x30 = LOAD_INDX_C inside a CP write), so when XF vertex specs say one normal, trust them.
static bool fix_direct_nbt_stride(GXVtxFmt fmt, u16 vtxCount, u32 vtxSize, const u8* data, u32 pos, u32 size) {
  auto& nrm = g_gxState.vtxFmts[fmt].attrs[GX_VA_NRM];
  if (vtxCount == 0 || g_gxState.vtxDesc[GX_VA_NRM] != GX_DIRECT || nrm.cnt != GX_NRM_NBT) return false;
  const u32 extra = 6u * comp_type_size(GX_VA_NRM, nrm.type);
  if (extra == 0 || vtxSize <= extra) return false;
  const auto endsClean = [&](u64 end) { return end == size || (end < size && is_plausible_fifo_opcode(data[end])); };
  if (g_gxState.xfNumNormals != 1 && endsClean(static_cast<u64>(pos) + static_cast<u64>(vtxCount) * vtxSize)) {
    return false;
  }
  if (!endsClean(static_cast<u64>(pos) + static_cast<u64>(vtxCount) * (vtxSize - extra))) return false;
  nrm.cnt = GX_NRM_XYZ;
  mark_pipeline_state_dirty();
  g_gxState.clearVtxSizeCache();
  static u32 logged = 0;
  if (logged < 4) {
    ++logged;
    Log.warn("VAT fmt {} says NBT normals but the data has one normal per vertex; using {} bytes a vertex",
             static_cast<u32>(fmt), vtxSize - extra);
  }
  return true;
}

static u32 calculate_last_vtx_size(GXVtxFmt fmt) {
  u32 vtxSize = 0;
  const auto& vtxFmt = g_gxState.vtxFmts[fmt];
  for (int i = GX_VA_PNMTXIDX; i <= GX_VA_TEX7; ++i) {
    const auto attr = static_cast<GXAttr>(i);
    const auto& attrFmt = vtxFmt.attrs[i];
    switch (g_gxState.vtxDesc[i]) {
    case GX_NONE:
      break;
    case GX_DIRECT: {
      vtxSize += comp_type_size(attr, attrFmt.type) * comp_cnt_count(attr, attrFmt.cnt);
      break;
    }
    case GX_INDEX8:
      vtxSize += (attr == GX_VA_NRM && attrFmt.cnt == GX_NRM_NBT3) ? 3 : 1;
      break;
    case GX_INDEX16:
      vtxSize += (attr == GX_VA_NRM && attrFmt.cnt == GX_NRM_NBT3) ? 6 : 2;
      break;
    }
  }

  g_gxState.lastVtxFmt = fmt;
  g_gxState.lastVtxSize = vtxSize;
  // The format is selected by the draw opcode, without a register write.
  // Even equal-stride formats may decode bytes differently, so do not merge
  // into a draw using the previous format's shader and uniform layout.
  g_gxState.stateDirty = true;

  return vtxSize;
}

struct CachedPipelineState;
static void handle_draw_unmerged(const CachedPipelineState& pipelineState, GXPrimitive prim, GXVtxFmt fmt,
                                 u16 vtxCount, gfx::Range vertRange, uint16_t usedPnMtxMask,
                                 HashType matrixTopologySignature,
                                 HashType geometrySignature, bool interpolationIdentityActive);

// The per-draw geometry signature, matrix-usage mask and draw-identity hashes exist purely to feed frame interpolation (build_uniform consumes them only after its `frame_interpolation_fps() == 0` early-out).
static inline bool frame_interpolation_identity_needed() noexcept {
  return frame_interpolation_active() && g_gxState.projType == GX_PERSPECTIVE;
}

static uint32_t matrix_index_prefix_size(GXVtxFmt fmt) noexcept {
  const auto& vtxFmt = g_gxState.vtxFmts[fmt];
  uint32_t size = 0;
  for (int i = GX_VA_PNMTXIDX; i < GX_VA_POS; ++i) {
    const auto attr = static_cast<GXAttr>(i);
    switch (g_gxState.vtxDesc[i]) {
    case GX_NONE:
      break;
    case GX_DIRECT:
      size += comp_type_size(attr, vtxFmt.attrs[i].type) *
              comp_cnt_count(attr, vtxFmt.attrs[i].cnt);
      break;
    case GX_INDEX8:
      ++size;
      break;
    case GX_INDEX16:
      size += 2;
      break;
    }
  }
  return size;
}

static HashType draw_geometry_signature(GXVtxFmt fmt, const uint8_t* vertices,
                                        uint16_t vtxCount, uint32_t vtxStride) noexcept {
  Hasher hasher;
  hasher.update(vtxCount);
  hasher.update(vtxStride);

  // Matrix-index bytes select an instance's current XF palette slots, so they are deliberately excluded from mesh identity.
  const uint32_t matrixPrefix = std::min(matrix_index_prefix_size(fmt), vtxStride);
  if (matrixPrefix == 0) {
    // Most draws have no direct matrix-index prefix.
    hasher.update(vertices, static_cast<size_t>(vtxCount) * vtxStride);
  } else {
    for (uint16_t vertex = 0; vertex < vtxCount; ++vertex) {
      hasher.update(vertices + static_cast<size_t>(vertex) * vtxStride + matrixPrefix,
                    vtxStride - matrixPrefix);
    }
  }

  // Identical index streams can address different vertex arrays.
  for (int i = GX_VA_POS; i <= GX_VA_TEX7; ++i) {
    if (g_gxState.vtxDesc[i] != GX_INDEX8 && g_gxState.vtxDesc[i] != GX_INDEX16) {
      continue;
    }
    const auto& array = g_gxState.arrays[i];
    const auto attribute = static_cast<uint32_t>(i);
    const auto source = reinterpret_cast<uintptr_t>(array.data);
    hasher.update(attribute);
    hasher.update(source);
    hasher.update(array.stride);
  }
  return static_cast<HashType>(hasher.digest());
}

struct PnMtxUsage {
  uint16_t mask = 0;
  HashType topologySignature = 0;
};

// Slot mask only.
static uint16_t pn_mtx_mask(const uint8_t* vertices, uint16_t vtxCount,
                            uint32_t vtxStride) noexcept {
  if (g_gxState.vtxDesc[GX_VA_PNMTXIDX] != GX_DIRECT) {
    return static_cast<uint16_t>(1u << std::min<uint32_t>(g_gxState.currentPnMtx, MaxPnMtx - 1));
  }
  uint16_t mask = 0;
  for (uint16_t vertex = 0; vertex < vtxCount; ++vertex) {
    const uint32_t matrixIndex = vertices[static_cast<size_t>(vertex) * vtxStride] / 3u;
    if (matrixIndex < MaxPnMtx) {
      mask |= static_cast<uint16_t>(1u << matrixIndex);
    }
  }
  return mask;
}

static PnMtxUsage pn_mtx_usage(const uint8_t* vertices, uint16_t vtxCount,
                               uint32_t vtxStride) noexcept {
  if (g_gxState.vtxDesc[GX_VA_PNMTXIDX] != GX_DIRECT) {
    const uint32_t matrixIndex = std::min<uint32_t>(g_gxState.currentPnMtx, MaxPnMtx - 1);
    return {
        .mask = static_cast<uint16_t>(1u << matrixIndex),
        // There is no vertex matrix-index topology in this path.
        .topologySignature = 0,
    };
  }

  Hasher topologyHasher;
  topologyHasher.update(vtxCount);
  uint16_t mask = 0;
  for (uint16_t vertex = 0; vertex < vtxCount; ++vertex) {
    // GX matrix-index attributes precede every other vertex attribute and are always one byte.
    const uint8_t rawMatrixIndex = vertices[static_cast<size_t>(vertex) * vtxStride];
    topologyHasher.update(rawMatrixIndex);
    const uint32_t matrixIndex = rawMatrixIndex / 3u;
    if (matrixIndex < MaxPnMtx) {
      mask |= static_cast<uint16_t>(1u << matrixIndex);
    }
  }
  return {
      .mask = mask,
      .topologySignature = static_cast<HashType>(topologyHasher.digest()),
  };
}

// Whether the most recent unmerged draw recorded an interpolation snapshot, so a draw merged into it knows there is a snapshot to extend.
static bool s_lastDrawRecordedInterpolation = false;

struct CachedIndexTemplate {
  bool valid = false;
  bool nativeList = false;
  GXPrimitive prim = static_cast<GXPrimitive>(0);
  u16 vtxCount = 0;
  u32 indexCount = 0;
  IndexBuffer indices{};
};

static const CachedIndexTemplate& cached_index_template(GXPrimitive prim, u16 vtxCount, bool nativeList = false) {
  // Topology expansion is immutable for a primitive/count pair.
  constexpr size_t CacheSize = 256;
  static std::array<CachedIndexTemplate, CacheSize> cache{};
  const u32 key = (static_cast<u32>(underlying(prim)) << 16) | vtxCount | (nativeList ? 1u << 24 : 0u);
  auto& entry = cache[(key ^ (key >> 9)) & (CacheSize - 1)];
  if (entry.valid && entry.prim == prim && entry.vtxCount == vtxCount && entry.nativeList == nativeList) LIKELY {
    return entry;
  }

  entry.valid = true;
  entry.nativeList = nativeList;
  entry.prim = prim;
  entry.vtxCount = vtxCount;
  entry.indexCount = prepare_idx_template(entry.indices, prim, vtxCount, nativeList);
  return entry;
}

static IndexBuffer handle_draw_idx_buf;

static ArrayRef<u16> offset_index_template(const CachedIndexTemplate& indexTemplate,
                                           u16 vtxStart) {
  // Grow-only: resizing down and back up made every merge zero-fill the buffer before the transform immediately overwrote it.
  const size_t count = indexTemplate.indices.size();
  if (handle_draw_idx_buf.size() < count) {
    handle_draw_idx_buf.resize(count);
  }
  const u16* src = indexTemplate.indices.data();
  u16* dst = handle_draw_idx_buf.data();
  for (size_t i = 0; i < count; ++i) {
    dst[i] = static_cast<u16>(src[i] + vtxStart);
  }
  return {dst, count};
}

struct CachedPipelineState {
  gfx::PipelineRef ref = 0;
  HashType configHash = 0;
  // Carried here so the draw can be recorded without keeping the PipelineConfig that produced it alive; it is the only field of the config the draw itself still needs.
  u32 dstAlpha = UINT32_MAX;
  ShaderInfo shaderInfo{};
  // Set for vertex-input pipelines: decodes this format's stream into the native layout.
  VertexDecoder decoder{};
  // Lines/points drawn as a native list, one vertex each (vertex inputs without vertex storage buffers).
  bool nativeList = false;
  // No pipeline (gx pipeline_unsupported): the draw is skipped.
  bool unsupported = false;
};

static const CachedPipelineState& cached_pipeline_state(const PipelineConfig& config) {
  constexpr size_t CacheSize = 1024;
  struct Entry {
    bool valid = false;
    PipelineConfig config{};
    CachedPipelineState state{};
  };
  static std::array<Entry, CacheSize> cache{};

  const HashType hash = xxh3_hash(config, static_cast<HashType>(gfx::ShaderType::GX));
  auto& entry = cache[hash & (CacheSize - 1)];
  if (entry.valid && entry.state.configHash == hash &&
      std::memcmp(&entry.config, &config, sizeof(config)) == 0) LIKELY {
    return entry.state;
  }

  entry.valid = true;
  entry.config = config;
  // An unsupported pipeline is never requested: it would fail to link, and a link failure is fatal.
  const bool unsupported = pipeline_unsupported(config);
  entry.state = {
      .ref = unsupported ? gfx::PipelineRef{} : gfx::pipeline_ref(config),
      .configHash = hash,
      .dstAlpha = config.dstAlpha,
      .shaderInfo = build_shader_info(config.shaderConfig),
      .nativeList = config.shaderConfig.vtxInput && config.shaderConfig.lineMode != 0,
      .unsupported = unsupported,
  };
  if (config.shaderConfig.vtxInput) {
    build_vertex_decoder(entry.state.decoder, config.shaderConfig, native_vertex_layout(config.shaderConfig));
  }
  return entry.state;
}

// Resolving a pipeline the long way costs a ~2.7KB zero-init, a full populate_pipeline_config, an XXH3 over the whole config and a memcmp against the hash-indexed slot -- roughly 11KB of memory traffic for a result that is almost always identical to the previous draw's.
static const CachedPipelineState& resolve_pipeline_state(GXPrimitive prim, GXVtxFmt fmt) {
  struct Memo {
    const CachedPipelineState* state = nullptr;
    u32 generation = 0;
    u32 sampleCount = 0;
    GXPrimitive prim = static_cast<GXPrimitive>(0);
    GXVtxFmt fmt = static_cast<GXVtxFmt>(0);
  };
  static Memo memo{};

  const u32 sampleCount = gfx::get_sample_count();
  const u32 generation = g_gxState.pipelineStateGeneration;
  if (memo.state != nullptr && memo.generation == generation && memo.sampleCount == sampleCount &&
      memo.prim == prim && memo.fmt == fmt) LIKELY {
    return *memo.state;
  }

  PipelineConfig config{};
  populate_pipeline_config(config, prim, fmt);
  // cached_pipeline_state hands back a reference into a fixed direct-mapped table, so the address stays valid; the entry it points at can only be rewritten by another call to that function, and every such call goes through this miss path and replaces the memo in the same breath.
  const CachedPipelineState& state = cached_pipeline_state(config);
  memo = Memo{
      .state = &state,
      .generation = generation,
      .sampleCount = sampleCount,
      .prim = prim,
      .fmt = fmt,
  };
  return state;
}

// Soft edges (gx.hpp SoftEdge), before the draw's pipeline is resolved: a soft layer opens the pass whose depth is read-only,
// a draw that writes depth or belongs to the 2D layer ends it. Everything else stays where it is, in its order. The pipeline
// depends on the kind of pass, and an EFB copy or an offscreen pass changes that behind our back, so compare each time.
// Never inlined: profile of 18 December (own_view_after_viewport).
[[gnu::noinline]] static void soft_edge_before_draw() noexcept {
  if (!g_softEdge.armed) LIKELY {
    return;
  }
  static bool s_resolvedSoft = false;
  if (gfx::in_soft_depth_pass()) {
    if (g_gxState.depthUpdate || g_gxState.projType == GX_ORTHOGRAPHIC) {
      gfx::end_soft_depth_pass();
    }
  } else if (soft_edge_kind() != 0 && soft_edge_mode() == SoftEdgeMode::Depth) {
    gfx::begin_soft_depth_pass();
  }
  if (const bool soft = gfx::in_soft_depth_pass(); soft != s_resolvedSoft) {
    s_resolvedSoft = soft;
    mark_pipeline_state_dirty();
  }
}

// Staging bytes a draw's vertices take: decoded vertices need their stride-aligned native size.
static uint32_t vertex_demand(const CachedPipelineState& state, u16 vtxCount, uint32_t rawBytes) noexcept {
  const u32 stride = state.decoder.nativeStride;
  return stride == 0 ? rawBytes : static_cast<uint32_t>(vtxCount) * stride + stride;
}

// Pushes a draw's vertices: decoded for vertex-input pipelines, raw for vertex pulling.
static gfx::Range push_draw_vertices(const CachedPipelineState& state, const uint8_t* vertices, u16 vtxCount,
                                     uint32_t rawBytes) {
  const u32 stride = state.decoder.nativeStride;
  if (stride == 0) {
    return gfx::push_verts(vertices, rawBytes);
  }
  // The decoder writes one attribute column at a time; staging is write-combine memory that wants
  // whole sequential lines, so decode into cached memory and copy the result over in one pass.
  static thread_local std::vector<u8> scratch;
  const size_t bytes = static_cast<size_t>(vtxCount) * stride;
  if (scratch.size() < bytes) {
    scratch.resize(bytes);
  }
  const bool timed = StatTiming() && ++t_decodeCalls % kStatSampleEvery == 0;
  const uint64_t start = timed ? stat_now_ns() : 0;
  decode_vertices(state.decoder, vertices, vtxCount, scratch.data());
  gfx::Range range;
  u8* dst = gfx::map_verts_strided(bytes, stride, range);
  std::memcpy(dst, scratch.data(), bytes);
  if (timed) {
    g_statDecodeNanos.fetch_add((stat_now_ns() - start) * kStatSampleEvery, std::memory_order_relaxed);
  }
  return range;
}

// `state` is the draw's resolve_pipeline_state, resolved once by the caller: each resolve reads the
// render pass's sample count and compares the memo, and a draw used to pay for that three times.
static bool admit_draw(const CachedPipelineState& state, GXPrimitive prim, u16 count, uint32_t rawBytes,
                       bool merged = false) {
  const auto& indexTemplate = cached_index_template(prim, count, state.nativeList);
  gfx::StagingSizes demand{vertex_demand(state, count, rawBytes), 0, indexTemplate.indices.size() * sizeof(u16), 0};
  if (merged) return gfx::staging_has_space(demand);
  const auto& info = state.shaderInfo;
  demand[1] = gfx::staging_uniform_bytes(info.uniformSize);
  if (frame_interpolation_identity_needed() && frame_interpolation_replay_safe())
    demand[1] *= 1 + MaxInterpolatedFrames;
  // Decoded draws read their arrays on the CPU and upload none.
  for (int i = GX_VA_POS; i <= GX_VA_TEX7 && state.decoder.nativeStride == 0; ++i) {
    if ((g_gxState.vtxDesc[i] == GX_INDEX8 || g_gxState.vtxDesc[i] == GX_INDEX16) &&
        g_gxState.arrays[i].cachedRange.size == 0)
      demand[3] += gfx::staging_storage_bytes(g_gxState.arrays[i].size);
  }
  return gfx::staging_has_space(demand);
}

// Draws dropped for want of vertex storage buffers (gx pipeline_unsupported), logged at 1, 2, 4, 8...
static void note_unsupported_draw(GXPrimitive prim, u16 vtxCount) noexcept {
  static u64 draws = 0;
  if (std::has_single_bit(++draws)) {
    Log.warn("Skipped {} GX draw(s) this GPU cannot run without vertex storage buffers (last: prim {:#x}, "
             "{} vertices)", draws, static_cast<u32>(prim), vtxCount);
  }
}

static float fill2d_read_comp(const u8* p, GXCompType type, bool le) noexcept {
  const auto r16 = [&] { return static_cast<u16>(le ? p[0] | p[1] << 8 : p[0] << 8 | p[1]); };
  switch (type) {
  case GX_U8:
    return p[0];
  case GX_S8:
    return static_cast<s8>(p[0]);
  case GX_U16:
    return r16();
  case GX_S16:
    return static_cast<s16>(r16());
  default:
    return std::bit_cast<float>(le ? u32{p[0]} | u32{p[1]} << 8 | u32{p[2]} << 16 | u32{p[3]} << 24
                                   : u32{p[0]} << 24 | u32{p[1]} << 16 | u32{p[2]} << 8 | u32{p[3]});
  }
}

// Basara, Fill 2D (Proportional HUD): the HUD keeps its 16:9 shape in the middle of a wider screen (the
// projection is squeezed, apply_xf_projection), while 2D across the game's width still reaches the
// screen's edges: the black bars of a victory pose or a cutscene, fades, menu backgrounds, EFB copies,
// brush wipes. 1.0.7-dev14/15 picked such layers out draw by draw, stretched or squeezed, and flickered
// wherever a draw crossed a threshold from one frame to the next (cutscenes, ultimates, Basara mode).
// Now a draw's horizontal map follows its extent continuously: a narrow draw (most of the HUD) stays
// squeezed, a wide one maps its ends through fill2d_screen_x (squeezed in the middle, an edge band that
// reaches the screen's edge), and widths in between blend the two, so a draw that grows or slides moves
// smoothly. A movie stays squeezed (pillarboxed, not stretched). BASARA_FILL2D_EDGES=0 keeps all 2D squeezed.
struct Fill2DMap {
  bool on = false;
  float scale = 1.0f;   // times the game's own horizontal clip x
  float offset = 0.0f;  // added after
  bool perspective = false;  // a Hor+ screen plane (horplus_screen_plane): offset goes into the z column
  bool clip = false;         // a squeezed draw cut at the game's own edges (Fill2DStretch)
  bool layer = false;        // an orthographic draw under Fill 2D: the game's own scissor follows its map
};

// The game's |x| up to BASARA_FILL2D_INNER (0.92) stays squeezed; the band out to BASARA_FILL2D_EDGE (0.95)
// stretches to the screen's edge; a point between there and the game's side sits on the edge, and one past the
// side goes on unsqueezed (a sliding layer). Only a wide draw's ends go through it. The edge was 0.98: the save
// screen's bars end near 0.96 and stopped short of the edges (an OPPO A54 and a Poco, 1.0.7-dev18.1). Continuous, so two draws that meet still meet. `s` is the squeeze (Fill 2D)
// or the camera's widening (Hor+ screen planes).
static float fill2d_inner() noexcept {
  static const float inner = [] {
    const char* v = std::getenv("BASARA_FILL2D_INNER");
    const float f = v != nullptr ? static_cast<float>(std::atof(v)) : 0.0f;
    return f >= 0.3f && f <= 0.97f ? f : 0.92f;
  }();
  return inner;
}

static float fill2d_edge() noexcept {
  static const float edge = [] {
    const float inner = fill2d_inner();
    const char* v = std::getenv("BASARA_FILL2D_EDGE");
    const float f = v != nullptr ? static_cast<float>(std::atof(v)) : 0.0f;
    return f > inner + 0.01f && f <= 1.0f ? f : std::max(0.95f, inner + 0.02f);
  }();
  return edge;
}

static float fill2d_screen_x(float x, float s) noexcept {
  const float inner = fill2d_inner();
  const float edge = fill2d_edge();
  const float ax = std::fabs(x);
  float out;
  if (ax <= inner) {
    out = s * ax;
  } else if (ax <= edge) {
    out = s * inner + (ax - inner) * (1.0f - s * inner) / (edge - inner);
  } else if (ax <= 1.0f) {
    out = 1.0f;
  } else {
    out = ax;
  }
  return std::copysign(out, x);
}

// What the Hor+ plane check below ruled out, logged after every 2^24 draws it was asked about: on a POCO F4 in a
// crowded battle (1.0.9-perf1) about 22,000 draws a frame went through the GX thread and the check took about 2.5 of
// its 13 ms, so this says which test turns most of them away. Kept by the thread that decodes draws (the GX thread, or
// the game thread without it).
struct HorPlusPlaneStats {
  u32 considered = 0;  // past the state tests, up to the bound filter
  u32 read = 0;        // their vertices read
  u32 notFacing = 0;   // at different depths, or behind the camera
  u32 notAcross = 0;   // not across most of the game's view
  u32 notFilled = 0;   // across it, but not filling its box (the title's brush strokes)
  u32 mapped = 0;
  u32 filteredFormat = 0;  // the bound filter: by the position format's range
  u32 filteredArray = 0;   // by the bounds of the array the positions come from
  u32 boxesBuilt = 0;      // array bounds worked out (one read of the whole array)
  u32 boxVertices = 0;     // the vertices those reads took in
  u32 arraysSkipped = 0;   // arrays not read for their bounds (none turned away last time)
  u32 compared = 0;        // BASARA_FILL2D_FILTER=compare: filtered draws also read
  u32 slotTests = 0;       // a box through one PN matrix (horplus_box_range)...
  u32 slotReused = 0;      // ...of which the same box and matrix rows as the last time in that slot
  u32 differ = 0;          // of those, the read mapped one (the filter must never)
  std::array<u32, 4> bySource{};          // considered: direct int, direct float, indexed int, indexed float
  std::array<u32, 4> filteredBySource{};  // filtered, the same split
};
static HorPlusPlaneStats g_horPlusStats;

// The plane check's bound filter, BASARA_FILL2D_FILTER: 1 (default) on, 0 off (every draw read, as 1.0.9-perf3),
// compare (filtered draws read too and both answers compared; the counts go into the filter's line, and each kind of
// draw that is mapped is logged once with its state).
enum class PlaneFilterMode : u8 { Off, On, Compare };
static PlaneFilterMode plane_filter_mode() noexcept {
  static const PlaneFilterMode mode = [] {
    const char* v = std::getenv("BASARA_FILL2D_FILTER");
    const PlaneFilterMode m = v != nullptr && *v == '0'                     ? PlaneFilterMode::Off
                              : v != nullptr && std::strcmp(v, "compare") == 0 ? PlaneFilterMode::Compare
                                                                               : PlaneFilterMode::On;
    Log.info("Hor+ plane filter: {}", m == PlaneFilterMode::Off ? "off" : m == PlaneFilterMode::On ? "on" : "compare");
    return m;
  }();
  return mode;
}

static void horplus_stats_considered() noexcept {
  auto& s = g_horPlusStats;
  if (++s.considered < (1u << 24)) LIKELY {
    return;
  }
  Log.info("Hor+ plane filter: filtered {} of {} draws before reading a vertex ({} by the position format's range, {} "
           "by their array's bounds; {} arrays bounded, {} vertices, {} skipped; {} of {} box-matrix ranges reused; "
           "direct int {}/{}, direct float {}/{}, indexed int {}/{}, indexed float {}/{}){}",
           s.filteredFormat + s.filteredArray, s.considered, s.filteredFormat, s.filteredArray, s.boxesBuilt,
           s.boxVertices, s.arraysSkipped, s.slotReused, s.slotTests, s.filteredBySource[0], s.bySource[0],
           s.filteredBySource[1], s.bySource[1],
           s.filteredBySource[2], s.bySource[2], s.filteredBySource[3], s.bySource[3],
           plane_filter_mode() == PlaneFilterMode::Compare
               ? fmt::format("; compare: {} filtered draws read as well, {} differ", s.compared, s.differ)
               : std::string());
  Log.info("Hor+ plane check: {} draws read: {} not facing the screen, {} not across the view, {} not filling their "
           "box, {} mapped",
           s.read, s.notFacing, s.notAcross, s.notFilled, s.mapped);
  s = {};
}

// A box around a draw's positions, in the units the check reads them in (fill2d_read_comp times the frac scale).
struct PosBox {
  float lo[3] = {0.0f, 0.0f, 0.0f};
  float hi[3] = {0.0f, 0.0f, 0.0f};
  // Worked out once a box (finish): its centre, half size, and |centre| + half (the rounding slack's scale).
  float c[3] = {0.0f, 0.0f, 0.0f};
  float h[3] = {0.0f, 0.0f, 0.0f};
  float a[3] = {0.0f, 0.0f, 0.0f};
  u32 id = 0;  // which box this is, for horplus_box_range's reuse: a format's (high bit) or a serial per array box

  void finish(u32 boxId) noexcept {
    for (u32 k = 0; k < 3; ++k) {
      c[k] = (lo[k] + hi[k]) * 0.5f;
      h[k] = (hi[k] - lo[k]) * 0.5f;
      a[k] = std::fabs(c[k]) + h[k];
    }
    id = boxId;
  }
};
static u32 g_posBoxSerial = 0;

// Every value an integer position format can hold: a box for free, from the draw's state alone. Made once per type, frac
// and count (worked out at every draw it was 5% of the PC's GX thread); nullptr for floats.
static const PosBox* pos_format_box(const VtxAttrFmt& attr, u32 comps) noexcept {
  static std::array<PosBox, 4 * 32 * 2> s_boxes;
  static std::array<bool, 4 * 32 * 2> s_made{};
  if (static_cast<u32>(attr.type) > GX_S16 || attr.frac > 31) {
    return nullptr;
  }
  const u32 index = (static_cast<u32>(attr.type) * 32 + attr.frac) * 2 + (comps == 3 ? 1 : 0);
  if (s_made[index]) LIKELY {
    return &s_boxes[index];
  }
  PosBox& box = s_boxes[index];
  float a;
  float b;
  switch (attr.type) {
  case GX_U8:
    a = 0.0f;
    b = 255.0f;
    break;
  case GX_S8:
    a = -128.0f;
    b = 127.0f;
    break;
  case GX_U16:
    a = 0.0f;
    b = 65535.0f;
    break;
  case GX_S16:
    a = -32768.0f;
    b = 32767.0f;
    break;
  default:
    return nullptr;
  }
  const float scale = 1.0f / static_cast<float>(1u << attr.frac);
  for (u32 k = 0; k < comps; ++k) {
    box.lo[k] = a * scale;
    box.hi[k] = b * scale;
  }
  box.finish(0x80000000u | static_cast<u32>(attr.type) << 8 | u32{attr.frac} << 1 | (comps == 3 ? 1u : 0u));
  s_made[index] = true;
  return &box;
}

// The bounds of a whole position array, worked out once (one read of the array, which its upload reads next anyway)
// and kept while its upload is: until the next frame or GXInvalidateVtxCache (g_vtxArrayEpoch). A few arrays at once,
// by address: a battle draws many models one after the other, each from its own array.
// An array is read for its bounds only once its format's box has let two of its draws through in one epoch: an array
// with one or two such draws a frame is cheaper to leave to the check. One whose bounds were tried on 8 or more draws in
// an epoch and turned none away (a stage's ground near the camera) is not read for them again for the next 64 epochs.
// Leaving out a test never changes an answer, only what it costs.
enum class PosArrayState : u8 { Pending, Ready, Unusable };
struct PosArrayBox {
  const void* data = nullptr;
  u32 size = 0;
  u32 key = 0;  // stride, type, count, frac, byte order
  u32 epoch = 0;
  PosArrayState state = PosArrayState::Pending;
  u32 misses = 0;     // this epoch, while Pending: draws the format's box let through
  u32 tests = 0;      // this epoch: draws tested against the bounds...
  u32 rejects = 0;    // ...and turned away
  u32 skipUntil = 0;  // not read for its bounds before this epoch
  PosBox box;
};
static std::array<PosArrayBox, 16> g_posArrayBoxes;

static u32 pos_array_key(const AttrArray& array, const VtxAttrFmt& attr) noexcept {
  return u32{array.stride} | static_cast<u32>(attr.type) << 8 | static_cast<u32>(attr.cnt) << 12 |
         u32{attr.frac} << 16 | u32{array.le} << 24;
}

static PosArrayBox& pos_array_slot(const AttrArray& array) noexcept {
  return g_posArrayBoxes[(reinterpret_cast<uintptr_t>(array.data) >> 5) % g_posArrayBoxes.size()];
}

// `array`'s entry in this epoch, or nullptr: no work beyond a compare (every draw asks).
static PosArrayBox* pos_array_find(const AttrArray& array, const VtxAttrFmt& attr) noexcept {
  auto& e = pos_array_slot(array);
  if (e.data == array.data && e.size == array.size && e.epoch == g_vtxArrayEpoch && e.key == pos_array_key(array, attr))
      LIKELY {
    return &e;
  }
  return nullptr;
}

// Every element's position, read as the check reads it (fill2d_read_comp), one loop per kind of component.
template <u32 Comps, typename Read>
static void pos_array_scan(const u8* base, u32 elements, u32 stride, u32 compSize, float scale, Read read,
                           PosBox& box) noexcept {
  for (u32 i = 0; i < elements; ++i) {
    const u8* p = base + i * stride;
    for (u32 k = 0; k < Comps; ++k) {
      const float c = read(p + k * compSize) * scale;
      box.lo[k] = std::min(box.lo[k], c);
      box.hi[k] = std::max(box.hi[k], c);
    }
  }
}

template <u32 Comps>
static void pos_array_scan(const AttrArray& array, const VtxAttrFmt& attr, u32 elements, u32 compSize, float scale,
                           PosBox& box) noexcept {
  const auto* base = static_cast<const u8*>(array.data);
  const u32 stride = array.stride;
  const bool le = array.le;
  const auto r16 = [](const u8* p, bool little) { return static_cast<u16>(little ? p[0] | p[1] << 8 : p[0] << 8 | p[1]); };
  switch (attr.type) {
  case GX_U8:
    pos_array_scan<Comps>(base, elements, stride, compSize, scale, [](const u8* p) { return float(p[0]); }, box);
    break;
  case GX_S8:
    pos_array_scan<Comps>(base, elements, stride, compSize, scale,
                          [](const u8* p) { return float(static_cast<s8>(p[0])); }, box);
    break;
  case GX_U16:
    if (le) {
      pos_array_scan<Comps>(base, elements, stride, compSize, scale, [&](const u8* p) { return float(r16(p, true)); }, box);
    } else {
      pos_array_scan<Comps>(base, elements, stride, compSize, scale, [&](const u8* p) { return float(r16(p, false)); }, box);
    }
    break;
  case GX_S16:
    if (le) {
      pos_array_scan<Comps>(base, elements, stride, compSize, scale,
                            [&](const u8* p) { return float(static_cast<s16>(r16(p, true))); }, box);
    } else {
      pos_array_scan<Comps>(base, elements, stride, compSize, scale,
                            [&](const u8* p) { return float(static_cast<s16>(r16(p, false))); }, box);
    }
    break;
  default:
    pos_array_scan<Comps>(base, elements, stride, compSize, scale,
                          [&](const u8* p) { return fill2d_read_comp(p, GX_F32, le); }, box);
    break;
  }
}

// The format's box let one of `array`'s draws through: counted, and on the second this epoch the array's bounds are read.
// The entry (Ready when its bounds can be used), or nullptr when the array can have none.
static PosArrayBox* pos_array_miss(const AttrArray& array, const VtxAttrFmt& attr, u32 comps, u32 compSize) noexcept {
  // Bigger arrays (a stage's ground) are left to the check: their bounds would say little and cost a long read.
  constexpr u32 kMaxElements = 1u << 16;
  if (array.data == nullptr || array.stride == 0 || array.size < comps * compSize) {
    return nullptr;
  }
  const u32 key = pos_array_key(array, attr);
  auto& e = pos_array_slot(array);
  const bool same = e.data == array.data && e.size == array.size && e.key == key;
  if (!same || e.epoch != g_vtxArrayEpoch) {
    if (same && e.tests >= 8 && e.rejects == 0) {
      e.skipUntil = g_vtxArrayEpoch + 64;
    } else if (!same) {
      e.skipUntil = g_vtxArrayEpoch;
    }
    e.data = array.data;
    e.size = array.size;
    e.key = key;
    e.epoch = g_vtxArrayEpoch;
    e.misses = 0;
    e.tests = 0;
    e.rejects = 0;
    const u32 elements = (array.size - comps * compSize) / array.stride + 1;
    const bool skipped = static_cast<s32>(e.skipUntil - g_vtxArrayEpoch) > 0;
    if (skipped) {
      ++g_horPlusStats.arraysSkipped;
    }
    e.state = elements > kMaxElements || skipped ? PosArrayState::Unusable : PosArrayState::Pending;
  }
  if (e.state != PosArrayState::Pending || ++e.misses < 2) {
    return &e;
  }
  const u32 elements = (array.size - comps * compSize) / array.stride + 1;
  const float scale = attr.type == GX_F32 ? 1.0f : 1.0f / static_cast<float>(1u << attr.frac);
  PosBox box;
  for (u32 k = 0; k < 3; ++k) {
    box.lo[k] = comps > k ? 1e30f : 0.0f;
    box.hi[k] = comps > k ? -1e30f : 0.0f;
  }
  // A NaN position is left out (min and max pass it by): a draw that reads one ends at it in the check (not facing)
  // whatever its box says. An infinite one makes the box infinite, and a draw from it is read as before.
  if (comps == 3) {
    pos_array_scan<3>(array, attr, elements, compSize, scale, box);
  } else {
    pos_array_scan<2>(array, attr, elements, compSize, scale, box);
  }
  ++g_horPlusStats.boxesBuilt;
  g_horPlusStats.boxVertices += elements;
  bool ok = true;
  for (u32 k = 0; k < comps; ++k) {
    ok = ok && box.lo[k] <= box.hi[k];  // false when every value of a component was NaN
  }
  g_posBoxSerial = (g_posBoxSerial + 1) & 0x7FFFFFFFu;
  if (g_posBoxSerial == 0) {
    g_posBoxSerial = 1;
  }
  box.finish(g_posBoxSerial);
  e.box = box;
  e.state = ok ? PosArrayState::Ready : PosArrayState::Unusable;
  return &e;
}

// The game's x range (before the widening) that points inside `box` can reach under PN matrix `slot`, widened into
// [qmin, qmax] as x / w; false when part of the box may be at or behind the camera (w <= 1e-4), where the check's
// facing test decides. Interval arithmetic with slack for float rounding (1e-5 of the terms' magnitudes, ~100 ulps), so
// the range holds every x the check can work out for such a point.
// Reused while the same box meets the same matrix rows (compared bit for bit, so it stays exact): the strips of one model
// share both. Worked out for every draw it cost the PC's GX thread 15% (test of 2026-12-18), as much as the vertex
// reads it saved. Each slot keeps one result for a format box and one for an array box (`which`).
struct SlotRange {
  u32 boxId = 0;
  bool ok = false;
  float rows[8] = {};
  float qmin = 0.0f;
  float qmax = 0.0f;
};
static std::array<SlotRange, MaxPnMtx * 2> g_slotRanges;

static bool horplus_box_range(const PosBox& box, u32 slot, u32 which, float& qmin, float& qmax) noexcept {
  const auto& m = g_gxState.pnMtx[slot].pos;
  float rows[8];
  std::memcpy(rows, &m.m0, sizeof(float) * 4);
  std::memcpy(rows + 4, &m.m2, sizeof(float) * 4);
  auto& e = g_slotRanges[slot * 2 + which];
  ++g_horPlusStats.slotTests;
  if (e.boxId == box.id && std::memcmp(e.rows, rows, sizeof(rows)) == 0) LIKELY {
    ++g_horPlusStats.slotReused;
    qmin = e.qmin;
    qmax = e.qmax;
    return e.ok;
  }
  const auto row = [&](const float* r, float& mid, float& slack) {
    mid = r[0] * box.c[0] + r[1] * box.c[1] + r[2] * box.c[2] + r[3];
    const float half = std::fabs(r[0]) * box.h[0] + std::fabs(r[1]) * box.h[1] + std::fabs(r[2]) * box.h[2];
    const float size = std::fabs(r[0]) * box.a[0] + std::fabs(r[1]) * box.a[1] + std::fabs(r[2]) * box.a[2] +
                       std::fabs(r[3]);
    slack = half + size * 1e-5f;
  };
  float zMid;
  float zSlack;
  float xMid;
  float xSlack;
  row(rows + 4, zMid, zSlack);
  row(rows, xMid, xSlack);
  const float wNear = -(zMid + zSlack);
  const float wFar = -(zMid - zSlack);
  const bool ok = wNear > 1e-4f && wFar >= wNear;
  if (ok) {
    const float a = xMid - xSlack;
    const float b = xMid + xSlack;
    qmin = std::min(a / wNear, a / wFar);
    qmax = std::max(b / wNear, b / wFar);
  }
  e.boxId = box.id;
  std::memcpy(e.rows, rows, sizeof(rows));
  e.ok = ok;
  e.qmin = ok ? qmin : 0.0f;
  e.qmax = ok ? qmax : 0.0f;
  return ok;
}

// True when no draw with its positions in `box` can be across the view: the check would end with nothing mapped (not
// facing, or not across), so it need not read a vertex. The matrices are the ones the draw's vertices name (their
// PNMTXIDX bytes, in the stream) or the current one. Needs a width under 1.55 (the check maps from 1.6) and x within
// +-10^4 of the view, so float rounding can never cross the line.
static bool horplus_box_rejects(const PosBox& box, u32 which, const u8* vertices, u16 vtxCount, u32 vtxSize,
                                bool pnIndexed) noexcept {
  u32 slots = 0;
  if (pnIndexed) {
    for (u32 v = 0; v < vtxCount; ++v) {
      slots |= 1u << std::min<u32>(vertices[v * vtxSize] / 3u, MaxPnMtx - 1);
    }
  } else {
    slots = 1u << std::min<u32>(g_gxState.currentPnMtx, MaxPnMtx - 1);
  }
  float qmin = 1e30f;
  float qmax = -1e30f;
  for (u32 rest = slots; rest != 0; rest &= rest - 1) {
    float lo;
    float hi;
    if (!horplus_box_range(box, static_cast<u32>(std::countr_zero(rest)), which, lo, hi)) {
      return false;
    }
    qmin = std::min(qmin, lo);
    qmax = std::max(qmax, hi);
  }
  const auto& raw = g_gxState.xfProjection;
  const float sx = std::fabs(raw[0]);
  const float reach = std::max(std::fabs(qmin), std::fabs(qmax)) * sx + std::fabs(raw[1]);
  return sx * (qmax - qmin) < 1.55f && reach < 1e4f;
}

// BASARA_FILL2D_FILTER=compare: each kind of draw the check maps is logged once (48 kinds at most) with the state a
// cheaper filter could tell it by, and whether the bound filter would have let it through (it must).
static void horplus_log_mapped(GXPrimitive prim, GXVtxFmt vfmt, u16 vtxCount, u32 vtxSize, bool filtered,
                               const Fill2DMap& map) noexcept {
  static absl::flat_hash_set<u64> s_seen;
  const auto& attr = g_gxState.vtxFmts[vfmt].attrs[GX_VA_POS];
  u32 descMask = 0;
  for (u32 i = GX_VA_PNMTXIDX; i <= GX_VA_TEX7; ++i) {
    descMask |= (g_gxState.vtxDesc[i] != GX_NONE ? 1u : 0u) << i;
  }
  const u64 key = u64{descMask} | u64{static_cast<u32>(g_gxState.vtxDesc[GX_VA_POS]) & 3u} << 21 |
                  u64{static_cast<u32>(attr.type) & 7u} << 23 | u64{static_cast<u32>(attr.cnt) & 1u} << 26 |
                  u64{attr.frac & 31u} << 27 | u64{vtxCount & 15u} << 32 | u64{static_cast<u32>(prim) & 0xFFu} << 36 |
                  u64{static_cast<u32>(g_gxState.blendMode) & 3u} << 44 | u64{g_gxState.depthUpdate} << 46 |
                  u64{g_gxState.depthCompare} << 47 | u64{g_gxState.numTevStages & 15u} << 48 |
                  u64{static_cast<u32>(g_gxState.cullMode) & 3u} << 52;
  if (s_seen.size() >= 48 || !s_seen.insert(key).second) {
    return;
  }
  const auto& array = g_gxState.arrays[GX_VA_POS];
  Log.info("Hor+ plane mapped: prim {:#x} fmt {} {} vertices of {} bytes, desc {:#x}, position {} type {} cnt {} frac {}"
           " (array {} bytes, stride {}), matrix {}, blend {} z {}/{}, cull {}, {} TEV stage(s), map x{:.3f}{:+.3f}{}",
           static_cast<u32>(prim), static_cast<u32>(vfmt), vtxCount, vtxSize, descMask,
           static_cast<u32>(g_gxState.vtxDesc[GX_VA_POS]), static_cast<u32>(attr.type), static_cast<u32>(attr.cnt),
           u32{attr.frac}, array.size, u32{array.stride},
           g_gxState.vtxDesc[GX_VA_PNMTXIDX] != GX_NONE ? std::string("indexed")
                                                       : fmt::format("{}", g_gxState.currentPnMtx),
           static_cast<u32>(g_gxState.blendMode), g_gxState.depthCompare, g_gxState.depthUpdate,
           static_cast<u32>(g_gxState.cullMode), static_cast<u32>(g_gxState.numTevStages), map.scale, map.offset,
           filtered ? " -- FILTERED (a filter bug)" : "");
}

// Hor+ screen planes. Some full-screen effects are perspective quads the game sizes to fill its own view: the
// colour wash and glow of an ultimate or Basara mode, fades, a cutscene's backdrop. With the camera widened they
// covered only the old view, and their edges showed at both sides and flickered as the effect pulsed (a Poco on
// 1.0.7-dev18test2: seams at x = +-0.857, the widening). A draw of at most 8 vertices, all in front of the camera
// at one depth (screen-facing), across most of the game's own view is mapped like a wide 2D layer
// (fill2d_screen_x with the camera's widening), so it reaches the screen's edges; narrower ones blend in.
// BASARA_HORPLUS_PLANES=0 turns it off.
static Fill2DMap horplus_plane_read(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept;

// The bound filter (BASARA_FILL2D_FILTER, 1.0.9-perf4): about 7,000 draws a frame passed the state tests below on a
// POCO F4 in battle, ~300 ns each to read (positions from guest arrays the CPU otherwise never touches: the vertex
// loader pulls them on the GPU), and almost none was mapped. Before any vertex is read, the draw's positions are
// bounded: by what their integer format can hold (state alone), else by their array's bounds. When no draw inside that
// box under its matrices can be across the view, the check would end with nothing mapped (not facing, or not across),
// and it ends there. Exact by construction: the same draws are mapped, with the same maps.
static Fill2DMap horplus_screen_plane(GXPrimitive prim, GXVtxFmt fmt, const u8* vertices, u16 vtxCount,
                                      u32 vtxSize) noexcept {
  if (!g_perspHorPlus || vtxCount < 3 || vtxCount > 8) LIKELY {
    return {};
  }
  static const bool off = [] {
    const char* v = std::getenv("BASARA_HORPLUS_PLANES");
    return v != nullptr && *v == '0';
  }();
  if (off) {
    return {};
  }
  // A blended effect that writes no depth (the colour wash of an ultimate or Basara mode, a glow) is never mapped:
  // it stays on the game's own view, the same on every frame. Mapped to the edges, it reached the screen's sides on
  // some frames and not on others as it moved (the sides flickered on an OPPO A54 and a Poco, 1.0.7-dev18.4 to
  // dev18.10), and the player chose no wash at the sides over that.
  // The tests below run cheapest first, each before the work it saves: almost every 3D draw of 3-8 vertices (grass,
  // sprites, sparks, shadows) is one of these and is left as it is. Run last, after every vertex and a convex hull,
  // they cost a Poco's GX thread about 30 % of its time in a crowded battle (1.0.8-topcam2 profile, 2026-12-03).
  if (g_gxState.blendMode == GX_BM_BLEND && !g_gxState.depthUpdate) {
    return {};
  }
  const auto& attr = g_gxState.vtxFmts[fmt].attrs[GX_VA_POS];
  u32 compSize;
  switch (attr.type) {
  case GX_U8:
  case GX_S8:
    compSize = 1;
    break;
  case GX_U16:
  case GX_S16:
    compSize = 2;
    break;
  case GX_F32:
    compSize = 4;
    break;
  default:
    return {};
  }
  const u32 posDesc = g_gxState.vtxDesc[GX_VA_POS];
  const bool indexed = posDesc == GX_INDEX8 || posDesc == GX_INDEX16;
  if (!indexed && posDesc != GX_DIRECT) {
    return {};
  }
  horplus_stats_considered();
  const PlaneFilterMode mode = plane_filter_mode();
  if (mode == PlaneFilterMode::Off) {
    return horplus_plane_read(fmt, vertices, vtxCount, vtxSize);
  }
  const u32 source = (indexed ? 2u : 0u) + (attr.type == GX_F32 ? 1u : 0u);
  ++g_horPlusStats.bySource[source];
  const u32 comps = attr.cnt == GX_POS_XYZ ? 3 : 2;
  const bool pnIndexed = g_gxState.vtxDesc[GX_VA_PNMTXIDX] != GX_NONE;
  // The array's bounds once this epoch's are known (they lie inside the format's, so they are the only test); before
  // that the format's, and only when those turn the draw down are the array's worked out (one read of the array).
  bool filtered = false;
  const auto& posArray = g_gxState.arrays[GX_VA_POS];
  PosArrayBox* entry = indexed ? pos_array_find(posArray, attr) : nullptr;
  const auto arrayTest = [&](PosArrayBox& e) {
    ++e.tests;
    if (horplus_box_rejects(e.box, 1, vertices, vtxCount, vtxSize, pnIndexed)) {
      ++e.rejects;
      filtered = true;
      ++g_horPlusStats.filteredArray;
    }
  };
  if (entry != nullptr && entry->state == PosArrayState::Ready) {
    arrayTest(*entry);
  } else {
    const PosBox* formatBox = pos_format_box(attr, comps);
    if (formatBox != nullptr && horplus_box_rejects(*formatBox, 0, vertices, vtxCount, vtxSize, pnIndexed)) {
      filtered = true;
      ++g_horPlusStats.filteredFormat;
    } else if (indexed && (entry == nullptr || entry->state == PosArrayState::Pending)) {
      entry = pos_array_miss(posArray, attr, comps, compSize);
      if (entry != nullptr && entry->state == PosArrayState::Ready) {
        arrayTest(*entry);
      }
    }
  }
  if (filtered) {
    ++g_horPlusStats.filteredBySource[source];
  }
  if (mode == PlaneFilterMode::On) {
    return filtered ? Fill2DMap{} : horplus_plane_read(fmt, vertices, vtxCount, vtxSize);
  }
  // Compare: read every draw; a filtered one must come out unmapped.
  const u32 mappedBefore = g_horPlusStats.mapped;
  const Fill2DMap map = horplus_plane_read(fmt, vertices, vtxCount, vtxSize);
  if (filtered) {
    ++g_horPlusStats.compared;
  }
  if (filtered && map.on) UNLIKELY {
    if (++g_horPlusStats.differ <= 16) {
      Log.warn("Hor+ plane filter: a filtered draw was mapped ({} vertices, position {} type {}, map x{:.3f}{:+.3f})",
               vtxCount, posDesc, static_cast<u32>(attr.type), map.scale, map.offset);
    }
  }
  if (g_horPlusStats.mapped != mappedBefore) UNLIKELY {
    horplus_log_mapped(prim, fmt, vtxCount, vtxSize, filtered, map);
  }
  return map;
}

// The check itself: every vertex read, cheapest test first.
static Fill2DMap horplus_plane_read(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept {
  const auto& attr = g_gxState.vtxFmts[fmt].attrs[GX_VA_POS];
  const u32 compSize = attr.type == GX_U8 || attr.type == GX_S8 ? 1 : attr.type == GX_F32 ? 4 : 2;
  const u32 comps = attr.cnt == GX_POS_XYZ ? 3 : 2;
  const float scale = attr.type == GX_F32 ? 1.0f : 1.0f / static_cast<float>(1u << attr.frac);
  const u32 posDesc = g_gxState.vtxDesc[GX_VA_POS];
  const u32 posOffset = matrix_index_prefix_size(fmt);
  const bool pnIndexed = g_gxState.vtxDesc[GX_VA_PNMTXIDX] != GX_NONE;
  const auto& array = g_gxState.arrays[GX_VA_POS];
  const auto& raw = g_gxState.xfProjection;
  ++g_horPlusStats.read;
  float minX = 1e9f;
  float maxX = -1e9f;
  float minW = 1e9f;
  float maxW = 0.0f;
  float px[8];
  float py[8];
  // Each vertex's view-space y and z: y is only worked out for a draw that passes the width test.
  float vys[8];
  float vzs[8];
  for (u32 v = 0; v < vtxCount; ++v) {
    const u8* vtx = vertices + v * vtxSize;
    const u8* p = vtx + posOffset;
    bool le = false;  // the vertex stream is big-endian
    if (posDesc == GX_INDEX8 || posDesc == GX_INDEX16) {
      const u32 idx = posDesc == GX_INDEX8 ? p[0] : (u32{p[0]} << 8 | p[1]);
      const u32 at = idx * array.stride;
      if (array.data == nullptr || at + comps * compSize > array.size) {
        return {};
      }
      p = static_cast<const u8*>(array.data) + at;
      le = array.le;
    } else if (posDesc != GX_DIRECT) {
      return {};
    }
    float c[3] = {0.0f, 0.0f, 0.0f};
    for (u32 k = 0; k < comps; ++k) {
      c[k] = fill2d_read_comp(p + k * compSize, attr.type, le) * scale;
    }
    const u32 slot = std::min<u32>(pnIndexed ? vtx[0] / 3u : g_gxState.currentPnMtx, MaxPnMtx - 1);
    const auto& mtx = g_gxState.pnMtx[slot].pos;
    const float vz = mtx.m2.m[0] * c[0] + mtx.m2.m[1] * c[1] + mtx.m2.m[2] * c[2] + mtx.m2.m[3];
    const float w = -vz;  // GX perspective: clip w = -z
    if (!(w > 1e-4f)) {
      ++g_horPlusStats.notFacing;
      return {};
    }
    minW = std::min(minW, w);
    maxW = std::max(maxW, w);
    // Facing the screen: its nearest and farthest points within 5% of each other. Two points already further apart
    // decide it (more points only widen the range), so the rest are not read, and this one's x is not worked out.
    if (maxW > minW * 1.05f) {
      ++g_horPlusStats.notFacing;
      return {};  // not facing the screen (a floor, a wall)
    }
    const float vx = mtx.m0.m[0] * c[0] + mtx.m0.m[1] * c[1] + mtx.m0.m[2] * c[2] + mtx.m0.m[3];
    const float x = (raw[0] * vx + raw[1] * vz) / w;  // the game's own x, before the widening
    px[v] = x;
    minX = std::min(minX, x);
    maxX = std::max(maxX, x);
    vys[v] = mtx.m1.m[0] * c[0] + mtx.m1.m[1] * c[1] + mtx.m1.m[2] * c[2] + mtx.m1.m[3];
    vzs[v] = vz;
  }
  const float width = maxX - minX;
  if (width > 4.5f) {
    ++g_horPlusStats.notAcross;
    return {};  // a strip that decodes far outside the screen
  }
  // Across most of the game's own view, or nothing to map: decided before the hull, which only rules more out.
  const float wide = std::clamp((width - 1.6f) / 0.35f, 0.0f, 1.0f);
  if (wide <= 0.0f) LIKELY {
    ++g_horPlusStats.notAcross;
    return {};
  }
  float minY = 1e9f;
  float maxY = -1e9f;
  for (u32 v = 0; v < vtxCount; ++v) {
    const float y = (raw[2] * vys[v] + raw[3] * vzs[v]) / -vzs[v];
    py[v] = y;
    minY = std::min(minY, y);
    maxY = std::max(maxY, y);
  }
  // It fills its own box (its convex hull at least 60% of it): a wash or a backdrop. The title screen's brush
  // strokes are long diagonal strips whose box spans the view; mapped, they were stretched out past the panels
  // that hide them in 16:9 and showed at both sides (a Poco and an OPPO A54 on 1.0.7-dev18.7).
  {
    // Andrew's monotone chain over at most 8 points.
    u32 order[8];
    for (u32 i = 0; i < vtxCount; ++i) order[i] = i;
    std::sort(order, order + vtxCount, [&](u32 a, u32 b) { return px[a] < px[b] || (px[a] == px[b] && py[a] < py[b]); });
    u32 hull[16];
    u32 k = 0;
    const auto cross = [&](u32 o, u32 a, u32 b) {
      return (px[a] - px[o]) * (py[b] - py[o]) - (py[a] - py[o]) * (px[b] - px[o]);
    };
    for (u32 i = 0; i < vtxCount; ++i) {
      while (k >= 2 && cross(hull[k - 2], hull[k - 1], order[i]) <= 0.0f) --k;
      hull[k++] = order[i];
    }
    for (u32 i = vtxCount - 1, t = k + 1; i-- > 0;) {
      while (k >= t && cross(hull[k - 2], hull[k - 1], order[i]) <= 0.0f) --k;
      hull[k++] = order[i];
    }
    float area = 0.0f;
    for (u32 i = 0; i + 1 < k; ++i) {
      area += px[hull[i]] * py[hull[i + 1]] - px[hull[i + 1]] * py[hull[i]];
    }
    const float box = (maxX - minX) * (maxY - minY);
    if (!(box > 1e-6f) || std::fabs(area) * 0.5f < box * 0.6f) {
      ++g_horPlusStats.notFilled;
      return {};
    }
  }
  ++g_horPlusStats.mapped;
  const float s = g_perspWiden;
  const float left = fill2d_screen_x(minX, s);
  const float right = fill2d_screen_x(maxX, s);
  const float endsScale = width > 1e-4f ? (right - left) / width : s;
  Fill2DMap map;
  map.scale = s + (endsScale - s) * wide;
  map.offset = (left - endsScale * minX) * wide;
  map.perspective = true;
  map.on = std::fabs(map.scale - s) > 1e-5f || std::fabs(map.offset) > 1e-5f;
  static std::atomic<int> s_logged{0};
  if (map.on && s_logged.load(std::memory_order_relaxed) < 24) UNLIKELY {
    s_logged.fetch_add(1, std::memory_order_relaxed);
    Log.info("Hor+ screen plane: {} vertices, x {:.3f}..{:.3f} at depth {:.2f}, map x{:.3f}{:+.3f} (widening {:.3f})",
             vtxCount, minX, maxX, minW, map.scale, map.offset, s);
  }
  return map;
}

// An orthographic draw's extent in the game's own clip space (its projection, before any Fill 2D map), or false
// when its positions can't be read (an index past its array, an unusual position format).
struct Ortho2DBounds {
  float minX = 2.0f;
  float maxX = -2.0f;
  float minY = 2.0f;
  float maxY = -2.0f;
};

static bool ortho_2d_bounds(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize, Ortho2DBounds& b) noexcept {
  const auto& attr = g_gxState.vtxFmts[fmt].attrs[GX_VA_POS];
  u32 compSize;
  switch (attr.type) {
  case GX_U8:
  case GX_S8:
    compSize = 1;
    break;
  case GX_U16:
  case GX_S16:
    compSize = 2;
    break;
  case GX_F32:
    compSize = 4;
    break;
  default:
    return false;
  }
  const u32 comps = attr.cnt == GX_POS_XYZ ? 3 : 2;
  const float scale = attr.type == GX_F32 ? 1.0f : 1.0f / static_cast<float>(1u << attr.frac);
  const u32 posDesc = g_gxState.vtxDesc[GX_VA_POS];
  const u32 posOffset = matrix_index_prefix_size(fmt);
  const bool pnIndexed = g_gxState.vtxDesc[GX_VA_PNMTXIDX] != GX_NONE;
  const auto& array = g_gxState.arrays[GX_VA_POS];
  const auto& raw = g_gxState.xfProjection;
  for (u32 v = 0; v < vtxCount; ++v) {
    const u8* vtx = vertices + v * vtxSize;
    const u8* p = vtx + posOffset;
    bool le = false;  // the vertex stream is big-endian
    if (posDesc == GX_INDEX8 || posDesc == GX_INDEX16) {
      const u32 idx = posDesc == GX_INDEX8 ? p[0] : (u32{p[0]} << 8 | p[1]);
      const u32 at = idx * array.stride;
      if (array.data == nullptr || at + comps * compSize > array.size) {
        return false;
      }
      p = static_cast<const u8*>(array.data) + at;
      le = array.le;
    } else if (posDesc != GX_DIRECT) {
      return false;
    }
    float c[3] = {0.0f, 0.0f, 0.0f};
    for (u32 k = 0; k < comps; ++k) {
      c[k] = fill2d_read_comp(p + k * compSize, attr.type, le) * scale;
    }
    const u32 slot = std::min<u32>(pnIndexed ? vtx[0] / 3u : g_gxState.currentPnMtx, MaxPnMtx - 1);
    const auto& mtx = g_gxState.pnMtx[slot].pos;
    const float x = raw[0] * (mtx.m0.m[0] * c[0] + mtx.m0.m[1] * c[1] + mtx.m0.m[2] * c[2] + mtx.m0.m[3]) + raw[1];
    const float y = raw[2] * (mtx.m1.m[0] * c[0] + mtx.m1.m[1] * c[1] + mtx.m1.m[2] * c[2] + mtx.m1.m[3]) + raw[3];
    b.minX = std::min(b.minX, x);
    b.maxX = std::max(b.maxX, x);
    b.minY = std::min(b.minY, y);
    b.maxY = std::max(b.maxY, y);
  }
  return true;
}

// A watched texture's 2D draw (aurora_hud_watch_texture, the Utage roster's 固有奥義 HUD): where the latest orthographic
// draw that samples it landed on the game's frame buffer, after Fill 2D's squeeze or map (so the same place the player
// sees it in 4:3, 16:9, Fill and Hor+), with the gfx frame it was drawn in. The runtime anchors its ImGui overlay to
// the game's own P1 portrait this way and shows it only while the game draws that portrait (not over loading screens,
// demos, the pause screen or the result). Matched by the texture's data (host pointer of an aurora texture object, or
// a raw GX image address); off (one relaxed load a draw) while nothing is watched. One watch for each of two players, and
// for each the last draw at the top of the picture apart from the last one below: a split screen has player 1's gauge up
// there and player 2's at the bottom, and two players with the same character share one portrait texture (one place for
// both: the overlay jumped between the two gauges, two Azai over the network, 2026-12-24).
struct HudWatchHit {
  float rect[4] = {};
  u64 serial = 0;
  u32 frame = 0;
};
static constexpr float kHudWatchTop = 0.35f;  // a gauge's centre above it: player 1's of a split screen (0.04; the others 0.68)
static std::atomic<bool> g_hudWatchOn{false};
static std::atomic<const void*> g_hudWatchHost[2] = {};
static std::atomic<u32> g_hudWatchPhys[2] = {};
static std::mutex g_hudWatchLock;
static HudWatchHit g_hudWatchHits[2][2];  // player, half
static u64 g_hudWatchSerial = 0;
static u32 g_hudWatchFrame = 0;  // the latest of all

// Never inlined: profile of 18 December (own_view_after_viewport).
[[gnu::noinline]] static void hud_watch_draw(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize, const Fill2DMap& map) noexcept {
  if (!g_hudWatchOn.load(std::memory_order_relaxed)) LIKELY {
    return;
  }
  if (g_gxState.projType != GX_ORTHOGRAPHIC || vtxCount < 3) {
    return;
  }
  const void* hosts[2];
  u32 physes[2];
  for (u32 p = 0; p < 2; ++p) {
    hosts[p] = g_hudWatchHost[p].load(std::memory_order_relaxed);
    physes[p] = g_hudWatchPhys[p].load(std::memory_order_relaxed);
  }
  bool hit[2] = {};
  for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages; ++i) {
    const u32 id = g_gxState.tevStages[i].texMapId;
    if (id >= MaxTextures) {
      continue;
    }
    const auto& obj = g_gxState.loadedTextures[id];
    for (u32 p = 0; p < 2; ++p) {
      hit[p] = hit[p] || (hosts[p] != nullptr && (obj.data == hosts[p] ||
                                                 (physes[p] != 0 && ((obj.image3 & 0x00FFFFFFu) << 5) == physes[p])));
    }
  }
  if (!hit[0] && !hit[1]) {
    // AURORA_DBG_HUD_WATCH: while the watched texture has not been drawn for 10+ frames, name the textures of the 2D
    // draws that cover where it was last seen (what the game draws there instead)
    static const bool dbg = std::getenv("AURORA_DBG_HUD_WATCH") != nullptr;
    if (dbg && g_hudWatchSerial != 0 && gfx::current_frame() - g_hudWatchFrame > 10u) {
      Ortho2DBounds b;
      static int logged = 0;
      static const void* seen[64] = {};
      if (logged < 64 && ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b)) {
        for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages; ++i) {
          const u32 id = g_gxState.tevStages[i].texMapId;
          if (id >= MaxTextures) {
            continue;
          }
          const auto& obj = g_gxState.loadedTextures[id];
          bool dup = false;
          for (int k = 0; k < logged; ++k) dup = dup || seen[k] == obj.data;
          if (dup || obj.data == nullptr) {
            continue;
          }
          seen[logged++] = obj.data;
          std::fprintf(stderr, "[gx] hud watch: frame %u (last hit %u) 2D draw raw x %.1f..%.1f y %.1f..%.1f samples data %p "
                       "image3 phys %08X %ux%u fmt %u (watched %p / %08X)\n", gfx::current_frame(), g_hudWatchFrame,
                       b.minX, b.maxX, b.minY, b.maxY, obj.data, (obj.image3 & 0x00FFFFFFu) << 5, obj.width(),
                       obj.height(), obj.raw_format(), hosts[0], physes[0]);
          break;
        }
      }
    }
    return;
  }
  Ortho2DBounds b;
  if (!ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b)) {
    return;
  }
  const auto& raw = g_gxState.xfProjection;
  const float sx = map.on ? map.scale : (raw[0] != 0.0f ? g_gxState.proj.m0[0] / raw[0] : 1.0f);
  const float ox = map.on ? map.offset : 0.0f;
  const auto& vp = g_gxState.logicalViewport;
  const auto fb = logical_fb_size();
  if (fb.x == 0 || fb.y == 0 || vp.width <= 0.0f || vp.height <= 0.0f) {
    return;
  }
  const auto fx = [&](float x) { return (vp.left + (sx * x + ox + 1.0f) * 0.5f * vp.width) / static_cast<float>(fb.x); };
  const auto fy = [&](float y) { return (vp.top + (1.0f - y) * 0.5f * vp.height) / static_cast<float>(fb.y); };
  const float y0 = fy(b.maxY), y1 = fy(b.minY);
  const u32 half = (y0 + y1) * 0.5f < kHudWatchTop ? 0u : 1u;
  std::lock_guard lock(g_hudWatchLock);
  ++g_hudWatchSerial;
  g_hudWatchFrame = gfx::current_frame();
  for (u32 p = 0; p < 2; ++p) {
    if (hit[p]) {
      g_hudWatchHits[p][half] = {{fx(b.minX), y0, fx(b.maxX), y1}, g_hudWatchSerial, g_hudWatchFrame};
    }
  }
}

static Fill2DMap fill2d_screen_layer(GXPrimitive prim, GXVtxFmt fmt, const u8* vertices, u16 vtxCount,
                                     u32 vtxSize) noexcept {
  if (g_gxState.projType != GX_ORTHOGRAPHIC) {
    return horplus_screen_plane(prim, fmt, vertices, vtxCount, vtxSize);
  }
  if ((!g_fill2DSqueezed && !g_orthoHorPlus) || g_gxState.projType != GX_ORTHOGRAPHIC || vtxCount < 3 ||
      vtxCount > 1024) LIKELY {
    return {};
  }
  static const bool off = [] {
    const char* v = std::getenv("BASARA_FILL2D_EDGES");
    return v != nullptr && *v == '0';
  }();
  if (off) {
    return {};
  }
  // The textures the TEV stages read (one left bound and never read counts for nothing).
  u32 texW = 0;
  u32 texH = 0;
  bool usesTexture = false;
  bool efbCopy = false;
  for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages; ++i) {
    const auto& stage = g_gxState.tevStages[i];
    if (stage.texMapId >= GX_MAX_TEXMAP || !tev_stage_combiner_uses_texture(stage)) {
      continue;
    }
    if (const auto& tex = get_texture(stage.texMapId)) {
      usesTexture = true;
      texW = std::max(texW, tex.texObj.width());
      texH = std::max(texH, tex.texObj.height());
      const u32 f = tex.texObj.format();
      efbCopy = efbCopy || (f >= 0x10 && f <= 0x3F) || g_gxState.copyTextures.contains(tex.texObj.data);
    }
  }
  // Each new kind of draw that covers most of the width is logged once, 256 kinds at most (1.0.7-dev13:
  // the top bar of a stage intro stayed in the middle while the bottom one reached the edges). A Hor+
  // ortho is only looked at for that log.
  static absl::flat_hash_set<u64> s_logged;
  constexpr size_t kMaxLogged = 256;
  if (s_logged.size() >= kMaxLogged && g_orthoHorPlus) LIKELY {
    return {};
  }
  Ortho2DBounds bounds;
  if (!ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, bounds)) {
    return {};
  }
  const float minX = bounds.minX;
  const float maxX = bounds.maxX;
  const float minY = bounds.minY;
  const float maxY = bounds.maxY;
  const auto& raw = g_gxState.xfProjection;  // for the log's ortho size
  // A narrow draw (most of the HUD) keeps the squeeze wherever it is, so the pieces of a gauge or a
  // portrait frame stay together. A draw across most of the game's width maps its two ends through
  // fill2d_screen_x: bars, fades, panels, menu backgrounds and EFB copies (which hold the whole widened
  // picture: squeezed, a finishing blow's red tint shrank into the middle with seams) reach the screen's
  // edges, and a brush wipe's strips and black quads slide on past them. Widths in between blend the
  // two, and so do heights between 4% and 8% of the screen (a menu panel's white rules reached into the
  // black sides on dev10), so no draw jumps between two maps from one frame to the next. Not mapped: a
  // movie, known by its texture sizes alone (Mobiclip's 640x352 frame and 320x176 chroma planes): the
  // dev14/15 rule also took any draw with 3+ TEV stages that was not a known EFB copy, so a screen effect
  // in an ultimate or Basara mode switched between movie and layer whenever its copy texture was or was
  // not recognised (a suspect for that version's flicker). Nor a strip that decodes far outside the screen.
  const float width = maxX - minX;
  const float height = maxY - minY;
  const bool movie = (texW == 640 && texH == 352) || (texW == 320 && texH == 176);
  const auto ramp = [](float v, float lo, float hi) { return std::clamp((v - lo) / (hi - lo), 0.0f, 1.0f); };
  Fill2DMap map;
  if (!g_orthoHorPlus && !movie && width <= 4.5f) {
    // Also mapped, whatever its width: a screen-high draw (a brush wipe's 64x256 strips: squeezed while the
    // black quads beside them were mapped, they tore at the sides), and one half of a band or bar across the
    // screen: a piece from the game's side (|x| 0.97 to 1.05) to its very middle (within 0.002). The save screen's
    // quarters and the help bar under the menus and the character select are drawn as halves and stopped at
    // the game's edges (an OPPO A54 on 1.0.7-dev18.2). Its ends go through fill2d_screen_x, so the middle end
    // stays put and the half reaches the screen's edge. dev18.3 took any piece at the side, which pulled the
    // loading screen's sliding pieces apart from the black quads that mask them (strips at both sides) and a
    // minimap tile away from its markers. A piece sliding past the middle is not a half: one the HUD slides in
    // from the left passed within 0.006..0.045 of it and jumped between stretched and squeezed (a Poco on
    // dev18.4, with 0.03..0.06); the game puts the halves' inner ends on the middle exactly.
    const float outer = std::max(-minX, maxX);
    const float inner = -minX > maxX ? std::fabs(maxX) : std::fabs(minX);
    const float side = ramp(outer, 0.97f, 0.99f) * (1.0f - ramp(outer, 1.05f, 1.1f)) *
                       (1.0f - ramp(inner, 0.002f, 0.004f)) * ramp(height, 0.04f, 0.08f);
    const float wide =
        std::max({ramp(width, 1.0f, 1.7f) * ramp(height, 0.04f, 0.08f), ramp(height, 1.5f, 1.9f), side});
    if (wide > 0.0f) {
      // An end past the game's side is taken at the side: the game's x = +-1 lands on the screen's edge, so what
      // the game keeps past its side stays out of view. Mapped through its own far end, a long piece reaching past
      // the side (the main menu's diagonal rods and bands, the title's strokes) pulled its hidden part into view
      // (a Poco on 1.0.7-dev18.5, against the same screens in 16:9). A draw wholly past one side keeps its ends.
      const float s = g_fill2DSqueeze;
      const float l = std::max(minX, -1.0f);
      const float r = std::min(maxX, 1.0f);
      const bool inView = r - l > 1e-3f;
      const float x0 = inView ? l : minX;
      const float x1 = inView ? r : maxX;
      const float left = fill2d_screen_x(x0, s);
      const float right = fill2d_screen_x(x1, s);
      const float endsScale = x1 - x0 > 1e-4f ? (right - left) / (x1 - x0) : s;
      const float endsOffset = left - endsScale * x0;
      map.scale = s + (endsScale - s) * wide;
      map.offset = endsOffset * wide;
      map.on = std::fabs(map.scale - s) > 1e-5f || std::fabs(map.offset) > 1e-5f;
    }
  }
  // A squeezed draw reaching into the game's edge band (|x| past fill2d_edge, 0.95) is cut at the band. Squeezed,
  // the game's offscreen strip |x| 1..1.17 is the wide screen's visible side, so a piece the game parks or slides
  // there showed where the Wii never drew it (brush remnants after a cutscene change); and the band itself, which
  // the wide layers fold onto the screen's edge, left a squeezed piece standing in the black beside them (the
  // loading screen's picture edge, a strip 114 px in on an OPPO A54 and a Poco). The player chose to cut it
  // (1.0.7-dev18.8). The HUD sits inside 0.92; a movie is never cut.
  map.clip = !map.on && !g_orthoHorPlus && !movie && (minX < -fill2d_edge() || maxX > fill2d_edge());
  map.layer = !g_orthoHorPlus;
  // Logged: a draw across most of the width, and one near the game's side (dev18.3: the pieces of a band).
  if (s_logged.size() < kMaxLogged && (width >= 1.8f || std::max(-minX, maxX) >= 0.9f) && height >= 0.04f) UNLIKELY {
    const auto bucket = [](float v) { return static_cast<u64>(static_cast<s64>(std::lround(v * 20.0f)) & 0xFF); };
    const u64 key = static_cast<u64>(g_orthoHorPlus ? 2 : map.on ? 1 : 0) | u64{vtxCount} << 2 |
                    u64{std::min(texW, 1023u)} << 9 | u64{std::min(texH, 1023u)} << 19 | u64{usesTexture} << 29 |
                    u64{efbCopy} << 30 | bucket(minX) << 31 | bucket(maxX) << 39 | bucket(maxY - minY) << 47 |
                    u64{static_cast<u32>(g_gxState.blendMode) & 3u} << 55;
    if (s_logged.insert(key).second) {
      const auto& vp = g_gxState.renderViewport;
      Log.info("Fill 2D: {} {} vertices, texture {}x{} ({}{}), x {:.3f}..{:.3f}, y {:.3f}..{:.3f}, map x{:.3f}{:+.3f}, "
               "ortho {:.0f}x{:.0f}, viewport {:.0f},{:.0f} {:.0f}x{:.0f}, {} TEV stage(s), blend {}",
               g_orthoHorPlus ? "Hor+ ortho, not squeezed:" : map.on ? "mapped to the edges:" : "kept in the middle:",
               vtxCount, texW, texH, usesTexture ? "sampled" : "not sampled", efbCopy ? ", EFB copy" : "", minX, maxX,
               minY, maxY, map.on ? map.scale : g_fill2DSqueeze, map.on ? map.offset : 0.0f, 2.0f / std::fabs(raw[0]),
               2.0f / std::fabs(raw[2]), vp.left, vp.top, vp.width, vp.height,
               static_cast<u32>(g_gxState.numTevStages), static_cast<u32>(g_gxState.blendMode));
    }
  }
  return map;
}

// Draws one draw with its own horizontal map (fill2d_screen_layer), then puts the 16:9 squeeze (or the Hor+
// widening) back. Both changes make the next draw build its uniforms again, which also keeps it out of a merge.
// A perspective map's offset is a clip-space x of offset * w, and w = -z, so it goes into the z column:
// x' = scale * (raw0 x + raw1 z) + offset * (-z).
struct Fill2DStretch {
  bool on;
  bool perspective = false;
  bool clipped = false;
  float scale = 0.0f;
  float offset = 0.0f;
  gfx::ClipRect scissor{};
  explicit Fill2DStretch(const Fill2DMap& map) noexcept : on(map.on), perspective(map.perspective) {
    // The game's own scissor follows a 2D draw's map when the game narrowed it: it was sized for the game's
    // picture, so on a squeezed draw it let through what the game cut away (the loading screen's picture
    // showed a strip at its left, an OPPO A54 on 1.0.7-dev18.2). A squeezed draw past the game's side is
    // also cut at the squeezed picture's edges (map.clip).
    const auto& vp = g_gxState.renderViewport;
    const auto& game = g_gxState.renderScissor;
    const bool narrow = map.layer && vp.width > 0.0f &&
                        (static_cast<float>(game.x) > vp.left + 2.0f ||
                         static_cast<float>(game.x + game.width) < vp.left + vp.width - 2.0f);
    if (map.clip || narrow) UNLIKELY {
      const float sc = map.on ? map.scale : g_fill2DSqueeze;
      const float of = map.on ? map.offset : 0.0f;
      const auto px = [&](float x) {
        const float ndc = (x - vp.left) / vp.width * 2.0f - 1.0f;
        return vp.left + ((sc * ndc + of) + 1.0f) * 0.5f * vp.width;
      };
      scissor = game;
      float left = px(static_cast<float>(game.x));
      float right = px(static_cast<float>(game.x + game.width));
      if (map.clip) {
        const float e = g_fill2DSqueeze * fill2d_edge();
        left = std::max(left, vp.left + vp.width * (1.0f - e) * 0.5f);
        right = std::min(right, vp.left + vp.width * (1.0f + e) * 0.5f);
      }
      gfx::ClipRect cut = scissor;
      cut.x = static_cast<int32_t>(std::floor(left));
      cut.width = std::max(0, static_cast<int32_t>(std::ceil(right)) - cut.x);
      set_render_scissor(cut);
      clipped = true;
      static std::atomic<int> s_logged{0};
      if (narrow && s_logged.load(std::memory_order_relaxed) < 16) UNLIKELY {
        s_logged.fetch_add(1, std::memory_order_relaxed);
        Log.info("Fill 2D: the game's scissor x {}..{} (viewport {:.0f}..{:.0f}) follows the draw's map x{:.3f}{:+.3f}: "
                 "{}..{}",
                 game.x, game.x + game.width, vp.left, vp.left + vp.width, sc, of, cut.x, cut.x + cut.width);
      }
    }
    if (on) UNLIKELY {
      const int col = perspective ? 2 : 3;
      scale = g_gxState.proj.m0[0];
      offset = g_gxState.proj.m0[col];
      g_gxState.proj.m0[0] = g_gxState.xfProjection[0] * map.scale;
      g_gxState.proj.m0[col] = perspective ? g_gxState.xfProjection[1] * map.scale - map.offset
                                           : g_gxState.xfProjection[1] * map.scale + map.offset;
      g_gxState.stateDirty = true;
    }
  }
  ~Fill2DStretch() {
    if (clipped) UNLIKELY {
      set_render_scissor(scissor);
    }
    if (on) UNLIKELY {
      g_gxState.proj.m0[0] = scale;
      g_gxState.proj.m0[perspective ? 2 : 3] = offset;
      g_gxState.stateDirty = true;
    }
  }
  Fill2DStretch(const Fill2DStretch&) = delete;
  Fill2DStretch& operator=(const Fill2DStretch&) = delete;
};

bool submit_raw_draw(GXPrimitive prim, GXVtxFmt fmt, const uint8_t* vertices, uint16_t vtxCount,
                     uint32_t vertexBytes) {
  ZoneScoped;
  ProcessTimer timer;
  // Collect diagnostic draw counts only while profiling. In normal gameplay this
  // is executed thousands of times per frame; avoid an unconditional atomic RMW
  // on the ARM game thread when nobody reads the counter.
  if (StatTiming()) {
    note_stat_draw();
  }
  if (vertices == nullptr || vtxCount == 0 || vertexBytes == 0) {
    return false;
  }
  // Consumes live decoded state on the calling thread. With the GX thread the packet goes into the
  // stream whole (write_raw_draw; BASARA_GX_RAW_STREAM=0 turns that off), or, when that refuses it,
  // the caller writes it a component at a time.
  if (thread::offload()) {
    static const bool rawStream = [] {
      const char* value = std::getenv("BASARA_GX_RAW_STREAM");
      const bool on = value == nullptr || value[0] != '0';
      Log.info("raw FIFO draws into the GX thread's stream whole: {}", on ? "on" : "off");
      return on;
    }();
    return rawStream && write_raw_draw(prim, fmt, vertices, vtxCount, vertexBytes);
  }

  if (__gx->dirtyState != 0) UNLIKELY {
    __GXSetDirtyState();
  }

  // Raw bridge draws consume live decoded GX state that is also maintained by the HLE producer.
  drain();

  u32 vtxSize;
  if (g_gxState.lastVtxFmt == fmt) LIKELY {
    vtxSize = g_gxState.lastVtxSize;
  } else UNLIKELY {
    vtxSize = calculate_last_vtx_size(fmt);
  }

  const u32 expectedVertexBytes = static_cast<u32>(vtxCount) * vtxSize;
  if (expectedVertexBytes == 0 || expectedVertexBytes != vertexBytes) {
    static uint32_t rawVertexSizeMismatchCount = 0;
    if (rawVertexSizeMismatchCount++ < 64) {
      Log.warn("raw draw vertex-size mismatch prim={} fmt={} count={} cached_stride={} expected={} supplied={}",
               static_cast<uint32_t>(prim), static_cast<uint32_t>(fmt), vtxCount, vtxSize,
               expectedVertexBytes, vertexBytes);
    }
    return false;
  }

  if (!has_complete_primitive(prim, own_view_count(fmt, vertices, vtxCount, vtxSize)) ||
      skip_effect_draw(vtxCount) || skip_additive_2d(fmt, vertices, vtxCount, vtxSize)) {
    return true;
  }
  log_view_draw(vtxCount);
  log_view_2d(fmt, vertices, vtxCount, vtxSize);
  const Fill2DMap fill2DMap = fill2d_screen_layer(prim, fmt, vertices, vtxCount, vtxSize);
  hud_watch_draw(fmt, vertices, vtxCount, vtxSize, fill2DMap);
  const Fill2DStretch fill2DStretch{fill2DMap};

  // This entry point bypasses process(), so it owns the renderer lock itself.
  std::unique_lock gpuLock(aurora::renderer_gpu_mutex());
  soft_edge_before_draw();
  const CachedPipelineState* state = &resolve_pipeline_state(prim, fmt);
  if (state->unsupported) UNLIKELY {
    note_unsupported_draw(prim, vtxCount);
    return true;
  }
  if (!admit_draw(*state, prim, vtxCount, vertexBytes)) {
    gpuLock.unlock();
    gfx::split_staging_batch();
    gpuLock.lock();
    state = &resolve_pipeline_state(prim, fmt);  // the batch split may have begun another pass
    if (!admit_draw(*state, prim, vtxCount, vertexBytes))
      throw gfx::StagingCapacityError("Raw draw does not fit after capacity submission");
  }
  const gfx::Range vertRange = push_draw_vertices(*state, vertices, vtxCount, vertexBytes);
  const bool interpolationIdentityActive = frame_interpolation_identity_needed();
  const PnMtxUsage matrixUsage = interpolationIdentityActive
                                     ? pn_mtx_usage(vertices, vtxCount, vtxSize)
                                     : PnMtxUsage{};
  handle_draw_unmerged(*state, prim, fmt, vtxCount, vertRange,
                       matrixUsage.mask, matrixUsage.topologySignature,
                       interpolationIdentityActive ? draw_geometry_signature(fmt, vertices, vtxCount, vtxSize) : 0,
                       interpolationIdentityActive);
  return true;
}

// Settings > Performance > Reduce Effects (Experimental): drop additive, no-depth-write 3D draws
// (glows, sparks, ultimate flashes). 2D/HUD draws (orthographic) are kept.
static std::atomic<bool> g_reduceEffects{false};
static std::atomic<u64> g_fxSkippedTotal{0};

// Logged while on, for tracing tester reports: each new kind of skipped draw once (up to 64), then
// every 5 s a summary of how many draws/vertices were dropped.
static void note_effect_skip(u16 vtxCount) noexcept {
  static u64 windowDraws = 0;
  static u64 windowVerts = 0;
  static std::chrono::steady_clock::time_point windowStart = std::chrono::steady_clock::now();
  static absl::flat_hash_set<u32> kinds;
  ++windowDraws;
  windowVerts += vtxCount;
  const u64 total = g_fxSkippedTotal.fetch_add(1, std::memory_order_relaxed) + 1;
  if (kinds.size() < 64) {
    const u32 kind = static_cast<u32>(g_gxState.blendFacSrc) | static_cast<u32>(g_gxState.numTevStages) << 4 |
                     static_cast<u32>(g_gxState.depthCompare) << 9 | static_cast<u32>(g_gxState.depthFunc) << 10 |
                     static_cast<u32>(g_gxState.colorUpdate) << 13 | static_cast<u32>(g_gxState.alphaUpdate) << 14;
    if (kinds.insert(kind).second) {
      Log.info("Reduce Effects: skipping new draw kind src={} tev={} zcmp={} zfunc={} color={} alpha={} vtx={}",
               static_cast<u32>(g_gxState.blendFacSrc), static_cast<u32>(g_gxState.numTevStages),
               g_gxState.depthCompare, static_cast<u32>(g_gxState.depthFunc), g_gxState.colorUpdate,
               g_gxState.alphaUpdate, vtxCount);
    }
  }
  if ((windowDraws & 63) == 1) {
    const auto now = std::chrono::steady_clock::now();
    const double secs = std::chrono::duration<double>(now - windowStart).count();
    if (secs >= 5.0) {
      Log.info("Reduce Effects: skipped {} draws ({} vertices) in {:.1f}s, {} total", windowDraws, windowVerts, secs,
               total);
      windowDraws = 0;
      windowVerts = 0;
      windowStart = now;
    }
  }
}

// Reduce Effects: the 3D glows that add light (sparks, a character's aura, glints in the sky). On PowerVR some of them
// flicker orange or blue for a frame now and then (an OPPO A54, 1.0.7-dev21); skipping them there by default as well
// (dev22/dev23) was left for the player to choose: the app tells a PowerVR player that Reduce Effects removes it.
static bool skip_effect_draw(u16 vtxCount) noexcept {
  if (!g_reduceEffects.load(std::memory_order_relaxed)) LIKELY {
    return false;
  }
  if (g_gxState.blendMode != GX_BM_BLEND || g_gxState.blendFacDst != GX_BL_ONE || g_gxState.depthUpdate ||
      g_gxState.projType == GX_ORTHOGRAPHIC) {
    return false;
  }
  note_effect_skip(vtxCount);
  return true;
}

// The kind of a blended 2D draw: 1 samples an EFB copy, 2 adds light (dst factor one), 4 multiplies by a
// colour factor, 8 the rest (alpha); 0 when the draw isn't orthographic and blended.
static u32 blended_2d_class() noexcept {
  if (g_gxState.projType != GX_ORTHOGRAPHIC || g_gxState.blendMode != GX_BM_BLEND) {
    return 0;
  }
  bool copy = false;
  for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages; ++i) {
    const GXTexMapID id = g_gxState.tevStages[i].texMapId;
    if (id < GX_MAX_TEXMAP) {
      if (const auto& tex = get_texture(id)) {
        // An EFB copy whatever its format (a bloom copied as RGBA8 too): the copy textures are keyed by
        // the destination the game copied to, which is what the texture object points at.
        const u32 f = tex.texObj.format();
        copy = copy || (f >= 0x10 && f <= 0x3F) || g_gxState.copyTextures.contains(tex.texObj.data);
      }
    }
  }
  const auto isColor = [](GXBlendFactor f) { return f == GX_BL_SRCCLR || f == GX_BL_INVSRCCLR; };
  return copy                                                                ? 1u
         : g_gxState.blendFacDst == GX_BL_ONE                                ? 2u
         : isColor(g_gxState.blendFacSrc) || isColor(g_gxState.blendFacDst) ? 4u
                                                                             : 8u;
}

// PowerVR (webgpu::g_skipAdditive2D): the 2D glows that add light flash yellow there in an ultimate or Basara mode,
// so they are not drawn, but the HUD's. Those sample the game's own pictures of its gauge (format GX_TF_RGBA8 |
// _GX_TF_PC, 70), and an OPPO A54 drew them without a flash with every other glow skipped (1.0.7-dev20, a keep list
// of "_70"): the full Sengoku Boost ring stays and the flicker is gone. A big one from those pictures is a burst, not
// the gauge, and flashed orange or blue there (up to 3 x 4.5 the screen): only one at most 1.2 wide and high (the
// gauge's own, at most about 1.05 x 0.85) is drawn. Skipping by height (1.0.7-dev18.x) kept
// overlays 75-90% of the screen high that flickered, and lost the ring at 0.25 high; BASARA_GLOW_SKIP_HEIGHT=h still
// skips by height instead. BASARA_GLOW_KEEP keeps more by Dolphin texture name (tex1_..., comma-separated). Each
// kind drawn or skipped is logged once, 64 at most.
static bool skip_additive_2d(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept {
  if (!webgpu::g_skipAdditive2D) LIKELY {
    return false;
  }
  if (!(g_gxState.projType == GX_ORTHOGRAPHIC && g_gxState.blendMode == GX_BM_BLEND &&
        g_gxState.blendFacDst == GX_BL_ONE && blended_2d_class() == 2u)) {
    return false;
  }
  static const float byHeight = [] {
    const char* v = std::getenv("BASARA_GLOW_SKIP_HEIGHT");
    const float f = v != nullptr ? static_cast<float>(std::atof(v)) : 0.0f;
    return f > 0.0f && f <= 2.5f ? f : 0.0f;
  }();
  static const std::vector<std::string> keep = [] {
    std::vector<std::string> out;
    if (const char* v = std::getenv("BASARA_GLOW_KEEP")) {
      std::string_view rest{v};
      while (!rest.empty()) {
        const size_t comma = rest.find(',');
        const std::string_view item = rest.substr(0, comma);
        if (!item.empty()) out.emplace_back(item);
        rest = comma == std::string_view::npos ? std::string_view{} : rest.substr(comma + 1);
      }
    }
    return out;
  }();
  // The first texture a stage samples.
  const GXTexObj_* obj = nullptr;
  for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages; ++i) {
    const auto& stage = g_gxState.tevStages[i];
    if (stage.texMapId >= GX_MAX_TEXMAP || !tev_stage_combiner_uses_texture(stage)) continue;
    if (const auto& tex = get_texture(stage.texMapId)) {
      obj = &tex.texObj;
      break;
    }
  }
  const u32 format = obj != nullptr ? obj->format() : ~0u;
  bool skip;
  if (byHeight > 0.0f) {
    Ortho2DBounds b;
    skip = !ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b) || b.maxY - b.minY >= byHeight;
  } else if (format == ~0u || (format & _GX_TF_PC) == 0) {
    skip = true;
  } else {
    Ortho2DBounds b;
    skip = !ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b) || b.maxX - b.minX > 1.2f || b.maxY - b.minY > 1.2f;
  }
  if (skip && obj != nullptr && !keep.empty()) {
    const std::string name = gfx::texture_replacement::build_texture_replacement_name(*obj);
    for (const auto& k : keep) {
      if (name.find(k) != std::string::npos) {
        skip = false;
        break;
      }
    }
  }
  static absl::flat_hash_set<u64> s_logged;
  if (s_logged.size() < 64) UNLIKELY {
    const u64 key = u64{skip} | u64{format & 0xFFu} << 1 | u64{obj != nullptr ? obj->width() & 0x7FFu : 0u} << 9 |
                    u64{obj != nullptr ? obj->height() & 0x7FFu : 0u} << 20 | u64{vtxCount} << 31;
    if (s_logged.insert(key).second) {
      Ortho2DBounds b;
      ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b);
      Log.info("PowerVR additive 2D {}: format {}, {}x{}, {} vertices, x {:.3f}..{:.3f}, y {:.3f}..{:.3f}",
               skip ? "skipped" : "drawn", format == ~0u ? -1 : static_cast<int>(format),
               obj != nullptr ? obj->width() : 0u, obj != nullptr ? obj->height() : 0u, vtxCount, b.minX, b.maxX, b.minY,
               b.maxY);
    }
  }
  return skip;
}

// Debug aids for the OPPO A54's ultimate flicker (PowerVR GE8320), off unless set in env.txt.
// AURORA_DBG_DRAWKINDS=1 logs each new kind of draw once (projection, blend, depth, TEV and indirect
// stages, the first textures' formats) with the seconds since start, and every 2 s how many draws used
// indirect stages or were blended 2D. AURORA_DBG_SKIP_INDTEX=1 drops the draws with indirect stages,
// AURORA_DBG_SKIP_ORTHO_BLEND=1 the blended 2D ones (the HUD goes too), AURORA_DBG_SKIP_BLENDMODES=3
// (a list of GX blend modes: 2 logic, 3 subtract) the draws in those modes: whichever ends the flicker
// names the effect.
// BASARA_LOG_VIEWS=<seconds>: every so often one frame's draws, a line for each run with the same viewport, scissor
// and projection, and its EFB copies between them (what a split screen draws where). Decoding thread only.
static int log_views_seconds() noexcept {
  static const int s_seconds = [] {
    const char* v = std::getenv("BASARA_LOG_VIEWS");
    return v != nullptr ? std::max(std::atoi(v), 1) : 0;
  }();
  return s_seconds;
}
static bool s_viewsNow = false;  // this frame is written
// Never inlined: profile of 18 December (own_view_after_viewport).
[[gnu::noinline]] static void log_view_draw(u16 vtxCount) noexcept {
  if (!s_viewsNow) LIKELY {
    return;
  }
  struct Run {
    std::array<float, 10> f;
    std::array<int, 7> i;
    bool operator==(const Run&) const = default;
  };
  static Run s_run{};
  static u32 s_draws = 0, s_vertices = 0;
  const auto& vp = g_gxState.logicalViewport;
  const auto& sc = g_gxState.logicalScissor;
  const auto& raw = g_gxState.xfProjection;
  const Run run{{vp.left, vp.top, vp.width, vp.height, raw[0], raw[1], raw[2], raw[3], raw[4], raw[5]},
                {sc.x, sc.y, sc.width, sc.height, static_cast<int>(g_gxState.projType), g_gxState.scissorOffsetX,
                 g_gxState.scissorOffsetY}};
  if (vtxCount == 0 || !(run == s_run)) {
    if (s_draws != 0) {
      const auto& f = s_run.f;
      const auto& i = s_run.i;
      std::fprintf(stderr, "[views] %s vp %.0f,%.0f %.0fx%.0f sc %d,%d %dx%d off %d,%d proj %.4f %.4f %.4f %.4f %.4f %.4f: "
                   "%u draws %u vertices\n", i[4] == GX_ORTHOGRAPHIC ? "2D" : "3D", f[0], f[1], f[2], f[3], i[0], i[1],
                   i[2], i[3], i[5], i[6], f[4], f[5], f[6], f[7], f[8], f[9], s_draws, s_vertices);
    }
    s_run = run;
    s_draws = s_vertices = 0;
  }
  if (vtxCount != 0) {
    ++s_draws;
    s_vertices += vtxCount;
  }
}
void log_view_copy(bool display, const gfx::ClipRect& src, u32 width, u32 height, u32 format, bool clear) noexcept {
  const int seconds = log_views_seconds();
  if (seconds == 0) LIKELY {
    return;
  }
  if (s_viewsNow) {
    log_view_draw(0);
    std::fprintf(stderr, "[views] copy %s %d,%d %dx%d -> %ux%u format %u%s\n", display ? "to the screen" : "texture", src.x,
                 src.y, src.width, src.height, width, height, format, clear ? ", clears" : "");
  }
  if (display) {
    static auto s_last = std::chrono::steady_clock::now();
    const auto now = std::chrono::steady_clock::now();
    s_viewsNow = now - s_last >= std::chrono::seconds(seconds);
    if (s_viewsNow) {
      s_last = now;
      std::fprintf(stderr, "[views] ---- frame, target %ux%u\n", gfx::get_render_target_size().x, gfx::get_render_target_size().y);
    }
  }
}

// And each 2D draw of that frame: its box on the game's 640x448 screen, its first texture, colour and blend.
// Never inlined: profile of 18 December (own_view_after_viewport).
[[gnu::noinline]] static void log_view_2d(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept {
  if (!s_viewsNow || g_gxState.projType != GX_ORTHOGRAPHIC) LIKELY {
    return;
  }
  Ortho2DBounds b;
  if (!ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b)) {
    return;
  }
  const auto& vp = g_gxState.logicalViewport;
  u32 w = 0, h = 0, f = 0, data = 0;
  for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages && w == 0; ++i) {
    const auto& stage = g_gxState.tevStages[i];
    if (stage.texMapId >= GX_MAX_TEXMAP || !tev_stage_combiner_uses_texture(stage)) {
      continue;
    }
    if (const auto& tex = get_texture(stage.texMapId)) {
      w = tex.texObj.width();
      h = tex.texObj.height();
      f = static_cast<u32>(tex.texObj.format());
      data = static_cast<u32>(reinterpret_cast<uintptr_t>(tex.texObj.data));
    }
  }
  std::fprintf(stderr, "[views]   box %.1f,%.1f..%.1f,%.1f tex %ux%u f%u %08x blend %u %u vertices\n",
               vp.left + (b.minX + 1.0f) * 0.5f * vp.width, vp.top + (1.0f - b.maxY) * 0.5f * vp.height,
               vp.left + (b.maxX + 1.0f) * 0.5f * vp.width, vp.top + (1.0f - b.minY) * 0.5f * vp.height, w, h, f, data,
               static_cast<u32>(g_gxState.blendMode), vtxCount);
}

// Own view: a draw into the other player's half, or the line between the halves (a bar across the whole width, 2
// lines high, in the middle).
static bool own_view_skips(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept {
  if (g_ownView < 0) LIKELY {
    return false;
  }
  if (own_view_of_viewport() == ViewHalf::Other) {
    return true;
  }
  if (g_gxState.projType != GX_ORTHOGRAPHIC || vtxCount != 4) {
    return false;
  }
  Ortho2DBounds b;
  return ortho_2d_bounds(fmt, vertices, vtxCount, vtxSize, b) && b.minX <= -0.99f && b.maxX >= 0.99f &&
         b.maxY - b.minY < 0.02f && std::fabs(b.maxY + b.minY) < 0.01f;
}
// The draw's vertices, 0 when own view leaves it out: in the count, not as one more test in the caller (profile of
// 18 December, own_view_after_viewport).
[[gnu::noinline]] static u16 own_view_count(GXVtxFmt fmt, const u8* vertices, u16 vtxCount, u32 vtxSize) noexcept {
  return own_view_skips(fmt, vertices, vtxCount, vtxSize) ? 0 : vtxCount;
}
// At the display copy, between two frames.
void own_view_frame() noexcept {
  if (own_view_latch(g_ownViewWanted.load(std::memory_order_relaxed))) UNLIKELY {
    Log.info("Own view: {}", g_ownView < 0 ? "off, the whole split screen" : g_ownView == 0 ? "the upper half" : "the lower half");
    set_logical_viewport(g_gxState.logicalViewport);
    apply_xf_projection_again();
  }
}

static bool debug_skip_draw() noexcept {
  static const bool logKinds = std::getenv("AURORA_DBG_DRAWKINDS") != nullptr;
  static const bool skipInd = std::getenv("AURORA_DBG_SKIP_INDTEX") != nullptr;
  static const bool skipOrtho = std::getenv("AURORA_DBG_SKIP_ORTHO_BLEND") != nullptr;
  static const u32 skipModes = [] {
    u32 mask = 0;
    if (const char* v = std::getenv("AURORA_DBG_SKIP_BLENDMODES")) {
      for (; *v != '\0'; ++v) {
        if (*v >= '0' && *v <= '3') {
          mask |= 1u << (*v - '0');
        }
      }
    }
    return mask;
  }();
  // AURORA_DBG_SKIP_2D=copy,add,mul,alpha: only the blended 2D draws of those classes (copy: samples an EFB
  // copy, formats 0x10-0x3F; add: dst factor one; mul: a colour factor; alpha: the rest), each class's draws
  // counted every 2 s with AURORA_DBG_DRAWCOUNTS=1 (cheap, unlike AURORA_DBG_DRAWKINDS).
  static const u32 skip2d = [] {
    u32 mask = 0;
    if (const char* v = std::getenv("AURORA_DBG_SKIP_2D")) {
      const std::string_view s{v};
      mask |= s.find("copy") != std::string_view::npos ? 1u : 0u;
      mask |= s.find("add") != std::string_view::npos ? 2u : 0u;
      mask |= s.find("mul") != std::string_view::npos ? 4u : 0u;
      mask |= s.find("alpha") != std::string_view::npos ? 8u : 0u;
    }
    return mask;
  }();
  static const bool countClasses = std::getenv("AURORA_DBG_DRAWCOUNTS") != nullptr;
  // AURORA_DBG_SKIP_SUB=2d / 3d: only the subtract-mode draws in an orthographic / a perspective projection.
  static const u32 skipSub = [] {
    const char* v = std::getenv("AURORA_DBG_SKIP_SUB");
    if (v == nullptr) return 0u;
    const std::string_view s{v};
    return (s.find("2d") != std::string_view::npos ? 1u : 0u) | (s.find("3d") != std::string_view::npos ? 2u : 0u);
  }();
  if (!logKinds && !skipInd && !skipOrtho && skipModes == 0 && skip2d == 0 && !countClasses && skipSub == 0) LIKELY {
    return false;
  }
  if (skipSub != 0 && g_gxState.blendMode == GX_BM_SUBTRACT &&
      (skipSub & (g_gxState.projType == GX_ORTHOGRAPHIC ? 1u : 2u)) != 0) {
    return true;
  }
  const u32 drawClass = blended_2d_class();
  if (countClasses && !logKinds) {
    static const auto start = std::chrono::steady_clock::now();
    static double windowStart = 0.0;
    static u64 counts[4] = {};
    const double t = std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
    if (drawClass != 0) {
      ++counts[drawClass == 1 ? 0 : drawClass == 2 ? 1 : drawClass == 4 ? 2 : 3];
    }
    if (t - windowStart >= 2.0) {
      Log.info("dbg 2D blended at {:.0f}s: copy {}, add {}, mul {}, alpha {}", t, counts[0], counts[1], counts[2],
               counts[3]);
      counts[0] = counts[1] = counts[2] = counts[3] = 0;
      windowStart = t;
    }
  }
  if ((skip2d & drawClass) != 0) {
    return true;
  }
  u32 indStages = 0;
  for (u32 i = 0; i < g_gxState.numTevStages && i < MaxTevStages; ++i) {
    if (g_gxState.tevStages[i].indTexMtxId != GX_ITM_OFF) {
      ++indStages;
    }
  }
  const bool ortho = g_gxState.projType == GX_ORTHOGRAPHIC;
  const bool blended = g_gxState.blendMode != GX_BM_NONE;
  if (logKinds) {
    static const auto start = std::chrono::steady_clock::now();
    const double t = std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
    static u64 draws = 0, indDraws = 0, orthoBlendDraws = 0, logicDraws = 0, subtractDraws = 0;
    static double windowStart = 0.0;
    ++draws;
    indDraws += indStages != 0;
    orthoBlendDraws += ortho && blended;
    logicDraws += g_gxState.blendMode == GX_BM_LOGIC;
    subtractDraws += g_gxState.blendMode == GX_BM_SUBTRACT;
    if (t - windowStart >= 2.0) {
      Log.info("dbg draws: {} in {:.1f}s, {} with indirect stages, {} blended 2D, {} logic, {} subtract", draws,
               t - windowStart, indDraws, orthoBlendDraws, logicDraws, subtractDraws);
      draws = indDraws = orthoBlendDraws = logicDraws = subtractDraws = 0;
      windowStart = t;
    }
    u32 fmts[3] = {0xFF, 0xFF, 0xFF};
    for (u32 i = 0; i < 3 && i < g_gxState.numTevStages; ++i) {
      const GXTexMapID id = g_gxState.tevStages[i].texMapId;
      if (id < GX_MAX_TEXMAP) {
        if (const auto& tex = get_texture(id)) {
          fmts[i] = tex.texObj.format();
        }
      }
    }
    const u64 kind = static_cast<u64>(ortho) | static_cast<u64>(g_gxState.blendMode) << 1 |
                     static_cast<u64>(g_gxState.blendFacSrc) << 3 | static_cast<u64>(g_gxState.blendFacDst) << 6 |
                     static_cast<u64>(g_gxState.blendOp) << 9 | static_cast<u64>(g_gxState.depthCompare) << 13 |
                     static_cast<u64>(g_gxState.depthUpdate) << 14 | static_cast<u64>(g_gxState.colorUpdate) << 15 |
                     static_cast<u64>(g_gxState.alphaUpdate) << 16 | static_cast<u64>(g_gxState.numTevStages) << 17 |
                     static_cast<u64>(indStages) << 22 | static_cast<u64>(fmts[0] & 0xFF) << 26 |
                     static_cast<u64>(fmts[1] & 0xFF) << 34 | static_cast<u64>(fmts[2] & 0xFF) << 42;
    static absl::flat_hash_set<u64> seen;
    if (seen.size() < 4096 && seen.insert(kind).second) {
      Log.info("dbg new draw kind at {:.2f}s: {} blend {} src {} dst {} op {} z {}/{} color {} alpha {} tev {} "
               "ind {} tex {:#x} {:#x} {:#x}",
               t, ortho ? "2D" : "3D", static_cast<u32>(g_gxState.blendMode), static_cast<u32>(g_gxState.blendFacSrc),
               static_cast<u32>(g_gxState.blendFacDst), static_cast<u32>(g_gxState.blendOp), g_gxState.depthCompare,
               g_gxState.depthUpdate, g_gxState.colorUpdate, g_gxState.alphaUpdate,
               static_cast<u32>(g_gxState.numTevStages), indStages, fmts[0], fmts[1], fmts[2]);
    }
  }
  return (skipInd && indStages != 0) || (skipOrtho && ortho && blended) ||
         (skipModes & (1u << static_cast<u32>(g_gxState.blendMode))) != 0;
}

static bool handle_draw(u8 cmd, const u8* data, u32& pos, u32 size, bool bigEndian) {
  ZoneScoped;
  // Collect diagnostic draw counts only while profiling. In normal gameplay this
  // is executed thousands of times per frame; avoid an unconditional atomic RMW
  // on the ARM game thread when nobody reads the counter.
  if (StatTiming()) {
    note_stat_draw();
  }
  GXVtxFmt fmt = static_cast<GXVtxFmt>(cmd & CP_VAT_MASK);
  GXPrimitive prim = primitive_from_draw_cmd(cmd);

  if (pos + 2 > size) {
    return false;
  }
  u16 vtxCount = read_u16(data + pos, bigEndian);
  pos += 2;

  u32 vtxSize;
  if (g_gxState.lastVtxFmt == fmt) LIKELY {
    vtxSize = g_gxState.lastVtxSize;
  } else UNLIKELY {
    vtxSize = calculate_last_vtx_size(fmt);
  }

  if (fix_direct_nbt_stride(fmt, vtxCount, vtxSize, data, pos, size)) UNLIKELY {
    vtxSize = calculate_last_vtx_size(fmt);
  }
  u32 totalVtxBytes = vtxCount * vtxSize;
  if (pos + totalVtxBytes > size) UNLIKELY {
    handle_draw_overrun(cmd, vtxCount, vtxSize, totalVtxBytes, data, pos, size);
    return false;
  }


  if (!has_complete_primitive(prim, own_view_count(fmt, data + pos, vtxCount, vtxSize)) ||
      skip_effect_draw(vtxCount) || skip_additive_2d(fmt, data + pos, vtxCount, vtxSize) ||
      debug_skip_draw()) {
    pos += totalVtxBytes;
    return true;
  }
  log_view_draw(vtxCount);
  log_view_2d(fmt, data + pos, vtxCount, vtxSize);
  const Fill2DMap fill2DMap = fill2d_screen_layer(prim, fmt, data + pos, vtxCount, vtxSize);
  hud_watch_draw(fmt, data + pos, vtxCount, vtxSize, fill2DMap);
  const Fill2DStretch fill2DStretch{fill2DMap};

  // BASARA_LOG_VFMT=1: log each new vertex layout (desc + VAT + matrix slot) once, with the first
  // vertex's raw bytes, to triage broken model geometry.
  static const bool logVfmt = std::getenv("BASARA_LOG_VFMT") != nullptr;
  if (logVfmt) UNLIKELY {
    static absl::flat_hash_set<u64> seen;
    const auto& vf = g_gxState.vtxFmts[fmt];
    u64 sig = static_cast<u64>(fmt) | (static_cast<u64>(vtxSize) << 3);
    char desc[512];
    int n = 0;
    desc[0] = '\0';
    for (int i = GX_VA_PNMTXIDX; i <= GX_VA_TEX7 && n < 440; ++i) {
      const u32 t = g_gxState.vtxDesc[i];
      sig = sig * 1099511628211ull ^ t;
      if (t == GX_NONE) {
        continue;
      }
      if (i >= GX_VA_POS) {
        const auto& a = vf.attrs[i];
        sig = sig * 1099511628211ull ^ (static_cast<u32>(a.cnt) | static_cast<u32>(a.type) << 4 | a.frac << 8);
        n += std::snprintf(desc + n, sizeof(desc) - n, " a%d:t%uc%uy%uf%u", i, t, static_cast<u32>(a.cnt),
                           static_cast<u32>(a.type), static_cast<u32>(a.frac));
      } else {
        n += std::snprintf(desc + n, sizeof(desc) - n, " a%d:t%u", i, t);
      }
    }
    if (seen.size() < 400 && seen.insert(sig).second) {
      char hex[97];
      u32 h = 0;
      for (u32 i = 0; i < vtxSize && i < 48; ++i, h += 2) {
        std::snprintf(hex + h, sizeof(hex) - h, "%02x", data[pos + i]);
      }
      hex[h] = '\0';
      Log.warn("vfmt fmt={} prim={} n={} size={} curPn={}{} v0={}", static_cast<u32>(fmt), static_cast<u32>(prim),
               vtxCount, vtxSize, g_gxState.currentPnMtx, desc, hex);
    }
  }

  DrawData* mergeTarget = nullptr;
  // NSMBW debugging: BASARA_NO_MERGE turns draw merging off.
  static const int noMergeMode = [] {
    const char* v = std::getenv("BASARA_NO_MERGE");
    return v == nullptr ? 0 : std::atoi(v);
  }();
  // 1: never merge; 2: not while drawing into the EFB below line 456 (light textures, tile frames);
  // 3: only there.
  const bool scratch =
      noMergeMode >= 2 && g_gxState.xfViewport[4] - 340.0f + g_gxState.xfViewport[1] > 455.0f;
  const bool noMerge = noMergeMode == 1 || (noMergeMode == 2 && scratch) || (noMergeMode == 3 && !scratch);
  // Decide admission before allocating anything. The merged path needs only
  // vertices and indices; it must not resolve pipelines or upload arrays.
  // One resolve for the whole draw (merge check, admission, vertices, the draw itself).
  soft_edge_before_draw();
  const CachedPipelineState& pipelineState = resolve_pipeline_state(prim, fmt);
  if (pipelineState.unsupported) UNLIKELY {
    note_unsupported_draw(prim, vtxCount);
    pos += totalVtxBytes;
    return true;
  }
  // Try to merge with previous draw call
  if (!g_gxState.stateDirty && !noMerge) LIKELY {
    auto* lastDraw = gfx::get_last_draw_command<DrawData>();
    // Expanded lines/points have different vertex interpretation even with one instance.
    // Triangle-list output has no restart index; index 65535 is usable.
    // Overflow would address earlier vertices instead of the appended geometry.
    if (lastDraw != nullptr && prim != GX_LINES && prim != GX_LINESTRIP && prim != GX_POINTS &&
        !lastDraw->expandedPrimitive && lastDraw->instanceCount == 1 &&
        uint64_t(lastDraw->vtxCount) +
            vtxCount <= 65536u &&
        lastDraw->vtxStride == pipelineState.decoder.nativeStride) LIKELY {
      mergeTarget = lastDraw;
    }
  }
  if (MergeSuspectsOn()) {
    if (mergeTarget != nullptr && !g_mergeSuspects.empty()) {
      static absl::flat_hash_set<u32> logged;
      for (const u32 code : g_mergeSuspects) {
        if (logged.size() < 200 && logged.insert(code).second) {
          static const char* const kKinds[] = {"BP", "CP", "XF"};
          std::fprintf(stderr, "[mergesuspect] %s 0x%X changed without dirtying, then a draw merged\n",
                       kKinds[code >> 16], code & 0xFFFF);
        }
      }
    }
    g_mergeSuspects.clear();
  }
  if (!admit_draw(pipelineState, prim, vtxCount, totalVtxBytes, mergeTarget != nullptr)) throw gfx::StagingBatchFull{};
  const uint8_t* vertices = data + pos;
  gfx::Range vertRange = push_draw_vertices(pipelineState, vertices, vtxCount, totalVtxBytes);
  pos += totalVtxBytes;
  if (auto* lastDraw = mergeTarget) {
      const auto& indexTemplate = cached_index_template(prim, vtxCount);
      const auto indices = offset_index_template(indexTemplate, lastDraw->vtxCount);
      const u32 numIndices = indexTemplate.indexCount;
      const gfx::Range idxRange = gfx::push_indices(indices);
      CHECK(lastDraw->vertRange.offset + lastDraw->vertRange.size == vertRange.offset,
            "Non-consecutive vertex ranges ({} < {})", lastDraw->vertRange.offset + lastDraw->vertRange.size,
            vertRange.offset);
      CHECK(lastDraw->idxRange.offset + lastDraw->idxRange.size == idxRange.offset,
            "Non-consecutive index ranges ({} < {})", lastDraw->idxRange.offset + lastDraw->idxRange.size,
            idxRange.offset);
      lastDraw->vertRange.size += vertRange.size;
      lastDraw->idxRange.size += idxRange.size;
      lastDraw->vtxCount += vtxCount;
      lastDraw->indexCount += numIndices;
      ++gfx::g_mergedDrawCallCount;
      // This primitive now renders through the draw we merged into, so its palette slots belong to that draw's interpolation snapshot as well.
      if (s_lastDrawRecordedInterpolation) UNLIKELY {
        extend_interpolation_draw(pn_mtx_mask(vertices, vtxCount, vtxSize));
      }
      return true;
  }

  const bool interpolationIdentityActive = frame_interpolation_identity_needed();
  const PnMtxUsage matrixUsage = interpolationIdentityActive
                                     ? pn_mtx_usage(vertices, vtxCount, vtxSize)
                                     : PnMtxUsage{};
  handle_draw_unmerged(pipelineState, prim, fmt, vtxCount, vertRange,
                       matrixUsage.mask, matrixUsage.topologySignature,
                       interpolationIdentityActive ? draw_geometry_signature(fmt, vertices, vtxCount, vtxSize) : 0,
                       interpolationIdentityActive);
  return true;
}

static void handle_draw_unmerged(const CachedPipelineState& pipelineState, GXPrimitive prim, GXVtxFmt fmt,
                                 u16 vtxCount,
                                 gfx::Range vertRange, uint16_t usedPnMtxMask,
                                 HashType matrixTopologySignature,
                                 HashType geometrySignature, bool interpolationIdentityActive) {
  ZoneScoped;
  // GX_CULL_ALL rasterizes nothing on hardware - no color, no depth.
  if (g_gxState.cullMode == GX_CULL_ALL && prim != GX_LINES && prim != GX_LINESTRIP && prim != GX_POINTS)
      UNLIKELY {
    // Leave stateDirty alone: the next draw re-resolving its pipeline is the safe direction, and nothing about this draw reached the GPU.
    return;
  }
  // Callers hold the renderer GPU mutex for the whole drain (process() and submit_raw_draw); taking it again per draw only cost a recursive re-entry.
  const auto& indexTemplate = cached_index_template(prim, vtxCount, pipelineState.nativeList);
  const u32 numIndices = indexTemplate.indexCount;
  const gfx::Range idxRange = gfx::push_indices(ArrayRef<u16>{
      indexTemplate.indices.data(), indexTemplate.indices.size()});

  const auto& info = pipelineState.shaderInfo;
  const u32 nativeStride = pipelineState.decoder.nativeStride;

  // Build pipeline, bind groups, and push draw command. Decoded draws already read their arrays.
  BindGroupRanges ranges{};
  for (int i = GX_VA_POS; i <= GX_VA_TEX7 && nativeStride == 0; ++i) {
    if (g_gxState.vtxDesc[i] != GX_INDEX8 && g_gxState.vtxDesc[i] != GX_INDEX16) {
      continue;
    }
    auto& array = g_gxState.arrays[i];
    if (array.cachedRange.size > 0) {
      ranges.vaRanges[i - GX_VA_POS] = array.cachedRange;
    } else {
      const auto range = gfx::push_storage(static_cast<const uint8_t*>(array.data), array.size);
      ranges.vaRanges[i - GX_VA_POS] = range;
      array.cachedRange = range;
    }
  }

  resolve_sampled_textures(info);

  const auto bindGroups = build_bind_groups(info);

  const auto pipeline = pipelineState.ref;

  // Draw-identity hashing only feeds frame interpolation, and only for perspective draws: build_uniform reads the identity exclusively past its `!perspective || frame_interpolation_fps() == 0` early-out.
  FrameInterpolationDrawIdentity drawIdentity{};
  if (interpolationIdentityActive) UNLIKELY {
    const HashType drawShape = static_cast<HashType>(vtxCount) |
                               (static_cast<HashType>(underlying(prim)) << 16) |
                               (static_cast<HashType>(underlying(fmt)) << 24);
    const HashType pipelineDrawSignature = xxh3_hash(pipelineState.configHash, drawShape);
    const HashType textureSignature = xxh3_hash(bindGroups.textureBindGroup);
    const HashType materialAndTopology =
        xxh3_hash(matrixTopologySignature,
                  xxh3_hash(bindGroups.textureBindGroup, pipelineDrawSignature));
    drawIdentity = FrameInterpolationDrawIdentity{
        .combined = xxh3_hash(geometrySignature, materialAndTopology),
        .pipeline = pipelineDrawSignature,
        .texture = textureSignature,
        .matrixTopology = matrixTopologySignature,
    };
  }
  const auto uniformRanges =
      build_uniform(info, vertRange.offset, ranges, drawIdentity, interpolationIdentityActive,
                    usedPnMtxMask, fmt);
  s_lastDrawRecordedInterpolation = interpolationIdentityActive;

  uint32_t instanceCount = 1;
  if (prim == GX_LINES) {
    instanceCount = vtxCount / 2;
  } else if (prim == GX_LINESTRIP) {
    instanceCount = vtxCount - 1;
  } else if (prim == GX_POINTS) {
    instanceCount = vtxCount;
  }
  if (pipelineState.nativeList) {
    instanceCount = 1; // each vertex once through the line/point list, no instanced quads
  }
  gfx::push_draw_command(DrawData{
      .pipeline = pipeline,
      .vertRange = vertRange,
      .idxRange = idxRange,
      .uniformRange = uniformRanges.current,
      .interpolatedUniformRanges = uniformRanges.interpolated,
      .vtxCount = vtxCount,
      .indexCount = numIndices,
      .instanceCount = instanceCount,
      .expandedPrimitive = prim == GX_LINES || prim == GX_LINESTRIP || prim == GX_POINTS,
      .bindGroups = bindGroups,
      .dstAlpha = pipelineState.dstAlpha,
      .vtxStride = nativeStride,
  });
  g_gxState.stateDirty = false;
}

std::string read_string(const u8* data, u32& pos, u32 size, bool bigEndian) {
  CHECK(pos + 2 <= size, "Aurora string length read overrun");
  const u16 length = read_u16(data + pos, bigEndian);
  pos += 2;

  CHECK(pos + length <= size, "Aurora string read overrun");
  std::string str(reinterpret_cast<const char*>(data) + pos, length);
  pos += length;
  return str;
}

// The soft edges' two stream calls (gx.hpp SoftEdge): the floor's height as its bits, then the softness. Not a command of
// their own in process(): profile of 18 December (own_view_after_viewport).
void soft_edge_call(u8 call, u32 arg) noexcept {
  if (call == kSoftEdgeFloorCall) {
    g_softEdge.floor = std::bit_cast<f32>(arg);
    return;
  }
  g_softEdge.softness = arg;
  if (arg != 0) {
    g_softEdge.armed = true;
    gfx::count_soft_edge(gfx::SoftCount::Mark);
  }
  mark_pipeline_state_dirty();
}

bool handle_aurora(const u8* data, u32& pos, u32 size, bool bigEndian) {
  ZoneScoped;
  if (pos + 2 > size) {
    return false;
  }
  u16 subCmd = read_u16(data + pos, bigEndian);
  pos += 2;

  // Setting of vertex array bases.
  if (subCmd == GX_LOAD_AURORA_VIEWPORT_RENDER) {
    CHECK(pos + 24 <= size, "GX_LOAD_AURORA_VIEWPORT_RENDER read overrun");
    const f32 left = read_f32(data + pos, bigEndian);
    pos += 4;
    const f32 top = read_f32(data + pos, bigEndian);
    pos += 4;
    const f32 width = read_f32(data + pos, bigEndian);
    pos += 4;
    const f32 height = read_f32(data + pos, bigEndian);
    pos += 4;
    const f32 nearZ = read_f32(data + pos, bigEndian);
    pos += 4;
    const f32 farZ = read_f32(data + pos, bigEndian);
    pos += 4;
    set_render_viewport({
        .left = left,
        .top = top,
        .width = width,
        .height = height,
        .znear = nearZ,
        .zfar = farZ,
    });
  } else if (subCmd == GX_LOAD_AURORA_SCISSOR_RENDER) {
    CHECK(pos + 16 <= size, "GX_LOAD_AURORA_SCISSOR_RENDER read overrun");
    const int32_t left = static_cast<int32_t>(read_u32(data + pos, bigEndian));
    pos += 4;
    const int32_t top = static_cast<int32_t>(read_u32(data + pos, bigEndian));
    pos += 4;
    const int32_t width = static_cast<int32_t>(read_u32(data + pos, bigEndian));
    pos += 4;
    const int32_t height = static_cast<int32_t>(read_u32(data + pos, bigEndian));
    pos += 4;
    set_render_scissor({left, top, width, height});
  } else if (subCmd >= GX_LOAD_AURORA_ARRAYBASE && subCmd <= (GX_LOAD_AURORA_ARRAYBASE | 0x0f)) {
    CHECK(pos + 13 <= size, "GX_LOAD_AURORA_ARRAYBASE read overrun");
    u32 attrIdx = subCmd - GX_LOAD_AURORA_ARRAYBASE + GX_VA_POS;

    u64 arrayAddr = read_u64(data + pos, bigEndian);
    pos += 8;
    u32 arraySize = read_u32(data + pos, bigEndian);
    pos += 4;
    bool le = data[pos] == 1;
    pos += 1;

    auto& array = g_gxState.arrays[attrIdx];
    const auto newData = reinterpret_cast<void*>(arrayAddr);
    if (array.data != newData || array.size != arraySize || array.le != le) {
      array.data = newData;
      array.size = arraySize;
      array.le = le;
      // Only drop the cached upload when the backing array actually changes.
      array.cachedRange = {};
      mark_pipeline_state_dirty();
    }
  } else if (subCmd == GX_LOAD_AURORA_TEXOBJ) {
    CHECK(pos + 34 <= size, "GX_LOAD_AURORA_TEXOBJ read overrun");
    const auto texMapId = data[pos];
    pos += 1;
    CHECK(texMapId < MaxTextures, "invalid texture map id {}", texMapId);
    auto& slot = g_gxState.loadedTextures[texMapId];
    GXTexObj_ next = slot;
    next.data = reinterpret_cast<const void*>(read_u64(data + pos, bigEndian));
    pos += 8;
    next.mWidth = read_u32(data + pos, bigEndian);
    pos += 4;
    next.mHeight = read_u32(data + pos, bigEndian);
    pos += 4;
    next.mFormat = static_cast<GXTexFmt>(read_u32(data + pos, bigEndian));
    pos += 4;
    next.tlut = static_cast<GXTlut>(read_u32(data + pos, bigEndian));
    pos += 4;
    if (data[pos] != 0) {
      next.flags |= 1u;
    } else {
      next.flags &= ~1u;
    }
    pos += 1;
    next.texObjId = read_u32(data + pos, bigEndian);
    pos += 4;
    next.texDataVersion = read_u32(data + pos, bigEndian);
    pos += 4;
    next.set_no_cache(false); // Reset no-cache flag
    const bool changed = slot.data != next.data || slot.mWidth != next.mWidth || slot.mHeight != next.mHeight ||
                         slot.mFormat != next.mFormat || slot.tlut != next.tlut || slot.flags != next.flags ||
                         slot.texObjId != next.texObjId || slot.texDataVersion != next.texDataVersion;
    slot = next;
    if (changed) {
      g_gxState.stateDirty = true;
    }
  } else if (subCmd == GX_LOAD_AURORA_TLUT) {
    CHECK(pos + 23 <= size, "GX_LOAD_AURORA_TLUT read overrun");
    const auto idx = data[pos];
    pos += 1;
    CHECK(idx < MaxTluts, "invalid tlut slot {}", idx);
    auto& slot = g_gxState.loadedTluts[idx];
    slot.data = reinterpret_cast<const void*>(read_u64(data + pos, bigEndian));
    pos += 8;
    slot.format = static_cast<GXTlutFmt>(read_u32(data + pos, bigEndian));
    pos += 4;
    slot.numEntries = read_u16(data + pos, bigEndian);
    pos += 2;
    slot.tlutObjId = read_u32(data + pos, bigEndian);
    pos += 4;
    slot.tlutDataVersion = read_u32(data + pos, bigEndian);
    pos += 4;
    slot.set_no_cache(false); // Reset no-cache flag
    g_gxState.stateDirty = true;
  } else if (subCmd == GX_LOAD_AURORA_DESTROY_TEXOBJ) {
    CHECK(pos + 4 <= size, "GX_LOAD_AURORA_DESTROY_TEXOBJ read overrun");
    evict_texture_object(read_u32(data + pos, bigEndian));
    pos += 4;
  } else if (subCmd == GX_LOAD_AURORA_DESTROY_TLUT) {
    CHECK(pos + 4 <= size, "GX_LOAD_AURORA_DESTROY_TLUT read overrun");
    evict_tlut_object(read_u32(data + pos, bigEndian));
    pos += 4;
  } else if (subCmd == GX_LOAD_AURORA_DESTROY_COPY_TEX) {
    CHECK(pos + 8 <= size, "GX_LOAD_AURORA_DESTROY_COPY_TEX read overrun");
    evict_copy_texture(reinterpret_cast<const void*>(read_u64(data + pos, bigEndian)));
    pos += 8;
  } else if (subCmd == GX_LOAD_AURORA_INVALIDATE_TEX_ALL) {
    invalidate_static_texture_cache();
  } else if (subCmd == GX_LOAD_AURORA_DEBUG_GROUP_PUSH) {
    auto label = read_string(data, pos, size, bigEndian);
    gfx::push_debug_group(std::move(label));
  } else if (subCmd == GX_LOAD_AURORA_DEBUG_GROUP_POP) {
    aurora_pop_debug_group();
  } else if (subCmd == GX_LOAD_AURORA_DEBUG_MARKER_INSERT) {
    auto label = read_string(data, pos, size, bigEndian);
    gfx::insert_debug_marker(std::move(label));
  } else if (subCmd == GX_LOAD_AURORA_CALL) {
    CHECK(pos + 5 <= size, "GX_LOAD_AURORA_CALL read overrun");
    const u8 index = data[pos];
    pos += 1;
    const u32 arg = read_u32(data + pos, bigEndian);
    pos += 4;
    thread::run_stream_call(index, arg);
  } else if (subCmd == GX_LOAD_AURORA_TEX_COPY_SRC) {
    // What GXSetTexCopySrc's posted closure did, at the same stream point.
    CHECK(pos + 8 <= size, "GX_LOAD_AURORA_TEX_COPY_SRC read overrun");
    const u16 left = read_u16(data + pos, bigEndian);
    const u16 top = read_u16(data + pos + 2, bigEndian);
    const u16 wd = read_u16(data + pos + 4, bigEndian);
    const u16 ht = read_u16(data + pos + 6, bigEndian);
    pos += 8;
    g_gxState.texCopySrc = {left, top, wd, ht};
    g_gxState.texCopySrcRenderSpace = false;
  } else if (subCmd == GX_LOAD_AURORA_TEX_COPY_DST) {
    // What GXSetTexCopyDst's posted closure did, at the same stream point.
    CHECK(pos + 9 <= size, "GX_LOAD_AURORA_TEX_COPY_DST read overrun");
    const u16 wd = read_u16(data + pos, bigEndian);
    const u16 ht = read_u16(data + pos + 2, bigEndian);
    const auto fmt = static_cast<GXTexFmt>(read_u32(data + pos + 4, bigEndian));
    const bool mipmap = data[pos + 8] != 0;
    pos += 9;
    g_gxState.texCopyFmt = fmt;
    g_gxState.texCopyDstWidth = wd;
    g_gxState.texCopyDstHeight = ht;
    g_gxState.texCopyHalfScale = mipmap;
  } else if (subCmd == GX_LOAD_AURORA_SCISSOR_OFFSET) {
    // What GXSetScissorBoxOffset's posted closure did, at the same stream point.
    CHECK(pos + 8 <= size, "GX_LOAD_AURORA_SCISSOR_OFFSET read overrun");
    g_gxState.scissorOffsetX = static_cast<s32>(read_u32(data + pos, bigEndian));
    g_gxState.scissorOffsetY = static_cast<s32>(read_u32(data + pos + 4, bigEndian));
    pos += 8;
  }

  else {
    static u32 unknownAuroraLogCount = 0;
    if (unknownAuroraLogCount < 16) {
      Log.warn("Unknown Aurora subcommand: {:04X}; stopping FIFO decode", subCmd);
      ++unknownAuroraLogCount;
    }
    return false;
  }
  return true;
}

// ---- Save states (the runtime's hle/savestate.cpp) ----
// The logical GX state as one plain blob: every decoded register field of g_gxState that holds no
// host object, the GX API's register shadow (__gx) and the three register caches that let unchanged
// writes skip the decode. They are saved and put back together, so the decode carries on exactly as
// it would have in the saved session: the game keeps its own shadow of what it set and skips calls it
// thinks are redundant. Host objects (bound textures, vertex array pointers, copy textures) are not
// in it; the runtime binds textures again and the copies are dropped.
namespace savestate {
#define AURORA_SAVESTATE_GX_FIELDS(X)                                                                          \
  X(pnMtx) X(currentPnMtx) X(proj) X(projType) X(fog) X(cullMode) X(lineWidth) X(pointSize)                  \
  X(lineTexOffset) X(pointTexOffset) X(lineHalfAspect) X(blendMode) X(blendFacSrc) X(blendFacDst) X(blendOp) \
  X(depthFunc) X(clearColor) X(clearDepth) X(pixelFmt) X(zFmt) X(zCompLocBeforeTex) X(zTextureOp)           \
  X(zTextureFmt) X(zTextureBias) X(dstAlpha) X(alphaCompare) X(colorRegs) X(kcolors) X(colorChannelConfig)  \
  X(colorChannelState) X(lights) X(tevStages) X(viewportPolicy) X(logicalViewport) X(logicalScissor)        \
  X(xfViewport) X(xfProjection) X(texMtxs) X(ptTexMtxs) X(tcgs) X(texCoordScales) X(vtxDesc)                \
  X(sourceVtxDesc) X(vtxFmts) X(tevSwapTable) X(indStages) X(indTexMtxs) X(indTexMask) X(boundingBox)       \
  X(texCopySrc) X(dispCopySrc) X(texCopySrcRenderSpace) X(texCopyFmt) X(texCopyDstWidth)                    \
  X(texCopyDstHeight) X(texCopyHalfScale) X(dispCopyDstWidth) X(dispCopyDstHeight) X(dispCopyYScale)        \
  X(dispCopyGamma) X(copyFilterAa) X(copyFilterVf) X(copyFilterSamplePattern) X(copyFilterVFilter)          \
  X(copyClamp) X(dispCopyFrame2Field) X(fieldMask) X(fieldMode) X(revBits) X(fogRange) X(xfError)           \
  X(dualTex) X(zScale) X(zOffset) X(scissorOffsetX) X(scissorOffsetY) X(depthCompare) X(depthUpdate)       \
  X(colorUpdate) X(alphaUpdate) X(numChans) X(xfNumNormals) X(numIndStages) X(numTevStages) X(numTexGens)   \
  X(bpRegCache) X(xfRegCache) X(xfRegCacheValid)

struct Blob {
  u32 magic = 0x53475842; // "BXGS"
  u32 size = sizeof(Blob);
#define AURORA_SAVESTATE_FIELD(f) decltype(GXState::f) f;
  AURORA_SAVESTATE_GX_FIELDS(AURORA_SAVESTATE_FIELD)
#undef AURORA_SAVESTATE_FIELD
  __GXData_struct gxData;
  std::array<u32, 0x100> cpCache;
  std::array<bool, 0x100> cpCacheValid;
};
// The math types (Vec4, Mat3x4...) declare their own copy assignment, a memcpy of their floats, so
// the blob is not formally trivially copyable; its bytes are still all it is.
static_assert(std::is_trivially_copyable_v<__GXData_struct>, "gxData");
static_assert(std::is_standard_layout_v<Blob>, "the save-state blob is copied as bytes");

bool capture(void* out, size_t size) noexcept {
  if (out == nullptr || size != sizeof(Blob)) return false;
  AURORA_GX_SYNC(Other);
  auto* blob = new (out) Blob{};
#define AURORA_SAVESTATE_CAPTURE(f) blob->f = g_gxState.f;
  AURORA_SAVESTATE_GX_FIELDS(AURORA_SAVESTATE_CAPTURE)
#undef AURORA_SAVESTATE_CAPTURE
  blob->gxData = *__gx;
  blob->cpCache = s_cpRegisterCache;
  blob->cpCacheValid = s_cpRegisterCacheValid;
  return true;
}

bool restore(const void* data, size_t size) noexcept {
  if (data == nullptr || size != sizeof(Blob)) return false;
  Blob blob;
  std::memcpy(static_cast<void*>(&blob), data, sizeof(Blob));
  if (blob.magic != 0x53475842 || blob.size != sizeof(Blob)) return false;
  AURORA_GX_SYNC(Other);
#define AURORA_SAVESTATE_RESTORE(f) g_gxState.f = blob.f;
  AURORA_SAVESTATE_GX_FIELDS(AURORA_SAVESTATE_RESTORE)
#undef AURORA_SAVESTATE_RESTORE
  *__gx = blob.gxData;
  s_cpRegisterCache = blob.cpCache;
  s_cpRegisterCacheValid = blob.cpCacheValid;
  // The renderer's viewport and scissor follow the restored logical ones (the render size may differ
  // from the saved session's): a value that can never match makes the viewport go out again.
  g_gxState.renderViewport = gfx::Viewport{-1.f, -1.f, -1.f, -1.f, -1.f, -1.f};
  set_logical_viewport(blob.logicalViewport);
  set_logical_scissor(blob.logicalScissor);
  g_gxState.preparedLightsDirty = true;
  g_gxState.stateDirty = true;
  g_gxState.pipelineStateGeneration = next_gx_state_epoch();
  g_gxState.clearVtxSizeCache();
  // GPU-only copies of the old session's frames mean nothing in the loaded one; the texture caches
  // prove their entries again from guest bytes.
  clear_copy_texture_cache();
  invalidate_static_texture_cache();
  mark_frame_interpolation_replay_unsafe();
  return true;
}
} // namespace savestate

// ---- Screen pictures drawn between the game's own draws (aurora_gx_draw_pictures, dolphin/gx/GXAurora.cpp) ----
// The decoded state is put aside before them and put back after them, in stream order, so the game's next draw finds
// what it set. Nothing here waits for the GX thread. Texture slot 0's binding is left to the resolver, whose memo knows
// it by identity.
namespace pictures {
struct Saved {
#define AURORA_PICTURES_FIELD(f) decltype(GXState::f) f;
  AURORA_SAVESTATE_GX_FIELDS(AURORA_PICTURES_FIELD)
#undef AURORA_PICTURES_FIELD
  GXTexObj_ texture0;
  std::array<u32, 0x100> cpCache;
  std::array<bool, 0x100> cpCacheValid;
  bool squeezed, orthoHorPlus, perspHorPlus;
  float squeeze, perspWiden;
};
static std::unique_ptr<Saved> s_saved;
static bool s_open = false;

void begin() {
  if (!s_saved) s_saved = std::make_unique<Saved>();
  Saved& v = *s_saved;
#define AURORA_PICTURES_SAVE(f) v.f = g_gxState.f;
  AURORA_SAVESTATE_GX_FIELDS(AURORA_PICTURES_SAVE)
#undef AURORA_PICTURES_SAVE
  v.texture0 = g_gxState.loadedTextures[0];
  v.cpCache = s_cpRegisterCache;
  v.cpCacheValid = s_cpRegisterCacheValid;
  v.squeezed = g_fill2DSqueezed;
  v.squeeze = g_fill2DSqueeze;
  v.orthoHorPlus = g_orthoHorPlus;
  v.perspHorPlus = g_perspHorPlus;
  v.perspWiden = g_perspWiden;
  s_open = true;
}

void end() {
  if (!s_open) return;
  s_open = false;
  const Saved& v = *s_saved;
#define AURORA_PICTURES_BACK(f) g_gxState.f = v.f;
  AURORA_SAVESTATE_GX_FIELDS(AURORA_PICTURES_BACK)
#undef AURORA_PICTURES_BACK
  g_gxState.loadedTextures[0] = v.texture0;
  s_cpRegisterCache = v.cpCache;
  s_cpRegisterCacheValid = v.cpCacheValid;
  g_fill2DSqueezed = v.squeezed;
  g_fill2DSqueeze = v.squeeze;
  g_orthoHorPlus = v.orthoHorPlus;
  g_perspHorPlus = v.perspHorPlus;
  g_perspWiden = v.perspWiden;
  g_gxState.renderViewport = gfx::Viewport{-1.f, -1.f, -1.f, -1.f, -1.f, -1.f};
  set_logical_viewport(v.logicalViewport);
  set_logical_scissor(v.logicalScissor);
  g_gxState.preparedLightsDirty = true;
  g_gxState.stateDirty = true;
  g_gxState.pipelineStateGeneration = next_gx_state_epoch();
  g_gxState.clearVtxSizeCache();
}
} // namespace pictures

} // namespace aurora::gx::fifo

extern "C" size_t aurora_savestate_gx_size() { return sizeof(aurora::gx::fifo::savestate::Blob); }
extern "C" bool aurora_savestate_gx_capture(void* out, size_t size) {
  return aurora::gx::fifo::savestate::capture(out, size);
}
extern "C" bool aurora_savestate_gx_restore(const void* data, size_t size) {
  return aurora::gx::fifo::savestate::restore(data, size);
}
extern "C" uint32_t aurora_current_frame() { return aurora::gfx::current_frame(); }
extern "C" void aurora_hud_watch_texture(uint32_t player, const void* hostData, uint32_t physAddr) {
  using namespace aurora::gx::fifo;
  if (player >= 2u) return;
  std::lock_guard lock(g_hudWatchLock);
  g_hudWatchPhys[player].store(physAddr, std::memory_order_relaxed);
  g_hudWatchHost[player].store(hostData, std::memory_order_relaxed);
  g_hudWatchHits[player][0] = g_hudWatchHits[player][1] = {};  // the places of the texture before it
  g_hudWatchOn.store(g_hudWatchHost[0].load(std::memory_order_relaxed) != nullptr ||
                         g_hudWatchHost[1].load(std::memory_order_relaxed) != nullptr,
                     std::memory_order_relaxed);
}
extern "C" uint64_t aurora_hud_watch_get(uint32_t player, int half, float rect[4], uint32_t* frame) {
  using namespace aurora::gx::fifo;
  std::lock_guard lock(g_hudWatchLock);
  const auto& hits = g_hudWatchHits[player < 2u ? player : 0u];
  const HudWatchHit& h = hits[half == 0 || half == 1 ? half : hits[0].serial > hits[1].serial ? 0 : 1];
  for (int i = 0; i < 4; ++i) rect[i] = h.rect[i];
  if (frame != nullptr) *frame = h.frame;
  return h.serial;
}

// NSMBW: widen 16:9 perspective cameras to `aspect` (the screen's, when wider than 16:9; 0 = off).
extern std::atomic<uint64_t> g_statCopies, g_statCopyCreates;
extern "C" void AuroraTakeCopyStats(uint64_t* copies, uint64_t* creates) {
  *copies = g_statCopies.exchange(0, std::memory_order_relaxed);
  *creates = g_statCopyCreates.exchange(0, std::memory_order_relaxed);
}

extern "C" uint64_t AuroraGxProcessNanosTotal() {
  return aurora::gx::fifo::g_statProcessTotalNanos.load(std::memory_order_relaxed);
}

extern "C" uint64_t AuroraGxDrawsTotal() {
  return aurora::gx::fifo::g_statDrawsTotal.load(std::memory_order_relaxed);
}

extern "C" void AuroraSetGxStatTiming(bool enabled) {
  aurora::gx::fifo::g_statTimingForced.store(enabled, std::memory_order_relaxed);
}

extern "C" uint64_t AuroraTakeGxDecodeNanos() {
  return aurora::gx::fifo::g_statDecodeNanos.exchange(0, std::memory_order_relaxed);
}

extern "C" void AuroraTakeGxStats(uint64_t* processNanos, uint64_t* lockNanos, uint64_t* draws) {
  *processNanos = aurora::gx::fifo::g_statProcessNanos.exchange(0, std::memory_order_relaxed);
  *lockNanos = aurora::gx::fifo::g_statLockNanos.exchange(0, std::memory_order_relaxed);
  const uint64_t total = aurora::gx::fifo::g_statDrawsTotal.load(std::memory_order_relaxed);
  *draws = total - aurora::gx::fifo::g_statDrawsTaken.exchange(total, std::memory_order_relaxed);
}

extern "C" void AuroraSetOwnView(int half) {
  aurora::gx::fifo::g_ownViewWanted.store(half, std::memory_order_relaxed);
}

extern "C" void AuroraSetFill2D(bool on) {
  aurora::gx::fifo::g_fill2D.store(on, std::memory_order_relaxed);
}

extern "C" void AuroraSetWidePerspectiveAspect(float aspect) {
  aurora::gx::fifo::g_widePerspectiveAspect.store(aspect, std::memory_order_relaxed);
}

extern "C" void aurora_set_reduce_effects(bool on) {
  namespace fx = aurora::gx::fifo;
  if (fx::g_reduceEffects.exchange(on, std::memory_order_relaxed) != on) {
    fx::Log.info("Reduce Effects: {} ({} draws skipped so far)", on ? "on" : "off",
             fx::g_fxSkippedTotal.load(std::memory_order_relaxed));
  }
}
extern "C" bool aurora_get_reduce_effects() {
  return aurora::gx::fifo::g_reduceEffects.load(std::memory_order_relaxed);
}
