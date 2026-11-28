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

import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.wildlife.Handshake.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WildlifeProtocolTest {

    private fun bytes(text: String, vararg tail: Int): ByteArray =
        text.toByteArray(Charsets.ISO_8859_1) + tail.map { it.toByte() }.toByteArray()

    private fun push(text: String) = Push(text, null)

    @Test
    fun namesAndPrefixes() {
        assertTrue(Wildlife.matches("JGHT-A1B2"))
        assertTrue(Wildlife.matches("htc-cam"))
        assertTrue(Wildlife.matches("CMT01"))
        assertFalse(Wildlife.matches("Pixel Buds"))
        assertFalse(Wildlife.matches(null))
        assertEquals("A1B2", Wildlife.displayName("JGHT-A1B2"))
        assertEquals("cam", Wildlife.displayName("HTC-cam"))
        assertEquals("CMT01", Wildlife.displayName("CMT01"))
    }

    @Test
    fun textPushDropsPadding() {
        assertEquals(Push("[SD]JGHT-", null), decodePush(bytes("[SD]JGHT-", 0, 0, 0)))
        assertEquals(Push("[WF]1", null), decodePush(bytes("[WF]1", 0)))
    }

    @Test
    fun shortBluetoothPushCarriesMac() {
        val p = decodePush(bytes("[BT]1", 0xa4, 0xc1, 0x38, 0x00, 0xff, 0x10))
        assertEquals("[BT]1a4c13800ff10", p.text)
        assertEquals(17, p.text.length)
        assertNull(p.host)
    }

    @Test
    fun longBluetoothPushCarriesHost() {
        val p = decodePush(bytes("[BT]1", 1, 2, 3, 4, 5, 6, 192, 168, 1, 254))
        assertEquals("[BT]1010203040506", p.text)
        assertEquals("192.168.1.254", p.host)
    }

    @Test
    fun versions() {
        val known = parseVersion("v1.2 2022072900")
        assertEquals("675", known.chip)
        assertFalse(known.legacy)

        val plain = parseVersion(" v27 240813#565 ")
        assertEquals("v27 240813", plain.label)
        assertEquals("565", plain.chip)
        assertFalse(plain.batteryLow)
        assertFalse(plain.wifiPush)
        assertFalse(plain.legacy)

        val full = parseVersion("v27 250306#565#0#WF")
        assertTrue(full.batteryLow)
        assertTrue(full.wifiPush)

        assertTrue(parseVersion("v1.0 2021").legacy)
    }

    @Test
    fun handshakeOnBluetoothStatus() {
        val hs = Handshake(parseVersion("v27 240813#565"))
        assertEquals(listOf(Step.Ack("GETSD")), hs.onPush(push("[SD]JGHT-")))
        assertEquals(listOf(Step.Ack("GETPD")), hs.onPush(push("[PD]12345678")))
        assertEquals(
            listOf(Step.Ack("GETBT"), Step.Ready(6_000)),
            hs.onPush(Push("[BT]1a4c13800ff10", "192.168.8.121")),
        )
        assertEquals("JGHT-a4c13800ff10", hs.ssid)
        assertEquals("12345678", hs.passphrase)
        assertEquals("192.168.8.121", hs.host)
        assertNull(hs.code)
        // A repeated status push is only acknowledged.
        assertEquals(listOf(Step.Ack("GETBT")), hs.onPush(push("[BT]1a4c13800ff10")))
        assertEquals("JGHT-a4c13800ff10", hs.ssid)
    }

    @Test
    fun handshakeWaitsForCredentials() {
        val hs = Handshake(parseVersion("v1.2 2022072900"))
        assertEquals(listOf(Step.Ack("GETBT")), hs.onPush(push("[BT]1a4c13800ff10")))
        hs.onPush(push("[PD]12345678"))
        assertEquals(
            listOf(Step.Ack("GETBT"), Step.Ready(3_000)),
            hs.onPush(push("[BT]1a4c13800ff10")),
        )
    }

    @Test
    fun handshakeOnWifiPush() {
        val hs = Handshake(parseVersion("v27 250306#565#1#WF"))
        hs.onPush(push("[SD]CAM"))
        hs.onPush(push("[PD]87654321" + "4321"))
        assertEquals(listOf(Step.Ack("GETBT")), hs.onPush(push("[BT]1a4c13800ff10")))
        assertEquals(listOf(Step.Ack("GETWF")), hs.onPush(push("[WF]0")))
        assertEquals(listOf(Step.Ack("GETWF"), Step.Ready(1_000)), hs.onPush(push("[WF]2")))
        assertEquals("87654321", hs.passphrase)
        assertEquals("4321", hs.code)
    }

    @Test
    fun handshakeFailures() {
        val hs = Handshake(parseVersion("v27 240813#565"))
        assertTrue(hs.onPush(push("[PD]123")).single() is Step.Fail)
        assertTrue(hs.onPush(push("[WF]12")).single() is Step.Fail)
        assertTrue(hs.onPush(push("[BT]1short")).single() is Step.Fail)
        val low = hs.onPush(push("[BT]0a4c13800ff10"))
        assertEquals(Step.Ack("GETBT"), low[0])
        assertTrue(low[1] is Step.Fail)
        assertEquals(emptyList<Step>(), hs.onPush(push("noise")))
    }

    @Test
    fun replies() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8" ?>
            <Function>
            <Cmd>3016</Cmd>
            <Status>1</Status>
            </Function>
        """.trimIndent()
        assertEquals(1, statusOf(xml, "3016"))
        assertNull(statusOf(xml, "3001"))
        assertNull(statusOf("<Cmd>1</Cmd><Cmd>2</Cmd><Status>0</Status>", "1"))

        val info = "<Function><Cmd>3012</Cmd><Status>0</Status>" +
            "<String>MCU</String><String>NH01</String><String>a &amp; b</String></Function>"
        assertEquals(listOf("MCU", "NH01", "a & b"), stringsOf(info))
    }

    @Test
    fun listings() {
        val html = "<html><table>\n" +
            "<tr><td><a href=\"/DCIM/PHOTO/IMAG0001.JPG\"><b>IMAG0001.JPG</b></a>" +
            "<td align=right> 1234567<td align=right>2024/08/13 12:00:01\n" +
            "<td align=right><a href=\"/DCIM/PHOTO/IMAG0001.JPG?del=1\">Remove</a>\n" +
            "<tr><td><a href=\"/DCIM/PHOTO/IMAG0002A.JPG\"><b>IMAG0002A.JPG</b></a>" +
            "<td align=right> 2345\n<td align=right>2024/08/13 12:00:02" +
            "<td align=right><a href=\"/DCIM/PHOTO/IMAG0002A.JPG?del=1\">Remove</a>\n" +
            "<tr><td colspan=3></table></html>"
        val files = parseListing(html, MediaKind.PHOTO)
        assertEquals(
            listOf(
                MediaFile("/DCIM/PHOTO/IMAG0001.JPG", "IMAG0001.JPG", MediaKind.PHOTO, "1234567", "2024/08/13 12:00:01"),
                MediaFile("/DCIM/PHOTO/IMAG0002A.JPG", "IMAG0002A.JPG", MediaKind.PHOTO, "2345", "2024/08/13 12:00:02"),
            ),
            files,
        )
        assertEquals("A:\\DCIM\\PHOTO\\IMAG0001.JPG", cameraPath(files[0].id))
        assertEquals("/DCIM/PHOTO/IMAG0001.JPG?custom=1&cmd=4001", thumbnailPath(files[0]))
        assertEquals("/DCIM/PHOTO/IMAG0002A.JPG", thumbnailPath(files[1]))
        val movie = MediaFile("/DCIM/MOVIE/V.MP4", "VA.JPG.MP4", MediaKind.VIDEO, "", "")
        assertEquals("/DCIM/MOVIE/V.MP4?custom=1&cmd=4001", thumbnailPath(movie))
    }
}
