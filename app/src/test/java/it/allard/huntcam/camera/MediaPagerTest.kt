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

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime

class MediaPagerTest {

    private fun file(n: Int) = MediaFile("$n", "$n.JPG", MediaKind.PHOTO, "", LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(n.toLong()))

    /** A card of files numbered by age, listed newest first, as a TC100 does: no word on what follows. */
    private inner class Card(count: Int) {
        val files = (count downTo 1).toMutableList()
        val asked = mutableListOf<Int>()
        var fail = false
        val pager = MediaPager(SIZE, ::page)

        fun page(p: Int): MediaPage {
            asked += p
            if (fail) throw IOException("no answer")
            val l = files.drop(p * SIZE).take(SIZE)
            return MediaPage(l.map { "$it" to file(it) }, more = l.size == SIZE)
        }

        fun add(n: Int) = repeat(n) { files.add(0, files.first() + 1) }

        fun delete(vararg n: Int) = n.forEach {
            pager.deleting()
            files.remove(it)
            pager.deleted("$it")
        }

        fun step(times: Int = 1) = runBlocking { repeat(times) { pager.step() } }

        fun finish() = runBlocking {
            var steps = 0
            while (pager.more) {
                pager.step()
                assertTrue("never ends", ++steps < 200)
            }
        }

        fun ids() = pager.files.map { it.id.toInt() }
    }

    @Test
    fun onePageAStep() {
        val c = Card(70)
        c.step()
        assertEquals(listOf(0), c.asked)
        assertEquals((70 downTo 41).toList(), c.ids())
        assertTrue(c.pager.more)
        assertFalse(c.pager.complete)
        c.step()
        assertEquals((70 downTo 11).toList(), c.ids())
        c.finish()
        assertEquals(c.files, c.ids())
        assertTrue(c.pager.complete)
        // The front once more at the end, for files shot meanwhile.
        assertEquals(listOf(0, 1, 2, 0), c.asked)
    }

    @Test
    fun shortAndEmptyCards() {
        for (n in listOf(0, 1, 29)) {
            val c = Card(n)
            c.step()
            assertFalse(c.pager.more)
            assertTrue(c.pager.complete)
            assertEquals(n, c.ids().size)
        }
    }

    @Test
    fun fullLastPageNeedsTheEmptyOneAfterIt() {
        val c = Card(60)
        c.step(2)
        assertEquals(60, c.ids().size)
        assertFalse(c.pager.complete)
        c.finish()
        assertTrue(c.pager.complete)
        assertEquals(60, c.ids().size)
    }

    @Test
    fun filesAddedMeanwhileNeitherRepeatNorGoMissing() {
        for (n in listOf(1, 29, 30, 31, 60, 75)) {
            val c = Card(200)
            c.step(2)
            c.add(n)
            c.finish()
            assertEquals("$n added", c.files, c.ids())
            assertTrue("$n added", c.pager.complete)
        }
    }

    @Test
    fun notCompleteBeforeNewFilesAreFetched() {
        val c = Card(50)
        c.step()
        c.add(5)
        c.step()
        // The last page was read, files 51 to 55 were not.
        assertEquals(50, c.ids().size)
        assertTrue(c.pager.more)
        assertFalse(c.pager.complete)
        c.step()
        assertEquals(c.files, c.ids())
        assertTrue(c.pager.complete)
    }

    @Test
    fun deletesLeaveNoGap() {
        for (n in listOf(1, 10, 29, 30, 31, 59, 60)) {
            val c = Card(200)
            c.step(2)
            c.delete(*(200 downTo 201 - n).toList().toIntArray())
            c.finish()
            assertEquals("$n deleted", c.files, c.ids())
            assertTrue("$n deleted", c.pager.complete)
        }
    }

    @Test
    fun deleteAndNewFilesTogether() {
        val c = Card(200)
        c.step(3)
        c.add(40)
        c.delete(*(200 downTo 160).toList().toIntArray())
        c.step()
        c.add(3)
        c.finish()
        assertEquals(c.files, c.ids())
    }

    @Test
    fun deleteWhoseAnswerWasLost() {
        val c = Card(200)
        c.step(2)
        // The camera deleted 40 files, and HuntCam was told of none.
        c.pager.deleting()
        c.files.removeAll((161..200).toList())
        c.finish()
        assertTrue(c.ids().containsAll(c.files))
    }

    @Test
    fun deleteOnceComplete() {
        val c = Card(40)
        c.finish()
        c.delete(40, 1)
        assertEquals((39 downTo 2).toList(), c.ids())
        assertTrue(c.pager.complete)
    }

    @Test
    fun failedPageKeepsTheListAndIsAskedAgain() {
        val c = Card(100)
        c.step(2)
        c.fail = true
        assertThrows(IOException::class.java) { c.step() }
        assertEquals((100 downTo 41).toList(), c.ids())
        assertTrue(c.pager.more)
        assertFalse(c.pager.complete)
        c.fail = false
        c.step()
        assertEquals(listOf(0, 1, 2, 2), c.asked)
        c.finish()
        assertEquals(c.files, c.ids())
    }

    @Test
    fun failureAtTheLastCheckIsNotComplete() {
        val c = Card(40)
        c.step(2)
        c.fail = true
        assertThrows(IOException::class.java) { c.step() }
        assertFalse(c.pager.complete)
        c.fail = false
        c.finish()
        assertTrue(c.pager.complete)
    }

    @Test
    fun cameraIgnoringThePageNumberEndsButIsNotComplete() = runBlocking {
        val page = (30 downTo 1).map { "$it" to file(it) }
        val p = MediaPager(SIZE) { MediaPage(page, more = true) }
        repeat(5) { p.step() }
        assertFalse(p.more)
        assertFalse(p.complete)
        assertEquals(30, p.files.size)
    }

    @Test
    fun doubtfulEndOrUnknownFileIsNotComplete() = runBlocking {
        val unsure = MediaPager(SIZE) { MediaPage(listOf("1" to file(1)), more = false, sure = false) }
        unsure.step()
        assertFalse(unsure.more)
        assertFalse(unsure.complete)
        val unknown = MediaPager(SIZE) { MediaPage(listOf("1" to file(1), "9/1/1" to null), more = false) }
        unknown.step()
        assertFalse(unknown.more)
        assertFalse(unknown.complete)
        assertEquals(1, unknown.files.size)
    }

    @Test
    fun formatOnlyForAWholeCard() {
        val done = Listing(complete = true)
        assertTrue(mayOfferFormat(30, 30, done))
        assertFalse(mayOfferFormat(29, 30, done))
        assertFalse(mayOfferFormat(0, 0, done))
        // All that is loaded is chosen, but the card has or may have more.
        assertFalse(mayOfferFormat(30, 30, Listing(more = true, partial = true)))
        assertFalse(mayOfferFormat(30, 30, Listing(more = true, loading = true, partial = true)))
        assertFalse(mayOfferFormat(30, 30, Listing(more = true, failed = true, partial = true)))
        assertFalse(mayOfferFormat(30, 30, Listing(partial = true)))
        assertFalse(mayOfferFormat(30, 30, Listing()))
    }

    @Test
    fun formatAsACardLoads() {
        val c = Card(65)
        while (c.pager.more) {
            val n = c.ids().size
            assertFalse(mayOfferFormat(n, n, Listing(more = c.pager.more, complete = c.pager.complete)))
            c.step()
        }
        assertTrue(mayOfferFormat(65, 65, Listing(complete = c.pager.complete)))
    }

    private companion object {
        const val SIZE = 30
    }
}
