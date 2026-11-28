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

import android.app.Application
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CameraScanner
import it.allard.huntcam.camera.CameraState
import it.allard.huntcam.camera.CaptureMode
import it.allard.huntcam.camera.FoundCamera
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.trailcam.ArLinkLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.LocalDateTime

/** This list with the first element matching [same] replaced by [item], or [item] appended. */
internal fun <T> List<T>.replaceOrAppend(item: T, same: (T) -> Boolean): List<T> {
    val i = indexOfFirst(same)
    return if (i < 0) this + item else toMutableList().also { it[i] = item }
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val scanner = CameraScanner(app)
    private var scanJob: Job? = null
    private var connectJob: Job? = null
    private val thumbs = HashMap<String, ImageBitmap>()
    private val shotTimes = HashMap<String, LocalDateTime>()

    private val _found = MutableStateFlow<List<FoundCamera>>(emptyList())
    val found: StateFlow<List<FoundCamera>> = _found.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _camera = MutableStateFlow<Camera?>(null)
    val camera: StateFlow<Camera?> = _camera.asStateFlow()

    private val _mode = MutableStateFlow(CaptureMode.VIDEO)
    val mode: StateFlow<CaptureMode> = _mode.asStateFlow()

    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    /** True while a command runs that needs the live view stopped. */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _media = MutableStateFlow<List<MediaFile>?>(null)
    val media: StateFlow<List<MediaFile>?> = _media.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _saving = MutableStateFlow<Saving?>(null)
    val saving: StateFlow<Saving?> = _saving.asStateFlow()

    /** Whether TrailCam Go's library is available for TrailCam cameras. */
    private val _arlink = MutableStateFlow(false)
    val arlink: StateFlow<Boolean> = _arlink.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _arlink.value = ArLinkLibrary.present(app) || try {
                ArLinkLibrary.importInstalled(app)
            } catch (e: IOException) {
                AppLog.w(TAG, "library from installed app", e)
                false
            }
        }
    }

    /** Take TrailCam Go's library from a file the user picked. */
    fun importLibrary(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val ok = try {
                ArLinkLibrary.importFrom(app, uri)
            } catch (e: IOException) {
                AppLog.w(TAG, "library from $uri", e)
                false
            }
            _arlink.value = ArLinkLibrary.present(app)
            _message.value = app.getString(if (ok) R.string.library_imported else R.string.library_not_found)
        }
    }

    fun startScan() {
        if (scanJob?.isActive == true) return
        _found.value = emptyList()
        scanJob = viewModelScope.launch {
            _scanning.value = true
            try {
                // The camera's own app scans for 40 seconds.
                withTimeoutOrNull(SCAN_MS) {
                    scanner.scan().collect { cam ->
                        // Keep discovery order: a camera seen again only gets its signal updated.
                        _found.update { list -> list.replaceOrAppend(cam) { it.device.address == cam.device.address } }
                    }
                }
            } catch (e: IOException) {
                AppLog.w(TAG, "scan: $e")
                _message.value = e.message
            } finally {
                _scanning.value = false
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
    }

    fun connect(found: FoundCamera) {
        AppLog.i(TAG, "connect ${found.brand} ${found.name} ${found.device.address} rssi ${found.rssi}")
        stopScan()
        val cam = found.open(getApplication(), viewModelScope)
        _camera.value = cam
        _recording.value = false
        _media.value = null
        thumbs.clear()
        shotTimes.clear()
        connectJob = viewModelScope.launch {
            cam.connect()
            (cam.state.value as? CameraState.Connected)?.let {
                _mode.value = it.info.mode
            }
        }
    }

    fun submitCode(code: String) {
        _camera.value?.submitCode(code)
    }

    /** Leave the camera: power its Wi-Fi down when connected, then forget it. */
    fun leave() {
        val cam = _camera.value ?: return
        AppLog.i(TAG, "leave ${cam.name} while ${cam.state.value}")
        connectJob?.cancel()
        viewModelScope.launch {
            cam.disconnect()
            _camera.value = null
        }
    }

    fun setMode(mode: CaptureMode) = command {
        val ok = it.setMode(mode)
        AppLog.i(TAG, "mode $mode: ${if (ok) "ok" else "refused"}")
        if (ok) _mode.value = mode else fail(R.string.err_mode)
    }

    fun shutter() {
        if (_mode.value == CaptureMode.PHOTO) {
            val cam = _camera.value ?: return
            viewModelScope.launch {
                val ok = try {
                    cam.takePhoto()
                } catch (e: IOException) {
                    AppLog.w(TAG, "photo", e)
                    false
                }
                AppLog.i(TAG, "photo: ${if (ok) "ok" else "failed"}")
                if (!ok) fail(R.string.err_photo)
            }
        } else {
            val on = !_recording.value
            command {
                val ok = it.setRecording(on)
                AppLog.i(TAG, "record $on: ${if (ok) "ok" else "refused"}")
                if (ok) _recording.value = on else fail(R.string.err_record)
            }
        }
    }

    fun loadMedia() = command {
        try {
            _media.value = it.listMedia()
        } catch (e: IOException) {
            // Listing switched the camera to playback, put it back in the
            // mode the live screen shows.
            try {
                it.setMode(_mode.value)
            } catch (_: IOException) {
            }
            throw e
        }
    }

    /** Back from the file list: put the camera in capture mode again. */
    fun closeMedia() {
        _media.value = null
        setMode(_mode.value)
    }

    suspend fun thumbnail(file: MediaFile): ImageBitmap? {
        thumbs[file.id]?.let { return it }
        val cam = _camera.value ?: return null
        val bytes = cam.thumbnail(file) ?: return null
        val img = withContext(Dispatchers.Default) { decodeSmall(bytes) } ?: return null
        thumbs[file.id] = img
        return img
    }

    /** The time read from the file itself, else the one from the listing. */
    suspend fun captureTime(file: MediaFile): LocalDateTime? {
        shotTimes[file.id]?.let { return it }
        val t = _camera.value?.captureTime(file) ?: return file.time
        shotTimes[file.id] = t
        return t
    }

    /** One save at a time, with its progress shown on the file list. */
    fun download(file: MediaFile) {
        val cam = _camera.value ?: return
        if (_saving.value != null) return
        _saving.value = Saving(file.name, 0)
        viewModelScope.launch {
            try {
                save(cam, file) { pct -> _saving.value = Saving(file.name, pct) }
                AppLog.i(TAG, "saved ${file.name}")
                _message.value = getApplication<Application>().getString(R.string.saved, file.name)
            } catch (e: IOException) {
                AppLog.w(TAG, "save ${file.name}", e)
                _message.value = getApplication<Application>().getString(R.string.err_download, file.name, e.message)
            } finally {
                _saving.value = null
            }
        }
    }

    /** A save in progress: file name and percentage, -1 when unknown. */
    data class Saving(val name: String, val percent: Int)

    fun delete(file: MediaFile) = command {
        val ok = it.delete(file)
        AppLog.i(TAG, "delete ${file.name}: ${if (ok) "ok" else "refused"}")
        if (ok) {
            _media.update { list -> list?.filterNot { f -> f.id == file.id } }
        } else {
            fail(R.string.err_delete)
        }
    }

    fun messageShown() {
        _message.value = null
    }

    /** Run a camera command with the live view paused, as the camera's app does. */
    private fun command(block: suspend (Camera) -> Unit) {
        val cam = _camera.value ?: return
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                block(cam)
            } catch (e: IOException) {
                AppLog.w(TAG, "command failed", e)
                fail(R.string.err_camera)
            } finally {
                _busy.value = false
            }
        }
    }

    private fun fail(res: Int) {
        _message.value = getApplication<Application>().getString(res)
    }

    private suspend fun save(cam: Camera, file: MediaFile, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val photo = file.kind == MediaKind.PHOTO
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(file.name, photo))
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                (if (photo) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES) + "/HuntCam",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (photo) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val resolver = getApplication<Application>().contentResolver
        val uri = resolver.insert(collection, values) ?: throw IOException("cannot create ${file.name}")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("cannot open ${file.name}")
            out.use { cam.download(file, it, progress) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    override fun onCleared() {
        _camera.value?.close()
    }

    private companion object {
        const val SCAN_MS = 40_000L
        const val TAG = "ui"
        const val THUMB_PX = 320

        fun mimeOf(name: String, photo: Boolean): String = when (name.substringAfterLast('.').lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            else -> if (photo) "image/jpeg" else "video/mp4"
        }

        fun decodeSmall(bytes: ByteArray): ImageBitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= THUMB_PX) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        }
    }
}
