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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.TransformableState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.decodeScaled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

/** One file full screen, from its copy in the cache, with Save and Delete. */
@Composable
fun Viewer(vm: AppViewModel, preview: AppViewModel.Preview, snackbar: SnackbarHostState) {
    val saving by vm.saving.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    val file = preview.file
    // The last file's time must not stay under this one's name while it is read.
    val time by produceState(file.time, file.id) {
        value = file.time
        value = vm.captureTime(file)
    }
    BackHandler { vm.closeView() }

    // Swallow touches so the gallery under it stays still.
    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .systemBarsPadding(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = vm::closeView) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
            }
            Column {
                Text(file.name, color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(
                    listOfNotNull(time?.format(TIME), file.size.ifEmpty { null }).joinToString("  "),
                    color = Hint,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        // A swipe moves to the next or previous file; zoomed photos pan instead.
        Box(
            Modifier.weight(1f).fillMaxWidth().pointerInput(file.id) {
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f },
                    onDragEnd = { if (abs(dx) > size.width / SWIPE_PART) vm.viewNext(if (dx < 0) 1 else -1) },
                ) { _, d -> dx += d }
            },
            contentAlignment = Alignment.Center,
        ) {
            val local = preview.local
            if (file.kind == MediaKind.VIDEO) Video(local)
            when {
                local == null -> Loading(preview.percent)
                file.kind == MediaKind.PHOTO -> Photo(local)
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        SavingBar(saving, vm::cancelSave)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.viewNext(-1) }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous), tint = Color.White)
            }
            TextButton(onClick = { vm.save(listOf(file)) }, enabled = saving == null) {
                Icon(painterResource(R.drawable.ic_download), contentDescription = null)
                Spacer(Modifier.padding(4.dp))
                Text(stringResource(R.string.save))
            }
            TextButton(onClick = { confirm = true }, enabled = !busy && saving == null) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.padding(4.dp))
                Text(stringResource(R.string.delete))
            }
            IconButton(onClick = { vm.viewNext(1) }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.next), tint = Color.White)
            }
        }
    }

    if (confirm) {
        DeleteDialog(1, onCancel = { confirm = false }) {
            vm.delete(listOf(file))
            confirm = false
        }
    }
}

// A swipe longer than this part of the width changes file.
private const val SWIPE_PART = 6

// Made at each use: the app's language may change while it runs.
private val TIME: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)

@Composable
private fun Loading(percent: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (percent in 1..100) {
            CircularProgressIndicator(progress = { percent / 100f }, color = Color.White, trackColor = Player)
        } else {
            CircularProgressIndicator(color = Color.White)
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (percent in 1..100) stringResource(R.string.loading, percent) else stringResource(R.string.loading_unknown),
            color = Hint,
        )
    }
}

/** The photo, scaled to the screen, pinch to zoom. */
@Composable
private fun Photo(file: File) {
    var unreadable by remember(file) { mutableStateOf(false) }
    val img by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { decodeScaled(file, PHOTO_PX) }
        unreadable = value == null
    }
    if (unreadable) return Text(stringResource(R.string.photo_unreadable), color = Hint)
    val zoom = rememberZoom(file)
    img?.let {
        Image(it, contentDescription = null, modifier = Modifier.fillMaxSize().zoomable(zoom))
    } ?: CircularProgressIndicator(color = Color.White)
}

/**
 * The video, pinch to zoom, a tap shows its controls. The view is made
 * as soon as the viewer opens and gets the file once fetched: a video view
 * added after the screen had been still for a few seconds never got its
 * surface, so long downloads stayed black.
 */
@Composable
private fun Video(file: File?) {
    val zoom = rememberZoom(file)
    var player by remember { mutableStateOf<VideoPlayer?>(null) }
    var failed by remember(file) { mutableStateOf(false) }
    // A TextureView keeps its surface in the background: the sound would go on.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val stop = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) player?.hold() }
        lifecycle.addObserver(stop)
        onDispose { lifecycle.removeObserver(stop) }
    }
    AndroidView(
        factory = { ctx -> VideoPlayer(ctx).also { player = it } },
        update = { v ->
            v.onError = { failed = true }
            if (v.tag != file) {
                v.tag = file
                // Moving on to another video: the last one stops while it loads.
                v.play(file)
            }
        },
        onRelease = { it.release() },
        modifier = Modifier.fillMaxSize().zoomable(zoom) { player?.toggleControls() },
    )
    if (failed) Text(stringResource(R.string.video_unplayable), color = Hint)
}

/** Pinch zoom and pan of what the viewer shows, back to normal for each file. */
private class Zoom {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var box = IntSize.Zero

    val transform = TransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, MAX_ZOOM)
        // No further than the edges of the zoomed picture.
        val mx = box.width * (scale - 1) / 2
        val my = box.height * (scale - 1) / 2
        val o = offset + pan
        offset = Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }
}

@Composable
private fun rememberZoom(key: Any?) = remember(key) { Zoom() }

/*
 * Pinch to zoom within its own box, double tap for the whole picture again.
 * Panning only once zoomed lets a swipe at normal size reach the viewer, to
 * change file.
 */
// canPan is still marked experimental.
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.zoomable(zoom: Zoom, onTap: (() -> Unit)? = null) =
    onSizeChanged { zoom.box = it }
        .clipToBounds()
        .pointerInput(zoom) { detectTapGestures(onTap = onTap?.let { tap -> { tap() } }, onDoubleTap = { zoom.reset() }) }
        .transformable(zoom.transform, canPan = { zoom.scale > 1f })
        .graphicsLayer {
            scaleX = zoom.scale
            scaleY = zoom.scale
            translationX = zoom.offset.x
            translationY = zoom.offset.y
        }

private const val PHOTO_PX = 2048
private const val MAX_ZOOM = 5f
