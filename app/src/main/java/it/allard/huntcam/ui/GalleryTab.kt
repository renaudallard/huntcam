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
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.CardState
import it.allard.huntcam.camera.Listing
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.camera.TimeStyle
import it.allard.huntcam.camera.mayOfferFormat
import kotlinx.coroutines.flow.first
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The files on the camera in a grid, newest day first, as TrailCam Go
 * shows them. A tap opens a file, a long press starts a selection.
 */
@Composable
fun GalleryTab(vm: AppViewModel) {
    val media by vm.media.collectAsStateWithLifecycle()
    val listing by vm.listing.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val savedIds by vm.savedIds.collectAsStateWithLifecycle()
    val deleting by vm.deleting.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val all = media.orEmpty()
    val byFolder by vm.byFolder.collectAsStateWithLifecycle()
    val files = vm.shown(all, filter, byFolder)
    val chosen = files.filter { it.id in selected }
    val unknownDate = stringResource(R.string.unknown_date)
    val unknownFolder = stringResource(R.string.unknown_folder)
    val dayFormat = localized(DAY)
    // Headers and their files, in the order shown.
    val groups = remember(files, byFolder, dayFormat.locale, unknownDate, unknownFolder) {
        if (byFolder) {
            files.groupBy { it.folder }.map { (folder, list) -> (folder ?: unknownFolder) to list }
        } else {
            files.groupBy { it.time?.toLocalDate() }.map { (day, list) -> (day?.format(dayFormat) ?: unknownDate) to list }
        }
    }

    fun stopSelecting() {
        selecting = false
        selected = emptySet()
    }

    BackHandler(enabled = selecting) { stopSelecting() }

    // The next files, once the end of those loaded is near. Not by itself after a failure.
    val grid = rememberLazyGridState()
    LaunchedEffect(all.size, files.size, byFolder, listing) {
        if (!listing.more || listing.loading || listing.failed) return@LaunchedEffect
        // Let the grid lay out the files just added first.
        withFrameNanos {}
        snapshotFlow {
            val shown = grid.layoutInfo
            (shown.visibleItemsInfo.lastOrNull()?.index ?: 0) >= shown.totalItemsCount - 1 - LOAD_AHEAD
        }.first { it }
        vm.loadMore()
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                IconButton(onClick = ::stopSelecting) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                Text(
                    pluralStringResource(R.plurals.selected_count, chosen.size, chosen.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    selected = if (chosen.size == files.size) emptySet() else files.map { it.id }.toSet()
                }) { Text(stringResource(if (chosen.size == files.size) R.string.select_none else R.string.select_all)) }
                TextButton(onClick = {
                    vm.save(chosen)
                    stopSelecting()
                }, enabled = chosen.isNotEmpty() && !busy && saving == null) { Text(stringResource(R.string.save)) }
                TextButton(onClick = { confirm = true }, enabled = chosen.isNotEmpty() && !busy && saving == null) {
                    Text(stringResource(R.string.delete))
                }
            } else {
                Text(
                    countText(files.size, listing.partial),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                TextButton(onClick = { selecting = true }, enabled = files.isNotEmpty()) {
                    Text(stringResource(R.string.select))
                }
                IconButton(onClick = vm::openGallery, enabled = !busy) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.refresh))
                }
            }
        }
        if (all.isNotEmpty() && !selecting) {
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(null to R.string.filter_all, MediaKind.PHOTO to R.string.filter_photos, MediaKind.VIDEO to R.string.filter_videos)
                    .forEach { (k, label) ->
                        FilterChip(selected = filter == k, onClick = { vm.setFilter(k) }, label = { Text(stringResource(label)) })
                    }
                if (all.any { it.folder != null }) {
                    FilterChip(selected = byFolder, onClick = { vm.setByFolder(!byFolder) }, label = { Text(stringResource(R.string.by_folder)) })
                }
            }
        }
        if (listing.partial && media != null) {
            Text(
                stringResource(R.string.partial_list),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        SavingBar(saving, vm::cancelSave)
        DeletingBar(deleting, vm::cancelDelete)
        // The listing runs on each visit, over the files shown from the last one.
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        val card = status?.card
        when {
            card == CardState.MISSING -> Text(stringResource(R.string.sd_missing_page), Modifier.padding(16.dp))
            card == CardState.ERROR -> Text(stringResource(R.string.sd_error_page), Modifier.padding(16.dp))
            media != null && files.isEmpty() -> Text(
                stringResource(
                    when {
                        listing.partial -> R.string.no_files_loaded
                        all.isEmpty() -> R.string.no_files
                        else -> R.string.no_files_of_kind
                    },
                ),
                Modifier.padding(16.dp),
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(COLUMNS),
            state = grid,
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            groups.forEach { (title, list) ->
                item(key = "group $title", span = { GridItemSpan(maxLineSpan) }) { GroupHeader(title, list.size, listing.partial) }
                items(list, key = { it.id }) { f ->
                    Cell(
                        vm = vm,
                        file = f,
                        saved = vm.isSaved(f, savedIds),
                        selecting = selecting,
                        selected = f.id in selected,
                        onClick = {
                            if (!selecting) {
                                vm.view(f)
                            } else {
                                selected = if (f.id in selected) selected - f.id else selected + f.id
                            }
                        },
                        onLongClick = {
                            selecting = true
                            selected = selected + f.id
                        },
                    )
                }
            }
            if (listing.more) {
                item(key = "more", span = { GridItemSpan(maxLineSpan) }) { MoreFiles(listing, vm::loadMore) }
            }
        }
    }

    if (confirm) {
        // Everything on the card: formatting it is quicker, as TrailCam Go offers.
        DeleteDialog(chosen.size, offerFormat = mayOfferFormat(chosen.size, all.size, listing), onCancel = { confirm = false }) { format ->
            if (format) vm.formatCard() else vm.delete(chosen)
            confirm = false
            stopSelecting()
        }
    }
}

/** How many files there are, or only how many are loaded so far. */
@Composable
private fun countText(count: Int, partial: Boolean) =
    pluralStringResource(if (partial) R.plurals.files_loaded else R.plurals.files_count, count, count)

/** Under the files loaded, while the card has more. */
@Composable
private fun MoreFiles(listing: Listing, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (listing.failed) {
            Text(stringResource(R.string.err_more_files), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
        } else {
            CircularProgressIndicator(Modifier.size(28.dp))
        }
    }
}

@Composable
private fun GroupHeader(title: String, count: Int, partial: Boolean) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 8.dp)) {
        Text(
            title,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            countText(count, partial),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val DAY: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
private val HOUR: DateTimeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cell(
    vm: AppViewModel,
    file: MediaFile,
    saved: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val img by produceState<ImageBitmap?>(null, file.id) { value = vm.thumbnail(file) }
    Box(
        Modifier.padding(2.dp).aspectRatio(1f).clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics {
                contentDescription = file.name
                // Read out for every cell while choosing, not only the chosen ones.
                if (selecting) this.selected = selected
            }
            .combinedClickable(onLongClick = onLongClick, onClick = onClick),
    ) {
        img?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.4f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (file.kind == MediaKind.VIDEO) {
                Icon(Icons.Filled.PlayArrow, stringResource(R.string.kind_video), tint = Color.White, modifier = Modifier.size(16.dp))
                file.seconds?.let {
                    Text(timeText(it, TimeStyle.MIN_SEC), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.weight(1f))
            file.time?.let { Text(it.format(localized(HOUR)), color = Color.White, style = MaterialTheme.typography.labelSmall) }
        }
        if (saved) {
            Icon(
                painterResource(R.drawable.ic_download),
                stringResource(R.string.file_saved),
                tint = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(20.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(2.dp),
            )
        }
        if (selecting) {
            val mark = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)
            if (selected) {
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

/** The save in progress, shown by the gallery and the viewer. */
@Composable
fun SavingBar(saving: AppViewModel.Saving?, onCancel: () -> Unit) {
    val s = saving ?: return
    Column(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (s.percent < 0) {
                    stringResource(R.string.saving_unknown, s.name)
                } else {
                    stringResource(R.string.saving, s.name, s.percent)
                } + if (s.count > 1) " " + stringResource(R.string.saving_of, s.index, s.count) else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
        }
        Spacer(Modifier.height(4.dp))
        if (s.percent < 0) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** A delete of several files under way, with a way to stop it. */
@Composable
fun DeletingBar(deleting: Pair<Int, Int>?, onCancel: () -> Unit) {
    val (done, count) = deleting ?: return
    Column(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.deleting, done + 1, count),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(progress = { done.toFloat() / count }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun DeleteDialog(count: Int, offerFormat: Boolean = false, onCancel: () -> Unit, onDelete: (format: Boolean) -> Unit) {
    var format by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.delete_title)) },
        text = {
            Column {
                Text(pluralStringResource(R.plurals.delete_body, count, count))
                if (offerFormat) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(format, role = Role.Checkbox) { format = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = format, onCheckedChange = null)
                        Text(stringResource(R.string.delete_by_format))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDelete(offerFormat && format) }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val COLUMNS = 3

// Grid items left below the screen when the next files are asked for: three rows.
private const val LOAD_AHEAD = 9
