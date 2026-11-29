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

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import androidx.core.util.size
import it.allard.huntcam.AppLog
import it.allard.huntcam.trailcam.TrailCam
import it.allard.huntcam.trailcam.TrailCamCamera
import it.allard.huntcam.wildlife.Wildlife
import it.allard.huntcam.wildlife.WildlifeCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.io.IOException

enum class Brand { WILDLIFE, TRAILCAM }

/** What a camera is called on screen, as its own app does, from its advertised [name]. */
fun shownName(brand: Brand, name: String): String =
    if (brand == Brand.WILDLIFE) Wildlife.displayName(name) else name

/** A camera heard over BLE. */
data class FoundCamera(
    val device: BluetoothDevice,
    val name: String,
    val brand: Brand,
    val rssi: Int,
) {
    val shownName: String get() = shownName(brand, name)

    fun open(context: Context, scope: CoroutineScope): Camera = when (brand) {
        Brand.WILDLIFE -> WildlifeCamera(context, device, name, scope)
        Brand.TRAILCAM -> TrailCamCamera(context, device, name, scope)
    }
}

/** Scans for every supported brand at once. Needs BLUETOOTH_SCAN and BLUETOOTH_CONNECT. */
@SuppressLint("MissingPermission")
class CameraScanner(context: Context) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** The device behind a remembered address, to connect without scanning. */
    fun device(address: String): BluetoothDevice? =
        adapter?.takeIf { BluetoothAdapter.checkBluetoothAddress(address) }?.getRemoteDevice(address)

    /**
     * Cameras heard until the flow is cancelled. [lowPower] scans slowly,
     * for watching which remembered cameras are near.
     */
    fun scan(lowPower: Boolean = false): Flow<FoundCamera> = callbackFlow {
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: throw IOException("Bluetooth is off")
        // Every device is logged once per scan, so an unknown camera
        // model can be recognized later from its advertisement.
        val seen = HashSet<String>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val rec = result.scanRecord
                val name = rec?.deviceName ?: result.device.name
                val services = rec?.serviceUuids?.map { it.uuid }
                val brand = when {
                    Wildlife.matches(name) -> Brand.WILDLIFE
                    TrailCam.matches(services, rec?.getManufacturerSpecificData(TrailCam.MAKER)) -> Brand.TRAILCAM
                    else -> null
                }
                if (seen.add(result.device.address)) {
                    AppLog.i(TAG, "${describe(result, name)} -> ${brand ?: "ignored"}")
                }
                if (brand != null) {
                    trySend(FoundCamera(result.device, name ?: result.device.address, brand, result.rssi))
                }
            }

            override fun onScanFailed(errorCode: Int) {
                AppLog.e(TAG, "scan failed: $errorCode")
                close(IOException("Bluetooth scan failed ($errorCode)"))
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        AppLog.i(TAG, "scan start${if (lowPower) ", low power" else ""}")
        scanner.startScan(null, settings, callback)
        awaitClose {
            AppLog.i(TAG, "scan stop, ${seen.size} devices heard")
            // Throws once Bluetooth has been switched off meanwhile.
            try {
                scanner.stopScan(callback)
            } catch (_: IllegalStateException) {
            }
        }
    }

    private fun describe(r: ScanResult, name: String?): String {
        val rec = r.scanRecord
        val md = rec?.manufacturerSpecificData
        val maker = (0 until (md?.size ?: 0)).joinToString(";") { i ->
            "%04X=%s".format(md!!.keyAt(i), hex(md.valueAt(i)))
        }
        val data = rec?.serviceData?.entries?.joinToString(";") { (uuid, v) -> "$uuid=${hex(v)}" }
        return "${r.device.address} rssi=${r.rssi} name=$name uuids=${rec?.serviceUuids} " +
            "maker=[$maker] data=[${data.orEmpty()}]"
    }

    private fun hex(b: ByteArray?): String = b?.joinToString("") { "%02x".format(it) }.orEmpty()

    private companion object {
        const val TAG = "scan"
    }
}
