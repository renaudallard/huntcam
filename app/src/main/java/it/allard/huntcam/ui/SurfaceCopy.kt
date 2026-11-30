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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Hands over a copy of the live picture, or null when there is none yet. */
typealias FrameGrabber = suspend () -> Bitmap?

/**
 * What [v] shows from [top] (a fraction of its height) down, or null
 * before the first frame: at the surface's own size, or scaled to
 * [width] by [height] for the whole surface when given, so a view made
 * larger to zoom does not make the copy larger.
 */
internal suspend fun copySurface(v: SurfaceView, top: Float = 0f, width: Int = 0, height: Int = 0): Bitmap? {
    val r = v.holder.surfaceFrame
    val y = (r.height() * top).toInt()
    if (r.width() <= 0 || r.height() - y < 1 || !v.holder.surface.isValid) return null
    val src = Rect(0, y, r.width(), r.height())
    val w = if (width > 0) width else src.width()
    val h = if (height > 0) maxOf(1, (height * (1 - top)).toInt()) else src.height()
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { k ->
        PixelCopy.request(v, src, b, { result -> k.resume(if (result == PixelCopy.SUCCESS) b else null) }, MAIN)
    }
}

private val MAIN = Handler(Looper.getMainLooper())
