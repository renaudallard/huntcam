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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.Brand
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CameraState

@Composable
fun HuntCamApp(vm: AppViewModel, granted: Boolean, onGrant: () -> Unit) {
    val camera by vm.camera.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            vm.messageShown()
        }
    }
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val cam = camera
            if (cam == null) {
                ScanScreen(vm, granted, onGrant)
            } else {
                CameraScreen(vm, cam)
            }
        }
    }
}

@Composable
private fun CameraScreen(vm: AppViewModel, cam: Camera) {
    val state by cam.state.collectAsStateWithLifecycle()
    val media by vm.media.collectAsStateWithLifecycle()
    val s = state
    if (s is CameraState.Connected) {
        if (media != null) {
            BackHandler { vm.closeMedia() }
            FilesScreen(vm)
        } else {
            BackHandler { vm.leave() }
            LiveScreen(vm, cam, s.info)
        }
    } else {
        BackHandler { vm.leave() }
        ConnectScreen(vm, cam, s)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScanScreen(vm: AppViewModel, granted: Boolean, onGrant: () -> Unit) {
    val found by vm.found.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val arlink by vm.arlink.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importLibrary)
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.app_name)) })
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!granted) {
                Text(stringResource(R.string.permissions_needed))
                Button(onClick = onGrant) { Text(stringResource(R.string.grant)) }
                return@Column
            }
            Button(
                onClick = { if (scanning) vm.stopScan() else vm.startScan() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(if (scanning) R.string.stop_scan else R.string.scan))
            }
            if (scanning) {
                Text(stringResource(R.string.scanning_hint), style = MaterialTheme.typography.bodySmall)
            } else if (found.isEmpty()) {
                Text(stringResource(R.string.no_camera))
            }
            if (!arlink && found.any { it.brand == Brand.TRAILCAM }) {
                Text(stringResource(R.string.library_needed), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) {
                    Text(stringResource(R.string.library_pick))
                }
            }
        }
        LazyColumn {
            items(found, key = { it.device.address }) { cam ->
                ListItem(
                    headlineContent = { Text(cam.name) },
                    supportingContent = { Text(stringResource(R.string.signal, cam.rssi)) },
                    modifier = Modifier.clickable { vm.connect(cam) },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun ConnectScreen(vm: AppViewModel, cam: Camera, state: CameraState) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(cam.name, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(24.dp))
        when (state) {
            is CameraState.Failed -> {
                Text(stringResource(R.string.connect_failed, state.reason))
                Spacer(Modifier.height(24.dp))
                Button(onClick = vm::leave) { Text(stringResource(R.string.back)) }
            }
            is CameraState.Connecting, CameraState.NeedCode, CameraState.Idle -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text(stringResource(stepText(state)))
                Spacer(Modifier.height(24.dp))
                TextButton(onClick = vm::leave) { Text(stringResource(R.string.cancel)) }
            }
            else -> {}
        }
    }
    if (state == CameraState.NeedCode) CodeDialog(onCode = vm::submitCode, onCancel = vm::leave)
}

private fun stepText(state: CameraState): Int = when ((state as? CameraState.Connecting)?.step) {
    CameraState.Step.BLUETOOTH -> R.string.step_bluetooth
    CameraState.Step.WAKING -> R.string.step_waking
    CameraState.Step.WIFI -> R.string.step_wifi
    CameraState.Step.SYNC -> R.string.step_sync
    null -> R.string.step_code
}

@Composable
private fun CodeDialog(onCode: (String) -> Unit, onCancel: () -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.code_title)) },
        text = {
            OutlinedTextField(
                value = code,
                onValueChange = { v -> if (v.length <= 4 && v.all(Char::isDigit)) code = v },
                label = { Text(stringResource(R.string.code_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
        },
        confirmButton = {
            TextButton(onClick = { onCode(code) }, enabled = code.length == 4) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
