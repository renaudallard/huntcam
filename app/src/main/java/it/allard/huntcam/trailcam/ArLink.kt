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

package it.allard.huntcam.trailcam

import android.content.Context
import com.xlink.arlink.ArLinkApi
import it.allard.huntcam.AppLog
import it.allard.huntcam.camera.FrameSink
import it.allard.huntcam.camera.VideoFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Coroutine face of libArLink: login, JSON commands matched to their
 * replies by sequence number, thumbnails, downloads and live frames. The
 * library is process wide, so this is a singleton. A camera that does not
 * answer in time is an IOException, never a silent cancellation.
 */
internal object ArLink : ArLinkApi.Listener {
    private const val TAG = "arlink"
    private const val COMMAND_TIMEOUT_MS = 30_000L

    // Thumbnails take a second or two; a lost one must not hold the queue long.
    private const val THUMB_TIMEOUT_MS = 10_000L

    @Volatile
    private var api: ArLinkApi? = null
    private val seq = AtomicInteger()
    private val logins = ConcurrentHashMap<Int, CompletableDeferred<Int>>()
    private val replies = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val thumbs = ConcurrentHashMap<Pair<Int, Int>, CompletableDeferred<ByteArray>>()
    private val thumbLock = Mutex()
    private val downloads = ConcurrentHashMap<Pair<Int, Int>, Channel<Chunk>>()
    private val playbacks = ConcurrentHashMap<Int, PlaybackSink>()

    @Volatile
    var sink: FrameSink? = null

    @Volatile
    var onDisconnect: ((Int) -> Unit)? = null

    private var framesSeen = 0

    /** Load the user's copy of the library once. False when it is missing. */
    @Synchronized
    fun load(context: Context): Boolean {
        if (api != null) return true
        val f = ArLinkLibrary.file(context)
        if (!f.isFile && !ArLinkLibrary.importInstalled(context)) return false
        // The library needs the C++ runtime HuntCam ships for libVLC.
        System.loadLibrary("c++_shared")
        val a = ArLinkApi.load(f.path, this)
        a.setLogPath(File(context.getExternalFilesDir(null) ?: context.filesDir, "arlink.log").path, 5 * 1024 * 1024)
        AppLog.i(TAG, "loaded ${a.getSdkVersion()}, init ${a.init()}")
        api = a
        return true
    }

