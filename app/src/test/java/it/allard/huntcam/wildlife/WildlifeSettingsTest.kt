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

import it.allard.huntcam.R
import it.allard.huntcam.camera.Label
import it.allard.huntcam.camera.Setting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/* The 3031 and 3014 replies of a WT03S (project RD7010PRO_01, chip 565). */
class WildlifeSettingsTest {

    private fun text(name: String) = javaClass.getResource("/$name")!!.readText()

    private val values = cmdStatuses(text("wt03s-3014.xml"))
    private val menus = settingsMenus(text("wt03s-3031.xml"))
    private val settings = wildlifeSettings("RD7010PRO_01", "565", values, menus)

    @Test
    fun theDefaultList() {
        assertEquals(
            listOf(
                "9001", "1002", "9007", "2002", "9008", "2007", "9002", "9003", "9005", "9012", "9004", "9006",
                "9013", "9014", "9015", "9016", "9009", "2008", "9010", "9017", "3010", "3011",
            ),
            settings.map { it.key },
        )
    }

    @Test
    fun sizesAndNameComeFromTheMenu() {
        val image = settings.first { it.key == "1002" } as Setting.Choice
        assertEquals(19, image.options.size)
        assertEquals(Label.Raw("112M"), image.options.first().label)
        val video = settings.first { it.key == "2002" } as Setting.Choice
        assertEquals(Label.Raw("4K P30"), video.options.first { it.value == video.value }.label)
        assertEquals("WT03", (settings.first { it.key == SET_NAME } as Setting.Text).value)
    }

    @Test
    fun chip565Labels() {
        assertEquals(Label.Res(R.string.set_trigger_mode), settings.first { it.key == "9012" }.label)
        assertEquals(Label.Res(R.string.set_mode), wildlifeSettings("RD7010PRO_01", "675", values, menus).first().label)
    }

    @Test
    fun rowsThatDoNotApplyAreGreyed() {
        // Motion detection: no time lapse interval; work hours off: no periods.
        assertFalse(settings.first { it.key == "9004" }.enabled)
        assertFalse(settings.first { it.key == "9013" }.enabled)
        assertTrue(settings.first { it.key == "9002" }.enabled)
        val timelapse = wildlifeSettings("RD7010PRO_01", "565", values + ("9012" to 1), menus)
        assertTrue(timelapse.first { it.key == "9004" }.enabled)
        assertFalse(timelapse.first { it.key == "9002" }.enabled)
    }

    @Test
    fun unreportedCommandsAreLeftOut() {
        assertEquals(listOf("9001"), wildlifeSettings("", "675", mapOf("9001" to 0), emptyMap()).map { it.key })
        assertEquals("NH01", settingsProfile("D20"))
        assertEquals("RD7000", settingsProfile("RD7000_V01"))
    }
}
