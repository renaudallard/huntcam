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

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CameraInfo
import it.allard.huntcam.camera.CameraState
import it.allard.huntcam.camera.WifiDetails

/** The tabs of a connected camera, as in TrailCam Go. */
private enum class Tab(val label: Int, val icon: Int) {
    LIVE(R.string.tab_live, R.drawable.ic_live),
    GALLERY(R.string.tab_gallery, R.drawable.ic_gallery),
    STATUS(R.string.tab_status, R.drawable.ic_status),
    SETTINGS(R.string.tab_settings, R.drawable.ic_settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(vm: AppViewModel, cam: Camera, snackbar: SnackbarHostState) {
    val state by cam.state.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val title = vm.titleOf(cam, saved)
    val s = state
    if (s !is CameraState.Connected) {
        BackHandler { vm.leave() }
        Box(Modifier.fillMaxSize()) {
            ConnectView(vm, title, s)
            BottomSnackbar(snackbar)
        }
        return
    }
    var tab by rememberSaveable { mutableStateOf(Tab.LIVE) }
    var full by rememberSaveable { mutableStateOf(false) }
    // A shortcut on the home card asked for a tab.
    val openTab by vm.openTab.collectAsStateWithLifecycle()
    LaunchedEffect(openTab) {
        val t = openTab?.let { Tab.valueOf(it.name) } ?: return@LaunchedEffect
        if (switchTab(vm, tab, t)) tab = t
        vm.tabOpened()
    }
    // Live view, playback and long saves stop when the screen sleeps, as in the cameras' apps.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // Leaving turns a camera's Wi-Fi off: ask first, as the cameras' apps do.
    var leaving by remember { mutableStateOf(false) }
    BackHandler { if (full) full = false else leaving = true }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.leave_title, title)) },
            text = { Text(stringResource(R.string.leave_body)) },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    vm.leave()
                }) { Text(stringResource(R.string.disconnect)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.cancel)) }
                    // Home with the link up, back to capture mode first.
                    TextButton(onClick = {
                        leaving = false
                        if (switchTab(vm, tab, Tab.LIVE)) tab = Tab.LIVE
                        vm.goHome()
                    }) { Text(stringResource(R.string.keep_connected)) }
                }
            },
        )
    }
    if (full) {
        Box(Modifier.fillMaxSize()) {
            FullScreenLive(vm, cam) { full = false }
            BottomSnackbar(snackbar)
        }
        return
    }
    val preview by vm.preview.collectAsStateWithLifecycle()
    Box {
        // Only one of them shows the snackbar.
        Tabs(vm, cam, title, s.info, tab, { tab = it }, snackbar.takeIf { preview == null }, { leaving = true }) { full = true }
        // Over the tabs rather than instead, so the gallery keeps its place.
        preview?.let { Viewer(vm, it, snackbar) }
    }
}

/*
 * Gallery and settings put a Wildlife camera in playback mode: entering
 * one switches, leaving it switches back. False when it may not change now.
 */
private fun switchTab(vm: AppViewModel, from: Tab, to: Tab): Boolean {
    if (from == to) return true
    if ((to == Tab.GALLERY || to == Tab.SETTINGS) && !vm.mayBrowse()) return false
    if (from == Tab.GALLERY) vm.closeGallery()
    if (to == Tab.GALLERY) vm.openGallery()
    if (from == Tab.SETTINGS) vm.closeSettings()
    if (to == Tab.SETTINGS) vm.openSettings()
    return true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Tabs(
    vm: AppViewModel,
    cam: Camera,
    title: String,
    info: CameraInfo,
    tab: Tab,
    onTab: (Tab) -> Unit,
    snackbar: SnackbarHostState?,
    onLeave: () -> Unit,
    onFullScreen: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { snackbar?.let { SnackbarHost(it) } },
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onLeave) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.disconnect))
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { if (switchTab(vm, tab, t)) onTab(t) },
                        icon = { Icon(painterResource(t.icon), contentDescription = null) },
                        label = { Text(stringResource(t.label)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = Hint,
                            unselectedTextColor = Hint,
                            indicatorColor = Color.Transparent,
                        ),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.LIVE -> LiveTab(vm, cam, onFullScreen)
                Tab.GALLERY -> GalleryTab(vm)
                Tab.STATUS -> StatusTab(vm, info)
                Tab.SETTINGS -> SettingsTab(vm)
            }
        }
    }
}

