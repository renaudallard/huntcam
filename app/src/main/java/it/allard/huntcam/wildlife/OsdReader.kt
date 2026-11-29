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

import java.util.Base64
import kotlin.math.abs

/**
 * Reads the temperature a Wildlife camera prints at the bottom of its
 * live picture, as in `2026/11/29 14:34:27  17℃  62℉  WT03`: the camera
 * reports it nowhere else. The text is found as the longest run of bright
 * rows, cut into glyphs at dark columns, and each glyph matched against
 * [OSD_GLYPHS]. A reading counts only when the Celsius and Fahrenheit
 * values agree.
 */
internal object OsdReader {
    private const val N = 16
    private const val BRIGHT = 120
    private const val MIN_LINE = 8

    // Learnt glyphs come within 12 of their template and stay 30 from others.
    private const val REJECT = 20f

    private val glyphs: Map<Char, FloatArray> = OSD_GLYPHS.mapValues { (_, b64) ->
        val b = Base64.getDecoder().decode(b64)
        FloatArray(N * N) { (b[it].toInt() and 0xFF) / 255f }
    }

    private class Glyph(val ch: Char, val left: Int, val right: Int)

    /** The temperature in °C, or null when the text cannot be read. [argb] holds the bottom of a frame. */
    fun temperature(argb: IntArray, width: Int, height: Int): Int? {
        val lum = IntArray(argb.size) { luminance(argb[it]) }
        val (top, bot) = textRows(lum, width, height) ?: return null
        val line = bot - top
        if (line < MIN_LINE) return null
        val cols = BooleanArray(width) { x -> (top until bot).any { y -> lum[y * width + x] >= BRIGHT } }
        val read = pieces(cols).flatMap { split(it, lum, width, top, bot) }.map { (a, b) ->
            Glyph(classify(feature(lum, width, a, b, top, bot)), a, b)
        }
        val c = number(read, read.indexOfFirst { it.ch == 'c' }, line) ?: return null
        val f = read.indexOfFirst { it.ch == 'F' }
        val fahrenheit = if (f > 0 && read[f - 1].ch == 'o') number(read, f - 1, line) else null
        if (fahrenheit == null || abs(fahrenheit - (c * 9 / 5.0 + 32)) > 1) return null
        return c
    }

    private fun luminance(p: Int): Int =
        (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000

    /** The longest run of rows holding more than 2 bright pixels. */
    private fun textRows(lum: IntArray, width: Int, height: Int): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var start = -1
        for (y in 0..height) {
            val text = y < height && (0 until width).count { lum[y * width + it] >= BRIGHT } > 2
            if (text && start < 0) {
                start = y
            } else if (!text && start >= 0) {
                if (best == null || y - start > best.second - best.first) best = start to y
                start = -1
            }
        }
        return best
    }

    /** Runs of bright columns; runs 1 pixel apart are one glyph broken by anti-aliasing. */
    private fun pieces(cols: BooleanArray): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var start = -1
        for (x in 0..cols.size) {
            val on = x < cols.size && cols[x]
            if (on && start < 0) {
                start = x
            } else if (!on && start >= 0) {
                val last = out.lastOrNull()
                if (last != null && start - last.second <= 1) out[out.size - 1] = last.first to x else out += start to x
                start = -1
            }
        }
        return out
    }

    /** A degree sign can touch the digit before it: cut where the lower part ends. */
    private fun split(p: Pair<Int, Int>, lum: IntArray, width: Int, top: Int, bot: Int): List<Pair<Int, Int>> {
        val (a, b) = p
        val line = bot - top
        if (b - a <= 0.8 * line) return listOf(p)
        val low = top + (line * 0.45).toInt()
        for (x in a + (0.4 * line).toInt() until b - 2) {
            if ((low until bot).none { y -> lum[y * width + x] >= BRIGHT }) return listOf(a to x, x to b)
        }
        return listOf(p)
    }

    /** The glyph scaled by the line height into the N x N cell, centred, each cell a box average. */
    private fun feature(lum: IntArray, width: Int, a: Int, b: Int, top: Int, bot: Int): FloatArray {
        val h = bot - top
        val w = b - a
        val tw = ((w * N + h / 2) / h).coerceIn(1, N)
        val left = (N - tw) / 2
        val out = FloatArray(N * N)
        for (j in 0 until N) {
            val y0 = top + j * h / N
            val y1 = maxOf(y0 + 1, top + (j + 1) * h / N)
            for (i in 0 until tw) {
                val x0 = a + i * w / tw
                val x1 = maxOf(x0 + 1, a + (i + 1) * w / tw)
                var total = 0
                for (y in y0 until y1) for (x in x0 until x1) total += lum[y * width + x]
                val v = total.toFloat() / ((y1 - y0) * (x1 - x0))
                out[j * N + left + i] = ((v - 40) / 140).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun classify(f: FloatArray): Char {
        var best = '?'
        var bestDist = REJECT
        for ((ch, t) in glyphs) {
            var d = 0f
            for (i in f.indices) d += abs(f[i] - t[i])
            if (d < bestDist) {
                bestDist = d
                best = ch
            }
        }
        return best
    }

    /** The number written just before glyph [end], digits close together, maybe a minus first. */
    private fun number(read: List<Glyph>, end: Int, line: Int): Int? {
        if (end <= 0) return null
        var i = end
        while (i > 0 && read[i - 1].ch.isDigit() && read[i].left - read[i - 1].right < line / 2) i--
        if (i == end) return null
        val digits = read.subList(i, end).joinToString("") { it.ch.toString() }
        val negative = i > 0 && read[i - 1].ch == '-' && read[i].left - read[i - 1].right < line / 2
        val v = digits.toIntOrNull() ?: return null
        return if (negative) -v else v
    }
}
