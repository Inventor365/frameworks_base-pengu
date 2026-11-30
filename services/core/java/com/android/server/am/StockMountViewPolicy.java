package com.android.server.am;

import android.os.UserHandle;

final class StockMountViewPolicy {
    private StockMountViewPolicy() {}

    static boolean isSelected(boolean enabled, String configuration, int uid, String packageName,
        boolean sharedUid, boolean isolated, boolean systemApp, boolean regularZygote) {
        if (!enabled || configuration == null || configuration.length() > 16384 || uid < 0
            || packageName == null || packageName.isEmpty() || sharedUid || isolated || systemApp
            || !regularZygote) {
            return false;
        }
        int appId = UserHandle.getAppId(uid);
        if (appId < 10000 || appId > 19999)
            return false;
        String expected = UserHandle.getUserId(uid) + ":" + packageName;
        for (String entry : configuration.split(",")) {
            if (expected.equals(entry.trim()))
                return true;
        }
        return false;
    }
}
