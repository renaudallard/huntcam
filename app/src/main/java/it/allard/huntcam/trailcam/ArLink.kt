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

import it.allard.huntcam.AppLog
import it.allard.huntcam.camera.AacPlayer
import it.allard.huntcam.camera.FrameSink
import it.allard.huntcam.camera.Mp4Writer
import it.allard.huntcam.camera.VideoFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** The camera refused the login password. */
internal class WrongPasswordException : IOException("wrong camera password")

/**
 * TrailCam Go's ArLink protocol over a PPPP session: login, JSON commands
 * matched to their replies by sequence number, thumbnails, downloads,
 * live and played back frames. One camera at a time, so a singleton. A
 * camera that does not answer in time is an IOException, never a silent
 * cancellation.
 */
internal object ArLink {
    private const val TAG = "arlink"
    private const val COMMAND_TIMEOUT_MS = 30_000L

    // Thumbnails take a second or two; a lost one must not hold the queue long.
    private const val THUMB_TIMEOUT_MS = 10_000L

    // After the PPPP handshake the camera says "ACK" on channel 0.
    private const val ACK_TIMEOUT_MS = 5_000L
    private val ACK = "ACK".toByteArray(Charsets.US_ASCII)

    private const val HEARTBEAT_MS = 3_000L
    private const val CMD_LOGIN = 0
    private const val CMD_HEARTBEAT = 525
    private const val CMD_START_PLAYBACK = 769
    private const val CMD_STOP_PLAYBACK = 770
    private const val CMD_PLAYBACK_CONTROL = 771
    private const val CMD_OTA_START = 1293
    private const val CMD_OTA_END = 1294

    // Heartbeats count from here so their replies never match a command.
    private const val HEARTBEAT_SEQ = 0x10000

    private const val CH_COMMAND = 0
    private const val CH_OTA = 1

    // TrailCam Go's library writes while less than 256 KiB wait, and gives up after 5 s without progress.
    private const val OTA_WAITING = 256
    private const val OTA_STALL_MS = 5_000L
    private val READ_CHANNELS = intArrayOf(0, 1, 2, 3, 4, 6)

    private val handles = AtomicInteger()
    private val seq = AtomicInteger()

    @Volatile
    private var link: Link? = null
    private val logins = ConcurrentHashMap<Int, CompletableDeferred<Int>>()
    private val replies = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val thumbs = ConcurrentHashMap<Pair<Int, Int>, CompletableDeferred<ByteArray>>()
    private val thumbLock = Mutex()
    private val downloads = ConcurrentHashMap<Pair<Int, Int>, Channel<Chunk>>()
    private val playbacks = ConcurrentHashMap<Int, PlaybackSink>()

    @Volatile
    var sink: FrameSink? = null

    /** Gets the live frames too while recording on the phone. */
    @Volatile
    var recorder: Mp4Writer? = null

    /** Plays the live sound while it is on. */
    @Volatile
    var player: AacPlayer? = null

    @Volatile
    var onDisconnect: ((Int) -> Unit)? = null

    /** Events the camera sends, as their JSON. */
    @Volatile
    var onEvent: ((JSONObject) -> Unit)? = null

    private var framesSeen = 0

    /** One logged in camera: its PPPP session and the threads reading it. */
    private class Link(val handle: Int) {
        lateinit var session: PpppSession

        @Volatile
        var token = 0L

        @Volatile
        var ended = false

        // Live frames are dropped from a damaged one until the next keyframe.
        @Volatile
        var needKey = false

        // Played back frames are dropped from a start command until its start frame.
        @Volatile
        var waitStart = false
        val heartbeats = AtomicInteger(HEARTBEAT_SEQ)

        fun close() {
            if (::session.isInitialized) session.close()
        }
    }

    /* A command or reply as the log may show it: passwords, unlock codes and place starred out. */
    private fun loggable(json: JSONObject): String {
        val shown = JSONObject(json.toString())
        for (k in json.keys()) {
            if (k in SECRET_FIELDS || k.startsWith("secureCode") || k.startsWith("charsecureCode")) {
                shown.put(k, AppLog.secret(json.opt(k)?.toString()))
            }
        }
        return shown.toString()
    }

    private val SECRET_FIELDS = setOf("password", "oldPsw", "newPsw", "longitude", "latitude")

