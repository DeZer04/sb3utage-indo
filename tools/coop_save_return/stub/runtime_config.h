#pragma once
#include <filesystem>
#include <string>
namespace RuntimeConfigFile {
std::filesystem::path ApplicationDataDirectory();
inline std::string PathToUtf8(const std::filesystem::path& p) { const auto s = p.u8string(); return std::string(s.begin(), s.end()); }
inline bool Cutscene60() { return true; }
}
