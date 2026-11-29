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

package it.allard.huntcam.camera

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import it.allard.huntcam.AppLog
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Writes an MP4 from Annex B H.264 or H.265 frames and ADTS AAC frames
 * with millisecond timestamps, as cameras stream them. MediaMuxer needs
 * every track before the first sample, so samples wait until the video
 * format is known from a keyframe and audio has shown up, or until
 * [VIDEO_WITHOUT_AUDIO] frames came without any. Thread safe.
 */
class Mp4Writer(file: File) : Closeable {
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var closed = false

    /* MediaMuxer throws unchecked exceptions; the first one ends the file. */
    private var failure: RuntimeException? = null
    private var baseMs = -1L
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L
    private val waiting = ArrayList<Sample>()

    /** Video frames written or waiting. */
    var videoFrames = 0
        private set

    private class Sample(val video: Boolean, val data: ByteArray, val ms: Long, val key: Boolean)

    @Synchronized
    fun video(data: ByteArray, len: Int, hevc: Boolean, key: Boolean, width: Int, height: Int, ms: Long) {
        if (closed || failure != null) return
        val nals = nalUnits(data, len)
        if (videoFormat == null) {
            // Nothing decodes before the first keyframe carrying the parameter sets.
            if (!key) return
            videoFormat = videoFormat(nals, hevc, width, height) ?: return
            baseMs = ms
            AppLog.i(TAG, "video ${if (hevc) "H.265" else "H.264"} ${width}x$height")
        }
        val frame = annexB(nals.filterNot { isParameterSet(it, hevc) })
        if (frame.isEmpty()) return
        videoFrames++
        add(Sample(true, frame, ms, key))
    }

