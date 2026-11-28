/*
 * Copyright (C) 2026 The LunarisAOSP Project
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.os;

import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IOptimizationEngine;
import android.os.OperationCanceledException;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Slog;

import com.android.server.LocalManagerRegistry;
import com.android.server.art.ArtManagerLocal;
import com.android.server.art.model.ArtFlags;
import com.android.server.art.model.DexoptParams;
import com.android.server.art.model.DexoptResult;
import com.android.server.art.model.DexoptStatus;
import com.android.server.pm.PackageManagerLocal;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * On-demand app compilation, based on Lunaris' OptimizationEngine but limited to the parts that
 * make apps faster: compiling the apps that are actually used (useful right after flashing a
 * build, before idle maintenance has run) and compiling chosen apps with a chosen filter.
 *
 * ART never downgrades existing code here (no FLAG_SHOULD_DOWNGRADE), so asking for a weaker
 * filter than an app already has is a no-op rather than a regression.
 */
public final class OptimizationManagerService extends IOptimizationEngine.Stub {
    private static final String TAG = "OptimizationManager";
    private static final String PERMISSION = "android.permission.MANAGE_DEVICE_OPTIMIZATION";

    static final String FILTER_SPEED_PROFILE = "speed-profile";
    static final String FILTER_SPEED = "speed";
    static final String FILTER_VERIFY = "verify";
    private static final List<String> FILTERS =
            Arrays.asList(FILTER_SPEED_PROFILE, FILTER_SPEED, FILTER_VERIFY);

    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    private static final long HEAVY_USE_MS = 60L * 60 * 1000;
    private static final int PAGE_SIZE = 50;
    private static final int FULL_COMPILE_MIN_BATTERY = 25;
    /** ART's compilation reason for user-requested compilation. */
    private static final String REASON_CMDLINE = "cmdline";

    private final Context mContext;
    private final Handler mHandler;
    private final Object mLock = new Object();

    // Guarded by mLock.
    private final Map<String, Bundle> mApps = new LinkedHashMap<>();
    private final Bundle mState = new Bundle();
    private CancellationSignal mCancellation = new CancellationSignal();
    private long mNextId;
    private long mRevision;

    public OptimizationManagerService(Context context) {
        mContext = context;
        HandlerThread thread = new HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        mHandler = new Handler(thread.getLooper());
        mState.putString("status", "idle");
    }

    // ---------------------------------------------------------------------------------------
    // Binder interface
    // ---------------------------------------------------------------------------------------

    @Override
    public Bundle getSnapshot(int offset) {
        enforce();
        if (offset < 0) throw new IllegalArgumentException("Invalid app offset");
        synchronized (mLock) {
            Bundle page = new Bundle(mState);
            page.putLong("revision", mRevision);
            page.putStringArrayList("filters", new ArrayList<>(FILTERS));
            page.putInt("total", mApps.size());
            ArrayList<Bundle> rows = new ArrayList<>();
            int index = 0;
            for (Bundle row : mApps.values()) {
                if (index++ < offset) continue;
                rows.add(new Bundle(row));
                if (rows.size() == PAGE_SIZE) break;
            }
            page.putParcelableArrayList("rows", rows);
            return page;
        }
    }

    @Override
    public void refreshApps() {
        enforce();
        synchronized (mLock) {
            if (activeLocked()) throw new IllegalStateException("A compilation is running");
            setStateLocked("loading", "Reading apps");
        }
        mHandler.post(() -> scan(true));
    }

    @Override
    public long startAdaptive() {
        enforce();
        final long id;
        synchronized (mLock) {
            if (activeLocked()) throw new IllegalStateException("A compilation is running");
            id = beginRunLocked("Choosing apps from recent use");
        }
        mHandler.post(() -> {
            // Rescan without giving up the run, so no other request can start in between.
            if (!scan(false)) {
                synchronized (mLock) {
                    setStateLocked("failed", "Could not read the installed apps");
                }
                return;
            }
            Map<String, String> plan = adaptivePlan();
            synchronized (mLock) {
                setStateLocked("running", "Compiling " + plan.size() + " recently used apps");
                queueLocked(plan);
            }
            compile(plan);
        });
        return id;
    }

