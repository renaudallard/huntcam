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

import it.allard.huntcam.camera.Setting
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* The 512 reply of a WT09, as it came over the link. */
class TrailCamSettingsTest {

    private val wt09 = JSONObject(javaClass.getResource("/trailcam/wt09-512.json")!!.readText())
    private val settings = trailCamSettings(wt09)

    private fun choice(key: String) = settings.first { it.key == key } as Setting.Choice

    @Test
    fun whatTheWt09Offers() {
        assertEquals(
            listOf(
                "workMode", "shootMode", "pirSens", "pirCoolingTime", "sidePirOnOff", "timelapseInterval",
                "picResolution", "continuousShootCnt", "videoResolution", "recordDuration", "recordAudio",
                "workTimeOnOff", TC_WORK_START, TC_WORK_END, "dateFormat", "timeFormat", TC_SYNC, "recordMode",
                "languageCode", "micVol", "spkVol", "infraRedLum", "osdInfoEnable", "WiFiLedEnable",
                TC_UNLOCK, TC_APP_PASSWORD, TC_FORMAT, TC_RESET,
            ),
            settings.map { it.key },
        )
    }

    @Test
    fun security() {
        val lock = settings.first { it.key == TC_UNLOCK } as Setting.Secret
        assertFalse(lock.on)
        assertFalse((settings.first { it.key == TC_APP_PASSWORD } as Setting.Secret).on)
        assertTrue((trailCamSettings(wt09, passwordSet = true).first { it.key == TC_APP_PASSWORD } as Setting.Secret).on)
        val code = trailCamChange(TC_UNLOCK, "1209")!!
        assertEquals(1, code.getInt("securityCodeOnOff"))
        assertEquals(listOf(1, 2, 0, 9), (0..3).map { code.getInt("secureCode$it") })
        val off = trailCamChange(TC_UNLOCK, "")!!
        assertEquals(0, off.getInt("securityCodeOnOff"))
        assertEquals(1, off.length())
        assertNull(trailCamChange(TC_UNLOCK, "12a9"))
        assertNull(trailCamChange(TC_UNLOCK, "123"))
        assertEquals("a", trailCamChange(TC_UNLOCK_CHARS, "a1b2")!!.getString("charsecureCode0"))
    }

    @Test
    fun listsFollowTheCapabilities() {
        // No 12 MP (code 14) on a WT09, up to 64 MP.
        assertEquals(
            listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "13", "10", "11"),
            choice("picResolution").options.map { it.value },
        )
        assertEquals(listOf("1", "2", "4", "5"), choice("videoResolution").options.map { it.value })
        assertEquals("5", choice("videoResolution").value)
        // FuKe cameras record up to 5 minutes.
        assertEquals("300", choice("recordDuration").options.last().value)
        assertEquals(listOf("en", "de", "fr", "es", "du", "it", "pl", "cn", "jp", "ru"), choice("languageCode").options.map { it.value })
        // No automatic infrared without supportAutoInfraRed.
        assertEquals(listOf("1", "2", "3"), choice("infraRedLum").options.map { it.value })
    }

    @Test
    fun currentValues() {
        assertEquals("1", choice("recordMode").value)
        assertEquals("1", choice("osdInfoEnable").value)
        assertEquals(70, (settings.first { it.key == "micVol" } as Setting.Number).value)
        assertEquals(23 * 60 + 59, (settings.first { it.key == TC_WORK_END } as Setting.Time).value)
    }

    @Test
    fun rowsFollowTheMode() {
        assertTrue(choice("pirSens").enabled)
        assertFalse(settings.first { it.key == "timelapseInterval" }.enabled)
        val timelapse = trailCamSettings(JSONObject(wt09.toString()).put("workMode", 2))
        assertFalse(timelapse.first { it.key == "pirSens" }.enabled)
        assertTrue(timelapse.first { it.key == "timelapseInterval" }.enabled)
        assertFalse(timelapse.first { it.key == "picResolution" }.enabled)
    }

    @Test
    fun changesCarryOneField() {
        assertEquals("""{"pirSens":1}""", trailCamChange("pirSens", "1").toString())
        val start = trailCamChange(TC_WORK_START, "${7 * 60 + 30}")!!
        assertEquals(7, start.getInt("workTimeStartHour"))
        assertEquals(30, start.getInt("workTimeStartMin"))
        assertEquals(2, start.length())
        assertEquals("fr", trailCamChange("languageCode", "fr")!!.getString("languageCode"))
        assertNull(trailCamChange("languageCode", "fr\""))
        assertNull(trailCamChange("pirSens", "high"))
    }
}
