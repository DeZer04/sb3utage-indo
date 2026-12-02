// basara_disc_c.cpp - a C ABI over runtime/disc (disc_extract.cpp) for the PC launcher, what
// disc_import_jni.cpp is for the Android app: the game ID of an ISO/RVZ, and the original game's files
// read straight from it for the patch installer (pc-launcher/src/Launcher.Core/DiscReader.cs).
// Built as basara_disc.dll by tools/b-pc-launcher.ps1 (llvm-mingw, zstd's decoder, static C++ runtime).
#include "../../runtime/disc/disc_extract.h"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <filesystem>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

// An open game: the disc and its files by path ("sys/boot.bin", "files/nativeWii/...").
struct OpenGame {
    std::unique_ptr<disc::GameDisc> disc;
    std::unordered_map<std::string, const disc::DiscFile*> files;
};

void Copy(const std::string& text, char* out, int size) {
    if (out == nullptr || size <= 0) return;
    const size_t n = std::min(text.size(), static_cast<size_t>(size - 1));
    std::memcpy(out, text.data(), n);
    out[n] = '\0';
}

}  // namespace

extern "C" {

// 1 with the disc's first 8 bytes (game ID, revision) in `header`, else 0 with why in `message` (UTF-8).
__declspec(dllexport) int bd_read_header(const wchar_t* path, uint8_t* header, char* message, int messageSize) {
    try {
        const disc::ReadAt read = disc::OpenFile(std::filesystem::path(path));
        if (!read) {
            Copy("Couldn't open the game file.", message, messageSize);
            return 0;
        }
        std::string why;
        if (!disc::ReadHeader(read, header, why)) {
            Copy(why, message, messageSize);
            return 0;
        }
        return 1;
    } catch (const std::exception& e) {
        Copy(e.what(), message, messageSize);
        return 0;
    }
}

// The game in the image at `path` for bd_file_size/bd_read_file until bd_close, or null with why in `message`.
__declspec(dllexport) void* bd_open(const wchar_t* path, char* message, int messageSize) {
    try {
        disc::ReadAt read = disc::OpenFile(std::filesystem::path(path));
        if (!read) {
            Copy("Couldn't open the game file.", message, messageSize);
            return nullptr;
        }
        std::string why;
        auto game = std::make_unique<OpenGame>();
        game->disc = disc::GameDisc::Open(std::move(read), why);
        if (!game->disc) {
            Copy(why, message, messageSize);
            return nullptr;
        }
        for (const disc::DiscFile& file : game->disc->Files()) game->files.emplace(file.path, &file);
        return game.release();
    } catch (const std::exception& e) {
        Copy(e.what(), message, messageSize);
        return nullptr;
    }
}

// The size of the game's file at `path` (UTF-8), or -1 when the game has none.
__declspec(dllexport) int64_t bd_file_size(void* handle, const char* path) {
    const auto* game = static_cast<OpenGame*>(handle);
    const auto found = game->files.find(path);
    return found == game->files.end() ? -1 : static_cast<int64_t>(found->second->size);
}

// Reads all of the game's file at `path` into `out` (`size` bytes, bd_file_size's). 1, or 0 with why in
// `message`. Any thread.
__declspec(dllexport) int bd_read_file(void* handle, const char* path, uint8_t* out, int64_t size, char* message,
                                       int messageSize) {
    auto* game = static_cast<OpenGame*>(handle);
    const auto found = game->files.find(path);
    if (found == game->files.end() || static_cast<uint64_t>(size) != found->second->size) {
        Copy(std::string(path) + ": not on the disc", message, messageSize);
        return 0;
    }
    if (size == 0) return 1;
    std::string error;
    if (!game->disc->Read(found->second->offset, out, static_cast<size_t>(size), &error)) {
        Copy(std::string(path) + ": " + error, message, messageSize);
        return 0;
    }
    return 1;
}

__declspec(dllexport) void bd_close(void* handle) { delete static_cast<OpenGame*>(handle); }

}  // extern "C"
