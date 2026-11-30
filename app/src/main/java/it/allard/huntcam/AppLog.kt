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

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Log kept on the phone, so a field test can be read back later with
 * `adb shell cat /sdcard/Android/data/<package>/files/huntcam.log`.
 * Lines are flushed one by one to survive a crash. Past [MAX_BYTES] the
 * file moves to huntcam.log.1, replacing the older one.
 */
object AppLog {
    private const val MAX_BYTES = 5L * 1024 * 1024
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val lock = Any()
    private var file: File? = null
    private var out: BufferedWriter? = null

    fun init(context: Context) {
        synchronized(lock) {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            file = File(dir, "huntcam.log")
            open()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            e("crash", "uncaught in ${thread.name}", t)
            previous?.uncaughtException(thread, t)
        }
    }

    fun i(tag: String, msg: String) = write(Log.INFO, "I", tag, msg, null)

    fun w(tag: String, msg: String, t: Throwable? = null) = write(Log.WARN, "W", tag, msg, t)

    fun e(tag: String, msg: String, t: Throwable? = null) = write(Log.ERROR, "E", tag, msg, t)

    /** The log file, flushed: what a user shares from the app. */
    fun current(): File? = synchronized(lock) {
        try {
            out?.flush()
        } catch (_: IOException) {
        }
        file?.takeIf { it.isFile }
    }

    /** Stars instead of a secret, keeping its length. */
    fun secret(s: String?): String = if (s == null) "null" else "*".repeat(s.length)

    private fun write(priority: Int, level: String, tag: String, msg: String, t: Throwable?) {
        val trace = t?.stackTraceToString()
        Log.println(priority, "HuntCam/$tag", if (trace == null) msg else "$msg\n$trace")
        synchronized(lock) {
            val w = out ?: return
            try {
                w.write("${LocalDateTime.now().format(STAMP)} $level $tag: $msg\n")
                if (trace != null) w.write(trace)
                w.flush()
                if ((file?.length() ?: 0) > MAX_BYTES) rotate()
            } catch (_: IOException) {
            }
        }
    }

    private fun open() {
        out = try {
            BufferedWriter(FileWriter(file, true))
        } catch (_: IOException) {
            null
        }
    }

    private fun rotate() {
        val f = file ?: return
        out?.close()
        val old = File(f.path + ".1")
        old.delete()
        f.renameTo(old)
        open()
    }
}
