// Host test of lib/gfx/texture_replacement_util.hpp (names, palette ranges, mip chains, DDS layouts). No gtest and
// no aurora library: it builds alone, e.g.
//   clang++ -std=c++20 -O1 -I aurora/lib/gfx aurora/tests/texture_replacement_util_test.cpp -o tr_util_test
// Optional arguments: a folder of real textures to check names against (check_fixtures), --names <list> (check_names).

#include "texture_replacement_util.hpp"

#include <cstdio>
#include <fstream>
#include <string>
#include <vector>

using namespace aurora::gfx::texture_replacement::util;

static int g_failures = 0;
static int g_checks = 0;

#define CHECK(cond)                                                                                                    \
  do {                                                                                                                 \
    ++g_checks;                                                                                                        \
    if (!(cond)) {                                                                                                     \
      ++g_failures;                                                                                                    \
      std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);                                                      \
    }                                                                                                                  \
  } while (0)

// --- XXH64 (the reference algorithm, for the palette hash of real textures) -----------------------------------
static uint64_t rotl(uint64_t x, int r) { return (x << r) | (x >> (64 - r)); }
static uint64_t rd64(const uint8_t* p) {
  uint64_t v;
  std::memcpy(&v, p, 8);
  return v;
}
static uint32_t rd32(const uint8_t* p) {
  uint32_t v;
  std::memcpy(&v, p, 4);
  return v;
}
static uint64_t xxh64(const uint8_t* p, size_t len, uint64_t seed = 0) {
  constexpr uint64_t P1 = 0x9E3779B185EBCA87ull, P2 = 0xC2B2AE3D27D4EB4Full, P3 = 0x165667B19E3779F9ull,
                     P4 = 0x85EBCA77C2B2AE63ull, P5 = 0x27D4EB2F165667C5ull;
  const uint8_t* end = p + len;
  uint64_t h;
  auto round = [&](uint64_t acc, uint64_t v) { return rotl(acc + v * P2, 31) * P1; };
  auto merge = [&](uint64_t acc, uint64_t v) { return (acc ^ round(0, v)) * P1 + P4; };
  if (len >= 32) {
    uint64_t v1 = seed + P1 + P2, v2 = seed + P2, v3 = seed, v4 = seed - P1;
    while (p + 32 <= end) {
      v1 = round(v1, rd64(p));
      v2 = round(v2, rd64(p + 8));
      v3 = round(v3, rd64(p + 16));
      v4 = round(v4, rd64(p + 24));
      p += 32;
    }
    h = rotl(v1, 1) + rotl(v2, 7) + rotl(v3, 12) + rotl(v4, 18);
    h = merge(h, v1);
    h = merge(h, v2);
    h = merge(h, v3);
    h = merge(h, v4);
  } else {
    h = seed + P5;
  }
  h += len;
  while (p + 8 <= end) {
    h = rotl(h ^ round(0, rd64(p)), 27) * P1 + P4;
    p += 8;
  }
  if (p + 4 <= end) {
    h = rotl(h ^ (uint64_t(rd32(p)) * P1), 23) * P2 + P3;
    p += 4;
  }
  while (p < end) {
    h = rotl(h ^ (*p * P5), 11) * P1;
    ++p;
  }
  h ^= h >> 33;
  h *= P2;
  h ^= h >> 29;
  h *= P3;
  h ^= h >> 32;
  return h;
}

