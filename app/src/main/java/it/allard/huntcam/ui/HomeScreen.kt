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

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.SavedCamera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The cameras HuntCam knows, as cards, like TrailCam Go's device list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, granted: Boolean, onGrant: () -> Unit, onPage: (Page) -> Unit) {
    val onAdd = { onPage(Page.ADD) }
    var more by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::exportCameras)
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importCameras) }
    val saved by vm.saved.collectAsStateWithLifecycle()
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val pictures by vm.pictures.collectAsStateWithLifecycle()
    val sortByName by vm.sortByName.collectAsStateWithLifecycle()
    val camera by vm.camera.collectAsStateWithLifecycle()
    val leaving by vm.leaving.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }
    val shown = saved.filter { c -> query.isBlank() || listOf(c.title, c.model).any { it.contains(query.trim(), ignoreCase = true) } }
        .let { list -> if (sortByName) list.sortedBy { it.title.lowercase() } else list }
    var forgetting by remember { mutableStateOf<SavedCamera?>(null) }
    var renaming by remember { mutableStateOf<SavedCamera?>(null) }
    var details by remember { mutableStateOf<SavedCamera?>(null) }
    // Not in the background: the scan would go on for as long as the process lives.
    if (granted) {
        LifecycleStartEffect(Unit) {
            vm.watchNearby()
            onStopOrDispose { vm.stopWatching() }
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    if (searching) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.search_cameras)) },
                            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                        )
                    } else {
                        Text(stringResource(R.string.app_name), fontWeight = FontWeight.SemiBold)
                    }
                },
                actions = {
                    if (granted && saved.isNotEmpty()) {
                        IconButton(onClick = {
                            searching = !searching
                            query = ""
                        }) {
                            Icon(if (searching) Icons.Filled.Close else Icons.Filled.Search, stringResource(R.string.search_cameras))
                        }
                        Box {
                            IconButton(onClick = { sortMenu = true }) { Icon(painterResource(R.drawable.ic_sort), stringResource(R.string.sort)) }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                listOf(false to R.string.sort_recent, true to R.string.sort_name).forEach { (byName, label) ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(label)) },
                                        leadingIcon = { RadioButton(selected = sortByName == byName, onClick = null) },
                                        onClick = {
                                            vm.setSortByName(byName)
                                            sortMenu = false
                                        },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onAdd) {
                            Icon(Icons.Filled.Add, stringResource(R.string.add_device))
                        }
                    }
                    Box {
                        IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.album)) },
                                onClick = {
                                    more = false
                                    onPage(Page.ALBUM)
                                },
                            )
                            if (saved.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.export_cameras)) },
                                    onClick = {
                                        more = false
                                        export.launch("HuntCam cameras.json")
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.import_cameras)) },
                                onClick = {
                                    more = false
                                    import.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.share_log)) },
                                onClick = {
                                    more = false
                                    if (!shareLog(context)) vm.say(R.string.no_log)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.help)) },
                                onClick = {
                                    more = false
                                    onPage(Page.HELP)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.about)) },
                                onClick = {
                                    more = false
                                    onPage(Page.ABOUT)
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                !granted -> Prompt(stringResource(R.string.permissions_needed), stringResource(R.string.grant), onGrant)
                saved.isEmpty() -> Prompt(
                    stringResource(R.string.no_devices),
                    stringResource(R.string.add_device),
                    onAdd,
                    stringResource(R.string.no_devices_hint),
                )
                else -> LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(shown, key = { it.address }) { cam ->
                        CameraCard(
                            cam = cam,
                            picture = vm.picture(cam),
                            pictureVersion = pictures,
                            rssi = nearby[cam.address],
                            connected = vm.isConnected(cam, camera, leaving),
                            onOpen = { tab -> vm.connect(cam, tab) },
                            onDisconnect = vm::leave,
                            onForget = { forgetting = cam },
                            onRename = { renaming = cam },
                            onDetails = { details = cam },
                        )
                    }
                }
            }
        }
    }
    forgetting?.let { cam ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text(stringResource(R.string.forget_title, cam.title)) },
            text = { Text(stringResource(R.string.forget_body)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.forget(cam)
                    forgetting = null
                }) { Text(stringResource(R.string.forget)) }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    details?.let { cam -> DetailsDialog(cam) { details = null } }
    renaming?.let { cam ->
        var text by rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(TextFieldValue(cam.title, TextRange(cam.title.length)))
        }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.rename)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.text.length <= MAX_ALIAS) text = it },
                    singleLine = true,
                    supportingText = { Text(stringResource(R.string.rename_hint, cam.shownName)) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.rename(cam, if (text.text.trim() == cam.shownName) "" else text.text)
                    renaming = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private const val MAX_ALIAS = 30

/** What HuntCam knew of a camera when it last connected, without connecting. */
@Composable
private fun DetailsDialog(cam: SavedCamera, onDismiss: () -> Unit) {
    val s = cam.status
    val rows = listOfNotNull(
        stringResource(R.string.status_model) to cam.model.ifEmpty { null },
        stringResource(R.string.status_firmware) to cam.firmware.ifEmpty { null },
        stringResource(R.string.status_address) to cam.address,
        stringResource(if (s?.spare != null) R.string.status_main_battery else R.string.status_battery) to batteryText(s, labelled = true),
        spareText(s)?.let { stringResource(R.string.status_spare) to it },
        stringResource(R.string.status_storage) to storageText(s),
        stringResource(R.string.status_temperature) to temperatureText(s),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(cam.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (cam.lastConnected > 0) Hint(stringResource(R.string.details_as_of, whenText(cam.lastConnected)))
                rows.forEach { (label, value) ->
                    Row {
                        Text(label, Modifier.weight(1f))
                        Text(value ?: stringResource(R.string.unknown), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** Centered glyph, text and a green action, for empty and permission states. */
@Composable
private fun Prompt(title: String, action: String, onAction: () -> Unit, detail: String? = null) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_trailcam),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(96.dp),
        )
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        detail?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(32.dp))
        Button(onClick = onAction, shape = RoundedCornerShape(24.dp), modifier = Modifier.width(220.dp)) {
            Text(action)
        }
    }
}

@Composable
private fun CameraCard(
    cam: SavedCamera,
    picture: File,
    pictureVersion: Int,
    rssi: Int?,
    connected: Boolean,
    onOpen: (AppViewModel.CameraTab?) -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
    onRename: () -> Unit,
    onDetails: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(
        onClick = { onOpen(null) },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp)) {
            Picture(picture, pictureVersion)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        cam.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.details)) },
                                onClick = {
                                    menu = false
                                    onDetails()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rename)) },
                                onClick = {
                                    menu = false
                                    onRename()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.forget)) },
                                onClick = {
                                    menu = false
                                    onForget()
                                },
                            )
                        }
                    }
                }
                Hint(listOf(brandName(cam.brand), cam.model).filter { it.isNotEmpty() }.joinToString(" · "))
                if (cam.lastConnected > 0) Hint(stringResource(R.string.last_connected, whenText(cam.lastConnected)))
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(8.dp).clip(CircleShape)
                            .background(if (connected || rssi != null) Green else MaterialTheme.colorScheme.outline),
                    )
                    Spacer(Modifier.width(6.dp))
                    Hint(
                        when {
                            connected -> stringResource(R.string.connected_now)
                            rssi != null -> stringResource(R.string.nearby, rssi)
                            else -> stringResource(R.string.not_nearby)
                        },
                    )
                }
                val facts = listOfNotNull(batteryText(cam.status), storageText(cam.status), temperatureText(cam.status))
                if (facts.isNotEmpty()) Hint(facts.joinToString("  ·  "))
            }
        }
        // Straight to a tab, as TrailCam Go's cards have it, and the link from here.
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(
                AppViewModel.CameraTab.LIVE to R.string.tab_live,
                AppViewModel.CameraTab.GALLERY to R.string.tab_gallery,
                AppViewModel.CameraTab.SETTINGS to R.string.tab_settings,
            ).forEach { (tab, label) ->
                TextButton(onClick = { onOpen(tab) }) { Text(stringResource(label)) }
            }
            Spacer(Modifier.weight(1f))
            if (connected) {
                TextButton(onClick = onDisconnect) { Text(stringResource(R.string.disconnect)) }
            } else {
                TextButton(onClick = { onOpen(null) }) { Text(stringResource(R.string.connect)) }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The camera's last picture, or its glyph until there is one. */
@Composable
private fun Picture(file: File, version: Int) {
    val img by produceState<ImageBitmap?>(null, file, version) {
        value = withContext(Dispatchers.IO) {
            if (file.isFile) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null
        }
    }
    Box(
        Modifier.size(width = 104.dp, height = 78.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val i = img
        if (i != null) {
            Image(i, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(
                painterResource(R.drawable.ic_trailcam),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}
