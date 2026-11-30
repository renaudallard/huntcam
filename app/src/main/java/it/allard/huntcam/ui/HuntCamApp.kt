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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel

@Composable
fun HuntCamApp(vm: AppViewModel, granted: Boolean, onGrant: () -> Unit) {
    val camera by vm.camera.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            vm.messageShown()
        }
    }
    // Once a camera opens, leaving it goes back home.
    LaunchedEffect(camera) {
        if (camera != null && !home) page = Page.HOME
    }
    // Each screen has its own scaffold and insets. The camera screen shows
    // the snackbar itself, above its tab bar or its buttons.
    Box(Modifier.fillMaxSize()) {
        val cam = camera
        when {
            cam != null && !home -> CameraScreen(vm, cam, snackbar)
            page != Page.HOME -> {
                BackHandler { page = Page.HOME }
                val back = { page = Page.HOME }
                when (page) {
                    Page.ADD -> AddScreen(vm, back)
                    Page.ALBUM -> AlbumScreen(vm, back)
                    Page.HELP -> HelpScreen(back)
                    Page.ABOUT -> AboutScreen(back)
                    Page.HOME -> {}
                }
            }
            else -> HomeScreen(vm, granted, onGrant) { page = it }
        }
        if (cam == null || home) BottomSnackbar(snackbar)
    }
}

/** The screens reached from home. */
enum class Page { HOME, ADD, ALBUM, HELP, ABOUT }

/** The snackbar of a screen with nothing at its bottom. */
@Composable
internal fun BoxScope.BottomSnackbar(state: SnackbarHostState) {
    SnackbarHost(state, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
}