    @Override
    public long startPerApp(String[] packages, String filter) {
        enforce();
        if (packages == null || packages.length == 0) {
            throw new IllegalArgumentException("Select at least one app");
        }
        if (!FILTERS.contains(filter)) {
            throw new IllegalArgumentException("Unsupported compiler filter: " + filter);
        }
        final Map<String, String> plan = new LinkedHashMap<>();
        final long id;
        synchronized (mLock) {
            if (activeLocked()) throw new IllegalStateException("A compilation is running");
            for (String name : packages) {
                if (!mApps.containsKey(name)) {
                    throw new IllegalArgumentException("Refresh the app list first: " + name);
                }
                plan.put(name, filter);
            }
            id = beginRunLocked("Compiling " + plan.size() + " apps with " + filter);
            setStateLocked("running", mState.getString("detail"));
            queueLocked(plan);
        }
        mHandler.post(() -> compile(plan));
        return id;
    }

    @Override
    public void cancel() {
        enforce();
        CancellationSignal signal;
        synchronized (mLock) {
            if (!"running".equals(mState.getString("status"))) return;
            setStateLocked("cancelling", "Stopping after the current app");
            signal = mCancellation;
        }
        signal.cancel();
    }

    // ---------------------------------------------------------------------------------------
    // Work, on mHandler
    // ---------------------------------------------------------------------------------------

