#include "dds_io.hpp"

#include <cstring>
#include <filesystem>
#include <fstream>

#include "texture.hpp"
#include "texture_replacement_util.hpp"

namespace aurora::gfx::dds {
struct DDSPixelFormat {
  uint32_t size;
  uint32_t flags;
  uint32_t fourCC;
  uint32_t rgbBitCount;
  uint32_t rBitMask;
  uint32_t gBitMask;
  uint32_t bBitMask;
  uint32_t aBitMask;
};
static_assert(sizeof(DDSPixelFormat) == 32);

struct DDSHeader {
  uint32_t size;
  uint32_t flags;
  uint32_t height;
  uint32_t width;
  uint32_t pitchOrLinearSize;
  uint32_t depth;
  uint32_t mipMapCount;
  uint32_t reserved1[11];
  DDSPixelFormat ddspf;
  uint32_t caps;
  uint32_t caps2;
  uint32_t caps3;
  uint32_t caps4;
  uint32_t reserved2;
};
static_assert(sizeof(DDSHeader) == 124);

constexpr uint32_t kDDSMagic = 0x20534444; // "DDS"

bool ensure_directory(const std::filesystem::path& dir) noexcept {
  std::error_code ec;
  std::filesystem::create_directories(dir, ec);
  return !ec;
}

bool write_binary_file(const std::filesystem::path& path, ArrayRef<uint8_t> data) noexcept {
  if (!ensure_directory(path.parent_path())) {
    return false;
  }

  std::ofstream out(path, std::ios::binary | std::ios::trunc);
  if (!out) {
    return false;
  }

  out.write(reinterpret_cast<const char*>(data.data()), data.size());
  return static_cast<bool>(out);
}

std::optional<ByteBuffer> read_binary_file(const std::filesystem::path& path) noexcept {
  std::ifstream file(path, std::ios::binary | std::ios::ate);
  if (!file) {
    return std::nullopt;
  }

  const auto size = static_cast<size_t>(file.tellg());
  if (size == 0) {
    return std::nullopt;
  }

  ByteBuffer bytes{size};
  file.seekg(0, std::ios::beg);
  file.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(bytes.size()));
  if (!file) {
    return std::nullopt;
  }

  return bytes;
}

// The layout and levels come from util::parse_dds_layout (texture_replacement_util.hpp, host-tested).
std::optional<ConvertedTexture> parse_dds_bytes(ArrayRef<uint8_t> bytes) noexcept {
  namespace util = texture_replacement::util;
  const auto layout = util::parse_dds_layout(bytes.data(), bytes.size());
  if (!layout.has_value()) {
    return std::nullopt;
  }
  wgpu::TextureFormat format = wgpu::TextureFormat::RGBA8Unorm;
  switch (layout->format) {
  case util::DdsFormat::RGBA8:
    break;
  case util::DdsFormat::BC1:
    format = wgpu::TextureFormat::BC1RGBAUnorm;
    break;
  case util::DdsFormat::BC2:
    format = wgpu::TextureFormat::BC2RGBAUnorm;
    break;
  case util::DdsFormat::BC3:
    format = wgpu::TextureFormat::BC3RGBAUnorm;
    break;
  case util::DdsFormat::BC4:
    format = wgpu::TextureFormat::BC4RUnorm;
    break;
  case util::DdsFormat::BC5:
    format = wgpu::TextureFormat::BC5RGUnorm;
    break;
  case util::DdsFormat::BC7:
    format = wgpu::TextureFormat::BC7RGBAUnorm;
    break;
  }
  if (calc_texture_size(format, layout->width, layout->height, layout->mips) != layout->outBytes) {
    return std::nullopt;
  }
  ByteBuffer data{layout->outBytes};
  util::convert_dds_pixels(*layout, bytes.data(), data.data());
  return ConvertedTexture{
      .format = format,
      .width = layout->width,
      .height = layout->height,
      .mips = layout->mips,
      .data = std::move(data),
  };
}

std::optional<ConvertedTexture> load_dds_file(const std::filesystem::path& path) noexcept {
  const auto bytes = read_binary_file(path);
  if (!bytes.has_value()) {
    return std::nullopt;
  }
  return parse_dds_bytes(*bytes);
}

ByteBuffer encode_rgba8_dds(uint32_t width, uint32_t height, ArrayRef<uint8_t> pixels) {
  DDSHeader header{};
  header.size = sizeof(DDSHeader);
  header.flags = 0x1 | 0x2 | 0x4 | 0x1000 | 0x8;
  header.height = height;
  header.width = width;
  header.pitchOrLinearSize = width * 4;
  header.mipMapCount = 1;
  header.ddspf = {
      .size = sizeof(DDSPixelFormat),
      .flags = 0x00000040 | 0x00000001,
      .fourCC = 0,
      .rgbBitCount = 32,
      .rBitMask = 0x000000FF,
      .gBitMask = 0x0000FF00,
      .bBitMask = 0x00FF0000,
      .aBitMask = 0xFF000000,
  };
  header.caps = 0x00001000;

  ByteBuffer bytes{sizeof(uint32_t) + sizeof(DDSHeader) + pixels.size()};
  std::memcpy(bytes.data(), &kDDSMagic, sizeof(kDDSMagic));
  std::memcpy(bytes.data() + sizeof(uint32_t), &header, sizeof(header));
  std::memcpy(bytes.data() + sizeof(uint32_t) + sizeof(DDSHeader), pixels.data(), pixels.size());
  return bytes;
}

bool write_rgba8_dds(const std::filesystem::path& path, uint32_t width, uint32_t height,
                     ArrayRef<uint8_t> pixels) noexcept {
  return write_binary_file(path, encode_rgba8_dds(width, height, pixels));
}
} // namespace aurora::gfx::dds