/** The camera's access point, to join in Android's settings when the phone could not. */
@Composable
private fun JoinByHand(w: WifiDetails) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Spacer(Modifier.height(16.dp))
    Text(stringResource(R.string.join_by_hand), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    listOf(R.string.wifi_network to w.ssid, R.string.wifi_password to w.passphrase).forEach { (label, value) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${stringResource(label)}: $value", style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = { clipboard.setText(AnnotatedString(value)) }) {
                Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.copy))
            }
        }
    }
    TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) {
        Text(stringResource(R.string.wifi_settings))
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) LocationForJoin()
}

/*
 * Since Android 13 the name of the network the phone is on is hidden from
 * apps without the location permission, so HuntCam cannot tell it joined
 * the camera by hand. Only asked here, where it is of use.
 */
@Composable
private fun LocationForJoin() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasLocation(context)) }
    // A refused request returns at once: the app's settings are the only way left.
    var asked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasLocation(context)
        asked = true
    }
    LifecycleResumeEffect(Unit) {
        granted = hasLocation(context)
        onPauseOrDispose {}
    }
    if (granted) return
    Text(stringResource(R.string.join_location), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    TextButton(
        onClick = {
            if (!asked) {
                ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
            }
        },
    ) {
        Text(stringResource(R.string.allow_location))
    }
}

private fun hasLocation(context: Context) =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

@Composable
private fun ConnectView(vm: AppViewModel, title: String, state: CameraState) {
    // Gives the text the theme colours: without it the name was black on dark.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_trailcam),
                contentDescription = null,
                tint = if (state is CameraState.Failed) MaterialTheme.colorScheme.onSurfaceVariant else Green,
                modifier = Modifier.size(88.dp),
            )
            Spacer(Modifier.height(24.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(24.dp))
            when (state) {
                is CameraState.Failed -> {
                    Text(
                        stringResource(R.string.connect_failed, state.reason),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    state.wifi?.let { JoinByHand(it) }
                    Spacer(Modifier.height(32.dp))
                    Button(onClick = vm::retry, shape = RoundedCornerShape(24.dp), modifier = Modifier.width(220.dp)) {
                        Text(stringResource(R.string.try_again))
                    }
                    TextButton(onClick = vm::leave) { Text(stringResource(R.string.back)) }
                }
                is CameraState.Connecting, is CameraState.NeedCode, CameraState.Idle -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(stepText(state)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(32.dp))
                    TextButton(onClick = vm::leave) { Text(stringResource(R.string.cancel)) }
                }
                else -> {}
            }
        }
    }
    if (state is CameraState.NeedCode) CodeDialog(state.password, state.wrong, onCode = vm::submitCode, onCancel = vm::leave)
}

private fun stepText(state: CameraState): Int = when (state) {
    is CameraState.NeedCode -> if (state.password) R.string.step_password else R.string.step_code
    is CameraState.Connecting -> when (state.step) {
        CameraState.Step.BLUETOOTH -> R.string.step_bluetooth
        CameraState.Step.WAKING -> R.string.step_waking
        CameraState.Step.WIFI -> R.string.step_wifi
        CameraState.Step.SYNC -> R.string.step_sync
    }
    // Idle: the camera is about to start with Bluetooth.
    else -> R.string.step_bluetooth
}

@Composable
private fun CodeDialog(password: Boolean, wrong: Boolean, onCode: (String) -> Unit, onCancel: () -> Unit) {
    // A fresh field for each attempt: a second wrong one leaves the state as it was.
    var code by rememberSaveable { mutableStateOf("") }
    // TrailCam passwords are free text, up to 63 bytes; Wildlife codes are 4 digits.
    val max = if (password) 63 else 4
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(if (password) R.string.password_title else R.string.code_title)) },
        text = {
            OutlinedTextField(
                value = code,
                onValueChange = { v -> if (v.length <= max && (password || v.all(Char::isDigit))) code = v },
                label = { Text(stringResource(if (password) R.string.password_label else R.string.code_label)) },
                singleLine = true,
                isError = wrong,
                supportingText = if (wrong) {
                    { Text(stringResource(if (password) R.string.wrong_password else R.string.wrong_code)) }
                } else {
                    null
                },
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (password) KeyboardType.Password else KeyboardType.NumberPassword,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onCode(code)
                code = ""
            }, enabled = if (password) code.isNotEmpty() else code.length == 4) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
