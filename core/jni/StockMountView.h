#pragma once

#include <algorithm>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace android::stock_mount_view {

constexpr int kPrctl = 0x50535631;
constexpr unsigned long kQuery = 0;
constexpr unsigned long kPrepare = 1;
constexpr unsigned long kMarkMount = 2;
constexpr unsigned long kMountRecords = 1;
constexpr int kAbi = (1 << 16) | kMountRecords;
constexpr size_t kMaximumManifestSize = 16384;
constexpr size_t kMaximumMounts = 64;
constexpr char kManifestPath[] = "/system/etc/obscura/stock-mount-view.conf";
constexpr std::string_view kManifestHeader = "stock-mount-view-v1\n";

inline bool IsAllowedPath(std::string_view path) {
  if (path.empty() || path.size() >= 4096 || path.back() == '/') return false;
  constexpr std::string_view roots[] = {
      "/system", "/system_ext", "/product",       "/vendor",
      "/odm",    "/mnt",        "/debug_ramdisk", "/data/adb"};
  bool allowed = false;
  for (std::string_view root : roots) {
    if (path == root ||
        (path.size() > root.size() && path.substr(0, root.size()) == root &&
         path[root.size()] == '/')) {
      allowed = true;
      break;
    }
  }
  if (!allowed || path.find("//") != std::string_view::npos) return false;
  for (char character : path) {
    if (!((character >= 'a' && character <= 'z') ||
          (character >= 'A' && character <= 'Z') ||
          (character >= '0' && character <= '9') || character == '/' ||
          character == '_' || character == '-' || character == '.'))
      return false;
  }
  size_t start = 1;
  while (start < path.size()) {
    size_t end = path.find('/', start);
    if (end == std::string_view::npos) end = path.size();
    std::string_view component = path.substr(start, end - start);
    if (component == "." || component == "..") return false;
    start = end + 1;
  }
  return true;
}

inline bool ParseManifest(std::string_view contents,
                          std::vector<std::string>* paths) {
  paths->clear();
  if (contents.empty() || contents.size() > kMaximumManifestSize) return false;
  if (contents.substr(0, kManifestHeader.size()) != kManifestHeader)
    return false;
  contents.remove_prefix(kManifestHeader.size());
  std::vector<std::string> parsed;
  size_t start = 0;
  while (start < contents.size()) {
    size_t end = contents.find('\n', start);
    if (end == std::string_view::npos) end = contents.size();
    std::string_view path = contents.substr(start, end - start);
    if (!path.empty()) {
      if (!IsAllowedPath(path) || parsed.size() == kMaximumMounts ||
          std::find(parsed.begin(), parsed.end(), std::string(path)) !=
              parsed.end())
        return false;
      parsed.emplace_back(path);
    }
    start = end + 1;
  }
  if (parsed.empty()) return false;
  *paths = std::move(parsed);
  return true;
}

}
