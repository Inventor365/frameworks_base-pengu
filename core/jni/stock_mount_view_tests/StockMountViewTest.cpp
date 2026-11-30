#include <gtest/gtest.h>

#include "../StockMountView.h"

namespace android::stock_mount_view {

TEST(StockMountView, AcceptsExplicitMountTargets) {
  std::vector<std::string> paths;
  ASSERT_TRUE(
      ParseManifest("stock-mount-view-v1\n/system/framework/services.jar\n/mnt/"
                    "penguin_services_test\n",
                    &paths));
  EXPECT_EQ(2U, paths.size());
}

TEST(StockMountView, RejectsEmptyManifest) {
  std::vector<std::string> paths;
  EXPECT_FALSE(ParseManifest("", &paths));
  EXPECT_FALSE(ParseManifest("\n\n", &paths));
  EXPECT_FALSE(ParseManifest("stock-mount-view-v1\n", &paths));
  EXPECT_FALSE(ParseManifest("/mnt/target\n", &paths));
}

TEST(StockMountView, RejectsUnrelatedRootsAndPrefixConfusion) {
  EXPECT_FALSE(IsAllowedPath("/"));
  EXPECT_FALSE(IsAllowedPath("/proc/self/mountinfo"));
  EXPECT_FALSE(IsAllowedPath("/data/user/0/com.phonepe.app"));
  EXPECT_FALSE(IsAllowedPath("/system_other/example"));
  EXPECT_FALSE(IsAllowedPath("/data/adb_other/example"));
}

TEST(StockMountView, RejectsAmbiguousComponents) {
  EXPECT_FALSE(IsAllowedPath("/system/../data/adb"));
  EXPECT_FALSE(IsAllowedPath("/system/./framework"));
  EXPECT_FALSE(IsAllowedPath("/system/framework/.."));
  EXPECT_FALSE(IsAllowedPath("/system//framework"));
  EXPECT_FALSE(IsAllowedPath("/system/framework/"));
}

TEST(StockMountView, RejectsControlAndWhitespace) {
  EXPECT_FALSE(IsAllowedPath(" /system/framework"));
  EXPECT_FALSE(IsAllowedPath("/system/framework\r"));
  EXPECT_FALSE(IsAllowedPath(std::string("/system/a\0hidden", 16)));
  EXPECT_FALSE(IsAllowedPath("/system/framework\tfile"));
}

TEST(StockMountView, RejectsDuplicateTargetsAndClearsOutput) {
  std::vector<std::string> paths{"stale"};
  EXPECT_FALSE(ParseManifest(
      "stock-mount-view-v1\n/system/framework\n/system/framework\n", &paths));
  EXPECT_TRUE(paths.empty());
}

TEST(StockMountView, LimitsManifestSize) {
  std::vector<std::string> paths;
  EXPECT_FALSE(
      ParseManifest(std::string(kMaximumManifestSize + 1, 'a'), &paths));
}

TEST(StockMountView, LimitsTargetCount) {
  std::vector<std::string> paths;
  std::string contents(kManifestHeader);
  for (size_t index = 0; index < kMaximumMounts; index++) {
    contents += "/mnt/target" + std::to_string(index) + "\n";
  }
  EXPECT_TRUE(ParseManifest(contents, &paths));
  contents += "/mnt/extra\n";
  EXPECT_FALSE(ParseManifest(contents, &paths));
  EXPECT_TRUE(paths.empty());
}

TEST(StockMountView, LimitsPathLength) {
  EXPECT_FALSE(IsAllowedPath("/mnt/" + std::string(4096, 'a')));
}

}
