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

import it.allard.huntcam.AppLog
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID

/*
 * Wire format of the cameras the "WILDLIFE CAM" app (com.jght.jgcam)
 * drives. See docs/wildlife-protocol.md.
 */

internal object Wildlife {
    val SERVICE: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    val WRITE: UUID = UUID.fromString("0000ffe9-0000-1000-8000-00805f9b34fb")
    val VERSION: UUID = UUID.fromString("0000ffea-0000-1000-8000-00805f9b34fb")
    val NOTIFY: UUID = UUID.fromString("0000ffeb-0000-1000-8000-00805f9b34fb")

    const val DEFAULT_HOST = "192.168.8.120"
    const val LIVE_PORT = 8192

    // Firmware without a '#' in its version gets woken with GPIO3 and
    // then always comes up with these.
    const val LEGACY_SSID = "Hunting 4K"
    const val LEGACY_PASSPHRASE = "12345678"
    const val LEGACY_WAKE_MS = 10_000L

    const val CMD_WAKE = "GPIO3"

    fun matches(name: String?): Boolean {
        val n = name?.uppercase() ?: return false
        return "CMT" in n || "JGHT-" in n || "HTC-" in n
    }

    /** The name the camera's own app shows: the advertised one minus its prefix. */
    fun displayName(name: String): String = when {
        "JGHT-" in name -> name.substring(5)
        "HTC-" in name -> name.substring(4)
        else -> name
    }
}

/** What the FFEA characteristic says about the firmware. */
internal data class BleVersion(
    val label: String,
    val chip: String,
    val batteryLow: Boolean,
    val wifiPush: Boolean,
    val legacy: Boolean,
)

internal fun parseVersion(raw: String): BleVersion {
    val v = raw.trim()
    if (v.equals("v1.2 2022072900", ignoreCase = true)) {
        return BleVersion(v, "675", batteryLow = false, wifiPush = false, legacy = false)
    }
    if ('#' !in v) {
        return BleVersion(v, "675", batteryLow = false, wifiPush = false, legacy = true)
    }
    val p = v.split('#')
    return BleVersion(
        label = p[0],
        chip = p.getOrElse(1) { "675" },
        batteryLow = p.getOrNull(2) == "0",
        wifiPush = p.getOrNull(3).equals("WF", ignoreCase = true),
        legacy = false,
    )
}

/** One FFEB notification. [host] is only set by the long [BT] form. */
internal data class Push(val text: String, val host: String?)

/**
 * Text pushes are ASCII with NUL padding. A [BT] push is binary: five
 * characters, six bytes of MAC address and, in its 15 byte form, the
 * camera's IPv4 address.
 */
internal fun decodePush(v: ByteArray): Push {
    if (v.size >= 11 && v[1] == 'B'.code.toByte() && v[2] == 'T'.code.toByte()) {
        val head = String(v, 0, 5, Charsets.ISO_8859_1)
        val mac = (5 until 11).joinToString("") { "%02x".format(v[it].toInt() and 0xff) }
        val host = if (v.size == 15) {
            (11 until 15).joinToString(".") { (v[it].toInt() and 0xff).toString() }
        } else {
            null
        }
        return Push(head + mac, host)
    }
    val text = v.filter { it != 0.toByte() }.toByteArray()
    return Push(String(text, Charsets.ISO_8859_1), null)
}

/** A push as it may be logged: the passphrase and access code starred out. */
internal fun loggable(text: String): String =
    if (text.startsWith("[PD]")) "[PD]" + AppLog.secret(text.substring(4)) else text

/**
 * Collects the Wi-Fi credentials the camera pushes once notifications are
 * on. Every push is acknowledged by sending back its GET command.
 */
internal class Handshake(private val version: BleVersion) {
    var ssid = ""
        private set
    var passphrase = ""
        private set

    /** Access code the camera wants the user to know, when it has one. */
    var code: String? = null
        private set
    var host = Wildlife.DEFAULT_HOST
        private set
    private var ready = false

