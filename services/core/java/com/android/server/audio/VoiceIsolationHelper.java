/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.audio;

import android.app.ActivityManager;
import android.content.Context;
import android.database.ContentObserver;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.AudioSystem;
import android.os.Handler;
import android.os.HandlerExecutor;
import android.os.Process;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;
import android.util.Xml;

import com.android.internal.os.BackgroundThread;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Voice isolation for calls, following OPlus' "Vocal prominence" (AudioServiceExtImpl in stock
 * ColorOS, voice_isolation_support_v2). The vendor audio HAL does the processing: it routes the
 * call TX graph through PAL's voice_isolation custom config when told to. This class only tells
 * it when, using the same two parameters and the same rules as stock:
 *
 * <ul>
 *   <li>{@code op_voice_call_nc_enabled=<0|1>}: the user's switch, sent when it changes.
 *   <li>{@code update_voice_call_nc_state=<0|1>}: whether the current call gets isolation. On for
 *       cellular calls, and for VoIP calls by a whitelisted app that is recording from the mic,
 *       while the call is on the earpiece or speaker.
 * </ul>
 */
final class VoiceIsolationHelper {
    private static final String TAG = "VoiceIsolation";

    /** Device support, set by the device tree. */
    private static final String PROP_SUPPORTED = "ro.oplus.audio.voice_isolation";
    /** The user's switch. */
    static final String SETTING = "penguin_voice_isolation";

    private static final String KEY_SWITCH = "op_voice_call_nc_enabled=";
    private static final String KEY_STATE = "update_voice_call_nc_state=";

    private static final String WHITELIST = "vocalprominence-whitelist.xml";
    private static final String[] WHITELIST_DIRS = {
        "/product/etc", "/system_ext/etc", "/odm/etc", "/vendor/etc",
    };
    private static final String TELECOM = "com.android.server.telecom";

    private final Context mContext;
    private final Handler mHandler = BackgroundThread.getHandler();
    private final Set<String> mWhitelist = new HashSet<>();

    // Handler thread only.
    private AudioManager mAudioManager;
    private int mMode = AudioSystem.MODE_NORMAL;
    private int mModeOwnerUid;
    private int mLastSwitch = -1;
    private int mLastState = -1;

    static VoiceIsolationHelper createIfSupported(Context context) {
        return SystemProperties.getBoolean(PROP_SUPPORTED, false)
                ? new VoiceIsolationHelper(context) : null;
    }

    private VoiceIsolationHelper(Context context) {
        mContext = context;
    }

    /** Called from AudioService.onSystemReady(). */
    void onSystemReady() {
        mHandler.post(() -> {
            loadWhitelist();
            mAudioManager = mContext.getSystemService(AudioManager.class);
            final HandlerExecutor executor = new HandlerExecutor(mHandler);
            mAudioManager.addOnCommunicationDeviceChangedListener(executor, d -> update());
            mAudioManager.registerAudioRecordingCallback(new AudioManager.AudioRecordingCallback() {
                @Override
                public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    update();
                }
            }, mHandler);
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(SETTING), false,
                    new ContentObserver(mHandler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            update();
                        }
                    }, UserHandle.USER_ALL);
            update();
        });
    }

    /** Called by AudioService whenever the audio mode or its owner changes. */
    void onModeChanged(int mode, int ownerUid) {
        mHandler.post(() -> {
            mMode = mode;
            mModeOwnerUid = ownerUid;
            update();
        });
    }

    /** audioserver restarted: the HAL lost both parameters. */
    void onAudioServerDied() {
        mHandler.post(() -> {
            mLastSwitch = -1;
            mLastState = -1;
            update();
        });
    }

    private void update() {
        if (mAudioManager == null) return;
        final boolean on = Settings.Secure.getIntForUser(mContext.getContentResolver(), SETTING,
                0, ActivityManager.getCurrentUser()) == 1;
        final int sw = on ? 1 : 0;
        if (sw != mLastSwitch) {
            mLastSwitch = sw;
            Log.d(TAG, "switch = " + sw);
            AudioSystem.setParameters(KEY_SWITCH + sw);
        }
        final int state = on && callQualifies() ? 1 : 0;
        if (state != mLastState) {
            mLastState = state;
            Log.d(TAG, "state = " + state + " mode = " + mMode + " owner = " + mModeOwnerUid);
            AudioSystem.setParameters(KEY_STATE + state);
        }
    }

    private boolean callQualifies() {
        if (mMode != AudioSystem.MODE_IN_CALL && mMode != AudioSystem.MODE_IN_COMMUNICATION) {
            return false;
        }
        // v2 hardware: handset and speaker only.
        final AudioDeviceInfo device = mAudioManager.getCommunicationDevice();
        if (device == null) return false;
        final int type = device.getType();
        if (type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                && type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            return false;
        }
        if (mMode == AudioSystem.MODE_IN_CALL) {
            return mWhitelist.isEmpty() || mWhitelist.contains(TELECOM);
        }
        // VoIP managed by Telecom sets the mode from system_server.
        if (UserHandle.getAppId(mModeOwnerUid) == Process.SYSTEM_UID) return true;
        return ownerInWhitelist() && ownerIsRecording();
    }

    private boolean ownerInWhitelist() {
        final String[] pkgs = mContext.getPackageManager().getPackagesForUid(mModeOwnerUid);
        if (pkgs == null) return false;
        for (String pkg : pkgs) {
            if (mWhitelist.contains(pkg)) return true;
        }
        return false;
    }

    private boolean ownerIsRecording() {
        for (AudioRecordingConfiguration config : mAudioManager.getActiveRecordingConfigurations()) {
            if (config.getClientUid() == mModeOwnerUid && !config.isClientSilenced()) return true;
        }
        return false;
    }

    private void loadWhitelist() {
        for (String dir : WHITELIST_DIRS) {
            final File file = new File(dir, WHITELIST);
            if (!file.exists()) continue;
            try (InputStream in = new FileInputStream(file)) {
                final XmlPullParser parser = Xml.newPullParser();
                parser.setInput(in, null);
                for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT;
                        event = parser.next()) {
                    if (event == XmlPullParser.START_TAG && "name".equals(parser.getName())) {
                        mWhitelist.add(parser.nextText().trim());
                    }
                }
                Log.i(TAG, "loaded " + mWhitelist.size() + " apps from " + file);
            } catch (Exception e) {
                Log.e(TAG, "failed to read " + file, e);
            }
            return;
        }
        Log.w(TAG, "no " + WHITELIST + "; cellular calls only");
    }
}
