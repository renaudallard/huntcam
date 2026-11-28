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

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(vm: AppViewModel) {
    val media by vm.media.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    var toDelete by remember { mutableStateOf<MediaFile?>(null) }
    val files = media.orEmpty()

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(pluralStringResource(R.plurals.files_count, files.size, files.size)) },
            navigationIcon = {
                IconButton(onClick = vm::closeMedia) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
            },
        )
        saving?.let { s ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    if (s.percent < 0) {
                        stringResource(R.string.saving_unknown, s.name)
                    } else {
                        stringResource(R.string.saving, s.name, s.percent)
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (s.percent < 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (files.isEmpty()) {
            Text(stringResource(R.string.no_files), Modifier.padding(16.dp))
        }
        LazyColumn {
            items(files, key = { it.id }) { f ->
                ListItem(
                    leadingContent = { Thumbnail(vm, f) },
                    headlineContent = { Text(f.name) },
                    supportingContent = { Details(vm, f) },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { vm.download(f) }, enabled = saving == null) {
                                Text(stringResource(R.string.save))
                            }
                            TextButton(onClick = { toDelete = f }) { Text(stringResource(R.string.delete)) }
                        }
                    },
                )
                HorizontalDivider()
            }
        }
    }

    toDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(stringResource(R.string.delete_title)) },
            text = { Text(f.name) },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(f)
                    toDelete = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun Details(vm: AppViewModel, file: MediaFile) {
    val time by produceState(file.time, file.id) { value = vm.captureTime(file) }
    val kind = stringResource(if (file.kind == MediaKind.PHOTO) R.string.kind_photo else R.string.kind_video)
    Text(
        listOfNotNull(kind, time?.format(TIME), file.size).joinToString("  "),
        style = MaterialTheme.typography.bodySmall,
    )
}

private val TIME: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)

@Composable
private fun Thumbnail(vm: AppViewModel, file: MediaFile) {
    val img by produceState<ImageBitmap?>(null, file.id) { value = vm.thumbnail(file) }
    Box(Modifier.size(width = 96.dp, height = 72.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        img?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}
