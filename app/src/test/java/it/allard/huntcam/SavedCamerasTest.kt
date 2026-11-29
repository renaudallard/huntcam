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

package it.allard.huntcam

import it.allard.huntcam.camera.Brand
import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.SpareBattery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedCamerasTest {

    @Test
    fun roundTrip() {
        val cams = listOf(
            SavedCamera(
                "F4:C1:56:14:66:E4", "TC100_66E4", Brand.TRAILCAM, "E330WHB", "WOLFANG WT09 V2.1.0.2-D", 1795893038000,
                CameraStatus(100, false, 29870L shl 20, 30436L shl 20, 2, spare = SpareBattery(40, true)),
            ),
            SavedCamera("12:34:24:0A:A2:8F", "HTC-240AA28F", Brand.WILDLIFE, status = CameraStatus(sdFreeBytes = 31237341184)),
            SavedCamera("00:11:22:33:44:55", "new", Brand.WILDLIFE, alias = "Garden"),
        )
        assertEquals(cams, fromJson(toJson(cams)))
        assertEquals("Garden", cams[2].title)
        // As the camera screen and the Wildlife app show it.
        assertEquals("240AA28F", cams[1].title)
        assertEquals("TC100_66E4", cams[0].title)
    }

    @Test
    fun skipsUnknownBrands() {
        val json = """[{"address":"A","name":"x","brand":"SOMEDAY"},{"address":"B","name":"y","brand":"WILDLIFE"}]"""
        val cams = fromJson(json)
        assertEquals(listOf("B"), cams.map { it.address })
        assertNull(cams[0].status)
    }
}
