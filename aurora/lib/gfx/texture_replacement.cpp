#include "texture_replacement.hpp"

#include "../internal.hpp"
#include "../gx/gx.hpp"
#include "../webgpu/gpu.hpp"
#include <cstdio>
#include <fstream>

#include "dds_io.hpp"
#include "texture_convert.hpp"

#include <absl/container/flat_hash_map.h>
#include <absl/container/flat_hash_set.h>
#include <fmt/format.h>
#include <tracy/Tracy.hpp>

#include <algorithm>
#include <cstdlib>
#include <array>
#include <atomic>
#include <charconv>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <ctime>
#include <deque>
#include <iterator>
#include <filesystem>
#include <list>
#include <memory>
#include <mutex>
#include <optional>
#include <string_view>
#include <thread>
#include <vector>

#define BCDEC_IMPLEMENTATION
#include "../../extern/bcdec/bcdec.h"

#if defined(__linux__)
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>
#endif

#include "texture_upscale.hpp"

#include "png_io.hpp"
#include "../fs_helper.hpp"

using namespace aurora::gx;
using aurora::webgpu::g_device;

namespace aurora::gfx::texture_replacement {
Module Log("aurora::gfx::texture_replacement");

struct RuntimeTextureKey {
  uint64_t textureHash = 0;
  uint64_t tlutHash = 0;
  uint32_t width = 0;
  uint32_t height = 0;
  bool hasTlut = false;
  uint32_t format = 0;

  bool operator==(const RuntimeTextureKey& rhs) const = default;

  template <typename H>
  friend H AbslHashValue(H h, const RuntimeTextureKey& key) {
    return H::combine(std::move(h), key.textureHash, key.tlutHash, key.width, key.height, key.hasTlut, key.format);
  }
};

struct TlutMetadata {
  uint32_t size = 0;
  uint32_t format = 0;
  uint16_t entries = 0;
  bool valid = false;
  // Object the palette was registered from. GXLoadTlut consumes the registration, so this is what
  // lets the same object be loaded into more than one hardware slot.
  const GXTlutObj* source = nullptr;
  ByteBuffer data;
};

struct CachedReplacement {
  gfx::TextureHandle handle;
  uint64_t bytes = 0;
  std::list<RuntimeTextureKey>::iterator lruIt;
};

struct ReplacementIndexEntry {
  std::filesystem::path path;
};

absl::flat_hash_map<RuntimeTextureKey, ReplacementIndexEntry> s_replacementIndex;
absl::flat_hash_map<RuntimeTextureKey, CachedReplacement> s_replacementCache;
absl::flat_hash_set<RuntimeTextureKey> s_failedKeys;
absl::flat_hash_set<RuntimeTextureKey> s_reportedMisses;
absl::flat_hash_map<const GXTlutObj*, TlutMetadata> s_pendingTluts;
std::array<TlutMetadata, MaxTluts> s_loadedTluts{};
std::list<RuntimeTextureKey> s_replacementLru;
std::filesystem::path s_replacementRoot;
std::filesystem::path s_dumpRoot;
uint64_t s_replacementCacheBytes = 0;
constexpr uint64_t kReplacementCacheBudgetBytes = 4294967296; // 4GB, reasonable for modern hardware?
// With HD Textures on, every texture gets a 4x-sized replacement: keep fewer of them on the GPU.
constexpr uint64_t kHdReplacementCacheBudgetBytes = 384ull << 20;

// AURORA_REPLACEMENT_CACHE_MB: a smaller budget on a phone with little RAM (set by the app).
uint64_t replacement_budget() noexcept {
  static const uint64_t s_override = [] {
    const char* v = std::getenv("AURORA_REPLACEMENT_CACHE_MB");
    const long long mb = v != nullptr ? std::atoll(v) : 0;
    return mb > 0 ? static_cast<uint64_t>(mb) << 20 : 0;
  }();
  const uint64_t budget =
      g_config.hdTextureMode != 0 ? kHdReplacementCacheBudgetBytes : kReplacementCacheBudgetBytes;
  return s_override != 0 ? std::min(budget, s_override) : budget;
}

// AURORA_REPLACEMENT_MAX_SCALE: a replacement more than N times its texture's size is halved as it loads
// until it is at most N times (the app's Texture Size; packs at 4x-16x fill a phone's RAM). 0: as the file is.
uint32_t replacement_max_scale() noexcept {
  static const uint32_t s_scale = [] {
    const char* v = std::getenv("AURORA_REPLACEMENT_MAX_SCALE");
    const long n = v != nullptr ? std::atol(v) : 0;
    return n > 0 ? static_cast<uint32_t>(n) : 0u;
  }();
  return s_scale;
}

// --- HD Textures (live): upscale on a background thread, save to hd-cache, index when done -------

std::string format_replacement_filename(const RuntimeTextureKey& key);

struct HdJob {
  RuntimeTextureKey key;
  std::vector<uint8_t> rgba;
  uint32_t width = 0, height = 0, mips = 1;
  bool wrapS = false, wrapT = false;
};

std::filesystem::path s_hdRoot;
std::mutex s_hdMutex;
std::condition_variable s_hdWake;
std::deque<HdJob> s_hdQueue;  // guarded by s_hdMutex
std::vector<std::pair<RuntimeTextureKey, std::filesystem::path>> s_hdDone;  // guarded by s_hdMutex
std::atomic<bool> s_hdHasDone{false};
std::atomic<uint64_t> s_hdDiskBytes{0};
std::atomic<uint32_t> s_hdMade{0};
bool s_hdStop = false;  // guarded by s_hdMutex
std::thread s_hdThread;
constexpr size_t kHdMaxQueued = 128;

// The renderer looks textures up each time its own caches miss (hundreds a second in a battle), and
// the key hashes the whole texture. The caller's content digest stands in for that hash until the
// index changes, i.e. until an HD texture is finished.
struct LookupMemoKey {
  uint64_t digest = 0;
  uint64_t tlutDigest = 0;
  uint32_t size = 0;
  uint32_t width = 0;
  uint32_t height = 0;
  uint32_t format = 0;

