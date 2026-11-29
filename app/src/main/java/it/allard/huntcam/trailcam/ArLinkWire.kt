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

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * ArLink messages, carried on PPPP channels. Each starts with "ARTEMIS\0"
 * and three little endian u32: message id, sequence number and payload
 * length. JSON commands and replies are AES-128-CBC with a fixed key and a
 * zero IV, zero padded, then base64 with a trailing NUL. Live and played
 * back frames only have the first 96 bytes of each 4 KiB encrypted.
 * Thumbnails, downloads and events are plain.
 */

internal const val MSG_LIVE = 0
internal const val MSG_COMMAND = 2
internal const val MSG_REPLY = 3
internal const val MSG_PLAYBACK = 4
internal const val MSG_DOWNLOAD = 5
internal const val MSG_THUMBNAIL = 8
internal const val MSG_EVENT = 9

internal const val ARLINK_HEADER = 20

/** The largest payload accepted: a 4 MB frame and its header. */
internal const val ARLINK_MAX_DATA = 0x412800

/* A photo comes in one download message: the vendor reader takes up to 7 MiB. */
internal const val ARLINK_MAX_DOWNLOAD = 0x700000

private val MAGIC = "ARTEMIS".toByteArray(Charsets.US_ASCII)
private val KEY = SecretKeySpec("xs38nul7cqf7m1va".toByteArray(Charsets.US_ASCII), "AES")
private val ZERO_IV = IvParameterSpec(ByteArray(16))
private const val AV_BLOCK = 0x1000
private const val AV_SEALED = 0x60