    @Synchronized
    fun audio(data: ByteArray, len: Int, ms: Long) {
        if (closed || failure != null || baseMs < 0) return
        for (f in adtsFrames(data, len)) {
            if (audioFormat == null && !started) {
                audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, f.sampleRate, f.channels)
                    .apply { setByteBuffer("csd-0", ByteBuffer.wrap(f.audioSpecificConfig())) }
                AppLog.i(TAG, "audio AAC ${f.sampleRate} Hz, ${f.channels} channel(s)")
            }
            if (audioFormat != null) add(Sample(false, f.payload, ms, true))
        }
    }

    private fun add(s: Sample) {
        try {
            if (!started) {
                waiting += s
                if (audioFormat != null || videoFrames >= VIDEO_WITHOUT_AUDIO) start()
                return
            }
            write(s)
        } catch (e: RuntimeException) {
            AppLog.e(TAG, "muxer failed", e)
            failure = e
            waiting.clear()
        }
    }

    private fun start() {
        val v = videoFormat ?: return
        videoTrack = muxer.addTrack(v)
        audioFormat?.let { audioTrack = muxer.addTrack(it) }
        muxer.start()
        started = true
        waiting.forEach(::write)
        waiting.clear()
    }

    private fun write(s: Sample) {
        if (s.ms < baseMs) return
        val track = if (s.video) videoTrack else audioTrack
        if (track < 0) return
        // Each track's timestamps must not go back.
        var us = (s.ms - baseMs) * 1000
        if (s.video) {
            if (us <= lastVideoUs) us = lastVideoUs + 1
            lastVideoUs = us
        } else {
            if (us <= lastAudioUs) us = lastAudioUs + 1
            lastAudioUs = us
        }
        val info = MediaCodec.BufferInfo().apply {
            set(0, s.data.size, us, if (s.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        }
        muxer.writeSampleData(track, ByteBuffer.wrap(s.data), info)
    }

    /** Finish the file. Throws when no video could be written. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            failure?.let { throw IOException("cannot write the file", it) }
            if (!started) start()
            if (!started) throw IOException("no video keyframe received")
            muxer.stop()
        } catch (e: RuntimeException) {
            throw IOException("cannot finish the file", e)
        } finally {
            // release() stops a started muxer, and that throws once it failed.
            try {
                muxer.release()
            } catch (e: RuntimeException) {
                AppLog.w(TAG, "muxer release", e)
            }
        }
    }

    private companion object {
        const val TAG = "mp4"
        const val VIDEO_WITHOUT_AUDIO = 50
    }
}

/* Annex B: NAL units separated by 00 00 01 or 00 00 00 01. */

/** The NAL units of an Annex B buffer, without their start codes. */
internal fun nalUnits(b: ByteArray, len: Int): List<ByteArray> {
    val starts = ArrayList<Int>()
    var i = 0
    while (i + 3 <= len) {
        if (b[i] == 0.toByte() && b[i + 1] == 0.toByte() && b[i + 2] == 1.toByte()) {
            starts += i + 3
            i += 3
        } else {
            i++
        }
    }
    return starts.mapIndexedNotNull { k, s ->
        var end = if (k + 1 < starts.size) starts[k + 1] - 3 else len
        // A four byte start code leaves a zero before the next unit.
        while (end > s && k + 1 < starts.size && b[end - 1] == 0.toByte()) end--
        if (end > s) b.copyOfRange(s, end) else null
    }
}

internal fun annexB(nals: List<ByteArray>): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    for (n in nals) {
        out.write(START)
        out.write(n)
    }
    return out.toByteArray()
}

private val START = byteArrayOf(0, 0, 0, 1)

private fun nalType(n: ByteArray, hevc: Boolean): Int =
    if (hevc) (n[0].toInt() shr 1) and 0x3F else n[0].toInt() and 0x1F

/** VPS, SPS or PPS: they go into the track format, not the samples. */
internal fun isParameterSet(n: ByteArray, hevc: Boolean): Boolean =
    nalType(n, hevc) in if (hevc) 32..34 else 7..8

/** The codec specific data of a keyframe: csd-0 (and csd-1 for H.264), or null if incomplete. */
internal fun codecConfig(nals: List<ByteArray>, hevc: Boolean): List<ByteArray>? {
    fun first(t: Int) = nals.firstOrNull { it.isNotEmpty() && nalType(it, hevc) == t }
    return if (hevc) {
        val vps = first(32) ?: return null
        val sps = first(33) ?: return null
        val pps = first(34) ?: return null
        listOf(annexB(listOf(vps, sps, pps)))
    } else {
        val sps = first(7) ?: return null
        val pps = first(8) ?: return null
        listOf(annexB(listOf(sps)), annexB(listOf(pps)))
    }
}

private fun videoFormat(nals: List<ByteArray>, hevc: Boolean, width: Int, height: Int): MediaFormat? {
    val csd = codecConfig(nals, hevc) ?: return null
    if (width <= 0 || height <= 0) return null
    val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
    return MediaFormat.createVideoFormat(mime, width, height).apply {
        csd.forEachIndexed { i, c -> setByteBuffer("csd-$i", ByteBuffer.wrap(c)) }
    }
}

/* ADTS: AAC frames each behind a 7 byte header, 9 with a CRC. */

internal class AdtsFrame(val profile: Int, val freqIndex: Int, val channels: Int, val payload: ByteArray) {
    val sampleRate: Int get() = RATES.getOrElse(freqIndex) { 0 }

    /** The two byte AudioSpecificConfig MP4 wants: object type, rate index, channels. */
    fun audioSpecificConfig(): ByteArray {
        val v = ((profile + 1) shl 11) or (freqIndex shl 7) or (channels shl 3)
        return byteArrayOf((v shr 8).toByte(), v.toByte())
    }

    private companion object {
        val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}

/** Every ADTS frame in [b]; stops at the first damaged header. */
internal fun adtsFrames(b: ByteArray, len: Int): List<AdtsFrame> {
    val out = ArrayList<AdtsFrame>()
    var p = 0
    while (p + 7 <= len) {
        val b0 = b[p].toInt() and 0xFF
        val b1 = b[p + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF0) != 0xF0) break
        val b2 = b[p + 2].toInt() and 0xFF
        val b3 = b[p + 3].toInt() and 0xFF
        val b4 = b[p + 4].toInt() and 0xFF
        val b5 = b[p + 5].toInt() and 0xFF
        val header = if (b1 and 1 == 1) 7 else 9
        val frameLen = ((b3 and 3) shl 11) or (b4 shl 3) or (b5 shr 5)
        if (frameLen <= header || p + frameLen > len) break
        out += AdtsFrame(
            profile = (b2 shr 6) and 3,
            freqIndex = (b2 shr 2) and 0xF,
            channels = ((b2 and 1) shl 2) or (b3 shr 6),
            payload = b.copyOfRange(p + header, p + frameLen),
        )
        p += frameLen
    }
    return out
}
