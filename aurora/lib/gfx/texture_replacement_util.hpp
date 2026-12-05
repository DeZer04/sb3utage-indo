#pragma once

// The pure parts of texture replacement: Dolphin file names, the palette range a CI texture reaches, mip chains
// and DDS layouts. No GPU or game types, so aurora/tests/texture_replacement_util_test.cpp builds them on a host
// alone (texture_replacement.cpp and dds_io.cpp use them).

#include <algorithm>
#include <charconv>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <optional>
#include <string_view>
#include <utility>
#include <vector>

namespace aurora::gfx::texture_replacement::util {

constexpr uint64_t kWildcardTextureHash = 0xFFFFFFFFFFFFFFFFull;
constexpr uint64_t kWildcardTlutHash = 0xFFFFFFFFFFFFFFFEull;

inline bool iequals_ascii(std::string_view lhs, std::string_view rhs) noexcept {
  if (lhs.size() != rhs.size()) {
    return false;
  }
  for (size_t i = 0; i < lhs.size(); ++i) {
    char a = lhs[i], b = rhs[i];
    if (a >= 'A' && a <= 'Z') a = static_cast<char>(a - 'A' + 'a');
    if (b >= 'A' && b <= 'Z') b = static_cast<char>(b - 'A' + 'a');
    if (a != b) {
      return false;
    }
  }
  return true;
}

inline std::optional<uint64_t> parse_hex(std::string_view text) noexcept {
  if (text.empty() || text.size() > 16) {
    return std::nullopt;
  }
  uint64_t value = 0;
  for (const char ch : text) {
    value <<= 4;
    if (ch >= '0' && ch <= '9') {
      value |= static_cast<uint64_t>(ch - '0');
    } else if (ch >= 'a' && ch <= 'f') {
      value |= static_cast<uint64_t>(ch - 'a' + 10);
    } else if (ch >= 'A' && ch <= 'F') {
      value |= static_cast<uint64_t>(ch - 'A' + 10);
    } else {
      return std::nullopt;
    }
  }
  return value;
}

inline std::optional<uint32_t> parse_u32(std::string_view text) noexcept {
  if (text.empty()) {
    return std::nullopt;
  }
  uint32_t value = 0;
  const auto [ptr, ec] = std::from_chars(text.data(), text.data() + text.size(), value, 10);
  if (ec != std::errc{} || ptr != text.data() + text.size()) {
    return std::nullopt;
  }
  return value;
}

/** "..._mip3": a level file next to its base image (the index skips it, the loader reads it with its base). */
inline bool is_sidecar_mip(std::string_view stem) noexcept {
  constexpr std::string_view tag = "_mip";
  size_t i = stem.size();
  while (i > 0 && stem[i - 1] >= '0' && stem[i - 1] <= '9') {
    --i;
  }
  if (i == stem.size() || i < tag.size()) {
    return false;
  }
  return stem.substr(i - tag.size(), tag.size()) == tag;
}

/** Dolphin's arbitrary-mipmap tag: "_arb" anywhere in the name, dropped from it (HiresTexture: rfind, erase). */
constexpr std::string_view kArbitraryMipTag = "_arb";

struct ParsedName {
  uint64_t textureHash = 0;
  uint64_t tlutHash = 0;
  uint32_t width = 0;
  uint32_t height = 0;
  bool hasTlut = false;
  uint32_t format = 0;
  bool mipmapped = false;      // "_m" after the size: Dolphin's mark for a texture sampled with mipmaps
  bool arbitraryMips = false;  // "_arb": its levels are drawn as the game's levels, not as a blur of the base
};

/**
 * A replacement file's name as Dolphin reads it: tex1_<w>x<h>[_m]_<texture hash>[_<palette hash>]_<format>, with
 * "_arb" anywhere, .png or .dds. "$" stands for any texture hash or any palette hash; "<hash>_$_<format>" matches
 * a texture without a palette too (Dolphin tries it for every texture). _m is read but not part of the key: the
 * same texture matches with and without it. A _mipN level file is not a name.
 */
inline std::optional<ParsedName> parse_name(std::string_view filename) noexcept {
  const size_t dot = filename.rfind('.');
  if (dot == std::string_view::npos) {
    return std::nullopt;
  }
  const std::string_view ext = filename.substr(dot);
  if (!iequals_ascii(ext, ".dds") && !iequals_ascii(ext, ".png")) {
    return std::nullopt;
  }
  std::string_view stem = filename.substr(0, dot);
  constexpr std::string_view prefix = "tex1_";
  if (!stem.starts_with(prefix)) {
    return std::nullopt;
  }

  // Without "_arb" (at most one is taken out, as Dolphin does): a short copy on the stack.
  char buffer[160];
  bool arbitrary = false;
  if (const size_t arb = stem.rfind(kArbitraryMipTag); arb != std::string_view::npos) {
    const size_t rest = stem.size() - arb - kArbitraryMipTag.size();
    if (stem.size() - kArbitraryMipTag.size() > sizeof(buffer)) {
      return std::nullopt;
    }
    std::memcpy(buffer, stem.data(), arb);
    std::memcpy(buffer + arb, stem.data() + arb + kArbitraryMipTag.size(), rest);
    stem = std::string_view{buffer, arb + rest};
    arbitrary = true;
  }
  if (is_sidecar_mip(stem)) {
    return std::nullopt;
  }

  // tex1, WxH, [m], hash, [palette], format: 4 to 6 parts.
  std::string_view parts[7]{};
  size_t partCount = 0;
  size_t offset = 0;
  for (;;) {
    if (partCount == std::size(parts)) {
      return std::nullopt;
    }
    const size_t next = stem.find('_', offset);
    parts[partCount++] = stem.substr(offset, next == std::string_view::npos ? std::string_view::npos : next - offset);
    if (next == std::string_view::npos) {
      break;
    }
    offset = next + 1;
  }
  if (partCount < 4 || partCount > 6 || parts[0] != "tex1") {
    return std::nullopt;
  }

  const std::string_view dims = parts[1];
  const size_t x = dims.find('x');
  if (x == std::string_view::npos) {
    return std::nullopt;
  }
  const auto width = parse_u32(dims.substr(0, x));
  const auto height = parse_u32(dims.substr(x + 1));
  if (!width || !height || *width == 0 || *height == 0) {
    return std::nullopt;
  }

  ParsedName out{.width = *width, .height = *height, .arbitraryMips = arbitrary};
  size_t index = 2;
  if (parts[index] == "m" || parts[index] == "M") {
    out.mipmapped = true;
    ++index;
  }
  const size_t remaining = partCount - index;
  if (remaining != 2 && remaining != 3) {
    return std::nullopt;
  }

  if (parts[index] == "$") {
    out.textureHash = kWildcardTextureHash;
  } else if (const auto hash = parse_hex(parts[index])) {
    out.textureHash = *hash;
  } else {
    return std::nullopt;
  }

  if (remaining == 3) {
    out.hasTlut = true;
    if (parts[index + 1] == "$") {
      out.tlutHash = kWildcardTlutHash;
    } else if (const auto tlut = parse_hex(parts[index + 1])) {
      out.tlutHash = *tlut;
    } else {
      return std::nullopt;
    }
  }

  const auto format = parse_u32(parts[partCount - 1]);
  if (!format) {
    return std::nullopt;
  }
  out.format = *format;
  return out;
}

// GX texture formats with a palette (gx enums, kept here so the helpers need no GX header).
constexpr uint32_t kFormatC4 = 0x8;
constexpr uint32_t kFormatC8 = 0x9;
constexpr uint32_t kFormatC14X2 = 0xA;

/**
 * The bytes of the palette a CI texture's indices reach (Dolphin's palette hash covers only these): {offset,
 * size} into the palette, from the base level. nullopt for a direct-colour format or a palette too short.
 */
inline std::optional<std::pair<size_t, size_t>> referenced_tlut_range(uint32_t format, const uint8_t* textureData,
                                                                      uint32_t textureSize,
                                                                      size_t tlutDataSize) noexcept {
  uint32_t minIndex = 0xffff;
  uint32_t maxIndex = 0;
  switch (format) {
  case kFormatC4:
    for (uint32_t i = 0; i < textureSize; ++i) {
      const uint32_t low = textureData[i] & 0xf;
      const uint32_t high = textureData[i] >> 4;
      minIndex = std::min({minIndex, low, high});
      maxIndex = std::max({maxIndex, low, high});
    }
    break;
  case kFormatC8:
    for (uint32_t i = 0; i < textureSize; ++i) {
      const uint32_t index = textureData[i];
      minIndex = std::min(minIndex, index);
      maxIndex = std::max(maxIndex, index);
    }
    break;
  case kFormatC14X2:
    for (uint32_t i = 0; i + 2 <= textureSize; i += 2) {
      const uint32_t index = ((uint32_t{textureData[i]} << 8) | textureData[i + 1]) & 0x3fff;  // big-endian
      minIndex = std::min(minIndex, index);
      maxIndex = std::max(maxIndex, index);
    }
    break;
  default:
    return std::nullopt;
  }
  if (minIndex > maxIndex) {
    return std::nullopt;  // no texels
  }
  const size_t size = 2 * (static_cast<size_t>(maxIndex) + 1 - minIndex);
  const size_t offset = 2 * static_cast<size_t>(minIndex);
  if (offset + size > tlutDataSize) {
    return std::nullopt;
  }
  return std::pair{offset, size};
}

// --- Mip chains (RGBA8) -----------------------------------------------------------------------------

/**
 * One level down: each pixel the 2x2 box above it, the colours weighted by alpha so a transparent neighbour leaves
 * no dark fringe. An odd last row or column is folded into the one before it; a side of 1 stays 1.
 */
inline void half_rgba8(const uint8_t* src, uint32_t w, uint32_t h, uint8_t* dst) noexcept {
  const uint32_t ow = std::max(w / 2, 1u), oh = std::max(h / 2, 1u);
  const size_t stride = size_t{w} * 4;
  for (uint32_t y = 0; y < oh; ++y) {
    const uint32_t y0 = std::min(2 * y, h - 1), y1 = std::min(2 * y + 1, h - 1);
    const uint8_t* r0 = src + size_t{y0} * stride;
    const uint8_t* r1 = src + size_t{y1} * stride;
    for (uint32_t x = 0; x < ow; ++x, dst += 4) {
      const size_t x0 = size_t{std::min(2 * x, w - 1)} * 4, x1 = size_t{std::min(2 * x + 1, w - 1)} * 4;
      const uint8_t* p[4] = {r0 + x0, r0 + x1, r1 + x0, r1 + x1};
      const uint32_t a = uint32_t{p[0][3]} + p[1][3] + p[2][3] + p[3][3];
      for (int c = 0; c < 3; ++c) {
        dst[c] = a != 0 ? static_cast<uint8_t>((p[0][c] * p[0][3] + p[1][c] * p[1][3] + p[2][c] * p[2][3] +
                                                p[3][c] * p[3][3] + a / 2) / a)
                        : static_cast<uint8_t>((p[0][c] + p[1][c] + p[2][c] + p[3][c] + 2) / 4);
      }
      dst[3] = static_cast<uint8_t>((a + 2) / 4);
    }
  }
}

/** Bytes of `levels` RGBA8 levels from w x h down (each side halved, at least 1). */
inline size_t rgba8_chain_bytes(uint32_t w, uint32_t h, uint32_t levels) noexcept {
  size_t total = 0;
  for (uint32_t m = 0; m < levels; ++m) {
    total += size_t{std::max(w >> m, 1u)} * std::max(h >> m, 1u) * 4;
  }
  return total;
}

/** Levels in a full chain from w x h down to 1x1. */
inline uint32_t full_chain_levels(uint32_t w, uint32_t h) noexcept {
  uint32_t levels = 1;
  while ((w >> levels) > 0 || (h >> levels) > 0) {
    ++levels;
  }
  return levels;
}

/**
 * The levels a replacement of w x h gets for a game texture of gameW x gameH with gameMips levels: down to the
 * game's smallest level (or 1x1), so the replacement covers every distance the game's chain covers. 1 when the
 * game's texture has no mips.
 */
inline uint32_t replacement_levels_for(uint32_t w, uint32_t h, uint32_t gameW, uint32_t gameH,
                                       uint32_t gameMips) noexcept {
  if (gameMips <= 1 || w == 0 || h == 0) {
    return 1;
  }
  const uint32_t minW = std::max(gameW >> (gameMips - 1), 1u), minH = std::max(gameH >> (gameMips - 1), 1u);
  uint32_t levels = 1;
  uint32_t cw = w, ch = h;
  while ((cw > minW || ch > minH) && (cw > 1 || ch > 1)) {
    cw = std::max(cw / 2, 1u);
    ch = std::max(ch / 2, 1u);
    ++levels;
  }
  return std::min(levels, full_chain_levels(w, h));
}

/** Writes levels 1..levels-1 after the base level already at the start of `chain` (rgba8_chain_bytes long). */
inline void fill_rgba8_chain(uint8_t* chain, uint32_t w, uint32_t h, uint32_t levels) noexcept {
  uint8_t* src = chain;
  uint32_t cw = w, ch = h;
  for (uint32_t m = 1; m < levels; ++m) {
    uint8_t* dst = src + size_t{cw} * ch * 4;
    half_rgba8(src, cw, ch, dst);
    cw = std::max(cw / 2, 1u);
    ch = std::max(ch / 2, 1u);
    src = dst;
  }
}

// --- DDS --------------------------------------------------------------------------------------------

enum class DdsFormat : uint8_t { RGBA8, BC1, BC2, BC3, BC4, BC5, BC7 };

/** How the file's pixels become the texture's: as they are, or swizzled to RGBA8. */
enum class DdsPixels : uint8_t { Copy, BGRA8, BGRX8, RGBX8, BGR8, RGB8 };

struct DdsLayout {
  DdsFormat format = DdsFormat::RGBA8;
  DdsPixels pixels = DdsPixels::Copy;
  uint32_t width = 0;
  uint32_t height = 0;
  uint32_t mips = 1;
  size_t dataOffset = 0;
  size_t srcBytes = 0;  // all levels as stored
  size_t outBytes = 0;  // all levels as the texture takes them
};

inline uint32_t dds_block_bytes(DdsFormat format) noexcept {
  switch (format) {
  case DdsFormat::BC1:
  case DdsFormat::BC4:
    return 8;
  case DdsFormat::RGBA8:
    return 0;
  default:
    return 16;
  }
}

/** One level's bytes: blocks of 4x4 for BC, else w*h*bytesPerPixel. */
inline size_t dds_level_bytes(DdsFormat format, uint32_t bytesPerPixel, uint32_t w, uint32_t h) noexcept {
  if (const uint32_t block = dds_block_bytes(format); block != 0) {
    return size_t{(w + 3) / 4} * ((h + 3) / 4) * block;
  }
  return size_t{w} * h * bytesPerPixel;
}

inline uint32_t read_le32(const uint8_t* p) noexcept {
  return uint32_t{p[0]} | (uint32_t{p[1]} << 8) | (uint32_t{p[2]} << 16) | (uint32_t{p[3]} << 24);
}

/**
 * A DDS file's layout (Dolphin's Assets/CustomTextureData.cpp reads the same): DXT1/DXT3/DXT5/ATI2/BC4 and DX10
 * BC1-BC5/BC7/RGBA8/BGRA8 (sRGB ones as their plain format), and 32-bit A8R8G8B8/A8B8G8R8/X8R8G8B8/X8B8G8R8 and
 * 24-bit R8G8B8 uncompressed (all made RGBA8). dwMipMapCount levels, as many as the file holds and the size
 * allows. nullopt for anything else: cube maps, volumes, arrays, other pixel layouts.
 */
inline std::optional<DdsLayout> parse_dds_layout(const uint8_t* bytes, size_t size) noexcept {
  constexpr size_t kHeader = 4 + 124;
  if (size < kHeader || std::memcmp(bytes, "DDS ", 4) != 0) {
    return std::nullopt;
  }
  const uint8_t* h = bytes + 4;
  const uint32_t headerSize = read_le32(h), flags = read_le32(h + 4), height = read_le32(h + 8),
                 width = read_le32(h + 12), mipMapCount = read_le32(h + 24);
  const uint8_t* pf = h + 72;
  const uint32_t pfSize = read_le32(pf), pfFlags = read_le32(pf + 4), fourCC = read_le32(pf + 8),
                 bitCount = read_le32(pf + 12), rMask = read_le32(pf + 16), gMask = read_le32(pf + 20),
                 bMask = read_le32(pf + 24), aMask = read_le32(pf + 28);
  const uint32_t caps2 = read_le32(h + 108);
  if (headerSize != 124 || pfSize != 32 || width == 0 || height == 0 || width > 16384 || height > 16384) {
    return std::nullopt;
  }
  if ((caps2 & (0x200u | 0x200000u)) != 0) {  // cube map, volume
    return std::nullopt;
  }

  DdsLayout out{.width = width, .height = height, .dataOffset = kHeader};
  uint32_t bytesPerPixel = 4;
  constexpr uint32_t kFourCC = 0x4, kRgb = 0x40, kAlphaPixels = 0x1;
  const auto fourcc = [](char a, char b, char c, char d) {
    return uint32_t(uint8_t(a)) | (uint32_t(uint8_t(b)) << 8) | (uint32_t(uint8_t(c)) << 16) |
           (uint32_t(uint8_t(d)) << 24);
  };
  if ((pfFlags & kFourCC) != 0) {
    if (fourCC == fourcc('D', 'X', 'T', '1')) {
      out.format = DdsFormat::BC1;
    } else if (fourCC == fourcc('D', 'X', 'T', '3')) {
      out.format = DdsFormat::BC2;
    } else if (fourCC == fourcc('D', 'X', 'T', '5')) {
      out.format = DdsFormat::BC3;
    } else if (fourCC == fourcc('A', 'T', 'I', '1') || fourCC == fourcc('B', 'C', '4', 'U')) {
      out.format = DdsFormat::BC4;
    } else if (fourCC == fourcc('A', 'T', 'I', '2') || fourCC == fourcc('B', 'C', '5', 'U')) {
      out.format = DdsFormat::BC5;
    } else if (fourCC == fourcc('D', 'X', '1', '0')) {
      if (size < kHeader + 20) {
        return std::nullopt;
      }
      const uint8_t* dx10 = bytes + kHeader;
      const uint32_t dxgi = read_le32(dx10), dimension = read_le32(dx10 + 4), arraySize = read_le32(dx10 + 12);
      out.dataOffset += 20;
      if (dimension != 3 || arraySize > 1) {  // 3: TEXTURE2D
        return std::nullopt;
      }
      switch (dxgi) {
      case 28:  // R8G8B8A8_UNORM
      case 29:  // _SRGB
        break;
      case 87:  // B8G8R8A8_UNORM
      case 91:  // _SRGB
        out.pixels = DdsPixels::BGRA8;
        break;
      case 88:  // B8G8R8X8_UNORM
      case 93:  // _SRGB
        out.pixels = DdsPixels::BGRX8;
        break;
      case 71:  // BC1_UNORM
      case 72:
        out.format = DdsFormat::BC1;
        break;
      case 74:  // BC2_UNORM
      case 75:
        out.format = DdsFormat::BC2;
        break;
      case 77:  // BC3_UNORM
      case 78:
        out.format = DdsFormat::BC3;
        break;
      case 80:  // BC4_UNORM
        out.format = DdsFormat::BC4;
        break;
      case 83:  // BC5_UNORM
        out.format = DdsFormat::BC5;
        break;
      case 98:  // BC7_UNORM
      case 99:
        out.format = DdsFormat::BC7;
        break;
      default:
        return std::nullopt;
      }
    } else {
      return std::nullopt;
    }
  } else if ((pfFlags & kRgb) != 0 && bitCount == 32) {
    const bool alpha = (pfFlags & kAlphaPixels) != 0 && aMask != 0;
    if (rMask == 0x000000FF && gMask == 0x0000FF00 && bMask == 0x00FF0000) {
      out.pixels = alpha ? DdsPixels::Copy : DdsPixels::RGBX8;
    } else if (rMask == 0x00FF0000 && gMask == 0x0000FF00 && bMask == 0x000000FF) {
      out.pixels = alpha ? DdsPixels::BGRA8 : DdsPixels::BGRX8;
    } else {
      return std::nullopt;
    }
    if (alpha && aMask != 0xFF000000) {
      return std::nullopt;
    }
  } else if ((pfFlags & kRgb) != 0 && bitCount == 24) {
    bytesPerPixel = 3;
    if (rMask == 0x00FF0000 && gMask == 0x0000FF00 && bMask == 0x000000FF) {
      out.pixels = DdsPixels::BGR8;  // stored B, G, R
    } else if (rMask == 0x000000FF && gMask == 0x0000FF00 && bMask == 0x00FF0000) {
      out.pixels = DdsPixels::RGB8;
    } else {
      return std::nullopt;
    }
  } else {
    return std::nullopt;
  }

  // dwMipMapCount when DDSD_MIPMAPCOUNT is set; levels past the full chain or the file's end are left out.
  constexpr uint32_t kMipMapCount = 0x20000;
  uint32_t wanted = (flags & kMipMapCount) != 0 ? std::max(mipMapCount, 1u) : 1u;
  wanted = std::min(wanted, full_chain_levels(width, height));
  const size_t available = size - out.dataOffset;
  out.mips = 0;
  for (uint32_t m = 0; m < wanted; ++m) {
    const uint32_t lw = std::max(width >> m, 1u), lh = std::max(height >> m, 1u);
    const size_t src = dds_level_bytes(out.format, bytesPerPixel, lw, lh);
    if (out.srcBytes + src > available) {
      break;
    }
    out.srcBytes += src;
    out.outBytes += out.format == DdsFormat::RGBA8 ? size_t{lw} * lh * 4 : src;
    ++out.mips;
  }
  if (out.mips == 0) {
    return std::nullopt;
  }
  return out;
}

/** The file's levels into `dst` (layout.outBytes long), swizzled to RGBA8 where the layout says so. */
inline void convert_dds_pixels(const DdsLayout& layout, const uint8_t* file, uint8_t* dst) noexcept {
  const uint8_t* src = file + layout.dataOffset;
  if (layout.pixels == DdsPixels::Copy) {
    std::memcpy(dst, src, layout.outBytes);
    return;
  }
  const size_t pixels = layout.outBytes / 4;
  for (size_t i = 0; i < pixels; ++i, dst += 4) {
    switch (layout.pixels) {
    case DdsPixels::BGRA8:
      dst[0] = src[2], dst[1] = src[1], dst[2] = src[0], dst[3] = src[3];
      src += 4;
      break;
    case DdsPixels::BGRX8:
      dst[0] = src[2], dst[1] = src[1], dst[2] = src[0], dst[3] = 255;
      src += 4;
      break;
    case DdsPixels::RGBX8:
      dst[0] = src[0], dst[1] = src[1], dst[2] = src[2], dst[3] = 255;
      src += 4;
      break;
    case DdsPixels::BGR8:
      dst[0] = src[2], dst[1] = src[1], dst[2] = src[0], dst[3] = 255;
      src += 3;
      break;
    case DdsPixels::RGB8:
      dst[0] = src[0], dst[1] = src[1], dst[2] = src[2], dst[3] = 255;
      src += 3;
      break;
    case DdsPixels::Copy:
      break;
    }
  }
}

} // namespace aurora::gfx::texture_replacement::util