    /** Log in to the camera [uid] on the local network, returning a session handle. */
    suspend fun login(uid: String, pwd: String, timeoutS: Int): Int {
        val did = Did.parse(uid)
        val deadline = System.nanoTime() / 1_000_000 + timeoutS * 1000L
        fun left() = deadline - System.nanoTime() / 1_000_000
        val l = Link(handles.incrementAndGet())
        while (true) {
            if (left() <= 0) throw IOException("camera did not answer the login")
            // Until the login is under way, a dropped session is only a retry.
            val s = PpppSession.connect(did, left(), onLost = { why -> if (link === l) lost(l, why) })
            val ack = try {
                withTimeoutOrNull(minOf(ACK_TIMEOUT_MS, left())) {
                    runInterruptible(Dispatchers.IO) { s.input(CH_COMMAND).readExactly(ACK.size) }
                }
            } catch (e: IOException) {
                AppLog.w(TAG, "session to $did dropped before the ACK, retrying: ${e.message}")
                s.close()
                continue
            } catch (e: Exception) {
                // Cancelled: nothing else knows of this session yet.
                s.close()
                throw e
            }
            if (ack != null && ack.contentEquals(ACK)) {
                l.session = s
                break
            }
            AppLog.w(TAG, "no ACK from $did, retrying")
            s.close()
        }
        link = l
        for (ch in READ_CHANNELS) daemon("arlink-$ch") { readLoop(l, ch) }
        val s = seq.incrementAndGet()
        val result = CompletableDeferred<Int>()
        logins[s] = result
        try {
            // The camera's clock is set from the phone's local time.
            val local = localSeconds()
            val json = JSONObject().put("cmdId", CMD_LOGIN).put("usrName", "admin").put("password", pwd)
                .put("needVideo", 0).put("needAudio", 0).put("utcTime", local).put("supportHeartBeat", true)
            AppLog.i(TAG, "login seq $s to $did, password ${AppLog.secret(pwd)}")
            l.session.write(CH_COMMAND, commandMessage(json.toString(), s))
            val err = withTimeoutOrNull(maxOf(left(), COMMAND_TIMEOUT_MS)) { result.await() }
                ?: throw IOException("camera did not answer the login")
            if (err == -2) throw WrongPasswordException()
            if (err != 0) throw IOException("login failed ($err)")
        } catch (e: Exception) {
            if (link === l) logout(l.handle) else l.close()
            throw e
        } finally {
            logins.remove(s)
        }
        daemon("arlink-heartbeat") { heartbeat(l) }
        return l.handle
    }

    fun logout(handle: Int) {
        val l = link?.takeIf { it.handle == handle } ?: return
        link = null
        l.ended = true
        AppLog.i(TAG, "logout $handle")
        l.close()
        failWaiting()
    }

    /** The camera went away: tell the camera layer, unless we logged out. */
    private fun lost(l: Link, why: String) {
        // The session thread and every reader may find the link gone at once.
        synchronized(l) {
            if (l.ended) return
            l.ended = true
        }
        if (link === l) link = null
        AppLog.w(TAG, "disconnected handle ${l.handle}: $why")
        l.close()
        failWaiting()
        onDisconnect?.invoke(l.handle)
    }

    // Nothing more will come: fail what still waits instead of timing out.
    private fun failWaiting() {
        val gone = IOException("camera disconnected")
        logins.values.forEach { it.completeExceptionally(gone) }
        replies.values.forEach { it.completeExceptionally(gone) }
        downloads.values.forEach { it.close(gone) }
        thumbs.values.forEach { it.completeExceptionally(gone) }
        playbacks.values.forEach { it.fail(gone) }
        playbacks.clear()
    }

    private fun current(handle: Int): Link =
        link?.takeIf { it.handle == handle && !it.ended } ?: throw IOException("camera not connected")

    /** Send [json] and return the camera's JSON reply. */
    suspend fun command(handle: Int, json: JSONObject, timeoutMs: Long = COMMAND_TIMEOUT_MS): JSONObject {
        val l = current(handle)
        val s = seq.incrementAndGet()
        val reply = CompletableDeferred<JSONObject>()
        replies[s] = reply
        try {
            send(l, json, s)
            val answer = withTimeoutOrNull(timeoutMs) { reply.await() }
                ?: throw IOException("camera did not answer command ${json.optInt("cmdId")}")
            AppLog.i(TAG, "reply seq $s: ${loggable(answer).take(600)}")
            return answer
        } finally {
            replies.remove(s)
        }
    }

    /* Send [json] and go on: a WT09 acts on 260 and 261 but never answers them. */
    fun post(handle: Int, json: JSONObject) = send(current(handle), json, seq.incrementAndGet())

