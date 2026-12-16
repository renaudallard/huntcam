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

import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.CardState
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.camera.MediaPage
import it.allard.huntcam.camera.SpareBattery
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/*
 * Cameras driven by the TrailCam Go app (com.xlink.trailcamgo). See
 * docs/arlink-protocol.md.
 */
internal object TrailCam {
    val SERVICE: UUID = UUID.fromString("00008801-0000-1000-8000-00805f9b34fb")
    val NOTIFY: UUID = UUID.fromString("00000003-0000-1000-8000-00805f9b34fb")
    val WRITE: UUID = UUID.fromString("00000002-0000-1000-8000-00805f9b34fb")

    /**
     * The one BLE command a Wi-Fi camera gets: message 1 with no body,
     * which starts its access point. The app always writes 20 bytes.
     */
    val WAKE: ByteArray = byteArrayOf(0x13, 0x57, 1, 0, 0, 0, 0, 0) + ByteArray(12)
    const val MSG_WAKE = 1

    /** Manufacturer id of the advertisement, 6535. */
    const val MAKER = 0x1987

    /** Product ids from here on are cellular cameras, reached through the cloud. */
    const val FIRST_CELLULAR = 4096

    /** Bytes 6 and 7 of the manufacturer data, big endian; null when too short. */
    fun productId(maker: ByteArray?): Int? {
        if (maker == null || maker.size < 8) return null
        return ((maker[6].toInt() and 0xFF) shl 8) or (maker[7].toInt() and 0xFF)
    }

    /** A Wi-Fi camera HuntCam can drive: TrailCam Go's own scan filter. */
    fun matches(services: List<UUID>?, maker: ByteArray?): Boolean {
        val id = productId(maker) ?: return false
        return services?.contains(SERVICE) == true && id < FIRST_CELLULAR
    }
}

/*
 * BLE messages, both ways: 0x13 0x57, message id (u16 LE), body length
 * (u32 LE, at most 512), body. No checksum, no encryption.
 */
internal class BleFrames {
    private var buf = ByteArray(0)

    /** Add one notification, return the complete messages as (id, body). */
    fun feed(bytes: ByteArray): List<Pair<Int, ByteArray>> {
        // The app keeps at most 2048 bytes waiting.
        buf = (buf + bytes).takeLast(MAX_BUFFER).toByteArray()
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 0
        while (buf.size - i >= HEADER) {
            if (buf[i] != MAGIC0 || buf[i + 1] != MAGIC1) {
                i++
                continue
            }
            val len = u32le(buf, i + 4)
            if (len > MAX_BODY) {
                i++
                continue
            }
            if (i + HEADER + len > buf.size) break
            val id = (buf[i + 2].toInt() and 0xFF) or ((buf[i + 3].toInt() and 0xFF) shl 8)
            out += id to buf.copyOfRange(i + HEADER, i + HEADER + len.toInt())
            i += HEADER + len.toInt()
        }
        buf = buf.copyOfRange(i, buf.size)
        return out
    }

    private fun u32le(b: ByteArray, at: Int): Long =
        (0 until 4).fold(0L) { v, k -> v or ((b[at + k].toLong() and 0xFF) shl (8 * k)) }

    private companion object {
        const val MAGIC0: Byte = 0x13
        const val MAGIC1: Byte = 0x57
        const val HEADER = 8
        const val MAX_BODY = 512L
        const val MAX_BUFFER = 2048
    }
}

/** What message 1 answers: the camera's access point, or why it has none. */
internal sealed interface WakeReply {
    data class Wifi(val ssid: String, val bssid: String, val passphrase: String) : WakeReply

    data class Refused(val reason: String) : WakeReply
}

/** Body of message 1: {"ret":0,"ssid":..,"bssid":..,"pwd":..}. */
internal fun wakeReply(body: ByteArray): WakeReply {
    val o = try {
        JSONObject(String(body, Charsets.UTF_8))
    } catch (_: JSONException) {
        return WakeReply.Refused("unreadable camera answer")
    }
    val reason = when (o.optInt("ret", -100)) {
        0 -> null
        -1 -> "camera battery too low"
        -2 -> "camera Wi-Fi did not start"
        -4 -> "camera is switched off"
        else -> "camera error ${o.optInt("ret", -100)}"
    }
    if (reason != null) return WakeReply.Refused(reason)
    val ssid = o.optString("ssid")
    val bssid = o.optString("bssid")
    val pwd = o.optString("pwd")
    if (ssid.isEmpty() || bssid.isEmpty() || pwd.isEmpty()) return WakeReply.Refused("camera sent no Wi-Fi details")
    return WakeReply.Wifi(ssid, bssid, pwd)
}

/** The phone's local wall clock in seconds, as if it were UTC: how these cameras keep time. */
internal fun localSeconds(): Long {
    val c = Calendar.getInstance()
    return (System.currentTimeMillis() + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)) / 1000
}

