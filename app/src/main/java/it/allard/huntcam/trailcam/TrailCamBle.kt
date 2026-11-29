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

package it.allard.huntcam.trailcam

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import it.allard.huntcam.AppLog
import it.allard.huntcam.camera.GattLink
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Wakes a TrailCam Wi-Fi camera over BLE and gets its access point
 * details, the way TrailCam Go does: one wake message, 20 s for the
 * answer, one retry.
 */
/** The camera answered the wake, but will not start its Wi-Fi. */
internal class WakeRefusedException(reason: String) : IOException(reason)

internal class TrailCamBle(private val context: Context, private val device: BluetoothDevice) {

    suspend fun wake(): WakeReply.Wifi {
        val link = GattLink(context, device, TrailCam.SERVICE, TrailCam.NOTIFY, TrailCam.WRITE)
        try {
            link.connect()
            link.enableNotify()
            val frames = BleFrames()
            for (attempt in 1..ATTEMPTS) {
                AppLog.i(TAG, "wake attempt $attempt")
                link.write(TrailCam.WAKE, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                when (val r = withTimeoutOrNull(WAKE_TIMEOUT_MS) { reply(link, frames) }) {
                    null -> AppLog.w(TAG, "no answer to wake attempt $attempt")
                    is WakeReply.Wifi -> return r
                    is WakeReply.Refused -> throw WakeRefusedException(r.reason)
                }
            }
            throw IOException("camera did not answer over Bluetooth")
        } finally {
            // TrailCam Go drops BLE before joining the camera Wi-Fi too.
            link.close()
        }
    }

    private suspend fun reply(link: GattLink, frames: BleFrames): WakeReply {
        for (raw in link.notifications) {
            AppLog.i(TAG, "notification ${raw.size}B")
            for ((id, body) in frames.feed(raw)) {
                AppLog.i(TAG, "message $id, ${body.size}B")
                if (id != TrailCam.MSG_WAKE) continue
                val r = wakeReply(body)
                AppLog.i(
                    TAG,
                    when (r) {
                        is WakeReply.Wifi ->
                            "access point '${r.ssid}' bssid ${r.bssid} passphrase ${AppLog.secret(r.passphrase)}"
                        is WakeReply.Refused -> "refused: ${r.reason}"
                    },
                )
                return r
            }
        }
        throw IOException("Bluetooth link lost")
    }

    private companion object {
        const val TAG = "tcble"
        const val ATTEMPTS = 2
        const val WAKE_TIMEOUT_MS = 20_000L
    }
}
