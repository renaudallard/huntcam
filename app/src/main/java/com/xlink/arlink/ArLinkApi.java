/*
 * Copyright (c) 2026, Renaud Allard <renaud@allard.it>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF
 * THE POSSIBILITY OF SUCH DAMAGES.
 */

package com.xlink.arlink;

import android.annotation.SuppressLint;

/**
 * The Java side libArLink.so binds to. The library comes from the user's
 * own TrailCam Go install and is never shipped with HuntCam. It looks this
 * class up by name and calls the static callbacks below by name and
 * signature, so neither may change. Everything is forwarded to one
 * {@link Listener}, from the library's own threads.
 */
public final class ArLinkApi {

    /** Receives every callback. Implementations must be quick and thread safe. */
    public interface Listener {
        void onLoginResult(int handle, int errCode, int seq);

        void onCmdResult(int handle, int errCode, byte[] json, int seq);

        void onEvent(int handle, byte[] json, int seq);

        void onDisconnected(int handle);

        void onVideo(int handle, byte[] data, int len, int codec, long ts, int seq, int keyFrame, int width,
                     int height);

        /** [data] is a fixed size buffer; the image is its first [size] bytes. */
        void onThumbnail(int handle, String devId, int dirNum, int mediaNum, int mediaId, int size, byte[] data);

        void onDownload(int handle, String devId, int dirNum, int mediaNum, int mediaId, int len, byte[] data,
                        int total, int index);

        /** A recorded video played back: codec 1 is H.265, frameType 1 a keyframe, ts in ms. */
        void onPlaybackVideo(int handle, byte[] data, int len, int codec, long ts, int seq, int frameType, int width,
                             int height, int session, int seekSeq);

        /** ADTS AAC, ts in ms. */
        void onPlaybackAudio(int handle, byte[] data, int len, int codec, long ts, int seq, int session, int seekSeq);

        void onPlaybackEnd(int handle, int session, int seekSeq);
    }

    private static volatile Listener listener;
    private static volatile ArLinkApi instance;

    private ArLinkApi() {
    }

    /**
     * Loads the library from [path]; only this class may do it, see
     * JNI_OnLoad. It cannot be packaged, so loadLibrary is not an option.
     */
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    public static synchronized ArLinkApi load(String path, Listener l) {
        if (instance == null) {
            System.load(path);
            instance = new ArLinkApi();
        }
        listener = l;
        return instance;
    }

    public native int init();

    public native String getSdkVersion();

    public native int setLogPath(String path, int maxBytes);

    public native int setLogsPath(String path);

    public native int setP2pApiLogPath(String path);

    public native int logIn(String uid, String pwd, int seq, int connType, int localTimeSec, int timeoutS,
                            int a, int b);

    public native int logOut(int handle);

    public native int sendCommand(int handle, String json, int len, int seq);

    public native int sendTalkData(int handle, byte[] data, int len, int a, int b);

    public native int sendOtaData(int handle, byte[] data, int a, int b, int c, int d, byte[] e, int f);

    public native int[] YUV420P2ARGB8888(byte[] yuv, int width, int height);

    /* Called from native code. */

    public static void onLoginResult(int handle, int errCode, int seq) {
        Listener l = listener;
        if (l != null) l.onLoginResult(handle, errCode, seq);
    }

    public static void onCmdResult(int handle, int errCode, byte[] json, int seq) {
        Listener l = listener;
        if (l != null) l.onCmdResult(handle, errCode, json, seq);
    }

    public static void onEvent(int handle, byte[] json, int seq) {
        Listener l = listener;
        if (l != null) l.onEvent(handle, json, seq);
    }

    public static void onDisconnected(int handle) {
        Listener l = listener;
        if (l != null) l.onDisconnected(handle);
    }

    public static void OnVideo_RecvData(int handle, byte[] data, int len, int codec, long ts, int seq,
                                        int keyFrame, int width, int height) {
        Listener l = listener;
        if (l != null) l.onVideo(handle, data, len, codec, ts, seq, keyFrame, width, height);
    }

    public static void OnThumbnail_RecvData(int handle, String devId, int dirNum, int mediaNum, int mediaId,
                                            int size, byte[] data) {
        Listener l = listener;
        if (l != null) l.onThumbnail(handle, devId, dirNum, mediaNum, mediaId, size, data);
    }

    public static void OnFileDownload_RecvData(int handle, String devId, int dirNum, int mediaNum, int mediaId,
                                               int len, byte[] data, int total, int index) {
        Listener l = listener;
        if (l != null) l.onDownload(handle, devId, dirNum, mediaNum, mediaId, len, data, total, index);
    }

    public static void OnPBVideo_RecvData(int handle, byte[] data, int len, int codec, long ts, int seq,
                                          int frameType, int width, int height, int session, int seekSeq) {
        Listener l = listener;
        if (l != null) l.onPlaybackVideo(handle, data, len, codec, ts, seq, frameType, width, height, session, seekSeq);
    }

    public static void OnPBAudio_RecvData(int handle, byte[] data, int len, int codec, long ts, int seq, int session,
                                          int seekSeq) {
        Listener l = listener;
        if (l != null) l.onPlaybackAudio(handle, data, len, codec, ts, seq, session, seekSeq);
    }

    public static void OnPBEnd(int handle, int session, int seekSeq) {
        Listener l = listener;
        if (l != null) l.onPlaybackEnd(handle, session, seekSeq);
    }

    /* Live audio, seeking and firmware update are not used yet. */

    public static void OnAudio_RecvData(int handle, byte[] data, int len, int a, long ts, int b) {
    }

    public static void OnPBSeek(int handle, int session, long ts, int seekSeq) {
    }

    public static void OnOtaResult(int handle, int result) {
    }
}