    private fun send(l: Link, json: JSONObject, s: Int) {
        val text = loggable(json)
        // The camera checks the token its login reply gave.
        if (!json.has("token")) json.put("token", l.token)
        if (json.optInt("cmdId") == CMD_START_PLAYBACK) l.waitStart = true
        l.session.write(CH_COMMAND, commandMessage(json.toString(), s))
        AppLog.i(TAG, "send seq $s: $text")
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
            var expect = 0
            // Each chunk must arrive within the command timeout.
            while (true) {
                val next = withTimeoutOrNull(COMMAND_TIMEOUT_MS) { chunks.receiveCatching() }
                    ?: throw IOException("download of $dir/$num stalled after ${bytes}B")
                if (next.isClosed) {
                    next.exceptionOrNull()?.let { throw IOException(it.message, it) }
                    break
                }
                val c = next.getOrThrow()
                // A damaged chunk is dropped on arrival: the file would miss a piece.
                if (c.total > 0 && c.index != expect) throw IOException("download of $dir/$num lost chunk ${expect + 1}")
                expect++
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

    /**
     * Send a firmware [image] after the camera agreed to 1293, telling
     * [onSent] the percentage sent; returns once the camera acknowledged it all.
     */
    suspend fun sendFirmware(handle: Int, image: ByteArray, onSent: (Int) -> Unit) {
        val l = link?.takeIf { it.handle == handle } ?: throw IOException("not connected")
        val total = (image.size + OTA_CHUNK - 1) / OTA_CHUNK
        AppLog.i(TAG, "firmware ${image.size}B in $total chunks")
        for (index in 1..total) {
            drain(l, OTA_WAITING)
            l.session.write(CH_OTA, otaMessage(image, index, total))
            onSent(index * 100 / total)
        }
        drain(l, 0)
        AppLog.i(TAG, "firmware sent")
    }

    /* Wait until at most [max] packets wait on the OTA channel, failing when it stops moving. */
    private suspend fun drain(l: Link, max: Int) {
        var left = l.session.unacked(CH_OTA)
        var moved = System.nanoTime()
        while (left > max) {
            if (l.ended) throw IOException("camera disconnected")
            delay(10)
            val now = l.session.unacked(CH_OTA)
            if (now < left) moved = System.nanoTime()
            if ((System.nanoTime() - moved) / 1_000_000 > OTA_STALL_MS) throw IOException("firmware upload stalled")
            left = now
        }
    }

    /** Receives one recorded video played back, on the reading thread. */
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
                JSONObject().put("cmdId", CMD_START_PLAYBACK).put("fileType", fileType).put("dirNum", dir)
                    .put("mediaNum", num).put("sessionNo", session),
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
        command(handle, JSONObject().put("cmdId", CMD_STOP_PLAYBACK))
    }

    private fun filesCommand(cmd: Int, list: String, fileType: Int, dir: Int, num: Int) = JSONObject()
        .put("cmdId", cmd)
        .put(list, JSONArray().put(JSONObject().put("fileType", fileType).put("dirNum", dir).put("mediaNum", num)))

    fun resetFrameLog() {
        framesSeen = 0
    }

    /* The camera's side, one thread per channel. */

    private fun heartbeat(l: Link) {
        try {
            while (!l.ended) {
                Thread.sleep(HEARTBEAT_MS)
                if (l.ended) break
                val text = JSONObject().put("cmdId", CMD_HEARTBEAT).toString()
                l.session.write(CH_COMMAND, commandMessage(text, l.heartbeats.incrementAndGet()))
            }
        } catch (_: InterruptedException) {
        } catch (e: IOException) {
            if (!l.ended) AppLog.w(TAG, "heartbeat stopped: ${e.message}")
        }
    }

    private fun daemon(name: String, body: () -> Unit) {
        Thread(body, name).apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop(l: Link, ch: Int) {
        val reader = ArLinkReader(l.session.input(ch))
        try {
            while (!l.ended) dispatch(l, reader.next())
        } catch (e: IOException) {
            if (!l.ended) lost(l, "channel $ch: ${e.message}")
        }
    }

    private fun dispatch(l: Link, m: ByteArray) {
        val id = msgId(m)
        if ((id == MSG_LIVE || id == MSG_PLAYBACK) && m.size < AvFrame.AV_DATA) {
            return AppLog.w(TAG, "short frame message $id, ${m.size}B")
        }
        when (id) {
            MSG_REPLY -> reply(l, m)
            MSG_LIVE -> live(l, m)
            MSG_PLAYBACK -> playback(l, m)
            MSG_THUMBNAIL -> thumbnailChunk(m)?.let(::onThumbnail)
            MSG_DOWNLOAD -> downloadChunk(m)?.let(::onDownload)
            MSG_EVENT -> event(eventText(m))
            else -> AppLog.w(TAG, "unknown message $id, ${m.size}B")
        }
    }

    private fun event(text: String) {
        AppLog.i(TAG, "event: $text")
        val json = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return
        }
        onEvent?.invoke(json)
    }

    private fun reply(l: Link, m: ByteArray) {
        val s = msgSeq(m)
        val text = replyText(m) ?: return AppLog.w(TAG, "undecodable reply seq $s")
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return AppLog.w(TAG, "bad reply seq $s: ${text.take(200)}")
        }
        val cmd = json.optInt("cmdId", -1)
        if (cmd == CMD_LOGIN) {
            if (json.has("token")) l.token = json.optLong("token") and 0xFFFFFFFFL
            // The camera's result codes, as the vendor library reports them.
            val err = when (json.optInt("result", 0)) {
                0 -> 0
                -1 -> -2
                -2 -> -3
                else -> -1
            }
            AppLog.i(TAG, "login reply seq $s: result ${json.opt("result")}")
            logins[s]?.complete(err)
            return
        }
        if (cmd == CMD_HEARTBEAT) return
        val r = replies[s] ?: return AppLog.w(TAG, "unexpected reply seq $s: ${loggable(json).take(200)}")
        // A reply without result is only good for playback control, and for
        // the firmware commands, whose caller reads cmdRet.
        val ok = if (json.has("result")) {
            json.optInt("result", -1) == 0
        } else {
            cmd == CMD_PLAYBACK_CONTROL && json.optInt("pbCmdRet", 1) in -1..0 || cmd == CMD_OTA_START || cmd == CMD_OTA_END
        }
        if (ok) r.complete(json) else r.completeExceptionally(IOException("camera refused command $cmd: ${loggable(json).take(200)}"))
    }

