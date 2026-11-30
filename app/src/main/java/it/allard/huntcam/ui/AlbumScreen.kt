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

import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * What HuntCam saved to the phone, from Pictures/HuntCam and
 * Movies/HuntCam: a tap opens a file in the phone's own viewer, a long
 * press selects files to share or delete.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AlbumScreen(vm: AppViewModel, onBack: () -> Unit) {
    val album by vm.album.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var selected by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val chosen = album.orEmpty().filter { it.uri.toString() in selected }
    LaunchedEffect(Unit) { vm.loadAlbum() }
    // Android confirms the delete itself; then read the album again.
    val delete = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        selected = emptySet()
        vm.loadAlbum()
    }
    BackHandler(enabled = selected.isNotEmpty()) { selected = emptySet() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        if (selected.isEmpty()) {
                            stringResource(R.string.album)
                        } else {
                            pluralStringResource(R.plurals.selected_count, selected.size, selected.size)
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    if (selected.isEmpty()) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                    } else {
                        IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                    }
                },
                actions = {
                    if (chosen.isNotEmpty()) {
                        IconButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                type = if (chosen.all { it.video }) "video/*" else if (chosen.none { it.video }) "image/*" else "*/*"
                                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(chosen.map { it.uri }))
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, null))
                        }) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
                        IconButton(onClick = {
                            delete.launch(IntentSenderRequest.Builder(vm.albumDeleteRequest(chosen)).build())
                        }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { pad ->
        val list = album
        if (list != null && list.isEmpty()) {
            Text(stringResource(R.string.album_empty), Modifier.padding(pad).padding(24.dp))
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(4.dp),
            modifier = Modifier.padding(pad).fillMaxSize(),
        ) {
            items(list.orEmpty(), key = { it.uri.toString() }) { item ->
                val key = item.uri.toString()
                val isSelected = key in selected
                fun toggle() {
                    selected = if (isSelected) selected - key else selected + key
                }
                val thumb by produceState<ImageBitmap?>(null, item.uri) {
                    value = withContext(Dispatchers.IO) {
                        try {
                            context.contentResolver.loadThumbnail(item.uri, Size(THUMB, THUMB), null).asImageBitmap()
                        } catch (_: IOException) {
                            null
                        }
                    }
                }
                Box(
                    Modifier.padding(2.dp).aspectRatio(1f).clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .semantics {
                            contentDescription = item.name
                            if (selected.isNotEmpty()) this.selected = isSelected
                        }
                        .combinedClickable(
                            onLongClick = { toggle() },
                            onClick = {
                                if (selected.isNotEmpty()) {
                                    toggle()
                                } else {
                                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, if (item.video) "video/*" else "image/*")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    try {
                                        context.startActivity(view)
                                    } catch (_: ActivityNotFoundException) {
                                        // Android's chooser then says that no app can open it.
                                        context.startActivity(Intent.createChooser(view, null))
                                    }
                                }
                            },
                        ),
                ) {
                    thumb?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    if (item.video) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            stringResource(R.string.kind_video),
                            tint = Color.White,
                            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).size(18.dp),
                        )
                    }
                    if (selected.isNotEmpty()) {
                        val mark = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)
                        if (isSelected) {
                            Icon(
                                Icons.Filled.CheckCircle,
                                stringResource(R.string.file_selected),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = mark.background(Color.White, CircleShape),
                            )
                        } else {
                            Box(mark.border(2.dp, Color.White, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

private const val THUMB = 320