// --- names -----------------------------------------------------------------------------------------------------
static void test_names() {
  auto n = parse_name("tex1_64x32_0123456789abcdef_5.png");
  CHECK(n && n->width == 64 && n->height == 32 && n->textureHash == 0x0123456789abcdefull && !n->hasTlut &&
        n->format == 5 && !n->mipmapped && !n->arbitraryMips);

  n = parse_name("tex1_64x32_m_0123456789abcdef_5.DDS");
  CHECK(n && n->mipmapped && n->textureHash == 0x0123456789abcdefull && n->format == 5);

  n = parse_name("tex1_16x16_00000000deadbeef_fedcba9876543210_9.png");
  CHECK(n && n->hasTlut && n->textureHash == 0xdeadbeefull && n->tlutHash == 0xfedcba9876543210ull && n->format == 9);

  // Seven parts: _m, a palette and _arb (Dolphin writes all three for a mipmapped CI texture with arbitrary mips).
  n = parse_name("tex1_16x16_m_00000000deadbeef_fedcba9876543210_9_arb.png");
  CHECK(n && n->mipmapped && n->arbitraryMips && n->hasTlut && n->tlutHash == 0xfedcba9876543210ull && n->format == 9);

  // _arb anywhere (Dolphin takes it out of the name wherever it is).
  n = parse_name("tex1_32x32_arb_0123456789abcdef_5.png");
  CHECK(n && n->arbitraryMips && n->textureHash == 0x0123456789abcdefull && n->format == 5);
  n = parse_name("tex1_32x32_m_0123456789abcdef_arb_14.png");
  CHECK(n && n->arbitraryMips && n->mipmapped && n->format == 14 && !n->hasTlut);

  // Wildcards.
  n = parse_name("tex1_32x32_$_5.png");
  CHECK(n && n->textureHash == kWildcardTextureHash && !n->hasTlut);
  n = parse_name("tex1_32x32_0123456789abcdef_$_5.png");  // any palette; matches a direct-colour texture too
  CHECK(n && n->hasTlut && n->tlutHash == kWildcardTlutHash && n->format == 5);
  n = parse_name("tex1_32x32_$_fedcba9876543210_9.png");
  CHECK(n && n->textureHash == kWildcardTextureHash && n->hasTlut && n->tlutHash == 0xfedcba9876543210ull);

  // Not names.
  CHECK(!parse_name("tex1_64x32_0123456789abcdef_5_mip1.png"));
  CHECK(!parse_name("tex1_64x32_0123456789abcdef_5_arb_mip2.png"));
  CHECK(!parse_name("tex1_64x32_0123456789abcdef_5_mip2_arb.png"));
  CHECK(!parse_name("tex1_64x32_0123456789abcdef_5.jpg"));
  CHECK(!parse_name("tex2_64x32_0123456789abcdef_5.png"));
  CHECK(!parse_name("tex1_64x32_xyz_5.png"));
  CHECK(!parse_name("tex1_64_0123456789abcdef_5.png"));
  CHECK(!parse_name("tex1_0x32_0123456789abcdef_5.png"));
  CHECK(!parse_name("tex1_64x32_0123456789abcdef0_5.png"));  // 17 hex digits
  CHECK(!parse_name("tex1_64x32_m_m_0123456789abcdef_5.png"));
  CHECK(!parse_name("tex1_64x32_1_2_3_5.png"));
  CHECK(!parse_name("tex1_64x32_0123456789abcdef_x5.png"));
  CHECK(!parse_name("tex1_64x32_0123456789abcdef.png"));

  CHECK(is_sidecar_mip("tex1_64x32_0123456789abcdef_5_mip12"));
  CHECK(!is_sidecar_mip("tex1_64x32_0123456789abcdef_5"));
  CHECK(!is_sidecar_mip("tex1_64x32_0123456789abcdef_5_mip"));
}

// --- palette ranges --------------------------------------------------------------------------------------------
static void test_tlut_range() {
  const uint8_t c4[] = {0x34, 0x57, 0x66, 0x73};  // indices 3..7
  auto r = referenced_tlut_range(kFormatC4, c4, sizeof(c4), 32);
  CHECK(r && r->first == 6 && r->second == 10);
  CHECK(!referenced_tlut_range(kFormatC4, c4, sizeof(c4), 15));  // palette ends before index 7

  const uint8_t c8[] = {10, 200, 15, 10};
  r = referenced_tlut_range(kFormatC8, c8, sizeof(c8), 512);
  CHECK(r && r->first == 20 && r->second == 2 * 191);

  const uint8_t c14[] = {0xC0, 0x05, 0x00, 0x09, 0x40, 0x07};  // big-endian, top two bits ignored: 5, 9, 7
  r = referenced_tlut_range(kFormatC14X2, c14, sizeof(c14), 64);
  CHECK(r && r->first == 10 && r->second == 10);

  CHECK(!referenced_tlut_range(5, c8, sizeof(c8), 512));  // RGB5A3: no palette
  CHECK(!referenced_tlut_range(kFormatC8, c8, 0, 512));    // no texels
}

