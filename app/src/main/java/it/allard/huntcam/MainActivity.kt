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

package it.allard.huntcam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import it.allard.huntcam.ui.HuntCamApp
import it.allard.huntcam.ui.HuntCamTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private var granted by mutableStateOf(false)

    /*
     * Refused for good: Android shows no dialog any more, only the app's
     * settings can grant. Kept across runs, so the first tap goes there.
     */
    private var refused: Boolean
        get() = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(REFUSED, false)
        set(v) = getSharedPreferences(PREFS, MODE_PRIVATE).edit { putBoolean(REFUSED, v) }

    // Whether Android wanted a reason shown before the last request.
    private var hinted = false

    // Answers that changed nothing: a dismissed dialog, or none shown at all.
    private var unanswered = 0

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasPermissions()
        refused = when {
            granted || wantsReason() -> false
            // Refused again after a first refusal: for good.
            hinted -> true
            // A dismissed dialog asks again; twice, it was refused before HuntCam asked.
            else -> ++unanswered >= 2
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        granted = hasPermissions()
        setContent {
            HuntCamTheme {
                HuntCamApp(vm, granted, ::grant)
            }
        }
    }

    // Back from the settings, maybe with the permissions given there.
    override fun onResume() {
        super.onResume()
        granted = hasPermissions()
        if (granted && refused) refused = false
    }

    private fun grant() {
        if (!refused) {
            hinted = wantsReason()
            return ask.launch(PERMISSIONS)
        }
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun hasPermissions() =
        PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun wantsReason() = PERMISSIONS.any { p ->
        checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED && shouldShowRequestPermissionRationale(p)
    }

    private companion object {
        const val PREFS = "ui"
        const val REFUSED = "permissions_refused"

        // Before Android 13, nearby Wi-Fi access goes through the location permission.
        val PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) + if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
}
