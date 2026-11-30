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

package it.allard.huntcam.ui

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import it.allard.huntcam.AppLog
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.FrameSink
import it.allard.huntcam.camera.VideoFrame
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Live view for cameras that push encoded frames: MediaCodec onto a
 * SurfaceView. [onGrabber] gets a way to copy the picture while shown.
 */
@Composable
fun FrameVideo(cam: Camera, modifier: Modifier = Modifier, onGrabber: (FrameGrabber?) -> Unit = {}) {
    var surface by remember { mutableStateOf<Surface?>(null) }
    val view = remember { arrayOfNulls<SurfaceView>(1) }
    val current = remember { arrayOfNulls<FrameDecoder>(1) }
    DisposableEffect(Unit) {
        // At the size the camera sends, whatever the zoom.
        onGrabber { view[0]?.let { v -> current[0].let { d -> copySurface(v, width = d?.frameWidth ?: 0, height = d?.frameHeight ?: 0) } } }
        onDispose { onGrabber(null) }
    }
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).also { view[0] = it }.apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) {
                        surface = h.surface
                    }

                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {}

                    override fun surfaceDestroyed(h: SurfaceHolder) {
                        // The surface may not be drawn on once this returns.
                        current[0]?.close()
                        surface = null
                    }
                })
            }
        },
        modifier = modifier,
    )
    val s = surface ?: return
    val decoder = remember(s) { FrameDecoder(s) }
    DisposableEffect(decoder) {
        current[0] = decoder
        onDispose {
            current[0] = null
            decoder.close()
        }
    }
    LaunchedEffect(decoder) {
        try {
            cam.startFrames(decoder)
            awaitCancellation()
        } catch (e: IOException) {
            // A link going down meanwhile: the camera screen shows that, not a crash.
            AppLog.w(TAG, "live start", e)
        } finally {
            withContext(NonCancellable) { cam.stopFrames() }
        }
    }
}

/**
 * Frames come in on the camera's thread and are queued, dropping when the
 * decoder falls behind; a worker thread feeds MediaCodec from the first
 * keyframe on and reconfigures it when the codec or size changes.
 */
private class FrameDecoder(private val surface: Surface) : FrameSink {
    private val queue = ArrayBlockingQueue<VideoFrame>(60)

    @Volatile
    private var running = true
    private var codec: MediaCodec? = null
    private var mime = ""

    @Volatile
    private var width = 0

    @Volatile
    private var height = 0

    /** The size of the frames shown, 0 before the first. */
    val frameWidth get() = width
    val frameHeight get() = height
    private var dropped = 0
    private val worker = Thread(::loop, "frame-decoder").apply { start() }

    override fun onFrame(frame: VideoFrame) {
        if (!queue.offer(frame) && dropped++ % 100 == 0) AppLog.w(TAG, "decoder behind, $dropped frames dropped")
    }

    fun close() {
        running = false
        worker.interrupt()
        worker.join(1000)
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        try {
            while (running) {
                val f = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                val m = if (f.hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
                if (codec == null || m != mime || f.width != width || f.height != height) {
                    if (!f.keyFrame || f.width <= 0 || f.height <= 0) continue
                    configure(m, f.width, f.height)
                }
                val c = codec ?: continue
                val i = c.dequeueInputBuffer(10_000)
                val buf = if (i >= 0) c.getInputBuffer(i) else null
                if (buf != null) {
                    buf.clear()
                    val n = minOf(f.size, buf.capacity())
                    buf.put(f.data, 0, n)
                    c.queueInputBuffer(i, 0, n, System.nanoTime() / 1000, 0)
                }
                while (true) {
                    val o = c.dequeueOutputBuffer(info, 0)
                    if (o < 0) break
                    c.releaseOutputBuffer(o, true)
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            AppLog.e(TAG, "decoder failed", e)
        } finally {
            release()
        }
    }

    private fun configure(m: String, w: Int, h: Int) {
        release()
        AppLog.i(TAG, "decoder $m ${w}x$h")
        val c = MediaCodec.createDecoderByType(m)
        try {
            c.configure(MediaFormat.createVideoFormat(m, w, h), surface, null, 0)
            c.start()
        } catch (e: RuntimeException) {
            c.release()
            throw e
        }
        codec = c
        mime = m
        width = w
        height = h
    }

    private fun release() {
        codec?.let {
            try {
                it.stop()
            } catch (_: IllegalStateException) {
            }
            it.release()
        }
        codec = null
    }
}

private const val TAG = "frames"
