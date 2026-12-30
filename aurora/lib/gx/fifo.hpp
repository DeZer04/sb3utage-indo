#pragma once

#include "../internal.hpp"

#include <cstring>

namespace aurora::gfx {
struct ClipRect;
}

namespace aurora::gx::fifo {

namespace detail {
extern uint8_t* sBufferData;
extern uint32_t sBufferSize;
extern uint32_t sBufferCapacity;
extern bool sInDisplayList;
extern uint8_t* sDlBuffer;
extern uint32_t sDlSize;
extern uint32_t sDlWritePos;
} // namespace detail

// Capacity of a FIFO write buffer, and of a chunk of the GX thread's queue, until it has to grow.
constexpr uint32_t kInitialCapacity = 64 * 1024;

void init();

// Decodes one run of big-endian FIFO bytes (drain's body; the GX thread calls it per chunk).
void process_chunk(const uint8_t* data, uint32_t size);

// Out-of-line slow path: grows internal buffer then appends data
void write_data_grow(const void* data, uint32_t length);

inline void write_data(const void* data, const uint32_t length) {
  if (!detail::sInDisplayList)
    LIKELY {
      if (detail::sBufferSize + length <= detail::sBufferCapacity)
        LIKELY {
          std::memcpy(detail::sBufferData + detail::sBufferSize, data, length);
          detail::sBufferSize += length;
          return;
        }
      write_data_grow(data, length);
    }
  else if (detail::sDlWritePos + length <= detail::sDlSize) {
    std::memcpy(detail::sDlBuffer + detail::sDlWritePos, data, length);
    detail::sDlWritePos += length;
  }
}

inline void write_u8(const uint8_t val) {
  if (!detail::sInDisplayList)
    LIKELY {
      if (detail::sBufferSize < detail::sBufferCapacity)
        LIKELY {
          detail::sBufferData[detail::sBufferSize++] = val;
          return;
        }
      write_data_grow(&val, 1);
    }
  else if (detail::sDlWritePos < detail::sDlSize) {
    detail::sDlBuffer[detail::sDlWritePos++] = val;
  }
}

inline void write_u16(const uint16_t val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

inline void write_u32(const uint32_t val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

inline void write_u64(const uint64_t val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

inline void write_f32(const float val) {
  const auto out = bswap(val);
  write_data(&out, sizeof(out));
}

// Display list recording
void begin_display_list(uint8_t* buf, uint32_t size);
uint32_t end_display_list();
// Inline: GXSetVtxDesc and GXSetVtxAttrFmt ask on every call (0.1% of the game thread as a call).
inline bool in_display_list() { return detail::sInDisplayList; }

// Drain the internal FIFO buffer through the command processor
// Own view (gx.hpp): takes up a changed setting, at the display copy.
void own_view_frame() noexcept;
// The soft edges in the stream: GX_LOAD_AURORA_CALL with these numbers (behind gx_thread.cpp's table of functions). A
// command of their own would be one more branch in process(), and the profile of 18 December would no longer fit it.
constexpr uint8_t kSoftEdgeFloorCall = 0x80, kSoftEdgeCall = 0x81;
void soft_edge_call(uint8_t call, uint32_t arg) noexcept;
// BASARA_LOG_VIEWS: an EFB copy, in the order of the draws (command_processor.cpp).
void log_view_copy(bool display, const gfx::ClipRect& src, uint32_t width, uint32_t height, uint32_t format, bool clear) noexcept;
void drain();

// Internal buffer inspection
const uint8_t* get_buffer_data();
uint32_t get_buffer_size();
void clear_buffer();

} // namespace aurora::gx::fifo
