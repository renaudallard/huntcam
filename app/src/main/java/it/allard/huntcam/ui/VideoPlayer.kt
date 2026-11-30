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

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.widget.MediaController
import it.allard.huntcam.AppLog
import java.io.File
import java.io.IOException

/**
 * A video player on a TextureView, which, unlike the SurfaceView of
 * VideoView, follows the zoom and the clipping of the views around it.
 * It takes no touches: the viewer handles them and calls [toggleControls].
 */
internal class VideoPlayer(context: Context) :
    TextureView(context),
    TextureView.SurfaceTextureListener,
    MediaController.MediaPlayerControl {
    private val controls = MediaController(context)
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var file: File? = null
    private var prepared = false
    private var videoWidth = 0
    private var videoHeight = 0

    /** Called on the main thread when the file cannot be played. */
    var onError: (() -> Unit)? = null

    init {
        surfaceTextureListener = this
        controls.setMediaPlayer(this)
        controls.setAnchorView(this)
    }

    /** Play [f] from its start, or stop when null. */
    fun play(f: File?) {
        file = f
        held = false
        open()
    }

    // Paused for the app leaving the screen, also while the file is still being prepared.
    private var held = false

    fun hold() {
        held = true
        pause()
    }

    fun release() {
        controls.hide()
        // A TextureView keeps its last frame: not to be seen under the next file loading.
        alpha = 0f
        prepared = false
        player?.release()
        player = null
    }

    fun toggleControls() {
        if (!prepared) return
        if (controls.isShowing) controls.hide() else controls.show()
    }

    private fun open() {
        release()
        val f = file ?: return
        val s = surface ?: return
        val p = MediaPlayer()
        player = p
        p.setSurface(s)
        p.setOnPreparedListener {
            prepared = true
            if (!held) it.start()
            controls.show()
        }
        p.setOnVideoSizeChangedListener { _, w, h ->
            videoWidth = w
            videoHeight = h
            requestLayout()
        }
        p.setOnInfoListener { _, what, _ ->
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) alpha = 1f
            false
        }
        p.setOnCompletionListener { controls.show(0) }
        p.setOnErrorListener { _, what, extra ->
            AppLog.e(TAG, "cannot play ${f.name}: $what/$extra")
            onError?.invoke()
            true
        }
        try {
            p.setDataSource(f.path)
            p.prepareAsync()
        } catch (e: IOException) {
            AppLog.e(TAG, "cannot open ${f.name}: ${e.message}")
            release()
            onError?.invoke()
        }
    }

    // As VideoView: the largest size with the video's shape.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w = getDefaultSize(videoWidth, widthMeasureSpec)
        var h = getDefaultSize(videoHeight, heightMeasureSpec)
        if (videoWidth > 0 && videoHeight > 0) {
            if (videoWidth * h > w * videoHeight) {
                h = w * videoHeight / videoWidth
            } else {
                w = h * videoWidth / videoHeight
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(st)
        open()
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        release()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    override fun start() {
        held = false
        if (prepared) player?.start()
    }

    override fun pause() {
        if (prepared) player?.pause()
    }

    override fun getDuration() = if (prepared) player?.duration ?: 0 else 0

    override fun getCurrentPosition() = if (prepared) player?.currentPosition ?: 0 else 0

    override fun seekTo(pos: Int) {
        if (prepared) player?.seekTo(pos)
    }

    override fun isPlaying() = prepared && player?.isPlaying == true

    // A local file: all of it is there.
    override fun getBufferPercentage() = 100

    override fun canPause() = true

    override fun canSeekBackward() = true

    override fun canSeekForward() = true

    override fun getAudioSessionId() = player?.audioSessionId ?: 0

    private companion object {
        const val TAG = "video"
    }
}
