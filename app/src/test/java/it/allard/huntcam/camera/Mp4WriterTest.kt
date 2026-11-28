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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4WriterTest {

    private fun b(vararg v: Int) = v.map { it.toByte() }.toByteArray()

    // H.264 keyframe: SPS (7), PPS (8), IDR slice (5), mixing start code lengths.
    private val sps = b(0x67, 0x42, 0x00, 0x1f)
    private val pps = b(0x68, 0xce, 0x38, 0x80)
    private val idr = b(0x65, 0x88, 0x84, 0x00, 0x21)
    private val key = b(0, 0, 0, 1) + sps + b(0, 0, 1) + pps + b(0, 0, 0, 1) + idr

    @Test
    fun splitsNalUnits() {
        val n = nalUnits(key, key.size)
        assertEquals(3, n.size)
        assertArrayEquals(sps, n[0])
        assertArrayEquals(pps, n[1])
        // Its last byte is a zero that belongs to the slice, not a start code.
        assertArrayEquals(idr, n[2])
        assertEquals(0, nalUnits(b(1, 2, 3), 3).size)
        // Only the first len bytes count.
        assertEquals(2, nalUnits(key, 4 + sps.size + 3 + pps.size).size)
    }

    @Test
    fun h264Config() {
        val n = nalUnits(key, key.size)
        assertTrue(isParameterSet(n[0], false))
        assertTrue(isParameterSet(n[1], false))
        assertFalse(isParameterSet(n[2], false))
        val csd = codecConfig(n, false)!!
        assertArrayEquals(b(0, 0, 0, 1) + sps, csd[0])
        assertArrayEquals(b(0, 0, 0, 1) + pps, csd[1])
        assertNull(codecConfig(listOf(idr), false))
        assertArrayEquals(b(0, 0, 0, 1) + idr, annexB(listOf(idr)))
    }

    @Test
    fun h265Config() {
        val vps = b(0x40, 0x01, 0x0c)
        val hsps = b(0x42, 0x01, 0x01)
        val hpps = b(0x44, 0x01, 0xc1)
        val slice = b(0x26, 0x01, 0xaf)
        val n = listOf(vps, hsps, hpps, slice)
        assertTrue(isParameterSet(vps, true))
        assertFalse(isParameterSet(slice, true))
        val csd = codecConfig(n, true)!!
        assertEquals(1, csd.size)
        assertArrayEquals(annexB(listOf(vps, hsps, hpps)), csd[0])
        assertNull(codecConfig(listOf(vps, hsps, slice), true))
    }

    /** One ADTS frame: AAC LC, 16 kHz, mono, no CRC, around [payload]. */
    private fun adts(payload: ByteArray): ByteArray {
        val len = 7 + payload.size
        val header = b(
            0xFF, 0xF1, (1 shl 6) or (8 shl 2), (1 shl 6) or ((len shr 11) and 3),
            (len shr 3) and 0xFF, ((len and 7) shl 5) or 0x1F, 0xFC,
        )
        return header + payload
    }

    @Test
    fun adtsLikeTheWt09() {
        val two = adts(b(1, 2, 3)) + adts(b(4, 5))
        val f = adtsFrames(two, two.size)
        assertEquals(2, f.size)
        assertArrayEquals(b(1, 2, 3), f[0].payload)
        assertArrayEquals(b(4, 5), f[1].payload)
        assertEquals(16000, f[0].sampleRate)
        assertEquals(1, f[0].channels)
        // TrailCam Go configures its decoder with exactly these two bytes.
        assertArrayEquals(b(0x14, 0x08), f[0].audioSpecificConfig())
    }

    @Test
    fun adtsDamaged() {
        val one = adts(b(1, 2, 3))
        assertEquals(0, adtsFrames(one, one.size - 1).size)
        assertEquals(0, adtsFrames(b(0, 1, 2, 3, 4, 5, 6, 7), 8).size)
        val tail = one + b(0xFF)
        assertEquals(1, adtsFrames(tail, tail.size).size)
    }
}