    /**
     * Rebuilds the app rows with their label, ART state and recent foreground time. With
     * {@code publishState} false the caller keeps owning the run state.
     */
    private boolean scan(boolean publishState) {
        final long token = Binder.clearCallingIdentity();
        try {
            PackageManager pm = mContext.getPackageManager();
            List<ApplicationInfo> installed = new ArrayList<>(pm.getInstalledApplications(0));
            installed.removeIf(app -> !eligible(app));
            Map<String, UsageStats> usage = recentUsage(14);
            Map<String, Bundle> found = new LinkedHashMap<>();
            for (ApplicationInfo app : installed) {
                Bundle row = new Bundle();
                row.putString("package", app.packageName);
                CharSequence label = app.loadLabel(pm);
                String title = label == null ? app.packageName : label.toString();
                row.putString("title", title.substring(0, Math.min(255, title.length())));
                row.putBoolean("system", (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
                UsageStats stats = usage.get(app.packageName);
                row.putLong("foreground_ms", stats == null ? 0 : stats.getTotalTimeInForeground());
                row.putLong("last_used", stats == null ? 0 : stats.getLastTimeUsed());
                row.putString("status", "ready");
                putArtState(row, app.packageName);
                found.put(app.packageName, row);
            }
            List<Bundle> sorted = new ArrayList<>(found.values());
            // Most used first, so the apps that matter are at the top of the list.
            sorted.sort((a, b) -> {
                int byUse = Long.compare(b.getLong("foreground_ms"), a.getLong("foreground_ms"));
                return byUse != 0 ? byUse
                        : a.getString("title", "").compareToIgnoreCase(b.getString("title", ""));
            });
            synchronized (mLock) {
                mApps.clear();
                for (Bundle row : sorted) mApps.put(row.getString("package"), row);
                mState.putBoolean("loaded", true);
                if (publishState) {
                    setStateLocked("ready", "Found " + mApps.size() + " apps with code");
                } else {
                    mRevision++;
                }
            }
            return true;
        } catch (RuntimeException | LinkageError e) {
            Slog.w(TAG, "Cannot read app compilation state", e);
            if (publishState) {
                synchronized (mLock) {
                    setStateLocked("failed", message(e));
                }
            }
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    /**
     * speed for apps in heavy use this week, speed-profile for anything used in the last two
     * weeks; everything else is left as it is.
     */
    private Map<String, String> adaptivePlan() {
        final long now = System.currentTimeMillis();
        Map<String, String> plan = new LinkedHashMap<>();
        synchronized (mLock) {
            for (Bundle row : mApps.values()) {
                long foreground = row.getLong("foreground_ms");
                long age = Math.max(0, now - row.getLong("last_used"));
                if (foreground <= 0 || age > 14 * DAY_MS) continue;
                plan.put(row.getString("package"),
                        foreground >= HEAVY_USE_MS && age <= 7 * DAY_MS
                                ? FILTER_SPEED : FILTER_SPEED_PROFILE);
            }
        }
        return plan;
    }

    private void compile(Map<String, String> plan) {
        final long token = Binder.clearCallingIdentity();
        int compiled = 0, skipped = 0, failed = 0;
        String stopped = "";
        boolean cancelled = false;
        final CancellationSignal cancellation;
        synchronized (mLock) {
            cancellation = mCancellation;
        }
        try {
            int index = 0;
            for (Map.Entry<String, String> entry : plan.entrySet()) {
                cancellation.throwIfCanceled();
                final String name = entry.getKey();
                String filter = entry.getValue();
                if (FILTER_SPEED.equals(filter) && !fullCompilationAllowed()) {
                    // Full compilation is heavy: keep it for when there is power to spare.
                    filter = FILTER_SPEED_PROFILE;
                }
                if (tooWarm()) {
                    throw new IllegalStateException("Stopped because the phone is too warm");
                }
                synchronized (mLock) {
                    Bundle row = mApps.get(name);
                    if (row != null) {
                        row.putString("status", "running");
                        row.putString("requested_filter", filter);
                    }
                    setStateLocked("running", "App " + (++index) + " / " + plan.size() + ": "
                            + name + " · " + filter);
                }
                Bundle result = compileApp(name, filter, cancellation);
                synchronized (mLock) {
                    Bundle row = mApps.get(name);
                    if (row != null) row.putAll(result);
                    mState.putInt("done", mState.getInt("done") + 1);
                    mRevision++;
                }
                switch (result.getString("status", "failed")) {
                    case "compiled": compiled++; break;
                    case "skipped": skipped++; break;
                    case "cancelled": throw new OperationCanceledException();
                    default: failed++;
                }
            }
        } catch (OperationCanceledException e) {
            cancelled = true;
            stopped = "Compilation cancelled";
        } catch (RuntimeException | LinkageError e) {
            stopped = message(e);
            failed++;
            Slog.w(TAG, "App compilation stopped", e);
        } finally {
            synchronized (mLock) {
                cancelled |= cancellation.isCanceled();
                for (String name : plan.keySet()) {
                    Bundle row = mApps.get(name);
                    if (row == null) continue;
                    String status = row.getString("status");
                    if ("queued".equals(status) || "running".equals(status)) {
                        row.putString("status", cancelled ? "cancelled" : "skipped");
                        row.putString("detail", stopped.isEmpty() ? "Not compiled" : stopped);
                    }
                }
                mState.putLong("finished", SystemClock.elapsedRealtime());
                setStateLocked(cancelled ? "cancelled" : failed > 0 ? "partial" : "completed",
                        "Compiled " + compiled + " · skipped " + skipped + " · failed " + failed
                                + (stopped.isEmpty() ? "" : "\n" + stopped));
            }
            Binder.restoreCallingIdentity(token);
        }
    }

    private Bundle compileApp(String packageName, String filter, CancellationSignal cancel) {
        Bundle row = new Bundle();
        row.putString("requested_filter", filter);
        ArtManagerLocal art = LocalManagerRegistry.getManager(ArtManagerLocal.class);
        PackageManagerLocal pm = LocalManagerRegistry.getManager(PackageManagerLocal.class);
        if (art == null || pm == null) {
            throw new IllegalStateException("ART Service is not ready");
        }
        DexoptParams params = new DexoptParams.Builder(REASON_CMDLINE)
                .setFlags(ArtFlags.FLAG_FOR_PRIMARY_DEX | ArtFlags.FLAG_SKIP_IF_STORAGE_LOW)
                // The user is waiting on the screen for this.
                .setPriorityClass(ArtFlags.PRIORITY_INTERACTIVE)
                .setCompilerFilter(filter)
                .build();
        try (PackageManagerLocal.FilteredSnapshot snapshot = pm.withFilteredSnapshot()) {
            DexoptResult result = art.dexoptPackage(snapshot, packageName, params, cancel);
            int status = result.getFinalStatus();
            if (status == DexoptResult.DEXOPT_CANCELLED) {
                row.putString("status", "cancelled");
                return row;
            }
            row.putString("status", status == DexoptResult.DEXOPT_PERFORMED ? "compiled"
                    : status == DexoptResult.DEXOPT_SKIPPED ? "skipped" : "failed");
            LinkedHashSet<String> details = new LinkedHashSet<>();
            for (DexoptResult.PackageDexoptResult pkg : result.getPackageDexoptResults()) {
                for (DexoptResult.DexContainerFileDexoptResult item
                        : pkg.getDexContainerFileDexoptResults()) {
                    if (item.getStatus() == DexoptResult.DEXOPT_FAILED) {
                        details.add("ART could not compile "
                                + new File(item.getDexContainerFile()).getName()
                                + " (" + item.getAbi() + ")");
                    }
                    if ((item.getExtendedStatusFlags()
                            & DexoptResult.EXTENDED_SKIPPED_STORAGE_LOW) != 0) {
                        details.add("Skipped: storage is low");
                    }
                }
            }
            if (details.isEmpty() && status == DexoptResult.DEXOPT_SKIPPED) {
                details.add("Already compiled at least this well");
            }
            row.putString("detail", limited(String.join("\n", details)));
        } catch (IllegalArgumentException e) {
            // ART rejects packages it cannot compile (for example, one just uninstalled).
            row.putString("status", "failed");
            row.putString("detail", message(e));
            Slog.w(TAG, "ART rejected " + packageName + " with " + filter, e);
        }
        putArtState(row, packageName);
        return row;
    }

    /** Puts the current compiler filter and a short state of the app's primary dex files. */
    private static void putArtState(Bundle row, String packageName) {
        try {
            ArtManagerLocal art = LocalManagerRegistry.getManager(ArtManagerLocal.class);
            PackageManagerLocal pm = LocalManagerRegistry.getManager(PackageManagerLocal.class);
            if (art == null || pm == null) throw new IllegalStateException("ART Service is not ready");
            try (PackageManagerLocal.FilteredSnapshot snapshot = pm.withFilteredSnapshot()) {
                DexoptStatus status = art.getDexoptStatus(snapshot, packageName,
                        ArtFlags.FLAG_FOR_PRIMARY_DEX);
                LinkedHashSet<String> filters = new LinkedHashSet<>();
                boolean missing = false;
                boolean error = false;
                for (DexoptStatus.DexContainerFileDexoptStatus item
                        : status.getDexContainerFileDexoptStatuses()) {
                    String filter = item.getCompilerFilter();
                    filters.add(filter);
                    missing |= filter.startsWith("run-from-apk");
                    error |= "error".equals(filter);
                }
                row.putString("current_filter", limited(String.join(", ", filters)));
                row.putString("current_status", error ? "unavailable"
                        : filters.isEmpty() || missing ? "not_compiled"
                        : filters.size() > 1 ? "mixed" : "compiled");
            }
        } catch (RuntimeException e) {
            row.putString("current_filter", "");
            row.putString("current_status", "unavailable");
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private long beginRunLocked(String detail) {
        mCancellation = new CancellationSignal();
        mState.putLong("id", ++mNextId);
        mState.putLong("started", SystemClock.elapsedRealtime());
        mState.putLong("finished", 0);
        mState.putInt("done", 0);
        mState.putInt("selected_count", 0);
        for (Bundle row : mApps.values()) {
            row.putString("status", "ready");
            row.remove("detail");
            row.remove("requested_filter");
        }
        setStateLocked("loading", detail);
        return mNextId;
    }

    private void queueLocked(Map<String, String> plan) {
        mState.putInt("selected_count", plan.size());
        for (Map.Entry<String, String> entry : plan.entrySet()) {
            Bundle row = mApps.get(entry.getKey());
            if (row == null) continue;
            row.putString("status", "queued");
            row.putString("requested_filter", entry.getValue());
        }
        mRevision++;
    }

    private boolean activeLocked() {
        String status = mState.getString("status");
        return "loading".equals(status) || "running".equals(status)
                || "cancelling".equals(status);
    }

    private void setStateLocked(String status, String detail) {
        mState.putString("status", status);
        mState.putString("detail", detail == null ? "" : detail);
        mRevision++;
    }

    private Map<String, UsageStats> recentUsage(int days) {
        UsageStatsManager usm = mContext.getSystemService(UsageStatsManager.class);
        if (usm == null) return Collections.emptyMap();
        long now = System.currentTimeMillis();
        Map<String, UsageStats> stats = usm.queryAndAggregateUsageStats(now - days * DAY_MS, now);
        return stats == null ? Collections.emptyMap() : stats;
    }

    private boolean fullCompilationAllowed() {
        BatteryManager battery = mContext.getSystemService(BatteryManager.class);
        if (battery == null) return false;
        if (battery.isCharging()) return true;
        int percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return percent > FULL_COMPILE_MIN_BATTERY && percent <= 100;
    }

    private boolean tooWarm() {
        PowerManager power = mContext.getSystemService(PowerManager.class);
        return power != null
                && power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE;
    }

    private static boolean eligible(ApplicationInfo app) {
        return app != null && (app.flags & ApplicationInfo.FLAG_HAS_CODE) != 0
                && !app.isInstantApp() && !"android".equals(app.packageName);
    }

    private void enforce() {
        mContext.enforceCallingOrSelfPermission(PERMISSION, TAG);
    }

    private static String message(Throwable e) {
        return limited(e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    private static String limited(String value) {
        return value == null ? "" : value.substring(0, Math.min(2000, value.length()));
    }
}
