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

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import it.allard.huntcam.AppLog
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.coroutines.resume

/**
 * Plays [url] with libVLC, set up like the Wildlife app's preview. With
 * [onBottom], a copy of the bottom fifth of the picture, where cameras
 * print their text, is handed over every [BOTTOM_EVERY_MS].
 */
@Composable
fun LiveVideo(url: String, modifier: Modifier = Modifier, onBottom: ((Bitmap) -> Unit)? = null) {
    val context = LocalContext.current
    val vlc = remember { LibVLC(context) }
    val player = remember {
        MediaPlayer(vlc).apply {
            setEventListener { e ->
                when (e.type) {
                    MediaPlayer.Event.Opening -> AppLog.i(TAG, "opening")
                    MediaPlayer.Event.Playing -> AppLog.i(TAG, "playing")
                    MediaPlayer.Event.Stopped -> AppLog.i(TAG, "stopped")
                    MediaPlayer.Event.EndReached -> AppLog.w(TAG, "stream ended")
                    MediaPlayer.Event.EncounteredError -> AppLog.e(TAG, "playback error")
                    MediaPlayer.Event.Vout -> AppLog.i(TAG, "video outputs ${e.voutCount}")
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            player.stop()
            player.detachViews()
            player.release()
            vlc.release()
        }
    }
    val layout = remember { arrayOfNulls<VLCVideoLayout>(1) }
    AndroidView(
        factory = { ctx -> VLCVideoLayout(ctx).also { layout[0] = it; player.attachViews(it, null, false, false) } },
        modifier = modifier,
    )
    if (onBottom != null) {
        LaunchedEffect(url) {
            while (true) {
                delay(BOTTOM_EVERY_MS)
                val surface = layout[0]?.let(::findSurface) ?: continue
                copyBottom(surface)?.let(onBottom)
            }
        }
    }
    DisposableEffect(url) {
        AppLog.i(TAG, "play $url")
        val media = Media(vlc, url.toUri())
        media.setHWDecoderEnabled(true, false)
        media.addOption(":network-caching=300")
        player.media = media
        media.release()
        player.play()
        onDispose { player.stop() }
    }
}

/** VLC draws on a SurfaceView somewhere inside its layout. */
private fun findSurface(v: View): SurfaceView? {
    if (v is SurfaceView && v.isShown) return v
    if (v is ViewGroup) for (i in 0 until v.childCount) findSurface(v.getChildAt(i))?.let { return it }
    return null
}

/** The bottom fifth of the surface at its own size, or null before the first frame. */
private suspend fun copyBottom(v: SurfaceView): Bitmap? {
    val r = v.holder.surfaceFrame
    if (r.width() <= 0 || r.height() < 5 || !v.holder.surface.isValid) return null
    val src = Rect(0, r.height() * 4 / 5, r.width(), r.height())
    val b = Bitmap.createBitmap(src.width(), src.height(), Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { k ->
        PixelCopy.request(v, src, b, { result -> k.resume(if (result == PixelCopy.SUCCESS) b else null) }, MAIN)
    }
}

private val MAIN = Handler(Looper.getMainLooper())
private const val BOTTOM_EVERY_MS = 5_000L
private const val TAG = "live"
