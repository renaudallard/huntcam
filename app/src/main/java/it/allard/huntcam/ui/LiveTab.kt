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

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CaptureMode
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Live view with TrailCam Go's round actions and a status card under it. */
@Composable
fun LiveTab(vm: AppViewModel, cam: Camera, onFullScreen: () -> Unit) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val recording by vm.recording.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val sound by vm.sound.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val night by vm.night.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Player(vm, cam, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        // Live view waits for a save started in the gallery: show it, and let it be stopped.
        SavingBar(saving, vm::cancelSave)
        // Cameras that shoot themselves have a photo and a video mode, each with its live view.
        if (!cam.capturesOnPhone) {
            val mode by vm.mode.collectAsStateWithLifecycle()
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                listOf(CaptureMode.PHOTO to R.string.set_photo, CaptureMode.VIDEO to R.string.set_video).forEach { (m, label) ->
                    FilterChip(
                        selected = mode == m,
                        onClick = { vm.chooseMode(m) },
                        enabled = !busy && !recording,
                        label = { Text(stringResource(label)) },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 20.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Action(
                R.drawable.ic_record,
                stringResource(if (recording && !night) R.string.stop else R.string.record),
                enabled = !busy && !night,
                active = recording && !night,
                onClick = vm::toggleRecord,
            )
            Action(R.drawable.ic_snap, stringResource(R.string.snap), enabled = !busy && !recording, onClick = vm::snap)
            // Wildlife cameras light their IR only while recording.
            if (!cam.capturesOnPhone) {
                Action(
                    R.drawable.ic_night,
                    stringResource(R.string.night_view),
                    enabled = !busy && (night || !recording),
                    active = night,
                    onClick = vm::toggleNight,
                )
            }
            if (cam.hasLiveSound) {
                Action(
                    if (sound) R.drawable.ic_sound else R.drawable.ic_sound_off,
                    stringResource(if (sound) R.string.sound_on else R.string.sound_off),
                    enabled = !busy,
                    active = sound,
                    onClick = vm::toggleSound,
                )
            }
            Action(R.drawable.ic_fullscreen, stringResource(R.string.full_screen), onClick = onFullScreen)
        }
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.tab_status), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Fact(stringResource(R.string.status_battery), batteryText(status, labelled = true))
                Fact(stringResource(R.string.status_storage), storageText(status))
                Fact(stringResource(R.string.status_temperature), temperatureText(status))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** The video, its REC badge, or a spinner while a command holds the stream. */
// canPan leaves drags at normal size to the screen's scrolling; it is still marked experimental.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Player(vm: AppViewModel, cam: Camera, modifier: Modifier) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val since by vm.recordingSince.collectAsStateWithLifecycle()
    val resolutions by vm.resolutions.collectAsStateWithLifecycle()
    // Pinch to zoom, drag to pan, a double tap back to the whole picture.
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val zoom = rememberTransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, MAX_LIVE_ZOOM)
        val mx = box.width * (scale - 1) / 2
        val my = box.height * (scale - 1) / 2
        val o = offset + pan
        offset = Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    Box(
        modifier.background(Player).clipToBounds().onSizeChanged { box = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    scale = 1f
                    offset = Offset.Zero
                })
            }
            .transformable(zoom, canPan = { scale > 1f }),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(color = Color.White)
        } else {
            val url = cam.liveUrl(mode)
            // The view itself grows: a SurfaceView ignores drawing transforms.
            val video = Modifier.fillMaxSize().zoomed(scale, offset)
            // Text is read from the picture at its usual size only.
            if (url != null) {
                LiveVideo(url, video, if (scale == 1f) vm::liveBottom else null)
            } else {
                FrameVideo(cam, video, vm::setFrameGrabber)
            }
        }
        since?.let { RecBadge(it, Modifier.align(Alignment.TopStart).padding(12.dp)) }
        val count by vm.photoCount.collectAsStateWithLifecycle()
        if (since == null && mode == CaptureMode.PHOTO) {
            count?.let {
                Row(
                    Modifier.align(Alignment.TopStart).padding(12.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_snap), contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(it.toString(), color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        resolutions[mode]?.let {
            val kind = stringResource(if (mode == CaptureMode.PHOTO) R.string.set_photo else R.string.set_video)
            Text(
                "$kind · $it",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/* Lay the child out [scale] times the size it is given, centred, moved by [offset], within the same box. */
private fun Modifier.zoomed(scale: Float, offset: Offset) = layout { measurable, c ->
    val w = (c.maxWidth * scale).roundToInt()
    val h = (c.maxHeight * scale).roundToInt()
    val p = measurable.measure(Constraints.fixed(w, h))
    layout(c.maxWidth, c.maxHeight) {
        p.place((c.maxWidth - w) / 2 + offset.x.roundToInt(), (c.maxHeight - h) / 2 + offset.y.roundToInt())
    }
}

private const val MAX_LIVE_ZOOM = 4f

@Composable
private fun RecBadge(since: Long, modifier: Modifier) {
    val seconds by produceState(0L, since) {
        while (true) {
            value = (System.currentTimeMillis() - since) / 1000
            delay(1000)
        }
    }
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(Rec))
        Spacer(Modifier.width(6.dp))
        Text(
            "REC %02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** A round button with its label under it, both one tap target. */
@Composable
private fun Action(icon: Int, label: String, enabled: Boolean = true, active: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(60.dp).clip(CircleShape)
                .background(if (active) Rec else MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = when {
                    active -> Color.White
                    enabled -> MaterialTheme.colorScheme.primary
                    else -> Hint
                },
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Fact(label: String, value: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value ?: stringResource(R.string.unknown))
    }
}

/** Landscape, without system bars, the actions over the right edge. */
@Composable
fun FullScreenLive(vm: AppViewModel, cam: Camera, onExit: () -> Unit) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val recording by vm.recording.collectAsStateWithLifecycle()
    // Night view records too, but only its own button ends it.
    val night by vm.night.collectAsStateWithLifecycle()
    val activity = LocalContext.current.activity()
    val view = LocalView.current
    DisposableEffect(activity) {
        val window = activity?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Player(vm, cam, Modifier.fillMaxSize())
        Column(
            Modifier.align(Alignment.CenterEnd).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Action(
                R.drawable.ic_record,
                stringResource(if (recording && !night) R.string.stop else R.string.record),
                enabled = !busy && !night,
                active = recording && !night,
                onClick = vm::toggleRecord,
            )
            Action(R.drawable.ic_snap, stringResource(R.string.snap), enabled = !busy && !recording, onClick = vm::snap)
            Action(R.drawable.ic_fullscreen_exit, stringResource(R.string.exit_full_screen), onClick = onExit)
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