/** A JSON flag the camera sends as true/false or as 1/0, like TrailCam Go reads it. */
internal fun jsonFlag(o: JSONObject, key: String): Boolean = when (val v = o.opt(key)) {
    is Boolean -> v
    is Number -> v.toLong() == 1L
    else -> false
}

/**
 * Whether to ask for the page after [page], TrailCam Go's rule: none after
 * an empty page, else what hasMore says, else what totalCount implies,
 * else more when the page came back full. A WT09 sends neither field.
 */
internal fun morePages(reply: JSONObject, page: Int, pageSize: Int, received: Int): Boolean = when {
    received == 0 -> false
    reply.has("hasMore") && !reply.isNull("hasMore") -> jsonFlag(reply, "hasMore")
    reply.has("totalCount") && !reply.isNull("totalCount") ->
        (page + 1).toLong() * pageSize < reply.optLong("totalCount")
    else -> received >= pageSize
}

/** The 768 reply to [page]; throws when the camera refused it. */
internal fun parseMediaPage(reply: JSONObject, page: Int, pageSize: Int): MediaPage {
    val ret = reply.optInt("getMediaListRet", 0)
    if (ret != 0) throw IOException("media list refused ($ret)")
    // No list at all is no files on the first page, but after a full one it may be a fault.
    val list = reply.optJSONArray("mediaFiles") ?: return MediaPage(emptyList(), more = false, sure = page == 0)
    val entries = (0 until list.length()).mapNotNull(list::optJSONObject).map { mediaId(it) to mediaFile(it) }
    return MediaPage(entries, morePages(reply, page, pageSize, list.length()))
}

// fileType: 0 photo, 1 MP4, 2 AVI.
private val EXT = arrayOf("JPG", "MP4", "AVI")

/** "fileType/dirNum/mediaNum", the triple every file command takes. */
private fun mediaId(o: JSONObject) = "${o.optInt("fileType", -1)}/${o.optInt("mediaDirNum")}/${o.optInt("mediaNum")}"

/** One mediaFiles entry, null when it is of a type HuntCam does not know. */
internal fun mediaFile(o: JSONObject): MediaFile? {
    val type = o.optInt("fileType", -1)
    if (type !in EXT.indices) return null
    val dir = o.optInt("mediaDirNum")
    val num = o.optInt("mediaNum")
    // Seconds of the camera's local time, stored as if UTC.
    val t = o.optLong("mediaTime", 0L)
    val time = if (t > 0) LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC) else null
    val ms = o.optLong("durationMs", 0L)
    val id = mediaId(o)
    return MediaFile(
        id = id,
        name = "%03d_%04d.%s".format(Locale.ROOT, dir, num, EXT[type]),
        kind = if (type == 0) MediaKind.PHOTO else MediaKind.VIDEO,
        size = if (type == 0 || ms <= 0) "" else "${(ms + 500) / 1000} s",
        time = time,
        seconds = if (type == 0 || ms <= 0) null else ((ms + 500) / 1000).toInt(),
        key = "$id@$t",
        folder = "%03d".format(Locale.ROOT, dir),
    )
}

/** Status fields of the 512 reply; out of range values count as unknown. */
internal fun deviceStatus(o: JSONObject): CameraStatus {
    val mb = 1024L * 1024L
    fun int(k: String): Int? = if (o.has(k) && !o.isNull(k)) o.optInt(k) else null
    fun flag(k: String): Boolean? = if (o.has(k) && !o.isNull(k)) jsonFlag(o, k) else null
    val charging = listOfNotNull(flag("isCharging"), flag("isSolarCharging"))
    return CameraStatus(
        batteryPercent = int("batPercent")?.takeIf { it in 0..100 },
        charging = if (charging.isEmpty()) null else charging.any { it },
        sdFreeBytes = int("sdFreeMB")?.takeIf { it >= 0 }?.let { it * mb },
        sdTotalBytes = int("sdTotalMB")?.takeIf { it > 0 }?.let { it * mb },
        temperatureC = int("temperature"),
        // Local seconds, written as if UTC, like everything these cameras time.
        clock = int("timeUTC")?.takeIf { it > 0 }?.let { LocalDateTime.ofEpochSecond(it.toLong(), 0, ZoneOffset.UTC) },
        // batType 3: a main and a spare battery, curBatType 2 when the main one is in use.
        spare = if (int("batType") == 3) {
            SpareBattery(int("emergencyBatPercent")?.takeIf { it in 0..100 }, int("curBatType") != 2)
        } else {
            null
        },
        // As TrailCam Go reads them: no card when both sizes are -1.
        card = when {
            int("sdCardFormatErr") == 1 -> CardState.ERROR
            int("sdFreeMB") == -1 && int("sdTotalMB") == -1 -> CardState.MISSING
            int("sdTotalMB") != null -> CardState.OK
            else -> null
        },
    )
}
