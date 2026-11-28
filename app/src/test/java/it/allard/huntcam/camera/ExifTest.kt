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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import kotlin.random.Random

class ExifTest {

    /** Writes 16 and 32 bit values in either byte order. */
    private class Out(val le: Boolean) {
        val b = ByteArrayOutputStream()
        fun u8(v: Int) = apply { b.write(v and 0xFF) }
        fun u16(v: Int) = apply { if (le) u8(v).u8(v shr 8) else u8(v shr 8).u8(v) }
        fun u32(v: Int) = apply { if (le) u16(v).u16(v ushr 16) else u16(v ushr 16).u16(v) }
        fun ascii(s: String) = apply { b.write(s.toByteArray(Charsets.ISO_8859_1)) }
        fun bytes(): ByteArray = b.toByteArray()
    }

    /*
     * A TIFF block: IFD0 at 8 with DateTime and the Exif IFD pointer, the
     * Exif IFD at 38 with DateTimeOriginal, then the two strings.
     */
    private fun tiff(le: Boolean, dateTime: String?, original: String?): ByteArray {
        val o = Out(le)
        o.ascii(if (le) "II" else "MM").u16(42).u32(8)
        val entries = listOfNotNull(
            dateTime?.let { intArrayOf(0x0132, 2, 20, 60) },
            original?.let { intArrayOf(0x8769, 4, 1, 38) },
        )
        o.u16(entries.size)
        entries.forEach { e -> o.u16(e[0]).u16(e[1]).u32(e[2]).u32(e[3]) }
        o.u32(0)
        while (o.b.size() < 38) o.u8(0)
        o.u16(1).u16(0x9003).u16(2).u32(20).u32(80).u32(0)
        while (o.b.size() < 60) o.u8(0)
        o.ascii((dateTime ?: "").padEnd(19)).u8(0)
        o.ascii((original ?: "").padEnd(19)).u8(0)
        return o.bytes()
    }

    private fun jpeg(tiff: ByteArray, jfif: Boolean = false): ByteArray {
        val o = Out(false)
        o.u8(0xFF).u8(0xD8)
        if (jfif) o.u8(0xFF).u8(0xE0).u16(16).ascii("JFIF").u8(0).ascii("123456789")
        o.u8(0xFF).u8(0xE1).u16(2 + 6 + tiff.size).ascii("Exif").u8(0).u8(0)
        o.b.write(tiff)
        o.u8(0xFF).u8(0xDA).u16(2).u8(0x12).u8(0x34)
        return o.bytes()
    }

    private val shot = LocalDateTime.of(2026, 11, 28, 17, 47, 35)

    @Test
    fun originalWinsOverDateTime() {
        val j = jpeg(tiff(true, "2026:11:28 09:00:00", "2026:11:28 17:47:35"))
        assertEquals(shot, exifTime(j))
    }

    @Test
    fun bigEndianAndAfterJfif() {
        assertEquals(shot, exifTime(jpeg(tiff(false, null, "2026:11:28 17:47:35"), jfif = true)))
    }

    @Test
    fun fallsBackToDateTime() {
        assertEquals(shot, exifTime(jpeg(tiff(false, "2026:11:28 17:47:35", null))))
        assertEquals(shot, exifTime(jpeg(tiff(true, "2026:11:28 17:47:35", "0000:00:00 00:00:00"))))
    }

    @Test
    fun noTime() {
        assertNull(exifTime(ByteArray(0)))
        assertNull(exifTime(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())))
        assertNull(exifTime(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2)))
        assertNull(exifTime(jpeg(tiff(true, null, null))))
    }

    @Test
    fun truncatedHeadsNeverThrow() {
        val j = jpeg(tiff(true, "2026:11:28 09:00:00", "2026:11:28 17:47:35"), jfif = true)
        for (n in 0 until j.size) exifTime(j.copyOf(n))
        assertEquals(shot, exifTime(j.copyOf(j.size)))
    }

    @Test
    fun corruptBytesNeverThrow() {
        val good = jpeg(tiff(false, "2026:11:28 09:00:00", "2026:11:28 17:47:35"))
        val rnd = Random(42)
        repeat(20_000) {
            val j = good.copyOf()
            repeat(1 + rnd.nextInt(4)) { j[rnd.nextInt(j.size)] = rnd.nextInt(256).toByte() }
            exifTime(j)
        }
    }
}