// --- mip chains ------------------------------------------------------------------------------------------------
static void test_mips() {
  // 2x2 opaque: one pixel, the average.
  const uint8_t a[16] = {0, 0, 0, 255, 100, 0, 0, 255, 0, 200, 0, 255, 0, 0, 40, 255};
  uint8_t out[4]{};
  half_rgba8(a, 2, 2, out);
  CHECK(out[0] == 25 && out[1] == 50 && out[2] == 10 && out[3] == 255);

  // A transparent neighbour gives no colour (no dark fringe): only the opaque red counts.
  const uint8_t b[16] = {255, 0, 0, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
  half_rgba8(b, 2, 2, out);
  CHECK(out[0] == 255 && out[1] == 0 && out[2] == 0 && out[3] == 64);

  // Odd sizes: 5x3 -> 2x1, and a 1-wide image stays 1 wide.
  std::vector<uint8_t> odd(5 * 3 * 4, 128), half(2 * 1 * 4);
  half_rgba8(odd.data(), 5, 3, half.data());
  CHECK(half[0] == 128 && half[7] == 128);
  std::vector<uint8_t> tall(1 * 4 * 4, 60), tallHalf(1 * 2 * 4);
  half_rgba8(tall.data(), 1, 4, tallHalf.data());
  CHECK(tallHalf[0] == 60 && tallHalf[7] == 60);

  CHECK(replacement_levels_for(256, 256, 64, 64, 4) == 6);  // 256..8: the game's smallest is 8x8
  CHECK(replacement_levels_for(256, 256, 64, 64, 1) == 1);  // the game's texture has no mips
  CHECK(replacement_levels_for(128, 64, 32, 16, 3) == 5);   // down to 8x4
  CHECK(replacement_levels_for(64, 64, 64, 64, 7) == 7);    // the game's own size, its full chain
  CHECK(replacement_levels_for(8, 8, 64, 64, 7) == 4);      // smaller than the game's: down to 1x1
  CHECK(full_chain_levels(256, 64) == 9);
  CHECK(full_chain_levels(1, 1) == 1);

  CHECK(rgba8_chain_bytes(4, 2, 3) == (4 * 2 + 2 * 1 + 1 * 1) * 4);
  std::vector<uint8_t> chain(rgba8_chain_bytes(4, 4, 3));
  for (size_t i = 0; i < 4 * 4; ++i) {
    chain[i * 4] = static_cast<uint8_t>(i * 16);
    chain[i * 4 + 3] = 255;
  }
  fill_rgba8_chain(chain.data(), 4, 4, 3);
  // Level 1 (2x2) top left: texels 0,1,4,5 -> (0+16+64+80)/4 = 40; level 2 (1x1): mean of all = 120.
  CHECK(chain[16 * 4] == 40 && chain[16 * 4 + 3] == 255);
  CHECK(chain[(16 + 4) * 4] == 120);
}

// --- DDS -------------------------------------------------------------------------------------------------------
static void put32(std::vector<uint8_t>& v, size_t at, uint32_t x) {
  v[at] = uint8_t(x), v[at + 1] = uint8_t(x >> 8), v[at + 2] = uint8_t(x >> 16), v[at + 3] = uint8_t(x >> 24);
}

struct DdsSpec {
  uint32_t w = 0, h = 0, mips = 1, flags = 0x1007, pfFlags = 0, fourCC = 0, bits = 0;
  uint32_t r = 0, g = 0, b = 0, a = 0, caps2 = 0;
  int dx10 = -1;
};

static std::vector<uint8_t> dds(const DdsSpec& s, size_t payload) {
  const size_t head = 128 + (s.dx10 >= 0 ? 20 : 0);
  std::vector<uint8_t> v(head + payload, 0);
  std::memcpy(v.data(), "DDS ", 4);
  put32(v, 4, 124);
  put32(v, 8, s.flags | (s.mips > 1 ? 0x20000u : 0u));
  put32(v, 12, s.h);
  put32(v, 16, s.w);
  put32(v, 28, s.mips);
  put32(v, 76, 32);
  put32(v, 80, s.pfFlags);
  put32(v, 84, s.fourCC);
  put32(v, 88, s.bits);
  put32(v, 92, s.r);
  put32(v, 96, s.g);
  put32(v, 100, s.b);
  put32(v, 104, s.a);
  put32(v, 112, s.caps2);
  if (s.dx10 >= 0) {
    put32(v, 128, uint32_t(s.dx10));
    put32(v, 132, 3);
    put32(v, 140, 1);
  }
  for (size_t i = head; i < v.size(); ++i) {
    v[i] = uint8_t(i * 7);
  }
  return v;
}

static uint32_t fcc(const char* s) { return uint32_t(uint8_t(s[0])) | uint32_t(uint8_t(s[1])) << 8 | uint32_t(uint8_t(s[2])) << 16 | uint32_t(uint8_t(s[3])) << 24; }

static void test_dds() {
  // DXT1 64x64 with its 7 levels: 2048+512+128+32+8+8+8 bytes.
  const size_t dxt1Chain = 2048 + 512 + 128 + 32 + 8 + 8 + 8;
  auto f = dds({.w = 64, .h = 64, .mips = 7, .pfFlags = 0x4, .fourCC = fcc("DXT1")}, dxt1Chain);
  auto l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->format == DdsFormat::BC1 && l->mips == 7 && l->outBytes == dxt1Chain && l->dataOffset == 128);

  // The same with a cut file: the levels that fit.
  f = dds({.w = 64, .h = 64, .mips = 7, .pfFlags = 0x4, .fourCC = fcc("DXT1")}, 2048 + 512 + 100);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->mips == 2 && l->outBytes == 2048 + 512);

  // dwMipMapCount without DDSD_MIPMAPCOUNT counts for nothing; more levels than the chain are cut to it.
  f = dds({.w = 16, .h = 16, .mips = 1, .pfFlags = 0x4, .fourCC = fcc("DXT1")}, 4096);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->mips == 1);
  f = dds({.w = 4, .h = 4, .mips = 9, .pfFlags = 0x4, .fourCC = fcc("DXT5")}, 4096);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->format == DdsFormat::BC3 && l->mips == 3 && l->outBytes == 48);

  // DXT3 (BC2), and the DX10 header's BC2 and BC7.
  f = dds({.w = 16, .h = 8, .pfFlags = 0x4, .fourCC = fcc("DXT3")}, 128);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->format == DdsFormat::BC2 && l->outBytes == 128);
  f = dds({.w = 16, .h = 16, .mips = 2, .pfFlags = 0x4, .fourCC = fcc("DX10"), .dx10 = 74}, 256 + 64);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->format == DdsFormat::BC2 && l->mips == 2 && l->dataOffset == 148);
  f = dds({.w = 8, .h = 8, .mips = 4, .pfFlags = 0x4, .fourCC = fcc("DX10"), .dx10 = 98}, 64 + 16 + 16 + 16);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->format == DdsFormat::BC7 && l->mips == 4);

  // X8R8G8B8 (B, G, R, X in the file) -> RGBA with alpha 255.
  f = dds({.w = 2, .h = 1, .pfFlags = 0x40, .bits = 32, .r = 0xFF0000, .g = 0xFF00, .b = 0xFF}, 8);
  f[128] = 1, f[129] = 2, f[130] = 3, f[131] = 9;
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->format == DdsFormat::RGBA8 && l->pixels == DdsPixels::BGRX8 && l->outBytes == 8);
  std::vector<uint8_t> px(l ? l->outBytes : 0);
  if (l) convert_dds_pixels(*l, f.data(), px.data());
  CHECK(px.size() == 8 && px[0] == 3 && px[1] == 2 && px[2] == 1 && px[3] == 255);

  // X8B8G8R8 (R, G, B, X).
  f = dds({.w = 1, .h = 1, .pfFlags = 0x40, .bits = 32, .r = 0xFF, .g = 0xFF00, .b = 0xFF0000}, 4);
  f[128] = 1, f[129] = 2, f[130] = 3, f[131] = 9;
  l = parse_dds_layout(f.data(), f.size());
  px.assign(4, 0);
  if (l) convert_dds_pixels(*l, f.data(), px.data());
  CHECK(l && l->pixels == DdsPixels::RGBX8 && px[0] == 1 && px[2] == 3 && px[3] == 255);

  // A8R8G8B8 keeps its alpha, A8B8G8R8 is copied as it is.
  f = dds({.w = 1, .h = 1, .pfFlags = 0x41, .bits = 32, .r = 0xFF0000, .g = 0xFF00, .b = 0xFF, .a = 0xFF000000}, 4);
  f[128] = 1, f[129] = 2, f[130] = 3, f[131] = 77;
  l = parse_dds_layout(f.data(), f.size());
  if (l) convert_dds_pixels(*l, f.data(), px.data());
  CHECK(l && l->pixels == DdsPixels::BGRA8 && px[0] == 3 && px[2] == 1 && px[3] == 77);
  f = dds({.w = 1, .h = 1, .pfFlags = 0x41, .bits = 32, .r = 0xFF, .g = 0xFF00, .b = 0xFF0000, .a = 0xFF000000}, 4);
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->pixels == DdsPixels::Copy);

  // R8G8B8, 24 bits (B, G, R in the file), with two levels: 2x2 then 1x1.
  f = dds({.w = 2, .h = 2, .mips = 2, .pfFlags = 0x40, .bits = 24, .r = 0xFF0000, .g = 0xFF00, .b = 0xFF}, 12 + 3);
  f[128 + 12] = 10, f[128 + 13] = 20, f[128 + 14] = 30;
  l = parse_dds_layout(f.data(), f.size());
  CHECK(l && l->pixels == DdsPixels::BGR8 && l->mips == 2 && l->srcBytes == 15 && l->outBytes == 20);
  px.assign(l ? l->outBytes : 0, 0);
  if (l) convert_dds_pixels(*l, f.data(), px.data());
  CHECK(px.size() == 20 && px[16] == 30 && px[17] == 20 && px[18] == 10 && px[19] == 255);

  // Refused: a cube map, an unknown FourCC, 16-bit pixels, a cut header.
  f = dds({.w = 4, .h = 4, .pfFlags = 0x4, .fourCC = fcc("DXT1"), .caps2 = 0x200}, 8);
  CHECK(!parse_dds_layout(f.data(), f.size()));
  f = dds({.w = 4, .h = 4, .pfFlags = 0x4, .fourCC = fcc("DXT2")}, 16);
  CHECK(!parse_dds_layout(f.data(), f.size()));
  f = dds({.w = 4, .h = 4, .pfFlags = 0x40, .bits = 16, .r = 0xF800, .g = 0x7E0, .b = 0x1F}, 32);
  CHECK(!parse_dds_layout(f.data(), f.size()));
  CHECK(!parse_dds_layout(f.data(), 100));
}

