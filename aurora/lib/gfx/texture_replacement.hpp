#pragma once

#include "texture.hpp"
#include <atomic>
#include <optional>

namespace aurora::gfx::texture_replacement {
void initialize() noexcept;
void shutdown() noexcept;
void register_tlut(const GXTlutObj* obj, const void* data, GXTlutFmt format, uint16_t entries) noexcept;
void load_tlut(const GXTlutObj* obj, uint32_t idx) noexcept;
std::optional<TextureHandle> find_replacement(const GXTexObj_& obj) noexcept;
// For palette textures: hashes the palette the draw uses instead of the GXLoadTlut mirror.
std::optional<TextureHandle> find_replacement(const GXTexObj_& obj, const GXTlutObj_& tlut) noexcept;
// Same, with the caller's digest of the texture bytes (digestSize >= the base level) standing in for
// the full-texture hash until the index changes. A zero size or palette digest skips the shortcut.
std::optional<TextureHandle> find_replacement(const GXTexObj_& obj, uint64_t digest, uint32_t digestSize) noexcept;
std::optional<TextureHandle> find_replacement(const GXTexObj_& obj, const GXTlutObj_& tlut, uint64_t digest,
                                              uint32_t digestSize, uint64_t tlutDigest) noexcept;
std::string build_texture_replacement_name(const GXTexObj_& obj) noexcept;
// Replacement files load in the background while the game draws the original, which the GX texture
// caches then keep. Once a frame, uploads finished files and returns true when there were any, so the
// caller drops those caches and the textures on screen look their replacement up again. Also true once
// after a Reload Textures (aurora_reload_textures), which dropped every replacement.
bool take_finished_loads() noexcept;

// Save On-Screen Textures (aurora_texture_snapshot): while armed, each draw passes the textures it
// samples to snapshot_note (gx.cpp resolve_sampled_textures). Unarmed, a relaxed load is all a draw pays.
extern std::atomic<bool> g_snapshotArmed;
inline bool snapshot_armed() noexcept { return g_snapshotArmed.load(std::memory_order_relaxed); }
// A texture from guest RAM a draw samples, with the palette it uses (null for a direct-colour one).
void snapshot_note(const GXTexObj_& obj, const GXTlutObj_* tlut) noexcept;
} // namespace aurora::gfx::texture_replacement