    sealed interface Step {
        data class Ack(val command: String) : Step
        data class Fail(val reason: String) : Step

        /** Credentials are complete: join the Wi-Fi after [delayMs]. */
        data class Ready(val delayMs: Long) : Step
    }

    fun onPush(push: Push): List<Step> {
        val t = push.text
        push.host?.let { host = it }
        return when {
            t.startsWith("[SD]") -> {
                ssid = t.substring(4)
                listOf(Step.Ack("GETSD"))
            }
            t.startsWith("[PD]") -> onPassphrase(t)
            t.startsWith("[BT]") -> onBluetooth(t)
            t.startsWith("[WF]") -> onWifi(t)
            else -> emptyList()
        }
    }

    private fun onPassphrase(t: String): List<Step> = when (t.length) {
        12 -> {
            passphrase = t.substring(4)
            code = null
            listOf(Step.Ack("GETPD"))
        }
        16 -> {
            passphrase = t.substring(4, 12)
            code = t.substring(12)
            listOf(Step.Ack("GETPD"))
        }
        else -> listOf(Step.Fail("bad passphrase reply: ${loggable(t)}"))
    }

    private fun onBluetooth(t: String): List<Step> {
        if (t.length != 17) return listOf(Step.Fail("bad status reply: $t"))
        val ack = Step.Ack("GETBT")
        when (t[4]) {
            '0' -> return listOf(ack, Step.Fail("camera battery too low"))
            '2' -> return listOf(ack, Step.Fail("camera refused the connection"))
        }
        if (ready) return listOf(ack)
        // The access point name ends with the camera's MAC address.
        val mac = t.substring(5)
        if (mac !in ssid) ssid += mac
        if (ssid.isEmpty() || passphrase.isEmpty()) return listOf(ack)
        // These firmwares announce their Wi-Fi with a [WF] push instead.
        if (version.wifiPush) return listOf(ack)
        ready = true
        return listOf(ack, Step.Ready(bootDelay(version.chip)))
    }

    private fun onWifi(t: String): List<Step> {
        if (t.length != 5) return listOf(Step.Fail("bad Wi-Fi reply: $t"))
        val ack = Step.Ack("GETWF")
        if (ready || (t[4] != '1' && t[4] != '2')) return listOf(ack)
        ready = true
        return listOf(ack, Step.Ready(1_000))
    }

    // Time the access point needs to come up after the [BT] push. The
    // Wildlife app only knows these two chips and never joins on another,
    // so give unknown ones the longer wait.
    private fun bootDelay(chip: String): Long = if (chip == "675") 3_000 else 6_000
}

/* Novatek style HTTP replies: <Function><Cmd>N</Cmd><Status>S</Status>... */

private val TAG = Regex("<(\\w+)>([^<]*)</\\1>")

internal fun xmlTags(xml: String): List<Pair<String, String>> =
    TAG.findAll(xml).map { it.groupValues[1] to unescape(it.groupValues[2]) }.toList()

/** Status paired with [cmd], matching Cmd and Status tags by position. */
internal fun statusOf(xml: String, cmd: String): Int? {
    val tags = xmlTags(xml)
    val cmds = tags.filter { it.first == "Cmd" }.map { it.second.trim() }
    val stats = tags.filter { it.first == "Status" }.map { it.second.trim() }
    if (cmds.size != stats.size) return null
    val i = cmds.indexOf(cmd)
    return if (i < 0) null else stats[i].toIntOrNull()
}

/** Every Cmd and its Status, paired by position; empty when they do not pair up. */
internal fun cmdStatuses(xml: String): Map<String, Int> {
    val tags = xmlTags(xml)
    val cmds = tags.filter { it.first == "Cmd" }.map { it.second.trim() }
    val stats = tags.filter { it.first == "Status" }.map { it.second.trim().toIntOrNull() }
    if (cmds.size != stats.size) return emptyMap()
    return cmds.zip(stats).mapNotNull { (c, v) -> v?.let { c to it } }.toMap()
}

