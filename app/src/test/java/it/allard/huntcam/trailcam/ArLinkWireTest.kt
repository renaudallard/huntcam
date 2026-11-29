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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/* The expected bytes are what libArLink.so itself produced. */
class ArLinkWireTest {

    private fun hex(s: String) = s.replace(" ", "").replace("\n", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun command() {
        val json = """{"cmdId":512,"token":0}"""
        val expected = hex(
            """
            41 52 54 45 4d 49 53 00 02 00 00 00 02 00 00 00
            2d 00 00 00 79 2b 44 44 62 71 4d 4e 4e 6e 56 35
            4c 44 6a 75 33 78 6c 45 68 61 6f 4b 48 6c 4b 5a
            58 6e 76 58 39 32 2f 76 73 56 6c 38 63 45 77 3d
            00
            """,
        )
        assertArrayEquals(expected, commandMessage(json, 2))
    }

    @Test
    fun heartbeat() {
        val expected = hex(
            """
            41 52 54 45 4d 49 53 00 02 00 00 00 01 00 01 00
            19 00 00 00 56 59 6f 56 52 41 33 4f 71 57 2b 77
            79 74 2b 69 42 66 67 79 32 77 3d 3d 00
            """,
        )
        assertArrayEquals(expected, commandMessage("""{"cmdId":525}""", 0x10001))
    }

    @Test
    fun login() {
        // Android's JSONObject keeps this order; the JVM one used by tests does not.
        val json = """{"cmdId":0,"usrName":"admin","password":"admin","needVideo":0,"needAudio":0,""" +
            """"utcTime":1764410400,"supportHeartBeat":true}"""
        val expected = hex(
            """
            41 52 54 45 4d 49 53 00 02 00 00 00 01 00 00 00
            ad 00 00 00 4a 38 57 57 75 51 44 50 6d 59 53 4c
            66 75 2f 67 58 41 47 2b 55 71 62 42 79 35 35 4b
            50 32 69 45 32 35 51 50 4e 6f 66 7a 6e 30 34 30
            2b 4e 49 39 67 37 7a 65 58 4c 6b 49 70 58 70 43
            30 37 53 58 76 6f 73 72 57 73 63 31 6d 38 6d 78
            6e 71 36 68 4d 69 4b 77 65 50 62 4b 4a 55 77 76
            53 76 71 5a 62 36 73 30 73 6c 31 73 66 7a 6a 45
            6a 55 37 52 31 6c 4a 6b 74 65 4a 38 51 68 63 58
            42 4f 2b 6b 7a 72 5a 53 37 51 30 6e 54 70 5a 59
            32 43 4e 6f 35 42 6a 46 2b 45 58 68 42 76 41 70
            41 32 4f 4f 2f 71 35 56 52 77 42 6d 78 33 49 3d
            00
            """,
        )
        assertArrayEquals(expected, commandMessage(json, 1))
    }

    @Test
    fun reply() {
        val m = hex(
            """
            41 52 54 45 4d 49 53 00 03 00 00 00 01 00 00 00
            41 00 00 00 37 73 51 33 2b 70 48 2f 6b 68 72 78
            2b 78 76 44 64 66 6c 42 64 2f 77 4c 4e 70 7a 69
            6b 38 37 68 64 38 63 59 77 45 45 69 6f 6c 6e 64
            63 6e 74 47 56 7a 35 57 72 68 68 66 36 45 44 2f
            37 70 71 53 00
            """,
        )
        assertEquals(MSG_REPLY, msgId(m))
        assertEquals(1, msgSeq(m))
        assertEquals("""{"cmdId":0,"result":0,"token":4242}""", replyText(m))
        // A WT09 pads its replies with zeros after the NUL.
        val padded = m.copyOf(m.size + 20)
        padded[16] = (padded.size - ARLINK_HEADER).toByte()
        assertEquals("""{"cmdId":0,"result":0,"token":4242}""", replyText(padded))
        // Without its NUL the vendor library refuses it too.
        assertNull(replyText(m.copyOf(m.size - 1)))
    }

    @Test
    fun liveFrameUnsealed() {
        val media = ByteArray(0x1100) { (it * 7).toByte() }
        val m = ByteArray(AvFrame.AV_DATA + media.size)
        // Seal the first 96 bytes of each 4 KiB as the camera does.
        val sealed = media.copyOf()
        for (at in intArrayOf(0, 0x1000)) {
            val c = Cipher.getInstance("AES/CBC/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec("xs38nul7cqf7m1va".toByteArray(), "AES"), IvParameterSpec(ByteArray(16)))
            c.doFinal(media, at, 0x60, sealed, at)
        }
        sealed.copyInto(m, AvFrame.AV_DATA)
        unsealAv(m, AvFrame.AV_DATA, media.size)
        assertArrayEquals(media, m.copyOfRange(AvFrame.AV_DATA, m.size))
    }

    @Test
    fun readerSkipsJunk() {
        val a = arlinkMessage(MSG_EVENT, 7, "{\"a\":1}\u0000".toByteArray())
        val b = arlinkMessage(MSG_EVENT, 8, ByteArray(0))
        val r = ArLinkReader(ByteArrayInputStream(byteArrayOf(1, 2, 3) + a + "ARTEM".toByteArray() + b))
        val first = r.next()
        assertEquals(7, msgSeq(first))
        assertEquals("{\"a\":1}", eventText(first))
        assertEquals(8, msgSeq(r.next()))
    }

    @Test
    fun readerTakesLargePhotos() {
        val photo = arlinkMessage(MSG_DOWNLOAD, 9, ByteArray(5 * 1024 * 1024))
        val frame = arlinkMessage(MSG_PLAYBACK, 10, ByteArray(5 * 1024 * 1024))
        val last = arlinkMessage(MSG_EVENT, 11, ByteArray(0))
        val r = ArLinkReader(ByteArrayInputStream(photo + frame + last))
        assertEquals(9, msgSeq(r.next()))
        // Too large for a frame: skipped up to the next message.
        assertEquals(11, msgSeq(r.next()))
    }

    @Test
    fun firmwareChunks() {
        val image = ByteArray(OTA_CHUNK + 5) { it.toByte() }
        val last = otaMessage(image, 2, 2)
        assertEquals(MSG_OTA, msgId(last))
        assertEquals(1, msgSeq(last))
        assertEquals(0xcc + 5, last.size)
        val le = ByteBuffer.wrap(last).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xb8 + 5, le.getInt(0x10))
        assertEquals("AA_BB_CC", String(last, 0x14, 8, Charsets.US_ASCII))
        assertEquals(0, last[0x14 + 8].toInt())
        assertEquals(image.size, le.getInt(0x94))
        assertEquals(2, le.getInt(0x98))
        assertEquals(2, le.getInt(0x9c))
        assertEquals(5, le.getInt(0xa0))
        // A short chunk's tail: its bytes, then zeros.
        assertArrayEquals(image.copyOfRange(OTA_CHUNK, OTA_CHUNK + 5) + ByteArray(3), last.copyOfRange(0xa4, 0xac))
        assertArrayEquals(image.copyOfRange(OTA_CHUNK, OTA_CHUNK + 5), last.copyOfRange(0xcc, last.size))
        val first = otaMessage(image, 1, 2)
        assertEquals(0xcc + OTA_CHUNK, first.size)
        assertArrayEquals(image.copyOfRange(OTA_CHUNK - 8, OTA_CHUNK), first.copyOfRange(0xa4, 0xac))
    }

    @Test
    fun codecSniffer() {
        val sps264 = hex("00000001 6742001f 00000001 68ce3c80 00000001 65888400")
        val vps265 = hex("00000001 40010c01 00000001 42010101 00000001 4401c172 00000001 26018000")
        assertFalse(sniffHevc(sps264, sps264.size, true))
        assertTrue(sniffHevc(vps265, vps265.size, false))
        assertTrue(sniffHevc(ByteArray(8), 8, true))
    }

    @Test
    fun downloadChunk() {
        val m = ByteArray(0x5c + 20)
        m[0x34] = 100
        m[0x36] = 5
        m[0x38] = 1
        for (i in 0 until 20) m[0x5c + i] = i.toByte()
        m.copyInto(m, 0x3c, m.size - 8, m.size)
        m[0x44] = 9
        m[0x48] = 3
        m[0x49] = 2
        val c = downloadChunk(m)!!
        assertEquals(100, c.dirNum)
        assertEquals(5, c.mediaNum)
        assertEquals(9, c.mediaId)
        assertEquals(3, c.total)
        assertEquals(2, c.index)
        assertEquals(20, c.data.size)
        // A wrong copy of the tail is a damaged chunk.
        m[0x3c] = 1
        assertNull(downloadChunk(m))
    }
}
