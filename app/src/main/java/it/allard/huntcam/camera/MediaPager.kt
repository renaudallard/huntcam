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

import java.time.ZoneOffset

/** Newest first, files without a time last: the order the gallery shows. */
internal fun newestFirst(files: Collection<MediaFile>): List<MediaFile> =
    files.sortedByDescending { it.time?.toEpochSecond(ZoneOffset.UTC) ?: Long.MIN_VALUE }

/**
 * One page of a camera's listing: file ids in the camera's order, each with
 * its file, or null for one HuntCam cannot show. [more] when another page
 * follows; not [sure] when the reply leaves that in doubt.
 */
class MediaPage(val entries: List<Pair<String, MediaFile?>>, val more: Boolean, val sure: Boolean = true)

/** How far the gallery's list got. */
data class Listing(
    /** There are pages left to load. */
    val more: Boolean = false,
    val loading: Boolean = false,
    /** The last page asked for did not come; what is loaded stays. */
    val failed: Boolean = false,
    /** The gallery may show only some of the card's files. */
    val partial: Boolean = false,
    /** Every file on the card is in the list. */
    val complete: Boolean = false,
)

/** Formatting erases the whole card: only for a choice of everything on it, all of it listed. */
internal fun mayOfferFormat(chosen: Int, listed: Int, listing: Listing): Boolean =
    listing.complete && !listing.more && chosen > 0 && chosen == listed

/**
 * Lists a card page by page, newest first, where pages are counted from the
 * newest file and so shift when files come or go in between:
 *
 * - new files push known ones onto the next page: they are told by their
 *   id, and the new ones are fetched from the front before the end is called;
 * - deleted files pull unseen ones onto a page already read: after a delete
 *   the next page must hold a file already known, or the one before it is
 *   read, until the two meet.
 *
 * Not thread safe: the caller runs one thing at a time.
 */
class MediaPager(private val pageSize: Int, private val fetch: suspend (page: Int) -> MediaPage) {
    private val known = LinkedHashMap<String, MediaFile?>()

    // Where on the card the next unseen file should be.
    private var pos = 0

    // Files may have gone since the last page.
    private var shifted = false

    // The page to read for files newer than the first page, once at the end.
    private var front = -1

    private var lastPage = -1
    private var lastIds = emptyList<String>()
    private var repeats = 0
    private var trusted = true

    var more = true
        private set

    /** The whole card was read, and nothing on it is left out of [files]. */
    val complete: Boolean get() = !more && trusted && known.values.none { it == null }

    val files: List<MediaFile> get() = newestFirst(known.values.filterNotNull())

    /** Ask the camera for one page. May add nothing while [more] stays true. When it throws, calling again retries. */
    suspend fun step() {
        if (!more) return
        if (front >= 0) return stepFront()
        val overlap = known.isNotEmpty() && (shifted || pos % pageSize != 0)
        val page = if (overlap) (pos - 1).coerceAtLeast(0) / pageSize else pos / pageSize
        val r = fetch(page)
        val ids = r.entries.map { it.first }

        repeats = if (page != lastPage && ids.isNotEmpty() && ids == lastIds) repeats + 1 else 0
        lastPage = page
        lastIds = ids
        // Once may be as many new files as a page holds; twice, the camera ignores the page number.
        if (repeats >= 2) {
            trusted = false
            more = false
            return
        }

        if (overlap && ids.none { it in known }) {
            if (page > 0) {
                // A gap: unseen files moved up. Meet the known ones further up.
                pos = page * pageSize
                shifted = true
                return
            }
            // Nothing known is left at the front: another card, or a wiped one.
            known.clear()
        }
        known.putAll(r.entries)
        shifted = false
        pos = (page + 1) * pageSize
        if (!r.sure) trusted = false
        if (!r.more) {
            if (page == 0) more = false else front = 0
        }
    }

    private suspend fun stepFront() {
        val r = fetch(front)
        val met = r.entries.any { it.first in known }
        known.putAll(r.entries)
        if (met || !r.more) more = false else front++
    }

    /** A delete is about to be sent: whatever comes of it, pages may shift. */
    fun deleting() {
        shifted = true
    }

    /** The camera deleted the file [id]. */
    fun deleted(id: String) {
        if (id !in known) return
        known.remove(id)
        shifted = true
        pos = if (known.isEmpty()) 0 else (pos - 1).coerceAtLeast(0)
    }
}