  bool operator==(const LookupMemoKey& rhs) const = default;
  template <typename H>
  friend H AbslHashValue(H h, const LookupMemoKey& key) {
    return H::combine(std::move(h), key.digest, key.tlutDigest, key.size, key.width, key.height, key.format);
  }
};
struct LookupMemo {
  uint32_t generation = 0;
  bool found = false;
  RuntimeTextureKey key;
};
absl::flat_hash_map<LookupMemoKey, LookupMemo> s_lookupMemo;
uint32_t s_indexGeneration = 0;
constexpr size_t kLookupMemoMax = 16384;

uint64_t hd_disk_budget() noexcept {
  return static_cast<uint64_t>(g_config.hdCacheMegabytes != 0 ? g_config.hdCacheMegabytes : 1024) << 20;
}

void hd_worker() noexcept {
#if defined(__linux__)
  // Below the game's threads: it only fills in textures, the game must not wait on it.
  setpriority(PRIO_PROCESS, static_cast<id_t>(syscall(SYS_gettid)), 10);
#endif
  for (;;) {
    HdJob job;
    {
      std::unique_lock lock(s_hdMutex);
      s_hdWake.wait(lock, [] { return s_hdStop || !s_hdQueue.empty(); });
      if (s_hdStop) return;
      job = std::move(s_hdQueue.front());
      s_hdQueue.pop_front();
    }
    if (s_hdDiskBytes.load() >= hd_disk_budget()) continue;

    std::vector<uint8_t> level =
        texture_upscale::upscale2x(job.rgba.data(), job.width, job.height, job.wrapS, job.wrapT);
    uint32_t w = job.width * 2, h = job.height * 2;
    auto base = s_hdRoot / format_replacement_filename(job.key);
    base.replace_extension(".png");
    // One more level than the game's, so the smallest matches it; written before the base image,
    // which is what the index looks for, so a half-written set is never picked up.
    std::vector<std::pair<std::filesystem::path, std::vector<uint8_t>>> levels;
    const auto stem = fs_path_to_string(base.stem());
    uint64_t bytes = 0;
    bool ok = true;
    {
      std::vector<uint8_t> cur = level;
      uint32_t cw = w, ch = h;
      for (uint32_t mip = 1; mip <= job.mips && (cw > 1 || ch > 1); ++mip) {
        cur = texture_upscale::half(cur.data(), cw, ch);
        cw = std::max(cw / 2, 1u);
        ch = std::max(ch / 2, 1u);
        const auto path = s_hdRoot / fmt::format("{}_mip{}.png", stem, mip);
        ok = ok && png::write_rgba8_png(path, cw, ch, cur.data());
        std::error_code ec;
        bytes += std::filesystem::file_size(path, ec);
      }
    }
    ok = ok && png::write_rgba8_png(base, w, h, level.data());
    if (!ok) continue;
    std::error_code ec;
    bytes += std::filesystem::file_size(base, ec);
    s_hdDiskBytes += bytes;
    const uint32_t made = ++s_hdMade;
    if (made % 50 == 0) {
      Log.info("hd textures: {} made this session, cache {} MB", made, s_hdDiskBytes.load() >> 20);
    }
    {
      std::lock_guard lock(s_hdMutex);
      s_hdDone.emplace_back(job.key, base);
    }
    s_hdHasDone = true;
  }
}
constexpr uint64_t kReplacementWildcardTextureHash = 0xFFFFFFFFFFFFFFFFull;
constexpr uint64_t kReplacementWildcardTlutHash = 0xFFFFFFFFFFFFFFFEull;

bool iequals_ascii(std::string_view lhs, std::string_view rhs) noexcept {
  if (lhs.size() != rhs.size()) {
    return false;
  }
  for (size_t i = 0; i < lhs.size(); ++i) {
    if (std::tolower(static_cast<unsigned char>(lhs[i])) != std::tolower(static_cast<unsigned char>(rhs[i]))) {
      return false;
    }
  }
  return true;
}

bool is_relative_to(const std::filesystem::path& path, const std::filesystem::path& root) noexcept {
  if (root.empty()) {
    return false;
  }
  auto pathIt = path.begin();
  auto rootIt = root.begin();
  for (; rootIt != root.end(); ++rootIt, ++pathIt) {
    if (pathIt == path.end() || !iequals_ascii(fs_path_to_string(*pathIt), fs_path_to_string(*rootIt))) {
      return false;
    }
  }
  return true;
}

bool is_sidecar_mip(std::string_view stem) noexcept {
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

std::optional<uint64_t> parse_hex(std::string_view text) noexcept {
  if (text.empty()) {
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

std::optional<uint32_t> parse_u32(std::string_view text, int base = 10) noexcept {
  if (text.empty()) {
    return std::nullopt;
  }

  uint32_t value = 0;
  const auto* begin = text.data();
  const auto* end = begin + text.size();
  const auto [ptr, ec] = std::from_chars(begin, end, value, base);
  if (ec != std::errc{} || ptr != end) {
    return std::nullopt;
  }
  return value;
}

std::optional<std::pair<uint32_t, uint32_t>> parse_dimensions(std::string_view text) noexcept {
  const size_t sep = text.find('x');
  if (sep == std::string_view::npos) {
    return std::nullopt;
  }

  const auto width = parse_u32(text.substr(0, sep));
  const auto height = parse_u32(text.substr(sep + 1));
  if (!width.has_value() || !height.has_value()) {
    return std::nullopt;
  }
  return std::pair{*width, *height};
}

uint32_t texture_base_level_size(const GXTexObj_& obj) noexcept {
  switch (obj.format()) {
  case GX_TF_R8_PC:
    return obj.width() * obj.height();
  case GX_TF_RGBA8_PC:
    return obj.width() * obj.height() * 4;
  default:
    return GXGetTexBufferSize(obj.width(), obj.height(), obj.format(), false, 0);
  }
}

// The palette the draw actually uses, set by find_replacement(obj, tlut). Basara repoints one palette
// buffer for many textures (GXInitTlutObjData) and loads model palettes from display lists, so the
// mirror filled by register_tlut/load_tlut is empty or stale for its 3D textures.
thread_local const GXTlutObj_* s_drawTlut = nullptr;
thread_local TlutMetadata s_drawTlutMeta;

const TlutMetadata* active_tlut(const GXTexObj_& obj) noexcept {
  if (!is_palette_format(obj.format())) {
    return nullptr;
  }
  if (s_drawTlut != nullptr && s_drawTlut->data != nullptr && s_drawTlut->numEntries != 0) {
    const size_t sz = static_cast<size_t>(s_drawTlut->numEntries) * 2;
    if (s_drawTlutMeta.data.size() != sz) {
      s_drawTlutMeta.data = ByteBuffer{sz};
    }
    std::memcpy(s_drawTlutMeta.data.data(), s_drawTlut->data, sz);
    s_drawTlutMeta.size = static_cast<uint32_t>(sz);
    s_drawTlutMeta.format = static_cast<uint32_t>(s_drawTlut->format);
    s_drawTlutMeta.entries = s_drawTlut->numEntries;
    s_drawTlutMeta.valid = true;
    return &s_drawTlutMeta;
  }
  if (obj.tlut >= s_loadedTluts.size() || !s_loadedTluts[obj.tlut].valid) {
    return nullptr;
  }
  return &s_loadedTluts[obj.tlut];
}

// The hash of the palette entries a CI texture's indices reach (Dolphin's palette hash), from the
// texture's base level and the whole palette.
std::optional<uint64_t> referenced_tlut_hash(uint32_t format, const uint8_t* textureData, uint32_t textureSize,
                                             const uint8_t* tlutData, size_t tlutDataSize) noexcept {
  uint32_t minIndex = 0xffff;
  uint32_t maxIndex = 0;
  switch (format) {
  case GX_TF_C4:
    for (uint32_t i = 0; i < textureSize; ++i) {
      const uint32_t lowNibble = textureData[i] & 0xf;
      const uint32_t highNibble = textureData[i] >> 4;
      minIndex = std::min({minIndex, lowNibble, highNibble});
      maxIndex = std::max({maxIndex, lowNibble, highNibble});
    }
    break;
  case GX_TF_C8:
    for (uint32_t i = 0; i < textureSize; ++i) {
      const uint32_t index = textureData[i];
      minIndex = std::min(minIndex, index);
      maxIndex = std::max(maxIndex, index);
    }
    break;
  case GX_TF_C14X2:
    for (uint32_t i = 0; i + sizeof(uint16_t) <= textureSize; i += sizeof(uint16_t)) {
      uint16_t value = 0;
      std::memcpy(&value, textureData + i, sizeof(value));
      const uint32_t index = bswap(value) & 0x3fff;
      minIndex = std::min(minIndex, index);
      maxIndex = std::max(maxIndex, index);
    }
    break;
  default:
    return std::nullopt;
  }

  size_t tlutSize = 2 * (static_cast<size_t>(maxIndex) + 1 - minIndex);
  const size_t tlutOffset = 2 * static_cast<size_t>(minIndex);
  if (tlutOffset + tlutSize > tlutDataSize) {
    return std::nullopt;
  }
  return XXH64(tlutData + tlutOffset, tlutSize, 0);
}

std::optional<uint64_t> compute_referenced_tlut_hash(const GXTexObj_& obj) noexcept {
  const TlutMetadata* active = active_tlut(obj);
  if (active == nullptr) {
    return std::nullopt;
  }

  const auto& tlut = *active;
  const uint32_t textureSize = texture_base_level_size(obj);
  const auto* textureData = static_cast<const uint8_t*>(obj.data);
  if (!tlut.valid || textureData == nullptr || textureSize == 0) {
    return std::nullopt;
  }
  return referenced_tlut_hash(obj.format(), textureData, textureSize, tlut.data.data(), tlut.data.size());
}

const TlutMetadata* get_loaded_tlut(const GXTexObj_& obj) noexcept { return active_tlut(obj); }

bool ensure_directory(const std::filesystem::path& dir) noexcept {
  std::error_code ec;
  std::filesystem::create_directories(dir, ec);
  return !ec;
}

RuntimeTextureKey build_runtime_key(const GXTexObj_& obj) noexcept {
  RuntimeTextureKey key{
      .width = obj.width(),
      .height = obj.height(),
      .hasTlut = is_palette_format(obj.format()),
      .format = obj.format(),
  };

  const uint32_t textureSize = texture_base_level_size(obj);
  if (obj.data != nullptr && textureSize != 0) {
    key.textureHash = XXH64(obj.data, textureSize, 0);
  }
  if (key.hasTlut) {
    key.tlutHash = compute_referenced_tlut_hash(obj).value_or(0);
  }
  return key;
}

std::string format_replacement_filename(const RuntimeTextureKey& key) {
  if (key.hasTlut) {
    return fmt::format("tex1_{}x{}_{:016x}_{:016x}_{}.dds", key.width, key.height,
                       key.textureHash, key.tlutHash, key.format);
  }
  return fmt::format("tex1_{}x{}_{:016x}_{}.dds", key.width, key.height, key.textureHash, key.format);
}

std::optional<RuntimeTextureKey> parse_replacement_filename(std::string_view filename) noexcept {
  const size_t dot = filename.rfind('.');
  if (dot == std::string_view::npos) {
    return std::nullopt;
  }

  if (!iequals_ascii(filename.substr(dot), ".dds") && !iequals_ascii(filename.substr(dot), ".png")) {
    return std::nullopt;
  }

  const std::string_view stem = filename.substr(0, dot);
  constexpr std::string_view prefix = "tex1_";
  if (!stem.starts_with(prefix)) {
    return std::nullopt;
  }

  std::array<std::string_view, 6> parts{};
  size_t partCount = 0;
  size_t offset = 0;
  bool consumedAll = false;
  while (offset <= stem.size() && partCount < parts.size()) {
    const size_t next = stem.find('_', offset);
    parts[partCount++] = stem.substr(offset, next == std::string_view::npos ? stem.size() - offset : next - offset);
    if (next == std::string_view::npos) {
      consumedAll = true;
      break;
    }
    offset = next + 1;
  }
  if (!consumedAll || partCount < 4 || partCount > 6 || parts[0] != "tex1") {
    return std::nullopt;
  }

  const auto dimensions = parse_dimensions(parts[1]);
  if (!dimensions.has_value()) {
    return std::nullopt;
  }

  size_t index = 2;
  if (parts[index] == "m") {
    ++index;
  }

  size_t remaining = partCount - index;
  if (remaining != 2 && remaining != 3) {
    return std::nullopt;
  }

  uint64_t textureHash = 0;
  if (parts[index] == "$") {
    textureHash = kReplacementWildcardTextureHash;
  } else {
    const auto parsedTex = parse_hex(parts[index]);
    if (!parsedTex.has_value()) {
      return std::nullopt;
    }
    textureHash = *parsedTex;
  }

  auto formatPart = parts[partCount - 1];
  if (formatPart == "arb") {
    formatPart = parts[partCount - 2];
    remaining -= 1;
  }
  const auto format = parse_u32(formatPart);
  if (!format.has_value()) {
    return std::nullopt;
  }

  uint64_t tlutHash = 0;
  const bool hasTlut = remaining == 3;
  if (hasTlut) {
    const std::string_view tlutPart = parts[index + 1];
    if (tlutPart == "$") {
      tlutHash = kReplacementWildcardTlutHash;
    } else {
      const auto parsedTlutHash = parse_hex(tlutPart);
      if (!parsedTlutHash.has_value()) {
        return std::nullopt;
      }
      tlutHash = *parsedTlutHash;
    }
  }

  return RuntimeTextureKey{
      .textureHash = textureHash,
      .tlutHash = tlutHash,
      .width = dimensions->first,
      .height = dimensions->second,
      .hasTlut = hasTlut,
      .format = *format,
  };
}

// Picks the decoder from the file's first bytes, not its extension: many Dolphin packs ship PNG
// files renamed to .dds (Dolphin decodes by content), and an upper-case .PNG is still a PNG.
static std::optional<ConvertedTexture> load_texture_file(const std::filesystem::path& path) {
  unsigned char magic[4]{};
  {
    std::ifstream file(path, std::ios::binary);
    file.read(reinterpret_cast<char*>(magic), sizeof(magic));
  }
  if (magic[0] == 0x89 && magic[1] == 'P' && magic[2] == 'N' && magic[3] == 'G') {
    return png::load_png_file(path);
  }
  if (magic[0] == 'D' && magic[1] == 'D' && magic[2] == 'S' && magic[3] == ' ') {
    return dds::load_dds_file(path);
  }
  Log.warn("texture replacement is neither PNG nor DDS (JPEG?), skipped: {}", fs_path_to_string(path));
  return std::nullopt;
}

constexpr bool isUnsupportedTextureFormat(const ConvertedTexture& texture) {
  switch (texture.format) {
  case wgpu::TextureFormat::BC1RGBAUnorm:
  case wgpu::TextureFormat::BC1RGBAUnormSrgb:
  case wgpu::TextureFormat::BC2RGBAUnorm:
  case wgpu::TextureFormat::BC2RGBAUnormSrgb:
  case wgpu::TextureFormat::BC3RGBAUnorm:
  case wgpu::TextureFormat::BC3RGBAUnormSrgb:
  case wgpu::TextureFormat::BC4RUnorm:
  case wgpu::TextureFormat::BC4RSnorm:
  case wgpu::TextureFormat::BC5RGUnorm:
  case wgpu::TextureFormat::BC5RGSnorm:
  case wgpu::TextureFormat::BC6HRGBUfloat:
  case wgpu::TextureFormat::BC6HRGBFloat:
  case wgpu::TextureFormat::BC7RGBAUnorm:
  case wgpu::TextureFormat::BC7RGBAUnormSrgb:
    return !webgpu::g_bcTexturesSupported;
  default:
    return false;
  }
}

// GPUs without BC (most Mali, Qualcomm's own driver): the blocks are decoded to RGBA8 here, on the
// loader thread, so a DDS pack still shows there (at 8x BC1's memory, 4x BC3/BC7's). BC6H (float)
// is left out.
static std::optional<ConvertedTexture> decode_bc(const ConvertedTexture& in) noexcept {
  using F = wgpu::TextureFormat;
  uint32_t blockSize = 16;
  switch (in.format) {
  case F::BC1RGBAUnorm:
  case F::BC4RUnorm:
    blockSize = 8;
    break;
  case F::BC2RGBAUnorm:
  case F::BC3RGBAUnorm:
  case F::BC5RGUnorm:
  case F::BC7RGBAUnorm:
    break;
  default:
    return std::nullopt;
  }
  uint64_t inSize = 0;
  uint64_t outSize = 0;
  for (uint32_t m = 0; m < in.mips; ++m) {
    const uint32_t w = std::max(in.width >> m, 1u);
    const uint32_t h = std::max(in.height >> m, 1u);
    inSize += static_cast<uint64_t>((w + 3) / 4) * ((h + 3) / 4) * blockSize;
    outSize += static_cast<uint64_t>(w) * h * 4;
  }
  if (in.data.size() < inSize) {
    return std::nullopt;
  }
  ByteBuffer out{static_cast<size_t>(outSize)};
  const uint8_t* src = in.data.data();
  uint8_t* dst = out.data();
  uint8_t block[4 * 4 * 4];
  uint8_t channels[4 * 4 * 2];
  for (uint32_t m = 0; m < in.mips; ++m) {
    const uint32_t w = std::max(in.width >> m, 1u);
    const uint32_t h = std::max(in.height >> m, 1u);
    for (uint32_t by = 0; by < h; by += 4) {
      for (uint32_t bx = 0; bx < w; bx += 4) {
        switch (in.format) {
        case F::BC1RGBAUnorm:
          bcdec_bc1(src, block, 16);
          break;
        case F::BC2RGBAUnorm:
          bcdec_bc2(src, block, 16);
          break;
        case F::BC3RGBAUnorm:
          bcdec_bc3(src, block, 16);
          break;
        case F::BC7RGBAUnorm:
          bcdec_bc7(src, block, 16);
          break;
        case F::BC4RUnorm:  // sampled as (r, 0, 0, 1)
          bcdec_bc4(src, channels, 4);
          for (int i = 0; i < 16; ++i) {
            block[i * 4] = channels[i];
            block[i * 4 + 1] = 0;
            block[i * 4 + 2] = 0;
            block[i * 4 + 3] = 255;
          }
          break;
        default:  // BC5: (r, g, 0, 1)
          bcdec_bc5(src, channels, 8);
          for (int i = 0; i < 16; ++i) {
            block[i * 4] = channels[i * 2];
            block[i * 4 + 1] = channels[i * 2 + 1];
            block[i * 4 + 2] = 0;
            block[i * 4 + 3] = 255;
          }
          break;
        }
        src += blockSize;
        const uint32_t cw = std::min(4u, w - bx);
        const uint32_t ch = std::min(4u, h - by);
        for (uint32_t y = 0; y < ch; ++y) {
          std::memcpy(dst + (static_cast<size_t>(by + y) * w + bx) * 4, block + y * 16, cw * 4);
        }
      }
    }
    dst += static_cast<size_t>(w) * h * 4;
  }
  return ConvertedTexture{
      .format = F::RGBA8Unorm,
      .width = in.width,
      .height = in.height,
      .mips = in.mips,
      .data = std::move(out),
      .hasArbitraryMips = in.hasArbitraryMips,
  };
}

static std::optional<ConvertedTexture> load_replacement_levels(const ReplacementIndexEntry& entry) noexcept {
  auto base = load_texture_file(entry.path);
  if (!base.has_value()) {
    Log.warn("texture_replacement: failed to load texture {}", fs_path_to_string(entry.path));
    return std::nullopt;
  }

  std::vector<ConvertedTexture> more;
  std::error_code ec;
  for (uint32_t mipLevel = 1;; ++mipLevel) {
    const auto mipPath = entry.path.parent_path() / fmt::format("{}_mip{}{}", fs_path_to_string(entry.path.stem()), mipLevel, fs_path_to_string(entry.path.extension()));
    if (!std::filesystem::is_regular_file(mipPath, ec)) {
      break;
    }

    auto lvl = load_texture_file(mipPath);
    const uint32_t ew = std::max(base->width >> mipLevel, 1u);
    const uint32_t eh = std::max(base->height >> mipLevel, 1u);
    const bool ok = lvl.has_value() && lvl->format == base->format && lvl->width == ew && lvl->height == eh;
    if (!ok) {
      if (!lvl.has_value()) {
        Log.warn("texture_replacement: could not load mip {}", fs_path_to_string(mipPath));
      } else {
        Log.warn("texture_replacement: expected {}x{} for mip {}, got {}x{}", ew, eh, fs_path_to_string(mipPath),
                 lvl->width, lvl->height);
      }

      break;
    }
    more.push_back(std::move(*lvl));
  }

  if (more.empty()) {
    return base;
  }

  const uint32_t mips = 1u + static_cast<uint32_t>(more.size());
  const uint64_t n = calc_texture_size(base->format, base->width, base->height, mips);
  if (n == 0) {
    return std::nullopt;
  }

  ByteBuffer blob{static_cast<size_t>(n)};
  uint8_t* const dst = blob.data();
  uint64_t o = 0;
  const auto append = [&](const ByteBuffer& d) noexcept -> bool {
    if (o + d.size() > n) {
      return false;
    }
    std::memcpy(dst + o, d.data(), d.size());
    o += d.size();
    return true;
  };
  if (!append(base->data)) {
    return std::nullopt;
  }
  for (const auto& mip : more) {
    if (!append(mip.data)) {
      return std::nullopt;
    }
  }
  if (o != n) {
    return std::nullopt;
  }

  return ConvertedTexture{
      .format = base->format,
      .width = base->width,
      .height = base->height,
      .mips = mips,
      .data = std::move(blob),
  };
}

// Halves an RGBA8 replacement (a box filter, the colours weighted by alpha so transparent pixels leave no
// dark fringe) until it is at most replacement_max_scale() times the game's texture. Files with their own
// mips and BC textures the GPU takes as they are keep their size.
static void shrink_to_max_scale(ConvertedTexture& tex, const RuntimeTextureKey& key) noexcept {
  const uint32_t scale = replacement_max_scale();
  if (scale == 0 || tex.mips != 1 || tex.format != wgpu::TextureFormat::RGBA8Unorm) {
    return;
  }
  const uint64_t maxW = uint64_t{key.width} * scale, maxH = uint64_t{key.height} * scale;
  while ((tex.width > maxW || tex.height > maxH) && tex.width >= 2 && tex.height >= 2) {
    const uint32_t w = tex.width / 2, h = tex.height / 2;
    const size_t stride = size_t{tex.width} * 4;
    ByteBuffer out{size_t{w} * h * 4};
    uint8_t* dst = out.data();
    for (uint32_t y = 0; y < h; ++y) {
      const uint8_t* r0 = tex.data.data() + size_t{y} * 2 * stride;
      const uint8_t* r1 = r0 + stride;
      for (uint32_t x = 0; x < w; ++x, dst += 4) {
        const uint8_t* p[4] = {r0 + size_t{x} * 8, r0 + size_t{x} * 8 + 4, r1 + size_t{x} * 8, r1 + size_t{x} * 8 + 4};
        const uint32_t a = p[0][3] + p[1][3] + p[2][3] + p[3][3];
        for (int c = 0; c < 3; ++c) {
          dst[c] = a != 0 ? static_cast<uint8_t>((p[0][c] * p[0][3] + p[1][c] * p[1][3] + p[2][c] * p[2][3] +
                                                  p[3][c] * p[3][3] + a / 2) / a)
                          : static_cast<uint8_t>((p[0][c] + p[1][c] + p[2][c] + p[3][c] + 2) / 4);
        }
        dst[3] = static_cast<uint8_t>((a + 2) / 4);
      }
    }
    tex.width = w;
    tex.height = h;
    tex.data = std::move(out);
  }
}

std::optional<ConvertedTexture> load_replacement(const RuntimeTextureKey& key,
                                                 const ReplacementIndexEntry& entry) noexcept {
  auto texture = load_replacement_levels(entry);
  if (texture.has_value() && isUnsupportedTextureFormat(*texture)) {
    auto decoded = decode_bc(*texture);
    if (!decoded.has_value()) {
      Log.warn("texture_replacement: failed to load texture {} due to unsupported format: {}",
               fs_path_to_string(entry.path), static_cast<uint32_t>(texture->format));
    }
    texture = std::move(decoded);
  }
  if (texture.has_value()) {
    shrink_to_max_scale(*texture, key);
  }
  return texture;
}

void touch_cached_replacement(decltype(s_replacementCache)::iterator it) noexcept {
  if (it->second.lruIt != s_replacementLru.begin()) {
    s_replacementLru.splice(s_replacementLru.begin(), s_replacementLru, it->second.lruIt);
    it->second.lruIt = s_replacementLru.begin();
  }
}

void evict_replacement_cache_if_needed() noexcept {
  while (s_replacementCacheBytes > replacement_budget() && !s_replacementLru.empty()) {
    const RuntimeTextureKey key = s_replacementLru.back();
    s_replacementLru.pop_back();

    const auto it = s_replacementCache.find(key);
    if (it == s_replacementCache.end()) {
      continue;
    }

    const uint64_t entryBytes = it->second.bytes;
    s_replacementCache.erase(it);
    s_replacementCacheBytes -= std::min(s_replacementCacheBytes, entryBytes);
  }
}

// `recursive` false: only the files directly in `root` (the loose files beside the pack folders).
void index_folder(const std::filesystem::path& root, bool recursive = true) noexcept {
  std::error_code ec;
  for (std::filesystem::recursive_directory_iterator it(
           root,
           std::filesystem::directory_options::skip_permission_denied |
               std::filesystem::directory_options::follow_directory_symlink,
           ec);
       it != std::filesystem::recursive_directory_iterator(); it.increment(ec)) {
    if (ec) {
      break;
    }
    if (!recursive && it->is_directory()) {
      it.disable_recursion_pending();
      continue;
    }

    if (!it->is_regular_file()) {
      continue;
    }

    const auto& path = it->path();

    if (is_relative_to(path, s_dumpRoot)) {
      continue;
    }

    if (!iequals_ascii(fs_path_to_string(path.extension()), ".dds") && !iequals_ascii(fs_path_to_string(path.extension()), ".png")) {
      continue;
    }

    if (is_sidecar_mip(fs_path_to_string(path.stem()))) {
      continue;
    }

    const auto parsed = parse_replacement_filename(fs_path_to_string(path.filename()));
    if (!parsed.has_value()) {
      continue;
    }

    s_replacementIndex.try_emplace(*parsed, path);
  }
}

// "2026-11-28_10-15-30", local time: the Snapshot_ and Session_ folder names.
std::string local_stamp() {
  const std::time_t now = std::time(nullptr);
  std::tm tm{};
#if defined(_WIN32)
  localtime_s(&tm, &now);
#else
  localtime_r(&now, &tm);
#endif
  char text[32];
  std::strftime(text, sizeof(text), "%Y-%m-%d_%H-%M-%S", &tm);
  return text;
}

// Where this run's dumps go: the Dump folder, or with AURORA_DUMP_SESSION=1 (Settings > Textures >
// Session Folders) Dump/Session_<start>, so one folder holds only what one session showed. Made at the
// first dump. Everything under the Dump folder stays out of the index and in the app's "seen" check.
std::filesystem::path s_dumpDir;
bool s_dumpDirMade = false;  // renderer thread

// The texture folder and its Dump folder, set whether or not replacement is on: Save On-Screen Textures
// writes to the Dump folder either way.
void set_roots() noexcept {
  if (g_config.textureRoot != nullptr && *g_config.textureRoot != '\0') {
    s_replacementRoot = fs_path_from_string(g_config.textureRoot);
    s_dumpRoot = s_replacementRoot / "Dump";  // skipped by the index
  } else if (g_config.userPath != nullptr && g_config.cachePath != nullptr) {  // SDL_GetPrefPath can fail
    s_replacementRoot = fs_path_from_string(g_config.userPath) / "texture_replacements";
    s_dumpRoot = fs_path_from_string(g_config.cachePath) / "texture_dumps";
  }
  // AURORA_TEXTURE_DUMP_DIR (the app: Textures/Dump): also when textureRoot is the HD cache or unset
  // (Custom Textures off), so a snapshot still lands beside the dumps.
  if (const char* dump = std::getenv("AURORA_TEXTURE_DUMP_DIR"); dump != nullptr && *dump != '\0') {
    s_dumpRoot = fs_path_from_string(dump);
  }
  const char* session = std::getenv("AURORA_DUMP_SESSION");
  const bool perSession = session != nullptr && *session == '1' && !s_dumpRoot.empty();
  s_dumpDir = perSession ? s_dumpRoot / ("Session_" + local_stamp()) : s_dumpRoot;
}

// The packs as indexed, for Texture Creator Mode's watcher (one folder per line, "*" the loose files);
// guarded by s_reloadMutex.
std::mutex s_reloadMutex;
std::string s_watchList;

// The packs in g_config.texturePacks (all of the texture folder when null), then the HD cache.
void index_all() noexcept {
  if (g_config.texturePacks == nullptr) {
    index_folder(s_replacementRoot);
  } else {
    // One pack per line, in the player's order: the first indexed keeps a key (try_emplace).
    std::string_view packs = g_config.texturePacks;
    while (!packs.empty()) {
      const size_t end = packs.find('\n');
      const std::string_view line = packs.substr(0, end);
      packs = end == std::string_view::npos ? std::string_view{} : packs.substr(end + 1);
      if (line.empty()) {
        continue;
      }
      const size_t before = s_replacementIndex.size();
      if (line == "*") {
        index_folder(s_replacementRoot, false);
      } else {
        index_folder(fs_path_from_string(line));
      }
      Log.info("Texture pack {}: {} textures", line, s_replacementIndex.size() - before);
    }
  }
  // The HD cache, when it is not already inside the folder just indexed. Own packs come first.
  if (!s_hdRoot.empty() && !is_relative_to(s_hdRoot, s_replacementRoot) && ensure_directory(s_hdRoot)) {
    index_folder(s_hdRoot);
  }
  {
    std::lock_guard lock(s_reloadMutex);
    s_watchList = g_config.texturePacks != nullptr ? g_config.texturePacks : fs_path_to_string(s_replacementRoot);
  }

  Log.info("Indexed {} texture replacements", s_replacementIndex.size());
}

void build_index() noexcept {
  if (!g_config.allowTextureReplacements) {
    return;
  }

  if (g_config.hdTextureMode != 0) {
    s_hdRoot = g_config.hdCacheRoot != nullptr && *g_config.hdCacheRoot != '\0'
                   ? fs_path_from_string(g_config.hdCacheRoot)
                   : s_replacementRoot / "HD-Cache";
  }

  if (!ensure_directory(s_replacementRoot)) {
    return;
  }
  if (g_config.allowTextureDumps && !ensure_directory(s_dumpRoot)) {
    return;
  }

  index_all();
}

const ReplacementIndexEntry* find_replacement_path(const RuntimeTextureKey& key) noexcept {
  if (const auto it = s_replacementIndex.find(key); it != s_replacementIndex.end()) {
    return &it->second;
  }

  if (key.hasTlut) {
    RuntimeTextureKey tlutWildcardKey = key;
    tlutWildcardKey.tlutHash = kReplacementWildcardTlutHash;
    if (const auto it = s_replacementIndex.find(tlutWildcardKey); it != s_replacementIndex.end()) {
      return &it->second;
    }
  }

  RuntimeTextureKey textureWildcardKey = key;
  textureWildcardKey.textureHash = kReplacementWildcardTextureHash;
  if (const auto it = s_replacementIndex.find(textureWildcardKey); it != s_replacementIndex.end()) {
    return &it->second;
  }

  return nullptr;
}

const gfx::TextureHandle* find_cached_replacement(const RuntimeTextureKey& key) noexcept {
  const auto cached = s_replacementCache.find(key);
  if (cached == s_replacementCache.end()) {
    return nullptr;
  }

  touch_cached_replacement(cached);
  return &cached->second.handle;
}

gfx::TextureHandle make_replacement_texture(const RuntimeTextureKey& key,
                                            const std::optional<ConvertedTexture>& replacement) noexcept {
  if (!replacement.has_value()) {
    s_failedKeys.insert(key);
    return {};
  }

  const auto label = fmt::format("TextureReplacement {}", format_replacement_filename(key));
  const wgpu::Extent3D size{
      .width = replacement->width,
      .height = replacement->height,
      .depthOrArrayLayers = 1,
  };
  const wgpu::TextureDescriptor textureDescriptor{
      .label = label.c_str(),
      .usage = wgpu::TextureUsage::TextureBinding | wgpu::TextureUsage::CopyDst,
      .dimension = wgpu::TextureDimension::e2D,
      .size = size,
      .format = replacement->format,
      .mipLevelCount = replacement->mips,
      .sampleCount = 1,
  };
  auto texture = g_device.CreateTexture(&textureDescriptor);
  const auto viewLabel = fmt::format("{} view", label);
  const wgpu::TextureViewDescriptor textureViewDescriptor{
      .label = viewLabel.c_str(),
      .format = replacement->format,
      .dimension = wgpu::TextureViewDimension::e2D,
      .mipLevelCount = replacement->mips,
  };
  auto textureView = texture.CreateView(&textureViewDescriptor);
  auto handle = std::make_shared<gfx::TextureRef>(std::move(texture), std::move(textureView), wgpu::TextureView{}, size,
                                                  replacement->format, replacement->mips, gfx::InvalidTextureFormat);
  handle->isReplacement = true;
  gfx::write_texture(*handle, replacement->data);
  return handle;
}

gfx::TextureHandle load_replacement_texture(const RuntimeTextureKey& key, const ReplacementIndexEntry& entry) noexcept {
  return make_replacement_texture(key, load_replacement(key, entry));
}

void cache_replacement(const RuntimeTextureKey& key, const gfx::TextureHandle& handle) noexcept;

// --- Loading replacement files off the renderer thread ---------------------------------------------
// A PNG of an HD texture takes 30-45 ms to decode on a phone; decoded here instead, the game keeps
// drawing the original texture until the file is ready and the next lookup uploads it.
struct LoadJob {
  RuntimeTextureKey key;
  ReplacementIndexEntry entry;
  uint32_t epoch = 0;  // s_loadEpoch when queued
};
struct LoadDone {
  RuntimeTextureKey key;
  std::optional<ConvertedTexture> texture;
  uint32_t epoch = 0;
};
std::mutex s_loadMutex;
std::condition_variable s_loadWake;
std::deque<LoadJob> s_loadQueue;    // guarded by s_loadMutex
std::vector<LoadDone> s_loadDone;   // guarded by s_loadMutex
std::atomic<bool> s_loadHasDone{false};
bool s_loadStop = false;  // guarded by s_loadMutex
std::thread s_loadThread;
absl::flat_hash_set<RuntimeTextureKey> s_loadPending;  // renderer thread only
// Renderer thread: a Reload Textures moves it on, and a file read for the index before is not uploaded.
uint32_t s_loadEpoch = 0;
constexpr size_t kMaxUploadsPerLookup = 2;

// Textures/Loaded.txt: one line per replacement the game loaded this session ("ok" or "fail", a tab,
// the file's path under the texture folder). The launcher's Textures tab reads it to show what is
// really in use. Loader thread only; rewritten at the first load of each session.
void note_loaded(const std::filesystem::path& path, bool ok) noexcept {
  static FILE* s_file = nullptr;
  static bool s_tried = false;
  if (!s_tried) {
    s_tried = true;
    s_file = std::fopen(fs_path_to_string(s_replacementRoot / "Loaded.txt").c_str(), "w");
  }
  if (s_file == nullptr) return;
  std::error_code ec;
  const auto rel = std::filesystem::relative(path, s_replacementRoot, ec);
  const std::string name = ec || rel.empty() ? fs_path_to_string(path) : fs_path_to_string(rel);
  std::fprintf(s_file, "%s\t%s\n", ok ? "ok" : "fail", name.c_str());
  std::fflush(s_file);
}

void load_worker() noexcept {
  for (;;) {
    LoadJob job;
    {
      std::unique_lock lock(s_loadMutex);
      s_loadWake.wait(lock, [] { return s_loadStop || !s_loadQueue.empty(); });
      if (s_loadStop) return;
      job = std::move(s_loadQueue.front());
      s_loadQueue.pop_front();
    }
    auto converted = load_replacement(job.key, job.entry);
    note_loaded(job.entry.path, converted.has_value());
    {
      std::lock_guard lock(s_loadMutex);
      s_loadDone.push_back(LoadDone{job.key, std::move(converted), job.epoch});
    }
    s_loadHasDone = true;
  }
}

void queue_load(const RuntimeTextureKey& key, const ReplacementIndexEntry& entry) noexcept {
  if (!s_loadPending.insert(key).second) return;
  {
    std::lock_guard lock(s_loadMutex);
    s_loadQueue.push_back(LoadJob{key, entry, s_loadEpoch});
  }
  s_loadWake.notify_one();
}

/** Uploads files the loader finished, a few per call so a burst does not stall one frame. */
void take_load_done(size_t maxUploads = kMaxUploadsPerLookup) noexcept {
  if (!s_loadHasDone.load()) return;
  std::vector<LoadDone> done;
  {
    std::lock_guard lock(s_loadMutex);
    const size_t n = std::min(s_loadDone.size(), maxUploads);
    std::move(s_loadDone.begin(), s_loadDone.begin() + static_cast<std::ptrdiff_t>(n), std::back_inserter(done));
    s_loadDone.erase(s_loadDone.begin(), s_loadDone.begin() + static_cast<std::ptrdiff_t>(n));
    s_loadHasDone = !s_loadDone.empty();
  }
  for (auto& [key, converted, epoch] : done) {
    if (epoch != s_loadEpoch) {
      continue;  // read before a Reload Textures: maybe the file as it was
    }
    s_loadPending.erase(key);
    if (auto handle = make_replacement_texture(key, converted)) {
      cache_replacement(key, handle);
    }
  }
}

void start_loader() noexcept {
  if (!g_config.allowTextureReplacements || s_loadThread.joinable()) return;
  s_loadStop = false;
  s_loadThread = std::thread(load_worker);
}

void stop_loader() noexcept {
  if (!s_loadThread.joinable()) return;
  {
    std::lock_guard lock(s_loadMutex);
    s_loadStop = true;
    s_loadQueue.clear();
    s_loadDone.clear();
  }
  s_loadWake.notify_all();
  s_loadThread.join();
  s_loadHasDone = false;
  s_loadPending.clear();
}

void cache_replacement(const RuntimeTextureKey& key, const gfx::TextureHandle& handle) noexcept {
  const uint64_t replacementBytes =
      calc_texture_size(handle->format, handle->size.width, handle->size.height, handle->mipCount);
  s_replacementLru.push_front(key);
  s_replacementCache.emplace(
      key, CachedReplacement{.handle = handle, .bytes = replacementBytes, .lruIt = s_replacementLru.begin()});
  s_replacementCacheBytes += replacementBytes;
  evict_replacement_cache_if_needed();
}

/** A base level as RGBA8 (empty when it cannot be decoded). The palette is only read for CI formats. */
std::optional<ConvertedTexture> decode_rgba(uint32_t format, uint32_t texWidth, uint32_t texHeight,
                                            ArrayRef<uint8_t> texData, GXTlutFmt tlutFormat, uint16_t tlutEntries,
                                            ArrayRef<uint8_t> tlutData) noexcept {
  ConvertedTexture pixels =
      is_palette_format(format)
          ? convert_texture_palette(format, texWidth, texHeight, 1, texData, tlutFormat, tlutEntries, tlutData)
          : convert_texture(format, texWidth, texHeight, 1, texData);

  const uint64_t rgbaBytes = calc_texture_size(wgpu::TextureFormat::RGBA8Unorm, texWidth, texHeight, 1);
  if (pixels.data.empty() || pixels.format != wgpu::TextureFormat::RGBA8Unorm || pixels.data.size() != rgbaBytes) {
    return std::nullopt;
  }
  return pixels;
}

/** The base level as RGBA8 (empty when it cannot be decoded, e.g. a palette texture without its palette). */
std::optional<ConvertedTexture> decode_rgba(const GXTexObj_& obj) noexcept {
  const ArrayRef<uint8_t> texData{static_cast<const uint8_t*>(obj.data), UINT32_MAX};
  if (!is_palette_format(obj.format())) {
    return decode_rgba(obj.format(), obj.width(), obj.height(), texData, GX_TL_IA8, 0, {});
  }
  const TlutMetadata* tlut = get_loaded_tlut(obj);
  if (tlut == nullptr) {
    return std::nullopt;
  }
  return decode_rgba(obj.format(), obj.width(), obj.height(), texData, static_cast<GXTlutFmt>(tlut->format),
                     tlut->entries, {tlut->data.data(), tlut->data.size()});
}

// --- Texture dumps, written off the renderer thread ------------------------------------------------
// Encoding a PNG takes up to 200 ms on a phone, and movie frames are a new texture every frame, so
// dumping on the renderer thread slowed the game to a fifth. The worker writes; the renderer only
// decodes and copies. One size and format giving many textures is a movie: dumped kMaxDumpsPerShape
// times, then skipped.
struct DumpJob {
  std::filesystem::path path;
  std::vector<uint8_t> rgba;
  uint32_t width;
  uint32_t height;
};
std::mutex s_dumpMutex;
std::condition_variable s_dumpWake;
std::deque<DumpJob> s_dumpQueue;  // guarded by s_dumpMutex
bool s_dumpStop = false;          // guarded by s_dumpMutex
std::thread s_dumpThread;
absl::flat_hash_map<uint64_t, uint32_t> s_dumpsPerShape;  // renderer thread only
constexpr uint32_t kMaxDumpsPerShape = 48;
constexpr size_t kMaxDumpQueue = 32;

void dump_worker() noexcept {
#if defined(__linux__)
  setpriority(PRIO_PROCESS, static_cast<id_t>(syscall(SYS_gettid)), 10);
#endif
  for (;;) {
    DumpJob job;
    {
      std::unique_lock lock(s_dumpMutex);
      s_dumpWake.wait(lock, [] { return s_dumpStop || !s_dumpQueue.empty(); });
      if (s_dumpStop) return;
      job = std::move(s_dumpQueue.front());
      s_dumpQueue.pop_front();
    }
    png::write_rgba8_png(job.path, job.width, job.height, job.rgba.data());
  }
}

void start_dumper() noexcept {
  if (!g_config.allowTextureDumps || s_dumpRoot.empty() || s_dumpThread.joinable()) return;
  s_dumpStop = false;
  s_dumpThread = std::thread(dump_worker);
}

void stop_dumper() noexcept {
  if (!s_dumpThread.joinable()) return;
  {
    std::lock_guard lock(s_dumpMutex);
    s_dumpStop = true;
    s_dumpQueue.clear();
  }
  s_dumpWake.notify_all();
  s_dumpThread.join();
  s_dumpsPerShape.clear();
}

bool dump_editable_texture_dds(const RuntimeTextureKey& key, const GXTexObj_& obj) noexcept {
  if (!s_dumpThread.joinable()) return false;
  const uint64_t shape = (uint64_t{obj.width()} << 32) | (uint64_t{obj.height()} << 16) | key.format;
  uint32_t& count = s_dumpsPerShape[shape];
  // Palette textures share one size across many atlases and palettes, so only direct colors count.
  if (!key.hasTlut && count >= kMaxDumpsPerShape) {
    if (count == kMaxDumpsPerShape) {
      Log.info("texture dump: {}x{} fmt {} changes every frame (a movie?), no more dumps of it", obj.width(),
               obj.height(), key.format);
      ++count;
    }
    return false;
  }
  {
    std::lock_guard lock(s_dumpMutex);
    if (s_dumpQueue.size() >= kMaxDumpQueue) return false;  // a burst: the next miss of it tries again
  }
  const auto pixels = decode_rgba(obj);
  if (!pixels) {
    return false;
  }
  ++count;
  if (!s_dumpDirMade) {
    s_dumpDirMade = ensure_directory(s_dumpDir);  // a session folder is made at its first dump
  }
  // PNG: opens in any image editor, and the index takes .png and .dds under the same name.
  auto path = s_dumpDir / format_replacement_filename(key);
  path.replace_extension(".png");
  {
    std::lock_guard lock(s_dumpMutex);
    s_dumpQueue.push_back(DumpJob{std::move(path), std::vector<uint8_t>(pixels->data.data(),
                                  pixels->data.data() + pixels->data.size()), obj.width(), obj.height()});
  }
  s_dumpWake.notify_one();
  return true;
}

bool is_power_of_two(uint32_t v) noexcept { return v != 0 && (v & (v - 1)) == 0; }

/**
 * Queues a texture for HD Textures. Only power-of-two sizes from 8 to 512: movie frames (512x448)
 * are new textures every frame, and the smallest ones gain nothing.
 */
void queue_hd(const RuntimeTextureKey& key, const GXTexObj_& obj) noexcept {
  if (g_config.hdTextureMode == 0 || !s_hdThread.joinable()) return;
  const uint32_t w = obj.width(), h = obj.height();
  if (!is_power_of_two(w) || !is_power_of_two(h) || std::min(w, h) < 8 || std::max(w, h) > 512) return;
  if (s_hdDiskBytes.load() >= hd_disk_budget()) return;
  {
    std::lock_guard lock(s_hdMutex);
    if (s_hdQueue.size() >= kHdMaxQueued) return;
  }
  auto pixels = decode_rgba(obj);
  if (!pixels) return;
  HdJob job{
      .key = key,
      .rgba = std::vector<uint8_t>(pixels->data.data(), pixels->data.data() + pixels->data.size()),
      .width = w,
      .height = h,
      .mips = obj.mip_count(),
      .wrapS = obj.wrap_s() != GX_CLAMP,
      .wrapT = obj.wrap_t() != GX_CLAMP,
  };
  {
    std::lock_guard lock(s_hdMutex);
    s_hdQueue.push_back(std::move(job));
  }
  s_hdWake.notify_one();
}

/** Textures the HD worker finished since the last call go into the index. */
void take_hd_done() noexcept {
  if (!s_hdHasDone.exchange(false)) return;
  std::vector<std::pair<RuntimeTextureKey, std::filesystem::path>> done;
  {
    std::lock_guard lock(s_hdMutex);
    done.swap(s_hdDone);
  }
  for (auto& [key, path] : done) {
    s_replacementIndex.try_emplace(key, ReplacementIndexEntry{std::move(path)});
  }
  if (!done.empty()) {
    ++s_indexGeneration;
  }
}

bool report_missing_key(const RuntimeTextureKey& key, const GXTexObj_& obj) noexcept {
  if (!s_reportedMisses.insert(key).second) {
    return false;
  }

  if (g_config.reportTextureKeys) {
    Log.info("texture key {} ({}x{} fmt {})", format_replacement_filename(key), key.width, key.height, key.format);
  }
  if (g_config.allowTextureDumps) {
    dump_editable_texture_dds(key, obj);
  }
  queue_hd(key, obj);
  return true;
}

void start_hd() noexcept {
  if (g_config.hdTextureMode == 0 || s_hdRoot.empty()) return;
  if (!ensure_directory(s_hdRoot)) return;
  uint64_t bytes = 0;
  std::error_code ec;
  for (std::filesystem::directory_iterator it(s_hdRoot, ec); !ec && it != std::filesystem::directory_iterator();
       it.increment(ec)) {
    if (it->is_regular_file(ec)) bytes += it->file_size(ec);
  }
  s_hdDiskBytes = bytes;
  s_hdStop = false;
  s_hdThread = std::thread(hd_worker);
  Log.info("hd textures: live, cache {} MB of {} MB", bytes >> 20, hd_disk_budget() >> 20);
}

void stop_hd() noexcept {
  if (!s_hdThread.joinable()) return;
  {
    std::lock_guard lock(s_hdMutex);
    s_hdStop = true;
    s_hdQueue.clear();
    s_hdDone.clear();
  }
  s_hdWake.notify_all();
  s_hdThread.join();
  s_hdHasDone = false;
  s_hdRoot.clear();
}

// --- Save On-Screen Textures -----------------------------------------------------------------------
// For hero skins: the app arms it from its in-game menu (aurora_texture_snapshot), the game resumes, and
// every texture the next kSnapshotFrames frames draw is noted from the draw path (snapshot_note): its
// guest bytes and palette are copied once, keyed as find_replacement keys it. A thread then writes each
// as a PNG under its replacement name to Dump/Snapshot_<date-time>, with an index.txt, most drawn first.
// Works with Dump Textures off. EFB copies are left out (gx.cpp): no pack can replace them.
std::atomic<bool> g_snapshotArmed{false};

constexpr uint32_t kSnapshotFrames = 3;
constexpr size_t kSnapshotMaxTextures = 4096;
constexpr uint64_t kSnapshotMaxBytes = 256ull << 20;

struct SnapshotTexture {
  RuntimeTextureKey key;
  std::vector<uint8_t> data;  // the base level, as in guest RAM
  std::vector<uint8_t> tlut;  // the palette the draw used (CI formats)
  GXTlutFmt tlutFormat = GX_TL_IA8;
  uint16_t tlutEntries = 0;
  std::array<uint32_t, kSnapshotFrames> draws{};  // per captured frame
  std::string replacedBy;  // the replacement file in use now, under the texture folder
};

// A draw's texture as the guest hands it over: seen again, it is only counted.
struct SnapshotSource {
  const void* data = nullptr;
  const void* tlut = nullptr;
  uint32_t width = 0, height = 0, format = 0, texDataVersion = 0, tlutFormat = 0, tlutEntries = 0;

  bool operator==(const SnapshotSource& rhs) const = default;
  template <typename H>
  friend H AbslHashValue(H h, const SnapshotSource& s) {
    return H::combine(std::move(h), s.data, s.tlut, s.width, s.height, s.format, s.texDataVersion, s.tlutFormat,
                      s.tlutEntries);
  }
};

std::mutex s_snapMutex;  // the folder and the writer thread, between the app's thread and the renderer
std::filesystem::path s_snapFolder;
std::thread s_snapThread;
std::atomic<int> s_snapResult{0};  // -1 while taken or written, else the textures the last one wrote
// Renderer thread, while armed.
uint32_t s_snapFirstFrame = UINT32_MAX;
std::vector<SnapshotTexture> s_snapTextures;
absl::flat_hash_map<SnapshotSource, size_t> s_snapSources;  // to s_snapTextures, SIZE_MAX: left out
absl::flat_hash_map<RuntimeTextureKey, size_t> s_snapByKey;
uint64_t s_snapBytes = 0;

bool snapshot_format(uint32_t format) noexcept {
  switch (format) {
  case GX_TF_I4:
  case GX_TF_I8:
  case GX_TF_IA4:
  case GX_TF_IA8:
  case GX_TF_RGB565:
  case GX_TF_RGB5A3:
  case GX_TF_RGBA8:
  case GX_TF_CMPR:
  case GX_TF_C4:
  case GX_TF_C8:
  case GX_TF_C14X2:
    return true;
  default:
    return false;  // depth and the PC formats: no texture a pack replaces
  }
}

const char* format_name(uint32_t format) noexcept {
  switch (format) {
  case GX_TF_I4: return "I4";
  case GX_TF_I8: return "I8";
  case GX_TF_IA4: return "IA4";
  case GX_TF_IA8: return "IA8";
  case GX_TF_RGB565: return "RGB565";
  case GX_TF_RGB5A3: return "RGB5A3";
  case GX_TF_RGBA8: return "RGBA8";
  case GX_TF_CMPR: return "CMPR";
  case GX_TF_C4: return "C4";
  case GX_TF_C8: return "C8";
  case GX_TF_C14X2: return "C14X2";
  default: return "?";
  }
}

uint32_t most_draws(const SnapshotTexture& tex) noexcept {
  return *std::max_element(tex.draws.begin(), tex.draws.end());
}

void snapshot_writer(std::filesystem::path folder, std::vector<SnapshotTexture> textures) noexcept {
#if defined(__linux__)
  setpriority(PRIO_PROCESS, static_cast<id_t>(syscall(SYS_gettid)), 10);
#endif
  std::sort(textures.begin(), textures.end(), [](const SnapshotTexture& a, const SnapshotTexture& b) {
    const uint32_t da = most_draws(a), db = most_draws(b);
    return da != db ? da > db : uint64_t{a.key.width} * a.key.height > uint64_t{b.key.width} * b.key.height;
  });
  int written = 0;
  if (ensure_directory(folder)) {
    std::string index = fmt::format(
        "# Textures on screen: {} ({} frames), most drawn first. S3HJ08.\n"
        "# Change one: edit its PNG (the same shape; 2x, 4x... the size is fine), save it under the same name in\n"
        "# Textures/<your mod>/, tick the mod in Settings > Textures and press Reload Textures.\n"
        "# draws: the most draws that used it in one frame. replaced by: the file a ticked mod shows instead.\n"
        "# file\tsize\tformat\tdraws\treplaced by\n",
        fs_path_to_string(folder.filename()), kSnapshotFrames);
    for (const SnapshotTexture& tex : textures) {
      const auto pixels =
          decode_rgba(tex.key.format, tex.key.width, tex.key.height, {tex.data.data(), tex.data.size()},
                      tex.tlutFormat, tex.tlutEntries, {tex.tlut.data(), tex.tlut.size()});
      if (!pixels) {
        continue;
      }
      std::filesystem::path name = format_replacement_filename(tex.key);
      name.replace_extension(".png");
      if (!png::write_rgba8_png(folder / name, tex.key.width, tex.key.height, pixels->data.data())) {
        continue;
      }
      ++written;
      index += fmt::format("{}\t{}x{}\t{} ({})\t{}\t{}\n", fs_path_to_string(name), tex.key.width, tex.key.height,
                           format_name(tex.key.format), tex.key.format, most_draws(tex),
                           tex.replacedBy.empty() ? "-" : tex.replacedBy);
    }
    if (FILE* file = std::fopen(fs_path_to_string(folder / "index.txt").c_str(), "wb")) {
      std::fwrite(index.data(), 1, index.size(), file);
      std::fclose(file);
    }
  }
  Log.info("texture snapshot: {} of {} textures written to {}", written, textures.size(), fs_path_to_string(folder));
  s_snapResult.store(written, std::memory_order_release);
}

// Renderer thread: the frames are over, the writer takes the textures.
void finish_snapshot() noexcept {
  g_snapshotArmed.store(false, std::memory_order_relaxed);
  s_snapFirstFrame = UINT32_MAX;
  s_snapSources.clear();
  s_snapByKey.clear();
  s_snapBytes = 0;
  std::lock_guard lock(s_snapMutex);
  if (s_snapThread.joinable()) {
    s_snapThread.join();  // the last one (aurora_texture_snapshot only arms once it has written)
  }
  s_snapThread = std::thread(snapshot_writer, s_snapFolder, std::move(s_snapTextures));
  s_snapTextures = {};
}

// The texture's bytes, palette and key on its first draw (SIZE_MAX: left out, over the limits).
size_t add_snapshot_texture(const GXTexObj_& obj, const GXTlutObj_* tlut) noexcept {
  const uint32_t size = texture_base_level_size(obj);
  const size_t tlutSize = tlut != nullptr ? size_t{tlut->numEntries} * 2 : 0;
  if (size == 0 || s_snapTextures.size() >= kSnapshotMaxTextures || s_snapBytes + size + tlutSize > kSnapshotMaxBytes) {
    return SIZE_MAX;
  }
  const auto* data = static_cast<const uint8_t*>(obj.data);
  RuntimeTextureKey key{
      .textureHash = XXH64(data, size, 0),
      .width = obj.width(),
      .height = obj.height(),
      .hasTlut = tlut != nullptr,
      .format = obj.format(),
  };
  if (tlut != nullptr) {
    // The palette the draw uses, as find_replacement(obj, tlut) hashes it.
    const auto* tlutData = static_cast<const uint8_t*>(tlut->data);
    key.tlutHash = referenced_tlut_hash(obj.format(), data, size, tlutData, tlutSize).value_or(0);
  }
  if (const auto it = s_snapByKey.find(key); it != s_snapByKey.end()) {
    return it->second;  // the same texture from another buffer
  }
  SnapshotTexture tex{.key = key};
  tex.data.assign(data, data + size);
  if (tlut != nullptr) {
    tex.tlut.assign(static_cast<const uint8_t*>(tlut->data), static_cast<const uint8_t*>(tlut->data) + tlutSize);
    tex.tlutFormat = tlut->format;
    tex.tlutEntries = tlut->numEntries;
  }
  if (const auto* entry = find_replacement_path(key)) {
    std::error_code ec;
    const auto rel = is_relative_to(entry->path, s_replacementRoot)
                         ? std::filesystem::relative(entry->path, s_replacementRoot, ec)
                         : std::filesystem::path{};
    tex.replacedBy = fs_path_to_string(ec || rel.empty() ? entry->path : rel);  // a patch's own: its full path
  }
  s_snapBytes += size + tlutSize;
  s_snapByKey.emplace(key, s_snapTextures.size());
  s_snapTextures.push_back(std::move(tex));
  return s_snapTextures.size() - 1;
}

void snapshot_note(const GXTexObj_& obj, const GXTlutObj_* tlut) noexcept {
  const uint32_t frame = current_frame();
  if (s_snapFirstFrame == UINT32_MAX) {
    s_snapFirstFrame = frame;
  }
  const uint32_t at = frame - s_snapFirstFrame;
  if (at >= kSnapshotFrames) {
    finish_snapshot();
    return;
  }
  if (obj.data == nullptr || !snapshot_format(obj.format()) || (is_palette_format(obj.format()) && tlut == nullptr)) {
    return;
  }
  const SnapshotSource source{
      .data = obj.data,
      .tlut = tlut != nullptr ? tlut->data : nullptr,
      .width = obj.width(),
      .height = obj.height(),
      .format = obj.format(),
      .texDataVersion = obj.texDataVersion,
      .tlutFormat = tlut != nullptr ? static_cast<uint32_t>(tlut->format) : 0u,
      .tlutEntries = tlut != nullptr ? uint32_t{tlut->numEntries} : 0u,
  };
  auto [it, inserted] = s_snapSources.try_emplace(source, SIZE_MAX);
  if (inserted) {
    it->second = add_snapshot_texture(obj, tlut);
  }
  if (it->second != SIZE_MAX) {
    ++s_snapTextures[it->second].draws[at];
  }
}

// Any thread: the folder the next frames go to, or false (no dump folder, or the last one still busy).
bool arm_snapshot(std::string& folder) noexcept {
  std::lock_guard lock(s_snapMutex);
  if (s_dumpRoot.empty() || s_snapResult.load(std::memory_order_acquire) < 0) {
    return false;
  }
  s_snapFolder = s_dumpRoot / ("Snapshot_" + local_stamp());
  folder = fs_path_to_string(s_snapFolder);
  s_snapResult.store(-1, std::memory_order_release);
  g_snapshotArmed.store(true, std::memory_order_release);
  return true;
}

void stop_snapshot() noexcept {
  g_snapshotArmed.store(false, std::memory_order_relaxed);
  s_snapFirstFrame = UINT32_MAX;
  s_snapTextures.clear();
  s_snapSources.clear();
  s_snapByKey.clear();
  s_snapBytes = 0;
  std::lock_guard lock(s_snapMutex);
  if (s_snapThread.joinable()) {
    s_snapThread.join();
  }
  s_snapResult.store(0, std::memory_order_release);
}

// --- Reload Textures --------------------------------------------------------------------------------
// The app asks (aurora_reload_textures, any thread); the renderer does it at its next draw
// (take_finished_loads): the packs are indexed again and every replacement is dropped, so an edited
// file shows without a restart. Dropped, not destroyed: a texture still bound, or in a frame on its way
// to the GPU, is held there by its own reference until the GX caches let go (take_finished_loads
// returns true) and the GPU is done with it, as when the cache above evicts one.
std::atomic<bool> s_reloadWanted{false};
std::optional<std::string> s_reloadPacks;  // guarded by s_reloadMutex: the list the next reload indexes
std::string s_packs;  // renderer thread: g_config.texturePacks points here after a reload with a new list
std::atomic<int> s_reloadResult{0};  // -1 while waiting, else the replacements the last reload indexed

bool request_reload(const char* packs) noexcept {
  if (!g_config.allowTextureReplacements) {
    return false;  // set up at start only (the palette mirrors, the loader)
  }
  if (packs != nullptr) {
    std::lock_guard lock(s_reloadMutex);
    s_reloadPacks = std::string(packs);
  }
  s_reloadResult.store(-1, std::memory_order_release);
  s_reloadWanted.store(true, std::memory_order_release);
  return true;
}

void reload_now() noexcept {
  s_reloadWanted.store(false, std::memory_order_relaxed);
  {
    std::lock_guard lock(s_reloadMutex);
    if (s_reloadPacks.has_value()) {
      s_packs = std::move(*s_reloadPacks);
      s_reloadPacks.reset();
      g_config.texturePacks = s_packs.c_str();
    }
  }
  {
    std::lock_guard lock(s_loadMutex);
    s_loadQueue.clear();
    s_loadDone.clear();
    s_loadHasDone = false;
  }
  ++s_loadEpoch;  // the file the loader reads now comes back for the old index
  s_loadPending.clear();
  s_replacementCache.clear();
  s_replacementLru.clear();
  s_replacementCacheBytes = 0;
  s_failedKeys.clear();
  s_replacementIndex.clear();
  index_all();
  ++s_indexGeneration;
  s_reloadResult.store(static_cast<int>(std::min<size_t>(s_replacementIndex.size(), INT32_MAX)),
                       std::memory_order_release);
}

// --- Texture Creator Mode ----------------------------------------------------------------------------
// AURORA_TEXTURE_WATCH=1, or aurora_set_texture_watch: a low-priority thread lists the packs' images every
// 2 s (names, sizes and times folded into one number) and asks for a reload once a change has held
// still for one look, so a file still being saved is not read half-way. The Dump folder and the HD
// cache are left out: they change by themselves while playing.
std::mutex s_watchMutex;  // s_watchStop
std::condition_variable s_watchWake;
bool s_watchStop = false;
std::mutex s_watchControl;  // starting and stopping the thread
std::thread s_watchThread;

uint64_t watch_signature(const std::string& list) noexcept {
  uint64_t signature = 0;
  const auto walk = [&](const std::filesystem::path& root, bool recursive) {
    std::error_code ec;
    for (std::filesystem::recursive_directory_iterator it(
             root, std::filesystem::directory_options::skip_permission_denied, ec);
         !ec && it != std::filesystem::recursive_directory_iterator(); it.increment(ec)) {
      if (it->is_directory(ec)) {
        if (!recursive || is_relative_to(it->path(), s_dumpRoot) ||
            (!s_hdRoot.empty() && is_relative_to(it->path(), s_hdRoot))) {
          it.disable_recursion_pending();
        }
        continue;
      }
      const std::string name = fs_path_to_string(it->path());
      const std::string_view ext = name.size() >= 4 ? std::string_view{name}.substr(name.size() - 4) : "";
      if (!iequals_ascii(ext, ".png") && !iequals_ascii(ext, ".dds")) {
        continue;
      }
      const uint64_t size = it->file_size(ec);
      const auto time = static_cast<uint64_t>(it->last_write_time(ec).time_since_epoch().count());
      signature += XXH64(name.data(), name.size(), size * 0x9E3779B97F4A7C15ull ^ time);  // any order
    }
  };
  std::string_view lines = list;
  while (!lines.empty()) {
    const size_t end = lines.find('\n');
    const std::string_view line = lines.substr(0, end);
    lines = end == std::string_view::npos ? std::string_view{} : lines.substr(end + 1);
    if (line == "*") {
      walk(s_replacementRoot, false);
    } else if (const auto folder = fs_path_from_string(line); is_relative_to(folder, s_replacementRoot)) {
      walk(folder, true);  // a mod; a patch's own textures (outside the texture folder) do not change
    }
  }
  return signature;
}

void watch_worker() noexcept {
#if defined(__linux__)
  setpriority(PRIO_PROCESS, static_cast<id_t>(syscall(SYS_gettid)), 15);
#endif
  const auto list = [] {
    std::lock_guard lock(s_reloadMutex);
    return s_watchList;
  };
  std::string watched = list();
  uint64_t indexed = watch_signature(watched);  // what the index was built from
  uint64_t last = indexed;
  for (;;) {
    {
      std::unique_lock lock(s_watchMutex);
      if (s_watchWake.wait_for(lock, std::chrono::seconds(2), [] { return s_watchStop; })) {
        return;
      }
    }
    std::string now = list();
    const uint64_t signature = watch_signature(now);
    if (now != watched) {
      watched = std::move(now);  // a reload with other packs just indexed them
      indexed = last = signature;
      continue;
    }
    if (signature != indexed && signature == last && !s_reloadWanted.load(std::memory_order_relaxed)) {
      Log.info("texture creator mode: mod files changed, reloading");
      indexed = signature;
      request_reload(nullptr);
    }
    last = signature;
  }
}

void set_watch(bool on) noexcept {
  std::lock_guard control(s_watchControl);
  if (on == s_watchThread.joinable() || (on && !g_config.allowTextureReplacements)) {
    return;
  }
  if (on) {
    s_watchStop = false;
    s_watchThread = std::thread(watch_worker);
    return;
  }
  {
    std::lock_guard lock(s_watchMutex);
    s_watchStop = true;
  }
  s_watchWake.notify_all();
  s_watchThread.join();
}

void initialize() noexcept {
  set_roots();
  build_index();
  start_hd();
  start_loader();
  start_dumper();
  if (const char* watch = std::getenv("AURORA_TEXTURE_WATCH"); watch != nullptr && *watch == '1') {
    set_watch(true);
  }
}

void shutdown() noexcept {
  set_watch(false);
  stop_snapshot();
  stop_dumper();
  stop_loader();
  stop_hd();
  s_replacementIndex.clear();
  s_replacementCache.clear();
  s_failedKeys.clear();
  s_reportedMisses.clear();
  s_lookupMemo.clear();
  s_pendingTluts.clear();
  for (auto& tlut : s_loadedTluts) {
    tlut = {};
  }
  s_replacementLru.clear();
  s_replacementCacheBytes = 0;
  s_replacementRoot.clear();
  s_dumpRoot.clear();
  s_dumpDir.clear();
  s_dumpDirMade = false;
}

// Mirrors of the guest palettes, kept only so find_replacement can hash and the DDS dump decode a
// CI palette. The renderer uploads from the guest pointer, so skip this work when replacement is off.
void register_tlut(const GXTlutObj* obj, const void* data, GXTlutFmt format, uint16_t entries) noexcept {
  if (!g_config.allowTextureReplacements) {
    return;
  }
  if (obj == nullptr || data == nullptr) {
    return;
  }

  // A registration is only consumed by a matching load_tlut, and the map is keyed by a guest address
  // the game may free and reuse, so a table this large means stale entries: drop them wholesale.
  constexpr size_t kMaxPendingTluts = 4096;
  if (s_pendingTluts.size() >= kMaxPendingTluts && !s_pendingTluts.contains(obj)) {
    s_pendingTluts.clear();
  }

  const size_t sz = static_cast<size_t>(entries) * 2;
  ByteBuffer buffer{sz};
  std::memcpy(buffer.data(), static_cast<const uint8_t*>(data), sz);
  s_pendingTluts[obj] = {
      .size = static_cast<uint32_t>(entries) * 2,
      .format = static_cast<uint32_t>(format),
      .entries = entries,
      .valid = true,
      .source = obj,
      .data = std::move(buffer),
  };
}

void load_tlut(const GXTlutObj* obj, uint32_t idx) noexcept {
  if (!g_config.allowTextureReplacements) {
    return;
  }
  if (idx >= s_loadedTluts.size()) {
    return;
  }

  // Consume the pending registration. The map is keyed by a guest object address that can be freed
  // or reused at any time, and entries used to live until shutdown.
  if (const auto it = s_pendingTluts.find(obj); it != s_pendingTluts.end()) {
    s_loadedTluts[idx] = std::move(it->second);
    s_pendingTluts.erase(it);
    return;
  }

  // The same object may legally be loaded into several hardware slots; only the first load finds the
  // pending entry, so recover the palette from whichever slot already holds it.
  for (const auto& loaded : s_loadedTluts) {
    if (!loaded.valid || loaded.source != obj) {
      continue;
    }
    s_loadedTluts[idx] = {
        .size = loaded.size,
        .format = loaded.format,
        .entries = loaded.entries,
        .valid = loaded.valid,
        .source = loaded.source,
        .data = loaded.data.clone(),
    };
    return;
  }

  s_loadedTluts[idx] = {};
}

// Time the renderer thread spends here, logged every 2 s while it is busy (HD Textures cost).
struct ReplacementStats {
  uint32_t calls = 0, memoHits = 0, misses = 0, ramHits = 0, diskLoads = 0;
  double keyMs = 0, missMs = 0, diskMs = 0;
  std::chrono::steady_clock::time_point last = std::chrono::steady_clock::now();
} s_stats;

double ms_since(std::chrono::steady_clock::time_point t) noexcept {
  return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t).count();
}

void log_stats() noexcept {
  const auto now = std::chrono::steady_clock::now();
  if (now - s_stats.last < std::chrono::seconds(2)) return;
  if (s_stats.calls != 0) {
    size_t queued = 0;
    {
      std::lock_guard lock(s_hdMutex);
      queued = s_hdQueue.size();
    }
    Log.info("texture replacement: {} lookups ({} memo, key {:.1f} ms), {} new ({:.1f} ms), {} ram, {} disk "
             "({:.1f} ms), ram cache {} MB, hd queue {}",
             s_stats.calls, s_stats.memoHits, s_stats.keyMs, s_stats.misses, s_stats.missMs, s_stats.ramHits, s_stats.diskLoads,
             s_stats.diskMs, s_replacementCacheBytes >> 20, queued);
  }
  s_stats = ReplacementStats{};
  s_stats.last = now;
}

std::optional<TextureHandle> find_replacement_impl(const GXTexObj_& obj, const LookupMemoKey* memoKey) noexcept {
  ZoneScoped;

  if (!g_config.allowTextureReplacements) {
    return std::nullopt;
  }

  log_stats();
  ++s_stats.calls;
  take_hd_done();
  take_load_done();
  if (memoKey != nullptr && memoKey->size < texture_base_level_size(obj)) {
    memoKey = nullptr;  // the digest must cover everything the key hashes
  }
  RuntimeTextureKey key;
  bool memoized = false;
  if (memoKey != nullptr) {
    if (const auto it = s_lookupMemo.find(*memoKey);
        it != s_lookupMemo.end() && it->second.generation == s_indexGeneration) {
      ++s_stats.memoHits;
      if (!it->second.found) {
        return std::nullopt;
      }
      key = it->second.key;
      memoized = true;
    }
  }
  auto t0 = std::chrono::steady_clock::now();
  if (!memoized) {
    key = build_runtime_key(obj);
  }
  const auto* path = find_replacement_path(key);
  s_stats.keyMs += ms_since(t0);
  if (memoKey != nullptr && !memoized) {
    if (s_lookupMemo.size() >= kLookupMemoMax) {
      s_lookupMemo.clear();
    }
    s_lookupMemo[*memoKey] = LookupMemo{.generation = s_indexGeneration, .found = path != nullptr, .key = key};
  }
  if (path == nullptr) {
    t0 = std::chrono::steady_clock::now();
    if (report_missing_key(key, obj)) {
      ++s_stats.misses;
    }
    s_stats.missMs += ms_since(t0);
    return std::nullopt;
  }

  if (const auto* cached = find_cached_replacement(key); cached != nullptr) {
    ++s_stats.ramHits;
    return *cached;
  }

  if (s_failedKeys.contains(key)) {
    return std::nullopt;
  }

  if (s_loadThread.joinable()) {
    if (!s_loadPending.contains(key)) {
      ++s_stats.diskLoads;
    }
    queue_load(key, *path);
    return std::nullopt;  // the original until the file is ready
  }
  t0 = std::chrono::steady_clock::now();
  auto handle = load_replacement_texture(key, *path);
  ++s_stats.diskLoads;
  s_stats.diskMs += ms_since(t0);
  if (!handle) {
    return std::nullopt;
  }

  cache_replacement(key, handle);
  return handle;
}

std::optional<TextureHandle> find_replacement(const GXTexObj_& obj) noexcept {
  return find_replacement_impl(obj, nullptr);
}

bool take_finished_loads() noexcept {
  if (!g_config.allowTextureReplacements) return false;
  if (s_reloadWanted.load(std::memory_order_relaxed)) [[unlikely]] {
    reload_now();
    return true;  // the GX caches let go of the old replacements: every texture looks its own up again
  }
  if (!s_loadHasDone.load(std::memory_order_relaxed)) return false;
  // Once a frame: each true answer makes the caller look every bound texture up again.
  static uint32_t s_lastFrame = UINT32_MAX;
  const uint32_t frame = current_frame();
  if (frame == s_lastFrame) return false;
  s_lastFrame = frame;
  take_load_done(kMaxUploadsPerLookup * 4);
  return true;
}

std::optional<TextureHandle> find_replacement(const GXTexObj_& obj, const GXTlutObj_& tlut) noexcept {
  s_drawTlut = &tlut;
  auto result = find_replacement_impl(obj, nullptr);
  s_drawTlut = nullptr;
  return result;
}

std::optional<TextureHandle> find_replacement(const GXTexObj_& obj, uint64_t digest, uint32_t digestSize) noexcept {
  const LookupMemoKey memoKey{.digest = digest, .size = digestSize, .width = obj.width(), .height = obj.height(),
                              .format = static_cast<uint32_t>(obj.format())};
  return find_replacement_impl(obj, digestSize != 0 ? &memoKey : nullptr);
}

std::optional<TextureHandle> find_replacement(const GXTexObj_& obj, const GXTlutObj_& tlut, uint64_t digest,
                                              uint32_t digestSize, uint64_t tlutDigest) noexcept {
  const LookupMemoKey memoKey{.digest = digest, .tlutDigest = tlutDigest, .size = digestSize, .width = obj.width(),
                              .height = obj.height(), .format = static_cast<uint32_t>(obj.format())};
  s_drawTlut = &tlut;
  auto result = find_replacement_impl(obj, digestSize != 0 && tlutDigest != 0 ? &memoKey : nullptr);
  s_drawTlut = nullptr;
  return result;
}

std::string build_texture_replacement_name(const GXTexObj_& obj) noexcept {
  const RuntimeTextureKey key = build_runtime_key(obj);
  return format_replacement_filename(key);
}

} // namespace aurora::gfx::texture_replacement

extern "C" bool aurora_texture_snapshot(char* folder, size_t size) {
  std::string path;
  if (!aurora::gfx::texture_replacement::arm_snapshot(path)) {
    return false;
  }
  if (folder != nullptr && size != 0) {
    const size_t n = std::min(path.size(), size - 1);
    std::memcpy(folder, path.data(), n);
    folder[n] = '\0';
  }
  return true;
}
extern "C" int aurora_texture_snapshot_result() {
  return aurora::gfx::texture_replacement::s_snapResult.load(std::memory_order_acquire);
}
extern "C" bool aurora_reload_textures(const char* packs) {
  return aurora::gfx::texture_replacement::request_reload(packs);
}
extern "C" int aurora_texture_reload_result() {
  return aurora::gfx::texture_replacement::s_reloadResult.load(std::memory_order_acquire);
}
extern "C" void aurora_set_texture_watch(bool on) { aurora::gfx::texture_replacement::set_watch(on); }
