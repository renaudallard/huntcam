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

import it.allard.huntcam.camera.CardState
import it.allard.huntcam.camera.SpareBattery
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class TrailCamTest {

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // What a WT09 advertises, with a made-up address 02:11:22:33:44:55.
    private val wt09 = hex("021122334455015e021122334455015e")

    @Test
    fun productIdFromAdvertisement() {
        assertEquals(350, TrailCam.productId(wt09))
        assertNull(TrailCam.productId(hex("02112233445501")))
        assertNull(TrailCam.productId(null))
    }

    @Test
    fun onlyWifiCamerasWithTheService() {
        val services = listOf(TrailCam.SERVICE, TrailCam.SERVICE)
        assertTrue(TrailCam.matches(services, wt09))
        assertFalse(TrailCam.matches(null, wt09))
        assertFalse(TrailCam.matches(listOf(UUID.fromString("0000feff-0000-1000-8000-00805f9b34fb")), wt09))
        // 0x1000 and up are cellular.
        assertFalse(TrailCam.matches(services, hex("0211223344551000")))
        assertTrue(TrailCam.matches(services, hex("0211223344550fff")))
    }

    private fun frame(id: Int, body: String): ByteArray {
        val b = body.toByteArray()
        val n = b.size
        return byteArrayOf(0x13, 0x57, id.toByte(), (id shr 8).toByte(), n.toByte(), (n shr 8).toByte(), 0, 0) + b
    }

    @Test
    fun wakeFrameIsTheAppsBytes() {
        assertEquals(20, TrailCam.WAKE.size)
        assertEquals(listOf<Byte>(0x13, 0x57, 1, 0, 0, 0, 0, 0), TrailCam.WAKE.take(8))
        assertTrue(TrailCam.WAKE.drop(8).all { it == 0.toByte() })
    }

    @Test
    fun framesAcrossNotifications() {
        val f = BleFrames()
        val reply = frame(1, """{"ret":0,"ssid":"TC100_4455","bssid":"02:11:22:33:44:56","pwd":"12345678"}""")
        // Garbage first, then the reply cut in 20 byte notifications.
        val stream = byteArrayOf(0x01, 0x13, 0x02) + reply
        val got = stream.toList().chunked(20).flatMap { f.feed(it.toByteArray()) }
        assertEquals(1, got.size)
        assertEquals(1, got[0].first)
        assertEquals(
            WakeReply.Wifi("TC100_4455", "02:11:22:33:44:56", "12345678"),
            wakeReply(got[0].second),
        )
    }

    @Test
    fun oversizedLengthResyncs() {
        val f = BleFrames()
        val bogus = byteArrayOf(0x13, 0x57, 1, 0, 0x01, 0x02, 0, 0)
        val got = f.feed(bogus + frame(7, "{}"))
        assertEquals(listOf(7), got.map { it.first })
    }

    @Test
    fun refusals() {
        assertEquals(WakeReply.Refused("camera battery too low"), wakeReply("""{"ret":-1}""".toByteArray()))
        assertEquals(WakeReply.Refused("camera Wi-Fi did not start"), wakeReply("""{"ret":-2}""".toByteArray()))
        assertEquals(WakeReply.Refused("camera is switched off"), wakeReply("""{"ret":-4}""".toByteArray()))
        assertEquals(WakeReply.Refused("camera error 7"), wakeReply("""{"ret":7}""".toByteArray()))
        assertEquals(WakeReply.Refused("camera sent no Wi-Fi details"), wakeReply("""{"ret":0,"ssid":"x"}""".toByteArray()))
        assertEquals(WakeReply.Refused("unreadable camera answer"), wakeReply("nope".toByteArray()))
    }

    @Test
    fun flagsAsBooleanOrNumber() {
        val o = org.json.JSONObject("""{"a":true,"b":false,"c":1,"d":0,"e":2,"f":"true"}""")
        assertTrue(jsonFlag(o, "a"))
        assertFalse(jsonFlag(o, "b"))
        assertTrue(jsonFlag(o, "c"))
        assertFalse(jsonFlag(o, "d"))
        assertFalse(jsonFlag(o, "e"))
        assertFalse(jsonFlag(o, "f"))
        assertFalse(jsonFlag(o, "missing"))
    }

    @Test
    fun pagingLikeTrailCamGo() {
        fun j(s: String) = org.json.JSONObject(s)
        // WT09: neither field, so a full page asks for the next one.
        assertTrue(morePages(j("{}"), 0, 30, 30))
        assertFalse(morePages(j("{}"), 3, 30, 12))
        assertFalse(morePages(j("""{"hasMore":1}"""), 0, 30, 0))
        // hasMore wins over everything else.
        assertTrue(morePages(j("""{"hasMore":1,"totalCount":5}"""), 0, 30, 5))
        assertFalse(morePages(j("""{"hasMore":false}"""), 0, 30, 30))
        // Then totalCount.
        assertTrue(morePages(j("""{"totalCount":61}"""), 1, 30, 30))
        assertFalse(morePages(j("""{"totalCount":60}"""), 1, 30, 30))
        assertFalse(morePages(j("""{"hasMore":null,"totalCount":null}"""), 0, 30, 29))
    }

    @Test
    fun statusFromDeviceInfo() {
        // Battery, charging and temperature as a WT09 sent them; its SD
        // values were cut from the log, these are made up.
        val wt09 = org.json.JSONObject(
            """{"batPercent":100,"emergencyBatPercent":200,"isCharging":false,"isSolarCharging":false,""" +
                """"temperature":2,"sdTotalMB":30436,"sdFreeMB":29870,"batType":3,"curBatType":2}""",
        )
        val s = deviceStatus(wt09)
        assertEquals(100, s.batteryPercent)
        assertEquals(false, s.charging)
        assertEquals(2, s.temperatureC)
        assertEquals(29870L * 1024 * 1024, s.sdFreeBytes)
        assertEquals(30436L * 1024 * 1024, s.sdTotalBytes)
        val odd = deviceStatus(org.json.JSONObject("""{"batPercent":200,"isSolarCharging":1}"""))
        assertNull(odd.batteryPercent)
        assertEquals(true, odd.charging)
        assertNull(odd.sdTotalBytes)
        assertNull(deviceStatus(org.json.JSONObject("{}")).charging)
        assertEquals(CardState.OK, s.card)
        // A WT09 has room for a spare battery, empty, and runs on the main one.
        assertEquals(SpareBattery(null, false), s.spare)
        assertEquals(CardState.MISSING, deviceStatus(org.json.JSONObject("""{"sdFreeMB":-1,"sdTotalMB":-1}""")).card)
        assertEquals(CardState.ERROR, deviceStatus(org.json.JSONObject("""{"sdFreeMB":0,"sdTotalMB":0,"sdCardFormatErr":1}""")).card)
    }

    @Test
    fun mediaPageReply() {
        val p = parseMediaPage(
            JSONObject(
                """{"getMediaListRet":0,"mediaFiles":[
                {"fileType":0,"mediaDirNum":100,"mediaNum":7,"mediaTime":1767225600},
                {"fileType":1,"mediaDirNum":100,"mediaNum":6,"mediaTime":0,"durationMs":9600},
                {"fileType":9,"mediaDirNum":100,"mediaNum":5}]}""",
            ),
            0, 3,
        )
        assertEquals(listOf("0/100/7", "1/100/6", "9/100/5"), p.entries.map { it.first })
        assertEquals(listOf("100_0007.JPG", "100_0006.MP4", null), p.entries.map { it.second?.name })
        assertEquals("0/100/7@1767225600", p.entries[0].second?.key)
        assertEquals(10, p.entries[1].second?.seconds)
        assertTrue(p.more)
        assertTrue(p.sure)
    }

    @Test
    fun mediaPageWithoutAList() {
        assertTrue(parseMediaPage(JSONObject("{}"), 0, 30).sure)
        val later = parseMediaPage(JSONObject("{}"), 2, 30)
        assertFalse(later.more)
        assertFalse(later.sure)
        assertThrows(IOException::class.java) { parseMediaPage(JSONObject("""{"getMediaListRet":-1}"""), 0, 30) }
    }
}