internal fun le32(b: ByteArray, off: Int): Int =
    (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

internal fun le16(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

internal fun le64(b: ByteArray, off: Int): Long =
    (le32(b, off).toLong() and 0xFFFFFFFFL) or (le32(b, off + 4).toLong() shl 32)

private fun putLe32(b: ByteArray, off: Int, v: Int) {
    for (i in 0 until 4) b[off + i] = (v shr (8 * i)).toByte()
}

/** A whole message: header and payload. */
internal fun arlinkMessage(msgId: Int, seq: Int, payload: ByteArray): ByteArray {
    val b = ByteArray(ARLINK_HEADER + payload.size)
    MAGIC.copyInto(b)
    putLe32(b, 8, msgId)
    putLe32(b, 12, seq)
    putLe32(b, 16, payload.size)
    payload.copyInto(b, ARLINK_HEADER)
    return b
}

internal fun msgId(m: ByteArray) = le32(m, 8)

internal fun msgSeq(m: ByteArray) = le32(m, 12)

private fun cipher(mode: Int): Cipher = Cipher.getInstance("AES/CBC/NoPadding").apply { init(mode, KEY, ZERO_IV) }

/** A JSON command as the camera wants it: encrypted, base64, NUL. */
internal fun commandMessage(json: String, seq: Int): ByteArray {
    val text = json.toByteArray(Charsets.UTF_8)
    val padded = text.copyOf((text.size + 15) and 15.inv())
    val b64 = Base64.getEncoder().encode(cipher(Cipher.ENCRYPT_MODE).doFinal(padded))
    return arlinkMessage(MSG_COMMAND, seq, b64.copyOf(b64.size + 1))
}

/** The JSON text of a reply, or null when it does not decode. */
internal fun replyText(m: ByteArray): String? {
    // Base64 up to a NUL; a WT09 pads with more zeros after it.
    var end = ARLINK_HEADER
    while (end < m.size && m[end] != 0.toByte()) end++
    if (end == m.size) return null
    val raw = try {
        Base64.getDecoder().decode(m.copyOfRange(ARLINK_HEADER, end))
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (raw.isEmpty() || raw.size % 16 != 0) return null
    val plain = cipher(Cipher.DECRYPT_MODE).doFinal(raw)
    var n = plain.indexOf(0)
    if (n < 0) n = plain.size
    return String(plain, 0, n, Charsets.UTF_8)
}

internal const val MSG_OTA = 10

/** Firmware goes in chunks of this size, numbered from 1. */
internal const val OTA_CHUNK = 20480

private val OTA_NAME = "AA_BB_CC".toByteArray(Charsets.US_ASCII)

/**
 * Chunk [index] of [total] of a firmware [image], as TrailCam Go's library
 * sends it: a fixed name, the sizes, the chunk's last 8 bytes, then the
 * chunk, not encrypted, seq one less than the index.
 */
internal fun otaMessage(image: ByteArray, index: Int, total: Int): ByteArray {
    val off = (index - 1) * OTA_CHUNK
    val len = minOf(OTA_CHUNK, image.size - off)
    val p = ByteArray(OTA_HEADER + len)
    OTA_NAME.copyInto(p)
    putLe32(p, 0x80, image.size)
    putLe32(p, 0x84, index)
    putLe32(p, 0x88, total)
    putLe32(p, 0x8c, len)
    val tail = minOf(8, len)
    image.copyInto(p, 0x90, off + len - tail, off + len)
    image.copyInto(p, OTA_HEADER, off, off + len)
    return arlinkMessage(MSG_OTA, index - 1, p)
}

/* After the 20 byte header: 128 name, 4 sizes, 8 tail, 32 zero bytes. */
private const val OTA_HEADER = 0xb8

/** Event payloads are plain NUL terminated JSON. */
internal fun eventText(m: ByteArray): String {
    var end = ARLINK_HEADER
    while (end < m.size && m[end] != 0.toByte()) end++
    return String(m, ARLINK_HEADER, end - ARLINK_HEADER, Charsets.UTF_8)
}

/** The header of a live or played back frame: [m] holds at least [AV_DATA] bytes. */
internal class AvFrame(m: ByteArray) {
    val frameSeq = le64(m, 0x14)
    val timestamp = le64(m, 0x1c)
    val videoLen = le32(m, 0x24)
    val audioLen = le32(m, 0x28)
    val key = le32(m, 0x2c) != 0
    val width = le32(m, 0x30)
    val height = le32(m, 0x34)
    val frameType = le32(m, 0x3c)
    val session = le32(m, 0x44)
    val encrypted = m[0x48] != 0.toByte()
    val hevcFlag = m[0x49] == 1.toByte()
    val check = m.copyOfRange(0x56, 0x5a)
    val checked = m[0x5a] != 0.toByte()
    val seekSeq = le32(m, 0x5b)

    /** Video then audio bytes, as long as the lengths fit the message. */
    val valid = videoLen >= 0 && audioLen >= 0 && videoLen.toLong() + audioLen <= m.size - AV_DATA

    /** The last 4 bytes of the media match the copy in the header. */
    fun tailMatches(m: ByteArray): Boolean {
        val end = AV_DATA + videoLen + audioLen
        return end - AV_DATA >= 4 && m.copyOfRange(end - 4, end).contentEquals(check)
    }

    companion object {
        const val AV_DATA = 0x80
    }
}

internal const val FRAME_START = 2
internal const val FRAME_SEEK = 3
internal const val FRAME_END = 4

/** Decrypt in place the first 96 bytes of every 4 KiB of [len] media bytes at [off]. */
internal fun unsealAv(m: ByteArray, off: Int, len: Int) {
    var k = 0
    while (len - k * AV_BLOCK >= AV_SEALED) {
        val at = off + k * AV_BLOCK
        cipher(Cipher.DECRYPT_MODE).doFinal(m, at, AV_SEALED, m, at)
        k++
    }
}

/**
 * Whether Annex B [data] is H.265, the way the vendor library double
 * checks the header flag [hevc]: H.264 slice and parameter set NAL types
 * win, then clear H.265 ones.
 */
internal fun sniffHevc(data: ByteArray, len: Int, hevc: Boolean): Boolean {
    var s264 = 0
    var s265 = 0
    var units = 0
    var i = 0
    while (i + 3 < len && units < 16) {
        if (data[i] != 0.toByte() || data[i + 1] != 0.toByte() || data[i + 2] != 1.toByte()) {
            i++
            continue
        }
        i += 3
        // An empty unit: another start code follows at once.
        if (i + 2 < len && data[i] == 0.toByte() && data[i + 1] == 0.toByte()) continue
        val b = data[i].toInt() and 0xFF
        units++
        val t4 = b and 0x1f
        val t5 = (b shr 1) and 0x3f
        if (t4 == 5 || t4 == 7 || t4 == 8) s264 += 4
        if (t4 == 1) s264 += 1
        val avc = t4 == 1 || t4 == 5 || t4 == 7 || t4 == 8
        if (!avc && ((b and 0x7c) == 0x40 || t5 == 34 || t5 in 19..21)) {
            s265 += 4
        } else if (t5 < 32 && ((b and 0x1d) == 0 || t4 == 6 || t4 in 3..4)) {
            s265 += 1
        }
    }
    return when {
        s264 >= 4 -> false
        s265 >= 4 && s264 == 0 -> true
        s265 > 0 && !hevc && s264 == 0 -> true
        else -> hevc
    }
}

/** The fields thumbnail and download messages share. */
internal class FileChunk(val dirNum: Int, val mediaNum: Int, val mediaId: Int, val data: ByteArray, val total: Int, val index: Int)

internal fun thumbnailChunk(m: ByteArray): FileChunk? {
    if (m.size < 0x5c) return null
    val size = le32(m, 0x38)
    if (size < 0 || size > m.size - 0x5c) return null
    return FileChunk(le16(m, 0x34), le16(m, 0x36), le32(m, 0x3c), m.copyOfRange(0x5c, 0x5c + size), 0, 0)
}

/** A download chunk, or null for an empty or damaged one. */
internal fun downloadChunk(m: ByteArray): FileChunk? {
    if (m.size < 100 || le32(m, 0x38) == 0) return null
    // The header repeats the last 8 bytes, which stay part of the data.
    if (!m.copyOfRange(m.size - 8, m.size).contentEquals(m.copyOfRange(0x3c, 0x44))) return null
    return FileChunk(
        le16(m, 0x34), le16(m, 0x36), le32(m, 0x44), m.copyOfRange(0x5c, m.size),
        m[0x48].toInt() and 0xFF, m[0x49].toInt() and 0xFF,
    )
}

/**
 * Reads whole messages from a channel. Bytes that do not start a message
 * are skipped one at a time until the magic shows up again.
 */
internal class ArLinkReader(private val input: InputStream) {
    private val header = ByteArray(ARLINK_HEADER)

    fun next(): ByteArray {
        readFully(header, 0, ARLINK_HEADER)
        while (true) {
            if (header.copyOf(MAGIC.size).contentEquals(MAGIC)) {
                val len = le32(header, 16)
                val max = if (msgId(header) == MSG_DOWNLOAD) ARLINK_MAX_DOWNLOAD else ARLINK_MAX_DATA
                if (len in 0..max) {
                    val m = header.copyOf(ARLINK_HEADER + len)
                    readFully(m, ARLINK_HEADER, len)
                    return m
                }
            }
            header.copyInto(header, 0, 1)
            readFully(header, ARLINK_HEADER - 1, 1)
        }
    }

    private fun readFully(b: ByteArray, off: Int, len: Int) {
        var n = 0
        while (n < len) {
            val r = input.read(b, off + n, len - n)
            if (r < 0) throw EOFException("channel ended")
            n += r
        }
    }
}

/** Read exactly [n] bytes. */
internal fun InputStream.readExactly(n: Int): ByteArray {
    val b = ByteArray(n)
    var got = 0
    while (got < n) {
        val r = read(b, got, n - got)
        if (r < 0) throw IOException("channel ended")
        got += r
    }
    return b
}