    /** Log in to a camera, returning its session handle. */
    suspend fun login(uid: String, pwd: String, connType: Int, timeoutS: Int, a: Int, b: Int): Int {
        val lib = api ?: throw IOException("ArLink not loaded")
        val s = seq.incrementAndGet()
        val result = CompletableDeferred<Int>()
        logins[s] = result
        try {
            // The camera's clock is set from the phone's local time.
            val c = Calendar.getInstance()
            val offset = c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)
            val local = ((System.currentTimeMillis() + offset) / 1000).toInt()
            val handle = lib.logIn(uid, pwd, s, connType, local, timeoutS, a, b)
            AppLog.i(TAG, "logIn $uid pwd ${AppLog.secret(pwd)} type $connType seq $s -> handle $handle")
            if (handle < 0) throw IOException("login refused ($handle)")
            val err = withTimeoutOrNull((timeoutS + 5) * 1000L) { result.await() }
                ?: throw IOException("camera did not answer the login")
            if (err == -2) throw IOException("wrong camera password")
            if (err != 0) throw IOException("login failed ($err)")
            return handle
        } finally {
            logins.remove(s)
        }
    }

    fun logout(handle: Int) {
        AppLog.i(TAG, "logOut $handle -> ${api?.logOut(handle)}")
        // Nothing more will come: fail what still waits instead of timing out.
        val gone = IOException("camera disconnected")
        downloads.values.forEach { it.close(gone) }
        thumbs.values.forEach { it.completeExceptionally(gone) }
        playbacks.values.forEach { it.fail(gone) }
        playbacks.clear()
    }

    /** Send [json] and return the camera's JSON reply. */
    suspend fun command(handle: Int, json: JSONObject, timeoutMs: Long = COMMAND_TIMEOUT_MS): JSONObject {
        val lib = api ?: throw IOException("ArLink not loaded")
        val s = seq.incrementAndGet()
        val reply = CompletableDeferred<String>()
        replies[s] = reply
        try {
            val text = json.toString()
            val rc = lib.sendCommand(handle, text, text.length, s)
            AppLog.i(TAG, "send seq $s rc $rc: $text")
            if (rc < 0) throw IOException("send failed ($rc)")
            val answer = withTimeoutOrNull(timeoutMs) { reply.await() }
                ?: throw IOException("camera did not answer command ${json.optInt("cmdId")}")
            AppLog.i(TAG, "reply seq $s: ${answer.take(600)}")
            return JSONObject(answer)
        } finally {
            replies.remove(s)
        }
    }

    /**
     * Ask for a thumbnail and wait for its data. One at a time: asked for
     * nine at once, a WT09 acknowledged all and sent only seven.
     */
    suspend fun thumbnail(handle: Int, fileType: Int, dir: Int, num: Int): ByteArray = thumbLock.withLock {
        val key = dir to num
        val data = CompletableDeferred<ByteArray>()
        thumbs[key] = data
        try {
            command(handle, filesCommand(772, "thumbnailReqs", fileType, dir, num))
            withTimeoutOrNull(THUMB_TIMEOUT_MS) { data.await() }
                ?: throw IOException("camera sent no thumbnail for $dir/$num")
        } finally {
            thumbs.remove(key)
        }
    }

    /** Download one file into [out], chunk by chunk as the camera sends it. */
    /**
     * Download one file into [out], chunk by chunk as the camera sends it,
     * telling [progress] the percentage done.
     */
    suspend fun download(handle: Int, fileType: Int, dir: Int, num: Int, out: OutputStream, progress: (Int) -> Unit) {
        val key = dir to num
        val chunks = Channel<Chunk>(Channel.UNLIMITED)
        downloads[key] = chunks
        val start = System.nanoTime()
        try {
            command(handle, filesCommand(1285, "downloadReqs", fileType, dir, num))
            var bytes = 0L
            var logged = -1
            // Each chunk must arrive within the command timeout.
            while (true) {
                val next = withTimeoutOrNull(COMMAND_TIMEOUT_MS) { chunks.receiveCatching() }
                    ?: throw IOException("download of $dir/$num stalled after ${bytes}B")
                if (next.isClosed) {
                    next.exceptionOrNull()?.let { throw IOException(it.message, it) }
                    break
                }
                val c = next.getOrThrow()
                out.write(c.data)
                bytes += c.data.size
                val pct = if (c.total > 0) (c.index + 1) * 100 / c.total else 100
                progress(pct)
                if (pct / 10 != logged) {
                    logged = pct / 10
                    AppLog.i(TAG, "download $dir/$num chunk ${c.index + 1}/${c.total}, ${bytes}B, $pct%")
                }
            }
            AppLog.i(TAG, "downloaded $dir/$num: ${bytes}B in ${(System.nanoTime() - start) / 1_000_000}ms")
        } finally {
            downloads.remove(key)
        }
    }

    private class Chunk(val data: ByteArray, val index: Int, val total: Int)

    /** Receives one recorded video played back, on the library's threads. */
    interface PlaybackSink {
        fun video(data: ByteArray, len: Int, hevc: Boolean, key: Boolean, width: Int, height: Int, ms: Long)

        fun audio(data: ByteArray, len: Int, ms: Long)

        fun end()

        fun fail(e: IOException)
    }

    /**
     * Play a recorded file back into [sink], the way TrailCam Go saves
     * videos: the camera does not send them through the download command.
     * Returns the session to stop and the frame count announced.
     */
    suspend fun startPlayback(handle: Int, fileType: Int, dir: Int, num: Int, sink: PlaybackSink): Pair<Int, Int> {
        // TrailCam Go picks a random session in 10000..99999.
        var session: Int
        do {
            session = Random.nextInt(10_000, 100_000)
        } while (playbacks.putIfAbsent(session, sink) != null)
        try {
            val r = command(
                handle,
                JSONObject().put("cmdId", 769).put("fileType", fileType).put("dirNum", dir).put("mediaNum", num)
                    .put("sessionNo", session),
            )
            val ret = r.optInt("startPbRet", -1)
            if (ret != 0) throw IOException("camera refused to play $dir/$num ($ret)")
            val frames = r.optInt("totalFrame")
            AppLog.i(TAG, "playback $dir/$num session $session: $frames frames, ${r.optInt("totalTime")}ms")
            return session to frames
        } catch (e: Exception) {
            playbacks.remove(session)
            throw e
        }
    }

    suspend fun stopPlayback(handle: Int, session: Int) {
        playbacks.remove(session)
        command(handle, JSONObject().put("cmdId", 770))
    }

    private fun filesCommand(cmd: Int, list: String, fileType: Int, dir: Int, num: Int) = JSONObject()
        .put("cmdId", cmd)
        .put(list, JSONArray().put(JSONObject().put("fileType", fileType).put("dirNum", dir).put("mediaNum", num)))

    /* Library callbacks, on its own threads. */

    override fun onLoginResult(handle: Int, errCode: Int, seq: Int) {
        AppLog.i(TAG, "onLoginResult handle $handle err $errCode seq $seq")
        logins[seq]?.complete(errCode)
    }

    override fun onCmdResult(handle: Int, errCode: Int, json: ByteArray?, seq: Int) {
        val r = replies[seq] ?: return AppLog.w(TAG, "unexpected reply seq $seq err $errCode")
        if (errCode != 0) {
            AppLog.w(TAG, "command seq $seq error $errCode")
            r.completeExceptionally(IOException("camera error $errCode"))
        } else {
            r.complete(String(json ?: ByteArray(0), Charsets.UTF_8))
        }
    }

    override fun onEvent(handle: Int, json: ByteArray?, seq: Int) {
        AppLog.i(TAG, "event handle $handle: ${String(json ?: ByteArray(0), Charsets.UTF_8)}")
    }

    override fun onDisconnected(handle: Int) {
        AppLog.w(TAG, "disconnected handle $handle")
        onDisconnect?.invoke(handle)
    }

    override fun onVideo(
        handle: Int, data: ByteArray?, len: Int, codec: Int, ts: Long, seq: Int,
        keyFrame: Int, width: Int, height: Int,
    ) {
        if (data == null || len <= 0 || len > data.size) return
        // The first frames and every 300th show what the camera really sends.
        if (framesSeen++ % 300 == 0) {
            AppLog.i(
                TAG,
                "frame ${framesSeen - 1}: ${len}B codec $codec ts $ts seq $seq key $keyFrame ${width}x$height",
            )
        }
        sink?.onFrame(VideoFrame(data, len, codec == 1, keyFrame == 1, width, height))
    }

    override fun onThumbnail(
        handle: Int, devId: String?, dirNum: Int, mediaNum: Int, mediaId: Int, size: Int, data: ByteArray?,
    ) {
        AppLog.i(TAG, "thumbnail $dirNum/$mediaNum id $mediaId ${size}B of ${data?.size}B")
        // The library hands over its whole 512 KB buffer.
        if (data != null && size in 1..data.size) thumbs[dirNum to mediaNum]?.complete(data.copyOf(size))
    }

    override fun onDownload(
        handle: Int, devId: String?, dirNum: Int, mediaNum: Int, mediaId: Int, len: Int, data: ByteArray?,
        total: Int, index: Int,
    ) {
        val ch = downloads[dirNum to mediaNum]
            ?: return AppLog.w(TAG, "download data for $dirNum/$mediaNum nobody asked for")
        if (data != null && len in 1..data.size) ch.trySend(Chunk(data.copyOf(len), index, total))
        // A single packet when total is 0, else the last index closes it.
        if (total <= 0 || index >= total - 1) ch.close()
    }

    override fun onPlaybackVideo(
        handle: Int, data: ByteArray?, len: Int, codec: Int, ts: Long, seq: Int, frameType: Int, width: Int,
        height: Int, session: Int, seekSeq: Int,
    ) {
        val sink = playbacks[session] ?: return
        if (data == null || len <= 0 || len > data.size) return
        sink.video(data, len, codec == 1, frameType == 1, width, height, ts)
    }

    override fun onPlaybackAudio(
        handle: Int, data: ByteArray?, len: Int, codec: Int, ts: Long, seq: Int, session: Int, seekSeq: Int,
    ) {
        val sink = playbacks[session] ?: return
        if (data == null || len <= 0 || len > data.size) return
        sink.audio(data, len, ts)
    }

    override fun onPlaybackEnd(handle: Int, session: Int, seekSeq: Int) {
        AppLog.i(TAG, "playback session $session ended")
        playbacks[session]?.end()
    }

    fun resetFrameLog() {
        framesSeen = 0
    }
}
