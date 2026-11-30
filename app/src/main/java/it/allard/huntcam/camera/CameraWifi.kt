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

package it.allard.huntcam.camera

import android.content.Context
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSpecifier
import it.allard.huntcam.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * The phone's link to a camera access point. The whole process is bound
 * to it, so plain sockets, HTTP and libVLC all reach the camera, until
 * [release] is called.
 */
class CameraWifi private constructor(
    private val cm: ConnectivityManager,
    private val callback: ConnectivityManager.NetworkCallback,
) {
    fun release() {
        AppLog.i(TAG, "release")
        // A connection made since, even to the same network, may hold the binding by now.
        synchronized(CameraWifi) {
            if (owner !== this) return@synchronized
            owner = null
            cm.bindProcessToNetwork(null)
        }
        unregister(cm, callback)
    }

    companion object {
        // The Wildlife app gives the system two minutes to find the camera.
        private const val JOIN_TIMEOUT_MS = 120_000
        private const val JOINED_WAIT_MS = 1_000L
        private const val TAG = "wifi"

        /**
         * Join [ssid], on [bssid] when the camera gave it, and bind to it.
         * [onLost] runs on a binder thread.
         */
        suspend fun join(
            context: Context,
            ssid: String,
            passphrase: String,
            onLost: () -> Unit,
            bssid: String? = null,
        ): CameraWifi {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            joined(cm, ssid, onLost)?.let { return it }
            val builder = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(passphrase)
            if (bssid != null) {
                try {
                    builder.setBssid(MacAddress.fromString(bssid))
                } catch (_: IllegalArgumentException) {
                    AppLog.w(TAG, "ignoring bad BSSID '$bssid'")
                }
            }
            val specifier = builder.build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val available = CompletableDeferred<Network>()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    AppLog.i(TAG, "available $network")
                    available.complete(network)
                }

                override fun onUnavailable() {
                    AppLog.w(TAG, "unavailable (not found, refused or timed out)")
                    available.completeExceptionally(IOException("camera Wi-Fi not found"))
                }

                override fun onLost(network: Network) {
                    AppLog.w(TAG, "lost $network")
                    if (available.isCompleted) onLost()
                }
            }
            AppLog.i(TAG, "request '$ssid' bssid $bssid passphrase ${AppLog.secret(passphrase)}")
            cm.requestNetwork(request, callback, JOIN_TIMEOUT_MS)
            val network = try {
                available.await()
            } catch (e: Throwable) {
                unregister(cm, callback)
                throw e
            }
            if (!cm.bindProcessToNetwork(network)) {
                AppLog.e(TAG, "bind to $network failed")
                unregister(cm, callback)
                throw IOException("could not bind to camera Wi-Fi")
            }
            return bound(cm, callback)
        }

        /*
         * The user may have joined the camera in Android's Wi-Fi settings,
         * when the usual way failed: use that network then.
         */
        private suspend fun joined(cm: ConnectivityManager, ssid: String, onLost: () -> Unit): CameraWifi? {
            val found = CompletableDeferred<Network>()
            val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                @Volatile
                private var camera: Network? = null

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val info = caps.transportInfo as? WifiInfo ?: return
                    if (camera == null && info.ssid == "\"$ssid\"") {
                        camera = network
                        found.complete(network)
                    }
                }

                // The callback hears of every Wi-Fi network: only the camera's matters.
                override fun onLost(network: Network) {
                    if (network == camera) onLost()
                }
            }
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            // Networks already up are reported at once.
            val network = try {
                withTimeoutOrNull(JOINED_WAIT_MS) { found.await() }
            } catch (e: Throwable) {
                unregister(cm, callback)
                throw e
            }
            if (network == null || !cm.bindProcessToNetwork(network)) {
                unregister(cm, callback)
                return null
            }
            AppLog.i(TAG, "already on '$ssid' as $network")
            return bound(cm, callback)
        }

        // The connection the process is bound for.
        private var owner: CameraWifi? = null

        private fun bound(cm: ConnectivityManager, cb: ConnectivityManager.NetworkCallback): CameraWifi {
            val w = CameraWifi(cm, cb)
            synchronized(CameraWifi) { owner = w }
            return w
        }

        private fun unregister(cm: ConnectivityManager, cb: ConnectivityManager.NetworkCallback) {
            // Already gone once the request timed out.
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