/**
 * The battery a 9019 push carries, as the Wildlife app shows it: 0..100
 * and 300..400 are percentages, 101 and 206 mean charging. Bar levels
 * (200..205) and 401 give no number, so both stay unknown, though they
 * end a charge shown before. Null for a value that means nothing.
 */
internal fun batteryOf(v: Int): Pair<Int?, Boolean?>? = when (v) {
    in 0..100 -> v to null
    in 300..400 -> (v - 300) to null
    101, 206 -> null to true
    in 200..205, 401 -> null to null
    else -> null
}

/** The first Value of a reply, such as the free space 3017 gives. */
internal fun valueOf(xml: String): Long? =
    xmlTags(xml).firstOrNull { it.first == "Value" }?.second?.trim()?.toLongOrNull()

internal fun stringsOf(xml: String): List<String> =
    xmlTags(xml).filter { it.first == "String" }.map { it.second }

private fun unescape(s: String): String = s
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&apos;", "'")
    .replace("&amp;", "&")

/*
 * Directory listings. /DCIM/ holds one row per folder, each folder one row
 * per file: link and name, size, time, then a Remove link.
 */
private val ENTRY = Regex("<tr><td><a href=\"[^\"]+\"><b>([^<]+)</b></a>")
private val ROW = Regex(
    "<tr><td><a href=\"([^\"]+)\"><b>([^<]+)</b></a>\\s*" +
        "<td align=right>([^<]*)<td align=right>([^<]*)",
)

/**
 * Folders of /DCIM/ that hold media, picked the way the camera's app does
 * for each chip. Files at the top level have an extension and are skipped.
 */
internal fun mediaFolders(html: String, chip: String): List<String> =
    ENTRY.findAll(html).map { it.groupValues[1] }.filter { '.' !in it }.filter {
        when (chip) {
            "675" -> it.equals("PHOTO", ignoreCase = true) || it.equals("MOVIE", ignoreCase = true)
            "565" -> "HUNTI" in it || "HELTC" in it
            else -> true
        }
    }.toList()

/** Photos and videos of one folder. The camera's app ignores other files. */
internal fun parseListing(html: String): List<MediaFile> =
    ROW.findAll(html).mapNotNull {
        val (href, name, size, time) = it.destructured
        val kind = when (name.substringAfterLast('.').lowercase()) {
            "jpg" -> MediaKind.PHOTO
            "mp4" -> MediaKind.VIDEO
            else -> return@mapNotNull null
        }
        MediaFile(
            href, name, kind, size.trim(), listingTime(time.trim()), key = "$href@${time.trim()}",
            folder = href.substringBeforeLast('/').substringAfterLast('/').ifEmpty { null },
        )
    }.toList()

private val LISTING_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss")

internal fun listingTime(s: String): LocalDateTime? = try {
    LocalDateTime.parse(s, LISTING_TIME)
} catch (_: DateTimeParseException) {
    null
}

/*
 * The listing does not use the camera's clock as set: an unconfigured
 * WT03S lists files 8 hours early, apparently on UTC+8, while its photos
 * carry the right time in EXIF. The gap between the two for one photo,
 * rounded to a quarter of an hour since time zones are, fixes the others.
 */
internal fun listingShift(listed: LocalDateTime, shot: LocalDateTime): Duration {
    val quarter = 15 * 60L
    val s = Duration.between(listed, shot).seconds
    return Duration.ofSeconds(Math.floorDiv(s + quarter / 2, quarter) * quarter)
}

/** The camera's own path form, used by the delete command. */
internal fun cameraPath(href: String): String = "A:" + href.replace('/', '\\')

/** Photos named *A.JPG are already small, others get a thumbnail by command. */
internal fun thumbnailPath(file: MediaFile): String =
    if (file.kind == MediaKind.PHOTO && "A.JPG" in file.name) {
        file.id
    } else {
        file.id + "?custom=1&cmd=4001"
    }