    private fun live(l: Link, m: ByteArray) {
        val f = AvFrame(m)
        if (!f.valid) return
        val n = f.videoLen + f.audioLen
        unsealAv(m, AvFrame.AV_DATA, n)
        if (n > 0 && !f.tailMatches(m)) {
            l.needKey = true
            return AppLog.w(TAG, "damaged live frame ${f.frameSeq}")
        }
        if (l.needKey) {
            if (f.videoLen == 0 || !f.key) return
            l.needKey = false
        }
        val rec = recorder
        if (f.audioLen > 0) {
            val at = AvFrame.AV_DATA + f.videoLen
            val audio = m.copyOfRange(at, at + f.audioLen)
            rec?.audio(audio, audio.size, f.timestamp / 1000)
            player?.play(audio, audio.size)
        }
        if (f.videoLen == 0) return
        val video = m.copyOfRange(AvFrame.AV_DATA, AvFrame.AV_DATA + f.videoLen)
        val hevc = sniffHevc(video, video.size, f.hevcFlag)
        rec?.video(video, video.size, hevc, f.key, f.width, f.height, f.timestamp / 1000)
        // The first frames and every 300th show what the camera really sends.
        if (framesSeen++ % 300 == 0) {
            AppLog.i(
                TAG,
                "frame ${framesSeen - 1}: ${f.videoLen}B ${if (hevc) "H.265" else "H.264"} ts ${f.timestamp / 1000} " +
                    "seq ${f.frameSeq} key ${f.key} ${f.width}x${f.height}, audio ${f.audioLen}B",
            )
        }
        sink?.onFrame(VideoFrame(video, video.size, hevc, f.key, f.width, f.height))
    }

    private fun playback(l: Link, m: ByteArray) {
        val f = AvFrame(m)
        if (!f.valid) return
        val n = f.videoLen + f.audioLen
        if (f.encrypted) unsealAv(m, AvFrame.AV_DATA, n)
        if (f.checked && n >= 4 && !f.tailMatches(m)) return AppLog.w(TAG, "damaged playback frame ${f.frameSeq}")
        if (l.waitStart) {
            if (f.frameType == FRAME_START) l.waitStart = false
            return
        }
        val sink = playbacks[f.session] ?: return
        when (f.frameType) {
            FRAME_START -> return
            FRAME_END -> {
                AppLog.i(TAG, "playback session ${f.session} ended")
                sink.end()
                return
            }
        }
        // The vendor library passes playback timestamps on as they come: milliseconds.
        if (f.audioLen > 0) {
            val at = AvFrame.AV_DATA + f.videoLen
            sink.audio(m.copyOfRange(at, at + f.audioLen), f.audioLen, f.timestamp)
        }
        if (f.videoLen > 0) {
            val video = m.copyOfRange(AvFrame.AV_DATA, AvFrame.AV_DATA + f.videoLen)
            sink.video(video, video.size, sniffHevc(video, video.size, f.hevcFlag), f.key, f.width, f.height, f.timestamp)
        }
    }

    private fun onThumbnail(c: FileChunk) {
        AppLog.i(TAG, "thumbnail ${c.dirNum}/${c.mediaNum} id ${c.mediaId} ${c.data.size}B")
        thumbs[c.dirNum to c.mediaNum]?.complete(c.data)
    }

    private fun onDownload(c: FileChunk) {
        val ch = downloads[c.dirNum to c.mediaNum]
            ?: return AppLog.w(TAG, "download data for ${c.dirNum}/${c.mediaNum} nobody asked for")
        if (c.data.isNotEmpty()) ch.trySend(Chunk(c.data, c.index, c.total))
        // A single packet when total is 0, else the last index closes it.
        if (c.total <= 0 || c.index >= c.total - 1) ch.close()
    }
}
