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

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import it.allard.huntcam.AppLog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * libArLink.so belongs to TrailCam Go and is not redistributable, so
 * HuntCam takes it from the user's own copy: the installed app, or an
 * APK, XAPK or the bare library they pick. It is kept read-only in the
 * app's private files, as Android 14 requires for loaded code.
 */
object ArLinkLibrary {
    const val VENDOR_PACKAGE = "com.xlink.trailcamgo"
    private const val NAME = "libArLink.so"
    private const val ENTRY = "lib/arm64-v8a/$NAME"
    private const val TAG = "arlink"

    fun file(context: Context) = File(File(context.filesDir, "arlink"), NAME)

    fun present(context: Context) = file(context).isFile

    /** Copy the library out of an installed TrailCam Go. False when it is not installed. */
    fun importInstalled(context: Context): Boolean {
        val ai = try {
            context.packageManager.getApplicationInfo(VENDOR_PACKAGE, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return false
        }
        val extracted = File(ai.nativeLibraryDir, NAME)
        if (extracted.canRead()) return extracted.inputStream().use { save(context, it, extracted.path) }
        for (apk in listOf(ai.sourceDir) + ai.splitSourceDirs.orEmpty()) {
            try {
                ZipFile(apk).use { zip ->
                    val e = zip.getEntry(ENTRY) ?: return@use
                    return zip.getInputStream(e).use { save(context, it, "$apk!$ENTRY") }
                }
            } catch (e: IOException) {
                AppLog.w(TAG, "cannot read $apk", e)
            }
        }
        AppLog.w(TAG, "installed $VENDOR_PACKAGE has no $ENTRY")
        return false
    }

    /** Copy the library out of a file the user picked: XAPK, APK or the .so itself. */
    fun importFrom(context: Context, uri: Uri): Boolean {
        val input = context.contentResolver.openInputStream(uri) ?: return false
        return input.buffered().use { s ->
            s.mark(4)
            val magic = ByteArray(4)
            val n = readUpTo(s, magic)
            s.reset()
            when {
                n == 4 && magic.contentEquals(ELF) -> save(context, s, uri.toString())
                n == 4 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() ->
                    fromZip(context, s, uri.toString())
                else -> false.also { AppLog.w(TAG, "$uri is neither an APK nor a library") }
            }
        }
    }

    /* An APK holds the library; an XAPK holds the APK split that does. */
    private fun fromZip(context: Context, input: InputStream, origin: String): Boolean {
        val zip = ZipInputStream(input)
        while (true) {
            val e = zip.nextEntry ?: return false.also { AppLog.w(TAG, "no $ENTRY in $origin") }
            when {
                e.name == ENTRY -> return save(context, zip, "$origin!$ENTRY")
                e.name.endsWith(".apk") && fromZip(context, zip, "$origin!${e.name}") -> return true
            }
        }
    }

    private fun save(context: Context, input: InputStream, origin: String): Boolean {
        val dest = file(context)
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".tmp")
        tmp.delete()
        val md = MessageDigest.getInstance("SHA-256")
        tmp.outputStream().use { out ->
            val buf = ByteArray(65_536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                out.write(buf, 0, n)
            }
        }
        if (!isArm64Elf(tmp)) {
            tmp.delete()
            AppLog.w(TAG, "$origin is not an arm64 ELF library")
            return false
        }
        dest.delete()
        if (!tmp.renameTo(dest) || !dest.setReadOnly()) throw IOException("cannot store $NAME")
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        AppLog.i(TAG, "imported $origin, ${dest.length()}B sha256 $sha")
        return true
    }

    // ELF magic, 64 bit class, and e_machine EM_AARCH64 (183) at offset 18.
    private fun isArm64Elf(f: File): Boolean {
        val h = ByteArray(20)
        val n = f.inputStream().use { readUpTo(it, h) }
        return n == 20 && h.copyOf(4).contentEquals(ELF) && h[4] == 2.toByte() &&
            (h[18].toInt() and 0xFF) == 183 && h[19] == 0.toByte()
    }

    /** Fills [buf] as far as the stream goes; InputStream.readNBytes needs API 33. */
    private fun readUpTo(s: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = s.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    private val ELF = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
}
