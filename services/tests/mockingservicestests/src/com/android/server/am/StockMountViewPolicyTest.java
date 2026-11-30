package com.android.server.am;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.os.UserHandle;
import org.junit.Test;

public class StockMountViewPolicyTest {
    private static final String PACKAGE = "com.phonepe.app";

    private boolean selected(boolean enabled, String configuration, int uid, boolean shared,
        boolean isolated, boolean system, boolean regularZygote) {
        return StockMountViewPolicy.isSelected(
            enabled, configuration, uid, PACKAGE, shared, isolated, system, regularZygote);
    }

    @Test
    public void defaultsOffAndRequiresExactUserPackage() {
        assertFalse(selected(false, "0:" + PACKAGE, 10239, false, false, false, true));
        assertFalse(selected(true, "", 10239, false, false, false, true));
        assertFalse(selected(true, PACKAGE, 10239, false, false, false, true));
        assertFalse(selected(true, "0:" + PACKAGE + ".other", 10239, false, false, false, true));
        assertTrue(selected(true, "0:" + PACKAGE, 10239, false, false, false, true));
    }

    @Test
    public void scopesSecondaryUsers() {
        int secondaryUid = UserHandle.getUid(10, 10239);
        assertFalse(selected(true, "0:" + PACKAGE, secondaryUid, false, false, false, true));
        assertTrue(selected(true, "10:" + PACKAGE, secondaryUid, false, false, false, true));
    }

    @Test
    public void excludesSharedSystemAndIsolatedProcesses() {
        String configuration = "0:" + PACKAGE;
        assertFalse(selected(true, configuration, 10239, true, false, false, true));
        assertFalse(selected(true, configuration, 10239, false, true, false, true));
        assertFalse(selected(true, configuration, 10239, false, false, true, true));
        assertFalse(selected(true, configuration, 10239, false, false, false, false));
    }

    @Test
    public void excludesNonApplicationUidRanges() {
        for (int uid : new int[] {-1, 0, 1000, 9999, 20000, 99000}) {
            assertFalse(selected(true, "0:" + PACKAGE, uid, false, false, false, true));
        }
    }

    @Test
    public void rejectsMissingAndOversizedConfiguration() {
        assertFalse(selected(true, null, 10239, false, false, false, true));
        assertFalse(selected(true, " ".repeat(16385), 10239, false, false, false, true));
    }

    @Test
    public void requiresOwningPackageIdentity() {
        assertFalse(StockMountViewPolicy.isSelected(
            true, "0:" + PACKAGE, 10239, null, false, false, false, true));
        assertFalse(StockMountViewPolicy.isSelected(
            true, "0:" + PACKAGE, 10239, "other.app", false, false, false, true));
    }
}
