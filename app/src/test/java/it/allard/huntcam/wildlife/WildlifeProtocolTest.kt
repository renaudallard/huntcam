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
import java.time.Duration
import java.time.LocalDateTime

class WildlifeProtocolTest {

    private fun bytes(text: String, vararg tail: Int): ByteArray =
        text.toByteArray(Charsets.ISO_8859_1) + tail.map { it.toByte() }.toByteArray()

    private fun push(text: String) = Push(text, null)

    private fun at(h: Int, m: Int, s: Int) = LocalDateTime.of(2026, 11, 28, h, m, s)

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

    // Captured from a WOLFANG WT03S (project RD7010PRO_01).
    private val dcim = """
        <html>
        <body>
        <div id=folderlabel>folder</div>
        <div id=folder>/DCIM</div>
        <div id=body>
        <table cellpadding=5>
        <th>Filename
        <th>Filesize
        <th>Filetime
        <tr><td><a href="/DCIM/100HUNTI"><b>100HUNTI</b></a><td align=center><i>folder</i><td align=right>2026/11/28 06:58:40
        <tr><td colspan="4"><hr size=1 noshade align=top></td></tr></table>
        </div>
        </body>
        </html>
    """.trimIndent()

    private val folder = """
        <table cellpadding=5>
        <th>Filename
        <th>Filesize
        <th>Filetime
        <tr><td><a href="/DCIM/100HUNTI/IMAG0002.MP4"><b>IMAG0002.MP4</b></a><td align=right> 20.62 MB<td align=right>2026/11/28 06:59:02
        <td align=right><a href="/DCIM/100HUNTI/IMAG0002.MP4?del=1">Remove</a>
        <tr><td><a href="/DCIM/100HUNTI/IMAG0001.JPG"><b>IMAG0001.JPG</b></a><td align=right> 396.77 KB<td align=right>2026/11/28 06:58:40
        <td align=right><a href="/DCIM/100HUNTI/IMAG0001.JPG?del=1">Remove</a>
        <tr><td colspan="4"><hr size=1 noshade align=top></td></tr></table>
    """.trimIndent()

    private fun row(name: String) =
        "<tr><td><a href=\"/DCIM/$name\"><b>$name</b></a><td align=center><i>folder</i><td align=right>t\n"

    @Test
    fun folders() {
        assertEquals(listOf("100HUNTI"), mediaFolders(dcim, "565"))
        assertEquals(listOf("100HUNTI"), mediaFolders(dcim, "999"))
        assertEquals(emptyList<String>(), mediaFolders(dcim, "675"))

        val mixed = listOf("PHOTO", "MOVIE", "100HUNTI", "101HELTC", "EVENT", "README.TXT").joinToString("") { row(it) }
        assertEquals(listOf("PHOTO", "MOVIE"), mediaFolders(mixed, "675"))
        assertEquals(listOf("100HUNTI", "101HELTC"), mediaFolders(mixed, "565"))
        assertEquals(listOf("PHOTO", "MOVIE", "100HUNTI", "101HELTC", "EVENT"), mediaFolders(mixed, "999"))
    }

    @Test
    fun listings() {
        val files = parseListing(folder)
        assertEquals(
            listOf(
                MediaFile(
                    "/DCIM/100HUNTI/IMAG0002.MP4", "IMAG0002.MP4", MediaKind.VIDEO, "20.62 MB", at(6, 59, 2),
                    key = "/DCIM/100HUNTI/IMAG0002.MP4@2026/11/28 06:59:02",
                    folder = "100HUNTI",
                ),
                MediaFile(
                    "/DCIM/100HUNTI/IMAG0001.JPG", "IMAG0001.JPG", MediaKind.PHOTO, "396.77 KB", at(6, 58, 40),
                    key = "/DCIM/100HUNTI/IMAG0001.JPG@2026/11/28 06:58:40",
                    folder = "100HUNTI",
                ),
            ),
            files,
        )
        assertEquals("A:\\DCIM\\100HUNTI\\IMAG0001.JPG", cameraPath(files[1].id))
        assertEquals("/DCIM/100HUNTI/IMAG0001.JPG?custom=1&cmd=4001", thumbnailPath(files[1]))
        assertEquals("/DCIM/100HUNTI/IMAG0002.MP4?custom=1&cmd=4001", thumbnailPath(files[0]))
        // Photos named *A.JPG are already small and shown as is.
        val small = MediaFile("/DCIM/PHOTO/IMAG0003A.JPG", "IMAG0003A.JPG", MediaKind.PHOTO, "", null)
        assertEquals("/DCIM/PHOTO/IMAG0003A.JPG", thumbnailPath(small))
        // Other files are left out, like the camera's app does.
        val other = "<tr><td><a href=\"/DCIM/X/A.TXT\"><b>A.TXT</b></a><td align=right> 1<td align=right>t"
        assertEquals(emptyList<MediaFile>(), parseListing(other))
    }

    @Test
    fun listingTimes() {
        assertEquals(at(9, 47, 35), listingTime("2026/11/28 09:47:35"))
        assertNull(listingTime("2026-11-28 09:47:35"))
        assertNull(listingTime("2026/13/28 09:47:35"))
        assertNull(listingTime(""))
    }

    @Test
    fun shiftRoundsToQuarterHours() {
        // WT03S: IMAG0003.JPG listed at 09:47:35, EXIF 17:47:35.
        assertEquals(Duration.ofHours(8), listingShift(at(9, 47, 35), at(17, 47, 35)))
        assertEquals(Duration.ofHours(8), listingShift(at(9, 47, 37), at(17, 47, 35)))
        assertEquals(Duration.ofMinutes(-330), listingShift(at(17, 30, 0), at(12, 0, 2)))
        assertEquals(Duration.ZERO, listingShift(at(12, 0, 0), at(12, 7, 29)))
        assertEquals(Duration.ofMinutes(15), listingShift(at(12, 0, 0), at(12, 7, 30)))
    }

    @Test
    fun freeSpace() {
        // The WT03S answer to 3017.
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<Function>\n<Cmd>3017</Cmd>\n" +
            "<Status>0</Status>\n<Value>31237341184</Value>\n</Function>"
        assertEquals(31237341184L, valueOf(xml))
        assertNull(valueOf("<Function><Cmd>3016</Cmd><Status>1</Status></Function>"))
    }

    @Test
    fun pushes() {
        val xml = "<?xml version=\"1.0\" ?><Function><Cmd>9019</Cmd><Status>400</Status>" +
            "<Cmd>9020</Cmd><Status>1</Status></Function>"
        assertEquals(mapOf("9019" to 400, "9020" to 1), cmdStatuses(xml))
        assertEquals(emptyMap<String, Int>(), cmdStatuses("<Cmd>9019</Cmd>"))
    }

    @Test
    fun battery() {
        assertEquals(55 to null, batteryOf(55))
        assertEquals(100 to null, batteryOf(400))
        assertEquals(null to true, batteryOf(101))
        assertEquals(null to true, batteryOf(206))
        assertEquals(null to null, batteryOf(203))
        assertEquals(null to null, batteryOf(401))
        assertNull(batteryOf(-1))
    }
}
