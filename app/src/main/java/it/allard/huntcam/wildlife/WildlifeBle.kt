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

package it.allard.huntcam.wildlife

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
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID

/**
 * GATT session with one camera. Android allows one outstanding GATT
 * request per connection, so requests are serialized and each waits for
 * its callback. Callers must hold BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
internal class WildlifeBle(private val context: Context, private val device: BluetoothDevice) {
    private val connected = CompletableDeferred<Unit>()
    private val ops = Mutex()

    @Volatile
    private var pending: CompletableDeferred<ByteArray>? = null

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var dropped = false

    private val _pushes = Channel<Push>(Channel.UNLIMITED)

    /** Notifications from FFEB. Closed with an error when the link drops. */
    val pushes: ReceiveChannel<Push> get() = _pushes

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
            if (status == BluetoothGatt.GATT_SUCCESS && g.getService(Wildlife.SERVICE) != null) {
                connected.complete(Unit)
            } else {
                drop("not a Wildlife camera")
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
            if (c.uuid == Wildlife.NOTIFY) push(value)
        }

        @Deprecated("Used below API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid == Wildlife.NOTIFY) push(c.value ?: ByteArray(0))
        }
    }

    private fun push(value: ByteArray) {
        val p = decodePush(value)
        AppLog.i(TAG, "push ${value.size}B: ${loggable(p.text)}" + (p.host?.let { " host $it" } ?: ""))
        _pushes.trySend(p)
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
        _pushes.close(e)
    }

    suspend fun connect() {
        AppLog.i(TAG, "connect ${device.address}")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("could not open Bluetooth link")
        withTimeout(CONNECT_TIMEOUT_MS) { connected.await() }
        // The camera's own app gives the link this long to settle.
        delay(200)
    }

    suspend fun readVersion(): String {
        val c = characteristic(Wildlife.VERSION)
        val v = String(request { it.readCharacteristic(c) }, Charsets.ISO_8859_1).trim()
        AppLog.i(TAG, "version '$v'")
        return v
    }

    suspend fun enableNotify() {
        val c = characteristic(Wildlife.NOTIFY)
        val g = gatt ?: throw IOException("not connected")
        if (!g.setCharacteristicNotification(c, true)) throw IOException("notify refused")
        val d = c.getDescriptor(Wildlife.CCCD) ?: throw IOException("no notify descriptor")
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        request {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeDescriptor(d, on) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWrite(it, d, on)
            }
        }
    }

    /** Send an ASCII command on FFE9. */
    suspend fun write(command: String) {
        val c = characteristic(Wildlife.WRITE)
        val bytes = command.toByteArray(Charsets.ISO_8859_1)
        AppLog.i(TAG, "write $command")
        request {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeCharacteristic(c, bytes, c.writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWrite(it, c, bytes)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray): Boolean {
        d.value = v
        return g.writeDescriptor(d)
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray): Boolean {
        c.value = v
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
        gatt?.getService(Wildlife.SERVICE)?.getCharacteristic(uuid)
            ?: throw IOException("characteristic $uuid missing")

    private suspend fun request(start: (BluetoothGatt) -> Boolean): ByteArray = ops.withLock {
        val g = gatt ?: throw IOException("not connected")
        val d = CompletableDeferred<ByteArray>()
        pending = d
        try {
            if (!start(g)) throw IOException("GATT request refused")
            withTimeout(OP_TIMEOUT_MS) { d.await() }
        } finally {
            pending = null
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val OP_TIMEOUT_MS = 5_000L
        const val TAG = "ble"

        /** The passphrase and access code pushes, with the secrets hidden. */
        fun loggable(text: String): String =
            if (text.startsWith("[PD]")) "[PD]" + AppLog.secret(text.substring(4)) else text
    }
}
