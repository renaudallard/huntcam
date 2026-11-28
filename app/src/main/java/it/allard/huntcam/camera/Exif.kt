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

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Bytes from the start of a JPEG that hold its EXIF block. */
const val EXIF_HEAD_BYTES = 65_536

private const val TAG_EXIF_IFD = 0x8769
private const val TAG_DATE_TIME = 0x0132
private const val TAG_ORIGINAL = 0x9003
private const val TAG_DIGITIZED = 0x9004
private const val TYPE_ASCII = 2
private const val TYPE_LONG = 4

private val EXIF_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

/**
 * When the photo was taken, from the EXIF block of [jpeg], which may be
 * only the head of the file. The camera's clock, so local time. Every
 * offset read from the data is range checked: the bytes come off the
 * network.
 */
fun exifTime(jpeg: ByteArray): LocalDateTime? {
    if (u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) return null
    var p = 2
    while (true) {
        if (u8(jpeg, p) != 0xFF) return null
        val marker = u8(jpeg, p + 1)
        when {
            marker < 0 -> return null
            marker == 0xFF -> p++ // fill byte
            marker == 0x01 || marker in 0xD0..0xD8 -> p += 2 // no length
            marker == 0xD9 || marker == 0xDA -> return null // image data, no EXIF before it
            else -> {
                val len = u16(jpeg, p + 2, false)
                if (len < 2) return null
                val start = p + 4
                if (marker == 0xE1 && isExifHeader(jpeg, start)) {
                    // A big APP1 can run past the head that was read: stop at
                    // what is there.
                    return tiffTime(jpeg, start + 6, minOf(p + 2 + len, jpeg.size))
                }
                p += 2 + len
            }
        }
    }
}

private fun isExifHeader(b: ByteArray, at: Int): Boolean =
    at + 6 <= b.size && String(b, at, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000"

/* TIFF structure inside APP1: header, IFD0, then the Exif sub IFD. */
private fun tiffTime(b: ByteArray, tiff: Int, end: Int): LocalDateTime? {
    val le = when {
        u8(b, tiff) == 'I'.code && u8(b, tiff + 1) == 'I'.code -> true
        u8(b, tiff) == 'M'.code && u8(b, tiff + 1) == 'M'.code -> false
        else -> return null
    }
    val t = Tiff(b, tiff, end, le)
    if (t.u16(2) != 42) return null
    val ifd0 = t.u32(4)
    if (ifd0 < 0) return null
    val exif = t.entry(ifd0, TAG_EXIF_IFD)?.takeIf { it.type == TYPE_LONG }?.let { t.u32(it.at + 8) }
    return exif?.takeIf { it >= 0 }?.let { t.date(it, TAG_ORIGINAL) ?: t.date(it, TAG_DIGITIZED) }
        ?: t.date(ifd0, TAG_DATE_TIME)
}

private class Tiff(val b: ByteArray, val base: Int, val end: Int, val le: Boolean) {
    class Entry(val type: Int, val count: Long, val at: Int)

    fun u16(off: Int): Int = if (inside(off, 2)) u16(b, base + off, le) else -1

    /** -1 when out of range or above Int.MAX_VALUE, which no head can reach. */
    fun u32(off: Int): Int {
        if (!inside(off, 4)) return -1
        val v = u32(b, base + off, le)
        return if (v > Int.MAX_VALUE) -1 else v.toInt()
    }

    fun entry(ifd: Int, tag: Int): Entry? {
        val n = u16(ifd)
        if (n < 0) return null
        for (i in 0 until n) {
            val at = ifd + 2 + i * 12
            if (!inside(at, 12)) return null
            if (u16(at) == tag) return Entry(u16(at + 2), u32(b, base + at + 4, le), at)
        }
        return null
    }

    fun date(ifd: Int, tag: Int): LocalDateTime? {
        val e = entry(ifd, tag) ?: return null
        // "YYYY:MM:DD HH:MM:SS" and its NUL: always 20 bytes, stored at an offset.
        if (e.type != TYPE_ASCII || e.count < 19) return null
        val off = u32(e.at + 8)
        if (off < 0 || !inside(off, 19)) return null
        return try {
            LocalDateTime.parse(String(b, base + off, 19, Charsets.ISO_8859_1), EXIF_DATE)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun inside(off: Int, len: Int): Boolean = off >= 0 && base.toLong() + off + len <= end
}

private fun u8(b: ByteArray, at: Int): Int = if (at in b.indices) b[at].toInt() and 0xFF else -1

private fun u16(b: ByteArray, at: Int, le: Boolean): Int {
    if (at < 0 || at + 2 > b.size) return -1
    val x = u8(b, at)
    val y = u8(b, at + 1)
    return if (le) x or (y shl 8) else (x shl 8) or y
}

private fun u32(b: ByteArray, at: Int, le: Boolean): Long {
    if (at < 0 || at + 4 > b.size) return -1
    val hi = u16(b, if (le) at + 2 else at, le).toLong()
    val lo = u16(b, if (le) at else at + 2, le).toLong()
    return (hi shl 16) or lo
}
