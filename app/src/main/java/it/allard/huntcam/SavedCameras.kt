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

import android.content.Context
import android.util.AtomicFile
import it.allard.huntcam.camera.Brand
import it.allard.huntcam.camera.shownName
import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.SpareBattery
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** A camera HuntCam connected to once, shown on the home screen. */
data class SavedCamera(
    val address: String,
    val name: String,
    val brand: Brand,
    val model: String = "",
    val firmware: String = "",
    /** Last successful connection, ms since the epoch. */
    val lastConnected: Long = 0,
    val status: CameraStatus? = null,
    /** A name the user gave it, kept on the phone only. */
    val alias: String = "",
) {
    val shownName: String get() = shownName(brand, name)
    val title: String get() = alias.ifEmpty { shownName }
}

/** The remembered cameras: a JSON file, plus a card picture per camera. */
class SavedCameras(context: Context) {
    // Synced before it replaces the last copy: a power cut never leaves half a file.
    private val file = AtomicFile(File(context.filesDir, "cameras.json"))
    private val pictures = File(context.filesDir, "cards")

    fun load(): List<SavedCamera> = try {
        fromJson(file.readFully().decodeToString())
    } catch (_: FileNotFoundException) {
        emptyList()
    } catch (e: IOException) {
        AppLog.w(TAG, "cannot read ${file.baseFile}", e)
        emptyList()
    } catch (e: JSONException) {
        AppLog.w(TAG, "damaged ${file.baseFile}", e)
        emptyList()
    }

    fun save(cameras: List<SavedCamera>) {
        val out = file.startWrite()
        try {
            out.write(toJson(cameras).encodeToByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    fun picture(address: String) = File(pictures, address.replace(":", "") + ".jpg")

    fun savePicture(address: String, jpeg: ByteArray) {
        pictures.mkdirs()
        picture(address).writeBytes(jpeg)
    }

    private companion object {
        const val TAG = "saved"
    }
}

internal fun toJson(cameras: List<SavedCamera>): String = JSONArray().apply {
    for (c in cameras) {
        put(
            JSONObject()
                .put("address", c.address)
                .put("name", c.name)
                .put("brand", c.brand.name)
                .put("model", c.model)
                .put("firmware", c.firmware)
                .put("lastConnected", c.lastConnected)
                .apply { if (c.alias.isNotEmpty()) put("alias", c.alias) }
                .apply {
                    c.status?.let { s ->
                        put(
                            "status",
                            JSONObject()
                                .putOpt("battery", s.batteryPercent)
                                .putOpt("charging", s.charging)
                                .putOpt("sdFree", s.sdFreeBytes)
                                .putOpt("sdTotal", s.sdTotalBytes)
                                .putOpt("temperature", s.temperatureC)
                                .apply {
                                    s.spare?.let { b -> put("spare", JSONObject().putOpt("percent", b.percent).put("inUse", b.inUse)) }
                                },
                        )
                    }
                },
        )
    }
}.toString()

/** Entries with an unknown brand, from a later version, are skipped. */
internal fun fromJson(text: String): List<SavedCamera> {
    val a = JSONArray(text)
    return (0 until a.length()).mapNotNull { i ->
        val o = a.getJSONObject(i)
        val brand = Brand.entries.firstOrNull { it.name == o.optString("brand") } ?: return@mapNotNull null
        val s = o.optJSONObject("status")
        SavedCamera(
            address = o.getString("address"),
            name = o.optString("name"),
            brand = brand,
            model = o.optString("model"),
            firmware = o.optString("firmware"),
            lastConnected = o.optLong("lastConnected"),
            alias = o.optString("alias"),
            status = s?.let {
                CameraStatus(
                    batteryPercent = if (it.has("battery")) it.optInt("battery") else null,
                    charging = if (it.has("charging")) it.optBoolean("charging") else null,
                    sdFreeBytes = if (it.has("sdFree")) it.optLong("sdFree") else null,
                    sdTotalBytes = if (it.has("sdTotal")) it.optLong("sdTotal") else null,
                    temperatureC = if (it.has("temperature")) it.optInt("temperature") else null,
                    spare = it.optJSONObject("spare")?.let { b ->
                        SpareBattery(if (b.has("percent")) b.optInt("percent") else null, b.optBoolean("inUse"))
                    },
                )
            },
        )
    }
}
