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

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import it.allard.huntcam.AppLog
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Plays ADTS AAC as a camera streams it: frames are queued, dropping when
 * playback falls behind, and a worker decodes them with MediaCodec into
 * an AudioTrack set up from the first frame.
 */
class AacPlayer : Closeable {
    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE)

    @Volatile
    private var running = true
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private var warned = false
    private val worker = Thread(::loop, "aac-player").apply { start() }

    fun play(data: ByteArray, len: Int) {
        queue.offer(data.copyOf(len))
    }

    override fun close() {
        running = false
        worker.interrupt()
        worker.join(JOIN_MS)
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        try {
            while (running) {
                val b = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                val frames = adtsFrames(b, b.size)
                if (frames.isEmpty() && !warned) {
                    warned = true
                    AppLog.w(TAG, "audio is not ADTS AAC, ${b.size}B")
                }
                for (f in frames) {
                    val c = codec ?: start(f) ?: continue
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i) ?: continue
                        buf.clear()
                        buf.put(f.payload)
                        c.queueInputBuffer(i, 0, f.payload.size, System.nanoTime() / 1000, 0)
                    }
                    drain(c, info)
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            AppLog.e(TAG, "audio failed", e)
        } finally {
            // stop() throws in an error state: release whatever happened.
            codec?.let {
                try {
                    it.stop()
                } catch (_: IllegalStateException) {
                }
                it.release()
            }
            track?.let {
                try {
                    it.stop()
                } catch (_: IllegalStateException) {
                }
                it.release()
            }
        }
    }

    private fun start(f: AdtsFrame): MediaCodec? {
        if (f.sampleRate <= 0 || f.channels !in 1..2) return null
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, f.sampleRate, f.channels)
        fmt.setByteBuffer("csd-0", ByteBuffer.wrap(f.audioSpecificConfig()))
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            c.configure(fmt, null, null, 0)
            c.start()
        } catch (e: RuntimeException) {
            c.release()
            throw e
        }
        codec = c
        AppLog.i(TAG, "AAC ${f.sampleRate} Hz, ${f.channels} channel(s)")
        return c
    }

    private fun drain(c: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val o = c.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                openTrack(c.outputFormat)
                continue
            }
            if (o < 0) return
            val out = c.getOutputBuffer(o)
            if (out != null && info.size > 0) {
                val pcm = ByteArray(info.size)
                out.position(info.offset)
                out.get(pcm)
                (track ?: openTrack(c.outputFormat)).write(pcm, 0, pcm.size)
            }
            c.releaseOutputBuffer(o, false)
        }
    }

    private fun openTrack(f: MediaFormat): AudioTrack {
        track?.release()
        val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val mask = if (f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(mask).build(),
            )
            .setBufferSizeInBytes(2 * min)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        return t
    }

    private companion object {
        const val TAG = "audio"
        const val QUEUE = 100
        const val JOIN_MS = 1000L
    }
}
