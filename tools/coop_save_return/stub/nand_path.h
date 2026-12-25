#pragma once
#include "runtime_config.h"
#include "runtime_log.h"
#include <cstdlib>
#include <filesystem>
namespace RuntimeNandPath {
inline std::filesystem::path& NandRootOverride() { static std::filesystem::path path; return path; }
// TEST_NAND: another game file's save folder (nand_path.h ManagedNandRootPath)
inline std::filesystem::path ResolveNandRootPath() {
    if (!NandRootOverride().empty()) return NandRootOverride();
    const char* name = std::getenv("TEST_NAND");
    return RuntimeConfigFile::ApplicationDataDirectory() / (name != nullptr ? name : "NAND");
}
inline std::filesystem::path DiscoverNandRootPath() { return ResolveNandRootPath(); }
}
