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

import it.allard.huntcam.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** The camera's HTTP server: commands, directory listings and files. */
internal class WildlifeHttp(@Volatile var host: String) {

    /** Run `?custom=1&cmd=[cmd]`, with the optional `par` and `str` arguments. */
    suspend fun command(cmd: String, par: String? = null, str: String? = null, timeoutMs: Int = TIMEOUT_MS): String {
        val q = StringBuilder("/?custom=1&cmd=").append(cmd)
        if (par != null) q.append("&par=").append(par)
        if (str != null) q.append("&str=").append(str)
        val reply = String(fetch(q.toString(), timeoutMs = timeoutMs), Charsets.UTF_8)
        AppLog.i(TAG, "cmd $cmd -> ${reply.replace(Regex("\\s+"), " ").take(400)}")
        return reply
    }

    /** True when the camera answered [cmd] with status 0. */
    suspend fun ok(cmd: String, par: String? = null, str: String? = null, timeoutMs: Int = TIMEOUT_MS): Boolean =
        statusOf(command(cmd, par, str, timeoutMs), cmd) == 0

    /** The whole file, or only its first [limit] bytes when [limit] is positive. */
    suspend fun fetch(path: String, limit: Int = 0, timeoutMs: Int = TIMEOUT_MS): ByteArray {
        val buf = ByteArrayOutputStream()
        stream(path, buf, limit, timeoutMs = timeoutMs)
        return buf.toByteArray()
    }

    /** [progress] gets the percentage done when the camera tells the length. */
    suspend fun stream(
        path: String,
        out: OutputStream,
        limit: Int = 0,
        progress: (Int) -> Unit = {},
        timeoutMs: Int = TIMEOUT_MS,
    ): Unit = withContext(Dispatchers.IO) {
        // Paths are sent as the camera's app sends them, backslashes included.
        val c = URL("http://$host$path").openConnection() as HttpURLConnection
        val start = System.nanoTime()
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("Accept", "*/*")
            // Only plain start ranges: the camera announces byte ranges, but
            // other forms were never seen working on it.
            if (limit > 0) c.setRequestProperty("Range", "bytes=0-${limit - 1}")
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK && !(limit > 0 && code == HttpURLConnection.HTTP_PARTIAL)) {
                throw IOException("HTTP $code for $path")
            }
            val length = c.contentLengthLong
            val n = c.inputStream.use { if (limit > 0) copyAtMost(it, out, limit) else copy(it, out, length, progress) }
            AppLog.i(TAG, "GET $path -> $code ${n}B in ${(System.nanoTime() - start) / 1_000_000}ms")
        } catch (e: IOException) {
            AppLog.w(TAG, "GET $path failed after ${(System.nanoTime() - start) / 1_000_000}ms: $e")
            throw e
        } finally {
            c.disconnect()
        }
    }

    // Both check between reads that the transfer is still wanted: a read
    // blocks for at most the timeout, so a cancelled save stops soon after.
    private suspend fun copy(input: InputStream, out: OutputStream, length: Long, progress: (Int) -> Unit): Long {
        val buf = ByteArray(65_536)
        var n = 0L
        var last = -1
        while (true) {
            currentCoroutineContext().ensureActive()
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            n += r
            val pct = if (length > 0) (n * 100 / length).toInt() else -1
            if (pct != last) {
                last = pct
                progress(pct)
            }
        }
        return n
    }

    private suspend fun copyAtMost(input: InputStream, out: OutputStream, limit: Int): Long {
        val buf = ByteArray(8192)
        var left = limit
        while (left > 0) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf, 0, minOf(buf.size, left))
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
        return (limit - left).toLong()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000
        const val TAG = "http"
    }
}
