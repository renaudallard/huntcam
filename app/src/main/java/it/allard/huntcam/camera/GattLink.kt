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
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import it.allard.huntcam.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * GATT session with one camera on one service: a notify characteristic
 * and a write characteristic. Android allows one outstanding GATT request
 * per connection, so requests are serialized and each waits for its
 * callback. Payloads are not logged here, the drivers know which hold
 * secrets. Callers must hold BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class GattLink(
    private val context: Context,
    private val device: BluetoothDevice,
    private val service: UUID,
    private val notify: UUID,
    private val write: UUID,
) {
    private val connected = CompletableDeferred<Unit>()
    private val ops = Mutex()

    @Volatile
    private var pending: CompletableDeferred<ByteArray>? = null

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var dropped = false

    private val _notifications = Channel<ByteArray>(Channel.UNLIMITED)

    /** Values of the notify characteristic. Closed with an error when the link drops. */
    val notifications: ReceiveChannel<ByteArray> get() = _notifications

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            AppLog.i(TAG, "state $newState status $status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                drop("Bluetooth error $status")
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (!g.discoverServices()) drop("service discovery did not start")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                drop("Bluetooth link lost")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            AppLog.i(TAG, "services status $status: " + g.services.joinToString { svc ->
                "${svc.uuid}[${svc.characteristics.joinToString(" ") { "${it.uuid}" }}]"
            })
            if (status == BluetoothGatt.GATT_SUCCESS && g.getService(service) != null) {
                connected.complete(Unit)
            } else {
                drop("camera has no service $service")
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            c: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) = finish(status, value)

        @Deprecated("Used below API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(status, c.value ?: ByteArray(0))

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(status, ByteArray(0))

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            finish(status, ByteArray(0))

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == notify) _notifications.trySend(value)
        }

        @Deprecated("Used below API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid == notify) _notifications.trySend(c.value ?: ByteArray(0))
        }
    }

    private fun finish(status: Int, value: ByteArray) {
        val p = pending ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) {
            p.complete(value)
        } else {
            p.completeExceptionally(IOException("GATT error $status"))
        }
    }

    private fun drop(reason: String) {
        if (!dropped) AppLog.i(TAG, "drop: $reason")
        dropped = true
        val e = IOException(reason)
        connected.completeExceptionally(e)
        pending?.completeExceptionally(e)
        _notifications.close(e)
    }

    suspend fun connect() {
        AppLog.i(TAG, "connect ${device.address}")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("could not open Bluetooth link")
        // An IOException like every other failure here, which callers handle;
        // a timeout's own exception would pass for a cancellation.
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() }
            ?: throw IOException("Bluetooth connection timed out")
        // The Wildlife app gives the link this long to settle.
        delay(200)
    }

    suspend fun read(uuid: UUID): ByteArray {
        val c = characteristic(uuid)
        return request { it.readCharacteristic(c) }
    }

    suspend fun enableNotify() {
        val c = characteristic(notify)
        val g = gatt ?: throw IOException("not connected")
        if (!g.setCharacteristicNotification(c, true)) throw IOException("notify refused")
        // TrailCam Go never writes the descriptor and its cameras notify anyway.
        val d = c.getDescriptor(CCCD) ?: return AppLog.i(TAG, "no notify descriptor on $notify")
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        request {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeDescriptor(d, on) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWrite(it, d, on)
            }
        }
    }

    /** Write [bytes]; [type] defaults to what the characteristic declares. */
    suspend fun write(bytes: ByteArray, type: Int? = null) {
        val c = characteristic(write)
        val t = type ?: c.writeType
        request {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeCharacteristic(c, bytes, t) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWrite(it, c, bytes, t)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray): Boolean {
        d.value = v
        return g.writeDescriptor(d)
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray, type: Int): Boolean {
        c.value = v
        c.writeType = type
        return g.writeCharacteristic(c)
    }

    fun close() {
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        drop("closed")
    }

    private fun characteristic(uuid: UUID): BluetoothGattCharacteristic =
        gatt?.getService(service)?.getCharacteristic(uuid)
            ?: throw IOException("characteristic $uuid missing")

    private suspend fun request(start: (BluetoothGatt) -> Boolean): ByteArray = ops.withLock {
        val g = gatt ?: throw IOException("not connected")
        val d = CompletableDeferred<ByteArray>()
        pending = d
        try {
            if (!start(g)) throw IOException("GATT request refused")
            withTimeoutOrNull(OP_TIMEOUT_MS) { d.await() } ?: throw IOException("GATT request timed out")
        } finally {
            pending = null
        }
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val OP_TIMEOUT_MS = 5_000L
        const val TAG = "ble"
    }
}
