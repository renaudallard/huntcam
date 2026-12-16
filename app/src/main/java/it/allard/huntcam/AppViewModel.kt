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
import android.bluetooth.BluetoothManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.IntentSender
import android.graphics.Bitmap
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.allard.huntcam.camera.Alert
import it.allard.huntcam.camera.Brand
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CameraInfo
import it.allard.huntcam.camera.CameraScanner
import it.allard.huntcam.camera.CameraState
import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.CaptureMode
import it.allard.huntcam.camera.CardException
import it.allard.huntcam.camera.FoundCamera
import it.allard.huntcam.camera.Listing
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.camera.MediaPager
import it.allard.huntcam.camera.RecordingEvent
import it.allard.huntcam.camera.Setting
import it.allard.huntcam.ui.FrameGrabber
import it.allard.huntcam.wildlife.OsdReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** This list with the first element matching [same] replaced by [item], or [item] appended. */
internal fun <T> List<T>.replaceOrAppend(item: T, same: (T) -> Boolean): List<T> {
    val i = indexOfFirst(same)
    return if (i < 0) this + item else toMutableList().also { it[i] = item }
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val scanner = CameraScanner(app)
    private val store = SavedCameras(app)
    private var scanJob: Job? = null
    private var nearbyJob: Job? = null
    private var connectJob: Job? = null
    private var reconnects = 0
    private var target: FoundCamera? = null
    // By savedKey: a name comes back after a format or a delete, for another picture.
    private val thumbs = object : LruCache<String, ImageBitmap>(THUMB_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val shotTimes = HashMap<String, LocalDateTime>()

    /* One camera command at a time, see exclusive. */
    private val control = Mutex()
    private var queued = 0

    /* One transfer at a time: a TrailCam plays a video back to send it. */
    private val transfer = Mutex()
    private var previewJob: Job? = null
    private val previews = File(app.cacheDir, "view")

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

    /** When the running recording started, ms since the epoch. */
    private val _recordingSince = MutableStateFlow<Long?>(null)
    val recordingSince: StateFlow<Long?> = _recordingSince.asStateFlow()

    /** True while a command runs that needs the live view stopped. */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _media = MutableStateFlow<List<MediaFile>?>(null)
    val media: StateFlow<List<MediaFile>?> = _media.asStateFlow()

    /** How much of the card [media] covers. */
    private val _listing = MutableStateFlow(Listing())
    val listing: StateFlow<Listing> = _listing.asStateFlow()

    /* The gallery's listing while it loads by pages; null when it came whole, and out of the gallery. */
    private var pager: MediaPager? = null

    /* A page or a thumbnail, in turn: a thumbnail asked for during a slow page would time out. */
    private val paging = Mutex()

    private val _resolutions = MutableStateFlow<Map<CaptureMode, String>>(emptyMap())
    val resolutions: StateFlow<Map<CaptureMode, String>> = _resolutions.asStateFlow()

    private suspend fun readResolutions(cam: Camera) {
        try {
            _resolutions.value = cam.resolutions()
        } catch (e: IOException) {
            AppLog.w(TAG, "resolutions", e)
        }
    }

    private val _sound = MutableStateFlow(false)
    val sound: StateFlow<Boolean> = _sound.asStateFlow()

    /* Files of this camera already saved to the phone, marked in the gallery. */
    private val savedFiles = app.getSharedPreferences("saved_files", Application.MODE_PRIVATE)
    private val _savedIds = MutableStateFlow<Set<String>>(emptySet())
    val savedIds: StateFlow<Set<String>> = _savedIds.asStateFlow()

    /** A file's key among saved ones. */
    fun savedKey(f: MediaFile) = f.key

    /** Whether [f] is among [ids], also as 0.0.7 marked it: by name and listed time. */
    fun isSaved(f: MediaFile, ids: Set<String>) = f.key in ids || "${f.id}@${f.time}" in ids

    private fun markSaved(f: MediaFile) {
        val address = target?.device?.address ?: return
        _savedIds.value = _savedIds.value + savedKey(f)
        savedFiles.edit { putStringSet(address, _savedIds.value) }
    }

    /** The gallery shows only photos or only videos, or everything when null. */
    private val _filter = MutableStateFlow<MediaKind?>(null)
    val filter: StateFlow<MediaKind?> = _filter.asStateFlow()

    fun setFilter(kind: MediaKind?) {
        _filter.value = kind
    }

    /** The gallery groups files by folder instead of by day. */
    private val _byFolder = MutableStateFlow(false)
    val byFolder: StateFlow<Boolean> = _byFolder.asStateFlow()

    fun setByFolder(on: Boolean) {
        _byFolder.value = on
    }

    /** The files as the gallery shows them: filtered, then grouped by day or by folder. */
    fun shown(all: List<MediaFile>, filter: MediaKind?, byFolder: Boolean): List<MediaFile> {
        val files = all.filter { filter == null || it.kind == filter }
        return if (byFolder) files.groupBy { it.folder }.values.flatten() else files
    }

    private val _settings = MutableStateFlow<List<Setting>?>(null)
    val settings: StateFlow<List<Setting>?> = _settings.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _saving = MutableStateFlow<Saving?>(null)
    val saving: StateFlow<Saving?> = _saving.asStateFlow()

    /** Cameras connected to before, newest connection first. */
    private val _saved = MutableStateFlow(store.load().sortedByDescending { it.lastConnected })
    val saved: StateFlow<List<SavedCamera>> = _saved.asStateFlow()

    /* The home screen's order: by name, or newest connection first. Kept between runs. */
    private val ui = app.getSharedPreferences("ui", Application.MODE_PRIVATE)
    private val _sortByName = MutableStateFlow(ui.getBoolean("sort_by_name", false))
    val sortByName: StateFlow<Boolean> = _sortByName.asStateFlow()

    fun setSortByName(on: Boolean) {
        _sortByName.value = on
        ui.edit { putBoolean("sort_by_name", on) }
    }

    /** Remembered cameras heard lately: address to signal strength. */
    private val _nearby = MutableStateFlow<Map<String, Int>>(emptyMap())
    val nearby: StateFlow<Map<String, Int>> = _nearby.asStateFlow()

    /** Bumped when a card picture changes, so the cards reload it. */
    private val _pictures = MutableStateFlow(0)
    val pictures: StateFlow<Int> = _pictures.asStateFlow()

    private val _preview = MutableStateFlow<Preview?>(null)
    val preview: StateFlow<Preview?> = _preview.asStateFlow()

    private val _status = MutableStateFlow<CameraStatus?>(null)
    val status: StateFlow<CameraStatus?> = _status.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            clearPreviews()
            // Left by a recording or a video save the process was killed in.
            app.cacheDir.listFiles()?.forEach { if (it.isFile && it.name.endsWith(".mp4")) it.delete() }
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

    /**
     * The camera just left, with its signal when it was found: it was in
     * range seconds ago, though a slow scan takes a while to hear it again.
     */
    private var justLeft: Pair<String, Int>? = null

    // The home screen shows, and wants the nearby cameras watched.
    private var watchWanted = false

    /** Watch, slowly, which remembered cameras are in range, while the home screen shows. */
    fun watchNearby() {
        watchWanted = true
        startWatching()
    }

    fun stopWatching() {
        watchWanted = false
        pauseWatching()
    }

    private fun startWatching() {
        if (nearbyJob?.isActive == true) return
        nearbyJob = viewModelScope.launch {
            val heard = HashMap<String, Pair<Int, Long>>()
            // Like any camera heard, it is forgotten unless the scan hears it again.
            justLeft?.let { (address, rssi) -> heard[address] = rssi to System.currentTimeMillis() }
            justLeft = null
            _nearby.value = heard.mapValues { it.value.first }
            launch {
                while (true) {
                    delay(NEARBY_TICK_MS)
                    val old = System.currentTimeMillis() - NEARBY_FORGET_MS
                    heard.entries.removeAll { it.value.second < old }
                    _nearby.value = heard.mapValues { it.value.first }
                }
            }
            // Bluetooth may be turned on while the screen shows: try again.
            var failed = false
            while (true) {
                try {
                    scanner.scan(lowPower = true).collect { cam ->
                        failed = false
                        heard[cam.device.address] = cam.rssi to System.currentTimeMillis()
                        _nearby.value = heard.mapValues { it.value.first }
                    }
                } catch (e: IOException) {
                    if (!failed) AppLog.w(TAG, "nearby scan: $e")
                    failed = true
                }
                delay(NEARBY_RETRY_MS)
            }
        }
    }

    // Bluetooth is for the camera being joined.
    private fun pauseWatching() {
        nearbyJob?.cancel()
        _nearby.value = emptyMap()
    }

    /** The camera screen's tabs, for shortcuts from the home cards. */
    enum class CameraTab { LIVE, GALLERY, STATUS, SETTINGS }

    private val _openTab = MutableStateFlow<CameraTab?>(null)
    val openTab: StateFlow<CameraTab?> = _openTab.asStateFlow()

    fun tabOpened() {
        _openTab.value = null
    }

    /** The home screen shows while a camera stays connected. */
    private val _home = MutableStateFlow(false)
    val home: StateFlow<Boolean> = _home.asStateFlow()

    fun goHome() {
        _home.value = true
    }

    /** Whether [saved] is the camera connected now. */
    /* [leaving] as the screen last read it, so it shows the change. */
    fun isConnected(saved: SavedCamera, camera: Camera?, leaving: Camera?): Boolean =
        camera != null && camera !== leaving && camera.state.value is CameraState.Connected &&
            target?.device?.address == saved.address

    /** Being left: still connected while its Wi-Fi is turned off, but not to go back to. */
    private val _leaving = MutableStateFlow<Camera?>(null)
    val leaving: StateFlow<Camera?> = _leaving.asStateFlow()

    /** Connect to a remembered camera, by its address, or go back to it if it is the one connected; then show [tab]. */
    fun connect(saved: SavedCamera, tab: CameraTab? = null) {
        if (isConnected(saved, _camera.value, _leaving.value)) {
            _openTab.value = tab
            _home.value = false
            return
        }
        val device = scanner.device(saved.address) ?: return fail(R.string.err_bluetooth_off)
        connect(FoundCamera(device, saved.name, saved.brand, _nearby.value[saved.address] ?: 0))
        // Only for the connection this started: it is dropped on leaving.
        if (_camera.value != null && target?.device?.address == saved.address) _openTab.value = tab
    }

    /** A camera found by a scan, with the name the user gave it, if any. */
    fun connect(found: FoundCamera, alias: String = "") {
        newAlias = alias
        _openTab.value = null
        connect(found, auto = false)
    }

    /* Given when a new camera was added, kept with it once it connects. */
    private var newAlias = ""

    /*
     * What the cameras' apps check first. Without Bluetooth or Wi-Fi nothing can work;
     * location off or a VPN may get in the way, so they only warn.
     */
    private fun preflight(): Boolean {
        val app = getApplication<Application>()
        // Every camera is woken over Bluetooth first.
        if (app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == false) {
            fail(R.string.err_bluetooth_off)
            return false
        }
        val wifi = app.getSystemService(WifiManager::class.java)
        if (wifi != null && !wifi.isWifiEnabled) {
            fail(R.string.err_wifi_off)
            return false
        }
        val location = app.getSystemService(LocationManager::class.java)
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val vpn = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        when {
            location != null && !location.isLocationEnabled -> fail(R.string.warn_location_off)
            vpn -> fail(R.string.warn_vpn)
        }
        return true
    }

    /** Connect again to the camera of the screen, after a failure. */
    fun retry() {
        // With the name typed for a new camera, should the first try have failed.
        target?.let { connect(it, newAlias) }
    }

    private fun connect(found: FoundCamera, auto: Boolean) {
        AppLog.i(TAG, "connect ${found.brand} ${found.name} ${found.device.address} rssi ${found.rssi} auto $auto")
        // The last camera's recording is kept even when this one cannot start.
        _camera.value?.let(::keepPhoneRecording)
        if (!preflight()) return
        // Another camera still connected from the home screen: power it down.
        _camera.value?.takeIf { _home.value && it.state.value is CameraState.Connected }?.let { old ->
            // Its night view clips go too, as when it is left from its own screen.
            val night = _night.value
            viewModelScope.launch {
                if (night) {
                    try {
                        exclusive { endNight(old, force = true) }
                    } catch (e: IOException) {
                        AppLog.w(TAG, "night view clean up", e)
                    }
                }
                old.disconnect()
            }
        }
        // A reconnection leaves the user where they are.
        if (!auto) _home.value = false
        if (!auto) reconnects = 0
        connectJob?.cancel()
        saveJob?.cancel()
        deleteJob?.cancel()
        // A firmware file picked for the last camera is not offered to this one.
        _firmwareFile.value = null
        stopScan()
        pauseWatching()
        val cam = found.open(getApplication(), viewModelScope)
        val same = target?.device?.address == found.device.address
        // Unfiltered for another camera; the same one, reconnected, keeps it.
        if (!same) _filter.value = null
        target = found
        _camera.value = cam
        _recording.value = false
        _recordingSince.value = null
        _media.value = null
        pager = null
        _listing.value = Listing()
        _savedIds.value = savedFiles.getStringSet(found.device.address, null).orEmpty().toSet()
        _settings.value = null
        _sound.value = false
        // Night view goes on with the same camera joined again, by itself or by the user, and cleans up when it ends.
        if (!same) _night.value = false
        _photoCount.value = null
        _resolutions.value = emptyMap()
        _status.value = null
        printedTemperature = null
        closeView()
        thumbs.evictAll()
        shotTimes.clear()
        connectJob = viewModelScope.launch {
            cam.connect()
            // Joined again while home shows: its nearby watch, paused for Bluetooth, goes on.
            if (auto && watchWanted) startWatching()
            // A reconnection that failed is tried again, up to the limit.
            // Not when cancelled meanwhile: a blocked request may fail rather than see it.
            if (auto && isActive && cam.state.value is CameraState.Failed) reconnect(found)
            (cam.state.value as? CameraState.Connected)?.let {
                _mode.value = it.info.mode
                remember(found, it.info)
                refreshStatus()
                exclusive { readResolutions(cam) }
                if (_night.value) {
                    val on = exclusive {
                        try {
                            applyMode(cam, CaptureMode.VIDEO) && cam.setRecording(true)
                        } catch (e: IOException) {
                            AppLog.w(TAG, "night view again", e)
                            false
                        }
                    }
                    if (on) {
                        _recording.value = true
                    } else {
                        // Not lit again: ended as the user would, its clips go.
                        try {
                            exclusive { endNight(cam) }
                        } catch (e: IOException) {
                            AppLog.w(TAG, "night view clean up", e)
                        }
                        fail(R.string.err_record)
                    }
                }
                reconnects = 0
                // A camera whose link drops is joined again by itself.
                launch {
                    val lost = cam.state.first { s -> s is CameraState.Failed }
                    AppLog.w(TAG, "$lost")
                    reconnect(found)
                }
                launch {
                    cam.recordingEvents.collect(::recordingEvent)
                }
                launch {
                    cam.photoCounter.collect { _photoCount.value = it }
                }
                launch {
                    cam.alerts.collect {
                        AppLog.i(TAG, "alert $it")
                        fail(if (it == Alert.BATTERY_LOW) R.string.alert_battery_low else R.string.alert_power_off)
                    }
                }
                cam.statusChanged.collect { refreshStatus() }
            }
        }
    }

    /* Twice at most in a row without a connection in between. */
    private fun reconnect(found: FoundCamera) {
        if (reconnects >= MAX_RECONNECTS) return
        reconnects++
        AppLog.w(TAG, "reconnecting, attempt $reconnects")
        connect(found, auto = true)
    }

    /** Add or update the camera on the home screen after a successful connection. */
    private fun remember(found: FoundCamera, info: CameraInfo) {
        val old = _saved.value.firstOrNull { it.address == found.device.address }
        val cam = SavedCamera(
            address = found.device.address,
            name = found.name,
            brand = found.brand,
            model = info.model,
            firmware = info.firmware,
            lastConnected = System.currentTimeMillis(),
            status = old?.status,
            alias = old?.alias ?: newAlias.also { newAlias = "" },
        )
        storeSaved(listOf(cam) + _saved.value.filterNot { it.address == cam.address })
    }

    /** Temperature read from the live picture, for cameras that only print it there. */
    private var printedTemperature: Int? = null

    /** The bottom of the live picture: Wildlife cameras print their temperature there. */
    fun liveBottom(b: Bitmap) {
        if (target?.brand != Brand.WILDLIFE) return
        val address = target?.device?.address ?: return
        viewModelScope.launch {
            val t = withContext(Dispatchers.Default) {
                val px = IntArray(b.width * b.height)
                b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                OsdReader.temperature(px, b.width, b.height)
            } ?: return@launch
            if (t == printedTemperature || target?.device?.address != address) return@launch
            printedTemperature = t
            AppLog.i(TAG, "printed temperature $t °C")
            val s = (_status.value ?: CameraStatus()).copy(temperatureC = t)
            _status.value = s
            storeSaved(_saved.value.map { if (it.address == address) it.copy(status = s) else it })
        }
    }

    fun refreshStatus() {
        val cam = _camera.value ?: return
        if (cam === _leaving.value) return
        val address = target?.device?.address ?: return
        viewModelScope.launch {
            val read = try {
                cam.status()
            } catch (e: IOException) {
                AppLog.w(TAG, "status", e)
                return@launch
            }
            // From a camera left meanwhile: not this one's status.
            if (_camera.value !== cam) return@launch
            val s = read.copy(temperatureC = read.temperatureC ?: printedTemperature)
            AppLog.i(TAG, "status $s")
            _status.value = s
            storeSaved(_saved.value.map { if (it.address == address) it.copy(status = s) else it })
        }
    }

    /** Give a camera a name of the user's; empty goes back to the camera's own. */
    fun rename(cam: SavedCamera, alias: String) {
        AppLog.i(TAG, "rename ${cam.address} to '$alias'")
        storeSaved(_saved.value.map { if (it.address == cam.address) it.copy(alias = alias.trim()) else it })
    }

    /** What to call the connected camera: the user's name for it, else its own. */
    fun titleOf(cam: Camera, saved: List<SavedCamera>): String =
        saved.firstOrNull { it.address == target?.device?.address }?.alias?.ifEmpty { null } ?: cam.name

    fun forget(cam: SavedCamera) {
        AppLog.i(TAG, "forget ${cam.name} ${cam.address}")
        store.picture(cam.address).delete()
        storeSaved(_saved.value.filterNot { it.address == cam.address })
    }

    fun picture(cam: SavedCamera) = store.picture(cam.address)

    /* The remembered cameras as a file, like the Wildlife app's backup; codes and passwords stay on the phone. */
    fun exportCameras(uri: Uri) {
        val list = _saved.value
        viewModelScope.launch {
            val app = getApplication<Application>()
            val ok = withContext(Dispatchers.IO) {
                try {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(toJson(list).toByteArray()) } != null
                } catch (e: IOException) {
                    AppLog.w(TAG, "export cameras", e)
                    false
                }
            }
            _message.value = if (ok) app.resources.getQuantityString(R.plurals.exported, list.size, list.size) else app.getString(R.string.err_export)
        }
    }

    /** Add the cameras of an exported file that are not remembered yet. */
    fun importCameras(uri: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val read = withContext(Dispatchers.IO) {
                try {
                    app.contentResolver.openInputStream(uri)?.use { readAtMost(it, IMPORT_MAX) }?.takeIf { it.size <= IMPORT_MAX }
                        ?.let { fromJson(String(it, Charsets.UTF_8)) }
                } catch (e: IOException) {
                    AppLog.w(TAG, "import cameras", e)
                    null
                } catch (e: JSONException) {
                    AppLog.w(TAG, "import cameras", e)
                    null
                }
            } ?: return@launch fail(R.string.err_import)
            val known = _saved.value.map { it.address }.toSet()
            // Only Bluetooth addresses: they also name files on the phone.
            val added = read.filter { it.address.matches(BT_ADDRESS) && it.address !in known }.distinctBy { it.address }
            AppLog.i(TAG, "import: ${read.size} cameras, ${added.size} new")
            storeSaved((_saved.value + added).sortedByDescending { it.lastConnected })
            _message.value = app.resources.getQuantityString(R.plurals.imported, added.size, added.size)
        }
    }

    /* One write at a time, in order: they share a temporary file and the last list must win. */
    private val storeWriter = Dispatchers.IO.limitedParallelism(1)

    private fun storeSaved(list: List<SavedCamera>) {
        _saved.value = list
        viewModelScope.launch(storeWriter) {
            try {
                store.save(list)
            } catch (e: IOException) {
                AppLog.w(TAG, "save cameras", e)
            }
        }
    }

    fun submitCode(code: String) {
        _camera.value?.submitCode(code)
    }

    /** Leave the camera: power its Wi-Fi down when connected, then forget it. */
    fun leave() {
        val cam = _camera.value ?: return
        if (cam === _leaving.value) return
        AppLog.i(TAG, "leave ${cam.name} while ${cam.state.value}")
        keepPhoneRecording(cam)
        connectJob?.cancel()
        saveJob?.cancel()
        deleteJob?.cancel()
        _firmwareFile.value = null
        _openTab.value = null
        // An unknown signal (0) would read as a strong one, so only pass on a real one.
        justLeft = target?.takeIf { it.rssi != 0 }?.let { it.device.address to it.rssi }
        closeView()
        // From here on, not to be gone back to nor left twice.
        _leaving.value = cam
        viewModelScope.launch {
            try {
                if (_night.value && cam.state.value is CameraState.Connected) {
                    try {
                        exclusive { endNight(cam) }
                    } catch (e: IOException) {
                        AppLog.w(TAG, "night view clean up", e)
                    }
                } else if (_night.value) {
                    // Out of reach: its clips stay, rather than every request timing out first.
                    _night.value = false
                    _recording.value = false
                    _recordingSince.value = null
                }
                // Busy meanwhile, so nothing else goes to a camera turning its Wi-Fi off;
                // a command still running fails as the link closes.
                busyWhile { cam.disconnect() }
            } finally {
                if (_leaving.value === cam) _leaving.value = null
            }
            // Unless another camera was opened meanwhile, from Try again.
            if (_camera.value === cam) {
                _camera.value = null
                _home.value = false
            }
        }
    }

    /** Take a photo, switching the camera to photo mode first when it needs it. */
    fun snap() {
        val cam = _camera.value ?: return
        if (_busy.value) return
        viewModelScope.launch {
            val ok = try {
                if (cam.capturesOnPhone) {
                    snapOnPhone(cam)
                } else {
                    // The photo too, so nothing queued meanwhile changes the mode under it.
                    exclusive { (_mode.value == CaptureMode.PHOTO || applyMode(cam, CaptureMode.PHOTO)) && cam.takePhoto() }
                }
            } catch (e: CardException) {
                return@launch fail(cardText(e))
            } catch (e: IOException) {
                AppLog.w(TAG, "photo", e)
                false
            }
            AppLog.i(TAG, "photo: ${if (ok) "ok" else "failed"}")
            if (!ok) fail(if (cam.capturesOnPhone) R.string.err_phone_photo else R.string.err_photo)
        }
    }

    /** Copies the live picture, set by the live view while it shows. */
    private var frameGrabber: FrameGrabber? = null

    fun setFrameGrabber(g: FrameGrabber?) {
        frameGrabber = g
    }

    private suspend fun snapOnPhone(cam: Camera): Boolean {
        val b = frameGrabber?.invoke() ?: return false
        val name = captureName(cam, "jpg")
        publish(name, photo = true) { b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        // Some cameras also take one on their card: that is only asked for.
        try {
            cam.takePhoto()
        } catch (e: IOException) {
            AppLog.w(TAG, "photo on the card", e)
        }
        _message.value = getApplication<Application>().getString(R.string.saved, name)
        return true
    }

    private fun captureName(cam: Camera, ext: String) =
        "${cam.name}_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.$ext"

    /** Switch the camera to photo or video mode, as its app's mode buttons do. */
    fun chooseMode(mode: CaptureMode) {
        if (mode == _mode.value || _recording.value) return
        command { if (!applyMode(it, mode)) fail(R.string.err_mode) }
    }

    /** Start or stop recording, switching to video mode first when needed. */
    fun toggleRecord() {
        if (_night.value) return
        val on = !_recording.value
        val cam = _camera.value ?: return
        if (cam.capturesOnPhone) {
            return command {
                try {
                    recordOnPhone(it, on)
                } catch (e: IOException) {
                    // The file on the phone, not the camera, failed.
                    AppLog.w(TAG, "phone recording", e)
                    fail(R.string.err_phone_record)
                }
            }
        }
        command {
            if (on && _mode.value != CaptureMode.VIDEO && !it.setMode(CaptureMode.VIDEO)) {
                return@command fail(R.string.err_mode)
            }
            if (on) _mode.value = CaptureMode.VIDEO
            val ok = try {
                it.setRecording(on)
            } catch (e: CardException) {
                return@command fail(cardText(e))
            }
            AppLog.i(TAG, "record $on: ${if (ok) "ok" else "refused"}")
            if (ok) {
                _recording.value = on
                _recordingSince.value = if (on) System.currentTimeMillis() else null
            } else {
                fail(R.string.err_record)
            }
        }
    }

    private fun cardText(e: CardException) = if (e.full) R.string.err_card_full else R.string.err_no_card

    /*
     * The camera's word on its recording beats ours: it stops at its set
     * length or when the card fills, and counts the seconds itself.
     */
    private fun recordingEvent(e: RecordingEvent) {
        when (e) {
            is RecordingEvent.Running -> {
                _recording.value = true
                _mode.value = CaptureMode.VIDEO
                _recordingSince.value = System.currentTimeMillis() - e.seconds * 1000L
            }
            is RecordingEvent.Stopped -> {
                if (_night.value) {
                    // The camera stopped at its video length: go on, or clean up on a full card.
                    if (e.cardFull) queue(::endNight) else queue(::relightNight)
                } else if (phoneRecording == null) {
                    _recording.value = false
                    _recordingSince.value = null
                }
                if (e.cardFull) fail(R.string.err_card_full)
            }
        }
    }

    /*
     * Night view: Wildlife cameras light their IR only while they record,
     * so record for as long as it lasts, then delete the clips it left.
     */
    private val _photoCount = MutableStateFlow<Int?>(null)
    val photoCount: StateFlow<Int?> = _photoCount.asStateFlow()

    private val _night = MutableStateFlow(false)
    val night: StateFlow<Boolean> = _night.asStateFlow()
    private var nightBefore: Set<String> = emptySet()

    fun toggleNight() {
        if (_night.value) return command(::endNight)
        if (_recording.value) return
        command { cam ->
            // What the card holds before, to tell the clips night view leaves.
            nightBefore = restoringMode(cam) { cam.listMedia() }.map { it.id }.toSet()
            if (!applyMode(cam, CaptureMode.VIDEO)) return@command fail(R.string.err_mode)
            val ok = try {
                cam.setRecording(true)
            } catch (e: CardException) {
                return@command fail(cardText(e))
            }
            if (!ok) return@command fail(R.string.err_record)
            AppLog.i(TAG, "night view on")
            _night.value = true
            _recording.value = true
        }
    }

    /* The camera stopped at its video length: record again, or end night view when it will not. */
    private suspend fun relightNight(cam: Camera) {
        if (!_night.value) return
        val ok = try {
            cam.setRecording(true)
        } catch (e: IOException) {
            AppLog.w(TAG, "night view again", e)
            false
        }
        if (ok) return
        endNight(cam)
        fail(R.string.err_record)
    }

    /* [force] for a camera left behind, whose night view the screen no longer shows. */
    private suspend fun endNight(cam: Camera, force: Boolean = false) {
        if (!_night.value && !force) return
        _night.value = false
        AppLog.i(TAG, "night view off")
        try {
            cam.setRecording(false)
        } catch (e: IOException) {
            AppLog.w(TAG, "night view stop", e)
        }
        _recording.value = false
        _recordingSince.value = null
        try {
            val clips = restoringMode(cam) { cam.listMedia() }.filter { it.kind == MediaKind.VIDEO && it.id !in nightBefore }
            for (f in clips) AppLog.i(TAG, "night view clip ${f.name}: ${if (cam.delete(f)) "deleted" else "kept"}")
        } finally {
            applyMode(cam, _mode.value)
        }
    }

    /** A firmware file picked on the phone, waiting for the user's go. */
    data class FirmwareFile(val name: String, val image: ByteArray)

    /** A firmware update under way: percentage sent and percentage the camera took. */
    data class FirmwareUpdate(val sent: Int, val applied: Int)

    private val _firmwareFile = MutableStateFlow<FirmwareFile?>(null)
    val firmwareFile: StateFlow<FirmwareFile?> = _firmwareFile.asStateFlow()
    private val _firmware = MutableStateFlow<FirmwareUpdate?>(null)
    val firmware: StateFlow<FirmwareUpdate?> = _firmware.asStateFlow()
    private var firmwareJob: Job? = null

    fun pickFirmware(uri: Uri) {
        val cam = _camera.value ?: return
        viewModelScope.launch {
            val app = getApplication<Application>()
            val file = withContext(Dispatchers.IO) {
                try {
                    val resolver = app.contentResolver
                    var name = uri.lastPathSegment.orEmpty()
                    var size = -1L
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            c.getString(0)?.let { name = it }
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
                    // Not read at all when the size already says it is no firmware.
                    if (size > FIRMWARE_MAX) {
                        FirmwareFile(name, ByteArray(0))
                    } else {
                        val image = resolver.openInputStream(uri)?.use { readAtMost(it, FIRMWARE_MAX) } ?: throw IOException("cannot read $name")
                        FirmwareFile(name, image)
                    }
                } catch (e: IOException) {
                    AppLog.w(TAG, "firmware file", e)
                    null
                }
            }
            // Read for a camera left meanwhile.
            if (_camera.value !== cam) return@launch
            when {
                file == null -> fail(R.string.firmware_unreadable)
                file.image.isEmpty() || file.image.size > FIRMWARE_MAX -> fail(R.string.firmware_bad_size)
                else -> _firmwareFile.value = file
            }
        }
    }

    fun dropFirmware() {
        _firmwareFile.value = null
    }

    /* The link is gone after an update, done or not: the camera restarts, or HuntCam aborted it. */
    fun updateFirmware() {
        val cam = _camera.value ?: return
        val file = _firmwareFile.value ?: return
        _firmwareFile.value = null
        if (_firmware.value != null) return
        AppLog.i(TAG, "firmware update with ${file.name}, ${file.image.size}B")
        _firmware.value = FirmwareUpdate(0, 0)
        firmwareJob = viewModelScope.launch {
            val app = getApplication<Application>()
            try {
                exclusive { cam.updateFirmware(file.image) { s, a -> _firmware.value = FirmwareUpdate(s, a) } }
                _message.value = app.getString(R.string.firmware_done)
            } catch (e: CardException) {
                fail(cardText(e))
            } catch (e: IOException) {
                AppLog.w(TAG, "firmware update", e)
                _message.value = app.getString(R.string.firmware_failed, e.message)
            } finally {
                _firmware.value = null
                leave()
            }
        }
    }

    fun cancelFirmware() {
        firmwareJob?.cancel()
    }

    /** A file HuntCam saved to the phone. */
    data class AlbumItem(val uri: Uri, val name: String, val video: Boolean, val addedS: Long)

    private val _album = MutableStateFlow<List<AlbumItem>?>(null)
    val album: StateFlow<List<AlbumItem>?> = _album.asStateFlow()

    /* What MediaStore holds under Pictures/HuntCam and Movies/HuntCam, newest first. */
    fun loadAlbum() {
        viewModelScope.launch {
            _album.value = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                fun query(collection: Uri, dir: String, video: Boolean): List<AlbumItem> = try {
                    resolver.query(
                        collection,
                        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED),
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                        arrayOf("$dir/HuntCam/%"),
                        null,
                    )?.use { c ->
                        buildList {
                            while (c.moveToNext()) {
                                add(AlbumItem(ContentUris.withAppendedId(collection, c.getLong(0)), c.getString(1).orEmpty(), video, c.getLong(2)))
                            }
                        }
                    }.orEmpty()
                } catch (e: SecurityException) {
                    AppLog.w(TAG, "album", e)
                    emptyList()
                }
                (
                    query(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_PICTURES, false) +
                        query(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_MOVIES, true)
                    ).sortedByDescending { it.addedS }
            }
        }
    }

    /** Android asks the user itself before files are deleted from shared storage. */
    fun albumDeleteRequest(items: List<AlbumItem>): IntentSender =
        MediaStore.createDeleteRequest(getApplication<Application>().contentResolver, items.map { it.uri }).intentSender

    /*
     * Hear the camera's live sound, or stop. Not a command: the sound comes
     * with the live stream, which pausing live view would stop.
     */
    fun toggleSound() {
        val cam = _camera.value ?: return
        val on = !_sound.value
        _sound.value = on
        viewModelScope.launch { cam.setLiveSound(on) }
    }

    private var phoneRecording: File? = null

    /*
     * The live stream into a file in the cache, published as a video when it
     * stops. The phone's recording is what matters: the copy some cameras
     * also make on their card is only asked for.
     */
    private suspend fun recordOnPhone(cam: Camera, on: Boolean) {
        if (on) {
            if (phoneRecording != null) return
            val f = File(getApplication<Application>().cacheDir, captureName(cam, "mp4"))
            cam.startPhoneRecording(f)
            phoneRecording = f
            _recording.value = true
            _recordingSince.value = System.currentTimeMillis()
            try {
                cam.setRecording(true)
            } catch (e: IOException) {
                AppLog.w(TAG, "record on the card", e)
            }
            return
        }
        _recording.value = false
        _recordingSince.value = null
        val f = phoneRecording ?: return
        phoneRecording = null
        try {
            // Before anything that waits, so a link closing meanwhile cannot lose it.
            val ok = cam.stopPhoneRecording()
            try {
                cam.setRecording(false)
            } catch (e: IOException) {
                AppLog.w(TAG, "stop recording on the card", e)
            }
            if (!ok) return fail(R.string.err_phone_record)
            publish(f.name, photo = false) { o -> f.inputStream().use { it.copyTo(o) } }
            _message.value = getApplication<Application>().getString(R.string.saved, f.name)
        } finally {
            f.delete()
        }
    }

    /* A recording on the phone is kept, not lost with the link. */
    private fun keepPhoneRecording(cam: Camera) {
        if (phoneRecording == null) return
        viewModelScope.launch {
            try {
                recordOnPhone(cam, false)
            } catch (e: IOException) {
                AppLog.w(TAG, "phone recording", e)
                fail(R.string.err_phone_record)
            }
        }
    }

    private suspend fun applyMode(cam: Camera, mode: CaptureMode): Boolean {
        val ok = cam.setMode(mode)
        AppLog.i(TAG, "mode $mode: ${if (ok) "ok" else "refused"}")
        if (ok) _mode.value = mode
        return ok
    }

    /*
     * Run [block] once the commands before it are done, with the live view
     * paused until the last one queued ends: a live view started between
     * two of them found the camera still changing mode and stayed black.
     * Called on the main thread only, which guards [queued].
     */
    private suspend fun <T> exclusive(block: suspend () -> T): T = busyWhile { control.withLock { block() } }

    /* The screen's actions held while [block] runs, without waiting for the commands before it. */
    private suspend fun <T> busyWhile(block: suspend () -> T): T {
        queued++
        _busy.value = true
        try {
            return block()
        } finally {
            _busy.value = --queued > 0
        }
    }

    /*
     * Entering the gallery lists the files every time: that puts a Wildlife
     * camera in playback mode, as its app does on each visit. In capture
     * mode a few thumbnail requests at once made its web server die.
     */
    fun openGallery() {
        pager = null
        // The last list stays up meanwhile, but says nothing of the card any more.
        _listing.update { Listing(partial = it.partial) }
        queue { cam ->
            try {
                restoringMode(cam) {
                    val p = cam.mediaPager()
                    if (p == null) {
                        _media.value = cam.listMedia()
                        _listing.value = Listing(complete = true)
                    } else {
                        // The first page only; the rest comes as the gallery scrolls, see loadMore.
                        transfer.withLock { paging.withLock { p.step() } }
                        pager = p
                        showPages(p)
                    }
                }
            } catch (e: IOException) {
                // The last list would fetch thumbnails with the camera out of playback.
                _media.value = null
                _listing.value = Listing()
                throw e
            }
        }
    }

    private fun showPages(p: MediaPager) {
        _media.value = p.files
        _listing.update { it.copy(more = p.more, partial = !p.complete, complete = p.complete) }
    }

    /**
     * Load the next files, when the gallery nears the end of those it has.
     * The camera is held for a page at a time, between its other commands
     * and transfers, and without the rest of the screen waiting.
     */
    fun loadMore() {
        val p = pager ?: return
        if (_listing.value.loading || !p.more) return
        _listing.update { it.copy(loading = true, failed = false) }
        viewModelScope.launch {
            var failed = false
            try {
                val before = _media.value?.size
                // A page may hold nothing new, when files came or went.
                while (pager === p && p.more && _media.value?.size == before) {
                    control.withLock {
                        // Left, or listed anew, while waiting.
                        if (pager === p) {
                            transfer.withLock { paging.withLock { p.step() } }
                            if (pager === p) showPages(p)
                        }
                    }
                }
            } catch (e: IOException) {
                AppLog.w(TAG, "next page", e)
                failed = true
            } finally {
                if (pager === p) _listing.update { it.copy(loading = false, failed = failed) }
            }
        }
    }

    /** Leaving the gallery: back to capture mode, once the save in progress is done. */
    fun closeGallery() {
        pager = null
        _listing.update { Listing(partial = it.partial) }
        queue { cam ->
            _saving.first { it == null }
            backToCapture(cam)
        }
    }

    /** Settings are read in playback mode on Wildlife cameras, like the gallery. */
    fun openSettings() = queue { cam -> restoringMode(cam) { _settings.value = cam.settings() } }

    fun closeSettings() = queue(::backToCapture)

    /* Live view, snap and record all need the camera out of playback. */
    private suspend fun backToCapture(cam: Camera) {
        if (!applyMode(cam, _mode.value)) fail(R.string.err_mode)
    }

    /** Send one change, then read the settings and the status again, the card may have changed. */
    fun changeSetting(key: String, value: String) = queue { cam ->
        val secret = _settings.value?.any { it.key == key && it is Setting.Secret } == true
        AppLog.i(TAG, "setting $key = ${if (secret) AppLog.secret(value) else value}")
        if (!cam.changeSetting(key, value)) fail(R.string.err_setting)
        _settings.value = cam.settings()
        readResolutions(cam)
        refreshStatus()
    }

    /*
     * [block] may have left the camera in playback mode: when it fails, put
     * the camera back in the mode the live screen shows.
     */
    private suspend fun <T> restoringMode(cam: Camera, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: IOException) {
            try {
                cam.setMode(_mode.value)
            } catch (_: IOException) {
            }
            throw e
        }
    }

    suspend fun thumbnail(file: MediaFile): ImageBitmap? {
        thumbs[savedKey(file)]?.let { return it }
        val cam = _camera.value ?: return null
        // Not while the camera changes mode for the gallery.
        _busy.first { !it }
        val bytes = (if (pager != null) paging.withLock { cam.thumbnail(file) } else cam.thumbnail(file)) ?: return null
        val img = withContext(Dispatchers.Default) { decodeScaled(bytes, THUMB_PX) } ?: return null
        thumbs.put(savedKey(file), img)
        // The newest picture shows on the camera's card at home.
        val address = target?.device?.address
        if (address != null && file.id == _media.value?.firstOrNull()?.id) {
            withContext(Dispatchers.IO) {
                try {
                    store.savePicture(address, bytes)
                    _pictures.update { it + 1 }
                } catch (e: IOException) {
                    AppLog.w(TAG, "card picture", e)
                }
            }
        }
        return img
    }

    /** The time read from the file itself, else the one from the listing. */
    suspend fun captureTime(file: MediaFile): LocalDateTime? {
        shotTimes[savedKey(file)]?.let { return it }
        val t = _camera.value?.captureTime(file) ?: return file.time
        shotTimes[savedKey(file)] = t
        return t
    }

    /** Open [file] full screen: copy it into the cache, then show it. */
    fun view(file: MediaFile) {
        val cam = _camera.value ?: return
        if (_busy.value) return
        closeView()
        _preview.value = Preview(file)
        previewJob = viewModelScope.launch {
            try {
                val local = transfer.withLock { fetch(cam, file) }
                _preview.update { if (it?.file?.id == file.id) it.copy(percent = 100, local = local) else it }
            } catch (e: IOException) {
                AppLog.w(TAG, "view ${file.name}", e)
                _message.value = getApplication<Application>().getString(R.string.err_open, file.name, e.message)
                if (_preview.value?.file?.id == file.id) closeView()
            }
        }
    }

    /** Open the file [step] places away in the gallery's order, if there is one. */
    fun viewNext(step: Int) {
        val list = _media.value?.let { shown(it, _filter.value, _byFolder.value) } ?: return
        val i = list.indexOfFirst { it.id == _preview.value?.file?.id }
        if (i < 0) return
        if (i + step >= list.lastIndex) loadMore()
        list.getOrNull(i + step)?.let(::view)
    }

    fun closeView() {
        previewJob?.cancel()
        previewJob = null
        _preview.value = null
        // Under the lock, so a fetch for a file opened since is left alone.
        viewModelScope.launch(Dispatchers.IO) { transfer.withLock { if (_preview.value == null) clearPreviews() } }
    }

    /** A file opened full screen: download percentage, -1 when unknown, then its copy. */
    data class Preview(val file: MediaFile, val percent: Int = 0, val local: File? = null)

    private suspend fun fetch(cam: Camera, file: MediaFile): File = withContext(Dispatchers.IO) {
        clearPreviews()
        previews.mkdirs()
        val name = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val part = File(previews, "$name.part")
        try {
            part.outputStream().use { out ->
                cam.download(file, out) { pct ->
                    _preview.update { if (it?.file?.id == file.id) it.copy(percent = pct) else it }
                }
            }
            val done = File(previews, name)
            if (!part.renameTo(done)) throw IOException("cannot rename $part")
            done
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    /* Only files written by fetch live there, no directories. */
    private fun clearPreviews() {
        previews.listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    /** Save [files] one after the other, with the progress shown by the gallery. */
    fun save(files: List<MediaFile>) {
        val cam = _camera.value ?: return
        if (_saving.value != null || _busy.value || files.isEmpty()) return
        _saving.value = Saving(files[0].name, 0, 1, files.size)
        saveJob = viewModelScope.launch {
            val app = getApplication<Application>()
            var error: String? = null
            try {
                for ((i, f) in files.withIndex()) {
                    try {
                        transfer.withLock {
                            save(cam, f) { pct -> _saving.value = Saving(f.name, pct, i + 1, files.size) }
                        }
                        AppLog.i(TAG, "saved ${f.name}")
                        markSaved(f)
                    } catch (e: IOException) {
                        AppLog.w(TAG, "save ${f.name}", e)
                        error = app.getString(R.string.err_download, f.name, e.message)
                    }
                }
                _message.value = error ?: if (files.size == 1) {
                    app.getString(R.string.saved, cam.savedName(files[0]))
                } else {
                    app.resources.getQuantityString(R.plurals.saved_count, files.size, files.size)
                }
            } catch (e: CancellationException) {
                AppLog.i(TAG, "save cancelled")
                _message.value = app.getString(R.string.save_cancelled)
                throw e
            } finally {
                _saving.value = null
            }
        }
    }

    /** A save in progress: file name and percentage, -1 when unknown. */
    /** File [index] (from 1) of [count] being saved, [percent] done or -1 when unknown. */
    data class Saving(val name: String, val percent: Int, val index: Int = 1, val count: Int = 1)

    private var saveJob: Job? = null

    /** Stop the save in progress; the file being written is dropped. */
    fun cancelSave() {
        saveJob?.cancel()
    }

    /** Files deleted so far and how many there are, while a delete runs. */
    private val _deleting = MutableStateFlow<Pair<Int, Int>?>(null)
    val deleting: StateFlow<Pair<Int, Int>?> = _deleting.asStateFlow()
    private var deleteJob: Job? = null

    fun delete(files: List<MediaFile>) {
        val cam = _camera.value ?: return
        if (_busy.value || files.isEmpty()) return
        deleteJob = viewModelScope.launch {
            val gone = HashSet<String>()
            var stopped = false
            try {
                exclusive {
                    for ((i, f) in files.withIndex()) {
                        _deleting.value = i to files.size
                        // A camera that stopped answering ends the loop, but must not
                        // hide that the files before it are gone.
                        pager?.deleting()
                        val ok = try {
                            cam.delete(f)
                        } catch (e: IOException) {
                            AppLog.w(TAG, "delete ${f.name}", e)
                            break
                        }
                        AppLog.i(TAG, "delete ${f.name}: ${if (ok) "ok" else "refused"}")
                        if (ok) {
                            gone += f.id
                            pager?.deleted(f.id)
                        }
                    }
                }
            } catch (e: CancellationException) {
                stopped = true
                throw e
            } finally {
                _deleting.value = null
                _media.update { list -> list?.filterNot { f -> f.id in gone } }
                if (_preview.value?.file?.id in gone) closeView()
                val left = files.size - gone.size
                val res = getApplication<Application>().resources
                // Nothing to say on success: a message shown meanwhile stays.
                when {
                    stopped -> _message.value = res.getQuantityString(R.plurals.delete_stopped, gone.size, gone.size)
                    left > 0 -> _message.value = res.getQuantityString(R.plurals.err_delete, left, left)
                }
            }
        }
    }

    /** Erase the whole card instead of deleting its files one by one; never with files on it not listed. */
    fun formatCard() = command { cam ->
        if (!_listing.value.complete) return@command fail(R.string.err_format)
        AppLog.i(TAG, "format the card")
        if (!cam.formatCard()) return@command fail(R.string.err_format)
        _media.value = emptyList()
        pager = null
        _listing.value = Listing(complete = true)
        closeView()
        refreshStatus()
    }

    /** Stop a delete between two files; the ones already gone stay gone. */
    fun cancelDelete() {
        deleteJob?.cancel()
    }

    fun messageShown() {
        _message.value = null
    }

    /** Run a camera command with the live view paused, as the camera's app does. */
    private fun command(block: suspend (Camera) -> Unit) {
        if (!_busy.value) queue(block)
    }

    /* Like command, but waits its turn rather than being dropped. */
    private fun queue(block: suspend (Camera) -> Unit) {
        val cam = _camera.value ?: return
        // Turning its Wi-Fi off: the tabs still ask for their lists.
        if (cam === _leaving.value) return
        viewModelScope.launch {
            try {
                exclusive { block(cam) }
            } catch (e: IOException) {
                AppLog.w(TAG, "command failed", e)
                fail(R.string.err_camera)
            }
        }
    }

    /** False, with a word to the user, while the camera records: it must stay in capture mode. */
    fun mayBrowse(): Boolean {
        if (_recording.value) fail(if (_night.value) R.string.stop_night_first else R.string.stop_recording_first)
        return !_recording.value
    }

    /** A word to the user from a screen. */
    fun say(res: Int) = fail(res)

    private fun fail(res: Int) {
        _message.value = getApplication<Application>().getString(res)
    }

    private suspend fun save(cam: Camera, file: MediaFile, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        // The copy made for the viewer saves a second transfer.
        val cached = _preview.value?.takeIf { it.file.id == file.id }?.local
        publish(cam.savedName(file), file.kind == MediaKind.PHOTO) { o ->
            if (cached != null) cached.inputStream().use { it.copyTo(o) } else cam.download(file, o, progress)
        }
    }

    /** Write a file into Pictures/HuntCam or Movies/HuntCam through MediaStore. */
    private suspend fun publish(name: String, photo: Boolean, write: suspend (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(name, photo))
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
        val uri = resolver.insert(collection, values) ?: throw IOException("cannot create $name")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("cannot open $name")
            out.use { write(it) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /*
     * Declared after the flows it reads. Recording, night view, saving,
     * deleting and a firmware update go on with HuntCam in the background.
     */
    init {
        viewModelScope.launch {
            // Night view too, which survives the reconnects that reset the recording state.
            combine(_recording, _night, _saving, _deleting, _firmware) { r, n, s, d, f ->
                r || n || s != null || d != null || f != null
            }
                .distinctUntilChanged()
                .collect { WorkService.keep(getApplication(), it) }
        }
    }

    override fun onCleared() {
        WorkService.keep(getApplication(), false)
        // Too late to publish a recording: at least let go of its writer.
        if (phoneRecording != null) _camera.value?.stopPhoneRecording()
        phoneRecording?.delete()
        _camera.value?.close()
    }

    private companion object {
        const val SCAN_MS = 40_000L
        const val MAX_RECONNECTS = 2
        const val JPEG_QUALITY = 95
        const val NEARBY_TICK_MS = 5_000L
        const val NEARBY_FORGET_MS = 20_000L
        const val NEARBY_RETRY_MS = 10_000L
        const val TAG = "ui"
        const val THUMB_PX = 320

        val BT_ADDRESS = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

        // A list of cameras is a few KB.
        const val IMPORT_MAX = 1024 * 1024

        // Camera firmware images are a few MB; anything this big is not one.
        const val FIRMWARE_MAX = 32 * 1024 * 1024

        // A full card would otherwise keep every thumbnail in memory.
        const val THUMB_CACHE_BYTES = 48 * 1024 * 1024

        fun mimeOf(name: String, photo: Boolean): String = when (name.substringAfterLast('.').lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            else -> if (photo) "image/jpeg" else "video/mp4"
        }
    }
}

/* At most [max] + 1 bytes of [input], so a caller can tell it was longer. */
private fun readAtMost(input: InputStream, max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(65_536)
    while (out.size() <= max) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