// --- real textures ---------------------------------------------------------------------------------------------
// <dir>/fixtures.txt: one texture a line, "<name>\t<format>\t<texture file>\t<palette file or ->" (written by the
// data check script from the disc's archives, the name being modmap.dolphin_name's). Checks that the texture hash
// and the palette range + hash give that name.
static std::vector<uint8_t> read_file(const std::string& path) {
  std::ifstream in(path, std::ios::binary);
  return std::vector<uint8_t>((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
}

static void check_fixtures(const std::string& dir) {
  std::ifstream list(dir + "/fixtures.txt");
  std::string line;
  int n = 0;
  while (std::getline(list, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    size_t t1 = line.find('\t'), t2 = line.find('\t', t1 + 1), t3 = line.find('\t', t2 + 1);
    if (t3 == std::string::npos) continue;
    const std::string name = line.substr(0, t1);
    const uint32_t format = uint32_t(std::stoul(line.substr(t1 + 1, t2 - t1 - 1)));
    const auto tex = read_file(dir + "/" + line.substr(t2 + 1, t3 - t2 - 1));
    const std::string palName = line.substr(t3 + 1);
    const auto parsed = parse_name(name + ".png");
    CHECK(parsed.has_value());
    if (!parsed) continue;
    CHECK(xxh64(tex.data(), tex.size()) == parsed->textureHash);
    if (palName != "-") {
      const auto pal = read_file(dir + "/" + palName);
      const auto range = referenced_tlut_range(format, tex.data(), uint32_t(tex.size()), pal.size());
      CHECK(range.has_value());
      if (range) CHECK(xxh64(pal.data() + range->first, range->second) == parsed->tlutHash);
    }
    ++n;
  }
  std::printf("fixtures: %d real textures checked\n", n);
}

// --names <file>: every line a file name a pack holds; counts how many parse (a pack's names must all parse).
static void check_names(const std::string& path) {
  std::ifstream list(path);
  std::string line;
  int parsed = 0, failed = 0;
  while (std::getline(list, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line.find(".png") == std::string::npos) continue;
    if (parse_name(line)) {
      ++parsed;
    } else {
      ++failed;
      std::printf("  not parsed: %s\n", line.c_str());
    }
  }
  std::printf("names: %d parsed, %d not\n", parsed, failed);
  CHECK(failed == 0);
}

int main(int argc, char** argv) {
  test_names();
  test_tlut_range();
  test_mips();
  test_dds();
  for (int i = 1; i < argc; ++i) {
    const std::string arg = argv[i];
    if (arg == "--names" && i + 1 < argc) {
      check_names(argv[++i]);
    } else {
      check_fixtures(arg);
    }
  }
  std::printf("%d checks, %d failed\n", g_checks, g_failures);
  return g_failures == 0 ? 0 : 1;
}
