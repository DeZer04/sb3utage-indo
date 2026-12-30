#pragma once
#include <cstdint>
#include <cstring>
// The game's memory for world.cpp: 24 MB from 0x80000000.
struct Memory {
    static inline uint8_t ram[0x1800000];
    static uint32_t* At(uint32_t a) { return a >= 0x80000000u && a <= 0x817FFFFCu && (a & 3u) == 0 ? reinterpret_cast<uint32_t*>(ram + (a - 0x80000000u)) : nullptr; }
    static bool TryRead32(uint32_t a, uint32_t& v) { const uint32_t* p = At(a); if (p) v = *p; return p != nullptr; }
    static bool TryWrite32(uint32_t a, uint32_t v) { uint32_t* p = At(a); if (p) *p = v; return p != nullptr; }
};
